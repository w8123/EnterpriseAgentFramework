import type { AgentConfigVersion, AgentWorkflowFreshness } from '@/types/agent'
import { ElMessageBox } from 'element-plus'

export function currentVersions(base: AgentConfigVersion | null, active: AgentConfigVersion | null) {
  return [base, active].filter((row, index): row is AgentConfigVersion =>
    !!row && (index === 0 || row.id !== base?.id))
}

export async function confirmWorkflowUpdate(freshness: AgentWorkflowFreshness) {
  const stale = freshness.tools.filter(tool => tool.stale)
  if (!stale.length || stale.some(tool => !tool.latestWorkflowVersionId)) {
    throw new Error('没有可核对的更新版本，请刷新后重试')
  }
  const pins = Object.fromEntries(stale.map(tool => [tool.workflowId, tool.latestWorkflowVersionId!]))
  const details = stale.map(tool =>
    `${tool.workflowName || tool.workflowId} · ${tool.pinnedWorkflowVersion || tool.pinnedWorkflowVersionId} → ${tool.latestWorkflowVersion || tool.latestWorkflowVersionId}`)
  await ElMessageBox.confirm(
    [`基于线上配置 v${freshness.activeConfigVersionNo} 更新以下流程，未发布的草稿不会包含在内。`, ...details].join('\n'),
    '更新 Workflow 版本并发布', { type: 'warning', confirmButtonText: '更新并发布', cancelButtonText: '取消' },
  )
  return pins
}

export async function confirmDraftPublication(draft: AgentConfigVersion, pins: Record<string, number>) {
  const details = Object.entries(pins).map(([id, version]) => {
    const tool = draft.tools.find(row => row.workflowId === id)
    return `${tool?.workflowName || tool?.toolName || id} · 版本 ID ${version}`
  })
  const summary = [
    `发布草稿 v${draft.versionNo}，上一线上版本将归档。`,
    draft.policyProfile === 'DEV_ALLOW_ALL' ? '研发模式会放宽租户和权限映射检查。' : '',
    ...details,
  ].filter(Boolean)
  await ElMessageBox.confirm(summary.join('\n'), '核对并发布 Agent 配置', {
    type: 'warning', confirmButtonText: '确认发布', cancelButtonText: '取消',
  })
}
