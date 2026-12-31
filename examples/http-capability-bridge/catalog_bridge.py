"""Bind a reviewed, trusted HTTP inventory to ReachAI FastAPI SDK business methods.

No runtime URL/method/header overrides. The application supplies the authenticated
HTTP transport, an immutable review set and a result projection.
"""
import inspect
import json
import math
import re
from copy import deepcopy

from pydantic import BaseModel, ConfigDict, TypeAdapter, ValidationError, create_model

SCALAR = {'string': str, 'number': float, 'integer': int, 'boolean': bool}
SAFE_NAME = re.compile(r'[A-Za-z0-9_.-]{1,128}')
PATH = re.compile(r'/(?:[A-Za-z0-9_.-]+|\{[A-Za-z0-9_]+\})(?:/(?:[A-Za-z0-9_.-]+|\{[A-Za-z0-9_]+\}))*/*')
BLOCKED_KEYS = {'_method','authorization','cookie','x-http-method-override','__proto__','constructor','prototype'}
PRIVATE_LABEL = re.compile(r'密码|密钥|令牌|身份证|银行卡|手机号|password|secret|token|cookie|authorization|api.?key|'
                           r'https?://|@|\d{11,}', re.I)


def wire_type(param, model):
    # A display-only inventory can include types the transport cannot encode.
    # Only allows_read decides whether a declaration is executable.
    kind = param['type']
    if kind == 'array':
        item = param.get('items')
        return list[SCALAR.get(item, str) if isinstance(item, str) else str]
    if kind == 'object' and param.get('fields'):
        fields = {}
        for index, field in enumerate(param['fields']):
            key = field['name']
            if not key.isidentifier() or key.startswith('_') or key.lower() in BLOCKED_KEYS or key in fields:
                raise ValueError('invalid or duplicate DTO field')
            annotation = wire_type(field, f'{model}_{index}')
            fields[key] = (annotation, ...) if field.get('required') else (annotation | None, None)
        return create_model(model, __config__=ConfigDict(extra='forbid'), **fields)
    return SCALAR.get(kind, str)


def _encodable(param, location):
    kind = param.get('type')
    if location == 'path':
        return param.get('required') is True and kind in ('string', 'integer')
    if location not in ('body', 'query'):
        return False
    if isinstance(kind, str) and kind in SCALAR:
        return True
    if kind == 'array':
        item = param.get('items')
        return isinstance(item, str) and item in SCALAR
    if kind != 'object' or location != 'body':
        return False
    fields = param.get('fields')
    if not isinstance(fields, (list, tuple)) or not fields:
        return False
    names = set()
    for field in fields:
        key = field.get('name')
        if (not isinstance(key, str) or not key.isidentifier() or key.startswith('_')
                or key.lower() in BLOCKED_KEYS or key in names or not _encodable(field, 'body')):
            return False
        names.add(key)
    return True


def allows_read(route):
    if not (route.get('matched') is True and route.get('eligible') is True and
            route['effect'] == 'READ' and route.get('transport') == 'json' and
            route['verb'] in ('GET','POST')):
        return False
    if not PATH.fullmatch(route['path']) or set(route['path'].split('/')) & {'.','..'}:
        return False
    params = route['params']
    if any(p['name'].lower() in BLOCKED_KEYS or not _encodable(p, p['in']) for p in params):
        return False
    if sum(p['in']=='body' for p in params) > int(route['verb']=='POST'):
        return False
    return set(re.findall(r'\{(\w+)\}',route['path'])) == {p['name'] for p in params if p['in']=='path' and p['required']}


def arguments(route, values):
    path, query, body = route['path'], {}, None
    for index, param in enumerate(route['params']):
        value = values.get(f'arg{index}')
        if value is None:
            if param['required']:
                raise ValueError('missing required field')
            continue
        if hasattr(value,'model_dump'):
            value = value.model_dump(mode='json', exclude_unset=True)
        if param['type']=='array' and param.get('items') not in SCALAR:
            raise ValueError('nested collections require an explicit schema')
        name = param['name']
        if param['in']=='path':
            if not re.fullmatch(r'[A-Za-z0-9_-]+',str(value)):
                raise ValueError('invalid path value')
            path = path.replace('{'+name+'}',str(value))
        elif param['in']=='query':
            if isinstance(value,dict):
                raise ValueError('query object requires an explicit encoding')
            query[name] = value
        elif param['in']=='body':
            body = value
        else:
            raise ValueError('unsupported parameter location')
    if '{' in path or '}' in path:
        raise ValueError('unresolved path')
    return path, query, body


