import type { Anchor, Block, BlockKind, DocContent, TextRun } from '../types'
import {
  applyInlineStyleToRuns,
  applyTextEditToRuns,
  concatRuns,
  isRangeFullyFlagged,
  normalizeRuns,
  resolveAnchorRange,
  sliceRuns,
} from './richText'

let blockIdCounter = 0

export function createBlockId(prefix = 'blk'): string {
  blockIdCounter += 1
  return `${prefix}-${Date.now().toString(36)}-${blockIdCounter.toString(36)}`
}

export function isTextEditableKind(kind: BlockKind): kind is 'title' | 'heading' | 'paragraph' {
  return kind === 'title' || kind === 'heading' || kind === 'paragraph'
}

export function serializeTableText(cells: string[][]): string {
  return cells.map((row) => row.join('\t')).join('\n')
}

export function cloneCells(cells?: string[][]): string[][] {
  if (!cells || cells.length === 0) {
    return [
      ['列 1', '列 2', '列 3'],
      ['', '', ''],
    ]
  }
  return cells.map((row) => [...row])
}

/**
 * Immutably shifts or re-anchors comments/suggestions on `blockId` when `oldText` becomes `newText`.
 */
export function shiftAnchorsForTextEdit<T extends Anchor>(
  items: T[],
  blockId: string,
  oldText: string,
  newText: string,
): T[] {
  if (oldText === newText || items.length === 0) return items

  let prefixLen = 0
  const maxPrefix = Math.min(oldText.length, newText.length)
  while (prefixLen < maxPrefix && oldText[prefixLen] === newText[prefixLen]) {
    prefixLen += 1
  }

  let suffixLen = 0
  const maxSuffix = Math.min(oldText.length - prefixLen, newText.length - prefixLen)
  while (
    suffixLen < maxSuffix &&
    oldText[oldText.length - 1 - suffixLen] === newText[newText.length - 1 - suffixLen]
  ) {
    suffixLen += 1
  }

  const oldEditEnd = oldText.length - suffixLen
  const delta = newText.length - oldText.length

  let changed = false
  const nextItems = items.map((item) => {
    if (item.blockId !== blockId) return item

    if (item.end <= prefixLen) {
      return item
    }
    if (item.start >= oldEditEnd) {
      const nextStart = Math.max(0, item.start + delta)
      const nextEnd = Math.max(nextStart, item.end + delta)
      if (nextStart === item.start && nextEnd === item.end) return item
      changed = true
      return { ...item, start: nextStart, end: nextEnd }
    }

    const resolved = resolveAnchorRange(newText, item)
    if (resolved.start === item.start && resolved.end === item.end) {
      return item
    }
    changed = true
    return {
      ...item,
      start: resolved.start,
      end: resolved.end,
    }
  })

  return changed ? nextItems : items
}

export function updateBlockText(content: DocContent, blockId: string, newText: string): DocContent {
  const idx = content.blocks.findIndex((b) => b.id === blockId)
  if (idx === -1) return content
  const target = content.blocks[idx]!
  if (target.text === newText) return content

  const nextRuns = applyTextEditToRuns(target.text, target.runs, newText)
  const nextBlock: Block = {
    ...target,
    text: newText,
  }
  if (nextRuns) nextBlock.runs = nextRuns
  else delete nextBlock.runs

  const nextBlocks = content.blocks.slice()
  nextBlocks[idx] = nextBlock

  return {
    ...content,
    blocks: nextBlocks,
    comments: shiftAnchorsForTextEdit(content.comments, blockId, target.text, newText),
    suggestions: shiftAnchorsForTextEdit(content.suggestions, blockId, target.text, newText),
  }
}

export function updateBlockProps(
  content: DocContent,
  blockId: string,
  patch: Partial<Block>,
): DocContent {
  const idx = content.blocks.findIndex((b) => b.id === blockId)
  if (idx === -1) return content
  const target = content.blocks[idx]!
  const nextBlock: Block = { ...target, ...patch, id: target.id }

  if ('fontSize' in patch && patch.fontSize === undefined) delete nextBlock.fontSize
  if ('fontFamily' in patch && !patch.fontFamily) delete nextBlock.fontFamily
  if ('color' in patch && !patch.color) delete nextBlock.color
  if ('lineHeight' in patch && patch.lineHeight === undefined) delete nextBlock.lineHeight
  if ('align' in patch && !patch.align) delete nextBlock.align

  if (nextBlock.runs) {
    const norm = normalizeRuns(nextBlock.text, nextBlock.runs)
    if (norm) nextBlock.runs = norm
    else delete nextBlock.runs
  }

  const nextBlocks = content.blocks.slice()
  nextBlocks[idx] = nextBlock
  return { ...content, blocks: nextBlocks }
}

