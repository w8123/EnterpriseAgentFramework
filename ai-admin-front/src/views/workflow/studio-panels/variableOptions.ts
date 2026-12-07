import type { FieldType, StudioVariableOption } from '@/types/studio'

export const STUDIO_VARIABLE_GROUP_ORDER = [
  '用户输入',
  'Workflow 输入',
  '环境变量',
  '业务变量',
  '交互变量',
  '节点输出',
  '系统变量',
  '运行态变量',
  '高级表达式',
] as const

export const FALLBACK_STUDIO_VARIABLES: StudioVariableOption[] = [
  { value: 'params', label: '用户输入 · 全部参数', group: '用户输入', description: '用户输入节点写入的 params 对象', valueType: 'object' },
  { value: 'params.question', label: '用户输入 · 用户问题', group: '用户输入', description: '用户输入节点的 question 字段', valueType: 'string' },
  { value: 'sys.userId', label: '系统变量 · 当前用户 ID', group: '系统变量', description: '运行上下文中的用户标识', valueType: 'string' },
  { value: 'sys.tenantId', label: '系统变量 · 租户 ID', group: '系统变量', description: '运行上下文中的租户标识', valueType: 'string' },
  { value: 'sys.roles', label: '系统变量 · 用户角色', group: '系统变量', description: '当前用户角色列表', valueType: 'array' },
  { value: 'sys.projectCode', label: '系统变量 · 所属项目', group: '系统变量', description: '工作流所属项目编码', valueType: 'string' },
  { value: 'sys.runId', label: '系统变量 · 运行编号', group: '系统变量', description: '本次运行的编号', valueType: 'string' },
  { value: 'sys.today', label: '系统变量 · 今天日期', group: '系统变量', description: '运行开始日期 yyyy-MM-dd', valueType: 'string' },
  { value: 'input', label: '运行态 · 原始输入消息', group: '运行态变量', description: '本次运行的原始消息', valueType: 'string' },
  { value: 'answer', label: '运行态 · 最终回答', group: '运行态变量', description: '当前已生成的 answer', valueType: 'string' },
  { value: 'lastOutput', label: '运行态 · 上一步输出', group: '运行态变量', description: '便捷变量，适合快速串联原型', valueType: 'any' },
  { value: 'lastRoute', label: '运行态 · 命中分支', group: '运行态变量', description: '条件或意图分类节点最近一次路由', valueType: 'string' },
]

export function normalizeVariableType(raw?: string | null): FieldType | 'any' {
  const normalized = String(raw || '').trim().toLowerCase()
  if (!normalized) return 'any'
  if (normalized === 'string' || normalized === 'text') return 'string'
  if (normalized === 'integer' || normalized === 'int' || normalized === 'long') return 'integer'
  if (normalized === 'number' || normalized === 'float' || normalized === 'double' || normalized === 'decimal') return 'number'
  if (normalized === 'boolean' || normalized === 'bool') return 'boolean'
  if (normalized === 'array' || normalized.startsWith('array[') || normalized === 'list') return 'array'
  if (normalized === 'object' || normalized === 'map' || normalized === 'json') return 'object'
  if (normalized === 'file') return 'file'
  return 'any'
}

export function formatVariableTypeBadge(valueType?: FieldType | 'any'): string {
  switch (valueType) {
    case 'string': return 'String'
    case 'number': return 'Number'
    case 'integer': return 'Int'
    case 'boolean': return 'Bool'
    case 'array': return 'Array'
    case 'object': return 'Object'
    case 'file': return 'File'
    default: return 'Any'
  }
}

