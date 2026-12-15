"""检查受控工作流的隔离边界；这不是完整的 GitHub Actions 语义执行器。"""
import argparse
import json
from pathlib import Path
import re

from ci_common import ROOT, require

# Cache privilege comes from reviewed event-context guards, never from PR script outputs.
LEGACY_PR_CACHE_READ_ONLY = "${{ github.event_name == 'pull_request' }}"
OWNER_PR_CACHE_READ_ONLY = "${{ github.event_name == 'pull_request' && !( github.repository == 'OnlineMo/MeloX-Watch' && github.repository_owner == 'OnlineMo' && github.repository_owner_id == '143324986' && github.event.pull_request.head.repo.full_name == github.repository && github.event.pull_request.user.login == 'OnlineMo' && github.event.pull_request.user.id == 143324986 && github.actor == 'OnlineMo' && github.actor_id == '143324986' && github.triggering_actor == 'OnlineMo' && github.ref == format('refs/pull/{0}/merge', github.event.pull_request.number) ) }}"

PROTECTION_ACTION = 'actions/create-github-app-token@f418cff399f7aef4c2f0ad47e25ca7a6abbdd6fc'
PROTECTION_OUTPUT = '${{ steps.protection-token.outputs.token }}'
PROTECTION_OUTCOME = '${{ steps.protection-token.outcome }}'
PROTECTION_STEP = {
    'name': 'Create a scoped read-only protection token',
    'id': 'protection-token', 'if': "vars.PROTECTION_APP_ID != ''", 'uses': PROTECTION_ACTION,
    'with': {'app-id': '${{ vars.PROTECTION_APP_ID }}',
             'private-key': '${{ secrets.PROTECTION_APP_PRIVATE_KEY }}',
             'owner': 'OnlineMo', 'repositories': 'MeloX-Watch',
             'permission-administration': 'read', 'permission-contents': 'read', 'permission-metadata': 'read'},
}
PUBLICATION_STEP = {
    'name': 'Publish or recover the original accepted bytes',
    'run': 'python3 scripts/ci/release.py --run-id "$CANDIDATE_RUN" --attempt "$CANDIDATE_ATTEMPT" --artifact-id "$CANDIDATE_ARTIFACT" --approval-sha "$APPROVAL_SHA"',
    'env': {'CANDIDATE_OPERATION': '${{ inputs.operation }}', 'GH_TOKEN': '${{ github.token }}',
            'PROTECTION_READ_TOKEN': PROTECTION_OUTPUT, 'PROTECTION_TOKEN_ACTION': PROTECTION_OUTCOME,
            'CANDIDATE_RUN': '${{ inputs.candidate_run }}', 'CANDIDATE_ATTEMPT': '${{ inputs.candidate_attempt }}',
            'CANDIDATE_ARTIFACT': '${{ inputs.candidate_artifact }}', 'APPROVAL_SHA': '${{ inputs.approval_sha }}',
            'CANDIDATE_CONFIRMATION': '${{ inputs.confirmation }}'},
}


def references_secrets(text):
    return re.search(r'\$\{\{(?:(?!\}\}).)*\bsecrets\b', text, re.S) is not None


def expression_values(value):
    if isinstance(value, dict):
        for child in value.values():
            yield from expression_values(child)
    elif isinstance(value, list):
        for child in value:
            yield from expression_values(child)
    elif isinstance(value, str):
        yield value


def publication_without_protection_step(job):
    """Only the reviewed read-only App step may use its key; publication still uses GH_TOKEN."""
    steps = job['steps']
    candidates = [index for index, step in enumerate(steps)
                  if step.get('id') == 'protection-token' or step.get('uses', '').startswith('actions/create-github-app-token@')]
    if not candidates:
        require('PROTECTION_' not in json.dumps(job) and 'protection-token' not in json.dumps(job),
                'Protection token wiring is missing')
        return job
    require(len(candidates) == 1, 'Exactly one scoped protection step is required')
    index = candidates[0]
    require(steps[index] == PROTECTION_STEP, 'Protection App step is not the reviewed read-only configuration')
    require(job.get('runs-on') == 'ubuntu-24.04' and not job.get('container') and not job.get('services'),
            'Protection key requires a fresh GitHub-hosted publication runner')
    require(index + 1 < len(steps), 'Protection token consumer is missing')
    consumer = steps[index + 1]
    require(consumer == PUBLICATION_STEP,
            'Protection token must feed only the adjacent publication verifier')
    values = list(expression_values(job))
    for expression in ('${{ secrets.PROTECTION_APP_PRIVATE_KEY }}', '${{ vars.PROTECTION_APP_ID }}',
                       PROTECTION_OUTPUT, PROTECTION_OUTCOME):
        require(values.count(expression) == 1 and sum(value.count(expression) for value in values) == 1,
                'Protection key or token escaped its reviewed lifetime')
    remaining = {**job, 'steps': steps[:index] + steps[index + 1:]}
    for value in expression_values(remaining):
        require('PROTECTION_APP_' not in value, 'Protection key or configuration escaped its reviewed step')
        if '${{' in value and re.search(r'\bsteps\b', value):
            require(value in (PROTECTION_OUTPUT, PROTECTION_OUTCOME),
                    'Protection token expression escaped its reviewed consumer')
    return remaining


