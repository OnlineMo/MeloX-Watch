"""只把 Actions 产物当有界数据读取，不执行压缩包内程序。"""
import hashlib
import http.client
import io
import json
import os
from pathlib import Path, PurePosixPath
import stat
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile

from ci_common import OWNER, OWNER_ID, REPOSITORY, require, sha256

MAX_ARCHIVE_BYTES = 512 * 1024 * 1024
MAX_EXPANDED_BYTES = 768 * 1024 * 1024
DOWNLOAD_ATTEMPTS = 3
DOWNLOAD_BUDGET_SECONDS = 180
DOWNLOAD_TIMEOUT_SECONDS = 60
DOWNLOAD_RETRY_DELAYS = (1, 2)
METADATA_ATTEMPTS = 3
METADATA_BUDGET_SECONDS = 60
METADATA_RETRY_DELAYS = (1, 2)


def download_timeout(deadline):
    remaining = deadline - time.monotonic()
    require(remaining > 0, 'Artifact download exceeded retry budget')
    return min(DOWNLOAD_TIMEOUT_SECONDS, remaining)


def metadata_timeout(deadline):
    remaining = deadline - time.monotonic()
    require(remaining > 0, 'GitHub metadata GET exceeded retry budget')
    return min(METADATA_BUDGET_SECONDS, remaining)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, file, code, message, headers, new_url):
        return None


