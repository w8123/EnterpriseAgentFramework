import type { StatusTone } from '@/components/common/glassWorkbench'
import type { BizIndex, FieldType, FilterOperator, FilterValue, IndexField, IndexStatus, SearchMode } from '@/types/bizIndex'

export const fieldLabels: Record<FieldType, string> = {
  string: '文本', number: '数值', date: '日期', boolean: '布尔',
}
export const modes: Record<SearchMode, string> = {
  HYBRID: '混合检索', EXACT: '精确匹配', KEYWORD: '关键词', VECTOR: '语义向量',
}

const statuses: Record<IndexStatus, { label: string; tone: StatusTone }> = {
  ACTIVE: { label: '已启用', tone: 'success' },
  PENDING: { label: '待激活', tone: 'warning' },
  REBUILDING: { label: '重建中', tone: 'info' },
  FAILED: { label: '重建失败', tone: 'danger' },
}
export function indexStatus(status: IndexStatus) {
  return statuses[status] ?? { label: '状态未知', tone: 'neutral' as const }
}

export function emptyField(): IndexField {
  return { name: '', label: '', type: 'string', required: false, semantic: false, keyword: false, filterable: false, weight: 1 }
}

export function fieldsOf(value: string): IndexField[] {
  try {
    const { fields } = JSON.parse(value)
    if (!Array.isArray(fields)) return []
    return fields.map(field => ({
      ...emptyField(), ...field, label: field.label ?? '', weight: field.weight ?? 1,
    }))
  } catch {
    return []
  }
}

export function sample(field: IndexField): FilterValue {
  if (field.type === 'date') return '2026-04-01'
  if (field.type === 'number') return 12
  if (field.type === 'boolean') return true
  return `示例${field.label || field.name}`
}

export function autoTemplate(fields: IndexField[]) {
  return fields.filter(f => f.semantic && f.name).map(f => `${f.label || f.name}：{${f.name}}`).join('\n')
}

export function templatePreview(template: string, fields: IndexField[]) {
  const map = new Map(fields.filter(f => f.semantic).map(f => [f.name, sample(f)]))
  return (template.trim() || autoTemplate(fields)).replace(/\{([^{}|]+)(?:\|([^{}]*))?\}/g,
    (token, name, fallback) => String(map.get(name) ?? fallback ?? token))
}

export const validFieldName = /^[A-Za-z][A-Za-z0-9_]{0,63}$/
export function invalidWeight({ weight }: IndexField) {
  return !Number.isFinite(weight) || weight < 0.01 || weight > 100 || Number(weight.toFixed(4)) !== weight
}

export function fieldIssue(field: IndexField, names: Set<string>, i: number) {
  if (!validFieldName.test(field.name)) return { selector: '.key input', message: `第 ${i + 1} 行字段名须以字母开头，限 64 位字母、数字或下划线。` }
  if (names.has(field.name.toLowerCase())) return { selector: '.key input', message: `字段名 ${field.name} 重复。` }
  if (/[{}]/.test(field.label)) return { selector: '.label input', message: `字段 ${field.name} 的显示名称不能包含大括号。` }
  if (!Object.prototype.hasOwnProperty.call(fieldLabels, field.type)) return { selector: '.type input', message: `请为 ${field.name} 选择类型。` }
  if (field.semantic && field.type !== 'string') return { selector: '.type input', message: '只有文本字段可以参与语义检索。' }
  if (invalidWeight(field)) {
    return { selector: '.weight input', message: `${field.name} 的权重须为 0.01 至 100，最多四位小数。` }
  }
}

export function structureError(fields: IndexField[], template: string) {
  if (!fields.length || fields.length > 64) return '请定义 1 至 64 个字段。'
  const names = new Set<string>()
  const semantic = new Set<string>()
  for (const [i, field] of fields.entries()) {
    const issue = fieldIssue(field, names, i)
    if (issue) return issue.message
    names.add(field.name.toLowerCase())
    if (field.semantic) semantic.add(field.name)
  }
  if (!semantic.size) return '请至少选择一个文本字段参与语义检索。'
  if (!template.trim()) return ''
  const tokens = /\{([a-zA-Z][a-zA-Z0-9_]*)(?:\|[^{}]*)?\}/g
  if (!template.match(tokens) || /[{}]/.test(template.replace(tokens, ''))) return '请使用 {字段名} 插入语义字段。'
  for (const [, name] of template.matchAll(tokens)) {
    if (!semantic.has(name)) return `模板中的 ${name} 不是可用的语义字段。`
  }
  return ''
}

export const operators: Record<FilterOperator, string> = {
  EQ: '等于', IN: '任一值', GTE: '大于等于', LTE: '小于等于', GT: '大于', LT: '小于',
}
export function allowedOperators(type?: FieldType): FilterOperator[] {
  return type === 'number' || type === 'date' ? ['EQ', 'IN', 'GTE', 'LTE', 'GT', 'LT'] : ['EQ', 'IN']
}

export interface FilterInput { field: string; op: FilterOperator; raw: string }

export function parseConditions(inputs: FilterInput[], fields: IndexField[]) {
  if (inputs.length > 16) throw new Error('最多添加 16 个过滤条件。')
  return inputs.map(({ field, op, raw }) => {
    const target = fields.find(f => f.name === field && f.filterable)
    if (!target || !allowedOperators(target.type).includes(op)) throw new Error('请选择可过滤字段与匹配方式。')
    const values = (op === 'IN' ? raw.split(/[,，]/) : [raw]).map(item => {
      const value = item.trim()
      const label = target.label || field
      if (!value) throw new Error(`请填写${label}的过滤值。`)
      if (target.type === 'number') {
        if (!Number.isFinite(Number(value))) throw new Error(`${label}需要数值。`)
        return Number(value)
      }
      if (target.type === 'boolean') {
        if (value !== 'true' && value !== 'false') throw new Error(`${label}只支持 true 或 false。`)
        return value === 'true'
      }
      if (target.type === 'date' && (!/^\d{4}-\d{2}-\d{2}$/.test(value)
        || !Number.isFinite(Date.parse(value)) || new Date(value).toISOString().slice(0, 10) !== value)) {
        throw new Error(`${label}需要有效日期，如 2026-04-01。`)
      }
      return value
    })
    if (values.length > 100) throw new Error('每个条件最多填写 100 个值。')
    return { field, op, value: op === 'IN' ? values : values[0] }
  })
}

export function indexRoute(index: Pick<BizIndex, 'projectCode' | 'tenantId' | 'indexCode'>, tab = 'overview') {
  return {
    name: 'BizIndexDetail', params: { code: index.indexCode },
    query: { projectCode: index.projectCode || undefined, tenantId: index.tenantId || undefined, tab },
  }
}
