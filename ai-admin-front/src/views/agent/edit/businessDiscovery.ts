export const businessEntries = [
  { key: 'interfaces', title: '业务接口', help: '查询按员工权限执行，写入按项目规则审批。' },
  { key: 'pages', title: '页面导航', help: '查找并打开有已审核动作的业务页面。' },
  { key: 'actions', title: '页面操作', help: '确认后读取页面或填写草稿，必要时自动跳转。' },
] as const

export const newBusinessDiscovery = {
  interfaces: true, pages: true, actions: true, hybrid: true, limit: 8,
}

export function discoveryConfig(raw: string) {
  try {
    const root = JSON.parse(raw?.trim() || '{}')
    if (!root || typeof root !== 'object' || Array.isArray(root)) return null
    const value = root.businessDiscovery
    if (value !== undefined && (!value || typeof value !== 'object' || Array.isArray(value))) return null
    return {
      root,
      settings: {
        ...newBusinessDiscovery, pages: false, actions: false,
        embeddingModelInstanceId: '', rerankModelInstanceId: '', ...value,
      } as typeof newBusinessDiscovery & { embeddingModelInstanceId: string; rerankModelInstanceId: string },
    }
  } catch {
    return null
  }
}

export function summarizeBusinessDiscovery(enabled: boolean, raw: string) {
  if (!enabled) return { badge: '关闭', text: '已关闭按需查找项目业务能力' }
  const settings = discoveryConfig(raw)?.settings
  if (!settings) return { badge: '待检查', text: '请检查高级设置中的扩展配置' }
  const names = businessEntries.filter(item => settings[item.key]).map(item => item.title)
  const mode = settings.hybrid ? '混合检索' : '名称、编码和关键词检索'
  return {
    badge: `${names.length}/${businessEntries.length}`,
    text: names.length ? `${names.join('、')} · ${mode} · 每次最多 ${settings.limit} 项` : '未开启任何业务入口',
  }
}

export function updateDiscovery(raw: string, key: string, value: boolean | number | string) {
  const parsed = discoveryConfig(raw)
  if (!parsed) return raw
  const businessDiscovery = { ...parsed.root.businessDiscovery, [key]: value }
  if (value === '') delete businessDiscovery[key]
  return JSON.stringify({ ...parsed.root, businessDiscovery }, null, 2)
}
