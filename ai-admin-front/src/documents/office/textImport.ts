import type { Block, DocContent, TextRun } from '../types'
import { parseDataUrlImage } from './binary'
import { assertSafeTextContent } from './security'

function normalizeTextInput(raw: string): string {
  const withoutBom = raw.charCodeAt(0) === 0xfeff ? raw.slice(1) : raw
  assertSafeTextContent(withoutBom)
  return withoutBom.replace(/\r\n?/g, '\n')
}

export function importTextDocument(rawText: string): DocContent {
  const normalized = normalizeTextInput(rawText)
  if (!normalized.trim()) {
    return { blocks: [], comments: [], suggestions: [] }
  }

  const blocks: Block[] = []
  let seq = 1
  const nextId = () => `b-${seq++}`

  const pages = normalized.split('\f')
  for (let pIdx = 0; pIdx < pages.length; pIdx += 1) {
    if (pIdx > 0) {
      blocks.push({ id: nextId(), kind: 'pageBreak', text: '' })
    }
    const lines = pages[pIdx].split('\n')
    for (const line of lines) {
      const trimmedRight = line.replace(/\s+$/, '')
      if (!trimmedRight.trim()) {
        continue
      }
      blocks.push({
        id: nextId(),
        kind: 'paragraph',
        text: trimmedRight,
        runs: [{ text: trimmedRight }],
      })
    }
  }

  return { blocks, comments: [], suggestions: [] }
}

const MD_INLINE_TOKEN_RE = /(\*\*[^*\n]+\*\*|__[^_\n]+__|\*[^*\n]+\*|_[^_\n]+_)/g

function parseMarkdownInlineRuns(raw: string): { text: string; runs: TextRun[] } {
  const runs: TextRun[] = []
  let lastIdx = 0
  let match: RegExpExecArray | null
  MD_INLINE_TOKEN_RE.lastIndex = 0

  while ((match = MD_INLINE_TOKEN_RE.exec(raw)) !== null) {
    if (match.index > lastIdx) {
      runs.push({ text: raw.slice(lastIdx, match.index) })
    }
    const token = match[0]
    if (
      (token.startsWith('**') && token.endsWith('**')) ||
      (token.startsWith('__') && token.endsWith('__'))
    ) {
      const inner = token.slice(2, -2)
      if (inner) {
        runs.push({ text: inner, bold: true })
      }
    } else {
      const inner = token.slice(1, -1)
      if (inner) {
        runs.push({ text: inner, italic: true })
      }
    }
    lastIdx = match.index + token.length
  }

  if (lastIdx < raw.length) {
    runs.push({ text: raw.slice(lastIdx) })
  }
  if (runs.length === 0) {
    runs.push({ text: '' })
  }
  const text = runs.map((r) => r.text).join('')
  return { text, runs }
}

function isMarkdownTableSeparator(line: string): boolean {
  const trimmed = line.trim()
  if (!trimmed.includes('|') || !trimmed.includes('-')) {
    return false
  }
  const stripped = trimmed.replace(/^\|/, '').replace(/\|$/, '')
  const cols = stripped.split('|')
  return cols.length > 0 && cols.every((col) => /^\s*:?-{3,}:?\s*$/.test(col))
}

function splitMarkdownTableRow(line: string): string[] {
  const trimmed = line.trim().replace(/^\|/, '').replace(/\|$/, '')
  return trimmed.split('|').map((cell) => parseMarkdownInlineRuns(cell.trim()).text)
}