def validate_build_action(action):
    require(action.get('runs', {}).get('using') == 'composite', 'Build setup must remain a composite action')
    steps = action['runs'].get('steps', [])
    gradle = [step for step in steps if step.get('uses', '').startswith('gradle/actions/setup-gradle@')]
    require(len(gradle) == 1, 'Exactly one reviewed Gradle cache owner is required')
    options = gradle[0].get('with', {})
    expression = options.get('cache-read-only')
    require(isinstance(expression, str) and re.sub(r'\s+', ' ', expression).strip() in
            (LEGACY_PR_CACHE_READ_ONLY, OWNER_PR_CACHE_READ_ONLY),
            'Gradle cache writes require the complete reviewed owner, same-repository and pull-ref guards')
    require(options.get('validate-wrappers') is True, 'Gradle wrapper validation must remain enabled')


def validate_workflow(workflow):
    require(workflow.get('permissions', {}).get('contents') == 'read', 'Workflow default token must be read-only')
    for identifier, job in workflow['jobs'].items():
        name = job.get('name', identifier)
        if workflow.get('name') == 'Owner release' and identifier == 'compile-candidate':
            require(type(job.get('timeout-minutes')) is int and job['timeout-minutes'] in (35, 45),
                    'Candidate compilation timeout must be the reviewed 35 or 45 minutes')
        checked_job = publication_without_protection_step(job) if name == 'publish-accepted-candidate' else job
        text = json.dumps(checked_job)
        permissions = job.get('permissions', workflow.get('permissions', {}))
        writes = [scope for scope, value in permissions.items() if value == 'write']
        if name == 'publish-accepted-candidate':
            require(writes == ['contents'], 'Only publication may have contents-write')
            require('publish-candidate' in job.get('if', ''), 'Publication must be explicitly selected')
            require(not references_secrets(text) and 'setup-build' not in text and 'build.py' not in text,
                    'Publication cannot compile or access signing secrets')
            require('sign.py' not in text and 'setup-gradle' not in text, 'Publication cannot sign or initialize Gradle')
        else:
            require(not writes, 'Nonpublication jobs must be read-only')
            require(PROTECTION_ACTION not in text and 'PROTECTION_APP_' not in text and
                    'PROTECTION_READ_TOKEN' not in text and 'steps.protection-token.' not in text,
                    'Protection credentials are confined to publication')
        if references_secrets(text):
            require(name in ('sign-debug', 'sign-release', 'sign-diagnostic'), 'Secrets outside signing job')
            require('setup-build' not in text and 'setup-gradle' not in text and 'build.py' not in text,
                    'Signing cannot execute application build setup')
            require(job.get('runs-on') == 'ubuntu-24.04', 'Signing must run on a fresh GitHub-hosted runner')
            require(not job.get('container') and not job.get('services'), 'Signing runner must not add unreviewed execution environments')
            commands = [entry.get('run', '') for entry in job['steps']]
            require(any('sign.py prepare' in command for command in commands), 'Signature input verification missing')
            require(any('sign.py sign' in command for command in commands), 'Isolated signing command missing')
        if name.startswith('compile-') or name == 'android-compile':
            require(not references_secrets(text), 'Compilation must never receive signing secrets')
        for entry in checked_job['steps']:
            if entry.get('uses', '').startswith('actions/checkout@'):
                require(entry.get('with', {}).get('persist-credentials') is False, 'Checkout credentials must not persist')
            if references_secrets(json.dumps(entry)):
                require(entry.get('run', '').startswith('python3 scripts/ci/sign.py sign '), 'Secret lifetime exceeds signing step')
            action = entry.get('uses')
            if action:
                require(action.startswith('./') or re.fullmatch(r'[^@]+@[0-9a-f]{40}', action), 'Floating action version')
        if name == 'sign-debug':
            condition = job.get('if', '')
            require("github.event_name != 'pull_request'" in condition and 'OnlineMo' in condition
                    and 'refs/heads/contribution' in condition and 'refs/heads/main' in condition,
                    'Stable Debug signing lacks explicit PR/ref/actor guards')


def validate_proposal(root):
    import yaml
    root = Path(root)
    for name in ('cloud-build.yml', 'release.yml'):
        value = yaml.safe_load((root / '.github/workflows' / name).read_text(encoding='utf-8'))
        validate_workflow(value)
    build = yaml.safe_load((root / '.github/actions/setup-build/action.yml').read_text(encoding='utf-8'))
    validate_build_action(build)
    action = yaml.safe_load((root / '.github/actions/setup-verify/action.yml').read_text(encoding='utf-8'))
    text = json.dumps(action)
    require('gradle' not in text.lower().replace('no gradle', '') and 'check.py' not in text,
            'Isolated tool installation must not execute build/preflight code or restore caches')
    return True


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--root', type=Path, default=ROOT)
    args = parser.parse_args()
    validate_proposal(args.root)
    print('Workflow isolation policy passed; this does not prove cloud APK or signing execution.')
