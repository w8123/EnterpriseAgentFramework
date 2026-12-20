import { readPanel, type UiNode } from '../interaction/controlledUi'
import type {
  Anchor,
  Block,
  DocContent,
  LayoutInfo,
  Suggestion,
  WorkspaceDocument,
  WorkspaceInput,
  DocumentMode,
} from './types'

export const uid = () =>
  globalThis.crypto?.randomUUID?.() ?? Date.now().toString(36) + '-' + Math.random().toString(36).slice(2)
export function blank(title = '未命名文档', text = ''): DocContent {
  return {
    blocks: [
      { id: uid(), kind: 'title', text: title },
      ...text.split(/\r?\n/).map((line) => ({ id: uid(), kind: 'paragraph' as const, text: line })),
    ],
    comments: [],
    suggestions: [],
  }
}
export const clone = <T>(v: T): T => JSON.parse(JSON.stringify(v))
export const findBlock = (doc: DocContent, id: string) => doc.blocks.find((b) => b.id === id)
export function checkContent(c: DocContent): DocContent {
  if (
    !Array.isArray(c?.blocks) ||
    !c.blocks.length ||
    !Array.isArray(c.comments) ||
    !Array.isArray(c.suggestions)
  )
    throw Error('文档结构不完整')
  if (c.format === 'pdf-v1' && (!c.originalPdf?.startsWith('JVBERi0') || c.blocks.length > 500 ||
    c.blocks.some((b, index) => b?.id !== 'pdf-' + (index + 1) || b.kind !== 'paragraph')))
    throw Error('PDF 分页数据不完整，请重新导入')
  const ids = new Set<string>()
  for (const b of c.blocks) {
    if (
      !b ||
      typeof b.id !== 'string' ||
      !b.id ||
      ids.has(b.id) ||
      typeof b.text !== 'string' ||
      !['title', 'heading', 'paragraph', 'table', 'pageBreak', 'image'].includes(b.kind)
    )
      throw Error('段落数据无效')
    if (b.image && !/^data:image\/(png|jpeg|webp|gif);base64,[a-zA-Z0-9+/=]+$/.test(b.image))
      throw Error('文档含外部图片，无法安全显示')
    ids.add(b.id)
  }
  return c
}
// Word represents a manual page break as a form feed. The agent contract
// accepts LF, which occupies the same single UTF-16 position as the break.
const agentText = (text: string) => text.replace(/\f/g, '\n')

function originalQuote(doc: DocContent, a: Anchor | undefined | null, fromAgent = false) {
  if (
    !a ||
    typeof a.quote !== 'string' ||
    !Number.isInteger(a.start) ||
    !Number.isInteger(a.end) ||
    a.start < 0 ||
    a.end <= a.start
  )
    return undefined
  const block = findBlock(doc, a.blockId)
  if (!block || a.end > block.text.length) return undefined
  const quote = block.text.slice(a.start, a.end)
  const expected = fromAgent && doc.format === 'word-v1' ? agentText(quote) : quote
  return expected === a.quote ? quote : undefined
}
export function validAnchor(doc: DocContent, a: Anchor | undefined | null): a is Anchor {
  return originalQuote(doc, a) !== undefined
}
export function snapshot(
  doc: WorkspaceDocument,
  mode: DocumentMode,
  selection?: Anchor | null,
  layout?: LayoutInfo,
  destination: 'agent' | 'host' = 'agent',
): WorkspaceInput {
  const projectWord = destination === 'agent' && doc.content.format === 'word-v1'
  const blocks = doc.content.blocks.map(({ id, kind, text }) => ({
    id, kind, text: projectWord ? agentText(text) : text,
  }))
  const snap: WorkspaceInput = {
    type: 'document',
    documentId: doc.id,
    revision: doc.revision,
    title: doc.title,
    blocks,
    mode,
    selection: validAnchor(doc.content, selection)
      ? { blockId: selection.blockId, start: selection.start, end: selection.end,
          quote: projectWord ? agentText(selection.quote) : selection.quote }
      : undefined,
    layout,
  }
  // Local SDK clients already hold the document. Only the outbound agent
  // context and page bridge need the turn's transport / model limits.
  if (destination === 'agent') {
    // Large PDF turns can be scoped explicitly by selecting text on one page.
    if (doc.content.format === 'pdf-v1' && snap.selection) {
      const pageId = snap.selection.blockId
      snap.blocks = blocks.filter(b => b.id === pageId)
      if (layout) snap.layout = { ...layout, blocks: layout.blocks.filter(b => b.blockId === pageId) }
    }
    assertAgentBudget(snap, doc.content.format === 'pdf-v1' && !snap.selection)
  }
  return clone(snap)
}
export function assertAgentBudget(snap: WorkspaceInput, fullPdf = false) {
  const { blocks } = snap
  if (
    blocks.length > 2000 ||
    blocks.some((b) => b.text.length > 32768) ||
    blocks.reduce((sum, b) => sum + b.text.length, 0) > 256000 ||
    new TextEncoder().encode(JSON.stringify(snap)).length > 750 * 1024
  )
    throw Error(fullPdf
      ? 'PDF 全文超过单轮限制。请先查找或拖选文字，再发送问题，AI 将只读取选区所在页。'
      : '文档超过本轮智能体可读取的范围，请分拆后再处理')
}
export interface Presentation {
  suggestions: Suggestion[]
  comments: DocContent['comments']
  components: UiNode[]
  highlights: Anchor[]
  artifactId?: string
  content?: string
}
export function presentation(doc: WorkspaceDocument, raw: unknown, author: string, fromAgent = false): Presentation {
  const o = raw as Record<string, unknown>
  if (o?.type !== 'document' || o.documentId !== doc.id || o.revision !== doc.revision)
    throw Error('结果与当前文档版本不符，请重新发起')
  function str(v: unknown, max = 2048): string {
    if (typeof v !== 'string' || v.length > max) throw Error('文档结果字段无效')
    return v
  }
  function items(key: string): Array<Record<string, unknown> & Anchor> {
    const list = o[key] ?? []
    if (!Array.isArray(list) || list.length > 150) throw Error('文档结果数量超出限制')
    return list.map(item => {
      const quote = originalQuote(doc.content, item, fromAgent)
      if (quote === undefined) throw Error('目标原文已变化，请重新生成')
      // Restore native anchors for annotations, but never replace a page break as ordinary text.
      if (key === 'suggestions' && quote !== item.quote) throw Error('修订包含 Word 分页符，请拆分后修改')
      return { ...item, quote }
    })
  }
  const anchor = ({ blockId, start, end, quote }: Anchor) => ({ blockId, start, end, quote })
  return {
    suggestions: items('suggestions').map((item) => {
      if (['table', 'image', 'pageBreak'].includes(findBlock(doc.content, item.blockId)!.kind))
        throw Error('表格及图片请使用候选文件修改')
      return {
        ...anchor(item),
        id: uid(),
        replacement: str(item.replacement, 32768),
        status: 'pending',
        reason: str(item.reason ?? ''),
        author,
        level: item.level === 'high' || item.level === 'medium' || item.level === 'info' ? item.level : undefined,
        title: str(item.title ?? '修改建议', 512),
        source: str(item.source ?? '', 512),
      }
    }),
    comments: items('comments').map((item) => ({
      ...anchor(item),
      id: uid(),
      text: str(item.text),
      author,
      resolved: false,
      replies: [],
    })),
    highlights: items('highlights').map(anchor),
    components: readPanel(o.components ?? []),
    content: o.content ? str(o.content, 250000) : undefined,
    artifactId: o.artifactId ? str(o.artifactId, 128) : undefined,
  }
}

