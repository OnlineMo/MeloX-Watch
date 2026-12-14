"""Separate live protection reads from the preview's only publication credential."""
import json
import os
import re
import urllib.error
import urllib.request

from artifact_io import NoRedirect
from ci_common import REPOSITORY, SHA_PATTERN
from release_evidence import PROTECTION_QUERY, verify_protections

TOKEN_ENV = 'PROTECTION_READ_TOKEN'
ACTION_ENV = 'PROTECTION_TOKEN_ACTION'
MAX_RESPONSE_BYTES = 2_000_000
MAX_PAGES = 100
TIMEOUT_SECONDS = 60
PREFIX = '/repos/' + REPOSITORY
RULESET_DETAIL = re.compile(r'/rulesets/[1-9][0-9]{0,19}')
TAG_BYPASS_COUNT_QUERY = '''query MeloXTagBypassCount($rulesetId: Int!) {
  repository(owner: "OnlineMo", name: "MeloX-Watch") {
    nameWithOwner
    ruleset(databaseId: $rulesetId) { databaseId bypassActors { totalCount } }
  }
}'''
RULESET_PAGE = re.compile(r'/rulesets\?includes_parents=true&per_page=100&page=([1-9][0-9]{0,2})')
ORIGIN_PAGE = re.compile(r'/commits/[0-9a-f]{40}/(check-runs|pulls)')
STAGES = frozenset({'ORIGIN_CHECKS', 'ORIGIN_PROMOTION', 'FULL_BRANCH_QUERY', 'TAG_BYPASS_METADATA'})
STATUSES = frozenset({'CREDENTIAL_SELECTED', 'START', 'READ', 'REJECTED', 'VERIFIED'})
HTTP_CATEGORIES = frozenset({'HTTP_SUCCESS', 'HTTP_401', 'HTTP_403', 'HTTP_404', 'HTTP_5XX',
                             'HTTP_ERROR', 'TRANSPORT_ERROR', 'API_READ_ERROR'})
CATEGORIES = frozenset({
    'RELEASE_PROTECTION_CREDENTIAL_MISSING_OR_INVALID', 'RELEASE_PROTECTION_CREDENTIAL_NOT_INDEPENDENT',
    'RELEASE_PROTECTION_CREDENTIAL_CLOSED', 'RELEASE_PROTECTION_ROUTE_REJECTED',
    'RELEASE_PROTECTION_QUERY_REJECTED', 'RELEASE_PROTECTION_WRITE_REJECTED',
    'RELEASE_PROTECTION_HTTP_DENIED', 'RELEASE_PROTECTION_HTTP_FAILED',
    'RELEASE_PROTECTION_TRANSPORT_FAILED', 'RELEASE_PROTECTION_RESPONSE_SIZE_INVALID',
    'RELEASE_PROTECTION_RESPONSE_INVALID', 'RELEASE_PROTECTION_BYPASS_VISIBILITY_REQUIRED',
    'RELEASE_PROTECTION_PAGINATION_EXCEEDED', 'RELEASE_PROTECTION_GRAPHQL_DENIED_OR_INCOMPLETE',
    'RELEASE_PROTECTION_LEGACY_VISIBILITY_REQUIRED', 'RELEASE_PROTECTION_ORIGIN_ROUTE_REJECTED',
    'RELEASE_PROTECTION_ORIGIN_READ_FAILED', 'RELEASE_PROTECTION_SOURCE_OR_TAG_REJECTED',
    'RELEASE_PROTECTION_POLICY_REJECTED', 'RELEASE_PROTECTION_INTERNAL_REJECTED',
})


class ProtectionReadError(ValueError):
    """Only a fixed category leaves the trusted protection-reading step."""

    def __init__(self, category, stage='ORIGIN_CHECKS'):
        self.category = category if category in CATEGORIES else 'RELEASE_PROTECTION_INTERNAL_REJECTED'
        self.stage = stage if stage in STAGES else 'ORIGIN_CHECKS'
        super().__init__(self.category)


def emit_stage(stage, status, credential=None, http=None):
    value = {'stage': stage if stage in STAGES else 'ORIGIN_CHECKS',
             'status': status if status in STATUSES else 'REJECTED'}
    if credential in ('APP_INSTALLATION', 'GITHUB_TOKEN'):
        value['credential'] = credential
    if http in HTTP_CATEGORIES:
        value['http'] = http
    print(json.dumps(value), flush=True)


