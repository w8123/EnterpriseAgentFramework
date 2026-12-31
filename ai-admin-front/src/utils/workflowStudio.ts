import { canvasLayoutFromSnapshot } from './studio/canvasLayout'
import type {
  WorkflowCanvasSource,
  WorkflowGraphSpec,
} from '@/types/agent'
import type {
  CanvasNode,
  CanvasNodeKind,
  CanvasSnapshot,
  VariableAssignOperation,
} from '@/types/studio'
import type {
  SaveWorkflowWorkingCopyRequest,
  WorkflowWorkingCopyState,
} from '@/types/workflow'
import { assertGraphNodeConfig } from '@/utils/studio/graphConfig'
import { variableAssignmentFields } from '@/utils/studio/fromGraphNode'
import { defaultPorts } from '@/utils/studio/ports'
import {
  canvasToDefinition,
  createDefaultNodeData,
  definitionToCanvas,
} from '@/utils/studio'

const EMPTY_GRAPH_SPEC: WorkflowGraphSpec = {
  schemaVersion: 2,
  nodes: [],
  edges: [],
  entryNodeId: '',
  exitNodeIds: [],
}

const GRAPH_SPEC_FIELDS = new Set([
  'schemaVersion', 'inputSchema', 'stateSchema', 'env', 'conversationVariables', 'nodes', 'edges', 'entryNodeId', 'exitNodeIds',
])
const GRAPH_NODE_FIELDS = new Set([
  'id', 'type', 'name', 'description', 'ref', 'inputs', 'outputs',
  'inputSchema', 'outputSchema', 'retry', 'errorPolicy', 'config',
])
const GRAPH_EDGE_FIELDS = new Set([
  'id', 'from', 'to', 'condition', 'sourceHandle', 'targetHandle', 'priority', 'allowLoop', 'maxTraversals',
])
const GRAPH_NODE_TYPES = new Set([
  'LLM', 'USER_INPUT', 'INTERACTION', 'PAGE_ACTION', 'TOOL',
  'IF_ELSE', 'VARIABLE_ASSIGN', 'TEMPLATE', 'ANSWER', 'CODE', 'INTENT_CLASSIFIER',
  'VARIABLE_AGGREGATOR', 'HUMAN_APPROVAL', 'LOOP', 'PARALLEL', 'LIST_OPERATOR', 'SUB_WORKFLOW', 'KNOWLEDGE_WRITE',
  'FILE_INPUT', 'FILE_OUTPUT', 'DOCUMENT_EXTRACT', 'MCP_CALL', 'SKILL', 'PARAMETER_EXTRACT', 'HTTP_REQUEST',
  'KNOWLEDGE_RETRIEVAL',
])

export function workflowStudioToCanvas(studio: WorkflowWorkingCopyState): CanvasSnapshot {
  const definition = workflowStudioToCanvasSource(studio)
  return definitionToCanvas(definition)
}

/**
 * 构造 Workflow-native Executable Debug Session 工作副本载荷。
 */
export function buildWorkflowDebugWorkingCopyPayload(
  studio: WorkflowWorkingCopyState,
  snapshot: CanvasSnapshot,
  modelInstanceId?: string,
): Record<string, unknown> {
  const saveRequest = workflowCanvasToSaveRequest(studio, snapshot)
  return {
    workflowId: studio.workflowId,
    workflowKeySlug: studio.keySlug || studio.workflowId,
    workflowName: studio.name,
    workflowKind: studio.workflowKind || 'GENERAL',
    projectCode: studio.projectCode,
    executionEngine: studio.executionEngine || 'GRAPH_SPEC',
    modelInstanceId: modelInstanceId || studio.defaultModelInstanceId || undefined,
    graphSpecJson: saveRequest.graphSpecJson,
    canvasJson: saveRequest.canvasJson,
  }
}

