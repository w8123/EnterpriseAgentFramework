import type { ModelInstance, ModelType, TokenUsage } from '@/types/model'
import { copyAiCodingText } from '@/utils/aiCodingClipboard'
import { ElMessage } from 'element-plus'
import { providerDisplayName } from './modelCenterUi'

export type PlaygroundMode = 'chat' | 'compare' | 'verify'
export type RunRecord = {
  model: string
  action: string
  settings: string
  elapsed: number
  usage?: TokenUsage | null
  error?: string
  stopped?: boolean
}

export type Sample = { name: string, type: string, url: string }
export type ProbeResponse = {
  content?: string
  text?: string
  mimeType?: string
  data?: string
  usage?: TokenUsage
  results?: { document: string, score: number, index: number }[]
  embeddings?: number[][]
  dimension?: number
  pages?: unknown[]
  blocks?: unknown[]
  segments?: unknown[]
}

export const imageTypes = ['image/png', 'image/jpeg', 'image/webp']
export const audioTypes = ['audio/wav', 'audio/mpeg', 'audio/mp4', 'audio/ogg', 'audio/webm', 'audio/flac']

export function sampleTypes(type: ModelType, targets: ModelInstance[]) {
  if (type === 'ASR') return audioTypes
  if (type === 'OCR' && targets.length && targets.every(item => item.protocol === 'MEDIA_JSON')) {
    return [...imageTypes, 'application/pdf']
  }
  return imageTypes
}

export function readSample(file: File, allowed: string[]): Promise<Sample> {
  if (!file.size || file.size > 8 * 1024 * 1024 || !allowed.includes(file.type)) {
    return Promise.reject(new Error('请检查文件格式，文件不能为空或超过 8 MiB。'))
  }
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve({ name: file.name, type: file.type, url: String(reader.result) })
    reader.onerror = () => reject(new Error('文件读取失败，请重新选择。'))
    reader.readAsDataURL(file)
  })
}

export function modelSource(item: ModelInstance) {
  return [item.providerAccountName || providerDisplayName(item.provider), item.modelName !== item.name && item.modelName,
    item.projectCode, item.capabilityMode === 'DYNAMIC' && '动态路由'].filter(Boolean).join(' · ')
}

export function timeLabel(ms: number) {
  return ms < 1000 ? ms + ' ms' : (ms / 1000).toFixed(2) + ' s'
}

export function usageLabel(usage?: TokenUsage | null) {
  if (!usage || !Number.isFinite(usage.totalTokens)) return ''
  return '输入 ' + usage.promptTokens + ' · 输出 ' + usage.completionTokens + ' · 共 ' + usage.totalTokens + ' Token'
}

export async function copyResult(value: string) {
  const { copied } = await copyAiCodingText(value)
  if (copied) ElMessage.success('已复制')
  else ElMessage.warning('无法自动复制，请选中文本手动复制。')
}

export function requestError(reason: unknown) {
  const e = reason as {response?: {status?: number, data?: {message?: string}}, message?: string}
  const hint = e?.response?.data?.message || e?.message
  if (e?.response?.status === 403) return '没有调用此实例的权限，请检查项目授权。'
  if (e?.response?.status === 429) return '调用频率超限，请稍后重试。'
  if (/timeout|network error/i.test(hint || '')) return '连接超时或网络异常，请检查服务状态后重试。'
  return hint || '请求失败，请检查实例连接后重试。'
}

export const examples = [
  { title: '总结会议', prompt: '把下面的会议记录整理成决策、负责人和截止时间。\n周一例会决定周五发布新版。小林周三前完成回归测试，小周周四前更新使用手册。' },
  { title: '提取结构化数据', prompt: '请从以下内容提取产品、数量、单位和交货日期，返回 JSON 数组。\n4 月 18 日交付无线鼠标 80 只，4 月 21 日交付机械键盘 20 把。' },
  { title: '排查接口异常', prompt: '接口偶尔返回 HTTP 429，高峰期更频繁。请列出三个可能原因、对应的验证方法和重试建议。' },
]

export const checkDescriptions: Record<string, string> = {
  vision: '识别平台随机生成的四位数字图片，校验返回值。',
  tools: '检查一次模拟工具调用的函数名及参数。',
  parallel: '检查同一轮响应中的两次独立工具调用。',
  reasoning: '检查响应是否包含思考内容或推理 Token 用量。',
  json: '检查返回的 JSON 对象及指定字段。',
  schema: '检查模型是否严格遵循给定的 JSON Schema。',
  stream: '检查流式内容是否完整且正常结束。',
  chat: '检查模型能否按要求准确返回一组随机数字。',
}

export function serviceExample(type: ModelType, alias: string) {
  if (!/^[a-z][a-z0-9_-]*$/.test(alias)) return ''
  const calls = {
    LLM: ['chat', 'messages'], TTS: ['synthesizeSpeech', 'text, voice'], ASR: ['transcribe', 'fileRef'],
    OCR: ['ocr', 'fileRef'], EMBEDDING: ['embed', 'texts'], RERANKER: ['rerank', 'query, documents, 5'],
  }
  const [method, args] = calls[type]
  return 'reachAi.' + method + '("' + alias + '", ' + args + ');'
}
