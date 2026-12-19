import type { Anchor, Block, DocComment, Suggestion, TextRun } from '../types'

export type InlineStyleKey = 'bold' | 'italic' | 'underline' | 'fontSize' | 'fontFamily' | 'color'

export interface RenderSegment {
  key: string
  start: number
  end: number
  text: string
  bold?: boolean
  italic?: boolean
  underline?: boolean
  fontSize?: number
  fontFamily?: string
  color?: string
  commentIds: string[]
  suggestionIds: string[]
  afterSuggestionIds: string[]
  searchState: 'none' | 'match' | 'active'
  flashed: boolean
}

export function hasSameRunStyle(a: Omit<TextRun, 'text'>, b: Omit<TextRun, 'text'>): boolean {
  return (
    a.bold === b.bold &&
    a.italic === b.italic &&
    a.underline === b.underline &&
    (a.fontSize ?? undefined) === (b.fontSize ?? undefined) &&
    (a.fontFamily || undefined) === (b.fontFamily || undefined) &&
    (a.color || undefined) === (b.color || undefined)
  )
}

export function hasAnyRunStyle(run: Omit<TextRun, 'text'>): boolean {
  return Boolean(
    run.bold !== undefined ||
      run.italic !== undefined ||
      run.underline !== undefined ||
      run.fontSize !== undefined ||
      (run.fontFamily && run.fontFamily.length > 0) ||
      (run.color && run.color.length > 0),
  )
}

export function cleanRunStyle(style: Omit<TextRun, 'text'>): Omit<TextRun, 'text'> {
  const cleaned: Omit<TextRun, 'text'> = {}
  if (style.bold !== undefined) cleaned.bold = style.bold
  if (style.italic !== undefined) cleaned.italic = style.italic
  if (style.underline !== undefined) cleaned.underline = style.underline
  if (style.fontSize !== undefined) cleaned.fontSize = style.fontSize
  if (style.fontFamily) cleaned.fontFamily = style.fontFamily
  if (style.color) cleaned.color = style.color
  return cleaned
}

/**
 * Guarantees `runs` concatenate strictly to `text`, merges adjacent runs with identical styles,
 * and returns `undefined` when there are no inline style overrides.
 */
export function normalizeRuns(text: string, runs?: TextRun[]): TextRun[] | undefined {
  if (!text) return undefined
  if (!runs || runs.length === 0) return undefined

  const joined = runs.map((r) => r.text).join('')
  let working: TextRun[]
  if (joined === text) {
    working = runs.filter((r) => r.text.length > 0).map((r) => ({ ...cleanRunStyle(r), text: r.text }))
  } else {
    working = alignRunsToText(text, runs)
  }

  const merged: TextRun[] = []
  for (const run of working) {
    if (!run.text) continue
    const prev = merged[merged.length - 1]
    if (prev && hasSameRunStyle(prev, run)) {
      prev.text += run.text
    } else {
      merged.push({ ...cleanRunStyle(run), text: run.text })
    }
  }

  if (merged.length === 0) return undefined
  if (merged.length === 1 && !hasAnyRunStyle(merged[0]!)) return undefined
  return merged
}

function alignRunsToText(text: string, runs: TextRun[]): TextRun[] {
  const result: TextRun[] = []
  let offset = 0
  for (let i = 0; i < runs.length && offset < text.length; i += 1) {
    const run = runs[i]!
    const take = i === runs.length - 1 ? text.length - offset : Math.min(run.text.length, text.length - offset)
    if (take > 0) {
      result.push({ ...cleanRunStyle(run), text: text.slice(offset, offset + take) })
      offset += take
    }
  }
  if (offset < text.length) {
    const fallback = runs[runs.length - 1]
    result.push({ ...(fallback ? cleanRunStyle(fallback) : {}), text: text.slice(offset) })
  }
  return result
}

