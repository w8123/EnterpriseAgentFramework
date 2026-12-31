import type { BusinessItem } from '@/api/agentBusinessCatalog'

export type Rule = 'ALL' | 'READ'
export type Strategy = 'AUTO' | 'FULL' | 'SEARCH'
export const strategyNames = { AUTO: '自动', FULL: '全量加载', SEARCH: '按需检索' }
export interface BusinessScope {
  projectCode: string
  mode: 'ALL' | 'CUSTOM'
  follow: Rule
  modules: Record<string, Rule>
  include: string[]
  exclude: string[]
  writes?: Record<string, string>
  pins?: Record<string, string[]>
}
export function emptyScope(projectCode: string): BusinessScope {
  return { projectCode, mode: 'ALL', follow: 'ALL', modules: {}, include: [], exclude: [] }
}

export function isProjectModule(key: string) {
  return key.startsWith('project-module:') && !!key.slice('project-module:'.length).trim()
}

export function validBusinessSources(value?: Record<string, unknown>): boolean {
  if (!value) return true
  if (value.ownerEnabled !== undefined && typeof value.ownerEnabled !== 'boolean') return false
  return value.sourceVersion === 2 || !['sourceVersion', 'ownerEnabled', 'systems', 'writeRequests'].some(key => key in value)
}

export const businessEntries = [
  { key: 'interfaces', title: '业务接口', help: '按员工权限执行。写入需在自定义范围明确选择，发布前逐项核对。' },
  { key: 'pages', title: '页面导航', help: '查找并打开有已审核动作的业务页面。' },
  { key: 'actions', title: '页面操作', help: '确认后读取页面或填写草稿，必要时自动跳转。' },
] as const

export const newBusinessDiscovery = {
  interfaces: true, pages: true, actions: true, hybrid: true, limit: 8,
  strategy: 'AUTO' as Strategy, threshold: 12,
}

export function discoveryConfig(raw: string) {
  try {
    const root = JSON.parse(raw?.trim() || '{}')
    if (!root || typeof root !== 'object' || Array.isArray(root)) return null
    const value = root.businessDiscovery
    if (value !== undefined && (!value || typeof value !== 'object' || Array.isArray(value))) return null
    if (!validBusinessSources(value)) return null
    const scope = value?.scope
    if (scope !== undefined && (!scope || typeof scope.projectCode !== 'string' || !['ALL', 'CUSTOM'].includes(scope.mode)
      || (scope.follow !== undefined && !['READ','ALL'].includes(scope.follow))
      || (scope.modules !== undefined && (!scope.modules || typeof scope.modules !== 'object' || Array.isArray(scope.modules)
        || !Object.keys(scope.modules).every(isProjectModule)
        || Object.values(scope.modules).some(rule => rule !== 'READ' && rule !== 'ALL')))
      || (scope.writes !== undefined && (!scope.writes || typeof scope.writes !== 'object' || Array.isArray(scope.writes)
        || Object.values(scope.writes).some(version => typeof version !== 'string' || !/^[0-9a-f]{64}$/.test(version))))
      || (scope.pins !== undefined && (!scope.pins || typeof scope.pins !== 'object' || Array.isArray(scope.pins)
        || Object.values(scope.pins).some(list => !Array.isArray(list) || !list.length
          || list.some(version => typeof version !== 'string' || !/^[0-9a-f]{64}$/.test(version)))))
      || [scope.include, scope.exclude].some(keys => keys !== undefined && (!Array.isArray(keys) || keys.some(k => typeof k !== 'string'))))) return null
    return {
      root,
      settings: {
        ...newBusinessDiscovery, pages: false, actions: false, strategy: 'SEARCH',
        embeddingModelInstanceId: '', rerankModelInstanceId: '', ...value,
        scope: scope ? { ...emptyScope(scope.projectCode), ...scope } : undefined,
      } as typeof newBusinessDiscovery & { embeddingModelInstanceId: string; rerankModelInstanceId: string; scope?: BusinessScope },
    }
  } catch {
    return null
  }
}