def _result_contract(route):
    """Compile a reviewed response shape, without inferring approval from its presence."""
    if 'resultSchema' not in route:
        if 'resultEncoding' in route:
            raise ValueError('resultEncoding requires a resultSchema')
        return str, None
    encoding = route.get('resultEncoding', 'native')
    if encoding not in ('native', 'json-string') or route.get('transport') != 'json':
        raise ValueError('unsupported response encoding')
    remaining = 256

    def build(node, depth):
        nonlocal remaining
        remaining -= 1
        if remaining < 0 or depth > 6 or not isinstance(node, dict):
            raise ValueError('invalid response shape or depth')
        kind = node.get('type')
        base = {'type', 'description', 'title'}
        for label in ('title', 'description'):
            if label in node:
                value = node[label]
                if (not isinstance(value, str) or not value.strip() or len(value) > 400
                        or not value.isprintable() or PRIVATE_LABEL.search(value)):
                    raise ValueError('expected a short public response label')
        if kind == 'object':
            props = node.get('properties')
            required = node.get('required', [])
            if (set(node) - base - {'properties','required','additionalProperties'}
                    or node.get('additionalProperties', False) is not False
                    or not isinstance(props, dict) or not props
                    or not isinstance(required, list) or any(not isinstance(k, str) or k not in props for k in required)
                    or len(set(required)) != len(required)):
                raise ValueError('invalid response object')
            fields = {}
            model = f'Response_{remaining}'
            for key, value in props.items():
                if (not isinstance(key, str) or not key.isidentifier() or key.startswith('_')
                        or hasattr(BaseModel, key) or key.lower() in BLOCKED_KEYS
                        or PRIVATE_LABEL.search(key)):
                    raise ValueError('unapproved response field')
                child = build(value, depth + 1)
                fields[key] = (child, ...) if key in required else (child | None, None)
            return create_model(model, __config__=ConfigDict(extra='forbid', strict=True, allow_inf_nan=False), **fields)
        if kind == 'array' and not set(node) - base - {'items'}:
            return list[build(node.get('items'), depth + 1)]
        if depth and isinstance(kind, str) and kind in SCALAR and not set(node) - base:
            return SCALAR[kind]
        raise ValueError('unsupported response type or constraint')

    result_type = build(route['resultSchema'], 0)
    adapter = TypeAdapter(result_type)

    def unique(pairs):
        values = dict(pairs)
        if len(values) != len(pairs):
            raise ValueError('duplicate response field')
        return values

    def decode(payload):
        try:
            if encoding == 'json-string':
                if not isinstance(payload, str) or len(payload.encode('utf-8')) > 2 * 1024 * 1024:
                    raise ValueError('invalid JSON text')
                payload = json.loads(payload, object_pairs_hook=unique)
            budget = 10000

            def check(value, depth=0):
                nonlocal budget
                budget -= 1
                if budget < 0 or depth > 6:
                    raise ValueError('response exceeds limits')
                if isinstance(value, dict):
                    for item in value.values():
                        check(item, depth + 1)
                elif isinstance(value, list):
                    for item in value:
                        check(item, depth + 1)
                elif not (value is None or type(value) is bool
                          or type(value) is str and len(value) <= 4096
                          or type(value) is int and value.bit_length() <= 256
                          or type(value) is float and math.isfinite(value)):
                    raise ValueError('unsupported scalar')

            check(payload)
            adapter.validate_python(payload, strict=True)
            # Never turn an omitted field into a default or convert a precise integer to a float.
            return payload
        except (ValueError, TypeError, RecursionError, ValidationError):
            raise ValueError('business response does not match the reviewed schema') from None

    return result_type, decode


def declare(sdk, route, permitted, transport, result_contract=None):
    name = route['name']
    if not SAFE_NAME.fullmatch(name):
        raise ValueError('invalid method name')
    result_type, decode = result_contract or _result_contract(route)
    aliases, signature, hints = {}, [], {'return':result_type}
    for index, param in enumerate(route['params']):
        native = f'arg{index}'
        aliases[native] = param['name']
        typ = wire_type(param, 'Request_'+str(index))
        required = param['required']
        hints[native] = typ if required else typ | None
        signature.append(inspect.Parameter(native, inspect.Parameter.KEYWORD_ONLY,
            annotation=hints[native], default=inspect.Parameter.empty if required else None))
    async def invoke(**values):
        if name not in permitted or not allows_read(route):
            raise PermissionError()
        payload = await transport(deepcopy(route), *arguments(route,values))
        return decode(payload) if decode else payload
    invoke.__signature__ = inspect.Signature(signature,return_annotation=result_type)
    invoke.__annotations__ = hints
    invoke.__qualname__ = name
    description = route['description']
    if name not in permitted:
        # Only an explicitly public, reviewed explanation may leave the host.
        reason = route.get('reviewReason', '')
        if not isinstance(reason, str) or len(reason) > 260 or any(not c.isprintable() for c in reason):
            raise ValueError('expected a short public review reason')
        description = '仅登记，未开放执行。' + (reason.strip().rstrip('。') + '。' if reason.strip() else '') + description
    sdk.capability(name=name,title=route['label'],description=description[:920],
                   side_effect=route['effect'] if route['effect']!='UNKNOWN' else 'WRITE',
                   business_identity_required=True,parameter_names=aliases)(invoke)
    registration = sdk.catalog.find(name).registration

    # The SDK normalizes types (including nullability) and drops descriptive JSON Schema metadata.
    # Restore only the labels explicitly reviewed above. Never copy examples or response data.
    def label_result(target, source):
        for label in ('description', 'title'):
            if label in source:
                target[label] = source[label]
        for field, child in source.get('properties', {}).items():
            label_result(target['properties'][field], child)
        if 'items' in source:
            label_result(target['items'], source['items'])

    if decode:
        label_result(registration['metadata']['resultSchema'], route['resultSchema'])

    def describe(fields, params):
        source = {p['name']:p for p in params}
        for field in fields:
            param = source[field['name']]
            field['description'] = (param.get('description') or '')[:400]
            describe(field.get('children',[]),param.get('fields',[]))
    describe(registration['parameters'],route['params'])


def register(sdk, routes, approvals, transport):
    # The approval check and every invocation must refer to the same reviewed contract.
    routes = tuple(deepcopy(route) for route in routes)
    approvals = frozenset(approvals)
    allowed = frozenset(r['name'] for r in routes if r['name'] in approvals and allows_read(r))
    if not routes or allowed != approvals:
        raise ValueError('incomplete inventory or unsafe read grant')
    contracts = [_result_contract(route) for route in routes]
    for route, contract in zip(routes, contracts):
        declare(sdk, route, allowed, transport, contract)
    return allowed
