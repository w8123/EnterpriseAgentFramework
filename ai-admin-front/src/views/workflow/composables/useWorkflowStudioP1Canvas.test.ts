import { computed, nextTick, ref } from 'vue'
import { describe, expect, it, vi } from 'vitest'
import type { CanvasEdge, CanvasNode, CanvasNote } from '@/types/studio'
import { ERROR_BRANCH_HANDLE_ID, normalizeCanvasEdgeHandles } from '@/utils/studio'
import { canvasLayoutFromSnapshot, overlayCanvasLayout, parseCanvasLayout } from '@/utils/studio/canvasLayout'
import {
  canAddNodeToLoopBody,
  computeLoopContainerFrames,
  defaultLoopConfig,
  findLoopFrameContainingPoint,
} from '@/utils/studioLoop'
import { computeRelatedGraph } from '@/utils/studioUpstream'
import { availableWorkflowPosition, WORKFLOW_LAYOUT_ROW_GAP } from '@/utils/workflowAutoLayout'
import { createWorkflowCanvasNode } from '@/utils/workflowStudio'
import {
  alignCanvasNodes,
  connectionCondition,
  useWorkflowStudioCanvasActions,
} from './useWorkflowStudioCanvasActions'

function makeNode(id: string, kind: CanvasNode['data']['kind'], x: number, y: number, extra: Partial<CanvasNode['data']> = {}): CanvasNode {
  return {
    id,
    type: kind,
    position: { x, y },
    data: { label: id, kind, configVersion: 2, ...extra } as CanvasNode['data'],
  }
}

