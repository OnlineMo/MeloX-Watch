"""Verify frozen-main Debug originals for Release preview reuse; never build or publish."""
import copy
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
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
from package_contract import (DEPENDENCY_FILES, allowed_schema_paths, artifact_files, committed_hash, exact_data, input_hashes,
                              native_abis, project_plan, required_inputs, validate_artifacts)
from package_test_evidence import (ARCHIVE_FILE, BINDING_KEYS, bounded_read, read_json,
                                   validate_archive, validate_summary)
from publish import properties_from_source, select_watch

WORKFLOW_PATH = '.github/workflows/cloud-build.yml'
JOBS = ('preflight', 'android-compile', 'sign-debug', 'cloud-gate')
MAX_MANIFEST_BYTES = 4 * 1024 * 1024
MAX_REPORT_BYTES = 32 * 1024
MAX_EQUIVALENCE_COMMITS = 256
MAX_EQUIVALENCE_EDGES = 512
RELEASE_WORKFLOW = '.github/workflows/release-preview.yml'
RELEASE_PROPOSAL = '.ci/preview/proposals/release-preview.yml.txt'
RELEASE_POLICY = '.ci/preview/release_workflow_policy.py'
REUSE_PATHS = frozenset({
    '.ci/preview/release_debug_evidence.py',
    '.ci/preview/release_build.py',
    '.ci/preview/release_publish.py',
    '.ci/preview/release_workflow_policy.py',
    '.ci/preview/release_protection_client.py',
    '.ci/preview/test_release_debug_evidence.py',
    '.ci/preview/test_release_protection_client.py',
    '.ci/preview/proposals/release-preview.yml.txt',
    'docs/governance/TEST-PREVIEW-02.md',
    'docs/governance/TEST-PREVIEW-03.md',
    'docs/13-仓库状态.md',
})


def git_data(cwd, source, path):
    result = subprocess.run(['git', '--no-replace-objects', '-c', 'core.hooksPath=/dev/null',
        'show', source + ':' + path], cwd=cwd, capture_output=True)
    require(result.returncode == 0 and 0 < len(result.stdout) <= 1024 * 1024,
            'Preview workflow or policy Git data is missing or oversized')
    return result.stdout


def git_source_inputs(cwd, source):
    """Reproduce source_hashes from blobs, including when Android files are sparse."""
    result = subprocess.run(['git', '--no-replace-objects', '-c', 'core.hooksPath=/dev/null',
        'ls-tree', '-r', '-z', source], cwd=cwd, capture_output=True)
    require(result.returncode == 0 and len(result.stdout) <= 4 * 1024 * 1024,
            'Preview source Git inventory is unavailable or oversized')
    selected, schema_inputs = {}, None
    for row in filter(None, result.stdout.decode('utf-8', errors='strict').split('\0')):
        metadata, name = row.split('\t', 1)
        mode, kind, blob = metadata.split(' ')
        android = name.startswith('android/')
        policy = name.startswith('scripts/ci/') or name.startswith('.github/')
        fixed = name in ('version.properties', '.ci/toolchain.properties', '.ci/signing-certificates.json',
                         '.ci/upstream-lock.json')
        if not (android or policy or fixed):
            continue
        require(mode in ('100644', '100755') and kind == 'blob', 'Preview build inputs must be ordinary Git files')
        if android and name.removeprefix('android/') in DEPENDENCY_FILES:
            continue
        if name.startswith('android/app/schemas/'):
            if schema_inputs is None:
                schema_inputs = allowed_schema_paths(cwd, source)
            require(name.removeprefix('android/') in schema_inputs, 'Unregistered preview package schema input')
            continue
        require('/build/' not in name and '/.gradle/' not in name and name not in selected,
                'Generated or duplicate preview source input')
        selected[name] = blob
    require(0 < len(selected) <= 4096 and RELEASE_WORKFLOW in selected, 'Preview source input key set is incomplete')
    hashes = {}
    # One data-only Git process avoids thousands of process launches on each isolation runner.
    with subprocess.Popen(['git', '--no-replace-objects', '-c', 'core.hooksPath=/dev/null',
            'cat-file', '--batch'], cwd=cwd, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL) as process:
        try:
            for name, blob in sorted(selected.items()):
                process.stdin.write((blob + '\n').encode('ascii'))
                process.stdin.flush()
                header = process.stdout.readline(128).decode('ascii').rstrip('\n').split(' ')
                require(len(header) == 3 and header[:2] == [blob, 'blob'] and
                        re.fullmatch(r'0|[1-9]\d*', header[2]), 'Preview Git blob identity differs')
                size = int(header[2])
                require(size <= 256 * 1024 * 1024, 'Preview source input exceeds its bound')
                digest, remaining = hashlib.sha256(), size
                while remaining:
                    block = process.stdout.read(min(64 * 1024, remaining))
                    require(bool(block), 'Preview source Git blob is truncated')
                    digest.update(block)
                    remaining -= len(block)
                require(process.stdout.read(1) == b'\n', 'Preview Git blob boundary differs')
                hashes[name] = digest.hexdigest()
            process.stdin.close()
            require(process.wait(timeout=30) == 0, 'Preview Git blob reader failed')
        except BaseException:
            process.kill()
            process.wait(timeout=30)
            raise
    return hashes


