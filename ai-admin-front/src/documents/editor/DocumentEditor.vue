<script setup lang="ts">
import {
  computed,
  nextTick,
  onBeforeUnmount,
  onMounted,
  ref,
  shallowRef,
  watch,
} from 'vue'
import type { Anchor, Block, BlockKind, DocContent, LayoutInfo } from '../types'
import {
  A4_MARGIN_TOP,
  A4_MARGIN_X,
  A4_PAGE_HEIGHT,
  A4_PAGE_WIDTH,
  DEFAULT_PAGE_METRICS,
  defaultFontSizeForKind,
  defaultLineHeightForKind,
} from './constants'
import EditableTextBlock from './EditableTextBlock.vue'
import EditorSidebar from './EditorSidebar.vue'
import EditorStatusBar from './EditorStatusBar.vue'
import EditorToolbar, { type ToolbarFormatState } from './EditorToolbar.vue'
import FindReplaceBar from './FindReplaceBar.vue'
import ImageBlockEditor from './ImageBlockEditor.vue'
import {
  acceptSuggestion,
  applyInlineFormat,
  clearFormat,
  createBlockId,
  findMatchesInDoc,
  insertBlockAfter,
  insertTableColumn,
  insertTableRow,
  isTextEditableKind,
  mergeBlockWithPrevious,
  pasteTextAtRange,
  rejectSuggestion,
  removeBlock,
  removeTableColumn,
  removeTableRow,
  replaceAllMatches,
  replaceSingleMatch,
  serializeTableText,
  splitBlockAtRange,
  toggleInlineFormat,
  updateBlockProps,
  updateBlockText,
  updateTableCell,
} from './immutableDoc'
import {
  areLayoutsEquivalent,
  computeDocumentPagination,
  refineLayoutWithDomMeasurements,
} from './pagination'
import { isRangeFullyFlagged, resolveAnchorRange } from './richText'
import SelectionFloatingToolbar from './SelectionFloatingToolbar.vue'
import TableBlockEditor from './TableBlockEditor.vue'

const props = withDefaults(
  defineProps<{
    content: DocContent
    readOnly: boolean
    title: string
    focusId?: string
    highlights?: Anchor[]
    showRevisions: boolean
  }>(),
  {
    readOnly: false,
    title: '',
    focusId: undefined,
    showRevisions: true,
  },
)

const emit = defineEmits<{
  (e: 'change', content: DocContent): void
  (e: 'selection', anchor: Anchor | null): void
  (e: 'layout', info: LayoutInfo): void
  (e: 'comment', anchor: Anchor): void
  (e: 'ask', anchor: Anchor): void
  (e: 'issue', id: string): void
  (e: 'undo'): void
  (e: 'redo'): void
}>()

const rootRef = ref<HTMLElement | null>(null)
const canvasStageRef = ref<HTMLElement | null>(null)
const viewportRef = ref<HTMLElement | null>(null)
const findBarRef = ref<InstanceType<typeof FindReplaceBar> | null>(null)

const pageElMap = new Map<number, HTMLElement>()
const pageSlotElMap = new Map<number, HTMLElement>()
const blockWrapElMap = new Map<string, HTMLElement>()
const textBlockCompMap = new Map<string, InstanceType<typeof EditableTextBlock>>()

const sidebarOpen = ref(true)
const zoom = ref(1)
const fitWidth = ref(true)
const viewportWidth = ref(0)
const currentPage = ref(1)

const activeBlockId = ref<string | null>(props.content.blocks[0]?.id ?? null)
const activeIssueId = ref<string | null>(null)
const selectionAnchor = ref<Anchor | null>(null)
const floatingPos = ref<{ left: number; top: number } | null>(null)
let lastEmittedAnchorKey = ''

const flashedBlockId = ref<string | null>(null)
const flashedRange = ref<{ blockId: string; start: number; end: number } | null>(null)
let flashTimer: ReturnType<typeof setTimeout> | null = null

// Find & Replace state
const findOpen = ref(false)
const findQuery = ref('')
const replaceText = ref('')
const findCaseSensitive = ref(false)
const activeMatchIndex = ref(0)

// Pagination & DOM height measurement state
const measuredHeights = shallowRef<Map<string, number>>(new Map())
const pageActualHeights = shallowRef<Map<number, number>>(new Map())
let layoutVersion = 1
let repaginatePasses = 0
const currentLayout = shallowRef<LayoutInfo>({
  layoutId: 'layout-init',
  pages: 1,
  blocks: [],
})
let lastEmittedLayout: LayoutInfo | null = null
let resizeObserver: ResizeObserver | null = null

const effectiveScale = computed(() => {
  if (!fitWidth.value || viewportWidth.value <= 0) {
    return zoom.value
  }
  const available = Math.max(280, viewportWidth.value - 56)
  const fitted = Math.floor((available / A4_PAGE_WIDTH) * 100) / 100
  return Math.min(1, Math.max(0.42, fitted))
})

const paginated = computed(() =>
  computeDocumentPagination(props.content.blocks, measuredHeights.value, DEFAULT_PAGE_METRICS),
)

const totalPages = computed(() => paginated.value.pages.length)

const charCount = computed(() =>
  props.content.blocks.reduce((sum, b) => {
    if (b.kind === 'pageBreak') return sum
    return sum + (b.text ? b.text.replace(/\s+/g, '').length : 0)
  }, 0),
)

const pendingSuggestions = computed(() =>
  props.content.suggestions.filter((s) => s.status === 'pending'),
)

const unresolvedComments = computed(() =>
  props.content.comments.filter((c) => !c.resolved),
)

const activeBlock = computed<Block | null>(() => {
  if (activeBlockId.value) {
    const found = props.content.blocks.find((b) => b.id === activeBlockId.value)
    if (found) return found
  }
  return props.content.blocks[0] ?? null
})

