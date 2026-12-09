"""Publish owner-selected stable Watch Debug bytes without building or signing."""
import argparse
import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import sys
import urllib.parse
import urllib.request

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts/ci'))
sys.path.insert(0, str(Path(__file__).resolve().parent))
from apk_licenses import require_license_evidence
from apk_verify import build_tools, certificate, inspect_apk
from artifact_io import GitHub, fetch_artifact, validate_run
from ci_common import (OWNER, OWNER_EMAIL, OWNER_ID, REPOSITORY, cloud_only, expected_identity,
                       git, no_signing_secrets, properties, require, sha256, write_checksums, write_json)
from package_contract import artifact_files, exact_data, native_abis, project_plan, validate_artifacts
from package_test_evidence import ARCHIVE_FILE, BINDING_KEYS, validate_archive
from release_evidence import PROTECTION_QUERY, verify_protections
from guards import verify_publication_origin

WORKFLOW = 'Owner test preview'
WORKFLOW_PATH = '.github/workflows/test-preview.yml'
VERSION = re.compile(r'(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)')
ASSET = re.compile(r'watch-preview-s[0-9a-f]{40}-r[1-9]\d*-a[1-9]\d*-h([0-9a-f]{64})\.(apk|json)')
STAGED_ASSET = re.compile(r'watch-preview-s[0-9a-f]{40}-r[1-9]\d*-a[1-9]\d*-h([0-9a-f]{64})-publish-r[1-9]\d*-a[1-9]\d*\.apk')
LATEST = re.compile(r'<!-- TEST-PREVIEW-01-LATEST source=([0-9a-f]{40}) run=([1-9]\d*) attempt=([1-9]\d*) sha256=([0-9a-f]{64}) -->')
OBSERVATION_MARKER = '<!-- TEST-PREVIEW-01-PROTECTION-OBSERVATION-V2 -->'
OBSERVATION_KIND = 'watch-preview-complete-protection-observation'
RULESET_PINS = [
    {'id': 27836353, 'name': 'Immutable release tags', 'include': 'refs/tags/v*'},
    {'id': 28878734, 'name': 'Immutable test preview tags', 'include': 'refs/tags/preview-*'}]
REST_FLAGS = {'required_signatures': False, 'enforce_admins': True, 'required_linear_history': False,
              'allow_force_pushes': False, 'allow_deletions': False, 'block_creations': False,
              'required_conversation_resolution': True, 'lock_branch': False, 'allow_fork_syncing': False}


def owner_context(environment=None):
    environment = os.environ if environment is None else environment
    cloud_only(environment)
    no_signing_secrets(environment)
    expected = {'GITHUB_REPOSITORY': REPOSITORY, 'GITHUB_REPOSITORY_OWNER': OWNER,
                'GITHUB_REPOSITORY_OWNER_ID': str(OWNER_ID), 'GITHUB_ACTOR': OWNER,
                'GITHUB_ACTOR_ID': str(OWNER_ID), 'GITHUB_TRIGGERING_ACTOR': OWNER,
                'GITHUB_WORKFLOW': WORKFLOW, 'GITHUB_EVENT_NAME': 'workflow_dispatch',
                'GITHUB_REF': 'refs/heads/main'}
    require(all(environment.get(key) == value for key, value in expected.items()), 'Owner main preview dispatch required')
    require(re.fullmatch(r'[0-9a-f]{40}', environment.get('GITHUB_SHA', '')), 'Invalid publication source')


def policy():
    value = json.loads((ROOT / '.ci/preview/policy.json').read_text(encoding='utf-8'))
    require(value.get('schema_version') == 1 and value.get('kind') == 'watch-test-preview', 'Invalid preview policy')
    require(VERSION.fullmatch(value.get('first_preview_version', '')), 'Invalid first preview version')
    require(value.get('first_release_asset_name') == 'MeloX-Watch-preview.apk', 'Invalid first preview download name')
    require(re.fullmatch(r'[0-9a-f]{40}', value.get('first_source_sha', '')), 'Invalid initial source')
    for key in ('first_watch_sha256', 'reference_verification_sha256'):
        require(re.fullmatch(r'[0-9a-f]{64}', value.get(key, '')), 'Invalid preview proof hash')
    for key in ('first_run_id', 'first_run_attempt', 'first_artifact_id'):
        require(type(value.get(key)) is int and value[key] > 0, 'Invalid initial artifact binding')
    observation = value.get('protection_observation', {})
    require(type(observation) is dict and set(observation) == {'schema_version', 'issue_number', 'issue_body_sha256',
            'max_age_seconds', 'max_comment_delay_seconds', 'max_comment_pages', 'github_actions_app_id', 'rulesets'} and
            all(type(observation[key]) is int for key in ('schema_version', 'issue_number', 'max_age_seconds',
                'max_comment_delay_seconds', 'max_comment_pages', 'github_actions_app_id')) and observation['schema_version'] == 2 and
            observation['issue_number'] > 0 and type(observation['issue_body_sha256']) is str and
            re.fullmatch(r'[0-9a-f]{64}', observation['issue_body_sha256']) and
            observation['max_age_seconds'] == 600 and observation['max_comment_delay_seconds'] == 30 and
            observation['max_comment_pages'] == 4 and observation['github_actions_app_id'] == 15368 and
            exact_data(observation['rulesets'], RULESET_PINS), 'Invalid owner complete protection observation policy')
    return value


def unique_object(pairs):
    value = {}
    for key, item in pairs:
        require(key not in value, 'Duplicate observation JSON key')
        value[key] = item
    return value


def public_json(route):
    """Read public Issue evidence with the existing cloud token; never follow redirects."""
    require(route.startswith(f'/repos/{REPOSITORY}/issues/'), 'Only the fixed public Issue route is allowed')

    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, request, response, code, message, headers, new_url):
            return None

    url = 'https://api.github.com' + route
    headers = {'Accept': 'application/vnd.github+json', 'X-GitHub-Api-Version': '2022-11-28',
               'User-Agent': 'MeloX-Watch-preview-evidence', 'Cache-Control': 'no-cache'}
    token = os.environ.get('GH_TOKEN', '')
    require(os.environ.get('GITHUB_ACTIONS') != 'true' or bool(token), 'Cloud Issue read token is missing')
    if token:
        require(all(33 <= ord(character) <= 126 for character in token), 'Issue read token has invalid characters')
        headers['Authorization'] = 'Bearer ' + token
    request = urllib.request.Request(url, headers=headers)
    with urllib.request.build_opener(NoRedirect()).open(request, timeout=15) as response:
        require(response.geturl() == url, 'Public observation endpoint redirected')
        raw = response.read(1024 * 1024 + 1)
    require(len(raw) <= 1024 * 1024, 'Public observation response exceeds its bound')
    return json.loads(raw.decode('utf-8'), object_pairs_hook=unique_object)


