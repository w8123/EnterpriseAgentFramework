import type { BusinessResource, ResourceAssignment, ResourceWorkspace } from '@/api/projectBusinessResources'
import type { ActionReviewStatus, ProjectPage, ProjectPageAction } from '@/types/pageWorkbench'
import { normalizeBusinessPageUrl } from '@/utils/businessPageUrl'
import type { LocationQuery, LocationQueryRaw } from 'vue-router'

export const UNASSIGNED = '~unassigned'
export const resourceTypes = { PAGE: '页面', BUSINESS_METHOD: '业务方法', HTTP_API: 'HTTP API' }
export const sourceLabels = { MANUAL: '手动维护', AI_SCAN: 'AI 扫描', AI_ONBOARDING: 'AI 接入', SDK: 'SDK' }
export const tabLabels = { overview: '概览', pages: '页面管理', capabilities: '业务能力', semantics: '业务语义', graph: '关系图谱' }
export type ResourceTab = keyof typeof tabLabels
export type EditIntent = { kind: 'new' | 'rename' } | { kind: 'assign'; rows: BusinessResource[] }
export const resourceId = (row: Pick<BusinessResource, 'subjectType' | 'subjectId'>) => `${row.subjectType}:${row.subjectId}`

export function isCurrentResource(row: BusinessResource) {
  return row.subjectType === 'PAGE' || row.status !== 'REMOVED'
}

export function resolveBusinessPageOpenUrl(
  page?: { businessPageUrl?: string | null; routePattern?: string | null } | null,
  hostOrigin?: string | null,
  projectBusinessPageUrl?: string | null,
) {
  const direct = normalizeBusinessPageUrl(page?.businessPageUrl)
  if (direct) return direct
  const route = page?.routePattern?.trim() || ''
  for (const candidate of [hostOrigin, projectBusinessPageUrl]) {
    const base = normalizeBusinessPageUrl(candidate)
    if (!base) continue
    try {
      const parsed = new URL(base)
      if (!route) return base
      return normalizeBusinessPageUrl(`${parsed.origin}/${route.replace(/^\/+/, '')}`)
    } catch {
      // Fall through to the next candidate.
    }
  }
  return ''
}

export function inModule(row: BusinessResource, key: string, primaryOnly = false) {
  if (!key) return true
  if (key === UNASSIGNED) return !row.primaryModuleKey
  return row.primaryModuleKey === key || (!primaryOnly && row.referenceModuleKeys.includes(key))
}

export function moduleLabels(workspace: ResourceWorkspace) {
  const counts = new Map<string, number>()
  for (const module of workspace.modules) counts.set(module.name, (counts.get(module.name) || 0) + 1)
  return new Map(workspace.modules.map(module => {
    const suffix = module.moduleKey.slice(-8)
    return [module.moduleKey, (counts.get(module.name) || 0) > 1 ? `${module.name} · ${suffix}` : module.name]
  }))
}

export function moduleName(workspace: ResourceWorkspace, key?: string | null) {
  return key ? moduleLabels(workspace).get(key) || key : '未归类'
}

export function workspaceMatches(data: ResourceWorkspace, projectCode: string, projectId?: number) {
  if (!data || data.projectCode !== projectCode || !Number.isSafeInteger(data.projectId) || data.projectId <= 0
      || (projectId !== undefined && data.projectId !== projectId)
      || !Array.isArray(data.modules) || !Array.isArray(data.resources)) return false
  const ids = new Set<string>()
  return data.resources.every(row => {
    const id = resourceId(row)
    if (ids.has(id) || !Object.prototype.hasOwnProperty.call(resourceTypes, row.subjectType) || !Number.isSafeInteger(row.subjectId)
        || row.subjectId <= 0 || !row.qualifiedName || !Array.isArray(row.referenceModuleKeys)) return false
    ids.add(id)
    return true
  })
}

export function belongsToPage(row: BusinessResource, page?: ProjectPage) {
  return row.subjectType === 'PAGE' && row.subjectId === page?.id && row.qualifiedName === page.pageKey
}

export function pageState(row: BusinessResource, page?: ProjectPage) {
  if (page?.lifecycleStatus === 'ARCHIVED' || row.status === 'ARCHIVED') return '已归档'
  if (!page) return '待核对'
  if (page.sourceType === 'AI_SCAN' && !page.actions.length) return '仅扫描'
  if (!page.actions.length) return '无动作'
  const current = page.actions.filter(action => action.status === 'ACTIVE')
  if (!current.length) return '无启用动作'
  const states = current.map(action => page.actionVerifications?.[action.id]?.state)
  if (states.includes('FAILED')) return '验证失败'
  if (states.includes('UNKNOWN')) return '验证状态未知'
  if (states.includes('EXPIRED')) return '验证已过期'
  if (states.every(state => state === 'SUCCESS')) return '验证成功'
  return states.includes('SUCCESS') ? '部分已验证' : '待验证'
}

export function verificationLabel(page: ProjectPage | undefined, action: ProjectPageAction, withTime = false) {
  const receipt = page?.actionVerifications?.[action.id]
  if (!receipt) return '待验证'
  const label = { SUCCESS: '验证成功', FAILED: '验证失败', EXPIRED: '验证已过期', UNKNOWN: '验证状态未知' }[receipt.state]
  return [label || '验证状态未知', withTime && receipt.completedAt?.replace('T', ' ')].filter(Boolean).join(' · ')
}