def workflow_validator(cwd, release_source_sha):
    try:
        import yaml
    except ModuleNotFoundError:
        directory = (Path(os.environ['RUNNER_TEMP']) / 'ci-python' if os.environ.get('GITHUB_ACTIONS') == 'true'
                     else Path(cwd) / '.local/python')
        sys.path.insert(0, str(directory))
        import yaml
    raw = git_data(cwd, release_source_sha, RELEASE_POLICY)
    namespace = {'__name__': 'preview_committed_workflow_policy', '__file__': str(Path(cwd) / RELEASE_POLICY)}
    exec(compile(raw, RELEASE_POLICY, 'exec'), namespace)
    require(callable(namespace.get('validate')), 'Committed Release preview workflow policy is missing')

    def validate(source):
        workflow, proposal = git_data(cwd, source, RELEASE_WORKFLOW), git_data(cwd, source, RELEASE_PROPOSAL)
        require(workflow == proposal, 'Release preview workflow differs from its reviewed committed proposal')
        require(namespace['validate'](yaml.safe_load(workflow.decode('utf-8'))) is True,
                'Committed Release preview workflow policy rejected its proposal')
        return hashlib.sha256(workflow).hexdigest(), hashlib.sha256(proposal).hexdigest()
    return validate, hashlib.sha256(raw).hexdigest()


def validate_source_input_maps(original, current, proof):
    original_summary, current_summary = input_summary(original), input_summary(current)
    require(set(original) == set(current) and RELEASE_WORKFLOW in original and
            all(original[name] == current[name] for name in original if name != RELEASE_WORKFLOW),
            'Debug and Release source input key sets or another input differ')
    workflow = proof['release_workflow']
    require(original[RELEASE_WORKFLOW] == workflow['original_sha256'] and
            current[RELEASE_WORKFLOW] == workflow['current_sha256'] and
            exact_data(original_summary, proof['input_maps']['original']) and
            exact_data(current_summary, proof['input_maps']['current']), 'Preview source maps differ from their Git bytes')


