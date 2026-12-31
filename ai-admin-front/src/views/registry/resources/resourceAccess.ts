import type {
  BusinessResource,
  InternalTool,
  InternalToolAccess,
  ResourceReleaseSummary,
  ResourceStage,
  ResourceWorkspace,
  StageFilter,
} from '@/api/projectBusinessResources'
import type { DisplayItem } from '@/api/projectSemantics'
import type { PendingMethodChange } from '@/types/registry'
import type { ProjectPage } from '@/types/pageWorkbench'
import { businessMethodReadiness } from '@/views/capability/businessMethodDetail'
import { methodChangeLabel } from './methodChanges'
import { belongsToPage, reviewState, reviewSummary, statusLabel } from './resourceModel'

export const accessLabels = { pending: '待处理', closed: '未开放', open: '已开放', restricted: '不可开放' } as const
export const stageFilterLabels: Record<Exclude<StageFilter, ''>, string> = {
  pending: '待处理',
  closed: '未开放',
  open: '已开放',
}
export type AccessGroup = keyof typeof accessLabels
export interface AccessState {
  group: AccessGroup
  label: string
  reason: string
}

const stageToGroup: Record<ResourceStage, AccessGroup> = {
  PENDING: 'pending',
  CLOSED: 'closed',
  OPEN: 'open',
  RESTRICTED: 'restricted',
}

export type ReleaseSnapshot = {
  enabled: boolean
  allowProject: boolean
  pagesEnabled: boolean
  operations: Map<string, InternalTool>
}

// The source directory and the release snapshot describe different lifecycles.
// Never match by display title, method suffix or the name of another operation.
export function releaseIndex(workspace: ResourceWorkspace, data: InternalToolAccess): ReleaseSnapshot {
  if (data.projectCode !== workspace.projectCode || data.projectId !== workspace.projectId
    || typeof data.enabled !== 'boolean' || typeof data.allowProject !== 'boolean' || !Array.isArray(data.operations)) {
    throw new Error('Invalid project release')
  }
  const operations = new Map<string, InternalTool>()
  for (const op of data.operations) {
    const key = op.sourceKind + ':' + op.sourceRef
    if (!['CAPABILITY', 'HTTP_API'].includes(op.sourceKind) || !op.sourceRef || typeof op.available !== 'boolean'
      || !['READ', 'WRITE'].includes(op.riskLevel) || !op.version || operations.has(key)) {
      throw new Error('Invalid operation')
    }
    operations.set(key, op)
  }
  return {
    enabled: data.enabled,
    allowProject: data.allowProject,
    pagesEnabled: Boolean(data.pagesEnabled),
    operations,
  }
}

export function projectAccess(row: BusinessResource, release: ReleaseSnapshot, change?: PendingMethodChange): AccessState {
  const method = row.subjectType === 'BUSINESS_METHOD'
  const op = release.operations.get((method ? 'CAPABILITY:' : 'HTTP_API:') + row.qualifiedName)
  if (change) {
    const label = methodChangeLabel(change)
    return { group: 'pending', label, reason: label + '。请先在待确认变更中核对契约差异。' }
  }
  if (row.status !== 'ACCEPTED') {
    const label = statusLabel(row.status)
    return { group: 'pending', label, reason: label + '。请在业务能力中核对定义与接纳状态。' }
  }
  if (method) {
    if (row.methodEnabled === false || row.sourceAvailability === 'DISABLED') {
      return { group: 'pending', label: '已停用', reason: '方法已停用，请先核实来源状态。' }
    }
    if (row.methodEnabled !== true || row.sourceAvailability !== 'READY') {
      const readiness = businessMethodReadiness({ status: row.status, enabled: true, sourceAvailability: row.sourceAvailability || 'SOURCE_UNKNOWN' })
      const label = row.sourceAvailability === 'READY' ? '启用状态待确认' : readiness.label
      return { group: 'pending', label, reason: row.sourceAvailability === 'READY'
        ? '启用状态未确认，请刷新目录并核对来源。' : readiness.label + '。' + readiness.description }
    }
  }
  // A healthy irreversible source still cannot be granted, even if an older
  // release described it as an ordinary write.
  if (row.riskLevel === 'IRREVERSIBLE') {
    return { group: 'restricted', label: '不可开放', reason: '不可逆写入不支持开放，请在原业务系统中办理。' }
  }
  if (op && (!op.available || op.riskLevel !== row.riskLevel)) {
    return { group: 'pending', label: '开放版本待重核', reason: '已保存的开放版本与当前来源不一致，请重新配置开放。' }
  }
  if (!release.enabled) return { group: 'closed', label: '未开放', reason: '项目尚未开启能力开放。' }
  if (!release.allowProject) return { group: 'closed', label: '未开放', reason: '项目尚未开启本系统开放范围。' }
  if (!op) return { group: 'closed', label: '未开放', reason: '已核验就绪，尚未列入项目开放范围。' }
  return {
    group: 'open',
    label: '已开放',
    reason: op.riskLevel === 'READ' ? '已开放只读能力。' : '已开放写操作，执行时按权限与审批规则控制。',
  }
}

