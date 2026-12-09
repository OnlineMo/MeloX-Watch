"""Synthetic preview write-boundary checks; no network, Android tools or publication."""
import copy
import datetime
import hashlib
import importlib.util
import json
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch

from build_applicability import application_changed, policy_changed

ROOT = Path(__file__).resolve().parents[2]


def load(name):
    specification = importlib.util.spec_from_file_location('preview_' + name, ROOT / '.ci/preview' / (name + '.py'))
    module = importlib.util.module_from_spec(specification)
    specification.loader.exec_module(module)
    return module


publisher, guards, site = load('publish'), load('guards'), load('site')
OLD, NEW, DIGEST = 'a' * 40, 'b' * 40, 'c' * 64


class ReleaseAssetClient:
    """Persistent fake REST state: deletes remove bytes, renames keep identity, downloads count."""
    def __init__(self, release):
        self.release = release
        self.assets, self.contents, self.writes = {}, {}, []
        self.next_id = 1
        self.corrupt_upload = False
        self.corrupt_download = False
        self.fail_rename = False

    def add(self, name, content):
        asset_id = self.next_id
        self.next_id += 1
        self.contents[asset_id] = content
        self.assets[asset_id] = {'id': asset_id, 'name': name, 'size': len(content), 'state': 'uploaded',
            'digest': 'sha256:' + hashlib.sha256(content).hexdigest(), 'download_count': 0}
        return asset_id

    def pages(self, route):
        if route != f'/releases/{self.release["id"]}/assets':
            raise AssertionError(route)
        return copy.deepcopy(list(self.assets.values()))

    def request(self, method, route, data=None, **kwargs):
        self.writes.append((method, route))
        if method == 'POST' and '/assets?name=' in route:
            name = route.split('?name=', 1)[1]
            if any(asset['name'] == name for asset in self.assets.values()):
                raise ValueError('Synthetic duplicate asset name')
            asset_id = self.add(name, data + b'corrupt' if self.corrupt_upload else data)
            return copy.deepcopy(self.assets[asset_id])
        asset_id = int(route.rsplit('/', 1)[1])
        if method == 'DELETE':
            del self.assets[asset_id]
            del self.contents[asset_id]
            return None
        if method == 'PATCH':
            if self.fail_rename:
                raise ValueError('Synthetic rename failure')
            if any(asset['name'] == data['name'] for asset in self.assets.values()):
                raise ValueError('Synthetic rename collision')
            self.assets[asset_id].update(data)
            return copy.deepcopy(self.assets[asset_id])
        raise AssertionError((method, route))

    def download_release_asset(self, asset_id):
        self.assets[asset_id]['download_count'] += 1
        content = self.contents[asset_id]
        return content + b'corrupt' if self.corrupt_download and publisher.STAGED_ASSET.fullmatch(self.assets[asset_id]['name']) else content


