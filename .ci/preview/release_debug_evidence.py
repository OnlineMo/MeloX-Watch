"""Verify frozen-main Debug originals for Release preview reuse; never build or publish."""
import copy
import hashlib
import json
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts/ci'))
sys.path.insert(0, str(Path(__file__).resolve().parent))
from apk_licenses import require_license_evidence
from apk_verify import build_tools, certificate, inspect_apk, require_unsigned
from artifact_io import GitHub, MAX_ARCHIVE_BYTES, fetch_artifact, validate_run
from ci_common import (REPOSITORY, cloud_only, expected_identity, git, no_signing_secrets,
                       properties, require, sha256, write_json)
from package_build import source_hashes
from package_contract import (artifact_files, committed_hash, exact_data, input_hashes,
                              native_abis, project_plan, required_inputs, validate_artifacts)
from package_test_evidence import ARCHIVE_FILE, BINDING_KEYS, bounded_read, read_json, validate_archive
from publish import properties_from_source, select_watch

WORKFLOW_PATH = '.github/workflows/cloud-build.yml'
JOBS = ('preflight', 'android-compile', 'sign-debug', 'cloud-gate')
MAX_MANIFEST_BYTES = 4 * 1024 * 1024
MAX_REPORT_BYTES = 32 * 1024


class ReadOnlyEvidenceClient:
    """Reuse metadata GETs across the existing validators; expose no write operation."""
    def __init__(self, api):
        self.api = api
        self.metadata = {}
        self.collections = {}

    def get(self, route):
        require(re.fullmatch(r'/actions/(?:runs/[1-9]\d*(?:/attempts/[1-9]\d*)?|artifacts/[1-9]\d*)', route),
                'Unexpected Debug metadata route')
        if route not in self.metadata:
            self.metadata[route] = self.api.get(route)
        return copy.deepcopy(self.metadata[route])

    def pages(self, route, key=None):
        require(re.fullmatch(r'/actions/runs/[1-9]\d*/(?:artifacts|attempts/[1-9]\d*/jobs)', route) and
                key in ('artifacts', 'jobs'), 'Unexpected Debug collection route')
        binding = route, key
        if binding not in self.collections:
            self.collections[binding] = self.api.pages(route, key)
        return copy.deepcopy(self.collections[binding])

    def download(self, route):
        require(re.fullmatch(r'/repos/' + re.escape(REPOSITORY) + r'/actions/artifacts/[1-9]\d*/zip', route),
                'Unexpected Debug archive route')
        return self.api.download(route)


def successful_jobs(client, source, run_id, attempt):
    run = client.get(f'/actions/runs/{run_id}')
    require(type(run.get('id')) is int and run['id'] == run_id and
            type(run.get('run_attempt')) is int and run['run_attempt'] >= attempt and
            run.get('event') in ('push', 'workflow_dispatch'), 'Invalid Debug run selection')
    validate_run(run, run['run_attempt'], source, WORKFLOW_PATH, run['event'], 'main')
    accepted = client.get(f'/actions/runs/{run_id}/attempts/{attempt}')
    require(type(accepted.get('id')) is int and accepted['id'] == run_id and
            type(accepted.get('run_attempt')) is int and accepted['run_attempt'] == attempt and
            accepted.get('status') == 'completed' and accepted.get('event') == run['event'],
            'Debug attempt is not complete')
    validate_run(accepted, attempt, source, WORKFLOW_PATH, run['event'], 'main', require_success=True)
    jobs = client.pages(f'/actions/runs/{run_id}/attempts/{attempt}/jobs', 'jobs')
    require(type(jobs) is list and len(jobs) == len(JOBS), 'Debug attempt requires the four fixed jobs')
    result = []
    for name in JOBS:
        matching = [entry for entry in jobs if type(entry) is dict and entry.get('name') == name]
        require(len(matching) == 1, 'Required Debug job is missing or duplicate: ' + name)
        job = matching[0]
        require(type(job.get('id')) is int and job['id'] > 0 and job.get('status') == 'completed' and
                job.get('conclusion') == 'success' and type(job.get('run_id')) is int and job['run_id'] == run_id and
                job.get('head_sha') == source and type(job.get('run_attempt')) is int and job['run_attempt'] == attempt,
                'Required Debug job did not succeed for the exact attempt: ' + name)
        result.append({'id': job['id'], 'name': name, 'conclusion': 'success'})
    return run['event'], result


