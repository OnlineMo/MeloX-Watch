"""把候选验收与真实保护绑定；readiness 的 true 不能独立授权发布。"""
import datetime
import fnmatch
import json
from pathlib import Path

from ci_common import ROOT, OWNER, git, require, sha256
from package_contract import exact_data, package_identity

GATES = {'P0_device_and_login', 'P1_playback_foundation', 'P2_online_features', 'P3_watch_mvp',
         'reference_device_background_audio', 'privacy_and_source_licenses',
         'install_and_known_limitations_docs', 'branch_and_tag_protections', 'signing_backup_verified'}

PROTECTION_QUERY = '''query BranchProtection {
  repository(owner: "OnlineMo", name: "MeloX-Watch") {
    main: ref(qualifiedName: "refs/heads/main") { branchProtectionRule { ...RequiredProtection } }
    contribution: ref(qualifiedName: "refs/heads/contribution") { branchProtectionRule { ...RequiredProtection } }
  }
}
fragment RequiredProtection on BranchProtectionRule {
  pattern isAdminEnforced allowsForcePushes allowsDeletions
  requiresConversationResolution requiresApprovingReviews requiredApprovingReviewCount
  requiresCodeOwnerReviews requireLastPushApproval requiresStatusChecks requiresStrictStatusChecks
  requiredStatusChecks { context app { databaseId slug } }
  bypassPullRequestAllowances { totalCount }
  bypassForcePushAllowances { totalCount }
  branchProtectionRuleConflicts { totalCount }
}
'''


def candidate_identity(manifest, provenance):
    if manifest.get('schema_version') in (2, 3):
        return {'run_id': provenance['run_id'], 'run_attempt': provenance['run_attempt'],
                'artifact_id': provenance['id'], 'archive_sha256': provenance['sha256'],
                'source_sha': manifest['source_sha'], 'snapshot_sha': manifest['snapshot_sha'],
                'version': manifest['version'], **package_identity(manifest['apks'], manifest['protocol'],
                                                                 schema_version=manifest['schema_version'])}
    return {'run_id': provenance['run_id'], 'run_attempt': provenance['run_attempt'],
            'artifact_id': provenance['id'], 'archive_sha256': provenance['sha256'],
            'source_sha': manifest['source_sha'], 'snapshot_sha': manifest['snapshot_sha'],
            'version': manifest['version'], 'apk_sha256': manifest['apk']['sha256'],
            'certificate_sha256': manifest['apk']['certificate_sha256']}


def approved_paths(version):
    return {'docs/13-仓库状态.md', '.ci/release-readiness.json'}, f'docs/releases/{version}/'


def validate_approval_history(source, approval, version, cwd=ROOT):
    require(git('merge-base', source, approval, cwd=cwd) == source, 'Candidate source is not an ancestor of approval')
    exact, prefix = approved_paths(version)
    for commit in git('rev-list', approval, '^' + source, cwd=cwd).splitlines():
        changes = git('diff-tree', '-m', '-r', '-z', '--no-commit-id', '--no-renames', '--name-only', commit, cwd=cwd)
        # 逐提交检查，拒绝先改代码再还原；仅比较最终 tree 会漏过这种情况。
        for path in filter(None, changes.split('\0')):
            require(path in exact or path.startswith(prefix), 'Build input changed after candidate preparation')


def report_file(root, relative, version, approval):
    prefix = f'docs/releases/{version}/'
    require(isinstance(relative, str) and relative.startswith(prefix), 'Evidence must be in this version report directory')
    path = (root / relative).resolve()
    require(path.is_relative_to((root / prefix).resolve()) and path.is_file() and not path.is_symlink(),
            'Evidence path is invalid or missing')
    tree = git('ls-tree', approval, '--', relative, cwd=root)
    require(tree.startswith('100644 blob '), 'Evidence must be a committed ordinary file')
    return path