def http_category(code):
    if code in (401, 403, 404):
        return 'HTTP_' + str(code)
    return 'HTTP_5XX' if type(code) is int and 500 <= code <= 599 else 'HTTP_ERROR'


def require_read(condition, category, stage='ORIGIN_CHECKS'):
    if not condition:
        emit_stage(stage, 'REJECTED')
        raise ProtectionReadError(category, stage)


def protection_error_category(error):
    if isinstance(error, ProtectionReadError):
        return error.category
    return 'RELEASE_PREVIEW_OPERATION_FAILED'


def protection_error_details(error):
    value = {'category': protection_error_category(error)}
    if isinstance(error, ProtectionReadError):
        value.update(stage=error.stage, protection_status='REJECTED')
    return value


class ReadOnlyProtectionClient:
    """An installation token can reach only this repository's complete protection reads."""
    __slots__ = ('_token', '_mode')

    def __init__(self, publication_token):
        # APK inspection subprocesses inherit os.environ; remove this credential first.
        token = os.environ.pop(TOKEN_ENV, '')
        action = os.environ.pop(ACTION_ENV, '')
        # Select once before reading: a failed configured App cannot select another credential.
        # Credentials are opaque; bound their printable ASCII Authorization-header bytes.
        if action == 'success':
            require_read(type(token) is str and re.fullmatch(r'[\x21-\x7e]{20,2048}', token) is not None,
                         'RELEASE_PROTECTION_CREDENTIAL_MISSING_OR_INVALID')
            require_read(token != publication_token, 'RELEASE_PROTECTION_CREDENTIAL_NOT_INDEPENDENT')
            self._token, self._mode = token, 'APP_INSTALLATION'
        else:
            require_read(action == 'skipped' and token == '' and type(publication_token) is str and
                         re.fullmatch(r'[\x21-\x7e]{20,2048}', publication_token) is not None,
                         'RELEASE_PROTECTION_CREDENTIAL_MISSING_OR_INVALID')
            self._token, self._mode = publication_token, 'GITHUB_TOKEN'
        emit_stage('ORIGIN_CHECKS', 'CREDENTIAL_SELECTED', self._mode)

    def close(self):
        self._token = ''

    def _read(self, path, *, query=None, variables=None):
        stage = 'TAG_BYPASS_METADATA' if query in (None, TAG_BYPASS_COUNT_QUERY) else 'FULL_BRANCH_QUERY'
        require_read(bool(self._token), 'RELEASE_PROTECTION_CREDENTIAL_CLOSED', stage)
        if query is None:
            relative = path.removeprefix(PREFIX)
            page = RULESET_PAGE.fullmatch(relative)
            require_read(variables is None and path.startswith(PREFIX + '/') and
                         (RULESET_DETAIL.fullmatch(relative) is not None or
                          page is not None and int(page.group(1)) <= MAX_PAGES),
                         'RELEASE_PROTECTION_ROUTE_REJECTED', stage)
            address, method, body = 'https://api.github.com' + path, 'GET', None
        else:
            tag_count = (query == TAG_BYPASS_COUNT_QUERY and type(variables) is dict and
                         set(variables) == {'rulesetId'} and type(variables['rulesetId']) is int and
                         0 < variables['rulesetId'] <= 2147483647)
            require_read(path == '/graphql' and
                         (query == PROTECTION_QUERY and variables is None or tag_count),
                         'RELEASE_PROTECTION_QUERY_REJECTED', stage)
            address, method = 'https://api.github.com/graphql', 'POST'
            payload = {'query': query}
            if variables is not None:
                payload['variables'] = variables
            body = json.dumps(payload).encode()
        request = urllib.request.Request(address, data=body, method=method, headers={
            'Authorization': 'Bearer ' + self._token, 'Accept': 'application/vnd.github+json',
            'Content-Type': 'application/json', 'X-GitHub-Api-Version': '2022-11-28'})
        emit_stage(stage, 'START', self._mode)
        try:
            # A redirect must never forward this independent credential to another route.
            with urllib.request.build_opener(NoRedirect).open(request, timeout=TIMEOUT_SECONDS) as response:
                raw = response.read(MAX_RESPONSE_BYTES + 1)
        except urllib.error.HTTPError as error:
            category = ('RELEASE_PROTECTION_HTTP_DENIED' if error.code in (401, 403) else
                        'RELEASE_PROTECTION_HTTP_FAILED')
            emit_stage(stage, 'REJECTED', self._mode, http_category(error.code))
            error.close()
            raise ProtectionReadError(category, stage) from None
        except (urllib.error.URLError, TimeoutError, ConnectionError, OSError):
            emit_stage(stage, 'REJECTED', self._mode, 'TRANSPORT_ERROR')
            raise ProtectionReadError('RELEASE_PROTECTION_TRANSPORT_FAILED', stage) from None
        require_read(0 < len(raw) <= MAX_RESPONSE_BYTES, 'RELEASE_PROTECTION_RESPONSE_SIZE_INVALID', stage)
        try:
            value = json.loads(raw)
        except (UnicodeError, ValueError):
            emit_stage(stage, 'REJECTED', self._mode)
            raise ProtectionReadError('RELEASE_PROTECTION_RESPONSE_INVALID', stage) from None
        emit_stage(stage, 'READ', self._mode, 'HTTP_SUCCESS')
        return value

    def request(self, method, path, data=None, binary=False, upload=False):
        require_read(method == 'GET' and data is None and binary is False and upload is False,
                     'RELEASE_PROTECTION_WRITE_REJECTED', 'TAG_BYPASS_METADATA')
        return self._read(path)

    def get(self, path):
        require_read(RULESET_DETAIL.fullmatch(path) is not None, 'RELEASE_PROTECTION_ROUTE_REJECTED', 'TAG_BYPASS_METADATA')
        value = self.request('GET', PREFIX + path)
        require_read(type(value) is dict, 'RELEASE_PROTECTION_RESPONSE_INVALID', 'TAG_BYPASS_METADATA')
        ruleset_id = int(path.rsplit('/', 1)[1])
        require_read(type(value.get('id')) is int and value['id'] == ruleset_id,
                     'RELEASE_PROTECTION_RESPONSE_INVALID', 'TAG_BYPASS_METADATA')
        if 'bypass_actors' not in value:
            # REST hides this list from read-only callers. A separate exact zero count
            # proves emptiness without granting write access or accepting hidden actors.
            require_read(value.get('target') == 'tag',
                         'RELEASE_PROTECTION_BYPASS_VISIBILITY_REQUIRED', 'TAG_BYPASS_METADATA')
            self._require_zero_tag_bypass(ruleset_id)
            value = value | {'bypass_actors': []}
        require_read(type(value['bypass_actors']) is list,
                     'RELEASE_PROTECTION_BYPASS_VISIBILITY_REQUIRED', 'TAG_BYPASS_METADATA')
        return value

    def _require_zero_tag_bypass(self, ruleset_id):
        value = self._read('/graphql', query=TAG_BYPASS_COUNT_QUERY, variables={'rulesetId': ruleset_id})
        require_read(type(value) is dict and ('errors' not in value or
                     type(value['errors']) is list and not value['errors']),
                     'RELEASE_PROTECTION_BYPASS_VISIBILITY_REQUIRED', 'TAG_BYPASS_METADATA')
        data = value.get('data')
        repository = data.get('repository') if type(data) is dict else None
        ruleset = repository.get('ruleset') if type(repository) is dict else None
        bypass = ruleset.get('bypassActors') if type(ruleset) is dict else None
        require_read(type(repository) is dict and repository.get('nameWithOwner') == REPOSITORY and
                     type(ruleset) is dict and type(ruleset.get('databaseId')) is int and
                     ruleset['databaseId'] == ruleset_id and type(bypass) is dict and
                     type(bypass.get('totalCount')) is int and bypass['totalCount'] == 0,
                     'RELEASE_PROTECTION_BYPASS_VISIBILITY_REQUIRED', 'TAG_BYPASS_METADATA')

    def pages(self, path, key=None):
        require_read(path == '/rulesets?includes_parents=true' and key is None,
                     'RELEASE_PROTECTION_ROUTE_REJECTED', 'TAG_BYPASS_METADATA')
        result = []
        for page in range(1, MAX_PAGES + 1):
            values = self.request('GET', PREFIX + path + '&per_page=100&page=' + str(page))
            require_read(type(values) is list and len(values) <= 100,
                         'RELEASE_PROTECTION_RESPONSE_INVALID', 'TAG_BYPASS_METADATA')
            result.extend(values)
            if len(values) < 100:
                return result
        raise ProtectionReadError('RELEASE_PROTECTION_PAGINATION_EXCEEDED', 'TAG_BYPASS_METADATA')

    def graphql(self, query):
        value = self._read('/graphql', query=query)
        require_read(type(value) is dict and not value.get('errors') and type(value.get('data')) is dict,
                     'RELEASE_PROTECTION_GRAPHQL_DENIED_OR_INCOMPLETE', 'FULL_BRANCH_QUERY')
        repository = value['data'].get('repository')
        require_read(type(repository) is dict, 'RELEASE_PROTECTION_GRAPHQL_DENIED_OR_INCOMPLETE', 'FULL_BRANCH_QUERY')
        for branch in ('main', 'contribution'):
            reference = repository.get(branch)
            rule = reference.get('branchProtectionRule') if type(reference) is dict else None
            require_read(type(rule) is dict, 'RELEASE_PROTECTION_LEGACY_VISIBILITY_REQUIRED', 'FULL_BRANCH_QUERY')
            for key in ('bypassPullRequestAllowances', 'bypassForcePushAllowances', 'branchProtectionRuleConflicts'):
                count = rule.get(key)
                require_read(type(count) is dict and type(count.get('totalCount')) is int and
                             count['totalCount'] >= 0, 'RELEASE_PROTECTION_BYPASS_VISIBILITY_REQUIRED', 'FULL_BRANCH_QUERY')
        return value['data']


