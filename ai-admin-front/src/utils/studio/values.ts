import type { WorkflowCanvasSource } from '@/types/agent'
import type {
  DocumentExtractNodeConfig,
  InteractionNodeConfig,
  IntentClassifierNodeConfig,
  StudioFieldSchema,
  VariableAggregateNodeConfig,
} from '@/types/studio'

export function isSdkDefinition(def: WorkflowCanvasSource) {
  return def.definitionAuthority === 'SDK'
}

export function stringValue(value: unknown) {
  return value == null ? '' : String(value)
}

export function numberValue(value: unknown, fallback: number) {
  const n = Number(value)
  return Number.isFinite(n) ? n : fallback
}

export function arrayValue(value: unknown) {
  return Array.isArray(value) ? value.map((item) => String(item)).filter(Boolean) : []
}

export function objectRecordValue(value: unknown): Record<string, unknown> {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return {}
  return value as Record<string, unknown>
}

// Same precedence as GraphSpec.Node.actionInputs(). The two sources are never merged.
export function actionInputs(config: Record<string, unknown>) {
  const mapping = objectRecordValue(config.inputMapping)
  return Object.keys(mapping).length ? mapping : objectRecordValue(config.args)
}

export function firstNonEmptyText(...values: unknown[]) {
  for (const value of values) {
    const text = stringValue(value).trim()
    if (text) return text
  }
  return ''
}

export function stringRecord(value: unknown): Record<string, string> {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return {}
  const out: Record<string, string> = {}
  for (const [key, raw] of Object.entries(value)) out[key] = String(raw)
  return out
}

/** Preserve native JSON types for VARIABLE_ASSIGN save/reopen. */
export function jsonValueRecord(value: unknown): Record<string, unknown> {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return {}
  const out: Record<string, unknown> = {}
  for (const [key, raw] of Object.entries(value)) {
    if (!key) continue
    out[key] = raw
  }
  return out
}

export function schemaValue(value: unknown, depth = 0): StudioFieldSchema[] {
  if (!Array.isArray(value) || depth > 4) return []
  return value
    .filter((item): item is Record<string, unknown> => !!item && typeof item === 'object')
    .map((item) => {
      const name = stringValue(item.name || item.key)
      const type = fieldTypeValue(item.type)
      const childProperties = Array.isArray(item.properties)
        ? schemaValue(item.properties, depth + 1)
        : undefined
      const itemType = item.itemType ? fieldTypeValue(item.itemType) : undefined
      const itemProperties = Array.isArray(item.itemProperties)
        ? schemaValue(item.itemProperties, depth + 1)
        : undefined
      return {
        ...item,
        name,
        key: stringValue(item.key || item.name) || name,
        type,
        required: item.required === true,
        description: stringValue(item.description || item.label),
        defaultValue: item.defaultValue,
        source: stringValue(item.source),
        targetPath: stringValue(item.targetPath),
        component: stringValue(item.component),
        datasource: stringValue(item.datasource),
        slotFilling: slotFillingValue(item.slotFilling),
        ...(childProperties?.length ? { properties: childProperties } : {}),
        ...(itemType ? { itemType } : {}),
        ...(itemProperties?.length ? { itemProperties } : {}),
      } as StudioFieldSchema
    })
}

function slotFillingValue(value: unknown): StudioFieldSchema['slotFilling'] {
  const raw = objectRecordValue(value)
  if (!Object.keys(raw).length) return undefined
  const strategies = raw.strategies ?? []
  if (!Array.isArray(strategies) || strategies.some(strategy => !['RULE', 'LLM', 'DICTIONARY'].includes(strategy))) {
    throw new Error('slotFilling.strategies 仅支持 RULE、LLM 和 DICTIONARY')
  }
  const policy = stringValue(raw.confirmPolicy).toUpperCase()
  return {
    enabled: raw.enabled === true,
    strategies: [...strategies],
    confirmPolicy: ['NEVER', 'ALWAYS'].includes(policy) ? policy as 'NEVER' | 'ALWAYS' : 'LOW_CONFIDENCE',
    confidenceThreshold: numberValue(raw.confidenceThreshold, 0.85),
    llmPrompt: stringValue(raw.llmPrompt),
    modelInstanceId: stringValue(raw.modelInstanceId),
    patterns: arrayValue(raw.patterns),
    dictionaryValues: arrayValue(raw.dictionaryValues),
  }
}

export function fieldTypeValue(value: unknown): StudioFieldSchema['type'] {
  const raw = stringValue(value).toLowerCase()
  return ['number', 'integer', 'boolean', 'object', 'array', 'file', 'select', 'enum', 'multi_select'].includes(raw)
    ? raw as StudioFieldSchema['type']
    : 'string'
}

