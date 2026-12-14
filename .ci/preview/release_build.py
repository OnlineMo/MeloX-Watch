"""Owner-only ARM Release preview; compile and signing run on separate cloud runners."""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import struct
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts/ci'))
from apk_licenses import verify_license_assets
from apk_verify import build_tools, certificate, inspect_apk, require_unsigned
from artifact_io import GitHub, fetch_artifact, validate_run, verify_checksums
from candidate import SOURCE_FINGERPRINTS, import_snapshot, release_history, validate_snapshot
from ci_common import (OWNER, OWNER_EMAIL, OWNER_ID, REPOSITORY, SHA_PATTERN, cloud_only,
                       expected_identity, git, no_signing_secrets, properties, require,
                       run_tool, sha256, write_checksums, write_json)
from package_contract import git_bytes, input_hashes, native_abis, project_plan
from release_protection_client import ProtectionClient, protection_error_details
from release_debug_evidence import validate_debug_evidence, verify_debug_evidence
from version_policy import next_release

WORKFLOW_PATH = '.github/workflows/release-preview.yml'
WORKFLOW_NAME = 'Owner Release preview'
ABIS = ('arm64-v8a', 'armeabi-v7a')
PREVIEW_VERSION = '0.0.2'
HASH = re.compile(r'[0-9a-f]{64}')
SNAPSHOT_FILES = {'snapshot.bundle', 'snapshot-manifest.json', 'debug-evidence.json', 'SHA256SUMS'}


def PACKAGE_FILES(abi):
    require(abi in ABIS, 'Only the two declared ARM ABIs may be previewed')
    return {f'watch-release-{abi}.apk', 'build-manifest.json', 'debug-evidence.json', 'SHA256SUMS'}


def context(*, signing=False):
    cloud_only()
    expected = {'GITHUB_REPOSITORY': REPOSITORY, 'GITHUB_REPOSITORY_OWNER': OWNER,
                'GITHUB_REPOSITORY_OWNER_ID': str(OWNER_ID), 'GITHUB_ACTOR': OWNER,
                'GITHUB_ACTOR_ID': str(OWNER_ID), 'GITHUB_TRIGGERING_ACTOR': OWNER,
                'GITHUB_WORKFLOW': WORKFLOW_NAME, 'GITHUB_EVENT_NAME': 'workflow_dispatch',
                'GITHUB_REF': 'refs/heads/main'}
    require(all(os.environ.get(key) == value for key, value in expected.items()),
            'Only the owner-dispatched main Release preview workflow is authorized')
    require(SHA_PATTERN.fullmatch(os.environ.get('GITHUB_SHA', '')), 'Invalid preview source SHA')
    require(git('rev-parse', 'HEAD') == os.environ['GITHUB_SHA'], 'Preview checkout differs from main source')
    for key in ('GITHUB_RUN_ID', 'GITHUB_RUN_ATTEMPT'):
        require(re.fullmatch(r'[1-9][0-9]*', os.environ.get(key, '')), 'Invalid preview run identity')
    if not signing:
        no_signing_secrets()


def run_identity(client):
    run_id, attempt = int(os.environ['GITHUB_RUN_ID']), int(os.environ['GITHUB_RUN_ATTEMPT'])
    run = client.get(f'/actions/runs/{run_id}/attempts/{attempt}')
    validate_run(run, attempt, os.environ['GITHUB_SHA'], WORKFLOW_PATH, 'workflow_dispatch', 'main')
    require(run.get('id') == run_id, 'Preview run ID differs')
    return run_id, attempt