export function getEffectiveRuns(block: Block): TextRun[] {
  if (!block.text) return []
  const normalized = normalizeRuns(block.text, block.runs)
  return normalized ?? [{ text: block.text }]
}

export function splitRunsAtOffsets(runs: TextRun[], offsets: Iterable<number>): TextRun[] {
  const sorted = [...new Set([...offsets].filter((n) => Number.isFinite(n) && n > 0))].sort((a, b) => a - b)
  if (sorted.length === 0) return runs.map((r) => ({ ...r }))

  const output: TextRun[] = []
  let globalPos = 0
  let splitIdx = 0

  for (const run of runs) {
    let localStart = 0
    const runEnd = globalPos + run.text.length
    while (splitIdx < sorted.length && sorted[splitIdx]! < runEnd) {
      const cut = sorted[splitIdx]!
      if (cut > globalPos + localStart) {
        const localEnd = cut - globalPos
        output.push({ ...cleanRunStyle(run), text: run.text.slice(localStart, localEnd) })
        localStart = localEnd
      }
      splitIdx += 1
    }
    if (localStart < run.text.length) {
      output.push({ ...cleanRunStyle(run), text: run.text.slice(localStart) })
    }
    globalPos = runEnd
  }
  return output
}

export function sliceRuns(
  runs: TextRun[] | undefined,
  fullText: string,
  start: number,
  end: number,
): TextRun[] | undefined {
  const clampedStart = Math.max(0, Math.min(fullText.length, start))
  const clampedEnd = Math.max(clampedStart, Math.min(fullText.length, end))
  const slicedText = fullText.slice(clampedStart, clampedEnd)
  if (!slicedText) return undefined
  const baseRuns = normalizeRuns(fullText, runs)
  if (!baseRuns) return undefined

  const pieces = splitRunsAtOffsets(baseRuns, [clampedStart, clampedEnd])
  const picked: TextRun[] = []
  let pos = 0
  for (const piece of pieces) {
    const nextPos = pos + piece.text.length
    if (pos >= clampedStart && nextPos <= clampedEnd) {
      picked.push(piece)
    }
    pos = nextPos
  }
  return normalizeRuns(slicedText, picked)
}

export function concatRuns(
  leftText: string,
  leftRuns: TextRun[] | undefined,
  rightText: string,
  rightRuns: TextRun[] | undefined,
): TextRun[] | undefined {
  const combinedText = leftText + rightText
  if (!combinedText) return undefined
  const normLeft = normalizeRuns(leftText, leftRuns)
  const normRight = normalizeRuns(rightText, rightRuns)
  if (!normLeft && !normRight) return undefined

  const leftList: TextRun[] = normLeft ?? (leftText ? [{ text: leftText }] : [])
  const rightList: TextRun[] = normRight ?? (rightText ? [{ text: rightText }] : [])
  return normalizeRuns(combinedText, [...leftList, ...rightList])
}

/**
 * Preserves inline run formatting when plain text inside a block changes (typing, deletion, replacement).
 */
export function applyTextEditToRuns(
  oldText: string,
  oldRuns: TextRun[] | undefined,
  newText: string,
): TextRun[] | undefined {
  if (!newText) return undefined
  const baseRuns = normalizeRuns(oldText, oldRuns)
  if (!baseRuns) return undefined
  if (oldText === newText) return baseRuns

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
  const insertedText = newText.slice(prefixLen, newText.length - suffixLen)

  const leftRuns = sliceRuns(baseRuns, oldText, 0, prefixLen)
  const rightRuns = sliceRuns(baseRuns, oldText, oldEditEnd, oldText.length)

  // Inherit style from the character immediately preceding insertion, or the first replaced/following run
  let inheritedStyle: Omit<TextRun, 'text'> = {}
  const probeOffset = prefixLen > 0 ? prefixLen - 1 : 0
  let cursor = 0
  for (const run of baseRuns) {
    const end = cursor + run.text.length
    if (probeOffset >= cursor && probeOffset < end) {
      inheritedStyle = cleanRunStyle(run)
      break
    }
    cursor = end
  }

  const leftText = newText.slice(0, prefixLen)
  const rightText = newText.slice(newText.length - suffixLen)
  const midRuns: TextRun[] | undefined = insertedText
    ? [{ ...inheritedStyle, text: insertedText }]
    : undefined

  const leftPlusMid = concatRuns(leftText, leftRuns, insertedText, midRuns)
  return concatRuns(leftText + insertedText, leftPlusMid, rightText, rightRuns)
}

