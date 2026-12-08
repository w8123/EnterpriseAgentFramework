import assert from 'node:assert/strict'
import type { CanvasEdge, CanvasNode, CanvasNodeKind } from '@/types/studio'
import {
  autoLayoutWorkflowNodes,
  WORKFLOW_LAYOUT_COLUMN_GAP,
  type WorkflowNodeMeasurement,
} from './workflowAutoLayout'

function canvasNode(id: string, kind: CanvasNodeKind = 'tool'): CanvasNode {
  return {
    id,
    type: kind,
    position: { x: 0, y: 0 },
    data: { label: id, kind, configVersion: 2 },
  }
}

function canvasEdge(
  id: string,
  source: string,
  target: string,
  sourceHandle?: string,
): CanvasEdge {
  return { id, source, target, sourceHandle, type: 'smoothstep' }
}

function positionsById(nodes: CanvasNode[]) {
  return Object.fromEntries(nodes.map((node) => [node.id, node.position]))
}

function horizontalGap(
  left: CanvasNode,
  right: CanvasNode,
  measurements: Record<string, WorkflowNodeMeasurement>,
) {
  return right.position.x - left.position.x - measurements[left.id].width
}

function rectanglesOverlap(
  left: CanvasNode,
  right: CanvasNode,
  measurements: Record<string, WorkflowNodeMeasurement>,
) {
  const leftSize = measurements[left.id]
  const rightSize = measurements[right.id]
  return left.position.x < right.position.x + rightSize.width
    && left.position.x + leftSize.width > right.position.x
    && left.position.y < right.position.y + rightSize.height
    && left.position.y + leftSize.height > right.position.y
}

const linearNodes = [
  canvasNode('start', 'start'),
  canvasNode('input', 'userInput'),
  canvasNode('answer', 'answer'),
  canvasNode('end', 'end'),
]
const linearEdges = [
  canvasEdge('start-input', 'start', 'input'),
  canvasEdge('input-answer', 'input', 'answer'),
  canvasEdge('answer-end', 'answer', 'end'),
]
const linearMeasurements: Record<string, WorkflowNodeMeasurement> = {
  start: { width: 240, height: 142, sourceHandleCenters: { __default__: 71 } },
  input: {
    width: 240,
    height: 196,
    sourceHandleCenters: { __default__: 98 },
    targetHandleCenters: { __default__: 98 },
  },
  answer: {
    width: 240,
    height: 224,
    sourceHandleCenters: { __default__: 112 },
    targetHandleCenters: { __default__: 112 },
  },
  end: { width: 240, height: 142, targetHandleCenters: { __default__: 71 } },
}
const linearLayout = await autoLayoutWorkflowNodes(linearNodes, linearEdges, {
  measurements: linearMeasurements,
})
const linearById = new Map(linearLayout.map((node) => [node.id, node]))
const linearHandleCenters = linearLayout.map(
  (node) => node.position.y + linearMeasurements[node.id].height / 2,
)
assert.ok(
  Math.max(...linearHandleCenters) - Math.min(...linearHandleCenters) <= 1,
  `linear handle centers must align: ${linearHandleCenters.join(', ')}`,
)
for (let index = 1; index < linearLayout.length; index += 1) {
  assert.equal(
    horizontalGap(linearLayout[index - 1], linearLayout[index], linearMeasurements),
    WORKFLOW_LAYOUT_COLUMN_GAP,
    'linear cards must use equal boundary gaps',
  )
}

const branchNodes = [
  canvasNode('start', 'start'),
  canvasNode('router', 'classifier'),
  canvasNode('yes-node'),
  canvasNode('no-node'),
  canvasNode('merge', 'aggregate'),
  canvasNode('end', 'end'),
]
const branchEdges = [
  canvasEdge('start-router', 'start', 'router'),
  canvasEdge('router-yes', 'router', 'yes-node', 'yes'),
  canvasEdge('router-no', 'router', 'no-node', 'no'),
  canvasEdge('yes-merge', 'yes-node', 'merge'),
  canvasEdge('no-merge', 'no-node', 'merge'),
  canvasEdge('merge-end', 'merge', 'end'),
]
const branchMeasurements: Record<string, WorkflowNodeMeasurement> = {
  start: { width: 240, height: 150 },
  router: {
    width: 300,
    height: 180,
    sourceHandleCenters: { yes: 52, no: 128 },
    targetHandleCenters: { __default__: 90 },
  },
  'yes-node': { width: 240, height: 150 },
  'no-node': { width: 240, height: 190 },
  merge: { width: 240, height: 160 },
  end: { width: 240, height: 150 },
}
const branchLayout = await autoLayoutWorkflowNodes(branchNodes, branchEdges, {
  measurements: branchMeasurements,
})
const branchById = new Map(branchLayout.map((node) => [node.id, node]))
assert.ok(branchById.get('yes-node')!.position.y < branchById.get('no-node')!.position.y)
for (let leftIndex = 0; leftIndex < branchLayout.length; leftIndex += 1) {
  for (let rightIndex = leftIndex + 1; rightIndex < branchLayout.length; rightIndex += 1) {
    assert.equal(
      rectanglesOverlap(branchLayout[leftIndex], branchLayout[rightIndex], branchMeasurements),
      false,
      `${branchLayout[leftIndex].id} and ${branchLayout[rightIndex].id} must not overlap`,
    )
  }
}
const branchCenters = ['yes-node', 'no-node'].map((id) => {
  const node = branchById.get(id)!
  return node.position.y + branchMeasurements[id].height / 2
})
const branchMidpoint = (Math.min(...branchCenters) + Math.max(...branchCenters)) / 2
for (const id of ['router', 'merge']) {
  const node = branchById.get(id)!
  const center = node.position.y + branchMeasurements[id].height / 2
  assert.ok(
    Math.abs(center - branchMidpoint) <= 12,
    `${id} must be centered between branches: center=${center}, midpoint=${branchMidpoint}`,
  )
}

