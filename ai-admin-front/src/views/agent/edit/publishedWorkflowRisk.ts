import type { WorkflowVersion } from '@/types/workflow'

export const READ_ONLY_FALLBACK_NODES = new Set<string>([
  'USER_INPUT',
  'ANSWER',
  'IF_ELSE',
  'INTENT_CLASSIFIER',
  'PARAMETER_EXTRACT',
  'LLM',
  'VARIABLE_ASSIGN',
  'TEMPLATE',
  'VARIABLE_AGGREGATOR',
  'CODE',
  'LIST_OPERATOR',
  'FILE_INPUT',
  'DOCUMENT_EXTRACT',
  'KNOWLEDGE_RETRIEVAL',
  'LOOP',
  'PARALLEL',
])

function isReadOnlyGraphNode(
  node: { type?: unknown; config?: unknown },
  toolMetadataResolvedAsRead: boolean,
): boolean {
  const type = String(node?.type || '').trim().toUpperCase()
  if (!type) return false
  if (type === 'TOOL') return toolMetadataResolvedAsRead
  if (type === 'INTERACTION') {
    const cfg = (node.config && typeof node.config === 'object' && !Array.isArray(node.config))
      ? (node.config as Record<string, unknown>)
      : {}
    const nested = (cfg.interactionConfig && typeof cfg.interactionConfig === 'object' && !Array.isArray(cfg.interactionConfig))
      ? (cfg.interactionConfig as Record<string, unknown>)
      : {}
    const interactionType = String(cfg.interactionType ?? nested.interactionType ?? '').trim().toUpperCase()
    return interactionType === 'PRESENT_OUTPUT'
  }
  if (type === 'LLM') {
    const cfg = (node.config && typeof node.config === 'object' && !Array.isArray(node.config))
      ? (node.config as Record<string, unknown>)
      : {}
    const nested = (cfg.llmConfig && typeof cfg.llmConfig === 'object' && !Array.isArray(cfg.llmConfig))
      ? (cfg.llmConfig as Record<string, unknown>)
      : {}
    const agentTools = Array.isArray(cfg.agentTools)
      ? cfg.agentTools
      : (Array.isArray(nested.agentTools) ? nested.agentTools : [])
    if (agentTools.length > 0 && !toolMetadataResolvedAsRead) return false
  }
  return READ_ONLY_FALLBACK_NODES.has(type)
}

/** Published owner floors are evidence of a minimum, not a classification of every node. */
export function publishedWorkflowRisk(versions: WorkflowVersion[]): 'READ' | 'WRITE' | 'IRREVERSIBLE' | undefined {
  const active = versions.filter(version => String(version.status || '').toUpperCase() === 'ACTIVE')
  if (active.length !== 1 || !active[0].snapshotJson) return undefined
  try {
    const snapshot = JSON.parse(active[0].snapshotJson) as Record<string, unknown>
    const business = snapshot.businessMethodRiskFloor
    const api = snapshot.httpApiRiskFloor
    if (business === 'IRREVERSIBLE' || api === 'IRREVERSIBLE') return 'IRREVERSIBLE'
    if (business === 'WRITE' || api === 'WRITE') return 'WRITE'
    // The floor covers business methods and APIs, not arbitrary external/action nodes.
    // Infer READ when all nodes are pure read-only (or PRESENT_OUTPUT interaction) and any
    // TOOL nodes have resolved READ floor metadata.
    const graph = active[0].graphSpecSnapshotJson ? JSON.parse(active[0].graphSpecSnapshotJson) : null
    const nodes: Array<{ type?: unknown; config?: unknown }> = Array.isArray(graph?.nodes) ? graph.nodes : []
    if (nodes.length === 0) return undefined
    const hasToolNode = nodes.some(node => String(node?.type || '').trim().toUpperCase() === 'TOOL')
    const toolMetadataResolvedAsRead = hasToolNode
      ? ((business === 'READ' || api === 'READ') && snapshot.httpApiRiskClassified === true)
      : (snapshot.httpApiRiskClassified !== false)
    if (nodes.every(node => isReadOnlyGraphNode(node, toolMetadataResolvedAsRead))) {
      return 'READ'
    }
  } catch {
    // An unreadable snapshot must not silently become a read-only declaration.
  }
  return undefined
}
