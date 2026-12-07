import type { CanvasNode, CanvasNodeKind, LoopNodeConfig } from '@/types/studio'

export interface LoopBodyCandidate {
  id: string
  label: string
  kind: CanvasNodeKind
}

const FORBIDDEN_BODY_KINDS = new Set<CanvasNodeKind>([
  'start',
  'end',
  'loop',
  'interaction',
  'approval',
  'parallel',
])

function nodeLabel(node: CanvasNode): string {
  const name = node.data?.label?.trim() || node.id
  const kind = node.data?.kind || 'unknown'
  return `${name} · ${kind} · ${node.id}`
}

/** Nodes already claimed by another LOOP body. */
export function occupiedLoopBodyNodeIds(nodes: CanvasNode[], exceptLoopId?: string): Set<string> {
  const occupied = new Set<string>()
  for (const node of nodes || []) {
    if (node.data?.kind !== 'loop') continue
    if (exceptLoopId && node.id === exceptLoopId) continue
    for (const bodyId of node.data.loopConfig?.bodyNodeIds || []) {
      if (bodyId) occupied.add(bodyId)
    }
    const entry = node.data.loopConfig?.bodyEntry
    const exit = node.data.loopConfig?.bodyExit
    if (entry) occupied.add(entry)
    if (exit) occupied.add(exit)
  }
  return occupied
}

export function listLoopBodyCandidates(input: {
  loopNodeId: string
  nodes: CanvasNode[]
}): LoopBodyCandidate[] {
  const occupied = occupiedLoopBodyNodeIds(input.nodes, input.loopNodeId)
  return (input.nodes || [])
    .filter((node) => {
      if (!node?.id || node.id === input.loopNodeId) return false
      const kind = node.data?.kind
      if (!kind || FORBIDDEN_BODY_KINDS.has(kind)) return false
      if (occupied.has(node.id)) return false
      return true
    })
    .map((node) => ({
      id: node.id,
      kind: node.data.kind,
      label: nodeLabel(node),
    }))
}

export function syncLoopBodyMembership(input: {
  loopNodeId: string
  nodes: CanvasNode[]
  loopConfig: LoopNodeConfig
}): LoopNodeConfig {
  // Avoid wiping persisted membership when canvas nodes are not yet loaded.
  if (!input.nodes?.length) {
    return {
      ...input.loopConfig,
      mode: input.loopConfig.mode === 'WHILE' ? 'WHILE' : 'FOREACH',
      maxIterations: normalizeMaxIterations(input.loopConfig.maxIterations, input.loopConfig.mode),
    }
  }
  const occupied = occupiedLoopBodyNodeIds(input.nodes, input.loopNodeId)
  const existing = new Map((input.nodes || []).map((node) => [node.id, node]))
  const bodyNodeIds = Array.from(new Set(input.loopConfig.bodyNodeIds || []))
    .filter((id) => {
      if (!id || id === input.loopNodeId) return false
      const node = existing.get(id)
      if (!node) return false
      const kind = node.data?.kind
      if (!kind || FORBIDDEN_BODY_KINDS.has(kind)) return false
      if (occupied.has(id)) return false
      return true
    })
  let bodyEntry = input.loopConfig.bodyEntry || ''
  let bodyExit = input.loopConfig.bodyExit || ''
  if (bodyEntry && !bodyNodeIds.includes(bodyEntry)) bodyEntry = ''
  if (bodyExit && !bodyNodeIds.includes(bodyExit)) bodyExit = ''
  if (!bodyEntry && bodyNodeIds.length) bodyEntry = bodyNodeIds[0]
  if (!bodyExit && bodyNodeIds.length) bodyExit = bodyNodeIds[bodyNodeIds.length - 1]
  return {
    ...input.loopConfig,
    mode: input.loopConfig.mode === 'WHILE' ? 'WHILE' : 'FOREACH',
    maxIterations: normalizeMaxIterations(input.loopConfig.maxIterations, input.loopConfig.mode),
    bodyNodeIds,
    bodyEntry,
    bodyExit,
  }
}

export function normalizeMaxIterations(raw: unknown, mode?: string): number {
  const whileMode = mode === 'WHILE'
  const value = typeof raw === 'number' ? raw : Number(raw)
  if (!Number.isFinite(value) || value < 1) return whileMode ? 10 : 100
  if (value > (whileMode ? 50 : 1000)) return whileMode ? 50 : 1000
  return Math.floor(value)
}

