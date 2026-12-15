"""CI-01 反例：不可信来源、产物替换、路径穿越、包名及秘密泄漏边界。"""
import copy
import hashlib
import io
import json
import os
from pathlib import Path
import stat
import ssl
import tempfile
import traceback
import unittest
from unittest.mock import MagicMock, call, patch
import http.client
import urllib.error
import zipfile

from apk_verify import parse_badging, require_no_signature_blocks
from artifact_io import GitHub, MAX_ARCHIVE_BYTES, NoRedirect, fetch_artifact, unpack_data, validate_run
import build
from ci_common import expected_identity, no_signing_secrets, trusted_context, write_checksums
import sign
from sign import validate_manifest

SOURCE = 'a' * 40
VERSION = {'versionName': '0.1.0', 'versionCode': '25'}
ENV = {'GITHUB_ACTIONS': 'true', 'CI': 'true', 'GITHUB_REPOSITORY': 'OnlineMo/MeloX-Watch',
       'GITHUB_REPOSITORY_OWNER': 'OnlineMo', 'GITHUB_REPOSITORY_OWNER_ID': '143324986',
       'GITHUB_ACTOR': 'OnlineMo', 'GITHUB_ACTOR_ID': '143324986',
       'GITHUB_TRIGGERING_ACTOR': 'OnlineMo', 'GITHUB_WORKFLOW': 'Cloud build',
       'GITHUB_EVENT_NAME': 'push', 'GITHUB_REF': 'refs/heads/contribution', 'GITHUB_SHA': SOURCE,
       'GITHUB_RUN_ID': '123', 'GITHUB_RUN_ATTEMPT': '2'}
RUN = {'repository': {'full_name': 'OnlineMo/MeloX-Watch',
                      'owner': {'login': 'OnlineMo', 'id': 143324986}},
       'run_attempt': 2, 'head_sha': SOURCE,
       'head_branch': 'contribution', 'path': '.github/workflows/cloud-build.yml', 'event': 'push',
       'actor': {'login': 'OnlineMo', 'id': 143324986},
       'triggering_actor': {'login': 'OnlineMo', 'id': 143324986}, 'conclusion': 'success'}


def archive_bytes(files):
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, 'w') as archive:
        for name, value in files.items():
            archive.writestr(name, value)
    return buffer.getvalue()


class ArtifactDownloadTests(unittest.TestCase):
    def test_api_media_type_and_redirect_do_not_forward_authorization(self):
        path = '/repos/OnlineMo/MeloX-Watch/actions/artifacts/456/zip'
        signed_url = 'https://artifact.example.invalid/archive.zip?signature=fixture'
        response = MagicMock()
        response.__enter__.return_value = response
        response.read.return_value = b'artifact fixture'
        redirect = urllib.error.HTTPError('https://api.github.com' + path, 302, 'Found',
                                          {'Location': signed_url}, None)
        with patch('artifact_io.urllib.request.build_opener') as make_opener, \
                patch('artifact_io.urllib.request.urlopen', return_value=response) as signed_open:
            make_opener.return_value.open.side_effect = redirect
            self.assertEqual(GitHub(token='fixture-token').download(path), b'artifact fixture')
            make_opener.assert_called_once_with(NoRedirect)
            request = make_opener.return_value.open.call_args.args[0]
            self.assertEqual(request.full_url, 'https://api.github.com' + path)
            self.assertEqual(request.get_header('Accept'), 'application/vnd.github+json')
            self.assertEqual(request.get_header('X-github-api-version'), '2022-11-28')
            self.assertEqual(request.get_header('Authorization'), 'Bearer fixture-token')
            # URL 字符串发起独立请求，不复制已认证 API 的请求头。
            signed_open.assert_called_once_with(signed_url, timeout=60)
            response.read.assert_called_once_with(MAX_ARCHIVE_BYTES + 1)

    def test_http_or_missing_redirect_is_rejected_before_external_request(self):
        path = '/repos/OnlineMo/MeloX-Watch/actions/artifacts/456/zip'
        for location in ('http://artifact.example.invalid/archive.zip', 'ftp://artifact.example.invalid/archive.zip', ''):
            error = urllib.error.HTTPError('https://api.github.com' + path, 302, 'Found',
                                           {'Location': location}, None)
            with self.subTest(location=location), patch('artifact_io.urllib.request.build_opener') as make_opener, \
                    patch('artifact_io.urllib.request.urlopen') as signed_open:
                make_opener.return_value.open.side_effect = error
                with self.assertRaisesRegex(ValueError, 'redirect must use HTTPS'):
                    GitHub(token='fixture-token').download(path)
                signed_open.assert_not_called()

    def test_non302_api_error_does_not_expose_error_reason_or_url_in_traceback(self):
        path = '/repos/OnlineMo/MeloX-Watch/actions/artifacts/456/zip'
        secret_marker = 'fixture-sensitive-marker'
        for code in (301, 307, 403, 415, 500):
            error = urllib.error.HTTPError('https://api.github.com' + path + '?token=' + secret_marker,
                                           code, secret_marker, {'Location': 'https://artifact.example.invalid/' + secret_marker}, None)
            with self.subTest(code=code), patch('artifact_io.urllib.request.build_opener') as make_opener, \
                    patch('artifact_io.urllib.request.urlopen') as signed_open:
                make_opener.return_value.open.side_effect = error
                try:
                    GitHub(token='fixture-token').download(path)
                except ValueError as caught:
                    self.assertEqual(str(caught), f'Artifact download failed: HTTP {code}')
                    self.assertNotIn(secret_marker, ''.join(traceback.format_exception(caught)))
                else:
                    self.fail('Non302 response was accepted')
                signed_open.assert_not_called()


