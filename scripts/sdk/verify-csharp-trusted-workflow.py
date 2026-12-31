#!/usr/bin/env python3
"""Exercise a published workflow with the isolated SampleOrders employee identity.

Run while verify-csharp-isolated-e2e.py is holding its local-only services. Supply
the same REACHAI_CSHARP_E2E_ADMIN_PASSWORD and REACHAI_CSHARP_E2E_DEMO_PASSWORD
in this process environment. It creates fixture workflows, an Agent and an MCP
publication in that isolated database; it does not remove the test database.
Use a fresh isolated project. Existing employee bindings or overlapping sales
rules stop the run. Only the temporary ACL grants are removed on exit.
This extra MariaDB fixture does not certify MySQL 8 or DM8.
Secrets and bearer tokens remain in this process and are not printed.
"""
import json
import os
import re
import subprocess
import sys
import uuid
from contextlib import contextmanager
from urllib.parse import urlencode

import requests

BASE = 'http://127.0.0.1:18603'
SAMPLE = 'http://127.0.0.1:18789'
ACL = BASE + '/api/tool-acl'
PUBLICATIONS = BASE + '/api/mcp/publications'


def call(session, method, path, body=None, expected=(200,)):
    response = session.request(method, path, json=body, timeout=90, allow_redirects=False)
    if response.status_code not in expected:
        raise RuntimeError(f'{method} {path.split("?")[0]} returned HTTP {response.status_code}')
    return response.json() if response.content else None


def require_fields(row, label, **expected):
    for key, value in expected.items():
        if not isinstance(row, dict) or type(row.get(key)) is not type(value) or row.get(key) != value:
            raise RuntimeError(f'{label} mismatch: {key}')


def require_id(row, field='id'):
    value = row.get(field)
    if type(value) is not int or value <= 0:
        raise RuntimeError('missing or invalid ' + field)
    return value


def single(rows, label):
    if not isinstance(rows, list) or len(rows) != 1:
        raise RuntimeError('expected exactly one ' + label)
    row, = rows
    return row


def sales_rules(admin):
    rules = {}
    page, total = 1, None
    while True:
        result = call(admin, 'GET', ACL + f'?roleCode=sales&size=500&current={page}')
        if total is None:
            total = result['total']
        require_fields(result, 'ACL page', current=page, total=total)
        records = result['records']
        for rule in records:
            rule_id = require_id(rule)
            if rule_id in rules:
                raise RuntimeError('duplicate ACL id during pagination')
            rules[rule_id] = rule
        if len(rules) == total:
            return rules
        if not records or len(rules) > total:
            raise RuntimeError('incomplete ACL inventory')
        page += 1


def check_acl_conflicts(admin, project_id, code, targets):
    rules = sales_rules(admin)
    for rule in rules.values():
        if (rule.get('projectId') in (None, project_id)
                and (rule.get('projectCode') or '').strip() in ('', code)
                and rule['targetKind'].strip().upper() in ('TOOL', 'ALL')
                and (rule['targetName'] == '*' or rule['targetName'] in targets)):
            raise RuntimeError('existing sales ACL overlaps the fixture, use a fresh isolated project')
    return rules


@contextmanager
def temporary_grants(admin, project_id, code, wf_id):
    targets = (wf_id, code + ':order.query')
    existing = check_acl_conflicts(admin, project_id, code, targets)
    note = 'csharp-e2e-' + uuid.uuid4().hex
    created = {}
    try:
        for target in targets:
            payload = {'roleCode': 'sales', 'projectId': project_id, 'projectCode': code,
                       'targetKind': 'TOOL', 'targetName': target, 'permission': 'ALLOW', 'enabled': True,
                       'note': note}
            receipt = call(admin, 'POST', ACL, payload)
            rule_id = require_id(receipt)
            if rule_id in existing or rule_id in created:
                raise RuntimeError('unexpected existing ACL id in creation response')
            require_fields(receipt, 'created ACL', **payload)
            created[rule_id] = payload
        yield
    finally:
        failed = []
        for rule_id, payload in reversed(list(created.items())):
            try:
                # DELETE has no ownership condition. Recheck the receipt and run marker first.
                rule = sales_rules(admin).get(rule_id)
                if rule is not None:
                    require_fields(rule, 'temporary ACL', **payload)
                    require_fields(call(admin, 'DELETE', ACL + '/' + str(rule_id)), 'ACL removal', ok=True)
            except Exception:
                failed.append(rule_id)
        if failed:
            raise RuntimeError(f'could not safely remove temporary ACL ids {failed}')