const activeSelectionRangeForBlock = computed(() => {
  const anchor = selectionAnchor.value
  const blk = activeBlock.value
  if (!anchor || !blk || anchor.blockId !== blk.id || anchor.end <= anchor.start) {
    return null
  }
  return { start: anchor.start, end: anchor.end }
})

const toolbarFormat = computed<ToolbarFormatState>(() => {
  const blk = activeBlock.value
  if (!blk) {
    return {
      kind: 'paragraph',
      isTextBlock: true,
      fontFamily: '',
      fontSize: 15,
      lineHeight: 1.75,
      align: 'left',
      bold: false,
      italic: false,
      underline: false,
      color: '',
    }
  }
  const textBlk = isTextEditableKind(blk.kind)
  const range = activeSelectionRangeForBlock.value

  let runFontSize = blk.fontSize
  let runFontFamily = blk.fontFamily ?? ''
  let runColor = blk.color ?? ''
  if (textBlk && range && blk.runs) {
    let cursor = 0
    for (const run of blk.runs) {
      const end = cursor + run.text.length
      if (end > range.start && cursor < range.end) {
        if (run.fontSize) runFontSize = run.fontSize
        if (run.fontFamily) runFontFamily = run.fontFamily
        if (run.color) runColor = run.color
        break
      }
      cursor = end
    }
  }

  return {
    kind: blk.kind,
    isTextBlock: textBlk,
    fontFamily: runFontFamily,
    fontSize: runFontSize ?? defaultFontSizeForKind(blk.kind),
    lineHeight: blk.lineHeight ?? defaultLineHeightForKind(blk.kind),
    align: blk.align ?? (blk.kind === 'title' ? 'center' : 'left'),
    bold: textBlk ? isRangeFullyFlagged(blk, range, 'bold') : false,
    italic: textBlk ? isRangeFullyFlagged(blk, range, 'italic') : false,
    underline: textBlk ? isRangeFullyFlagged(blk, range, 'underline') : false,
    color: runColor,
  }
})

const searchMatches = computed(() =>
  findOpen.value && findQuery.value
    ? findMatchesInDoc(props.content, findQuery.value, findCaseSensitive.value)
    : [],
)

const emptySearchRanges: Array<{start:number;end:number;active:boolean}> = []
const searchRangesByBlock = computed(() => {
  const map = new Map<string, Array<{ start: number; end: number; active: boolean }>>()
  for (const a of props.highlights ?? []) {
    const spans = map.get(a.blockId) ?? []
    spans.push({start:a.start,end:a.end,active:false})
    map.set(a.blockId,spans)
  }
  const list = searchMatches.value
  for (let i = 0; i < list.length; i += 1) {
    const m = list[i]!
    if (m.tableCell) continue
    const arr = map.get(m.blockId) ?? []
    arr.push({ start: m.start, end: m.end, active: i === activeMatchIndex.value })
    map.set(m.blockId, arr)
  }
  return map
})

function setPageRef(page: number, el: unknown) {
  if (el instanceof HTMLElement) pageElMap.set(page, el)
  else pageElMap.delete(page)
}

function setPageSlotRef(page: number, el: unknown) {
  if (el instanceof HTMLElement) pageSlotElMap.set(page, el)
  else pageSlotElMap.delete(page)
}

function setBlockWrapRef(blockId: string, el: unknown) {
  if (el instanceof HTMLElement) blockWrapElMap.set(blockId, el)
  else blockWrapElMap.delete(blockId)
}

function setTextBlockCompRef(blockId: string, inst: unknown) {
  if (inst && typeof inst === 'object' && 'focusAt' in inst) {
    textBlockCompMap.set(blockId, inst as InstanceType<typeof EditableTextBlock>)
  } else {
    textBlockCompMap.delete(blockId)
  }
}

function pageSlotStyle(page: number) {
  const unscaledHeight = Math.max(A4_PAGE_HEIGHT, pageActualHeights.value.get(page) ?? A4_PAGE_HEIGHT)
  return {
    width: `${Math.round(A4_PAGE_WIDTH * effectiveScale.value)}px`,
    height: `${Math.round(unscaledHeight * effectiveScale.value)}px`,
  }
}

function pageSheetStyle() {
  return {
    width: `${A4_PAGE_WIDTH}px`,
    minHeight: `${A4_PAGE_HEIGHT}px`,
    padding: `${A4_MARGIN_TOP}px ${A4_MARGIN_X}px`,
    transform: `scale(${effectiveScale.value})`,
  }
}

function syncLayoutMeasurements(allowRepaginate = true): LayoutInfo {
  const nextPageHeights = new Map<number, number>()
  for (const [pg, el] of pageElMap.entries()) {
    if (el.offsetHeight > 0) {
      nextPageHeights.set(pg, el.offsetHeight)
    }
  }
  pageActualHeights.value = nextPageHeights

  const { layout, nextHeights, needsRepaginate } = refineLayoutWithDomMeasurements(
    paginated.value,
    pageElMap,
    blockWrapElMap,
    measuredHeights.value,
    effectiveScale.value,
    layoutVersion,
  )

  if (allowRepaginate && needsRepaginate && repaginatePasses < 2) {
    repaginatePasses += 1
    measuredHeights.value = nextHeights
    void nextTick(() => {
      syncLayoutMeasurements(true)
    })
    return layout
  }

  repaginatePasses = 0
  if (!areLayoutsEquivalent(lastEmittedLayout, layout)) {
    layoutVersion += 1
    const nextInfo: LayoutInfo = {
      layoutId: `layout-${layoutVersion}-p${layout.pages}-b${layout.blocks.length}`,
      pages: layout.pages,
      blocks: layout.blocks.map((b) => ({ ...b })),
    }
    currentLayout.value = nextInfo
    lastEmittedLayout = nextInfo
    emit('layout', nextInfo)
  } else if (currentLayout.value.layoutId === 'layout-init') {
    currentLayout.value = layout
  }

  if (currentPage.value > layout.pages) {
    currentPage.value = Math.max(1, layout.pages)
  }

  return currentLayout.value
}

