"""Cost-bounded paired APK builds; input acquisition compiles without running application tests."""
import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time

from apk_verify import build_tools, certificate, inspect_apk, inspect_test_apk, require_unsigned
from apk_licenses import verify_license_assets
from build_process import BuildLimits
from ci_common import ROOT, cloud_only, expected_identity, no_signing_secrets, properties, require, run_tool, sha256, write_checksums, write_json
from package_contract import (DEPENDENCY_FILES, ROLES, SPECS, allowed_schema_paths, artifact_layout, committed_hash, exact_data, input_hashes,
                              native_abis, project_plan, required_inputs, room_declarations, safe_path, validate_artifacts)

# These are hard admissions, not predictions that a build fits. They lower the old 2700/5400 budgets.
NORMAL_SECONDS = 1200
SINGLE_DEBUG_GRAPH_SECONDS = 1500
COLLECTION_SECONDS = 1800
CANDIDATE_SECONDS = 2400
SESSION_FILE = 'android/build/ci-package-session.json'
REQUEST_FILE = '.ci/dependency-migration-request.json'


def session_seconds(mode, *, collection, lint_first):
    if collection:
        return COLLECTION_SECONDS
    if mode == 'debug' and not lint_first:
        # The shared graph gates full Test work on lint, then gates cold APK assembly on both Test roots.
        return SINGLE_DEBUG_GRAPH_SECONDS
    return NORMAL_SECONDS if mode == 'debug' else CANDIDATE_SECONDS


