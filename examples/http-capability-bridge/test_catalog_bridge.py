"""Offline tests with the real SDK catalog and in-process ASGI and HTTP transports."""
import asyncio
import base64
import hashlib
import hmac
import json
import secrets
import time
import unittest
from unittest.mock import AsyncMock

import httpx
from fastapi import FastAPI
from reachai_fastapi import ReachAI, ReachAIOptions, current_invocation

from catalog_bridge import allows_read, register


def param(name, kind='string', location='query', required=True, **extra):
    return {'name': name, 'type': kind, 'in': location, 'required': required, **extra}


def route(name='orders.list', **extra):
    return dict({
        'name': name, 'label': '订单查询', 'description': '查看员工有权访问的订单',
        'matched': True, 'eligible': True, 'effect': 'READ', 'transport': 'json',
        'verb': 'GET', 'path': '/orders', 'params': [],
    }, **extra)


class CatalogBridgeTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        def no_registry_call(request):
            self.fail("offline tests must not contact the registry")

        self.options = ReachAIOptions('http://registry.test', 'demo', 'http://bridge.test',
                                      app_key='fixture', app_secret=secrets.token_hex(32))
        registry = httpx.AsyncClient(transport=httpx.MockTransport(no_registry_call), trust_env=False)
        self.addAsyncCleanup(registry.aclose)
        self.sdk = ReachAI(self.options, http_client=registry)
        self.transport = AsyncMock(return_value='ok')

    def test_rejects_unsafe_or_missing_approvals_before_any_declaration(self):
        safe = route()
        for override in (
            {'matched': False}, {'eligible': False}, {'eligible': 1}, {'transport': 'file'},
            {'verb': 'DELETE'}, {'effect': 'UNKNOWN'}, {'effect': 'WRITE'},
            {'path': '/a/../b'}, {'path': '//other.test/list'}, {'path': '/a/{missing}'},
            {'params': [param('request', location='body')]},
            {'verb': 'POST', 'params': [param(k, location='body') for k in ('a', 'b')]},
            {'params': [param('header', location='header')]},
            *({'params': [param(key)]} for key in ('_method', 'Authorization', 'Cookie', 'X-HTTP-Method-Override')),
        ):
            with self.subTest(override=override):
                candidate = route('orders.other', **override)
                with self.assertRaises(ValueError):
                    register(self.sdk, [safe, candidate], {safe['name'], candidate['name']}, self.transport)
                self.assertFalse(self.sdk.catalog.configured)
        for routes, grants in (([], set()), ([safe], {'missing'})):
            with self.assertRaises(ValueError):
                register(self.sdk, routes, grants, self.transport)
            self.assertFalse(self.sdk.catalog.configured)

    def test_unavailable_operations_keep_original_identity_and_show_only_public_reasons(self):
        rows = [route('orders.list', reviewReason='旧原因'),
                route('orders.export', eligible=False, effect='UNKNOWN',
                      reviewReason='待审核，需确认导出范围', eligibilityReasons=['内部分析信息'])]
        self.assertEqual({'orders.list'}, register(self.sdk, rows, {'orders.list'}, self.transport))
        self.assertEqual(2, len(self.sdk.catalog.registrations()))
        self.assertNotIn('旧原因', self.sdk.catalog.find('orders.list').registration['description'])
        info = self.sdk.catalog.find('orders.export').registration
        self.assertIn('待审核，需确认导出范围', info['description'])
        self.assertNotIn('内部分析信息', info['description'])
        self.assertEqual('WRITE', info['sideEffect'])
        self.transport.assert_not_called()

    def test_optional_and_nested_types_are_checked_before_granting_read(self):
        for field in (
            param('filter', 'object', fields=[{'name': 'id', 'type': 'integer'}]),
            param('amount', 'decimal'), param('empty', 'object', 'body', required=False),
            param('tags', 'array', required=False, items='object'),
            param('range', 'array', items={'type': 'string'}),
            param('filter', 'object', 'body', fields=[{'name': 'child', 'type': 'object'}]),
            param('filter', 'object', 'body', fields=[{'name': 'values', 'type': 'array', 'items': 'object'}]),
            param('filter', 'object', 'body', fields=[{'name': 'Cookie', 'type': 'string'}]),
            param('filter', 'object', 'body', fields=[{'name': 'id', 'type': 'integer'}] * 2),
        ):
            with self.subTest(field=field):
                self.assertFalse(allows_read(route(verb='POST', params=[field])))
        for field in (param('id', location='path', required=False), param('id', 'array', 'path', items='integer')):
            self.assertFalse(allows_read(route(path='/orders/{id}', params=[field])))

    async def test_only_reviewed_names_can_dispatch_even_if_the_caller_changes_approvals(self):
        routes = [route(), route('orders.other'), route('orders.save', effect='WRITE'),
                  route('orders.unknown', effect='UNKNOWN')]
        approvals = {'orders.list'}
        grants = register(self.sdk, iter(routes), approvals, self.transport)
        approvals.add('orders.other')
        self.assertEqual(frozenset({'orders.list'}), grants)
        self.assertEqual(4, len(self.sdk.catalog.registrations()))
        for name in ('orders.list', 'orders.other'):
            self.assertEqual('READ', self.sdk.catalog.find(name).registration['sideEffect'])
        for item in routes[1:]:
            handler = self.sdk.catalog.find(item['name'])
            self.assertTrue(handler.registration['description'].startswith('仅登记'))
            with self.assertRaises(PermissionError):
                await handler.function()
        self.assertEqual('WRITE', self.sdk.catalog.find('orders.unknown').registration['sideEffect'])
        self.transport.assert_not_awaited()
        self.assertEqual('ok', await self.sdk.catalog.find('orders.list').function())
        self.transport.assert_awaited_once()

    async def test_empty_approvals_allow_inventory_sync_without_execution(self):
        methods = [route(), route('orders.bulk', params=[param('entries', 'array', items='object')])]
        self.assertEqual(frozenset(), register(self.sdk, methods, [], self.transport))
        self.assertEqual(2, len(self.sdk.catalog.registrations()))
        for item in methods:
            handler = self.sdk.catalog.find(item['name'])
            self.assertTrue(handler.registration['metadata']['businessIdentityRequired'])
            with self.assertRaises(PermissionError):
                await handler.function()
        self.transport.assert_not_awaited()

    async def test_result_shape_is_published_and_validated_without_numeric_coercion(self):
        schema = {'type':'object','required':['rows'], 'properties':{
            'rows':{'type':'array','items':{'type':'object','required':['actual'],'properties':{
                'actual':{'type':'number','description':'当月实际值'},'note':{'type':'string','title':'说明'}}}}}}
        rows = [route('native', resultSchema=schema), route('encoded', resultSchema=schema, resultEncoding='json-string'),
                route('readDenied',resultSchema=schema,eligible=False), route('legacy')]
        register(self.sdk,rows,{'native','encoded','legacy'},self.transport)
        with self.assertRaises(PermissionError):
            await self.sdk.catalog.find('readDenied').function()
        self.transport.assert_not_awaited()
        handler = self.sdk.catalog.find('encoded')
        published = handler.registration['metadata']['resultSchema']
        self.assertEqual('number',published['properties']['rows']['items']['properties']['actual']['type'])
        fields=published['properties']['rows']['items']['properties']
        self.assertEqual('当月实际值',fields['actual']['description'])
        self.assertEqual('说明',fields['note']['title'])
        self.assertIn('null',fields['note']['type'])
        self.assertEqual({'type':'string'}, self.sdk.catalog.find('legacy').registration['metadata']['resultSchema'])
        result = {'rows':[{'actual':0},{'actual':9007199254740993}]}
        self.transport.return_value = result
        self.assertEqual(result, await self.sdk.catalog.find('native').function())
        self.transport.return_value = json.dumps(result)
        self.assertEqual(result, await handler.function())
        with self.assertRaises(ValueError):
            await self.sdk.catalog.find('native').function()
        for raw in ('{"rows":[{"actual":"15"}]}','{"rows":[],"rows":[]}', '{"rows":[{"actual":true}]}',
                    '{"rows":[{"actual":NaN}]}', '{"rows":[{"actual":null}]}', '{"rows":[],"truncated":true}',
                    '{"rows":[{"actual":1,"internal":2}]}', '{"rows":[{}]}', '{"summary":"short"}', result,
                    json.dumps({'rows':[{'actual':1}]*5001})):
            self.transport.return_value = raw
            with self.assertRaisesRegex(ValueError,'reviewed schema'):
                await handler.function()

    def test_invalid_response_contracts_fail_before_registration(self):
        for schema in ({'type':'object','properties':{}},{'type':'string'}, {'type':'array'},
                       {'type':'object','properties':{'token':{'type':'string'}}},
                       {'type':'object','properties':{'total':{'type':'number','description':'内网密钥'}}},
                       {'type':'object','properties':{'total':{'type':'number','title':{'bad':True}}}},
                       {'type':'array','items':{'type':'number','minimum':0}},
                       {'type':'object','properties':{'value':{'type':'number'}},'required':['unknown']}):
            with self.assertRaises(ValueError):
                register(self.sdk,[route(),route('other',resultSchema=schema)],[],self.transport)
            self.assertFalse(self.sdk.catalog.configured)

    async def test_reviewed_path_and_aliases_survive_mutation_by_loader_and_transport(self):
        item = route(path='/orders/{ref}', params=[param('ref', location='path'), param('page-size', 'integer')])
        calls = []

        async def transport(contract, path, query, body):
            calls.append((contract['path'], path, query, body))
            contract['path'] = '/different/{ref}'
            contract['params'][1]['name'] = 'another'

        register(self.sdk, [item], {item['name']}, transport)
        item['path'] = '/changed/{ref}'
        item['params'][1]['name'] = 'overridden'
        handler = self.sdk.catalog.find(item['name'])
        for ref in ('A-1', 'B_2'):
            await handler.function(**handler.bind({'ref': ref, 'page-size': 3}))
        self.assertEqual([('/orders/{ref}', '/orders/' + ref, {'page-size': 3}, None)
                          for ref in ('A-1', 'B_2')], calls)
        for ref in ('..', 'a/b', 'a?b', '%2F', ''):
            with self.assertRaises(ValueError):
                await handler.function(**handler.bind({'ref': ref, 'page-size': 3}))
        self.assertEqual(2, len(calls))

    async def test_parameters_use_wire_aliases_strict_dto_types_and_omit_unset_fields(self):
        fields = [{'name': 'active', 'type': 'boolean', 'required': True, 'description': '是否有效'},
                  {'name': 'range', 'type': 'object', 'fields': [
                      {'name': 'min', 'type': 'number', 'description': '金额下限'},
                      {'name': 'max', 'type': 'number'},
                  ]}]
        item = route(verb='POST', path='/shops/{shopId}/orders', params=[
            param('shopId', 'integer', 'path'), param('tags', 'array', items='string'),
            param('cursor', required=False), param('filter', 'object', 'body', fields=fields),
        ])
        register(self.sdk, [item], {item['name']}, self.transport)
        handler = self.sdk.catalog.find(item['name'])
        schema = handler.registration['parameters']
        self.assertEqual(['shopId', 'tags', 'cursor', 'filter'], [p['name'] for p in schema])
        self.assertEqual('string', schema[1]['metadata']['itemsType'])
        self.assertFalse(schema[2]['required'])
        self.assertEqual('金额下限', schema[3]['children'][1]['children'][0]['description'])
        values = {'shopId': 0, 'tags': ['A', 'B'], 'filter': {'active': False, 'range': {'min': 0.5}}}
        await handler.function(**handler.bind(values))
        self.transport.assert_awaited_once_with(item, '/shops/0/orders', {'tags': ['A', 'B']}, values['filter'])
        for invalid in ({}, {**values, 'shopId': '0'}, {**values, 'tags': [1]},
                        {**values, 'filter': {'active': False, 'range': {'extra': 1}}},
                        {**values, 'filter': {'active': 0}}, {**values, 'filter': {}}):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                handler.bind(invalid)

    def test_mount_requires_host_identity_bridge(self):
        register(self.sdk, [route()], {'orders.list'}, self.transport)
        with self.assertRaisesRegex(ValueError, 'security bridge'):
            self.sdk.mount(FastAPI())

    def invocation_token(self, user, tenant, name='orders.list'):
        def encode(data):
            return base64.urlsafe_b64encode(data).rstrip(b'=')

        claims = {'projectCode': self.options.project_code, 'appKey': self.options.app_key,
                  'capabilityName': name, 'externalUserId': user, 'tenantId': tenant,
                  'exp': int(time.time()) + 120}
        payload = encode(b'{"alg":"HS256"}') + b'.' + encode(json.dumps(claims).encode())
        signature = hmac.digest(self.options.app_secret.encode(), payload, hashlib.sha256)
        return (payload + b'.' + encode(signature)).decode()

    async def test_signed_employee_context_and_host_session_are_isolated_per_call(self):
        sessions = {('north', 'a'): 'fixture-A', ('south', 'b'): 'fixture-B'}
        seen = []

        async def upstream(request):
            seen.append((request.url.path, request.headers['Authorization'], request.headers.get('Cookie')))
            return httpx.Response(200, json={'total': 2, 'internal': 'omit'})

        async def authorize(identity, execute):
            if (identity.capability_name not in allowed
                    or (identity.tenant_id, identity.external_user_id) not in sessions):
                raise PermissionError()
            return await execute()

        async def transport(contract, path, query, body):
            await asyncio.sleep(0)
            identity = current_invocation.get()
            session = sessions[identity.tenant_id, identity.external_user_id]
            response = await backend.request(contract['verb'], path, params=query,
                                             headers={'Authorization': 'Bearer ' + session})
            return str(response.json()['total'])

        self.sdk.security_bridge = authorize
        item = route(path='/orders/{ref}', params=[param('ref', location='path')])
        allowed = register(self.sdk, [item, route('orders.other')], {item['name']}, transport)
        app = FastAPI()
        self.sdk.mount(app)
        async with (
            httpx.AsyncClient(transport=httpx.MockTransport(upstream), base_url='http://business.test') as backend,
            httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url='http://bridge.test') as client,
        ):
            async def invoke(token, args, name='orders.list'):
                return await client.post('/reachai/capabilities/' + name + '/invoke', json=args,
                                         headers={'X-ReachAI-Invocation-Token': token,
                                                  'Authorization': 'caller', 'Cookie': 'caller=yes'})

            valid = self.invocation_token('a', 'north')
            for token in ('', self.invocation_token('', 'north'), self.invocation_token('a', 'north', 'orders.other')):
                self.assertEqual(401, (await invoke(token, {'ref': 'a'})).status_code)
            self.assertEqual(403, (await invoke(self.invocation_token('a', 'south'), {'ref': 'a'})).status_code)
            denied = await invoke(self.invocation_token('a', 'north', 'orders.other'), {}, 'orders.other')
            self.assertEqual(403, denied.status_code)
            for key in ('url', 'headers', 'method', 'Authorization', 'tenantId', 'externalUserId'):
                self.assertEqual(400, (await invoke(valid, {'ref': 'a', key: 'caller'})).status_code)
            self.assertEqual([], seen)
            responses = await asyncio.gather(invoke(valid, {'ref': 'a'}),
                                             invoke(self.invocation_token('b', 'south'), {'ref': 'b'}))
            self.assertEqual([(200, '2'), (200, '2')], [(r.status_code, r.json()) for r in responses])
            self.assertCountEqual([('/orders/a', 'Bearer fixture-A', None), ('/orders/b', 'Bearer fixture-B', None)], seen)
            self.assertIsNone(current_invocation.get())
