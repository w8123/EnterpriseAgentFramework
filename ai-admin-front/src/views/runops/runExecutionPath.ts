import type { RunDetail, RunExecutionPathItem, RunSpan } from '@/types/runops'

export function runExecutionPath(
  detail: RunDetail | null,
  semanticDepth: (span: RunSpan) => number,
  spanDisplayName: (span: RunSpan) => string,
): RunExecutionPathItem[] {
  if (detail?.executionPath?.length) return detail.executionPath
  return (detail?.spans || []).map((span) => ({
    spanId: span.spanId || String(span.id),
    parentSpanId: span.parentSpanId,
    depth: semanticDepth(span),
    spanType: span.spanType,
    label: spanDisplayName(span),
    status: span.status,
    nodeId: span.nodeId,
    toolName: span.toolName,
    runtimeType: span.runtimeType,
    startedAt: span.startedAt,
    endedAt: span.endedAt,
  }))
}

export function executionPathLabel(item: RunExecutionPathItem) {
  const labels: Record<string, string> = {
    Supervisor: '智能体调度',
    Plan: '首次规划',
    Replan: '有限重规划',
    'Workflow Tool': '工作流工具',
    'Workflow Node': '工作流节点',
  }
  const label = item.label || item.nodeId || item.toolName || item.spanId
  return label ? labels[label] || label : '-'
}