class ArtifactDownloadRetryTests(unittest.TestCase):
    PATH = '/repos/OnlineMo/MeloX-Watch/actions/artifacts/456/zip'

    def http_error(self, code, location=None):
        return urllib.error.HTTPError('https://api.github.com' + self.PATH + '?fixture-sensitive-marker',
                                      code, 'fixture-sensitive-marker', {'Location': location or ''}, None)

    def test_temporary_api_failures_retry_only_the_same_authenticated_get(self):
        for code in (502, 503, 504):
            with self.subTest(code=code), patch('artifact_io.urllib.request.build_opener') as make_opener, \
                    patch('artifact_io.urllib.request.urlopen') as signed_open, \
                    patch('artifact_io.time.sleep') as sleep:
                make_opener.return_value.open.side_effect = [self.http_error(code), io.BytesIO(b'complete original')]
                self.assertEqual(GitHub(token='fixture-token').download(self.PATH), b'complete original')
                requests = [item.args[0] for item in make_opener.return_value.open.call_args_list]
                self.assertEqual(len(requests), 2)
                self.assertEqual([request.full_url for request in requests], ['https://api.github.com' + self.PATH] * 2)
                self.assertTrue(all(request.get_method() == 'GET' for request in requests))
                self.assertTrue(all(request.get_header('Authorization') == 'Bearer fixture-token' for request in requests))
                sleep.assert_called_once_with(1)
                signed_open.assert_not_called()

    def test_redirected_failure_discards_the_old_url_and_keeps_authorization_on_api_only(self):
        first_url = 'https://artifact.example.invalid/archive?signature=old-fixture'
        fresh_url = 'https://artifact.example.invalid/archive?signature=fresh-fixture'
        with patch('artifact_io.urllib.request.build_opener') as make_opener, \
                patch('artifact_io.urllib.request.urlopen') as signed_open, patch('artifact_io.time.sleep') as sleep:
            make_opener.return_value.open.side_effect = [self.http_error(302, first_url), self.http_error(302, fresh_url)]
            signed_open.side_effect = [self.http_error(502), io.BytesIO(b'fresh complete bytes')]
            self.assertEqual(GitHub(token='fixture-token').download(self.PATH), b'fresh complete bytes')
            self.assertEqual(make_opener.return_value.open.call_count, 2)
            self.assertEqual(signed_open.call_args_list, [call(first_url, timeout=60), call(fresh_url, timeout=60)])
            self.assertTrue(all(isinstance(item.args[0], str) for item in signed_open.call_args_list))
            sleep.assert_called_once_with(1)

    def test_exhaustion_has_three_gets_two_delays_and_a_sanitized_terminal_error(self):
        with patch('artifact_io.urllib.request.build_opener') as make_opener, \
                patch('artifact_io.urllib.request.urlopen') as signed_open, patch('artifact_io.time.sleep') as sleep:
            make_opener.return_value.open.side_effect = self.http_error(503)
            try:
                GitHub(token='fixture-token').download(self.PATH)
            except ValueError as caught:
                self.assertEqual(str(caught), 'Artifact download failed: HTTP 503')
                self.assertNotIn('fixture-sensitive-marker', ''.join(traceback.format_exception(caught)))
            else:
                self.fail('Exhausted transmission was accepted')
            self.assertEqual(make_opener.return_value.open.call_count, 3)
            self.assertEqual(sleep.call_args_list, [call(1), call(2)])
            signed_open.assert_not_called()

    def test_timeout_reset_and_incomplete_read_retry_without_returning_partial_bytes(self):
        failures = [urllib.error.URLError(TimeoutError('fixture-sensitive-marker')),
                    urllib.error.URLError(ConnectionResetError('fixture-sensitive-marker')),
                    TimeoutError('fixture-sensitive-marker'), ConnectionResetError('fixture-sensitive-marker'),
                    http.client.RemoteDisconnected('fixture-sensitive-marker'),
                    http.client.IncompleteRead(b'partial fixture', 64)]
        for failure in failures:
            broken = MagicMock()
            broken.__enter__.return_value = broken
            broken.read.side_effect = failure
            with self.subTest(failure=type(failure).__name__), patch('artifact_io.urllib.request.build_opener') as make_opener, \
                    patch('artifact_io.time.sleep') as sleep:
                make_opener.return_value.open.side_effect = [broken, io.BytesIO(b'complete original')]
                self.assertEqual(GitHub(token='fixture-token').download(self.PATH), b'complete original')
                self.assertEqual(make_opener.return_value.open.call_count, 2)
                broken.__exit__.assert_called_once()
                sleep.assert_called_once_with(1)

    def test_permanent_redirected_http_and_nontransport_url_errors_do_not_retry(self):
        for failure in (self.http_error(403), urllib.error.URLError('fixture-sensitive-marker'),
                        urllib.error.URLError(ssl.SSLCertVerificationError('fixture-sensitive-marker'))):
            with self.subTest(failure=type(failure).__name__), patch('artifact_io.urllib.request.build_opener') as make_opener, \
                    patch('artifact_io.urllib.request.urlopen') as signed_open, patch('artifact_io.time.sleep') as sleep:
                make_opener.return_value.open.side_effect = self.http_error(302, 'https://artifact.example.invalid/fixture')
                signed_open.side_effect = failure
                try:
                    GitHub(token='fixture-token').download(self.PATH)
                except ValueError as caught:
                    self.assertNotIn('fixture-sensitive-marker', ''.join(traceback.format_exception(caught)))
                else:
                    self.fail('Permanent transmission error was accepted')
                self.assertEqual(make_opener.return_value.open.call_count, 1)
                self.assertEqual(signed_open.call_count, 1)
                sleep.assert_not_called()

    def test_budget_expiry_prevents_another_attempt_and_rejects_late_success(self):
        for failed in (True, False):
            now = [0.0]

            def expired_response(request, timeout):
                self.assertEqual(timeout, 60)
                now[0] = 181.0
                if failed:
                    raise self.http_error(502)
                return io.BytesIO(b'late bytes')

            with self.subTest(failed=failed), patch('artifact_io.time.monotonic', side_effect=lambda: now[0]), \
                    patch('artifact_io.urllib.request.build_opener') as make_opener, patch('artifact_io.time.sleep') as sleep:
                make_opener.return_value.open.side_effect = expired_response
                with self.assertRaisesRegex(ValueError, 'exceeded retry budget'):
                    GitHub(token='fixture-token').download(self.PATH)
                self.assertEqual(make_opener.return_value.open.call_count, 1)
                sleep.assert_not_called()

    def test_redirected_request_consumes_the_same_budget(self):
        now = [0.0]

        def redirect_after_delay(request, timeout):
            self.assertEqual(timeout, 60)
            now[0] = 150.0
            raise self.http_error(302, 'https://artifact.example.invalid/fixture')

        with patch('artifact_io.time.monotonic', side_effect=lambda: now[0]), \
                patch('artifact_io.urllib.request.build_opener') as make_opener, \
                patch('artifact_io.urllib.request.urlopen', return_value=io.BytesIO(b'complete')) as signed_open:
            make_opener.return_value.open.side_effect = redirect_after_delay
            self.assertEqual(GitHub(token='fixture-token').download(self.PATH), b'complete')
            signed_open.assert_called_once_with('https://artifact.example.invalid/fixture', timeout=30)

    def test_hash_or_checksum_rejection_does_not_repeat_the_download(self):
        payload = b'original fixture'
        expected = hashlib.sha256(payload).hexdigest()
        data = archive_bytes({'payload': b'changed fixture', 'SHA256SUMS': expected + '  payload\n'})
        for wrong_archive_hash in (True, False):
            artifact = {'workflow_run': {'id': 123, 'head_sha': SOURCE}, 'name': 'unsigned-debug-123-2',
                        'expired': False, 'size_in_bytes': len(data),
                        'digest': 'sha256:' + ('a' * 64 if wrong_archive_hash else hashlib.sha256(data).hexdigest())}
            client = GitHub(token='fixture-token')
            client.get = MagicMock(side_effect=[RUN, artifact])
            client.pages = MagicMock(return_value=[{'name': 'android-compile', 'conclusion': 'success'}])
            with self.subTest(wrong_archive_hash=wrong_archive_hash), tempfile.TemporaryDirectory() as temporary, \
                    patch('artifact_io.urllib.request.build_opener') as make_opener, patch('artifact_io.time.sleep') as sleep:
                make_opener.return_value.open.return_value = io.BytesIO(data)
                message = 'artifact digest mismatch' if wrong_archive_hash else 'checksum mismatch'
                with self.assertRaisesRegex(ValueError, message):
                    fetch_artifact(client, 456, run_id=123, attempt=2, source_sha=SOURCE, workflow_path=RUN['path'],
                        event='push', branch='contribution', job='android-compile', name='unsigned-debug-123-2',
                        destination=Path(temporary) / 'downloaded', allowed={'payload', 'SHA256SUMS'})
                make_opener.return_value.open.assert_called_once()
                sleep.assert_not_called()

    def test_write_api_transient_error_is_not_retried(self):
        with patch('artifact_io.urllib.request.build_opener') as make_opener, patch('artifact_io.time.sleep') as sleep:
            make_opener.return_value.open.side_effect = self.http_error(503)
            with self.assertRaisesRegex(ValueError, 'GitHub POST failed: HTTP 503'):
                GitHub(token='fixture-token').request('POST', '/repos/OnlineMo/MeloX-Watch/releases', {'tag_name': 'fixture'})
            make_opener.return_value.open.assert_called_once()
            self.assertEqual(make_opener.return_value.open.call_args.args[0].get_method(), 'POST')
            sleep.assert_not_called()


