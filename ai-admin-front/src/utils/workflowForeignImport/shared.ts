import type { WorkflowConversationVariable } from '@/types/agent'
import type {
  CanvasEdge,
  CanvasNode,
  CanvasNodeData,
  CanvasNodeKind,
  CanvasNote,
  CanvasNoteColor,
  CanvasSnapshot,
  ConditionOperator,
  StudioFieldSchema,
} from '@/types/studio'
import { canvasToDefinition, createDefaultNodeData } from '@/utils/studio'

/** Where an imported workflow came from. */
export type ForeignWorkflowSource = 'dify' | 'n8n'

/** ok = converted as is; review = converted, worth a look; todo = placeholder the author must finish. */
export type ImportNoteLevel = 'ok' | 'review' | 'todo'

export interface ImportNote {
  node: string
  from: string
  result: string
  level: ImportNoteLevel
}

export interface ForeignImportReport {
  source: ForeignWorkflowSource
  sourceLabel: string
  converted: number
  placeholders: number
  notes: ImportNote[]
  /** Whole-workflow remarks about unconnected nodes and loops. */
  remarks: string[]
}

export interface ForeignImportResult {
  name: string
  keySlug: string
  description: string
  graphSpec: Record<string, unknown>
  canvas: Record<string, unknown> | null
  report: ForeignImportReport
}

interface DraftNode {
  id: string
  kind: CanvasNodeKind
  label: string
  x: number
  y: number
  data: Partial<CanvasNodeData>
}

export interface DraftEdge {
  from: string
  to: string
  /** always | else | error | route:<id> */
  condition: string
}

/**
 * Collects converted nodes and edges, then lays them out and runs the same canvas → GraphSpec conversion the
 * Studio uses on save, so an import is always an ordinary draft built from existing node types.
 */
export class DraftGraph {
  readonly nodes: DraftNode[] = []
  readonly edges: DraftEdge[] = []
  readonly notes: ImportNote[] = []
  readonly canvasNotes: Array<{ id?: string; x: number; y: number; text: string; color?: CanvasNoteColor; width?: number; height?: number }> = []
  readonly remarks: string[] = []
  readonly env: Record<string, unknown> = {}
  readonly conversationVariables: WorkflowConversationVariable[] = []
  private readonly ids = new Set<string>(['start', 'end'])

  /** A stable, unique node id derived from the source id. */
  uniqueId(raw: string, fallback = 'node') {
    let base = String(raw || '').replace(/[^A-Za-z0-9_]+/g, '_').replace(/^_+|_+$/g, '').slice(0, 48)
    if (!base || /^[0-9]/.test(base)) base = `${fallback}_${base}`.replace(/_+$/g, '')
    let id = base
    let index = 2
    while (this.ids.has(id)) id = `${base}_${index++}`
    this.ids.add(id)
    return id
  }

  add(node: DraftNode) {
    this.nodes.push(node)
    return node
  }

  connect(from: string, to: string, condition = 'always') {
    if (!from || !to || from === to) return
    if (this.edges.some((edge) => edge.from === from && edge.to === to && edge.condition === condition)) return
    this.edges.push({ from, to, condition })
  }

  note(node: string, from: string, result: string, level: ImportNoteLevel = 'ok') {
    this.notes.push({ node, from, result, level })
  }

  addCanvasNote(note: { id?: string; x: number; y: number; text: string; color?: CanvasNoteColor; width?: number; height?: number }) {
    this.canvasNotes.push(note)
  }

  /** Drops edges that loop back to an earlier node (n8n "loop over items" wiring); loops use the LOOP node here. */
  breakCycles() {
    const state = new Map<string, number>()
    const dropped: DraftEdge[] = []
    const visit = (id: string) => {
      state.set(id, 1)
      for (const edge of this.edges.filter((item) => item.from === id)) {
        const seen = state.get(edge.to)
        if (seen === 1) dropped.push(edge)
        else if (!seen) visit(edge.to)
      }
      state.set(id, 2)
    }
    const targets = new Set(this.edges.map((edge) => edge.to))
    for (const node of this.nodes) if (!targets.has(node.id) && !state.get(node.id)) visit(node.id)
    for (const node of this.nodes) if (!state.get(node.id)) visit(node.id)
    if (!dropped.length) return
    this.edges.splice(0, this.edges.length, ...this.edges.filter((edge) => !dropped.includes(edge)))
    const label = (id: string) => this.nodes.find((node) => node.id === id)?.label || id
    this.remarks.push(`去掉了 ${dropped.length} 条往回连的线（${dropped.map((edge) => `${label(edge.from)} → ${label(edge.to)}`).join('、')}）；需要重复执行的步骤请改用循环节点。`)
  }