def debug_gradle_heap(root, *, ordinary_debug=False):
    """Admit bounded daemon tiers from complete fresh host measurements."""
    from probe_ci_resources import result_base
    process = None
    try:
        process = subprocess.Popen([sys.executable, str(Path(root) / 'scripts/ci/probe_ci_resources.py'),
                                    '--worker-limit', '2'], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        if process.wait(timeout=3) != 0:
            return '2g', 'probe-failed'
        # The unchanged helper has no descendants and emits at most 4096 bytes. Waiting
        # first makes pipe-filling output hit the same deadline instead of buffering it.
        raw = process.stdout.read(4097)
    except subprocess.TimeoutExpired:
        return '2g', 'probe-timeout'
    except OSError:
        return '2g', 'probe-unavailable'
    finally:
        if process is not None:
            try:
                if process.poll() is None:
                    process.kill()
                process.wait(timeout=0.3)
            except (OSError, subprocess.TimeoutExpired):
                raise ValueError('Owned CI heap resource probe cleanup failed') from None
            finally:
                if process.stdout is not None:
                    try:
                        process.stdout.close()
                    except OSError:
                        raise ValueError('Owned CI heap resource probe pipe cleanup failed') from None
    try:
        require(type(raw) is bytes and 0 < len(raw) <= 4096,
                'Heap resource snapshot exceeds its bound')
        def unique_fields(pairs):
            require(len(dict(pairs)) == len(pairs), 'Heap resource snapshot repeats a field')
            return dict(pairs)
        snapshot = json.loads(raw.decode('utf-8'), object_pairs_hook=unique_fields)
        require(type(snapshot) is dict and set(snapshot) == set(result_base(2)),
                'Heap resource snapshot schema differs')
        for key, value in snapshot.items():
            if key in ('measurement_complete', 'cgroup_namespace_initial_verified'):
                require(type(value) is bool or key == 'cgroup_namespace_initial_verified' and value is None,
                        'Heap resource snapshot boolean differs')
            elif key in ('effective_cpu_count', 'cgroup_quota_cpu_count'):
                require(value is None or type(value) in (int, float) and math.isfinite(value) and 0 <= value <= 262144,
                        'Heap resource snapshot CPU differs')
            elif key == 'measurement_status':
                require(value in ('ok', 'worker_limit', 'low_resources', 'invalid_arguments', 'unsupported_platform',
                                  'read_unavailable', 'input_too_large', 'invalid_measurement', 'cgroup_conflict',
                                  'cgroup_mapping_unavailable', 'hidden_cgroup_ancestors', 'probe_timeout',
                                  'internal_error', 'unknown'), 'Heap resource snapshot status differs')
            elif key == 'cgroup_version':
                require(value in ('v1', 'v2', 'none', 'unknown'), 'Heap resource snapshot cgroup differs')
            elif key.endswith('_status'):
                require(value in ('finite', 'unlimited', 'none', 'unknown'), 'Heap resource snapshot constraint differs')
            else:
                require(value is None or type(value) is int and 0 <= value <= 2 ** 63 - 1,
                        'Heap resource snapshot integer differs')
                if key.endswith('_ancestor_count') or key == 'cgroup_memory_limit_sample_count':
                    require(type(value) is int and value <= 32, 'Heap resource snapshot count differs')
        require(type(snapshot['schema_version']) is int and snapshot['schema_version'] == 1 and
                type(snapshot['worker_limit']) is int and snapshot['worker_limit'] == 2 and
                type(snapshot['max_parallel_forks']) is int and snapshot['max_parallel_forks'] in (1, 2),
                'Heap resource snapshot binding differs')
        cpu = snapshot['effective_cpu_count']
        total = snapshot['effective_memory_total_bytes']
        available = snapshot['effective_memory_available_bytes']
        if snapshot['measurement_complete'] is not True or snapshot['cgroup_namespace_initial_verified'] is not True or \
                snapshot['measurement_status'] != 'ok' or cpu is None or total is None or available is None or \
                any(snapshot[key] is None for key in ('logical_cpu_count', 'affinity_cpu_count',
                    'physical_memory_total_bytes', 'physical_memory_available_bytes')) or \
                snapshot['cgroup_version'] == 'unknown' or any(snapshot[key] == 'unknown' for key in
                    ('cgroup_cpu_quota_status', 'cgroup_cpuset_status', 'cgroup_memory_status')):
            return '2g', 'probe-incomplete'
        require(0 < cpu <= snapshot['affinity_cpu_count'] <= snapshot['logical_cpu_count'] <= 262144 and
                0 < total <= snapshot['physical_memory_total_bytes'] and
                available <= min(total, snapshot['physical_memory_available_bytes']) and
                snapshot['physical_memory_available_bytes'] <= snapshot['physical_memory_total_bytes'],
                'Heap resource snapshot host facts conflict')
        for key in ('cgroup_quota_cpu_count', 'cgroup_cpuset_cpu_count'):
            require(snapshot[key] is None or cpu <= snapshot[key], 'Heap resource snapshot CPU constraints conflict')
        require(snapshot['cgroup_memory_limit_bytes'] is None or total <= snapshot['cgroup_memory_limit_bytes'],
                'Heap resource snapshot memory limit conflicts')
        require(snapshot['cgroup_memory_available_bytes'] is None or available <= snapshot['cgroup_memory_available_bytes'],
                'Heap resource snapshot available memory conflicts')
        if ordinary_debug and cpu >= 2 and total >= 12 * 1024 ** 3 and available >= 10 * 1024 ** 3:
            return '4g', 'measured-debug-large-host'
        if cpu >= 2 and total >= 12 * 1024 ** 3 and available >= 8 * 1024 ** 3:
            return '3g', 'measured-large-host'
        return '2g', 'insufficient-resources'
    except (ValueError, TypeError, UnicodeError, OverflowError, RecursionError):
        return '2g', 'invalid-snapshot'


def source_hashes(root):
    result = subprocess.run(['git', '-c', 'core.hooksPath=/dev/null', 'ls-tree', '-r', '-z', 'HEAD'],
                            cwd=root, capture_output=True)
    require(result.returncode == 0, 'Package source inventory cannot be read')
    names = result.stdout.decode('utf-8').split('\0')
    result = {}
    schema_inputs = None
    for row in filter(None, names):
        metadata, name = row.split('\t', 1)
        mode, kind, expected_blob = metadata.split(' ')
        android = name.startswith('android/')
        policy = name.startswith('scripts/ci/') or name.startswith('.github/')
        fixed = name in ('version.properties', '.ci/toolchain.properties', '.ci/signing-certificates.json',
                         '.ci/upstream-lock.json')
        if not (android or policy or fixed):
            continue
        require(mode in ('100644', '100755') and kind == 'blob', 'Build inputs must be ordinary Git files')
        if android and name.removeprefix('android/') in DEPENDENCY_FILES:
            continue
        if name.startswith('android/app/schemas/'):
            if schema_inputs is None:
                schema_inputs = allowed_schema_paths(root)
            require(name.removeprefix('android/') in schema_inputs, 'Unregistered package schema input')
            continue
        require('/build/' not in name and '/.gradle/' not in name, 'Generated files cannot be committed build inputs')
        path = safe_path(root, name, file=True)
        before = path.stat()
        require(before.st_size <= 256 * 1024 * 1024, 'A committed package input exceeds its bound')
        blob = hashlib.sha1(b'blob ' + str(before.st_size).encode() + b'\0')
        data_hash = hashlib.sha256()
        count = 0
        with path.open('rb') as stream:
            while block := stream.read(64 * 1024):
                count += len(block)
                require(count <= before.st_size, 'A source input grew while hashing')
                blob.update(block)
                data_hash.update(block)
        after = safe_path(root, name, file=True).stat()
        require(count == before.st_size and (before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns) ==
                (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns) and blob.hexdigest() == expected_blob,
                'Package input changed or differs from its exact Git bytes')
        result[name] = data_hash.hexdigest()
    require(0 < len(result) <= 4096, 'Package source input inventory is empty or too large')
    return result


def context(root, mode):
    cloud_only()
    no_signing_secrets()
    require(mode in ('debug', 'candidate'), 'Paired builds require Debug or the single compile-candidate producer')
    event = os.environ.get('GITHUB_EVENT_NAME')
    require(event != 'pull_request' or mode == 'debug', 'PRs may build temporary Debug packages only')
    if mode != 'debug':
        from ci_common import trusted_context
        trusted_context('Owner release')
        require(os.environ.get('CANDIDATE_OPERATION') == 'prepare-candidate', 'Optimized packages require candidate preparation')
    for key in ('GITHUB_RUN_ID', 'GITHUB_RUN_ATTEMPT'):
        require(re.fullmatch(r'[1-9][0-9]{0,19}', os.environ.get(key, '')), 'Invalid package run identity')
    result = subprocess.run(['git', 'rev-parse', 'HEAD'], cwd=root, capture_output=True, text=True)
    require(result.returncode == 0 and re.fullmatch(r'[0-9a-f]{40}', result.stdout.strip()), 'Invalid package build revision')
    build = result.stdout.strip()
    source = os.environ.get('SOURCE_SHA', build)
    require(re.fullmatch(r'[0-9a-f]{40}', source), 'Invalid package source revision')
    return {'source_sha': source, 'build_sha': build, 'run_id': int(os.environ['GITHUB_RUN_ID']),
            'run_attempt': int(os.environ['GITHUB_RUN_ATTEMPT']), 'repository': os.environ['GITHUB_REPOSITORY'],
            'event': event, 'ref': os.environ['GITHUB_REF']}


def write_state(root, state):
    target = safe_path(root, SESSION_FILE)
    target.parent.mkdir(parents=True, exist_ok=True)
    safe_path(root, SESSION_FILE)
    write_json(target, state)
    digest = sha256(safe_path(root, SESSION_FILE, file=True))
    if os.environ.get('GITHUB_OUTPUT'):
        with open(os.environ['GITHUB_OUTPUT'], 'a', encoding='utf-8') as out:
            out.write('session-sha256=' + digest + '\n')
    return digest


def start(mode, root=ROOT, legacy=None, *, lint_first=False):
    started = time.monotonic()
    require(type(lint_first) is bool and (not lint_first or mode == 'debug'),
            'Lint-first admission requires a normal Debug session')
    binding = context(root, mode)
    plan = project_plan(root, binding['build_sha'])
    declarations = room_declarations(root, binding['build_sha'])
    require(plan['application_roles'] == list(ROLES), 'Both packages must exist before a multi-package build')
    path = safe_path(root, SESSION_FILE)
    require(not path.exists(), 'Package session must start in a fresh runner')
    request = safe_path(root, REQUEST_FILE)
    collection = request.exists() or request.is_symlink()
    require(not lint_first or not collection, 'Lint-first admission cannot collect unreviewed inputs')
    if collection:
        require(mode == 'debug', 'Trusted builds cannot collect unreviewed inputs')
        from package_migration import admit
        admission = admit(root, binding, plan)
    else:
        admission = None
        inputs = input_hashes(root)
        missing = [name for name in required_inputs(root) if name not in inputs]
        require(not missing, 'Strict package inputs are missing; use an explicit owner acquisition request')
        for name, digest in inputs.items():
            require(committed_hash(root, 'android/' + name, binding['build_sha']) == digest,
                    'Normal dependency/schema inputs must match their frozen commit')
    if legacy is not None:
        legacy.check(require_android=True, release_snapshot=mode != 'debug', unit_checks=False)
    limit = session_seconds(mode, collection=collection, lint_first=lint_first)
    state = {'schema_version': 1, 'mode': mode, 'lint_first': lint_first, 'binding': binding, 'plan': plan,
             'room_declarations': declarations,
             'version': properties(Path(root) / 'version.properties'), 'toolchain': properties(Path(root) / '.ci/toolchain.properties'),
             'source_input_hashes': source_hashes(root), 'input_hashes': input_hashes(root),
             'started_monotonic_seconds': started, 'deadline_monotonic_seconds': started + limit,
             'overall_limit_seconds': limit, 'collection': admission, 'completed': [], 'status': 'active'}
    state['single_debug_graph'] = mode == 'debug' and admission is None and not lint_first
    state['debug_output_hashes'] = None
    state['candidate_release_output_hashes'] = None
    state['debug_test_evidence'] = None
    require(time.monotonic() < state['deadline_monotonic_seconds'], 'Package admission exhausted its cost budget')
    digest = write_state(root, state)
    if os.environ.get('GITHUB_OUTPUT'):
        with open(os.environ['GITHUB_OUTPUT'], 'a', encoding='utf-8') as out:
            out.write('input-collection=' + str(collection).lower() + '\n')
    return state, digest


def load_state(root, digest):
    require(type(digest) is str and re.fullmatch(r'[0-9a-f]{64}', digest), 'Package session hash is required')
    path = safe_path(root, SESSION_FILE, file=True)
    require(path.stat().st_size <= 4 * 1024 * 1024 and sha256(path) == digest, 'Package session changed')
    state = json.loads(path.read_text(encoding='utf-8'))
    require(type(state.get('schema_version')) is int and state['schema_version'] == 1 and
            state.get('status') == 'active', 'Package session is inactive')
    require(type(state.get('lint_first')) is bool and
            (not state['lint_first'] or state['mode'] == 'debug' and state['collection'] is None),
            'Package lint-first admission is invalid')
    require(type(state.get('single_debug_graph')) is bool and state['single_debug_graph'] ==
            (state['mode'] == 'debug' and state['collection'] is None and not state['lint_first']),
            'Package single-graph admission is invalid')
    require(exact_data(state['binding'], context(root, state['mode'])) and
            exact_data(state['plan'], project_plan(root, state['binding']['build_sha'])),
            'Package stage uses a different source or run')
    require(exact_data(state['room_declarations'], room_declarations(root, state['binding']['build_sha'])),
            'Package Room declaration binding changed')
    require(state['source_input_hashes'] == source_hashes(root), 'Package source inputs changed between stages')
    expected_limit = session_seconds(state['mode'], collection=state['collection'] is not None,
                                     lint_first=state['lint_first'])
    require(type(state['overall_limit_seconds']) is int and state['overall_limit_seconds'] == expected_limit,
            'Package cost admission is invalid')
    require(type(state['started_monotonic_seconds']) in (int, float) and
            type(state['deadline_monotonic_seconds']) in (int, float) and
            math.isfinite(state['started_monotonic_seconds']) and math.isfinite(state['deadline_monotonic_seconds']) and
            state['deadline_monotonic_seconds'] == state['started_monotonic_seconds'] + state['overall_limit_seconds'] and
            time.monotonic() < state['deadline_monotonic_seconds'], 'Package overall cost deadline expired')
    return state


def stage_order(state):
    require(state['mode'] in ('debug', 'candidate'), 'Paired optimized builds require one compile-candidate producer')
    lint_first = state.get('lint_first', False)
    require(type(lint_first) is bool and (not lint_first or state['mode'] == 'debug' and state['collection'] is None),
            'Package lint-first admission is invalid')
    if state['collection'] is not None:
        return ['acquire', 'strict-inputs', 'seal']
    if lint_first:
        return ['lint', 'test-debug', 'assemble', 'seal']
    return ['test-debug', 'lint-build', 'seal']


def run_stage(stage, digest, root=ROOT, legacy=None):
    if legacy is None:
        import build as legacy
    state = load_state(root, digest)
    order = stage_order(state)
    require(state['completed'] == order[:len(state['completed'])] and
            len(state['completed']) < len(order) and stage == order[len(state['completed'])],
            'Package stages cannot be skipped, repeated or reordered')
    before = input_hashes(root)
    require(before == state['input_hashes'], 'Package dependency/schema inputs changed between stages')
    try:
        execute_stage(root, state, stage, before, legacy)
        require(time.monotonic() < state['deadline_monotonic_seconds'], 'Package overall cost deadline expired')
    except Exception as failure:
        state['status'] = 'failed'
        state['failed_stage'] = stage
        if state['collection'] is not None:
            try:
                from package_migration import record_failure
                record_failure(root, state, stage, failure)
            except Exception:
                # Evidence preservation is secondary to the original failure/timeout.
                pass
        try:
            write_state(root, state)
        except Exception:
            pass
        raise
    state['input_hashes'] = input_hashes(root)
    state['completed'].append(stage)
    if stage == 'seal':
        state['status'] = 'generated-unreviewed' if state['collection'] is not None else 'completed'
    result = write_state(root, state)
    if state['collection'] is not None and stage == 'seal':
        raise ValueError('PACKAGE_INPUT_REPORT_ONLY_REJECTION: independently review original inputs, remove the request, then build strictly')
    return result


def execute_stage(root, state, stage, before, legacy):
    if stage == 'acquire':
        from package_migration import acquire
        acquire(root, state, legacy)
    elif stage == 'strict-inputs':
        from package_migration import strict_inputs
        strict_inputs(root, state, legacy)
    elif stage in ('lint', 'test-debug', 'assemble', 'lint-build'):
        from package_test_evidence import begin as begin_debug, collect as collect_debug, validate_archive as validate_debug, REPORT as DEBUG_REPORT, ARCHIVE_FILE
        if stage in ('lint', 'assemble'):
            require(state['mode'] == 'debug' and state['collection'] is None and state['lint_first'] is True,
                    'Separated lint and assembly require the admitted lint-first Debug session')
        if stage == 'test-debug':
            begin_debug(root)
        elif stage in ('assemble', 'lint-build'):
            validate_debug(safe_path(root, DEBUG_REPORT + '/' + ARCHIVE_FILE, file=True), state['binding'], state['debug_test_evidence'])
        if stage == 'lint-build' and state['single_debug_graph']:
            require(state['debug_output_hashes'] is not None and
                    debug_output_hashes(root, state['plan']) == state['debug_output_hashes'],
                    'Single-graph Debug outputs changed before their stage receipt')
            require(source_hashes(root) == state['source_input_hashes'], 'Package build changed its frozen source')
            require(input_hashes(root) == before, 'Normal package build changed strict dependency/schema bytes')
            return
        if stage == 'lint':
            tasks = tasks_debug_lint(state['plan'])
        elif stage == 'test-debug':
            tasks = tasks_debug_tests(state['plan'])
            if state['single_debug_graph']:
                tasks += tasks_outputs(state)
        elif stage == 'assemble':
            tasks = tasks_debug_assemble(state['plan'])
        else:
            tasks = tasks_outputs(state)
            if state['mode'] == 'candidate':
                from package_contract import tasks_for
                tasks = tasks_for('release', state['plan'], tests=False)
        environment = legacy.gradle_environment(unsigned=state['binding']['event'] != 'pull_request' or state['collection'] is not None)
        for name in ('CI_DEPENDENCY_PACKAGE_REQUEST_SHA256', 'CI_DEPENDENCY_PACKAGE_VARIANTS', 'CI_PACKAGE_FRESH_ROOM_SCHEMA', 'CI_PACKAGE_DEBUG_BINDING', 'CI_PACKAGE_SINGLE_DEBUG_GRAPH', 'ORG_GRADLE_PROJECT_meloxCandidateReleaseSplits'):
            environment.pop(name, None)
        if stage == 'test-debug':
            environment['CI_PACKAGE_DEBUG_BINDING'] = json.dumps(state['binding'], sort_keys=True, separators=(',', ':'), allow_nan=False)
            if state['single_debug_graph']:
                environment['CI_PACKAGE_SINGLE_DEBUG_GRAPH'] = 'true'
        command = legacy.gradle_command(tasks)
        base_command_length = len(command)
        candidate_parallel = False
        if (stage == 'test-debug' and state['single_debug_graph']) or (
                state['mode'] == 'candidate' and stage in ('test-debug', 'lint-build')):
            heap, reason = debug_gradle_heap(root, ordinary_debug=state['mode'] == 'debug')
            # The verified large-host tier has room for the existing two-worker limit.
            # Unknown or constrained hosts retain serial optimized work.
            candidate_parallel = state['mode'] == 'candidate' and (heap, reason) == ('3g', 'measured-large-host')
            heap_report = {'schema_version': 1, 'heap': heap, 'reason': reason}
            if heap == '4g':
                heap_report['metaspace'] = '1g'
            print('MELOX_CI_GRADLE_HEAP ' + json.dumps(heap_report, sort_keys=True, separators=(',', ':')))
            if heap == '4g':
                # This ordinary Debug tier bounds metaspace separately; candidate resources stay unchanged.
                command += ['-Dorg.gradle.jvmargs=-Xmx4g -XX:MaxMetaspaceSize=1g -Dfile.encoding=UTF-8',
                            '-Dkotlin.daemon.jvm.options=-Xmx2g']
            elif heap == '3g':
                # Keep Kotlin's inherited 2 GiB limit while admitting the bounded Gradle heap independently per stage.
                command += ['-Dorg.gradle.jvmargs=-Xmx3g -Dfile.encoding=UTF-8',
                            '-Dkotlin.daemon.jvm.options=-Xmx2g']
        # Honor main's committed serial-project setting for the contention trial;
        # task workers and the Test task's measured forks keep their existing limits.
        main_push = state['binding']['event'] == 'push' and state['binding']['ref'] == 'refs/heads/main'
        if state['mode'] == 'debug' and state['collection'] is None and not main_push:
            command.append('--parallel')
        elif candidate_parallel:
            command += ['--parallel', '--max-workers=2']
        if state['mode'] == 'candidate' and stage == 'lint-build':
            # Release splits share one optimized graph; Diagnostic keeps its original singleton ABI invocation.
            if not candidate_parallel:
                command.append('--max-workers=1')
            command.append('-PmeloxCandidateReleaseSplits=true')
        if stage == 'test-debug':
            # Keep independent application scopes in one invocation; its failure still gates later stages.
            command.append('--continue')
        run_options = {}
        if stage == 'test-debug' and state['single_debug_graph']:
            run_options['limits'] = BuildLimits(phase_seconds=SINGLE_DEBUG_GRAPH_SECONDS)
        try:
            legacy.run_gradle(command, cwd=Path(root) / 'android', env=environment,
                              phase='package-release' if state['mode'] == 'candidate' and stage == 'lint-build' else 'package-' + stage,
                              build_sha=state['binding']['build_sha'],
                              total_deadline=state['deadline_monotonic_seconds'],
                              overall_limit_seconds=state['overall_limit_seconds'], **run_options)
            if state['mode'] == 'candidate' and stage == 'lint-build':
                require(source_hashes(root) == state['source_input_hashes'], 'Release build changed its frozen source')
                require(input_hashes(root) == before, 'Release build changed strict dependency/schema bytes')
                state['candidate_release_output_hashes'] = release_output_hashes(root, state['plan'])
                from package_contract import tasks_for
                diagnostic = legacy.gradle_command(tasks_for('diagnostic', state['plan'], tests=False))
                diagnostic += [option for option in command[base_command_length:]
                               if option != '-PmeloxCandidateReleaseSplits=true']
                diagnostic.append('-PmeloxCandidateReleaseSplits=false')
                legacy.run_gradle(diagnostic, cwd=Path(root) / 'android', env=environment,
                                  phase='package-diagnostic', build_sha=state['binding']['build_sha'],
                                  total_deadline=state['deadline_monotonic_seconds'],
                                  overall_limit_seconds=state['overall_limit_seconds'])
                require(release_output_hashes(root, state['plan']) == state['candidate_release_output_hashes'],
                        'Diagnostic build changed the original Release outputs')
        except Exception:
            if stage == 'test-debug' and state['single_debug_graph']:
                try:
                    # Preserve already successful Test originals if later lint/output work fails.
                    state['debug_test_evidence'] = collect_debug(root, state['binding'])
                except Exception:
                    pass
            raise
        require(source_hashes(root) == state['source_input_hashes'], 'Package build changed its frozen source')
        if stage == 'test-debug':
            state['debug_test_evidence'] = collect_debug(root, state['binding'])
            if state['single_debug_graph']:
                state['debug_output_hashes'] = debug_output_hashes(root, state['plan'])
        require(input_hashes(root) == before, 'Normal package build changed strict dependency/schema bytes')
    else:
        if state['collection'] is not None:
            from package_migration import seal
            seal(root, state)
        else:
            export(root, state)


def debug_output_hashes(root, plan):
    result = {}
    for role in plan['application_roles']:
        spec = SPECS[role]
        directory = safe_path(root, 'android/' + spec['module'] + '/build/outputs/apk/' + spec['flavor'] + '/debug')
        apks = list(directory.glob('*.apk'))
        require(len(apks) == 1, 'Single-graph Debug requires one APK per role')
        lint = safe_path(root, 'android/' + spec['module'] + '/build/reports/lint-results-' + spec['flavor'] + 'Debug.xml', file=True)
        apk = safe_path(root, apks[0].relative_to(root).as_posix(), file=True)
        for path in (apk, lint):
            require(0 < path.stat().st_size <= 256 * 1024 * 1024, 'Single-graph Debug output exceeds its bound')
            result[path.relative_to(root).as_posix()] = sha256(path)
    return result


def package_outputs(root, mode, plan):
    """Match actual APK ABI inventory to the exact layout; names never establish an ABI."""
    result = {}
    for role in plan['application_roles']:
        spec = SPECS[role]
        kinds = ['application'] + (['instrumentation'] if mode == 'diagnostic' and role in plan['instrumentation_roles'] else [])
        for kind in kinds:
            relative = ('android/' + spec['module'] + '/build/outputs/apk/' +
                        ('androidTest/' + spec['flavor'] + '/diagnostic' if kind == 'instrumentation'
                         else spec['flavor'] + '/' + mode))
            directory = safe_path(root, relative)
            apks = [safe_path(root, path.relative_to(root).as_posix(), file=True) for path in directory.glob('*.apk')]
            layouts = [entry for entry in artifact_layout(mode, plan) if entry['role'] == role and entry['kind'] == kind]
            require(len(apks) == len(layouts), 'APK output inventory differs from its declared role and kind')
            for apk in apks:
                require(0 < apk.stat().st_size <= 256 * 1024 * 1024, 'APK output exceeds its bound')
                if mode == 'release' and role == 'watch':
                    abis = native_abis(apk)
                    matches = [entry for entry in layouts if abis == [entry['variant']]]
                    require(len(matches) == 1, 'Release Watch output must contain one declared ARM ABI')
                    layout = matches[0]
                else:
                    layout = layouts[0]
                require(layout['file'] not in result, 'Duplicate APK output variant')
                result[layout['file']] = apk
    require(set(result) == {entry['file'] for entry in artifact_layout(mode, plan)}, 'Required APK output variant is missing')
    return result


def release_output_hashes(root, plan):
    outputs = list(package_outputs(root, 'release', plan).values())
    for role in plan['application_roles']:
        spec = SPECS[role]
        outputs.append(safe_path(root, 'android/' + spec['module'] + '/build/reports/lint-results-' +
                                 spec['flavor'] + 'Release.xml', file=True))
    return {path.relative_to(root).as_posix(): sha256(path) for path in outputs}


def tasks_debug_tests(plan):
    from package_contract import tasks_for
    return tasks_for('debug', plan, tests=True, outputs=False)


def tasks_debug_lint(plan):
    from package_contract import tasks_for
    return [task for task in tasks_for('debug', plan, tests=False) if task.rsplit(':', 1)[-1].startswith('lint')]


def tasks_debug_assemble(plan):
    from package_contract import tasks_for
    return [task for task in tasks_for('debug', plan, tests=False) if task.rsplit(':', 1)[-1].startswith('assemble')]


def tasks_outputs(state):
    from package_contract import tasks_for
    mode = state['mode']
    variants = ['release', 'diagnostic'] if mode == 'candidate' else ['debug']
    return [task for variant in variants for task in tasks_for(variant, state['plan'], tests=False)]


def export(root, state):
    require(state['binding'] == context(root, state['mode']) and state['source_input_hashes'] == source_hashes(root),
            'Package export binding changed')
    from package_test_evidence import ARCHIVE_FILE, REPORT as DEBUG_REPORT, validate_archive as validate_debug
    if state['single_debug_graph']:
        require(state['debug_output_hashes'] is not None and debug_output_hashes(root, state['plan']) == state['debug_output_hashes'],
                'Single-graph Debug outputs changed before export')
    if state['mode'] == 'candidate':
        require(state.get('candidate_release_output_hashes') is not None and
                release_output_hashes(root, state['plan']) == state['candidate_release_output_hashes'],
                'Candidate Release outputs changed before export')
    debug_archive = safe_path(root, DEBUG_REPORT + '/' + ARCHIVE_FILE, file=True)
    validate_debug(debug_archive, state['binding'], state['debug_test_evidence'])
    tools = build_tools(state['toolchain'])
    mode = state['mode']
    if state['lint_first']:
        executed_tasks = tasks_debug_lint(state['plan']) + tasks_debug_tests(state['plan']) + tasks_debug_assemble(state['plan'])
    else:
        executed_tasks = tasks_debug_tests(state['plan']) + tasks_outputs(state) if 'test-debug' in state['completed'] else tasks_outputs(state)
    variants = ['release', 'diagnostic'] if mode == 'candidate' else [mode]
    output_root = safe_path(root, 'artifacts')
    require(not output_root.exists() or not any(output_root.iterdir()), 'Package artifact destination must be empty')
    output_root.mkdir(exist_ok=True)
    pins = json.loads(safe_path(root, '.ci/signing-certificates.json', file=True).read_text(encoding='utf-8'))
    for variant in variants:
        destination = output_root / variant if mode == 'candidate' else output_root
        destination.mkdir(exist_ok=True)
        shutil.copyfile(debug_archive, destination / ARCHIVE_FILE)
        entries = []
        license_assets = {}
        outputs = package_outputs(root, variant, state['plan'])
        for layout in artifact_layout(variant, state['plan']):
            role = layout['role']
            spec = SPECS[role]
            apk = outputs[layout['file']]
            expected = expected_identity(variant, state['version'], role)
            if layout['kind'] == 'instrumentation':
                actual = inspect_test_apk(apk, tools, expected['package'])
                actual['target_package'] = expected['package']
            else:
                actual = inspect_apk(apk, tools, expected)
                notices = verify_license_assets(apk)
                for asset, digest in notices['file_sha256'].items():
                    source = 'android/' + spec['module'] + '/src/main/' + asset
                    require(state['source_input_hashes'].get(source) == digest,
                            'APK license bytes differ from their frozen source input')
                require(role not in license_assets or exact_data(license_assets[role], notices),
                        'Watch ABI variants must retain identical license assets')
                license_assets[role] = notices
            entry = {**layout, **actual, 'abis': native_abis(apk), 'sha256': sha256(apk)}
            if state['binding']['event'] == 'pull_request':
                digest = certificate(apk, tools)
                require(digest not in pins.values(), 'PR APKs cannot use stable certificates')
                entry.update(signing='ephemeral-debug', certificate_sha256=digest)
            else:
                require_unsigned(apk, tools)
                entry['signing'] = 'unsigned'
            shutil.copyfile(apk, destination / layout['file'])
            entries.append(entry)
        manifest = {'schema_version': 3 if variant == 'release' else 2, **state['binding'], **state['plan'], 'mode': variant,
                    'version': state['version'], 'toolchain': state['toolchain'], 'artifacts': entries,
                    'source_input_hashes': state['source_input_hashes'], 'strict_input_hashes': state['input_hashes'],
                    'room_declarations': state['room_declarations'],
                    'debug_test_evidence': state['debug_test_evidence'],
                    'license_assets': license_assets,
                    'tasks': executed_tasks,
                    'test_scope': 'full-debug-once',
                    'device_validation': 'NOT RUN',
                    'actual_tools': {'java': run_tool(['java', '--version']),
                                     'build_tools': properties(tools / 'source.properties'),
                                     'runner_image': os.environ.get('ImageVersion', 'unknown')}}
        validate_artifacts(manifest, variant, state['version'], state['plan'],
                           signing='ephemeral-debug' if state['binding']['event'] == 'pull_request' else 'unsigned')
        write_json(destination / 'build-manifest.json', manifest)
        write_checksums(destination)
    if os.environ.get('GITHUB_OUTPUT'):
        with open(os.environ['GITHUB_OUTPUT'], 'a', encoding='utf-8') as out:
            out.write('has-instrumentation=' + str(bool(state['plan']['instrumentation_roles'])).lower() + '\n')


def build_packages(mode, legacy):
    root = legacy.ROOT
    state, digest = start(mode, root, legacy)
    for stage in stage_order(state):
        digest = run_stage(stage, digest, root, legacy)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('mode', choices=('debug', 'candidate'))
    parser.add_argument('--stage', choices=('start', 'acquire', 'strict-inputs', 'lint', 'test-debug', 'assemble', 'lint-build', 'seal'), required=True)
    parser.add_argument('--session-sha256')
    parser.add_argument('--lint-first', action='store_true')
    args = parser.parse_args()
    require(not args.lint_first or args.stage == 'start', 'Lint-first can be selected only at session start')
    if args.stage == 'start':
        start(args.mode, lint_first=args.lint_first)
    else:
        run_stage(args.stage, args.session_sha256)