function replaceText(block: Block, item: Suggestion) {
  const { start, end, replacement } = item
  if (block.runs?.map((r) => r.text).join('') === block.text) {
    let pos = 0
    block.runs = block.runs
      .map((run) => {
        const prior = pos
        pos += run.text.length
        if (pos <= start || prior >= end) return run
        const value =
          run.text.slice(0, Math.max(0, start - prior)) +
          (prior <= start ? replacement : '') +
          run.text.slice(Math.max(0, end - prior))
        return { ...run, text: value }
      })
      .filter((r) => r.text)
  } else delete block.runs
  block.text = block.text.slice(0, start) + replacement + block.text.slice(end)
}
export function decide(content: DocContent, ids: string[], accept: boolean): DocContent {
  const next = clone(content)
  const pending = next.suggestions.filter((s) => ids.includes(s.id) && s.status === 'pending')
  if (pending.length !== ids.length) throw Error('目标修订已处理')
  for (const item of pending) {
    if (item.status !== 'pending' || !validAnchor(next, item)) throw Error('修订重叠或原文已变化，请逐项核对')
    item.status = accept ? 'accepted' : 'rejected'
    if (!accept) continue
    const block = findBlock(next, item.blockId)!
    replaceText(block, item)
    const shift = item.replacement.length - item.quote.length
    for (const a of [...next.suggestions, ...next.comments]) {
      if (a === item || a.blockId !== item.blockId) continue
      if (a.start >= item.end) {
        a.start += shift
        a.end += shift
      } else if (a.end > item.start) {
        if ('status' in a) {
          if (a.status === 'pending') a.status = 'stale'
        } else if (a.start === item.start && a.end === item.end) {
          a.end = a.start + item.replacement.length
          a.quote = item.replacement
        }
      }
    }
  }
  return next
}
// Local version comparison is explicit. No model is used to infer an author's rationale.
export function compare(a: DocContent, b: DocContent) {
  const old = new Map(a.blocks.map((r) => [r.id, r]))
  const visited = new Set<string>()
  const stable = b.blocks.some((r) => old.has(r.id))
  const result: Array<{ before?: Block; after?: Block }> = []
  const same = (x: Block, y: Block) =>
    x.text === y.text &&
    x.kind === y.kind &&
    JSON.stringify(x.cells) === JSON.stringify(y.cells) &&
    x.image === y.image
  b.blocks.forEach((after, i) => {
    const before = stable ? old.get(after.id) : a.blocks[i]
    if (before) visited.add(before.id)
    if (
      !before ||
      !same(before, after) ||
      before.lineHeight !== after.lineHeight ||
      before.align !== after.align ||
      JSON.stringify(before.runs) !== JSON.stringify(after.runs)
    )
      result.push({ before, after })
  })
  a.blocks.forEach((before) => {
    if (!visited.has(before.id)) result.push({ before })
  })
  return result
}
