"""Offline contract checks only. Neither acceptance entry point is called."""
import importlib.util
import sys
import unittest
from contextlib import redirect_stdout
from copy import deepcopy
from io import StringIO
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch
from urllib.parse import parse_qs, urlsplit


def load_script(name):
    path = Path(__file__).with_name('verify-csharp-' + name + '.py')
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    with patch.dict(sys.modules, {'requests': Mock(), 'pymysql': Mock()}):
        spec.loader.exec_module(module)
    return module


trusted = load_script('trusted-workflow')
isolated = load_script('isolated-e2e')
CODE = 'csharp-e2e-test'
OWNER = {'projectCode': CODE, 'projectId': 12}
WF = '123456abcdef'
RUN = 'acbd01234567'
ALIAS = 'csharp_order_query_' + RUN
QUERY = CODE + ':order.query'


def response(body, status=200):
    return SimpleNamespace(status_code=status, content=True, json=lambda: deepcopy(body))


class Replay:
    """Ordered responses. Any unexpected request, including an old publication lookup, fails."""

    def __init__(self, steps):
        self.steps = steps
        self.sent = []

    def request(self, method, url, *, json, **kwargs):
        expected, path, result = self.steps.pop(0)
        if (method, url) != (expected, path):
            raise AssertionError(f'unexpected request {method} {url}')
        self.sent.append((method, url, json))
        return result


class PublicationTests(unittest.TestCase):
    def setUp(self):
        uuid = patch.object(trusted.uuid, 'uuid4', return_value=SimpleNamespace(hex=RUN))
        uuid.start()
        self.addCleanup(uuid.stop)
        by_project = trusted.BASE + '/api/mcp/employee-access/by-project?projectCode=' + CODE
        free = {'found': False, 'projectCode': CODE, 'enabled': False}
        workflows = trusted.BASE + '/api/workflows'
        workflow = workflows + '/' + WF
        versions = workflow + '/versions'
        definition = {**OWNER, 'keySlug': 'csharp-employee-' + RUN}
        self.release = {'workflowId': WF, 'id': 64, 'status': 'ACTIVE', 'version': '1.0.0'}
        self.history = [self.release.copy()]
        pub = trusted.PUBLICATIONS + '/73'
        publication = {'id': 73, 'name': 'csharp_fixture_' + RUN, 'state': 'DRAFT'}
        source = {'sourceKind': 'WORKFLOW', 'sourceRef': WF}
        item = {**source, 'alias': ALIAS, 'enabled': True, 'id': 87, 'publicationId': 73}
        tool = {**source, 'name': ALIAS, 'workflowVersionId': 64}
        self.preview = [{**source, 'itemId': 87, 'enabled': True, 'resolvable': True, 'tool': tool.copy()}]
        self.precheck = {'ok': True, 'toolCount': 1, 'tools': [tool.copy()]}
        self.detail = {'publication': {**publication, 'state': 'PUBLISHED', 'currentRevisionId': 91},
                       'items': [item], 'availableToolNames': [ALIAS],
                       'revisions': [{'id': 91, 'publicationId': 73, 'revisionNo': 1, 'toolCount': 1}]}
        self.readback = deepcopy(self.detail)
        self.access = {**OWNER, 'enabled': True, 'writeApprovalRequired': True, 'publicationId': 73}
        self.binding = {**self.access, 'found': True, 'publicationState': 'PUBLISHED',
                        'toolCount': 1, 'hiddenToolCount': 0}
        self.recheck = free.copy()
        self.unused = {'publicationId': 73, 'enabled': False}
        self.admin = Replay([
            ('GET', by_project, response(free)),
            ('GET', trusted.ACL + '?roleCode=sales&size=500&current=1',
             response({'total': 0, 'records': [], 'current': 1})),
            ('POST', workflows, response({**definition, 'id': WF})),
            ('GET', workflow + '/working-copy', response({**definition, 'workflowId': WF, 'revision': 'rev'})),
            ('POST', versions + '/validate', response({'valid': True})),
            ('POST', versions + '/publish', response(self.release)),
            ('POST', trusted.PUBLICATIONS, response(publication, 201)),
            ('POST', pub + '/items', response(item, 201)),
            ('POST', pub + '/resolve-preview', response(self.preview)),
            ('POST', pub + '/precheck', response(self.precheck)),
            ('GET', versions, response([self.release.copy()])),
            ('POST', pub + '/publish', response(self.detail)),
            ('GET', versions, response(self.history)),
            ('GET', pub, response(self.readback)),
            ('GET', pub + '/employee-access', response(self.unused)),
            ('GET', by_project, response(self.recheck)),
            ('PUT', pub + '/employee-access', response(self.access)),
            ('GET', by_project, response(self.binding)),
            ('GET', by_project, response(self.binding)),
        ])

    def publish(self):
        with redirect_stdout(StringIO()):
            return trusted.publish_fixture(self.admin, 12, CODE)

    def assert_blocked(self):
        with self.assertRaises(RuntimeError):
            self.publish()
        self.assertFalse(any(method == 'PUT' for method, _, _ in self.admin.sent))

    def test_pin_new_release_and_stop_on_repeat(self):
        self.assertEqual(self.publish(), (WF, 64, ALIAS))
        sent = {url: body for _, url, body in self.admin.sent}
        self.assertEqual(sent[trusted.PUBLICATIONS + '/73/items'],
                         {'alias': ALIAS, 'sourceKind': 'WORKFLOW', 'sourceRef': WF})
        self.assertEqual(sent[trusted.BASE + '/api/workflows/' + WF + '/versions/publish'],
                         {'version': '1.0.0', 'baseRevision': 'rev'})
        self.assertIs(sent[trusted.PUBLICATIONS + '/73/employee-access']['writeApprovalRequired'], True)
        self.admin.sent.clear()
        self.assert_blocked()
        self.assertEqual(len(self.admin.sent), 1)

    def test_disabled_binding_appears_before_put(self):
        self.recheck.update(found=True, publicationId=9)
        self.assert_blocked()

    def test_publication_already_bound_to_other_project(self):
        self.unused.update(projectCode='another', projectId=5)
        self.assert_blocked()

    def test_release_for_wrong_workflow(self):
        self.release['workflowId'] = 'historical'
        self.assert_blocked()

    def test_preview_resolves_old_version(self):
        self.preview[0]['tool']['workflowVersionId'] = 63
        self.assert_blocked()

    def test_precheck_missing_version(self):
        del self.precheck['tools'][0]['workflowVersionId']
        self.assert_blocked()

    def test_precheck_wrong_source(self):
        self.precheck['tools'][0]['sourceRef'] = 'historical'
        self.assert_blocked()

    def test_precheck_wrong_source_kind(self):
        self.precheck['tools'][0]['sourceKind'] = 'CAPABILITY'
        self.assert_blocked()

    def test_precheck_wrong_alias(self):
        self.precheck['tools'][0]['name'] = 'csharp_order_query'
        self.assert_blocked()

    def test_extra_item_even_when_first_matches(self):
        self.detail['items'].append({'sourceRef': 'historical'})
        self.assert_blocked()

    def test_new_release_during_publication(self):
        self.history.append({**self.release, 'id': 65})
        self.assert_blocked()

    def test_revision_changed_on_readback(self):
        self.readback['publication']['currentRevisionId'] = 92
        self.assert_blocked()

    def test_mismatched_employee_binding_readback(self):
        self.binding['publicationId'] = 9
        with self.assertRaisesRegex(RuntimeError, 'employee binding'):
            self.publish()


