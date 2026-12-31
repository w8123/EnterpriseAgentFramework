import type { AiUsageApprovalCounts, AiUsageChannel, AiUsageOutcomes } from '@/types/mcp'

export const channelLabels: Record<AiUsageChannel, string> = {
  EMBED: '业务系统内对话',
  CLAUDE_CODE: 'Claude Code',
  CODEX: 'Codex',
  OTHER: '其他 AI 工具',
}

export const channelHints: Record<AiUsageChannel, string> = {
  EMBED: '在业务系统页面里和 AI 助手对话',
  CLAUDE_CODE: '员工用自己的 Claude Code 操作业务系统',
  CODEX: '员工用自己的 Codex 操作业务系统',
  OTHER: '员工用其他支持 MCP 的 AI 工具',
}

/** EMBED 的「次数」是对话轮次，其余是业务操作调用次数。 */
export function usesUnit(channel: AiUsageChannel): string {
  return channel === 'EMBED' ? '轮对话' : '次调用'
}

export function channelLabel(channel: string): string {
  return channelLabels[channel as AiUsageChannel] ?? channel
}

const numberFormatter = new Intl.NumberFormat('zh-CN')

export function formatCount(value: number | null | undefined): string {
  return numberFormatter.format(value ?? 0)
}

/** 成功率；没有样本时返回 null，页面显示「—」。 */
export function successRate(total: number, failed: number): number | null {
  if (!total) return null
  return Math.round(((total - failed) / total) * 1000) / 10
}

export function completionRate(outcomes: AiUsageOutcomes): string {
  const other = outcomes.failed + outcomes.timedOut + outcomes.cancelled
  return formatRate(outcomes.completed + other, other)
}

export function formatRate(total: number, failed: number): string {
  const rate = successRate(total, failed)
  if (rate == null) return '—'
  if (rate === 100 && failed > 0) return '>99.9%'
  if (rate === 0 && total > failed) return '<0.1%'
  return `${rate}%`
}

/** 「执行成功 2 · 拒绝 1 · 处理中 1」，只列出不为 0 的项。 */
export function approvalParts(counts: AiUsageApprovalCounts): string[] {
  const parts: string[] = []
  if (counts.succeeded) parts.push(`执行成功 ${counts.succeeded}`)
  if (counts.rejected) parts.push(`拒绝 ${counts.rejected}`)
  if (counts.failed) parts.push(`执行失败 ${counts.failed}`)
  if (counts.pending) parts.push(`处理中 ${counts.pending}`)
  if (counts.expired) parts.push(`已过期 ${counts.expired}`)
  return parts
}

export function approvalSummary(counts: AiUsageApprovalCounts | null | undefined): string {
  return counts?.submitted ? approvalParts(counts).join(' · ') : '无审批记录'
}

export function formatDateTime(value?: string | null): string {
  if (!value) return '-'
  const parsed = new Date(value)
  return Number.isNaN(parsed.getTime()) ? value : parsed.toLocaleString('zh-CN', { hour12: false })
}

export const peopleSortOptions = [
  { value: 'days', label: '活跃天数最多' },
  { value: 'embed', label: '对话轮数最多' },
  { value: 'calls', label: '调用次数最多' },
  { value: 'recent', label: '最近使用优先' },
  { value: 'failed', label: '失败次数最多' },
  { value: 'pending', label: '处理中最多' },
] as const

export const periodOptions = [
  { value: 7, label: '近 7 天' },
  { value: 30, label: '近 30 天' },
  { value: 90, label: '近 90 天' },
]

export const skillStatusLabels: Record<string, string> = {
  REVIEW_PENDING: '待评审',
  APPROVED: '已通过',
  PUBLISHED: '已发布',
  REJECTED: '已驳回',
  DEPRECATED: '已废弃',
  REVOKED: '已撤销',
}

export type CostDimension = 'people' | 'systems' | 'channels' | 'models' | 'byDay'

export const costDimensions: { value: CostDimension; label: string; column: string; hint: string }[] = [
  { value: 'people', label: '按人员', column: '人员', hint: '自动化和搭建调试等未关联员工的用量单列。显示前 50 项。' },
  { value: 'systems', label: '按业务系统', column: '业务系统', hint: '未归属业务系统的用量单列。显示前 50 项。' },
  { value: 'channels', label: '按入口', column: '入口', hint: '业务系统里的对话、员工 AI 工具调用的工作流、自动化任务，以及搭建调试。' },
  { value: 'models', label: '按模型', column: '模型', hint: '显示前 50 个模型。未定价的用量只计入 Token。' },
  { value: 'byDay', label: '按天', column: '日期', hint: '最近的日期在前。' },
]

const tokenFormatter = new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 1 })

/** 1234 → 1,234；12,345,678 → 1,234.6 万。 */
export function formatTokens(value: number | null | undefined): string {
  const amount = value ?? 0
  if (amount >= 100_000) return `${tokenFormatter.format(amount / 10_000)} 万`
  return numberFormatter.format(amount)
}

/** 费用：人民币保留 2 位（不足 1 分显示 < ¥0.01）；没有价格显示「未填价格」。 */
export function formatCost(value: number | null | undefined, currency: string): string {
  if (value == null) return '未填价格'
  const symbol = currency === 'USD' ? '$' : currency === 'CNY' ? '¥' : `${currency} `
  if (value > 0 && value < 0.01) return `< ${symbol}0.01`
  return `${symbol}${value.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`
}
