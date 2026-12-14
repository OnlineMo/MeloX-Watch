"""Preview-only Git/evidence boundary tests; no Android task or cloud request runs."""
import copy
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import release_debug_evidence as evidence
import release_build as build
import release_publish as publish
from ci_common import OWNER, OWNER_EMAIL, REPOSITORY, expected_identity
from package_test_evidence import task_id


class GitRepository:
    def __init__(self, test):
        temporary = tempfile.TemporaryDirectory(prefix='melox-preview-policy-')
        test.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.git('init', '-b', 'main')
        self.original_files = {path: 'baseline\n' for path in evidence.REUSE_PATHS}
        self.original_files.update({path: 'baseline\n' for path in (
            'android/app/src/main/AndroidManifest.xml', 'android/app/src/main/assets/LICENSE.txt',
            '.github/workflows/cloud-build.yml', '.github/workflows/release-preview.yml',
            '.github/actions/setup-build/action.yml', '.github/actions/setup-verify/action.yml',
            'version.properties', '.ci/toolchain.properties', '.ci/upstream-lock.json',
            '.ci/signing-certificates.json', 'scripts/ci/build.py')})
        proposal = (Path(evidence.__file__).parent / 'proposals/release-preview.yml.txt').read_text(encoding='utf-8')
        self.original_files[evidence.RELEASE_WORKFLOW] = self.original_files[evidence.RELEASE_PROPOSAL] = proposal
        self.original_files[evidence.RELEASE_POLICY] = (Path(evidence.__file__).parent / 'release_workflow_policy.py').read_text(encoding='utf-8')
        self.source = self.commit(self.original_files, 'baseline')

    def git(self, *args):
        result = subprocess.run(['git', '-c', 'core.hooksPath=/dev/null', '-c', 'commit.gpgsign=false',
            '-c', 'user.name=' + OWNER, '-c', 'user.email=' + OWNER_EMAIL, *args],
            cwd=self.root, capture_output=True, text=True, encoding='utf-8')
        if result.returncode:
            raise AssertionError('Git fixture operation failed: ' + args[0])
        return result.stdout.strip()

    def commit(self, files, message='policy change'):
        for name, text in files.items():
            path = self.root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding='utf-8')
        self.git('add', '--all')
        self.git('commit', '-m', message)
        return self.git('rev-parse', 'HEAD')

    def proof(self, release=None):
        return evidence.release_input_equivalence(self.source, release or self.git('rev-parse', 'HEAD'), self.root)


def debug_report(repository, release):
    source, run, attempt = repository.source, 123, 2
    binding = {'repository': REPOSITORY, 'source_sha': source, 'build_sha': source,
               'run_id': run, 'run_attempt': attempt, 'event': 'push', 'ref': 'refs/heads/main'}
    tasks = [{'role': role, 'task': task_id(role), 'test_count': count, 'successful_test_count': count,
              'failed_test_count': 0, 'skipped_test_count': 0, 'junit_file_count': 1,
              'outcome': 'executed', 'result': 'SUCCESS'} for role, count in (('watch', 3), ('phone', 2))]
    artifacts = {kind + '_artifact': {'id': artifact, 'name': f'{prefix}-debug-{run}-{attempt}',
                 'sha256': 'a' * 64, 'run_id': run, 'run_attempt': attempt}
                 for kind, prefix, artifact in (('signed', 'watch', 50), ('unsigned', 'unsigned', 51))}
    proof = repository.proof(release)
    return {'schema_version': 2, 'kind': 'release-preview-debug-evidence', 'source_sha': source,
            'build_sha': source, 'release_source_sha': release, 'run_id': run, 'run_attempt': attempt,
            'jobs': [{'id': index, 'name': name, 'conclusion': 'success'}
                     for index, name in enumerate(evidence.JOBS, 1)],
            **artifacts, 'release_input_equivalence': proof, 'test_scope': 'full-debug-once',
            'source_inputs': copy.deepcopy(proof['input_maps']['original']),
            'release_source_inputs': copy.deepcopy(proof['input_maps']['current']),
            'proposal_source_inputs': copy.deepcopy(proof['input_maps']['proposal']),
            'debug_test_evidence': {'schema_version': 1, 'archive_file': 'debug-tests.zip', 'archive_sha256': 'b' * 64,
                                    'binding': binding, 'test_scope': 'watch-and-phone-debug-once', 'tasks': tasks},
            'optimized_release_device_acceptance': 'NOT_GRANTED'}