export function applyInlineStyleToRuns(
  block: Block,
  start: number,
  end: number,
  patch: Partial<Omit<TextRun, 'text'>>,
): Block {
  const s = Math.max(0, Math.min(block.text.length, Math.min(start, end)))
  const e = Math.max(s, Math.min(block.text.length, Math.max(start, end)))
  if (s === e || !block.text) {
    return { ...block }
  }

  const pieces = splitRunsAtOffsets(getEffectiveRuns(block), [s, e])
  let pos = 0
  const updated = pieces.map((piece) => {
    const nextPos = pos + piece.text.length
    const inRange = pos >= s && nextPos <= e
    pos = nextPos
    if (!inRange) return piece
    const nextRun: TextRun = { ...piece }
    if ('bold' in patch) {
      if (patch.bold === undefined) delete nextRun.bold
      else nextRun.bold = patch.bold
    }
    if ('italic' in patch) {
      if (patch.italic === undefined) delete nextRun.italic
      else nextRun.italic = patch.italic
    }
    if ('underline' in patch) {
      if (patch.underline === undefined) delete nextRun.underline
      else nextRun.underline = patch.underline
    }
    if ('fontSize' in patch) {
      if (patch.fontSize === undefined) delete nextRun.fontSize
      else nextRun.fontSize = patch.fontSize
    }
    if ('fontFamily' in patch) {
      if (!patch.fontFamily) delete nextRun.fontFamily
      else nextRun.fontFamily = patch.fontFamily
    }
    if ('color' in patch) {
      if (!patch.color) delete nextRun.color
      else nextRun.color = patch.color
    }
    return nextRun
  })

  return {
    ...block,
    runs: normalizeRuns(block.text, updated),
  }
}

export function isRangeFullyFlagged(
  block: Block,
  range: { start: number; end: number } | null,
  flag: 'bold' | 'italic' | 'underline',
): boolean {
  if (!range || range.end <= range.start || !block.text) {
    return Boolean(block[flag])
  }
  const s = Math.max(0, Math.min(block.text.length, range.start))
  const e = Math.max(s, Math.min(block.text.length, range.end))
  if (s === e) return Boolean(block[flag])

  const pieces = splitRunsAtOffsets(getEffectiveRuns(block), [s, e])
  let pos = 0
  let checked = 0
  for (const piece of pieces) {
    const nextPos = pos + piece.text.length
    if (pos >= s && nextPos <= e) {
      checked += 1
      const effective = piece[flag] ?? Boolean(block[flag])
      if (!effective) return false
    }
    pos = nextPos
  }
  return checked > 0
}

export function resolveAnchorRange(
  text: string,
  anchor: Pick<Anchor, 'start' | 'end' | 'quote'>,
): { start: number; end: number; matched: boolean } {
  const len = text.length
  const clampedStart = Math.max(0, Math.min(len, anchor.start))
  const clampedEnd = Math.max(clampedStart, Math.min(len, anchor.end))

  if (anchor.quote) {
    if (text.slice(clampedStart, clampedEnd) === anchor.quote) {
      return { start: clampedStart, end: clampedEnd, matched: true }
    }
    // Search nearest exact quote match to original anchor.start
    let bestStart = -1
    let bestDistance = Number.POSITIVE_INFINITY
    let searchFrom = 0
    while (searchFrom <= len - anchor.quote.length) {
      const idx = text.indexOf(anchor.quote, searchFrom)
      if (idx === -1) break
      const dist = Math.abs(idx - clampedStart)
      if (dist < bestDistance) {
        bestDistance = dist
        bestStart = idx
      }
      searchFrom = idx + 1
    }
    if (bestStart !== -1) {
      return { start: bestStart, end: bestStart + anchor.quote.length, matched: true }
    }
  }

  return {
    start: clampedStart,
    end: clampedEnd,
    matched: !anchor.quote || text.slice(clampedStart, clampedEnd) === anchor.quote,
  }
}

