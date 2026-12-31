export type BuiltinPiiType = 'PHONE' | 'EMAIL' | 'ID_CARD' | 'BANK_CARD'

export interface AgentMiddlewareForm {
  contextPromptTemplate: string
  deniedTools: string[]
  beforeModelCapability: string
  redactPii: BuiltinPiiType[]
  blockedKeywords: string[]
  blockedRegexes: string[]
  blockMessage: string
  afterModelCapability: string
}

export interface AgentHandoffItem {
  agentCode: string
  description: string
}

export const BUILTIN_PII_OPTIONS: Array<{ label: string; value: BuiltinPiiType }> = [
  { label: '手机号（PHONE）', value: 'PHONE' },
  { label: '电子邮箱（EMAIL）', value: 'EMAIL' },
  { label: '身份证号（ID_CARD）', value: 'ID_CARD' },
  { label: '银行卡号（BANK_CARD）', value: 'BANK_CARD' },
]

export function createEmptyMiddlewareForm(): AgentMiddlewareForm {
  return {
    contextPromptTemplate: '',
    deniedTools: [],
    beforeModelCapability: '',
    redactPii: [],
    blockedKeywords: [],
    blockedRegexes: [],
    blockMessage: '',
    afterModelCapability: '',
  }
}

function asStringArray(raw: unknown): string[] {
  if (!Array.isArray(raw)) return []
  return Array.from(
    new Set(
      raw
        .map((item) => (typeof item === 'string' ? item.trim() : ''))
        .filter(Boolean),
    ),
  )
}

export function parseAgentP1Config(configJson?: string | null): {
  middleware: AgentMiddlewareForm
  handoffAgents: AgentHandoffItem[]
} {
  const middleware = createEmptyMiddlewareForm()
  const handoffAgents: AgentHandoffItem[] = []
  if (!configJson || !configJson.trim()) {
    return { middleware, handoffAgents }
  }
  try {
    const parsed = JSON.parse(configJson)
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
      return { middleware, handoffAgents }
    }
    const root = parsed as Record<string, unknown>
    if (root.middleware && typeof root.middleware === 'object' && !Array.isArray(root.middleware)) {
      const mw = root.middleware as Record<string, unknown>
      middleware.contextPromptTemplate = typeof mw.contextPromptTemplate === 'string' ? mw.contextPromptTemplate : ''
      middleware.deniedTools = asStringArray(mw.deniedTools)
      middleware.beforeModelCapability = typeof mw.beforeModelCapability === 'string' ? mw.beforeModelCapability.trim() : ''
      const validPii = new Set<string>(['PHONE', 'EMAIL', 'ID_CARD', 'BANK_CARD'])
      middleware.redactPii = asStringArray(mw.redactPii)
        .map((item) => item.toUpperCase())
        .filter((item): item is BuiltinPiiType => validPii.has(item))
      middleware.blockedKeywords = asStringArray(mw.blockedKeywords)
      middleware.blockedRegexes = asStringArray(mw.blockedRegexes)
      middleware.blockMessage = typeof mw.blockMessage === 'string' ? mw.blockMessage : ''
      middleware.afterModelCapability = typeof mw.afterModelCapability === 'string' ? mw.afterModelCapability.trim() : ''
    }
    if (Array.isArray(root.handoffAgents)) {
      const seen = new Set<string>()
      for (const item of root.handoffAgents) {
        if (typeof item === 'string' && item.trim()) {
          const code = item.trim()
          if (!seen.has(code)) {
            seen.add(code)
            handoffAgents.push({ agentCode: code, description: '' })
          }
        } else if (item && typeof item === 'object' && !Array.isArray(item)) {
          const rec = item as Record<string, unknown>
          if ('agentId' in rec || 'keySlug' in rec) continue
          const rawCode = rec.agentCode
          const code = typeof rawCode === 'string' ? rawCode.trim() : ''
          if (code && !seen.has(code)) {
            seen.add(code)
            handoffAgents.push({
              agentCode: code,
              description: typeof rec.description === 'string' ? rec.description.trim() : '',
            })
          }
        }
      }
    }
  } catch {
    // Ignore malformed JSON so user can repair raw text if needed
  }
  return { middleware, handoffAgents }
}

export function mergeAgentP1Config(
  baseConfigJson: string,
  middleware: AgentMiddlewareForm,
  handoffAgents: AgentHandoffItem[],
): string {
  let root: Record<string, unknown> = {}
  const trimmed = (baseConfigJson || '').trim()
  if (trimmed) {
    try {
      const parsed = JSON.parse(trimmed)
      if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
        root = { ...(parsed as Record<string, unknown>) }
      }
    } catch {
      // Preserve raw text untouched if custom JSON is currently unparseable
      return baseConfigJson
    }
  }

  if (root.handoffAgents != null && (!Array.isArray(root.handoffAgents) || root.handoffAgents.some(item => {
    if (typeof item === 'string') return !item.trim()
    if (!item || typeof item !== 'object' || Array.isArray(item)) return true
    return 'agentId' in item || 'keySlug' in item || typeof item.agentCode !== 'string' || !item.agentCode.trim()
  }))) {
    throw new Error('同项目移交对象无效，请核对 agentCode 后再保存。')
  }
  const mwOut: Record<string, unknown> = {
    ...(root.middleware && typeof root.middleware === 'object' && !Array.isArray(root.middleware)
      ? (root.middleware as Record<string, unknown>)
      : {}),
  }
  const putOrDelete = (key: string, val: unknown, isEmpty: boolean) => {
    if (isEmpty) delete mwOut[key]
    else mwOut[key] = val
  }

  putOrDelete('contextPromptTemplate', middleware.contextPromptTemplate.trim(), !middleware.contextPromptTemplate.trim())
  putOrDelete('deniedTools', middleware.deniedTools.filter(Boolean), middleware.deniedTools.filter(Boolean).length === 0)
  putOrDelete('beforeModelCapability', middleware.beforeModelCapability.trim(), !middleware.beforeModelCapability.trim())
  putOrDelete('redactPii', middleware.redactPii.filter(Boolean), middleware.redactPii.filter(Boolean).length === 0)
  putOrDelete('blockedKeywords', middleware.blockedKeywords.filter(Boolean), middleware.blockedKeywords.filter(Boolean).length === 0)
  putOrDelete('blockedRegexes', middleware.blockedRegexes.filter(Boolean), middleware.blockedRegexes.filter(Boolean).length === 0)
  putOrDelete('blockMessage', middleware.blockMessage.trim(), !middleware.blockMessage.trim())
  putOrDelete('afterModelCapability', middleware.afterModelCapability.trim(), !middleware.afterModelCapability.trim())

  if (Object.keys(mwOut).length > 0) {
    root.middleware = mwOut
  } else {
    delete root.middleware
  }

  const cleanHandoffs = handoffAgents
    .filter((item) => item.agentCode && item.agentCode.trim())
    .map((item) => ({
      agentCode: item.agentCode.trim(),
      ...(item.description.trim() ? { description: item.description.trim() } : {}),
    }))

  if (cleanHandoffs.length > 0) {
    root.handoffAgents = cleanHandoffs
  } else {
    delete root.handoffAgents
  }

  return Object.keys(root).length === 0 ? '{}' : JSON.stringify(root, null, 2)
}
