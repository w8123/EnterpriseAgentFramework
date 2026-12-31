import type { UiFieldOptionPayload, UiRequestV1 } from '../core/conversationTypes'
import { displayTable, parseSurface, type Surface, type SurfaceNode } from './a2ui'

type Column = { key: string; label: string }
type WorkflowProjection =
  | { kind: 'display' }
  | { kind: 'form' | 'choice'; surface: Surface; choices: Map<string, UiFieldOptionPayload> }

function scalar(value: unknown): string | undefined {
  if (typeof value === 'string' && value.trim()) return value
  if (typeof value === 'boolean' || (typeof value === 'number' && Number.isFinite(value))) return String(value)
}

function matchesOutput(request: UiRequestV1, content: SurfaceNode, columns: Column[]): boolean {
  const { data } = request
  if (!data || typeof data !== 'object' || request.actions?.length || content.component !== 'Column') return false
  if (Object.keys(request.schema || {}).some(key => key !== 'columns' && key !== 'resultView')) return false
  if (request.component === 'table') {
    const table = displayTable(content)
    const rows = Array.isArray(data) ? data : [data]
    if (!table || table.total !== undefined || rows.length !== table.rows.length
      || columns.length !== table.headers.length || columns.some((col, i) => table.headers[i] !== col.label)) return false
    return rows.every((row, index) => row && typeof row === 'object' && !Array.isArray(row)
      && columns.every((col, i) => Object.prototype.hasOwnProperty.call(row, col.key)
        && scalar(row[col.key]) === table.rows[index][i]))
  }
  // The Workflow factory also emits summary={mode:"display"}. It is metadata, not a detail field.
  if (request.component !== 'detail' || request.schema?.columns || Array.isArray(data)
    || (request.summary && Object.entries(request.summary).some(([k, v]) => k !== 'mode' || v !== 'display'))) return false
  const [text] = content.children
  if (content.children.length !== 1 || text.id !== 'row0' || text.component !== 'Text') return false
  const lines: string[] = []
  for (const [key, value] of Object.entries(data)) {
    const formatted = scalar(value)
    if (formatted === undefined) return false
    lines.push(key + '　' + formatted)
  }
  return lines.length > 0 && lines.length <= 6 && text.text === lines.join('\n')
}

function matchesButton(node: SurfaceNode | undefined, name: 'submit' | 'cancel', label: string) {
  return node?.component === 'Button' && node.id === name && node.name === name
    && node.label === label && !node.choiceRef
}

// Standard messages control layout only. Workflow still owns field types, allowed
// actions, values and routing. Mismatched projections fall back to the entire legacy card.
export function workflowProjection(request: UiRequestV1, columns: Column[]): WorkflowProjection | undefined {
  if (!request.extension?.a2ui || request.extension.interactionType !== request.type || request.behavior?.disabled === true
    || request.presentation?.mode === 'text_only') return
  const surface = parseSurface(request)
  if (!surface || surface === 'deleted' || surface.content.component !== 'Column') return
  if (request.type === 'PRESENT_OUTPUT') {
    return matchesOutput(request, surface.content, columns) ? { kind: 'display' } : undefined
  }
  const form = request.type === 'COLLECT_INPUT'
  if ((!form && request.type !== 'USER_CHOICE') || request.behavior?.readonly === true || Object.keys(request.schema || {}).length) return
  const actions = new Map<string, string>()
  for (const action of request.actions || []) {
    const key = String(action.action ?? action.key ?? action.id)
    if ((key !== 'submit' && key !== 'cancel') || actions.has(key)
      || [action.action, action.key, action.id].some(alias => alias != null && alias !== key)
      || Object.keys(action).some(name => !['key', 'id', 'action', 'label', 'style', 'type'].includes(name))) return
    actions.set(key, action.label || (key === 'submit' ? '提交' : '取消'))
  }
  if (!actions.has('submit')) return
  const controls = [...surface.content.children]
  if (actions.has('cancel') && !matchesButton(controls.pop(), 'cancel', actions.get('cancel')!)) return
  const choices = new Map<string, UiFieldOptionPayload>()
  if (form) {
    if (!matchesButton(controls.pop(), 'submit', actions.get('submit')!)) return
    if (!controls.length || controls.length !== request.fields?.length || request.options?.length
      || Object.keys(request.prefilled || {}).some(key => !(key in surface.fields))) return
    for (const [i, field] of request.fields.entries()) {
      const node = controls[i]
      const initial = request.prefilled?.[field.key] ?? ''
      if (node.component !== 'TextField' || node.id !== 'field' + (i + 1)
        || node.key !== field.key || node.key === 'prototype' || node.label !== field.label || field.options?.length
        || !['string', 'text', 'number', 'integer', 'int'].includes(field.type)
        || (typeof initial !== 'string' && typeof initial !== 'number')
        || String(initial) !== surface.fields[field.key]) return
    }
  } else {
    const options = request.options || request.fields?.[0]?.options
    if (!options?.length || controls.length !== options.length || Object.keys(request.prefilled || {}).length
      || request.fields?.some(field => field.type === 'multi_select')
      || new Set(options.map(option => option.label)).size !== options.length
      || new Set(options.map(option => String(option.value))).size !== options.length) return
    for (const [i, option] of options.entries()) {
      const node = controls[i]
      if (node.component !== 'Button' || node.name !== 'submit' || node.id !== 'choice' + (i + 1)
        || node.choiceRef !== node.id || node.label !== option.label || option.description
        || scalar(option.value) === undefined) return
      choices.set(node.id, option)
    }
  }
  return { kind: form ? 'form' : 'choice', surface, choices }
}
