import type { PlatformAiApproval } from '@/api/platformAiApprovals'

function fields(value: unknown, allowed: string[]): value is Record<string, unknown> {
  return !!value && typeof value === 'object' && !Array.isArray(value)
    && Object.keys(value).every(key => allowed.includes(key))
}

function inRange(value: unknown, min: number, max: number): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= min && value <= max
}

// Match the frozen ActivityExtendedWorkflowOpsMcpAdapter snapshot. Unknown inputs need a new review contract.
export function activityInsightReview(approval: PlatformAiApproval) {
  const args = approval.arguments
  if (approval.action !== 'ACTIVITY_INSIGHT_GENERATE'
      || !fields(args, ['contractVersion', 'projectCode', 'invocationId', 'command', 'state'])
      || args.contractVersion !== 1 || args.invocationId !== approval.invocationId
      || typeof args.invocationId !== 'string' || !/^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(args.invocationId)
      || typeof args.projectCode !== 'string' || !/^[a-z0-9][a-z0-9_-]{0,95}$/.test(args.projectCode)
      || approval.subject !== 'ACTIVITY_INSIGHT:' + args.projectCode) return null

  const { projectCode, command, state } = args
  if (!fields(command, ['days', 'modelInstanceId'])
      || ('days' in command && !inRange(command.days, 1, 90))
      || ('modelInstanceId' in command && (typeof command.modelInstanceId !== 'string'
          || !/^[A-Za-z0-9_.:-]{1,128}$/.test(command.modelInstanceId)))
      || !fields(state, ['projectCode', 'setting', 'insights']) || state.projectCode !== projectCode) return null

  const { setting, insights } = state
  if (!fields(setting, ['projectCode', 'enabled', 'captureSearch', 'hideUserNames', 'retentionDays', 'updatedBy', 'updatedAt', 'saved'])
      || setting.projectCode !== projectCode || !inRange(setting.retentionDays, 7, 365)
      || ![setting.saved, setting.enabled, setting.captureSearch, setting.hideUserNames].every(v => typeof v === 'boolean')
      || ![setting.updatedBy, setting.updatedAt].every(v => v == null || typeof v === 'string')
      || !Array.isArray(insights) || !insights.every(item =>
        fields(item, ['id', 'kind', 'status', 'updatedAt'])
        && inRange(item.id, 1, Number.MAX_SAFE_INTEGER)
        && (item.kind === 'FLOW' || item.kind === 'PITFALL')
        && (item.status === 'SUGGESTED' || item.status === 'RECOMMENDED' || item.status === 'DISMISSED')
        && typeof item.updatedAt === 'string' && !!item.updatedAt.trim())) return null
  return { projectCode, command, state, days: command.days ?? 30, model: command.modelInstanceId, count: insights.length }
}
