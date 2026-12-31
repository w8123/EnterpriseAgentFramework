import { beforeEach, describe, expect, it, vi } from 'vitest'
import { computed, ref } from 'vue'
import type { WorkflowGraphNodeTypeDescriptor } from '@/types/agent'
import type { CanvasEdge, CanvasNode } from '@/types/studio'
import { connectionCondition, isSupportedCanvasCondition, useWorkflowStudioCanvasActions } from './useWorkflowStudioCanvasActions'

const elMessage = vi.hoisted(() => ({
  success: vi.fn(),
  error: vi.fn(),
  warning: vi.fn(),
  info: vi.fn(),
}))

vi.mock('element-plus', () => ({
  ElMessage: elMessage,
}))

function descriptor(
  partial: Partial<WorkflowGraphNodeTypeDescriptor> & Pick<WorkflowGraphNodeTypeDescriptor, 'type' | 'canvasKind'>,
): WorkflowGraphNodeTypeDescriptor {
  return {
    canvasCategory: 'flow',
    family: 'FLOW',
    retryable: false,
    maturity: 'STABLE',
    runtimeExecutable: true,
    publishable: true,
    studioEnabled: true,
    aiAuthoringEnabled: true,
    unavailableReason: null,
    ...partial,
  }
}

function canvasNode(kind: CanvasNode['data']['kind'], id = `${kind}-1`): CanvasNode {
  return {
    id,
    type: kind,
    position: { x: 100, y: 120 },
    data: {
      kind,
      label: kind,
      source: 'CANVAS',
      configVersion: 2,
      inputs: [],
      outputs: [],
    },
  }
}

function interactionNode(variant: 'PRESENT_OUTPUT' | 'COLLECT_INPUT'): CanvasNode {
  const node = canvasNode('interaction')
  node.data.interactionConfig = {
    interactionType: variant,
    title: variant,
    component: variant === 'PRESENT_OUTPUT' ? 'DETAIL' : 'FORM',
    fields: [],
    outputAlias: 'interaction_output',
  }
  return node
}

function createActions(overrides: Record<string, unknown> = {}) {
  const nodes = ref<CanvasNode[]>([])
  const edges = ref<CanvasEdge[]>([])
  const selectedNodeId = ref<string | null>(null)
  const selectedEdgeId = ref<string | null>(null)
  const debugNodeId = ref('')
  const copiedNode = ref<CanvasNode | null>(null)
  const markCanvasDirty = vi.fn()
  const syncJsonFromCanvas = vi.fn()
  const fitView = vi.fn()
  const nextTick = vi.fn(async (fn?: () => void) => {
    fn?.()
  })
  const nodeTypes = ref<WorkflowGraphNodeTypeDescriptor[]>([
    descriptor({ type: 'LLM', canvasKind: 'llm' }),
    descriptor({ type: 'TOOL', canvasKind: 'tool' }),
    descriptor({
      type: 'INTERACTION',
      canvasKind: 'interaction',
      maturity: 'STABLE',
      runtimeExecutable: true,
      publishable: false,
      studioEnabled: true,
      aiAuthoringEnabled: true,
      enabledVariants: ['PRESENT_OUTPUT'],
      unavailableReason: 'Only PRESENT_OUTPUT is enabled; pause/resume variants remain closed',
    }),
    descriptor({
      type: 'CODE',
      canvasKind: 'code',
      maturity: 'PLANNED',
      runtimeExecutable: false,
      publishable: false,
      studioEnabled: false,
      aiAuthoringEnabled: false,
      unavailableReason: 'Runtime Handler is not implemented for this node type',
    }),
  ])
  const graphNodeTypeCapabilitiesLoaded = ref(true)
  const deps = {
    studioReadOnly: ref(false),
    nodes,
    edges,
    selectedNodeId,
    selectedEdgeId,
    debugNodeId,
    copiedNode,
    currentDebugNodeId: ref(''),
    nodeTraceStates: computed(() => ({})),
    canCopySelectedNode: computed(() => true),
    selectedNode: computed(() => null),
    selectedEdge: computed(() => null),
    workflowExecutionPath: computed(() => []),
    workflowHitEdgeKeys: computed(() => new Set<string>()),
    workflowExecutionSourceNodeIds: computed(() => new Set<string>()),
    getNodeDebugState: () => null,
    getLastRouteForNode: () => '',
    markCanvasDirty,
    syncJsonFromCanvas,
    activeTab: ref('visual'),
    fitView,
    nextTick,
    nodeTypes,
    graphNodeTypeCapabilitiesLoaded,
    ...overrides,
  }
  const api = useWorkflowStudioCanvasActions(deps as any)
  return {
    api,
    nodes,
    edges,
    selectedNodeId,
    selectedEdgeId,
    debugNodeId,
    copiedNode,
    markCanvasDirty,
    syncJsonFromCanvas,
    fitView,
    nextTick,
    nodeTypes,
    graphNodeTypeCapabilitiesLoaded,
  }
}

