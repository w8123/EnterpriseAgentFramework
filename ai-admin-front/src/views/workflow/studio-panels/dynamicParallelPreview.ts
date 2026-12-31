import type { CanvasEdge, CanvasNode } from '@/types/studio'
import { normalizeLoopConfig } from '@/utils/studio/defaults'

function reachable(start: string, next: Map<string, Set<string>>) {
  const seen = new Set([start])
  // Set iteration visits newly added targets once, including on cyclic graphs.
  for (const id of seen) {
    for (const target of next.get(id) || []) seen.add(target)
  }
  return seen
}

/** Match GraphSpecParallelPlan.buildDynamicMapPlan without pinning an inferred join. */
export function dynamicParallelPreview(
  nodeId: string | undefined,
  nodes: CanvasNode[],
  edges: CanvasEdge[],
  explicitJoin?: string,
) {
  const graph = nodes.filter(n => n.data.kind !== 'start' && n.data.kind !== 'end')
  const byId = new Map(graph.map(n => [n.id, n]))
  const outgoing = edges.filter(e => e.source === nodeId && byId.has(e.target))
  const entries = new Set(outgoing.map(e => e.target))
  const preview = {
    entryCount: entries.size,
    joinId: '',
    candidates: [] as CanvasNode[],
    workers: [] as CanvasNode[],
    warning: '',
  }
  if (entries.size !== 1) {
    preview.warning = '动态集合扇出需要连接到一个模板工作入口。'
    return preview
  }

  // A loop is one worker step. Loop-back edges and internal body edges are not successors.
  const body = new Set<string>()
  for (const { data } of graph) {
    if (data.kind !== 'loop' || !data.loopConfig) continue
    for (const id of normalizeLoopConfig(data.loopConfig).bodyNodeIds) body.add(id.trim())
  }
  const next = new Map<string, Set<string>>()
  for (const node of graph) {
    if (body.has(node.id)) continue
    const policy = node.data.errorPolicy
    const fallback = policy?.strategy === 'FALLBACK' && policy.fallbackNodeId?.trim()
    next.set(node.id, new Set(fallback && byId.has(fallback) ? [fallback] : []))
  }
  for (const edge of edges) {
    if (!edge.allowLoop && next.has(edge.target)) next.get(edge.source)?.add(edge.target)
  }

  const entry = outgoing[0].target
  const downstream = reachable(entry, next)
  preview.candidates = graph.filter(n => n.id !== nodeId && n.id !== entry && downstream.has(n.id))
  const targets = next.get(entry)
  const join = explicitJoin || (targets?.size === 1 ? [...targets][0] : '')
  if (!preview.candidates.some(n => n.id === join)) {
    preview.warning = explicitJoin
      ? '所选汇合节点无法从模板入口到达，请重新选择或清空。'
      : '模板入口没有唯一的下游节点，请检查连线或手动选择汇合节点。'
    return preview
  }

  preview.joinId = join
  const afterJoin = reachable(join, next)
  const branch = new Set([...downstream].filter(id => id !== nodeId && !afterJoin.has(id)))
  preview.workers = [...branch].map(id => byId.get(id)!)
  if (outgoing.some(e => !['', 'always', 'success'].includes((e.condition || e.label || '').trim().toLowerCase()))) {
    preview.warning = '从并行节点到模板入口的连线不能设置分支条件。'
  }
  for (const worker of preview.workers) {
    const successors = next.get(worker.id)
    if (!successors?.size || [...successors].some(id => id !== join && !branch.has(id))) {
      preview.warning = `工作节点「${worker.data.label || worker.id}」存在未通向汇合节点的路径，请检查连线。`
      break
    }
  }
  return preview
}