def resolve_artifact(client, kind, abi=None):
    """Resolve one exact current-attempt artifact; matrix jobs need no shared output cell."""
    run_id, attempt = run_identity(client)
    require(kind in ('snapshot', 'unsigned', 'signed'), 'Unknown preview artifact kind')
    require((kind == 'snapshot' and abi is None) or (kind != 'snapshot' and abi in ABIS),
            'Preview artifact ABI differs')
    name = (f'snapshot-preview-{run_id}-{attempt}' if kind == 'snapshot' else
            f'{kind}-preview-{abi}-{run_id}-{attempt}')
    matches = [entry for entry in client.pages(f'/actions/runs/{run_id}/artifacts', 'artifacts')
               if entry.get('name') == name and not entry.get('expired')]
    require(len(matches) == 1 and type(matches[0].get('id')) is int and matches[0]['id'] > 0,
            'Expected one exact current-attempt preview artifact')
    return matches[0]['id']


def fetch_snapshot(client, artifact_id=None, *, checkout=False):
    run_id, attempt = run_identity(client)
    artifact_id = artifact_id or resolve_artifact(client, 'snapshot')
    destination = ROOT / 'snapshot-input'
    provenance = fetch_artifact(client, artifact_id, run_id=run_id, attempt=attempt,
        source_sha=os.environ['GITHUB_SHA'], workflow_path=WORKFLOW_PATH, event='workflow_dispatch', branch='main',
        job='prepare-preview', name=f'snapshot-preview-{run_id}-{attempt}', destination=destination,
        allowed=SNAPSHOT_FILES)
    descriptor = json.loads((destination / 'snapshot-manifest.json').read_text(encoding='utf-8'))
    require(descriptor.get('kind') == 'release-preview-snapshot' and
            descriptor.get('preview_version') == PREVIEW_VERSION and descriptor['source_sha'] == os.environ['GITHUB_SHA'] and
            descriptor.get('release_source_sha') == descriptor['source_sha'] and
            descriptor['run_id'] == run_id and descriptor['run_attempt'] == attempt,
            'Preview snapshot source, version or attempt differs')
    require(sha256(destination / 'debug-evidence.json') == descriptor['debug_evidence_sha256'],
            'Preview Debug evidence bytes differ')
    import_snapshot(destination, descriptor)
    evidence = validate_debug_evidence(json.loads((destination / 'debug-evidence.json').read_text(encoding='utf-8')),
                                       descriptor['release_source_sha'])
    require(evidence['source_sha'] == descriptor.get('debug_source_sha') and
            evidence['build_sha'] == descriptor.get('debug_build_sha'), 'Preview snapshot original Debug binding differs')
    if checkout:
        git('switch', '--detach', descriptor['snapshot_sha'])
    return descriptor, provenance