class AclSession:
    """In-memory sales ACL with one record per page."""

    def __init__(self):
        self.rules = {1: {**OWNER, 'id': 1, 'targetKind': 'TOOL', 'targetName': 'unrelated'}}
        self.posts = []
        self.deletes = []
        self.fail_post = None
        self.fail_delete = None
        self.receipt_changes = {}

    def request(self, method, url, *, json, **kwargs):
        if method == 'GET' and url.startswith(trusted.ACL + '?roleCode=sales&'):
            page = int(parse_qs(urlsplit(url).query)['current'][0])
            return response({'records': list(self.rules.values())[page - 1:page],
                             'total': len(self.rules), 'current': page})
        if method == 'POST' and url == trusted.ACL:
            self.posts.append(json)
            if len(self.posts) == self.fail_post:
                return response({}, 409)
            rule_id = 20 + len(self.posts)
            self.rules[rule_id] = {**json, 'id': rule_id}
            return response({**self.rules[rule_id], **self.receipt_changes})
        if method == 'DELETE' and url.startswith(trusted.ACL + '/'):
            rule_id = int(url.rsplit('/', 1)[-1])
            self.deletes.append(rule_id)
            if rule_id == self.fail_delete:
                return response({}, 500)
            del self.rules[rule_id]
            return response({'ok': True})
        raise AssertionError(f'unexpected request {method} {url}')