class GitHubMetadataRetryTests(unittest.TestCase):
    PATH = '/actions/runs/123/attempts/2/jobs'
    MARKER = 'fixture-sensitive-marker'

    def http_error(self, code):
        return urllib.error.HTTPError('https://api.github.com' + self.PATH + '?' + self.MARKER,
                                      code, self.MARKER, {}, io.BytesIO(self.MARKER.encode()))

    def test_transient_metadata_get_recovers_with_the_same_attempt_and_remaining_budget(self):
        for code in (502, 503, 504):
            now = [0.0]
            error = self.http_error(code)
            response = io.BytesIO(b'{"jobs":[{"name":"android-compile","conclusion":"success"}]}')
            with self.subTest(code=code), patch('artifact_io.urllib.request.build_opener') as make_opener, \
                    patch('artifact_io.urllib.request.urlopen') as external_open, \
                    patch('artifact_io.time.monotonic', side_effect=lambda: now[0]), \
                    patch('artifact_io.time.sleep', side_effect=lambda delay: now.__setitem__(0, now[0] + delay)) as sleep, \
                    patch('sys.stdout', new_callable=io.StringIO) as output:
                make_opener.return_value.open.side_effect = [error, response]
                result = GitHub(token='fixture-token').pages(self.PATH, 'jobs')
                self.assertEqual(result, [{'name': 'android-compile', 'conclusion': 'success'}])
                calls = make_opener.return_value.open.call_args_list
                expected = 'https://api.github.com/repos/OnlineMo/MeloX-Watch' + self.PATH + '?per_page=100&page=1'
                self.assertEqual([item.args[0].full_url for item in calls], [expected, expected])
                self.assertTrue(all(item.args[0].get_method() == 'GET' for item in calls))
                self.assertTrue(all(item.args[0].get_header('Authorization') == 'Bearer fixture-token' for item in calls))
                self.assertEqual([item.kwargs['timeout'] for item in calls], [60, 59])
                self.assertTrue(error.fp.closed)
                self.assertTrue(response.closed)
                sleep.assert_called_once_with(1)
                external_open.assert_not_called()
                self.assertNotIn(self.MARKER, output.getvalue())

    def test_transient_errors_exhaust_three_attempts_with_sanitized_terminal_error(self):
        errors = [self.http_error(code) for code in (502, 503, 504)]
        now = [0.0]
        with patch('artifact_io.urllib.request.build_opener') as make_opener, \
                patch('artifact_io.time.monotonic', side_effect=lambda: now[0]), \
                patch('artifact_io.time.sleep', side_effect=lambda delay: now.__setitem__(0, now[0] + delay)) as sleep, \
                patch('sys.stdout', new_callable=io.StringIO) as output:
            make_opener.return_value.open.side_effect = errors
            try:
                GitHub(token='fixture-token').get(self.PATH)
            except ValueError as caught:
                self.assertEqual(str(caught), 'GitHub GET failed: HTTP 504')
                self.assertNotIn(self.MARKER, ''.join(traceback.format_exception(caught)))
            else:
                self.fail('Exhausted metadata reads were accepted')
            self.assertEqual(make_opener.return_value.open.call_count, 3)
            self.assertEqual(sleep.call_args_list, [call(1), call(2)])
            self.assertTrue(all(error.fp.closed for error in errors))
            self.assertNotIn(self.MARKER, output.getvalue())

    def test_deadline_blocks_another_attempt_or_sleep_and_rejects_late_success(self):
        for finish, failed in ((59.0, True), (61.0, True), (61.0, False)):
            now = [0.0]

            def response_after_delay(request, timeout):
                self.assertEqual(timeout, 60)
                now[0] = finish
                if failed:
                    raise self.http_error(502)
                return io.BytesIO(b'{"jobs":[]}')

            with self.subTest(finish=finish, failed=failed), patch('artifact_io.time.monotonic', side_effect=lambda: now[0]), \
                    patch('artifact_io.urllib.request.build_opener') as make_opener, patch('artifact_io.time.sleep') as sleep:
                make_opener.return_value.open.side_effect = response_after_delay
                with self.assertRaisesRegex(ValueError, 'metadata GET exceeded retry budget'):
                    GitHub(token='fixture-token').get(self.PATH)
                make_opener.return_value.open.assert_called_once()
                sleep.assert_not_called()

    def test_authentication_and_nontransient_http_errors_do_not_retry(self):
        for code in (302, 401, 403, 429, 500):
            error = self.http_error(code)
            with self.subTest(code=code), patch('artifact_io.urllib.request.build_opener') as make_opener, \
                    patch('artifact_io.time.sleep') as sleep:
                make_opener.return_value.open.side_effect = error
                with self.assertRaisesRegex(ValueError, f'GitHub GET failed: HTTP {code}'):
                    GitHub(token='fixture-token').get(self.PATH)
                make_opener.return_value.open.assert_called_once()
                self.assertTrue(error.fp.closed)
                sleep.assert_not_called()

    def test_mutations_binary_requests_and_uploads_do_not_retry(self):
        path = '/repos/OnlineMo/MeloX-Watch/releases'
        cases = [('POST', {'tag_name': 'fixture'}, False, False),
                 ('PUT', {'fixture': True}, False, False),
                 ('POST', b'fixture', True, True), ('GET', None, True, False)]
        for method, data, binary, upload in cases:
            with self.subTest(method=method, binary=binary, upload=upload), \
                    patch('artifact_io.urllib.request.build_opener') as make_opener, patch('artifact_io.time.sleep') as sleep:
                make_opener.return_value.open.side_effect = self.http_error(503)
                with self.assertRaisesRegex(ValueError, f'GitHub {method} failed: HTTP 503'):
                    GitHub(token='fixture-token').request(method, path, data, binary=binary, upload=upload)
                make_opener.return_value.open.assert_called_once()
                sleep.assert_not_called()

    def test_payload_validation_and_cancellation_do_not_retry(self):
        for payload, failure in ((b'not JSON', json.JSONDecodeError), (b'{} ', ValueError)):
            with self.subTest(payload=payload), patch('artifact_io.urllib.request.build_opener') as make_opener, \
                    patch('artifact_io.MAX_ARCHIVE_BYTES', 2 if failure is ValueError else 100), \
                    patch('artifact_io.time.sleep') as sleep:
                make_opener.return_value.open.return_value = io.BytesIO(payload)
                with self.assertRaises(failure):
                    GitHub(token='fixture-token').get(self.PATH)
                make_opener.return_value.open.assert_called_once()
                sleep.assert_not_called()
        response = MagicMock()
        response.__enter__.return_value = response
        response.read.side_effect = KeyboardInterrupt()
        with patch('artifact_io.urllib.request.build_opener') as make_opener, patch('artifact_io.time.sleep') as sleep:
            make_opener.return_value.open.return_value = response
            with self.assertRaises(KeyboardInterrupt):
                GitHub(token='fixture-token').get(self.PATH)
            make_opener.return_value.open.assert_called_once()
            response.__exit__.assert_called_once()
            sleep.assert_not_called()