export interface BuildSegmentsInput {
  block: Block
  comments: DocComment[]
  suggestions: Suggestion[]
  showRevisions: boolean
  searchRanges?: ReadonlyArray<{ start: number; end: number; active: boolean }>
  flashRange?: { start: number; end: number } | null
}

export function buildRenderSegments(input: BuildSegmentsInput): RenderSegment[] {
  const { block, comments, suggestions, showRevisions, searchRanges = [], flashRange = null } = input
  const text = block.text ?? ''
  const len = text.length

  const activeComments = comments
    .filter((c) => c.blockId === block.id && !c.resolved)
    .map((c) => ({ id: c.id, ...resolveAnchorRange(text, c) }))
    .filter((c) => c.end > c.start)

  const pendingSuggestions = showRevisions
    ? suggestions
        .filter((s) => s.blockId === block.id && s.status === 'pending')
        .map((s) => ({ id: s.id, ...resolveAnchorRange(text, s) }))
    : []

  if (len === 0) {
    const pointSuggestions = pendingSuggestions.map((s) => s.id)
    if (pointSuggestions.length === 0) return []
    return [
      {
        key: `${block.id}-0-0`,
        start: 0,
        end: 0,
        text: '',
        commentIds: [],
        suggestionIds: [],
        afterSuggestionIds: pointSuggestions,
        searchState: 'none',
        flashed: Boolean(flashRange),
      },
    ]
  }

  const runs = getEffectiveRuns(block)
  const boundaries = new Set<number>([0, len])

  let runCursor = 0
  for (const run of runs) {
    runCursor += run.text.length
    boundaries.add(Math.min(len, runCursor))
  }
  for (const c of activeComments) {
    boundaries.add(c.start)
    boundaries.add(c.end)
  }
  for (const s of pendingSuggestions) {
    boundaries.add(s.start)
    boundaries.add(s.end)
  }
  for (const sr of searchRanges) {
    boundaries.add(Math.max(0, Math.min(len, sr.start)))
    boundaries.add(Math.max(0, Math.min(len, sr.end)))
  }
  if (flashRange) {
    boundaries.add(Math.max(0, Math.min(len, flashRange.start)))
    boundaries.add(Math.max(0, Math.min(len, flashRange.end)))
  }

  const sortedBounds = [...boundaries].sort((a, b) => a - b)
  const segments: RenderSegment[] = []

  // Point suggestions at index 0 before any text
  const leadingZeroSuggestions = pendingSuggestions
    .filter((s) => s.start === 0 && s.end === 0)
    .map((s) => s.id)
  if (leadingZeroSuggestions.length > 0) {
    segments.push({
      key: `${block.id}-lead-0`,
      start: 0,
      end: 0,
      text: '',
      commentIds: [],
      suggestionIds: [],
      afterSuggestionIds: leadingZeroSuggestions,
      searchState: 'none',
      flashed: false,
    })
  }

  let runIdx = 0
  let runStart = 0
  for (let i = 0; i < sortedBounds.length - 1; i += 1) {
    const segStart = sortedBounds[i]!
    const segEnd = sortedBounds[i + 1]!
    if (segEnd <= segStart) continue

    while (runIdx < runs.length && runStart + runs[runIdx]!.text.length <= segStart) {
      runStart += runs[runIdx]!.text.length
      runIdx += 1
    }
    const run = runs[runIdx] ?? { text: '' }

    const commentIds = activeComments
      .filter((c) => c.start <= segStart && c.end >= segEnd)
      .map((c) => c.id)

    const suggestionIds = pendingSuggestions
      .filter((s) => s.end > s.start && s.start <= segStart && s.end >= segEnd)
      .map((s) => s.id)

    const afterSuggestionIds = pendingSuggestions
      .filter((s) => s.end === segEnd && (s.end > s.start || segEnd > 0))
      .map((s) => s.id)

    let searchState: 'none' | 'match' | 'active' = 'none'
    for (const sr of searchRanges) {
      if (sr.start <= segStart && sr.end >= segEnd && sr.end > sr.start) {
        searchState = sr.active ? 'active' : searchState === 'active' ? 'active' : 'match'
      }
    }

    const flashed = Boolean(
      flashRange &&
        ((flashRange.end > flashRange.start && flashRange.start <= segStart && flashRange.end >= segEnd) ||
          (flashRange.end === flashRange.start && segStart === flashRange.start)),
    )

    segments.push({
      key: `${block.id}-${segStart}-${segEnd}`,
      start: segStart,
      end: segEnd,
      text: text.slice(segStart, segEnd),
      ...cleanRunStyle(run),
      commentIds,
      suggestionIds,
      afterSuggestionIds,
      searchState,
      flashed,
    })
  }

  return segments
}