class ReleaseInputEquivalenceTests(unittest.TestCase):
    def setUp(self):
        self.repository = GitRepository(self)

    def test_original_source_needs_no_history_relabel(self):
        proof = self.repository.proof(self.repository.source)
        self.assertEqual(proof['intervening_commits'], [])
        self.assertEqual(proof['changed_paths'], [])
        self.assertEqual(proof['edge_count'], 0)

    def test_exact_reviewed_tools_and_records_are_allowed(self):
        repository = self.repository
        files = {path: 'reviewed change\n' for path in evidence.REUSE_PATHS}
        files[evidence.RELEASE_POLICY] = repository.original_files[evidence.RELEASE_POLICY] + '\n# Reviewed policy record.\n'
        files[evidence.RELEASE_PROPOSAL] = files[evidence.RELEASE_WORKFLOW] = repository.original_files[evidence.RELEASE_WORKFLOW] + '\n# Reviewed proposal record.\n'
        release = repository.commit(files)
        proof = repository.proof(release)
        self.assertEqual(proof['changed_paths'], sorted(evidence.REUSE_PATHS | {evidence.RELEASE_WORKFLOW}))
        self.assertEqual(proof['intervening_commits'], [release])
        self.assertEqual(proof, repository.proof(release))

    def test_every_forbidden_input_remains_rejected_after_restore(self):
        paths = ('android/app/src/main/AndroidManifest.xml', 'android/app/src/main/assets/LICENSE.txt',
                 '.github/workflows/cloud-build.yml', '.github/workflows/release-preview.yml',
                 '.github/actions/setup-build/action.yml', '.github/actions/setup-verify/action.yml',
                 'version.properties', '.ci/toolchain.properties', '.ci/upstream-lock.json',
                 '.ci/signing-certificates.json', 'scripts/ci/build.py')
        for path in paths:
            with self.subTest(path=path):
                repository = GitRepository(self)
                repository.commit({path: 'forbidden change\n'})
                release = repository.commit({path: repository.original_files[path]}, 'restore original')
                self.assertEqual(repository.git('diff', '--name-only', repository.source, release), '')
                with self.assertRaises(ValueError):
                    repository.proof(release)

    def test_unlisted_preview_tool_is_not_a_directory_exception(self):
        release = self.repository.commit({'.ci/preview/new-build-tool.py': 'unreviewed\n'})
        with self.assertRaises(ValueError):
            self.repository.proof(release)

    def test_raw_leading_space_path_cannot_be_normalized_into_allowlist(self):
        release = self.repository.commit({' .ci/preview/release_build.py': 'unreviewed\n'})
        with self.assertRaises(ValueError):
            self.repository.proof(release)

    def test_rename_checks_both_original_and_destination_paths(self):
        repository = self.repository
        repository.git('mv', '.ci/preview/release_build.py', '.ci/preview/unreviewed.py')
        release = repository.commit({}, 'rename tool')
        with self.assertRaises(ValueError):
            repository.proof(release)

    def test_allowed_side_history_and_all_merge_parent_edges_are_verified(self):
        repository = self.repository
        repository.git('switch', '-c', 'side')
        side = repository.commit({'docs/governance/TEST-PREVIEW-02.md': 'side record\n'})
        repository.git('switch', 'main')
        main = repository.commit({'.ci/preview/release_build.py': 'main tool\n'})
        repository.git('merge', '--no-ff', 'side', '-m', 'merge reviewed records')
        release = repository.git('rev-parse', 'HEAD')
        proof = repository.proof(release)
        self.assertEqual(set(proof['intervening_commits']), {main, side, release})
        self.assertEqual(proof['edge_count'], 4)

    def test_forbidden_side_history_is_rejected_even_when_merge_tree_restores_it(self):
        repository = self.repository
        repository.git('switch', '-c', 'side')
        repository.commit({'android/app/src/main/AndroidManifest.xml': 'side input\n'})
        repository.commit({'android/app/src/main/AndroidManifest.xml': 'baseline\n'}, 'restore side input')
        repository.git('switch', 'main')
        repository.commit({'.ci/preview/release_build.py': 'main tool\n'})
        repository.git('merge', '--no-ff', 'side', '-m', 'merge restored side')
        release = repository.git('rev-parse', 'HEAD')
        self.assertEqual(repository.git('diff', '--name-only', repository.source, release), '.ci/preview/release_build.py')
        with self.assertRaises(ValueError):
            repository.proof(release)

    def test_merge_parent_outside_range_cannot_hide_input_difference(self):
        repository = self.repository
        old = repository.source
        repository.git('switch', '-c', 'old-side')
        repository.commit({'docs/governance/TEST-PREVIEW-02.md': 'old side record\n'})
        repository.git('switch', 'main')
        repository.source = repository.commit({'android/app/src/main/AndroidManifest.xml': 'new Debug baseline\n'})
        repository.git('merge', '--no-ff', 'old-side', '-m', 'merge older record')
        self.assertNotEqual(old, repository.source)
        with self.assertRaises(ValueError):
            repository.proof()

    def test_nonancestor_original_is_rejected(self):
        repository = self.repository
        repository.git('switch', '-c', 'divergent')
        divergent = repository.commit({'docs/governance/TEST-PREVIEW-02.md': 'divergent\n'})
        repository.git('switch', 'main')
        release = repository.commit({'.ci/preview/release_build.py': 'main\n'})
        with self.assertRaises(ValueError):
            evidence.release_input_equivalence(divergent, release, repository.root)

    def test_history_and_edge_bounds_fail_closed(self):
        release = self.repository.commit({'.ci/preview/release_build.py': 'tool\n'})
        for limit in ('MAX_EQUIVALENCE_COMMITS', 'MAX_EQUIVALENCE_EDGES'):
            with self.subTest(limit=limit), patch.object(evidence, limit, 0), self.assertRaises(ValueError):
                self.repository.proof(release)

    def test_unique_reviewed_release_workflow_seals_three_input_maps(self):
        repository = self.repository
        reviewed = repository.original_files[evidence.RELEASE_WORKFLOW] + '\n# Reviewed Release reader maintenance.\n'
        release = repository.commit({evidence.RELEASE_WORKFLOW: reviewed, evidence.RELEASE_PROPOSAL: reviewed})
        proof = repository.proof(release)
        self.assertNotEqual(proof['release_workflow']['original_sha256'], proof['release_workflow']['current_sha256'])
        self.assertEqual(proof['release_workflow']['current_sha256'], proof['release_workflow']['proposal_sha256'])
        self.assertNotEqual(proof['input_maps']['original'], proof['input_maps']['current'])
        self.assertEqual(proof['input_maps']['current'], proof['input_maps']['proposal'])
        original = evidence.git_source_inputs(repository.root, repository.source)
        current = evidence.git_source_inputs(repository.root, release)
        original_copy, current_copy = copy.deepcopy(original), copy.deepcopy(current)
        evidence.validate_source_input_maps(original, current, proof)
        self.assertEqual((original, current), (original_copy, current_copy))
        for mutation in ('extra', 'missing', 'another input', 'original workflow'):
            with self.subTest(mutation=mutation):
                altered = copy.deepcopy(original)
                if mutation == 'extra':
                    altered['.github/workflows/unreviewed.yml'] = 'a' * 64
                elif mutation == 'missing':
                    altered.pop('scripts/ci/build.py')
                elif mutation == 'another input':
                    altered['scripts/ci/build.py'] = 'a' * 64
                else:
                    altered[evidence.RELEASE_WORKFLOW] = current[evidence.RELEASE_WORKFLOW]
                with self.assertRaises(ValueError):
                    evidence.validate_source_input_maps(altered, current, proof)

    def test_workflow_must_equal_its_committed_proposal(self):
        release = self.repository.commit({evidence.RELEASE_WORKFLOW:
            self.repository.original_files[evidence.RELEASE_WORKFLOW] + '\n# Unreviewed maintenance.\n'})
        with self.assertRaises(ValueError):
            self.repository.proof(release)

    def test_committed_proposal_change_without_matching_workflow_is_rejected(self):
        release = self.repository.commit({evidence.RELEASE_PROPOSAL:
            self.repository.original_files[evidence.RELEASE_PROPOSAL] + '\n# Pending proposal.\n'})
        with self.assertRaises(ValueError):
            self.repository.proof(release)

    def test_matching_invalid_workflow_and_rejecting_policy_are_rejected(self):
        repository = self.repository
        invalid = repository.original_files[evidence.RELEASE_WORKFLOW].replace('timeout-minutes: 35', 'timeout-minutes: 999')
        release = repository.commit({evidence.RELEASE_WORKFLOW: invalid, evidence.RELEASE_PROPOSAL: invalid})
        with self.assertRaises(ValueError):
            repository.proof(release)
        repository = GitRepository(self)
        release = repository.commit({evidence.RELEASE_POLICY: 'def validate(workflow):\n    return False\n'})
        with self.assertRaises(ValueError):
            repository.proof(release)

    def test_unreviewed_workflow_restored_before_final_source_is_rejected(self):
        repository = self.repository
        repository.commit({evidence.RELEASE_WORKFLOW: repository.original_files[evidence.RELEASE_WORKFLOW] + '\n# Unreviewed change.\n'})
        release = repository.commit({evidence.RELEASE_WORKFLOW: repository.original_files[evidence.RELEASE_WORKFLOW]}, 'restore workflow')
        with self.assertRaises(ValueError):
            repository.proof(release)

    def test_git_only_consumer_does_not_need_live_workflow_or_android_files(self):
        repository = self.repository
        reviewed = repository.original_files[evidence.RELEASE_WORKFLOW] + '\n# Reviewed maintenance.\n'
        release = repository.commit({evidence.RELEASE_WORKFLOW: reviewed, evidence.RELEASE_PROPOSAL: reviewed})
        proof = repository.proof(release)
        (repository.root / evidence.RELEASE_WORKFLOW).unlink()
        (repository.root / 'android/app/src/main/AndroidManifest.xml').unlink()
        (repository.root / evidence.RELEASE_POLICY).unlink()
        self.assertEqual(repository.proof(release), proof)