  build(input: { name: string; keySlug: string; description: string; source: ForeignWorkflowSource; sourceLabel: string }): ForeignImportResult {
    const entryTargets = new Set(this.edges.map((edge) => edge.to))
    const minX = Math.min(...this.nodes.map((node) => node.x), 0)
    const minY = Math.min(...this.nodes.map((node) => node.y), 0)
    const offsetX = 260 - minX
    const offsetY = 120 - minY
    const loopBody = new Set<string>()
    for (const node of this.nodes) {
      for (const id of node.data.loopConfig?.bodyNodeIds || []) loopBody.add(id)
    }
    // Runtime executes non-routing fan-out directly. Never rewrite or discard an imported branch.
    for (const node of this.nodes) {
      const outgoing = this.edges.filter(edge => edge.from === node.id)
      const branches = outgoing.filter(edge => edge.condition === 'always')
      if (branches.length > 8 || (branches.length > 1 && loopBody.has(node.id))) {
        throw new Error(`「${node.label}」的并行分支无法安全转换（循环体外最多 8 路）`)
      }
      const routes = outgoing.filter(edge => edge.condition !== 'always').map(edge => edge.condition)
      if (new Set(routes).size !== routes.length) {
        throw new Error(`「${node.label}」同一路由连接多个目标，无法安全转换`)
      }
    }
    const roots = this.nodes.filter((node) => !entryTargets.has(node.id) && !loopBody.has(node.id))
    const exits = this.nodes.filter((node) => !loopBody.has(node.id) && !this.edges.some((edge) => edge.from === node.id))
    const edges: DraftEdge[] = [...this.edges]
    if (roots[0]) edges.unshift({ from: 'start', to: roots[0].id, condition: 'always' })
    if (roots.length > 1) {
      this.remarks.push(`有 ${roots.length - 1} 个节点前面没有连线（${roots.slice(1).map((node) => node.label).join('、')}），请确认它们该接在哪里。`)
    }
    for (const exit of exits) edges.push({ from: exit.id, to: 'end', condition: 'always' })

    const lastX = Math.max(...this.nodes.map((node) => node.x + offsetX), 260)
    const firstY = roots[0] ? roots[0].y + offsetY : 220
    const canvasNodes: CanvasNode[] = [
      { id: 'start', type: 'start', position: { x: 20, y: firstY }, data: { label: '开始', kind: 'start', configVersion: 2 } },
      ...this.nodes.map((node) => ({
        id: node.id,
        type: node.kind,
        position: { x: Math.round(node.x + offsetX), y: Math.round(node.y + offsetY) },
        data: { ...createDefaultNodeData(node.kind, node.label), ...node.data, label: node.label } as CanvasNodeData,
      })),
      { id: 'end', type: 'end', position: { x: lastX + 300, y: firstY }, data: { label: '结束', kind: 'end', configVersion: 2 } },
    ]
    const canvasEdges: CanvasEdge[] = edges.map((edge, index) => {
      const route = edge.condition.startsWith('route:') ? edge.condition.slice('route:'.length) : edge.condition === 'else' ? 'else' : ''
      return {
        id: `imp-e-${index}-${edge.from}-${edge.to}`,
        source: edge.from,
        target: edge.to,
        condition: edge.condition,
        label: edge.condition,
        ...(route ? { sourceHandle: route } : {}),
      } as CanvasEdge
    })
    const canvasNotes: CanvasNote[] = this.canvasNotes.map((note, index) => ({
      id: note.id?.trim() || `note-${index + 1}`,
      position: { x: Math.round(note.x + offsetX), y: Math.round(note.y + offsetY) },
      text: note.text,
      color: note.color || 'yellow',
      ...(note.width && note.width > 0 ? { width: Math.round(note.width) } : {}),
      ...(note.height && note.height > 0 ? { height: Math.round(note.height) } : {}),
    }))
    const snapshot: CanvasSnapshot = {
      version: 2,
      nodes: canvasNodes,
      edges: canvasEdges,
      ...(canvasNotes.length ? { notes: canvasNotes } : {}),
    }
    const definition = canvasToDefinition({}, snapshot)
    const graphSpec = definition.graphSpec as unknown as Record<string, unknown>
    if (Object.keys(this.env).length) {
      graphSpec.env = { ...this.env }
    }
    if (this.conversationVariables.length) {
      graphSpec.conversationVariables = this.conversationVariables.map((item) => ({ ...item }))
    }
    let canvas: Record<string, unknown> | null = null
    try {
      canvas = definition.canvasJson ? JSON.parse(definition.canvasJson) as Record<string, unknown> : null
    } catch {
      canvas = null
    }
    const placeholders = this.notes.filter((note) => note.level === 'todo').length
    return {
      name: input.name,
      keySlug: input.keySlug,
      description: input.description,
      graphSpec,
      canvas,
      report: {
        source: input.source,
        sourceLabel: input.sourceLabel,
        converted: this.notes.length - placeholders,
        placeholders,
        notes: this.notes,
        remarks: this.remarks,
      },
    }
  }
}

