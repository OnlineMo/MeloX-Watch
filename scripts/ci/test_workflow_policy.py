import copy
from pathlib import Path
import unittest
from workflow_policy import (validate_workflow, validate_build_action, LEGACY_PR_CACHE_READ_ONLY,
                             OWNER_PR_CACHE_READ_ONLY, PROTECTION_STEP, PROTECTION_OUTPUT, PROTECTION_OUTCOME,
                             PUBLICATION_STEP)


class WorkflowBoundaryTests(unittest.TestCase):
    def test_candidate_compile_timeout_accepts_only_the_reviewed_transition_values(self):
        import yaml
        original = yaml.safe_load((Path(__file__).resolve().parents[2] / '.github/workflows/release.yml').read_text(encoding='utf-8'))
        for minutes in (35, 45):
            changed = copy.deepcopy(original)
            changed['jobs']['compile-candidate']['timeout-minutes'] = minutes
            validate_workflow(changed)
        for minutes in (34, 36, 44, 46, '45', 35.0, True, None):
            changed = copy.deepcopy(original)
            changed['jobs']['compile-candidate']['timeout-minutes'] = minutes
            with self.subTest(minutes=minutes), self.assertRaisesRegex(ValueError, 'reviewed 35 or 45 minutes'):
                validate_workflow(changed)

    @staticmethod
    def protected_publication():
        return {'permissions': {'contents': 'read'}, 'jobs': {'publish': {
            'name': 'publish-accepted-candidate', 'permissions': {'contents': 'write', 'actions': 'read'},
            'runs-on': 'ubuntu-24.04', 'if': "inputs.operation == 'publish-candidate'", 'steps': [
                copy.deepcopy(PROTECTION_STEP),
                copy.deepcopy(PUBLICATION_STEP)]}}}

    def test_publication_accepts_exact_read_only_protection_app(self):
        validate_workflow(self.protected_publication())

    def test_protection_app_rejects_extra_permissions_or_execution(self):
        for field, value in [('permission-contents', 'write'), ('repositories', 'Other'), ('owner', 'Other')]:
            changed = self.protected_publication()
            changed['jobs']['publish']['steps'][0]['with'][field] = value
            with self.assertRaisesRegex(ValueError, 'reviewed read-only'):
                validate_workflow(changed)
        changed = self.protected_publication()
        changed['jobs']['publish']['steps'][0]['run'] = 'echo unexpected'
        with self.assertRaises(ValueError):
            validate_workflow(changed)

    def test_protection_token_cannot_escape_or_replace_publication_writer(self):
        for alteration in ('key', 'token', 'writer', 'duplicate', 'floating'):
            changed = self.protected_publication()
            job = changed['jobs']['publish']
            if alteration == 'key':
                job['env'] = {'KEY': '${{ secrets.PROTECTION_APP_PRIVATE_KEY }}'}
            elif alteration == 'token':
                job['steps'].append({'run': 'echo extra', 'env': {'TOKEN': PROTECTION_OUTPUT}})
            elif alteration == 'writer':
                job['steps'][1]['env']['GH_TOKEN'] = PROTECTION_OUTPUT
            elif alteration == 'duplicate':
                job['steps'].insert(0, copy.deepcopy(PROTECTION_STEP))
            else:
                job['steps'][0]['uses'] = 'actions/create-github-app-token@v2'
            with self.assertRaises(ValueError):
                validate_workflow(changed)
        for expression in ('${{steps.protection-token.outputs.token}}',
                           '${{ steps["protection-token"].outputs.token }}',
                           "${{ format('{0}', steps.protection-token.outputs.token) }}",
                           '${{ toJSON(steps) }}',
                           "${{ steps[format('{0}-{1}', 'protection', 'token')].outputs.token }}",
                           '${{ secrets["PROTECTION_APP_PRIVATE_KEY"] }}',
                           '${{ toJSON(secrets) }}',
                           '${{vars.PROTECTION_APP_ID}}'):
            changed = self.protected_publication()
            changed['jobs']['publish']['steps'].append({'run': 'echo extra', 'env': {'EXTRA': expression}})
            with self.assertRaises(ValueError):
                validate_workflow(changed)

    def test_protection_credentials_cannot_enter_compile_or_sign_jobs(self):
        for name in ('android-compile', 'compile-candidate', 'sign-release', 'sign-diagnostic'):
            changed = self.protected_publication()
            changed['jobs']['publish']['name'] = name
            changed['jobs']['publish']['permissions'] = {'contents': 'read'}
            with self.assertRaisesRegex(ValueError, 'confined to publication'):
                validate_workflow(changed)

    def test_protection_app_does_not_allow_signing_keys_or_builds_in_publication(self):
        for entry in ({'run': 'python3 scripts/ci/sign.py sign release', 'env': {'KEY': '${{ secrets.KEY }}'}},
                      {'run': 'echo unexpected', 'env': {'KEY': "${{ secrets['KEY'] }}"}},
                      {'uses': './.github/actions/setup-build'},
                      {'run': 'python3 scripts/ci/package_build.py candidate'}):
            changed = self.protected_publication()
            changed['jobs']['publish']['steps'].append(entry)
            with self.assertRaises(ValueError):
                validate_workflow(changed)
        changed = self.protected_publication()
        changed['jobs']['publish']['steps'][1]['run'] += '; echo "$PROTECTION_READ_TOKEN"'
        with self.assertRaises(ValueError):
            validate_workflow(changed)

    def test_setup_build_cache_accepts_reviewed_owner_pull_expression(self):
        for expression in (LEGACY_PR_CACHE_READ_ONLY, OWNER_PR_CACHE_READ_ONLY):
            action = {'runs': {'using': 'composite', 'steps': [{
                'uses': 'gradle/actions/setup-gradle@017a9effdb900e5b5b2fddfb590a105619dca3c3',
                'with': {'cache-read-only': expression, 'validate-wrappers': True}}]}}
            validate_build_action(action)

    def test_setup_build_cache_rejects_false_or_missing_owner_same_repo_pull_ref_guards(self):
        guards = (
            "github.actor_id == '143324986'",
            "github.event.pull_request.head.repo.full_name == github.repository",
            "github.ref == format('refs/pull/{0}/merge', github.event.pull_request.number)",
            "github.triggering_actor == 'OnlineMo'",
        )
        invalid = [False, '${{ false }}', "${{ github.actor != 'OnlineMo' }}"]
        invalid.extend(OWNER_PR_CACHE_READ_ONLY.replace(guard, 'true') for guard in guards)
        for expression in invalid:
            action = {'runs': {'using': 'composite', 'steps': [{
                'uses': 'gradle/actions/setup-gradle@017a9effdb900e5b5b2fddfb590a105619dca3c3',
                'with': {'cache-read-only': expression, 'validate-wrappers': True}}]}}
            with self.assertRaisesRegex(ValueError, 'complete reviewed owner'):
                validate_build_action(action)

    def test_compiler_must_not_receive_keys_or_write_permission(self):
        workflow = {'permissions': {'contents': 'read'}, 'jobs': {'compile': {
            'name': 'android-compile', 'steps': [{'run': 'python3 scripts/ci/build.py debug'}]}}}
        validate_workflow(workflow)
        with_key = copy.deepcopy(workflow)
        with_key['jobs']['compile']['steps'][0]['env'] = {'SIGNING_KEY_B64': '${{ secrets.KEY }}'}
        with_write = copy.deepcopy(workflow)
        with_write['jobs']['compile']['permissions'] = {'contents': 'write'}
        for value in [with_key, with_write]:
            with self.assertRaises(ValueError):
                validate_workflow(value)

    def test_signer_cannot_run_gradle_setup_with_key(self):
        workflow = {'permissions': {'contents': 'read'}, 'jobs': {'sign': {
            'name': 'sign-release', 'runs-on': 'ubuntu-24.04', 'steps': [
                {'run': 'python3 scripts/ci/sign.py prepare release'},
                {'run': 'python3 scripts/ci/sign.py sign release', 'env': {'SIGNING_KEY_B64': '${{ secrets.KEY }}'}}]}}}
        validate_workflow(workflow)
        workflow['jobs']['sign']['steps'].insert(0, {'uses': './.github/actions/setup-build'})
        with self.assertRaisesRegex(ValueError, 'application build'):
            validate_workflow(workflow)

    def test_publisher_cannot_rebuild_resign_or_use_signing_secrets(self):
        workflow = {'permissions': {'contents': 'read'}, 'jobs': {'publish': {
            'name': 'publish-accepted-candidate', 'permissions': {'contents': 'write', 'actions': 'read'},
            'if': "inputs.operation == 'publish-candidate'", 'steps': [{'run': 'python3 scripts/ci/release.py'}]}}}
        validate_workflow(workflow)
        for command in ['python3 scripts/ci/build.py release', 'python3 scripts/ci/sign.py sign release']:
            changed = copy.deepcopy(workflow)
            changed['jobs']['publish']['steps'].append({'run': command})
            with self.assertRaises(ValueError):
                validate_workflow(changed)


if __name__ == '__main__':
    unittest.main()
