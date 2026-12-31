import { unzipSync } from 'fflate'
import { utf8Decode } from './binary'
import {
  A_NS,
  DOCX_MIME,
  MAX_COMPRESSION_RATIO,
  MAX_IMPORT_BYTES,
  MAX_SINGLE_ENTRY_BYTES,
  MAX_UNZIPPED_BYTES,
  MAX_ZIP_ENTRIES,
  MIN_BYTES_FOR_RATIO_CHECK,
  O_NS,
  REL_OFFICE_DOCUMENT,
  R_NS,
  V_NS,
} from './constants'
import {
  childElements,
  findDescendants,
  getAttr,
  getWAttr,
  isEl,
  isLocalEl,
  isW,
  parseXml,
} from './xml'

export type SupportedInputFormat = 'docx' | 'txt' | 'md'

const FORBIDDEN_FILE_EXTENSIONS = new Set([
  'html',
  'htm',
  'xhtml',
  'mht',
  'mhtml',
  'svg',
  'xml',
  'docm',
  'dotm',
  'doc',
  'dot',
  'rtf',
  'js',
  'mjs',
  'cjs',
  'ts',
  'vbs',
  'ps1',
  'bat',
  'cmd',
  'exe',
  'dll',
])

const FORBIDDEN_INPUT_MIMES = [
  'text/html',
  'application/xhtml+xml',
  'image/svg+xml',
  'text/javascript',
  'application/javascript',
  'application/x-javascript',
  'message/rfc822',
  'application/vnd.ms-word.document.macroenabled',
  'application/vnd.ms-word.template.macroenabled',
  'application/vnd.ms-office.vbaproject',
]

export function detectAndValidateInputFormat(
  file: File,
  bytes: Uint8Array,
): SupportedInputFormat {
  if (!file || typeof file.name !== 'string') {
    throw new Error('无效的上传文件对象')
  }
  if (bytes.byteLength > MAX_IMPORT_BYTES || file.size > MAX_IMPORT_BYTES) {
    throw new Error(`文件体积超过上限 (${MAX_IMPORT_BYTES} bytes)`)
  }

  const lowerMime = (file.type || '').trim().toLowerCase()
  for (const forbiddenMime of FORBIDDEN_INPUT_MIMES) {
    if (lowerMime.includes(forbiddenMime)) {
      throw new Error(`禁止导入不安全的文件类型: ${file.type}`)
    }
  }

  const name = file.name.trim()
  const dotIdx = name.lastIndexOf('.')
  const ext = dotIdx >= 0 ? name.slice(dotIdx + 1).toLowerCase() : ''

  if (ext && FORBIDDEN_FILE_EXTENSIONS.has(ext)) {
    throw new Error(`禁止导入不支持或不安全的扩展名: .${ext}`)
  }

  if (ext === 'docx') {
    return 'docx'
  }
  if (ext === 'txt') {
    return 'txt'
  }
  if (ext === 'md' || ext === 'markdown') {
    return 'md'
  }

  if (!ext) {
    if (lowerMime === DOCX_MIME) {
      return 'docx'
    }
    if (lowerMime.startsWith('text/markdown')) {
      return 'md'
    }
    if (lowerMime.startsWith('text/plain')) {
      return 'txt'
    }
  }

  throw new Error(`不支持的文档格式: ${name || lowerMime || 'unknown'}`)
}

const HTML_DOC_PREFIX_RE = /^\s*(?:<!doctype\s+html\b|<html[\s>]|<head[\s>]|<body[\s>])/i
const DANGEROUS_HTML_TAG_RE =
  /<\s*\/?\s*(?:script|iframe|object|embed|applet|form|link|style|base|svg|math)\b/i