export function applyInlineFormat(
  content: DocContent,
  blockId: string,
  range: { start: number; end: number } | null,
  patch: Partial<Omit<TextRun, 'text'>>,
): DocContent {
  const idx = content.blocks.findIndex((b) => b.id === blockId)
  if (idx === -1) return content
  const target = content.blocks[idx]!

  if (!isTextEditableKind(target.kind)) return content

  if (range && range.end > range.start) {
    const formatted = applyInlineStyleToRuns(target, range.start, range.end, patch)
    const nextBlocks = content.blocks.slice()
    nextBlocks[idx] = formatted
    return { ...content, blocks: nextBlocks }
  }

  // Collapsed caret or whole-block format: apply block-level property AND clear conflicting run overrides
  const nextBlock: Block = { ...target }
  if ('bold' in patch) {
    if (patch.bold === undefined) delete nextBlock.bold
    else nextBlock.bold = patch.bold
  }
  if ('italic' in patch) {
    if (patch.italic === undefined) delete nextBlock.italic
    else nextBlock.italic = patch.italic
  }
  if ('underline' in patch) {
    if (patch.underline === undefined) delete nextBlock.underline
    else nextBlock.underline = patch.underline
  }
  if ('fontSize' in patch) {
    if (patch.fontSize === undefined) delete nextBlock.fontSize
    else nextBlock.fontSize = patch.fontSize
  }
  if ('fontFamily' in patch) {
    if (!patch.fontFamily) delete nextBlock.fontFamily
    else nextBlock.fontFamily = patch.fontFamily
  }
  if ('color' in patch) {
    if (!patch.color) delete nextBlock.color
    else nextBlock.color = patch.color
  }

  const keys = Object.keys(patch) as Array<keyof Omit<TextRun, 'text'>>

  if (nextBlock.runs) {
    const cleanedRuns = nextBlock.runs.map((r) => {
      const clone: TextRun = { ...r }
      for (const key of keys) {
        delete clone[key]
      }
      return clone
    })
    const norm = normalizeRuns(nextBlock.text, cleanedRuns)
    if (norm) nextBlock.runs = norm
    else delete nextBlock.runs
  }

  const nextBlocks = content.blocks.slice()
  nextBlocks[idx] = nextBlock
  return { ...content, blocks: nextBlocks }
}

export function toggleInlineFormat(
  content: DocContent,
  blockId: string,
  range: { start: number; end: number } | null,
  flag: 'bold' | 'italic' | 'underline',
): DocContent {
  const block = content.blocks.find((b) => b.id === blockId)
  if (!block || !isTextEditableKind(block.kind)) return content
  const nextValue = !isRangeFullyFlagged(block, range, flag)
  return applyInlineFormat(content, blockId, range, { [flag]: nextValue })
}

export function clearFormat(
  content: DocContent,
  blockId: string,
  range: { start: number; end: number } | null,
): DocContent {
  const idx = content.blocks.findIndex((b) => b.id === blockId)
  if (idx === -1) return content
  const target = content.blocks[idx]!
  if (!isTextEditableKind(target.kind)) return content

  if (range && range.end > range.start) {
    const formatted = applyInlineStyleToRuns(target, range.start, range.end, {
      bold: undefined,
      italic: undefined,
      underline: undefined,
      fontSize: undefined,
      fontFamily: undefined,
      color: undefined,
    })
    const nextBlocks = content.blocks.slice()
    nextBlocks[idx] = formatted
    return { ...content, blocks: nextBlocks }
  }

  const nextBlock: Block = {
    id: target.id,
    kind: target.kind === 'paragraph' ? 'paragraph' : target.kind,
    text: target.text,
  }
  if (target.sourceIndex !== undefined) nextBlock.sourceIndex = target.sourceIndex
  const nextBlocks = content.blocks.slice()
  nextBlocks[idx] = nextBlock
  return { ...content, blocks: nextBlocks }
}