def prepare(version, debug_run_id, debug_attempt, debug_artifact_id=None):
    context()
    require(version == PREVIEW_VERSION, 'This authorization covers preview-0.0.2')
    client = GitHub()
    protection_client = ProtectionClient(client)
    run_id, attempt = run_identity(client)
    source = os.environ['GITHUB_SHA']
    require(client.get('/git/ref/heads/main')['object']['sha'] == source, 'main advanced after preview dispatch')
    # Reject missing promotion or protection evidence before spending either ARM compile budget.
    protection_client.verify(source, 'preview-' + version)
    require(git('rev-parse', '--is-shallow-repository') == 'false', 'Preview snapshot needs complete history')
    plan = project_plan(ROOT, source)
    evidence_dir = ROOT / 'preview-debug-input'
    evidence = verify_debug_evidence(source, debug_run_id, debug_attempt, evidence_dir, api=client)
    if debug_artifact_id is not None:
        require(evidence['signed_artifact']['id'] == debug_artifact_id, 'Selected Debug artifact differs')
    require(evidence['release_source_sha'] == source and evidence['test_scope'] == 'full-debug-once',
            'Release preview requires verified original Debug evidence for its release source')
    evidence_file = evidence_dir / 'debug-evidence.json'
    require(evidence_file.is_file(), 'Verified Debug evidence report is missing')
    history, tags = release_history(client)
    require('v' + version not in tags and all(entry['name'] != 'preview-' + version
            for entry in client.pages('/tags')), 'Preview tag already exists; retain its original bytes')
    count = int(git('rev-list', '--count', source))
    code = next_release(version, history, count, properties(ROOT / 'version.properties'))
    require(client.get('/git/ref/heads/main')['object']['sha'] == source, 'main advanced before snapshot preparation')
    git('switch', '--detach', source)
    (ROOT / 'version.properties').write_text(
        '# Candidate snapshot; never merge into development branches.\n'
        f'versionName={version}\nversionCode={code}\n', encoding='utf-8')
    git('add', '--', 'version.properties')
    identity = dict(os.environ, GIT_AUTHOR_NAME=OWNER, GIT_AUTHOR_EMAIL=OWNER_EMAIL,
                    GIT_COMMITTER_NAME=OWNER, GIT_COMMITTER_EMAIL=OWNER_EMAIL)
    git('-c', 'commit.gpgsign=false', 'commit', '-m', 'chore(release): v' + version, env=identity)
    descriptor = {'schema_version': 2, 'kind': 'release-preview-snapshot', 'repository': REPOSITORY,
                  'preview_version': version, 'source_sha': source, 'release_source_sha': source,
                  'debug_source_sha': evidence['source_sha'], 'debug_build_sha': evidence['build_sha'],
                  **plan, 'snapshot_sha': git('rev-parse', 'HEAD'),
                  'main_commit_count': count, 'previous_max_code': max((value for _, value in history), default=0),
                  'version': {'versionName': version, 'versionCode': str(code)}, 'prerelease': True,
                  'run_id': run_id, 'run_attempt': attempt, 'debug_evidence_sha256': sha256(evidence_file),
                  **{key: hashlib.sha256(git_bytes(ROOT, source, relative)).hexdigest()
                     for key, relative in SOURCE_FINGERPRINTS.items()}}
    validate_snapshot(descriptor)
    output = ROOT / 'snapshot-artifacts'
    output.mkdir()
    git('bundle', 'create', str(output / 'snapshot.bundle'), 'HEAD')
    write_json(output / 'snapshot-manifest.json', descriptor)
    shutil.copyfile(evidence_file, output / 'debug-evidence.json')
    write_checksums(output)
    emit(snapshot_sha=descriptor['snapshot_sha'], snapshot_path='snapshot-artifacts')


def validate_build_manifest(manifest, abi, snapshot_descriptor, signing='stable'):
    require(abi in ABIS and signing in ('unsigned', 'stable'), 'Invalid preview ABI or signing state')
    require(snapshot_descriptor.get('release_source_sha') == snapshot_descriptor['source_sha'],
            'Release preview snapshot source alias differs')
    expected = {'schema_version': 1, 'kind': 'release-preview-build', 'repository': REPOSITORY,
                'preview_version': PREVIEW_VERSION, 'mode': 'release', 'abi': abi, 'signing': signing,
                **{key: snapshot_descriptor[key] for key in ('source_sha', 'release_source_sha', 'debug_source_sha',
                    'debug_build_sha', 'snapshot_sha', 'version', 'run_id', 'run_attempt')},
                'debug_evidence_sha256': snapshot_descriptor['debug_evidence_sha256'], 'device_validation': 'NOT RUN'}
    require(all(type(manifest.get(key)) is type(value) and manifest[key] == value for key, value in expected.items()),
            'Release preview build provenance differs')
    evidence = manifest.get('debug_evidence')
    validate_debug_evidence(evidence, snapshot_descriptor['release_source_sha'])
    require(evidence['source_sha'] == snapshot_descriptor['debug_source_sha'] and
            evidence['build_sha'] == snapshot_descriptor['debug_build_sha'], 'Release preview original Debug binding differs')
    apk = manifest.get('apk')
    require(type(apk) is dict and apk.get('file') == f'watch-release-{abi}.apk' and apk.get('abis') == [abi] and
            all(type(apk.get(key)) is type(value) and apk[key] == value for key, value in
                expected_identity('release', snapshot_descriptor['version']).items()), 'Release preview APK identity differs')
    require(type(apk.get('sha256')) is str and HASH.fullmatch(apk['sha256']) and
            type(apk.get('bytes')) is int and 0 < apk['bytes'] <= 128 * 1024 * 1024 and
            apk.get('elf_16k') is True, 'Release preview APK hash, size or ELF alignment is missing')
    if signing == 'stable':
        require(all(type(apk.get(key)) is str and HASH.fullmatch(apk[key])
                    for key in ('certificate_sha256', 'unsigned_sha256')) and apk.get('zipalign_16k') is True,
                'Release preview stable signing or ZIP alignment is missing')
    for key in ('source_inputs', 'strict_inputs'):
        value = manifest.get(key)
        require(type(value) is dict and type(value.get('count')) is int and 0 < value['count'] <= 4096 and
                type(value.get('canonical_sha256')) is str and HASH.fullmatch(value['canonical_sha256']),
                'Release preview frozen input digest is invalid')
    require(type(manifest.get('r8_mapping_sha256')) is str and HASH.fullmatch(manifest['r8_mapping_sha256']),
            'Release preview R8 mapping evidence is missing')
    provenance_kinds = ('snapshot', 'unsigned') if signing == 'stable' else ('snapshot',)
    for kind in provenance_kinds:
        value = manifest.get(kind + '_artifact')
        name = (f'snapshot-preview-{manifest["run_id"]}-{manifest["run_attempt"]}' if kind == 'snapshot' else
                f'unsigned-preview-{abi}-{manifest["run_id"]}-{manifest["run_attempt"]}')
        require(type(value) is dict and set(value) == {'id', 'name', 'sha256', 'run_id', 'run_attempt'} and
                type(value.get('id')) is int and value['id'] > 0 and value.get('name') == name and
                value.get('run_id') == manifest['run_id'] and value.get('run_attempt') == manifest['run_attempt'] and
                type(value.get('sha256')) is str and HASH.fullmatch(value['sha256']),
                'Release preview original artifact provenance differs')


