import type { OnboardingCheckpointStage, ProjectOnboardingCheckpointView } from '@/api/projectOnboardingCheckpoint'

export const onboardingStages = [
  { value: 'start', label: '接入准备' },
  { value: 'progress', label: '正在改造' },
  { value: 'review', label: '等待发布' },
  { value: 'published', label: '已发布' },
] as const
type Stage = (typeof onboardingStages)[number]['value']

// SDK heartbeats and the AI tool connection can change independently of the batch.
export function onboardingStage(stage: OnboardingCheckpointStage): Stage {
  if (stage === 'NOT_STARTED') return 'start'
  if (stage === 'READY_TO_OPEN') return 'review'
  if (stage === 'OPENED') return 'published'
  return 'progress'
}

export function onboardingPreview(target: string, current: Stage, batch: ProjectOnboardingCheckpointView) {
  if (target === current) return null
  const selected = batch.modules.filter(m => m.selected || m.status === 'OPENED')
  const description = selected.length ? `本批范围包括${selected.slice(0, 3).map(m => m.moduleName).join('、')}${selected.length > 3 ? '等' : ''} ${selected.length} 个模块。` : ''
  switch (target) {
    case 'start':
      return {
        title: '盘点业务资源',
        text: '在业务仓库中让 AI 识别模块、页面与接口，确认范围后再开始改造。',
      }
    case 'progress':
      return {
        title: '识别并改造业务模块',
        text: description || 'AI 编程工具识别业务模块后，你可以在这里选择接入范围、处理敏感操作，并查看改造进度。',
      }
    case 'review':
      return {
        title: '核对发布范围与写入规则',
        text: description + (batch.openedAt && current === 'published'
          ? `本批于 ${batch.openedAt} 确认开放。可在当前阶段的「发布记录」查看当时的设置。`
          : '完成改造并处理缺口后，有项目写权限的人员可核对报告、设置提交规则，再确认发布到员工 MCP。'),
      }
    case 'published':
      return {
        title: '发布后，用员工身份验收',
        text: '确认开放后，在这里核对查询结果、员工权限和写入审批。页面助手需要单独授权，页面操作需另行审核。',
      }
    default: return null
  }
}
