"""Offline hints and versioned preview for a selected module. Never uploads or invokes anything."""
import argparse
import hashlib
import json
import re
import sys
from pathlib import Path


PRIVATE = re.compile(r'password|passcode|secret|token|credential|cookie|authorization|api.?key|'
                     r'密码|口令|密钥|身份证|手机号|银行卡|令牌|https?://|@|\d{11,}', re.I)
NAME = re.compile(r'[a-zA-Z_][a-zA-Z_0-9]{0,63}')
LABEL = re.compile(r"[\w \u3400-\u9fff.%（）()/·\-]{1,100}")
ACCESSOR = re.compile(r'''(?<![\w:.-])(?:dataIndex|field|prop|accessorKey|key)\s*[:=]\s*["']([a-zA-Z_]\w*)["']''')
HEADER = re.compile(r'''(?<![\w:.-])(?:label|title|headerName)\s*[:=]\s*["']([^'"\n]+)["']''')
SLOT = re.compile(r'<([\w-]*table-column)\b([^<>]{0,800})(?<!/)>(.{0,2000}?)</\1\s*>', re.S)
ROW_VALUE = re.compile(r'\{\{\s*(?:\w+\.)?(?:row|record|item)\.([a-zA-Z_]\w*)\s*\}\}')
ANNOTATION = re.compile(
    r'@(?:ApiModelProperty|Schema|JsonPropertyDescription)\s*\(\s*(?:(?:value|description|title)\s*=\s*)?'
    r'"([^"\n]{1,100})"[^)]{0,400}\)\s*(?:@\w+(?:\([^)]{0,300}\))?\s*)*'
    r'(?:(?:private|public|protected|final)\s+)*[\w.<>,?\[\] ]{1,120}\s+(\w+)\s*[,;)=]')
TABLE_ITEM = re.compile(r'<[A-Za-z][^<>]{0,800}>|\{[^{}]{0,800}\}')
MAPPING = re.compile(r'''(?:^|[,{])\s*["']?([\w\u3400-\u9fff（）.%]{1,80})["']?\s*:\s*(\{[^{}]{1,400}\})''', re.M)


def public(text):
    return isinstance(text, str) and LABEL.fullmatch(text) and not PRIVATE.search(text)


def scan(root, files):
    """Extract only labels and line locators. A matching leaf name is never a binding."""
    root = Path(root).resolve(strict=True)
    candidates = []
    for file in dict.fromkeys(files):
        path = (root / file).resolve(strict=True)
        relative = path.relative_to(root).as_posix()
        if (path.suffix.lower() not in {'.vue','.jsx','.tsx','.js','.ts','.html','.java','.kt'}
                or not path.is_file() or path.stat().st_size > 2_000_000 or PRIVATE.search(relative)):
            raise ValueError('select only source files inside the module')
        text = path.read_text(encoding='utf-8-sig')
        revision = hashlib.sha256(text.encode()).hexdigest()
        seen = set()

        def record(role, title, field, offset):
            if not public(title) or not NAME.fullmatch(field) or PRIVATE.search(field):
                return
            identity = (offset, role, title, field)
            if identity not in seen:
                candidates.append(dict(kind=role, label=title, leaf=field, sourceRevision=revision,
                                       evidence=[dict(path=relative, lines=[1 + text.count('\n', 0, offset)])]))
                seen.add(identity)

        if path.suffix.lower() in {'.java','.kt'}:
            for match in ANNOTATION.finditer(text):
                record('FIELD', *match.groups(), match.start())
        else:
            for match in TABLE_ITEM.finditer(text):
                header, accessor = HEADER.search(match[0]), ACCESSOR.search(match[0])
                if header and accessor:
                    record('DISPLAY', header[1], accessor[1], match.start())
            # A visible label and one untransformed row value. Editable controls,
            # multiple values, formatter calls and dynamically bound labels stay unpaired.
            for match in SLOT.finditer(text):
                header = HEADER.search(match[2])
                values = ROW_VALUE.findall(match[3])
                if (header and not ACCESSOR.search(match[2]) and len(values) == 1
                        and match[3].count('{{') == 1 and 'v-model' not in match[3]
                        and 'table-column' not in match[3]):
                    record('DISPLAY', header[1], values[0], match.start())
            for match in MAPPING.finditer(text):
                accessor = ACCESSOR.search(match[2])
                if accessor and not HEADER.search(match[2]):
                    record('DISPLAY', match[1], accessor[1], match.start(1))
    return candidates


