import type { RouteLocationRaw } from 'vue-router'
import type { PersonalWorkItem } from '@/api/personalWork'

/** Only local, known destinations. The original view reloads the exact object and checks live access. */
export function sourceTarget(item: PersonalWorkItem): RouteLocationRaw | undefined {
  if (item.kind === 'knowledge' && item.step && /^dij_[A-Za-z0-9_-]+$/.test(item.ref)) {
    return { name: 'KnowledgeDetail', params: { code: item.step }, query: { tab: 'files', workJob: item.ref } }
  }
  const projectCode = item.projectCode
  if (!projectCode || !item.ref) return
  const params = { projectCode }
  switch (item.kind) {
    case 'coding': return { name: 'SdkAccessWizard', params, query: { workTask: item.ref } }
    case 'onboarding': return { name: 'ProjectResourceOnboarding', params, query: { workBatch: item.ref } }
    case 'retrofit': return { name: 'ProjectRetrofitRecords', params, query: { record: item.ref } }
    case 'delegation':
      if (!item.sessionId) return
      return { name: 'MyConversations', query: { sessionId: item.sessionId } }
    case 'automation':
      if (!item.step || !/^[1-9]\d*$/.test(item.step)) return
      return { name: 'AutomationCenter', query: { projectCode, workAutomation: item.ref, workOccurrence: item.step } }
  }
}
