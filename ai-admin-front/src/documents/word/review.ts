import {
  createServerAutomationHost,
  type AutomationOperation,
  type AutomationValue,
} from '@docx-editor.dev/core/automation'
import type { Anchor, DocContent } from '../types'
import { DOCX_MIME } from '../office/constants'
import { toArrayBuffer } from '../office/binary'
import { findBlock, validAnchor } from '../workspace'
import { validatePackage, wordBytes } from './package'

/** Build a private review package. No editor state, source IDs or existing
 * revisions are reused as write handles. Fail closed on ambiguous paragraphs. */
export function reviewedWord(c: DocContent): Blob {
  const opened = createServerAutomationHost(wordBytes(c))
  if (!opened.ok) throw Error('无法打开 Word 审阅副本')
  const host = opened.host
  try {
    function invoke(command: AutomationOperation): AutomationValue {
      const res = host.execute({ operations: [command], expectedRevision: host.revision() })
      const first = res.results[0]
      if (!res.ok || first?.status !== 'ok') throw Error('无法安全写入 Word 审阅意见，原稿未变更')
      return first.value
    }
    function read<K extends AutomationValue['kind']>(cmd: AutomationOperation, kind: K) {
      const v = invoke(cmd)
      if (v.kind !== kind) throw Error('无法读取 Word 审阅位置')
      return v as Extract<AutomationValue, { kind: K }>
    }
    const document = read({ op: 'getDocument' }, 'handle').handle
    const body = read({ op: 'getBody', document }, 'handle').handle
    const paragraphs = read({ op: 'getParagraphs', body }, 'handles').handles
    // A paragraph collection includes table cells. Never align by ordinal:
    // the browser also projects other stories such as headers and footers.
    const byText = new Map<string, (typeof paragraphs)[number] | null>()
    for (const paragraph of paragraphs) {
      const [text] = read({ op: 'getParagraphTextIfPresent', paragraph }, 'texts').texts
      if (text) byText.set(text, byText.has(text) ? null : paragraph)
    }
    function target(at: Anchor) {
      if (!validAnchor(c, at)) throw Error('存在失效批注或修订，请核对原文后再导出')
      const text = findBlock(c, at.blockId)!.text
      const paragraph = byText.get(text)
      if (!paragraph || c.blocks.filter((b) => b.text === text).length !== 1)
        throw Error('无法在 Word 正文中唯一定位审阅段落，请核对重复段落、域或页眉页脚')
      const span = read(
        { op: 'getParagraphTextSpan', paragraph, start: at.start, length: at.end - at.start },
        'span',
      ).span
      if (read({ op: 'getSpanText', span }, 'text').text !== at.quote)
        throw Error('Word 审阅位置已变化，请核对原文')
      return span
    }
    const pending = c.suggestions.filter((s) => s.status === 'pending').sort((a, b) => b.start - a.start)
    for (const note of [...c.comments, ...pending]) {
      const body =
        'reason' in note
          ? [note.title, note.reason, note.source]
          : [note.resolved ? '已解决' : '', note.text, ...note.replies]
      const text = body
        .filter(Boolean)
        .join(' · ')
        .replace(/[\r\n\t\v\f]+/g, ' ')
      if (text)
        invoke({
          op: 'insertComment',
          span: target(note),
          text,
          author: note.author || 'ReachAI',
        })
    }
    for (const s of pending) {
      if (
        pending.some(
          (other) => other !== s && other.blockId === s.blockId && other.start < s.end && other.end > s.start,
        )
      )
        throw Error('审阅建议范围重叠，请先逐项确认')
      invoke({ op: 'proposeReplacement', span: target(s), text: s.replacement, author: s.author || 'ReachAI' })
    }
    const result = host.save()
    if (!result.ok) throw Error('生成审阅版失败，原稿未变更')
    return new Blob([toArrayBuffer(validatePackage(result.bytes))], { type: DOCX_MIME })
  } finally {
    host.dispose()
  }
}