export function splitBlockAtRange(
  content: DocContent,
  blockId: string,
  start: number,
  end: number,
): { content: DocContent; nextBlockId: string; nextOffset: number } {
  const idx = content.blocks.findIndex((b) => b.id === blockId)
  if (idx === -1) {
    return { content, nextBlockId: blockId, nextOffset: 0 }
  }
  const target = content.blocks[idx]!
  const s = Math.max(0, Math.min(target.text.length, Math.min(start, end)))
  const e = Math.max(s, Math.min(target.text.length, Math.max(start, end)))

  const leftText = target.text.slice(0, s)
  const rightText = target.text.slice(e)
  const leftRuns = sliceRuns(target.runs, target.text, 0, s)
  const rightRuns = sliceRuns(target.runs, target.text, e, target.text.length)

  const updatedLeft: Block = {
    ...target,
    text: leftText,
  }
  if (leftRuns) updatedLeft.runs = leftRuns
  else delete updatedLeft.runs

  const nextBlockId = createBlockId('p')
  const inheritAsParagraph = target.kind !== 'paragraph'
  const createdRight: Block = inheritAsParagraph
    ? {
        id: nextBlockId,
        kind: 'paragraph',
        text: rightText,
        ...(target.align ? { align: target.align } : {}),
      }
    : {
        ...target,
        id: nextBlockId,
        kind: 'paragraph',
        text: rightText,
      }
  delete createdRight.sourceIndex
  if (rightRuns) createdRight.runs = rightRuns
  else delete createdRight.runs

  const migrateAnchor = <T extends Anchor>(item: T): T => {
    if (item.blockId !== blockId) return item
    if (item.end <= s) return item
    if (item.start >= e) {
      return {
        ...item,
        blockId: nextBlockId,
        start: item.start - e,
        end: item.end - e,
      }
    }
    return {
      ...item,
      start: Math.min(item.start, leftText.length),
      end: Math.min(item.end, leftText.length),
    }
  }

  const nextBlocks = content.blocks.slice()
  nextBlocks.splice(idx, 1, updatedLeft, createdRight)

  return {
    content: {
      ...content,
      blocks: nextBlocks,
      comments: content.comments.map(migrateAnchor),
      suggestions: content.suggestions.map(migrateAnchor),
    },
    nextBlockId,
    nextOffset: 0,
  }
}

export function mergeBlockWithPrevious(
  content: DocContent,
  blockId: string,
): { content: DocContent; focusBlockId: string; focusOffset: number } | null {
  const idx = content.blocks.findIndex((b) => b.id === blockId)
  if (idx <= 0) return null

  const current = content.blocks[idx]!
  const prev = content.blocks[idx - 1]!

  if (prev.kind === 'pageBreak') {
    const nextBlocks = content.blocks.slice()
    nextBlocks.splice(idx - 1, 1)
    return {
      content: { ...content, blocks: nextBlocks },
      focusBlockId: current.id,
      focusOffset: 0,
    }
  }

  if (!isTextEditableKind(prev.kind) || !isTextEditableKind(current.kind)) {
    return null
  }

  const joinOffset = prev.text.length
  const mergedText = prev.text + current.text
  const mergedRuns = concatRuns(prev.text, prev.runs, current.text, current.runs)

  const mergedBlock: Block = {
    ...prev,
    text: mergedText,
  }
  if (mergedRuns) mergedBlock.runs = mergedRuns
  else delete mergedBlock.runs

  const shiftOntoPrev = <T extends Anchor>(item: T): T => {
    if (item.blockId !== current.id) return item
    return {
      ...item,
      blockId: prev.id,
      start: item.start + joinOffset,
      end: item.end + joinOffset,
    }
  }

  const nextBlocks = content.blocks.slice()
  nextBlocks.splice(idx - 1, 2, mergedBlock)

  return {
    content: {
      ...content,
      blocks: nextBlocks,
      comments: content.comments.map(shiftOntoPrev),
      suggestions: content.suggestions.map(shiftOntoPrev),
    },
    focusBlockId: prev.id,
    focusOffset: joinOffset,
  }
}