export function workflowCanvasToSaveRequest(
  studio: WorkflowWorkingCopyState,
  snapshot: CanvasSnapshot,
): SaveWorkflowWorkingCopyRequest {
  const sourceGraph = parseWorkflowGraphSpec(studio.graphSpecJson)
  const baseline = workflowStudioToCanvas({ ...studio, canvasJson: null })
  const unchanged = stableJson(canvasSemantics(snapshot)) === stableJson(canvasSemantics(baseline))
  if (sourceGraph.env?.reachaiTrustedPageDraft === true && !unchanged) {
    throw new Error('受限页面草稿不能直接修改节点或连线；请重新选择已审核页面动作构建')
  }
  let graph = sourceGraph
  if (!unchanged) {
    const form = workflowStudioToCanvasSource(studio)
    const before = canvasToDefinition(form, baseline).graphSpec!
    const after = canvasToDefinition(form, snapshot).graphSpec!
    graph = applyCanvasEdits(sourceGraph, before, after)
  }
  if (sourceGraph.env?.reachaiTrustedPageDraft !== true) {
    for (const node of graph.nodes) {
      // The source graph may still contain an empty counterpart after a layout-only save or a patch.
      if (node.type === 'VARIABLE_ASSIGN' && node.config && 'assignments' in node.config && 'operations' in node.config) {
        const fields = variableAssignmentFields(node.config)
        if (fields.operations) delete node.config.assignments
        else delete node.config.operations
      }
      if (node.type === 'KNOWLEDGE_RETRIEVAL' && node.config?.evidencePolicy == null) {
        node.config = { ...node.config, evidencePolicy: 'REQUIRED' }
      }
    }
  }
  return {
    graphSpecJson: JSON.stringify(graph),
    canvasJson: JSON.stringify(canvasLayoutFromSnapshot(snapshot)),
    extraJson: studio.extraJson || null,
    baseRevision: studio.revision || studio.updatedAt || '',
  }
}

// Compare the two editor projections so display defaults do not become executable
// settings. A changed field replaces its whole value, including removed map keys.
function editedFields<T extends object>(source: T, before: T, after: T): T {
  const result = { ...source }
  const keys = new Set([...Object.keys(before), ...Object.keys(after)] as Array<keyof T>)
  for (const key of keys) {
    if (stableJson(before[key]) === stableJson(after[key])) continue
    if (after[key] === undefined) delete result[key]
    else result[key] = after[key]
  }
  return result
}

function patchVariableOperations(
  original: Record<string, unknown>[],
  before: VariableAssignOperation[],
  after: VariableAssignOperation[],
) {
  // Rows have no ID and targets can repeat. Match unchanged rows first, even after insertions or deletions.
  const visible = ({ target, operator, value }: VariableAssignOperation) => ({ target, operator, value })
  const indices = new Map<string, number[]>()
  for (let i = before.length - 1; i >= 0; i--) {
    const key = stableJson(visible(before[i]))
    if (!indices.has(key)) indices.set(key, [])
    indices.get(key)!.push(i)
  }
  const matches = after.map(step => indices.get(stableJson(visible(step)))?.pop())
  const used = new Set(matches)
  return after.map((step, i) => {
    const match = matches[i]
    if (match !== undefined) return original[match]
    const old = before[i]
    if (used.has(i) || !old || old.target !== step.target || old.operator !== step.operator) return step
    return editedFields(original[i], visible(old), { ...step })
  })
}