def main():
    identity = subprocess.run(
        ['wsl.exe', '-d', 'yudao-redis', '-u', 'root', '--', 'mariadb',
         '--socket=/tmp/reachai-csharp-mysql.sock', '--batch', '--skip-column-names'],
        input=b'SELECT @@datadir, @@port;', stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True,
    ).stdout.decode('utf-8').strip()
    if identity != '/var/lib/reachai-csharp-mysql/\t13306':
        raise RuntimeError('isolated MariaDB identity mismatch')
    admin = requests.Session()
    admin.trust_env = False
    login = call(admin, 'POST', BASE + '/api/platform/auth/login',
                 {'username': 'admin', 'password': os.environ['REACHAI_CSHARP_E2E_ADMIN_PASSWORD']})
    admin.headers['X-ReachAI-CSRF'] = login['sessionId']
    projects = call(admin, 'GET', BASE + '/api/scan-projects')
    matching = [p for p in projects if p['projectCode'].startswith('csharp-e2e-')]
    project = single(matching, 'isolated C# test project')
    project_id, code = require_id(project), project['projectCode']
    wf_id, version_id, alias = publish_fixture(admin, project_id, code)
    print('PASS published workflow to employee MCP', wf_id, 'VERSION_ID', version_id, flush=True)
    exercise_employee(admin, project_id, code, wf_id, alias)
    print('WORKFLOW_ID', wf_id, 'VERSION_ID', version_id, 'PROJECT_ID', project_id, 'PROJECT_CODE', code, flush=True)