export function interactionTypeValue(value: unknown): InteractionNodeConfig['interactionType'] {
  const raw = stringValue(value).trim().replace(/[-\s]+/g, '_').toUpperCase()
  if (['PRESENT_OUTPUT', 'USER_CHOICE', 'CONFIRM_ACTION', 'REVIEW_EDIT'].includes(raw)) {
    return raw as InteractionNodeConfig['interactionType']
  }
  return 'COLLECT_INPUT'
}

export function interactionComponentValue(
  value: unknown,
  interactionType?: InteractionNodeConfig['interactionType'],
): InteractionNodeConfig['component'] {
  const raw = stringValue(value).trim().replace(/[-\s]+/g, '_').toUpperCase()
  if ([
    'FORM',
    'DETAIL',
    'TABLE',
    'LIST_CARD',
    'CARD',
    'MARKDOWN',
    'CHOICE',
    'MULTI_SELECT',
    'CONFIRM',
    'REPORT',
    'CUSTOM',
  ].includes(raw)) {
    return raw as InteractionNodeConfig['component']
  }
  if (interactionType === 'PRESENT_OUTPUT') return 'DETAIL'
  if (interactionType === 'USER_CHOICE') return 'CHOICE'
  if (interactionType === 'CONFIRM_ACTION') return 'CONFIRM'
  return 'FORM'
}

export function interactionBindingValue(value: unknown): InteractionNodeConfig['binding'] {
  const raw = objectRecordValue(value)
  const sourceKind = stringValue(raw.sourceKind).toUpperCase()
  if (sourceKind && sourceKind !== 'NONE' && sourceKind !== 'TOOL') {
    throw new Error('不支持的交互来源类型。API 调用请使用 API 节点，交互节点消费其输出。')
  }
  const normalizedSourceKind = sourceKind === 'TOOL' ? 'TOOL' : 'NONE'
  return {
    sourceKind: normalizedSourceKind,
    assetType: raw.assetType === 'BUSINESS_METHOD' ? 'BUSINESS_METHOD' : undefined,
    assetId: raw.assetId == null ? undefined : numberValue(raw.assetId, 0),
    ref: stringValue(raw.ref),
    qualifiedName: stringValue(raw.qualifiedName) || null,
    projectCode: stringValue(raw.projectCode) || null,
    projectId: raw.projectId == null ? null : numberValue(raw.projectId, 0),
    apiMethod: stringValue(raw.apiMethod) || null,
    apiPath: stringValue(raw.apiPath) || null,
    generatedFrom: stringValue(raw.generatedFrom),
    autoCreateCallNode: raw.autoCreateCallNode === true,
    callNodeId: stringValue(raw.callNodeId),
  }
}

export function classifierStrategyValue(value: unknown): IntentClassifierNodeConfig['strategy'] {
  const strategy = stringValue(value).toUpperCase()
  if (strategy === 'LLM' || strategy === 'HYBRID') return strategy
  return 'KEYWORD'
}

export function classifierClassesValue(value: unknown): IntentClassifierNodeConfig['classes'] {
  if (!Array.isArray(value)) return []
  return value
    .filter((item): item is Record<string, unknown> => !!item && typeof item === 'object')
    .map((item) => ({
      id: stringValue(item.id),
      label: stringValue(item.label || item.name),
      description: stringValue(item.description),
      keywords: Array.isArray(item.keywords) ? item.keywords.map((keyword) => stringValue(keyword)).filter(Boolean) : [],
    }))
    .filter((item) => !!item.id)
}

export function aggregateItemsValue(value: unknown): VariableAggregateNodeConfig['items'] {
  if (!Array.isArray(value)) return []
  return value
    .filter((item): item is Record<string, unknown> => !!item && typeof item === 'object')
    .map((item, index) => ({ name: stringValue(item.name) || `item_${index + 1}`, source: stringValue(item.source || item.expression) }))
    .filter((item) => !!item.source)
}

export function aggregateModeValue(value: unknown): VariableAggregateNodeConfig['mode'] {
  const mode = stringValue(value).toLowerCase()
  if (mode === 'array' || mode === 'text' || mode === 'first_non_empty') return mode
  return 'object'
}

export function documentFormatValue(value: unknown): DocumentExtractNodeConfig['format'] {
  const format = stringValue(value)
  if (format === 'markdown' || format === 'json') return format
  return 'text'
}

export function normalizeParams(value?: Record<string, unknown>) {
  return value || {}
}