export function normalizeStudioVariableOption(item: string | StudioVariableOption): StudioVariableOption {
  if (typeof item !== 'string') {
    return {
      ...item,
      valueType: item.valueType ? normalizeVariableType(item.valueType) : inferTypeFromPath(item.value),
    }
  }
  if (item.startsWith('env.')) {
    return { value: item, label: `环境变量 · ${item.slice(4)}`, group: '环境变量', description: '工作流级常量', valueType: 'string' }
  }
  if (item.startsWith('sys.')) {
    return { value: item, label: `系统变量 · ${item.slice(4)}`, group: '系统变量', description: item, valueType: inferTypeFromPath(item) }
  }
  if (item.startsWith('nodeOutput.')) {
    return { value: item, label: `节点输出 · ${item.slice(11)}`, group: '节点输出', description: item, valueType: inferTypeFromPath(item) }
  }
  if (item.startsWith('var.')) {
    return { value: item, label: `业务变量 · ${item.slice(4)}`, group: '业务变量', description: item, valueType: inferTypeFromPath(item) }
  }
  if (item.startsWith('params')) {
    return {
      value: item,
      label: item === 'params' ? '用户输入 · 全部参数' : `用户输入 · ${item.slice(7)}`,
      group: '用户输入',
      description: item,
      valueType: item === 'params' ? 'object' : inferTypeFromPath(item),
    }
  }
  if (['input', 'answer', 'lastOutput', 'previousOutput', 'lastRoute', 'lastSuccess', 'lastError'].includes(item)) {
    return { value: item, label: `运行态 · ${item}`, group: '运行态变量', description: item, valueType: inferTypeFromPath(item) }
  }
  return { value: item, label: `表达式 · ${item}`, group: '高级表达式', description: item, valueType: 'any' }
}

function inferTypeFromPath(path: string): FieldType | 'any' {
  if (!path) return 'any'
  if (path === 'sys.roles' || path.endsWith('.hits') || path.endsWith('.items') || path.endsWith('.branches') || path.endsWith('.outputs')) return 'array'
  if (path.endsWith('.count') || path.endsWith('.hitCount') || path.endsWith('.statusCode') || path.endsWith('.iterations') || path.endsWith('.chunkCount')) return 'integer'
  if (path.endsWith('.empty') || path.endsWith('.written') || path.endsWith('.approved') || path === 'lastSuccess') return 'boolean'
  if (path === 'params' || path === 'lastError' || path.endsWith('.headers') || path.endsWith('.variables')) return 'object'
  if (path === 'input' || path === 'answer' || path === 'lastRoute' || path.startsWith('sys.') || path.startsWith('env.')) return 'string'
  return 'any'
}

export function groupStudioVariableOptions(
  options: Array<string | StudioVariableOption> | undefined,
  keyword = '',
  extra: StudioVariableOption[] = [],
  includeFallback = true,
  preferredTypes: Array<FieldType | 'any'> = [],
) {
  const map = new Map<string, StudioVariableOption>()
  if (includeFallback) {
    for (const item of FALLBACK_STUDIO_VARIABLES) map.set(item.value, item)
  }
  for (const item of extra) {
    if (item.value) map.set(item.value, normalizeStudioVariableOption(item))
  }
  for (const raw of options || []) {
    const opt = normalizeStudioVariableOption(raw)
    if (opt.value) map.set(opt.value, opt)
  }
  const needle = keyword.trim().toLowerCase()
  const filtered = Array.from(map.values()).filter((item) => {
    if (!needle) return true
    return [item.label, item.value, item.group, item.description, item.source, item.valueType]
      .filter(Boolean)
      .join(' ')
      .toLowerCase()
      .includes(needle)
  })
  const preferredSet = new Set(preferredTypes.map((type) => normalizeVariableType(type)))
  const sortPreferred = (list: StudioVariableOption[]) => {
    if (!preferredSet.size) return list
    return [...list].sort((a, b) => {
      const aHit = preferredSet.has(a.valueType || 'any') ? 0 : 1
      const bHit = preferredSet.has(b.valueType || 'any') ? 0 : 1
      return aHit - bHit
    })
  }
  const knownGroups = new Set<string>(STUDIO_VARIABLE_GROUP_ORDER)
  const extraGroups = Array.from(new Set(filtered.map((item) => item.group).filter((g) => g && !knownGroups.has(g))))
  const order = [...STUDIO_VARIABLE_GROUP_ORDER, ...extraGroups]
  return order
    .map((group) => ({ group, options: sortPreferred(filtered.filter((item) => item.group === group)) }))
    .filter((group) => group.options.length > 0)
}
