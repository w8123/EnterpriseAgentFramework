import { createDocxEditor, acceptedTextRanges, acceptedOffsetFromText } from '@docx-editor.dev/core'
import { setHarfBuzzWasmUrl } from '@docx-editor.dev/core/layout'
import wasm from '@docx-editor.dev/core/harfbuzz.wasm?url&inline'
import '@docx-editor.dev/core/styles/editor.css'
import type { Anchor, Block, DocContent, Suggestion } from '../types'
import type { WordFont } from '../client'
import { bytesToBase64 } from '../office/binary'
import { uid } from '../workspace'
import { validatePackage } from './package'

setHarfBuzzWasmUrl(wasm)

export type WordEditor = ReturnType<typeof createDocxEditor>
const pause = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms))
const maxFontBytes = 32 * 1024 * 1024

async function fontSources(fonts: readonly WordFont[]) {
  if (
    fonts.length > 64 ||
    fonts.some(
      (f) => !(f.bytes instanceof Uint8Array) || !f.family.trim() || f.bytes.byteLength > maxFontBytes,
    )
  )
    throw Error('请核对宿主字体配置，单个字体不能超过 32 MiB')
  return Promise.all(
    fonts.map(async (f, i) => {
      const bytes = f.bytes.slice()
      const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', bytes))
      return {
        id: 'host-font-' + i,
        request: {
          family: f.family,
          weight: f.weight ?? 400,
          style: f.italic ? ('italic' as const) : ('normal' as const),
        },
        bytes,
        faceIndex: f.faceIndex ?? 0,
        hash: 'sha256:' + Array.from(digest, (x) => x.toString(16).padStart(2, '0')).join(''),
      }
    }),
  )
}
export async function openWord(
  container: HTMLElement,
  bytes: Uint8Array,
  signal?: AbortSignal,
  fonts: readonly WordFont[] = [],
) {
  const sources = await fontSources(fonts)
  signal?.throwIfAborted()
  const editor = createDocxEditor({
    container,
    document: bytes,
    author: 'ReachAI',
    mode: 'view',
    locale: 'zh-CN',
    localFonts: sources.length ? 'off' : 'detect',
    fonts: { maxFontBytes, sources, substitutions: [] },
    fontShaping: { maxFontBytes },
    zoomMode: { type: 'fit', fit: 'pageWidth', maxZoom: 1 },
  })
  try {
    const start = performance.now()
    for (;;) {
      signal?.throwIfAborted()
      const s = editor.snapshot()
      if (s.parseError) throw Error('Word 文件解析失败，请检查格式或使用兼容导入')
      if (!s.isOpening && !s.isLoading && editor.surface) break
      if (performance.now() - start > 90000) throw Error('打开 Word 文件超时')
      await pause(40)
    }
    return editor
  } catch (e) {
    editor.destroy()
    throw e
  }
}

export async function withCopy<T>(bytes: Uint8Array, work: (ed: WordEditor) => T | Promise<T>) {
  const host = document.createElement('div')
  host.style.cssText =
    'position:fixed;left:-10000px;top:0;width:1060px;height:850px;visibility:hidden;pointer-events:none'
  host.setAttribute('aria-hidden', 'true')
  document.body.appendChild(host)
  let ed: WordEditor | undefined
  try {
    ed = await openWord(host, bytes)
    return await work(ed)
  } finally {
    ed?.destroy()
    host.remove()
  }
}

export async function importWord(bytes: Uint8Array): Promise<DocContent> {
  const originalDocx = bytesToBase64(validatePackage(bytes))
  return withCopy(bytes, (ed) => ({
    format: 'word-v1',
    originalDocx,
    blocks: new WordProjection(ed).read(),
    // Existing Word comments and revisions belong to the package. ReachAI keeps
    // its own pending proposals separate until accepted or exported for review.
    suggestions: [],
    comments: [],
  }))
}