def pair_candidates(candidates):
    """Join public labels and identifiers for review. No source can attest itself."""
    by_leaf = {}
    for item in candidates:
        if item['kind'] == 'FIELD':
            by_leaf.setdefault(item['leaf'], []).append(item)
    result = []
    for item in candidates:
        if item['kind'] != 'DISPLAY':
            continue
        fields = by_leaf.get(item['leaf'], [])
        state = ('UNMATCHED' if not fields else 'AMBIGUOUS' if len(fields) > 1 else
                 'CANDIDATE' if fields[0]['label'].strip() == item['label'].strip() else 'LABEL_CONFLICT')
        result.append(dict(display=item, review=state, fieldCount=len(fields), fields=fields[:5]))
    return result


def leaves(schema, path='', depth=0):
    """Traverse the normalized response schema, ignoring examples, code and dynamic keys."""
    if (not isinstance(schema, dict) or depth > 6
            or any(k in schema for k in ('$ref', 'oneOf', 'allOf', 'anyOf', 'not', 'if'))
            or any(schema.get(k) for k in ('writeOnly', 'x-sensitive', 'sensitive'))
            or PRIVATE.search(str(schema.get('format', '')))):
        return
    kind = schema.get('type')
    if isinstance(kind, list):
        choices = [x for x in kind if x != 'null']
        kind = choices[0] if len(choices) == 1 else None
    if kind == 'object':
        for key, child in schema.get('properties', {}).items():
            if NAME.fullmatch(key) and not PRIVATE.search(key) and key not in ('constructor','prototype','__proto__'):
                yield from leaves(child, (path + '.' if path else '') + key, depth + 1)
    elif kind == 'array' and path and not path.endswith('[]'):
        yield from leaves(schema.get('items'), path + '[]', depth)
    elif path and kind in ('integer','number','boolean','string'):
        label = schema.get('description') or schema.get('title')
        yield path, kind, label if public(label) else None


def indexed(rows, field):
    result = {}
    for row in rows:
        key = row[field]
        if not key or key in result:
            raise ValueError('duplicate or empty ' + field)
        result[key] = row
    return result


def comparable(item, key):
    if key == 'bindings':
        return [{k: v for k, v in row.items() if k not in ('basisHash','contractHash','assetKind')}
                for row in item.get(key, [])]
    return item.get(key)


