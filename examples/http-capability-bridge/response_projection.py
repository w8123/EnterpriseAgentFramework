"""Project a JSON tree with an explicit scalar allowlist and shared traversal limits."""
import math
import re


_FIELD = re.compile(r'[A-Za-z][A-Za-z0-9_-]{0,127}')
_RESERVED = {'constructor', 'prototype', 'authorization', 'cookie', 'set-cookie',
             'password', 'secret', 'token', 'x-http-method-override'}


def project_tree(value, policy):
    """Return a fresh projected list. Roots count as level one. Reject invalid input atomically."""
    if not isinstance(policy, dict) or set(policy) != {'fields', 'children', 'maxDepth', 'maxNodes'}:
        raise ValueError('invalid tree policy')
    fields, children = policy['fields'], policy['children']
    max_depth, max_nodes = policy['maxDepth'], policy['maxNodes']
    if (not isinstance(fields, list) or not 1 <= len(fields) <= 128
            or type(max_depth) is not int or not 1 <= max_depth <= 16
            or type(max_nodes) is not int or not 1 <= max_nodes <= 10_000):
        raise ValueError('invalid tree limits')
    seen = set()
    for key in [*fields, children]:
        if not isinstance(key, str) or not _FIELD.fullmatch(key) or key.lower() in _RESERVED | seen:
            raise ValueError('invalid or duplicate projection field')
        seen.add(key.lower())

    remaining = max_nodes

    def project(rows, depth):
        nonlocal remaining
        if not isinstance(rows, list):
            raise ValueError('tree must contain lists of objects')
        if len(rows) > remaining or (rows and depth > max_depth):
            raise ValueError('tree exceeds policy limits')
        remaining -= len(rows)
        result = []
        for row in rows:
            if not isinstance(row, dict):
                raise ValueError('tree nodes must be objects')
            item = {}
            for key in fields:
                if key not in row:
                    continue
                scalar = row[key]
                if not (scalar is None or type(scalar) is bool
                        or type(scalar) is int and scalar.bit_length() <= 256
                        or type(scalar) is float and math.isfinite(scalar)
                        or type(scalar) is str and len(scalar) <= 4096):
                    raise ValueError('invalid or oversized projected scalar')
                item[key] = scalar
            if children in row:
                nested = row[children]
                item[children] = None if nested is None else project(nested, depth + 1)
            result.append(item)
        return result

    return project(value, 1)
