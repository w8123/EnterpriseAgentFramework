import type { ConversationInteractionBlock, UiRequestV1 } from '../core/conversationTypes'
import { parseInputHints, type InputHints, invalidInput } from './typedInput'

// ReachAI accepts a complete message batch for one surface. No catalog downloads,
// executable expressions, function calls or references outside this request.
export const CATALOG = 'https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json'
export function agentUiCapabilities(resultKeys?: string[]) {
  const catalogs = [CATALOG, 'urn:reachai:typed-input:1']
  return resultKeys?.length ? { catalogs: [...catalogs, 'urn:reachai:result-view:1'], components: resultKeys } : { catalogs }
}
// Card, Column, heading, 49 x (Row + 6 Text) and one optional total.
const MAX_NODES = 347
const MAX_TEXT = 2000
export const MAX_FIELD_LENGTH = 500

type RecordValue = Record<string, unknown>
export interface SurfaceButton {
  component: 'Button'
  id: string
  label: string
  variant: 'default' | 'primary' | 'borderless'
  name: 'submit' | 'cancel'
  choiceRef?: string
  fields: string[]
}

export type SurfaceNode = SurfaceButton
  | { id: string; component: 'Column' | 'Row'; children: SurfaceNode[] }
  | { id: string; component: 'Divider' }
  | { id: string; component: 'Text'; text: string; caption: boolean }
  | { id: string; component: 'TextField'; label: string; key: string }

export interface Surface {
  id: string
  content: SurfaceNode
  fields: Record<string, string>
  hints?: InputHints
  submitButtons: Map<string, SurfaceButton>
}

type SurfaceIssue = 'STRUCTURE' | 'UNEXPECTED_KEY' | 'TEXT_TYPE' | 'TEXT_LENGTH' | 'IDENTIFIER'
  | 'BINDING' | 'NODE_LIMIT' | 'DUPLICATE_ID' | 'MESSAGE_LIMIT' | 'VERSION' | 'CATALOG'
  | 'REFERENCE' | 'UNSUPPORTED_COMPONENT' | 'ACTION' | 'INTERACTION' | 'SURFACE_ID'

class SurfaceValidationError extends Error {
  constructor(readonly issue: SurfaceIssue) {
    super(issue)
  }
}

function check(ok: unknown, issue: SurfaceIssue = 'STRUCTURE'): asserts ok {
  if (!ok) throw new SurfaceValidationError(issue)
}

function record(raw: unknown, allowed?: string[]): RecordValue {
  check(raw && typeof raw === 'object' && !Array.isArray(raw))
  if (allowed) check(Object.keys(raw).every(key => allowed.includes(key)), 'UNEXPECTED_KEY')
  return raw as RecordValue
}

function string(raw: unknown, limit = MAX_TEXT): string {
  check(typeof raw === 'string', 'TEXT_TYPE')
  check(raw.length <= limit, 'TEXT_LENGTH')
  return raw
}

function identifier(raw: unknown): string {
  const id = string(raw, 128)
  check(/^[A-Za-z0-9_-]+$/.test(id) && !(id in Object.prototype), 'IDENTIFIER')
  return id
}

function path(raw: unknown): string[] {
  const pointer = string(raw, 512)
  check(pointer.startsWith('/'), 'BINDING')
  const keys = pointer.slice(1).split('/')
  check(keys.length <= 8, 'BINDING')
  return keys.map(identifier)
}

function fieldKey(raw: unknown): string {
  const [parent, key, ...tail] = path(record(raw, ['@path'])['@path'])
  check(parent === 'values' && key && !tail.length && /^[A-Za-z][A-Za-z0-9_]{0,63}$/.test(key), 'BINDING')
  return key
}

function dataAt(model: RecordValue, keys: string[]): unknown {
  let value: unknown = model
  for (const key of keys) {
    if (!value || typeof value !== 'object' || !Object.prototype.hasOwnProperty.call(value, key)) return undefined
    value = (value as RecordValue)[key]
  }
  return value
}

function textAt(raw: unknown, model: RecordValue): string {
  if (typeof raw === 'string') return string(raw)
  const value = dataAt(model, path(record(raw, ['@path'])['@path']))
  return typeof value === 'number' && Number.isFinite(value) ? String(value) : string(value)
}

