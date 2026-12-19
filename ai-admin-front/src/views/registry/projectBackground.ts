export const PROJECT_BACKGROUND_MAX_LENGTH = 3000
export const PROJECT_BACKGROUND_COLLAPSE_LINE_LIMIT = 6
export const PROJECT_BACKGROUND_COLLAPSE_CHAR_LIMIT = 280
export const PROJECT_BACKGROUND_PREVIEW_LINES = 5
export const PROJECT_BACKGROUND_PREVIEW_CHARS = 240

export const PROJECT_BACKGROUND_GUIDANCE =
  '本项目智能体在对话中会参考这些内容。请勿填写密码、密钥或敏感数据。'

export const PROJECT_BACKGROUND_EMPTY_HINT =
  '介绍系统用途、常用术语和业务规则，帮助本项目的智能体理解用户提问。'

export const PROJECT_BACKGROUND_UNAVAILABLE_HINT =
  '项目扩展信息暂不可用，重新加载后可查看项目背景。'

export interface ProjectBackgroundTemplateSection {
  heading: string
  body: string
}

export const PROJECT_BACKGROUND_TEMPLATE_SECTIONS: readonly ProjectBackgroundTemplateSection[] = [
  {
    heading: '【系统用途】',
    body: '简述系统定位、服务角色与核心业务目标。',
  },
  {
    heading: '【核心模块】',
    body: '- 模块一：主要职责与关键单据 / 实体\n- 模块二：上下游衔接与流转关系',
  },
  {
    heading: '【业务术语】',
    body: '- 术语 / 缩写：在当前业务中的准确含义与口径',
  },
  {
    heading: '【核心规则】',
    body: '- 关键状态流转、权限边界、审批或校验约束（勿填密钥、账号与敏感数据）',
  },
]

export const PROJECT_BACKGROUND_TEMPLATE = PROJECT_BACKGROUND_TEMPLATE_SECTIONS
  .map(section => `${section.heading}\n${section.body}`)
  .join('\n\n')

export function normalizeProjectBackgroundLineEndings(value: string): string {
  return value.replace(/\r\n?/g, '\n')
}

/**
 * 计算 UTF-16 码元长度（与 Java String.length() 和浏览器 maxlength 口径一致）。
 */
export function projectBackgroundUtf16Length(value?: string | null): number {
  if (!value) return 0
  return normalizeProjectBackgroundLineEndings(value).length
}

export type ProjectBackgroundTemplateApplyResult =
  | { applied: true; value: string }
  | { applied: false; value: string; reason: 'already_present' | 'exceeds_max_length' }

function buildMissingTemplateBlock(existing: string): string {
  const missing = PROJECT_BACKGROUND_TEMPLATE_SECTIONS.filter(
    section => !existing.includes(section.heading),
  )
  return missing.map(section => `${section.heading}\n${section.body}`).join('\n\n')
}

export function canApplyProjectBackgroundTemplate(current?: string | null): boolean {
  const normalized = normalizeProjectBackgroundLineEndings(current ?? '')
  if (!normalized.trim()) return true
  const missingBlock = buildMissingTemplateBlock(normalized)
  if (!missingBlock) return false
  const base = normalized.replace(/\s+$/u, '')
  return `${base}\n\n${missingBlock}`.length <= PROJECT_BACKGROUND_MAX_LENGTH
}

/**
 * 填入或追加项目背景模板，绝不覆盖用户已有内容：
 * - 当前为空白时，直接填入完整可编辑模板；
 * - 当前已有内容时，保留原有全文，仅在末尾补充尚未包含的模板段落；
 * - 若所有模板段落均已存在或追加后超出 3000 UTF-16 字符上限，保留原文不变。
 */
