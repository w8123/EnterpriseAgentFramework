import type { BusinessResource, ResourceWorkspace } from '@/api/projectBusinessResources'
import type { DisplayBinding, DisplayItem, ProjectSemantics } from '@/api/projectSemantics'
import { isCurrentResource, UNASSIGNED } from './resourceModel'

export const displayStatuses = {
  PENDING: '待核实', UNMAPPED: '未映射', COMPUTED: '前端计算', MOCK: '模拟值', STATIC: '静态内容',
  CONFLICT: '证据冲突', MAPPED: '已映射', STALE: '已失效',
}
export const purposes = {
  VALUE: '本值', TREND: '趋势', LIST: '列表', SUMMARY: '汇总', YOY: '同比', MOM: '环比', TARGET: '目标',
}
export const parameterSources = {
  USER: '用户输入', PAGE: '页面筛选', TIME: '时间条件', FIXED: '固定值', UPSTREAM: '前置查询', DEFAULT: '业务默认',
}

export function validInventory(overview: ProjectSemantics, code: string, projectId: number) {
  if (overview?.projectCode !== code || overview.projectId !== projectId || !Number.isSafeInteger(overview.revision)) return false
  const rows = overview.displayItems ?? []
  if (!Array.isArray(rows) || rows.some(item => !item?.key || typeof item.title !== 'string' ||
    !Object.prototype.hasOwnProperty.call(displayStatuses, item.status) || !Object.prototype.hasOwnProperty.call(purposes, item.purpose) ||
    (item.bindings != null && !Array.isArray(item.bindings)))) return false
  const index = overview.displayIndex
  const counts = overview.displayCoverage
  return (!index || (index.projectId === projectId && index.revision === overview.revision)) &&
    new Set(rows.map(item => item.key)).size === rows.length &&
    (!counts || (counts.total === rows.length && counts.mapped === rows.filter(r => r.status === 'MAPPED').length &&
      (counts.known === undefined || counts.known === (rows.length > 0))))
}

// If a workspace snapshot is provided and a bound capability is no longer active,
// downgrade stale MAPPED items to UNMAPPED so coverage never over-counts removed bindings.
export function currentInventory(data: ProjectSemantics, workspace?: ResourceWorkspace): ProjectSemantics {
  if (!workspace || !workspace.resources.length) return data
  const removedKeys = new Set(
    workspace.resources
      .filter(row => !isCurrentResource(row))
      .map(row => row.subjectType + '/' + row.qualifiedName),
  )
  for (const row of workspace.resources) {
    if (isCurrentResource(row)) removedKeys.delete(row.subjectType + '/' + row.qualifiedName)
  }
  if (!removedKeys.size) return data
  let changed = false
  const disputes = (data.disputes ?? []).flatMap(issue => {
    const names = issue.qualifiedNames
    if (!names?.length) return [issue]
    const current = names.filter(name => !removedKeys.has('BUSINESS_METHOD/' + name))
    if (names.length === current.length) return [issue]
    changed = true
    return current.length ? [{ ...issue, qualifiedNames: current }] : []
  })
  const displayItems = data.displayItems?.map((item): DisplayItem => {
    if (!item.bindings?.length) return item
    const bindings = item.bindings.filter(binding =>
      !removedKeys.has((binding.assetKind || 'BUSINESS_METHOD') + '/' + binding.qualifiedName))
    if (bindings.length === item.bindings.length) return item
    changed = true
    return { ...item, bindings, status: item.status === 'MAPPED' ? 'UNMAPPED' : item.status, statusReason: undefined }
  })
  if (!changed) return data
  return { ...data, disputes, openDisputeCount: disputes.filter(issue => issue.status === 'OPEN').length,
    displayItems, displayCoverage: undefined, displayIndex: undefined }
}

export function inventoryScope(items: DisplayItem[], module: string, batch?: string) {
  return items.filter(item => (!module || (module === UNASSIGNED ? !item.module : item.module === module)) &&
    (batch == null || (item.batch || '') === batch))
}

export function inventoryStats(rows: DisplayItem[], modules: Array<{ moduleKey: string; name: string }>) {
  const mapped = rows.filter(item => item.status === 'MAPPED').length
  const present = new Set(rows.map(row => row.module))
  return {
    total: rows.length, mapped,
    metrics: new Set(rows.map(item => item.termKey).filter(Boolean)).size,
    pending: rows.filter(item => ['STALE', 'CONFLICT', 'PENDING', 'UNMAPPED', 'COMPUTED'].includes(item.status)).length,
    stale: rows.filter(item => item.status === 'STALE').length,
    conflicts: rows.filter(item => item.status === 'CONFLICT').length,
    unassessed: modules.filter(m => !present.has(m.moduleKey)).map(m => m.name),
    percent: rows.length ? Math.floor(mapped * 1000 / rows.length) / 10 : null,
  }
}

// Field identity includes the resource kind. Same path strings on unrelated resources are never linked.
export const bindingKey = (b: DisplayBinding) => JSON.stringify([b.assetKind, b.qualifiedName, b.path])
export function displayRelations(rows: DisplayItem[], resources: BusinessResource[]) {
  const byField = new Map<string, Set<DisplayItem>>()
  const byTerm = new Map<string, Set<DisplayItem>>()
  const byPage = new Map<string, Set<DisplayItem>>()
  const byResource = new Map(resources.filter(isCurrentResource).map(row => [row.subjectType + '/' + row.qualifiedName, row]))
  function add(index: Map<string, Set<DisplayItem>>, key: string, item: DisplayItem) {
    if (!index.has(key)) index.set(key, new Set())
    index.get(key)!.add(item)
  }
  for (const item of rows) {
    if (item.termKey) add(byTerm, item.termKey, item)
    if (item.pageKey) add(byPage, item.pageKey, item)
    for (const binding of item.bindings ?? []) {
      if (binding.assetKind && binding.path) add(byField, bindingKey(binding), item)
    }
  }
  return {
    byTerm, byPage, byField,
    page: (item: DisplayItem) => item.pageKey ? byResource.get('PAGE/' + item.pageKey) : undefined,
    capability: (binding: DisplayBinding) => binding.assetKind ? byResource.get(binding.assetKind + '/' + binding.qualifiedName) : undefined,
  }
}

export function searchInventory(rows: DisplayItem[], keyword: string, state: string, overview: ProjectSemantics) {
  const terms = new Map(overview.glossary.map(t => [t.key, [t.term, ...t.aliases ?? []].join(' ')]))
  const query = keyword.trim().toLowerCase()
  return rows.filter(row => {
    if (state && (state === 'GAP' ? !['STALE', 'CONFLICT', 'PENDING', 'UNMAPPED', 'COMPUTED'].includes(row.status) : row.status !== state)) return false
    return !query || [row.title, row.key, row.termKey, terms.get(row.termKey ?? ''), row.component, row.routePath, row.pageTitle,
      row.pageKey, row.scope, row.object, row.aggregation, row.module, purposes[row.purpose],
      ...row.bindings?.flatMap(b => [b.path, b.qualifiedName, b.usageKey]) ?? []].some(v => v?.toLowerCase().includes(query))
  })
}