export interface SyncDomOptions {
  readOnly: boolean
  activeIssueId?: string | null
  onIssueClick?: (id: string) => void
  onAcceptSuggestion?: (id: string) => void
  onRejectSuggestion?: (id: string) => void
}

/**
 * Safe, structured DOM renderer for contenteditable blocks without v-html or innerHTML.
 * All text is inserted exclusively via document.createTextNode; non-document UI badges
 * carry `data-non-text="true"` and `contenteditable="false"` so they never leak into document text.
 */
export function syncEditableDom(
  container: HTMLElement,
  segments: RenderSegment[],
  suggestionsById: ReadonlyMap<string, Suggestion>,
  options: SyncDomOptions,
): void {
  const fragment = document.createDocumentFragment()

  for (const seg of segments) {
    if (seg.text.length > 0) {
      const span = document.createElement('span')
      span.className = 'doc-run'
      span.dataset.start = String(seg.start)
      span.dataset.end = String(seg.end)

      const decorations: string[] = []
      if (seg.bold) span.style.fontWeight = '700'
      else if (seg.bold === false) span.style.fontWeight = '400'
      if (seg.italic) span.style.fontStyle = 'italic'
      if (seg.underline) decorations.push('underline')
      if (seg.fontSize) span.style.fontSize = `${seg.fontSize}px`
      if (seg.fontFamily) span.style.fontFamily = seg.fontFamily
      if (seg.color) span.style.color = seg.color

      if (seg.suggestionIds.length > 0) {
        span.classList.add('doc-run--deletion')
        decorations.push('line-through')
        const primaryId = seg.suggestionIds[0]!
        span.dataset.suggestionId = primaryId
        if (options.activeIssueId && seg.suggestionIds.includes(options.activeIssueId)) {
          span.classList.add('is-active-issue')
        }
        span.addEventListener('click', (event) => {
          event.stopPropagation()
          options.onIssueClick?.(primaryId)
        })
      }

      if (decorations.length > 0) {
        span.style.textDecoration = decorations.join(' ')
      }

      if (seg.commentIds.length > 0) {
        span.classList.add('doc-run--comment')
        const primaryCommentId = seg.commentIds[0]!
        span.dataset.commentId = primaryCommentId
        if (options.activeIssueId && seg.commentIds.includes(options.activeIssueId)) {
          span.classList.add('is-active-issue')
        }
        span.addEventListener('click', () => {
          options.onIssueClick?.(primaryCommentId)
        })
      }

      if (seg.searchState === 'match') {
        span.classList.add('doc-run--search')
      } else if (seg.searchState === 'active') {
        span.classList.add('doc-run--search-active')
      }

      if (seg.flashed) {
        span.classList.add('doc-run--flashed')
      }

      span.appendChild(document.createTextNode(seg.text))
      fragment.appendChild(span)
    }

    for (const sugId of seg.afterSuggestionIds) {
      const suggestion = suggestionsById.get(sugId)
      if (!suggestion) continue
      fragment.appendChild(createSuggestionChipNode(suggestion, options))
    }
  }

  container.replaceChildren(fragment)
}