function readSurface(request: UiRequestV1): Surface | 'deleted' {
  const workflow = request.type === 'COLLECT_INPUT' && request.component === 'form'
    || request.type === 'USER_CHOICE' && (request.component === 'choice' || request.component === 'select')
    || request.type === 'PRESENT_OUTPUT' && (request.component === 'table' || request.component === 'detail')
  const input = workflow ? request.type !== 'PRESENT_OUTPUT' : request.type === 'AGENT_INPUT'
  check((workflow || input || request.type === 'AGENT_DISPLAY') && request.behavior?.blocking === input, 'INTERACTION')
  const { messages } = record(request.extension?.a2ui, ['messages'])
  check(Array.isArray(messages) && messages.length && messages.length <= 64, 'MESSAGE_LIMIT')
  if (workflow) {
    // Workflow projects one immutable snapshot. It must never take over a host renderer.
    check(messages.length === 1 && request.extension?.interactionType === request.type
      && !request.extension?.rendererKey && !request.extension?.assignedApproval && !request.extension?.pageActionRequest)
  }
  const components = new Map<string, RecordValue>()
  // A replacement layout can leave unreachable nodes from the old read form in the catalog.
  const componentLimit = input || workflow ? MAX_NODES : MAX_NODES + 38
  let model: RecordValue = {}
  let surfaceId = ''
  let deleted = false

  function addComponents(raw: unknown) {
    check(Array.isArray(raw) && raw.length <= MAX_NODES, 'NODE_LIMIT')
    const batchIds = new Set<string>()
    for (const item of raw) {
      const component = record(item)
      const id = identifier(component.id)
      check(!batchIds.has(id), 'DUPLICATE_ID')
      batchIds.add(id)
      components.set(id, component)
    }
    check(components.size <= componentLimit, 'NODE_LIMIT')
  }

  for (const item of messages) {
    const message = record(item)
    check(message.version === '1.0' && Object.keys(message).length === 2 && !deleted, 'VERSION')
    if (message.createSurface) {
      const create = record(message.createSurface, ['surfaceId', 'catalogId', 'components', 'dataModel', 'sendDataModel'])
      check(!surfaceId && create.catalogId === CATALOG && (create.sendDataModel ?? false) === false, 'CATALOG')
      surfaceId = identifier(create.surfaceId)
      if (create.components !== undefined) addComponents(create.components)
      if (create.dataModel !== undefined) model = record(create.dataModel)
    } else if (message.updateComponents) {
      const update = record(message.updateComponents, ['surfaceId', 'components'])
      check(surfaceId && update.surfaceId === surfaceId, 'SURFACE_ID')
      addComponents(update.components)
    } else if (message.updateDataModel) {
      const update = record(message.updateDataModel, ['surfaceId', 'path', 'value'])
      check(surfaceId && update.surfaceId === surfaceId && update.value !== undefined, 'SURFACE_ID')
      if (update.path === undefined || update.path === '/') {
        model = update.value === null ? {} : record(update.value)
      } else {
        // Copy only the modified branch. Never mutate or bind to the transport payload.
        const keys = path(update.path)
        let target = model = { ...model }
        for (const key of keys.slice(0, -1)) {
          const next = { ...record(target[key] ?? {}) }
          target[key] = next
          target = next
        }
        const key = keys[keys.length - 1]
        if (update.value === null) delete target[key]
        else target[key] = update.value
      }
    } else {
      const remove = record(message.deleteSurface, ['surfaceId'])
      check(surfaceId && remove.surfaceId === surfaceId, 'SURFACE_ID')
      deleted = true
    }
  }
  if (deleted) return 'deleted'
  check(!(input || workflow) || surfaceId === request.interactionId)

  const visited = new Set<string>()
  const fields: Record<string, string> = Object.create(null)
  const buttons: SurfaceButton[] = []
  function visit(ref: unknown, depth: number): SurfaceNode {
    const id = identifier(ref)
    check(!visited.has(id) && depth < 12, 'REFERENCE')
    visited.add(id)
    const item = components.get(id)
    check(item, 'REFERENCE')
    const component = item.component
    const allow = (...props: string[]) => record(item, ['id', 'component', ...props])
    switch (component) {
      case 'Card':
        allow('child')
        check(id === 'root')
        return visit(item.child, depth + 1)
      case 'Column':
      case 'Row':
        allow('children')
        check(Array.isArray(item.children) && item.children.length && item.children.length <= MAX_NODES)
        return { id, component, children: item.children.map(child => visit(child, depth + 1)) }
      case 'Divider':
        allow()
        return { id, component }
      case 'Text':
        allow('text', 'variant')
        check(item.variant === undefined || item.variant === 'body' || item.variant === 'caption')
        return { id, component, text: textAt(item.text, model), caption: item.variant === 'caption' }
      case 'TextField': {
        allow('label', 'value', 'variant')
        check(input && (item.variant ?? 'shortText') === 'shortText')
        const key = fieldKey(item.value)
        check(!(key in fields) && Object.keys(fields).length < 6)
        fields[key] = string(dataAt(model, ['values', key]) ?? '', workflow ? MAX_TEXT : MAX_FIELD_LENGTH)
        const label = textAt(item.label, model)
        check(label.trim())
        return { id, component, key, label }
      }
      case 'Button': {
        allow('action', 'child', 'variant')
        const variant = item.variant ?? 'default'
        check(input && (variant === 'default' || variant === 'primary' || variant === 'borderless'))
        const child = visit(item.child, depth + 1)
        check(child.component === 'Text' && child.text.trim())
        const event = record(record(item.action, ['event']).event, ['name', 'context'])
        const context = record(event.context ?? {})
        const name = event.name
        check(name === 'submit' || name === 'cancel', 'ACTION')
        const button: SurfaceButton = { id, component, variant, label: child.text, name, fields: [] }
        if (name === 'cancel') check(!Object.keys(context).length)
        else {
          if ('choiceRef' in context) {
            button.choiceRef = string(context.choiceRef, 256)
            check(button.choiceRef.length)
          }
          for (const [key, binding] of Object.entries(context)) {
            if (key === 'choiceRef') continue
            check(key === fieldKey(binding), 'BINDING')
            button.fields.push(key)
          }
        }
        buttons.push(button)
        return button
      }
      default:
        throw new SurfaceValidationError('UNSUPPORTED_COMPONENT')
    }
  }

  check(components.get('root')?.component === 'Card')
  const content = visit('root', 0)
  if (workflow) {
    check(visited.size === components.size && content.component === 'Column' && content.id === 'body')
    const heading = content.children[0]
    check(heading.id === 'heading' && heading.component === 'Text' && heading.text === request.title)
  }
  // The outer chat card already presents the title for legacy and native clients.
  if (content.component === 'Column') {
    const first = content.children[0]
    if (first?.component === 'Text' && first.text === request.title) content.children.shift()
  }
  const submits = buttons.filter(button => button.name === 'submit')
  check(!input || (submits.length > 0 && submits.length <= 12), 'ACTION')
  for (const button of submits) {
    // Only fields that the user actually sees may be sent back.
    check(button.choiceRef || button.fields.length > 0)
    check(button.fields.length === Object.keys(fields).length && button.fields.every(key => key in fields))
  }
  const submitButtons = new Map(submits.map(button => [button.id, button]))
  // Typed input only enhances existing, visible Basic Catalog bindings. It can
  // neither create an action nor replace a workflow's own field definitions.
  const hints = request.extension?.typedInput
  if (hints === undefined) return { id: surfaceId, fields, content, submitButtons }
  check(!workflow && input, 'INTERACTION')
  return { id: surfaceId, fields, content, submitButtons, hints: parseInputHints(hints, fields) }
}