describe('useWorkflowStudioCanvasActions pasteCopiedNode guard', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('blocks paste when catalog is unloaded and leaves canvas untouched', () => {
    const ctx = createActions()
    ctx.graphNodeTypeCapabilitiesLoaded.value = false
    ctx.copiedNode.value = canvasNode('llm')
    ctx.api.pasteCopiedNode()
    expect(ctx.nodes.value).toHaveLength(0)
    expect(ctx.edges.value).toHaveLength(0)
    expect(ctx.selectedNodeId.value).toBeNull()
    expect(ctx.selectedEdgeId.value).toBeNull()
    expect(ctx.debugNodeId.value).toBe('')
    expect(ctx.markCanvasDirty).not.toHaveBeenCalled()
    expect(ctx.syncJsonFromCanvas).not.toHaveBeenCalled()
    expect(ctx.fitView).not.toHaveBeenCalled()
    expect(elMessage.warning).toHaveBeenCalled()
  })

  it('blocks blocking INTERACTION paste while allowing PRESENT_OUTPUT paste', () => {
    const ctx = createActions()
    ctx.copiedNode.value = interactionNode('COLLECT_INPUT')
    ctx.api.pasteCopiedNode()
    expect(ctx.nodes.value).toHaveLength(0)
    expect(ctx.markCanvasDirty).not.toHaveBeenCalled()
    expect(ctx.syncJsonFromCanvas).not.toHaveBeenCalled()
    expect(ctx.fitView).not.toHaveBeenCalled()
    expect(elMessage.warning.mock.calls[0]?.[0]).toContain('仅开放')

    elMessage.warning.mockClear()
    ctx.copiedNode.value = interactionNode('PRESENT_OUTPUT')
    ctx.api.pasteCopiedNode()
    expect(ctx.nodes.value).toHaveLength(1)
    expect(ctx.nodes.value[0].data.interactionConfig?.interactionType).toBe('PRESENT_OUTPUT')
    expect(elMessage.warning).not.toHaveBeenCalled()
  })

  it('blocks PLANNED node paste', () => {
    const ctx = createActions()
    ctx.copiedNode.value = canvasNode('code')
    ctx.api.pasteCopiedNode()
    expect(ctx.nodes.value).toHaveLength(0)
    expect(ctx.markCanvasDirty).not.toHaveBeenCalled()
    expect(ctx.syncJsonFromCanvas).not.toHaveBeenCalled()
    expect(ctx.fitView).not.toHaveBeenCalled()
    expect(elMessage.warning.mock.calls[0]?.[0]).toContain('Runtime Handler')
  })

  it('copies the effective nested alias without changing the source', () => {
    const ctx = createActions()
    const node = interactionNode('PRESENT_OUTPUT')
    ctx.nodes.value.push(node)
    ctx.copiedNode.value = node
    ctx.api.pasteCopiedNode()
    expect(node.data.interactionConfig?.outputAlias).toBe('interaction_output')
    expect(ctx.nodes.value[1].data).toMatchObject({
      outputAlias: 'interaction_output_copy', interactionConfig: { outputAlias: 'interaction_output_copy' },
    })
  })

  it('keeps branch order, priority and the traversal limit on the source edge only', () => {
    const ctx = createActions()
    ctx.nodes.value.push(canvasNode('approval', 'a'), canvasNode('llm', 'b'))
    ctx.edges.value = [
      { id: 'loop', source: 'a', target: 'b', condition: 'route:approved', sourceHandle: 'approved',
        priority: 3, allowLoop: true, maxTraversals: 7 },
      { id: 'other', source: 'a', target: 'end', condition: 'else' },
    ]
    expect(ctx.api.insertNodeBetweenEdge('loop', canvasNode('llm', 'new'))).toBe(true)
    expect(ctx.edges.value[0]).toMatchObject({ target: 'new', priority: 3, sourceHandle: 'approved', condition: 'route:approved', allowLoop: true, maxTraversals: 7 })
    expect(ctx.edges.value[1]).toMatchObject({ source: 'new', target: 'b', condition: 'always' })
    expect(ctx.edges.value[1].allowLoop).not.toBe(true)
    expect(ctx.edges.value[2].id).toBe('other')
  })

  it.each(['contains:', 'not_contains:', 'equals:', 'not_equals:'])('rejects unsupported %s predicates', prefix => {
    expect(isSupportedCanvasCondition(prefix + 'x')).toBe(false)
  })

  it('allows STABLE LLM paste once and mutates canvas correctly', async () => {
    const ctx = createActions()
    ctx.copiedNode.value = canvasNode('llm', 'llm-src')
    ctx.api.pasteCopiedNode()
    expect(ctx.nodes.value).toHaveLength(1)
    expect(ctx.nodes.value[0].data.kind).toBe('llm')
    expect(ctx.nodes.value[0].data.label).toContain('Copy')
    expect(ctx.nodes.value[0].id).not.toBe('llm-src')
    expect(ctx.selectedNodeId.value).toBe(ctx.nodes.value[0].id)
    expect(ctx.selectedEdgeId.value).toBeNull()
    expect(ctx.debugNodeId.value).toBe(ctx.nodes.value[0].id)
    expect(ctx.markCanvasDirty).toHaveBeenCalledTimes(1)
    expect(ctx.syncJsonFromCanvas).toHaveBeenCalledTimes(1)
    expect(ctx.nextTick).toHaveBeenCalledTimes(1)
    expect(ctx.fitView).toHaveBeenCalledTimes(1)
  })
})

