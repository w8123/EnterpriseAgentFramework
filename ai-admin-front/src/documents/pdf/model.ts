import type { Anchor, DocContent, LayoutInfo } from '../types'
import { decide, validAnchor, uid } from '../workspace'

export type Glyph = [
  start: number,
  end: number,
  x: number,
  y: number,
  right: number,
  bottom: number,
  size: number,
  font: string,
]
export interface PdfPage {
  image: string
  glyphs: Glyph[]
  rotated: boolean
}
export interface PdfEdit {
  id: string
  baseRevision: number
  page: number
  anchor: Anchor
  replacement: string
}
export interface PdfPreview {
  proof: string
  page: number
  before: string
  after: string
  font: string
  resultFont: string
  size: number
  resultSize: number
  offset: number
  x: number
  y: number
  embedded: boolean
}
export interface PendingPdf {
  preview: PdfPreview
  edit: PdfEdit
  proposalId?: string
  tick: number
}

export function pdfAgentMessage(message: string, selection?: Anchor) {
  const scope = selection
    ? '仅提供了物理第 ' + selection.blockId.slice(4) + ' 页的文字。请优先读取选区，按其精确偏移定位，勿替换其他同名内容。'
    : '提供了各页提取的正文。'
  return (
    '当前是 PDF。正文块 pdf-N 对应阅读器的物理第 N 页，回复请按物理页码定位，不要用印刷页码代替。' +
    scope +
    '正文没有附带页面图像，不要推测照片、图表或扫描件的视觉细节。' +
    '修改时用原文锚点提出单行、尽量等宽的修订，每处不超过 120 字。无需生成 Word 文件。\n' +
    message
  )
}

export function pdfLayout(content: DocContent, id: string, revision: number): LayoutInfo {
  const blocks = content.blocks.map((b, i) => ({
    blockId: b.id,
    page: i + 1,
    x: 0,
    y: 0,
    width: b.width!,
    height: b.height!,
  }))
  return { layoutId: 'pdf-' + id + '-' + revision, pages: blocks.length, blocks }
}

export function planPdf(content: DocContent, anchor: Anchor, replacement: string, proposalId?: string) {
  if (content.format !== 'pdf-v1' || !validAnchor(content, anchor)) throw Error('原文已变化，请重新选择')
  const { quote } = anchor
  if (
    !replacement.trim() ||
    replacement === quote ||
    replacement !== replacement.trim() ||
    quote !== quote.trim() ||
    [...quote].length > 120 ||
    [...replacement].length > 120 ||
    /[\r\n]/.test(quote + replacement)
  )
    throw Error('请选择同一行内的 1 至 120 字，替换文字不能与原文相同或带首尾空白')
  const id = proposalId || uid()
  const current = content.suggestions.find((s) => s.id === id)
  if (
    proposalId &&
    (!current ||
      current.blockId !== anchor.blockId ||
      current.start !== anchor.start ||
      current.end !== anchor.end ||
      current.quote !== quote ||
      current.replacement !== replacement)
  )
    throw Error('修订已变化，请重新选择')
  // Reuse the workspace's anchor migration for comments and other pending suggestions.
  const suggestions = proposalId
    ? content.suggestions
    : [
        ...content.suggestions,
        {
          ...anchor,
          id,
          replacement,
          reason: '',
          status: 'pending' as const,
        },
      ]
  const next = decide({ ...content, originalPdf: undefined, suggestions }, [id], true)
  if (!proposalId) next.suggestions = next.suggestions.filter((s) => s.id !== id)
  return { comments: next.comments, suggestions: next.suggestions }
}

export function searchPdf(content: DocContent, query: string) {
  const matches: Anchor[] = []
  if (!query.trim()) return matches
  for (const { id, text } of content.blocks) {
    for (let i = text.indexOf(query); i !== -1; i = text.indexOf(query, i + query.length)) {
      matches.push({ blockId: id, start: i, end: i + query.length, quote: query })
      if (matches.length >= 2000) return matches
    }
  }
  return matches
}

/** Compare a changed physical page without highlighting its unchanged header and footer. */
export function pageDifference(
  block: DocContent['blocks'][number],
  other?: DocContent['blocks'][number],
): Anchor {
  const text = block.text,
    prior = other?.text || ''
  let start = 0,
    end = text.length,
    tail = prior.length
  while (start < end && text[start] === prior[start]) start++
  while (end > start && tail > start && text[end - 1] === prior[tail - 1]) {
    end--
    tail--
  }
  if (start === end) {
    start = Math.max(0, start - 1)
    end = Math.min(text.length, end + 1)
  }
  if (start && /[\uDC00-\uDFFF]/.test(text[start] || '')) start--
  if (/[\uDC00-\uDFFF]/.test(text[end] || '')) end++
  return { blockId: block.id, start, end, quote: text.slice(start, end) }
}

export function nearestGlyph(glyphs: Glyph[], x: number, y: number) {
  let best: Glyph | undefined
  let min = 10 ** 2
  for (const g of glyphs) {
    const d = Math.max(0, g[2] - x, x - g[4]) ** 2 + Math.max(0, g[3] - y, y - g[5]) ** 2
    if (d < min) {
      min = d
      best = g
    }
  }
  return best
}

export function regions(glyphs: Glyph[], a: Anchor) {
  const rows: number[][] = []
  for (const [start, end, x, y, right, bottom] of glyphs) {
    if (start < a.start || end > a.end) continue
    const last = rows[rows.length - 1]
    if (last && Math.abs(y - last[1]) < 2 && x >= last[0] && x - last[2] < 8) {
      last[2] = Math.max(last[2], right)
      last[3] = Math.max(last[3], bottom)
    } else rows.push([x, y, right, bottom])
  }
  return rows
}
