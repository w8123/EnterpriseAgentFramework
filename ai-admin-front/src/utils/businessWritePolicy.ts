import type { WritePlan } from '@/api/businessWrites'

export const policyLabels = {
  CONFIRM_APPROVAL_RESUME: '本人确认并审批，获批后本人执行',
  APPROVAL_RESUME: '仅审批，获批后本人执行',
  CONFIRM_APPROVAL: '本人确认并审批，获批后自动执行',
  APPROVAL: '仅审批，获批后自动执行',
  CONFIRM: '仅本人确认',
  DIRECT: '允许本人直接办理',
  BLOCK: '禁止办理',
} as const
export type WritePolicy = keyof typeof policyLabels
export const channelLabels = {
  PERSONAL: '个人工作台',
  PROJECT_EMBED: '所属项目助手',
  HOSTED_APP: '已获写授权的宿主',
} as const
export type WriteChannel = keyof typeof channelLabels
export function policyLabel(policy?: WritePolicy | null) {
  return policy && policyLabels[policy] || '策略待核对'
}

/** Both entry points follow the action on the server's frozen revision. */
export function writeConfirmation(plan?: WritePlan, english = false) {
  const action = plan?.nextAction
  const review = plan?.steps.some(s => s.status !== 'SUCCEEDED' && s.policy !== 'DIRECT' && s.policy !== 'CONFIRM')
  const needsCheck = action === 'CONFIRM' || action === 'EXECUTE'
  const label = action === 'EXECUTE' ? ['执行已审批操作', 'Execute approved steps']
    : action === 'SUBMIT' ? ['提交审批', 'Submit for review']
      : action === 'DIRECT' ? ['直接办理', 'Execute']
        : action === 'CONFIRM' ? (review ? ['确认并提交审批', 'Confirm and submit for review'] : ['确认并执行', 'Confirm and execute'])
          : ['', '']
  const check = action === 'CONFIRM' && review
    ? ['已核对每一步的目标、操作顺序与参数', 'I verified the targets, order and inputs.']
    : ['我确认按顺序执行尚未完成的操作，会修改真实业务数据', 'I confirm the remaining operations will change business data.']
  return { needsCheck, label: label[english ? 1 : 0], check: check[english ? 1 : 0] }
}