def validate_approval(readiness, report, identity, approval, root=ROOT):
    version = identity['version']['versionName']
    require(type(readiness.get('schema_version')) is int and readiness['schema_version'] == 2 and
            exact_data(readiness.get('candidate'), identity), 'Readiness candidate binding missing')
    require(readiness.get('owner_approved') is True, 'Explicit candidate publication approval is missing')
    require(set(readiness.get('gates', {})) == GATES and all(value is True for value in readiness['gates'].values()),
            'Readiness gates are incomplete')
    split_watch = 'packages' in identity and any('variant' in entry for entry in identity['packages'])
    report_schema = 3 if split_watch else (2 if 'packages' in identity else 1)
    require(type(report.get('schema_version')) is int and report['schema_version'] == report_schema and
            exact_data(report.get('candidate'), identity), 'Evidence identifies a different candidate')
    decision = report.get('publication_approval', {})
    require(decision.get('owner') == OWNER and decision.get('approved') is True, 'Owner decision missing')
    try:
        approved_at = datetime.datetime.fromisoformat(decision['approved_at'].replace('Z', '+00:00'))
    except (KeyError, ValueError, TypeError):
        raise ValueError('Owner approval needs an explicit timestamp') from None
    require(approved_at.tzinfo is not None and approved_at <= datetime.datetime.now(datetime.timezone.utc), 'Invalid owner approval time')
    evidence = report.get('gate_evidence', {})
    require(set(evidence) == GATES, 'Per-gate evidence is incomplete')
    hashes = {}
    for gate, record in evidence.items():
        require(record.get('status') == 'passed' and isinstance(record.get('reports'), list) and record['reports'],
                'Gate lacks accepted evidence: ' + gate)
        for entry in record['reports']:
            path = report_file(root, entry['path'], version, approval)
            require(sha256(path) == entry['sha256'], 'Evidence file hash mismatch')
            hashes[entry['path']] = entry['sha256']
    background = report.get('background_audio', {})
    require(background.get('validation_kind') == 'physical-device' and background.get('screen_off') is True,
            'Physical-device screen-off evidence is required')
    if split_watch:
        variants = [entry for entry in identity['packages'] if entry['role'] == 'watch' and
                    entry['variant'] == background.get('watch_variant')]
        require(len(variants) == 1, 'Background evidence needs an explicit candidate Watch variant')
        watch_sha = variants[0]['sha256']
    else:
        watch_sha = next(entry['sha256'] for entry in identity['packages'] if entry['role'] == 'watch') if 'packages' in identity else identity['apk_sha256']
    require(background.get('apk_sha256') == watch_sha, 'Background evidence uses a different Watch APK')
    require(isinstance(background.get('reference_device'), str) and bool(background['reference_device'].strip()),
            'Reference device evidence is missing')
    for key, minimum in [('online_minutes', 60), ('local_minutes', 120)]:
        value = background.get(key)
        require(type(value) in (int, float) and minimum <= value < float('inf'), 'Required background duration missing: ' + key)
    if 'packages' in identity:
        interaction = report.get('interoperability', {})
        cases = {'pairing', 'disconnect', 'revision_conflict', 'cancel', 'recovery', 'independent_playback'}
        require(exact_data(interaction.get('packages'), identity['packages']) and exact_data(interaction.get('protocol'), identity['protocol']) and
                interaction.get('status') == 'passed' and set(interaction.get('cases', {})) == cases and
                all(value == 'passed' for value in interaction['cases'].values()),
                'Interoperability evidence must bind the complete APK set and the exact shared protocol')
        records = interaction.get('reports')
        require(type(records) is list and bool(records), 'Interoperability needs committed report evidence')
        for record in records:
            path = report_file(root, record['path'], version, approval)
            require(sha256(path) == record['sha256'], 'Interoperability report hash differs')
            hashes[record['path']] = record['sha256']
    return hashes


def validate_branch_protection(value, actions_app_id):
    for flag, required in [('enforce_admins', True), ('required_conversation_resolution', True),
                           ('allow_force_pushes', False), ('allow_deletions', False)]:
        require(value.get(flag, {}).get('enabled') is required, 'Branch protection mismatch: ' + flag)
    checks = value.get('required_status_checks') or {}
    require(checks.get('strict') is True, 'Strict required checks are missing')
    bound = {(item['context'], item.get('app_id')) for item in checks.get('checks', [])}
    require({('cloud-gate', actions_app_id), ('pr-policy', actions_app_id)} <= bound, 'Checks are not bound to GitHub Actions')
    reviews = value.get('required_pull_request_reviews')
    require(isinstance(reviews, dict) and reviews.get('required_approving_review_count') == 0, 'Required PR policy is missing')
    require(reviews.get('require_code_owner_reviews') is False and reviews.get('require_last_push_approval') is False,
            'Sole-owner PR review would be blocked')
    require(not any(reviews.get('bypass_pull_request_allowances', {}).values()), 'Permanent PR bypass is forbidden')


