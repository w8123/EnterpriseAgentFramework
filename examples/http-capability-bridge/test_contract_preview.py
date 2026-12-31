"""Use the real SDK binder and in-process callback endpoint with synthetic inputs only."""
import base64
import hmac
import json
import time
import unittest
from copy import deepcopy
from unittest.mock import AsyncMock, Mock

import httpx
from fastapi import FastAPI
from reachai_fastapi import ReachAI

from catalog_bridge import register
from contract_preview import OfflinePreviewSDK, register_previews


def field(name, kind, required=True, **attributes):
    return dict(name=name, type=kind, required=required, **attributes)


def operation(name='records.save', **changes):
    return dict({
        'name': name, 'label': '保存记录', 'description': '提交一条记录',
        'effect': 'WRITE', 'verb': 'POST', 'matched': True, 'eligible': False,
        'path': '/records', 'transport': 'json',
        'params': [dict(field('id', 'integer'), **{'in': 'query'})],
    }, **changes)


class ContractPreviewTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sdk = OfflinePreviewSDK()
        self.options = self.sdk.options
        self.addAsyncCleanup(self.sdk.registry.http.aclose)
        self.observe = Mock()

    async def test_fixture_rejects_ordinary_sdk_and_cannot_sync(self):
        live = ReachAI(self.options, http_client=self.sdk.registry.http)
        with self.assertRaisesRegex(ValueError, "OfflinePreviewSDK"):
            register_previews(live, [operation()], ["records.save"])
        self.assertFalse(live.catalog.configured)
        self.declare(operation())
        with self.assertRaisesRegex(AssertionError, "must not contact"):
            await self.sdk.registry.sync()

    def declare(self, record):
        names = register_previews(self.sdk, [record], [record['name']], observer=self.observe)
        self.assertEqual(frozenset({'preview.' + record['name']}), names)
        return self.sdk.catalog.find(next(iter(names)))

    async def check(self, handler, values):
        response = json.loads(await handler.function(**handler.bind(values)))
        self.assertEqual('PLAN_ONLY', response['mode'])
        self.assertIs(False, response['executed'])
        self.assertIs(False, response['submitted'])
        return response

    def test_only_explicit_names_are_declared_and_ambiguous_names_are_rejected(self):
        first, other = operation(), operation('records.view')
        self.assertEqual(frozenset(), register_previews(self.sdk, [first], []))
        self.assertFalse(self.sdk.catalog.configured)
        for rows, selected in (([first], ['missing']), ([first, operation('RECORDS.SAVE')], [first['name']]),
                               ([first, operation('preview.records.save')], [first['name']]),
                               ([operation('bad/name')], ['bad/name'])):
            with self.subTest(selected=selected), self.assertRaises(ValueError):
                register_previews(self.sdk, rows, selected)
            self.assertFalse(self.sdk.catalog.configured)
        selected = [first['name']]
        registered = register_previews(self.sdk, iter([first, other]), selected)
        selected.append(other['name'])
        self.assertEqual(frozenset({'preview.records.save'}), registered)
        self.assertIsNone(self.sdk.catalog.find('records.save'))
        self.assertIsNone(self.sdk.catalog.find('preview.records.view'))

    async def test_nested_array_of_dtos_preserves_aliases_and_rejects_extra_or_missing_fields(self):
        details = [field('item-code', 'string', description='单项编码'),
                   field('flags', 'array', items='boolean'),
                   field('options', 'object', fields=[field('quantity', 'integer'),
                                                     field('price', 'number', False)])]
        record = operation(params=[field('rows', 'array', items='object', fields=details),
                                   field('page.size', 'integer', False)])
        handler = self.declare(record)
        record['params'][0]['fields'].clear()
        schema = handler.registration['parameters'][0]
        self.assertEqual('object', schema['metadata']['itemsType'])
        self.assertEqual('单项编码', schema['children'][0]['description'])
        self.assertFalse(schema['children'][2]['children'][1]['required'])
        data = {'item-code': 'sample-A', 'flags': [True, False], 'options': {'quantity': 0}}
        valid = {'rows': [data], 'page.size': 2}
        result = await self.check(handler, valid)
        self.observe.assert_called_once_with('preview.records.save', valid)
        self.assertCountEqual(['rows', 'page.size'], result['supplied'])
        self.assertNotIn('sample-A', json.dumps(result))
        for bad in ({}, {'rows': data}, {'rows': [{}]}, {'rows': [data, {'unknown': 1}]},
                    {'rows': [{**data, 'flags': [1]}]}, {'rows': [{**data, 'options': {'quantity': '1'}}]},
                    {'rows': [{**data, 'options': {'quantity': 1, 'extra': True}}]},
                    {'rows': [data], 'page.size': True}, {'rows': [data], 'arg1': 2}):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                handler.bind(bad)
        self.assertEqual(1, self.observe.call_count)

    async def test_unmatched_has_no_claim_of_execution_or_inferred_result(self):
        handler = self.declare(operation(matched=False, params=[], effect='UNKNOWN'))
        result = await self.check(handler, {})
        self.assertIs(False, result['matched'])
        self.assertEqual('UNKNOWN', result['sourceEffect'])
        self.assertEqual([], result['supplied'])
        self.assertIn('未匹配', result['message'])
        self.assertNotIn('result', result)
        with self.assertRaises(ValueError):
            handler.bind({'guessedId': 1})

    async def test_private_headers_and_nested_credentials_are_not_model_arguments(self):
        params = [{'in': 'header', **field('x-custom', 'string')}, field('Authorization', 'string'),
                  field('apiKey', 'string'), field('detail', 'object', fields=[
                      field('id', 'integer'), field('accessToken', 'string'), field('password', 'string')])]
        handler = self.declare(operation(params=params))
        schema = handler.registration['parameters']
        self.assertEqual(['detail'], [p['name'] for p in schema])
        self.assertEqual(['id'], [p['name'] for p in schema[0]['children']])
        await self.check(handler, {'detail': {'id': 5}})
        for bad in ({'detail': {'id': 5, 'accessToken': 'ignored'}},
                    {'detail': {'id': 5}, 'x-custom': 'ignored'}):
            with self.assertRaises(ValueError):
                handler.bind(bad)

    async def test_file_and_incomplete_structures_are_descriptions_only(self):
        upload = self.declare(operation('records.import', transport='multipart',
                                        params=[field('file', 'binary'), field('extras', 'object')]))
        file_param, extras = upload.registration['parameters']
        self.assertEqual(('string', 'string'), (file_param['type'], extras['type']))
        self.assertIn('附件', file_param['description'])
        self.assertIn('结构', extras['description'])
        result = await self.check(upload, {'file': '待提供的表格', 'extras': '说明隐含条件'})
        self.assertNotIn('待提供的表格', json.dumps(result, ensure_ascii=False))
        self.assertIn('附件', result['message'])
        with self.assertRaises(ValueError):
            upload.bind({'file': '示例附件', 'extras': {'undeclared': 'value'}})
        download = self.declare(operation('records.export', transport='download', params=[]))
        self.assertIn('不会返回文件', (await self.check(download, {}))['message'])

    def test_rejects_unknown_fields_nonfinite_numbers_duplicate_names_and_deep_inputs(self):
        nested = field('quantity', 'number')
        for _ in range(14):
            nested = field('nested', 'object', fields=[nested])
        for params in ([nested], [field('dup', 'integer')] * 2, [field('bad/name', 'string')]):
            with self.assertRaises(ValueError):
                self.declare(operation(params=params))
        handler = self.declare(operation(params=[field('quantity', 'number')]))
        for invalid in (float('nan'), float('inf'), -float('inf'), '1', False):
            with self.assertRaises(ValueError):
                handler.bind({'quantity': invalid})
        self.observe.assert_not_called()

    def token(self, name):
        def b64(data):
            return base64.urlsafe_b64encode(data).rstrip(b'=')
        claims = dict(projectCode=self.options.project_code, appKey=self.options.app_key,
                      externalUserId='fixture-user', capabilityName=name, exp=int(time.time()) + 120)
        payload = b64(b'{"alg":"HS256"}') + b'.' + b64(json.dumps(claims).encode())
        return (payload + b'.' + b64(hmac.digest(self.options.app_secret.encode(), payload, 'sha256'))).decode()

    async def test_signed_preview_cannot_dispatch_live_method_or_change_a_write_grant(self):
        transport = AsyncMock(return_value='unexpected')
        write = operation()
        read = operation('records.view', effect='READ', verb='GET', eligible=True)
        original_grants = register(self.sdk, [write, read], {read['name']}, transport)
        before = deepcopy(self.sdk.catalog.registrations())
        preview_grants = register_previews(self.sdk, [write, read], [write['name'], read['name']])
        self.assertEqual(before, self.sdk.catalog.registrations()[:2])
        self.assertEqual('WRITE', self.sdk.catalog.find(write['name']).registration['sideEffect'])
        self.assertEqual(frozenset({'records.view'}), original_grants)
        self.assertTrue(original_grants.isdisjoint(preview_grants))

        async def authorize(identity, execute):
            if identity.capability_name not in preview_grants:
                raise PermissionError()
            return await execute()

        self.sdk.security_bridge = authorize
        app = FastAPI()
        self.sdk.mount(app)
        async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url='http://bridge.test') as host:
            async def invoke(name, token, value=1):
                return await host.post('/reachai/capabilities/' + name + '/invoke', json={'id': value},
                                       headers={'X-ReachAI-Invocation-Token': token})

            for source in (write, read):
                name = 'preview.' + source['name']
                preview = self.sdk.catalog.find(name)
                self.assertEqual('READ', preview.registration['sideEffect'])
                self.assertTrue(preview.business_identity_required)
                token = self.token(name)
                self.assertEqual(401, (await invoke(name, '')).status_code)
                self.assertEqual(400, (await invoke(name, token, '1')).status_code)
                answer = await invoke(name, token)
                self.assertEqual(200, answer.status_code)
                result = json.loads(answer.json())
                self.assertEqual(source['effect'], result['sourceEffect'])
                self.assertEqual(source['verb'], result['sourceMethod'])
                self.assertFalse(result['executed'] or result['submitted'])
                self.assertEqual(401, (await invoke(source['name'], token)).status_code)
                self.assertEqual(403, (await invoke(source['name'], self.token(source['name']))).status_code)
        transport.assert_not_awaited()
