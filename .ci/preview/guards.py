"""Check only the separately maintained preview and Pages workflow boundaries."""
import argparse
import json
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts/ci'))
from ci_common import OWNER, require

OWNER_CONDITION = ("github.repository == 'OnlineMo/MeloX-Watch' && github.repository_owner == 'OnlineMo' && "
    "github.repository_owner_id == '143324986' && github.actor == 'OnlineMo' && "
    "github.actor_id == '143324986' && github.triggering_actor == 'OnlineMo' && "
    "github.ref == 'refs/heads/main'")


def verify_publication_origin(client, approval):
    """Preview keeps the formal path's public origin checks without changing its protected implementation."""
    repository = client.request('GET', '/repos/OnlineMo/MeloX-Watch')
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
    return actions_app_id


def common(workflow, name, group):
    require(workflow.get('name') == name and set(workflow.get('on', {})) == {'workflow_dispatch'}, 'Only owner manual preview entry is allowed')
    require(workflow.get('permissions') == {'contents': 'read'}, 'Preview default token must be read-only')
    require(workflow.get('concurrency') == {'group': group, 'cancel-in-progress': False}, 'Preview must not cancel existing work')
    for job in workflow['jobs'].values():
        require(job.get('runs-on') == 'ubuntu-24.04' and not job.get('container') and not job.get('services'), 'Use fresh hosted runners')
        require(job.get('if') == OWNER_CONDITION, 'Explicit owner ID/ref guard missing')
        for step in job.get('steps', []):
            require('secrets.' not in json.dumps(step), 'Preview cannot receive signing or long-lived secrets')
            action = step.get('uses')
            if action:
                require(action == './.github/actions/setup-verify' or re.fullmatch(r'[^@]+@[0-9a-f]{40}', action), 'Unreviewed action reference')
            command = step.get('run', '').lower()
            require(not any(name in command for name in ('gradle', 'package_build.py', 'build.py', 'sign.py')), 'Preview must not build or sign applications')
            if action and action.startswith('actions/checkout@'):
                require(step.get('with', {}).get('persist-credentials') is False, 'Checkout credentials must not persist')


def validate_preview(workflow):
    common(workflow, 'Owner test preview', 'owner-release')
    require(set(workflow['jobs']) == {'verify', 'publish'}, 'Unexpected preview jobs')
    verify, publish = workflow['jobs']['verify'], workflow['jobs']['publish']
    require(verify.get('name') == 'verify-preview-input' and verify.get('permissions') == {'contents': 'read', 'actions': 'read'}, 'Preview verification must be read-only')
    require(publish.get('name') == 'publish-watch-preview' and publish.get('permissions') == {'contents': 'write', 'actions': 'read'}, 'Only Watch publication may write contents')
    require(publish.get('needs') == 'verify', 'Publication must depend on successful verification')
    require(any('.ci/preview/publish.py verify ' in step.get('run', '') for step in verify['steps']), 'Exact Watch verification command missing')
    commands = [step['run'] for step in publish['steps'] if 'run' in step]
    require(len(commands) == 1 and commands[0].startswith('python3 .ci/preview/publish.py publish '), 'Only the reviewed preview publisher may execute with write token')
    for step in publish['steps']:
        if step.get('uses'):
            require(step['uses'] in ('actions/checkout@34e114876b0b11c390a56381ad16ebd13914f8d5', './.github/actions/setup-verify'), 'Unreviewed action in the publication runner')
        if step.get('uses', '').startswith('actions/checkout@'):
            paths = step.get('with', {}).get('sparse-checkout', '')
            require(paths and '/android' not in paths and '/web' not in paths, 'Publisher must not checkout application or Web content')


def validate_pages(workflow):
    common(workflow, 'Owner Web preview', 'owner-pages')
    require(set(workflow['jobs']) == {'prepare', 'deploy'}, 'Unexpected Pages jobs')
    prepare, deploy = workflow['jobs']['prepare'], workflow['jobs']['deploy']
    require(prepare.get('permissions') == {'contents': 'read', 'pages': 'read'}, 'Site preparation must remain read-only')
    require(deploy.get('permissions') == {'pages': 'write', 'id-token': 'write'} and deploy.get('needs') == 'prepare', 'Pages write/OIDC belong only to deployment')
    require(deploy.get('environment', {}).get('name') == 'github-pages', 'Use the Pages deployment environment')
    steps = deploy.get('steps', [])
    require(len(steps) == 1 and steps[0].get('uses') == 'actions/deploy-pages@d6db90164ac5ed86f2b6aed7e0febac5b3c0c03e', 'Deployment cannot checkout or execute repository programs')
    require(any('.ci/preview/site.py ' in step.get('run', '') for step in prepare['steps']), 'Committed regular-file site preparation missing')
    node = [step for step in prepare['steps'] if step.get('uses', '').startswith('actions/setup-node@')]
    require(len(node) == 1 and node[0]['uses'] == 'actions/setup-node@249970729cb0ef3589644e2896645e5dc5ba9c38' and
            node[0].get('with') == {'node-version': '24.11.0', 'check-latest': False, 'package-manager-cache': False},
            'Frontend Node setup must use the reviewed version without automatic cache')
    for step in prepare['steps']:
        if step.get('uses', '').startswith('actions/configure-pages@'):
            require(step.get('with', {}).get('enablement') is False, 'Pages settings require separate owner maintenance')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('kind', choices=('preview', 'pages'))
    parser.add_argument('workflow', type=Path)
    args = parser.parse_args()
    import yaml
    value = yaml.safe_load(args.workflow.read_text(encoding='utf-8'))
    (validate_preview if args.kind == 'preview' else validate_pages)(value)
    print('Preview workflow boundary passed; no APK/device/Pages deployment acceptance was performed.')
