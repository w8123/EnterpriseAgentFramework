import type { ModelInstance } from '@/types/model'

export const featureLabels: Record<string, string> = {
  chat: '文本对话', vision: '图片理解', tools: '工具调用', reasoning: '深度思考',
  stream: '流式输出', json: '结构化输出', schema: '严格 JSON Schema', parallel: '并行工具',
  embedding: '向量化', reranker: '重排', ocr: '文字识别', tts: '语音合成', asr: '语音识别',
  decision: '专用决策',
}
export const checks = ['vision', 'tools', 'reasoning', 'stream', 'json', 'schema', 'parallel', 'chat']
const sources: Record<string,string> = {
  BUILTIN: '厂商声明 · 内置目录', PROVIDER: '厂商接口声明', TEMPLATE: '模型目录声明',
  MANUAL: '管理员声明', VERIFIED: '当前实例已验证', DISABLED: '管理员已禁用',
  UNSUPPORTED: '目录标明不支持', DEFAULT: '默认对话接口',
}

export function instanceFeatures(item: ModelInstance) {
  return (item.capabilities || []).filter(key => featureLabels[key] && item.capabilitySources?.[key] !== 'DISABLED')
}
export function testState(item: ModelInstance, key: string) {
  return item.capabilityTests?.[operation(item, key)]
}

function operation(item: ModelInstance, key: string) {
  if (item.modelType === 'LLM') return key + '-check'
  return ({ embedding: 'embed', reranker: 'rerank' } as Record<string,string>)[key] || key
}

export function featureDetail(item: ModelInstance, key: string) {
  const source = item.capabilitySources?.[key]
  if (source === 'DISABLED') return sources.DISABLED
  const test = testState(item, key)
  const when = item.capabilityTestTimes?.[operation(item, key)]
  const note = test === 'OK' ? (item.capabilityMode === 'DYNAMIC' ? '当次路由验证通过' : '当前实例已验证') : test === 'FAILED' ? '验证失败，待复核'
    : test === 'RUNNING' ? '验证中' : ''
  const declared = sources[source || ''] || (instanceFeatures(item).includes(key) ? '已声明' : '')
  const details = [declared, note, when ? new Date(when).toLocaleString('zh-CN', { hour12: false }) : '']
  return [...new Set(details.filter(Boolean))].join(' · ') || '待识别'
}

export function modeNotice(item: ModelInstance) {
  if (item.capabilityMode === 'DECISION') return '仅适用于专用决策接口 systemone，不能用于普通对话。'
  if (item.capabilityMode === 'DYNAMIC') return '自动路由会根据请求选择模型，验证结果仅代表当次路由。'
  return ''
}

export function canUse(item: ModelInstance, key: string) {
  return item.capabilityMode !== 'DECISION' && !['DISABLED', 'UNSUPPORTED'].includes(item.capabilitySources?.[key] || '')
}

export function suitableModels(items: ModelInstance[], required: string[]) {
  const eligible = items.filter(item => item.capabilityMode !== 'DECISION' && required.every(key => canUse(item,key)))
  const score = (item: ModelInstance) => required.reduce((total, key) => {
    if (testState(item, key) === 'FAILED') return total - 1
    return total + (testState(item, key) === 'OK' ? 2 : instanceFeatures(item).includes(key) ? 1 : 0)
  }, 0)
  return required.length ? eligible.sort((a, b) => score(b) - score(a)) : eligible
}

export function modelLabel(item: ModelInstance, required: string[] = []) {
  const name = item.name === item.modelName ? item.name : item.name + ' / ' + item.modelName
  if (item.capabilityMode === 'DYNAMIC') return name + ' · 动态路由'
  const keys = required.length ? required : ['vision','tools']
  const tags = keys.map(key => {
    if (!canUse(item,key)) return ''
    if (testState(item,key) === 'FAILED') return featureLabels[key] + '待复核'
    if (instanceFeatures(item).includes(key)) return featureLabels[key] + (testState(item,key) === 'OK' ? ' ✓' : '')
    return required.length ? featureLabels[key] + '待验证' : ''
  })
  return [name,...tags].filter(Boolean).join(' · ')
}

export function speechFormats(items: ModelInstance[]) {
  return (['mp3', 'wav'] as const).filter(format =>
    items.every(item => !item.speechOptions || item.speechOptions.formats.includes(format)))
}

export function capabilityTags(item: ModelInstance) {
  const io = {
    OCR: item.protocol === 'MEDIA_JSON' ? '图片、PDF → 文字' : '图片 → 文字',
    TTS: '文字 → ' + speechFormats([item]).join('、').toUpperCase(), ASR: '录音 → 文字', EMBEDDING: '文本 → 向量',
    RERANKER: '查询 + 文档 → 相关性排序', LLM: '',
  }[item.modelType]
  const tag = (label: string, detail: string, state = '') => ({ label, detail, state })
  if (io) return [tag(io, io)]
  if (item.capabilityMode === 'DECISION') return [tag('专用决策',modeNotice(item))]
  if (item.capabilityMode === 'DYNAMIC') return [tag('动态路由',modeNotice(item))]
  const keys = instanceFeatures(item)
  const tags = checks.filter(key => key !== 'chat' && (keys.includes(key)
    || (testState(item,key) === 'FAILED' && canUse(item,key)))).map(key => {
    const state = testState(item,key)
    return tag(featureLabels[key],featureDetail(item,key), state)
  })
  if (!tags.length) tags.push(tag('能力待识别', '可在能力检测中查询厂商目录或单独验证。'))
  return tags
}
