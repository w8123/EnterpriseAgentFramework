import type { Block, LayoutBlock, LayoutInfo } from '../types'
import {
  A4_CONTENT_WIDTH,
  DEFAULT_PAGE_METRICS,
  defaultFontSizeForKind,
  defaultLineHeightForKind,
  type PageMetrics,
} from './constants'

export interface PageBlockPlacement {
  block: Block
  layout: LayoutBlock
}

export interface PageSheet {
  page: number
  items: PageBlockPlacement[]
}

export interface PaginatedDocument {
  pages: PageSheet[]
  layoutBlocks: LayoutBlock[]
  metrics: PageMetrics
}

function measureVisualLineWidth(line: string, fontSize: number): number {
  if (!line) return 0
  let width = 0
  for (let i = 0; i < line.length; i += 1) {
    const code = line.charCodeAt(i)
    if (code <= 0x007f) {
      width += fontSize * 0.56
    } else {
      width += fontSize * 1.02
    }
  }
  return width
}

/**
 * Deterministic typographic height estimator used for initial pagination and headless/happy-dom environments,
 * superseded automatically by unscaled DOM measurements once blocks render in a real browser.
 */
export function estimateBlockHeight(block: Block, contentWidth = A4_CONTENT_WIDTH): number {
  const safeWidth = Math.max(120, contentWidth)

  if (block.kind === 'pageBreak') {
    return 24
  }

  if (block.kind === 'image') {
    const imageBody = block.image ? 240 : 128
    const caption = block.text ? 28 : 0
    return imageBody + caption
  }

  if (block.kind === 'table') {
    const rows = block.cells && block.cells.length > 0 ? block.cells : [['']]
    const colCount = Math.max(1, rows[0]?.length ?? 1)
    const cellWidth = Math.max(60, Math.floor((safeWidth - colCount * 16) / colCount))
    let totalHeight = 8
    for (const row of rows) {
      let maxCellLines = 1
      for (const cell of row) {
        const lines = (cell ?? '').split('\n')
        let cellLines = 0
        for (const l of lines) {
          const w = measureVisualLineWidth(l, 13.5)
          cellLines += Math.max(1, Math.ceil(w / cellWidth))
        }
        if (cellLines > maxCellLines) maxCellLines = cellLines
      }
      totalHeight += maxCellLines * 22 + 16
    }
    return totalHeight
  }

  let effectiveFontSize = block.fontSize ?? defaultFontSizeForKind(block.kind)
  if (block.runs && block.runs.length > 0) {
    for (const run of block.runs) {
      if (run.fontSize && run.fontSize > effectiveFontSize) {
        effectiveFontSize = run.fontSize
      }
    }
  }
  const lineHeightRatio = block.lineHeight ?? defaultLineHeightForKind(block.kind)
  const singleLinePx = effectiveFontSize * lineHeightRatio

  const rawLines = (block.text ?? '').split('\n')
  let totalWrappedLines = 0
  for (const line of rawLines) {
    const visualWidth = measureVisualLineWidth(line, effectiveFontSize)
    totalWrappedLines += Math.max(1, Math.ceil(visualWidth / safeWidth))
  }

  const verticalPadding = block.kind === 'title' ? 18 : block.kind === 'heading' ? 14 : 6
  return Math.ceil(totalWrappedLines * singleLinePx + verticalPadding)
}

/**
 * Distributes blocks across A4 pages based on measured (or estimated) block heights and explicit `pageBreak`s.
 */
export function computeDocumentPagination(
  blocks: ReadonlyArray<Block>,
  measuredHeights?: ReadonlyMap<string, number>,
  metrics: PageMetrics = DEFAULT_PAGE_METRICS,
): PaginatedDocument {
  const contentWidth = Math.max(120, metrics.pageWidth - metrics.marginX * 2)
  const pageBottom = metrics.pageHeight - metrics.marginBottom

  const pages: PageSheet[] = [{ page: 1, items: [] }]
  const layoutBlocks: LayoutBlock[] = []

  let currentPage = 1
  let cursorY = metrics.marginTop
  let currentSheet = pages[0]!
  let forceNextPage = false

  const advancePage = () => {
    currentPage += 1
    cursorY = metrics.marginTop
    currentSheet = { page: currentPage, items: [] }
    pages.push(currentSheet)
    forceNextPage = false
  }

  for (const block of blocks) {
    if (forceNextPage) {
      advancePage()
    }

    if (block.kind === 'pageBreak') {
      const breakHeight = 24
      const layout: LayoutBlock = {
        blockId: block.id,
        page: currentPage,
        x: metrics.marginX,
        y: Math.round(cursorY),
        width: contentWidth,
        height: breakHeight,
      }
      currentSheet.items.push({ block, layout })
      layoutBlocks.push(layout)
      // Explicit pageBreak immediately opens the next A4 page
      advancePage()
      continue
    }

    const measured = measuredHeights?.get(block.id)
    const height =
      measured !== undefined && Number.isFinite(measured) && measured > 0
        ? Math.ceil(measured)
        : estimateBlockHeight(block, contentWidth)

    const hasContentOnCurrentPage = currentSheet.items.length > 0
    if (hasContentOnCurrentPage && cursorY + height > pageBottom) {
      advancePage()
    }

    const layout: LayoutBlock = {
      blockId: block.id,
      page: currentPage,
      x: metrics.marginX,
      y: Math.round(cursorY),
      width: contentWidth,
      height,
    }
    currentSheet.items.push({ block, layout })
    layoutBlocks.push(layout)

    cursorY += height + metrics.blockGap
    if (cursorY > pageBottom) {
      forceNextPage = true
    }
  }

  return {
    pages,
    layoutBlocks,
    metrics,
  }
}

