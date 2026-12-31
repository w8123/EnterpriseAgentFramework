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
      return Number.isFinite(row.numberValue) ? { ok: true, value: row.numberValue } : { ok: false, error: '请填写有效数字' }
    case 'boolean':
      return { ok: true, value: !!row.boolValue }
    case 'json': {
      try {
        return { ok: true, value: JSON.parse(row.jsonText) }
      } catch {
        return { ok: false, error: 'JSON 格式无效，请修正后再同步/保存' }
      }
    }
    default:
      return { ok: true, value: row.textValue ?? '' }
  }
}

type VariableAssignBuildResult =
  | { ok: true; assignments: Record<string, unknown>; operations?: never }
  | { ok: true; operations: VariableAssignOperation[]; assignments?: never }
  | { ok: false; error: string; index: number }

// Compare write targets as Runtime does, but keep the user's spelling in the graph.
function writeTargetKey(target: string): string {
  const path = target.replace(/^\$\./, '')
  return path.startsWith('var.') || path.startsWith('conversation.') ? path : `var.${path}`
}

function isOperator(value: unknown): value is VariableAssignOperator {
  return VARIABLE_ASSIGN_OPERATORS.some(op => op.value === value)
}

export function buildAssignmentsFromRows(rows: VariableAssignRow[], preserveOrder = false): VariableAssignBuildResult {
  const setTargets = new Set<string>()
  const operations: VariableAssignOperation[] = []
  for (let i = 0; i < rows.length; i += 1) {
    const row = rows[i]
    const target = typeof row?.target === 'string' ? row.target.trim() : ''
    if (!target) return { ok: false, index: i, error: '请填写目标变量' }
    const operator = row.operator === undefined ? 'set' : row.operator
    if (!isOperator(operator)) return { ok: false, index: i, error: '赋值操作无效' }
    const resolved = resolveVariableAssignValue(row)
    if (!resolved.ok) {
      return { ok: false, error: resolved.error, index: i }
    }
    if (operator === 'set') setTargets.add(writeTargetKey(target))
    operations.push(operator === 'clear'
      ? { target, operator }
      : { target, operator, value: resolved.value })
  }
  // Only one set per distinct target can be represented by a map.
  if (setTargets.size !== operations.length || (preserveOrder && operations.length > 1)) {
    return { ok: true, operations }
  }
  return { ok: true, assignments: Object.fromEntries(operations.map(op => [op.target, op.value])) }
}
