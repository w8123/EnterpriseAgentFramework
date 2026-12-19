<script setup lang="ts">
import { computed, ref } from 'vue'
import type { Block, DocComment, Suggestion } from '../types'
import { cloneCells } from './immutableDoc'

const props = defineProps<{
  block: Block
  readOnly: boolean
  showRevisions: boolean
  comments: DocComment[]
  suggestions: Suggestion[]
  isActive: boolean
  flashed: boolean
}>()

const emit = defineEmits<{
  (e: 'cell-change', payload: { blockId: string; row: number; col: number; value: string }): void
  (e: 'insert-row', payload: { blockId: string; afterRow: number }): void
  (e: 'remove-row', payload: { blockId: string; row: number }): void
  (e: 'insert-col', payload: { blockId: string; afterCol: number }): void
  (e: 'remove-col', payload: { blockId: string; col: number }): void
  (e: 'remove-block', blockId: string): void
  (e: 'activate', blockId: string): void
  (e: 'issue', id: string): void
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
}>()

const activeRow = ref(0)
const activeCol = ref(0)
const composingCell = ref<string | null>(null)

const normalizedCells = computed(() => cloneCells(props.block.cells))
const rowCount = computed(() => normalizedCells.value.length)
const colCount = computed(() => normalizedCells.value[0]?.length ?? 1)

const blockComments = computed(() =>
  props.comments.filter((c) => c.blockId === props.block.id && !c.resolved),
)

const blockSuggestions = computed(() =>
  props.suggestions.filter((s) => s.blockId === props.block.id && s.status === 'pending'),
)

function cellOffsetBase(targetRow: number, targetCol: number): number {
  let offset = 0
  for (let r = 0; r < normalizedCells.value.length; r += 1) {
    const row = normalizedCells.value[r]!
    for (let c = 0; c < row.length; c += 1) {
      if (r === targetRow && c === targetCol) return offset
      offset += (row[c]?.length ?? 0) + 1
    }
  }
  return offset
}

function handleCellFocus(row: number, col: number) {
  activeRow.value = row
  activeCol.value = col
  emit('activate', props.block.id)
}

function handleCellInput(row: number, col: number, event: Event) {
  if (props.readOnly) return
  if (composingCell.value === `${row}:${col}`) return
  const target = event.target as HTMLTextAreaElement
  emit('cell-change', {
    blockId: props.block.id,
    row,
    col,
    value: target.value,
  })
}

function handleCompositionEnd(row: number, col: number, event: CompositionEvent) {
  composingCell.value = null
  if (props.readOnly) return
  const target = event.target as HTMLTextAreaElement
  emit('cell-change', {
    blockId: props.block.id,
    row,
    col,
    value: target.value,
  })
}

function handleCellSelect(row: number, col: number, event: Event) {
  const target = event.target as HTMLTextAreaElement
  const startLocal = target.selectionStart ?? 0
  const endLocal = target.selectionEnd ?? startLocal
  const base = cellOffsetBase(row, col)
  const quote = target.value.slice(startLocal, endLocal)
  emit('selection-change', {
    blockId: props.block.id,
    start: base + startLocal,
    end: base + endLocal,
    quote,
    rect: endLocal > startLocal ? target.getBoundingClientRect() : null,
  })
}
</script>

