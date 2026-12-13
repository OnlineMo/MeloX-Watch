"""Exact ARM preview workflow boundary checks; these checks are not APK or device acceptance."""
import argparse
import json
from pathlib import Path
import sys
ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT/'scripts/ci'))
from ci_common import require
from guards import OWNER_CONDITION

CHECKOUT = 'actions/checkout@34e114876b0b11c390a56381ad16ebd13914f8d5'
UPLOAD = 'actions/upload-artifact@ea165f8d65b6e75b540449e92b4886f43607fa02'
SETUP_BUILD = './.github/actions/setup-build'
SETUP_VERIFY = './.github/actions/setup-verify'

def validate(workflow):
    require(workflow['name'] == 'Owner Release preview' and set(workflow['on']) == {'workflow_dispatch'},
        'Release preview must be an owner manual entry')
    require(workflow['permissions'] == {'contents': 'read'} and
        workflow['concurrency'] == {'group': 'owner-release', 'cancel-in-progress': False}, 'Invalid default privileges or cancellation')
    jobs = workflow['jobs']
    require(set(jobs) == {'prepare', 'compile', 'sign', 'verify', 'publish'}, 'Unexpected preview jobs')
    require({key: jobs[key]['name'] for key in jobs} == {'prepare': 'prepare-preview',
        'compile': 'compile-${{ matrix.abi }}', 'sign': 'sign-${{ matrix.abi }}',
        'verify': 'verify-release', 'publish': 'publish-preview'}, 'Unexpected producer job names')
    for key, job in jobs.items():
        require(job['if'] == OWNER_CONDITION and job['runs-on'] == 'ubuntu-24.04' and
            not job.get('container') and not job.get('services'), 'Fresh owner-only runner required')
        require(job['permissions'] == {'contents': 'write' if key == 'publish' else 'read', 'actions': 'read'},
            'Only publication may write contents')
        require(job['timeout-minutes'] == (35 if key == 'compile' else 10), 'Preview jobs require bounded time')
        if key in ('compile', 'sign'):
            require(job['strategy'] == {'fail-fast': False, 'matrix': {'abi': ['arm64-v8a', 'armeabi-v7a']}},
                'Only two ARM variants without peer cancellation are allowed')
        for step in job['steps']:
            uses = step.get('uses')
            if uses:
                require(uses in {CHECKOUT, UPLOAD, SETUP_BUILD, SETUP_VERIFY}, 'Unpinned preview action')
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
            secrets = '${{ secrets.' in json.dumps(step)
            if secrets:
                require(key == 'sign' and step.get('name') == 'Sign the verified original Release APK' and
                    set(step['env']) == {'ABI', 'SIGNING_KEY_B64', 'SIGNING_PASSWORD'}, 'Signing secrets escaped their single step')
            if key in ('sign', 'verify', 'publish'):
                require('gradle' not in step.get('run', '').lower(), 'Isolation runners cannot invoke Gradle')
    require(jobs['compile']['needs'] == 'prepare' and jobs['sign']['needs'] == ['prepare', 'compile'] and
        jobs['verify']['needs'] == ['prepare', 'sign'] and jobs['publish']['needs'] == 'verify', 'Original artifact dependencies changed')
    return True

if __name__ == '__main__':
    p = argparse.ArgumentParser()
    p.add_argument('--workflow', type=Path, default=ROOT/'.github/workflows/release-preview.yml')
    args = p.parse_args()
    import yaml
    validate(yaml.safe_load(args.workflow.read_text(encoding='utf-8')))
    print('ARM Release preview workflow isolation verified; cloud execution remains separate.')