def preview(doc):
    """Prepare one optimistic, additive preview. Never re-attest old metric paths implicitly."""
    before = doc['current']
    if (before['projectCode'] != doc['projectCode'] or type(before['revision']) is not int
            or type(before.get('projectId')) is not int or before['projectId'] <= 0
            or before.get('projectId') != doc.get('projectId')
            or before['revision'] < 0 or before.get('complete') is not True
            or type(before.get('cardCount')) is not int or before['cardCount'] != len(before['cards'])
            or before.get('displayCoverage', {}).get('total') != len(before['displayItems'])):
        raise ValueError('use one complete same-project, same-revision snapshot')
    for card in before['cards']:
        if (type(card.get('revision')) is not int or card['revision'] < 1
                or type(card.get('humanLocked')) is not bool
                or card.get('assetKind') not in ('HTTP_API','BUSINESS_METHOD')):
            raise ValueError('read full cards, not a directory projection')
    prior = indexed(before['cards'], 'qualifiedName')
    previous = indexed(before['displayItems'], 'key')
    operations = indexed(doc['operations'], 'qualifiedName')
    selected = indexed(doc.get('displayItems', []), 'key')
    terms = indexed(before['glossary'], 'key')
    cards, items, issues = [], [], []
    argument = dict(projectCode=doc['projectCode'], expectedRevision=before['revision'], preview=True)
    for name, op in operations.items():
        old = prior.get(name, {})
        if old.get('humanLocked') or op.get('readOnly') is not True or not op.get('evidence'):
            issues.append([name, 'LOCKED_OR_UNREVIEWED'])
            continue
        if old and old['assetKind'] != op['assetKind']:
            raise ValueError('asset kind changed')
        fields = indexed(old.get('fieldSemantics', []), 'path')
        additions = []
        # A legacy text result may identify a candidate label from local DTOs, never a verified path.
        contract = dict((p, (k,l)) for p,k,l in leaves(op.get('resultSchema')))
        hints = op.get('sourceLabels', {})
        if not contract:
            issues.append([name, 'RESPONSE_SCHEMA_REQUIRED'])
            continue
        for path, (kind, label) in contract.items():
            hint = hints.get(path)
            if label and hint and label != hint:
                issues.append([name, path, 'LABEL_CONFLICT'])
                continue
            label = hint or label
            if not public(label):
                continue
            if path in fields:
                if fields[path].get('label') != label:
                    issues.append([name, path, 'KEEP_REVIEWED_FIELD'])
                continue
            additions.append(dict(path=path, label=label, evidence=op['evidence']))
        if not additions:
            continue
        if len(fields) + len(additions) > 200 or old.get('ioContractHash') or any('termKey' in f for f in fields.values()):
            issues.append([name, 'REVIEW_WHOLE_CARD', additions])
            continue
        cards.append(dict(qualifiedName=name, assetKind=op['assetKind'], fieldSemantics=list(fields.values()) + additions))
    for key, row in selected.items():
        old = previous.get(key, {})
        if old.get('humanLocked'):
            issues.append([key, 'LOCKED'])
            continue
        if (any(k in row for k in ('deleted','verified','executable','humanLocked','statusReason'))
                or any('contractHash' in b or 'basisHash' in b for b in row.get('bindings', []))):
            raise ValueError('deletion, approval and execution status are outside the additive preview')
        if old and old.get('status') in ('STALE','CONFLICT','MAPPED') and row.get('status') != old.get('status'):
            issues.append([key, 'REVIEW_STATUS_CHANGE'])
            continue
        if row.get('termKey') and terms.get(row['termKey'], {}).get('category') != 'METRIC':
            issues.append([key, 'REVIEW_METRIC_TERM'])
            continue
        if row['status'] == 'MAPPED':
            bindings = row.get('bindings', [])
            binding = bindings[0] if len(bindings) == 1 else {}
            op = operations.get(binding.get('qualifiedName'), {})
            meta = prior.get(binding.get('qualifiedName'), {})
            exact = [f for f in meta.get('fieldSemantics', []) if f.get('path') == binding.get('path')
                     and f.get('termKey') and f.get('termKey') == row.get('termKey')]
            numeric = any(p == binding.get('path') and k in ('number','integer') for p,k,_ in leaves(op.get('resultSchema')))
            if (not numeric or len(exact) != 1 or op.get('readOnly') is not True or not op.get('evidence')
                    or not row.get('sourceRevision') or not row.get('evidence') or row.get('transform','IDENTITY') != 'IDENTITY'
                    or row.get('formula') or not (row.get('pageKey') or row.get('routePath')) or not row.get('component')):
                issues.append([key, 'EXACT_BINDING_REQUIRED'])
                if old.get('status') == 'MAPPED':
                    continue
                row = dict(row, status='PENDING')
        if any(comparable(old, k) != comparable(row, k) for k in row):
            items.append(row)
    if max(len(cards), len(items)) > 150:
        raise ValueError('split into batches of up to 150 and re-read after each change')
    if cards:
        argument['cards'] = cards
    if items:
        argument['displayItems'] = items
    return dict(issues=issues, arguments=argument if items or cards else None)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='action', required=True)
    hints = commands.add_parser('scan')
    hints.add_argument('root')
    hints.add_argument('files', nargs='+')
    hints.add_argument('--pairs', action='store_true', help='list displays with field candidates for review')
    plan = commands.add_parser('preview')
    plan.add_argument('manifest', type=Path)
    args = parser.parse_args()
    if args.action == 'scan':
        result = scan(args.root, args.files)
        if args.pairs:
            result = pair_candidates(result)
    else:
        result = preview(json.loads(args.manifest.read_text(encoding='utf-8-sig')))
    sys.stdout.buffer.write((json.dumps(result, ensure_ascii=False, allow_nan=False, indent=2) + '\n').encode())


if __name__ == '__main__':
    main()