def selected_artifact(artifacts, name, source, run_id):
    require(type(artifacts) is list and len(artifacts) <= 10000, 'Debug artifact collection exceeds its bound')
    matching = [entry for entry in artifacts if type(entry) is dict and entry.get('name') == name]
    require(len(matching) == 1, 'Debug original archive is missing or duplicate')
    entry = matching[0]
    binding = entry.get('workflow_run')
    require(type(entry.get('id')) is int and entry['id'] > 0 and entry.get('expired') is False and
            type(entry.get('size_in_bytes')) is int and 0 < entry['size_in_bytes'] <= MAX_ARCHIVE_BYTES and
            type(binding) is dict and type(binding.get('id')) is int and binding['id'] == run_id and binding.get('head_sha') == source,
            'Debug original archive metadata differs')
    return entry['id']


def input_summary(value):
    require(type(value) is dict and 0 < len(value) <= 4096 and
            all(type(name) is str and type(digest) is str and re.fullmatch(r'[0-9a-f]{64}', digest)
                for name, digest in value.items()), 'Debug input hash inventory is invalid')
    canonical = json.dumps(value, sort_keys=True, separators=(',', ':'), allow_nan=False).encode('utf-8')
    return {'count': len(value), 'sha256': hashlib.sha256(canonical).hexdigest()}


