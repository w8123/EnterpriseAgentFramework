<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import type { Block, DocComment, Suggestion } from '../types'
import { defaultFontSizeForKind, defaultLineHeightForKind } from './constants'
import {
  buildRenderSegments,
  readPlainTextFromDom,
  readSelectionOffsetsFromDom,
  restoreSelectionOffsetsInDom,
  syncEditableDom,
} from './richText'

const props = defineProps<{
  block: Block
  readOnly: boolean
  showRevisions: boolean
  comments: DocComment[]
  suggestions: Suggestion[]
  searchRanges: ReadonlyArray<{ start: number; end: number; active: boolean }>
  flashRange: { start: number; end: number } | null
  activeIssueId?: string | null
  isActive: boolean
}>()

const emit = defineEmits<{
  (e: 'text-change', payload: { blockId: string; text: string; caretOffset: number }): void
  (e: 'split', payload: { blockId: string; start: number; end: number }): void
  (e: 'merge-prev', payload: { blockId: string }): void
  (e: 'paste-text', payload: { blockId: string; start: number; end: number; text: string }): void
  (
    e: 'toggle-inline',
    payload: {
      blockId: string
      range: { start: number; end: number } | null
      flag: 'bold' | 'italic' | 'underline'
    },
  ): void
  (
    e: 'selection-change',
    payload: {
      blockId: string
      start: number
      end: number
      quote: string
      rect: DOMRect | null
    },
  ): void
  (e: 'activate', blockId: string): void
  (e: 'issue', id: string): void
  (e: 'accept-suggestion', id: string): void
  (e: 'reject-suggestion', id: string): void
}>()

const editorRef = ref<HTMLElement | null>(null)
const isComposing = ref(false)
const pendingCaretOffset = ref<{ start: number; end: number } | null>(null)

const blockComments = computed(() =>
  props.comments.filter((c) => c.blockId === props.block.id && !c.resolved),
)

const blockSuggestions = computed(() =>
  props.suggestions.filter((s) => s.blockId === props.block.id && s.status === 'pending'),
)

const suggestionsMap = computed(() => {
  const map = new Map<string, Suggestion>()
  for (const s of props.suggestions) {
    map.set(s.id, s)
  }
  return map
})

const placeholderText = computed(() => {
  if (props.readOnly) return ''
  if (props.block.kind === 'title') return '输入文档标题...'
  if (props.block.kind === 'heading') return '输入章节标题...'
  return '输入正文内容...'
})

const blockStyle = computed(() => {
  const fontSize = props.block.fontSize ?? defaultFontSizeForKind(props.block.kind)
  const lineHeight = props.block.lineHeight ?? defaultLineHeightForKind(props.block.kind)
  return {
    textAlign: props.block.align ?? (props.block.kind === 'title' ? 'center' : 'left'),
    fontSize: `${fontSize}px`,
    lineHeight: String(lineHeight),
    fontFamily: props.block.fontFamily || undefined,
    fontWeight:
      props.block.bold !== undefined
        ? props.block.bold
          ? '700'
          : '400'
        : props.block.kind === 'title' || props.block.kind === 'heading'
          ? '700'
          : '400',
    fontStyle: props.block.italic ? 'italic' : undefined,
    textDecoration: props.block.underline ? 'underline' : undefined,
    color: props.block.color || undefined,
  }
})

const segments = computed(() =>
  buildRenderSegments({
    block: props.block,
    comments: props.comments,
    suggestions: props.suggestions,
    showRevisions: props.showRevisions,
    searchRanges: props.searchRanges,
    flashRange: props.flashRange,
  }),
)

function renderDom(preserveSelection = true) {
  const el = editorRef.value
  if (!el || isComposing.value) return

  const isFocused = document.activeElement === el
  const savedRange =
    pendingCaretOffset.value ?? (preserveSelection && isFocused ? readSelectionOffsetsFromDom(el) : null)
  pendingCaretOffset.value = null

  syncEditableDom(el, segments.value, suggestionsMap.value, {
    readOnly: props.readOnly,
    activeIssueId: props.activeIssueId,
    onIssueClick: (id) => emit('issue', id),
    onAcceptSuggestion: (id) => emit('accept-suggestion', id),
    onRejectSuggestion: (id) => emit('reject-suggestion', id),
  })

  if (isFocused && savedRange) {
    restoreSelectionOffsetsInDom(el, savedRange.start, savedRange.end)
  }
}

