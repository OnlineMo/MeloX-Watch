"""Publish owner-selected stable Watch Debug bytes without building or signing."""
import argparse
import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import sys
import urllib.parse
import urllib.request

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts/ci'))
from apk_licenses import require_license_evidence
from apk_verify import build_tools, certificate, inspect_apk
from artifact_io import GitHub, fetch_artifact, validate_run
from ci_common import (OWNER, OWNER_EMAIL, OWNER_ID, REPOSITORY, cloud_only, expected_identity,
                       git, no_signing_secrets, properties, require, sha256, write_checksums, write_json)
from package_contract import artifact_files, exact_data, native_abis, project_plan, validate_artifacts
from package_test_evidence import ARCHIVE_FILE, BINDING_KEYS, validate_archive
from release_evidence import verify_protections

WORKFLOW = 'Owner test preview'
WORKFLOW_PATH = '.github/workflows/test-preview.yml'
VERSION = re.compile(r'(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)')
ASSET = re.compile(r'watch-preview-s[0-9a-f]{40}-r[1-9]\d*-a[1-9]\d*-h([0-9a-f]{64})\.(apk|json)')
LATEST = re.compile(r'<!-- TEST-PREVIEW-01-LATEST source=([0-9a-f]{40}) run=([1-9]\d*) attempt=([1-9]\d*) sha256=([0-9a-f]{64}) -->')
OBSERVATION_MARKER = '<!-- TEST-PREVIEW-01-IMMUTABILITY-OBSERVATION -->'
OBSERVATION_KIND = 'watch-preview-repository-immutability-observation'


def owner_context(environment=None):
    environment = os.environ if environment is None else environment
    cloud_only(environment)
    no_signing_secrets(environment)
    expected = {'GITHUB_REPOSITORY': REPOSITORY, 'GITHUB_REPOSITORY_OWNER': OWNER,
                'GITHUB_REPOSITORY_OWNER_ID': str(OWNER_ID), 'GITHUB_ACTOR': OWNER,
                'GITHUB_ACTOR_ID': str(OWNER_ID), 'GITHUB_TRIGGERING_ACTOR': OWNER,
                'GITHUB_WORKFLOW': WORKFLOW, 'GITHUB_EVENT_NAME': 'workflow_dispatch',
                'GITHUB_REF': 'refs/heads/main'}
    require(all(environment.get(key) == value for key, value in expected.items()), 'Owner main preview dispatch required')
    require(re.fullmatch(r'[0-9a-f]{40}', environment.get('GITHUB_SHA', '')), 'Invalid publication source')


def policy():
    value = json.loads((ROOT / '.ci/preview/policy.json').read_text(encoding='utf-8'))
    require(value.get('schema_version') == 1 and value.get('kind') == 'watch-test-preview', 'Invalid preview policy')
    require(VERSION.fullmatch(value.get('first_preview_version', '')), 'Invalid first preview version')
    require(re.fullmatch(r'[0-9a-f]{40}', value.get('first_source_sha', '')), 'Invalid initial source')
    for key in ('first_watch_sha256', 'reference_verification_sha256'):
        require(re.fullmatch(r'[0-9a-f]{64}', value.get(key, '')), 'Invalid preview proof hash')
    for key in ('first_run_id', 'first_run_attempt', 'first_artifact_id'):
        require(type(value.get(key)) is int and value[key] > 0, 'Invalid initial artifact binding')
    observation = value.get('immutability_observation', {})
    require(type(observation) is dict and set(observation) == {'schema_version', 'issue_number', 'issue_body_sha256',
            'max_age_seconds', 'max_comment_delay_seconds', 'max_comment_pages'} and
            all(type(observation[key]) is int for key in ('schema_version', 'issue_number', 'max_age_seconds',
                'max_comment_delay_seconds', 'max_comment_pages')) and observation['schema_version'] == 1 and
            observation['issue_number'] > 0 and type(observation['issue_body_sha256']) is str and
            re.fullmatch(r'[0-9a-f]{64}', observation['issue_body_sha256']) and
            observation['max_age_seconds'] == 600 and observation['max_comment_delay_seconds'] == 30 and
            observation['max_comment_pages'] == 4, 'Invalid owner immutability observation policy')
    return value