def release_input_equivalence(debug_source_sha, release_source_sha, cwd=ROOT):
    """Inspect every history edge; an input change remains forbidden after a revert."""
    require(all(type(value) is str and re.fullmatch(r'[0-9a-f]{40}', value)
                for value in (debug_source_sha, release_source_sha)), 'Invalid preview equivalence sources')
    require(git('--no-replace-objects', 'rev-parse', '--is-shallow-repository', cwd=cwd) == 'false',
            'Preview equivalence requires complete history')
    for source in (debug_source_sha, release_source_sha):
        require(git('--no-replace-objects', 'cat-file', '-t', source, cwd=cwd) == 'commit',
                'Preview equivalence source must be a commit')
    require(git('--no-replace-objects', 'merge-base', '--all', debug_source_sha, release_source_sha,
                cwd=cwd) == debug_source_sha, 'Original Debug source is not a release source ancestor')
    validate_workflow, policy_hash = workflow_validator(cwd, release_source_sha)
    workflow_hash, proposal_hash = validate_workflow(release_source_sha)
    original_inputs, current_inputs = git_source_inputs(cwd, debug_source_sha), git_source_inputs(cwd, release_source_sha)
    original_workflow_hash = hashlib.sha256(git_data(cwd, debug_source_sha, RELEASE_WORKFLOW)).hexdigest()
    proposal_inputs = {**current_inputs, RELEASE_WORKFLOW: proposal_hash}
    workflow_proof = {'path': RELEASE_WORKFLOW, 'original_sha256': original_workflow_hash,
                      'current_sha256': workflow_hash, 'proposal_path': RELEASE_PROPOSAL,
                      'proposal_sha256': proposal_hash, 'policy_path': RELEASE_POLICY, 'policy_sha256': policy_hash}
    input_maps = {'original': input_summary(original_inputs), 'current': input_summary(current_inputs),
                  'proposal': input_summary(proposal_inputs)}
    validate_source_input_maps(original_inputs, current_inputs, {'release_workflow': workflow_proof, 'input_maps': input_maps})
    rows = [row.split(' ') for row in git('--no-replace-objects', 'rev-list', '--parents',
            debug_source_sha + '..' + release_source_sha, cwd=cwd).splitlines()]
    require(len(rows) <= MAX_EQUIVALENCE_COMMITS and
            all(all(re.fullmatch(r'[0-9a-f]{40}', value) for value in row) for row in rows),
            'Preview equivalence history exceeds its bound or has invalid commit identities')
    rows.sort(key=lambda row: row[0])
    commits = [row[0] for row in rows]
    require(len(commits) == len(set(commits)), 'Preview equivalence has duplicate commits')
    digest, changed, edge_count, reviewed_workflows = hashlib.sha256(), set(), 0, {release_source_sha}
    for row in rows:
        commit, parents = row[0], sorted(row[1:]) or [None]
        for parent in parents:
            edge_count += 1
            require(edge_count <= MAX_EQUIVALENCE_EDGES, 'Preview equivalence edge inventory exceeds its bound')
            revisions = ['--root', commit] if parent is None else [parent, commit]
            result = subprocess.run(['git', '--no-replace-objects', '-c', 'core.hooksPath=/dev/null',
                'diff-tree', '--no-commit-id', '--no-renames', '-r', '--name-only', '-z', *revisions],
                cwd=cwd, capture_output=True)
            require(result.returncode == 0 and len(result.stdout) <= 1024 * 1024 and
                    (not result.stdout or result.stdout.endswith(b'\0')), 'Preview history diff is unavailable or oversized')
            # Raw NUL paths preserve leading whitespace and both names of a rename.
            paths = sorted(set(result.stdout.decode('utf-8', errors='strict').split('\0')[:-1]))
            require(all(path in REUSE_PATHS or path == RELEASE_WORKFLOW for path in paths),
                    'Preview history changes an unreviewed release input')
            if RELEASE_WORKFLOW in paths and commit not in reviewed_workflows:
                validate_workflow(commit)
                reviewed_workflows.add(commit)
            changed.update(paths)
            edge = {'commit': commit, 'parent': parent, 'paths': paths}
            digest.update((json.dumps(edge, sort_keys=True, separators=(',', ':'), allow_nan=False) + '\n').encode('utf-8'))
    return {'schema_version': 1, 'kind': 'preview-release-input-equivalence',
            'debug_source_sha': debug_source_sha, 'release_source_sha': release_source_sha,
            'intervening_commit_count': len(commits), 'intervening_commits': commits,
            'edge_count': edge_count, 'changed_paths': sorted(changed), 'edge_sha256': digest.hexdigest(),
            'release_workflow': workflow_proof, 'input_maps': input_maps}


def validate_debug_evidence(report, release_source_sha, cwd=ROOT):
    """Recompute the proof without rebinding any field of the original Debug evidence."""
    require(type(report) is dict and type(report.get('schema_version')) is int and report['schema_version'] == 2 and
            report.get('kind') == 'release-preview-debug-evidence' and
            type(report.get('source_sha')) is str and re.fullmatch(r'[0-9a-f]{40}', report['source_sha']) and
            report.get('build_sha') == report['source_sha'] and report.get('release_source_sha') == release_source_sha and
            report.get('test_scope') == 'full-debug-once' and
            report.get('optimized_release_device_acceptance') == 'NOT_GRANTED', 'Release preview Debug binding differs')
    require(exact_data(report.get('release_input_equivalence'),
                       release_input_equivalence(report['source_sha'], release_source_sha, cwd)),
            'Release preview input equivalence proof differs from Git history')
    maps = report['release_input_equivalence']['input_maps']
    require(exact_data(report.get('source_inputs'), maps['original']) and
            exact_data(report.get('release_source_inputs'), maps['current']) and
            exact_data(report.get('proposal_source_inputs'), maps['proposal']), 'Release preview Debug input map binding differs')
    require(all(type(report.get(key)) is int and 0 < report[key] < 10 ** 20 for key in ('run_id', 'run_attempt')),
            'Original Debug run identity is invalid')
    summary = report.get('debug_test_evidence')
    require(type(summary) is dict and type(summary.get('binding')) is dict, 'Original Debug summary is missing')
    binding = {'repository': REPOSITORY, 'source_sha': report['source_sha'], 'build_sha': report['build_sha'],
               'run_id': report['run_id'], 'run_attempt': report['run_attempt'],
               'event': summary['binding'].get('event'), 'ref': 'refs/heads/main'}
    require(binding['event'] in ('push', 'workflow_dispatch'), 'Original Debug event differs')
    validate_summary(summary, binding)
    jobs = report.get('jobs')
    require(type(jobs) is list and len(jobs) == len(JOBS) and
            all(type(job) is dict and set(job) == {'id', 'name', 'conclusion'} and
                type(job['id']) is int and job['id'] > 0 and job['name'] == name and job['conclusion'] == 'success'
                for job, name in zip(jobs, JOBS)) and len({job['id'] for job in jobs}) == len(JOBS),
            'Original Debug successful job inventory differs')
    for kind, prefix in (('signed', 'watch'), ('unsigned', 'unsigned')):
        artifact = report.get(kind + '_artifact')
        require(type(artifact) is dict and set(artifact) == {'id', 'name', 'sha256', 'run_id', 'run_attempt'} and
                type(artifact.get('id')) is int and artifact['id'] > 0 and
                artifact.get('name') == f'{prefix}-debug-{report["run_id"]}-{report["run_attempt"]}' and
                exact_data({key: artifact.get(key) for key in ('run_id', 'run_attempt')},
                           {key: report[key] for key in ('run_id', 'run_attempt')}) and
                type(artifact.get('sha256')) is str and re.fullmatch(r'[0-9a-f]{64}', artifact['sha256']),
                'Original Debug artifact provenance differs')
    require(report['signed_artifact']['id'] != report['unsigned_artifact']['id'], 'Original Debug artifact IDs differ')
    require(len(json.dumps(report, sort_keys=True, allow_nan=False).encode('utf-8')) <= MAX_REPORT_BYTES,
            'Debug reuse report exceeds its bound')
    return report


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


