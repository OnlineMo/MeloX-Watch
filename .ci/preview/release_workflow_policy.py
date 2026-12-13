"""Exact ARM preview workflow boundary checks; these checks are not APK or device acceptance."""
import argparse
from collections import Counter
import json
from pathlib import Path
import re
import sys
ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT/'scripts/ci'))
from ci_common import require
from guards import OWNER_CONDITION

CHECKOUT = 'actions/checkout@34e114876b0b11c390a56381ad16ebd13914f8d5'
UPLOAD = 'actions/upload-artifact@ea165f8d65b6e75b540449e92b4886f43607fa02'
SETUP_BUILD = './.github/actions/setup-build'
SETUP_VERIFY = './.github/actions/setup-verify'
POLICY_DEPENDENCY_STEP = {'run': 'python3 -m pip install --disable-pip-version-check --no-deps --only-binary=:all: --require-hashes --target "$RUNNER_TEMP/ci-python" -r .ci/policy-requirements.txt'}
BOUNDARY_TEST_STEP = {'name': 'Verify preview trust boundaries',
    'run': "python3 -m unittest discover -s .ci/preview -p 'test_release*.py'",
    'env': {'PYTHONPATH': '${{ runner.temp }}/ci-python'}}
PROTECTION_ACTION = 'actions/create-github-app-token@f418cff399f7aef4c2f0ad47e25ca7a6abbdd6fc'
PROTECTION_ACTION_ID = 'protection-token'
PROTECTION_OUTPUT = '${{ steps.protection-token.outputs.token }}'
PROTECTION_OUTCOME = '${{ steps.protection-token.outcome }}'
PROTECTION_CONDITION = "vars.PROTECTION_APP_ID != ''"
PROTECTION_APP_ID = '${{ vars.PROTECTION_APP_ID }}'
PROTECTION_PRIVATE_KEY = '${{ secrets.PROTECTION_APP_PRIVATE_KEY }}'
PROTECTION_INPUTS = {'app-id': PROTECTION_APP_ID, 'private-key': PROTECTION_PRIVATE_KEY,
    'owner': 'OnlineMo', 'repositories': 'MeloX-Watch', 'permission-administration': 'read',
    'permission-contents': 'read', 'permission-metadata': 'read'}
PROTECTION_STEPS = {
    'prepare': {'name': 'Freeze source and reuse original complete Debug evidence',
        'run': 'python3 .ci/preview/release_build.py prepare --version "$VERSION" --debug-run-id "$DEBUG_RUN" --debug-attempt "$DEBUG_ATTEMPT" --debug-artifact-id "$DEBUG_ARTIFACT"',
        'env': {'GH_TOKEN': '${{ github.token }}', 'PROTECTION_READ_TOKEN': PROTECTION_OUTPUT,
            'PROTECTION_TOKEN_ACTION': PROTECTION_OUTCOME,
            'VERSION': '${{ inputs.version }}', 'DEBUG_RUN': '${{ inputs.debug_run }}',
            'DEBUG_ATTEMPT': '${{ inputs.debug_attempt }}', 'DEBUG_ARTIFACT': '${{ inputs.debug_artifact }}'}},
    'verify': {'name': 'Verify both signed originals and seal publication inputs',
        'run': 'python3 .ci/preview/release_publish.py verify --snapshot-artifact-id "$SNAPSHOT_ID"',
        'env': {'GH_TOKEN': '${{ github.token }}', 'PROTECTION_READ_TOKEN': PROTECTION_OUTPUT,
            'PROTECTION_TOKEN_ACTION': PROTECTION_OUTCOME,
            'SNAPSHOT_ID': '${{ needs.prepare.outputs.artifact-id }}'}},
    'publish': {'name': 'Publish the exact verified Release preview without rebuilding',
        'run': 'python3 .ci/preview/release_publish.py publish --artifact-id "$ARTIFACT_ID"',
        'env': {'GH_TOKEN': '${{ github.token }}', 'PROTECTION_READ_TOKEN': PROTECTION_OUTPUT,
            'PROTECTION_TOKEN_ACTION': PROTECTION_OUTCOME,
            'ARTIFACT_ID': '${{ needs.verify.outputs.artifact-id }}'}},
}


