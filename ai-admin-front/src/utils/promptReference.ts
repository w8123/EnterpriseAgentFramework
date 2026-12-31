import type { PromptTemplateSummary, PromptVersionView } from '@/types/prompt'

export type PromptReferenceMode = 'version' | 'production'
export type PromptSnippetSource = 'systemTemplate' | 'userTemplate'
export type PromptSnippetInvalidReason =
  | 'MULTI_TURN_UNSUPPORTED'
  | 'TOO_LONG'
  | 'EMPTY_CONTENT'
  | 'DYNAMIC_TEMPLATE_UNSUPPORTED'

export interface ParsedPromptReference {
  templateId?: number
  promptKey: string
  mode: PromptReferenceMode
  version: number | null
  label: 'production' | null
  explicitLabel: boolean
  raw: string
}

export interface PromptSnippetEvaluation {
  supported: boolean
  source: PromptSnippetSource | null
  content: string
  reasonCode: PromptSnippetInvalidReason | null
  reasonMessage: string
}

export const PROMPT_REFERENCE_KEY_REGEX = /^[a-z][a-z0-9_.-]{1,95}$/
export const PROMPT_REFERENCE_EXPR_REGEX = /^prompt:([a-z][a-z0-9_.-]{1,95})(?:#([1-9]\d*))?(?:@(v([1-9]\d*)|production))?$/


export function isValidPromptReferenceKey(promptKey: string | null | undefined): boolean {
  const key = typeof promptKey === 'string' ? promptKey.trim() : ''
  return PROMPT_REFERENCE_KEY_REGEX.test(key)
}

export function buildPromptReferenceToken(
  promptKey: string,
  target: { mode: 'version'; version: number } | { mode: 'production' },
  templateId?: number,
): string {
  const key = promptKey.trim()
  if (!PROMPT_REFERENCE_KEY_REGEX.test(key)) {
    throw new Error('提示词标识（promptKey）必须是合法英文标识')
  }
  if (templateId !== undefined && (!Number.isSafeInteger(templateId) || templateId <= 0)) {
    throw new Error('提示词模板 ID 必须为正整数')
  }
  const identity = templateId === undefined ? key : key + '#' + templateId
  if (target.mode === 'production') {
    return `{{prompt:${identity}@production}}`
  }
  if (!Number.isInteger(target.version) || target.version <= 0 || target.version > 2147483647) {
    throw new Error('固定版本号必须为正整数')
  }
  return `{{prompt:${identity}@v${target.version}}}`
}

export function parsePromptReferenceExpr(expr: string | null | undefined): ParsedPromptReference | null {
  const trimmed = typeof expr === 'string' ? expr.trim() : ''
  if (!trimmed) return null
  const match = PROMPT_REFERENCE_EXPR_REGEX.exec(trimmed)
  if (!match) return null
  const promptKey = match[1]
  const qualifier = match[3]
  const versionDigits = match[4]
  if (match[2] && (!qualifier || !Number.isSafeInteger(Number(match[2])))) return null
  const identity = match[2] ? { promptKey, templateId: Number(match[2]) } : { promptKey }
  if (versionDigits) {
    if (Number(versionDigits) > 2147483647) return null
    return {
      ...identity,
      mode: 'version',
      version: Number(versionDigits),
      label: null,
      explicitLabel: false,
      raw: trimmed,
    }
  }
  return {
    ...identity,
    mode: 'production',
    version: null,
    label: 'production',
    explicitLabel: qualifier === 'production',
    raw: trimmed,
  }
}

export function containsTemplateSyntax(text: string | null | undefined): boolean {
  if (!text) return false
  return text.includes('{{') || text.includes('{%')
}

export function evaluatePromptReferenceVersion(
  version: Pick<PromptVersionView, 'systemTemplate' | 'userTemplate' | 'messagesTemplate'> | null | undefined,
): PromptSnippetEvaluation {
  if (!version) {
    return {
      supported: false,
      source: null,
      content: '',
      reasonCode: 'EMPTY_CONTENT',
      reasonMessage: '未找到对应的提示词版本内容。',
    }
  }
  if (Array.isArray(version.messagesTemplate) && version.messagesTemplate.length > 0) {
    return {
      supported: false,
      source: null,
      content: '',
      reasonCode: 'MULTI_TURN_UNSUPPORTED',
      reasonMessage: '多轮消息模板无法直接引用。请选择一段静态文本。',
    }
  }
  const systemText = typeof version.systemTemplate === 'string' ? version.systemTemplate : ''
  const userText = typeof version.userTemplate === 'string' ? version.userTemplate : ''

  let source: PromptSnippetSource | null = null
  let content = ''
  if (systemText.trim().length > 0) {
    source = 'systemTemplate'
    content = systemText
  } else if (userText.trim().length > 0) {
    source = 'userTemplate'
    content = userText
  } else {
    return {
      supported: false,
      source: null,
      content: '',
      reasonCode: 'EMPTY_CONTENT',
      reasonMessage: '该版本没有可引用的文字。',
    }
  }

  if (content.length > 32768) {
    return { supported: false, source, content: '', reasonCode: 'TOO_LONG', reasonMessage: '单个引用最多支持 32768 个字符。' }
  }
  if (containsTemplateSyntax(content)) {
    return {
      supported: false,
      source,
      content,
      reasonCode: 'DYNAMIC_TEMPLATE_UNSUPPORTED',
      reasonMessage: '只能引用静态文本。请把变量或控制块移到引用外。',
    }
  }

  return {
    supported: true,
    source,
    content,
    reasonCode: null,
    reasonMessage: '',
  }
}

export function resolvePromptProductionVersion(
  template: Pick<PromptTemplateSummary, 'labels'> | null | undefined,
  versions: readonly Pick<PromptVersionView, 'version' | 'labels'>[] = [],
): number | null {
  for (const item of versions) {
    const candidate = item.labels?.production
    if (typeof candidate === 'number' && Number.isInteger(candidate) && candidate > 0) {
      return candidate
    }
  }
  const fallback = template?.labels?.production
  if (typeof fallback === 'number' && Number.isInteger(fallback) && fallback > 0) {
    return fallback
  }
  return null
}

export function sortPromptVersionsDesc<T extends Pick<PromptVersionView, 'version'>>(
  versions: readonly T[],
): T[] {
  return [...versions].sort((left, right) => right.version - left.version)
}

export function insertSnippetAtSelection(
  content: string | null | undefined,
  snippet: string,
  selectionStart?: number | null,
  selectionEnd?: number | null,
): { text: string; caret: number } {
  const base = content ?? ''
  const start = typeof selectionStart === 'number' && Number.isFinite(selectionStart) && selectionStart >= 0
    ? Math.min(Math.floor(selectionStart), base.length)
    : base.length
  const end = typeof selectionEnd === 'number' && Number.isFinite(selectionEnd) && selectionEnd >= start
    ? Math.min(Math.floor(selectionEnd), base.length)
    : start
  return {
    text: base.slice(0, start) + snippet + base.slice(end),
    caret: start + snippet.length,
  }
}