def verify_elf_16k(apk, abi):
    """Inspect bounded PT_LOAD headers instead of inferring ELF alignment from an ABI label."""
    import zipfile
    count = 0
    with zipfile.ZipFile(apk) as archive:
        libraries = [entry for entry in archive.infolist() if re.fullmatch(r'lib/[^/]+/[^/]+\.so', entry.filename)]
        require(0 < len(libraries) <= 256, 'Release preview native library inventory is invalid')
        for entry in libraries:
            require(entry.filename.split('/')[1] == abi and 0 < entry.file_size <= 64 * 1024 * 1024,
                    'Release preview native library ABI or size differs')
            with archive.open(entry) as stream:
                header = stream.read(64)
                elf_class = 2 if abi == 'arm64-v8a' else 1
                require(len(header) == 64 and header[:4] == b'\x7fELF' and header[4] == elf_class and header[5] == 1 and
                        struct.unpack_from('<H', header, 18)[0] == (183 if elf_class == 2 else 40),
                        'Release preview native ELF identity differs')
                offset = struct.unpack_from('<Q' if elf_class == 2 else '<I', header, 32 if elf_class == 2 else 28)[0]
                size, number = struct.unpack_from('<HH', header, 54 if elf_class == 2 else 42)
                require(size == (56 if elf_class == 2 else 32) and 0 < number <= 256 and
                        offset + size * number <= entry.file_size, 'Release preview ELF program headers are invalid')
                stream.seek(offset)
                program_headers = stream.read(size * number)
            loads = 0
            for index in range(number):
                item = program_headers[index * size:(index + 1) * size]
                if struct.unpack_from('<I', item)[0] != 1:
                    continue
                loads += 1
                file_offset, virtual = struct.unpack_from('<QQ' if elf_class == 2 else '<II', item, 8 if elf_class == 2 else 4)
                alignment = struct.unpack_from('<Q' if elf_class == 2 else '<I', item, 48 if elf_class == 2 else 28)[0]
                require(alignment >= 16384 and alignment & (alignment - 1) == 0 and
                        file_offset % 16384 == virtual % 16384, 'Release preview ELF PT_LOAD is not 16KiB aligned')
            require(loads > 0, 'Release preview ELF has no loadable segments')
            count += 1
    return count