def expressions(value):
    if isinstance(value, dict):
        for key, item in value.items():
            yield from expressions(key)
            yield from expressions(item)
    elif isinstance(value, list):
        for item in value:
            yield from expressions(item)
    elif isinstance(value, str):
        cursor = 0
        while (start := value.find('${{', cursor)) >= 0:
            index, quoted = start + 3, False
            while index < len(value):
                if value[index] == "'":
                    if quoted and value[index:index + 2] == "''":
                        index += 2
                        continue
                    quoted = not quoted
                elif not quoted and value[index:index + 2] == '}}':
                    break
                index += 1
            require(index < len(value), 'Workflow expression is unclosed')
            cursor = index + 2
            yield value[start:cursor]


def references(expression, context):
    return re.search(r'\b' + re.escape(context) + r'\b', expression, re.IGNORECASE) is not None


def validate_credential_expressions(workflow):
    values = list(expressions(workflow))
    secret_values = Counter(value for value in values if references(value, 'secrets'))
    require(secret_values == {PROTECTION_PRIVATE_KEY: 3,
        '${{ secrets.RELEASE_KEYSTORE_B64 }}': 1, '${{ secrets.RELEASE_STORE_PASSWORD }}': 1},
        'Only the fixed App key and single signing key/password secret expressions are allowed')
    require(all(value in {PROTECTION_OUTPUT, PROTECTION_OUTCOME, '${{ steps.archive.outputs.artifact-id }}'}
        for value in values if references(value, 'steps')),
        'Step expressions may expose only the controlled protection token or archive ID')


def validate_protection_token(key, job):
    steps = job['steps']
    token_steps = [index for index, step in enumerate(steps) if step.get('uses') == PROTECTION_ACTION]
    if key not in PROTECTION_STEPS:
        require(not token_steps and not any(value in json.dumps(job) for value in
            ('PROTECTION_READ_TOKEN', 'PROTECTION_TOKEN_ACTION', 'PROTECTION_APP_')),
            'Compile and signing cannot receive protection credentials')
        return
    require(len(token_steps) == 1 and sum(step.get('id') == PROTECTION_ACTION_ID for step in steps) == 1,
        'Each protection reader needs one fixed token action')
    index = token_steps[0]
    require(steps[index] == {'name': 'Create a scoped read-only protection token',
        'id': PROTECTION_ACTION_ID, 'if': PROTECTION_CONDITION, 'uses': PROTECTION_ACTION, 'with': PROTECTION_INPUTS},
        'Protection token action must keep its fixed read-only permissions and single repository')
    require(index + 1 < len(steps) and steps[index + 1] == PROTECTION_STEPS[key],
        'Protection token may feed only its immediately following controlled operation')


def validate_boundary_tests(key, job):
    steps = job['steps']
    tests = [index for index, step in enumerate(steps) if step.get('name') == BOUNDARY_TEST_STEP['name'] or
             re.search(r'\bunittest\b', step.get('run', '')) is not None]
    if key != 'prepare':
        require(not tests, 'Preview trust boundary tests may run only in prepare')
        return
    setup = [index for index, step in enumerate(steps) if step.get('uses') == SETUP_VERIFY]
    tokens = [index for index, step in enumerate(steps) if step.get('uses') == PROTECTION_ACTION]
    require(len(tests) == len(setup) == len(tokens) == 1 and steps[tests[0]] == BOUNDARY_TEST_STEP and
        tests[0] == setup[0] + 1 and tokens[0] == tests[0] + 1,
        'One exact trust boundary test step must follow setup and precede protection credentials')