function getSelectionBoundingRect(): DOMRect | null {
  const sel = window.getSelection?.()
  if (!sel || sel.rangeCount === 0) return null
  const range = sel.getRangeAt(0)
  if (!editorRef.value?.contains(range.commonAncestorContainer)) return null
  const rect = range.getBoundingClientRect?.()
  return rect && (rect.width > 0 || rect.height > 0) ? rect : null
}

function reportSelection() {
  const el = editorRef.value
  if (!el) return
  const offsets = readSelectionOffsetsFromDom(el)
  if (!offsets) return
  const s = Math.max(0, Math.min(props.block.text.length, offsets.start))
  const e = Math.max(s, Math.min(props.block.text.length, offsets.end))
  emit('selection-change', {
    blockId: props.block.id,
    start: s,
    end: e,
    quote: props.block.text.slice(s, e),
    rect: e > s ? getSelectionBoundingRect() : null,
  })
}

function commitDomText() {
  const el = editorRef.value
  if (!el || props.readOnly) return
  const offsets = readSelectionOffsetsFromDom(el)
  const newText = readPlainTextFromDom(el)
  const caret = offsets ? offsets.end : newText.length
  pendingCaretOffset.value = { start: caret, end: caret }
  if (newText !== props.block.text) {
    emit('text-change', {
      blockId: props.block.id,
      text: newText,
      caretOffset: caret,
    })
  } else {
    renderDom(true)
  }
}

function handleCompositionStart() {
  if (props.readOnly) return
  isComposing.value = true
}

function handleCompositionEnd() {
  if (props.readOnly) return
  isComposing.value = false
  commitDomText()
}

function handleInput() {
  if (props.readOnly || isComposing.value) return
  commitDomText()
}

function handleKeydown(event: KeyboardEvent) {
  if (props.readOnly) return
  if (event.isComposing || isComposing.value || event.keyCode === 229) return

  const el = editorRef.value
  if (!el) return
  const offsets = readSelectionOffsetsFromDom(el) ?? {
    start: props.block.text.length,
    end: props.block.text.length,
  }

  const isMod = event.ctrlKey || event.metaKey
  if (isMod && !event.altKey) {
    const lower = event.key.toLowerCase()
    if (lower === 'b' || lower === 'i' || lower === 'u') {
      event.preventDefault()
      const flag = lower === 'b' ? 'bold' : lower === 'i' ? 'italic' : 'underline'
      pendingCaretOffset.value = offsets
      emit('toggle-inline', {
        blockId: props.block.id,
        range: offsets.end > offsets.start ? offsets : null,
        flag,
      })
      return
    }
  }

  if (event.key === 'Enter' && !event.shiftKey && !isMod) {
    event.preventDefault()
    emit('split', {
      blockId: props.block.id,
      start: offsets.start,
      end: offsets.end,
    })
    return
  }

  if (event.key === 'Backspace' && !isMod && offsets.start === 0 && offsets.end === 0) {
    event.preventDefault()
    emit('merge-prev', { blockId: props.block.id })
  }
}

function handlePaste(event: ClipboardEvent) {
  if (props.readOnly) return
  event.preventDefault()
  const el = editorRef.value
  if (!el) return
  const pasted = event.clipboardData?.getData('text/plain') ?? ''
  if (!pasted) return
  const offsets = readSelectionOffsetsFromDom(el) ?? {
    start: props.block.text.length,
    end: props.block.text.length,
  }
  emit('paste-text', {
    blockId: props.block.id,
    start: offsets.start,
    end: offsets.end,
    text: pasted,
  })
}

function handleFocus() {
  emit('activate', props.block.id)
  reportSelection()
}