class ReleaseAssetDownloadTests(unittest.TestCase):
    def test_release_asset_requests_binary_representation_and_keeps_original_bytes(self):
        original = b'\x00\xfforiginal release asset\n'
        metadata = b'{"id":456,"name":"watch-release.apk"}'

        def response_for(request, timeout):
            # 按协商表示模拟HTTP响应，防止直接返回fixture掩盖媒体类型错误。
            return io.BytesIO(original if request.get_header('Accept') == 'application/octet-stream' else metadata)

        with patch('artifact_io.urllib.request.build_opener') as make_opener:
            make_opener.return_value.open.side_effect = response_for
            self.assertEqual(GitHub(token='fixture-token').download_release_asset(456), original)
            make_opener.assert_called_once_with(NoRedirect)
            request = make_opener.return_value.open.call_args.args[0]
            self.assertEqual(request.full_url, 'https://api.github.com/repos/OnlineMo/MeloX-Watch/releases/assets/456')
            self.assertEqual(request.get_header('Accept'), 'application/octet-stream')
            self.assertEqual(request.get_header('Authorization'), 'Bearer fixture-token')
            self.assertEqual(request.get_header('X-github-api-version'), '2022-11-28')

    def test_existing_watch_phone_and_snapshot_hashes_use_the_binary_http_path(self):
        from release import verify_existing_assets

        originals = {'watch-release.apk': b'original watch', 'phone-release.apk': b'original phone',
                     'snapshot.bundle': b'original snapshot objects'}
        assets = [{'id': index, 'name': name} for index, name in enumerate(originals, start=1)]
        client = GitHub(token='fixture-token')
        client.pages = MagicMock(return_value=assets)

        def response_for(request, timeout):
            asset = assets[int(request.full_url.rsplit('/', 1)[1]) - 1]
            original = originals[asset['name']]
            return io.BytesIO(original if request.get_header('Accept') == 'application/octet-stream'
                              else json.dumps(asset).encode())

        with tempfile.TemporaryDirectory() as temporary, patch('artifact_io.urllib.request.build_opener') as make_opener:
            paths = {name: Path(temporary) / name for name in originals}
            for name, path in paths.items():
                path.write_bytes(originals[name])
            make_opener.return_value.open.side_effect = response_for
            self.assertEqual(verify_existing_assets(client, 12, paths), set(originals))
            client.pages.assert_called_once_with('/releases/12/assets')
            self.assertEqual([call.args[0].full_url for call in make_opener.return_value.open.call_args_list],
                             ['https://api.github.com/repos/OnlineMo/MeloX-Watch/releases/assets/' + str(index)
                              for index in range(1, 4)])

    def test_release_asset_https_redirect_does_not_forward_authorization(self):
        path = '/repos/OnlineMo/MeloX-Watch/releases/assets/456'
        signed_url = 'https://release.example.invalid/watch-release.apk?signature=fixture'
        response = MagicMock()
        response.__enter__.return_value = response
        response.read.return_value = b'original release asset'
        redirect = urllib.error.HTTPError('https://api.github.com' + path, 302, 'Found',
                                          {'Location': signed_url}, None)
        with patch('artifact_io.urllib.request.build_opener') as make_opener, \
                patch('artifact_io.urllib.request.urlopen', return_value=response) as signed_open:
            make_opener.return_value.open.side_effect = redirect
            self.assertEqual(GitHub(token='fixture-token').download_release_asset(456), b'original release asset')
            request = make_opener.return_value.open.call_args.args[0]
            self.assertEqual(request.get_header('Accept'), 'application/octet-stream')
            self.assertEqual(request.get_header('Authorization'), 'Bearer fixture-token')
            signed_open.assert_called_once_with(signed_url, timeout=60)
            response.read.assert_called_once_with(MAX_ARCHIVE_BYTES + 1)

    def test_release_asset_non_https_redirect_is_rejected_before_external_request(self):
        for location in ('http://release.example.invalid/asset', 'ftp://release.example.invalid/asset', ''):
            redirect = urllib.error.HTTPError('https://api.github.com/repos/OnlineMo/MeloX-Watch/releases/assets/456',
                                              302, 'Found', {'Location': location}, None)
            with self.subTest(location=location), patch('artifact_io.urllib.request.build_opener') as make_opener, \
                    patch('artifact_io.urllib.request.urlopen') as signed_open:
                make_opener.return_value.open.side_effect = redirect
                with self.assertRaisesRegex(ValueError, 'redirect must use HTTPS'):
                    GitHub(token='fixture-token').download_release_asset(456)
                signed_open.assert_not_called()

    def test_release_asset_size_bound_applies_to_direct_and_redirected_bytes(self):
        for redirected in (False, True):
            response = MagicMock()
            response.__enter__.return_value = response
            response.read.return_value = b'012345678'
            with self.subTest(redirected=redirected), patch('artifact_io.MAX_ARCHIVE_BYTES', 8), \
                    patch('artifact_io.urllib.request.build_opener') as make_opener, \
                    patch('artifact_io.urllib.request.urlopen', return_value=response) as signed_open:
                if redirected:
                    make_opener.return_value.open.side_effect = urllib.error.HTTPError(
                        'https://api.github.com/repos/OnlineMo/MeloX-Watch/releases/assets/456', 302, 'Found',
                        {'Location': 'https://release.example.invalid/asset'}, None)
                else:
                    make_opener.return_value.open.return_value = response
                with self.assertRaisesRegex(ValueError, 'exceeds size limit'):
                    GitHub(token='fixture-token').download_release_asset(456)
                response.read.assert_called_once_with(9)
                if not redirected:
                    signed_open.assert_not_called()

    def test_release_asset_id_must_be_one_positive_integer_before_http(self):
        with patch('artifact_io.urllib.request.build_opener') as make_opener:
            for asset_id in (0, -1, True, '456', 456.0, '/repos/other/repo/releases/assets/456'):
                with self.subTest(asset_id=asset_id), self.assertRaisesRegex(ValueError, 'Invalid release asset ID'):
                    GitHub(token='fixture-token').download_release_asset(asset_id)
            make_opener.assert_not_called()