def digest_inputs(values):
    encoded = json.dumps(values, sort_keys=True, separators=(',', ':'), allow_nan=False).encode()
    return {'count': len(values), 'canonical_sha256': hashlib.sha256(encoded).hexdigest()}


def compile_apk(abi, snapshot_artifact_id=None):
    context()
    require(abi in ABIS, 'Only declared ARM Release preview builds are allowed')
    client = GitHub()
    descriptor, provenance = fetch_snapshot(client, snapshot_artifact_id, checkout=True)
    from build import gradle_command, gradle_environment
    from build_process import run_gradle
    from package_build import source_hashes
    source_inputs, strict_inputs = source_hashes(ROOT), input_hashes(ROOT)
    require(not git('ls-files', '--others', '--exclude-standard', '--', 'android'), 'Untracked Android inputs are forbidden')
    tasks = [':app:lintWatchAndroidRelease', ':app:assembleWatchAndroidRelease']
    environment = gradle_environment(unsigned=True)
    environment['ORG_GRADLE_PROJECT_meloxReleaseAbi'] = abi
    environment['SOURCE_SHA'] = descriptor['source_sha']
    run_gradle(gradle_command(tasks) + ['--max-workers=1'], cwd=ROOT / 'android', env=environment,
               phase='preview-release-' + abi, build_sha=descriptor['snapshot_sha'])
    require(source_hashes(ROOT) == source_inputs and input_hashes(ROOT) == strict_inputs,
            'Release preview compilation changed frozen inputs')
    directory = ROOT / 'android/app/build/outputs/apk/watchAndroid/release'
    apks = list(directory.glob('*.apk'))
    require(len(apks) == 1 and apks[0].is_file() and not apks[0].is_symlink(), 'Expected one ARM Release preview APK')
    apk = apks[0]
    tools = build_tools(properties(ROOT / '.ci/toolchain.properties'))
    identity = inspect_apk(apk, tools, expected_identity('release', descriptor['version']))
    require_unsigned(apk, tools)
    require(native_abis(apk) == [abi], 'Release preview actual ABI inventory differs')
    verify_elf_16k(apk, abi)
    notices = verify_license_assets(apk)
    for relative, digest in notices['file_sha256'].items():
        require(hashlib.sha256(git_bytes(ROOT, descriptor['snapshot_sha'], 'android/app/src/main/' + relative)).hexdigest() == digest,
                'Release preview license differs from frozen source')
    mapping = ROOT / 'android/app/build/outputs/mapping/watchAndroidRelease/mapping.txt'
    # Optimized Compose mappings exceed 64MiB; retain a finite data-only record bound.
    require(mapping.is_file() and not mapping.is_symlink() and 0 < mapping.stat().st_size <= 256 * 1024 * 1024,
            'Release preview R8 mapping is missing or invalid')
    evidence_file = ROOT / 'snapshot-input/debug-evidence.json'
    manifest = {'schema_version': 1, 'kind': 'release-preview-build', 'repository': REPOSITORY,
                'preview_version': PREVIEW_VERSION, 'mode': 'release', 'abi': abi, 'signing': 'unsigned',
                **{key: descriptor[key] for key in ('source_sha', 'release_source_sha', 'debug_source_sha', 'debug_build_sha',
                    'snapshot_sha', 'version', 'run_id', 'run_attempt')},
                'snapshot_artifact': provenance, 'debug_evidence_sha256': sha256(evidence_file),
                'debug_evidence': json.loads(evidence_file.read_text(encoding='utf-8')),
                'source_inputs': digest_inputs(source_inputs), 'strict_inputs': digest_inputs(strict_inputs),
                'r8_mapping_sha256': sha256(mapping), 'tasks': tasks, 'device_validation': 'NOT RUN',
                'apk': {'file': f'watch-release-{abi}.apk', **identity, 'abis': [abi], 'sha256': sha256(apk),
                        'bytes': apk.stat().st_size, 'elf_16k': True}}
    validate_build_manifest(manifest, abi, descriptor, signing='unsigned')
    output = ROOT / 'unsigned-preview' / abi
    output.mkdir(parents=True)
    shutil.copyfile(apk, output / manifest['apk']['file'])
    shutil.copyfile(evidence_file, output / 'debug-evidence.json')
    write_json(output / 'build-manifest.json', manifest)
    write_checksums(output)
    emit(artifact_path='unsigned-preview/' + abi)