// Enhance only complete, server-authored tabular layouts. All values have already
// passed through the Basic Catalog reader, including @path binding validation.
export function displayTable(content: SurfaceNode) {
  if (content.component !== 'Column') return
  const [head, ...body] = content.children
  if (head?.component !== 'Row' || head.id !== 'tableHead') return
  const headers: string[] = []
  for (const cell of head.children) {
    if (cell.component !== 'Text' || !cell.text.trim()) return
    headers.push(cell.text)
  }
  if (headers.length < 1 || headers.length > 6) return
  const last = body[body.length - 1]
  let total: string | undefined
  if (last?.component === 'Text' && last.id === 'tableTotal') {
    total = last.text
    body.pop()
  }
  if (body.length < 1 || body.length > 48) return
  const rows: string[][] = []
  for (const row of body) {
    if (row.component !== 'Row' || row.id !== 'row' + rows.length || row.children.length !== headers.length) return
    const cells: string[] = []
    for (const item of row.children) {
      if (item.component !== 'Text') return
      cells.push(item.text)
    }
    rows.push(cells)
  }
  // Numeric alignment is cosmetic. Only the server can supply a total.
  const numeric = headers.map((_, col) => rows.every(row => /^[-+]?\d+(?:\.\d+)?$/.test(row[col])))
  return { headers, rows, numeric, total }
}

