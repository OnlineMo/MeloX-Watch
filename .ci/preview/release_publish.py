"""Publish two original ARM Release previews; never build, sign or replace published bytes."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import sys
import urllib.parse

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts/ci'))
from artifact_io import GitHub, fetch_artifact
from apk_verify import build_tools, certificate, inspect_apk
from candidate import import_snapshot, validate_snapshot
from ci_common import expected_identity, no_signing_secrets, properties, require, sha256, write_checksums, write_json
from package_contract import exact_data, native_abis
from release import push_new_tag, verify_existing_assets
from release_protection_client import ProtectionClient, protection_error_details
import release_build as build

ABIS = ('arm64-v8a', 'armeabi-v7a')
PREVIEW_VERSION = '0.0.3'
TAG = 'preview-' + PREVIEW_VERSION
VERIFIED_FILES = {'preview-manifest.json', 'snapshot.bundle', 'snapshot-manifest.json', 'debug-evidence.json', 'SHA256SUMS'} | {
    'MeloX-Watch-' + abi + '.apk' for abi in ABIS}

def context():
    build.context()
    no_signing_secrets()

def get_artifact(client, artifact_id, name, job, destination, allowed, producing_attempt=None):
    attempt = int(os.environ['GITHUB_RUN_ATTEMPT']) if producing_attempt is None else producing_attempt
    return fetch_artifact(client, artifact_id,
        run_id=int(os.environ['GITHUB_RUN_ID']), attempt=attempt,
        source_sha=os.environ['GITHUB_SHA'], workflow_path='.github/workflows/release-preview.yml',
        event='workflow_dispatch', branch='main', job=job, name=name,
        destination=destination, allowed=allowed)

def snapshot(directory):
    descriptor = json.loads((directory/'snapshot-manifest.json').read_text(encoding='utf-8'))
    require(descriptor['source_sha'] == os.environ['GITHUB_SHA'] and
        descriptor.get('release_source_sha') == descriptor['source_sha'], 'Preview snapshot source changed')
    require(descriptor['version']['versionName'] == PREVIEW_VERSION, 'Wrong Release preview version')
    import_snapshot(directory, descriptor)
    validate_snapshot(descriptor)
    evidence_file = directory/'debug-evidence.json'
    require(sha256(evidence_file) == descriptor['debug_evidence_sha256'], 'Preview snapshot Debug evidence hash differs')
    evidence = build.validate_debug_evidence(json.loads(evidence_file.read_text(encoding='utf-8')),
        descriptor['release_source_sha'])
    require(evidence['source_sha'] == descriptor.get('debug_source_sha') and
        evidence['build_sha'] == descriptor.get('debug_build_sha'), 'Preview snapshot original Debug source differs')
    return descriptor

def public_name(abi):
    return 'MeloX-Watch-' + abi + '.apk'

def verify(snapshot_id):
    context()
    client = GitHub()
    protection_client = ProtectionClient(client)
    source = os.environ['GITHUB_SHA']
    require(client.get('/git/ref/heads/main')['object']['sha'] == source, 'Preview source is no longer main')
    protection = protection_client.verify(source, TAG)
    run, attempt = int(os.environ['GITHUB_RUN_ID']), int(os.environ['GITHUB_RUN_ATTEMPT'])
    snapshot_dir = ROOT/'preview-snapshot'
    snapshot_provenance = get_artifact(client, snapshot_id, f'snapshot-preview-{run}-{attempt}',
        'prepare-preview', snapshot_dir, build.SNAPSHOT_FILES)
    descriptor = snapshot(snapshot_dir)
    evidence_raw = (snapshot_dir/'debug-evidence.json').read_bytes()
    evidence = json.loads(evidence_raw)
    output = ROOT/'verified-preview'
    require(not output.exists(), 'Verified preview already exists; recover its original bytes')
    output.mkdir()
    tools = build_tools(properties(ROOT/'.ci/toolchain.properties'))
    pin = json.loads((ROOT/'.ci/signing-certificates.json').read_text(encoding='utf-8'))['release']
    entries = []
    for abi in ABIS:
        artifact_id = build.resolve_artifact(client, 'signed', abi)
        directory = ROOT/('preview-signed-' + abi)
        provenance = get_artifact(client, artifact_id, f'signed-preview-{abi}-{run}-{attempt}',
            'sign-' + abi, directory, build.PACKAGE_FILES(abi))
        manifest_raw = (directory/'build-manifest.json').read_bytes()
        manifest = json.loads(manifest_raw)
        build.validate_build_manifest(manifest, abi, descriptor, signing='stable')
        require((directory/'debug-evidence.json').read_bytes() == evidence_raw and
            exact_data(manifest['debug_evidence'], evidence),
            'ARM outputs do not share the same original Debug evidence')
        apk = directory/manifest['apk']['file']
        require(sha256(apk) == manifest['apk']['sha256'] and apk.stat().st_size == manifest['apk']['bytes'],
            'Signed Release preview bytes changed')
        inspect_apk(apk, tools, expected_identity('release', descriptor['version']))
        actual_certificate = certificate(apk, tools, pin)
        require(native_abis(apk) == [abi], 'Preview contains an unexpected native ABI')
        build.verify_elf_16k(apk, abi)
        require(manifest['apk']['certificate_sha256'] == actual_certificate,
            'Signed preview certificate differs from its manifest')
        target = output/public_name(abi)
        shutil.copyfile(apk, target)
        entries.append({'abi': abi, 'file': target.name, 'sha256': sha256(target), 'bytes': target.stat().st_size,
            'certificate_sha256': actual_certificate, 'unsigned_sha256': manifest['apk']['unsigned_sha256'],
            'signed_manifest_sha256': hashlib.sha256(manifest_raw).hexdigest(), 'artifact': provenance})
    for name in ('snapshot.bundle', 'snapshot-manifest.json', 'debug-evidence.json'):
        shutil.copyfile(snapshot_dir/name, output/name)
    manifest = {'schema_version': 1, 'kind': 'verified-arm-release-preview', 'repository': 'OnlineMo/MeloX-Watch',
        'source_sha': source, 'release_source_sha': source, 'snapshot_sha': descriptor['snapshot_sha'],
        'debug_source_sha': evidence['source_sha'], 'debug_build_sha': evidence['build_sha'],
        'debug_run_id': evidence['run_id'], 'debug_run_attempt': evidence['run_attempt'],
        'release_input_equivalence': evidence['release_input_equivalence'], 'version': descriptor['version'],
        'tag': TAG, 'run_id': run, 'run_attempt': attempt, 'snapshot_artifact': snapshot_provenance,
        'snapshot_manifest_sha256': sha256(output/'snapshot-manifest.json'),
        'snapshot_bundle_sha256': sha256(output/'snapshot.bundle'),
        'debug_evidence_sha256': hashlib.sha256(evidence_raw).hexdigest(), 'debug_evidence': evidence,
        'packages': entries, 'protections': protection, 'device_acceptance': False, 'formal_release_approval': False}
    write_json(output/'preview-manifest.json', manifest)
    write_checksums(output)
    print(json.dumps({'status': 'RELEASE_PREVIEW_ORIGINALS_VERIFIED', 'tag': TAG,
        'source': source, 'snapshot': descriptor['snapshot_sha'],
        'packages': [{k: p[k] for k in ('abi', 'file', 'bytes', 'sha256')} for p in entries]}))

def read_verified(directory, producing_attempt):
    manifest = json.loads((directory/'preview-manifest.json').read_text(encoding='utf-8'))
    expected = {'schema_version': 1, 'kind': 'verified-arm-release-preview', 'repository': 'OnlineMo/MeloX-Watch',
        'source_sha': os.environ['GITHUB_SHA'], 'release_source_sha': os.environ['GITHUB_SHA'],
        'tag': TAG, 'run_id': int(os.environ['GITHUB_RUN_ID']),
        'run_attempt': producing_attempt, 'device_acceptance': False, 'formal_release_approval': False}
    for key, value in expected.items():
        require(type(manifest.get(key)) is type(value) and manifest[key] == value, 'Verified preview identity differs: ' + key)
    require(manifest['version']['versionName'] == PREVIEW_VERSION and [p['abi'] for p in manifest['packages']] == list(ABIS),
        'Verified preview package set differs')
    for name, field in (('snapshot.bundle', 'snapshot_bundle_sha256'),
                        ('snapshot-manifest.json', 'snapshot_manifest_sha256'),
                        ('debug-evidence.json', 'debug_evidence_sha256')):
        require(sha256(directory/name) == manifest[field], 'Verified preview input hash changed')
    descriptor = snapshot(directory)
    require(descriptor['snapshot_sha'] == manifest['snapshot_sha'] and descriptor['version'] == manifest['version'],
        'Verified preview snapshot differs')
    evidence = json.loads((directory/'debug-evidence.json').read_text(encoding='utf-8'))
    require(exact_data(manifest.get('debug_evidence'), evidence) and
        exact_data({key: manifest.get('debug_' + key) for key in ('source_sha', 'build_sha', 'run_id', 'run_attempt')},
                   {key: evidence[key] for key in ('source_sha', 'build_sha', 'run_id', 'run_attempt')}) and
        exact_data(manifest.get('release_input_equivalence'), evidence['release_input_equivalence']),
        'Verified preview original Debug provenance differs')
    tools = build_tools(properties(ROOT/'.ci/toolchain.properties'))
    pin = json.loads((ROOT/'.ci/signing-certificates.json').read_text(encoding='utf-8'))['release']
    for entry in manifest['packages']:
        require(entry['file'] == public_name(entry['abi']), 'Unexpected public APK filename')
        apk = directory/entry['file']
        require(sha256(apk) == entry['sha256'] and apk.stat().st_size == entry['bytes'], 'Verified APK bytes changed')
        inspect_apk(apk, tools, expected_identity('release', manifest['version']))
        require(native_abis(apk) == [entry['abi']], 'Verified APK ABI changed')
        build.verify_elf_16k(apk, entry['abi'])
        require(certificate(apk, tools, pin) == entry['certificate_sha256'], 'Verified APK certificate changed')
    return manifest

def body(manifest):
    source, build_sha = manifest['release_source_sha'], manifest['snapshot_sha']
    evidence, proof = manifest['debug_evidence'], manifest['release_input_equivalence']
    lines = ['[下载 ARM64 APK](https://github.com/OnlineMo/MeloX-Watch/releases/download/'+TAG+'/'+public_name(ABIS[0])+') · '
             '[下载 ARMv7 APK](https://github.com/OnlineMo/MeloX-Watch/releases/download/'+TAG+'/'+public_name(ABIS[1])+') · '
             '[在线 UI 预览](https://onlinemo.github.io/MeloX-Watch/)', '',
        'Release 构建预览，使用正式包名和 Release 证书；关闭调试，启用 R8 与资源压缩。ARM64 对应 arm64-v8a，ARMv7 对应 armeabi-v7a。', '',
        '恢复参考界面的深色卡片与红色菜单图标，移除常驻亮描边；首屏右滑增加任务后台回退；补齐小窗播放器封面和封面刷新范围持久化。', '',
        '真实手表测试安排在交付后。完整需求验收、十倍性能目标及第一正式版批准尚未完成。手机 APK 不在本预览发布集合中。', '',
        f'Release 来源 `{source}`；版本快照 `{build_sha}`；运行 `{manifest["run_id"]}/{manifest["run_attempt"]}`。', '',
        f'复用的原始 Debug 来源 `{evidence["source_sha"]}`；构建 `{evidence["build_sha"]}`；'
        f'运行 `{evidence["run_id"]}/{evidence["run_attempt"]}`。原始 APK、完整 TestResult 与 JUnit 归档保持其原始来源绑定。', '',
        f'来源间验证了 {proof["intervening_commit_count"]} 个提交、{proof["edge_count"]} 条父边；'
        f'只含已审预览工具、独立 Release 工作流或记录变更。Git 等价证明 SHA256 `{proof["edge_sha256"]}`。', '',
        f'Release 工作流原始 SHA256 `{proof["release_workflow"]["original_sha256"]}`；'
        f'当前及提案 SHA256 `{proof["release_workflow"]["current_sha256"]}`；'
        f'已审策略 SHA256 `{proof["release_workflow"]["policy_sha256"]}`。', '',
        f'Debug 签名归档 `{evidence["signed_artifact"]["id"]}`，SHA256 `{evidence["signed_artifact"]["sha256"]}`；'
        f'未签名归档 `{evidence["unsigned_artifact"]["id"]}`，SHA256 `{evidence["unsigned_artifact"]["sha256"]}`。', '']
    for entry in manifest['packages']:
        lines.append(f'- `{entry["file"]}`：{entry["bytes"]} B，SHA256 `{entry["sha256"]}`。')
    return '\n'.join(lines)

def publish(artifact_id):
    context()
    client = GitHub()
    protection_client = ProtectionClient(client)
    run, attempt = int(os.environ['GITHUB_RUN_ID']), int(os.environ['GITHUB_RUN_ATTEMPT'])
    original = client.get('/actions/artifacts/'+str(artifact_id))
    match = re.fullmatch(r'verified-preview-' + str(run) + r'-([1-9][0-9]*)', original.get('name', ''))
    require(original.get('id') == artifact_id and original.get('expired') is False and match is not None,
        'Publication requires an original verified artifact from this same run')
    producing_attempt = int(match.group(1))
    require(1 <= producing_attempt <= attempt, 'Verified preview attempt is invalid')
    # An owner rerun of only this failed job retains the original successful verification output.
    directory = ROOT/'publication-preview'
    get_artifact(client, artifact_id, original['name'], 'verify-release', directory, VERIFIED_FILES, producing_attempt)
    manifest = read_verified(directory, producing_attempt)
    source = manifest['source_sha']
    require(client.get('/git/ref/heads/main')['object']['sha'] == source, 'Publication source is no longer main')
    protection_client.verify(source, TAG)
    tags = {t['name']: t['commit']['sha'] for t in client.pages('/tags')}
    if TAG in tags:
        require(tags[TAG] == manifest['snapshot_sha'], 'Existing preview tag has different bytes')
    else:
        push_new_tag(TAG, manifest['snapshot_sha'], client)
    releases = [r for r in client.pages('/releases') if r['tag_name'] == TAG]
    require(len(releases) <= 1, 'Duplicate Release preview')
    text = body(manifest)
    if releases:
        release = releases[0]
        require(release['prerelease'] is True, 'Existing Release preview type changed')
    else:
        require(client.get('/git/ref/heads/main')['object']['sha'] == source, 'Publication source changed')
        protection_client.verify(source, TAG)
        release = client.request('POST', '/repos/OnlineMo/MeloX-Watch/releases',
            {'tag_name': TAG, 'target_commitish': manifest['snapshot_sha'], 'name': 'MeloX Watch ' + PREVIEW_VERSION + ' · Release 预览',
             'draft': True, 'prerelease': True, 'body': text, 'make_latest': 'false'})
    files = {p['file']: directory/p['file'] for p in manifest['packages']}
    present = verify_existing_assets(client, release['id'], files)
    require(release['draft'] is True or present == set(files), 'Published preview bytes cannot be updated')
    for name, path in files.items():
        if name not in present:
            require(client.get('/git/ref/heads/main')['object']['sha'] == source, 'Publication source changed')
            protection_client.verify(source, TAG)
            client.request('POST', '/repos/OnlineMo/MeloX-Watch/releases/'+str(release['id'])+'/assets?name='+urllib.parse.quote(name, safe=''),
                path.read_bytes(), binary=True, upload=True)
    require(verify_existing_assets(client, release['id'], files) == set(files), 'Release preview assets are incomplete')
    if release['draft']:
        require(client.get('/git/ref/heads/main')['object']['sha'] == source, 'Publication source changed')
        protection_client.verify(source, TAG)
        client.request('PATCH', '/repos/OnlineMo/MeloX-Watch/releases/'+str(release['id']),
            {'draft': False, 'prerelease': True, 'body': text, 'make_latest': 'false'})
    final = client.get('/releases/'+str(release['id']))
    require(final['draft'] is False and final['prerelease'] is True and final['tag_name'] == TAG, 'Release preview was not published')
    require(verify_existing_assets(client, final['id'], files) == set(files), 'Published preview hashes differ')
    require(client.get('/git/ref/heads/main')['object']['sha'] == source, 'Publication source changed after the write')
    protection_client.verify(source, TAG)
    write_json(ROOT/'release-preview-publication.json', {'tag': TAG, 'release_id': final['id'],
        'source_sha': source, 'release_source_sha': source, 'snapshot_sha': manifest['snapshot_sha'],
        **{key: manifest[key] for key in ('debug_source_sha', 'debug_build_sha', 'debug_run_id', 'debug_run_attempt',
            'debug_evidence_sha256', 'release_input_equivalence')}, 'packages': manifest['packages'], 'public': True})
    print(json.dumps({'status': 'RELEASE_PREVIEW_PUBLISHED', 'tag': TAG, 'release_id': final['id']}))

if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    sub = parser.add_subparsers(dest='command', required=True)
    sub.add_parser('verify').add_argument('--snapshot-artifact-id', type=int, required=True)
    sub.add_parser('publish').add_argument('--artifact-id', type=int, required=True)
    args = parser.parse_args()
    try:
        verify(args.snapshot_artifact_id) if args.command == 'verify' else publish(args.artifact_id)
    except Exception as error:
        print(json.dumps({'status': 'RELEASE_PREVIEW_STOPPED', 'error': type(error).__name__,
            **protection_error_details(error), 'automatic_write_retry': False}))
        raise SystemExit(1) from None