function createSuggestionChipNode(suggestion: Suggestion, options: SyncDomOptions): HTMLElement {
  const chip = document.createElement('span')
  chip.className = 'doc-revision-chip'
  if (suggestion.level) {
    chip.classList.add(`doc-revision-chip--${suggestion.level}`)
  }
  if (options.activeIssueId === suggestion.id) {
    chip.classList.add('is-active-issue')
  }
  chip.contentEditable = 'false'
  chip.dataset.nonText = 'true'
  chip.dataset.suggestionId = suggestion.id
  chip.setAttribute('role', 'button')
  chip.setAttribute('tabindex', '0')
  chip.title = suggestion.reason || suggestion.title || '修订建议'

  const ins = document.createElement('ins')
  ins.className = 'doc-revision-chip__replacement'
  ins.appendChild(
    document.createTextNode(suggestion.replacement ? suggestion.replacement : '（删除）'),
  )
  chip.appendChild(ins)

  chip.addEventListener('click', (event) => {
    event.stopPropagation()
    options.onIssueClick?.(suggestion.id)
  })

  if (!options.readOnly) {
    const actions = document.createElement('span')
    actions.className = 'doc-revision-chip__actions'

    const acceptBtn = document.createElement('button')
    acceptBtn.type = 'button'
    acceptBtn.className = 'doc-revision-chip__btn doc-revision-chip__btn--accept'
    acceptBtn.setAttribute('aria-label', '采纳修订')
    acceptBtn.title = '采纳修订'
    acceptBtn.appendChild(document.createTextNode('✓'))
    acceptBtn.addEventListener('mousedown', (event) => event.preventDefault())
    acceptBtn.addEventListener('click', (event) => {
      event.stopPropagation()
      options.onAcceptSuggestion?.(suggestion.id)
    })

    const rejectBtn = document.createElement('button')
    rejectBtn.type = 'button'
    rejectBtn.className = 'doc-revision-chip__btn doc-revision-chip__btn--reject'
    rejectBtn.setAttribute('aria-label', '拒绝修订')
    rejectBtn.title = '拒绝修订'
    rejectBtn.appendChild(document.createTextNode('✕'))
    rejectBtn.addEventListener('mousedown', (event) => event.preventDefault())
    rejectBtn.addEventListener('click', (event) => {
      event.stopPropagation()
      options.onRejectSuggestion?.(suggestion.id)
    })

    actions.appendChild(acceptBtn)
    actions.appendChild(rejectBtn)
    chip.appendChild(actions)
  }

  return chip
}

function isIgnoredSubtree(node: Node): boolean {
  return node instanceof HTMLElement && node.dataset.nonText === 'true'
}

export function readPlainTextFromDom(container: HTMLElement): string {
  const chunks: string[] = []

  const walk = (node: Node) => {
    if (isIgnoredSubtree(node)) return
    if (node.nodeType === Node.TEXT_NODE) {
      chunks.push((node.nodeValue ?? '').replace(/\u00a0/g, ' '))
      return
    }
    if (node instanceof HTMLBRElement) {
      // Browsers sometimes insert a trailing sentinel <br> inside an empty contenteditable
      if (node.nextSibling !== null) {
        chunks.push('\n')
      }
      return
    }
    for (let child = node.firstChild; child !== null; child = child.nextSibling) {
      walk(child)
    }
  }

  walk(container)
  return chunks.join('')
}

