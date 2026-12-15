import type { KnowledgeHitLog, KnowledgeUsage, KnowledgeWorkflowUsage } from '@/types/knowledge'

export type KnowledgeDetailTab = 'files' | 'retrieval' | 'hits' | 'settings'

export const KNOWLEDGE_DETAIL_TABS: KnowledgeDetailTab[] = ['files', 'retrieval', 'hits', 'settings']

/** Old tab names and the retired 文件入库 / 检索测试 pages land on the matching new tab. */
export function resolveKnowledgeDetailTab(value: unknown): KnowledgeDetailTab {
  const tab = String(value ?? '')
  if ((KNOWLEDGE_DETAIL_TABS as string[]).includes(tab)) return tab as KnowledgeDetailTab
  if (tab === 'policy') return 'settings'
  if (tab === 'overview') return 'hits'
  return 'files'
}

/** Knowledge base splitType (FIXED / PARAGRAPH / SEMANTIC) → import job chunkStrategy. */
export function chunkStrategyForSplitType(splitType?: string | null): string {
  switch ((splitType || '').toUpperCase()) {
    case 'PARAGRAPH':
      return 'paragraph'
    case 'SEMANTIC':
      return 'semantic'
    default:
      return 'fixed_length'
  }
}

export function scopeLabel(scope?: string | null, projectCode?: string | null): string {
  const normalized = (scope || '').trim().toUpperCase()
  if (normalized === 'PROJECT') {
    return projectCode?.trim() ? `项目 · ${projectCode.trim()}` : '指定项目'
  }
  if (normalized === 'SHARED') return '全局共享'
  return '工作区共享'
}

export function knowledgeScopeHint(scope?: string | null, projectCode?: string | null): string {
  const normalized = (scope || '').trim().toUpperCase()
  if (normalized === 'PROJECT') {
    const label = projectCode?.trim() || '当前项目'
    return `本库限定在项目「${label}」内使用，支持同项目的知识写入节点与检索调用；终端用户在对话中查到的就是下面这些段落。`
  }
  if (normalized === 'SHARED') {
    return '本库为全局共享知识库；终端用户在对话中查到的就是下面这些段落。'
  }
  return '本库在当前工作区内共享；终端用户在对话中查到的就是下面这些段落。'
}

export function usageFor(usages: KnowledgeUsage[] | null | undefined, code: string): KnowledgeUsage {
  return usages?.find((usage) => usage.knowledgeBaseCode === code)
    ?? { knowledgeBaseCode: code, workflows: [], hiddenWorkflowCount: 0 }
}

export function agentNames(workflows: KnowledgeWorkflowUsage[]): string[] {
  const names = new Set<string>()
  for (const workflow of workflows) {
    for (const agent of workflow.agents || []) {
      if (agent.name) names.add(agent.name)
    }
  }
  return [...names]
}

/** One line for the list column / detail banner. */
export function usageSummary(usage: KnowledgeUsage): string {
  const visible = usage.workflows.length
  const hidden = usage.hiddenWorkflowCount || 0
  if (visible === 0 && hidden === 0) return '还没有 Agent 使用'
  const agents = agentNames(usage.workflows)
  const parts = [`${visible + hidden} 个 Workflow`]
  if (agents.length > 0) parts.push(`Agent：${agents.join('、')}`)
  else if (visible > 0) parts.push('未接入 Agent')
  return parts.join('，')
}

export type HitSourceFilter = 'RUNTIME' | 'CONSOLE' | 'ALL'

export function hitSourceLabel(source?: KnowledgeHitLog['source']): string {
  return source === 'RUNTIME' ? '真实对话' : '测试与评测'
}
