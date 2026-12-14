"""Installed Release-preview code floors stay separate from formal semantic versions."""
import base64
import unittest

from candidate import release_history, release_preview_max_code
from release import validate_release_target
from version_policy import next_release, validate_frozen_version


class PreviewHistoryClient:
    def __init__(self, versions):
        self.versions = versions
        self.reads = []

    def pages(self, path):
        if path != '/tags':
            raise AssertionError(path)
        return [{'name': name, 'commit': {'sha': 'a' * 40}} for name in self.versions]

    def get(self, path):
        self.reads.append(path)
        name = path.removeprefix('/contents/version.properties?ref=')
        version, code = self.versions[name]
        raw = f'versionName={version}\nversionCode={code}\n'.encode()
        return {'type': 'file', 'encoding': 'base64', 'content': base64.b64encode(raw).decode()}


class ReleasePreviewHistoryTests(unittest.TestCase):
    def test_previews_raise_installed_code_without_replacing_formal_version_history(self):
        client = PreviewHistoryClient({'v0.0.2': ('0.0.2', 20), 'preview-0.1.0': ('0.1.0', 800)})
        history, tags = release_history(client)
        floor = release_preview_max_code(client)
        self.assertEqual(history, [('0.0.2', 20)])
        self.assertEqual(set(tags), {'v0.0.2'})
        self.assertEqual(floor, 800)
        self.assertEqual(next_release('0.1.0', history, 100, historical_code_floor=floor), 801)
        validate_frozen_version({'versionName': '0.1.0', 'versionCode': '801'}, history, historical_code_floor=floor)

    def test_rolling_debug_preview_never_contributes_an_installed_release_code(self):
        client = PreviewHistoryClient({'preview-0.0.1': ('0.0.0', 0), 'preview-0.0.3': ('0.0.3', 726)})
        self.assertEqual(release_preview_max_code(client), 726)
        self.assertNotIn('/contents/version.properties?ref=preview-0.0.1', client.reads)

    def test_unknown_preview_metadata_is_rejected(self):
        for name, version, code in [('preview-00.0.3', '0.0.3', 726),
                                    ('preview-0.0.3', '0.0.4', 727),
                                    ('preview-0.0.3', '0.0.0', 0)]:
            with self.subTest(name=name, version=version), self.assertRaises(ValueError):
                release_preview_max_code(PreviewHistoryClient({name: (version, code)}))

    def test_publishing_or_recovering_keeps_snapshot_bytes_and_rejects_a_newer_preview_code(self):
        manifest = {'version': {'versionName': '0.1.0', 'versionCode': '801'}, 'snapshot_sha': 'b' * 40}
        self.assertTrue(validate_release_target(manifest, [], {}, historical_code_floor=800))
        self.assertFalse(validate_release_target(manifest, [('0.1.0', 801)],
                                                {'v0.1.0': 'b' * 40}, historical_code_floor=800))
        self.assertEqual(manifest['version']['versionCode'], '801')
        with self.assertRaises(ValueError):
            validate_release_target(manifest, [], {}, historical_code_floor=801)

    def test_invalid_or_exhausted_package_code_floors_are_rejected(self):
        for floor in [True, -1, 2100000001]:
            with self.subTest(floor=floor), self.assertRaises(ValueError):
                next_release('0.1.0', [], 100, historical_code_floor=floor)
            with self.subTest(floor=floor), self.assertRaises(ValueError):
                validate_frozen_version({'versionName': '0.1.0', 'versionCode': '801'}, [],
                                        historical_code_floor=floor)
        with self.assertRaises(ValueError):
            next_release('0.1.0', [], 100, historical_code_floor=2100000000)


if __name__ == '__main__':
    unittest.main()