describe('P1 Studio canvas capabilities', () => {
  it('assigns a free code output alias and matching port when inserting a plugin into an existing flow', () => {
    const studio = { workflowId: 'fixture', status: 'DRAFT' as const,
      graphSpecJson: JSON.stringify({ schemaVersion: 2, nodes: [], edges: [], entryNodeId: '', exitNodeIds: [] }) }
    const position = { x: 320, y: 420 }
    const first = createWorkflowCanvasNode('code', position, studio)
    const second = makeNode('a', 'llm', 100, 100, { outputAlias: 'code_output_2' })
    const next = createWorkflowCanvasNode('code', position, studio, [first, second])
    expect(first.data.outputAlias).toBe('code_output')
    expect(next.data.outputAlias).toBe('code_output_3')
    expect(next.data.outputs?.[0]).toMatchObject({ id: 'code_output_3', name: 'code_output_3' })
  })

  it('places a plugin code node below occupied rows without moving existing cards or filling unrelated columns', () => {
    const node = makeNode('plugin', 'code', 340, 250)
    const cards = [makeNode('second', 'llm', 400, 480), makeNode('input', 'userInput', 320, 220),
      makeNode('other', 'code', 800, 700)]
    const before = JSON.stringify(cards)
    expect(availableWorkflowPosition(node, cards, () => ({ width: 240, height: 185 })))
      .toEqual({ x: 340, y: 480 + 185 + WORKFLOW_LAYOUT_ROW_GAP })
    expect(availableWorkflowPosition(node, [cards[2]])).toEqual(node.position)
    expect(JSON.stringify(cards)).toBe(before)
  })

  it('maps __error__ handle to error condition and normalizes existing error edges to __error__', () => {
    const httpNode = makeNode('http_1', 'http', 100, 100)
    expect(connectionCondition(httpNode, ERROR_BRANCH_HANDLE_ID)).toBe('error')

    const nodesById = new Map<string, CanvasNode>([['http_1', httpNode]])
    const normalized = normalizeCanvasEdgeHandles(
      { id: 'e1', source: 'http_1', target: 'fallback_1', condition: 'error' },
      nodesById,
    )
    expect(normalized.sourceHandle).toBe(ERROR_BRANCH_HANDLE_ID)
  })

  it('inserts a node between an existing edge preserving condition and sourceHandle', () => {
    const nodes = ref<CanvasNode[]>([
      makeNode('start', 'start', 0, 100),
      makeNode('cond_1', 'condition', 200, 100),
      makeNode('end', 'end', 600, 100),
    ])
    const edges = ref<CanvasEdge[]>([
      { id: 'e-cond-end', source: 'cond_1', target: 'end', sourceHandle: 'vip', condition: 'route:vip' },
    ])
    const selectedNodeId = ref<string | null>(null)
    const selectedEdgeId = ref<string | null>(null)
    const actions = useWorkflowStudioCanvasActions({
      studioReadOnly: ref(false),
      nodes,
      edges,
      selectedNodeId,
      selectedEdgeId,
      debugNodeId: ref(''),
      copiedNode: ref(null),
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
      markCanvasDirty: vi.fn(),
      syncJsonFromCanvas: vi.fn(),
      activeTab: ref('visual'),
      fitView: vi.fn(),
      nextTick,
      nodeTypes: ref([]),
      graphNodeTypeCapabilitiesLoaded: ref(true),
    })

    const inserted = makeNode('llm_mid', 'llm', 0, 0)
    expect(actions.insertNodeBetweenEdge('e-cond-end', inserted)).toBe(true)
    expect(nodes.value.find((n) => n.id === 'llm_mid')?.position).toEqual({ x: 400, y: 100 })
    expect(edges.value.some((e) => e.id === 'e-cond-end')).toBe(false)
    expect(edges.value.find((e) => e.source === 'cond_1' && e.target === 'llm_mid')?.condition).toBe('route:vip')
    expect(edges.value.find((e) => e.source === 'llm_mid' && e.target === 'end')?.condition).toBe('always')
  })

  it('aligns and horizontally distributes multi-selected nodes', () => {
    const sample = [
      makeNode('a', 'llm', 100, 50),
      makeNode('b', 'tool', 400, 170),
      makeNode('c', 'http', 220, 110),
    ]
    const targetIds = new Set(['a', 'b', 'c'])
    expect(alignCanvasNodes(sample, targetIds, 'left').map((n) => n.position.x)).toEqual([100, 100, 100])
    expect(alignCanvasNodes(sample, targetIds, 'top').map((n) => n.position.y)).toEqual([50, 50, 50])
    expect(alignCanvasNodes(sample, targetIds, 'center-y').map((n) => n.position.y)).toEqual([110, 110, 110])
    const distributed = alignCanvasNodes(sample, targetIds, 'distribute-x')
    expect(distributed.find((n) => n.id === 'a')?.position.x).toBe(100)
    expect(distributed.find((n) => n.id === 'c')?.position.x).toBe(250)
    expect(distributed.find((n) => n.id === 'b')?.position.x).toBe(400)
  })

  it('computes upstream, downstream, and related edges for dependency path highlighting', () => {
    const nodes = [
      makeNode('start', 'start', 0, 0),
      makeNode('n1', 'llm', 200, 0),
      makeNode('n2', 'tool', 400, 0),
      makeNode('side', 'http', 400, 200),
      makeNode('end', 'end', 600, 0),
    ]
    const edges: CanvasEdge[] = [
      { id: 'e1', source: 'start', target: 'n1' },
      { id: 'e2', source: 'n1', target: 'n2' },
      { id: 'e3', source: 'n2', target: 'end' },
      { id: 'e4', source: 'start', target: 'side' },
    ]
    const rel = computeRelatedGraph('n2', nodes, edges)
    expect(Array.from(rel.upstreamNodeIds).sort()).toEqual(['n1', 'start'])
    expect(Array.from(rel.downstreamNodeIds)).toEqual(['end'])
    expect(Array.from(rel.relatedEdgeIds).sort()).toEqual(['e1', 'e2', 'e3'])
    expect(rel.upstreamNodeIds.has('side')).toBe(false)
  })

  it('computes loop container bounding frame, hit-tests drag points, and checks body eligibility', () => {
    const loopNode = makeNode('loop_1', 'loop', 100, 100, {
      loopConfig: {
        ...defaultLoopConfig(),
        collection: 'params.items',
        bodyNodeIds: ['body_1'],
        bodyEntry: 'body_1',
        bodyExit: 'body_1',
      },
    })
    const bodyNode = makeNode('body_1', 'llm', 420, 120)
    const outsideNode = makeNode('tool_2', 'tool', 450, 150)
    const nodes = [loopNode, bodyNode, outsideNode]
    const frames = computeLoopContainerFrames(nodes)
    expect(frames).toHaveLength(1)
    expect(frames[0].width).toBeGreaterThan(560)
    expect(frames[0].entryPath).toContain('M ')
    expect(frames[0].returnPath).toContain('M ')
    expect(findLoopFrameContainingPoint(frames, { x: 450, y: 150 })?.loopNodeId).toBe('loop_1')
    expect(canAddNodeToLoopBody(outsideNode, 'loop_1', nodes)).toBe(true)
    expect(canAddNodeToLoopBody(makeNode('start', 'start', 0, 0), 'loop_1', nodes)).toBe(false)
  })

  it('round-trips sticky notes in canvas_json layout document without leaking into GraphSpec', () => {
    const notes: CanvasNote[] = [
      { id: 'note-1', position: { x: 120, y: 80 }, text: '接口限流说明', color: 'blue', width: 260, height: 160 },
    ]
    const snapshot = {
      version: 2 as const,
      nodes: [makeNode('start', 'start', 0, 0)],
      edges: [],
      notes,
    }
    const layoutJson = JSON.stringify(canvasLayoutFromSnapshot(snapshot))
    const parsed = parseCanvasLayout(layoutJson)
    expect(parsed.notes).toEqual(notes)
    const overlaid = overlayCanvasLayout({ version: 2, nodes: snapshot.nodes, edges: [] }, parsed)
    expect(overlaid.notes).toEqual(notes)
  })
})
