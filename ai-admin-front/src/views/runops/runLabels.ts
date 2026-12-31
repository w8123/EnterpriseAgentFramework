import type { RunSummary } from '@/types/runops'

export function runVersionLabel(run: RunSummary) {
  const version = run.runType === 'AGENT' ? run.agentConfigVersion : run.workflowVersion
  const versionId = run.runType === 'AGENT' ? run.agentConfigVersionId : run.workflowVersionId
  if (!version && versionId == null) return '-'
  return `${version || '-'}${versionId == null ? '' : ` · #${versionId}`}`
}

export function runTypeLabel(runType?: string) {
  const labels: Record<string, string> = {
    AGENT: '智能体',
    WORKFLOW: '工作流',
    MCP: 'MCP 工具调用',
    BUSINESS_WRITE: '应用业务写入',
    CONSOLE_CAPABILITY: '业务方法试调用',
    CONSOLE_HTTP_API: 'API 试调用',
  }
  return runType ? labels[runType] || runType : '-'
}