export function capabilityStage(
  row: BusinessResource,
  release?: ReleaseSnapshot,
  summary?: ResourceReleaseSummary | null,
  change?: PendingMethodChange,
): AccessState {
  if (change) {
    const label = methodChangeLabel(change)
    return { group: 'pending', label, reason: label + '。请先核对待确认变更。' }
  }
  if (release) return projectAccess(row, release)
  if (row.stage && Object.prototype.hasOwnProperty.call(stageToGroup, row.stage)) {
    const group = stageToGroup[row.stage]
    const label = row.stageLabel || accessLabels[group]
    return { group, label, reason: label }
  }
  return projectAccess(row, {
    enabled: Boolean(summary?.enabled),
    allowProject: Boolean(summary?.allowProject),
    pagesEnabled: Boolean(summary?.pagesEnabled),
    operations: new Map(),
  })
}

export function pageStage(
  row: BusinessResource,
  page?: ProjectPage,
  release?: ReleaseSnapshot | ResourceReleaseSummary | null,
): AccessState {
  const pagesOpen = Boolean(release?.enabled && release?.allowProject && release?.pagesEnabled)
  if (page && belongsToPage(row, page)) {
    if (page.lifecycleStatus === 'ARCHIVED' || row.status === 'ARCHIVED') {
      return { group: 'pending', label: '已归档', reason: '页面已归档。' }
    }
    if (page.sourceType === 'AI_SCAN' && !page.actions.length) {
      return { group: 'pending', label: '仅扫描', reason: '页面仅完成扫描，尚未接入页面动作。' }
    }
    if (!page.actions.length) {
      return { group: 'pending', label: '无动作', reason: '页面尚未登记可执行动作。' }
    }
    const active = page.actions.filter(action => action.status === 'ACTIVE')
    if (!active.length) {
      return { group: 'pending', label: '无启用动作', reason: '页面暂无已启用的动作。' }
    }
    if (active.some(action => reviewState(page, action) !== 'APPROVED')) {
      const summary = reviewSummary(page) || '动作待审核'
      return { group: 'pending', label: summary, reason: '存在待审核或契约变化待重审的页面动作。' }
    }
    return pagesOpen
      ? { group: 'open', label: '已开放', reason: '页面动作已审核且项目已开启页面开放。' }
      : { group: 'closed', label: '未开放', reason: '页面动作已审核，尚未在配置开放中开启页面操作。' }
  }
  if (row.stage && Object.prototype.hasOwnProperty.call(stageToGroup, row.stage)) {
    const group = stageToGroup[row.stage]
    // Overlay live pagesOpen if release changed locally before directory reload
    if (release && (group === 'open' || group === 'closed')) {
      return pagesOpen
        ? { group: 'open', label: '已开放', reason: '页面动作已审核且项目已开启页面开放。' }
        : { group: 'closed', label: '未开放', reason: '页面动作已审核，尚未在配置开放中开启页面操作。' }
    }
    const label = row.stageLabel || accessLabels[group]
    return { group, label, reason: label }
  }
  if (row.status === 'ARCHIVED') return { group: 'pending', label: '已归档', reason: '页面已归档。' }
  if (!row.actionCount) return { group: 'pending', label: '无动作', reason: '页面尚未登记动作。' }
  return { group: 'pending', label: '待核对', reason: '待核对页面动作与审核状态。' }
}

export function resourceStage(
  row: BusinessResource,
  options: {
    pages?: Map<number, ProjectPage>
    release?: ReleaseSnapshot
    releaseSummary?: ResourceReleaseSummary | null
    changes?: Map<string, PendingMethodChange>
  } = {},
): AccessState {
  if (row.subjectType === 'PAGE') {
    const page = options.pages?.get(row.subjectId)
    return pageStage(row, belongsToPage(row, page) ? page : undefined, options.release ?? options.releaseSummary)
  }
  const change = row.subjectType === 'BUSINESS_METHOD' ? options.changes?.get(row.qualifiedName) : undefined
  return capabilityStage(row, options.release, options.releaseSummary, change)
}

export function matchesStageFilter(group: AccessGroup, filter: StageFilter): boolean {
  if (!filter) return true
  return group === filter
}

export function displayItemStage(
  item: DisplayItem,
  capabilityStages: Map<string, AccessGroup>,
  pagesOpen = false,
): Exclude<StageFilter, ''> {
  if (['STALE', 'CONFLICT', 'PENDING', 'UNMAPPED', 'COMPUTED'].includes(item.status)) return 'pending'
  if (item.status === 'STATIC' || item.status === 'MOCK') return pagesOpen ? 'open' : 'closed'
  const bound = (item.bindings ?? [])
    .map(b => capabilityStages.get((b.assetKind || 'BUSINESS_METHOD') + '/' + b.qualifiedName))
    .filter((s): s is AccessGroup => Boolean(s))
  if (!bound.length) return 'closed'
  if (bound.includes('pending')) return 'pending'
  if (bound.every(s => s === 'open')) return 'open'
  return 'closed'
}