def utc_second(value):
    require(type(value) is str and re.fullmatch(r'\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z', value),
            'Observation time must be an exact UTC second')
    return datetime.datetime.strptime(value, '%Y-%m-%dT%H:%M:%SZ').replace(tzinfo=datetime.timezone.utc)


def selected_watch(source, run_id, attempt, artifact_id, digest):
    require(type(source) is str and type(digest) is str and re.fullmatch(r'[0-9a-f]{40}', source) and re.fullmatch(r'[0-9a-f]{64}', digest) and
            all(type(value) is int and value > 0 for value in (run_id, attempt, artifact_id)),
            'Invalid observed producing tuple')
    return {'source_sha': source, 'run_id': run_id, 'run_attempt': attempt,
            'artifact_id': artifact_id, 'watch_sha256': digest}


def canonical_rest_protection(value, actions_app_id):
    """Keep only validated public fields; absent REST allowances stay absent."""
    required = set(REST_FLAGS) | {'required_status_checks', 'required_pull_request_reviews'}
    require(type(value) is dict and required <= set(value) and
            set(value) <= required | {'url', 'restrictions'}, 'Unknown or incomplete REST protection')
    flags = {}
    for key, enabled in REST_FLAGS.items():
        row = value[key]
        require(type(row) is dict and {'enabled'} <= set(row) <= {'enabled', 'url'} and
                row['enabled'] is enabled, 'REST protection flag differs: ' + key)
        flags[key] = {'enabled': row['enabled']}
    checks = value['required_status_checks']
    require(type(checks) is dict and {'strict', 'contexts', 'checks'} <= set(checks) <=
            {'strict', 'contexts', 'checks', 'url', 'contexts_url'} and type(checks['contexts']) is list and
            all(type(row) is str for row in checks['contexts']) and type(checks['checks']) is list and
            all(type(row) is dict and set(row) == {'context', 'app_id'} and type(row['context']) is str and
                type(row['app_id']) is int for row in checks['checks']), 'Unknown or incomplete REST checks')
    canonical_checks = {'strict': checks['strict'], 'contexts': sorted(checks['contexts']),
                        'checks': sorted(checks['checks'], key=lambda row: row['context'])}
    require(exact_data(canonical_checks, {'strict': True, 'contexts': ['cloud-gate', 'pr-policy'],
            'checks': [{'context': name, 'app_id': actions_app_id} for name in ('cloud-gate', 'pr-policy')]}),
            'REST checks differ from the live GitHub Actions App')
    reviews = value['required_pull_request_reviews']
    expected_reviews = {'dismiss_stale_reviews': True, 'require_code_owner_reviews': False,
                        'require_last_push_approval': False, 'required_approving_review_count': 0}
    require(type(reviews) is dict and set(expected_reviews) <= set(reviews) <=
            set(expected_reviews) | {'url', 'bypass_pull_request_allowances'}, 'Unknown or incomplete REST PR policy')
    canonical_reviews = {key: reviews[key] for key in expected_reviews}
    require(exact_data(canonical_reviews, expected_reviews), 'REST PR policy has changed')
    if 'bypass_pull_request_allowances' in reviews:
        allowances = reviews['bypass_pull_request_allowances']
        require(exact_data(allowances, {'users': [], 'teams': [], 'apps': []}), 'REST PR bypass is present or unknown')
        canonical_reviews['bypass_pull_request_allowances'] = allowances
    result = {**flags, 'required_status_checks': canonical_checks, 'required_pull_request_reviews': canonical_reviews}
    if 'restrictions' in value:
        require(value['restrictions'] is None, 'Unexpected REST push restriction')
        result['restrictions'] = None
    return result


def canonical_graphql_protection(value, branch, actions_app_id):
    expected = {'pattern': branch, 'isAdminEnforced': True, 'allowsForcePushes': False, 'allowsDeletions': False,
                'requiresConversationResolution': True, 'requiresApprovingReviews': True,
                'requiredApprovingReviewCount': 0, 'requiresCodeOwnerReviews': False, 'requireLastPushApproval': False,
                'requiresStatusChecks': True, 'requiresStrictStatusChecks': True,
                'requiredStatusChecks': [{'context': name, 'app': {'databaseId': actions_app_id, 'slug': 'github-actions'}}
                                         for name in ('cloud-gate', 'pr-policy')],
                'bypassPullRequestAllowances': {'totalCount': 0}, 'bypassForcePushAllowances': {'totalCount': 0},
                'branchProtectionRuleConflicts': {'totalCount': 0}}
    require(type(value) is dict and set(value) == set(expected) and type(value['requiredStatusChecks']) is list and
            all(type(row) is dict and type(row.get('context')) is str for row in value['requiredStatusChecks']),
            'Unknown or incomplete effective GraphQL protection')
    result = dict(value, requiredStatusChecks=sorted(value['requiredStatusChecks'], key=lambda row: row['context']))
    require(exact_data(result, expected), 'Effective GraphQL protection, integer counts or Actions checks differ')
    return result


