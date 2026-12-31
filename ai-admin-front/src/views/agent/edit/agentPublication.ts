import type { AgentConfigVersion, AgentWorkflowFreshness } from '@/types/agent'
import { ElMessageBox } from 'element-plus'
import { h } from 'vue'
import type { AgentBusinessReview } from '@/api/workflow'
import { readConfigObject } from './agentPolicy'
import { modelSelectionIssue, modelSelectionSummary, readModelSelection } from './agentModelSelection'
import { readWorkflowPolicies, workflowPolicySummary } from './workflowPolicies'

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

export async function confirmDraftPublication(draft: AgentConfigVersion, pins: Record<string, number>, business?: AgentBusinessReview) {
  const root = readConfigObject(draft.configJson || '{}', '扩展配置')
  const policies = readWorkflowPolicies(root.workflowPolicies)
  const selection = readModelSelection(root.modelSelection)
  const issue = modelSelectionIssue(selection, draft.modelInstanceId || '', String(root.engineProfile || ''))
  if (issue) throw new Error(issue)
  const details = Object.entries(pins).map(([id, version]) => {
    const tool = draft.tools.find(row => row.workflowId === id)
    return `${tool?.workflowName || tool?.toolName || id} · 版本 ID ${version} · ${workflowPolicySummary(policies[id])}`
  })
  const summary = [
    `发布草稿 v${draft.versionNo}，上一线上版本将归档。`,
    '员工选模范围为' + modelSelectionSummary(selection) + '，默认模型为 ' + (draft.modelInstanceId || '未配置') + '。',
    selection.mode === 'ALL' ? '后续新增的已授权可用对话模型也会向员工开放。' : '',
    draft.policyProfile === 'DEV_ALLOW_ALL' ? '研发模式会放宽租户和权限映射检查。' : '',
    ...details,
  ].filter(Boolean)
  const rows = (title: string, names: string[], open: boolean) => names.length
    ? h('details', { open }, [h('summary', title + ' · ' + names.length), ...names.map(name => h('div', name))]) : null
  const message = business ? h('div', { style: { maxHeight: '50vh', overflowY: 'auto', overflowWrap: 'anywhere' } }, [
    ...summary.map(text => h('div', text)),
    h('strong', '本次固定 ' + (business.selected.length + business.writes.length) + ' 项业务能力，目录新增不会自动加入。'),
    rows('真实写入', business.writes, true),
    rows('本次未纳入，请核对版本或重新选择', business.removed, true),
    rows('只读与页面草稿', business.selected, false),
  ]) : summary.join('\n')
  await ElMessageBox.confirm(message, '核对并发布 Agent 配置', {
    type: 'warning', confirmButtonText: '确认发布', cancelButtonText: '取消',
  })
}
