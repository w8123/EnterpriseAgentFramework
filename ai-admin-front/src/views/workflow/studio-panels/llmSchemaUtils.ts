import type { FieldType, StudioFieldSchema } from '@/types/studio'

export interface LlmParamPreset {
  id: 'precise' | 'balanced' | 'creative'
  label: string
  hint: string
  params: {
    temperature: number
    topP: number
  }
}

export const LLM_PARAM_PRESETS: LlmParamPreset[] = [
  { id: 'precise', label: '精确严谨', hint: '适合分类、提取与结构化输出', params: { temperature: 0.1, topP: 0.7 } },
  { id: 'balanced', label: '均衡默认', hint: '适合日常问答与分析总结', params: { temperature: 0.7, topP: 0.9 } },
  { id: 'creative', label: '创意发散', hint: '适合文案生成与头脑风暴', params: { temperature: 1.0, topP: 0.95 } },
]

export const STRUCTURED_PARAM_KEYS = new Set([
  'temperature',
  'topP',
  'maxTokens',
  'presencePenalty',
  'frequencyPenalty',
])

const MAX_SCHEMA_DEPTH = 4

function inferFieldFromValue(name: string, value: unknown, depth: number): StudioFieldSchema {
  if (typeof value === 'boolean') {
    return { name, type: 'boolean', required: true, description: '' }
  }
  if (typeof value === 'number') {
    return { name, type: Number.isInteger(value) ? 'integer' : 'number', required: true, description: '' }
  }
  if (Array.isArray(value)) {
    const sample = value.find((item) => item !== null && item !== undefined)
    if (sample === undefined) {
      return { name, type: 'array', itemType: 'string', required: true, description: '' }
    }
    if (typeof sample === 'object' && !Array.isArray(sample) && depth < MAX_SCHEMA_DEPTH) {
      const itemProperties = Object.entries(sample as Record<string, unknown>)
        .slice(0, 30)
        .map(([k, v]) => inferFieldFromValue(k, v, depth + 1))
      return {
        name,
        type: 'array',
        itemType: 'object',
        itemProperties,
        required: true,
        description: '',
      }
    }
    const itemType: FieldType = typeof sample === 'boolean'
      ? 'boolean'
      : typeof sample === 'number'
        ? (Number.isInteger(sample) ? 'integer' : 'number')
        : Array.isArray(sample)
          ? 'array'
          : 'string'
    return { name, type: 'array', itemType, required: true, description: '' }
  }
  if (value !== null && typeof value === 'object') {
    const properties = depth < MAX_SCHEMA_DEPTH
      ? Object.entries(value as Record<string, unknown>)
        .slice(0, 30)
        .map(([k, v]) => inferFieldFromValue(k, v, depth + 1))
      : []
    return {
      name,
      type: 'object',
      ...(properties.length ? { properties } : {}),
      required: true,
      description: '',
    }
  }
  return { name, type: 'string', required: true, description: '' }
}

/** Infers a recursive StudioFieldSchema[] list from a sample JSON object string. */
export function inferSchemaFromSampleJson(rawJson: string): StudioFieldSchema[] {
  const parsed = JSON.parse(rawJson.trim())
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    throw new Error('示例 JSON 必须是顶层对象（例如 {"summary":"...","items":[{"sku":"A1"}]}）')
  }
  const entries = Object.entries(parsed as Record<string, unknown>)
  if (!entries.length) {
    throw new Error('示例 JSON 对象不能为空')
  }
  return entries.slice(0, 40).map(([key, value]) => inferFieldFromValue(key, value, 0))
}

/** Builds an OpenAI-compatible JSON Schema preview matching RuntimeLlmPromptAndSchemaSupport. */
export function buildJsonSchemaPreview(
  fields: StudioFieldSchema[],
  strict: boolean,
  depth = 0,
): Record<string, unknown> {
  const properties: Record<string, unknown> = {}
  const required: string[] = []
  for (const field of fields || []) {
    const name = (field.name || '').trim()
    if (!name) continue
    const type = field.type || 'string'
    const prop: Record<string, unknown> = { type }
    if (field.description?.trim()) prop.description = field.description.trim()
    if (type === 'object' && depth < MAX_SCHEMA_DEPTH && field.properties?.length) {
      const nested = buildJsonSchemaPreview(field.properties, strict, depth + 1)
      prop.properties = nested.properties
      if (nested.required) prop.required = nested.required
      if (strict) prop.additionalProperties = false
    } else if (type === 'array') {
      const itemType = field.itemType || (field.itemProperties?.length ? 'object' : undefined)
      if (itemType === 'object' && depth < MAX_SCHEMA_DEPTH && field.itemProperties?.length) {
        prop.items = buildJsonSchemaPreview(field.itemProperties, strict, depth + 1)
      } else if (itemType) {
        prop.items = { type: itemType }
      } else {
        prop.items = {}
      }
    }
    properties[name] = prop
    if (field.required) required.push(name)
  }
  const schema: Record<string, unknown> = { type: 'object', properties }
  if (required.length) schema.required = required
  if (strict) schema.additionalProperties = false
  return schema
}
