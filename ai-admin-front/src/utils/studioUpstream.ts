import type { CanvasEdge, CanvasNode } from '@/types/studio'

/**
 * Node ids whose outputs a node can read: everything reachable backwards over edges. A loop body node also
 * sees its loop node and everything upstream of it, because body nodes are linked by membership, not edges.
 */
export function upstreamNodeIds(nodeId: string, nodes: CanvasNode[], edges: CanvasEdge[]): Set<string> {
  const incoming = new Map<string, string[]>()
  for (const edge of edges) {
    if (!edge.source || !edge.target) continue
    const list = incoming.get(edge.target) || []
    list.push(edge.source)
    incoming.set(edge.target, list)
  }
  const seeds = [nodeId]
  for (const node of nodes) {
    if (node.data?.kind === 'loop' && (node.data.loopConfig?.bodyNodeIds || []).includes(nodeId)) {
      seeds.push(node.id)
    }
  }
  const result = new Set<string>()
  const queue = [...seeds]
  while (queue.length) {
    const current = queue.shift() as string
    for (const source of incoming.get(current) || []) {
      if (result.has(source)) continue
      result.add(source)
      queue.push(source)
    }
    if (current !== nodeId && !result.has(current)) result.add(current)
  }
  result.delete(nodeId)
  // A node strictly downstream of a LOOP can also read body node outputs produced by the loop;
  // inside the loop body itself, only body nodes strictly upstream via edges (already walked above) are visible.
  for (const node of nodes) {
    if (node.data?.kind !== 'loop' || !result.has(node.id)) continue
    const members = node.data.loopConfig?.bodyNodeIds || []
    if (members.includes(nodeId)) continue
    for (const member of members) {
      if (member && member !== nodeId) result.add(member)
    }
  }
  return result
}

export interface StudioRelatedGraph {
  focusNodeId: string
  upstreamNodeIds: Set<string>
  downstreamNodeIds: Set<string>
  relatedEdgeIds: Set<string>
}

/**
 * Computes upstream ancestors, downstream descendants, and edges along both paths for visual dependency highlight.
 */
export function computeRelatedGraph(
  focusNodeId: string,
  nodes: CanvasNode[],
  edges: CanvasEdge[],
): StudioRelatedGraph {
  const upstream = new Set<string>()
  const downstream = new Set<string>()
  const relatedEdgeIds = new Set<string>()

  const incoming = new Map<string, CanvasEdge[]>()
  const outgoing = new Map<string, CanvasEdge[]>()
  for (const edge of edges) {
    if (!edge.source || !edge.target) continue
    incoming.set(edge.target, [...(incoming.get(edge.target) || []), edge])
    outgoing.set(edge.source, [...(outgoing.get(edge.source) || []), edge])
  }

  const loopOwnerByMember = new Map<string, string>()
  const loopMembersByOwner = new Map<string, string[]>()
  for (const node of nodes) {
    if (node.data?.kind !== 'loop') continue
    const members = (node.data.loopConfig?.bodyNodeIds || []).filter(Boolean)
    loopMembersByOwner.set(node.id, members)
    for (const memberId of members) {
      loopOwnerByMember.set(memberId, node.id)
    }
  }

  const upQueue = [focusNodeId]
  const owner = loopOwnerByMember.get(focusNodeId)
  if (owner) {
    upstream.add(owner)
    upQueue.push(owner)
  }
  while (upQueue.length) {
    const current = upQueue.shift()!
    for (const edge of incoming.get(current) || []) {
      relatedEdgeIds.add(edge.id)
      if (edge.source !== focusNodeId && !upstream.has(edge.source)) {
        upstream.add(edge.source)
        upQueue.push(edge.source)
      }
    }
  }

  const downQueue = [focusNodeId]
  for (const memberId of loopMembersByOwner.get(focusNodeId) || []) {
    if (memberId !== focusNodeId && !downstream.has(memberId)) {
      downstream.add(memberId)
      downQueue.push(memberId)
    }
  }
  while (downQueue.length) {
    const current = downQueue.shift()!
    for (const edge of outgoing.get(current) || []) {
      relatedEdgeIds.add(edge.id)
      if (edge.target !== focusNodeId && !downstream.has(edge.target)) {
        downstream.add(edge.target)
        downQueue.push(edge.target)
      }
    }
  }

  upstream.delete(focusNodeId)
  downstream.delete(focusNodeId)
  return {
    focusNodeId,
    upstreamNodeIds: upstream,
    downstreamNodeIds: downstream,
    relatedEdgeIds,
  }
}