function computeDomPointOffset(container: HTMLElement, targetNode: Node, targetOffset: number): number | null {
  if (!container.contains(targetNode)) return null

  let count = 0
  let found = false

  const walk = (node: Node): void => {
    if (found) return
    if (isIgnoredSubtree(node)) {
      if (node === targetNode || node.contains(targetNode)) {
        found = true
      }
      return
    }

    if (node === targetNode) {
      if (node.nodeType === Node.TEXT_NODE) {
        count += Math.min(targetOffset, (node.nodeValue ?? '').length)
        found = true
        return
      }
      const children = node.childNodes
      const limit = Math.min(targetOffset, children.length)
      for (let i = 0; i < limit; i += 1) {
        accumulateAll(children[i]!)
      }
      found = true
      return
    }

    if (node.nodeType === Node.TEXT_NODE) {
      count += (node.nodeValue ?? '').length
      return
    }

    if (node instanceof HTMLBRElement) {
      if (node.nextSibling !== null) count += 1
      return
    }

    for (let child = node.firstChild; child !== null; child = child.nextSibling) {
      walk(child)
      if (found) return
    }
  }

  const accumulateAll = (node: Node): void => {
    if (isIgnoredSubtree(node)) return
    if (node.nodeType === Node.TEXT_NODE) {
      count += (node.nodeValue ?? '').length
      return
    }
    if (node instanceof HTMLBRElement) {
      if (node.nextSibling !== null) count += 1
      return
    }
    for (let child = node.firstChild; child !== null; child = child.nextSibling) {
      accumulateAll(child)
    }
  }

  walk(container)
  return found ? count : null
}

export function readSelectionOffsetsFromDom(
  container: HTMLElement,
): { start: number; end: number } | null {
  const selection = window.getSelection?.()
  if (!selection || selection.rangeCount === 0) return null
  const range = selection.getRangeAt(0)
  const start = computeDomPointOffset(container, range.startContainer, range.startOffset)
  const end = computeDomPointOffset(container, range.endContainer, range.endOffset)
  if (start === null || end === null) return null
  return start <= end ? { start, end } : { start: end, end: start }
}

export function restoreSelectionOffsetsInDom(
  container: HTMLElement,
  start: number,
  end: number,
): boolean {
  const selection = window.getSelection?.()
  if (!selection) return false

  const textNodes: Text[] = []
  const collect = (node: Node) => {
    if (isIgnoredSubtree(node)) return
    if (node.nodeType === Node.TEXT_NODE) {
      textNodes.push(node as Text)
      return
    }
    for (let child = node.firstChild; child !== null; child = child.nextSibling) {
      collect(child)
    }
  }
  collect(container)

  const range = document.createRange()
  if (textNodes.length === 0) {
    range.selectNodeContents(container)
    range.collapse(true)
    selection.removeAllRanges()
    selection.addRange(range)
    return true
  }

  const resolvePoint = (offset: number): { node: Text; localOffset: number } => {
    const clamped = Math.max(0, offset)
    let acc = 0
    for (let i = 0; i < textNodes.length; i += 1) {
      const tNode = textNodes[i]!
      const len = tNode.data.length
      if (clamped <= acc + len || i === textNodes.length - 1) {
        return { node: tNode, localOffset: Math.min(len, Math.max(0, clamped - acc)) }
      }
      acc += len
    }
    const last = textNodes[textNodes.length - 1]!
    return { node: last, localOffset: last.data.length }
  }

  const sPt = resolvePoint(Math.min(start, end))
  const ePt = resolvePoint(Math.max(start, end))
  range.setStart(sPt.node, sPt.localOffset)
  range.setEnd(ePt.node, ePt.localOffset)
  selection.removeAllRanges()
  selection.addRange(range)
  return true
}