class GitHub:
    def __init__(self, token=None):
        self.token = token if token is not None else os.environ.get('GH_TOKEN', '')
        require(bool(self.token), 'A scoped GitHub Actions token is required')

    def request(self, method, path, data=None, binary=False, upload=False):
        require(path == '/repos/' + REPOSITORY or path.startswith('/repos/' + REPOSITORY + '/'),
                'Unexpected GitHub repository path')
        host = 'https://uploads.github.com' if upload else 'https://api.github.com'
        headers = {'Authorization': 'Bearer ' + self.token, 'X-GitHub-Api-Version': '2022-11-28',
                   'Accept': 'application/vnd.github+json', 'Content-Type': 'application/octet-stream' if binary else 'application/json'}
        body = data if binary else None if data is None else json.dumps(data).encode()
        request = urllib.request.Request(host + path, method=method, headers=headers, data=body)
        metadata_get = method == 'GET' and data is None and not binary and not upload
        # Retries share the original request budget; writes and binary transfers keep their own contract.
        deadline = time.monotonic() + METADATA_BUDGET_SECONDS if metadata_get else None
        attempts = METADATA_ATTEMPTS if metadata_get else 1
        for attempt in range(attempts):
            try:
                timeout = metadata_timeout(deadline) if metadata_get else 60
                with urllib.request.build_opener(NoRedirect).open(request, timeout=timeout) as response:
                    content = response.read(MAX_ARCHIVE_BYTES + 1)
                    require(len(content) <= MAX_ARCHIVE_BYTES, 'GitHub response exceeds size limit')
                    value = json.loads(content) if content else None
                    if metadata_get:
                        metadata_timeout(deadline)
                    return value
            except urllib.error.HTTPError as error:
                retry = metadata_get and error.code in (502, 503, 504)
                message = f'GitHub {method} failed: HTTP {error.code}'
                error.close()
            if not retry or attempt + 1 == attempts:
                raise ValueError(message) from None
            delay = METADATA_RETRY_DELAYS[attempt]
            require(time.monotonic() + delay < deadline, 'GitHub metadata GET exceeded retry budget')
            print(f'GitHub metadata GET retry {attempt + 2}/{attempts}', flush=True)
            time.sleep(delay)

    def get(self, path):
        return self.request('GET', '/repos/' + REPOSITORY + path)

    def graphql(self, query):
        require(query.lstrip().startswith('query '), 'Only read-only GraphQL queries are allowed')
        request = urllib.request.Request('https://api.github.com/graphql',
            data=json.dumps({'query': query}).encode(),
            headers={'Authorization': 'Bearer ' + self.token, 'Content-Type': 'application/json'})
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                data = response.read(2_000_001)
        except urllib.error.HTTPError as error:
            raise ValueError(f'GitHub GraphQL failed: HTTP {error.code}') from None
        require(len(data) <= 2_000_000, 'GraphQL response exceeds limit')
        value = json.loads(data)
        require(not value.get('errors') and value.get('data') is not None, 'GraphQL protection query failed')
        return value['data']

    def pages(self, path, key=None):
        result = []
        separator = '&' if '?' in path else '?'
        for page in range(1, 101):
            value = self.get(f'{path}{separator}per_page=100&page={page}')
            values = value[key] if key else value
            require(isinstance(values, list), 'Unexpected GitHub collection')
            result.extend(values)
            if len(values) < 100:
                return result
        raise ValueError('GitHub collection exceeded the bounded pagination limit')

    def download(self, path):
        return self._download(path, 'application/vnd.github+json')

    def download_release_asset(self, asset_id):
        require(type(asset_id) is int and asset_id > 0, 'Invalid release asset ID')
        # Release资产GET默认返回JSON元数据；原字节校验必须显式协商二进制表示。
        return self._download(f'/repos/{REPOSITORY}/releases/assets/{asset_id}', 'application/octet-stream')

    def _download(self, path, accept):
        require(path.startswith('/repos/' + REPOSITORY + '/'), 'Unexpected download repository')
        request = urllib.request.Request('https://api.github.com' + path,
            headers={'Authorization': 'Bearer ' + self.token, 'Accept': accept,
                     'X-GitHub-Api-Version': '2022-11-28'})
        deadline = time.monotonic() + DOWNLOAD_BUDGET_SECONDS
        for attempt in range(DOWNLOAD_ATTEMPTS):
            try:
                data = self._download_once(request, deadline)
                download_timeout(deadline)
                require(len(data) <= MAX_ARCHIVE_BYTES, 'Artifact archive exceeds size limit')
                return data
            except urllib.error.HTTPError as error:
                retry = error.code in (502, 503, 504)
                message = f'Artifact download failed: HTTP {error.code}'
                error.close()
            except urllib.error.URLError as error:
                retry = isinstance(error.reason, (TimeoutError, ConnectionError))
                message = 'Artifact download failed: transport error'
            except (TimeoutError, ConnectionError, http.client.IncompleteRead):
                retry = True
                message = 'Artifact download failed: interrupted transport'
            if not retry or attempt + 1 == DOWNLOAD_ATTEMPTS:
                raise ValueError(message) from None
            delay = DOWNLOAD_RETRY_DELAYS[attempt]
            require(time.monotonic() + delay < deadline, 'Artifact download exceeded retry budget')
            # 重试固定 API 以更新临时 URL；失败的部分字节和授权头不会复用到跨主机请求。
            print(f'Artifact GET retry {attempt + 2}/{DOWNLOAD_ATTEMPTS}', flush=True)
            time.sleep(delay)

    def _download_once(self, request, deadline):
        try:
            with urllib.request.build_opener(NoRedirect).open(request, timeout=download_timeout(deadline)) as response:
                data = response.read(MAX_ARCHIVE_BYTES + 1)
        except urllib.error.HTTPError as error:
            if error.code != 302:
                raise
            location = error.headers.get('Location', '')
            error.close()
            if urllib.parse.urlsplit(location).scheme != 'https':
                raise ValueError('Artifact redirect must use HTTPS') from None
            # 跨主机的临时下载地址不携带 GitHub Authorization。
            with urllib.request.urlopen(location, timeout=download_timeout(deadline)) as response:
                data = response.read(MAX_ARCHIVE_BYTES + 1)
        return data


