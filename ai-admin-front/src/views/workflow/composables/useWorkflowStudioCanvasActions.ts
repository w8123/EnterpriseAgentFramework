import type { WorkflowNodeTraceState } from './workflowStudioTrace'
import { ElMessage } from 'element-plus'
import { normalizeClass } from 'vue'
import type { ComputedRef, Ref } from 'vue'
import type { WorkflowGraphNodeTypeDescriptor } from '@/types/agent'
import type { CanvasEdge, CanvasNode, CanvasNote, CanvasSnapshot } from '@/types/studio'
import {
  ERROR_BRANCH_HANDLE_ID,
  interactionChoiceRouteItems,
  isErrorEdgeCondition,
  isMultiSelectUserChoice,
  normalizeCanvasEdgeHandles,
} from '@/utils/studio'
import { loopOwnerByBodyNodeId } from '@/utils/studioLoop'
import { resolveStudioNodeCreation } from '@/utils/studioNodeRegistry'
import { computeRelatedGraph } from '@/utils/studioUpstream'

const TRANSIENT_NODE_CLASSES = [
  'run-current',
  'run-success',
  'run-error',
  'run-waiting',
  'run-running',
  'node-rel-focus',
  'node-rel-upstream',
  'node-rel-downstream',
  'node-rel-dimmed',
] as const

const TRANSIENT_EDGE_CLASSES = new Set([
  'edge-route-hit',
  'edge-route-miss',
  'edge-rel-active',
  'edge-rel-dimmed',
  'edge-error-branch',
])

const DECORATED_NODE_CLASSES = [
  'workflow-node-collapsed',
  'loop-body-member',
  ...TRANSIENT_NODE_CLASSES,
] as const

export function normalizeNodeClassNames(value: CanvasNode['class']): string[] {
  if (!value) return []
  if (Array.isArray(value)) return value.filter(Boolean)
  if (typeof value === 'string') return value.split(/\s+/).filter(Boolean)
  return Object.entries(value)
    .filter(([, enabled]) => enabled)
    .map(([name]) => name)
}

export function stripTransientNodeClasses(node: CanvasNode): CanvasNode {
  const classes = normalizeNodeClassNames(node.class)
    .filter((name) => !TRANSIENT_NODE_CLASSES.includes(name as typeof TRANSIENT_NODE_CLASSES[number]))
  const serializable = {
    ...node,
    class: classes.length ? classes : undefined,
  } as CanvasNode & Record<string, unknown>
  delete serializable.selected
  delete serializable.dragging
  delete serializable.resizing
  delete serializable.dimensions
  delete serializable.computedPosition
  delete serializable.handleBounds
  return serializable
}

export function cloneCanvasNode(node: CanvasNode): CanvasNode {
  return JSON.parse(JSON.stringify(node)) as CanvasNode
}

export function serializeCanvasEdge(edge: CanvasEdge): CanvasEdge {
  const classes = normalizeClass(edge.class).split(/\s+/)
    .filter(name => name && !TRANSIENT_EDGE_CLASSES.has(name))
  // Vue Flow adds sourceNode/targetNode references and measured coordinates to rendered edges.
  // Persist only the CanvasEdge contract so replay and layout measurements cannot edit the draft.
  return {
    id: edge.id,
    source: edge.source,
    target: edge.target,
    label: edge.label,
    condition: edge.condition,
    sourceHandle: edge.sourceHandle,
    targetHandle: edge.targetHandle,
    priority: edge.priority,
    ...(edge.allowLoop === true
      ? {
          allowLoop: true,
          maxTraversals: Math.max(1, Math.min(32, Math.round(Number(edge.maxTraversals || 5)))),
        }
      : {}),
    type: edge.type,
    class: classes.length ? classes.join(' ') : undefined,
    animated: edge.animated,
    markerEnd: edge.markerEnd,
    interactionWidth: edge.interactionWidth,
  }
}

export function isDynamicCondition(condition?: string) {
  const normalized = (condition || '').trim().toLowerCase()
  return !!normalized && normalized !== 'always' && normalized !== 'default'
}

function isRequiredKnowledgeNode(source?: CanvasNode | null) {
  return source?.data.kind === 'knowledge'
    && source.data.knowledgeConfig?.evidencePolicy === 'REQUIRED'
}

