import type { MarketConnection, MarketPreset } from '@/types/httpApiMarket'

export interface MarketField {
  group: 'pathParams' | 'queryParams'
  key: string
  name: string
  type: string
  required: boolean
}

function object(value: unknown): Record<string, unknown> {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {}
}

/** The catalog uses operation schemas. A saved connection carries its accepted parameter snapshot. */
export function marketFields(connection?: MarketConnection, schema?: Record<string,unknown> | null): MarketField[] {
  if (connection && !Array.isArray(connection.parameters)) throw new Error('连接参数快照缺失')
  const fields = connection ? (connection.parameters as unknown[]).map(object)
    : Object.entries(object(schema?.properties)).map(([name, value]) => {
      const field = object(value)
      return { name, location: field.location, schema: field,
        required: field.required === true || Array.isArray(schema?.required) && schema.required.includes(name) }
    })
  return fields.map(field => {
    const path = String(field.location).toUpperCase() === 'PATH'
    const group = path ? 'pathParams' : 'queryParams'
    return { group, name: String(field.name), key: group + '.' + field.name,
      type: String(object(field.schema).type || 'string'), required: path || field.required === true }
  })
}

export function presetText(fields: MarketField[], preset?: MarketPreset): Record<string,string> {
  return Object.fromEntries(fields.map(field => {
    const value = preset?.[field.group]?.[field.name]
    return [field.key, value == null ? '' : typeof value === 'string' ? value : JSON.stringify(value)]
  }))
}

export function parsePreset(fields: MarketField[], input: Record<string,string>): MarketPreset | string {
  const params: MarketPreset = {}
  for (const field of fields) {
    const text = input[field.key] || ''
    if (!text.trim()) {
      if (field.required) return '请填写必填参数 ' + field.name
      continue
    }
    let value: unknown = text
    if (field.type !== 'string') {
      try { value = JSON.parse(text) } catch { return '请核对参数格式 ' + field.name }
      const ok = field.type === 'integer' ? Number.isSafeInteger(value)
        : field.type === 'number' ? Number.isFinite(value)
          : field.type === 'boolean' ? typeof value === 'boolean'
            : field.type === 'array' && Array.isArray(value)
      if (!ok) return field.name + ' 应为 ' + field.type
    }
    const values = params[field.group] ??= Object.create(null)
    values[field.name] = value
  }
  return params
}