const HTML_META_REFRESH_RE = /<\s*meta\b[^>]*http-equiv/i
const HTML_EVENT_HANDLER_RE = /<[a-z][^>]*\bon[a-z]{2,}\s*=/i
const HTML_JS_PROTOCOL_RE = /<[a-z][^>]*(?:href|src|action)\s*=\s*['"]?\s*(?:javascript|vbscript|data):/i

export function assertSafeTextContent(text: string): void {
  if (text.indexOf('\0') >= 0) {
    throw new Error('文本文件包含非法二进制空字节')
  }
  if (HTML_DOC_PREFIX_RE.test(text)) {
    throw new Error('禁止导入 HTML 文档内容')
  }
  if (
    DANGEROUS_HTML_TAG_RE.test(text) ||
    HTML_META_REFRESH_RE.test(text) ||
    HTML_EVENT_HANDLER_RE.test(text) ||
    HTML_JS_PROTOCOL_RE.test(text)
  ) {
    throw new Error('文本包含禁止的 HTML 或脚本标签')
  }
}

export function validateZipEntryPath(entryPath: string): void {
  if (!entryPath || entryPath.length > 512) {
    throw new Error('压缩包条目路径长度非法')
  }
  for (let i = 0; i < entryPath.length; i += 1) {
    const code = entryPath.charCodeAt(i)
    if (code < 0x20 || code === 0x7f) {
      throw new Error('压缩包条目路径包含控制字符')
    }
  }
  if (
    entryPath.startsWith('/') ||
    entryPath.startsWith('\\') ||
    entryPath.indexOf('\\') >= 0 ||
    entryPath.indexOf(':') >= 0
  ) {
    throw new Error(`禁止任意或绝对压缩包路径: ${entryPath}`)
  }

  const normalized = entryPath.endsWith('/') ? entryPath.slice(0, -1) : entryPath
  if (!normalized) {
    throw new Error(`压缩包目录路径非法: ${entryPath}`)
  }
  const segments = normalized.split('/')
  for (const seg of segments) {
    if (!seg || seg === '.' || seg === '..') {
      throw new Error(`压缩包条目包含非法路径跳转: ${entryPath}`)
    }
  }
}

const FORBIDDEN_ARCHIVE_ENTRY_RE =
  /(?:^|\/)(?:vbaProject|vbaData|activeX|oleObject|embeddings)(?:[./]|$)|\.(?:bin|html?|xhtml|mht|mhtml|svg|js|mjs|cjs|vbs|vbe|ps1|bat|cmd|sh|exe|dll|com|scr|msi|jar|swf)$/i

export function unzipDocxSafely(bytes: Uint8Array): Record<string, Uint8Array> {
  if (bytes.byteLength < 22) {
    throw new Error('无效的 DOCX 文件：体积过小')
  }
  if (bytes.byteLength > MAX_IMPORT_BYTES) {
    throw new Error(`DOCX 文件体积超过上限 (${MAX_IMPORT_BYTES} bytes)`)
  }
  if (
    bytes[0] !== 0x50 ||
    bytes[1] !== 0x4b ||
    bytes[2] !== 0x03 ||
    bytes[3] !== 0x04
  ) {
    throw new Error('无效的 DOCX 文件：不是合法的 ZIP 容器')
  }

  let entryCount = 0
  let declaredTotal = 0

  let unzipped: Record<string, Uint8Array>
  try {
    unzipped = unzipSync(bytes, {
      filter(file) {
        entryCount += 1
        if (entryCount > MAX_ZIP_ENTRIES) {
          throw new Error(`压缩包条目数超出上限 (${MAX_ZIP_ENTRIES})`)
        }
        validateZipEntryPath(file.name)
        if (file.name.endsWith('/')) {
          return false
        }
        if (FORBIDDEN_ARCHIVE_ENTRY_RE.test(file.name)) {
          throw new Error(`禁止导入包含宏、脚本、OLE 或 HTML 的条目: ${file.name}`)
        }
        if (file.originalSize < 0 || file.originalSize > MAX_SINGLE_ENTRY_BYTES) {
          throw new Error(`压缩包单文件解压体积超过上限: ${file.name}`)
        }
        declaredTotal += file.originalSize
        if (declaredTotal > MAX_UNZIPPED_BYTES) {
          throw new Error('压缩包声明解压总大小超出安全上限')
        }
        if (
          file.originalSize > MIN_BYTES_FOR_RATIO_CHECK &&
          file.originalSize / Math.max(1, file.size) > MAX_COMPRESSION_RATIO
        ) {
          throw new Error(`检测到压缩包异常膨胀: ${file.name}`)
        }
        return true
      },
    })
  } catch (err) {
    if (err instanceof Error) {
      throw err
    }
    throw new Error('DOCX 解压失败')
  }

  let actualTotal = 0
  for (const [entryName, entryBytes] of Object.entries(unzipped)) {
    validateZipEntryPath(entryName)
    if (FORBIDDEN_ARCHIVE_ENTRY_RE.test(entryName)) {
      throw new Error(`禁止导入危险压缩包条目: ${entryName}`)
    }
    if (entryBytes.byteLength > MAX_SINGLE_ENTRY_BYTES) {
      throw new Error(`条目实际解压体积超出上限: ${entryName}`)
    }
    actualTotal += entryBytes.byteLength
    if (actualTotal > MAX_UNZIPPED_BYTES) {
      throw new Error('压缩包实际解压总大小超出安全上限')
    }
  }

  if (
    actualTotal > MIN_BYTES_FOR_RATIO_CHECK &&
    actualTotal / Math.max(1, bytes.byteLength) > MAX_COMPRESSION_RATIO
  ) {
    throw new Error('检测到压缩包整体膨胀率异常')
  }

  return unzipped
}

const URI_SCHEME_RE = /^[a-zA-Z][a-zA-Z0-9+.-]*:/

export function getRelsPathForPart(partPath: string): string {
  const idx = partPath.lastIndexOf('/')
  if (idx < 0) {
    return `_rels/${partPath}.rels`
  }
  const dir = partPath.slice(0, idx)
  const name = partPath.slice(idx + 1)
  return `${dir}/_rels/${name}.rels`
}

export function getOwnerPartFromRelsPath(relsPath: string): string {
  if (relsPath === '_rels/.rels') {
    return ''
  }
  const marker = '/_rels/'
  const idx = relsPath.lastIndexOf(marker)
  if (idx < 0 || !relsPath.endsWith('.rels')) {
    throw new Error(`非法的 OPC 关系文件路径: ${relsPath}`)
  }
  const dir = relsPath.slice(0, idx)
  const file = relsPath.slice(idx + marker.length, -'.rels'.length)
  return dir ? `${dir}/${file}` : file
}

export function resolveZipRelativePath(ownerPartPath: string, rawTarget: string): string {
  const target = rawTarget.trim()
  if (!target) {
    throw new Error('关系目标路径为空')
  }
  if (target.startsWith('#')) {
    return target
  }
  if (
    URI_SCHEME_RE.test(target) ||
    target.startsWith('//') ||
    target.startsWith('\\\\') ||
    target.indexOf('\\') >= 0 ||
    target.indexOf(':') >= 0
  ) {
    throw new Error(`禁止外部源或非法协议路径: ${target}`)
  }

  const withoutFragment = target.split('#')[0] || ''
  let stack: string[]
  let relSegments: string[]
  if (withoutFragment.startsWith('/')) {
    stack = []
    relSegments = withoutFragment.slice(1).split('/')
  } else {
    const slashIdx = ownerPartPath.lastIndexOf('/')
    const baseDir = slashIdx >= 0 ? ownerPartPath.slice(0, slashIdx) : ''
    stack = baseDir ? baseDir.split('/') : []
    relSegments = withoutFragment.split('/')
  }

  for (const seg of relSegments) {
    if (!seg || seg === '.') {
      continue
    }
    if (seg === '..') {
      if (stack.length === 0) {
        throw new Error(`关系目标路径越出文档包根目录: ${target}`)
      }
      stack.pop()
      continue
    }
    stack.push(seg)
  }

  const resolved = stack.join('/')
  validateZipEntryPath(resolved)
  if (FORBIDDEN_ARCHIVE_ENTRY_RE.test(resolved)) {
    throw new Error(`关系指向被禁止的目标资源: ${resolved}`)
  }
  return resolved
}

const FORBIDDEN_CONTENT_TYPE_PATTERNS = [
  'macroenabled',
  'vbaproject',
  'activex',
  'oleobject',
  'text/html',
  'application/xhtml+xml',
  'message/rfc822',
  'image/svg+xml',
  'javascript',
]

// The package namespace of these root metadata relations is unrelated to embedded packages.
const PACKAGE_METADATA = new Set([
  'http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties',
  'http://schemas.openxmlformats.org/package/2006/relationships/metadata/thumbnail',
])

const FORBIDDEN_REL_TYPE_PATTERNS = [
  '/attachedtemplate',
  '/subdocument',
  '/frame',
  '/frameset',
  '/oleobject',
  '/package',
  '/control',
  '/activex',
  '/vbaproject',
  '/altchunk',
  '/externallink',
  '/htmlpubsaveas',
  '/mailmerge',
  '/movie',
  '/video',
  '/audio',
]

const DANGEROUS_FIELD_RE = /\b(?:DDE|DDEAUTO|INCLUDEPICTURE|INCLUDETEXT|IMPORT|LINK|RD)\b/i

function validateDocumentDomSecurity(doc: Document, label: string): void {
  const elements = findDescendants(doc, () => true)
  for (const el of elements) {
    const local = (el.localName || el.tagName).toLowerCase()
    if (local === 'script' || local === 'iframe' || local === 'html') {
      throw new Error(`${label} 包含禁止的 HTML 或脚本节点: <${local}>`)
    }
    if (
      isW(el, 'altChunk') ||
      isW(el, 'subDoc') ||
      isW(el, 'frameset') ||
      isW(el, 'control') ||
      isW(el, 'movie')
    ) {
      throw new Error(`${label} 包含禁止的外部嵌入或控件节点: <${el.tagName}>`)
    }
    if (isEl(el, O_NS, 'o', 'OLEObject') || local === 'o:oleobject' || local === 'oleobject') {
      throw new Error(`${label} 包含禁止的 OLE 对象`)
    }
    if (isEl(el, A_NS, 'a', 'blip')) {
      const link = getAttr(el, R_NS, 'r', 'link')
      if (link) {
        throw new Error(`${label} 包含禁止的外部链接图片 (r:link)`)
      }
    }
    if (isEl(el, V_NS, 'v', 'imagedata')) {
      const href = getAttr(el, O_NS, 'o', 'href') || el.getAttribute('src')
      if (href) {
        throw new Error(`${label} 包含禁止的外部 VML 图片源`)
      }
    }
    if (isW(el, 'instrText')) {
      if (DANGEROUS_FIELD_RE.test(el.textContent || '')) {
        throw new Error(`${label} 包含禁止的动态外部域指令`)
      }
    }
    if (isW(el, 'fldSimple')) {
      const instr = getWAttr(el, 'instr') || ''
      if (DANGEROUS_FIELD_RE.test(instr)) {
        throw new Error(`${label} 包含禁止的简单域外部指令`)
      }
    }
  }
}

export function validateOoxmlPackageSecurity(
  archive: Record<string, Uint8Array>,
): { mainDocPath: string } {
  const contentTypesBytes = archive['[Content_Types].xml']
  if (!contentTypesBytes) {
    throw new Error('无效的 DOCX：缺少 [Content_Types].xml')
  }
  const ctDoc = parseXml(utf8Decode(contentTypesBytes, true), '[Content_Types].xml')
  for (const el of childElements(ctDoc.documentElement)) {
    if (isLocalEl(el, 'Default') || isLocalEl(el, 'Override')) {
      const ct = (el.getAttribute('ContentType') || '').toLowerCase()
      for (const pattern of FORBIDDEN_CONTENT_TYPE_PATTERNS) {
        if (ct.includes(pattern)) {
          throw new Error(`禁止导入包含宏、HTML 或外部对象的内容类型: ${ct}`)
        }
      }
      const partName = el.getAttribute('PartName')
      if (partName) {
        const cleaned = partName.startsWith('/') ? partName.slice(1) : partName
        validateZipEntryPath(cleaned)
      }
    }
  }

  let mainDocPath = 'word/document.xml'
  const rootRelsBytes = archive['_rels/.rels']
  if (rootRelsBytes) {
    const rootRelsDoc = parseXml(utf8Decode(rootRelsBytes, true), '_rels/.rels')
    for (const rel of childElements(rootRelsDoc.documentElement)) {
      if (!isLocalEl(rel, 'Relationship')) {
        continue
      }
      const type = rel.getAttribute('Type') || ''
      const target = rel.getAttribute('Target') || ''
      if (type === REL_OFFICE_DOCUMENT && target) {
        mainDocPath = resolveZipRelativePath('', target)
      }
    }
  }

  for (const [entryPath, entryBytes] of Object.entries(archive)) {
    if (entryPath.endsWith('.rels')) {
      const ownerPart = getOwnerPartFromRelsPath(entryPath)
      const relsDoc = parseXml(utf8Decode(entryBytes, true), entryPath)
      for (const rel of childElements(relsDoc.documentElement)) {
        if (!isLocalEl(rel, 'Relationship')) {
          continue
        }
        const type = (rel.getAttribute('Type') || '').toLowerCase()
        const target = rel.getAttribute('Target') || ''
        const targetMode = (rel.getAttribute('TargetMode') || '').trim().toLowerCase()

        for (const forbiddenRel of FORBIDDEN_REL_TYPE_PATTERNS) {
          if (forbiddenRel === '/package' && entryPath === '_rels/.rels' && PACKAGE_METADATA.has(type)) continue
          if (type.includes(forbiddenRel)) {
            throw new Error(`禁止的关系类型 (${entryPath}): ${type}`)
          }
        }
        if (targetMode === 'external') {
          throw new Error(`禁止外部源关系引用 (${entryPath}): ${target}`)
        }
        if (target) {
          resolveZipRelativePath(ownerPart, target)
        }
      }
    } else if (entryPath.endsWith('.xml')) {
      const xmlText = utf8Decode(entryBytes, true)
      const xmlDoc = parseXml(xmlText, entryPath)
      if (entryPath.startsWith('word/')) {
        validateDocumentDomSecurity(xmlDoc, entryPath)
      }
    }
  }

  if (!archive[mainDocPath]) {
    throw new Error(`无效的 DOCX：缺少主文档 ${mainDocPath}`)
  }

  return { mainDocPath }
}