function emitContentChange(nextContent: DocContent) {
  if (props.readOnly || nextContent === props.content) return
  emit('change', nextContent)
}

function emitSelectionAnchor(nextAnchor: Anchor | null) {
  const key = nextAnchor
    ? `${nextAnchor.blockId}:${nextAnchor.start}:${nextAnchor.end}:${nextAnchor.quote}`
    : ''
  if (key !== lastEmittedAnchorKey) {
    selectionAnchor.value = nextAnchor
    lastEmittedAnchorKey = key
    emit('selection', nextAnchor ? { ...nextAnchor } : null)
  }
}

function computeFloatingToolbarPosition(rect: DOMRect | null, blockId: string): { left: number; top: number } {
  const stage = canvasStageRef.value
  if (!stage) return { left: 200, top: 44 }
  const stageRect = stage.getBoundingClientRect?.()

  if (rect && (rect.width > 0 || rect.height > 0) && stageRect && stageRect.width > 0) {
    const rawLeft = rect.left - stageRect.left + rect.width / 2
    const rawTop = rect.top - stageRect.top - 8
    const clampedLeft = Math.max(110, Math.min(stageRect.width - 110, rawLeft))
    const clampedTop = rawTop < 40 ? rect.bottom - stageRect.top + 38 : rawTop
    return { left: Math.round(clampedLeft), top: Math.round(clampedTop) }
  }

  const blockEl = blockWrapElMap.get(blockId)
  const blockRect = blockEl?.getBoundingClientRect?.()
  if (blockRect && blockRect.width > 0 && stageRect && stageRect.width > 0) {
    return {
      left: Math.round(Math.max(110, blockRect.left - stageRect.left + Math.min(180, blockRect.width / 2))),
      top: Math.round(Math.max(40, blockRect.top - stageRect.top - 6)),
    }
  }

  return { left: 220, top: 44 }
}

function handleBlockSelectionChange(payload: {
  blockId: string
  start: number
  end: number
  quote: string
  rect: DOMRect | null
}) {
  activeBlockId.value = payload.blockId
  if (payload.end > payload.start) {
    const anchor: Anchor = {
      blockId: payload.blockId,
      start: payload.start,
      end: payload.end,
      quote: payload.quote,
    }
    const pos = computeFloatingToolbarPosition(payload.rect, payload.blockId)
    if (floatingPos.value?.top !== pos.top || floatingPos.value?.left !== pos.left) floatingPos.value = pos
    emitSelectionAnchor(anchor)
  } else {
    floatingPos.value = null
    emitSelectionAnchor(null)
  }
}

function handleActivateBlock(blockId: string) {
  activeBlockId.value = blockId
  const layoutBlk = currentLayout.value.blocks.find((b) => b.blockId === blockId)
  if (layoutBlk) {
    currentPage.value = layoutBlk.page
  }
}

function handleCanvasBackgroundClick(event: MouseEvent) {
  const target = event.target as HTMLElement | null
  if (!target) return
  if (target === viewportRef.value || target.classList.contains('doc-pages-stack')) {
    floatingPos.value = null
    emitSelectionAnchor(null)
  }
}

// Text block editing handlers
function handleTextChange(payload: { blockId: string; text: string; caretOffset: number }) {
  if (props.readOnly) return
  const next = updateBlockText(props.content, payload.blockId, payload.text)
  emitContentChange(next)
}

async function handleSplitBlock(payload: { blockId: string; start: number; end: number }) {
  if (props.readOnly) return
  const result = splitBlockAtRange(props.content, payload.blockId, payload.start, payload.end)
  activeBlockId.value = result.nextBlockId
  floatingPos.value = null
  emitSelectionAnchor(null)
  emitContentChange(result.content)
  await nextTick()
  textBlockCompMap.get(result.nextBlockId)?.focusAt(result.nextOffset)
}

async function handleMergePrevBlock(payload: { blockId: string }) {
  if (props.readOnly) return
  const result = mergeBlockWithPrevious(props.content, payload.blockId)
  if (!result) return
  activeBlockId.value = result.focusBlockId
  floatingPos.value = null
  emitSelectionAnchor(null)
  emitContentChange(result.content)
  await nextTick()
  textBlockCompMap.get(result.focusBlockId)?.focusAt(result.focusOffset)
}

async function handlePasteText(payload: {
  blockId: string
  start: number
  end: number
  text: string
}) {
  if (props.readOnly) return
  const result = pasteTextAtRange(
    props.content,
    payload.blockId,
    payload.start,
    payload.end,
    payload.text,
  )
  activeBlockId.value = result.focusBlockId
  floatingPos.value = null
  emitSelectionAnchor(null)
  emitContentChange(result.content)
  await nextTick()
  textBlockCompMap.get(result.focusBlockId)?.focusAt(result.focusOffset)
}

function handleInlineToggleFromBlock(payload: {
  blockId: string
  range: { start: number; end: number } | null
  flag: 'bold' | 'italic' | 'underline'
}) {
  if (props.readOnly) return
  const next = toggleInlineFormat(props.content, payload.blockId, payload.range, payload.flag)
  emitContentChange(next)
}

// Toolbar actions
function ensureTargetBlockId(): string | null {
  if (activeBlock.value) return activeBlock.value.id
  return props.content.blocks[0]?.id ?? null
}

function handleSetKind(kind: 'title' | 'heading' | 'paragraph') {
  if (props.readOnly) return
  const id = ensureTargetBlockId()
  if (!id) return
  emitContentChange(updateBlockProps(props.content, id, { kind }))
}

