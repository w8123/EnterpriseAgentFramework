import { describe, expect, it } from 'vitest'
import type { Block } from '../types'
import {
  A4_CONTENT_WIDTH,
  A4_MARGIN_TOP,
  A4_MARGIN_X,
  DEFAULT_PAGE_METRICS,
} from './constants'
import {
  areLayoutsEquivalent,
  computeDocumentPagination,
  estimateBlockHeight,
  refineLayoutWithDomMeasurements,
} from './pagination'

describe('A4 document pagination and layout engine', () => {
  it('returns one empty A4 page when blocks are empty', () => {
    const result = computeDocumentPagination([])
    expect(result.pages).toHaveLength(1)
    expect(result.pages[0]!.page).toBe(1)
    expect(result.pages[0]!.items).toHaveLength(0)
    expect(result.layoutBlocks).toHaveLength(0)
  })

  it('automatically flows overflowing blocks onto subsequent A4 pages', () => {
    const blocks: Block[] = [
      { id: 'b1', kind: 'title', text: '采购框架协议' },
      { id: 'b2', kind: 'paragraph', text: '第一部分条款说明' },
      { id: 'b3', kind: 'paragraph', text: '第二部分履约与验收标准' },
      { id: 'b4', kind: 'paragraph', text: '第三部分违约责任与争议解决' },
    ]
    const heights = new Map<string, number>([
      ['b1', 120],
      ['b2', 460],
      ['b3', 420], // 72 + 120 + 10 + 460 + 10 + 420 = 1092 > 1123 - 72 (1051) -> moves to page 2
      ['b4', 300],
    ])

    const result = computeDocumentPagination(blocks, heights, DEFAULT_PAGE_METRICS)
    expect(result.pages).toHaveLength(2)
    expect(result.pages[0]!.items.map((i) => i.block.id)).toEqual(['b1', 'b2'])
    expect(result.pages[1]!.items.map((i) => i.block.id)).toEqual(['b3', 'b4'])

    const b1Layout = result.layoutBlocks.find((l) => l.blockId === 'b1')!
    const b2Layout = result.layoutBlocks.find((l) => l.blockId === 'b2')!
    const b3Layout = result.layoutBlocks.find((l) => l.blockId === 'b3')!

    expect(b1Layout).toEqual({
      blockId: 'b1',
      page: 1,
      x: A4_MARGIN_X,
      y: A4_MARGIN_TOP,
      width: A4_CONTENT_WIDTH,
      height: 120,
    })
    expect(b2Layout.page).toBe(1)
    expect(b2Layout.y).toBe(A4_MARGIN_TOP + 120 + DEFAULT_PAGE_METRICS.blockGap)
    expect(b3Layout).toEqual({
      blockId: 'b3',
      page: 2,
      x: A4_MARGIN_X,
      y: A4_MARGIN_TOP,
      width: A4_CONTENT_WIDTH,
      height: 420,
    })
  })

  it('honors explicit pageBreak in the middle and at the end of the document', () => {
    const blocks: Block[] = [
      { id: 'p1', kind: 'paragraph', text: '封面摘要' },
      { id: 'brk1', kind: 'pageBreak', text: '' },
      { id: 'p2', kind: 'paragraph', text: '正文第一章' },
      { id: 'brk2', kind: 'pageBreak', text: '' },
    ]

    const result = computeDocumentPagination(blocks)
    expect(result.pages).toHaveLength(3)
    expect(result.pages[0]!.items.map((i) => i.block.id)).toEqual(['p1', 'brk1'])
    expect(result.pages[1]!.items.map((i) => i.block.id)).toEqual(['p2', 'brk2'])
    expect(result.pages[2]!.items).toHaveLength(0)

    const p2Layout = result.layoutBlocks.find((b) => b.blockId === 'p2')!
    expect(p2Layout.page).toBe(2)
    expect(p2Layout.y).toBe(A4_MARGIN_TOP)
  })

  it('isolates an oversized single block onto its own page without dropping subsequent blocks', () => {
    const blocks: Block[] = [
      { id: 'intro', kind: 'paragraph', text: '引言' },
      { id: 'giant', kind: 'table', text: '超长明细表' },
      { id: 'outro', kind: 'paragraph', text: '签署页' },
    ]
    const heights = new Map<string, number>([
      ['intro', 80],
      ['giant', 1180],
      ['outro', 90],
    ])

    const result = computeDocumentPagination(blocks, heights)
    expect(result.pages).toHaveLength(3)
    expect(result.layoutBlocks.map((b) => ({ id: b.blockId, page: b.page }))).toEqual([
      { id: 'intro', page: 1 },
      { id: 'giant', page: 2 },
      { id: 'outro', page: 3 },
    ])
  })

  it('normalizes zoomed bounding rects back to unscaled A4 page coordinates', () => {
    const blocks: Block[] = [
      { id: 'h1', kind: 'heading', text: '一、项目背景' },
      { id: 'p1', kind: 'paragraph', text: '背景详细阐述内容。' },
    ]
    const paginated = computeDocumentPagination(blocks)

    const scale = 0.75
    const pageEl = document.createElement('article')
    pageEl.getBoundingClientRect = () => new DOMRect(100, 50, 794 * scale, 1123 * scale)

    const h1El = document.createElement('div')
    h1El.getBoundingClientRect = () =>
      new DOMRect(100 + 80 * scale, 50 + 72 * scale, 634 * scale, 48 * scale)

    const p1El = document.createElement('div')
    p1El.getBoundingClientRect = () =>
      new DOMRect(100 + 80 * scale, 50 + 130 * scale, 634 * scale, 620 * scale)

    const { layout, nextHeights, needsRepaginate } = refineLayoutWithDomMeasurements(
      paginated,
      new Map([[1, pageEl]]),
      new Map([
        ['h1', h1El],
        ['p1', p1El],
      ]),
      new Map(),
      scale,
      1,
    )

    expect(needsRepaginate).toBe(true)
    expect(nextHeights.get('h1')).toBe(48)
    expect(nextHeights.get('p1')).toBe(620)
    expect(layout.blocks[0]).toEqual({
      blockId: 'h1',
      page: 1,
      x: 80,
      y: 72,
      width: 634,
      height: 48,
    })
    expect(layout.blocks[1]).toEqual({
      blockId: 'p1',
      page: 1,
      x: 80,
      y: 130,
      width: 634,
      height: 620,
    })
    expect(areLayoutsEquivalent(layout, { ...layout, layoutId: 'other-id' })).toBe(true)
    expect(
      areLayoutsEquivalent(layout, {
        ...layout,
        blocks: [{ ...layout.blocks[0]!, y: 90 }, layout.blocks[1]!],
      }),
    ).toBe(false)
  })

  it('estimates taller heights for multi-line CJK paragraphs and multi-row tables', () => {
    const shortBlock: Block = { id: 's', kind: 'paragraph', text: '短句' }
    const longBlock: Block = {
      id: 'l',
      kind: 'paragraph',
      text: '这是一段用于测试自动折行与高度估算的长文本内容。'.repeat(12),
    }
    const tableBlock: Block = {
      id: 't',
      kind: 'table',
      text: '',
      cells: [
        ['序号', '条款', '说明'],
        ['1', '交付周期', '合同生效后三十个工作日内完成交付验收'],
        ['2', '质保期', '验收合格之日起十二个月免费技术支持服务'],
      ],
    }

    expect(estimateBlockHeight(longBlock)).toBeGreaterThan(estimateBlockHeight(shortBlock) * 3)
    expect(estimateBlockHeight(tableBlock)).toBeGreaterThan(100)
  })
})
