"""Join a versioned inventory with independent, redacted acceptance evidence. Offline only."""
import argparse
import json
import math
import re
import sys
from decimal import Decimal
from pathlib import Path


IDENTITY = ('projectCode', 'projectId', 'revision', 'assistant', 'agentVersion', 'subject',
            'environment', 'batch', 'scope', 'mode')
PIN = ('qualifiedName', 'path', 'contractHash', 'basisHash')


def require(condition, field):
    if not condition:
        raise ValueError('invalid or missing ' + field)


def valid_digest(value):
    return isinstance(value, str) and bool(re.fullmatch('[a-f0-9]{64}', value))


def same_run(row, identity):
    return all(type(row.get(k)) is type(v) and row[k] == v for k, v in identity.items())


def matches_pin(row, binding):
    return all(row.get(k) == binding.get(k) and row.get(k) for k in PIN) and (
        row.get('usageKey') == binding.get('usageKey'))


def equal_result(entry, binding, item, mode):
    """One evidence record per scenario. Compare already normalised, independent observations."""
    if (not matches_pin(entry, binding) or entry.get('complete') is not True
            or entry.get('readOnly') is not True or entry.get('status') != 'SUCCESS'
            or any(not isinstance(entry.get(k), str) or not entry[k].strip() for k in ('trace','pageEvidence'))
            or entry['pageEvidence'] == entry['trace']
            or entry.get('purpose') != item['purpose'] or entry.get('displayKey') != item['key']
            or entry.get('sourceRevision') != item.get('sourceRevision') or not item.get('sourceRevision')
            or (mode == 'LIVE' and entry.get('realRead') is not True)):
        return False
    expected, actual = entry['page'], entry['receipt']
    if not isinstance(expected, dict) or not isinstance(actual, dict):
        return False
    # Digests cover full filters, explicit time range, scope, aggregation and the business snapshot.
    for key in ('conditionsDigest', 'snapshotDigest'):
        if not valid_digest(expected.get(key)) or expected[key] != actual.get(key):
            return False
    return (valid_digest(expected.get('valueDigest')) and expected['valueDigest'] == actual.get('valueDigest')
            and isinstance(expected.get('unit'), str) and bool(expected['unit'].strip())
            and expected['unit'] == actual.get('unit')
            and (not item.get('unit') or expected['unit'] == item['unit']))


def coverage(inventory, sample):
    identity = {key: sample[key] for key in IDENTITY}
    require(identity['mode'] in ('LIVE', 'FIXTURE'), 'mode')
    for key in ('projectId', 'revision', 'agentVersion'):
        require(type(identity[key]) is int and identity[key] >= (0 if key == 'revision' else 1), key)
    for key in ('projectCode', 'assistant', 'environment', 'subject', 'scope', 'batch'):
        value = identity[key]
        if key == 'scope' and value == '~unassigned':
            continue
        require(isinstance(value, str) and (key == 'batch' or bool(value))
                and re.fullmatch(r'[\w.:-]{0,120}', value), key)
    require(re.fullmatch(r'anon-[A-Za-z0-9_-]{1,48}', identity['subject']), 'pseudonymous subject')
    require(same_run(inventory, {k: identity[k] for k in ('projectId','projectCode','revision')}), 'inventory revision')
    rows = inventory['displayItems']
    total = inventory['displayCoverage']['total']
    require(type(total) is int and len(rows) == total and len({row['key'] for row in rows}) == len(rows),
            'complete inventory')
    require(sample.get('completeGrants') is True, 'complete grant snapshot')
    results = {}
    for entry in sample['grants']:
        require(same_run(entry, identity), 'grant scope')
        key = entry['displayKey']
        require(key not in results, 'duplicate grant')
        results[key] = entry
    observations = {}
    seen = set()
    for entry in sample['checks']:
        require(same_run(entry, identity), 'observation scope')
        mark = entry['displayKey'], entry['scenario']
        require(entry['scenario'] and mark not in seen, 'duplicate scenario')
        seen.add(mark)
        observations.setdefault(entry['displayKey'], []).append(entry)
    report = []
    for item in rows:
        key = item['key']
        if ((identity['scope'] != 'all' and (item.get('module') or '~unassigned') != identity['scope'])
                or item.get('batch', '') != identity['batch']):
            continue
        grant = results.pop(key, None)
        checks = observations.pop(key, [])
        bindings = item.get('bindings', [])
        binding = bindings[0] if len(bindings) == 1 else {}
        executable = bool(item['status'] == 'MAPPED' and item.get('transform','IDENTITY') == 'IDENTITY'
                          and 'formula' not in item and isinstance(item.get('evidence'), list) and item['evidence']
                          and all(isinstance(item.get(k), str) and item[k].strip() for k in ('termKey', 'sourceRevision'))
                          and grant and valid_digest(binding.get('contractHash')) and valid_digest(binding.get('basisHash'))
                          and matches_pin(grant, binding) and grant.get('allowed') is True
                          and grant.get('readOnly') is True and grant.get('sourceReady') is True)
        verified = bool(executable and checks and all(equal_result(entry, binding, item, identity['mode'])
                                                     for entry in checks))
        report.append(dict(key=key, executable=executable, verified=verified, checks=len(checks)))
    require(report and not results and not observations, 'extra records or empty scope')
    return dict(schema='reachai.display-check.v1', **identity, items=report)