class PreviewPublicationTests(unittest.TestCase):
    def protection_fixture(self, config):
        rest = {**{key: {'enabled': enabled} for key, enabled in publisher.REST_FLAGS.items()},
            'required_status_checks': {'strict': True, 'contexts': ['cloud-gate', 'pr-policy'],
                'checks': [{'context': name, 'app_id': 15368} for name in ('cloud-gate', 'pr-policy')]},
            'required_pull_request_reviews': {'dismiss_stale_reviews': True, 'require_code_owner_reviews': False,
                'require_last_push_approval': False, 'required_approving_review_count': 0}}
        graphql = {'isAdminEnforced': True, 'allowsForcePushes': False, 'allowsDeletions': False,
            'requiresConversationResolution': True, 'requiresApprovingReviews': True, 'requiredApprovingReviewCount': 0,
            'requiresCodeOwnerReviews': False, 'requireLastPushApproval': False, 'requiresStatusChecks': True,
            'requiresStrictStatusChecks': True, 'requiredStatusChecks': [{'context': name,
                'app': {'databaseId': 15368, 'slug': 'github-actions'}} for name in ('cloud-gate', 'pr-policy')],
            'bypassPullRequestAllowances': {'totalCount': 0}, 'bypassForcePushAllowances': {'totalCount': 0},
            'branchProtectionRuleConflicts': {'totalCount': 0}}
        inventory = [{'id': pin['id'], 'name': pin['name'], 'source_type': 'Repository',
                      'source': 'OnlineMo/MeloX-Watch', 'target': 'tag', 'enforcement': 'active'}
                     for pin in config['protection_observation']['rulesets']]
        rulesets = [row | {'conditions': {'ref_name': {'include': [pin['include']], 'exclude': []}},
                          'rules': [{'type': 'update'}, {'type': 'deletion'}], 'bypass_actors': []}
                    for row, pin in zip(inventory, config['protection_observation']['rulesets'])]
        raw = {'rest': {branch: copy.deepcopy(rest) for branch in ('main', 'contribution')},
               'graphql': {'repository': {branch: {'branchProtectionRule': copy.deepcopy(graphql) | {'pattern': branch}}
                                          for branch in ('main', 'contribution')}},
               'inventory': inventory, 'rulesets': rulesets}
        snapshot = publisher.canonical_protections(config, raw['rest'], raw['graphql'], inventory, rulesets, 15368)
        return raw, snapshot

    def observation_fixture(self):
        issue_body = 'synthetic owner Issue context'
        config = {'first_preview_version': '0.0.1', 'protection_observation': {'schema_version': 2, 'issue_number': 110,
            'issue_body_sha256': hashlib.sha256(issue_body.encode()).hexdigest(),
            'max_age_seconds': 600, 'max_comment_delay_seconds': 30, 'max_comment_pages': 4,
            'github_actions_app_id': 15368, 'rulesets': copy.deepcopy(publisher.RULESET_PINS)}}
        _, snapshot = self.protection_fixture(config)
        selection = publisher.selected_watch(NEW, 11, 1, 22, DIGEST)
        statement = {'schema_version': 2, 'kind': publisher.OBSERVATION_KIND, 'repository': 'OnlineMo/MeloX-Watch',
            'issue_number': 110, 'owner': {'login': 'OnlineMo', 'id': 143324986}, 'publication_source_sha': OLD,
            'preview_version': '0.0.1', 'selection': selection, 'observed_settings': {'enabled': False, 'enforced_by_owner': False},
            'observed_protections': snapshot,
            'observed_at_utc': '2026-12-06T18:00:00Z', 'expires_at_utc': '2026-12-06T18:10:00Z',
            'hold_setting_unchanged': True, 'hold_evidence_unchanged': True,
            'hold_protections_unchanged': True, 'hold_publication_source_unchanged': True}
        issue = {'number': 110, 'state': 'open', 'repository_url': 'https://api.github.com/repos/OnlineMo/MeloX-Watch',
            'user': {'login': 'OnlineMo', 'id': 143324986}, 'body': issue_body, 'comments': 1,
            'updated_at': '2026-12-06T18:00:05Z'}
        comment = {'id': 41, 'user': {'login': 'OnlineMo', 'id': 143324986, 'type': 'User'},
            'author_association': 'OWNER', 'issue_url': 'https://api.github.com/repos/OnlineMo/MeloX-Watch/issues/110',
            'created_at': '2026-12-06T18:00:05Z', 'updated_at': '2026-12-06T18:00:05Z',
            'body': publisher.OBSERVATION_MARKER + '\n' + json.dumps(statement)}
        now = datetime.datetime(2026, 12, 6, 18, 0, 10, tzinfo=datetime.timezone.utc)
        return config, selection, statement, issue, comment, now

    def read_observation(self, config, selection, issue, comments, now):
        def public(route):
            return copy.deepcopy(comments if '/comments?' in route else issue)
        with patch.object(publisher, 'public_json', side_effect=public):
            return publisher.owner_observation(config, '0.0.1', OLD, selection, 15368, now=now)

    def test_owner_observation_exact_fresh_context_and_publish_seal(self):
        config, selection, statement, issue, comment, now = self.observation_fixture()
        seal = self.read_observation(config, selection, issue, [comment], now)
        self.assertEqual(seal['comment_id'], 41)
        self.assertEqual(seal['selection'], selection)
        manifest = {'source_sha': NEW, 'run_id': 11, 'run_attempt': 1, 'artifact_id': 22,
                    'preview_version': '0.0.1', 'watch': {'sha256': DIGEST}}
        with patch.object(publisher, 'owner_observation', return_value=seal):
            publisher.require_observation_seal(config, manifest, {'protection_observation': seal}, OLD, 15368)
            for replacement in (None, seal | {'comment_id': 42}, seal | {'comment_id': 41.0},
                                seal | {'body_sha256': 'd' * 64}, seal | {'observed_protections': {}}):
                with self.subTest(replacement=replacement), self.assertRaises(ValueError):
                    publisher.require_observation_seal(config, manifest, {'protection_observation': replacement}, OLD, 15368)

    def test_owner_observation_unknown_edited_stale_or_wrong_tuple_blocks(self):
        changes = [('observed_settings', {'enabled': True, 'enforced_by_owner': False}),
                   ('observed_settings', {'enabled': False}), ('observed_settings', {'enabled': False, 'enforced_by_owner': None}),
                   ('observed_settings', {'enabled': 0, 'enforced_by_owner': False}), ('publication_source_sha', NEW),
                   ('owner', {'login': 'OnlineMo', 'id': 143324986.0}), ('hold_evidence_unchanged', False),
                   ('hold_protections_unchanged', False), ('hold_publication_source_unchanged', False), ('schema_version', 1),
                   ('schema_version', True), ('expires_at_utc', '2026-12-06T18:10:01Z'),
                   ('observed_at_utc', '2026-12-06T18:00:06Z')]
        for key in ('run_id', 'run_attempt', 'artifact_id'):
            _, selection, *_ = self.observation_fixture()
            changes.append(('selection', selection | {key: float(selection[key])}))
        _, selection, *_ = self.observation_fixture()
        changes.extend([('selection', selection | {'run_attempt': True}),
                        ('selection', selection | {'source_sha': OLD}), ('selection', selection | {'watch_sha256': 'd' * 64})])
        for key, value in changes:
            config, selection, statement, issue, comment, now = self.observation_fixture()
            statement[key] = value
            comment['body'] = publisher.OBSERVATION_MARKER + '\n' + json.dumps(statement)
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                self.read_observation(config, selection, issue, [comment], now)
        config, selection, statement, issue, comment, now = self.observation_fixture()
        for change in ({'updated_at': '2026-12-06T18:00:06Z'}, {'user': {'login': 'other', 'id': 1, 'type': 'User'}},
                       {'created_at': '2026-12-06T18:00:31Z', 'updated_at': '2026-12-06T18:00:31Z'}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.read_observation(config, selection, issue, [comment | change], now)
        with self.assertRaises(ValueError):
            self.read_observation(config, selection, issue, [comment], now + datetime.timedelta(seconds=590))

    def test_owner_observation_complete_latest_extant_history_never_falls_back(self):
        config, selection, statement, issue, comment, now = self.observation_fixture()
        newer = comment | {'id': 42, 'body': 'Owner revoked or superseded this observation'}
        with self.assertRaises(ValueError):
            self.read_observation(config, selection, issue | {'comments': 2}, [comment, newer], now)
        for history, count in (([], 1), ([comment], 2), ([comment, comment], 2), ([comment], 401)):
            with self.subTest(count=count), self.assertRaises(ValueError):
                self.read_observation(config, selection, issue | {'comments': count}, history, now)
        with patch.object(publisher, 'public_json', side_effect=ValueError('HTTP403')):
            with self.assertRaises(ValueError):
                publisher.owner_observation(config, '0.0.1', OLD, selection, 15368, now=now)
        with patch.object(publisher, 'public_json', side_effect=[issue, [comment], issue | {'comments': 2}]):
            with self.assertRaises(ValueError):
                publisher.owner_observation(config, '0.0.1', OLD, selection, 15368, now=now)

    def test_complete_protection_snapshot_rejects_hidden_bypass_and_loose_types(self):
        config, selection, statement, issue, comment, now = self.observation_fixture()
        changes = []
        for branch in ('main', 'contribution'):
            for count in ('bypassPullRequestAllowances', 'bypassForcePushAllowances', 'branchProtectionRuleConflicts'):
                for invalid in (False, 0.0, None, 1):
                    changes.append((('graphql', branch, count, 'totalCount'), invalid))
            changes += [(('rest', branch, 'enforce_admins', 'enabled'), False),
                        (('rest', branch, 'required_pull_request_reviews', 'required_approving_review_count'), False),
                        (('graphql', branch, 'requiredStatusChecks', 0, 'app', 'databaseId'), 15368.0)]
        for invalid in (None, False, {}, [{'actor_id': 1}]):
            changes.append((('rulesets', 0, 'bypass_actors'), invalid))
        changes += [(('rulesets', 1, 'conditions'), {'ref_name': {'include': ['refs/tags/preview-*'], 'exclude': []}, 'unknown': {}}),
                    (('rulesets', 0, 'source_type'), 'Organization'),
                    (('ruleset_inventory',), statement['observed_protections']['ruleset_inventory'][:1])]
        for path, invalid in changes:
            changed = copy.deepcopy(statement)
            target = changed['observed_protections']
            for key in path[:-1]:
                target = target[key]
            target[path[-1]] = invalid
            newer = comment | {'body': publisher.OBSERVATION_MARKER + '\n' + json.dumps(changed)}
            with self.subTest(path=path, invalid=invalid), self.assertRaises(ValueError):
                self.read_observation(config, selection, issue, [newer], now)
        for path in (('rulesets', 0, 'bypass_actors'), ('rest', 'main', 'required_signatures')):
            changed = copy.deepcopy(statement)
            target = changed['observed_protections']
            for key in path[:-1]:
                target = target[key]
            del target[path[-1]]
            newer = comment | {'body': publisher.OBSERVATION_MARKER + '\n' + json.dumps(changed)}
            with self.subTest(missing=path), self.assertRaises(ValueError):
                self.read_observation(config, selection, issue, [newer], now)
        for app_id in (True, 15368.0, 1):
            with patch.object(publisher, 'public_json', side_effect=[issue, [comment], issue]), self.assertRaises(ValueError):
                publisher.owner_observation(config, '0.0.1', OLD, selection, app_id, now=now)

    def test_owner_collection_reads_every_detail_twice_and_rejects_changes(self):
        config, *_ = self.observation_fixture()
        raw, _ = self.protection_fixture(config)
        for changed in (False, True):
            reads = []
            class Client:
                def get(self, route):
                    reads.append(route)
                    if route == '/git/ref/heads/main': return {'object': {'sha': OLD}}
                    if route == '/immutable-releases': return {'enabled': False, 'enforced_by_owner': False}
                    if route.startswith('/branches/'):
                        branch = route.split('/')[2]
                        value = copy.deepcopy(raw['rest'][branch])
                        if changed and reads.count(route) == 2:
                            value['restrictions'] = None
                        return value
                    if route.startswith('/rulesets?'): return copy.deepcopy(raw['inventory'])
                    if route.startswith('/rulesets/'):
                        return copy.deepcopy(next(row for row in raw['rulesets'] if row['id'] == int(route.rsplit('/', 1)[1])))
                    raise AssertionError(route)
                def graphql(self, query):
                    reads.append('GraphQL')
                    self.assert_query = query
                    return copy.deepcopy(raw['graphql'])
            before = datetime.datetime.now(datetime.timezone.utc)
            if changed:
                with self.assertRaises(ValueError):
                    publisher.collect_owner_protection_observation(Client(), config, OLD, 15368)
            else:
                snapshot = publisher.collect_owner_protection_observation(Client(), config, OLD, 15368)
                self.assertLessEqual(publisher.utc_second(snapshot['observed_at_utc']), before)
                self.assertNotIn('bypass_pull_request_allowances', snapshot['observed_protections']['rest']['main']['required_pull_request_reviews'])
                for route in ('GraphQL', '/rulesets?includes_parents=true&per_page=100',
                              '/rulesets/27836353', '/rulesets/28878734'):
                    self.assertEqual(reads.count(route), 2)

    def test_formal_protections_still_require_the_full_privileged_path(self):
        import release_evidence
        class Client:
            def request(self, method, route): return {'private': False}
            def pages(self, route, key=None):
                if route.endswith('/pulls'):
                    return [{'merged_at': 'synthetic', 'merge_commit_sha': OLD, 'base': {'ref': 'main'},
                        'head': {'ref': 'contribution', 'sha': NEW, 'repo': {'full_name': 'OnlineMo/MeloX-Watch'}},
                        'user': {'login': 'OnlineMo'}}]
                return [{'name': 'cloud-gate' if OLD in route else 'pr-policy', 'app': {'id': 15368, 'slug': 'github-actions'},
                         'id': 1, 'conclusion': 'success'}]
            def graphql(self, query):
                raise ValueError('synthetic unavailable privileged protection')
        with self.assertRaisesRegex(ValueError, 'privileged protection'):
            release_evidence.verify_protections(Client(), OLD, 'v0.1.0')

    def test_observation_policy_and_public_transport_are_strict_and_bounded(self):
        config = publisher.policy()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / '.ci/preview').mkdir(parents=True)
            for key in ('schema_version', 'issue_number', 'max_age_seconds', 'max_comment_delay_seconds', 'max_comment_pages',
                        'github_actions_app_id', 'schema_bool'):
                changed = copy.deepcopy(config)
                field = 'schema_version' if key == 'schema_bool' else key
                changed['protection_observation'][field] = True if key == 'schema_bool' else float(changed['protection_observation'][field])
                (root / '.ci/preview/policy.json').write_text(json.dumps(changed), encoding='utf-8')
                with self.subTest(key=key), patch.object(publisher, 'ROOT', root), self.assertRaises(ValueError):
                    publisher.policy()
        route = '/repos/OnlineMo/MeloX-Watch/issues/110'
        requests = []

        class Response:
            raw, url = b'{"public":true}', 'https://api.github.com' + route
            def __enter__(self): return self
            def __exit__(self, *values): return None
            def geturl(self): return self.url
            def read(self, limit): return self.raw[:limit]

        class Opener:
            def open(self, request, *, timeout):
                requests.append((dict(request.header_items()), timeout))
                return Response()

        with patch.object(publisher.urllib.request, 'build_opener', return_value=Opener()), \
             patch.dict(publisher.os.environ, {'GH_TOKEN': '', 'GITHUB_ACTIONS': 'false'}):
            self.assertEqual(publisher.public_json(route), {'public': True})
            self.assertFalse(any(key.lower() == 'authorization' for key in requests[0][0]))
            self.assertEqual(requests[0][1], 15)
            for raw, url in ((b'x' * (1024 * 1024 + 1), Response.url),
                             (b'{"duplicate":false,"duplicate":true}', Response.url),
                             (b'{}', 'https://different.invalid/')):
                with self.subTest(url=url), patch.object(Response, 'raw', raw), patch.object(Response, 'url', url), self.assertRaises(ValueError):
                    publisher.public_json(route)
            with self.assertRaises(ValueError):
                publisher.public_json('/repos/OnlineMo/MeloX-Watch/immutable-releases')

            token = 'synthetic-short-term-token'
            with patch.dict(publisher.os.environ, {'GH_TOKEN': token, 'GITHUB_ACTIONS': 'true'}):
                self.assertEqual(publisher.public_json(route), {'public': True})
                headers = {key.lower(): value for key, value in requests[-1][0].items()}
                self.assertEqual(headers['authorization'], 'Bearer ' + token)
                self.assertEqual(headers['cache-control'], 'no-cache')
                self.assertEqual(requests[-1][1], 15)
            for invalid in ('', 'synthetic\ninvalid-token'):
                with patch.dict(publisher.os.environ, {'GH_TOKEN': invalid, 'GITHUB_ACTIONS': 'true'}), self.assertRaises(ValueError) as caught:
                    publisher.public_json(route)
                self.assertNotIn('synthetic', str(caught.exception))
    def owner(self):
        return {'GITHUB_ACTIONS': 'true', 'CI': 'true', 'GITHUB_REPOSITORY': 'OnlineMo/MeloX-Watch',
                'GITHUB_REPOSITORY_OWNER': 'OnlineMo', 'GITHUB_REPOSITORY_OWNER_ID': '143324986',
                'GITHUB_ACTOR': 'OnlineMo', 'GITHUB_ACTOR_ID': '143324986', 'GITHUB_TRIGGERING_ACTOR': 'OnlineMo',
                'GITHUB_WORKFLOW': 'Owner test preview', 'GITHUB_EVENT_NAME': 'workflow_dispatch',
                'GITHUB_REF': 'refs/heads/main', 'GITHUB_SHA': OLD}

    def release(self, source=OLD):
        return {'immutable': False, 'draft': False, 'body':
            f'<!-- TEST-PREVIEW-01-LATEST source={source} run=11 attempt=1 sha256={DIGEST} -->'}

    def selected_manifest(self, source=OLD):
        return {'source_sha': source, 'run_id': 11, 'run_attempt': 1, 'watch': {'sha256': DIGEST}}

    def test_owner_only_manual_main_without_signing_secrets(self):
        publisher.owner_context(self.owner())
        for key, value in [('GITHUB_ACTOR_ID', '1'), ('GITHUB_TRIGGERING_ACTOR', 'other'),
                           ('GITHUB_REF', 'refs/heads/contribution'), ('GITHUB_EVENT_NAME', 'pull_request'),
                           ('SIGNING_KEY_B64', 'synthetic')]:
            environment = self.owner() | {key: value}
            with self.subTest(key=key), self.assertRaises(ValueError):
                publisher.owner_context(environment)

    def test_preview_tag_does_not_enter_formal_v_history(self):
        self.assertEqual(publisher.preview_tag('0.0.1'), 'preview-0.0.1')
        for version in ('0.0.0', 'v0.0.1', '0.0.1-preview.1', '00.0.1', '../0.0.1'):
            with self.subTest(version=version), self.assertRaises(ValueError):
                publisher.preview_tag(version)

    def test_asset_names_bind_full_source_run_attempt_and_hash(self):
        name = publisher.asset_name(OLD, 11, 1, DIGEST, 'apk')
        self.assertIn(OLD, name)
        self.assertIn(DIGEST, name)
        self.assertNotEqual(name, publisher.asset_name(NEW, 11, 1, DIGEST, 'apk'))
        self.assertNotEqual(name, publisher.asset_name(OLD, 11, 2, DIGEST, 'apk'))

    def test_existing_asset_must_match_its_hash_without_replacement(self):
        asset = {'name': publisher.asset_name(OLD, 11, 1, DIGEST, 'apk'), 'state': 'uploaded', 'digest': 'sha256:' + DIGEST}
        self.assertEqual(set(publisher.immutable_asset_inventory([asset])), {asset['name']})
        for change in ({'digest': 'sha256:' + 'd' * 64}, {'state': 'starter'}, {'name': 'phone-debug.apk'}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                publisher.immutable_asset_inventory([asset | change])
        with self.assertRaises(ValueError):
            publisher.immutable_asset_inventory([asset, asset])

    def test_first_release_updates_to_descendant_source_only(self):
        with patch.object(publisher, 'git', return_value=OLD):
            publisher.validate_update('preview-0.0.1', 'preview-0.0.1', self.release(), self.selected_manifest(NEW))
        with patch.object(publisher, 'git', return_value=NEW), self.assertRaises(ValueError):
            publisher.validate_update('preview-0.0.1', 'preview-0.0.1', self.release(), self.selected_manifest(NEW))

    def test_later_release_requires_new_version_instead_of_rolling(self):
        publisher.validate_update('preview-0.0.1', 'preview-0.0.2', self.release(), self.selected_manifest())
        for change in ({'source_sha': NEW}, {'run_id': 12}, {'run_attempt': 2}, {'watch': {'sha256': 'd' * 64}}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                publisher.validate_update('preview-0.0.1', 'preview-0.0.2', self.release(), self.selected_manifest() | change)

    def test_immutable_setting_or_missing_pointer_cannot_be_assumed_safe(self):
        with self.assertRaises(ValueError):
            publisher.validate_update('preview-0.0.1', 'preview-0.0.1', self.release() | {'immutable': True}, self.selected_manifest(NEW))
        with self.assertRaises(ValueError):
            publisher.validate_update('preview-0.0.1', 'preview-0.0.1', {'immutable': False, 'draft': False, 'body': ''}, self.selected_manifest(NEW))
        publisher.validate_update('preview-0.0.1', 'preview-0.0.1', {'immutable': False, 'draft': True, 'body': ''}, self.selected_manifest(NEW))

    def test_release_body_links_watch_only_and_discloses_pending_gates(self):
        manifest = {'tag': 'preview-0.0.1', 'source_sha': NEW, 'tag_source_sha': OLD, 'run_id': 11, 'run_attempt': 1,
                    'watch': {'asset': publisher.asset_name(NEW, 11, 1, DIGEST, 'apk'), 'sha256': DIGEST,
                              'identity': {'version_name': '0.0.1', 'version_code': '1'}}}
        text = publisher.release_body(manifest, 'provenance.json', '')
        self.assertIn('下载最新手表APK', text)
        self.assertNotIn('phone-debug.apk', text)
        self.assertIn('256个原AC继续待验', text)
        self.assertIn('/MeloX-Watch-preview.apk)', text)
        self.assertNotIn('/provenance.json)', text)
        self.assertIn('APK SHA-256：`' + DIGEST, text)
        self.assertIn('<details><summary>', text)
        self.assertEqual(len(publisher.LATEST.findall(text)), 1)
        with self.assertRaises(ValueError):
            publisher.release_body(manifest, 'provenance.json', 'http://private.invalid/')

    def test_pure_preview_paths_preserve_policy_checks_without_android_build(self):
        changes = {'.ci/preview/publish.py', '.ci/preview/policy.json', '.ci/preview/site.py',
                   'scripts/ci/test_preview_publication.py', '.ci/preview/guards.py',
                   'web/index.html', 'web/watch/index.html'}
        self.assertFalse(application_changed(changes))
        self.assertTrue(policy_changed(changes))
        self.assertTrue(application_changed(changes | {'android/app/src/main/Code.kt'}))

    def test_site_copies_only_committed_regular_web_files(self):
        self.assertEqual(site.regular_web_entry('100644', 'web/companion/index.html'), 'companion/index.html')
        self.assertEqual(site.regular_web_entry('100644', 'web/watch/.gitignore'), 'watch/.gitignore')
        for mode, path in [('120000', 'web/local.html'), ('160000', 'web/module'), ('100644', 'web/.local/secret.json'),
                           ('100644', 'web/CNAME'), ('100644', 'docs/private.json'), ('100644', 'web/package.exe')]:
            with self.subTest(path=path), self.assertRaises(ValueError):
                site.regular_web_entry(mode, path)

    def test_site_assembles_generated_watch_and_static_companion_without_sources(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            static, dist, output = root / 'static', root / 'dist', root / 'output'
            (static / 'companion').mkdir(parents=True)
            dist.mkdir()
            (static / 'index.html').write_text('static root', encoding='utf-8')
            (static / 'companion/index.html').write_text('static companion', encoding='utf-8')
            (dist / 'index.html').write_text('generated inline Watch', encoding='utf-8')
            (dist / 'LICENSE').write_text('public license fixture', encoding='utf-8')
            static_hashes, _ = site.copy_static(static, output)
            watch_hashes, _ = site.copy_static(dist, output, 'watch')
            self.assertEqual(set(static_hashes) | set(watch_hashes), {'index.html', 'companion/index.html', 'watch/index.html', 'watch/LICENSE'})
            self.assertEqual((output / 'watch/index.html').read_text(encoding='utf-8'), 'generated inline Watch')

    def test_site_rejects_npm_source_and_private_output_types(self):
        for relative in ('src/view.tsx', 'node_modules/library.js', 'package-lock.json', 'credentials.p12'):
            with self.subTest(relative=relative), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                source = root / 'source'
                path = source / relative
                path.parent.mkdir(parents=True)
                path.write_text('synthetic fixture', encoding='utf-8')
                with self.assertRaises(ValueError):
                    site.copy_static(source, root / 'output', 'watch')

    def test_site_bounds_combined_static_watch_and_provenance_file_count(self):
        static = {f'companion/{index}.js': DIGEST for index in range(1024)}
        watch = {f'watch/{index}.js': DIGEST for index in range(1023)}
        self.assertEqual(len(site.combined_outputs(static, watch, 1024, 1023)), 2047)
        with self.assertRaises(ValueError):
            site.combined_outputs(static, watch | {'watch/extra.js': DIGEST}, 1024, 1024)
        with self.assertRaises(ValueError):
            site.combined_outputs(static, watch, 50 * 1024 * 1024, 1)

    def exercise_publish(self, *, immutable=False, collision=False, version='0.0.1', later_state='empty', later_change=None):
        """Exercise HTTP writes with synthetic bytes and every Android/API dependency replaced."""
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / '.ci').mkdir()
            pin = 'e' * 64
            (root / '.ci/signing-certificates.json').write_text(json.dumps({'debug': pin}), encoding='utf-8')
            (root / '.ci/toolchain.properties').write_text('android.buildTools=synthetic\n', encoding='utf-8')
            prepared = root / 'prepared'
            prepared.mkdir()
            apk_bytes = b'synthetic policy fixture, not an Android package'
            digest = hashlib.sha256(apk_bytes).hexdigest()
            apk_name = publisher.asset_name(NEW, 11, 1, digest, 'apk')
            identity = {'package': 'io.github.onlinemo.meloxwatch.dev', 'version_name': '0.0.1',
                        'version_code': '1', 'debuggable': True, 'profileable': False}
            tag_source = OLD if version == '0.0.1' else NEW
            manifest = {'schema_version': 1, 'kind': 'watch-test-preview', 'preview_version': version,
                'tag': 'preview-' + version, 'tag_source_sha': tag_source, 'source_sha': NEW, 'run_id': 11, 'run_attempt': 1,
                'artifact_id': 22,
                'publication_scope': ['watch'], 'signing_kind': 'stable-debug',
                'watch': {'asset': apk_name, 'sha256': digest, 'identity': identity,
                          'certificate_sha256': pin, 'abis': ['x86_64']}}
            manifest_bytes = publisher.json_bytes(manifest)
            manifest_name = publisher.asset_name(NEW, 11, 1, hashlib.sha256(manifest_bytes).hexdigest(), 'json')
            (prepared / apk_name).write_bytes(apk_bytes)
            (prepared / manifest_name).write_bytes(manifest_bytes)
            receipt = {'schema_version': 1, 'publication_source_sha': OLD, 'publication_run_id': 900,
                'publication_run_attempt': 1, 'manifest': manifest_name,
                'protection_observation': {'synthetic': 'exact sealed owner observation'},
                'files': {apk_name: digest, manifest_name: hashlib.sha256(manifest_bytes).hexdigest()}}
            (prepared / 'verification.json').write_text(json.dumps(receipt), encoding='utf-8')
            writes, original = [], b'previous synthetic bytes'
            old_digest = hashlib.sha256(original).hexdigest()
            previous_name = publisher.asset_name(OLD, 10, 1, old_digest, 'apk')
            assets = [{'name': previous_name, 'state': 'uploaded', 'digest': 'sha256:' + old_digest,
                       'id': 1, 'size': len(original)}]
            contents = {1: original}
            if collision:
                assets.append({'name': apk_name, 'state': 'uploaded', 'digest': 'sha256:' + 'f' * 64, 'id': 2})
            release = self.release(tag_source) | {'tag_name': 'preview-' + version, 'prerelease': True, 'id': 1, 'immutable': immutable}
            if version != '0.0.1':
                assets, contents = [], {}
                release['draft'], release['body'] = True, ''
                if later_state != 'empty':
                    previous = copy.deepcopy(manifest)
                    change = dict(later_change or {})
                    if 'watch_sha256' in change:
                        previous['watch']['sha256'] = change.pop('watch_sha256')
                    previous.update(change)
                    previous['watch']['asset'] = publisher.asset_name(previous['source_sha'], previous['run_id'],
                        previous['run_attempt'], previous['watch']['sha256'], 'apk')
                    previous_bytes = publisher.json_bytes(previous)
                    previous_manifest_name = publisher.asset_name(previous['source_sha'], previous['run_id'],
                        previous['run_attempt'], hashlib.sha256(previous_bytes).hexdigest(), 'json')
                    contents[1] = previous_bytes
                    assets.append({'name': previous_manifest_name, 'state': 'uploaded',
                        'digest': 'sha256:' + hashlib.sha256(previous_bytes).hexdigest(), 'id': 1, 'size': len(previous_bytes)})
                    if later_state != 'manifest-only':
                        contents[2] = apk_bytes
                        assets.append({'name': previous['watch']['asset'], 'state': 'uploaded',
                            'digest': 'sha256:' + digest, 'id': 2, 'size': len(apk_bytes)})
                    if later_state == 'complete':
                        release['draft'], release['body'] = False, publisher.release_body(previous, previous_manifest_name, '')
                    if later_state == 'apk-only':
                        assets = [assets[1]]
                        del contents[1]
                    if later_state == 'corrupt-bytes':
                        contents[2] = b'corrupt synthetic Watch bytes'

            class Client:
                def get(self, route):
                    if route == '/git/ref/heads/main':
                        return {'object': {'sha': OLD}}
                    raise AssertionError(route)

                def pages(self, route):
                    if route == '/releases':
                        return [release]
                    if route == '/tags':
                        return [{'name': 'preview-' + version, 'commit': {'sha': tag_source}}]
                    if route == '/releases/1/assets':
                        return list(assets)
                    raise AssertionError(route)

                def request(self, method, route, data=None, **kwargs):
                    writes.append((method, route))
                    if method == 'POST' and '/assets?name=' in route:
                        name = route.split('?name=', 1)[1]
                        asset_id = len(contents) + 1
                        contents[asset_id] = data
                        assets.append({'name': name, 'state': 'uploaded',
                                       'digest': 'sha256:' + hashlib.sha256(data).hexdigest(), 'id': asset_id, 'size': len(data)})
                        return assets[-1]
                    if method in ('DELETE', 'PATCH') and '/releases/assets/' in route:
                        asset_id = int(route.rsplit('/', 1)[1])
                        asset = next(entry for entry in assets if entry['id'] == asset_id)
                        if method == 'DELETE':
                            assets.remove(asset)
                            del contents[asset_id]
                            return None
                        asset.update(data)
                        return asset
                    if method == 'PATCH' and route.endswith('/releases/1'):
                        release.update(data)
                        return release
                    raise AssertionError((method, route))

                def download_release_asset(self, asset_id):
                    return contents[asset_id]

            def fetch(client, artifact_id, **values):
                shutil.copytree(prepared, values['destination'])

            environment = {'GITHUB_SHA': OLD, 'GITHUB_RUN_ID': '900', 'GITHUB_RUN_ATTEMPT': '1',
                           'GITHUB_STEP_SUMMARY': str(root / 'summary.md')}
            with patch.object(publisher, 'ROOT', root), patch.object(publisher, 'owner_context'), \
                 patch.object(publisher, 'policy', return_value={'first_preview_version': '0.0.1', 'first_source_sha': OLD,
                     'first_release_asset_name': 'MeloX-Watch-preview.apk'}), \
                 patch.object(publisher, 'GitHub', return_value=Client()), patch.object(publisher, 'fetch_artifact', side_effect=fetch), \
                 patch.object(publisher, 'git', return_value=OLD), patch.object(publisher, 'verify_protections') as full_check, \
                 patch.object(publisher, 'verify_publication_origin', return_value=15368) as public_check, \
                 patch.object(publisher, 'owner_observation', return_value={'synthetic': 'exact sealed owner observation'}), \
                 patch.object(publisher, 'build_tools'), patch.object(publisher, 'inspect_apk', return_value=identity), \
                 patch.object(publisher, 'certificate', return_value=pin), patch.object(publisher, 'native_abis', return_value=['x86_64']), \
                 patch.dict(publisher.os.environ, environment, clear=True):
                blocked_later = version != '0.0.1' and (later_change is not None or later_state in ('apk-only', 'corrupt-bytes'))
                if immutable or collision or blocked_later:
                    with self.assertRaises(ValueError):
                        publisher.publish(55, manifest_name, apk_name, '')
                else:
                    publisher.publish(55, manifest_name, apk_name, '')
                    self.assertEqual(full_check.call_count, 0 if version == '0.0.1' else 2)
                    self.assertEqual(public_check.call_count, 2 if version == '0.0.1' else 0)
            if version == '0.0.1' and (immutable or collision):
                self.assertEqual(contents[1], original)
            return writes, release | {'assets': copy.deepcopy(assets)}

    def test_rolling_publish_replaces_assets_updates_body_and_never_mutates_tag(self):
        writes, release = self.exercise_publish()
        self.assertEqual([method for method, _ in writes], ['POST', 'PATCH', 'DELETE', 'PATCH'])
        self.assertIn('/assets?name=', writes[0][1])
        self.assertFalse(any('/git/' in route or method == 'PUT' for method, route in writes))
        self.assertEqual([asset['name'] for asset in release['assets']], ['MeloX-Watch-preview.apk'])
        self.assertIn('source=' + NEW, release['body'])
        self.assertEqual(release['make_latest'], 'false')

    def test_later_preview_does_not_inherit_the_owner_observation_exception(self):
        writes, _ = self.exercise_publish(version='0.0.2')
        self.assertEqual([method for method, _ in writes], ['POST', 'POST', 'PATCH'])

    def test_later_preview_recovers_manifest_first_and_complete_input_needs_no_writes(self):
        writes, release = self.exercise_publish(version='0.0.2', later_state='manifest-only')
        self.assertEqual([method for method, _ in writes], ['POST', 'PATCH'])
        self.assertTrue(writes[0][1].endswith('.apk'))
        self.assertFalse(release['draft'])
        writes, release = self.exercise_publish(version='0.0.2', later_state='complete')
        self.assertEqual(writes, [])
        self.assertFalse(release['draft'])

    def test_later_preview_changed_producing_inputs_or_partial_originals_stop_before_writes(self):
        for change in ({'source_sha': OLD}, {'run_id': 12}, {'run_attempt': 2}, {'artifact_id': 23}, {'watch_sha256': 'd' * 64}):
            with self.subTest(change=change):
                writes, _ = self.exercise_publish(version='0.0.2', later_state='complete', later_change=change)
                self.assertEqual(writes, [])
        for state in ('apk-only', 'corrupt-bytes'):
            with self.subTest(state=state):
                writes, _ = self.exercise_publish(version='0.0.2', later_state=state)
                self.assertEqual(writes, [])

    def test_immutable_or_conflicting_existing_assets_stop_before_any_write(self):
        for values in ({'immutable': True}, {'collision': True}):
            with self.subTest(values=values):
                writes, _ = self.exercise_publish(**values)
                self.assertEqual(writes, [])

    def replacement_fixture(self, directory):
        apk_bytes, old_bytes = b'new verified synthetic Watch bytes', b'old synthetic Watch bytes'
        digest, old_digest = hashlib.sha256(apk_bytes).hexdigest(), hashlib.sha256(old_bytes).hexdigest()
        apk_name = publisher.asset_name(NEW, 11, 1, digest, 'apk')
        (directory / apk_name).write_bytes(apk_bytes)
        config = {'first_preview_version': '0.0.1', 'first_release_asset_name': 'MeloX-Watch-preview.apk'}
        manifest = {'tag': 'preview-0.0.1', 'watch': {'sha256': digest}}
        release = {'id': 10, 'tag_name': manifest['tag'], 'immutable': False,
                   'body': f'<!-- TEST-PREVIEW-01-LATEST source={OLD} run=10 attempt=1 sha256={old_digest} -->'}
        client = ReleaseAssetClient(release)
        client.add(config['first_release_asset_name'], old_bytes)
        client.add(publisher.asset_name(OLD, 10, 1, old_digest, 'apk'), old_bytes)
        original_json = b'{"kind":"synthetic-old-public-manifest"}'
        client.add(publisher.asset_name(OLD, 10, 1, hashlib.sha256(original_json).hexdigest(), 'json'), original_json)
        client.add('notes.txt', b'Unrelated attachment')
        return client, manifest, apk_name, config, apk_bytes

    def test_first_preview_verified_replacement_keeps_only_latest_and_is_idempotent(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            client, manifest, apk_name, config, apk_bytes = self.replacement_fixture(directory)
            guards = []
            def guard():
                self.assertIn(apk_bytes, client.contents.values())
                guards.append(True)
            publisher.replace_first_watch_asset(client, client.release, manifest, directory, apk_name, config, 900, 1, guard)
            self.assertEqual([method for method, _ in client.writes], ['POST', 'DELETE', 'PATCH', 'DELETE', 'DELETE'])
            self.assertEqual({entry['name'] for entry in client.assets.values()}, {'MeloX-Watch-preview.apk', 'notes.txt'})
            self.assertEqual(len(guards), 2)
            fixed = next(entry for entry in client.assets.values() if entry['name'] == 'MeloX-Watch-preview.apk')
            self.assertEqual(client.contents[fixed['id']], apk_bytes)
            writes = list(client.writes)
            publisher.replace_first_watch_asset(client, client.release, manifest, directory, apk_name, config, 900, 1, guard)
            self.assertEqual(client.writes, writes)

    def test_first_preview_bad_staged_bytes_never_delete_and_same_input_recovers(self):
        for failure in ('upload', 'download', 'guard'):
            with self.subTest(failure=failure), tempfile.TemporaryDirectory() as temporary:
                directory = Path(temporary)
                client, manifest, apk_name, config, apk_bytes = self.replacement_fixture(directory)
                originals = copy.deepcopy(client.contents)
                client.corrupt_upload = failure == 'upload'
                client.corrupt_download = failure == 'download'
                def guard():
                    if failure == 'guard':
                        raise ValueError('Synthetic expired protection seal')
                with self.assertRaises(ValueError):
                    publisher.replace_first_watch_asset(client, client.release, manifest, directory, apk_name, config, 900, 1, guard)
                self.assertEqual([method for method, _ in client.writes], ['POST'])
                self.assertTrue(all(client.contents[asset_id] == data for asset_id, data in originals.items()))
                client.corrupt_upload = client.corrupt_download = False
                if failure == 'upload':
                    with self.assertRaises(ValueError):
                        publisher.replace_first_watch_asset(client, client.release, manifest, directory, apk_name, config, 901, 1, lambda: None)
                    self.assertEqual([method for method, _ in client.writes], ['POST'])
                    self.assertTrue(all(client.contents[asset_id] == data for asset_id, data in originals.items()))
                    continue
                publisher.replace_first_watch_asset(client, client.release, manifest, directory, apk_name, config, 901, 1, lambda: None)
                self.assertEqual(sum(method == 'POST' for method, _ in client.writes), 1)
                self.assertEqual({entry['name'] for entry in client.assets.values()}, {'MeloX-Watch-preview.apk', 'notes.txt'})
                self.assertIn(apk_bytes, client.contents.values())

    def test_first_preview_rename_failure_retains_verified_copy_and_recovers_without_upload_retry(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            client, manifest, apk_name, config, apk_bytes = self.replacement_fixture(directory)
            client.fail_rename = True
            with self.assertRaises(ValueError):
                publisher.replace_first_watch_asset(client, client.release, manifest, directory, apk_name, config, 900, 1, lambda: None)
            self.assertEqual([method for method, _ in client.writes], ['POST', 'DELETE', 'PATCH'])
            staged = next(entry for entry in client.assets.values() if publisher.STAGED_ASSET.fullmatch(entry['name']))
            self.assertEqual(client.contents[staged['id']], apk_bytes)
            client.fail_rename = False
            publisher.replace_first_watch_asset(client, client.release, manifest, directory, apk_name, config, 901, 1, lambda: None)
            self.assertEqual(sum(method == 'POST' for method, _ in client.writes), 1)
            self.assertEqual({entry['name'] for entry in client.assets.values()}, {'MeloX-Watch-preview.apk', 'notes.txt'})

    def test_first_preview_multiple_same_input_stages_require_identical_original_bytes(self):
        for corrupt in (False, True):
            with self.subTest(corrupt=corrupt), tempfile.TemporaryDirectory() as temporary:
                directory = Path(temporary)
                client, manifest, apk_name, config, apk_bytes = self.replacement_fixture(directory)
                client.add(publisher.staged_asset_name(apk_name, 899, 1), apk_bytes)
                second = client.add(publisher.staged_asset_name(apk_name, 900, 1), apk_bytes)
                if corrupt:
                    client.contents[second] = b'different synthetic Watch bytes'
                    with self.assertRaises(ValueError):
                        publisher.replace_first_watch_asset(client, client.release, manifest, directory, apk_name, config, 901, 1, lambda: None)
                    self.assertEqual(client.writes, [])
                else:
                    publisher.replace_first_watch_asset(client, client.release, manifest, directory, apk_name, config, 901, 1, lambda: None)
                    self.assertFalse(any(method == 'POST' for method, _ in client.writes))
                    self.assertIn(apk_bytes, client.contents.values())

    def test_later_preview_cannot_enter_first_preview_replacement(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            client, manifest, apk_name, config, _ = self.replacement_fixture(directory)
            client.release['tag_name'] = manifest['tag'] = 'preview-0.0.2'
            with self.assertRaises(ValueError):
                publisher.replace_first_watch_asset(client, client.release, manifest, directory, apk_name, config, 900, 1, lambda: None)
            self.assertEqual(client.writes, [])


class PreviewWorkflowTests(unittest.TestCase):
    def job(self, permissions, steps, **values):
        return {'runs-on': 'ubuntu-24.04', 'if': guards.OWNER_CONDITION, 'permissions': permissions, 'steps': steps, **values}

    def preview(self):
        return {'name': 'Owner test preview', 'on': {'workflow_dispatch': {}}, 'permissions': {'contents': 'read'},
            'concurrency': {'group': 'owner-release', 'cancel-in-progress': False}, 'jobs': {
                'verify': self.job({'contents': 'read', 'actions': 'read'}, [{'run': 'python3 .ci/preview/publish.py verify --artifact-id "$ID"'}], name='verify-preview-input'),
                'publish': self.job({'contents': 'write', 'actions': 'read'}, [{'run': 'python3 .ci/preview/publish.py publish --artifact-id "$ID"'}], name='publish-watch-preview', needs='verify')}}

    def pages(self):
        return {'name': 'Owner Web preview', 'on': {'workflow_dispatch': {}}, 'permissions': {'contents': 'read'},
            'concurrency': {'group': 'owner-pages', 'cancel-in-progress': False}, 'jobs': {
                'prepare': self.job({'contents': 'read', 'pages': 'read'}, [
                    {'uses': 'actions/setup-node@249970729cb0ef3589644e2896645e5dc5ba9c38',
                     'with': {'node-version': '24.11.0', 'check-latest': False, 'package-manager-cache': False}},
                    {'run': 'python3 .ci/preview/site.py --source-sha "$SHA" --output _site'}]),
                'deploy': self.job({'pages': 'write', 'id-token': 'write'}, [{'uses': 'actions/deploy-pages@d6db90164ac5ed86f2b6aed7e0febac5b3c0c03e'}],
                    needs='prepare', environment={'name': 'github-pages'})}}

    def test_preview_write_token_is_only_in_verified_publication(self):
        guards.validate_preview(self.preview())
        for job, scope in [('verify', 'contents'), ('verify', 'actions'), ('publish', 'actions')]:
            changed = copy.deepcopy(self.preview())
            changed['jobs'][job]['permissions'][scope] = 'write'
            with self.subTest(job=job, scope=scope), self.assertRaises(ValueError):
                guards.validate_preview(changed)

    def test_preview_cannot_receive_secrets_run_build_scripts_or_cancel(self):
        for command in ('python3 scripts/ci/sign.py sign debug', 'python3 scripts/ci/package_build.py debug', 'gradle assemble'):
            changed = self.preview()
            changed['jobs']['publish']['steps'][0]['run'] = command
            with self.subTest(command=command), self.assertRaises(ValueError):
                guards.validate_preview(changed)
        changed = self.preview()
        changed['concurrency']['cancel-in-progress'] = True
        with self.assertRaises(ValueError):
            guards.validate_preview(changed)

    def test_pages_oidc_and_pages_write_are_deployment_only(self):
        guards.validate_pages(self.pages())
        changed = self.pages()
        changed['jobs']['prepare']['permissions']['pages'] = 'write'
        with self.assertRaises(ValueError):
            guards.validate_pages(changed)
        changed = self.pages()
        changed['jobs']['deploy']['steps'].append({'run': 'python3 unreviewed.py'})
        with self.assertRaises(ValueError):
            guards.validate_pages(changed)


if __name__ == '__main__':
    unittest.main()