def canonical_protections(config, rest, graphql, inventory, rulesets, actions_app_id):
    """Validate every observed ruleset, including fields hidden from public callers."""
    settings = config['protection_observation']
    require(type(actions_app_id) is int and actions_app_id == settings['github_actions_app_id'],
            'Live GitHub Actions App identity differs from the reviewed policy')
    require(type(rest) is dict and set(rest) == {'main', 'contribution'} and type(graphql) is dict and
            set(graphql) == {'repository'} and type(graphql['repository']) is dict and
            set(graphql['repository']) == {'main', 'contribution'}, 'Incomplete branch protection inventory')
    canonical_graphql = {}
    for branch in ('main', 'contribution'):
        ref = graphql['repository'][branch]
        require(type(ref) is dict and set(ref) == {'branchProtectionRule'}, 'Effective branch rule is missing or unknown')
        canonical_graphql[branch] = canonical_graphql_protection(ref['branchProtectionRule'], branch, actions_app_id)
    fields = {'id', 'name', 'source_type', 'source', 'target', 'enforcement'}
    metadata = {'node_id', 'created_at', 'updated_at', '_links'}
    require(type(inventory) is list and type(rulesets) is list and len(inventory) == len(rulesets) == len(settings['rulesets']),
            'Complete reviewed ruleset inventory is missing')
    canonical_inventory, canonical_rules = [], []
    for rows, details in ((inventory, False), (rulesets, True)):
        required = fields | ({'conditions', 'rules', 'bypass_actors'} if details else set())
        allowed = required | metadata | ({'current_user_can_bypass'} if details else set())
        result = []
        for row in rows:
            require(type(row) is dict and required <= set(row) <= allowed and type(row['id']) is int,
                    'Ruleset fields are missing, hidden or unknown')
            canonical = {key: row[key] for key in required}
            pin = next((item for item in settings['rulesets'] if item['id'] == row['id']), None)
            require(pin is not None, 'Unreviewed ruleset identity')
            expected = {'id': pin['id'], 'name': pin['name'], 'source_type': 'Repository', 'source': REPOSITORY,
                        'target': 'tag', 'enforcement': 'active'}
            if details:
                require(type(row['rules']) is list and all(type(rule) is dict and type(rule.get('type')) is str
                        for rule in row['rules']), 'Ruleset restrictions are unknown')
                canonical['rules'] = sorted(row['rules'], key=lambda rule: rule['type'])
                expected |= {'conditions': {'ref_name': {'include': [pin['include']], 'exclude': []}},
                             'rules': [{'type': 'deletion'}, {'type': 'update'}], 'bypass_actors': []}
                require('current_user_can_bypass' not in row or row['current_user_can_bypass'] == 'never',
                        'Owner reports a tag bypass')
            require(exact_data(canonical, expected), 'Ruleset restrictions, sources or actual bypass list differ')
            result.append(canonical)
        require(len({row['id'] for row in result}) == len(result), 'Duplicate observed ruleset')
        result.sort(key=lambda row: row['id'])
        if details:
            canonical_rules = result
        else:
            canonical_inventory = result
    return {'rest': {branch: canonical_rest_protection(rest[branch], actions_app_id) for branch in ('main', 'contribution')},
            'graphql': canonical_graphql, 'ruleset_inventory': canonical_inventory, 'rulesets': canonical_rules}


def collect_owner_protection_observation(client, config, source, actions_app_id):
    """For the local owner only: two complete admin reads precede any public statement."""
    measured = datetime.datetime.now(datetime.timezone.utc).replace(microsecond=0)
    snapshots = []
    for _ in range(2):
        require(client.get('/git/ref/heads/main')['object']['sha'] == source, 'Publication main changed during owner collection')
        settings = client.get('/immutable-releases')
        require(type(settings) is dict and set(settings) == {'enabled', 'enforced_by_owner'} and
                settings['enabled'] is False and settings['enforced_by_owner'] is False,
                'Actual owner immutability read is missing, enabled or unknown')
        rest = {branch: client.get('/branches/' + branch + '/protection') for branch in ('main', 'contribution')}
        graphql = client.graphql(PROTECTION_QUERY)
        inventory = client.get('/rulesets?includes_parents=true&per_page=100')
        require(type(inventory) is list and len(inventory) < 100 and all(type(row) is dict and
                type(row.get('id')) is int and row['id'] > 0 for row in inventory), 'Owner ruleset inventory is incomplete')
        rulesets = [client.get('/rulesets/' + str(row['id'])) for row in inventory]
        snapshots.append({'observed_settings': {'enabled': settings['enabled'], 'enforced_by_owner': settings['enforced_by_owner']},
            'observed_protections': canonical_protections(config, rest, graphql, inventory, rulesets, actions_app_id)})
    require(exact_data(snapshots[0], snapshots[1]), 'Owner settings or complete protection details changed between reads')
    require(client.get('/git/ref/heads/main')['object']['sha'] == source, 'Publication main changed after owner collection')
    return snapshots[0] | {'observed_at_utc': measured.strftime('%Y-%m-%dT%H:%M:%SZ')}