function focusAt(offset = 0, endOffset = offset) {
  const el = editorRef.value
  if (!el) return
  el.focus()
  restoreSelectionOffsetsInDom(el, offset, endOffset)
  reportSelection()
}

function handleDocumentSelectionChange() {
  const el = editorRef.value
  if (!el) return
  const sel = window.getSelection?.()
  if (!sel || sel.rangeCount === 0) return
  const range = sel.getRangeAt(0)
  if (el.contains(range.commonAncestorContainer)) {
    reportSelection()
  }
}

watch(
  () => [
    props.block,
    props.readOnly,
    props.showRevisions,
    props.comments,
    props.suggestions,
    props.searchRanges,
    props.flashRange,
    props.activeIssueId,
  ],
  () => {
    renderDom(true)
  },
  { deep: false },
)

onMounted(() => {
  renderDom(false)
  document.addEventListener('selectionchange', handleDocumentSelectionChange)
})

onBeforeUnmount(() => {
  document.removeEventListener('selectionchange', handleDocumentSelectionChange)
})

defineExpose({
  focusAt,
  getEditorElement: () => editorRef.value,
})
</script>

<template>
  <div
    class="doc-text-block-wrap"
    :class="[
      `doc-text-block-wrap--${block.kind}`,
      {
        'is-active': isActive,
        'is-readonly': readOnly,
        'is-empty': block.text.length === 0 && !isComposing,
      },
    ]"
    @click="emit('activate', block.id)"
  >
    <div
      ref="editorRef"
      class="doc-editable-surface"
      :class="`doc-editable-surface--${block.kind}`"
      :contenteditable="!readOnly"
      role="textbox"
      :aria-readonly="readOnly ? 'true' : 'false'"
      :aria-multiline="true"
      :aria-label="block.kind === 'title' ? '文档标题' : block.kind === 'heading' ? '章节标题' : '正文段落'"
      :data-block-id="block.id"
      :data-placeholder="placeholderText"
      :style="blockStyle"
      spellcheck="false"
      @compositionstart="handleCompositionStart"
      @compositionend="handleCompositionEnd"
      @input="handleInput"
      @keydown="handleKeydown"
      @paste="handlePaste"
      @focus="handleFocus"
      @mouseup="reportSelection"
      @keyup="reportSelection"
    />

    <div
      v-if="blockComments.length > 0 || (showRevisions && blockSuggestions.length > 0)"
      class="doc-block-margin-pills"
      contenteditable="false"
    >
      <button
        v-if="showRevisions && blockSuggestions.length > 0"
        type="button"
        class="doc-margin-pill doc-margin-pill--revision"
        :title="`该段有 ${blockSuggestions.length} 处待处理修订`"
        :aria-label="`查看修订 ${blockSuggestions.length} 处`"
        @click.stop="emit('issue', blockSuggestions[0]!.id)"
      >
        修订 {{ blockSuggestions.length }}
      </button>
      <button
        v-if="blockComments.length > 0"
        type="button"
        class="doc-margin-pill doc-margin-pill--comment"
        :title="`${blockComments[0]!.author}: ${blockComments[0]!.text}`"
        :aria-label="`查看批注 ${blockComments.length} 条`"
        @click.stop="emit('issue', blockComments[0]!.id)"
      >
        批注 {{ blockComments.length }}
      </button>
    </div>
  </div>
</template>

<style scoped lang="scss">
.doc-text-block-wrap {
  position: relative;
  min-width: 0;
  border-radius: var(--radius-sm);
  transition: background-color var(--motion-duration-fast) ease;

  &.is-active:not(.is-readonly) {
    background: color-mix(in srgb, var(--brand-primary) 3%, transparent);
  }

  &--title {
    margin-bottom: 10px;
  }

  &--heading {
    margin-top: 8px;
    margin-bottom: 4px;
  }
}