def publish_fixture(admin, project_id, code):
    by_project = BASE + '/api/mcp/employee-access/by-project?' + urlencode({'projectCode': code})

    def require_unbound():
        require_fields(call(admin, 'GET', by_project), 'expected unbound fixture project',
                       found=False, projectCode=code, publicationId=None, projectId=None, enabled=False)

    require_unbound()
    check_acl_conflicts(admin, project_id, code, (code + ':order.query',))
    run = uuid.uuid4().hex[:12]
    key = 'csharp-employee-' + run
    graph = {'schemaVersion': 2,
             'inputSchema': {'type': 'object', 'properties': {'orderId': {'type': 'string'}}, 'required': ['orderId']},
             'nodes': [{'id': 'query', 'type': 'TOOL', 'ref': {'kind': 'TOOL', 'qualifiedName': code + ':order.query'},
                        'config': {'inputMapping': {'orderId': 'params.orderId'}, 'outputAlias': 'order_result'}}],
             'edges': [], 'entryNodeId': 'query', 'exitNodeIds': ['query']}
    owner = {'projectId': project_id, 'projectCode': code}
    wf = call(admin, 'POST', BASE + '/api/workflows',
              {**owner, 'keySlug': key, 'name': 'CSharp Employee Test', 'workflowKind': 'GENERAL',
               'executionEngine': 'GRAPH_SPEC', 'graphSpecJson': json.dumps(graph, ensure_ascii=False)})
    require_fields(wf, 'created workflow', **owner, keySlug=key)
    wf_id = wf['id']
    if not isinstance(wf_id, str) or not re.fullmatch(r'[A-Za-z0-9_-]+', wf_id):
        raise RuntimeError('invalid workflow id')
    wf_url = BASE + '/api/workflows/' + wf_id
    draft = call(admin, 'GET', wf_url + '/working-copy')
    require_fields(draft, 'working copy', **owner, keySlug=key, workflowId=wf_id)
    if not draft.get('revision'):
        raise RuntimeError('missing working copy revision')
    versions = wf_url + '/versions'
    release = {'version': '1.0.0'}
    require_fields(call(admin, 'POST', versions + '/validate'), 'workflow validation', valid=True)
    published = call(admin, 'POST', versions + '/publish', {**release, 'baseRevision': draft['revision']})
    version_id = require_id(published)
    pinned = {**release, 'workflowId': wf_id, 'id': version_id, 'status': 'ACTIVE'}
    require_fields(published, 'workflow release', **pinned)

    name = 'csharp_fixture_' + run
    publication = call(admin, 'POST', PUBLICATIONS, {'name': name, 'description': 'isolated fixture'}, (201,))
    require_fields(publication, 'new publication', name=name, state='DRAFT', currentRevisionId=None)
    pub_id = require_id(publication)
    pub_url = PUBLICATIONS + '/' + str(pub_id)
    alias = 'csharp_order_query_' + run
    source = {'sourceKind': 'WORKFLOW', 'sourceRef': wf_id}
    added = call(admin, 'POST', pub_url + '/items', {**source, 'alias': alias}, (201,))
    item_id = require_id(added)
    item = {**source, 'alias': alias, 'id': item_id, 'publicationId': pub_id, 'enabled': True}
    require_fields(added, 'created publication item', **item)

    # The item API takes a workflow ID. The resolver pins its ACTIVE version at publish time.
    tool = {**source, 'name': alias, 'workflowVersionId': version_id}
    preview = single(call(admin, 'POST', pub_url + '/resolve-preview', {}), 'resolved item')
    require_fields(preview, 'preview', **source, itemId=item_id, enabled=True, resolvable=True)
    require_fields(preview.get('tool'), 'resolved workflow', **tool)
    check = call(admin, 'POST', pub_url + '/precheck', {})
    require_fields(check, 'publication precheck', ok=True, toolCount=1)
    require_fields(single(check['tools'], 'prechecked tool'), 'prechecked workflow', **tool)
    require_fields(single(call(admin, 'GET', versions), 'workflow version'), 'active version', **pinned)
    detail = call(admin, 'POST', pub_url + '/publish', {'irreversibleAcknowledged': False})
    revision_id = require_id(detail['publication'], 'currentRevisionId')

    def verify_publication(current):
        require_fields(current['publication'], 'publication', id=pub_id, name=name, state='PUBLISHED',
                       currentRevisionId=revision_id)
        require_fields(single(current['items'], 'published item'), 'published item', **item)
        require_fields(single(current['revisions'], 'published revision'), 'revision',
                       id=revision_id, publicationId=pub_id, revisionNo=1, toolCount=1)
        require_fields(current, 'published tools', availableToolNames=[alias])

    verify_publication(detail)
    # Revision summaries expose names and counts, so also rule out any intervening workflow release.
    require_fields(single(call(admin, 'GET', versions), 'workflow version'), 'published version', **pinned)
    verify_publication(call(admin, 'GET', pub_url))
    access_url = pub_url + '/employee-access'
    require_fields(call(admin, 'GET', access_url), 'expected unused publication',
                   publicationId=pub_id, projectId=None, projectCode=None, enabled=False)
    require_unbound()
    access = {**owner, 'enabled': True, 'writeApprovalRequired': True}
    saved = call(admin, 'PUT', access_url, {**access, 'displayName': 'CSharp fixture'})
    require_fields(saved, 'saved employee access', **access, publicationId=pub_id)
    require_fields(call(admin, 'GET', by_project), 'employee binding', **access, found=True,
                   publicationId=pub_id, publicationState='PUBLISHED', toolCount=1, hiddenToolCount=0)
    print('PASS employee publication', pub_id, 'REVISION_ID', revision_id, flush=True)
    return wf_id, version_id, alias


def bound_token(token_result):
    if token_result.get('businessSessionBound') is not True:
        raise RuntimeError('issued token is not bound to business session')
    token = token_result.get('token')
    if not isinstance(token, str) or not token.strip():
        raise RuntimeError('embed token response missing token')
    return token