export function resourceStatus(row: BusinessResource, page?: ProjectPage) {
  if (row.subjectType === 'PAGE') return pageState(row, page)
  return statusLabel(row.status)
}
export function statusLabel(status: string) {
  const labels: Record<string, string> = { ACTIVE: '有效', DISABLED: '已停用', ENABLED: '已启用', ACCEPTED: '已接纳',
    DISCOVERED: '契约待接纳', CONTRACT_DRIFT: '契约已变化', CONFLICT: '来源冲突', SOURCE_MISSING: '来源缺失',
    SOURCE_UNCONFIRMED: '来源待确认', REMOVED: '已移除',
    PENDING: '待处理', ARCHIVED: '已归档', DRAFT: '草稿', CHANGED: '有变更', MISSING: '来源缺失', REJECTED: '已拒绝' }
  return labels[status] || status || '待核对'
}

export const reviewLabels: Record<ActionReviewStatus, string> = {
  CONTRACT_CHANGED: '契约变化待重审', PENDING: '待审核', APPROVED: '已审核',
}

export function reviewState(page: ProjectPage | undefined, action: ProjectPageAction) {
  const value = page?.actionReviewStatuses?.[action.id]
  return value && Object.prototype.hasOwnProperty.call(reviewLabels, value) ? value : undefined
}

export function reviewLabel(page: ProjectPage | undefined, action: ProjectPageAction) {
  const state = reviewState(page, action)
  return state ? reviewLabels[state] : '审核状态未知'
}

export function reviewSummary(page?: ProjectPage) {
  if (!page?.actions.length) return ''
  const counts = new Map<string, number>()
  for (const action of page.actions) {
    const label = reviewLabel(page, action)
    counts.set(label, (counts.get(label) || 0) + 1)
  }
  return [...Object.values(reviewLabels), '审核状态未知'].filter(label => counts.has(label))
    .map(label => counts.size === 1 ? label : `${label} ${counts.get(label)}`).join(' · ')
}

export function matchesKeywords(row: BusinessResource, page: ProjectPage | undefined, keyword: string,
                                actionKeyword = '', actionStatus = '', reviewStatus = '', focused?: ProjectPageAction) {
  const searchable = [row.qualifiedName, row.title, row.methodDescription, row.routePattern, row.componentPath, row.legacyModuleName,
    row.legacyModuleKey, page?.description, page?.componentPath, page?.routePattern].join(' ').toLowerCase()
  const terms = keyword.trim().toLowerCase().split(/\s+/).filter(term => !searchable.includes(term))
  const actionTerm = actionKeyword.trim().toLowerCase()
  if (!terms.length && !actionTerm && !actionStatus && !reviewStatus) return true
  return !!(focused ? [focused] : page?.actions)?.some(action => {
    if (reviewStatus && reviewState(page, action) !== reviewStatus) return false
    const text = [action.title, action.actionKey, action.description, action.permissionKey, ...action.allowedAgentIds || []].join(' ').toLowerCase()
    return (!actionStatus || action.status === actionStatus) && text.includes(actionTerm) && terms.every(term => text.includes(term))
  })
}

export function planAssignments(rows: BusinessResource[], primary: string | null | undefined,
                                references: string[] | undefined, mode: 'replace' | 'add' | 'remove' = 'replace'): ResourceAssignment[] {
  return rows.map(row => {
    const primaryModuleKey = primary === undefined ? row.primaryModuleKey : primary
    const previous = row.referenceModuleKeys
    const refs = references === undefined ? previous : mode === 'add' ? [...previous, ...references]
      : mode === 'remove' ? previous.filter(key => !references.includes(key)) : references
    return { subjectType: row.subjectType, subjectId: row.subjectId, primaryModuleKey,
      referenceModuleKeys: [...new Set(refs.filter(key => key !== primaryModuleKey))], expectedRevision: row.revision }
  })
}

export function assignmentChanged(row: BusinessResource, change: ResourceAssignment) {
  return row.primaryModuleKey !== change.primaryModuleKey || row.referenceModuleKeys.length !== change.referenceModuleKeys.length
    || row.referenceModuleKeys.some(key => !change.referenceModuleKeys.includes(key))
}

export function withoutCapabilityOverlay(query: LocationQueryRaw) {
  const next = { ...query }
  for (const key of ['apiDetail', 'methodDetail', 'methodAssetId', 'capabilityPanel', 'tool', 'changePage', 'changeSearch', 'changeMethod', 'changes']) {
    delete next[key]
  }
  return next
}

// Resolve against the current module, never fetch an arbitrary asset id supplied by a link.
export function linkedCapability(rows: BusinessResource[], query: LocationQuery) {
  const { apiDetail, methodDetail, methodAssetId } = query
  if (apiDetail !== undefined) {
    if (methodDetail !== undefined || methodAssetId !== undefined) return
    return rows.find(row => row.subjectType === 'HTTP_API' && String(row.subjectId) === apiDetail)
  }
  if (typeof methodDetail !== 'string' || !methodDetail.trim()) return
  const matches = rows.filter(row => row.subjectType === 'BUSINESS_METHOD'
    && (methodAssetId === undefined || String(row.subjectId) === methodAssetId)
    && row.qualifiedName === methodDetail)
  return matches.length === 1 ? matches[0] : undefined
}

export function projectError(cause: unknown, fallback: string) {
  const status = (cause as { response?: { status?: number } })?.response?.status
  if (status === 401) return '登录状态已失效，请重新登录。'
  if (status === 403) return '当前账号没有对应项目权限，请联系项目管理员。'
  if (status === 404) return '对象不存在或不可访问，请核对项目与资源。'
  if (status === 409) return '数据已经变更，请关闭窗口并刷新后重新核对。'
  return fallback
}