def unique_object(pairs):
    value = {}
    for key, item in pairs:
        require(key not in value, 'Duplicate observation JSON key')
        value[key] = item
    return value


def public_json(route):
    """Public Issue metadata needs no token; fail closed on redirects or oversized reads."""
    require(route.startswith(f'/repos/{REPOSITORY}/issues/'), 'Only the fixed public Issue route is allowed')

    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, request, response, code, message, headers, new_url):
            return None

    url = 'https://api.github.com' + route
    request = urllib.request.Request(url, headers={'Accept': 'application/vnd.github+json',
        'X-GitHub-Api-Version': '2022-11-28', 'User-Agent': 'MeloX-Watch-preview-evidence', 'Cache-Control': 'no-cache'})
    with urllib.request.build_opener(NoRedirect()).open(request, timeout=15) as response:
        require(response.geturl() == url, 'Public observation endpoint redirected')
        raw = response.read(1024 * 1024 + 1)
    require(len(raw) <= 1024 * 1024, 'Public observation response exceeds its bound')
    return json.loads(raw.decode('utf-8'), object_pairs_hook=unique_object)


def utc_second(value):
    require(type(value) is str and re.fullmatch(r'\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z', value),
            'Observation time must be an exact UTC second')
    return datetime.datetime.strptime(value, '%Y-%m-%dT%H:%M:%SZ').replace(tzinfo=datetime.timezone.utc)


def selected_watch(source, run_id, attempt, artifact_id, digest):
    require(type(source) is str and type(digest) is str and re.fullmatch(r'[0-9a-f]{40}', source) and re.fullmatch(r'[0-9a-f]{64}', digest) and
            all(type(value) is int and value > 0 for value in (run_id, attempt, artifact_id)),
            'Invalid observed producing tuple')
    return {'source_sha': source, 'run_id': run_id, 'run_attempt': attempt,
            'artifact_id': artifact_id, 'watch_sha256': digest}


