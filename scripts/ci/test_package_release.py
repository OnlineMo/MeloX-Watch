"""Paired signing/evidence/recovery contracts with data and mock Android/API boundaries."""
import copy
import datetime
import hashlib
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import MagicMock, patch
import zipfile

import sign
import candidate
from artifact_io import verify_checksums
from ci_common import expected_identity, write_checksums
from package_contract import package_identity
from package_test_evidence import ARCHIVE_FILE
from release_evidence import GATES, validate_approval
from test_package_contract import BINDING, PLAN, VERSION, debug_test_fixture, manifest
from test_apk_licenses import license_fixture_bytes

ENV = {'GITHUB_ACTIONS': 'true', 'CI': 'true', 'GITHUB_REPOSITORY': 'OnlineMo/MeloX-Watch',
       'GITHUB_REPOSITORY_OWNER': 'OnlineMo', 'GITHUB_REPOSITORY_OWNER_ID': '143324986',
       'GITHUB_ACTOR': 'OnlineMo', 'GITHUB_ACTOR_ID': '143324986',
       'GITHUB_TRIGGERING_ACTOR': 'OnlineMo', 'GITHUB_WORKFLOW': 'Cloud build',
       'GITHUB_EVENT_NAME': 'push', 'GITHUB_REF': 'refs/heads/contribution', 'GITHUB_SHA': 'a' * 40,
       'GITHUB_RUN_ID': '123', 'GITHUB_RUN_ATTEMPT': '1', 'GH_TOKEN': 'fixture-only'}


def apk_bytes():
    return license_fixture_bytes()