// Expose only a bounded diagnostic code. A malformed request can contain private data.
export function inspectSurface(request: UiRequestV1): { surface: Surface | 'deleted' | null; issue?: SurfaceIssue } {
  try {
    return { surface: readSurface(request) }
  } catch (error) {
    return { surface: null, issue: error instanceof SurfaceValidationError ? error.issue : 'STRUCTURE' }
  }
}

export function parseSurface(request: UiRequestV1): Surface | 'deleted' | null {
  return inspectSurface(request).surface
}

// Only a submission that matches the original visible controls can supply
// a choice label for a receipt or restore editable fields after a failed attempt.
export function surfaceSubmission(surface: ReturnType<typeof parseSurface>, result: ConversationInteractionBlock['result']) {
  if (!surface || surface === 'deleted' || result?.action !== 'submit') return
  const message = result.values?.a2ui as ReturnType<typeof surfaceAction>['a2ui'] | undefined
  const action = message?.action
  if (message?.version !== '1.0' || action?.surfaceId !== surface.id) return
  const button = surface.submitButtons.get(action.sourceComponentId)
  const context: RecordValue = action.context
  if (!button || action.name !== button.name || !context || typeof context !== 'object' || Array.isArray(context)) return
  if (context.choiceRef !== button.choiceRef
    || Object.keys(context).length !== button.fields.length + (button.choiceRef ? 1 : 0)) return
  const fields: Record<string, string> = {}
  for (const key of button.fields) {
    const value = context[key]
    if (typeof value !== 'string' || value.length > MAX_FIELD_LENGTH) return
    fields[key] = value
  }
  if (invalidInput(button.fields, fields, surface.hints)) return
  return { ...(button.choiceRef ? { choiceLabel: button.label } : {}), ...(button.fields.length ? { fields } : {}) }
}

export function surfaceAction(surface: Surface, button: SurfaceButton, values: Record<string, string>) {
  const context = Object.fromEntries(button.fields.map(key => [key, values[key]]))
  if (button.choiceRef) context.choiceRef = button.choiceRef
  return {
    a2ui: {
      version: '1.0',
      action: {
        name: button.name, surfaceId: surface.id, sourceComponentId: button.id,
        timestamp: new Date().toISOString(), context,
      },
    },
  }
}

/** Apply a batch atomically to one previous snapshot. A delta can only produce a
 * read-only display. It can never create a fresh submission or change an owner. */
export function applySurfaceDelta(previous: UiRequestV1, raw: unknown, display?: UiRequestV1): UiRequestV1 | 'deleted' | undefined {
  try {
    const source = parseSurface(previous)
    if (!source || source === 'deleted' || !['AGENT_INPUT', 'AGENT_DISPLAY'].includes(previous.type || '')) return
    const batch = record(raw, ['surfaceId', 'revision', 'baseRevision', 'messages'])
    const prior = record(previous.extension?.a2ui)
    const base = previous.extension?.surfaceRevision ?? 1
    check(batch.surfaceId === source.id && base === batch.baseRevision && typeof base === 'number'
      && Number.isSafeInteger(base) && base > 0 && batch.revision === base + 1)
    check(Array.isArray(prior.messages) && Array.isArray(batch.messages) && batch.messages.length > 0
      && prior.messages.length + batch.messages.length <= 64 && batch.messages.every(m => !record(m).createSurface))
    const messages = [...prior.messages, ...batch.messages]
    if (!display) {
      check(batch.messages.length === 1 && record(batch.messages[0]).deleteSurface)
      return parseSurface({ ...previous, extension: { a2ui: { messages } } }) === 'deleted' ? 'deleted' : undefined
    }
    check(display.type === 'AGENT_DISPLAY' && display.component === 'a2ui' && display.behavior?.blocking === false)
    const next = { ...display, extension: { ...display.extension, surfaceRevision: batch.revision, a2ui: { messages } } }
    const result = parseSurface(next)
    check(result && result !== 'deleted' && result.id === source.id)
    if (display.extension?.a2ui) {
      const snapshot = parseSurface(display)
      check(snapshot && snapshot !== 'deleted' && snapshot.id === result.id
        && JSON.stringify(snapshot.content) === JSON.stringify(result.content))
    }
    return next
  } catch { return undefined }
}