def owner_observation(config, version, source, selection, *, now=None):
    """An owner admin observation is time-bound evidence, not a cloud admin re-read."""
    settings = config['immutability_observation']
    route = f'/repos/{REPOSITORY}/issues/{settings["issue_number"]}'
    issue = public_json(route)
    require(type(issue) is dict and type(issue.get('number')) is int and
            issue.get('number') == settings['issue_number'] and 'pull_request' not in issue and
            issue.get('state') == 'open' and issue.get('repository_url') == f'https://api.github.com/repos/{REPOSITORY}' and
            type(issue.get('user')) is dict and type(issue['user'].get('id')) is int and
            issue['user'].get('login') == OWNER and issue['user'].get('id') == OWNER_ID and
            hashlib.sha256((issue.get('body') or '').encode()).hexdigest() == settings['issue_body_sha256'],
            'Owner observation Issue identity or context changed')
    count = issue.get('comments')
    require(type(count) is int and 0 <= count <= 100 * settings['max_comment_pages'],
            'Owner observation comment history is incomplete or excessive')
    comments = []
    for page in range(1, (count + 99) // 100 + 1):
        part = public_json(route + f'/comments?per_page=100&page={page}')
        require(type(part) is list and len(part) == min(100, count - (page - 1) * 100) and all(type(entry) is dict and
                type(entry.get('user')) is dict and type(entry['user'].get('id')) is int and
                type(entry['user'].get('login')) is str for entry in part), 'Invalid owner observation comment page')
        comments.extend(part)
    ids = [entry.get('id') for entry in comments]
    require(len(comments) == count and all(type(value) is int and value > 0 for value in ids) and
            ids == sorted(set(ids)), 'Owner observation history must be complete and ordered')
    after = public_json(route)
    require(type(after) is dict and type(after.get('comments')) is int and after.get('comments') == count and
            after.get('updated_at') == issue.get('updated_at') and
            after.get('body') == issue.get('body') and after.get('state') == 'open',
            'Owner observation history changed during its read')
    owners = [entry for entry in comments if entry.get('user', {}).get('login') == OWNER and
              entry['user'].get('id') == OWNER_ID]
    require(owners, 'Fresh owner immutability observation is missing')
    latest = owners[-1]
    body = latest.get('body')
    require(latest['user'].get('type') == 'User' and latest.get('author_association') == 'OWNER' and
            latest.get('issue_url') == 'https://api.github.com' + route and
            latest.get('created_at') == latest.get('updated_at') and type(body) is str and
            len(body.encode()) <= 16384 and body.startswith(OBSERVATION_MARKER + '\n'),
            'Latest owner statement is edited or is not an immutability observation')
    statement = json.loads(body[len(OBSERVATION_MARKER) + 1:], object_pairs_hook=unique_object)
    keys = {'schema_version', 'kind', 'repository', 'issue_number', 'owner', 'publication_source_sha',
            'preview_version', 'selection', 'observed_settings', 'observed_at_utc', 'expires_at_utc',
            'hold_setting_unchanged', 'hold_evidence_unchanged'}
    require(type(statement) is dict and set(statement) == keys and type(statement['selection']) is dict and
            set(statement['selection']) == {'source_sha', 'run_id', 'run_attempt', 'artifact_id', 'watch_sha256'},
            'Invalid owner observation schema or producing tuple')
    declared = statement['selection']
    selected_watch(declared['source_sha'], declared['run_id'], declared['run_attempt'],
                   declared['artifact_id'], declared['watch_sha256'])
    require(type(statement) is dict and set(statement) == keys and type(statement['schema_version']) is int and
            statement['schema_version'] == 1 and statement['kind'] == OBSERVATION_KIND and
            statement['repository'] == REPOSITORY and type(statement['issue_number']) is int and
            statement['issue_number'] == settings['issue_number'] and type(statement['owner']) is dict and
            type(statement['owner'].get('id')) is int and exact_data(statement['owner'], {'login': OWNER, 'id': OWNER_ID}) and
            statement['publication_source_sha'] == source and statement['preview_version'] == version and
            exact_data(statement['selection'], selection) and statement['hold_setting_unchanged'] is True and
            statement['hold_evidence_unchanged'] is True,
            'Owner observation does not bind this exact publication and producing tuple')
    observed = statement['observed_settings']
    require(type(observed) is dict and set(observed) == {'enabled', 'enforced_by_owner'} and
            observed['enabled'] is False and observed['enforced_by_owner'] is False,
            'Repository immutability is enabled or its owner observation is unknown')
    measured, expiry = utc_second(statement['observed_at_utc']), utc_second(statement['expires_at_utc'])
    created = utc_second(latest['created_at'])
    now = datetime.datetime.now(datetime.timezone.utc) if now is None else now
    require(now.tzinfo is not None and 0 <= (created - measured).total_seconds() <= settings['max_comment_delay_seconds'] and
            expiry == measured + datetime.timedelta(seconds=settings['max_age_seconds']) and measured <= created <= now < expiry,
            'Owner immutability observation is stale, future-dated or delayed')
    return {'issue_number': settings['issue_number'], 'comment_id': latest['id'],
            'body_sha256': hashlib.sha256(body.encode()).hexdigest(), 'created_at': latest['created_at'],
            'observed_at_utc': statement['observed_at_utc'], 'expires_at_utc': statement['expires_at_utc'],
            'publication_source_sha': source, 'preview_version': version, 'selection': selection}


def require_observation_seal(config, manifest, receipt, source):
    selection = selected_watch(manifest['source_sha'], manifest['run_id'], manifest['run_attempt'],
                               manifest['artifact_id'], manifest['watch']['sha256'])
    actual = owner_observation(config, manifest['preview_version'], source, selection)
    require(exact_data(receipt.get('immutability_observation'), actual),
            'Fresh owner observation differs from the exact verification seal')
    return actual


def preview_tag(version):
    require(VERSION.fullmatch(version) and version != '0.0.0', 'Use a positive canonical preview version')
    return 'preview-' + version


def json_bytes(value):
    return (json.dumps(value, ensure_ascii=False, indent=2) + '\n').encode('utf-8')


def asset_name(source, run_id, attempt, digest, suffix):
    name = f'watch-preview-s{source}-r{run_id}-a{attempt}-h{digest}.{suffix}'
    require(ASSET.fullmatch(name), 'Invalid immutable asset identity')
    return name


def tag_target(client, tag):
    matches = [entry for entry in client.pages('/tags') if entry['name'] == tag]
    require(len(matches) <= 1, 'Duplicate preview tag')
    return matches[0]['commit']['sha'] if matches else None


def preview_releases(client):
    result = {}
    for entry in client.pages('/releases'):
        if not entry['tag_name'].startswith('preview-'):
            continue
        version = entry['tag_name'].removeprefix('preview-')
        require(VERSION.fullmatch(version), 'Invalid existing preview tag')
        require(entry['tag_name'] not in result, 'Duplicate preview Release')
        require(entry['prerelease'] is True, 'A test preview must remain a prerelease')
        result[entry['tag_name']] = entry
    return result


def immutable_asset_inventory(assets):
    require(len(assets) <= 4096 and len({entry['name'] for entry in assets}) == len(assets), 'Invalid or excessive preview inventory')
    for entry in assets:
        match = ASSET.fullmatch(entry['name'])
        require(match is not None, 'Unexpected existing preview asset; owner review required')
        require(entry.get('state') == 'uploaded' and entry.get('digest') == 'sha256:' + match[1],
                'Existing asset hash or state differs; never replace it')
    return {entry['name']: entry for entry in assets}


def validate_update(first_tag, tag, release, selected_source, cwd=ROOT):
    require(release.get('immutable') is False, 'Immutable Release cannot accept the rolling preview update')
    previous = LATEST.findall(release.get('body') or '')
    if not previous:
        require(release['draft'] is True, 'Published preview lacks its source pointer')
        return
    require(len(previous) == 1, 'Ambiguous latest preview pointer')
    prior_source = previous[0][0]
    if prior_source != selected_source:
        require(tag == first_tag, 'Later test previews require a new versioned Release')
        require(git('merge-base', prior_source, selected_source, cwd=cwd) == prior_source,
                'Latest pointer cannot move to an older or unrelated source')


def select_watch(client, run_id, attempt, artifact_id, destination):
    run = client.get(f'/actions/runs/{run_id}/attempts/{attempt}')
    source, branch, event = run['head_sha'], run['head_branch'], run['event']
    require(branch in ('main', 'contribution') and event in ('push', 'workflow_dispatch'), 'Only stable branch Debug may be previewed')
    validate_run(run, attempt, source, '.github/workflows/cloud-build.yml', event, branch, require_success=True)
    jobs = client.pages(f'/actions/runs/{run_id}/attempts/{attempt}/jobs', 'jobs')
    for name in ('preflight', 'android-compile', 'sign-debug', 'cloud-gate'):
        matching = [entry for entry in jobs if entry['name'] == name]
        require(len(matching) == 1 and matching[0]['conclusion'] == 'success', 'Stable Debug job did not succeed: ' + name)
    require(git('merge-base', source, 'origin/' + branch) == source, 'Selected source is no longer on its trusted branch')
    plan = project_plan(ROOT, source)
    provenance = fetch_artifact(client, artifact_id, run_id=run_id, attempt=attempt, source_sha=source,
        workflow_path='.github/workflows/cloud-build.yml', event=event, branch=branch,
        job='sign-debug', name=f'watch-debug-{run_id}-{attempt}', destination=destination,
        allowed=artifact_files('debug', plan), require_success=True)
    manifest_path = destination / 'build-manifest.json'
    manifest = json.loads(manifest_path.read_text(encoding='utf-8'))
    expected = {'repository': REPOSITORY, 'source_sha': source, 'build_sha': source,
                'run_id': run_id, 'run_attempt': attempt, 'event': event,
                'ref': 'refs/heads/' + branch, 'mode': 'debug'}
    require(all(type(manifest.get(key)) is type(value) and manifest[key] == value for key, value in expected.items()),
            'Signed build provenance mismatch')
    version = properties_from_source(source)
    validate_artifacts(manifest, 'debug', version, plan, signing='stable')
    validate_archive(destination / ARCHIVE_FILE, {key: manifest[key] for key in BINDING_KEYS}, manifest['debug_test_evidence'])
    watches = [entry for entry in manifest['artifacts'] if entry['role'] == 'watch' and entry['kind'] == 'application']
    require(len(watches) == 1, 'Exactly one Watch application is required')
    watch = watches[0]
    apk = destination / watch['file']
    tools = build_tools(properties(ROOT / '.ci/toolchain.properties'))
    pin = json.loads((ROOT / '.ci/signing-certificates.json').read_text(encoding='utf-8'))['debug']
    identity = inspect_apk(apk, tools, expected_identity('debug', version, 'watch'))
    require(certificate(apk, tools, pin) == watch['certificate_sha256'], 'Stable Debug certificate mismatch')
    require(sha256(apk) == watch['sha256'] and native_abis(apk) == watch['abis'], 'Watch bytes or ABIs differ')
    require_license_evidence(apk, 'watch', manifest)
    unsigned = manifest['input_artifact']
    metadata = client.get('/actions/artifacts/' + str(unsigned['id']))
    require(unsigned['run_id'] == run_id and unsigned['run_attempt'] == attempt and
            unsigned['name'] == f'unsigned-debug-{run_id}-{attempt}' and
            metadata['workflow_run']['id'] == run_id and metadata['workflow_run']['head_sha'] == source and
            metadata['digest'] == 'sha256:' + unsigned['sha256'], 'Stable signing input binding differs')
    return {'source_sha': source, 'tree_sha': git('rev-parse', source + '^{tree}'), 'build_sha': source,
            'run_id': run_id, 'run_attempt': attempt, 'artifact_id': artifact_id,
            'archive_sha256': provenance['sha256'], 'build_manifest_sha256': sha256(manifest_path),
            'unsigned_artifact_id': unsigned['id'], 'unsigned_archive_sha256': unsigned['sha256'],
            'watch': {'sha256': watch['sha256'], 'bytes': apk.stat().st_size, 'identity': identity,
                      'certificate_sha256': pin, 'abis': watch['abis']}}, apk


def properties_from_source(source):
    from version_policy import parse_version
    return parse_version(git('show', source + ':version.properties'))


def verify(version, run_id, attempt, artifact_id, confirmation):
    owner_context()
    config, client = policy(), GitHub()
    tag = preview_tag(version)
    require(git('rev-parse', 'HEAD') == os.environ['GITHUB_SHA'], 'Verification checkout mismatch')
    run = client.get(f'/actions/runs/{os.environ["GITHUB_RUN_ID"]}/attempts/{os.environ["GITHUB_RUN_ATTEMPT"]}')
    validate_run(run, int(os.environ['GITHUB_RUN_ATTEMPT']), os.environ['GITHUB_SHA'], WORKFLOW_PATH,
                 'workflow_dispatch', 'main')
    target = tag_target(client, tag)
    first_tag = preview_tag(config['first_preview_version'])
    observation = None
    if tag == first_tag:
        confirmed = re.fullmatch(f'{run_id}/{attempt}/{artifact_id}:([0-9a-f]{{64}})', confirmation)
        require(confirmed is not None, 'Owner confirmation must bind the exact Watch hash')
        selected_run = client.get(f'/actions/runs/{run_id}/attempts/{attempt}')
        selection = selected_watch(selected_run['head_sha'], run_id, attempt, artifact_id, confirmed[1])
        require(client.get('/git/ref/heads/main')['object']['sha'] == os.environ['GITHUB_SHA'],
                'Owner observation requires current publication main')
        observation = owner_observation(config, version, os.environ['GITHUB_SHA'], selection)
    binding, apk = select_watch(client, run_id, attempt, artifact_id, ROOT / 'preview-input')
    exact_confirmation = f'{run_id}/{attempt}/{artifact_id}:{binding["watch"]["sha256"]}'
    require(confirmation == exact_confirmation, 'Owner confirmation must bind the exact Watch bytes')
    if tag == first_tag:
        initial = (config['first_source_sha'], config['first_run_id'], config['first_run_attempt'],
                   config['first_artifact_id'], config['first_watch_sha256'])
        selected = (binding['source_sha'], run_id, attempt, artifact_id, binding['watch']['sha256'])
        require(target == config['first_source_sha'] or target is None and selected == initial,
                'First preview tag must freeze the authorized initial source')
        tag_source = config['first_source_sha']
    else:
        existing = preview_releases(client)
        if tag not in existing:
            require(tuple(map(int, version.split('.'))) > max((tuple(map(int, key.removeprefix('preview-').split('.')))
                    for key in existing), default=tuple(map(int, config['first_preview_version'].split('.')))),
                    'Later previews require a higher preview version')
        tag_source = binding['source_sha']
    require(target is None or target == tag_source, 'Existing preview tag points to different source')
    public = {'schema_version': 1, 'kind': 'watch-test-preview', 'preview_version': version,
              'tag': tag, 'tag_source_sha': tag_source, **binding,
              'publication_scope': ['watch'], 'signing_kind': 'stable-debug',
              'device_acceptance': 'PENDING', 'full_128_256_acceptance': 'PENDING',
              'formal_candidate_approval': 'NOT_GRANTED', 'native_companion_asset': 'EXCLUDED'}
    apk_name = asset_name(binding['source_sha'], run_id, attempt, binding['watch']['sha256'], 'apk')
    public['watch']['asset'] = apk_name
    content = json_bytes(public)
    manifest_name = asset_name(binding['source_sha'], run_id, attempt, hashlib.sha256(content).hexdigest(), 'json')
    output = ROOT / 'preview-verified'
    output.mkdir()
    shutil.copyfile(apk, output / apk_name)
    (output / manifest_name).write_bytes(content)
    write_json(output / 'verification.json', {'schema_version': 1, 'publication_source_sha': os.environ['GITHUB_SHA'],
        'publication_run_id': int(os.environ['GITHUB_RUN_ID']), 'publication_run_attempt': int(os.environ['GITHUB_RUN_ATTEMPT']),
        'manifest': manifest_name, 'files': {apk_name: sha256(output / apk_name), manifest_name: sha256(output / manifest_name)},
        'immutability_observation': observation})
    write_checksums(output)
    with open(os.environ['GITHUB_OUTPUT'], 'a', encoding='utf-8') as stream:
        stream.write('manifest=' + manifest_name + '\napk=' + apk_name + '\n')


def release_body(manifest, manifest_name, web_url):
    require(web_url in ('', 'https://onlinemo.github.io/MeloX-Watch/'), 'Unexpected public Web preview URL')
    base = f'https://github.com/{REPOSITORY}/releases/download/{manifest["tag"]}/'
    watch = manifest['watch']
    text = ('实验测试预览，使用固定Debug证书的`.dev`手表包。设备、128项需求与256个原AC继续待验，'
            '正式候选和完整产品发布尚未获准。原生Android伴侣仍在开发，本次不含手机APK。\n\n'
            f'[下载最新手表APK]({base}{watch["asset"]}) · [精确来源与SHA256]({base}{manifest_name})\n\n'
            f'APK版本：`{watch["identity"]["version_name"]} / {watch["identity"]["version_code"]}`；'
            f'来源：`{manifest["source_sha"]}`；云端运行：`{manifest["run_id"]}/{manifest["run_attempt"]}`。\n'
            f'原tag始终指向`{manifest["tag_source_sha"]}`，已有资产全部保留。\n')
    if web_url:
        text += '\n[浏览器伴侣与手表界面预览](' + web_url + ')；浏览器证据与Android设备验收分别记录。\n'
    if manifest['tag'] == preview_tag(policy()['first_preview_version']):
        text += '\n首预览在同一Release追加按来源/run/hash命名的新资产并更新上述链接，后续预览使用新版本。\n'
    return text + f'\n<!-- TEST-PREVIEW-01-LATEST source={manifest["source_sha"]} run={manifest["run_id"]} attempt={manifest["run_attempt"]} sha256={watch["sha256"]} -->\n'


def publish(artifact_id, manifest_name, apk_name, web_url):
    owner_context()
    config, client = policy(), GitHub()
    source = os.environ['GITHUB_SHA']
    run_id, attempt = int(os.environ['GITHUB_RUN_ID']), int(os.environ['GITHUB_RUN_ATTEMPT'])
    require(git('rev-parse', 'HEAD') == source and client.get('/git/ref/heads/main')['object']['sha'] == source,
            'Publication must use the selected current main logic')
    directory = ROOT / 'verified-preview-input'
    fetch_artifact(client, artifact_id, run_id=run_id, attempt=attempt, source_sha=source,
        workflow_path=WORKFLOW_PATH, event='workflow_dispatch', branch='main', job='verify-preview-input',
        name=f'preview-verified-{run_id}-{attempt}', destination=directory,
        allowed={manifest_name, apk_name, 'verification.json', 'SHA256SUMS'})
    receipt = json.loads((directory / 'verification.json').read_text(encoding='utf-8'))
    require(receipt['publication_source_sha'] == source and receipt['publication_run_id'] == run_id and
            receipt['publication_run_attempt'] == attempt and receipt['manifest'] == manifest_name and
            set(receipt['files']) == {manifest_name, apk_name}, 'Verification receipt differs from this publication')
    for name, digest in receipt['files'].items():
        match = ASSET.fullmatch(name)
        require(match is not None and match[1] == digest == sha256(directory / name), 'Verified output changed')
    manifest = json.loads((directory / manifest_name).read_text(encoding='utf-8'))
    tag, first_tag = manifest['tag'], preview_tag(config['first_preview_version'])
    require(tag == preview_tag(manifest['preview_version']) and manifest['kind'] == 'watch-test-preview' and
            manifest['publication_scope'] == ['watch'] and manifest['watch']['asset'] == apk_name and
            manifest['signing_kind'] == 'stable-debug', 'Publication requires the Watch-only preview manifest')
    require(apk_name == asset_name(manifest['source_sha'], manifest['run_id'], manifest['run_attempt'],
                                  manifest['watch']['sha256'], 'apk') and
            manifest_name == asset_name(manifest['source_sha'], manifest['run_id'], manifest['run_attempt'],
                                        sha256(directory / manifest_name), 'json'), 'Public manifest and asset identities differ')
    if tag == first_tag:
        require(manifest['tag_source_sha'] == config['first_source_sha'], 'First preview tag contract changed')
    tools = build_tools(properties(ROOT / '.ci/toolchain.properties'))
    pins = json.loads((ROOT / '.ci/signing-certificates.json').read_text(encoding='utf-8'))
    apk = directory / apk_name
    identity = manifest['watch']['identity']
    expected = expected_identity('debug', {'versionName': identity['version_name'], 'versionCode': identity['version_code']}, 'watch')
    require(identity == expected and inspect_apk(apk, tools, expected) == expected and
            sha256(apk) == manifest['watch']['sha256'], 'APK Watch Debug identity or bytes changed')
    require(certificate(apk, tools, pins['debug']) == manifest['watch']['certificate_sha256'] and
            native_abis(apk) == manifest['watch']['abis'], 'Preview certificate or ABIs changed')
    verify_protections(client, source, tag)
    releases, target = preview_releases(client), tag_target(client, tag)
    require(target is None or target == manifest['tag_source_sha'], 'Preview tag changed; never move it')
    release = releases.get(tag)
    if release:
        validate_update(first_tag, tag, release, manifest['source_sha'])
        immutable_asset_inventory(client.pages(f'/releases/{release["id"]}/assets'))
    require(client.get('/git/ref/heads/main')['object']['sha'] == source, 'main changed during preview verification')
    if tag == first_tag:
        require_observation_seal(config, manifest, receipt, source)
    if target is None:
        created = client.request('POST', f'/repos/{REPOSITORY}/git/tags', {'tag': tag,
            'message': 'MeloX Watch experimental test preview ' + manifest['preview_version'],
            'object': manifest['tag_source_sha'], 'type': 'commit',
            'tagger': {'name': OWNER, 'email': OWNER_EMAIL,
                       'date': datetime.datetime.now(datetime.timezone.utc).isoformat()}})
        client.request('POST', f'/repos/{REPOSITORY}/git/refs', {'ref': 'refs/tags/' + tag, 'sha': created['sha']})
    if release is None:
        release = client.request('POST', f'/repos/{REPOSITORY}/releases', {'tag_name': tag,
            'target_commitish': manifest['tag_source_sha'], 'name': 'MeloX Watch 测试预览 ' + manifest['preview_version'],
            'draft': True, 'prerelease': True, 'make_latest': 'false', 'body': ''})
    present = immutable_asset_inventory(client.pages(f'/releases/{release["id"]}/assets'))
    for name, digest in receipt['files'].items():
        if name in present:
            continue
        client.request('POST', f'/repos/{REPOSITORY}/releases/{release["id"]}/assets?name=' + urllib.parse.quote(name, safe=''),
                       (directory / name).read_bytes(), binary=True, upload=True)
    after = immutable_asset_inventory(client.pages(f'/releases/{release["id"]}/assets'))
    require(set(present) <= set(after) and set(receipt['files']) <= set(after), 'Preview asset inventory is incomplete')
    for name, digest in receipt['files'].items():
        require(hashlib.sha256(client.download_release_asset(after[name]['id'])).hexdigest() == digest,
                'Uploaded preview bytes differ')
    require(tag_target(client, tag) == manifest['tag_source_sha'], 'Published preview tag changed')
    require(client.get('/git/ref/heads/main')['object']['sha'] == source, 'main changed before preview body publication')
    if tag == first_tag:
        require_observation_seal(config, manifest, receipt, source)
    client.request('PATCH', f'/repos/{REPOSITORY}/releases/{release["id"]}', {
        'draft': False, 'prerelease': True, 'make_latest': 'false',
        'body': release_body(manifest, manifest_name, web_url)})
    verify_protections(client, source, tag)
    with open(os.environ['GITHUB_STEP_SUMMARY'], 'a', encoding='utf-8') as stream:
        stream.write(f'Published Watch-only test preview `{tag}` from `{manifest["source_sha"]}` / '
                     f'`{manifest["run_id"]}/{manifest["run_attempt"]}`. Existing tags/assets were preserved. '
                     'Device/full-scope/formal-candidate acceptance remains pending.\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('operation', choices=('verify', 'publish'))
    parser.add_argument('--preview-version', default='0.0.1')
    parser.add_argument('--run-id', type=int)
    parser.add_argument('--attempt', type=int)
    parser.add_argument('--artifact-id', required=True, type=int)
    parser.add_argument('--confirmation', default='')
    parser.add_argument('--manifest')
    parser.add_argument('--apk')
    parser.add_argument('--web-url', default='')
    args = parser.parse_args()
    if args.operation == 'verify':
        require(args.run_id and args.attempt, 'Exact producing run and attempt required')
        verify(args.preview_version, args.run_id, args.attempt, args.artifact_id, args.confirmation)
    else:
        require(args.manifest and args.apk, 'Exact verified filenames required')
        publish(args.artifact_id, args.manifest, args.apk, args.web_url)
