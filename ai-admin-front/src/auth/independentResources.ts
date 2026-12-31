import type { PlatformUserProfile } from '@/utils/platformAuth'

export type ResourceKind = 'AGENT' | 'WORKFLOW' | 'KNOWLEDGE' | 'SKILL' | 'MODEL' | 'PROMPT'
export const resourceKindLabels: Record<ResourceKind, string> = {
  AGENT: '智能体', WORKFLOW: '工作流', KNOWLEDGE: '知识库', SKILL: 'Skill', MODEL: '模型实例', PROMPT: '提示词',
}
export type ApplicationKind = 'AGENT' | 'WORKFLOW'
export interface ApplicationAccess {
  projectId?: number | null
  projectCode?: string | null
  resourceActions?: string[]
}

export function independent(resource: ApplicationAccess) {
  return resource.projectId == null && !resource.projectCode?.trim()
}

export function granted(resource: ApplicationAccess, action: string) {
  return independent(resource) && Array.isArray(resource.resourceActions) && resource.resourceActions.includes(action)
}

// Creation is a feature permission. Existing objects always require their own live action set.
export function canCreateIndependent(user: PlatformUserProfile | null | undefined, permission: string) {
  return !!user?.permissionGrants?.some(grant => grant.scopeValue === '*' &&
    ((grant.scopeType === 'GLOBAL' && (grant.permissionCode === '*' || grant.permissionCode === permission))
      || (grant.scopeType === 'INDEPENDENT' && grant.permissionCode === permission)))
}

export function canDiscoverMarket(user: PlatformUserProfile | null | undefined) {
  return !!user?.permissions?.some(permission => permission === '*' || permission === 'platform:read')
    || ['agent:read', 'agent:write', 'workflow:read', 'workflow:write'].some(permission => canCreateIndependent(user, permission))
}

export function matchesApplicationFilter(row: ApplicationAccess, filter: string) {
  if (!filter) return true
  if (filter === 'PROJECT') return !independent(row)
  if (!independent(row)) return false
  if (filter === 'INDEPENDENT') return true
  if (filter === 'COLLABORATION') return granted(row, 'READ') && !granted(row, 'MANAGE')
  return granted(row, filter)
}