function handleSetFontFamily(fontFamily: string) {
  if (props.readOnly) return
  const id = ensureTargetBlockId()
  if (!id) return
  emitContentChange(
    applyInlineFormat(props.content, id, activeSelectionRangeForBlock.value, {
      fontFamily: fontFamily || undefined,
    }),
  )
}

function handleSetFontSize(fontSize: number) {
  if (props.readOnly || !Number.isFinite(fontSize)) return
  const id = ensureTargetBlockId()
  if (!id) return
  const clamped = Math.max(10, Math.min(72, Math.round(fontSize)))
  emitContentChange(
    applyInlineFormat(props.content, id, activeSelectionRangeForBlock.value, {
      fontSize: clamped,
    }),
  )
}

function handleStepFontSize(delta: number) {
  handleSetFontSize(toolbarFormat.value.fontSize + delta)
}

function handleToolbarToggleInline(flag: 'bold' | 'italic' | 'underline') {
  if (props.readOnly) return
  const id = ensureTargetBlockId()
  if (!id) return
  emitContentChange(
    toggleInlineFormat(props.content, id, activeSelectionRangeForBlock.value, flag),
  )
}

function handleSetColor(color: string) {
  if (props.readOnly) return
  const id = ensureTargetBlockId()
  if (!id) return
  emitContentChange(
    applyInlineFormat(props.content, id, activeSelectionRangeForBlock.value, {
      color: color || undefined,
    }),
  )
}

function handleClearFormat() {
  if (props.readOnly) return
  const id = ensureTargetBlockId()
  if (!id) return
  emitContentChange(clearFormat(props.content, id, activeSelectionRangeForBlock.value))
}

function handleSetAlign(align: 'left' | 'center' | 'right' | 'justify') {
  if (props.readOnly) return
  const id = ensureTargetBlockId()
  if (!id) return
  emitContentChange(updateBlockProps(props.content, id, { align }))
}

function handleSetLineHeight(lineHeight: number) {
  if (props.readOnly) return
  const id = ensureTargetBlockId()
  if (!id) return
  emitContentChange(updateBlockProps(props.content, id, { lineHeight }))
}

async function handleInsertBlock(kind: Extract<BlockKind, 'paragraph' | 'heading' | 'table' | 'image' | 'pageBreak'>) {
  if (props.readOnly) return
  const afterId = ensureTargetBlockId()
  let newBlock: Block

  if (kind === 'table') {
    const initialCells = [
      ['列 1', '列 2', '列 3'],
      ['', '', ''],
      ['', '', ''],
    ]
    newBlock = {
      id: createBlockId('tbl'),
      kind: 'table',
      cells: initialCells,
      text: serializeTableText(initialCells),
    }
  } else if (kind === 'image') {
    newBlock = {
      id: createBlockId('img'),
      kind: 'image',
      image: '',
      text: '',
      align: 'center',
    }
  } else if (kind === 'pageBreak') {
    newBlock = {
      id: createBlockId('brk'),
      kind: 'pageBreak',
      text: '',
    }
  } else {
    newBlock = {
      id: createBlockId(kind === 'heading' ? 'h' : 'p'),
      kind,
      text: '',
    }
  }

  const result = insertBlockAfter(props.content, afterId, newBlock)
  activeBlockId.value = result.insertedBlockId
  emitContentChange(result.content)
  await nextTick()
  if (isTextEditableKind(newBlock.kind)) {
    textBlockCompMap.get(newBlock.id)?.focusAt(0)
  } else {
    locate(newBlock.id)
  }
}

async function handleCreateFirstParagraph() {
  if (props.readOnly || props.content.blocks.length > 0) return
  await handleInsertBlock('paragraph')
}

function handleRemoveBlock(blockId: string) {
  if (props.readOnly) return
  const result = removeBlock(props.content, blockId)
  activeBlockId.value = result.focusBlockId
  emitContentChange(result.content)
}

// Table & Image handlers
function handleTableCellChange(payload: {
  blockId: string
  row: number
  col: number
  value: string
}) {
  if (props.readOnly) return
  emitContentChange(
    updateTableCell(props.content, payload.blockId, payload.row, payload.col, payload.value),
  )
}

function handleInsertTableRow(payload: { blockId: string; afterRow: number }) {
  if (props.readOnly) return
  emitContentChange(insertTableRow(props.content, payload.blockId, payload.afterRow))
}

function handleRemoveTableRow(payload: { blockId: string; row: number }) {
  if (props.readOnly) return
  emitContentChange(removeTableRow(props.content, payload.blockId, payload.row))
}

function handleInsertTableCol(payload: { blockId: string; afterCol: number }) {
  if (props.readOnly) return
  emitContentChange(insertTableColumn(props.content, payload.blockId, payload.afterCol))
}

function handleRemoveTableCol(payload: { blockId: string; col: number }) {
  if (props.readOnly) return
  emitContentChange(removeTableColumn(props.content, payload.blockId, payload.col))
}

function handleUpdateBlockPatch(payload: { blockId: string; patch: Partial<Block> }) {
  if (props.readOnly) return
  emitContentChange(updateBlockProps(props.content, payload.blockId, payload.patch))
}

// Comments, Suggestions & Agent hooks
function handleEmitComment(anchor?: Anchor) {
  const target = anchor ?? selectionAnchor.value
  if (!target || target.end <= target.start) return
  emit('comment', { ...target })
}

function handleEmitAsk(anchor?: Anchor) {
  const target = anchor ?? selectionAnchor.value
  if (!target || target.end <= target.start) return
  emit('ask', { ...target })
}

function handleEmitIssue(id: string) {
  activeIssueId.value = id
  emit('issue', id)
}

function handleAcceptSuggestion(suggestionId: string) {
  if (props.readOnly) return
  emitContentChange(acceptSuggestion(props.content, suggestionId))
}

function handleRejectSuggestion(suggestionId: string) {
  if (props.readOnly) return
  emitContentChange(rejectSuggestion(props.content, suggestionId))
}