.doc-editable-surface {
  position: relative;
  width: 100%;
  min-height: 1.6em;
  padding: 2px 4px;
  box-sizing: border-box;
  outline: none;
  white-space: pre-wrap;
  word-break: break-word;
  overflow-wrap: anywhere;
  color: var(--text-primary);
  cursor: text;

  &[aria-readonly='true'] {
    cursor: default;
  }

  &:focus-visible {
    border-radius: var(--radius-sm);
    box-shadow: var(--focus-ring);
  }
}

.doc-text-block-wrap.is-empty .doc-editable-surface:not(:focus)::before,
.doc-text-block-wrap.is-empty .doc-editable-surface:empty::before {
  content: attr(data-placeholder);
  color: var(--text-disabled);
  pointer-events: none;
  font-weight: 400;
}

.doc-editable-surface :deep(.doc-run--deletion) {
  background: var(--status-danger-soft);
  color: var(--status-danger);
  border-radius: 3px;
  padding-inline: 2px;
  cursor: pointer;
}

.doc-editable-surface :deep(.doc-run--deletion.is-active-issue) {
  outline: 1.5px solid var(--status-danger);
}

.doc-editable-surface :deep(.doc-run--comment) {
  background: var(--status-warning-soft);
  border-bottom: 2px solid var(--status-warning);
  border-radius: 2px;
  cursor: pointer;
}

.doc-editable-surface :deep(.doc-run--comment.is-active-issue) {
  outline: 1.5px solid var(--status-warning);
}

.doc-editable-surface :deep(.doc-run--search) {
  background: var(--status-info-soft);
  border-bottom: 1.5px solid var(--status-info);
}

.doc-editable-surface :deep(.doc-run--search-active) {
  background: rgb(var(--brand-primary-rgb) / 0.24);
  outline: 1.5px solid var(--brand-primary);
  border-radius: 2px;
}

.doc-editable-surface :deep(.doc-run--flashed) {
  background: rgb(var(--brand-primary-rgb) / 0.2);
  border-radius: 3px;
}

.doc-editable-surface :deep(.doc-revision-chip) {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin-inline: 3px;
  padding: 1px 6px;
  border-radius: var(--radius-sm);
  border: 1px solid color-mix(in srgb, var(--status-success) 36%, transparent);
  background: var(--status-success-soft);
  color: var(--status-success);
  font-size: 0.92em;
  line-height: 1.35;
  vertical-align: baseline;
  cursor: pointer;
  user-select: none;
}

.doc-editable-surface :deep(.doc-revision-chip.is-active-issue) {
  box-shadow: var(--focus-ring);
  border-color: var(--status-success);
}

.doc-editable-surface :deep(.doc-revision-chip__replacement) {
  text-decoration: none;
  font-weight: 600;
}

.doc-editable-surface :deep(.doc-revision-chip__actions) {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  margin-left: 2px;
}

.doc-editable-surface :deep(.doc-revision-chip__btn) {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  padding: 0;
  border: 1px solid transparent;
  border-radius: 4px;
  background: var(--surface-solid-control);
  font-size: 11px;
  font-weight: 700;
  line-height: 1;
  cursor: pointer;
}

.doc-editable-surface :deep(.doc-revision-chip__btn--accept) {
  color: var(--status-success);

  &:hover {
    background: var(--status-success);
    color: var(--text-inverse);
  }
}

.doc-editable-surface :deep(.doc-revision-chip__btn--reject) {
  color: var(--status-danger);

  &:hover {
    background: var(--status-danger);
    color: var(--text-inverse);
  }
}

.doc-block-margin-pills {
  position: absolute;
  top: 2px;
  right: -70px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  width: 64px;
}

.doc-margin-pill {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 2px 6px;
  border-radius: var(--radius-pill);
  font-size: 11px;
  font-weight: 600;
  line-height: 16px;
  cursor: pointer;
  white-space: nowrap;
  border: 1px solid transparent;

  &--revision {
    background: var(--status-danger-soft);
    color: var(--status-danger);
    border-color: color-mix(in srgb, var(--status-danger) 28%, transparent);
  }

  &--comment {
    background: var(--status-warning-soft);
    color: var(--status-warning);
    border-color: color-mix(in srgb, var(--status-warning) 28%, transparent);
  }
}
</style>