export function applyProjectBackgroundTemplate(current?: string | null): ProjectBackgroundTemplateApplyResult {
  const normalized = normalizeProjectBackgroundLineEndings(current ?? '')
  if (!normalized.trim()) {
    return { applied: true, value: PROJECT_BACKGROUND_TEMPLATE }
  }
  const missingBlock = buildMissingTemplateBlock(normalized)
  if (!missingBlock) {
    return { applied: false, value: normalized, reason: 'already_present' }
  }
  const base = normalized.replace(/\s+$/u, '')
  const next = `${base}\n\n${missingBlock}`
  if (next.length > PROJECT_BACKGROUND_MAX_LENGTH) {
    return { applied: false, value: normalized, reason: 'exceeds_max_length' }
  }
  return { applied: true, value: next }
}

export type ProjectBackgroundResolveResult =
  | { ok: true; value: string | undefined }
  | { ok: false; error: string }

/**
 * 新建项目时的项目背景归一化：
 * - 省略或全空白时返回 undefined（请求体省略该字段）；
 * - 非空白时校验不超过 3000 UTF-16 码元并返回去首尾空白的纯文本。
 */
export function resolveProjectBackgroundForCreate(input?: string | null): ProjectBackgroundResolveResult {
  if (input === undefined || input === null) {
    return { ok: true, value: undefined }
  }
  const normalized = normalizeProjectBackgroundLineEndings(input)
  if (normalized.length > PROJECT_BACKGROUND_MAX_LENGTH) {
    return { ok: false, error: `项目背景不能超过 ${PROJECT_BACKGROUND_MAX_LENGTH} 个字符` }
  }
  const trimmed = normalized.trim()
  return { ok: true, value: trimmed.length > 0 ? trimmed : undefined }
}

/**
 * 编辑项目时的项目背景归一化：
 * - undefined 表示未加载或未触碰该可选字段，请求体省略以保留服务端原值；
 * - 显式空字符串或全空白字符串返回 ''，通知服务端清空；
 * - 非空白字符串校验不超过 3000 UTF-16 码元并返回去首尾空白的纯文本。
 */
export function resolveProjectBackgroundForUpdate(input?: string | null): ProjectBackgroundResolveResult {
  if (input === undefined) {
    return { ok: true, value: undefined }
  }
  if (input === null) {
    return { ok: true, value: '' }
  }
  const normalized = normalizeProjectBackgroundLineEndings(input)
  if (normalized.length > PROJECT_BACKGROUND_MAX_LENGTH) {
    return { ok: false, error: `项目背景不能超过 ${PROJECT_BACKGROUND_MAX_LENGTH} 个字符` }
  }
  const trimmed = normalized.trim()
  return { ok: true, value: trimmed }
}

export function isProjectBackgroundCollapsible(value?: string | null): boolean {
  if (!value) return false
  const normalized = normalizeProjectBackgroundLineEndings(value).trim()
  if (!normalized) return false
  if (normalized.length > PROJECT_BACKGROUND_COLLAPSE_CHAR_LIMIT) return true
  return normalized.split('\n').length > PROJECT_BACKGROUND_COLLAPSE_LINE_LIMIT
}

function sliceUtf16Safe(text: string, maxUnits: number): string {
  if (text.length <= maxUnits) return text
  let end = maxUnits
  const lastCode = text.charCodeAt(end - 1)
  // 避免截断 UTF-16 高代理项（0xD800–0xDBFF），防止产生孤立代理字符。
  if (lastCode >= 0xd800 && lastCode <= 0xdbff) {
    end -= 1
  }
  return text.slice(0, end)
}

export function buildProjectBackgroundPreview(value: string): string {
  const normalized = normalizeProjectBackgroundLineEndings(value).trim()
  if (!isProjectBackgroundCollapsible(normalized)) return normalized

  const lines = normalized.split('\n')
  const limitedLines = lines.slice(0, PROJECT_BACKGROUND_PREVIEW_LINES).join('\n')
  const sliced = sliceUtf16Safe(limitedLines, PROJECT_BACKGROUND_PREVIEW_CHARS).replace(/\s+$/u, '')
  return `${sliced}…`
}
