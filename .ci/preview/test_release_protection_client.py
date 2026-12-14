"""Security boundaries for the independent preview protection reader; no network calls."""
import copy
import io
import json
import os
from pathlib import Path
import sys
import unittest
from unittest.mock import MagicMock, patch

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts/ci'))
sys.path.insert(0, str(Path(__file__).resolve().parent))
from release_protection_client import (ACTION_ENV, PREFIX, PROTECTION_QUERY, STAGES, TAG_BYPASS_COUNT_QUERY, TOKEN_ENV, ProtectionClient,
                                       ProtectionReadError, ReadOnlyProtectionClient, protection_error_category)

SOURCE, HEAD = 'a' * 40, 'b' * 40
# Synthetic JWT-shaped credentials exercise punctuation in both selected header paths.
READER_TOKEN = 'eyJhbGciOiJIUzI1NiJ9.fixture-reader.signature-with-dashes'
WRITER_TOKEN = 'eyJhbGciOiJIUzI1NiJ9.fixture-writer.signature-with-dashes'


class Origin:
    token = WRITER_TOKEN

    def __init__(self):
        self.calls = []

    def request(self, method, path):
        self.calls.append((method, path))
        return {'private': False}

    def pages(self, path, key=None):
        self.calls.append(('pages', path, key))
        if path.endswith('/pulls'):
            return [{'merged_at': '2026-12-13T00:00:00Z', 'merge_commit_sha': SOURCE,
                     'base': {'ref': 'main'}, 'head': {'ref': 'contribution', 'sha': HEAD,
                     'repo': {'full_name': 'OnlineMo/MeloX-Watch'}}, 'user': {'login': 'OnlineMo'}}]
        return [{'id': 7, 'name': 'cloud-gate' if SOURCE in path else 'pr-policy',
                 'conclusion': 'success', 'app': {'id': 15368, 'slug': 'github-actions'}}]


def rule(branch):
    return {'pattern': branch, 'isAdminEnforced': True, 'allowsForcePushes': False, 'allowsDeletions': False,
        'requiresConversationResolution': True, 'requiresApprovingReviews': True, 'requiredApprovingReviewCount': 0,
        'requiresCodeOwnerReviews': False, 'requireLastPushApproval': False, 'requiresStatusChecks': True,
        'requiresStrictStatusChecks': True, 'bypassPullRequestAllowances': {'totalCount': 0},
        'bypassForcePushAllowances': {'totalCount': 0}, 'branchProtectionRuleConflicts': {'totalCount': 0},
        'requiredStatusChecks': [{'context': name, 'app': {'databaseId': 15368, 'slug': 'github-actions'}}
                                 for name in ('cloud-gate', 'pr-policy')]}


def tag_bypass_proof(count=0, ruleset_id=1):
    return {'data': {'repository': {'nameWithOwner': 'OnlineMo/MeloX-Watch',
        'ruleset': {'databaseId': ruleset_id, 'bypassActors': {'totalCount': count}}}}}


class ReaderFixture:
    def __init__(self):
        self.calls = []
        self.branches = {branch: {'branchProtectionRule': rule(branch)} for branch in ('main', 'contribution')}
        self.ruleset = {'id': 1, 'target': 'tag', 'enforcement': 'active', 'bypass_actors': [],
            'conditions': {'ref_name': {'include': ['refs/tags/preview-0.0.3'], 'exclude': []}},
            'rules': [{'type': 'update'}, {'type': 'deletion'}]}
        self.tag_bypass = None

    def read(self, path, *, query=None, variables=None):
        self.calls.append((path, query))
        if query == TAG_BYPASS_COUNT_QUERY:
            if path != '/graphql' or variables != {'rulesetId': 1}:
                raise AssertionError('Unexpected tag count query')
            return copy.deepcopy(self.tag_bypass)
        if query is not None:
            self.assert_query(query)
            return {'data': {'repository': copy.deepcopy(self.branches)}}
        if '/rulesets?' in path:
            return [{'id': 1}]
        return copy.deepcopy(self.ruleset)

    @staticmethod
    def assert_query(query):
        if query != PROTECTION_QUERY:
            raise AssertionError('Unexpected fixture query')