export function importMarkdownDocument(rawMarkdown: string): DocContent {
  const normalized = normalizeTextInput(rawMarkdown)
  if (!normalized.trim()) {
    return { blocks: [], comments: [], suggestions: [] }
  }

  const blocks: Block[] = []
  let seq = 1
  const nextId = () => `b-${seq++}`
  let hasTitle = false

  const lines = normalized.split('\n')
  let i = 0

  while (i < lines.length) {
    const rawLine = lines[i]
    if (rawLine.includes('\f')) {
      const subParts = rawLine.split('\f')
      lines.splice(i, 1, ...subParts.flatMap((part, idx) => (idx === 0 ? [part] : ['\f', part])))
      continue
    }

    if (rawLine === '\f') {
      blocks.push({ id: nextId(), kind: 'pageBreak', text: '' })
      i += 1
      continue
    }

    const trimmed = rawLine.trim()
    if (!trimmed) {
      i += 1
      continue
    }

    if (/^(?:-{3,}|\*{3,})$/.test(trimmed)) {
      blocks.push({ id: nextId(), kind: 'pageBreak', text: '' })
      i += 1
      continue
    }

    const imageMatch = /^!\[([^\]]*)\]\(([^)]+)\)$/.exec(trimmed)
    if (imageMatch) {
      const alt = imageMatch[1].trim()
      const src = imageMatch[2].trim()
      parseDataUrlImage(src)
      blocks.push({
        id: nextId(),
        kind: 'image',
        text: alt,
        image: src,
      })
      i += 1
      continue
    }

    const headingMatch = /^(#{1,6})\s+(.+)$/.exec(trimmed)
    if (headingMatch) {
      const level = headingMatch[1].length
      const content = headingMatch[2].replace(/\s+#+\s*$/, '').trim()
      const parsed = parseMarkdownInlineRuns(content)
      const isTitle = level === 1 && !hasTitle && blocks.length === 0
      if (isTitle) {
        hasTitle = true
      }
      const fontSize = isTitle ? 22 : level === 1 ? 18 : level === 2 ? 16 : 14
      const boldRuns = parsed.runs.map((r) => ({ ...r, bold: true, fontSize }))
      blocks.push({
        id: nextId(),
        kind: isTitle ? 'title' : 'heading',
        text: parsed.text,
        bold: true,
        fontSize,
         ...(isTitle ? { align: 'center' as const } : {}),
        runs: boldRuns,
      })
      i += 1
      continue
    }

    if (
      trimmed.includes('|') &&
      i + 1 < lines.length &&
      isMarkdownTableSeparator(lines[i + 1])
    ) {
      const cells: string[][] = [splitMarkdownTableRow(rawLine)]
      i += 2
      while (i < lines.length && lines[i].trim().includes('|') && lines[i].trim() !== '') {
        cells.push(splitMarkdownTableRow(lines[i]))
        i += 1
      }
      const colCount = Math.max(1, ...cells.map((r) => r.length))
      const normalizedCells = cells.map((row) => {
        const padded = [...row]
        while (padded.length < colCount) {
          padded.push('')
        }
        return padded
      })
      blocks.push({
        id: nextId(),
        kind: 'table',
        text: normalizedCells.map((r) => r.join('\t')).join('\n'),
        cells: normalizedCells,
      })
      continue
    }

    const cleanedBullet = trimmed.replace(/^(?:[-*+]\s+|\d+\.\s+|>\s+)/, '')
    if (/!\[[^\]]*\]\((?:https?:|file:|javascript:|vbscript:|\/\/)/i.test(cleanedBullet)) {
      throw new Error('Markdown 包含禁止的外部图片源')
    }
    const parsed = parseMarkdownInlineRuns(cleanedBullet)
    const allBold =
      parsed.runs.length > 0 && parsed.runs.every((r) => !r.text || r.bold === true)
    const allItalic =
      parsed.runs.length > 0 && parsed.runs.every((r) => !r.text || r.italic === true)
    blocks.push({
      id: nextId(),
      kind: 'paragraph',
      text: parsed.text,
      ...(allBold ? { bold: true } : {}),
      ...(allItalic ? { italic: true } : {}),
      runs: parsed.runs,
    })
    i += 1
  }

  return { blocks, comments: [], suggestions: [] }
}