function isRouteCapableInteractionNode(source?: CanvasNode | null) {
  if (source?.data.kind !== 'interaction') return false
  const config = source.data.interactionConfig
  if (!config) return false
  if (config.interactionType === 'CONFIRM_ACTION') return true
  if (config.interactionType === 'USER_CHOICE' && !isMultiSelectUserChoice(config)) return true
  return false
}

export function connectionCondition(source?: CanvasNode | null, sourceHandle?: string) {
  if (sourceHandle?.trim() === ERROR_BRANCH_HANDLE_ID) return 'error'
  // FOREACH v1: LOOP has a single linear outgoing edge.
  if (source?.data.kind === 'loop') return 'always'
  if (!sourceHandle) return 'always'
  if (
    ['condition', 'classifier', 'approval'].includes(source?.data.kind || '')
    || isRequiredKnowledgeNode(source)
    || isRouteCapableInteractionNode(source)
  ) {
    const normalized = sourceHandle.trim()
    if (!normalized) return 'always'
    return normalized === 'else' || normalized === 'default' ? 'else' : `route:${normalized}`
  }
  return 'always'
}

export function isRouteCondition(condition?: string) {
  const normalized = (condition || '').trim().toLowerCase()
  return normalized === 'else' || normalized === 'default' || normalized.startsWith('route:')
}

function isKnownBareBranchRoute(source: CanvasNode | null | undefined, route: string) {
  if (!source || !route) return false
  if (source.data.kind === 'condition') {
    const groups = source.data.conditionConfig?.groups || []
    const defaultRoute = (source.data.conditionConfig?.defaultRoute || 'else').trim()
    return groups.some((group) => group.id?.trim() === route) || defaultRoute === route
  }
  if (source.data.kind === 'classifier') {
    const classes = source.data.classifierConfig?.classes || []
    const defaultRoute = (source.data.classifierConfig?.defaultRoute || 'else').trim()
    return classes.some((item) => item.id?.trim() === route) || defaultRoute === route
  }
  if (isRequiredKnowledgeNode(source)) {
    return ['evidence', 'no_evidence'].includes(route)
  }
  if (source.data.kind === 'interaction') {
    const config = source.data.interactionConfig
    if (config?.interactionType === 'CONFIRM_ACTION') {
      return ['confirm', 'approve', 'reject', 'cancel', 'deny'].includes(route)
    }
    if (config?.interactionType === 'USER_CHOICE' && !isMultiSelectUserChoice(config)) {
      return interactionChoiceRouteItems(config).some((item) => item.routeId === route)
    }
    return false
  }
  return source.data.kind === 'approval' && ['approved', 'rejected', 'timeout'].includes(route)
}

export function isSupportedCanvasCondition(condition?: string, source?: CanvasNode | null) {
  const normalized = (condition || '').trim().toLowerCase()
  if (!normalized) return true
  if (['always', 'default', 'else', 'success', 'error', 'failure', 'empty', 'not_empty'].includes(normalized)) {
    return true
  }
  if (normalized.startsWith('contains:')
    || normalized.startsWith('not_contains:')
    || normalized.startsWith('equals:')
    || normalized.startsWith('not_equals:')
    || normalized.startsWith('route:')) {
    return true
  }
  // Older workflows and some AI-generated proposals store a branch route as
  // its bare group id (for example `approved`) while the canvas-created form
  // is `route:approved`. Both forms are accepted by the runtime; recognise a
  // valid source handle here so the Studio does not report a false warning.
  return isKnownBareBranchRoute(source, (condition || '').trim())
}

export function previewEdgeLabel(edge: CanvasEdge) {
  const condition = edge.condition || edge.label || 'always'
  if (condition === 'always') return '连线'
  if (condition === 'else') return '默认分支'
  if (condition.startsWith('route:')) return `分支：${condition.slice('route:'.length) || edge.sourceHandle || '未命名'}`
  return condition
}

export type NodeAlignmentKind = 'left' | 'top' | 'center-y' | 'distribute-x'