let issueCycleCursor = 0
function handleJumpNextIssue() {
  const items: Array<{ id: string; anchor: Anchor }> = [
    ...(props.showRevisions
      ? pendingSuggestions.value.map((s) => ({
          id: s.id,
          anchor: { blockId: s.blockId, start: s.start, end: s.end, quote: s.quote },
        }))
      : []),
    ...unresolvedComments.value.map((c) => ({
      id: c.id,
      anchor: { blockId: c.blockId, start: c.start, end: c.end, quote: c.quote },
    })),
  ]
  if (items.length === 0) return
  const pick = items[issueCycleCursor % items.length]!
  issueCycleCursor += 1
  activeIssueId.value = pick.id
  locate(pick.anchor)
  emit('issue', pick.id)
}

// Find & Replace actions
function toggleFindBar() {
  findOpen.value = !findOpen.value
  if (findOpen.value && !findQuery.value && selectionAnchor.value?.quote) {
    findQuery.value = selectionAnchor.value.quote
  }
}

function closeFindBar() {
  findOpen.value = false
  if (activeBlockId.value) {
    textBlockCompMap.get(activeBlockId.value)?.getEditorElement()?.focus()
  }
}

function stepSearchMatch(delta: number) {
  const total = searchMatches.value.length
  if (total === 0) return
  activeMatchIndex.value = (activeMatchIndex.value + delta + total) % total
  const match = searchMatches.value[activeMatchIndex.value]
  if (match) {
    locate({
      blockId: match.blockId,
      start: match.start,
      end: match.end,
      quote: match.quote,
    })
  }
}

function handleReplaceCurrent() {
  if (props.readOnly) return
  const total = searchMatches.value.length
  if (total === 0) return
  const idx = Math.min(activeMatchIndex.value, total - 1)
  const match = searchMatches.value[idx]
  if (!match) return
  emitContentChange(replaceSingleMatch(props.content, match, replaceText.value))
}

function handleReplaceAll() {
  if (props.readOnly || !findQuery.value) return
  const result = replaceAllMatches(
    props.content,
    findQuery.value,
    replaceText.value,
    findCaseSensitive.value,
  )
  if (result.count > 0) {
    activeMatchIndex.value = 0
    emitContentChange(result.content)
  }
}

// Zoom & Page Scroll navigation
function handleSetZoom(nextZoom: number) {
  if (!Number.isFinite(nextZoom)) return
  fitWidth.value = false
  zoom.value = Math.min(1.5, Math.max(0.5, Math.round(nextZoom * 100) / 100))
}

function handleStepZoom(delta: number) {
  const base = fitWidth.value ? effectiveScale.value : zoom.value
  handleSetZoom(base + delta)
}

function handleToggleFitWidth() {
  fitWidth.value = !fitWidth.value
}

function scrollToPage(page: number) {
  const clamped = Math.max(1, Math.min(totalPages.value, page))
  currentPage.value = clamped
  const slotEl = pageSlotElMap.get(clamped)
  const viewport = viewportRef.value
  if (slotEl && viewport) {
    const targetTop = Math.max(0, slotEl.offsetTop - 16)
    if (typeof viewport.scrollTo === 'function') {
      viewport.scrollTo({ top: targetTop, behavior: 'auto' })
    } else {
      viewport.scrollTop = targetTop
    }
  }
}

function handleViewportScroll() {
  const viewport = viewportRef.value
  if (!viewport) return
  const probeY = viewport.scrollTop + viewport.clientHeight * 0.32
  let detected = 1
  for (const sheet of paginated.value.pages) {
    const slotEl = pageSlotElMap.get(sheet.page)
    if (slotEl && slotEl.offsetTop <= probeY) {
      detected = sheet.page
    }
  }
  currentPage.value = detected
}

function triggerFlash(blockId: string, range: { start: number; end: number } | null) {
  flashedBlockId.value = blockId
  flashedRange.value = range ? { blockId, start: range.start, end: range.end } : null
  if (flashTimer) clearTimeout(flashTimer)
  flashTimer = setTimeout(() => {
    flashedBlockId.value = null
    flashedRange.value = null
    flashTimer = null
  }, 1800)
}

/**
 * Exposed API: `locate(anchor: Anchor | string)`
 * Accepts a `blockId` string (or suggestion/comment id fallback) or an `Anchor` range,
 * scrolls the corresponding A4 page & block coordinate into view, and highlights the target.
 */