class OriginalDebugBindingTests(unittest.TestCase):
    def setUp(self):
        self.repository = GitRepository(self)
        self.release = self.repository.commit({'.ci/preview/release_build.py': 'reviewed tool\n'})
        self.report = debug_report(self.repository, self.release)

    def validate(self, report):
        return evidence.validate_debug_evidence(report, self.release, self.repository.root)

    def test_release_source_is_separate_from_original_debug_and_junit(self):
        original = copy.deepcopy(self.report)
        self.assertIs(self.validate(self.report), self.report)
        self.assertEqual(self.report, original)
        self.assertNotEqual(self.report['source_sha'], self.report['release_source_sha'])
        self.assertEqual(self.report['debug_test_evidence']['binding']['source_sha'], self.repository.source)

    def test_tampered_git_proof_is_rejected(self):
        replacements = {'intervening_commits': [], 'intervening_commit_count': True,
                        'edge_count': 0, 'changed_paths': [], 'edge_sha256': '0' * 64,
                        'debug_source_sha': self.release, 'release_source_sha': self.repository.source}
        for field, value in replacements.items():
            with self.subTest(field=field):
                report = copy.deepcopy(self.report)
                report['release_input_equivalence'][field] = value
                with self.assertRaises(ValueError):
                    self.validate(report)

    def test_original_debug_fields_cannot_be_rebound_to_release(self):
        for field, value in (('source_sha', self.release), ('build_sha', self.release),
                             ('release_source_sha', self.repository.source), ('run_id', 124), ('run_attempt', 3)):
            with self.subTest(field=field):
                report = copy.deepcopy(self.report)
                report[field] = value
                with self.assertRaises(ValueError):
                    self.validate(report)

    def test_workflow_and_input_map_report_bindings_cannot_be_rewritten(self):
        for field in ('source_inputs', 'release_source_inputs', 'proposal_source_inputs'):
            with self.subTest(field=field):
                report = copy.deepcopy(self.report)
                report[field]['sha256'] = '0' * 64
                with self.assertRaises(ValueError):
                    self.validate(report)
        for field in ('original_sha256', 'current_sha256', 'proposal_sha256', 'policy_sha256'):
            with self.subTest(field=field):
                report = copy.deepcopy(self.report)
                report['release_input_equivalence']['release_workflow'][field] = '0' * 64
                with self.assertRaises(ValueError):
                    self.validate(report)

    def test_recomputed_empty_proof_cannot_relabel_original_test_evidence(self):
        report = copy.deepcopy(self.report)
        report['source_sha'] = report['build_sha'] = self.release
        report['release_input_equivalence'] = evidence.release_input_equivalence(self.release, self.release, self.repository.root)
        with self.assertRaises(ValueError):
            self.validate(report)

    def test_missing_job_artifact_or_complete_scope_is_rejected(self):
        mutations = (lambda report: report['jobs'].pop(),
                     lambda report: report['jobs'][0].update(conclusion='skipped'),
                     lambda report: report['signed_artifact'].update(run_attempt=3),
                     lambda report: report['unsigned_artifact'].update(id=50),
                     lambda report: report['debug_test_evidence']['tasks'][0].update(skipped_test_count=1),
                     lambda report: report['debug_test_evidence']['binding'].update(ref='refs/heads/contribution'))
        for index, mutate in enumerate(mutations):
            with self.subTest(mutation=index):
                report = copy.deepcopy(self.report)
                mutate(report)
                with self.assertRaises(ValueError):
                    self.validate(report)

    def test_build_manifest_requires_both_original_and_release_sources(self):
        descriptor = {'source_sha': self.release, 'release_source_sha': self.release,
                      'debug_source_sha': self.repository.source, 'debug_build_sha': self.repository.source,
                      'snapshot_sha': 'd' * 40, 'version': {'versionName': '0.0.3', 'versionCode': '123'},
                      'run_id': 999, 'run_attempt': 1, 'debug_evidence_sha256': 'a' * 64}
        abi = 'arm64-v8a'
        manifest = {'schema_version': 1, 'kind': 'release-preview-build', 'repository': REPOSITORY,
                    'preview_version': '0.0.3', 'mode': 'release', 'abi': abi, 'signing': 'unsigned',
                    **descriptor, 'device_validation': 'NOT RUN', 'debug_evidence': self.report,
                    'source_inputs': {'count': 1, 'canonical_sha256': 'a' * 64},
                    'strict_inputs': {'count': 1, 'canonical_sha256': 'a' * 64}, 'r8_mapping_sha256': 'a' * 64,
                    'snapshot_artifact': {'id': 60, 'name': 'snapshot-preview-999-1', 'sha256': 'a' * 64,
                                          'run_id': 999, 'run_attempt': 1},
                    'apk': {'file': 'watch-release-arm64-v8a.apk', 'abis': [abi], 'sha256': 'a' * 64,
                            'bytes': 1, 'elf_16k': True, **expected_identity('release', descriptor['version'])}}
        with patch.object(build, 'validate_debug_evidence', side_effect=lambda value, source:
                          evidence.validate_debug_evidence(value, source, self.repository.root)):
            build.validate_build_manifest(manifest, abi, descriptor, signing='unsigned')
            altered = copy.deepcopy(manifest)
            altered['preview_version'] = '0.0.2'
            with self.assertRaises(ValueError):
                build.validate_build_manifest(altered, abi, descriptor, signing='unsigned')
            for field in ('release_source_sha', 'debug_source_sha', 'debug_build_sha'):
                with self.subTest(field=field):
                    altered = copy.deepcopy(manifest)
                    altered[field] = 'e' * 40
                    with self.assertRaises(ValueError):
                        build.validate_build_manifest(altered, abi, descriptor, signing='unsigned')

    def test_release_body_names_original_debug_separately(self):
        self.assertEqual(publish.PREVIEW_VERSION, build.PREVIEW_VERSION)
        text = publish.body({'release_source_sha': self.release, 'snapshot_sha': 'd' * 40,
                             'run_id': 999, 'run_attempt': 1, 'debug_evidence': self.report,
                             'release_input_equivalence': self.report['release_input_equivalence'], 'packages': []})
        self.assertIn('Release 来源 `' + self.release + '`', text)
        self.assertIn('原始 Debug 来源 `' + self.repository.source + '`', text)
        self.assertIn('运行 `123/2`', text)
        self.assertIn(self.report['release_input_equivalence']['edge_sha256'], text)
        self.assertIn('/releases/download/preview-0.0.3/', text)
        self.assertNotIn('/releases/download/preview-0.0.2/', text)


if __name__ == '__main__':
    unittest.main()
