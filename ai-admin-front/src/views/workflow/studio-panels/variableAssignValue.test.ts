import { describe, expect, it } from 'vitest'
import { buildAssignmentsFromRows, resolveVariableAssignValue, type VariableAssignRow } from './variableAssignValue'

function row(target: string, overrides: Partial<VariableAssignRow> = {}): VariableAssignRow {
  return {
    target, valueKind: 'number', numberValue: 0, textValue: '', boolValue: false, jsonText: '',
    ...overrides,
  }
}

describe('variableAssignValue', () => {
  it('stores unique sets as a map with native values and separate variable scopes', () => {
    expect(buildAssignmentsFromRows([
      row(' var.n '),
      row('conversation.n', { operator: 'set', valueKind: 'boolean' }),
      row('payload', { valueKind: 'json', jsonText: '{"n":[0,false]}' }),
      row('empty', { valueKind: 'null' }),
    ])).toStrictEqual({
      ok: true,
      assignments: { 'var.n': 0, 'conversation.n': false, payload: { n: [0, false] }, empty: null },
    })
  })

  it('does not discard an invalid edit or replace a missing value with zero', () => {
    for (const bad of [
      row('  '),
      row('n', { operator: 'typo' as VariableAssignRow['operator'] }),
      row('n', { numberValue: undefined }),
      row('n', { valueKind: 'json', jsonText: '' }),
    ]) {
      expect(buildAssignmentsFromRows([row('valid'), bad])).toMatchObject({ ok: false, index: 1 })
    }
  })

  it('retains sequential reads when editing a previously ordered list of sets', () => {
    const rows = [row('n', { numberValue: 2 }), row('result', { valueKind: 'expression', textValue: 'var.n' })]
    expect(buildAssignmentsFromRows(rows, true)).toStrictEqual({
      ok: true,
      operations: [
        { target: 'n', operator: 'set', value: 2 },
        { target: 'result', operator: 'set', value: 'var.n' },
      ],
    })
  })

  it('keeps every mixed operation in order without an assignment projection', () => {
    expect(buildAssignmentsFromRows([
      row('var.n'),
      row('var.n', { operator: 'increment', numberValue: 2 }),
      row('items', { operator: 'append', valueKind: 'json', jsonText: '{"ok":false}' }),
      row('items', { operator: 'clear', valueKind: 'json', jsonText: '{bad' }),
      row('conversation.ready', { operator: 'set', valueKind: 'boolean' }),
    ])).toStrictEqual({
      ok: true,
      operations: [
        { target: 'var.n', operator: 'set', value: 0 },
        { target: 'var.n', operator: 'increment', value: 2 },
        { target: 'items', operator: 'append', value: { ok: false } },
        { target: 'items', operator: 'clear' },
        { target: 'conversation.ready', operator: 'set', value: false },
      ],
    })
  })

  it.each([' var.n ', 'n', '$.var.n'])('preserves repeated sets to var.n and %s', (second) => {
    expect(buildAssignmentsFromRows([row('var.n'), row(second, { numberValue: 2 })])).toStrictEqual({
      ok: true,
      operations: [
        { target: 'var.n', operator: 'set', value: 0 },
        { target: second.trim(), operator: 'set', value: 2 },
      ],
    })
  })

  it('rejects invalid JSON instead of degrading to string', () => {
    const result = resolveVariableAssignValue({
      target: 'var.payload',
      valueKind: 'json',
      textValue: '',
      numberValue: undefined,
      boolValue: false,
      jsonText: '{bad',
    })
    expect(result.ok).toBe(false)
    if (!result.ok) {
      expect(result.error).toContain('JSON')
    }
  })

  it('blocks assignment sync when any row has invalid JSON', () => {
    const built = buildAssignmentsFromRows([
      {
        target: 'var.ok',
        valueKind: 'number',
        textValue: '',
        numberValue: 1,
        boolValue: false,
        jsonText: '',
      },
      {
        target: 'var.bad',
        valueKind: 'json',
        textValue: '',
        numberValue: undefined,
        boolValue: false,
        jsonText: '[1,]',
      },
    ])
    expect(built.ok).toBe(false)
    if (!built.ok) {
      expect(built.index).toBe(1)
    }
  })

  it('parses valid JSON object/array', () => {
    const objectResult = resolveVariableAssignValue({
      target: 'var.obj',
      valueKind: 'json',
      textValue: '',
      numberValue: undefined,
      boolValue: false,
      jsonText: '{"a":1}',
    })
    expect(objectResult).toEqual({ ok: true, value: { a: 1 } })
  })
})