class AccessTests(unittest.TestCase):
    def setUp(self):
        self.admin = AclSession()
        self.before = deepcopy(self.admin.rules)

    def grants(self):
        return trusted.temporary_grants(self.admin, 12, CODE, WF)

    def test_overlapping_rules_on_later_page_are_preserved(self):
        for fields in ({**OWNER, 'targetName': WF, 'enabled': False}, {'targetName': QUERY},
                       {'targetName': '*', 'targetKind': 'ALL'}, {'projectId': 12, 'targetName': WF}):
            with self.subTest(fields=fields):
                self.admin.rules[2] = {'id': 2, 'targetKind': 'TOOL', **fields}
                before = deepcopy(self.admin.rules)
                with self.assertRaisesRegex(RuntimeError, 'overlaps'), self.grants():
                    self.fail('must stop before grants')
                self.assertEqual(self.admin.rules, before)
                self.assertEqual(self.admin.posts + self.admin.deletes, [])

    def test_partial_grant_failure_revokes_first_only(self):
        self.admin.fail_post = 2
        with self.assertRaisesRegex(RuntimeError, '409'), self.grants():
            self.fail('must not dispatch')
        self.assertEqual(self.admin.deletes, [21])
        self.assertEqual(self.admin.rules, self.before)

    def test_failed_assertion_cleans_up_both(self):
        with self.assertRaisesRegex(RuntimeError, 'fixture error'), self.grants():
            raise RuntimeError('fixture error')
        self.assertEqual(self.admin.deletes, [22, 21])
        self.assertEqual(self.admin.rules, self.before)

    def test_invalid_receipt_cannot_authorize_deletion(self):
        for change in ({'id': 1}, {'id': True}, {'note': 'foreign'}, {'targetName': 'historical'}):
            with self.subTest(change=change):
                self.admin = AclSession()
                self.admin.receipt_changes = change
                with self.assertRaises(RuntimeError), self.grants():
                    self.fail('must not dispatch')
                self.assertEqual(self.admin.deletes, [])
                self.assertEqual(self.admin.rules[1], self.before[1])

    def test_changed_rule_is_preserved_and_other_rule_removed(self):
        with self.assertRaisesRegex(RuntimeError, '22'), self.grants():
            self.admin.rules[22]['note'] = 'taken over'
        self.assertEqual(self.admin.deletes, [21])
        self.assertEqual(self.admin.rules[22]['note'], 'taken over')

    def test_cleanup_failure_still_attempts_remaining_rule(self):
        self.admin.fail_delete = 22
        with self.assertRaisesRegex(RuntimeError, '22'), self.grants():
            pass
        self.assertEqual(self.admin.deletes, [22, 21])
        self.assertNotIn(21, self.admin.rules)

    def employee(self, *, leak=False, allow_after=False):
        denied = {'error': {'code': -32002}}
        tools = {'result': {'tools': [{'name': ALIAS, 'annotations': {'sourceKind': 'WORKFLOW', 'readOnlyHint': True}}]}}
        order = {'result': {'isError': False, 'structuredContent': {'answer': 'id=A-100 tenant=tenant-a'}}}
        crossed = {'result': {'isError': True, 'structuredContent': {'errorCode': 'CAPABILITY_TOOL_EXECUTION_FAILED'}}}
        if leak:
            crossed['result']['content'] = 'B-100'
        replies = [denied, tools, order, crossed, order if allow_after else denied]
        mcp = Replay([('POST', trusted.BASE + '/mcp/employee', response(reply)) for reply in replies])
        with redirect_stdout(StringIO()):
            trusted.verify_access(self.admin, mcp, 12, CODE, WF, ALIAS)
        return [body for _, _, body in mcp.sent]

    def test_denial_grant_cross_tenant_revocation_and_denial(self):
        calls = self.employee()
        self.assertEqual([request['method'] for request in calls],
                         ['tools/call', 'tools/list', 'tools/call', 'tools/call', 'tools/call'])
        self.assertEqual([request['params']['name'] for request in calls if request['method'] == 'tools/call'],
                         [ALIAS] * 4)
        self.assertEqual([rule['targetName'] for rule in self.admin.posts], [WF, QUERY])
        self.assertEqual(self.admin.rules, self.before)

    def test_cross_tenant_leak_fails_and_cleans_grants(self):
        with self.assertRaisesRegex(RuntimeError, 'cross-tenant'):
            self.employee(leak=True)
        self.assertEqual(self.admin.rules, self.before)

    def test_failed_revocation_is_reported(self):
        with self.assertRaisesRegex(RuntimeError, 'after ACL revocation'):
            self.employee(allow_after=True)

    def test_only_current_session_bound_token_is_accepted(self):
        self.assertEqual(trusted.bound_token({'businessSessionBound': True, 'token': 'test'}), 'test')
        for invalid in ({'businessSessionBound': True, 'embedToken': 'obsolete'},
                        {'businessSessionBound': 'false', 'token': 'test'}, {'token': 'test'}):
            with self.subTest(invalid=invalid), self.assertRaises(RuntimeError):
                trusted.bound_token(invalid)

    def test_logout_requires_401(self):
        def logout(status):
            demo = Replay([('POST', trusted.SAMPLE + '/demo/logout', response({}))])
            employee = Replay([('GET', trusted.BASE + '/api/embed/ai-tool-connections/options', response({}, status))])
            with redirect_stdout(StringIO()):
                trusted.verify_logout(demo, employee)

        logout(401)
        with self.assertRaisesRegex(RuntimeError, 'HTTP 200'):
            logout(200)


class HealthTests(unittest.TestCase):
    def test_only_up_passes_after_404_and_unhealthy_responses(self):
        session, process = Mock(), Mock()
        process.poll.return_value = None
        session.get.side_effect = [response({}, 404), response({'status': 'DOWN'}), response({'status': 'UP'})]
        with patch.object(isolated.time, 'sleep'):
            isolated.wait_http(session, '/ai/actuator/health', process, 200)
        self.assertEqual(session.get.call_count, 3)

    def test_anonymous_sample_probe_still_requires_401(self):
        session, process = Mock(), Mock()
        process.poll.return_value = None
        session.get.side_effect = [response({}), response({}, 401)]
        with patch.object(isolated.time, 'sleep'):
            isolated.wait_http(session, '/demo/me', process, 401)
        self.assertEqual(session.get.call_count, 2)
