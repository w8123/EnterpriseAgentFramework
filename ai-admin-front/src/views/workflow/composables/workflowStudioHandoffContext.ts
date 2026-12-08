import type { CanvasNode } from '@/types/studio'
import type { WorkflowValidationItem } from '@/types/workflow'
import type { GraphLintItem } from './useWorkflowStudioGraphAnalysis'

const MAX_SELECTED_NODES = 10
const MAX_VALIDATION_ISSUES = 8

export function formatHandoffSelectedNodes(
  nodes: readonly CanvasNode[],
  selectedNodeId: string | null,
  multiSelectedNodes: readonly { id: string }[] = [],
): string {
  const selectedIds = new Set<string>()
  for (const node of multiSelectedNodes) {
    if (node.id) selectedIds.add(node.id)
  }
  for (const node of nodes) {
    if ((node as CanvasNode & { selected?: boolean }).selected) {
      selectedIds.add(node.id)
    }
  }
  if (selectedNodeId) selectedIds.add(selectedNodeId)
  if (!selectedIds.size) return '无（面向整个 Workflow）'

  const byId = new Map(nodes.map((node) => [node.id, node]))
  const formatted: string[] = []
  for (const id of selectedIds) {
    const node = byId.get(id)
    if (!node) {
      formatted.push(id)
      continue
    }
    const label = String(node.data?.label || '').trim()
    const kind = String(node.data?.kind || '').trim()
    const detail = [label && label !== id ? label : '', kind].filter(Boolean).join('，')
    formatted.push(detail ? `${id}（${detail}）` : id)
  }
  if (formatted.length <= MAX_SELECTED_NODES) {
    return formatted.join('、')
  }
  return `${formatted.slice(0, MAX_SELECTED_NODES).join('、')} 等共 ${formatted.length} 个节点`
}

export function formatHandoffValidationIssues(
  lintErrors: readonly GraphLintItem[],
  runtimeErrors: readonly WorkflowValidationItem[] = [],
): string {
  const seen = new Set<string>()
  const lines: string[] = []
  for (const item of lintErrors) {
    const msg = String(item.message || '').trim()
    if (!msg) continue
    const target = item.nodeId || item.edgeId || ''
    const line = target ? `[${target}] ${msg}` : msg
    if (!seen.has(line)) {
      seen.add(line)
      lines.push(line)
    }
  }
  for (const item of runtimeErrors) {
    const msg = String(item.message || '').trim()
    if (!msg) continue
    const prefix = [item.target, item.code].filter(Boolean).join(' / ')
    const line = prefix ? `[${prefix}] ${msg}` : msg
    if (!seen.has(line)) {
      seen.add(line)
      lines.push(line)
    }
  }
  if (!lines.length) return '无阻断项'
  if (lines.length === 1) return lines[0]!
  const shown = lines.slice(0, MAX_VALIDATION_ISSUES)
  const summary = shown.map((line, index) => `${index + 1}. ${line}`).join('；')
  return lines.length > MAX_VALIDATION_ISSUES
    ? `${summary}；…等共 ${lines.length} 项阻断`
    : summary
}