function locate(target: Anchor | string): void {
  const layout = syncLayoutMeasurements(false)

  let resolvedBlockId: string | null = null
  let rangeToFlash: { start: number; end: number } | null = null

  if (typeof target === 'string') {
    const directBlock = props.content.blocks.find((b) => b.id === target)
    if (directBlock) {
      resolvedBlockId = directBlock.id
      rangeToFlash = isTextEditableKind(directBlock.kind)
        ? { start: 0, end: directBlock.text.length }
        : null
    } else {
      const matchedSuggestion = props.content.suggestions.find((s) => s.id === target)
      if (matchedSuggestion) {
        activeIssueId.value = matchedSuggestion.id
        resolvedBlockId = matchedSuggestion.blockId
        const blk = props.content.blocks.find((b) => b.id === matchedSuggestion.blockId)
        if (blk) {
          const r = resolveAnchorRange(blk.text, matchedSuggestion)
          rangeToFlash = { start: r.start, end: r.end }
        }
      } else {
        const matchedComment = props.content.comments.find((c) => c.id === target)
        if (matchedComment) {
          activeIssueId.value = matchedComment.id
          resolvedBlockId = matchedComment.blockId
          const blk = props.content.blocks.find((b) => b.id === matchedComment.blockId)
          if (blk) {
            const r = resolveAnchorRange(blk.text, matchedComment)
            rangeToFlash = { start: r.start, end: r.end }
          }
        }
      }
    }
  } else if (target && target.blockId) {
    const blk = props.content.blocks.find((b) => b.id === target.blockId)
    if (blk) {
      resolvedBlockId = blk.id
      const r = resolveAnchorRange(blk.text, target)
      rangeToFlash = { start: r.start, end: r.end }
    }
  }

  if (!resolvedBlockId) return

  activeBlockId.value = resolvedBlockId
  const layoutBlk = layout.blocks.find((b) => b.blockId === resolvedBlockId)
  if (layoutBlk) {
    currentPage.value = layoutBlk.page
    const viewport = viewportRef.value
    const slotEl = pageSlotElMap.get(layoutBlk.page)
    if (viewport && slotEl) {
      const blockTopInViewport = slotEl.offsetTop + layoutBlk.y * effectiveScale.value
      const visible = blockTopInViewport >= viewport.scrollTop + 40 &&
        blockTopInViewport + layoutBlk.height * effectiveScale.value < viewport.scrollTop + viewport.clientHeight - 36
      const targetScrollTop = visible ? viewport.scrollTop : Math.max(0, Math.round(blockTopInViewport - viewport.clientHeight * 0.38))
      if (typeof viewport.scrollTo === 'function') {
        viewport.scrollTo({ top: targetScrollTop, behavior: 'auto' })
      } else {
        viewport.scrollTop = targetScrollTop
      }
    }
  }

  const blockWrapEl = blockWrapElMap.get(resolvedBlockId)
  if (blockWrapEl && (!viewportRef.value || viewportRef.value.clientHeight === 0)) {
    blockWrapEl.scrollIntoView?.({ block: 'center' })
  }

  triggerFlash(resolvedBlockId, rangeToFlash)
}

/**
 * Exposed API: `getLayout(): LayoutInfo`
 * Returns up-to-date page count and per-block A4 coordinates `(page, x, y, width, height)`.
 */
function getLayout(): LayoutInfo {
  const info = syncLayoutMeasurements(false)
  return {
    layoutId: info.layoutId,
    pages: info.pages,
    blocks: info.blocks.map((b) => ({ ...b })),
  }
}

function handleRootKeydown(event: KeyboardEvent) {
  if (event.isComposing || event.keyCode === 229) return

  const isMod = event.ctrlKey || event.metaKey
  if (isMod && !event.altKey) {
    const lower = event.key.toLowerCase()
    if (lower === 'z' && !event.shiftKey) {
      if (!props.readOnly) {
        event.preventDefault()
        emit('undo')
      }
      return
    }
    if (lower === 'y' || (lower === 'z' && event.shiftKey)) {
      if (!props.readOnly) {
        event.preventDefault()
        emit('redo')
      }
      return
    }
    if (lower === 'f' || lower === 'h') {
      event.preventDefault()
      if (!findOpen.value) {
        findOpen.value = true
        if (!findQuery.value && selectionAnchor.value?.quote) {
          findQuery.value = selectionAnchor.value.quote
        }
      } else {
        findBarRef.value?.focusInput()
      }
      return
    }
  }

  if (event.key === 'Escape') {
    if (findOpen.value) {
      event.preventDefault()
      closeFindBar()
    } else if (selectionAnchor.value) {
      floatingPos.value = null
      emitSelectionAnchor(null)
    }
  }
}

function measureViewportWidth() {
  const vp = viewportRef.value
  if (!vp) return
  const w = vp.clientWidth || vp.getBoundingClientRect?.().width || 0
  if (w > 0) {
    viewportWidth.value = w
    if (w < 680 && sidebarOpen.value) {
      sidebarOpen.value = false
    }
  }
}

function handleWindowResize() {
  measureViewportWidth()
  syncLayoutMeasurements(true)
}

watch(
  () => props.content.blocks,
  async (nextBlocks) => {
    const validIds = new Set(nextBlocks.map((b) => b.id))
    const pruned = new Map<string, number>()
    for (const [id, h] of measuredHeights.value.entries()) {
      if (validIds.has(id)) pruned.set(id, h)
    }
    measuredHeights.value = pruned

    if (activeBlockId.value && !validIds.has(activeBlockId.value)) {
      activeBlockId.value = nextBlocks[0]?.id ?? null
    } else if (!activeBlockId.value && nextBlocks.length > 0) {
      activeBlockId.value = nextBlocks[0]!.id
    }

    if (selectionAnchor.value && !validIds.has(selectionAnchor.value.blockId)) {
      floatingPos.value = null
      emitSelectionAnchor(null)
    }

    await nextTick()
    syncLayoutMeasurements(true)
  },
  { deep: false },
)

watch(
  () => [findQuery.value, findCaseSensitive.value],
  () => {
    activeMatchIndex.value = 0
    const first = searchMatches.value[0]
    if (first) {
      locate({
        blockId: first.blockId,
        start: first.start,
        end: first.end,
        quote: first.quote,
      })
    }
  },
)

watch(
  () => props.focusId,
  async (nextFocusId) => {
    if (!nextFocusId) return
    await nextTick()
    locate(nextFocusId)
  },
  { immediate: false },
)

onMounted(() => {
  measureViewportWidth()
  syncLayoutMeasurements(true)

  if (typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(() => {
      measureViewportWidth()
      syncLayoutMeasurements(false)
    })
    if (viewportRef.value) resizeObserver.observe(viewportRef.value)
    if (rootRef.value) resizeObserver.observe(rootRef.value)
  }
  window.addEventListener('resize', handleWindowResize)

  if (props.focusId) {
    void nextTick(() => {
      if (props.focusId) locate(props.focusId)
    })
  }
})

onBeforeUnmount(() => {
  resizeObserver?.disconnect()
  resizeObserver = null
  window.removeEventListener('resize', handleWindowResize)
  if (flashTimer) clearTimeout(flashTimer)
})