def owner_observation(config, version, source, selection, actions_app_id, *, now=None):
    """An owner admin observation is time-bound evidence, not a cloud admin re-read."""
    settings = config['protection_observation']
    require(version == config['first_preview_version'], 'Owner observation is only valid for the first preview')
    route = f'/repos/{REPOSITORY}/issues/{settings["issue_number"]}'
    issue = public_json(route)
    require(type(issue) is dict and type(issue.get('number')) is int and
            issue.get('number') == settings['issue_number'] and 'pull_request' not in issue and
            issue.get('state') == 'open' and issue.get('repository_url') == f'https://api.github.com/repos/{REPOSITORY}' and
            type(issue.get('user')) is dict and type(issue['user'].get('id')) is int and
            issue['user'].get('login') == OWNER and issue['user'].get('id') == OWNER_ID and
            hashlib.sha256((issue.get('body') or '').encode()).hexdigest() == settings['issue_body_sha256'],
            'Owner observation Issue identity or context changed')
    count = issue.get('comments')
    require(type(count) is int and 0 <= count <= 100 * settings['max_comment_pages'],
            'Owner observation comment history is incomplete or excessive')
    comments = []
    for page in range(1, (count + 99) // 100 + 1):
        part = public_json(route + f'/comments?per_page=100&page={page}')
        require(type(part) is list and len(part) == min(100, count - (page - 1) * 100) and all(type(entry) is dict and
                type(entry.get('user')) is dict and type(entry['user'].get('id')) is int and
                type(entry['user'].get('login')) is str for entry in part), 'Invalid owner observation comment page')
        comments.extend(part)
    ids = [entry.get('id') for entry in comments]
    require(len(comments) == count and all(type(value) is int and value > 0 for value in ids) and
            ids == sorted(set(ids)), 'Owner observation history must be complete and ordered')
    after = public_json(route)
    require(type(after) is dict and type(after.get('comments')) is int and after.get('comments') == count and
            after.get('updated_at') == issue.get('updated_at') and
            after.get('body') == issue.get('body') and after.get('state') == 'open',
            'Owner observation history changed during its read')
    owners = [entry for entry in comments if entry.get('user', {}).get('login') == OWNER and
              entry['user'].get('id') == OWNER_ID]
    require(owners, 'Fresh owner complete protection observation is missing')
    latest = owners[-1]
    body = latest.get('body')
    require(latest['user'].get('type') == 'User' and latest.get('author_association') == 'OWNER' and
            latest.get('issue_url') == 'https://api.github.com' + route and
            latest.get('created_at') == latest.get('updated_at') and type(body) is str and
            len(body.encode()) <= 32768 and body.startswith(OBSERVATION_MARKER + '\n'),
            'Latest owner statement is edited or is not a complete v2 protection observation')
    statement = json.loads(body[len(OBSERVATION_MARKER) + 1:], object_pairs_hook=unique_object)
    keys = {'schema_version', 'kind', 'repository', 'issue_number', 'owner', 'publication_source_sha',
            'preview_version', 'selection', 'observed_settings', 'observed_protections', 'observed_at_utc', 'expires_at_utc',
            'hold_setting_unchanged', 'hold_protections_unchanged', 'hold_publication_source_unchanged', 'hold_evidence_unchanged'}
    require(type(statement) is dict and set(statement) == keys and type(statement['selection']) is dict and
            set(statement['selection']) == {'source_sha', 'run_id', 'run_attempt', 'artifact_id', 'watch_sha256'},
            'Invalid owner observation schema or producing tuple')
    declared = statement['selection']
    selected_watch(declared['source_sha'], declared['run_id'], declared['run_attempt'],
                   declared['artifact_id'], declared['watch_sha256'])
    require(type(statement) is dict and set(statement) == keys and type(statement['schema_version']) is int and
            statement['schema_version'] == 2 and statement['kind'] == OBSERVATION_KIND and
            statement['repository'] == REPOSITORY and type(statement['issue_number']) is int and
            statement['issue_number'] == settings['issue_number'] and type(statement['owner']) is dict and
            type(statement['owner'].get('id')) is int and exact_data(statement['owner'], {'login': OWNER, 'id': OWNER_ID}) and
            statement['publication_source_sha'] == source and statement['preview_version'] == version and
            exact_data(statement['selection'], selection) and statement['hold_setting_unchanged'] is True and
            statement['hold_evidence_unchanged'] is True and statement['hold_protections_unchanged'] is True and
            statement['hold_publication_source_unchanged'] is True,
            'Owner observation does not bind this exact publication and producing tuple')
    observed = statement['observed_settings']
    require(type(observed) is dict and set(observed) == {'enabled', 'enforced_by_owner'} and
            observed['enabled'] is False and observed['enforced_by_owner'] is False,
            'Repository immutability is enabled or its owner observation is unknown')
    protections = statement['observed_protections']
    require(type(protections) is dict and set(protections) == {'rest', 'graphql', 'ruleset_inventory', 'rulesets'} and
            type(protections['graphql']) is dict and set(protections['graphql']) == {'main', 'contribution'},
            'Owner complete protection snapshot is missing')
    canonical = canonical_protections(config, protections['rest'], {'repository': {branch: {'branchProtectionRule': rule}
        for branch, rule in protections['graphql'].items()}}, protections['ruleset_inventory'], protections['rulesets'], actions_app_id)
    require(exact_data(canonical, protections), 'Owner snapshot contains noncanonical or unknown public fields')
    measured, expiry = utc_second(statement['observed_at_utc']), utc_second(statement['expires_at_utc'])
    created = utc_second(latest['created_at'])
    now = datetime.datetime.now(datetime.timezone.utc) if now is None else now
    require(now.tzinfo is not None and 0 <= (created - measured).total_seconds() <= settings['max_comment_delay_seconds'] and
            expiry == measured + datetime.timedelta(seconds=settings['max_age_seconds']) and measured <= created <= now < expiry,
            'Owner immutability observation is stale, future-dated or delayed')
    return {'issue_number': settings['issue_number'], 'comment_id': latest['id'],
            'body_sha256': hashlib.sha256(body.encode()).hexdigest(), 'created_at': latest['created_at'],
            'observed_at_utc': statement['observed_at_utc'], 'expires_at_utc': statement['expires_at_utc'],
            'publication_source_sha': source, 'preview_version': version, 'selection': selection,
            'observed_settings': observed, 'observed_protections': canonical}


def require_observation_seal(config, manifest, receipt, source, actions_app_id):
    selection = selected_watch(manifest['source_sha'], manifest['run_id'], manifest['run_attempt'],
                               manifest['artifact_id'], manifest['watch']['sha256'])
    actual = owner_observation(config, manifest['preview_version'], source, selection, actions_app_id)
    require(exact_data(receipt.get('protection_observation'), actual),
            'Fresh owner observation differs from the exact verification seal')
    return actual


def preview_tag(version):
    require(VERSION.fullmatch(version) and version != '0.0.0', 'Use a positive canonical preview version')
    return 'preview-' + version


def json_bytes(value):
    return (json.dumps(value, ensure_ascii=False, indent=2) + '\n').encode('utf-8')


def asset_name(source, run_id, attempt, digest, suffix):
    name = f'watch-preview-s{source}-r{run_id}-a{attempt}-h{digest}.{suffix}'
    require(ASSET.fullmatch(name), 'Invalid immutable asset identity')
    return name


def tag_target(client, tag):
    matches = [entry for entry in client.pages('/tags') if entry['name'] == tag]
    require(len(matches) <= 1, 'Duplicate preview tag')
    return matches[0]['commit']['sha'] if matches else None


def preview_releases(client):
    result = {}
    for entry in client.pages('/releases'):
        if not entry['tag_name'].startswith('preview-'):
            continue
        version = entry['tag_name'].removeprefix('preview-')
        require(VERSION.fullmatch(version), 'Invalid existing preview tag')
        require(entry['tag_name'] not in result, 'Duplicate preview Release')
        require(entry['prerelease'] is True, 'A test preview must remain a prerelease')
        result[entry['tag_name']] = entry
    return result


def immutable_asset_inventory(assets):
    require(len(assets) <= 4096 and len({entry['name'] for entry in assets}) == len(assets), 'Invalid or excessive preview inventory')
    for entry in assets:
        match = ASSET.fullmatch(entry['name'])
        require(match is not None, 'Unexpected existing preview asset; owner review required')
        require(entry.get('state') == 'uploaded' and entry.get('digest') == 'sha256:' + match[1],
                'Existing asset hash or state differs; never replace it')
    return {entry['name']: entry for entry in assets}


def rolling_asset_inventory(assets, fixed_name):
    """Only the first preview owns these names; unrelated attachments remain outside cleanup."""
    require(type(assets) is list and len(assets) <= 4096, 'Invalid or excessive preview inventory')
    result = {}
    ids = set()
    for entry in assets:
        require(type(entry) is dict and type(entry.get('name')) is str and type(entry.get('id')) is int and
                entry['id'] > 0 and entry['name'] not in result and entry['id'] not in ids,
                'Invalid or duplicate preview asset identity')
        match = ASSET.fullmatch(entry['name'])
        if match:
            require(entry.get('state') == 'uploaded' and entry.get('digest') == 'sha256:' + match[1],
                    'Existing preview asset hash or state differs')
        elif entry['name'] == fixed_name:
            require(entry.get('state') == 'uploaded' and type(entry.get('digest')) is str and
                    re.fullmatch(r'sha256:[0-9a-f]{64}', entry['digest']), 'Invalid fixed preview asset')
        # A failed temporary upload can leave a starter asset. It is never selected as verified
        # bytes, and cleanup may remove it only after the new fixed APK has been verified.
        result[entry['name']] = entry
        ids.add(entry['id'])
    return result


def staged_asset_name(apk_name, run_id, attempt):
    match = ASSET.fullmatch(apk_name)
    require(match is not None and match[2] == 'apk' and type(run_id) is int and run_id > 0 and
            type(attempt) is int and attempt > 0, 'Invalid staged Watch asset binding')
    name = apk_name.removesuffix('.apk') + f'-publish-r{run_id}-a{attempt}.apk'
    require(STAGED_ASSET.fullmatch(name), 'Invalid staged Watch asset name')
    return name


def check_preview_asset_metadata(asset, digest, byte_count):
    require(asset.get('state') == 'uploaded' and asset.get('digest') == 'sha256:' + digest and
            type(asset.get('size')) is int and asset['size'] == byte_count, 'Preview asset metadata differs')


def verify_preview_asset(client, asset, digest, byte_count):
    check_preview_asset_metadata(asset, digest, byte_count)
    downloaded = client.download_release_asset(asset['id'])
    require(len(downloaded) == byte_count and hashlib.sha256(downloaded).hexdigest() == digest,
            'Uploaded preview bytes differ')
    return downloaded


def same_preview_asset(actual, expected):
    # Download counters can change during our own byte verification; they are not asset identity.
    return type(actual) is dict and exact_data({key: actual.get(key) for key in ('id', 'name', 'state', 'digest', 'size')},
                                               {key: expected.get(key) for key in ('id', 'name', 'state', 'digest', 'size')})


def replace_first_watch_asset(client, release, manifest, directory, apk_name, config, run_id, attempt, before_replace):
    """Stage and verify before replacing; a failed write keeps a verified APK for explicit recovery."""
    tag = preview_tag(config['first_preview_version'])
    require(manifest['tag'] == tag and release['tag_name'] == tag and release.get('immutable') is False,
            'Only the mutable first preview may replace Watch assets')
    fixed_name = config['first_release_asset_name']
    route = f'/repos/{REPOSITORY}/releases/assets/'
    collection = f'/releases/{release["id"]}/assets'
    expected = manifest['watch']['sha256']
    data = (directory / apk_name).read_bytes()
    require(hashlib.sha256(data).hexdigest() == expected, 'Selected Watch bytes changed before staging')
    present = rolling_asset_inventory(client.pages(collection), fixed_name)
    fixed = present.get(fixed_name)
    if fixed:
        previous = LATEST.findall(release.get('body') or '')
        allowed = {'sha256:' + expected}
        if len(previous) == 1:
            allowed.add('sha256:' + previous[0][3])
        require(fixed['digest'] in allowed, 'Fixed APK differs from the selected or latest recorded bytes')
    if fixed is not None and fixed['digest'] == 'sha256:' + expected:
        verify_preview_asset(client, fixed, expected, len(data))
    else:
        staged_name = staged_asset_name(apk_name, run_id, attempt)
        prefix = apk_name.removesuffix('.apk') + '-publish-'
        candidates = sorted((entry for name, entry in present.items()
                             if name.startswith(prefix) and STAGED_ASSET.fullmatch(name)), key=lambda entry: entry['id'])
        # A new publication can recover the original verified stage. Every matching copy must
        # agree with the selected bytes; a partial or corrupt copy is never a reason to reupload.
        for candidate in candidates:
            require(verify_preview_asset(client, candidate, expected, len(data)) == data,
                    'Same-input staged Watch copies differ')
        if candidates:
            staged = candidates[0]
            staged_name = staged['name']
        else:
            client.request('POST', f'/repos/{REPOSITORY}/releases/{release["id"]}/assets?name=' +
                           urllib.parse.quote(staged_name, safe=''), data, binary=True, upload=True)
        uploaded = rolling_asset_inventory(client.pages(collection), fixed_name)
        require(staged_name in uploaded, 'Staged Watch APK is missing')
        staged = uploaded[staged_name]
        if candidates:
            require(same_preview_asset(staged, candidates[0]), 'Verified staged Watch asset changed before replacement')
        else:
            verify_preview_asset(client, staged, expected, len(data))
        before_replace()
        if fixed is not None:
            require(same_preview_asset(uploaded.get(fixed_name), fixed), 'Fixed Watch asset changed during staging')
            client.request('DELETE', route + str(fixed['id']))
        else:
            require(fixed_name not in uploaded, 'A fixed Watch asset appeared during staging')
        client.request('PATCH', route + str(staged['id']), {'name': fixed_name})
        present = rolling_asset_inventory(client.pages(collection), fixed_name)
        require(fixed_name in present and present[fixed_name]['id'] == staged['id'], 'Fixed Watch rename was not confirmed')
        fixed = present[fixed_name]
        verify_preview_asset(client, fixed, expected, len(data))
    before_replace()
    current = rolling_asset_inventory(client.pages(collection), fixed_name)
    require(same_preview_asset(current.get(fixed_name), fixed), 'Verified fixed Watch asset changed before cleanup')
    for name, entry in current.items():
        if name != fixed_name and (ASSET.fullmatch(name) or STAGED_ASSET.fullmatch(name)):
            client.request('DELETE', route + str(entry['id']))
    after = rolling_asset_inventory(client.pages(collection), fixed_name)
    require(same_preview_asset(after.get(fixed_name), fixed) and not any(ASSET.fullmatch(name) or STAGED_ASSET.fullmatch(name)
            for name in after), 'First preview asset cleanup is incomplete')
    check_preview_asset_metadata(after[fixed_name], expected, len(data))
    return fixed_name


def validate_update(first_tag, tag, release, manifest, cwd=ROOT):
    require(release.get('immutable') is False, 'Immutable Release cannot accept the rolling preview update')
    previous = LATEST.findall(release.get('body') or '')
    if not previous:
        require(release['draft'] is True, 'Published preview lacks its source pointer')
        return
    require(len(previous) == 1, 'Ambiguous latest preview pointer')
    prior_source = previous[0][0]
    selected_source = manifest['source_sha']
    if tag != first_tag:
        selected = (selected_source, str(manifest['run_id']), str(manifest['run_attempt']), manifest['watch']['sha256'])
        require(previous[0] == selected, 'Later test previews must preserve the original producing tuple and Watch bytes')
    if prior_source != selected_source:
        require(tag == first_tag, 'Later test previews require a new versioned Release')
        require(git('merge-base', prior_source, selected_source, cwd=cwd) == prior_source,
                'Latest pointer cannot move to an older or unrelated source')


def verify_later_preview_assets(client, release, assets, directory, manifest_name, apk_name, files):
    """Only original immutable inputs can complete a draft or verify an already published preview."""
    present = immutable_asset_inventory(assets)
    require(set(files) == {manifest_name, apk_name}, 'Later preview requires the exact Watch and manifest pair')
    require(set(present) <= set(files), 'Later preview assets belong to another producing input')
    if present:
        require(manifest_name in present, 'Later preview is missing its original full input manifest')
    if release['draft'] is not True:
        require(set(present) == set(files), 'Published later preview is missing its original assets')
    for name, entry in present.items():
        original = (directory / name).read_bytes()
        require(verify_preview_asset(client, entry, files[name], len(original)) == original,
                'Later preview original bytes differ')
    return present


def select_watch(client, run_id, attempt, artifact_id, destination):
    run = client.get(f'/actions/runs/{run_id}/attempts/{attempt}')
    source, branch, event = run['head_sha'], run['head_branch'], run['event']
    require(branch in ('main', 'contribution') and event in ('push', 'workflow_dispatch'), 'Only stable branch Debug may be previewed')
    validate_run(run, attempt, source, '.github/workflows/cloud-build.yml', event, branch, require_success=True)
    jobs = client.pages(f'/actions/runs/{run_id}/attempts/{attempt}/jobs', 'jobs')
    for name in ('preflight', 'android-compile', 'sign-debug', 'cloud-gate'):
        matching = [entry for entry in jobs if entry['name'] == name]
        require(len(matching) == 1 and matching[0]['conclusion'] == 'success', 'Stable Debug job did not succeed: ' + name)
    require(git('merge-base', source, 'origin/' + branch) == source, 'Selected source is no longer on its trusted branch')
    plan = project_plan(ROOT, source)
    provenance = fetch_artifact(client, artifact_id, run_id=run_id, attempt=attempt, source_sha=source,
        workflow_path='.github/workflows/cloud-build.yml', event=event, branch=branch,
        job='sign-debug', name=f'watch-debug-{run_id}-{attempt}', destination=destination,
        allowed=artifact_files('debug', plan), require_success=True)
    manifest_path = destination / 'build-manifest.json'
    manifest = json.loads(manifest_path.read_text(encoding='utf-8'))
    expected = {'repository': REPOSITORY, 'source_sha': source, 'build_sha': source,
                'run_id': run_id, 'run_attempt': attempt, 'event': event,
                'ref': 'refs/heads/' + branch, 'mode': 'debug'}
    require(all(type(manifest.get(key)) is type(value) and manifest[key] == value for key, value in expected.items()),
            'Signed build provenance mismatch')
    version = properties_from_source(source)
    validate_artifacts(manifest, 'debug', version, plan, signing='stable')
    validate_archive(destination / ARCHIVE_FILE, {key: manifest[key] for key in BINDING_KEYS}, manifest['debug_test_evidence'])
    watches = [entry for entry in manifest['artifacts'] if entry['role'] == 'watch' and entry['kind'] == 'application']
    require(len(watches) == 1, 'Exactly one Watch application is required')
    watch = watches[0]
    apk = destination / watch['file']
    tools = build_tools(properties(ROOT / '.ci/toolchain.properties'))
    pin = json.loads((ROOT / '.ci/signing-certificates.json').read_text(encoding='utf-8'))['debug']
    identity = inspect_apk(apk, tools, expected_identity('debug', version, 'watch'))
    require(certificate(apk, tools, pin) == watch['certificate_sha256'], 'Stable Debug certificate mismatch')
    require(sha256(apk) == watch['sha256'] and native_abis(apk) == watch['abis'], 'Watch bytes or ABIs differ')
    require_license_evidence(apk, 'watch', manifest)
    unsigned = manifest['input_artifact']
    metadata = client.get('/actions/artifacts/' + str(unsigned['id']))
    require(unsigned['run_id'] == run_id and unsigned['run_attempt'] == attempt and
            unsigned['name'] == f'unsigned-debug-{run_id}-{attempt}' and
            metadata['workflow_run']['id'] == run_id and metadata['workflow_run']['head_sha'] == source and
            metadata['digest'] == 'sha256:' + unsigned['sha256'], 'Stable signing input binding differs')
    return {'source_sha': source, 'tree_sha': git('rev-parse', source + '^{tree}'), 'build_sha': source,
            'run_id': run_id, 'run_attempt': attempt, 'artifact_id': artifact_id,
            'archive_sha256': provenance['sha256'], 'build_manifest_sha256': sha256(manifest_path),
            'unsigned_artifact_id': unsigned['id'], 'unsigned_archive_sha256': unsigned['sha256'],
            'watch': {'sha256': watch['sha256'], 'bytes': apk.stat().st_size, 'identity': identity,
                      'certificate_sha256': pin, 'abis': watch['abis']}}, apk


def properties_from_source(source):
    from version_policy import parse_version
    return parse_version(git('show', source + ':version.properties'))


def verify(version, run_id, attempt, artifact_id, confirmation):
    owner_context()
    config, client = policy(), GitHub()
    tag = preview_tag(version)
    require(git('rev-parse', 'HEAD') == os.environ['GITHUB_SHA'], 'Verification checkout mismatch')
    run = client.get(f'/actions/runs/{os.environ["GITHUB_RUN_ID"]}/attempts/{os.environ["GITHUB_RUN_ATTEMPT"]}')
    validate_run(run, int(os.environ['GITHUB_RUN_ATTEMPT']), os.environ['GITHUB_SHA'], WORKFLOW_PATH,
                 'workflow_dispatch', 'main')
    target = tag_target(client, tag)
    first_tag = preview_tag(config['first_preview_version'])
    observation = None
    if tag == first_tag:
        confirmed = re.fullmatch(f'{run_id}/{attempt}/{artifact_id}:([0-9a-f]{{64}})', confirmation)
        require(confirmed is not None, 'Owner confirmation must bind the exact Watch hash')
        selected_run = client.get(f'/actions/runs/{run_id}/attempts/{attempt}')
        selection = selected_watch(selected_run['head_sha'], run_id, attempt, artifact_id, confirmed[1])
        require(client.get('/git/ref/heads/main')['object']['sha'] == os.environ['GITHUB_SHA'],
                'Owner observation requires current publication main')
        actions_app_id = verify_publication_origin(client, os.environ['GITHUB_SHA'])
        observation = owner_observation(config, version, os.environ['GITHUB_SHA'], selection, actions_app_id)
    binding, apk = select_watch(client, run_id, attempt, artifact_id, ROOT / 'preview-input')
    exact_confirmation = f'{run_id}/{attempt}/{artifact_id}:{binding["watch"]["sha256"]}'
    require(confirmation == exact_confirmation, 'Owner confirmation must bind the exact Watch bytes')
    if tag == first_tag:
        initial = (config['first_source_sha'], config['first_run_id'], config['first_run_attempt'],
                   config['first_artifact_id'], config['first_watch_sha256'])
        selected = (binding['source_sha'], run_id, attempt, artifact_id, binding['watch']['sha256'])
        require(target == config['first_source_sha'] or target is None and selected == initial,
                'First preview tag must freeze the authorized initial source')
        tag_source = config['first_source_sha']
    else:
        existing = preview_releases(client)
        if tag not in existing:
            require(tuple(map(int, version.split('.'))) > max((tuple(map(int, key.removeprefix('preview-').split('.')))
                    for key in existing), default=tuple(map(int, config['first_preview_version'].split('.')))),
                    'Later previews require a higher preview version')
        tag_source = binding['source_sha']
    require(target is None or target == tag_source, 'Existing preview tag points to different source')
    public = {'schema_version': 1, 'kind': 'watch-test-preview', 'preview_version': version,
              'tag': tag, 'tag_source_sha': tag_source, **binding,
              'publication_scope': ['watch'], 'signing_kind': 'stable-debug',
              'device_acceptance': 'PENDING', 'full_128_256_acceptance': 'PENDING',
              'formal_candidate_approval': 'NOT_GRANTED', 'native_companion_asset': 'EXCLUDED'}
    apk_name = asset_name(binding['source_sha'], run_id, attempt, binding['watch']['sha256'], 'apk')
    public['watch']['asset'] = apk_name
    content = json_bytes(public)
    manifest_name = asset_name(binding['source_sha'], run_id, attempt, hashlib.sha256(content).hexdigest(), 'json')
    output = ROOT / 'preview-verified'
    output.mkdir()
    shutil.copyfile(apk, output / apk_name)
    (output / manifest_name).write_bytes(content)
    write_json(output / 'verification.json', {'schema_version': 1, 'publication_source_sha': os.environ['GITHUB_SHA'],
        'publication_run_id': int(os.environ['GITHUB_RUN_ID']), 'publication_run_attempt': int(os.environ['GITHUB_RUN_ATTEMPT']),
        'manifest': manifest_name, 'files': {apk_name: sha256(output / apk_name), manifest_name: sha256(output / manifest_name)},
        'protection_observation': observation})
    write_checksums(output)
    with open(os.environ['GITHUB_OUTPUT'], 'a', encoding='utf-8') as stream:
        stream.write('manifest=' + manifest_name + '\napk=' + apk_name + '\n')


def release_body(manifest, manifest_name, web_url):
    require(web_url in ('', 'https://onlinemo.github.io/MeloX-Watch/'), 'Unexpected public Web preview URL')
    base = f'https://github.com/{REPOSITORY}/releases/download/{manifest["tag"]}/'
    watch = manifest['watch']
    config = policy()
    first = manifest['tag'] == preview_tag(config['first_preview_version'])
    name = config['first_release_asset_name'] if first else watch['asset']
    text = ('实验测试预览，使用固定Debug证书的`.dev`手表包。设备、128项需求与256个原AC继续待验，'
            '正式候选和完整产品发布尚未获准。原生Android伴侣仍在开发，本次不含手机APK。\n\n'
            f'[下载最新手表APK]({base}{name})')
    if not first:
        text += f' · [精确来源与SHA256]({base}{manifest_name})'
    text += ('\n\n'
            f'APK版本：`{watch["identity"]["version_name"]} / {watch["identity"]["version_code"]}`；'
            f'来源：`{manifest["source_sha"]}`；云端运行：`{manifest["run_id"]}/{manifest["run_attempt"]}`。\n'
            f'APK SHA-256：`{watch["sha256"]}`。\n'
            f'原tag始终指向`{manifest["tag_source_sha"]}`。\n')
    if web_url:
        text += '\n[浏览器伴侣与手表界面预览](' + web_url + ')；浏览器证据与Android设备验收分别记录。\n'
    if first:
        text += '\n首预览在同一Release覆盖更新，只保留上述最新手表APK；后续预览使用递增的新版本。\n'
        public = {**manifest, 'watch': {**watch, 'asset': name}}
        text += '\n<details><summary>完整来源与核验信息</summary>\n\n```json\n' + json_bytes(public).decode('utf-8') + '\n```\n</details>\n'
    else:
        text += '\n本预览的tag与已发布字节保持；更新另建递增的新预览版本。\n'
    return text + f'\n<!-- TEST-PREVIEW-01-LATEST source={manifest["source_sha"]} run={manifest["run_id"]} attempt={manifest["run_attempt"]} sha256={watch["sha256"]} -->\n'


def publish(artifact_id, manifest_name, apk_name, web_url):
    owner_context()
    config, client = policy(), GitHub()
    source = os.environ['GITHUB_SHA']
    run_id, attempt = int(os.environ['GITHUB_RUN_ID']), int(os.environ['GITHUB_RUN_ATTEMPT'])
    require(git('rev-parse', 'HEAD') == source and client.get('/git/ref/heads/main')['object']['sha'] == source,
            'Publication must use the selected current main logic')
    directory = ROOT / 'verified-preview-input'
    fetch_artifact(client, artifact_id, run_id=run_id, attempt=attempt, source_sha=source,
        workflow_path=WORKFLOW_PATH, event='workflow_dispatch', branch='main', job='verify-preview-input',
        name=f'preview-verified-{run_id}-{attempt}', destination=directory,
        allowed={manifest_name, apk_name, 'verification.json', 'SHA256SUMS'})
    receipt = json.loads((directory / 'verification.json').read_text(encoding='utf-8'))
    require(receipt['publication_source_sha'] == source and receipt['publication_run_id'] == run_id and
            receipt['publication_run_attempt'] == attempt and receipt['manifest'] == manifest_name and
            set(receipt['files']) == {manifest_name, apk_name}, 'Verification receipt differs from this publication')
    for name, digest in receipt['files'].items():
        match = ASSET.fullmatch(name)
        require(match is not None and match[1] == digest == sha256(directory / name), 'Verified output changed')
    manifest = json.loads((directory / manifest_name).read_text(encoding='utf-8'))
    tag, first_tag = manifest['tag'], preview_tag(config['first_preview_version'])
    require(tag == preview_tag(manifest['preview_version']) and manifest['kind'] == 'watch-test-preview' and
            manifest['publication_scope'] == ['watch'] and manifest['watch']['asset'] == apk_name and
            manifest['signing_kind'] == 'stable-debug', 'Publication requires the Watch-only preview manifest')
    require(apk_name == asset_name(manifest['source_sha'], manifest['run_id'], manifest['run_attempt'],
                                  manifest['watch']['sha256'], 'apk') and
            manifest_name == asset_name(manifest['source_sha'], manifest['run_id'], manifest['run_attempt'],
                                        sha256(directory / manifest_name), 'json'), 'Public manifest and asset identities differ')
    if tag == first_tag:
        require(manifest['tag_source_sha'] == config['first_source_sha'], 'First preview tag contract changed')
    tools = build_tools(properties(ROOT / '.ci/toolchain.properties'))
    pins = json.loads((ROOT / '.ci/signing-certificates.json').read_text(encoding='utf-8'))
    apk = directory / apk_name
    identity = manifest['watch']['identity']
    expected = expected_identity('debug', {'versionName': identity['version_name'], 'versionCode': identity['version_code']}, 'watch')
    require(identity == expected and inspect_apk(apk, tools, expected) == expected and
            sha256(apk) == manifest['watch']['sha256'], 'APK Watch Debug identity or bytes changed')
    require(certificate(apk, tools, pins['debug']) == manifest['watch']['certificate_sha256'] and
            native_abis(apk) == manifest['watch']['abis'], 'Preview certificate or ABIs changed')
    actions_app_id = None
    if tag == first_tag:
        actions_app_id = verify_publication_origin(client, source)
    else:
        verify_protections(client, source, tag)
    releases, target = preview_releases(client), tag_target(client, tag)
    require(target is None or target == manifest['tag_source_sha'], 'Preview tag changed; never move it')
    release = releases.get(tag)
    if release:
        validate_update(first_tag, tag, release, manifest)
        inventory = client.pages(f'/releases/{release["id"]}/assets')
        if tag == first_tag:
            rolling_asset_inventory(inventory, config['first_release_asset_name'])
        else:
            verify_later_preview_assets(client, release, inventory, directory, manifest_name, apk_name, receipt['files'])
    require(client.get('/git/ref/heads/main')['object']['sha'] == source, 'main changed during preview verification')
    if tag == first_tag:
        require_observation_seal(config, manifest, receipt, source, actions_app_id)
    elif release is not None and release['draft'] is not True:
        require(tag_target(client, tag) == manifest['tag_source_sha'], 'Published later preview tag is missing or changed')
        verify_protections(client, source, tag)
        with open(os.environ['GITHUB_STEP_SUMMARY'], 'a', encoding='utf-8') as stream:
            stream.write(f'Verified unchanged Watch-only test preview `{tag}` from `{manifest["source_sha"]}` / '
                         f'`{manifest["run_id"]}/{manifest["run_attempt"]}`. No tag, Release or asset write was needed.\n')
        return
    if target is None:
        created = client.request('POST', f'/repos/{REPOSITORY}/git/tags', {'tag': tag,
            'message': 'MeloX Watch experimental test preview ' + manifest['preview_version'],
            'object': manifest['tag_source_sha'], 'type': 'commit',
            'tagger': {'name': OWNER, 'email': OWNER_EMAIL,
                       'date': datetime.datetime.now(datetime.timezone.utc).isoformat()}})
        client.request('POST', f'/repos/{REPOSITORY}/git/refs', {'ref': 'refs/tags/' + tag, 'sha': created['sha']})
    if release is None:
        release = client.request('POST', f'/repos/{REPOSITORY}/releases', {'tag_name': tag,
            'target_commitish': manifest['tag_source_sha'], 'name': 'MeloX Watch 测试预览 ' + manifest['preview_version'],
            'draft': True, 'prerelease': True, 'make_latest': 'false', 'body': ''})
    if tag == first_tag:
        def before_replace():
            require(tag_target(client, tag) == manifest['tag_source_sha'], 'Preview tag changed before asset replacement')
            require(client.get('/git/ref/heads/main')['object']['sha'] == source, 'main changed before asset replacement')
            require_observation_seal(config, manifest, receipt, source, actions_app_id)
        replace_first_watch_asset(client, release, manifest, directory, apk_name, config, run_id, attempt, before_replace)
    else:
        present = verify_later_preview_assets(client, release, client.pages(f'/releases/{release["id"]}/assets'),
                                              directory, manifest_name, apk_name, receipt['files'])
        # Persist the full producing identity before APK bytes, so a partial draft still has
        # an exact artifact/manifest binding for recovery rather than only a source pointer.
        for name in (manifest_name, apk_name):
            if name in present:
                continue
            client.request('POST', f'/repos/{REPOSITORY}/releases/{release["id"]}/assets?name=' + urllib.parse.quote(name, safe=''),
                           (directory / name).read_bytes(), binary=True, upload=True)
        after = verify_later_preview_assets(client, release, client.pages(f'/releases/{release["id"]}/assets'),
                                            directory, manifest_name, apk_name, receipt['files'])
        require(set(present) <= set(after) and set(receipt['files']) <= set(after), 'Preview asset inventory is incomplete')
    require(tag_target(client, tag) == manifest['tag_source_sha'], 'Published preview tag changed')
    require(client.get('/git/ref/heads/main')['object']['sha'] == source, 'main changed before preview body publication')
    if tag == first_tag:
        require_observation_seal(config, manifest, receipt, source, actions_app_id)
    client.request('PATCH', f'/repos/{REPOSITORY}/releases/{release["id"]}', {
        'draft': False, 'prerelease': True, 'make_latest': 'false',
        'body': release_body(manifest, manifest_name, web_url)})
    if tag == first_tag:
        live_actions_app_id = verify_publication_origin(client, source)
        require_observation_seal(config, manifest, receipt, source, live_actions_app_id)
    else:
        verify_protections(client, source, tag)
    with open(os.environ['GITHUB_STEP_SUMMARY'], 'a', encoding='utf-8') as stream:
        stream.write(f'Published Watch-only test preview `{tag}` from `{manifest["source_sha"]}` / '
                     f'`{manifest["run_id"]}/{manifest["run_attempt"]}`. The original tag was preserved. '
                     'Device/full-scope/formal-candidate acceptance remains pending.\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('operation', choices=('verify', 'publish'))
    parser.add_argument('--preview-version', default='0.0.1')
    parser.add_argument('--run-id', type=int)
    parser.add_argument('--attempt', type=int)
    parser.add_argument('--artifact-id', required=True, type=int)
    parser.add_argument('--confirmation', default='')
    parser.add_argument('--manifest')
    parser.add_argument('--apk')
    parser.add_argument('--web-url', default='')
    args = parser.parse_args()
    if args.operation == 'verify':
        require(args.run_id and args.attempt, 'Exact producing run and attempt required')
        verify(args.preview_version, args.run_id, args.attempt, args.artifact_id, args.confirmation)
    else:
        require(args.manifest and args.apk, 'Exact verified filenames required')
        publish(args.artifact_id, args.manifest, args.apk, args.web_url)
