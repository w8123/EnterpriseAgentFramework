import { describe, expect, it } from 'vitest'
import { decide } from '../workspace'
import type { Block, DocContent, Suggestion } from '../types'
import {
  findMatchesInDoc,
  mergeBlockWithPrevious,
  pasteTextAtRange,
  replaceAllMatches,
  splitBlockAtRange,
  toggleInlineFormat,
  updateBlockText,
} from './immutableDoc'
import {
  applyInlineStyleToRuns,
  applyTextEditToRuns,
  buildRenderSegments,
  normalizeRuns,
  readPlainTextFromDom,
  readSelectionOffsetsFromDom,
  resolveAnchorRange,
  restoreSelectionOffsetsInDom,
  syncEditableDom,
} from './richText'

function createSampleDoc(): DocContent {
  return {
    blocks: [
      { id: 'title-1', kind: 'title', text: '服务采购合同' },
      {
        id: 'p-1',
        kind: 'paragraph',
        text: '甲方应在收到发票后三十日内支付合同款项。',
        runs: [
          { text: '甲方应在收到发票后' },
          { text: '三十日内', bold: true },
          { text: '支付合同款项。' },
        ],
      },
      {
        id: 'p-2',
        kind: 'paragraph',
        text: '乙方负责提供驻场交付与培训支持。',
      },
    ],
    comments: [
      {
        id: 'c-1',
        blockId: 'p-1',
        start: 13,
        end: 19,
        quote: '支付合同款项',
        author: '法务王工',
        text: '建议明确付款方式为银行转账',
        resolved: false,
        replies: [],
      },
    ],
    suggestions: [
      {
        id: 's-1',
        blockId: 'p-1',
        start: 9,
        end: 13,
        quote: '三十日内',
        replacement: '十五个工作日内',
        reason: '缩短账期对齐财务标准',
        status: 'pending',
        level: 'high',
      },
    ],
  }
}

describe('richText runs and controlled DOM rendering', () => {
  it('splits, formats, and merges adjacent runs cleanly without losing text', () => {
    const block: Block = {
      id: 'b1',
      kind: 'paragraph',
      text: 'Hello ReachAI Editor',
    }

    const bolded = applyInlineStyleToRuns(block, 6, 13, { bold: true })
    expect(bolded.runs).toEqual([
      { text: 'Hello ' },
      { text: 'ReachAI', bold: true },
      { text: ' Editor' },
    ])

    const extended = applyInlineStyleToRuns(bolded, 13, 20, { bold: true })
    expect(extended.runs).toEqual([
      { text: 'Hello ' },
      { text: 'ReachAI Editor', bold: true },
    ])

    const unbolded = applyInlineStyleToRuns(extended, 6, 20, { bold: undefined })
    expect(unbolded.runs).toBeUndefined()
  })

  it('preserves run styles across inline text insertions and deletions', () => {
    const oldText = '付款周期三十日内完成'
    const oldRuns = normalizeRuns(oldText, [
      { text: '付款周期' },
      { text: '三十日', bold: true, color: '#c8233f' },
      { text: '内完成' },
    ])

    const newText = '正式付款周期四十五日内完成'
    const updatedRuns = applyTextEditToRuns(oldText, oldRuns, newText)
    expect(updatedRuns?.map((r) => r.text).join('')).toBe(newText)
    expect(updatedRuns?.some((r) => r.bold && r.color === '#c8233f')).toBe(true)
  })

  it('renders controlled DOM nodes without v-html/XSS and excludes revision chips from plain text & selection offsets', () => {
    const maliciousText = '安全文本 <img src=x onerror=alert(1)> 结尾'
    const suggestion: Suggestion = {
      id: 'sug-xss',
      blockId: 'b-xss',
      start: 0,
      end: 4,
      quote: '安全文本',
      replacement: '已审校文本',
      reason: '术语统一',
      status: 'pending',
    }
    const block: Block = { id: 'b-xss', kind: 'paragraph', text: maliciousText }

    const segments = buildRenderSegments({
      block,
      comments: [],
      suggestions: [suggestion],
      showRevisions: true,
    })

    const stale = buildRenderSegments({
      block, comments: [], suggestions: [{ ...suggestion, start: 1, end: 5 }], showRevisions: true,
    })
    expect(stale.flatMap(segment => segment.afterSuggestionIds)).toEqual([])
    const container = document.createElement('div')
    document.body.appendChild(container)

    syncEditableDom(container, segments, new Map([[suggestion.id, suggestion]]), {
      readOnly: false,
    })

    // Must never materialize an <img> tag from user text
    expect(container.querySelector('img')).toBeNull()
    expect(container.querySelector('.doc-revision-chip__replacement')?.textContent).toBe('已审校文本')

    // Plain text reader skips the non-text revision chip
    expect(readPlainTextFromDom(container)).toBe(maliciousText)

    // Selection round-trip across the revision chip preserves exact character offsets
    restoreSelectionOffsetsInDom(container, 5, 15)
    expect(readSelectionOffsetsFromDom(container)).toEqual({ start: 5, end: 15 })

    container.remove()
  })

  it('resolves drifted anchors using quote fallback', () => {
    const driftedText = '补充前缀：甲方应在收到正式发票后三十日内支付合同款项。'
    const resolved = resolveAnchorRange(driftedText, {
      start: 9,
      end: 13,
      quote: '三十日内',
    })
    expect(resolved.matched).toBe(true)
    expect(driftedText.slice(resolved.start, resolved.end)).toBe('三十日内')
  })
})