const cycleNodes = [
  canvasNode('start', 'start'),
  canvasNode('a'),
  canvasNode('b'),
  canvasNode('end', 'end'),
]
const cycleEdges = [
  canvasEdge('start-a', 'start', 'a'),
  canvasEdge('a-b', 'a', 'b'),
  canvasEdge('b-a', 'b', 'a', 'retry'),
  canvasEdge('b-end', 'b', 'end'),
]
const cycleMeasurements = Object.fromEntries(
  cycleNodes.map((node) => [node.id, { width: 240, height: 150 }]),
)
const cycleLayout = await Promise.race([
  autoLayoutWorkflowNodes(cycleNodes, cycleEdges, { measurements: cycleMeasurements }),
  new Promise<never>((_, reject) => setTimeout(() => reject(new Error('cycle layout timed out')), 2000)),
])
const cycleById = new Map(cycleLayout.map((node) => [node.id, node]))
assert.ok(cycleById.get('start')!.position.x < cycleById.get('a')!.position.x)
assert.ok(cycleById.get('a')!.position.x < cycleById.get('b')!.position.x)
assert.ok(cycleById.get('b')!.position.x < cycleById.get('end')!.position.x)

const disconnectedNodes = [...linearNodes, canvasNode('orphan')]
const disconnectedMeasurements: Record<string, WorkflowNodeMeasurement> = {
  ...linearMeasurements,
  orphan: { width: 240, height: 156 },
}
const disconnectedLayout = await autoLayoutWorkflowNodes(disconnectedNodes, linearEdges, {
  measurements: disconnectedMeasurements,
})
const orphan = disconnectedLayout.find((node) => node.id === 'orphan')!
const mainBottom = Math.max(
  ...disconnectedLayout
    .filter((node) => node.id !== 'orphan')
    .map((node) => node.position.y + disconnectedMeasurements[node.id].height),
)
assert.ok(orphan.position.y > mainBottom, 'disconnected nodes must be packed below the main graph')

const secondLayout = await autoLayoutWorkflowNodes(linearLayout, linearEdges, {
  measurements: linearMeasurements,
})
assert.deepEqual(positionsById(secondLayout), positionsById(linearLayout), 'layout must be idempotent')

const shuffledLayout = await autoLayoutWorkflowNodes(
  [linearNodes[2], linearNodes[0], linearNodes[3], linearNodes[1]],
  [linearEdges[2], linearEdges[0], linearEdges[1]],
  { measurements: linearMeasurements },
)
assert.deepEqual(positionsById(shuffledLayout), positionsById(linearLayout), 'input order must not affect positions')