export function readUnscaledElementBox(
  el: HTMLElement,
  pageEl: HTMLElement | undefined,
  scale: number,
  fallback: LayoutBlock,
): { x: number; y: number; width: number; height: number; measuredHeight: number | null } {
  const safeScale = scale > 0.05 ? scale : 1

  if (el.offsetHeight > 0) {
    return {
      x: el.offsetLeft > 0 ? Math.round(el.offsetLeft) : fallback.x,
      y: el.offsetTop > 0 ? Math.round(el.offsetTop) : fallback.y,
      width: el.offsetWidth > 0 ? Math.round(el.offsetWidth) : fallback.width,
      height: Math.ceil(el.offsetHeight),
      measuredHeight: Math.ceil(el.offsetHeight),
    }
  }

  const rect = el.getBoundingClientRect?.()
  if (rect && rect.height > 0) {
    const pageRect = pageEl?.getBoundingClientRect?.()
    const height = Math.ceil(rect.height / safeScale)
    const width = rect.width > 0 ? Math.round(rect.width / safeScale) : fallback.width
    const x =
      pageRect && pageRect.width > 0
        ? Math.round((rect.left - pageRect.left) / safeScale)
        : fallback.x
    const y =
      pageRect && pageRect.height > 0
        ? Math.round((rect.top - pageRect.top) / safeScale)
        : fallback.y
    return { x, y, width, height, measuredHeight: height }
  }

  return {
    x: fallback.x,
    y: fallback.y,
    width: fallback.width,
    height: fallback.height,
    measuredHeight: null,
  }
}

export function refineLayoutWithDomMeasurements(
  paginated: PaginatedDocument,
  pageEls: ReadonlyMap<number, HTMLElement>,
  blockEls: ReadonlyMap<string, HTMLElement>,
  previousHeights: ReadonlyMap<string, number>,
  scale: number,
  layoutVersion: number,
): {
  layout: LayoutInfo
  nextHeights: Map<string, number>
  needsRepaginate: boolean
} {
  const nextHeights = new Map<string, number>(previousHeights)
  let needsRepaginate = false

  const refinedBlocks: LayoutBlock[] = paginated.layoutBlocks.map((item) => {
    const el = blockEls.get(item.blockId)
    if (!el) return item
    const pageEl = pageEls.get(item.page)
    const box = readUnscaledElementBox(el, pageEl, scale, item)

    if (box.measuredHeight !== null) {
      const prev = previousHeights.get(item.blockId)
      if (prev === undefined || Math.abs(prev - box.measuredHeight) > 1) {
        nextHeights.set(item.blockId, box.measuredHeight)
        if (Math.abs(item.height - box.measuredHeight) > 1) {
          needsRepaginate = true
        }
      }
    }

    return {
      blockId: item.blockId,
      page: item.page,
      x: box.x,
      y: box.y,
      width: box.width,
      height: box.height,
    }
  })

  return {
    layout: {
      layoutId: `layout-${layoutVersion}-p${paginated.pages.length}-b${refinedBlocks.length}`,
      pages: paginated.pages.length,
      blocks: refinedBlocks,
    },
    nextHeights,
    needsRepaginate,
  }
}

export function areLayoutsEquivalent(a: LayoutInfo | null, b: LayoutInfo): boolean {
  if (!a) return false
  if (a.pages !== b.pages || a.blocks.length !== b.blocks.length) return false
  for (let i = 0; i < a.blocks.length; i += 1) {
    const ba = a.blocks[i]!
    const bb = b.blocks[i]!
    if (
      ba.blockId !== bb.blockId ||
      ba.page !== bb.page ||
      ba.x !== bb.x ||
      ba.y !== bb.y ||
      ba.width !== bb.width ||
      ba.height !== bb.height
    ) {
      return false
    }
  }
  return true
}