// Keep workspace IDs independent of volatile OOXML revision IDs. When reopening
// the same package the stored order AND exact accepted paragraphs must agree.
export class WordProjection {
  private ids = new Map<string, string>()
  private native = new Map<string, string>()
  constructor(
    private ed: WordEditor,
    stored?: Block[],
  ) {
    const paragraphs = ed.getParagraphs()
    if (
      stored &&
      (paragraphs.length !== stored.length || paragraphs.some((p, i) => p.acceptedText !== stored[i].text))
    )
      throw Error('Word 正文与草稿索引不一致，已停止编辑，请导出原件核对')
    paragraphs.forEach((p, i) => this.bind(p.blockId, stored?.[i].id ?? 'wp-' + (i + 1)))
  }
  private bind(native: string, local: string) {
    this.ids.set(native, local)
    this.native.set(local, native)
    return local
  }
  local(native: string) {
    return this.ids.get(native)
  }
  nativeId(local: string) {
    const id = this.native.get(local)
    if (!id) throw Error('段落位置已变化')
    return id
  }
  read(): Block[] {
    const outline = new Set(this.ed.getOutline().map((entry) => entry.blockId))
    return this.ed.getParagraphs().map((p) => ({
      id: this.local(p.blockId) ?? this.bind(p.blockId, 'wp-' + uid()),
      kind: outline.has(p.blockId) ? 'heading' : 'paragraph',
      text: p.acceptedText,
    }))
  }
  selection(): Anchor | undefined {
    const range = this.ed.getSelectionRange()
    if (!range || range.anchor.blockId !== range.head.blockId) return
    const blockId = this.local(range.anchor.blockId)
    const p = this.ed.getParagraphText(range.anchor.blockId)
    if (!p || !blockId) return
    const [start, end] = [range.anchor.offset, range.head.offset]
      .map((x) => acceptedOffsetFromText(p, x))
      .sort((a, b) => a - b)
    if (start < 0 || end <= start) return
    return { blockId, start, end, quote: p.acceptedText.slice(start, end) }
  }
  ranges(at: Anchor) {
    const p = this.ed.getParagraphText(this.nativeId(at.blockId))
    if (!p || p.acceptedText.slice(at.start, at.end) !== at.quote) throw Error('目标原文已变化，请重新定位')
    return acceptedTextRanges(p, at.start, at.end)
  }
  select(at: Anchor) {
    const parts = this.ranges(at)
    if (parts.length !== 1 || !this.ed.selectMatch(parts[0]).ok)
      throw Error('选区包含分隔修订或受保护内容，请重新选取')
    // A drawing selection or a field can consume more than the requested text.
    // Never let callers interpret a clamped/collapsed selection as an exact match.
    const actual = this.selection()
    if (!actual || actual.blockId !== at.blockId || actual.start !== at.start ||
        actual.end !== at.end || actual.quote !== at.quote)
      throw Error('无法精确选中 Word 目标文字，请在原文中重新定位')
  }
  replace(items: Suggestion[]) {
    const commands = [...items]
      .sort((a, b) => b.start - a.start)
      .map((s) => {
        this.ranges(s)
        if (/[\r\n\u000b]/.test(s.replacement)) throw Error('跨段修改请使用候选文件')
        const cmd = {
          type: 'replaceAcceptedText' as const,
          text: s.replacement,
          match: {
            blockId: this.nativeId(s.blockId),
            start: s.start,
            length: s.end - s.start,
            expectedText: s.quote,
          },
        }
        if (!this.ed.can(cmd).ok) throw Error('Word 拒绝修改该范围，请核对修订或保护状态')
        return cmd
      })
    const historyGroup = this.ed.beginHistoryGroup()
    let changed = false
    try {
      for (const cmd of commands) {
        const r = this.ed.exec(cmd, { historyGroup })
        if (!r.ok) throw Error('无法写入 Word 选区，请重新核对')
        changed ||= r.changed
      }
    } catch (error) {
      if (changed) this.ed.exec({ type: 'undo' })
      throw error
    }
  }
}
