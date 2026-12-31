import type { WorkTab } from '@/api/personalWork'
export const labels: Record<WorkTab, string> = { todo: '待我处理', report: 'AI 汇报', follow: '我在跟进', done: '已完成' }
export const kinds: Record<string, string> = {
  platform: '我的平台 AI', workflow: '工作流审批', mcp: '员工写操作', business: '我的应用申请', review: '应用审核',
  memory: '记忆变更', onboarding: '业务资源接入', coding: 'AI 编程', retrofit: '改造记录', automation: '自动化', knowledge: '知识库导入', delegation: '委托',
}
export const workRoute = (tab: WorkTab) => ({ path: '/me/work', query: { tab } })
export function formatTime(value: number | string) {
  const d = new Date(value)
  if (!Number.isFinite(d.getTime())) return ''
  return d.toDateString() === new Date().toDateString()
    ? d.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit', hour12: false })
    : d.toLocaleDateString('zh-CN', { month: 'numeric', day: 'numeric', ...(d.getFullYear() === new Date().getFullYear() ? {} : { year: 'numeric' }) })
}