export function summarizeBusinessDiscovery(enabled: boolean, raw: string) {
  if (!enabled) return { badge: '关闭', text: '不直接使用项目业务能力' }
  const settings = discoveryConfig(raw)?.settings
  if (!settings) return { badge: '待检查', text: '请检查高级设置中的扩展配置' }
  const names = businessEntries.filter(item => settings[item.key]).map(item => item.title)
  const mode = settings.hybrid ? '混合检索' : '关键词检索'
  const rule = settings.scope?.pins ? '已固定 ' + Object.keys(settings.scope.pins).length + ' 项'
    : settings.scope?.mode === 'CUSTOM' ? '自定义' : settings.scope?.follow === 'READ' ? '项目只读' : '项目范围'
  return {
    badge: `${names.length}/${businessEntries.length}`,
    text: names.length ? `${rule} · ${names.join('、')} · ${strategyNames[settings.strategy]} · ${mode}最多 ${settings.limit} 项` : '未开启任何业务入口',
  }
}

export function updateDiscovery(raw: string, key: string, value: boolean | number | string | BusinessScope) {
  const parsed = discoveryConfig(raw)
  if (!parsed) return raw
  const businessDiscovery = { ...parsed.root.businessDiscovery, [key]: value }
  if (value === '') delete businessDiscovery[key]
  return JSON.stringify({ ...parsed.root, businessDiscovery }, null, 2)
}

export type DiscoverySettings = NonNullable<ReturnType<typeof discoveryConfig>>['settings']

export function entryEnabled(item: BusinessItem, settings: DiscoverySettings) {
  return item.type === 'PAGE' ? settings.pages : item.type === 'ACTION' ? settings.actions : settings.interfaces
}

export function realWrite(item: BusinessItem) {
  return !item.readOnly && item.type !== 'ACTION'
}

/** Owner publication checks the first current version of each explicitly selected write. */
export function writeVersion(item: BusinessItem) {
  const token = item.versions?.[0]
  if (item.readOnly !== false || typeof item.approval !== 'boolean'
    || !['CAPABILITY', 'HTTP_API', 'WORKFLOW'].includes(item.type)
    || !item.key.startsWith(item.type + ':') || item.key.length > 768 || /[\u0000-\u001f\u007f-\u009f]/.test(item.key)
    || typeof token !== 'string' || !/^[0-9a-f]{64}$/.test(token)) return undefined
  return token
}

function byModule(item: BusinessItem, scope: BusinessScope) {
  return !realWrite(item) && Object.keys(item.groups).some(key => isProjectModule(key)
    && (scope.modules[key] === 'ALL' || (scope.modules[key] === 'READ' && item.readOnly)))
}

export function selection(scope: BusinessScope) {
  const included = new Set(scope.include)
  const excluded = new Set(scope.exclude)
  return (item: BusinessItem) => {
    if (scope.pins) {
      const versions = scope.pins[item.key]
      if (!versions) return '未选'
      if (!item.versions?.some(version => versions.includes(version))) return '版本变化'
      return '已固定'
    }
    if (realWrite(item)) {
      if (scope.mode === 'CUSTOM' && excluded.has(item.key)) return '已排除'
      const approved = scope.writes?.[item.key]
      if (scope.mode !== 'CUSTOM' || !included.has(item.key) || !approved) return '未选'
      return writeVersion(item) === approved ? '按项选择' : '版本变化'
    }
    if (scope.mode === 'ALL') return scope.follow === 'ALL' || item.readOnly ? '随项目' : '非只读'
    if (excluded.has(item.key)) return '已排除'
    if (included.has(item.key)) return '按项选择'
    return byModule(item, scope) ? '随模块' : '未选'
  }
}
export function isSelected(source: ReturnType<ReturnType<typeof selection>>) {
  return source === '按项选择' || source === '随模块' || source === '随项目' || source === '已固定'
}

