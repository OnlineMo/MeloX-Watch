"""schema11输入收集的纯数据政策；synthetic字节不代表Room导出或Android执行。"""
import copy
import json
import unittest
from unittest.mock import patch

import package_build as packages
import package_contract as contract
import package_migration as migration
import test_package_current9 as previous
import test_package_multischema as legacy

MAIN_TEN = contract.SCHEMA_DIRECTORY + '/10.json'
MAIN_ELEVEN = contract.SCHEMA_DIRECTORY + '/11.json'
TEN_BYTES = b'synthetic admitted schema10 policy fixture; not a Room export'


class CurrentElevenSchemaTests(unittest.TestCase):
    def setUp(self):
        self.previous = previous.CurrentNineSchemaTests()
        self.previous.setUp()
        self.addCleanup(self.previous.doCleanups)
        self.fixture = self.previous.fixture
        self.root = self.fixture.root
        self.fixture.admit_input('android/' + previous.MAIN_NINE,
                                 b'synthetic admitted schema9 policy fixture; not a Room export')
        self.fixture.admit_input('android/' + MAIN_TEN, TEN_BYTES)
        self.fixture.write(contract.DATABASE_SOURCE, legacy.declaration(
            'io.github.onlinemo.meloxwatch.data.database.MeloXDatabase', 11, True))
        self.previous.previous.add_cache()

    def test_schema11_collects_only_eleven_and_strict_preserves_all_admitted_inputs(self):
        history = {contract.SCHEMA_DIRECTORY + '/' + str(version) + '.json'
                   for version in (1, 2, 3, 6, 7, 8, 9, 10)}
        current = {MAIN_ELEVEN, legacy.CACHE_SCHEMA}
        dependencies = {'gradle/verification-metadata.xml', 'app/gradle.lockfile', 'companion/gradle.lockfile'}
        self.assertEqual(contract.allowed_schema_paths(self.root), history | current)
        self.assertEqual(set(contract.required_inputs(self.root)), history | current | dependencies)
        request = self.fixture.make_request()
        self.assertEqual(request['schema_version'], 4)
        self.assertEqual(request['room_declarations'][contract.DATABASE_SOURCE]['version'], 11)
        self.assertEqual(request['current_schemas'], sorted(current))
        self.assertEqual(migration.request_collected_schemas(request), [MAIN_ELEVEN])
        self.assertEqual(request['reviewed_input_hashes'][MAIN_TEN], legacy.digest(TEN_BYTES))
        before = copy.deepcopy(self.fixture.base_inputs)
        state = self.fixture.state(request)
        outputs = self.fixture.acquire(state)
        self.assertEqual(set(outputs), {MAIN_ELEVEN})
        with patch.object(migration, 'committed_hash', return_value=state['collection']['request_sha256']):
            migration.before_strict(self.root, state, 'strict-inputs')
        self.assertFalse((self.root / 'android' / MAIN_ELEVEN).exists())
        for name, raw in before.items():
            self.assertEqual((self.root / name).read_bytes(), raw)
        self.fixture.write('android/' + MAIN_ELEVEN, outputs[MAIN_ELEVEN])
        migration.after_strict(self.root, state, 'strict-inputs')
        with patch.object(migration.time, 'monotonic', return_value=10):
            migration.seal(self.root, state)
        report = json.loads((self.root / migration.REPORT / 'package-manifest.json').read_bytes())
        self.assertEqual(report['schema_version'], 7)
        self.assertEqual(report['schemas_to_collect'], [MAIN_ELEVEN])
        self.assertEqual(report['writer_schema_hashes'], report['strict_schema_hashes'])
        self.assertEqual(report['application_tests'], 'NOT_RUN')
        self.assertEqual(report['apk_assembly'], 'NOT_RUN')
        self.assertFalse(report['accepted'] or report['apk_exported'])

    def test_schema11_rejects_missing_rebound_or_strict_changed_ten_without_a_final_report(self):
        path = self.root / 'android' / MAIN_TEN
        path.unlink()
        with self.assertRaisesRegex(ValueError, 'Admitted Watch history cannot be removed or recollected'):
            self.fixture.make_request()
        self.fixture.base_inputs.pop('android/' + MAIN_TEN)
        with self.assertRaisesRegex(ValueError, 'retain admitted Watch history1/2/3/6 and each registered predecessor'):
            self.fixture.make_request()
        self.fixture.base_inputs['android/' + MAIN_TEN] = TEN_BYTES
        self.fixture.write('android/' + MAIN_TEN, b'synthetic rebound admitted ten')
        with self.assertRaisesRegex(ValueError, 'Reviewed package preimage differs from the base'):
            self.fixture.make_request()
        self.assertFalse((self.root / packages.REQUEST_FILE).exists())
        self.assertFalse((self.root / migration.REPORT).exists())
        self.fixture.write('android/' + MAIN_TEN, TEN_BYTES)
        state = self.fixture.state(self.fixture.make_request())
        outputs = self.fixture.acquire(state)
        with patch.object(migration, 'committed_hash', return_value=state['collection']['request_sha256']):
            migration.before_strict(self.root, state, 'strict-inputs')
        self.fixture.write('android/' + MAIN_ELEVEN, outputs[MAIN_ELEVEN])
        rejected = b'synthetic strict drift in admitted ten'
        self.fixture.write('android/' + MAIN_TEN, rejected)
        with self.assertRaisesRegex(ValueError, 'Strict build changed dependency, lock or schema bytes'):
            migration.after_strict(self.root, state, 'strict-inputs')
        self.assertNotIn('strict_inputs_completed', state['collection'])
        self.assertFalse((self.root / migration.REPORT / 'package-manifest.json').exists())
        self.assertEqual(self.fixture.base_inputs['android/' + MAIN_TEN], TEN_BYTES)
        self.assertEqual((self.root / migration.REPORT / 'reviewed-inputs' / MAIN_TEN).read_bytes(), TEN_BYTES)
        self.assertEqual(path.read_bytes(), rejected)

    def test_schema11_keeps_unregistered_old_and_future_outputs_rejected(self):
        for version in (4, 5, 12):
            name = contract.SCHEMA_DIRECTORY + '/' + str(version) + '.json'
            path = self.fixture.write('android/' + name, b'synthetic unregistered output')
            with self.subTest(version=version), self.assertRaisesRegex(ValueError, 'Unregistered or noncurrent Room schema output'):
                contract.input_hashes(self.root)
            self.assertEqual(path.read_bytes(), b'synthetic unregistered output')
            path.unlink()


if __name__ == '__main__':
    unittest.main()