function applyCanvasEdits(source: WorkflowGraphSpec, before: WorkflowGraphSpec, after: WorkflowGraphSpec): WorkflowGraphSpec {
  const graph = editedFields(source, before, after)
  const originals = new Map(source.nodes.map(node => [node.id, node]))
  const displayed = new Map(before.nodes.map(node => [node.id, node]))
  graph.nodes = after.nodes.map(node => {
    const raw = originals.get(node.id)
    const prior = displayed.get(node.id)
    if (!raw || !prior || raw.type !== node.type) return node
    if (stableJson(prior) === stableJson(node)) return raw

    const updated = editedFields(raw, prior, node)
    // A newly selected asset must never inherit the previous binding or credentials.
    if (stableJson(prior.ref) !== stableJson(node.ref)) return { ...updated, config: node.config }
    const config = editedFields(raw.config ?? {}, prior.config ?? {}, node.config ?? {})
    if ((node.type === 'TOOL' || node.type === 'PAGE_ACTION') && 'args' in config) {
      config.inputMapping = node.config?.inputMapping ?? {}
      delete config.args
    }
    if (node.type === 'VARIABLE_ASSIGN' && Array.isArray(config.operations) && config.operations !== raw.config?.operations) {
      const original = raw.config?.operations
      const previous = prior.config?.operations
      if (Array.isArray(original) && Array.isArray(previous) && previous.length === original.length) {
        config.operations = patchVariableOperations(original, previous, config.operations)
      }
    }
    if (node.type === 'LLM' && Array.isArray(config.messages) && config.messages !== raw.config?.messages) {
      const original = raw.config?.messages
      const previous = prior.config?.messages
      if (Array.isArray(original) && Array.isArray(previous) && previous.length === original.length) {
        const indices = new Map(previous.map((message, index) => [message.id, index]))
        config.messages = config.messages.map(message => {
          const index = indices.get(message.id)
          return index == null ? message : editedFields(original[index], previous[index], message)
        })
      }
    }
    if (raw.config || Object.keys(config).length) updated.config = config
    return updated
  })
  return graph
}

function canvasSemantics(snapshot: CanvasSnapshot) {
  return {
    nodes: snapshot.nodes.map(({ id, data: { collapsed: _collapsed, ...data } }) => ({ id, data })).sort((a, b) => a.id.localeCompare(b.id)),
    edges: snapshot.edges.map((edge) => ({ id: edge.id, source: edge.source, target: edge.target,
      sourceHandle: edge.sourceHandle || '', targetHandle: edge.targetHandle || '',
      condition: edge.condition || (typeof edge.label === 'string' ? edge.label : '') || 'always',
      priority: edge.priority ?? null,
      allowLoop: edge.allowLoop === true,
      maxTraversals: edge.allowLoop === true ? (edge.maxTraversals ?? 5) : null }))
      .sort((a, b) => a.id.localeCompare(b.id)),
  }
}
function stableJson(value: unknown): string {
  const normalize = (entry: unknown): unknown => {
    if (Array.isArray(entry)) return entry.map(normalize)
    if (!entry || typeof entry !== 'object') return entry
    return Object.fromEntries(Object.entries(entry as Record<string, unknown>)
      .sort(([left], [right]) => left.localeCompare(right)).map(([key, child]) => [key, normalize(child)]))
  }
  return JSON.stringify(normalize(value))
}

export function createWorkflowCanvasNode(
  kind: CanvasNodeKind,
  position: { x: number; y: number },
  studio: WorkflowWorkingCopyState,
  existing: readonly CanvasNode[] = [],
): CanvasNode {
  const id = `${kind}_${Date.now()}`
  const data = createDefaultNodeData(kind, kind, workflowStudioToCanvasSource(studio))
  if (kind === 'code' && data.outputAlias) {
    const base = data.outputAlias
    const used = new Set(existing.map(n => n.data.outputAlias?.trim()))
    let suffix = 2
    while (used.has(data.outputAlias)) data.outputAlias = `${base}_${suffix++}`
    data.outputs = defaultPorts(kind, 'output', data.outputAlias)
  }
  return {
    id,
    type: kind,
    position,
    data,
  }
}

function workflowStudioToCanvasSource(studio: WorkflowWorkingCopyState): WorkflowCanvasSource {
  return {
    definitionAuthority: workflowDefinitionAuthority(studio),
    id: studio.workflowId,
    keySlug: studio.keySlug || studio.workflowId,
    canvasJson: studio.canvasJson || undefined,
    graphSpec: parseWorkflowGraphSpec(studio.graphSpecJson),
    modelInstanceId: studio.defaultModelInstanceId || '',
  }
}

export function workflowDefinitionAuthority(studio: Pick<WorkflowWorkingCopyState, 'definitionAuthority'>) {
  return studio.definitionAuthority || 'USER'
}