/** Explicit write-only action. Never expand a module rule, replace a previous version, or undo an exclusion. */
export function planWriteBatch(scope: BusinessScope, matches: BusinessItem[]) {
  if (scope.mode !== 'CUSTOM' || scope.pins) return null
  const include = new Set(scope.include)
  const exclude = new Set(scope.exclude)
  const writes = { ...scope.writes }
  const seen = new Set<string>()
  let approval = 0, direct = 0, excluded = 0, unavailable = 0, selected = 0, changed = 0
  for (const row of matches) {
    if (!realWrite(row) || seen.has(row.key)) continue
    seen.add(row.key)
    if (exclude.has(row.key)) { excluded++; continue }
    const token = writeVersion(row)
    if (!token) { unavailable++; continue }
    if (writes[row.key]) {
      if (writes[row.key] === token && include.has(row.key)) selected++
      else changed++
      continue
    }
    include.add(row.key)
    writes[row.key] = token
    if (row.approval) approval++
    else direct++
  }
  if (!seen.size) return null
  const count = direct + approval
  const overLimit = include.size + exclude.size > 20000
  const next = count && !overLimit ? { ...scope, include: [...include], writes } : null
  return { count, direct, approval, selected, excluded, unavailable, changed, overLimit, next }
}

/** Match all filtered rows, not just the page on screen. A deliberate exclusion wins across groups. */
export function selectItems(scope: BusinessScope, items: BusinessItem[], choice: boolean | 'READ'): BusinessScope {
  if (scope.mode !== 'CUSTOM' || scope.pins) return scope
  const included = new Set(scope.include)
  const excluded = new Set(scope.exclude)
  const writes = { ...scope.writes }
  for (const row of items) {
    const on = choice === 'READ' ? row.readOnly : choice
    if (on && realWrite(row) && (items.length !== 1 || !writeVersion(row))) continue
    if (choice === 'READ' && realWrite(row) && excluded.has(row.key)) continue
    included.delete(row.key)
    excluded.delete(row.key)
    delete writes[row.key]
    if (on && realWrite(row)) writes[row.key] = row.versions![0]
    if (choice === false && realWrite(row)) excluded.add(row.key)
    else if (byModule(row, scope)) {
      if (!on) excluded.add(row.key)
    } else if (on) included.add(row.key)
  }
  return { ...scope, include: [...included], exclude: [...excluded], writes, pins: undefined }
}

/** Freezing copies the effective selection; re-enabling a module keeps explicit exceptions. */
export function moduleRule(scope: BusinessScope, key: string, rule: Rule | 'FIXED', rows: BusinessItem[]): BusinessScope {
  if (!isProjectModule(key)) throw new Error('请按正式业务模块选择能力')
  const modules = { ...scope.modules }
  if (rule === 'FIXED') {
    const source = selection(scope)
    delete modules[key]
    return selectItems({ ...scope, modules }, rows.filter(row => !realWrite(row) && isSelected(source(row))), true)
  }
  modules[key] = rule
  const inherited = new Set(rows.filter(row => !realWrite(row) && (rule === 'ALL' || row.readOnly)).map(row => row.key))
  // A previously selected write may now be a read. Its old token must not survive the move into a module rule.
  const writes = scope.writes && Object.fromEntries(Object.entries(scope.writes).filter(([id]) => !inherited.has(id)))
  return { ...scope, modules, include: scope.include.filter(id => !inherited.has(id)), writes, pins: undefined }
}

export function loadingPreview(items: BusinessItem[], settings: DiscoverySettings, maxBytes: number) {
  const available = items.filter(i => i.bytes != null)
  if (!available.length) return { count: 0, text: '不加载' }
  const budget = available.length > 64 || available.reduce((n, i) => n + (i.bytes ?? 0), 0) > maxBytes
  const auto = settings.strategy === 'AUTO' && available.length > settings.threshold
  const text = settings.strategy === 'SEARCH' ? '按需检索'
    : budget ? '超出目录预算，按需检索' : auto ? '超过全量上限，按需检索' : '全量加载'
  return { count: available.length, text }
}
