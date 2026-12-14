"""Exercise the real formal protection reader with synthetic read-only API responses."""
import copy
import unittest

import release_evidence


APPROVAL, HEAD = 'a' * 40, 'b' * 40
TAG = 'v0.0.4'


def tag_rule(identifier=1):
    return {'id': identifier, 'target': 'tag', 'enforcement': 'active',
            'conditions': {'ref_name': {'include': ['refs/tags/v*'], 'exclude': []}},
            'rules': [{'type': 'update'}, {'type': 'deletion'}], 'bypass_actors': []}


class ReadOnlyClient:
    def __init__(self, rules):
        self.rules = copy.deepcopy(rules)
        self.requests, self.detail_reads, self.graphql_queries = [], [], []

    def request(self, method, route):
        self.requests.append((method, route))
        if (method, route) != ('GET', '/repos/OnlineMo/MeloX-Watch'):
            raise AssertionError('Protection verification attempted a mutation or an unrelated request')
        return {'private': False}

    def pages(self, route, key=None):
        if route == '/commits/' + APPROVAL + '/check-runs':
            return [{'name': 'cloud-gate', 'id': 1, 'conclusion': 'success',
                     'app': {'id': 15368, 'slug': 'github-actions'}}]
        if route == '/commits/' + APPROVAL + '/pulls':
            return [{'merged_at': 'synthetic', 'merge_commit_sha': APPROVAL, 'base': {'ref': 'main'},
                     'head': {'ref': 'contribution', 'sha': HEAD,
                              'repo': {'full_name': 'OnlineMo/MeloX-Watch'}},
                     'user': {'login': 'OnlineMo'}}]
        if route == '/commits/' + HEAD + '/check-runs':
            return [{'name': 'pr-policy', 'id': 1, 'conclusion': 'success',
                     'app': {'id': 15368, 'slug': 'github-actions'}}]
        if route == '/rulesets?includes_parents=true':
            return [{'id': rule['id']} for rule in self.rules]
        raise AssertionError(route)

    def get(self, route):
        for rule in self.rules:
            if route == '/rulesets/' + str(rule['id']):
                self.detail_reads.append(rule['id'])
                return copy.deepcopy(rule)
        raise AssertionError(route)

    def graphql(self, query):
        if query != release_evidence.PROTECTION_QUERY:
            raise AssertionError('Unexpected protection query')
        self.graphql_queries.append(query)
        base = {'isAdminEnforced': True, 'allowsForcePushes': False, 'allowsDeletions': False,
                'requiresConversationResolution': True, 'requiresApprovingReviews': True,
                'requiredApprovingReviewCount': 0, 'requiresCodeOwnerReviews': False,
                'requireLastPushApproval': False, 'requiresStatusChecks': True, 'requiresStrictStatusChecks': True,
                'requiredStatusChecks': [{'context': name, 'app': {'databaseId': 15368, 'slug': 'github-actions'}}
                                         for name in ('cloud-gate', 'pr-policy')],
                'bypassPullRequestAllowances': {'totalCount': 0}, 'bypassForcePushAllowances': {'totalCount': 0},
                'branchProtectionRuleConflicts': {'totalCount': 0}}
        return {'repository': {branch: {'branchProtectionRule': dict(base, pattern=branch)}
                               for branch in ('main', 'contribution')}}


class FormalTagProtectionTests(unittest.TestCase):
    def test_independent_clients_reject_routes_outside_their_actual_read_permissions(self):
        class ChecksClient(ReadOnlyClient):
            def pages(self, route, key=None):
                if not route.startswith('/commits/'):
                    raise AssertionError('Checks client cannot read protection rules')
                return super().pages(route, key)

            def request(self, *args):
                raise AssertionError('Checks client cannot read protection metadata')

            def graphql(self, *args):
                raise AssertionError('Checks client cannot query branch protection')

            def get(self, *args):
                raise AssertionError('Checks client cannot read ruleset details')

        class ProtectionClient(ReadOnlyClient):
            def pages(self, route, key=None):
                if route != '/rulesets?includes_parents=true':
                    raise AssertionError('Protection App cannot read checks or pull requests')
                return super().pages(route, key)

        checks = ChecksClient([])
        reader = ProtectionClient([tag_rule()])
        self.assertEqual(release_evidence.verify_protections(checks, APPROVAL, TAG, protection_client=reader),
                         {'github_actions_app_id': 15368, 'branches': ['main', 'contribution'], 'tag': TAG})
        self.assertEqual(reader.detail_reads, [1])
        self.assert_read_only(reader)

    def assert_read_only(self, client):
        self.assertEqual(client.requests, [('GET', '/repos/OnlineMo/MeloX-Watch')])
        self.assertEqual(len(client.graphql_queries), 1)

    def test_explicit_empty_actor_list_preserves_the_complete_protection_path(self):
        client = ReadOnlyClient([tag_rule()])
        self.assertEqual(release_evidence.verify_protections(client, APPROVAL, TAG),
                         {'github_actions_app_id': 15368, 'branches': ['main', 'contribution'], 'tag': TAG})
        self.assertEqual(client.detail_reads, [1])
        self.assert_read_only(client)

    def test_missing_null_false_or_wrong_shape_actor_metadata_cannot_authorize(self):
        cases = [None, False, 0, 0.0, '', {}, ()]
        for value in cases:
            with self.subTest(value=value):
                rule = tag_rule()
                rule['bypass_actors'] = value
                client = ReadOnlyClient([rule])
                with self.assertRaisesRegex(ValueError, 'bypass actor metadata'):
                    release_evidence.verify_protections(client, APPROVAL, TAG)
                self.assert_read_only(client)
        rule = tag_rule()
        del rule['bypass_actors']
        client = ReadOnlyClient([rule])
        with self.assertRaisesRegex(ValueError, 'bypass actor metadata'):
            release_evidence.verify_protections(client, APPROVAL, TAG)
        self.assert_read_only(client)

    def test_nonempty_actor_list_cannot_authorize(self):
        rule = tag_rule()
        rule['bypass_actors'] = [{'actor_id': 42, 'actor_type': 'Integration', 'bypass_mode': 'always'}]
        client = ReadOnlyClient([rule])
        with self.assertRaisesRegex(ValueError, 'bypass actor metadata'):
            release_evidence.verify_protections(client, APPROVAL, TAG)
        self.assert_read_only(client)

    def test_another_complete_rule_cannot_hide_unknown_matching_actor_metadata(self):
        unknown = tag_rule(2)
        del unknown['bypass_actors']
        client = ReadOnlyClient([tag_rule(), unknown])
        with self.assertRaisesRegex(ValueError, 'bypass actor metadata'):
            release_evidence.verify_protections(client, APPROVAL, TAG)
        self.assertEqual(client.detail_reads, [1, 2])
        self.assert_read_only(client)

    def test_unknown_actor_metadata_outside_the_target_tag_keeps_its_scope(self):
        unrelated = tag_rule(2)
        unrelated['conditions']['ref_name']['exclude'] = ['refs/tags/' + TAG]
        del unrelated['bypass_actors']
        client = ReadOnlyClient([unrelated, tag_rule()])
        self.assertEqual(release_evidence.verify_protections(client, APPROVAL, TAG)['tag'], TAG)
        self.assert_read_only(client)


if __name__ == '__main__':
    unittest.main()