def unpack_data(data, destination, allowed):
    destination = Path(destination)
    require(not destination.exists() or not any(destination.iterdir()), 'Artifact destination must be empty')
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        members = [entry for entry in archive.infolist() if not entry.is_dir()]
        names = [entry.filename for entry in members]
        require(len(names) == len(set(names)), 'Duplicate artifact member')
        if type(allowed) is tuple:
            require(1 < len(allowed) <= 2 and all(type(inventory) is frozenset for inventory in allowed),
                    'Alternative artifact inventories must be exact frozen sets')
            admitted = any(set(names) == inventory for inventory in allowed)
        else:
            admitted = set(names) == set(allowed)
        require(admitted, 'Unexpected or missing artifact members')
        require(sum(entry.file_size for entry in members) <= MAX_EXPANDED_BYTES, 'Expanded artifact exceeds size limit')
        for entry in members:
            path = PurePosixPath(entry.filename)
            require(len(path.parts) == 1 and '\\' not in entry.filename and ':' not in entry.filename,
                    'Only plain artifact filenames are allowed')
            require(not stat.S_ISLNK(entry.external_attr >> 16), 'Artifact symlinks are forbidden')
        destination.mkdir(parents=True, exist_ok=True)
        for entry in members:
            (destination / entry.filename).write_bytes(archive.read(entry))
    verify_checksums(destination)


def verify_checksums(directory):
    directory = Path(directory)
    entries = {}
    for line in (directory / 'SHA256SUMS').read_text(encoding='utf-8').splitlines():
        digest, name = line.split('  ', 1)
        require(name not in entries and Path(name).name == name and '\\' not in name,
                'Invalid checksum entry')
        require(name != 'SHA256SUMS' and sha256(directory / name) == digest, 'Artifact checksum mismatch')
        entries[name] = digest
    require(set(entries) == {path.name for path in directory.iterdir() if path.name != 'SHA256SUMS'},
            'Checksum inventory mismatch')


def validate_run(run, attempt, source_sha, workflow_path, event, branch, require_success=False):
    require(run['repository']['full_name'] == REPOSITORY, 'Foreign artifact repository')
    owner = run['repository'].get('owner')
    require(type(owner) is dict and owner.get('login') == OWNER and
            type(owner.get('id')) is int and owner['id'] == OWNER_ID,
            'Artifact repository owner ID differs')
    require(run['run_attempt'] == attempt, 'Run attempt mismatch; use the accepted attempt')
    require(run['head_sha'] == source_sha and run['head_branch'] == branch, 'Artifact source mismatch')
    require(run['path'] == workflow_path and run['event'] == event, 'Unexpected producing workflow')
    require(run['actor']['login'] == run['triggering_actor']['login'] == 'OnlineMo', 'Untrusted producing actor')
    require(all(type(run[key].get('id')) is int and run[key]['id'] == OWNER_ID
                for key in ('actor', 'triggering_actor')), 'Untrusted producing actor ID')
    require(not require_success or run['conclusion'] == 'success', 'Candidate run did not succeed')


def fetch_artifact(client, artifact_id, *, run_id, attempt, source_sha, workflow_path,
                   event, branch, job, name, destination, allowed, require_success=False):
    require(type(artifact_id) is int and artifact_id > 0, 'Invalid artifact ID')
    run = client.get(f'/actions/runs/{run_id}/attempts/{attempt}')
    validate_run(run, attempt, source_sha, workflow_path, event, branch, require_success)
    jobs = client.pages(f'/actions/runs/{run_id}/attempts/{attempt}/jobs', 'jobs')
    matches = [entry for entry in jobs if entry['name'] == job]
    require(len(matches) == 1 and matches[0]['conclusion'] == 'success', 'Producing job must have succeeded')
    artifact = client.get(f'/actions/artifacts/{artifact_id}')
    require(artifact['workflow_run']['id'] == run_id and artifact['workflow_run']['head_sha'] == source_sha,
            'Artifact is not from the specified run/source')
    require(artifact['name'] == name and not artifact['expired'], 'Artifact name mismatch or expired')
    require(artifact['size_in_bytes'] <= MAX_ARCHIVE_BYTES, 'Artifact archive exceeds size limit')
    data = client.download(f'/repos/{REPOSITORY}/actions/artifacts/{artifact_id}/zip')
    digest = hashlib.sha256(data).hexdigest()
    require(artifact.get('digest') == 'sha256:' + digest, 'GitHub artifact digest mismatch')
    unpack_data(data, destination, allowed)
    return {'id': artifact_id, 'name': name, 'sha256': digest, 'run_id': run_id, 'run_attempt': attempt}