describe('knowledge evidence branch conditions', () => {
  it('uses explicit evidence routes only for REQUIRED knowledge nodes', () => {
    const knowledge = canvasNode('knowledge')
    knowledge.data.knowledgeConfig = {
      knowledgeBaseCodes: ['kb_demo'],
      query: 'input',
      topK: 5,
      similarityThreshold: 0.5,
      searchMode: 'hybrid',
      rerankEnabled: true,
      evidencePolicy: 'REQUIRED',
    }

    expect(connectionCondition(knowledge, 'evidence')).toBe('route:evidence')
    expect(connectionCondition(knowledge, 'no_evidence')).toBe('route:no_evidence')

    knowledge.data.knowledgeConfig.evidencePolicy = 'OPTIONAL'
    expect(connectionCondition(knowledge, 'no_evidence')).toBe('always')
  })

  it('resolves route conditions for HUMAN_APPROVAL timeout and INTERACTION CONFIRM_ACTION / USER_CHOICE handles', () => {
    const approval = canvasNode('approval')
    approval.data.approvalConfig = {
      title: '确认',
      prompt: '确认执行',

      timeoutSeconds: 1800,
      onTimeout: 'route_timeout',
    }
    expect(connectionCondition(approval, 'timeout')).toBe('route:timeout')

    const confirmIx = canvasNode('interaction')
    confirmIx.data.interactionConfig = {
      interactionType: 'CONFIRM_ACTION',
      title: '确认',
      component: 'CONFIRM',
      fields: [],
      outputAlias: 'confirm_out',
    }
    expect(connectionCondition(confirmIx, 'confirm')).toBe('route:confirm')
    expect(connectionCondition(confirmIx, 'reject')).toBe('route:reject')

    const choiceIx = canvasNode('interaction')
    choiceIx.data.interactionConfig = {
      interactionType: 'USER_CHOICE',
      title: '选择',
      component: 'CHOICE',
      fields: [],
      options: [{ value: 'opt_1', label: '选项1', route: 'custom_1' }],
      outputAlias: 'choice_out',
    }
    expect(connectionCondition(choiceIx, 'custom_1')).toBe('route:custom_1')

    choiceIx.data.interactionConfig.component = 'MULTI_SELECT'
    expect(connectionCondition(choiceIx, 'custom_1')).toBe('always')
  })
})
