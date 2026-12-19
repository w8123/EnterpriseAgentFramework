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
}
export function emptyScope(projectCode: string): BusinessScope {
  return { projectCode, mode: 'ALL', follow: 'ALL', modules: {}, include: [], exclude: [] }
}

export const businessEntries = [
  { key: 'interfaces', title: '业务接口', help: '查询按员工权限执行，写入按项目规则审批。' },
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
    const scope = value?.scope
    if (scope !== undefined && (!scope || typeof scope.projectCode !== 'string' || !['ALL', 'CUSTOM'].includes(scope.mode)
      || (scope.follow !== undefined && !['READ','ALL'].includes(scope.follow))
      || (scope.modules !== undefined && (!scope.modules || typeof scope.modules !== 'object' || Array.isArray(scope.modules)
        || Object.values(scope.modules).some(rule => rule !== 'READ' && rule !== 'ALL')))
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
  const rule = settings.scope?.mode === 'CUSTOM' ? '自定义' : settings.scope?.follow === 'READ' ? '项目只读' : '项目全部'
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

function byModule(item: BusinessItem, scope: BusinessScope) {
  return Object.keys(item.groups).some(key => scope.modules[key] === 'ALL' || (scope.modules[key] === 'READ' && item.readOnly))
}

export function selection(scope: BusinessScope) {
  const included = new Set(scope.include)
  const excluded = new Set(scope.exclude)
  return (item: BusinessItem) => {
    if (scope.mode === 'ALL') return scope.follow === 'ALL' || item.readOnly ? '随项目' : '非只读'
    if (excluded.has(item.key)) return '已排除'
    if (included.has(item.key)) return '单选'
    return byModule(item, scope) ? '随模块' : '未选'
  }
}
export function isSelected(source: ReturnType<ReturnType<typeof selection>>) {
  return source === '单选' || source === '随模块' || source === '随项目'
}

/** Match all filtered rows, not just the page on screen. A deliberate exclusion wins across groups. */
export function selectItems(scope: BusinessScope, items: BusinessItem[], choice: boolean | 'READ'): BusinessScope {
  const included = new Set(scope.include)
  const excluded = new Set(scope.exclude)
  for (const row of items) {
    const on = choice === 'READ' ? row.readOnly : choice
    included.delete(row.key)
    excluded.delete(row.key)
    if (byModule(row, scope)) {
      if (!on) excluded.add(row.key)
    } else if (on) included.add(row.key)
  }
  return { ...scope, include: [...included], exclude: [...excluded] }
}

/** Freezing copies the effective selection; re-enabling a module keeps explicit exceptions. */
export function moduleRule(scope: BusinessScope, key: string, rule: Rule | 'FIXED', rows: BusinessItem[]): BusinessScope {
  const modules = { ...scope.modules }
  if (rule === 'FIXED') {
    const source = selection(scope)
    delete modules[key]
    return selectItems({ ...scope, modules }, rows.filter(row => isSelected(source(row))), true)
  }
  modules[key] = rule
  const inherited = new Set(rows.filter(row => rule === 'ALL' || row.readOnly).map(row => row.key))
  return { ...scope, modules, include: scope.include.filter(id => !inherited.has(id)) }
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