def verify_sign(abi, snapshot_artifact_id=None, unsigned_artifact_id=None):
    context()
    require(abi in ABIS, 'Unknown Release preview signing ABI')
    client = GitHub()
    descriptor, _ = fetch_snapshot(client, snapshot_artifact_id)
    artifact_id = unsigned_artifact_id or resolve_artifact(client, 'unsigned', abi)
    run_id, attempt = run_identity(client)
    destination = ROOT / 'signing-input'
    provenance = fetch_artifact(client, artifact_id, run_id=run_id, attempt=attempt,
        source_sha=descriptor['source_sha'], workflow_path=WORKFLOW_PATH, event='workflow_dispatch', branch='main',
        job='compile-' + abi, name=f'unsigned-preview-{abi}-{run_id}-{attempt}', destination=destination,
        allowed=PACKAGE_FILES(abi))
    manifest = json.loads((destination / 'build-manifest.json').read_text(encoding='utf-8'))
    validate_build_manifest(manifest, abi, descriptor, signing='unsigned')
    apk = destination / manifest['apk']['file']
    require(sha256(apk) == manifest['apk']['sha256'] and native_abis(apk) == [abi] and
            sha256(destination / 'debug-evidence.json') == descriptor['debug_evidence_sha256'] and
            manifest['debug_evidence'] == json.loads((destination / 'debug-evidence.json').read_text(encoding='utf-8')),
            'Release preview signing input bytes differ')
    tools = build_tools(properties(ROOT / '.ci/toolchain.properties'))
    inspect_apk(apk, tools, expected_identity('release', descriptor['version']))
    require_unsigned(apk, tools)
    verify_elf_16k(apk, abi)
    verify_license_assets(apk)
    write_json(ROOT / 'verified-signing-input.json', {'manifest': manifest, 'snapshot': descriptor,
                                                   'unsigned_artifact': provenance})
    emit(unsigned_artifact_id=artifact_id)