export function loopOwnerByBodyNodeId(nodes: CanvasNode[]): Map<string, string> {
  const owner = new Map<string, string>()
  for (const node of nodes || []) {
    if (node.data?.kind !== 'loop') continue
    for (const bodyId of node.data.loopConfig?.bodyNodeIds || []) {
      if (!bodyId) continue
      if (!owner.has(bodyId)) owner.set(bodyId, node.id)
    }
  }
  return owner
}

export function defaultLoopConfig(): LoopNodeConfig {
  return {
    mode: 'FOREACH',
    collection: '',
    itemAlias: 'item',
    indexAlias: 'index',
    outputAlias: 'loop_results',
    bodyOutput: 'lastOutput',
    maxIterations: 100,
    bodyEntry: '',
    bodyExit: '',
    bodyNodeIds: [],
  }
}

export interface LoopNodeBox {
  width: number
  height: number
}

export interface LoopContainerFrame {
  loopNodeId: string
  label: string
  mode: 'FOREACH' | 'WHILE'
  bodyNodeIds: string[]
  bodyEntry: string
  bodyExit: string
  x: number
  y: number
  width: number
  height: number
  entryPath: string
  returnPath: string
}

const LOOP_DEFAULT_WIDTH = 240
const LOOP_DEFAULT_HEIGHT = 160
const LOOP_FRAME_HEADER_HEIGHT = 48
const LOOP_FRAME_PADDING_X = 28
const LOOP_FRAME_PADDING_BOTTOM = 30
const LOOP_EMPTY_ZONE_EXTRA_WIDTH = 280

function resolveNodeBox(node: CanvasNode, measurements?: Record<string, LoopNodeBox>): LoopNodeBox {
  const measured = measurements?.[node.id]
  if (measured && measured.width > 0 && measured.height > 0) return measured
  if (node.data?.collapsed) return { width: 190, height: 64 }
  const isWide = node.data?.kind === 'classifier'
  return { width: isWide ? 300 : LOOP_DEFAULT_WIDTH, height: LOOP_DEFAULT_HEIGHT }
}

export function canAddNodeToLoopBody(node: CanvasNode, loopNodeId: string, nodes: CanvasNode[]): boolean {
  if (!node?.id || node.id === loopNodeId) return false
  const kind = node.data?.kind
  if (!kind || FORBIDDEN_BODY_KINDS.has(kind) || kind === 'userInput') return false
  const occupied = occupiedLoopBodyNodeIds(nodes, loopNodeId)
  return !occupied.has(node.id)
}

export function computeLoopContainerFrames(
  nodes: CanvasNode[],
  measurements?: Record<string, LoopNodeBox>,
): LoopContainerFrame[] {
  const byId = new Map((nodes || []).map((node) => [node.id, node]))
  const frames: LoopContainerFrame[] = []
  for (const loopNode of nodes || []) {
    if (loopNode.data?.kind !== 'loop') continue
    const cfg = loopNode.data.loopConfig
    const bodyNodeIds = (cfg?.bodyNodeIds || []).filter((id) => byId.has(id) && id !== loopNode.id)
    const loopBox = resolveNodeBox(loopNode, measurements)
    const memberNodes = bodyNodeIds.map((id) => byId.get(id)!).filter(Boolean)

    let minX = loopNode.position.x
    let minY = loopNode.position.y
    let maxX = loopNode.position.x + loopBox.width
    let maxY = loopNode.position.y + loopBox.height

    for (const member of memberNodes) {
      const box = resolveNodeBox(member, measurements)
      minX = Math.min(minX, member.position.x)
      minY = Math.min(minY, member.position.y)
      maxX = Math.max(maxX, member.position.x + box.width)
      maxY = Math.max(maxY, member.position.y + box.height)
    }

    if (!memberNodes.length) {
      maxX = Math.max(maxX, loopNode.position.x + loopBox.width + LOOP_EMPTY_ZONE_EXTRA_WIDTH)
      maxY = Math.max(maxY, loopNode.position.y + Math.max(loopBox.height, 168))
    }

    const x = Math.round(minX - LOOP_FRAME_PADDING_X)
    const y = Math.round(minY - LOOP_FRAME_HEADER_HEIGHT)
    const width = Math.round(maxX - minX + LOOP_FRAME_PADDING_X * 2)
    const height = Math.round(maxY - minY + LOOP_FRAME_HEADER_HEIGHT + LOOP_FRAME_PADDING_BOTTOM)

    const bodyEntryId = cfg?.bodyEntry && byId.has(cfg.bodyEntry) ? cfg.bodyEntry : (bodyNodeIds[0] || '')
    const bodyExitId = cfg?.bodyExit && byId.has(cfg.bodyExit) ? cfg.bodyExit : (bodyNodeIds[bodyNodeIds.length - 1] || '')
    const entryNode = bodyEntryId ? byId.get(bodyEntryId) : undefined
    const exitNode = bodyExitId ? byId.get(bodyExitId) : undefined

    let entryPath = ''
    if (entryNode) {
      const entryBox = resolveNodeBox(entryNode, measurements)
      const sx = loopNode.position.x + loopBox.width - x
      const sy = loopNode.position.y + loopBox.height / 2 - y
      const tx = entryNode.position.x - x
      const ty = entryNode.position.y + entryBox.height / 2 - y
      const mx = Math.round((sx + tx) / 2)
      entryPath = `M ${sx} ${sy} C ${mx} ${sy}, ${mx} ${ty}, ${tx} ${ty}`
    }

    let returnPath = ''
    if (exitNode) {
      const exitBox = resolveNodeBox(exitNode, measurements)
      const sx = exitNode.position.x + exitBox.width / 2 - x
      const sy = exitNode.position.y + exitBox.height - y
      const tx = loopNode.position.x + loopBox.width / 2 - x
      const ty = loopNode.position.y + loopBox.height - y
      const bottomY = Math.max(sy, ty) + 18
      returnPath = `M ${sx} ${sy} C ${sx} ${bottomY}, ${tx} ${bottomY}, ${tx} ${ty}`
    }

    frames.push({
      loopNodeId: loopNode.id,
      label: loopNode.data.label || loopNode.id,
      mode: cfg?.mode === 'WHILE' ? 'WHILE' : 'FOREACH',
      bodyNodeIds,
      bodyEntry: bodyEntryId,
      bodyExit: bodyExitId,
      x,
      y,
      width,
      height,
      entryPath,
      returnPath,
    })
  }
  return frames
}