export function parseWorkflowGraphSpec(graphSpecJson: string | null | undefined): WorkflowGraphSpec {
  if (!graphSpecJson?.trim()) {
    return {
      ...EMPTY_GRAPH_SPEC,
      entryNodeId: '',
      exitNodeIds: [],
    }
  }
  const parsed = JSON.parse(graphSpecJson) as Partial<WorkflowGraphSpec> & Record<string, unknown>
  for (const removed of ['entry', 'finish', 'code', 'name', 'mode', 'runtimeHint', 'layout']) {
    if (removed in parsed) throw new Error(`GraphSpec field has been removed: ${removed}`)
  }
  assertOnlyFields(parsed, GRAPH_SPEC_FIELDS, 'GraphSpec')
  if (parsed.schemaVersion !== 2) throw new Error('GraphSpec schemaVersion must be 2')
  if (!Array.isArray(parsed.nodes)) throw new Error('GraphSpec nodes must be an array')
  if (!Array.isArray(parsed.edges)) throw new Error('GraphSpec edges must be an array')
  if (typeof parsed.entryNodeId !== 'string') throw new Error('GraphSpec entryNodeId must be a string')
  if (!Array.isArray(parsed.exitNodeIds) || parsed.exitNodeIds.some((id) => typeof id !== 'string')) {
    throw new Error('GraphSpec exitNodeIds must contain only strings')
  }
  if (parsed.env != null && (typeof parsed.env !== 'object' || Array.isArray(parsed.env))) {
    throw new Error('GraphSpec env must be an object')
  }
  if (parsed.conversationVariables != null && !Array.isArray(parsed.conversationVariables)) {
    throw new Error('GraphSpec conversationVariables must be an array')
  }
  for (const node of parsed.nodes) {
    if (!node || typeof node !== 'object' || Array.isArray(node)) {
      throw new Error('GraphSpec nodes must contain only objects')
    }
    const record = node as unknown as Record<string, unknown>
    assertOnlyFields(record, GRAPH_NODE_FIELDS, 'GraphSpec node')
    if (typeof record.type !== 'string' || !GRAPH_NODE_TYPES.has(record.type)) {
      throw new Error(`GraphSpec node.type must use a canonical value: ${String(record.type)}`)
    }
    const ref = record.ref
    if (record.type === 'TOOL' && ref && typeof ref === 'object' && !Array.isArray(ref)) {
      const refRecord = ref as Record<string, unknown>
      if (refRecord.kind != null && refRecord.kind !== 'TOOL') {
        throw new Error('GraphSpec TOOL node ref.kind must be TOOL')
      }
    }
    const config = record.config
    if (record.type === 'VARIABLE_ASSIGN') variableAssignmentFields(config)
    if (config != null && (typeof config !== 'object' || Array.isArray(config))) {
      throw new Error('GraphSpec node.config 必须是对象')
    }
    assertGraphNodeConfig(record.type, (config ?? {}) as Record<string, unknown>)
    if (config && typeof config === 'object' && !Array.isArray(config)) {
      for (const removed of ['ui', 'collapsed', 'category']) {
        if (removed in config) throw new Error(`GraphSpec node.config.${removed} has been removed`)
      }
    }
  }
  for (const edge of parsed.edges) {
    if (!edge || typeof edge !== 'object' || Array.isArray(edge)) {
      throw new Error('GraphSpec edges must contain only objects')
    }
    assertOnlyFields(edge as unknown as Record<string, unknown>, GRAPH_EDGE_FIELDS, 'GraphSpec edge')
  }
  return {
    schemaVersion: 2,
    inputSchema: parsed.inputSchema,
    stateSchema: parsed.stateSchema,
    env: parsed.env,
    ...(Array.isArray(parsed.conversationVariables) && parsed.conversationVariables.length
      ? { conversationVariables: parsed.conversationVariables }
      : {}),
    nodes: parsed.nodes,
    edges: parsed.edges,
    entryNodeId: parsed.entryNodeId,
    exitNodeIds: parsed.exitNodeIds,
  }
}

function assertOnlyFields(value: Record<string, unknown>, allowed: Set<string>, label: string): void {
  for (const field of Object.keys(value)) {
    if (!allowed.has(field)) throw new Error(`${label} contains unsupported field: ${field}`)
  }
}