def verify_debug_evidence(source_sha, run_id, attempt, destination, api=None):
    no_signing_secrets()
    if api is None:
        cloud_only()
    require(type(source_sha) is str and re.fullmatch(r'[0-9a-f]{40}', source_sha) and
            all(type(value) is int and 0 < value < 10 ** 20 for value in (run_id, attempt)),
            'Invalid frozen Debug selection')
    require(git('rev-parse', 'HEAD') == source_sha, 'Debug verification checkout must be the frozen main source')
    destination = Path(destination).absolute()
    require(destination != ROOT and destination.resolve().is_relative_to(ROOT.resolve()) and
            not destination.exists() and not destination.is_symlink() and
            not any(parent.is_symlink() for parent in destination.parents if parent.is_relative_to(ROOT)),
            'Debug verification destination must be fresh and inside the workspace')
    client = ReadOnlyEvidenceClient(GitHub() if api is None else api)
    event, jobs = successful_jobs(client, source_sha, run_id, attempt)
    artifacts = client.pages(f'/actions/runs/{run_id}/artifacts', 'artifacts')
    signed_id = selected_artifact(artifacts, f'watch-debug-{run_id}-{attempt}', source_sha, run_id)
    unsigned_id = selected_artifact(artifacts, f'unsigned-debug-{run_id}-{attempt}', source_sha, run_id)
    require(signed_id != unsigned_id, 'Debug original archive IDs must be distinct')

    # The original preview selector already checks Watch identity, its certificate and full Debug ZIP.
    signed_directory, unsigned_directory = destination / 'signed', destination / 'unsigned'
    selected, _ = select_watch(client, run_id, attempt, signed_id, signed_directory)
    require(selected['source_sha'] == source_sha and selected['build_sha'] == source_sha,
            'Selected Debug archive belongs to another frozen source')
    signed = read_json(bounded_read(signed_directory / 'build-manifest.json', MAX_MANIFEST_BYTES))
    plan, version = project_plan(ROOT, source_sha), properties_from_source(source_sha)
    unsigned_provenance = fetch_artifact(client, unsigned_id, run_id=run_id, attempt=attempt,
        source_sha=source_sha, workflow_path=WORKFLOW_PATH, event=event, branch='main',
        job='android-compile', name=f'unsigned-debug-{run_id}-{attempt}', destination=unsigned_directory,
        allowed=artifact_files('debug', plan), require_success=True)
    unsigned = read_json(bounded_read(unsigned_directory / 'build-manifest.json', MAX_MANIFEST_BYTES))
    expected_binding = {'repository': REPOSITORY, 'source_sha': source_sha, 'build_sha': source_sha,
                        'run_id': run_id, 'run_attempt': attempt, 'event': event, 'ref': 'refs/heads/main'}
    require(exact_data({key: signed.get(key) for key in BINDING_KEYS}, expected_binding) and
            exact_data({key: unsigned.get(key) for key in BINDING_KEYS}, expected_binding),
            'Debug originals use another source, branch or attempt')
    validate_artifacts(signed, 'debug', version, plan, signing='stable')
    validate_artifacts(unsigned, 'debug', version, plan, signing='unsigned')
    require(exact_data(signed.get('input_artifact'), unsigned_provenance), 'Debug signing input provenance differs')
    require(exact_data({key: value for key, value in signed.items() if key not in ('artifacts', 'input_artifact')},
                       {key: value for key, value in unsigned.items() if key != 'artifacts'}),
            'Debug signing changed the build or test evidence')
    test_summary = validate_archive(signed_directory / ARCHIVE_FILE, expected_binding, signed['debug_test_evidence'])
    validate_archive(unsigned_directory / ARCHIVE_FILE, expected_binding, test_summary)

    sources, strict = source_hashes(ROOT), input_hashes(ROOT)
    require(exact_data(signed.get('source_input_hashes'), sources) and
            exact_data(signed.get('strict_input_hashes'), strict) and
            all(name in strict for name in required_inputs(ROOT)), 'Debug original inputs differ from frozen main')
    for name, digest in strict.items():
        require(committed_hash(ROOT, 'android/' + name, source_sha) == digest, 'Debug strict input is not its frozen Git byte')
    toolchain = properties(ROOT / '.ci/toolchain.properties')
    require(exact_data(signed.get('toolchain'), toolchain) and signed.get('test_scope') == 'full-debug-once',
            'Debug toolchain or complete test scope differs')
    tools = build_tools(toolchain)
    pin = read_json(bounded_read(ROOT / '.ci/signing-certificates.json', 8192))['debug']
    roles = []
    for entry, original in zip(signed['artifacts'], unsigned['artifacts']):
        apk, original_apk = signed_directory / entry['file'], unsigned_directory / original['file']
        require(entry['unsigned_sha256'] == original['sha256'] == sha256(original_apk) and
                entry['sha256'] == sha256(apk) and entry['abis'] == original['abis'] == native_abis(original_apk),
                'Debug signed and unsigned APK binding differs')
        inspect_apk(original_apk, tools, expected_identity('debug', version, entry['role']))
        require_unsigned(original_apk, tools)
        require_license_evidence(original_apk, entry['role'], unsigned)
        if entry['role'] == 'phone':
            inspect_apk(apk, tools, expected_identity('debug', version, 'phone'))
            require(certificate(apk, tools, pin) == entry['certificate_sha256'] and native_abis(apk) == entry['abis'],
                    'Phone Debug signature or ABI inventory differs')
            require_license_evidence(apk, 'phone', signed)
        roles.append({'role': entry['role'], 'sha256': entry['sha256'], 'unsigned_sha256': entry['unsigned_sha256'],
                      'certificate_sha256': entry['certificate_sha256'], 'abis': entry['abis']})
    report = {'schema_version': 1, 'kind': 'release-preview-debug-evidence', 'source_sha': source_sha,
              'build_sha': source_sha, 'run_id': run_id, 'run_attempt': attempt, 'jobs': jobs,
              'signed_artifact': {'id': signed_id, 'name': f'watch-debug-{run_id}-{attempt}',
                                  'sha256': selected['archive_sha256'], 'run_id': run_id, 'run_attempt': attempt},
              'unsigned_artifact': unsigned_provenance, 'build_manifest_sha256': selected['build_manifest_sha256'],
              'unsigned_build_manifest_sha256': sha256(unsigned_directory / 'build-manifest.json'),
              'source_inputs': input_summary(sources), 'strict_inputs': input_summary(strict),
              'test_scope': 'full-debug-once', 'debug_test_evidence': test_summary, 'roles': roles,
              'optimized_release_device_acceptance': 'NOT_GRANTED'}
    require(len(json.dumps(report, sort_keys=True, allow_nan=False).encode('utf-8')) <= MAX_REPORT_BYTES,
            'Debug reuse report exceeds its bound')
    write_json(destination / 'debug-evidence.json', report)
    require((destination / 'debug-evidence.json').stat().st_size <= MAX_REPORT_BYTES, 'Debug reuse JSON exceeds its bound')
    return report