// Regression 1: visual top-to-bottom branch order must win over alphabetical handle names
// and over downstream convergence pull (e.g. policy_consult above hardware/else, evidence above no_evidence).
const procurementIntent = canvasNode('intent', 'classifier')
procurementIntent.data.classifierConfig = {
  inputExpression: 'input',
  classes: [
    { id: 'policy_consult', label: '采购制度咨询', keywords: [] },
    { id: 'hardware', label: '硬件采购', keywords: [] },
    { id: 'software', label: '软件采购', keywords: [] },
    { id: 'service', label: '服务采购', keywords: [] },
  ],
  defaultRoute: 'else',
}
const procurementKb = canvasNode('kb', 'knowledge')
procurementKb.data.knowledgeConfig = {
  knowledgeBaseCodes: [],
  query: 'input',
  evidencePolicy: 'REQUIRED',
}
const procurementCond = canvasNode('cond', 'condition')
procurementCond.data.conditionConfig = {
  groups: [{ id: 'need_more', label: '缺少关键信息需补全', logic: 'AND', conditions: [] }],
  defaultRoute: 'else',
}
const procurementNodes = [
  canvasNode('start', 'start'),
  procurementIntent,
  procurementKb,
  canvasNode('policy_llm', 'llm'),
  canvasNode('policy_ans', 'answer'),
  canvasNode('fallback_ans', 'answer'),
  canvasNode('doc', 'documentExtract'),
  canvasNode('extract', 'llm'),
  canvasNode('clean', 'code'),
  procurementCond,
  canvasNode('inter', 'interaction'),
  canvasNode('approve', 'approval'),
  canvasNode('ans_ok', 'answer'),
  canvasNode('ans_rej', 'answer'),
  canvasNode('end', 'end'),
]
const procurementEdges = [
  canvasEdge('e-start-intent', 'start', 'intent'),
  canvasEdge('e-intent-policy', 'intent', 'kb', 'policy_consult'),
  canvasEdge('e-intent-hw', 'intent', 'doc', 'hardware'),
  canvasEdge('e-intent-sw', 'intent', 'doc', 'software'),
  canvasEdge('e-intent-svc', 'intent', 'doc', 'service'),
  canvasEdge('e-intent-else', 'intent', 'doc', 'else'),
  canvasEdge('e-kb-ev', 'kb', 'policy_llm', 'evidence'),
  canvasEdge('e-kb-no', 'kb', 'fallback_ans', 'no_evidence'),
  canvasEdge('e-llm-ans', 'policy_llm', 'policy_ans'),
  canvasEdge('e-fb-end', 'fallback_ans', 'end'),
  canvasEdge('e-doc-ext', 'doc', 'extract'),
  canvasEdge('e-ext-cln', 'extract', 'clean'),
  canvasEdge('e-cln-cnd', 'clean', 'cond'),
  canvasEdge('e-cnd-need', 'cond', 'inter', 'need_more'),
  canvasEdge('e-cnd-else', 'cond', 'approve', 'else'),
  canvasEdge('e-inter-cln', 'inter', 'clean'),
  canvasEdge('e-app-ok', 'approve', 'ans_ok', 'approved'),
  canvasEdge('e-app-rej', 'approve', 'ans_rej', 'rejected'),
  canvasEdge('e-ok-end', 'ans_ok', 'end'),
  canvasEdge('e-rej-end', 'ans_rej', 'end'),
]
const procurementMeasurements: Record<string, WorkflowNodeMeasurement> = {
  start: { width: 220, height: 120 },
  intent: {
    width: 300,
    height: 380,
    sourceHandleCenters: { policy_consult: 115, hardware: 170, software: 225, service: 280, else: 335 },
  },
  kb: {
    width: 240,
    height: 260,
    sourceHandleCenters: { evidence: 165, no_evidence: 220 },
  },
  policy_llm: { width: 240, height: 150 },
  policy_ans: { width: 240, height: 160 },
  fallback_ans: { width: 240, height: 160 },
  doc: { width: 240, height: 150 },
  extract: { width: 240, height: 150 },
  clean: { width: 240, height: 150 },
  cond: {
    width: 300,
    height: 240,
    sourceHandleCenters: { need_more: 145, else: 200 },
  },
  inter: { width: 240, height: 160 },
  approve: {
    width: 280,
    height: 200,
    sourceHandleCenters: { approved: 120, rejected: 175 },
  },
  ans_ok: { width: 240, height: 150 },
  ans_rej: { width: 240, height: 150 },
  end: { width: 220, height: 120 },
}

for (const [label, opts] of [
  ['measured handles', { measurements: procurementMeasurements }],
  ['unmeasured fallback handles', {}],
] as const) {
  const layout = await autoLayoutWorkflowNodes(procurementNodes, procurementEdges, opts)
  const byId = new Map(layout.map((node) => [node.id, node]))
  assert.ok(
    byId.get('kb')!.position.y < byId.get('doc')!.position.y,
    `${label}: policy_consult (kb) must stay above hardware/else (doc): kb=${byId.get('kb')!.position.y}, doc=${byId.get('doc')!.position.y}`,
  )
  assert.equal(
    byId.get('kb')!.position.x,
    byId.get('doc')!.position.x,
    `${label}: kb and doc should sit in the same column immediately after intent`,
  )
  assert.ok(
    byId.get('policy_llm')!.position.y < byId.get('fallback_ans')!.position.y,
    `${label}: evidence (policy_llm) must stay above no_evidence (fallback_ans): llm=${byId.get('policy_llm')!.position.y}, fb=${byId.get('fallback_ans')!.position.y}`,
  )
  assert.ok(
    byId.get('inter')!.position.y < byId.get('approve')!.position.y,
    `${label}: need_more (inter) must stay above else (approve): inter=${byId.get('inter')!.position.y}, approve=${byId.get('approve')!.position.y}`,
  )
  assert.ok(
    byId.get('ans_ok')!.position.y < byId.get('ans_rej')!.position.y,
    `${label}: approved (ans_ok) must stay above rejected (ans_rej)`,
  )
  if (opts.measurements) {
    const cleanCenter = byId.get('clean')!.position.y + procurementMeasurements.clean.height / 2
    const condCenter = byId.get('cond')!.position.y + procurementMeasurements.cond.height / 2
    assert.ok(
      Math.abs(cleanCenter - condCenter) <= 2,
      `${label}: clean and cond centers should align cleanly: clean=${cleanCenter}, cond=${condCenter}`,
    )
  }
}

assert.ok(linearById.get('start') && linearById.get('end'))
console.log('workflow auto layout assertions passed')