class ProtectionClient:
    """Keep public origin/checks on GITHUB_TOKEN; only administrative reads use the App."""
    __slots__ = ('_origin', '_reader', '_stage')

    def __init__(self, origin):
        self._origin = origin
        self._reader = ReadOnlyProtectionClient(origin.token)
        self._stage = 'ORIGIN_CHECKS'

    def _origin_failure(self, error):
        match = re.fullmatch(r'GitHub GET failed: HTTP ([0-9]{3})', str(error))
        status = http_category(int(match.group(1))) if match else 'API_READ_ERROR'
        emit_stage(self._stage, 'REJECTED', 'GITHUB_TOKEN', status)
        raise ProtectionReadError('RELEASE_PROTECTION_ORIGIN_READ_FAILED', self._stage) from None

    def request(self, method, path, data=None, binary=False, upload=False):
        self._stage = 'ORIGIN_CHECKS'
        require_read(method == 'GET' and path == PREFIX and data is None and binary is False and upload is False,
                     'RELEASE_PROTECTION_ORIGIN_ROUTE_REJECTED')
        emit_stage(self._stage, 'START', 'GITHUB_TOKEN')
        try:
            value = self._origin.request('GET', PREFIX)
        except Exception as error:
            self._origin_failure(error)
        emit_stage(self._stage, 'READ', 'GITHUB_TOKEN', 'HTTP_SUCCESS')
        return value

    def pages(self, path, key=None):
        if path == '/rulesets?includes_parents=true':
            self._stage = 'TAG_BYPASS_METADATA'
            return self._reader.pages(path, key)
        match = ORIGIN_PAGE.fullmatch(path)
        require_read(match is not None and key == ('check_runs' if match.group(1) == 'check-runs' else None),
                     'RELEASE_PROTECTION_ORIGIN_ROUTE_REJECTED')
        self._stage = 'ORIGIN_PROMOTION' if match.group(1) == 'pulls' else 'ORIGIN_CHECKS'
        emit_stage(self._stage, 'START', 'GITHUB_TOKEN')
        try:
            value = self._origin.pages(path, key)
        except Exception as error:
            self._origin_failure(error)
        emit_stage(self._stage, 'READ', 'GITHUB_TOKEN', 'HTTP_SUCCESS')
        return value

    def get(self, path):
        self._stage = 'TAG_BYPASS_METADATA'
        return self._reader.get(path)

    def graphql(self, query):
        self._stage = 'FULL_BRANCH_QUERY'
        return self._reader.graphql(query)

    def verify(self, source, tag):
        require_read(type(source) is str and SHA_PATTERN.fullmatch(source) is not None and tag == 'preview-0.0.3',
                     'RELEASE_PROTECTION_SOURCE_OR_TAG_REJECTED')
        try:
            value = verify_protections(self, source, tag)
        except ProtectionReadError:
            raise
        except Exception:
            emit_stage(self._stage, 'REJECTED', self._reader._mode)
            raise ProtectionReadError('RELEASE_PROTECTION_POLICY_REJECTED', self._stage) from None
        emit_stage(self._stage, 'VERIFIED', self._reader._mode)
        return value