export function alignCanvasNodes(
  nodes: CanvasNode[],
  targetIds: Set<string>,
  kind: NodeAlignmentKind,
): CanvasNode[] {
  const selected = nodes.filter((node) => targetIds.has(node.id))
  if (selected.length < 2) return nodes
  if (kind === 'distribute-x' && selected.length < 3) return nodes

  const updates = new Map<string, { x: number; y: number }>()
  if (kind === 'left') {
    const minX = Math.min(...selected.map((n) => n.position.x))
    for (const node of selected) updates.set(node.id, { x: Math.round(minX), y: node.position.y })
  } else if (kind === 'top') {
    const minY = Math.min(...selected.map((n) => n.position.y))
    for (const node of selected) updates.set(node.id, { x: node.position.x, y: Math.round(minY) })
  } else if (kind === 'center-y') {
    const avgY = selected.reduce((sum, n) => sum + n.position.y, 0) / selected.length
    for (const node of selected) updates.set(node.id, { x: node.position.x, y: Math.round(avgY) })
  } else if (kind === 'distribute-x') {
    const ordered = [...selected].sort((a, b) => a.position.x - b.position.x)
    const minX = ordered[0].position.x
    const maxX = ordered[ordered.length - 1].position.x
    const step = (maxX - minX) / (ordered.length - 1)
    ordered.forEach((node, idx) => {
      updates.set(node.id, { x: Math.round(minX + step * idx), y: node.position.y })
    })
  }

  return nodes.map((node) => {
    const nextPos = updates.get(node.id)
    return nextPos ? { ...node, position: nextPos } : node
  })
}

export interface UseWorkflowStudioCanvasActionsDeps {
  studioReadOnly: Readonly<Ref<boolean>>
  nodes: Ref<CanvasNode[]>
  edges: Ref<CanvasEdge[]>
  canvasNotes?: Ref<CanvasNote[]>
  highlightedRelNodeId?: Ref<string | null>
  selectedNodeId: Ref<string | null>
  selectedEdgeId: Ref<string | null>
  debugNodeId: Ref<string>
  copiedNode: Ref<CanvasNode | null>
  currentDebugNodeId: Ref<string>
  nodeTraceStates: ComputedRef<Record<string, WorkflowNodeTraceState>>
  canCopySelectedNode: ComputedRef<boolean>
  selectedNode: ComputedRef<CanvasNode | null>
  selectedEdge: ComputedRef<CanvasEdge | null>
  workflowExecutionPath: ComputedRef<Array<{ fromNodeId?: string; toNodeId?: string; route?: string; condition?: string }>>
  workflowHitEdgeKeys: ComputedRef<Set<string>>
  workflowExecutionSourceNodeIds: ComputedRef<Set<string>>
  getNodeDebugState: (nodeId: string) => WorkflowNodeTraceState | null
  getLastRouteForNode: (nodeId: string) => string
  markCanvasDirty: () => void
  syncJsonFromCanvas: () => void
  activeTab: Ref<string>
  fitView: (options?: { padding?: number; duration?: number }) => Promise<boolean> | void
  nextTick: (fn?: () => void) => Promise<void>
  nodeTypes: Ref<WorkflowGraphNodeTypeDescriptor[]>
  graphNodeTypeCapabilitiesLoaded: Ref<boolean>
}

