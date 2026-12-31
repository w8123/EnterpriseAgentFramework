export interface WriteField {
  type: string
  title?: string
  description?: string
  properties?: Record<string, WriteField>
  items?: WriteField
  required?: string[]
  enum?: Array<string | number | boolean>
}

export function readFields(text: string): WriteField | undefined {
  try {
    const schema: WriteField = JSON.parse(text)
    if (schema.type === 'object' && schema.properties) return schema
  } catch { /* A malformed catalog cannot produce a form. */ }
}

export function businessInput(field: WriteField, value: unknown): unknown {
  if (value === undefined || value === null || value === '') return undefined
  if (field.type === 'object') {
    if (typeof value !== 'object' || Array.isArray(value)) throw new Error()
    const pairs: [string, unknown][] = []
    for (const [key, nested] of Object.entries(field.properties ?? {})) {
      const raw = Object.prototype.hasOwnProperty.call(value, key) ? (value as Record<string,unknown>)[key] : undefined
      const converted = businessInput(nested, raw)
      if (converted !== undefined) pairs.push([key, converted])
      else if (field.required?.includes(key)) throw new Error()
    }
    return Object.fromEntries(pairs)
  }
  if (field.type === 'array') {
    if (!Array.isArray(value) || !field.items) throw new Error()
    return value.map(item => {
      const result = businessInput(field.items!, item)
      if (result === undefined) throw new Error()
      return result
    })
  }
  if (field.type === 'integer' || field.type === 'number') {
    const n = Number(value)
    if (!/^-?(?:0|[1-9]\d*)(?:\.\d+)?$/.test(String(value)) || !Number.isFinite(n)
      || (field.type === 'integer' || Number.isInteger(n)) && !Number.isSafeInteger(n)) throw new Error()
    return n
  }
  return value
}