defineExpose({
  locate,
  getLayout,
})
</script>

<template>
  <section
    ref="rootRef"
    class="doc-editor"
    :class="{ 'is-readonly': readOnly }"
    :aria-label="title ? `${title} 在线文档编辑器` : '在线文档编辑器'"
    @keydown="handleRootKeydown"
  >
    <!-- 顶部排版工具栏 -->
    <EditorToolbar
      :read-only="readOnly"
      :sidebar-open="sidebarOpen"
      :find-open="findOpen"
      :has-selection-range="Boolean(selectionAnchor && selectionAnchor.end > selectionAnchor.start)"
      :format="toolbarFormat"
      @toggle-sidebar="sidebarOpen = !sidebarOpen"
      @undo="emit('undo')"
      @redo="emit('redo')"
      @set-kind="handleSetKind"
      @set-font-family="handleSetFontFamily"
      @set-font-size="handleSetFontSize"
      @step-font-size="handleStepFontSize"
      @toggle-inline="handleToolbarToggleInline"
      @set-color="handleSetColor"
      @clear-format="handleClearFormat"
      @set-align="handleSetAlign"
      @set-line-height="handleSetLineHeight"
      @insert-block="handleInsertBlock"
      @toggle-find="toggleFindBar"
      @comment="handleEmitComment()"
      @ask="handleEmitAsk()"
    />

    <!-- 查找替换面板 -->
    <FindReplaceBar
      ref="findBarRef"
      :visible="findOpen"
      :read-only="readOnly"
      :query="findQuery"
      :replacement="replaceText"
      :case-sensitive="findCaseSensitive"
      :current-index="activeMatchIndex"
      :total-matches="searchMatches.length"
      @update:query="findQuery = $event"
      @update:replacement="replaceText = $event"
      @update:case-sensitive="findCaseSensitive = $event"
      @next="stepSearchMatch(1)"
      @prev="stepSearchMatch(-1)"
      @replace-one="handleReplaceCurrent"
      @replace-all="handleReplaceAll"
      @close="closeFindBar"
    />

    <!-- 主体：左侧可折叠缩略图/大纲 + 右侧 A4 多页画布 -->
    <div class="doc-editor__workspace">
      <EditorSidebar
        v-if="sidebarOpen"
        :pages="paginated.pages"
        :blocks="content.blocks"
        :comments="content.comments"
        :suggestions="content.suggestions"
        :show-revisions="showRevisions"
        :current-page="currentPage"
        :active-block-id="activeBlockId"
        @select-page="scrollToPage"
        @locate-block="locate"
      />

      <div ref="canvasStageRef" class="doc-editor__stage">
        <!-- 选区浮动快捷栏 -->
        <SelectionFloatingToolbar
          :anchor="selectionAnchor"
          :position="floatingPos"
          :read-only="readOnly"
          :bold="toolbarFormat.bold"
          :italic="toolbarFormat.italic"
          :underline="toolbarFormat.underline"
          @toggle-inline="handleToolbarToggleInline"
          @comment="handleEmitComment"
          @ask="handleEmitAsk"
        />

        <!-- 可滚动的 A4 多页纸张视口 -->
        <div
          ref="viewportRef"
          class="doc-editor__viewport"
          @scroll.passive="handleViewportScroll"
          @click="handleCanvasBackgroundClick"
        >
          <div class="doc-pages-stack">
            <div
              v-for="sheet in paginated.pages"
              :key="sheet.page"
              :ref="(el) => setPageSlotRef(sheet.page, el)"
              class="doc-page-slot"
              :data-page="sheet.page"
              :style="pageSlotStyle(sheet.page)"
            >
              <article
                :ref="(el) => setPageRef(sheet.page, el)"
                class="doc-page"
                :aria-label="`第 ${sheet.page} 页`"
                :style="pageSheetStyle()"
              >
                <!-- 页眉轻标识 -->
                <header class="doc-page__running-header" aria-hidden="true">
                  <span class="doc-page__running-title">{{ title }}</span>
                </header>

                <!-- 空文档引导（非硬编码假数据，点击创建首个空白段落） -->
                <div
                  v-if="content.blocks.length === 0 && sheet.page === 1"
                  class="doc-page__empty"
                  @click="handleCreateFirstParagraph"
                >
                  <span>{{ readOnly ? '当前文档暂无内容' : '点击此处开始输入正文内容...' }}</span>
                </div>

                <!-- 页内块列表 -->
                <div
                  v-for="placement in sheet.items"
                  :key="placement.block.id"
                  :ref="(el) => setBlockWrapRef(placement.block.id, el)"
                  class="doc-block-item"
                  :class="{
                    'is-flashed': flashedBlockId === placement.block.id && !flashedRange,
                  }"
                  :data-block-id="placement.block.id"
                  :data-block-kind="placement.block.kind"
                >
                  <EditableTextBlock
                    v-if="isTextEditableKind(placement.block.kind)"
                    :ref="(inst) => setTextBlockCompRef(placement.block.id, inst)"
                    :block="placement.block"
                    :read-only="readOnly"
                    :show-revisions="showRevisions"
                    :comments="content.comments"
                    :suggestions="content.suggestions"
                    :search-ranges="searchRangesByBlock.get(placement.block.id) ?? emptySearchRanges"
                    :flash-range="
                      flashedRange && flashedRange.blockId === placement.block.id
                        ? { start: flashedRange.start, end: flashedRange.end }
                        : null
                    "
                    :active-issue-id="activeIssueId"
                    :is-active="activeBlockId === placement.block.id"
                    @text-change="handleTextChange"
                    @split="handleSplitBlock"
                    @merge-prev="handleMergePrevBlock"
                    @paste-text="handlePasteText"
                    @toggle-inline="handleInlineToggleFromBlock"
                    @selection-change="handleBlockSelectionChange"
                    @activate="handleActivateBlock"
                    @issue="handleEmitIssue"
                    @accept-suggestion="handleAcceptSuggestion"
                    @reject-suggestion="handleRejectSuggestion"
                  />

                  <TableBlockEditor
                    v-else-if="placement.block.kind === 'table'"
                    :block="placement.block"
                    :read-only="readOnly"
                    :show-revisions="showRevisions"
                    :comments="content.comments"
                    :suggestions="content.suggestions"
                    :is-active="activeBlockId === placement.block.id"
                    :flashed="flashedBlockId === placement.block.id"
                    @cell-change="handleTableCellChange"
                    @insert-row="handleInsertTableRow"
                    @remove-row="handleRemoveTableRow"
                    @insert-col="handleInsertTableCol"
                    @remove-col="handleRemoveTableCol"
                    @remove-block="handleRemoveBlock"
                    @activate="handleActivateBlock"
                    @issue="handleEmitIssue"
                    @selection-change="handleBlockSelectionChange"
                  />

                  <ImageBlockEditor
                    v-else-if="placement.block.kind === 'image'"
                    :block="placement.block"
                    :read-only="readOnly"
                    :is-active="activeBlockId === placement.block.id"
                    :flashed="flashedBlockId === placement.block.id"
                    @update-block="handleUpdateBlockPatch"
                    @remove-block="handleRemoveBlock"
                    @activate="handleActivateBlock"
                    @measure="syncLayoutMeasurements(true)"
                  />

                  <div
                    v-else-if="placement.block.kind === 'pageBreak'"
                    class="doc-page-break"
                    role="separator"
                    aria-label="分页符"
                    @click="handleActivateBlock(placement.block.id)"
                  >
                    <span class="doc-page-break__line" />
                    <span class="doc-page-break__label">分页符</span>
                    <button
                      v-if="!readOnly"
                      type="button"
                      class="doc-page-break__remove"
                      aria-label="删除分页符"
                      @click.stop="handleRemoveBlock(placement.block.id)"
                    >
                      移除
                    </button>
                    <span class="doc-page-break__line" />
                  </div>
                </div>

                <!-- 页脚页码 -->
                <footer class="doc-page__running-footer" aria-hidden="true">
                  <span>{{ sheet.page }} / {{ paginated.pages.length }}</span>
                </footer>
              </article>
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- 底部缩放与页码状态栏 -->
    <EditorStatusBar
      :title="title"
      :current-page="currentPage"
      :total-pages="totalPages"
      :char-count="charCount"
      :pending-suggestions-count="pendingSuggestions.length"
      :unresolved-comments-count="unresolvedComments.length"
      :show-revisions="showRevisions"
      :read-only="readOnly"
      :zoom="effectiveScale"
      :fit-width="fitWidth"
      @select-page="scrollToPage"
      @set-zoom="handleSetZoom"
      @step-zoom="handleStepZoom"
      @toggle-fit="handleToggleFitWidth"
      @next-issue="handleJumpNextIssue"
    />
  </section>
