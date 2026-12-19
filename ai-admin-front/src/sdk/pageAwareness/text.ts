import { MAX_SUMMARY_LEN, MAX_DETAIL_LEN } from './limits'

export function normalizeWhitespace(value: string): string {
  return value.replace(/\s+/g, ' ').trim()
}

export function redactSensitiveText(raw: string): string {
  if (!raw) return ''
  let text = normalizeWhitespace(raw.slice(0, 1200))
  if (!text) return ''

  // 1. Absolute & protocol URLs, www domains, hash routes, and relative paths
  text = text.replace(/(?:https?|wss?|ftp|file):\/\/[^\s"'<>，。；！）)】\]]+/gi, '[URL]')
  text = text.replace(/\bwww\.[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}(?:\/[^\s"'<>，。；！）)】\]]*)?/gi, '[URL]')
  text = text.replace(/#\/[A-Za-z0-9/_-]{2,}(?:\?[^\s"'<>]*)?/g, '[URL]')
  text = text.replace(/(?<![A-Za-z0-9:])\/[A-Za-z0-9_-]+(?:\/[A-Za-z0-9_.-]+)+(?:\?[^\s"'<>]*)?/g, '[URL]')

  // 2. JWT, Bearer/Basic headers, prefixed API keys, key=value secrets, and long opaque tokens
  text = text.replace(/\b(?:Bearer|Basic)\s+[A-Za-z0-9._~+/=-]{6,}/gi, '[SECRET]')
  text = text.replace(/\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{6,}\b/g, '[SECRET]')
  text = text.replace(
    /\b(?:sk|pk|ak|rk|ghp|gho|ghu|ghs|ghr|glpat|xox[baprs]|AIza)[-_]?[A-Za-z0-9_-]{12,}\b/g,
    '[SECRET]',
  )
  text = text.replace(
    /(?:password|passwd|pwd|secret|token|api[_-]?key|access[_-]?key|app[_-]?secret|private[_-]?key|authorization|session[_-]?id|cookie)\s*[:=：]\s*[^\s,;，；"'<>]+/gi,
    '[SECRET]',
  )
  text = text.replace(/(?:密码|口令|密钥|秘钥|私钥|令牌)\s*[:=：]\s*[^\s,;，；"'<>]+/g, '[SECRET]')
  text = text.replace(/\b[a-fA-F0-9]{32,}\b/g, '[SECRET]')
  text = text.replace(/(?<![A-Za-z0-9+/])[A-Za-z0-9+/]{40,}={0,2}(?![A-Za-z0-9+/])/g, '[SECRET]')

  // 3. Email addresses
  text = text.replace(/\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b/g, '[EMAIL]')

  // 4. Chinese 18-digit Resident ID card (before card/phone)
  text = text.replace(
    /(?<!\d)[1-9]\d{5}(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[\dXx](?!\d)/g,
    '[ID]',
  )

  // 5. Bank / payment cards (16-19 digits, grouped or contiguous)
  text = text.replace(/(?<!\d)(?:\d{4}[-\s]){3}\d{3,7}(?!\d)/g, '[CARD]')
  text = text.replace(/(?<!\d)[3-6]\d{15,18}(?!\d)/g, '[CARD]')

  // 6. Phone numbers (China mobile & landline with area code)
  text = text.replace(/(?<!\d)(?:\+?86[-\s]?)?1[3-9]\d(?:[-\s]?\d{4}){2}(?!\d)/g, '[PHONE]')
  text = text.replace(/(?<!\d)0\d{2,3}-\d{7,8}(?!\d)/g, '[PHONE]')

  return normalizeWhitespace(text)
}

function sliceCodeUnitSafe(text: string, maxLen: number): string {
  if (text.length <= maxLen) return text
  if (maxLen <= 1) return text.slice(0, maxLen)
  let end = maxLen - 1
  const code = text.charCodeAt(end - 1)
  if (code >= 0xd800 && code <= 0xdbff) {
    end -= 1
  }
  return `${text.slice(0, end).trimEnd()}…`
}

export function clampSummary(raw: string): string {
  return sliceCodeUnitSafe(redactSensitiveText(raw), MAX_SUMMARY_LEN)
}

export function clampDetail(raw: string): string {
  return sliceCodeUnitSafe(redactSensitiveText(raw), MAX_DETAIL_LEN)
}