def exercise_employee(admin, project_id, code, wf_id, alias):
    agent = call(admin, 'POST', BASE + '/api/agents',
                 {'projectId': project_id, 'projectCode': code, 'keySlug': 'csharp-employee-' + uuid.uuid4().hex[:6],
                  'name': 'CSharp Employee Test', 'visibility': 'PROJECT', 'enabled': True})
    demo = requests.Session()
    demo.trust_env = False
    call(demo, 'POST', SAMPLE + '/demo/login',
         {'user': 'alice', 'password': os.environ['REACHAI_CSHARP_E2E_DEMO_PASSWORD']})
    token_result = call(demo, 'POST', SAMPLE + '/reachai/embed/token',
                        {'agentId': agent['id'], 'pageKey': 'orders', 'pageInstanceId': uuid.uuid4().hex,
                         'route': '/orders', 'origin': 'http://localhost:5200'})
    employee = requests.Session()
    employee.trust_env = False
    employee.headers['Authorization'] = 'Bearer ' + bound_token(token_result)
    try:
        exercise_connection(admin, employee, project_id, code, wf_id, alias)
    finally:
        verify_logout(demo, employee)


def exercise_connection(admin, employee, project_id, code, wf_id, alias):
    options = call(employee, 'GET', BASE + '/api/embed/ai-tool-connections/options')
    print('PASS sample login and platform issued Embed token', flush=True)
    if not any(option.get('projectCode') == code for option in options.get('data', [])):
        raise RuntimeError('fixture project not visible to employee')
    issued = call(employee, 'POST', BASE + '/api/embed/ai-tool-connections',
                  {'toolKind': 'CODEX', 'systems': [code]})['data']
    setup = issued['setup']['content']
    secret_match = re.search(r'Bearer ([^"\s]+)', setup)
    if not secret_match:
        raise RuntimeError('employee connection secret missing')
    mcp = requests.Session()
    mcp.trust_env = False
    mcp.headers['Authorization'] = 'Bearer ' + secret_match.group(1)
    mcp.headers['MCP-Protocol-Version'] = '2025-11-25'
    verify_access(admin, mcp, project_id, code, wf_id, alias)


def verify_access(admin, mcp, project_id, code, wf_id, alias):
    def invoke(request_id, order):
        return call(mcp, 'POST', BASE + '/mcp/employee',
                    {'jsonrpc': '2.0', 'id': request_id, 'method': 'tools/call',
                     'params': {'name': alias, 'arguments': {'orderId': order}}})

    if invoke(1, 'A-100').get('error', {}).get('code') != -32002:
        raise RuntimeError('employee workflow unexpectedly permitted without ACL')
    with temporary_grants(admin, project_id, code, wf_id):
        # Employee tools/list is ACL-filtered. Only the granted phase can expose this alias.
        tools = call(mcp, 'POST', BASE + '/mcp/employee',
                     {'jsonrpc': '2.0', 'id': 2, 'method': 'tools/list', 'params': {}})
        matches = [tool for tool in tools['result']['tools'] if tool.get('name') == alias]
        visible = single(matches, 'employee workflow')
        require_fields(visible.get('annotations'), 'employee tool', sourceKind='WORKFLOW', readOnlyHint=True)
        result = invoke(3, 'A-100').get('result', {})
        answer = result.get('structuredContent', {}).get('answer', '')
        if result.get('isError') is not False or 'id=A-100' not in answer or 'tenant=tenant-a' not in answer:
            raise RuntimeError('trusted employee workflow did not return expected fixture order')
        print('PASS employee ACL denial and trusted workflow dispatch to C# fixture', flush=True)
        crossed = invoke(4, 'B-100')
        cross_result = crossed.get('result', {})
        if (cross_result.get('isError') is not True
                or cross_result.get('structuredContent', {}).get('errorCode') != 'CAPABILITY_TOOL_EXECUTION_FAILED'
                or 'B-100' in json.dumps(crossed)):
            raise RuntimeError('cross-tenant fixture order was not rejected')
        print('PASS cross-tenant fixture order rejected', flush=True)
    if invoke(5, 'A-100').get('error', {}).get('code') != -32002:
        raise RuntimeError('employee workflow unexpectedly permitted after ACL revocation')
    print('PASS same employee denied after ACL revocation', flush=True)


def verify_logout(demo, employee):
    call(demo, 'POST', SAMPLE + '/demo/logout', {})
    call(employee, 'GET', BASE + '/api/embed/ai-tool-connections/options', expected=(401,))
    print('PASS business logout revokes platform Embed token', flush=True)


if __name__ == '__main__':
    try:
        main()
    except Exception as exc:
        print('FAILED', type(exc).__name__, str(exc), file=sys.stderr)
        sys.exit(1)