def sign_apk(abi):
    context(signing=True)
    require(abi in ABIS, 'Unknown Release preview signing ABI')
    verified = json.loads((ROOT / 'verified-signing-input.json').read_text(encoding='utf-8'))
    manifest, descriptor = verified['manifest'], verified['snapshot']
    validate_snapshot(descriptor)
    validate_build_manifest(manifest, abi, descriptor, signing='unsigned')
    verify_checksums(ROOT / 'signing-input')
    apk = ROOT / 'signing-input' / manifest['apk']['file']
    evidence_file = ROOT / 'signing-input/debug-evidence.json'
    require(sha256(apk) == manifest['apk']['sha256'] and
            sha256(evidence_file) == descriptor['debug_evidence_sha256'] and
            manifest['debug_evidence'] == json.loads(evidence_file.read_text(encoding='utf-8')),
            'Verified Release preview APK or Debug evidence changed')
    tools = build_tools(properties(ROOT / '.ci/toolchain.properties'))
    pin = json.loads((ROOT / '.ci/signing-certificates.json').read_text(encoding='utf-8'))['release']
    require(os.environ.get('SIGNING_KEY_B64') and os.environ.get('SIGNING_PASSWORD'), 'Release preview signing secrets missing')
    output = ROOT / 'signed-preview' / abi
    output.mkdir(parents=True)
    target = output / manifest['apk']['file']
    with tempfile.TemporaryDirectory(prefix='melox-sign-', dir=os.environ.get('RUNNER_TEMP')) as temporary:
        directory = Path(temporary)
        aligned = directory / manifest['apk']['file']
        run_tool([str(tools / 'zipalign'), '-P', '16', '-f', '4', str(apk), str(aligned)])
        keystore = directory / 'signing.p12'
        keystore.write_bytes(base64.b64decode(os.environ['SIGNING_KEY_B64'], validate=True))
        keystore.chmod(0o600)
        run_tool([str(tools / 'apksigner'), 'sign', '--ks', str(keystore), '--ks-type', 'PKCS12',
                  '--ks-key-alias', 'melox-release', '--ks-pass', 'env:SIGNING_PASSWORD',
                  '--key-pass', 'env:SIGNING_PASSWORD', '--v4-signing-enabled', 'false',
                  '--out', str(target), str(aligned)])
    digest = certificate(target, tools, pin)
    inspect_apk(target, tools, expected_identity('release', descriptor['version']))
    require(native_abis(target) == [abi], 'Release preview signing changed actual native ABIs')
    verify_elf_16k(target, abi)
    verify_license_assets(target)
    run_tool([str(tools / 'zipalign'), '-c', '-P', '16', '-v', '4', str(target)])
    manifest['signing'] = 'stable'
    manifest['unsigned_artifact'] = verified['unsigned_artifact']
    manifest['apk'].update(unsigned_sha256=manifest['apk']['sha256'], sha256=sha256(target),
                           bytes=target.stat().st_size, certificate_sha256=digest, zipalign_16k=True)
    validate_build_manifest(manifest, abi, descriptor)
    shutil.copyfile(ROOT / 'signing-input/debug-evidence.json', output / 'debug-evidence.json')
    write_json(output / 'build-manifest.json', manifest)
    write_checksums(output)
    require({path.name for path in output.iterdir()} == PACKAGE_FILES(abi), 'Unexpected signed preview files')
    emit(artifact_path='signed-preview/' + abi)


def emit(**values):
    if os.environ.get('GITHUB_OUTPUT'):
        with open(os.environ['GITHUB_OUTPUT'], 'a', encoding='utf-8') as stream:
            for key, value in values.items():
                stream.write(key.replace('_', '-') + '=' + str(value) + '\n')
    print(json.dumps(values, sort_keys=True))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('operation', choices=('prepare', 'compile', 'verify-sign', 'sign', 'resolve'))
    parser.add_argument('--version', default=PREVIEW_VERSION)
    parser.add_argument('--debug-run-id', type=int)
    parser.add_argument('--debug-attempt', type=int)
    parser.add_argument('--debug-artifact-id', type=int)
    parser.add_argument('--abi', choices=ABIS)
    parser.add_argument('--snapshot-artifact-id', type=int)
    parser.add_argument('--unsigned-artifact-id', type=int)
    parser.add_argument('--kind', choices=('snapshot', 'unsigned', 'signed'))
    args = parser.parse_args()
    if args.operation == 'prepare':
        require(args.debug_run_id and args.debug_attempt, 'Exact successful Debug run and attempt are required')
        prepare(args.version, args.debug_run_id, args.debug_attempt, args.debug_artifact_id)
    elif args.operation == 'compile':
        compile_apk(args.abi, args.snapshot_artifact_id)
    elif args.operation == 'verify-sign':
        verify_sign(args.abi, args.snapshot_artifact_id, args.unsigned_artifact_id)
    elif args.operation == 'sign':
        sign_apk(args.abi)
    else:
        context()
        emit(artifact_id=resolve_artifact(GitHub(), args.kind, args.abi))


if __name__ == '__main__':
    try:
        main()
    except Exception as error:
        # Parser and tools can carry local paths; publish only a fixed failure and exception class.
        print(json.dumps({'status': 'failed', 'error': 'release_preview_build_failed',
                          'type': type(error).__name__,
                          'build_error_code': ('R8_MAPPING_RECORD_INVALID' if
                              str(error) == 'Release preview R8 mapping is missing or invalid'
                              else 'BUILD_OPERATION_REJECTED'),
                          **protection_error_details(error)}))
        raise SystemExit(1) from None