def validate(workflow):
    validate_credential_expressions(workflow)
    require(workflow['name'] == 'Owner Release preview' and set(workflow['on']) == {'workflow_dispatch'},
        'Release preview must be an owner manual entry')
    require(workflow['permissions'] == {'contents': 'read'} and
        workflow['concurrency'] == {'group': 'owner-release', 'cancel-in-progress': False} and
        not workflow.get('env'), 'Invalid default privileges or cancellation')
    jobs = workflow['jobs']
    require(set(jobs) == {'prepare', 'compile', 'sign', 'verify', 'publish'}, 'Unexpected preview jobs')
    require({key: jobs[key]['name'] for key in jobs} == {'prepare': 'prepare-preview',
        'compile': 'compile-${{ matrix.abi }}', 'sign': 'sign-${{ matrix.abi }}',
        'verify': 'verify-release', 'publish': 'publish-preview'}, 'Unexpected producer job names')
    for key, job in jobs.items():
        require(job['if'] == OWNER_CONDITION and job['runs-on'] == 'ubuntu-24.04' and
            not job.get('container') and not job.get('services') and not job.get('env') and
            not job.get('continue-on-error'), 'Fresh owner-only runner required')
        expected_permissions = {'contents': 'write' if key == 'publish' else 'read', 'actions': 'read'}
        if key in PROTECTION_STEPS:
            expected_permissions.update({'checks': 'read', 'pull-requests': 'read'})
        require(job['permissions'] == expected_permissions, 'Preview GitHub token permissions differ from the fixed job boundary')
        require(job['timeout-minutes'] == (35 if key == 'compile' else 10), 'Preview jobs require bounded time')
        if key in ('compile', 'sign'):
            require(job['strategy'] == {'fail-fast': False, 'matrix': {'abi': ['arm64-v8a', 'armeabi-v7a']}},
                'Only two ARM variants without peer cancellation are allowed')
        validate_protection_token(key, job)
        validate_boundary_tests(key, job)
        dependencies = [index for index, step in enumerate(job['steps']) if
            step.get('run') == POLICY_DEPENDENCY_STEP['run']]
        setups = [index for index, step in enumerate(job['steps']) if
            step.get('uses') == (SETUP_BUILD if key == 'compile' else SETUP_VERIFY)]
        require(len(dependencies) == len(setups) == 1 and
            job['steps'][dependencies[0]] == POLICY_DEPENDENCY_STEP and dependencies[0] < setups[0],
            'Each fresh runner must install the exact pinned policy dependency before setup')
        for step in job['steps']:
            uses = step.get('uses')
            if uses:
                require(uses in {CHECKOUT, UPLOAD, SETUP_BUILD, SETUP_VERIFY, PROTECTION_ACTION}, 'Unpinned preview action')
            if uses == CHECKOUT:
                require(step['with']['persist-credentials'] is False and step['with']['fetch-depth'] == 0,
                    'Checkout must not persist write credentials')
                if key in ('sign', 'verify', 'publish'):
                    require(step['with'].get('sparse-checkout-cone-mode') is False, 'Mixed file and directory sparse patterns require non-cone mode')
                    require(step['with'].get('sparse-checkout', '').splitlines() ==
                        ['.ci', 'scripts/ci', '.github/actions/setup-verify', 'version.properties'],
                        'Isolation runners may checkout only controlled verification tools')
            if uses == SETUP_BUILD:
                require(key == 'compile', 'Signing and publication cannot run build setup')
            secrets = any(references(value, 'secrets') for value in expressions(step))
            if secrets:
                if uses == PROTECTION_ACTION:
                    require(key in PROTECTION_STEPS and step['with'] == PROTECTION_INPUTS,
                        'Protection private key escaped its fixed token action')
                else:
                    require(key == 'sign' and step.get('name') == 'Sign the verified original Release APK' and
                        step.get('env') == {'ABI': '${{ matrix.abi }}',
                            'SIGNING_KEY_B64': '${{ secrets.RELEASE_KEYSTORE_B64 }}',
                            'SIGNING_PASSWORD': '${{ secrets.RELEASE_STORE_PASSWORD }}'},
                        'Signing secrets escaped their single step')
            if 'GH_TOKEN' in step.get('env', {}):
                require(step['env']['GH_TOKEN'] == '${{ github.token }}',
                    'Only the current GITHUB_TOKEN may perform repository writes')
            if key in ('sign', 'verify', 'publish'):
                require('gradle' not in step.get('run', '').lower(), 'Isolation runners cannot invoke Gradle')
    require(jobs['compile']['needs'] == 'prepare' and jobs['sign']['needs'] == ['prepare', 'compile'] and
        jobs['verify']['needs'] == ['prepare', 'sign'] and jobs['publish']['needs'] == 'verify', 'Original artifact dependencies changed')
    serialized = json.dumps(workflow)
    require(all(serialized.count(value) == 3 for value in
        (PROTECTION_OUTPUT, PROTECTION_OUTCOME, PROTECTION_APP_ID, PROTECTION_PRIVATE_KEY)) and
        serialized.count('PROTECTION_READ_TOKEN') == 3 and
        serialized.count('PROTECTION_TOKEN_ACTION') == 3 and
        sum(step.get('id') == PROTECTION_ACTION_ID for job in jobs.values() for step in job['steps']) == 3,
        'Protection credentials cannot escape to other steps or job outputs')
    return True

if __name__ == '__main__':
    p = argparse.ArgumentParser()
    p.add_argument('--workflow', type=Path, default=ROOT/'.github/workflows/release-preview.yml')
    args = p.parse_args()
    import yaml
    validate(yaml.safe_load(args.workflow.read_text(encoding='utf-8')))
    print('ARM Release preview workflow isolation verified; cloud execution remains separate.')