/** A tool node left unbound, carrying what the original step was so the author can pick a capability. */
export function placeholderTool(note: string, inputs: Record<string, string> = {}): Partial<CanvasNodeData> {
  return {
    description: `导入占位：${note}`,
    needsConfiguration: true,
    placeholderReason: `请绑定业务能力：${note}`,
    toolConfig: { inputMapping: inputs, mappingNote: note },
  } as Partial<CanvasNodeData>
}

export function llmData(
  prompts: Array<{ role: string; content: string }>,
  extra: {
    json?: boolean
    structuredOutput?: boolean
    strictJsonSchema?: boolean
    outputSchema?: StudioFieldSchema[]
    contextVariables?: string[]
    visionEnabled?: boolean
    visionInputs?: string[]
    temperature?: number
  } = {},
): Partial<CanvasNodeData> {
  const modelParams: Record<string, unknown> = {}
  if (typeof extra.temperature === 'number' && Number.isFinite(extra.temperature)) modelParams.temperature = extra.temperature
  const structured = extra.structuredOutput === true || extra.json === true || (extra.outputSchema?.length || 0) > 0
  return {
    llmConfig: {
      messages: prompts.map(({ role, content }, index) => {
        if (role !== 'system' && role !== 'assistant' && role !== 'user') {
          throw new Error('提示词角色无法安全转换：' + role)
        }
        return { id: 'message_' + index, role, content, templateEngine: 'mustache', enabled: true }
      }),
      ...(extra.contextVariables?.length ? { contextVariables: extra.contextVariables } : {}),
      ...(extra.visionEnabled ? { visionEnabled: true, visionInputs: extra.visionInputs?.length ? extra.visionInputs : ['input.files'] } : {}),
      outputFormat: structured ? 'json' : 'text',
      ...(structured ? { structuredOutput: true } : {}),
      ...(extra.strictJsonSchema !== undefined ? { strictJsonSchema: extra.strictJsonSchema } : {}),
      ...(extra.outputSchema?.length ? { outputSchema: extra.outputSchema } : {}),
      modelParams,
      promptTemplateMode: 'messages',
    },
  } as Partial<CanvasNodeData>
}

export function answerData(
  template: string,
  extra: { continueAfterAnswer?: boolean; directAnswer?: boolean } = {},
): Partial<CanvasNodeData> {
  return {
    answerConfig: {
      template,
      ...(extra.continueAfterAnswer ? { continueAfterAnswer: true } : {}),
      ...(extra.directAnswer ? { directAnswer: true } : {}),
    },
  } as Partial<CanvasNodeData>
}

/** Route ids must be plain identifiers. */
export function routeId(raw: string, fallback: string) {
  const id = String(raw || '').replace(/[^A-Za-z0-9_-]+/g, '_').replace(/^_+|_+$/g, '').slice(0, 48)
  return id || fallback
}

export function slugFrom(value: string, fallback: string) {
  const slug = String(value || '').trim().toLowerCase().replace(/[^a-z0-9_-]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 100)
  return slug.length >= 2 ? slug : fallback
}

export function asRecord(value: unknown): Record<string, unknown> {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {}
}

export function asList(value: unknown): unknown[] {
  return Array.isArray(value) ? value : []
}

export function str(value: unknown): string {
  if (typeof value === 'string') return value
  if (typeof value === 'number' || typeof value === 'boolean') return String(value)
  return ''
}

/** Maps comparison names used by Dify and n8n onto IF_ELSE operators. */
export function conditionOperator(raw: string): ConditionOperator | null {
  const key = String(raw || '').trim().toLowerCase().replace(/[\s-]+/g, '_')
  const table: Record<string, ConditionOperator> = {
    contains: 'contains',
    not_contains: 'not_contains',
    notcontains: 'not_contains',
    start_with: 'starts_with',
    starts_with: 'starts_with',
    startswith: 'starts_with',
    end_with: 'ends_with',
    ends_with: 'ends_with',
    endswith: 'ends_with',
    is: 'equals',
    equals: 'equals',
    equal: 'equals',
    '=': 'equals',
    is_not: 'not_equals',
    not_equals: 'not_equals',
    notequals: 'not_equals',
    '≠': 'not_equals',
    '!=': 'not_equals',
    empty: 'empty',
    is_empty: 'empty',
    isempty: 'empty',
    null: 'empty',
    not_exists: 'empty',
    notexists: 'empty',
    not_empty: 'not_empty',
    is_not_empty: 'not_empty',
    isnotempty: 'not_empty',
    not_null: 'not_empty',
    exists: 'exists',
    '>': 'gt',
    gt: 'gt',
    '<': 'lt',
    lt: 'lt',
    '≥': 'gte',
    '>=': 'gte',
    gte: 'gte',
    '≤': 'lte',
    '<=': 'lte',
    lte: 'lte',
    in: 'in',
    not_in: 'not_in',
    regex: 'regex',
    matches: 'regex',
    true: 'equals',
    false: 'equals',
  }
  return table[key] || null
}