def summarize(rows):
    """Keep abstentions separate from answered questions. Never merge fixture and live attempts."""
    require(isinstance(rows, list) and rows and rows[0]['mode'] in ('LIVE', 'FIXTURE')
            and all(r['mode'] == rows[0]['mode'] for r in rows), 'run mode')
    for r in rows:
        require(isinstance(r['case'],str) and re.fullmatch(r'[\w.:-]{1,96}', r['case']), 'case')
        require(r['expected'] in ('ANSWER','CLARIFY','ABSTAIN','DENIED','EMPTY')
                and r['outcome'] in ('ANSWER','CLARIFY','ABSTAIN','DENIED','EMPTY','ERROR')
                and type(r['checked']) is bool, 'outcome')
        if r['expected'] == 'ANSWER':
            require(isinstance(r['source'],str) and r['source'] and isinstance(r['candidates'],list)
                    and all(isinstance(v,str) for v in r['candidates']), 'candidates')
        if r['mode'] == 'LIVE':
            require(valid_digest(r.get('runScopeDigest')) and r['runScopeDigest'] == rows[0]['runScopeDigest'],
                    'same run scope')
    require(len({r['case'] for r in rows}) == len(rows), 'unique case ids')
    elapsed = sorted(r['elapsedMs'] for r in rows)
    require(all(type(t) in (int,float) and math.isfinite(t) and t >= 0 for t in elapsed), 'elapsedMs')
    positives = [r for r in rows if r['expected'] == 'ANSWER']
    negatives = [r for r in rows if r['expected'] != 'ANSWER']
    def count_correct(attempts):
        return sum(r['expected'] == r['outcome'] and r['checked'] is True for r in attempts)
    def usage(field):
        if any(r.get(field) is None for r in rows):
            return None
        nums = [Decimal(str(r[field])) for r in rows]
        require(all(n.is_finite() and n >= 0 for n in nums), field)
        return str(sum(nums))
    return dict(mode=rows[0]['mode'], cases=len(rows), answerable=len(positives),
                top3=sum(bool(r['source']) and r['source'] in r['candidates'][:3] for r in positives),
                correctAnswers=count_correct(positives), nonAnswerable=len(negatives),
                correctNonAnswers=count_correct(negatives), incorrectAbstentions=sum(r['outcome']!='ANSWER' for r in positives),
                medianMs=(elapsed[(len(rows)-1)//2]+elapsed[len(rows)//2])/2,
                p95Ms=elapsed[math.ceil(len(elapsed)*.95)-1], calls=usage('calls'),
                tokens=usage('tokens'), cost=usage('cost'))


def compare(before, after):
    """Compare two controlled runs without echoing questions, tool data or identities."""
    summaries = dict(before=summarize(before), after=summarize(after))
    require(before[0]['mode'] == after[0]['mode'], 'comparison mode')
    prior = {r['case']: r for r in before}
    require(prior.keys() == {r['case'] for r in after}, 'same cases')
    changes = []
    for new in after:
        old = prior[new['case']]
        require(all(old.get(k) == new.get(k) for k in ('runScopeDigest','source','expected')), 'comparison scope')
        def outcome(row):
            return dict(outcome=row['outcome'], correct=row['checked'] and row['expected'] == row['outcome'],
                        top3=(row['source'] in row['candidates'][:3]) if row['expected'] == 'ANSWER' else None,
                        elapsedMs=row['elapsedMs'], calls=row.get('calls'), tokens=row.get('tokens'), cost=row.get('cost'))
        changes.append(dict(case=new['case'], expected=new['expected'], before=outcome(old), after=outcome(new)))
    return dict(**summaries, cases=changes)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('evidence', type=Path)
    group = parser.add_mutually_exclusive_group()
    group.add_argument('--inventory', type=Path, help='full overview, omit to summarize a QA run')
    group.add_argument('--before', type=Path, help='prior QA run with the same cases and scope')
    args = parser.parse_args()
    data = json.loads(args.evidence.read_text(encoding='utf-8-sig'))
    if args.inventory:
        result = coverage(json.loads(args.inventory.read_text(encoding='utf-8-sig')), data)
    elif args.before:
        result = compare(json.loads(args.before.read_text(encoding='utf-8-sig')), data)
    else:
        result = summarize(data)
    sys.stdout.buffer.write((json.dumps(result, ensure_ascii=False, indent=2) + '\n').encode())


if __name__ == '__main__':
    main()