class ProtectionReaderTests(unittest.TestCase):
    def setUp(self):
        self.output = io.StringIO()
        replacement = patch('sys.stdout', self.output)
        replacement.start()
        self.addCleanup(replacement.stop)

    def client(self, action='success'):
        origin = Origin()
        with patch.dict(os.environ, {TOKEN_ENV: READER_TOKEN if action == 'success' else '',
                                   ACTION_ENV: action, 'GH_TOKEN': WRITER_TOKEN}):
            client = ProtectionClient(origin)
            self.assertNotIn(TOKEN_ENV, os.environ)
            self.assertNotIn(ACTION_ENV, os.environ)
            self.assertEqual(os.environ['GH_TOKEN'], WRITER_TOKEN)
        return origin, client

    def test_credential_is_removed_even_when_not_independent(self):
        with patch.dict(os.environ, {TOKEN_ENV: WRITER_TOKEN, ACTION_ENV: 'success'}):
            with self.assertRaises(ProtectionReadError) as caught:
                ReadOnlyProtectionClient(WRITER_TOKEN)
            self.assertNotIn(TOKEN_ENV, os.environ)
        self.assertEqual(caught.exception.category, 'RELEASE_PROTECTION_CREDENTIAL_NOT_INDEPENDENT')

    def test_unsafe_or_out_of_bounds_credentials_are_rejected_before_network(self):
        invalid = ['x' * 19, 'x' * 2049] + [READER_TOKEN + suffix for suffix in
            (' ', '\t', '\r\n', '\x00', '\x1f', '\x7f', '\x80', '\u00e9')]
        for action in ('success', 'skipped'):
            for credential in invalid:
                with self.subTest(action=action, length=len(credential)):
                    # A plain fixture reaches validation before the OS rejects an embedded NUL.
                    with patch.object(os, 'environ', {TOKEN_ENV: credential if action == 'success' else '',
                                                     ACTION_ENV: action}):
                        with patch('urllib.request.build_opener') as opener:
                            with self.assertRaises(ProtectionReadError) as caught:
                                ReadOnlyProtectionClient(WRITER_TOKEN if action == 'success' else credential)
                            opener.assert_not_called()
                        self.assertNotIn(TOKEN_ENV, os.environ)
                        self.assertNotIn(ACTION_ENV, os.environ)
                    self.assertEqual(caught.exception.category, 'RELEASE_PROTECTION_CREDENTIAL_MISSING_OR_INVALID')

    def test_reader_rejects_writes_foreign_routes_and_queries_without_network(self):
        _, client = self.client()
        reader = client._reader
        with patch('urllib.request.build_opener') as opener:
            for method in ('POST', 'PUT', 'PATCH', 'DELETE'):
                with self.assertRaises(ProtectionReadError):
                    reader.request(method, PREFIX + '/rulesets/1')
            for path in ('/repos/other/repository/rulesets/1', PREFIX + '/releases',
                         PREFIX + '/rulesets?includes_parents=true&per_page=100&page=101'):
                with self.assertRaises(ProtectionReadError):
                    reader.request('GET', path)
            for query in ('mutation { deleteRepository { clientMutationId } }', PROTECTION_QUERY + '\n'):
                with self.assertRaises(ProtectionReadError):
                    reader.graphql(query)
            opener.assert_not_called()

    def test_full_live_policy_uses_origin_and_reader_separately(self):
        _, old_version_client = self.client()
        with patch.object(ReadOnlyProtectionClient, '_read') as read:
            with self.assertRaises(ProtectionReadError):
                old_version_client.verify(SOURCE, 'preview-0.0.2')
            read.assert_not_called()
        for action in ('success', 'skipped'):
            origin, client = self.client(action)
            fixture = ReaderFixture()
            with patch.object(ReadOnlyProtectionClient, '_read', side_effect=fixture.read):
                result = client.verify(SOURCE, 'preview-0.0.3')
            self.assertEqual(result['branches'], ['main', 'contribution'])
            self.assertEqual(client._reader._token, READER_TOKEN if action == 'success' else WRITER_TOKEN)
            self.assertEqual(origin.calls, [('GET', PREFIX),
                ('pages', '/commits/' + SOURCE + '/check-runs', 'check_runs'),
                ('pages', '/commits/' + SOURCE + '/pulls', None),
                ('pages', '/commits/' + HEAD + '/check-runs', 'check_runs')])
            self.assertEqual([path for path, _ in fixture.calls], ['/graphql',
                PREFIX + '/rulesets?includes_parents=true&per_page=100&page=1', PREFIX + '/rulesets/1'])

    def test_configured_app_cannot_select_github_token_after_failure(self):
        _, client = self.client()
        with patch.object(ReadOnlyProtectionClient, '_read', side_effect=ProtectionReadError(
                'RELEASE_PROTECTION_HTTP_DENIED', 'FULL_BRANCH_QUERY')) as read:
            with self.assertRaises(ProtectionReadError):
                client.verify(SOURCE, 'preview-0.0.3')
            self.assertEqual(read.call_count, 1)
        self.assertEqual(client._reader._token, READER_TOKEN)
        with patch.dict(os.environ, {TOKEN_ENV: '', ACTION_ENV: 'success'}):
            with self.assertRaises(ProtectionReadError):
                ReadOnlyProtectionClient(WRITER_TOKEN)
            self.assertNotIn(TOKEN_ENV, os.environ)

    def test_transport_sends_only_reader_credential_to_fixed_github_routes(self):
        _, client = self.client()
        fixture = ReaderFixture()
        response = MagicMock()
        response.__enter__.return_value.read.side_effect = [json.dumps(fixture.ruleset).encode(),
            json.dumps({'data': {'repository': fixture.branches}}).encode()]
        with patch('urllib.request.build_opener') as opener:
            opener.return_value.open.return_value = response
            client.get('/rulesets/1')
            client.graphql(PROTECTION_QUERY)
            requests = [call.args[0] for call in opener.return_value.open.call_args_list]
        self.assertEqual([request.full_url for request in requests],
            ['https://api.github.com' + PREFIX + '/rulesets/1', 'https://api.github.com/graphql'])
        self.assertEqual([request.get_method() for request in requests], ['GET', 'POST'])
        self.assertTrue(all(request.get_header('Authorization') == 'Bearer ' + READER_TOKEN for request in requests))
        self.assertEqual(json.loads(requests[1].data), {'query': PROTECTION_QUERY})

    def test_hidden_actor_list_cannot_pass_as_empty(self):
        _, client = self.client()
        fixture = ReaderFixture()
        del fixture.ruleset['bypass_actors']
        with patch.object(ReadOnlyProtectionClient, '_read', side_effect=fixture.read):
            with self.assertRaises(ProtectionReadError) as caught:
                client.verify(SOURCE, 'preview-0.0.3')
        self.assertEqual(caught.exception.category, 'RELEASE_PROTECTION_BYPASS_VISIBILITY_REQUIRED')

    def test_hidden_tag_actor_list_requires_exact_read_only_zero_count(self):
        _, client = self.client()
        fixture = ReaderFixture()
        del fixture.ruleset['bypass_actors']
        fixture.tag_bypass = tag_bypass_proof()
        with patch.object(ReadOnlyProtectionClient, '_read', side_effect=fixture.read):
            result = client.verify(SOURCE, 'preview-0.0.3')
        self.assertEqual(result['branches'], ['main', 'contribution'])
        self.assertEqual(fixture.calls[-1], ('/graphql', TAG_BYPASS_COUNT_QUERY))
        response = MagicMock()
        response.__enter__.return_value.read.side_effect = [json.dumps(fixture.ruleset).encode(),
                                                          json.dumps(fixture.tag_bypass).encode()]
        with patch('urllib.request.build_opener') as opener:
            opener.return_value.open.return_value = response
            self.assertEqual(client.get('/rulesets/1')['bypass_actors'], [])
            requests = [call.args[0] for call in opener.return_value.open.call_args_list]
        self.assertEqual([request.full_url for request in requests],
                         ['https://api.github.com' + PREFIX + '/rulesets/1', 'https://api.github.com/graphql'])
        self.assertEqual([request.get_method() for request in requests], ['GET', 'POST'])
        self.assertEqual(json.loads(requests[1].data),
                         {'query': TAG_BYPASS_COUNT_QUERY, 'variables': {'rulesetId': 1}})
        self.assertTrue(all(request.get_header('Authorization') == 'Bearer ' + READER_TOKEN for request in requests))

    def test_hidden_tag_actor_list_rejects_incomplete_or_nonzero_proofs(self):
        invalid = [None, {}, {'data': None}, {'errors': ['denied'], **tag_bypass_proof()},
                   {'errors': False, **tag_bypass_proof()}]
        invalid += [tag_bypass_proof(count=value) for value in (None, False, True, -1, 1, '0')]
        invalid += [tag_bypass_proof(ruleset_id=value) for value in (None, True, 2, '1')]
        foreign = tag_bypass_proof()
        foreign['data']['repository']['nameWithOwner'] = 'other/repository'
        invalid.append(foreign)
        for proof in invalid:
            with self.subTest(proof=proof):
                _, client = self.client()
                fixture = ReaderFixture()
                del fixture.ruleset['bypass_actors']
                fixture.tag_bypass = proof
                with patch.object(ReadOnlyProtectionClient, '_read', side_effect=fixture.read):
                    with self.assertRaises(ProtectionReadError) as caught:
                        client.get('/rulesets/1')
                self.assertEqual(caught.exception.category, 'RELEASE_PROTECTION_BYPASS_VISIBILITY_REQUIRED')
                self.assertEqual(client._reader._token, READER_TOKEN)
        for ruleset in ({'id': True, 'target': 'tag'}, {'id': 2, 'target': 'tag'},
                        {'id': 1, 'target': 'branch'}, {'id': 1, 'bypass_actors': None}):
            _, client = self.client()
            with patch.object(ReadOnlyProtectionClient, '_read', return_value=ruleset) as read:
                with self.assertRaises(ProtectionReadError):
                    client.get('/rulesets/1')
                self.assertEqual(read.call_count, 1)

    def test_tag_count_query_rejects_unsafe_variables_before_transport(self):
        _, client = self.client()
        with patch('urllib.request.build_opener') as opener:
            for variables in (None, {}, {'rulesetId': False}, {'rulesetId': 0}, {'rulesetId': -1},
                              {'rulesetId': 2147483648}, {'rulesetId': '1'}, {'rulesetId': 1, 'extra': 0}):
                with self.assertRaises(ProtectionReadError):
                    client._reader._read('/graphql', query=TAG_BYPASS_COUNT_QUERY, variables=variables)
            with self.assertRaises(ProtectionReadError):
                client._reader._read('/foreign', query=TAG_BYPASS_COUNT_QUERY, variables={'rulesetId': 1})
            opener.assert_not_called()

    def test_hidden_legacy_counts_and_unprotected_branch_are_rejected(self):
        for hidden in (True, False):
            _, client = self.client()
            fixture = ReaderFixture()
            current = fixture.branches['main']['branchProtectionRule']
            if hidden:
                del current['bypassPullRequestAllowances']
            else:
                current['requiresStrictStatusChecks'] = False
            with patch.object(ReadOnlyProtectionClient, '_read', side_effect=fixture.read):
                with self.assertRaises(ProtectionReadError) as caught:
                    client.verify(SOURCE, 'preview-0.0.3')
            self.assertEqual(caught.exception.category, 'RELEASE_PROTECTION_BYPASS_VISIBILITY_REQUIRED' if hidden
                             else 'RELEASE_PROTECTION_POLICY_REJECTED')

    def test_failure_category_never_returns_unrecognized_details(self):
        error = ProtectionReadError('fixture detail that must remain private')
        self.assertEqual(str(error), 'RELEASE_PROTECTION_INTERNAL_REJECTED')
        self.assertEqual(protection_error_category(error), 'RELEASE_PROTECTION_INTERNAL_REJECTED')
        self.assertEqual(protection_error_category(ValueError('fixture detail')), 'RELEASE_PREVIEW_OPERATION_FAILED')

    def test_diagnostics_use_fixed_stage_and_http_categories(self):
        origin, client = self.client('skipped')
        with patch.object(origin, 'request', side_effect=ValueError('GitHub GET failed: HTTP 403')):
            with self.assertRaises(ProtectionReadError) as caught:
                client.verify(SOURCE, 'preview-0.0.3')
        self.assertEqual(caught.exception.stage, 'ORIGIN_CHECKS')
        records = [json.loads(line) for line in self.output.getvalue().splitlines()]
        self.assertTrue(all(record['stage'] in STAGES for record in records))
        self.assertEqual(records[-1]['http'], 'HTTP_403')
        self.assertNotIn(READER_TOKEN, self.output.getvalue())
        self.assertNotIn(WRITER_TOKEN, self.output.getvalue())


if __name__ == '__main__':
    unittest.main()