class ArtifactBoundaryTests(unittest.TestCase):
    def test_invalid_existing_signatures_cannot_be_treated_as_unsigned(self):
        with tempfile.TemporaryDirectory() as temporary:
            apk = Path(temporary) / 'fixture.apk'
            apk.write_bytes(archive_bytes({'AndroidManifest.xml': b'fixture'}))
            require_no_signature_blocks(apk)
            apk.write_bytes(archive_bytes({'AndroidManifest.xml': b'fixture', 'META-INF/CERT.RSA': b'broken'}))
            with self.assertRaisesRegex(ValueError, 'v1 signature'):
                require_no_signature_blocks(apk)

    def test_signing_rejects_pr_fork_ref_and_nonowner_rerun(self):
        trusted_context('Cloud build', ENV)
        for changes in [{'GITHUB_EVENT_NAME': 'pull_request'}, {'GITHUB_REF': 'refs/heads/topic'},
                        {'GITHUB_REPOSITORY': 'other/MeloX-Watch'}, {'GITHUB_TRIGGERING_ACTOR': 'other'},
                        {'GITHUB_WORKFLOW': 'Untrusted'}, {'GITHUB_SHA': ''}]:
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                trusted_context('Cloud build', ENV | changes)

    def test_owner_environment_ids_cannot_be_replaced_by_matching_logins(self):
        trusted_context('Cloud build', ENV)
        for key in ('GITHUB_ACTOR_ID', 'GITHUB_REPOSITORY_OWNER_ID'):
            for value in (None, '', '1', '143324986.0'):
                with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                    trusted_context('Cloud build', ENV | {key: value})
        with self.assertRaises(ValueError):
            trusted_context('Cloud build', ENV | {'GITHUB_REPOSITORY_OWNER': 'other'})

    def test_producing_actor_and_repository_owner_ids_are_strict_metadata_integers(self):
        validate_run(RUN, 2, SOURCE, RUN['path'], 'push', 'contribution', True)
        for field in ('actor', 'triggering_actor', 'repository-owner'):
            for value in (None, 1, True, 143324986.0, '143324986'):
                changed = copy.deepcopy(RUN)
                record = changed['repository']['owner'] if field == 'repository-owner' else changed[field]
                record['id'] = value
                with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                    validate_run(changed, 2, SOURCE, RUN['path'], 'push', 'contribution', True)
        for value in (None, {'login': 'other', 'id': 143324986}):
            changed = copy.deepcopy(RUN)
            changed['repository']['owner'] = value
            with self.subTest(owner=value), self.assertRaises(ValueError):
                validate_run(changed, 2, SOURCE, RUN['path'], 'push', 'contribution', True)

    def test_secret_injection_stops_before_preflight_or_gradle(self):
        for name in ('SIGNING_KEY_B64', 'SIGNING_PASSWORD', 'RELEASE_KEYSTORE_B64', 'CI_DEBUG_STORE_PASSWORD'):
            with self.subTest(name=name), patch.dict(os.environ, ENV | {name: 'test-marker'}, clear=True), \
                    patch.object(build, 'check') as preflight, patch.object(build, 'run_gradle') as process:
                with self.assertRaisesRegex(ValueError, 'must not receive'):
                    build.build('debug')
                preflight.assert_not_called()
                process.assert_not_called()
        no_signing_secrets({})

    def test_completed_attempt_is_checked_independently_of_current_rerun(self):
        validate_run(RUN, 2, SOURCE, RUN['path'], 'push', 'contribution', True)
        for changes in [{'head_sha': 'b' * 40}, {'run_attempt': 3}, {'conclusion': 'failure'},
                        {'triggering_actor': {'login': 'other'}}, {'event': 'pull_request'},
                        {'repository': {'full_name': 'fork/MeloX-Watch'}}]:
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                validate_run(RUN | changes, 2, SOURCE, RUN['path'], 'push', 'contribution', True)

    def test_archive_rejects_traversal_symlink_extra_file_and_wrong_checksum(self):
        data = b'APK bytes are not executed'
        digest = hashlib.sha256(data).hexdigest()
        good = {'watch-debug.apk': data, 'SHA256SUMS': digest + '  watch-debug.apk\n'}
        with tempfile.TemporaryDirectory() as temporary:
            unpack_data(archive_bytes(good), Path(temporary) / 'good', set(good))
            failures = [good | {'../escape': b'x'}, good | {'script.py': b'x'},
                        good | {'watch-debug.apk': b'altered'}, good | {'SHA256SUMS': ''}]
            for index, files in enumerate(failures):
                with self.subTest(index=index), self.assertRaises(ValueError):
                    unpack_data(archive_bytes(files), Path(temporary) / str(index), set(good))
            buffer = io.BytesIO()
            with zipfile.ZipFile(buffer, 'w') as archive:
                member = zipfile.ZipInfo('watch-debug.apk')
                member.external_attr = (stat.S_IFLNK | 0o777) << 16
                archive.writestr(member, b'/outside')
                archive.writestr('SHA256SUMS', good['SHA256SUMS'])
            with self.assertRaisesRegex(ValueError, 'symlinks'):
                unpack_data(buffer.getvalue(), Path(temporary) / 'symlink', set(good))

    def test_alternative_inventories_accept_only_one_complete_set(self):
        first = {'watch-release-arm64-v8a.apk': b'arm64', 'watch-release-armeabi-v7a.apk': b'armv7'}
        second = {'watch-release.apk': b'legacy'}
        def checksummed(files):
            return files | {'SHA256SUMS': ''.join(hashlib.sha256(data).hexdigest() + '  ' + name + '\n'
                                                 for name, data in files.items())}
        inventories = tuple(frozenset(files) | {'SHA256SUMS'} for files in (first, second))
        with tempfile.TemporaryDirectory() as temporary:
            for index, files in enumerate((first, second)):
                unpack_data(archive_bytes(checksummed(files)), Path(temporary) / str(index), inventories)
            for index, files in enumerate((first | second, {'watch-release-arm64-v8a.apk': b'arm64'},
                                           second | {'script.py': b'extra'})):
                with self.subTest(index=index), self.assertRaisesRegex(ValueError, 'artifact members'):
                    unpack_data(archive_bytes(checksummed(files)), Path(temporary) / ('bad' + str(index)), inventories)
            with self.assertRaisesRegex(ValueError, 'exact frozen sets'):
                unpack_data(archive_bytes(checksummed(first)), Path(temporary) / 'mutable', tuple(map(set, inventories)))

    def test_artifact_id_cannot_substitute_another_run_or_expired_archive(self):
        data = archive_bytes({'payload': b'x', 'SHA256SUMS': hashlib.sha256(b'x').hexdigest() + '  payload\n'})

        class Client:
            artifact = {'workflow_run': {'id': 123, 'head_sha': SOURCE}, 'name': 'unsigned-debug-123-2',
                        'expired': False, 'size_in_bytes': len(data), 'digest': 'sha256:' + hashlib.sha256(data).hexdigest()}

            def get(self, path):
                return RUN if '/attempts/' in path else self.artifact

            def pages(self, path, key):
                return [{'name': 'android-compile', 'conclusion': 'success'}]

            def download(self, path):
                return data

        with tempfile.TemporaryDirectory() as temporary:
            for index, changes in enumerate([{}, {'expired': True}, {'name': 'unsigned-debug-123-1'},
                                             {'workflow_run': {'id': 999, 'head_sha': SOURCE}}, {'digest': 'sha256:wrong'}]):
                client = Client()
                client.artifact = copy.deepcopy(Client.artifact) | changes
                def fetch():
                    return fetch_artifact(client, 456, run_id=123, attempt=2, source_sha=SOURCE,
                        workflow_path=RUN['path'], event='push', branch='contribution', job='android-compile',
                        name='unsigned-debug-123-2', destination=Path(temporary) / str(index),
                        allowed={'payload', 'SHA256SUMS'})
                if changes:
                    with self.subTest(changes=changes), self.assertRaises(ValueError):
                        fetch()
                else:
                    self.assertEqual(fetch()['id'], 456)

    def test_manifest_binds_version_mode_attempt_and_each_sha(self):
        manifest = {'schema_version': 1, 'repository': ENV['GITHUB_REPOSITORY'], 'source_sha': SOURCE,
                    'build_sha': SOURCE, 'run_id': 123, 'run_attempt': 2, 'event': 'push',
                    'ref': ENV['GITHUB_REF'], 'mode': 'debug', 'version': VERSION,
                    'artifacts': [{'file': 'watch-debug.apk', 'signing': 'unsigned'}]}
        with patch.dict(os.environ, ENV, clear=True):
            validate_manifest(manifest, 'debug', VERSION, SOURCE)
            for changes in [{'source_sha': 'b' * 40}, {'build_sha': 'b' * 40}, {'run_attempt': 1},
                            {'version': VERSION | {'versionCode': '26'}}, {'mode': 'release'}]:
                with self.subTest(changes=changes), self.assertRaises(ValueError):
                    validate_manifest(manifest | changes, 'debug', VERSION, SOURCE)

    def test_exact_package_and_diagnostic_flags_are_separate(self):
        debug = "package: name='io.github.onlinemo.meloxwatch.dev' versionCode='25' versionName='0.1.0'\napplication-debuggable\n"
        self.assertEqual(parse_badging(debug, ''), expected_identity('debug', VERSION))
        self.assertNotEqual(parse_badging(debug.replace('onlinemo', 'other'), ''), expected_identity('debug', VERSION))
        profile = 'E: manifest\n  E: application\n    E: profileable\n      A: android:shell(0x01010601)=(type 0x12)0xffffffff\n'
        release = debug.replace('.dev', '').replace('application-debuggable\n', '')
        self.assertNotEqual(parse_badging(release, profile), expected_identity('release', VERSION))
        self.assertEqual(parse_badging(release.replace('meloxwatch', 'meloxwatch.diagnostic'), profile),
                         expected_identity('diagnostic', VERSION))


