export function traceNodeTitle(toolName: string): string {
  if (!toolName) return '未知节点'
  if (toolName.startsWith('span:')) return `Graph Span: ${toolName.replace('span:', '')}`
  return toolName
}

export function isInternalTraceSpan(toolName: string): boolean {
  return !!toolName && (
    toolName.startsWith('_trace:') ||
    toolName.startsWith('runtime.') ||
    toolName.startsWith('span:')
  )
}