export function pasteTextAtRange(
  content: DocContent,
  blockId: string,
  start: number,
  end: number,
  rawPastedText: string,
): { content: DocContent; focusBlockId: string; focusOffset: number } {
  const normalized = rawPastedText.replace(/\r\n?/g, '\n')
  const idx = content.blocks.findIndex((b) => b.id === blockId)
  if (idx === -1 || !normalized) {
    return { content, focusBlockId: blockId, focusOffset: start }
  }

  const target = content.blocks[idx]!
  const s = Math.max(0, Math.min(target.text.length, Math.min(start, end)))
  const e = Math.max(s, Math.min(target.text.length, Math.max(start, end)))

  const lines = normalized.split('\n')
  if (lines.length === 1) {
    const inserted = lines[0]!
    const nextText = target.text.slice(0, s) + inserted + target.text.slice(e)
    return {
      content: updateBlockText(content, blockId, nextText),
      focusBlockId: blockId,
      focusOffset: s + inserted.length,
    }
  }

  const firstLine = lines[0]!
  const lastLine = lines[lines.length - 1]!
  const middleLines = lines.slice(1, -1)

  const leftOrigRuns = sliceRuns(target.runs, target.text, 0, s)
  const rightOrigRuns = sliceRuns(target.runs, target.text, e, target.text.length)

  const firstBlockText = target.text.slice(0, s) + firstLine
  const firstBlockRuns = applyTextEditToRuns(target.text.slice(0, s), leftOrigRuns, firstBlockText)

  const updatedFirst: Block = {
    ...target,
    text: firstBlockText,
  }
  if (firstBlockRuns) updatedFirst.runs = firstBlockRuns
  else delete updatedFirst.runs

  const createdMiddle: Block[] = middleLines.map((lineText) => ({
    id: createBlockId('p'),
    kind: 'paragraph',
    text: lineText,
    ...(target.align ? { align: target.align } : {}),
    ...(target.lineHeight ? { lineHeight: target.lineHeight } : {}),
  }))

  const lastBlockId = createBlockId('p')
  const rightSuffixText = target.text.slice(e)
  const lastBlockText = lastLine + rightSuffixText
  const lastBlockRuns = concatRuns(lastLine, undefined, rightSuffixText, rightOrigRuns)

  const createdLast: Block = {
    id: lastBlockId,
    kind: 'paragraph',
    text: lastBlockText,
    ...(target.align ? { align: target.align } : {}),
    ...(target.lineHeight ? { lineHeight: target.lineHeight } : {}),
  }
  if (lastBlockRuns) createdLast.runs = lastBlockRuns

  const migrateAnchor = <T extends Anchor>(item: T): T => {
    if (item.blockId !== blockId) return item
    if (item.end <= s) return item
    if (item.start >= e) {
      return {
        ...item,
        blockId: lastBlockId,
        start: item.start - e + lastLine.length,
        end: item.end - e + lastLine.length,
      }
    }
    return {
      ...item,
      start: Math.min(item.start, firstBlockText.length),
      end: Math.min(item.end, firstBlockText.length),
    }
  }

  const nextBlocks = content.blocks.slice()
  nextBlocks.splice(idx, 1, updatedFirst, ...createdMiddle, createdLast)

  return {
    content: {
      ...content,
      blocks: nextBlocks,
      comments: content.comments.map(migrateAnchor),
      suggestions: content.suggestions.map(migrateAnchor),
    },
    focusBlockId: lastBlockId,
    focusOffset: lastLine.length,
  }
}

export function insertBlockAfter(
  content: DocContent,
  afterBlockId: string | null,
  newBlock: Block,
): { content: DocContent; insertedBlockId: string } {
  const nextBlocks = content.blocks.slice()
  const idx = afterBlockId ? nextBlocks.findIndex((b) => b.id === afterBlockId) : -1
  if (idx === -1) {
    nextBlocks.push(newBlock)
  } else {
    nextBlocks.splice(idx + 1, 0, newBlock)
  }
  return {
    content: { ...content, blocks: nextBlocks },
    insertedBlockId: newBlock.id,
  }
}

export function removeBlock(
  content: DocContent,
  blockId: string,
): { content: DocContent; focusBlockId: string | null } {
  const idx = content.blocks.findIndex((b) => b.id === blockId)
  if (idx === -1) return { content, focusBlockId: null }

  const nextBlocks = content.blocks.filter((b) => b.id !== blockId)
  let focusBlockId: string | null = null

  if (nextBlocks.length === 0) {
    const fallback: Block = { id: createBlockId('p'), kind: 'paragraph', text: '' }
    nextBlocks.push(fallback)
    focusBlockId = fallback.id
  } else {
    const neighbor = nextBlocks[Math.min(idx, nextBlocks.length - 1)]
    focusBlockId = neighbor?.id ?? null
  }

  return {
    content: {
      ...content,
      blocks: nextBlocks,
      comments: content.comments.filter((c) => c.blockId !== blockId),
      suggestions: content.suggestions.filter((s) => s.blockId !== blockId),
    },
    focusBlockId,
  }
}

