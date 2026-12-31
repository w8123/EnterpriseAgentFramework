import type { AutomationSummary } from '@/types/automation'
import type { ScanProject } from '@/types/scanProject'

export function projectLabel(project: ScanProject) {
  return `${project.name}${project.projectCode ? ` / ${project.projectCode}` : ''}`
}

export function simpleSchedule(cron: string) {
  const match = /^0 (\d+) (\d+) \* \* (MON-FRI|\*)$/.exec(cron)
  if (!match) return null
  return {
    cycle: match[3] === '*' ? 'daily' as const : 'weekdays' as const,
    time: match[2].padStart(2, '0') + ':' + match[1].padStart(2, '0'),
  }
}

export function scheduleLabel(row: AutomationSummary) {
  if (row.triggerType === 'WEBHOOK') return '收到事件时'
  if (!row.scheduleLabel) return '-'
  const simple = simpleSchedule(row.scheduleLabel)
  if (simple) return (simple.cycle === 'daily' ? '每天 ' : '周一至周五 ') + simple.time
  return row.triggerType === 'ONCE' ? formatTime(row.scheduleLabel, row.timeZone) : row.scheduleLabel
}

/** 调度相关时间按自动化自己的时区显示（与 cron 的时区一致），不跟随浏览器时区。 */
export function formatTime(value?: string, timeZone?: string) {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  const options: Intl.DateTimeFormatOptions = {
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
  }
  try {
    return new Intl.DateTimeFormat('zh-CN', timeZone ? { ...options, timeZone } : options).format(date)
  } catch {
    return new Intl.DateTimeFormat('zh-CN', options).format(date)
  }
}

export function statusLabel(value: string) {
  return (
    (
      { DRAFT: '草稿', ACTIVE: '已启用', PAUSED: '已暂停', COMPLETED: '已触发', ARCHIVED: '已归档' } as Record<
        string,
        string
      >
    )[value] || value
  )
}

export function statusTone(value: string): 'success' | 'warning' | 'info' | 'danger' | 'primary' {
  if (value === 'ACTIVE') return 'success'
  if (value === 'PAUSED') return 'warning'
  if (value === 'ARCHIVED' || value === 'COMPLETED') return 'info'
  return 'primary'
}

export function occurrenceStatusLabel(value?: string) {
  return (
    (
      {
        PENDING: '待执行',
        RETRY: '等待重试',
        LEASED: '已领取',
        RUNNING: '执行中',
        SUCCEEDED: '成功',
        REVIEW: '待核对',
        REVIEWED: '已核对',
        FAILED: '失败',
        DEAD: '重试耗尽',
        CANCELLED: '已取消',
        SKIPPED: '已跳过',
      } as Record<string, string>
    )[value || ''] ||
    value ||
    '-'
  )
}

export function occurrenceTone(value?: string): 'success' | 'warning' | 'info' | 'danger' | 'primary' {
  if (value === 'SUCCEEDED') return 'success'
  if (['FAILED', 'DEAD'].includes(value || '')) return 'danger'
  if (['RETRY', 'SKIPPED', 'REVIEW'].includes(value || '')) return 'warning'
  if (['PENDING', 'LEASED', 'RUNNING'].includes(value || '')) return 'primary'
  return 'info'
}

export function triggerTypeLabel(value?: string) {
  if (value === 'ONCE') return '单次'
  if (value === 'WEBHOOK') return 'Webhook'
  return '周期'
}

export function sourceLabel(value: string) {
  return (
    (
      { SCHEDULE: '计划触发', MANUAL: '手工触发', RETRY: '操作员重试', WEBHOOK: 'Webhook 触发' } as Record<
        string,
        string
      >
    )[value] || value
  )
}

export function misfireLabel(value?: string) {
  return (
    ({ FIRE_ONCE: '恢复后一次', SKIP: '跳过', CATCH_UP: '限量补跑' } as Record<string, string>)[value || ''] || '-'
  )
}

export function concurrencyLabel(value?: string) {
  return ({ QUEUE: '排队', SKIP: '跳过重叠', ALLOW: '允许并行' } as Record<string, string>)[value || ''] || '-'
}

export function messageOf(error: unknown, fallback: string) {
  return error instanceof Error && error.message ? error.message : fallback
}

export function authorization(id?: string) {
  return id?.replace(/^platform-user:/, '平台用户 #') || '待核对'
}

export function identityReasonLabel(reason?: string) {
  const reasons: Record<string, string> = {
    RESOLVED: '员工账号已核实',
    SERVICE_AUTHORIZED: '服务用途已获授权',
    AUTOMATION_AUTHORIZATION_REVOKED: '授权人已停用或失去项目权限',
    AUTOMATION_ACCOUNT_CHANGED: '原员工账号已变更，需重新授权',
    AUTOMATION_REAUTHORIZE_REQUIRED: '请明确执行身份并重新启用',
    AUTOMATION_RUN_AS_AMBIGUOUS: '关联了多个员工账号',
    AUTOMATION_RUN_AS_NO_MAPPING: '未绑定员工账号',
    AUTOMATION_RUN_AS_ACCOUNT_INACTIVE: '员工账号不可用',
    AUTOMATION_RUN_AS_UNAVAILABLE: '暂时无法核实账号',
    AUTOMATION_RUN_AS_INVALID: '授权信息不完整',
  }
  return reasons[reason || ''] || '暂时无法验证'
}

export function executionSummary(summary?: string, fileOutput = false) {
  if (fileOutput) return '请在业务系统内 AI 助手的「办公文件 → 定时报表」核对文件'
  if (summary?.trim() === '[omitted]') return '执行完成，结果已脱敏'
  return summary?.trim() || '执行完成'
}

export function executionError(code?: string, message?: string) {
  const detail = message?.trim() === '[omitted]' ? '错误详情已脱敏' : message?.trim()
  return [code, detail].filter(Boolean).join(' · ')
}
