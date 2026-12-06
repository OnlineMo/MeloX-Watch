"""Stage committed Web sources, build on the read-only runner and seal static outputs."""
import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import signal
import stat
import subprocess
import sys
import tempfile
import time

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts/ci'))
from ci_common import OWNER, OWNER_ID, REPOSITORY, cloud_only, no_signing_secrets, require

SUFFIXES = {'.html', '.css', '.js', '.jsx', '.ts', '.tsx', '.json', '.svg', '.png', '.jpg', '.jpeg', '.webp', '.ico', '.txt', '.md', '.woff2', '.ttf', '.otf'}
OUTPUT_SUFFIXES = SUFFIXES - {'.jsx', '.ts', '.tsx'}


def regular_web_entry(mode, relative):
    path = PurePosixPath(relative)
    require(mode == '100644' and path.parts and path.parts[0] == 'web' and len(path.parts) > 1,
            'Only committed regular Web assets may be deployed')
    if relative == 'web/watch/.gitignore':
        # This reviewed build exclusion belongs to staged source, never to the published dist.
        return 'watch/.gitignore'
    require(not any(part.startswith('.') or part in ('..', 'CNAME', 'node_modules', 'dist') for part in path.parts) and
            '\\' not in relative and ':' not in relative and (path.suffix.lower() in SUFFIXES or path.name in ('LICENSE', 'NOTICE')),
            'Unsupported or hidden site asset')
    return path.relative_to('web').as_posix()