export function findLoopFrameContainingPoint(
  frames: LoopContainerFrame[],
  point: { x: number; y: number },
): LoopContainerFrame | null {
  for (const frame of frames) {
    if (
      point.x >= frame.x
      && point.x <= frame.x + frame.width
      && point.y >= frame.y
      && point.y <= frame.y + frame.height
    ) {
      return frame
    }
  }
  return null
}

export function findOwnerLoopNode(nodes: CanvasNode[], nodeId: string): CanvasNode | null {
  if (!nodeId) return null
  for (const node of nodes || []) {
    if (node.data?.kind !== 'loop' || node.id === nodeId) continue
    const bodyIds = node.data.loopConfig?.bodyNodeIds || []
    if (bodyIds.includes(nodeId)) {
      return node
    }
  }
  return null
}

/**
 * Returns true when a member node of a LOOP has been dragged clearly outside the
 * loop's residual frame (computed without that node) plus a forgiving margin.
 */
export function shouldDetachNodeFromLoop(
  nodes: CanvasNode[],
  loopNodeId: string,
  draggedNodeId: string,
  point: { x: number; y: number },
  measurements?: Record<string, LoopNodeBox>,
  margin = 120,
): boolean {
  const withoutDragged = (nodes || []).map((node) => {
    if (node.id !== loopNodeId || node.data?.kind !== 'loop') return node
    const cfg = node.data.loopConfig
    if (!cfg?.bodyNodeIds?.includes(draggedNodeId)) return node
    return {
      ...node,
      data: {
        ...node.data,
        loopConfig: {
          ...cfg,
          bodyNodeIds: cfg.bodyNodeIds.filter((id) => id !== draggedNodeId),
        },
      },
    }
  })
  const residualFrame = computeLoopContainerFrames(withoutDragged, measurements)
    .find((frame) => frame.loopNodeId === loopNodeId)
  if (!residualFrame) return false
  return (
    point.x < residualFrame.x - margin
    || point.x > residualFrame.x + residualFrame.width + margin
    || point.y < residualFrame.y - margin
    || point.y > residualFrame.y + residualFrame.height + margin
  )
}

export function detachNodeFromLoopConfig(
  cfg: LoopNodeConfig | undefined,
  nodeId: string,
): LoopNodeConfig {
  const base = cfg || defaultLoopConfig()
  const nextBodyIds = (base.bodyNodeIds || []).filter((id) => id !== nodeId)
  return {
    ...base,
    bodyNodeIds: nextBodyIds,
    bodyEntry: base.bodyEntry === nodeId ? (nextBodyIds[0] || '') : (base.bodyEntry || ''),
    bodyExit: base.bodyExit === nodeId ? (nextBodyIds[nextBodyIds.length - 1] || '') : (base.bodyExit || ''),
  }
}
