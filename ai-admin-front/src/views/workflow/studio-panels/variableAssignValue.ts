import type { VariableAssignOperation, VariableAssignOperator } from '@/types/studio'

export type VariableAssignValueKind = 'expression' | 'number' | 'boolean' | 'json' | 'null'

export type VariableAssignRow = {
  target: string
  operator?: VariableAssignOperator
  valueKind: VariableAssignValueKind
  textValue: string
  numberValue: number | undefined
  boolValue: boolean
  jsonText: string
}

export const VARIABLE_ASSIGN_OPERATORS: Array<{ value: VariableAssignOperator; label: string }> = [
  { value: 'set', label: '覆盖' },
  { value: 'append', label: '追加元素' },
  { value: 'extend', label: '合并列表' },
  { value: 'clear', label: '清空' },
  { value: 'increment', label: '加 (+)' },
  { value: 'decrement', label: '减 (-)' },
  { value: 'multiply', label: '乘 (×)' },
  { value: 'divide', label: '除 (÷)' },
]

export type VariableAssignResolveResult =
  | { ok: true; value: unknown }
  | { ok: false; error: string }

export function resolveVariableAssignValue(row: VariableAssignRow): VariableAssignResolveResult {
  if (row.operator === 'clear') {
    return { ok: true, value: null }
  }
  switch (row.valueKind) {
    case 'null':
      return { ok: true, value: null }
    case 'number':
      return { ok: true, value: row.numberValue ?? 0 }
    case 'boolean':
      return { ok: true, value: !!row.boolValue }
    case 'json': {
      try {
        return { ok: true, value: JSON.parse(row.jsonText || 'null') }
      } catch {
        return { ok: false, error: 'JSON 格式无效，请修正后再同步/保存' }
      }
    }
    default:
      return { ok: true, value: row.textValue ?? '' }
  }
}

export function buildAssignmentsFromRows(
  rows: VariableAssignRow[],
): { ok: true; assignments: Record<string, unknown>; operations?: VariableAssignOperation[] }
  | { ok: false; error: string; index: number } {
  const assignments: Record<string, unknown> = {}
  const operations: VariableAssignOperation[] = []
  let hasAdvancedOperator = false
  for (let i = 0; i < rows.length; i += 1) {
    const row = rows[i]
    const target = row.target?.trim()
    if (!target) continue
    const operator: VariableAssignOperator = row.operator || 'set'
    if (operator !== 'set') hasAdvancedOperator = true
    const resolved = resolveVariableAssignValue(row)
    if (!resolved.ok) {
      return { ok: false, error: resolved.error, index: i }
    }
    assignments[target] = resolved.value
    operations.push(operator === 'clear'
      ? { target, operator }
      : { target, operator, value: resolved.value })
  }
  return hasAdvancedOperator
    ? { ok: true, assignments, operations }
    : { ok: true, assignments }
}