def npm_step(command, directory, deadline_seconds):
    environment = dict(os.environ)
    for key in ('GH_TOKEN', 'GITHUB_TOKEN', 'NODE_AUTH_TOKEN', 'NPM_TOKEN',
                'ACTIONS_RUNTIME_TOKEN', 'ACTIONS_ID_TOKEN_REQUEST_TOKEN'):
        environment.pop(key, None)
    with tempfile.TemporaryFile() as log:
        process = subprocess.Popen(command, cwd=directory, env=environment, stdout=log,
                                   stderr=subprocess.STDOUT, start_new_session=True)
        deadline = time.monotonic() + deadline_seconds
        failed = False
        try:
            while process.poll() is None:
                if time.monotonic() >= deadline or os.fstat(log.fileno()).st_size > 2 * 1024 * 1024:
                    failed = True
                    break
                time.sleep(0.25)
        finally:
            if process.poll() is None:
                try:
                    os.killpg(process.pid, signal.SIGTERM)
                except ProcessLookupError:
                    pass
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    try:
                        os.killpg(process.pid, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                    process.wait(timeout=5)
        require(not failed and process.returncode == 0 and os.fstat(log.fileno()).st_size <= 2 * 1024 * 1024,
                'Pinned Web build failed or exceeded its budget')


def copy_static(directory, output, prefix=''):
    hashes, total = {}, 0
    for path in sorted(directory.rglob('*')):
        relative = path.relative_to(directory)
        require(not path.is_symlink() and not any(part.startswith('.') for part in relative.parts), 'Generated site links or hidden files are forbidden')
        if path.is_dir():
            continue
        metadata = path.stat()
        require(stat.S_ISREG(metadata.st_mode) and metadata.st_nlink == 1 and metadata.st_size <= 8 * 1024 * 1024,
                'Site output must contain bounded ordinary files')
        require(path.suffix.lower() in OUTPUT_SUFFIXES or path.name in ('LICENSE', 'NOTICE'), 'Unregistered static output type')
        destination = (Path(prefix) / relative).as_posix()
        require(not any(part in ('src', 'node_modules', 'dist') for part in Path(destination).parts) and
                path.name not in ('package.json', 'package-lock.json'), 'Frontend source must not be published')
        target = output / destination
        require(not target.exists(), 'Duplicate site destination')
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(path, target)
        hashes[destination] = hashlib.sha256(target.read_bytes()).hexdigest()
        total += metadata.st_size
        require(len(hashes) <= 2048 and total <= 50 * 1024 * 1024, 'Static output exceeds its transfer bound')
    return hashes, total


def combined_outputs(static_hashes, watch_hashes, static_bytes, watch_bytes):
    require(not set(static_hashes) & set(watch_hashes), 'Duplicate combined site destination')
    hashes = {**static_hashes, **watch_hashes}
    require(len(hashes) + 1 <= 2048 and static_bytes + watch_bytes <= 50 * 1024 * 1024,
            'Combined static site and provenance exceed transfer bounds')
    return hashes


def prepare(source, output):
    cloud_only()
    no_signing_secrets()
    expected = {'GITHUB_REPOSITORY': REPOSITORY, 'GITHUB_REPOSITORY_OWNER': OWNER,
                'GITHUB_REPOSITORY_OWNER_ID': str(OWNER_ID), 'GITHUB_ACTOR': OWNER,
                'GITHUB_ACTOR_ID': str(OWNER_ID), 'GITHUB_TRIGGERING_ACTOR': OWNER,
                'GITHUB_WORKFLOW': 'Owner Web preview', 'GITHUB_EVENT_NAME': 'workflow_dispatch',
                'GITHUB_REF': 'refs/heads/main', 'GITHUB_SHA': source}
    require(all(os.environ.get(key) == value for key, value in expected.items()), 'Owner main Web preview dispatch required')
    require(re.fullmatch(r'[0-9a-f]{40}', source), 'Invalid Web source')
    require(not output.exists(), 'Site output must be fresh')
    result = subprocess.run(['git', '-c', 'core.hooksPath=/dev/null', 'ls-tree', '-rz', source, '--', 'web'],
                            cwd=ROOT, capture_output=True)
    require(result.returncode == 0 and len(result.stdout) <= 1024 * 1024, 'Committed Web inventory is unavailable or too large')
    inventory = {}
    for record in filter(None, result.stdout.decode('utf-8').split('\0')):
        identity, relative = record.split('\t', 1)
        mode, kind, blob = identity.split(' ')
        require(kind == 'blob', 'Unexpected Web object')
        destination = regular_web_entry(mode, relative)
        require(destination not in inventory and len(inventory) < 2048, 'Duplicate or excessive Web inventory')
        inventory[destination] = blob
    require({'index.html', 'watch/index.html', 'companion/index.html'} <= set(inventory), 'Watch/companion/top-level Web entry missing')
    staging = ROOT / 'web-preview-source'
    require(not staging.exists(), 'Web source staging must be fresh')
    staging.mkdir()
    hashes, total = {}, 0
    for destination, blob in sorted(inventory.items()):
        result = subprocess.run(['git', '-c', 'core.hooksPath=/dev/null', 'cat-file', 'blob', blob], cwd=ROOT, capture_output=True)
        require(result.returncode == 0 and len(result.stdout) <= 8 * 1024 * 1024, 'Web asset is unavailable or too large')
        total += len(result.stdout)
        require(total <= 50 * 1024 * 1024, 'Static Web site exceeds its transfer bound')
        target = staging / destination
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(result.stdout)
        hashes[destination] = hashlib.sha256(result.stdout).hexdigest()
    toolchain = json.loads((ROOT / '.ci/preview/web-toolchain.json').read_text(encoding='utf-8'))
    require(toolchain.get('schema_version') == 1 and toolchain.get('watch_project') == 'watch' and
            toolchain.get('watch_output') == 'watch/dist' and toolchain.get('watch_base') == '/MeloX-Watch/watch/', 'Unreviewed Web build paths')
    for executable, version in [('node', toolchain['node']), ('npm', toolchain['npm'])]:
        actual = subprocess.run([executable, '--version'], capture_output=True, text=True, timeout=15)
        require(actual.returncode == 0 and actual.stdout.strip().removeprefix('v') == version, 'Pinned Web toolchain mismatch')
    require({'watch/package.json', 'watch/package-lock.json'} <= set(hashes), 'Locked Watch frontend is missing')
    watch = staging / 'watch'
    print('Installing locked frontend dependencies without lifecycle scripts.', flush=True)
    npm_step(['npm', 'ci', '--ignore-scripts', '--no-audit', '--no-fund', '--include=dev'], watch, 300)
    print('Building the reviewed Watch frontend on the read-only preparation runner.', flush=True)
    npm_step(['npm', '--ignore-scripts', 'run', 'build'], watch, 120)
    require(all(hashlib.sha256((staging / name).read_bytes()).hexdigest() == digest for name, digest in hashes.items()),
            'Frontend build changed a frozen source input')
    output.mkdir(parents=True)
    static = staging / 'static-output'
    static.mkdir()
    for name in hashes:
        if name.startswith('watch/'):
            continue
        target = static / name
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(staging / name, target)
    output_hashes, static_bytes = copy_static(static, output)
    watch_hashes, watch_bytes = copy_static(watch / 'dist', output, 'watch')
    require('watch/index.html' in watch_hashes and 'index.html' in output_hashes and 'companion/index.html' in output_hashes,
            'Built Watch/static companion/root entry is missing')
    output_hashes = combined_outputs(output_hashes, watch_hashes, static_bytes, watch_bytes)
    receipt = {'schema_version': 1, 'kind': 'browser-ui-preview', 'source_sha': source,
               'run_id': int(os.environ['GITHUB_RUN_ID']), 'run_attempt': int(os.environ['GITHUB_RUN_ATTEMPT']),
               'source_files': hashes, 'files': output_hashes, 'bytes': static_bytes + watch_bytes,
               'toolchain': toolchain, 'native_device_acceptance': 'NOT_GRANTED'}
    receipt_path = output / 'web-preview-provenance.json'
    require(not receipt_path.exists(), 'Site provenance filename is reserved')
    receipt_path.write_text(json.dumps(receipt, indent=2) + '\n', encoding='utf-8')
    print('Built Web preview sealed; Android compilation and device acceptance were not performed.')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--source-sha', required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    prepare(args.source_sha, args.output)