class SigningOutputTests(unittest.TestCase):
    def sign_fixture(self, root, unexpected_sidecar=False):
        input_directory = root / 'signing-input'
        input_directory.mkdir()
        (input_directory / 'watch-debug.apk').write_bytes(b'unsigned fixture bytes')
        manifest = {'mode': 'debug', 'artifacts': [{
            'file': 'watch-debug.apk', 'signing': 'unsigned',
            'sha256': hashlib.sha256(b'unsigned fixture bytes').hexdigest(),
            'identity': expected_identity('debug', VERSION),
        }]}
        (input_directory / 'build-manifest.json').write_text(json.dumps(manifest), encoding='utf-8')
        write_checksums(input_directory)
        (root / 'verified-signing-input.json').write_text(json.dumps({
            'manifest': manifest, 'input_artifact': {'id': 456},
        }), encoding='utf-8')
        (root / '.ci').mkdir()
        (root / '.ci/signing-certificates.json').write_text(json.dumps({'debug': 'a' * 64}), encoding='utf-8')
        (root / 'temporary').mkdir()

        def signer_tool(arguments):
            if Path(arguments[0]).name == 'zipalign':
                Path(arguments[-1]).write_bytes(Path(arguments[-2]).read_bytes())
            else:
                target = Path(arguments[arguments.index('--out') + 1])
                target.write_bytes(b'signed fixture bytes')
                # 模拟真实默认行为及工具意外输出；不执行APK或任何Android工具。
                v4_disabled = '--v4-signing-enabled' in arguments and arguments[arguments.index('--v4-signing-enabled') + 1] == 'false'
                if unexpected_sidecar or not v4_disabled:
                    target.with_name(target.name + '.idsig').write_bytes(b'sidecar fixture')

        fixture_environment = ENV | {
            'SIGNING_KEY_B64': 'Zml4dHVyZS1ub3QtYS1yZWFsLWtleQ==',
            'SIGNING_PASSWORD': 'fixture-not-a-real-password', 'RUNNER_TEMP': str(root / 'temporary'),
        }
        with patch.dict(os.environ, fixture_environment, clear=True), patch.object(sign, 'ROOT', root), \
                patch.object(sign, 'properties', return_value={}), patch.object(sign, 'build_tools', return_value=root / 'tools'), \
                patch.object(sign, 'run_tool', side_effect=signer_tool), patch.object(sign, 'certificate', return_value='a' * 64), \
                patch.object(sign, 'inspect_apk'):
            sign.sign('debug')

    def test_signed_output_roundtrips_through_the_original_archive_contract(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            self.sign_fixture(root)
            output = root / 'signed-artifacts'
            files = {path.name: path.read_bytes() for path in output.iterdir()}
            expected_files = {'watch-debug.apk', 'build-manifest.json', 'SHA256SUMS'}
            self.assertEqual(set(files), expected_files)
            unpack_data(archive_bytes(files), root / 'downloaded-original', expected_files)
            manifest = json.loads(files['build-manifest.json'])
            entry = manifest['artifacts'][0]
            self.assertEqual(entry['signing'], 'stable')
            self.assertEqual(entry['unsigned_sha256'], hashlib.sha256(b'unsigned fixture bytes').hexdigest())
            self.assertEqual(entry['sha256'], hashlib.sha256(files['watch-debug.apk']).hexdigest())
            self.assertEqual(manifest['input_artifact'], {'id': 456})

    def test_unexpected_signer_file_stops_before_manifest_or_checksum_publication(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            with self.assertRaisesRegex(ValueError, 'Signing produced unexpected files'):
                self.sign_fixture(root, unexpected_sidecar=True)
            self.assertFalse((root / 'signed-artifacts/build-manifest.json').exists())
            self.assertFalse((root / 'signed-artifacts/SHA256SUMS').exists())


if __name__ == '__main__':
    unittest.main()