<template>
  <div
    class="doc-table-block"
    :class="{ 'is-active': isActive, 'is-flashed': flashed }"
    :data-block-id="block.id"
    @click="emit('activate', block.id)"
  >
    <div v-if="isActive && !readOnly" class="doc-table-toolbar" role="toolbar" aria-label="表格操作">
      <button
        type="button"
        class="doc-table-toolbar__btn"
        @click.stop="emit('insert-row', { blockId: block.id, afterRow: activeRow })"
      >
        + 插入行
      </button>
      <button
        type="button"
        class="doc-table-toolbar__btn"
        :disabled="rowCount <= 1"
        @click.stop="emit('remove-row', { blockId: block.id, row: activeRow })"
      >
        - 删除行
      </button>
      <span class="doc-table-toolbar__sep" aria-hidden="true" />
      <button
        type="button"
        class="doc-table-toolbar__btn"
        @click.stop="emit('insert-col', { blockId: block.id, afterCol: activeCol })"
      >
        + 插入列
      </button>
      <button
        type="button"
        class="doc-table-toolbar__btn"
        :disabled="colCount <= 1"
        @click.stop="emit('remove-col', { blockId: block.id, col: activeCol })"
      >
        - 删除列
      </button>
      <span class="doc-table-toolbar__sep" aria-hidden="true" />
      <button
        type="button"
        class="doc-table-toolbar__btn doc-table-toolbar__btn--danger"
        aria-label="删除表格"
        @click.stop="emit('remove-block', block.id)"
      >
        删除表格
      </button>
    </div>

    <div class="doc-table-scroll">
      <table class="doc-table">
        <tbody>
          <tr
            v-for="(row, rIdx) in normalizedCells"
            :key="rIdx"
            :class="{ 'doc-table__header-row': rIdx === 0 }"
          >
            <td
              v-for="(cell, cIdx) in row"
              :key="cIdx"
              class="doc-table__cell"
              :class="{ 'is-focused': isActive && activeRow === rIdx && activeCol === cIdx }"
            >
              <textarea
                class="doc-table__input"
                :value="cell"
                :readonly="readOnly"
                rows="1"
                :aria-label="`表格第 ${rIdx + 1} 行第 ${cIdx + 1} 列`"
                @focus="handleCellFocus(rIdx, cIdx)"
                @compositionstart="composingCell = `${rIdx}:${cIdx}`"
                @compositionend="handleCompositionEnd(rIdx, cIdx, $event)"
                @input="handleCellInput(rIdx, cIdx, $event)"
                @mouseup="handleCellSelect(rIdx, cIdx, $event)"
                @keyup="handleCellSelect(rIdx, cIdx, $event)"
              />
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <div
      v-if="blockComments.length > 0 || (showRevisions && blockSuggestions.length > 0)"
      class="doc-table-issues"
    >
      <button
        v-for="sug in showRevisions ? blockSuggestions : []"
        :key="sug.id"
        type="button"
        class="doc-table-issue-chip doc-table-issue-chip--revision"
        @click.stop="emit('issue', sug.id)"
      >
        修订建议：{{ sug.title || sug.reason || sug.replacement }}
      </button>
      <button
        v-for="comment in blockComments"
        :key="comment.id"
        type="button"
        class="doc-table-issue-chip doc-table-issue-chip--comment"
        @click.stop="emit('issue', comment.id)"
      >
        批注（{{ comment.author }}）：{{ comment.text }}
      </button>
    </div>
  </div>
</template>

<style scoped lang="scss">
.doc-table-block {
  position: relative;
  margin-block: 6px;
  border-radius: var(--radius-sm);

  &.is-flashed {
    box-shadow: var(--focus-ring);
  }
}

.doc-table-toolbar {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
  margin-bottom: 6px;
  padding: 4px 8px;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-readable);
  background: var(--surface-solid-control);
}

.doc-table-toolbar__btn {
  padding: 3px 8px;
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--text-primary);
  font-size: 12px;
  line-height: 18px;
  cursor: pointer;

  &:hover:not(:disabled) {
    background: var(--surface-hover);
  }

  &:disabled {
    color: var(--text-disabled);
    cursor: not-allowed;
  }

  &--danger {
    color: var(--status-danger);
  }
}

.doc-table-toolbar__sep {
  width: 1px;
  height: 14px;
  background: var(--border-divider);
}

.doc-table-scroll {
  width: 100%;
  overflow-x: auto;
}

.doc-table {
  width: 100%;
  border-collapse: collapse;
  table-layout: fixed;
  border: 1px solid var(--border-readable);
}

.doc-table__header-row .doc-table__cell {
  background: var(--surface-reading-header);
}

.doc-table__header-row .doc-table__input {
  font-weight: 600;
}

.doc-table__cell {
  border: 1px solid var(--border-readable);
  padding: 0;
  vertical-align: top;

  &.is-focused {
    background: color-mix(in srgb, var(--brand-primary) 6%, transparent);
  }
}

.doc-table__input {
  display: block;
  width: 100%;
  min-height: 34px;
  padding: 7px 10px;
  box-sizing: border-box;
  border: 0;
  outline: none;
  resize: vertical;
  background: transparent;
  color: var(--text-primary);
  font-family: var(--font-family-sans);
  font-size: 13.5px;
  line-height: 1.5;
}

.doc-table-issues {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 6px;
}

.doc-table-issue-chip {
  padding: 2px 8px;
  border-radius: var(--radius-pill);
  font-size: 12px;
  cursor: pointer;
  border: 1px solid transparent;

  &--revision {
    background: var(--status-danger-soft);
    color: var(--status-danger);
  }

  &--comment {
    background: var(--status-warning-soft);
    color: var(--status-warning);
  }
}
</style>