describe('immutable DocContent transformations', () => {
  it('shifts comment and suggestion anchors immutably when earlier text is edited', () => {
    const original = createSampleDoc()
    const snapshot = JSON.stringify(original)

    const updated = updateBlockText(
      original,
      'p-1',
      '甲方应在收到增值税发票后三十日内支付合同款项。',
    )

    // Original content is untouched
    expect(JSON.stringify(original)).toBe(snapshot)

    const nextP1 = updated.blocks[1]!
    const shiftedSug = updated.suggestions[0]!
    const shiftedComment = updated.comments[0]!

    expect(nextP1.text.slice(shiftedSug.start, shiftedSug.end)).toBe('三十日内')
    expect(nextP1.text.slice(shiftedComment.start, shiftedComment.end)).toBe('支付合同款项')
  })

  it('splits a paragraph on Enter, migrates trailing anchors, and merges back on Backspace', () => {
    const original = createSampleDoc()
    const { content: afterSplit, nextBlockId } = splitBlockAtRange(original, 'p-1', 9, 9)

    expect(afterSplit.blocks).toHaveLength(4)
    expect(afterSplit.blocks[1]!.text).toBe('甲方应在收到发票后')
    expect(afterSplit.blocks[2]!.id).toBe(nextBlockId)
    expect(afterSplit.blocks[2]!.text).toBe('三十日内支付合同款项。')

    // Trailing suggestion and comment migrated to the split paragraph
    expect(afterSplit.suggestions[0]!.blockId).toBe(nextBlockId)
    expect(afterSplit.suggestions[0]!.start).toBe(0)
    expect(afterSplit.comments[0]!.blockId).toBe(nextBlockId)
    expect(
      afterSplit.blocks[2]!.text.slice(
        afterSplit.comments[0]!.start,
        afterSplit.comments[0]!.end,
      ),
    ).toBe('支付合同款项')

    const merged = mergeBlockWithPrevious(afterSplit, nextBlockId)!
    expect(merged).not.toBeNull()
    expect(merged.content.blocks).toHaveLength(3)
    expect(merged.content.blocks[1]!.text).toBe(original.blocks[1]!.text)
    expect(merged.focusBlockId).toBe('p-1')
    expect(merged.focusOffset).toBe(9)
  })

  it('pastes multi-line text as multiple paragraphs in one immutable step', () => {
    const original = createSampleDoc()
    const result = pasteTextAtRange(
      original,
      'p-2',
      2,
      2,
      '第一行新增\r\n第二行新增\r\n第三行续接',
    )

    expect(result.content.blocks).toHaveLength(5)
    expect(result.content.blocks[2]!.text).toBe('乙方第一行新增')
    expect(result.content.blocks[3]!.text).toBe('第二行新增')
    expect(result.content.blocks[4]!.text).toBe('第三行续接负责提供驻场交付与培训支持。')
    expect(result.focusOffset).toBe('第三行续接'.length)
  })

  it('toggles inline bold on a selected range and reverses cleanly on second toggle', () => {
    const original = createSampleDoc()
    const toggledOn = toggleInlineFormat(original, 'p-2', { start: 0, end: 2 }, 'bold')
    expect(toggledOn.blocks[2]!.runs).toEqual([
      { text: '乙方', bold: true },
      { text: '负责提供驻场交付与培训支持。' },
    ])

    const toggledOff = toggleInlineFormat(toggledOn, 'p-2', { start: 0, end: 2 }, 'bold')
    expect(toggledOff.blocks[2]!.runs).toEqual([
      { text: '乙方', bold: false },
      { text: '负责提供驻场交付与培训支持。' },
    ])
  })

  it('accepts and rejects suggestions immutably while keeping sibling anchors aligned', () => {
    const original = createSampleDoc()

    const accepted = decide(original, ['s-1'], true)
    expect(accepted.blocks[1]!.text).toBe('甲方应在收到发票后十五个工作日内支付合同款项。')
    expect(accepted.suggestions[0]!.status).toBe('accepted')
    expect(
      accepted.blocks[1]!.text.slice(
        accepted.comments[0]!.start,
        accepted.comments[0]!.end,
      ),
    ).toBe('支付合同款项')

    const rejected = decide(original, ['s-1'], false)
    expect(rejected.blocks[1]!.text).toBe(original.blocks[1]!.text)
    expect(rejected.suggestions[0]!.status).toBe('rejected')
    expect(() => decide(accepted, ['s-1'], false)).toThrow('已处理')
    expect(() => decide(rejected, ['s-1'], true)).toThrow('已处理')
  })

  it('finds and replaces all occurrences across text blocks and tables', () => {
    const doc: DocContent = {
      blocks: [
        { id: 'b1', kind: 'paragraph', text: '甲方确认交付物，甲方签署验收单。' },
        {
          id: 't1',
          kind: 'table',
          text: '角色\t责任方\n验收\t甲方',
          cells: [
            ['角色', '责任方'],
            ['验收', '甲方'],
          ],
        },
      ],
      comments: [],
      suggestions: [],
    }

    const matches = findMatchesInDoc(doc, '甲方', false)
    expect(matches).toHaveLength(3)

    const replaced = replaceAllMatches(doc, '甲方', '采购方', false)
    expect(replaced.count).toBe(3)
    expect(replaced.content.blocks[0]!.text).toBe('采购方确认交付物，采购方签署验收单。')
    expect(replaced.content.blocks[1]!.cells?.[1]?.[1]).toBe('采购方')
  })
})