export function updateTableCell(
  content: DocContent,
  blockId: string,
  row: number,
  col: number,
  value: string,
): DocContent {
  const idx = content.blocks.findIndex((b) => b.id === blockId)
  if (idx === -1) return content
  const target = content.blocks[idx]!
  if (target.kind !== 'table') return content

  const cells = cloneCells(target.cells)
  if (!cells[row] || col < 0 || col >= cells[row]!.length) return content
  if (cells[row]![col] === value) return content
  cells[row]![col] = value

  const nextBlocks = content.blocks.slice()
  nextBlocks[idx] = {
    ...target,
    cells,
    text: serializeTableText(cells),
  }
  return { ...content, blocks: nextBlocks }
}

export function insertTableRow(
  content: DocContent,
  blockId: string,
  afterRow: number,
): DocContent {
  const idx = content.blocks.findIndex((b) => b.id === blockId)
  if (idx === -1) return content
  const target = content.blocks[idx]!
  if (target.kind !== 'table') return content

  const cells = cloneCells(target.cells)
  const colCount = Math.max(1, cells[0]?.length ?? 3)
  const insertAt = Math.max(0, Math.min(cells.length, afterRow + 1))
  cells.splice(insertAt, 0, Array.from({ length: colCount }, () => ''))

  const nextBlocks = content.blocks.slice()
  nextBlocks[idx] = { ...target, cells, text: serializeTableText(cells) }
  return { ...content, blocks: nextBlocks }
}

export function removeTableRow(content: DocContent, blockId: string, row: number): DocContent {
  const idx = content.blocks.findIndex((b) => b.id === blockId)
  if (idx === -1) return content
  const target = content.blocks[idx]!
  if (target.kind !== 'table') return content

  const cells = cloneCells(target.cells)
  if (cells.length <= 1) return content
  const removeAt = Math.max(0, Math.min(cells.length - 1, row))
  cells.splice(removeAt, 1)

  const nextBlocks = content.blocks.slice()
  nextBlocks[idx] = { ...target, cells, text: serializeTableText(cells) }
  return { ...content, blocks: nextBlocks }
}

export function insertTableColumn(
  content: DocContent,
  blockId: string,
  afterCol: number,
): DocContent {
  const idx = content.blocks.findIndex((b) => b.id === blockId)
  if (idx === -1) return content
  const target = content.blocks[idx]!
  if (target.kind !== 'table') return content

  const cells = cloneCells(target.cells)
  const colCount = Math.max(1, cells[0]?.length ?? 1)
  const insertAt = Math.max(0, Math.min(colCount, afterCol + 1))
  for (const row of cells) {
    row.splice(insertAt, 0, '')
  }

  const nextBlocks = content.blocks.slice()
  nextBlocks[idx] = { ...target, cells, text: serializeTableText(cells) }
  return { ...content, blocks: nextBlocks }
}

export function removeTableColumn(content: DocContent, blockId: string, col: number): DocContent {
  const idx = content.blocks.findIndex((b) => b.id === blockId)
  if (idx === -1) return content
  const target = content.blocks[idx]!
  if (target.kind !== 'table') return content

  const cells = cloneCells(target.cells)
  const colCount = cells[0]?.length ?? 0
  if (colCount <= 1) return content
  const removeAt = Math.max(0, Math.min(colCount - 1, col))
  for (const row of cells) {
    row.splice(removeAt, 1)
  }

  const nextBlocks = content.blocks.slice()
  nextBlocks[idx] = { ...target, cells, text: serializeTableText(cells) }
  return { ...content, blocks: nextBlocks }
}

export function acceptSuggestion(content: DocContent, suggestionId: string): DocContent {
  const sugIdx = content.suggestions.findIndex((s) => s.id === suggestionId)
  if (sugIdx === -1) return content
  const suggestion = content.suggestions[sugIdx]!
  if (suggestion.status !== 'pending') return content

  const blkIdx = content.blocks.findIndex((b) => b.id === suggestion.blockId)
  if (blkIdx === -1) return content
  const block = content.blocks[blkIdx]!

  const resolved = resolveAnchorRange(block.text, suggestion)
  const replacement = suggestion.replacement ?? ''
  const nextText =
    block.text.slice(0, resolved.start) + replacement + block.text.slice(resolved.end)

  const nextRuns = applyTextEditToRuns(block.text, block.runs, nextText)
  const nextBlock: Block = { ...block, text: nextText }
  if (nextRuns) nextBlock.runs = nextRuns
  else delete nextBlock.runs

  const nextBlocks = content.blocks.slice()
  nextBlocks[blkIdx] = nextBlock

  const shiftedComments = shiftAnchorsForTextEdit(
    content.comments,
    block.id,
    block.text,
    nextText,
  )

  const otherSuggestions = content.suggestions.map((s) =>
    s.id === suggestionId
      ? {
          ...s,
          status: 'accepted' as const,
          start: resolved.start,
          end: resolved.start + replacement.length,
        }
      : s,
  )
  const shiftedSuggestions = shiftAnchorsForTextEdit(
    otherSuggestions,
    block.id,
    block.text,
    nextText,
  ).map((s) =>
    s.id === suggestionId
      ? {
          ...s,
          status: 'accepted' as const,
          start: resolved.start,
          end: resolved.start + replacement.length,
        }
      : s,
  )

  return {
    ...content,
    blocks: nextBlocks,
    comments: shiftedComments,
    suggestions: shiftedSuggestions,
  }
}