</template>

<style scoped lang="scss">
.doc-editor {
  display: flex;
  flex-direction: column;
  flex: 1 1 0%;
  width: 100%;
  height: 100%;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-lg);
  background: var(--surface-glass-canvas);
  color: var(--text-primary);
  font-family: var(--font-family-sans);
}

.doc-editor__workspace {
  display: flex;
  flex: 1 1 0%;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
}

.doc-editor__stage {
  position: relative;
  display: flex;
  flex-direction: column;
  flex: 1 1 0%;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
}

.doc-editor__viewport {
  flex: 1 1 0%;
  min-width: 0;
  min-height: 0;
  overflow: auto;
  padding: 24px 20px 36px;
  box-sizing: border-box;
}

.doc-pages-stack {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 24px;
  min-width: min-content;
}

.doc-page-slot {
  position: relative;
  flex-shrink: 0;
}

.doc-page {
  position: relative;
  box-sizing: border-box;
  border-radius: 3px;
  border: 1px solid var(--border-subtle);
  background: var(--surface-solid-opaque);
  box-shadow: var(--shadow-panel);
  transform-origin: top left;
  display: flex;
  flex-direction: column;
}

.doc-page__running-header {
  position: absolute;
  top: 26px;
  left: 80px;
  right: 80px;
  display: flex;
  justify-content: space-between;
  padding-bottom: 6px;
  border-bottom: 1px solid var(--border-divider);
  color: var(--text-disabled);
  font-size: 11px;
  pointer-events: none;
}

.doc-page__running-title {
  max-width: 75%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.doc-page__running-footer {
  position: absolute;
  bottom: 24px;
  left: 80px;
  right: 80px;
  text-align: center;
  color: var(--text-disabled);
  font-size: 11.5px;
  pointer-events: none;
}

.doc-page__empty {
  min-height: 160px;
  padding: 8px 4px;
  color: var(--text-disabled);
  font-size: 15px;
  cursor: text;
}

.doc-block-item {
  position: relative;
  margin-bottom: 10px;

  &:last-of-type {
    margin-bottom: 0;
  }

  &.is-flashed {
    border-radius: var(--radius-sm);
    background: rgb(var(--brand-primary-rgb) / 0.14);
  }
}

.doc-page-break {
  display: flex;
  align-items: center;
  gap: 8px;
  height: 24px;
  color: var(--text-muted);
  font-size: 11.5px;
  user-select: none;
}

.doc-page-break__line {
  flex: 1;
  height: 0;
  border-top: 1px dashed var(--border-readable);
}

.doc-page-break__label {
  flex-shrink: 0;
}

.doc-page-break__remove {
  padding: 1px 6px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-pill);
  background: var(--surface-solid-control);
  color: var(--status-danger);
  font-size: 11px;
  cursor: pointer;

  &:hover {
    background: var(--status-danger-soft);
  }
}
</style>