def validate_graphql_protection(rule, branch, actions_app_id):
    require(isinstance(rule, dict) and rule.get('pattern') == branch, 'Exact branch protection rule is missing')
    expected = {'isAdminEnforced': True, 'allowsForcePushes': False, 'allowsDeletions': False,
                'requiresConversationResolution': True, 'requiresApprovingReviews': True,
                'requiredApprovingReviewCount': 0, 'requiresCodeOwnerReviews': False,
                'requireLastPushApproval': False, 'requiresStatusChecks': True, 'requiresStrictStatusChecks': True}
    for key, value in expected.items():
        require(type(rule.get(key)) is type(value) and rule[key] == value, 'Branch protection mismatch: ' + key)
    for key in ('bypassPullRequestAllowances', 'bypassForcePushAllowances', 'branchProtectionRuleConflicts'):
        require(rule.get(key, {}).get('totalCount') == 0, 'Branch protection has bypasses or conflicts')
    checks = {(item['context'], (item.get('app') or {}).get('databaseId'), (item.get('app') or {}).get('slug'))
              for item in rule.get('requiredStatusChecks', [])}
    require({('cloud-gate', actions_app_id, 'github-actions'), ('pr-policy', actions_app_id, 'github-actions')} <= checks,
            'Required checks are not bound to GitHub Actions')


def verify_protections(client, approval, tag, *, protection_client=None):
    reader = protection_client if protection_client is not None else client
    repository = reader.request('GET', '/repos/OnlineMo/MeloX-Watch')
    require(repository['private'] is False, 'Public visibility requires separate owner approval before publication')
    check_runs = client.pages('/commits/' + approval + '/check-runs', 'check_runs')
    genuine = [entry for entry in check_runs if entry['name'] == 'cloud-gate' and entry['app']['slug'] == 'github-actions']
    require(bool(genuine), 'Approval commit has no GitHub Actions cloud-gate')
    latest = max(genuine, key=lambda entry: entry['id'])
    require(latest['conclusion'] == 'success', 'Latest approval cloud-gate did not pass')
    actions_app_id = latest['app']['id']
    promotions = client.pages('/commits/' + approval + '/pulls')
    accepted = [entry for entry in promotions if entry.get('merged_at') and entry.get('merge_commit_sha') == approval
                and entry['base']['ref'] == 'main' and entry['head']['ref'] == 'contribution'
                and entry['user']['login'] == OWNER and entry['head']['repo']['full_name'] == 'OnlineMo/MeloX-Watch']
    require(bool(accepted), 'Approval SHA must be an owner contribution-to-main promotion')
    head_checks = client.pages('/commits/' + accepted[0]['head']['sha'] + '/check-runs', 'check_runs')
    policies = [entry for entry in head_checks if entry['name'] == 'pr-policy' and entry['app']['id'] == actions_app_id]
    require(bool(policies) and max(policies, key=lambda entry: entry['id'])['conclusion'] == 'success',
            'Approval promotion lacks a successful trusted PR policy')
    # REST完整保护端点需要administration-read；短期GITHUB_TOKEN用只读GraphQL核对同一组字段。
    rules = reader.graphql(PROTECTION_QUERY)['repository']
    for branch in ('main', 'contribution'):
        validate_graphql_protection((rules.get(branch) or {}).get('branchProtectionRule'), branch, actions_app_id)
    protected = False
    target = 'refs/tags/' + tag
    for item in reader.pages('/rulesets?includes_parents=true'):
        value = reader.get('/rulesets/' + str(item['id']))
        if value.get('target') != 'tag' or value.get('enforcement') != 'active':
            continue
        condition = value.get('conditions', {}).get('ref_name', {})
        includes = condition.get('include', [])
        excludes = condition.get('exclude', [])
        applies = any(pattern == '~ALL' or fnmatch.fnmatchcase(target, pattern) for pattern in includes)
        applies = applies and not any(fnmatch.fnmatchcase(target, pattern) for pattern in excludes)
        if not applies:
            continue
        kinds = {rule['type'] for rule in value['rules']}
        require('creation' not in kinds, 'Tag creation is blocked by an active ruleset')
        # Unknown actor metadata cannot prove that every actor is constrained by this rule.
        bypass_actors = value.get('bypass_actors')
        require(type(bypass_actors) is list and not bypass_actors,
                'Tag bypass actor metadata must be a visible empty list')
        if {'update', 'deletion'} <= kinds:
            protected = True
    require(protected, 'Immutable tag protection with no bypass is missing')
    return {'github_actions_app_id': actions_app_id, 'branches': ['main', 'contribution'], 'tag': tag}