class PairedSigningTests(unittest.TestCase):
    def test_prepare_checks_both_packages_before_any_signer_receives_a_key(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            record = manifest('debug', 'unsigned')
            record.update(repository=ENV['GITHUB_REPOSITORY'], source_sha=ENV['GITHUB_SHA'], build_sha=ENV['GITHUB_SHA'],
                          run_id=123, run_attempt=1, event='push', ref=ENV['GITHUB_REF'])
            data = apk_bytes()
            debug_raw, debug_summary = debug_test_fixture()
            self.assertEqual(record['debug_test_evidence'], debug_summary)
            for entry in record['artifacts']:
                entry['sha256'] = hashlib.sha256(data).hexdigest()
            def fetch(*args, **kwargs):
                self.assertEqual(kwargs['allowed'], {'watch-debug.apk', 'phone-debug.apk',
                                                     'build-manifest.json', 'SHA256SUMS', ARCHIVE_FILE})
                self.assertEqual(kwargs['job'], 'android-compile')
                destination = kwargs['destination']
                destination.mkdir()
                for entry in record['artifacts']:
                    (destination / entry['file']).write_bytes(data)
                (destination / ARCHIVE_FILE).write_bytes(debug_raw)
                (destination / 'build-manifest.json').write_text(json.dumps(record), encoding='utf-8')
                write_checksums(destination)
                return {'id': 456, 'run_id': 123, 'run_attempt': 1}
            with patch.dict(os.environ, ENV, clear=True), patch.object(sign, 'ROOT', root), \
                    patch.object(sign, 'fetch_artifact', side_effect=fetch), patch.object(sign, 'GitHub', return_value=object()), \
                    patch.object(sign, 'properties', return_value={}), patch.object(sign, 'build_tools', return_value=root / 'tools'), \
                    patch.object(sign, 'inspect_apk') as inspect, patch.object(sign, 'require_unsigned') as unsigned, \
                    patch.object(sign, 'run_tool') as signer:
                sign.prepare_packages('debug', 456, VERSION, ENV['GITHUB_SHA'], PLAN)
                self.assertEqual(inspect.call_count, 2)
                self.assertEqual(unsigned.call_count, 2)
                signer.assert_not_called()
            prepared = json.loads((root / 'verified-signing-input.json').read_text())
            self.assertEqual([entry['identity']['package'] for entry in prepared['manifest']['artifacts']],
                             [expected_identity('debug', VERSION, role)['package'] for role in ('watch', 'phone')])

    def test_one_fresh_signer_signs_the_declared_pair_and_keeps_exact_unsigned_hashes(self):
        for mode in ('debug', 'release'):
            with self.subTest(mode=mode):
                self.assert_signed_packages(mode)

    def assert_signed_packages(self, mode):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            data = apk_bytes()
            record = manifest(mode, 'unsigned')
            record.update(repository=ENV['GITHUB_REPOSITORY'], source_sha=ENV['GITHUB_SHA'], build_sha=ENV['GITHUB_SHA'],
                          run_id=123, run_attempt=1, event='push', ref=ENV['GITHUB_REF'])
            debug_raw, debug_summary = debug_test_fixture()
            self.assertEqual(record['debug_test_evidence'], debug_summary)
            source = root / 'signing-input'
            source.mkdir()
            for entry in record['artifacts']:
                raw = data
                if mode == 'release' and entry['role'] == 'watch':
                    buffer = io.BytesIO(raw)
                    with zipfile.ZipFile(buffer, 'a') as archive:
                        archive.writestr('lib/' + entry['variant'] + '/libfixture.so', b'fixture ABI marker')
                    raw = buffer.getvalue()
                entry['sha256'] = hashlib.sha256(raw).hexdigest()
                entry['identity'] = expected_identity(mode, VERSION, entry['role'])
                (source / entry['file']).write_bytes(raw)
            (source / ARCHIVE_FILE).write_bytes(debug_raw)
            (source / 'build-manifest.json').write_text(json.dumps(record), encoding='utf-8')
            write_checksums(source)
            (root / 'verified-signing-input.json').write_text(json.dumps({'manifest': record, 'input_artifact': {'id': 456}}), encoding='utf-8')
            (root / '.ci').mkdir()
            (root / '.ci/signing-certificates.json').write_text(json.dumps({'debug': 'e' * 64, 'release': 'e' * 64}), encoding='utf-8')
            (root / 'temporary').mkdir()
            calls = []
            def tool(arguments):
                calls.append(arguments)
                if Path(arguments[0]).name == 'zipalign':
                    Path(arguments[-1]).write_bytes(Path(arguments[-2]).read_bytes())
                else:
                    Path(arguments[arguments.index('--out') + 1]).write_bytes(Path(arguments[-1]).read_bytes() + b'fixture signed data')
            environment = ENV | {'SIGNING_KEY_B64': 'Zml4dHVyZS1ub3QtYS1yZWFsLWtleQ==',
                                 'SIGNING_PASSWORD': 'fixture-only', 'RUNNER_TEMP': str(root / 'temporary')}
            if mode == 'release':
                environment.update(GITHUB_WORKFLOW='Owner release', GITHUB_EVENT_NAME='workflow_dispatch',
                                   GITHUB_REF='refs/heads/main', CANDIDATE_OPERATION='prepare-candidate')
            with patch.dict(os.environ, environment, clear=True), patch.object(sign, 'ROOT', root), \
                    patch.object(sign, 'project_plan', return_value=PLAN), patch.object(sign, 'properties', return_value={}), \
                    patch.object(sign, 'build_tools', return_value=root / 'tools'), patch.object(sign, 'run_tool', side_effect=tool), \
                    patch.object(sign, 'certificate', return_value='e' * 64), patch.object(sign, 'inspect_apk'):
                sign.sign(mode)
            output = root / 'signed-artifacts'
            verify_checksums(output)
            signed = json.loads((output / 'build-manifest.json').read_text())
            self.assertEqual(len(calls), 2 * len(record['artifacts']))
            self.assertEqual({path.name for path in output.iterdir()},
                             {entry['file'] for entry in record['artifacts']} | {'build-manifest.json', 'SHA256SUMS', ARCHIVE_FILE})
            self.assertEqual((output / ARCHIVE_FILE).read_bytes(), debug_raw)
            self.assertEqual(signed['debug_test_evidence'], debug_summary)
            for entry in signed['artifacts']:
                self.assertEqual(entry['unsigned_sha256'], hashlib.sha256((source / entry['file']).read_bytes()).hexdigest())
                self.assertEqual(entry['certificate_sha256'], 'e' * 64)
                self.assertEqual(entry['sha256'], hashlib.sha256((output / entry['file']).read_bytes()).hexdigest())
                self.assertEqual(entry['signing'], 'stable')
            self.assertFalse(any('gradle' in str(call[0]).lower() for call in calls))

    def test_missing_or_different_debug_originals_reject_before_apk_tools_or_signing(self):
        for corruption in ('missing', 'different'):
            with self.subTest(corruption=corruption), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                record = manifest('debug', 'unsigned')
                data = apk_bytes()
                debug_raw, _ = debug_test_fixture()
                for entry in record['artifacts']:
                    entry['sha256'] = hashlib.sha256(data).hexdigest()
                def fetch(*args, **kwargs):
                    destination = kwargs['destination']
                    destination.mkdir()
                    for entry in record['artifacts']:
                        (destination / entry['file']).write_bytes(data)
                    if corruption == 'different':
                        (destination / ARCHIVE_FILE).write_bytes(debug_raw + b'different original')
                    (destination / 'build-manifest.json').write_text(json.dumps(record), encoding='utf-8')
                    write_checksums(destination)
                    return {'id': 456, 'run_id': 123, 'run_attempt': 1}
                with patch.dict(os.environ, ENV, clear=True), patch.object(sign, 'ROOT', root), \
                        patch.object(sign, 'fetch_artifact', side_effect=fetch), patch.object(sign, 'GitHub', return_value=object()), \
                        patch.object(sign, 'build_tools') as tools, patch.object(sign, 'inspect_apk') as inspect, \
                        patch.object(sign, 'run_tool') as signer:
                    with self.assertRaises(ValueError):
                        sign.prepare_packages('debug', 456, VERSION, ENV['GITHUB_SHA'], PLAN)
                    tools.assert_not_called()
                    inspect.assert_not_called()
                    signer.assert_not_called()


class PairedAcceptanceTests(unittest.TestCase):
    def fixture(self):
        packages = manifest()['artifacts']
        packages[1]['sha256'] = 'f' * 64
        identity = {'run_id': 123, 'run_attempt': 1, 'artifact_id': 456, 'archive_sha256': 'a' * 64,
                    'source_sha': 'a' * 40, 'snapshot_sha': 'b' * 40, 'version': VERSION,
                    **package_identity(packages, PLAN['protocol'])}
        readiness = {'schema_version': 2, 'candidate': identity, 'owner_approved': True, 'gates': dict.fromkeys(GATES, True)}
        record = {'path': 'docs/releases/1.2.3/fixture.md', 'sha256': hashlib.sha256(b'fixture, not device evidence').hexdigest()}
        report = {'schema_version': 3, 'candidate': identity,
                  'publication_approval': {'owner': 'OnlineMo', 'approved': True,
                                          'approved_at': (datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(seconds=1)).isoformat()},
                  'gate_evidence': {gate: {'status': 'passed', 'reports': [record]} for gate in GATES},
                  'background_audio': {'validation_kind': 'physical-device', 'screen_off': True,
                                       'watch_variant': 'arm64-v8a',
                                       'apk_sha256': identity['packages'][0]['sha256'], 'reference_device': 'anonymous fixture',
                                       'online_minutes': 60, 'local_minutes': 120},
                  'interoperability': {'packages': identity['packages'], 'protocol': identity['protocol'], 'status': 'passed',
                                      'cases': dict.fromkeys(('pairing', 'disconnect', 'revision_conflict', 'cancel', 'recovery', 'independent_playback'), 'passed'),
                                      'reports': [record]}}
        return identity, readiness, report

    def test_background_evidence_selects_the_actual_watch_variant_and_hash(self):
        identity, readiness, report = self.fixture()
        # Distinct fixture hashes make selecting the first Watch APK detectable.
        report['background_audio'].update(watch_variant='armeabi-v7a', apk_sha256='f' * 64)
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / 'fixture'
            path.write_bytes(b'fixture, not device evidence')
            with patch('release_evidence.report_file', return_value=path):
                self.assertTrue(validate_approval(readiness, report, identity, 'c' * 40))
                for changes in ({'watch_variant': None}, {'watch_variant': 'x86'},
                                {'apk_sha256': identity['packages'][0]['sha256']}):
                    broken = copy.deepcopy(report)
                    broken['background_audio'].update(changes)
                    with self.subTest(changes=changes), self.assertRaises(ValueError):
                        validate_approval(readiness, broken, identity, 'c' * 40)

    def test_interoperability_binds_both_original_apks_protocol_and_hashed_report(self):
        identity, readiness, report = self.fixture()
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / 'fixture'
            path.write_bytes(b'fixture, not device evidence')
            with patch('release_evidence.report_file', return_value=path):
                self.assertTrue(validate_approval(readiness, report, identity, 'c' * 40))
                for key, value in [('packages', identity['packages'][:1]), ('protocol', {'schema': 1}), ('status', 'not-run'),
                                   ('cases', {'pairing': 'passed'}), ('reports', [])]:
                    broken = copy.deepcopy(report)
                    broken['interoperability'][key] = value
                    with self.subTest(key=key), self.assertRaises(ValueError):
                        validate_approval(readiness, broken, identity, 'c' * 40)
                broken = copy.deepcopy(report)
                broken['interoperability']['reports'][0]['sha256'] = 'f' * 64
                with self.assertRaises(ValueError):
                    validate_approval(readiness, broken, identity, 'c' * 40)


class CandidateCollectionTests(unittest.TestCase):
    def test_fetch_binds_complete_schema_inventory_and_keeps_legacy_admission_explicit(self):
        for schema, admitted, extra in ((3, False, False), (2, True, False),
                                        (2, False, False), (3, True, True)):
            with self.subTest(schema=schema, admitted=admitted, extra=extra), tempfile.TemporaryDirectory() as temporary:
                destination = Path(temporary) / 'candidate'
                binding = BINDING | {'build_sha': 'b' * 40, 'event': 'workflow_dispatch', 'ref': 'refs/heads/main'}
                record = manifest(binding=binding, schema_version=schema)
                descriptor = {'schema_version': schema, 'source_sha': binding['source_sha'],
                              'snapshot_sha': binding['build_sha'], 'run_id': 123, 'run_attempt': 1,
                              'version': VERSION, **PLAN}
                def fetch(*args, **kwargs):
                    expected = (frozenset(candidate.CANDIDATE_FILES), frozenset(candidate.candidate_files(2))) if admitted else candidate.CANDIDATE_FILES
                    self.assertEqual(kwargs['allowed'], expected)
                    destination.mkdir()
                    for entry in record['artifacts']:
                        raw = ('synthetic package ' + entry['file']).encode()
                        entry['sha256'] = hashlib.sha256(raw).hexdigest()
                        (destination / entry['file']).write_bytes(raw)
                    (destination / ARCHIVE_FILE).write_bytes(debug_test_fixture(binding)[0])
                    (destination / 'snapshot.bundle').write_bytes(b'synthetic Git boundary, not imported')
                    (destination / 'snapshot-manifest.json').write_text(json.dumps(descriptor), encoding='utf-8')
                    (destination / 'release-build-manifest.json').write_text(json.dumps(record), encoding='utf-8')
                    sealed = {**descriptor, 'kind': 'release-candidate', 'apks': record['artifacts'],
                              'files': {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in destination.iterdir()}}
                    (destination / 'candidate-manifest.json').write_text(json.dumps(sealed), encoding='utf-8')
                    write_checksums(destination)
                    if extra:
                        (destination / 'watch-release.apk').write_bytes(b'mixed legacy inventory')
                    return {'id': 456, 'run_id': 123, 'run_attempt': 1, 'sha256': 'f' * 64}
                client = MagicMock()
                client.get.return_value = {'head_sha': binding['source_sha']}
                with patch.object(candidate, 'fetch_artifact', side_effect=fetch):
                    if (schema == 2 and not admitted) or extra:
                        with self.assertRaises(ValueError):
                            candidate.fetch_candidate(client, 123, 1, 456, destination, allow_legacy_release=admitted)
                    else:
                        actual, provenance = candidate.fetch_candidate(client, 123, 1, 456, destination, allow_legacy_release=admitted)
                        self.assertEqual(actual['apks'], record['artifacts'])
                        self.assertEqual(provenance['id'], 456)


if __name__ == '__main__':
    unittest.main()