export function rejectSuggestion(content: DocContent, suggestionId: string): DocContent {
  const sugIdx = content.suggestions.findIndex((s) => s.id === suggestionId)
  if (sugIdx === -1) return content
  const target = content.suggestions[sugIdx]!
  if (target.status === 'rejected') return content

  const nextSuggestions = content.suggestions.slice()
  nextSuggestions[sugIdx] = { ...target, status: 'rejected' }
  return { ...content, suggestions: nextSuggestions }
}

export interface SearchMatch {
  blockId: string
  start: number
  end: number
  quote: string
  tableCell?: { row: number; col: number }
}

export function findMatchesInDoc(
  content: DocContent,
  query: string,
  caseSensitive = false,
): SearchMatch[] {
  if (!query) return []
  const needle = caseSensitive ? query : query.toLowerCase()
  const matches: SearchMatch[] = []

  for (const block of content.blocks) {
    if (isTextEditableKind(block.kind)) {
      const haystack = caseSensitive ? block.text : block.text.toLowerCase()
      let from = 0
      while (from <= haystack.length - needle.length) {
        const found = haystack.indexOf(needle, from)
        if (found === -1) break
        matches.push({
          blockId: block.id,
          start: found,
          end: found + query.length,
          quote: block.text.slice(found, found + query.length),
        })
        from = found + Math.max(1, needle.length)
      }
    } else if (block.kind === 'table' && block.cells) {
      let tableOffset = 0
      for (let r = 0; r < block.cells.length; r += 1) {
        const row = block.cells[r]!
        for (let c = 0; c < row.length; c += 1) {
          const cellText = row[c] ?? ''
          const haystack = caseSensitive ? cellText : cellText.toLowerCase()
          let from = 0
          while (from <= haystack.length - needle.length) {
            const found = haystack.indexOf(needle, from)
            if (found === -1) break
            matches.push({
              blockId: block.id,
              start: tableOffset + found,
              end: tableOffset + found + query.length,
              quote: cellText.slice(found, found + query.length),
              tableCell: { row: r, col: c },
            })
            from = found + Math.max(1, needle.length)
          }
          tableOffset += cellText.length + 1
        }
      }
    }
  }
  return matches
}

export function replaceSingleMatch(
  content: DocContent,
  match: SearchMatch,
  replacement: string,
): DocContent {
  const block = content.blocks.find((b) => b.id === match.blockId)
  if (!block) return content

  if (match.tableCell && block.kind === 'table' && block.cells) {
    const { row, col } = match.tableCell
    const cellText = block.cells[row]?.[col]
    if (cellText === undefined) return content
    const idx = cellText.indexOf(match.quote)
    if (idx === -1) return content
    const nextCell = cellText.slice(0, idx) + replacement + cellText.slice(idx + match.quote.length)
    return updateTableCell(content, block.id, row, col, nextCell)
  }

  const nextText =
    block.text.slice(0, match.start) + replacement + block.text.slice(match.end)
  return updateBlockText(content, block.id, nextText)
}

export function replaceAllMatches(
  content: DocContent,
  query: string,
  replacement: string,
  caseSensitive = false,
): { content: DocContent; count: number } {
  const allMatches = findMatchesInDoc(content, query, caseSensitive)
  if (allMatches.length === 0) return { content, count: 0 }

  let working = content
  // Replace in reverse order within each block so earlier character offsets remain valid
  for (let i = allMatches.length - 1; i >= 0; i -= 1) {
    working = replaceSingleMatch(working, allMatches[i]!, replacement)
  }
  return { content: working, count: allMatches.length }
}