def verify_debug_evidence(release_source_sha, run_id, attempt, destination, api=None):
    no_signing_secrets()
    if api is None:
        cloud_only()
    require(type(release_source_sha) is str and re.fullmatch(r'[0-9a-f]{40}', release_source_sha) and
            all(type(value) is int and 0 < value < 10 ** 20 for value in (run_id, attempt)),
            'Invalid frozen Debug selection')
    require(git('rev-parse', 'HEAD') == release_source_sha, 'Debug verification checkout must be the release main source')
    destination = Path(destination).absolute()
    require(destination != ROOT and destination.resolve().is_relative_to(ROOT.resolve()) and
            not destination.exists() and not destination.is_symlink() and
            not any(parent.is_symlink() for parent in destination.parents if parent.is_relative_to(ROOT)),
            'Debug verification destination must be fresh and inside the workspace')
    client = ReadOnlyEvidenceClient(GitHub() if api is None else api)
    accepted = client.get(f'/actions/runs/{run_id}/attempts/{attempt}')
    source_sha = accepted.get('head_sha')
    require(type(source_sha) is str and re.fullmatch(r'[0-9a-f]{40}', source_sha), 'Original Debug source is invalid')
    equivalence = release_input_equivalence(source_sha, release_source_sha)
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
    validate_source_input_maps(signed.get('source_input_hashes'), sources, equivalence)
    require(exact_data(signed.get('strict_input_hashes'), strict) and
            all(name in strict for name in required_inputs(ROOT)), 'Debug original inputs differ from release main')
    for name, digest in strict.items():
        require(committed_hash(ROOT, 'android/' + name, source_sha) == digest, 'Debug strict input is not its frozen Git byte')
        require(committed_hash(ROOT, 'android/' + name, release_source_sha) == digest,
                'Debug strict input differs from its release Git byte')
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
    report = {'schema_version': 2, 'kind': 'release-preview-debug-evidence', 'source_sha': source_sha,
              'build_sha': source_sha, 'run_id': run_id, 'run_attempt': attempt, 'jobs': jobs,
              'release_source_sha': release_source_sha, 'release_input_equivalence': equivalence,
              'signed_artifact': {'id': signed_id, 'name': f'watch-debug-{run_id}-{attempt}',
                                  'sha256': selected['archive_sha256'], 'run_id': run_id, 'run_attempt': attempt},
              'unsigned_artifact': unsigned_provenance, 'build_manifest_sha256': selected['build_manifest_sha256'],
              'unsigned_build_manifest_sha256': sha256(unsigned_directory / 'build-manifest.json'),
              'source_inputs': input_summary(signed['source_input_hashes']),
              'release_source_inputs': input_summary(sources),
              'proposal_source_inputs': equivalence['input_maps']['proposal'], 'strict_inputs': input_summary(strict),
              'test_scope': 'full-debug-once', 'debug_test_evidence': test_summary, 'roles': roles,
              'optimized_release_device_acceptance': 'NOT_GRANTED'}
    require(len(json.dumps(report, sort_keys=True, allow_nan=False).encode('utf-8')) <= MAX_REPORT_BYTES,
            'Debug reuse report exceeds its bound')
    write_json(destination / 'debug-evidence.json', report)
    require((destination / 'debug-evidence.json').stat().st_size <= MAX_REPORT_BYTES, 'Debug reuse JSON exceeds its bound')
    return report