export function useWorkflowStudioCanvasActions({
  studioReadOnly,
  nodes,
  edges,
  canvasNotes,
  highlightedRelNodeId,
  selectedNodeId,
  selectedEdgeId,
  debugNodeId,
  copiedNode,
  currentDebugNodeId,
  nodeTraceStates,
  canCopySelectedNode,
  selectedNode,
  selectedEdge,
  workflowExecutionPath,
  workflowHitEdgeKeys,
  workflowExecutionSourceNodeIds,
  getNodeDebugState,
  getLastRouteForNode,
  markCanvasDirty,
  syncJsonFromCanvas,
  activeTab,
  fitView,
  nextTick,
  nodeTypes,
  graphNodeTypeCapabilitiesLoaded,
}: UseWorkflowStudioCanvasActionsDeps) {
  function edgeKey(source?: string, target?: string) {
    return `${source || ''}->${target || ''}`
  }

  function edgeDisplayLabel(condition?: string, edge?: CanvasEdge | null) {
    const raw = (condition || '').trim()
    const normalized = raw.toLowerCase()
    const source = edge ? nodes.value.find((node) => node.id === edge.source) : null
    const loopSuffix = edge?.allowLoop === true
      ? `↻≤${Math.max(1, Math.min(32, Math.round(Number(edge.maxTraversals || 5))))}`
      : ''
    const withLoop = (base: string) => (loopSuffix ? (base ? `${base} · ${loopSuffix}` : `回边 ${loopSuffix}`) : base)
    if (!raw || normalized === 'always' || normalized === 'default') {
      const base = source?.data.kind === 'condition'
        || source?.data.kind === 'classifier'
        || source?.data.kind === 'approval'
        || source?.data.kind === 'loop'
        || isRequiredKnowledgeNode(source)
        || isRouteCapableInteractionNode(source)
        ? '默认'
        : ''
      return withLoop(base)
    }
    const labels: Record<string, string> = {
      success: '成功',
      error: '失败时',
      failure: '失败时',
      else: '其他分支',
      empty: '结果为空',
      not_empty: '有结果',
    }
    if (labels[normalized]) return withLoop(labels[normalized])
    if (normalized.startsWith('route:')) return withLoop(raw.slice('route:'.length).trim() || '分支')
    if (normalized.startsWith('contains:')) return withLoop(`包含 ${raw.slice('contains:'.length).trim()}`)
    if (normalized.startsWith('not_contains:')) return withLoop(`不含 ${raw.slice('not_contains:'.length).trim()}`)
    if (normalized.startsWith('equals:')) return withLoop(`等于 ${raw.slice('equals:'.length).trim()}`)
    if (normalized.startsWith('not_equals:')) return withLoop(`不等于 ${raw.slice('not_equals:'.length).trim()}`)
    return withLoop(raw)
  }

  function edgeRuntimeClass(edge: CanvasEdge, rawCondition?: string) {
    const condition = (rawCondition || edge.condition || edge.label || '').trim()
    const source = nodes.value.find((node) => node.id === edge.source)
    const route = getLastRouteForNode(edge.source)
    const classes: string[] = []
    const key = edgeKey(edge.source, edge.target)
    if (workflowHitEdgeKeys.value.has(key)) {
      classes.push('edge-route-hit')
    } else if (workflowExecutionPath.value.length && workflowExecutionSourceNodeIds.value.has(edge.source)) {
      classes.push('edge-route-miss')
    }
    if ((source?.data.kind === 'condition'
      || source?.data.kind === 'classifier'
      || source?.data.kind === 'approval'
      || isRequiredKnowledgeNode(source)
      || isRouteCapableInteractionNode(source)) && route) {
      let expected = condition.toLowerCase().startsWith('route:')
        ? condition.slice('route:'.length).trim()
        : condition === 'else' || condition === 'default'
          ? 'else'
          : ''
      if (source?.data.kind === 'interaction' && source.data.interactionConfig?.interactionType === 'CONFIRM_ACTION') {
        if (expected === 'approve') expected = 'confirm'
        else if (expected === 'deny') expected = 'reject'
      }
      if (expected) {
        classes.push(expected === route ? 'edge-route-hit' : 'edge-route-miss')
      }
    }
    const state = getNodeDebugState(edge.source)
    if (state?.status === 'error' && ['error', 'failure'].includes(condition.toLowerCase())) {
      classes.push('edge-route-hit')
    }
    if (state?.status === 'success' && condition.toLowerCase() === 'success') {
      classes.push('edge-route-hit')
    }
    return classes.join(' ')
  }

  function normalizeWorkflowEdge(edge: CanvasEdge): CanvasEdge {
    const nodesById = new Map(nodes.value.map((node) => [node.id, node]))
    const normalized = normalizeCanvasEdgeHandles(edge, nodesById)
    const condition = normalized.condition || normalized.label || 'always'
    return {
      ...normalized,
      condition,
      type: normalized.type || 'smoothstep',
      markerEnd: normalized.markerEnd || 'arrowclosed',
      interactionWidth: normalized.interactionWidth || 18,
      animated: normalized.animated ?? (isDynamicCondition(condition) || normalized.allowLoop === true),
      label: edgeDisplayLabel(condition, normalized) || undefined,
    }
  }

  function serializeWorkflowEdge(edge: CanvasEdge): CanvasEdge {
    return serializeCanvasEdge(normalizeWorkflowEdge(edge))
  }

  function activeRelatedGraph() {
    const focusId = highlightedRelNodeId?.value
    if (!focusId || !nodes.value.some((n) => n.id === focusId)) return null
    return computeRelatedGraph(focusId, nodes.value, edges.value)
  }

  function decorateWorkflowEdge(edge: CanvasEdge): CanvasEdge {
    const normalized = normalizeWorkflowEdge(edge)
    const rel = activeRelatedGraph()
    const relClass = rel
      ? (rel.relatedEdgeIds.has(normalized.id) ? 'edge-rel-active' : 'edge-rel-dimmed')
      : ''
    return {
      ...normalized,
      class: normalizeClass([
        serializeCanvasEdge(normalized).class,
        isErrorEdgeCondition(normalized.condition) ? 'edge-error-branch' : '',
        edgeRuntimeClass(normalized, normalized.condition),
        relClass,
      ]) || undefined,
    }
  }

  function decorateWorkflowNode(node: CanvasNode): CanvasNode {
    const classes = normalizeNodeClassNames(node.class)
      .filter((name) => !DECORATED_NODE_CLASSES.includes(name as typeof DECORATED_NODE_CLASSES[number]))
    const trace = nodeTraceStates.value[node.id]
    if (node.data.collapsed) classes.push('workflow-node-collapsed')
    if (currentDebugNodeId.value === node.id) classes.push('run-current')
    if (trace) classes.push(`run-${trace.status}`)
    const rel = activeRelatedGraph()
    if (rel) {
      if (node.id === rel.focusNodeId) classes.push('node-rel-focus')
      else if (rel.upstreamNodeIds.has(node.id)) classes.push('node-rel-upstream')
      else if (rel.downstreamNodeIds.has(node.id)) classes.push('node-rel-downstream')
      else classes.push('node-rel-dimmed')
    }
    const loopOwner = loopOwnerByBodyNodeId(nodes.value).get(node.id)
    if (loopOwner) classes.push('loop-body-member')
    const nextData = { ...node.data }
    if (loopOwner) nextData.loopOwnerId = loopOwner
    else delete nextData.loopOwnerId
    return {
      ...node,
      class: classes.length ? classes : undefined,
      data: nextData,
    }
  }

  function decorateWorkflowEdges() {
    edges.value = edges.value.map(decorateWorkflowEdge)
  }

  function refreshWorkflowNodeClasses() {
    nodes.value = nodes.value.map(decorateWorkflowNode)
    decorateWorkflowEdges()
  }

  function canvasSnapshot(): CanvasSnapshot {
    const notes = canvasNotes?.value || []
    return {
      version: 2,
      nodes: nodes.value.map(stripTransientNodeClasses),
      edges: edges.value.map(serializeWorkflowEdge),
      ...(notes.length ? { notes: notes.map((note) => ({ ...note, position: { ...note.position } })) } : {}),
    }
  }

  function onConnect(connection: {
    source?: string | null
    target?: string | null
    sourceHandle?: string | null
    targetHandle?: string | null
  }) {
    if (studioReadOnly.value || !connection.source || !connection.target) return
    if (connection.source === connection.target) {
      ElMessage.warning('节点不能连接到自身')
      return
    }
    const sourceNode = nodes.value.find((node) => node.id === connection.source)
    const sourceHandle = connection.sourceHandle || undefined
    const targetHandle = connection.targetHandle || undefined
    const condition = connectionCondition(sourceNode, sourceHandle)
    const duplicate = edges.value.some((existing) =>
      existing.source === connection.source
      && existing.target === connection.target
      && (existing.sourceHandle || undefined) === sourceHandle
      && (existing.condition || 'always') === condition,
    )
    if (duplicate) {
      ElMessage.info('已存在相同的连线')
      return
    }
    const edge = decorateWorkflowEdge({
      id: `e-${connection.source}-${connection.target}-${Date.now()}`,
      source: connection.source,
      target: connection.target,
      sourceHandle,
      targetHandle,
      condition,
      label: condition,
    })
    edges.value.push(edge)
    selectedEdgeId.value = edge.id
    selectedNodeId.value = null
    markCanvasDirty()
  }

  function copySelectedNode() {
    if (!canCopySelectedNode.value || !selectedNode.value) return
    copiedNode.value = cloneCanvasNode(selectedNode.value)
    ElMessage.success('节点已复制')
  }

  function pasteCopiedNode() {
    if (studioReadOnly.value) return
    if (!copiedNode.value) return
    const decision = resolveStudioNodeCreation(
      copiedNode.value.data.kind,
      nodeTypes.value,
      graphNodeTypeCapabilitiesLoaded.value,
      copiedNode.value.data.kind === 'interaction'
        ? copiedNode.value.data.interactionConfig?.interactionType
        : undefined,
    )
    if (!decision.allowed) {
      ElMessage.warning(decision.reason || '当前节点类型不可新增')
      return
    }
    if (copiedNode.value.data.kind === 'userInput' && nodes.value.some((n) => n.data.kind === 'userInput')) {
      ElMessage.warning('一个 Workflow 只能包含一个用户输入节点')
      return
    }
    const copy = cloneCanvasNode(copiedNode.value)
    const id = `${copy.data.kind}-${Date.now()}`
    copy.id = id
    copy.position = {
      x: copy.position.x + 48,
      y: copy.position.y + 48,
    }
    const existingAliases = new Set(nodes.value.map((n) => n.data.outputAlias?.trim()).filter(Boolean))
    let nextAlias = copy.data.outputAlias?.trim()
    if (nextAlias && existingAliases.has(nextAlias)) {
      let suffix = 1
      while (existingAliases.has(`${nextAlias}_copy${suffix > 1 ? suffix : ''}`)) suffix += 1
      nextAlias = `${nextAlias}_copy${suffix > 1 ? suffix : ''}`
    }
    const nextLoopConfig = copy.data.kind === 'loop' && copy.data.loopConfig
      ? {
          ...copy.data.loopConfig,
          bodyNodeIds: [],
          bodyEntry: '',
          bodyExit: '',
          outputAlias: nextAlias || copy.data.loopConfig.outputAlias,
        }
      : copy.data.loopConfig
    copy.data = {
      ...copy.data,
      label: `${copy.data.label || copy.data.kind} Copy`,
      source: 'CANVAS',
      ...(nextAlias ? { outputAlias: nextAlias } : {}),
      ...(nextLoopConfig ? { loopConfig: nextLoopConfig } : {}),
    }
    nodes.value.push(decorateWorkflowNode(copy))
    selectedNodeId.value = id
    selectedEdgeId.value = null
    debugNodeId.value = id
    markCanvasDirty()
    syncJsonFromCanvas()
    activeTab.value = 'visual'
    nextTick(() => fitView({ padding: 0.2, duration: 180 }))
  }

  function duplicateNodeById(nodeId: string) {
    if (studioReadOnly.value) return
    const target = nodes.value.find((node) => node.id === nodeId)
    if (!target || ['start', 'end'].includes(target.data.kind)) return
    copiedNode.value = cloneCanvasNode(target)
    pasteCopiedNode()
  }

  function deleteEdgeById(edgeId: string) {
    if (studioReadOnly.value || !edgeId) return
    const exists = edges.value.some((edge) => edge.id === edgeId)
    if (!exists) return
    edges.value = edges.value.filter((edge) => edge.id !== edgeId)
    if (selectedEdgeId.value === edgeId) selectedEdgeId.value = null
    markCanvasDirty()
    syncJsonFromCanvas()
  }

  function connectAppendedNode(sourceNodeId: string, targetNodeId: string, sourceHandle?: string) {
    if (studioReadOnly.value) return
    const sourceNode = nodes.value.find((node) => node.id === sourceNodeId)
    const condition = connectionCondition(sourceNode, sourceHandle)
    const edge = decorateWorkflowEdge({
      id: `e-${sourceNodeId}-${targetNodeId}-${Date.now()}`,
      source: sourceNodeId,
      target: targetNodeId,
      sourceHandle: sourceHandle || undefined,
      condition,
      label: condition,
    })
    edges.value.push(edge)
  }

  function insertNodeBetweenEdge(edgeId: string, newNode: CanvasNode, place?: (node: CanvasNode) => CanvasNode['position']) {
    if (studioReadOnly.value) return false
    const existing = edges.value.find((edge) => edge.id === edgeId)
    if (!existing) return false
    const sourceNode = nodes.value.find((node) => node.id === existing.source)
    const targetNode = nodes.value.find((node) => node.id === existing.target)
    if (sourceNode && targetNode) {
      newNode.position = {
        x: Math.round((sourceNode.position.x + targetNode.position.x) / 2),
        y: Math.round((sourceNode.position.y + targetNode.position.y) / 2),
      }
    }
    const stamp = Date.now()
    if (place) newNode.position = place(newNode)
    const firstCondition = existing.condition || 'always'
    const firstEdge = decorateWorkflowEdge({
      id: `e-${existing.source}-${newNode.id}-${stamp}`,
      source: existing.source,
      target: newNode.id,
      sourceHandle: existing.sourceHandle,
      condition: firstCondition,
      label: firstCondition,
    })
    const secondEdge = decorateWorkflowEdge({
      id: `e-${newNode.id}-${existing.target}-${stamp + 1}`,
      source: newNode.id,
      target: existing.target,
      condition: 'always',
      label: 'always',
    })
    nodes.value.push(decorateWorkflowNode(newNode))
    edges.value = [
      ...edges.value.filter((edge) => edge.id !== edgeId),
      firstEdge,
      secondEdge,
    ]
    selectedNodeId.value = newNode.id
    selectedEdgeId.value = null
    debugNodeId.value = newNode.id
    markCanvasDirty()
    syncJsonFromCanvas()
    return true
  }

  function deleteSelection() {
    if (studioReadOnly.value) return
    if (selectedEdge.value) {
      deleteEdgeById(selectedEdge.value.id)
      return
    }
    deleteSelectedNode()
  }

  function deleteNodeById(id: string) {
    if (studioReadOnly.value || !id) return
    const target = nodes.value.find((node) => node.id === id)
    if (!target) return
    if (['start', 'end'].includes(target.data.kind)) {
      ElMessage.warning('开始和结束节点不能删除')
      return
    }
    nodes.value = nodes.value
      .filter((node) => node.id !== id)
      .map((node) => {
        if (node.data.kind !== 'loop' || !node.data.loopConfig) return node
        const loop = node.data.loopConfig
        const bodyNodeIds = (loop.bodyNodeIds || []).filter((bodyId) => bodyId !== id)
        const bodyEntry = loop.bodyEntry === id ? (bodyNodeIds[0] || '') : loop.bodyEntry
        const bodyExit = loop.bodyExit === id
          ? (bodyNodeIds.includes(loop.bodyExit) ? loop.bodyExit : (bodyNodeIds[bodyNodeIds.length - 1] || bodyEntry || ''))
          : loop.bodyExit
        return {
          ...node,
          data: {
            ...node.data,
            loopConfig: {
              ...loop,
              bodyNodeIds,
              bodyEntry,
              bodyExit,
            },
          },
        }
      })
    edges.value = edges.value.filter((edge) => edge.source !== id && edge.target !== id)
    if (selectedNodeId.value === id) selectedNodeId.value = null
    selectedEdgeId.value = null
    markCanvasDirty()
    syncJsonFromCanvas()
  }

  function deleteSelectedNode() {
    if (!selectedNode.value) return
    deleteNodeById(selectedNode.value.id)
  }

  function syncSelectedEdgeLabel() {
    if (studioReadOnly.value) return
    if (!selectedEdge.value) return
    const condition = selectedEdge.value.condition?.trim() || ''
    selectedEdge.value.label = edgeDisplayLabel(condition, selectedEdge.value) || undefined
    selectedEdge.value.animated = isDynamicCondition(condition) || selectedEdge.value.allowLoop === true
    markCanvasDirty()
  }

  return {
    normalizeNodeClassNames,
    stripTransientNodeClasses,
    isRouteCondition,
    isSupportedCanvasCondition,
    previewEdgeLabel,
    edgeDisplayLabel,
    decorateWorkflowEdge,
    decorateWorkflowNode,
    refreshWorkflowNodeClasses,
    canvasSnapshot,
    serializeWorkflowEdge,
    onConnect,
    copySelectedNode,
    pasteCopiedNode,
    duplicateNodeById,
    deleteEdgeById,
    connectAppendedNode,
    insertNodeBetweenEdge,
    deleteSelection,
    deleteNodeById,
    deleteSelectedNode,
    syncSelectedEdgeLabel,
  }
}
