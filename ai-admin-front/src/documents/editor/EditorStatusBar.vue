<script setup lang="ts">
import { ArrowLeft, ArrowRight, ZoomIn, ZoomOut } from '@element-plus/icons-vue'
import { ZOOM_PRESETS } from './constants'

defineProps<{
  title: string
  currentPage: number
  totalPages: number
  charCount: number
  pendingSuggestionsCount: number
  unresolvedCommentsCount: number
  showRevisions: boolean
  readOnly: boolean
  zoom: number
  fitWidth: boolean
}>()

const emit = defineEmits<{
  (e: 'select-page', page: number): void
  (e: 'set-zoom', zoom: number): void
  (e: 'step-zoom', delta: number): void
  (e: 'toggle-fit'): void
  (e: 'next-issue'): void
}>()
</script>

<template>
  <footer class="doc-statusbar glass-surface-frost" aria-label="文档状态栏">
    <div class="doc-statusbar__left">
      <div class="doc-statusbar__pager" role="group" aria-label="页码导航">
        <button
          type="button"
          class="doc-statusbar__icon-btn"
          :disabled="currentPage <= 1"
          aria-label="上一页"
          @click="emit('select-page', currentPage - 1)"
        >
          <i class="rd-icon"><ArrowLeft /></i>
        </button>
        <span class="doc-statusbar__page-text" aria-live="polite">
          第 {{ currentPage }} / {{ totalPages }} 页
        </span>
        <button
          type="button"
          class="doc-statusbar__icon-btn"
          :disabled="currentPage >= totalPages"
          aria-label="下一页"
          @click="emit('select-page', currentPage + 1)"
        >
          <i class="rd-icon"><ArrowRight /></i>
        </button>
      </div>

      <span class="doc-statusbar__sep" aria-hidden="true" />
      <span class="doc-statusbar__stat">{{ charCount }} 字</span>

      <button
        v-if="showRevisions && pendingSuggestionsCount > 0"
        type="button"
        class="doc-statusbar__pill doc-statusbar__pill--revision"
        aria-label="定位下一处待处理修订"
        @click="emit('next-issue')"
      >
        待审修订 {{ pendingSuggestionsCount }}
      </button>

      <button
        v-if="unresolvedCommentsCount > 0"
        type="button"
        class="doc-statusbar__pill doc-statusbar__pill--comment"
        aria-label="定位下一条未解决批注"
        @click="emit('next-issue')"
      >
        批注 {{ unresolvedCommentsCount }}
      </button>
    </div>

    <div class="doc-statusbar__right">
      <span v-if="title" class="doc-statusbar__title" :title="title">{{ title }}</span>
      <span class="doc-statusbar__mode">{{ readOnly ? '只读模式' : '编辑模式' }}</span>
      <span class="doc-statusbar__sep" aria-hidden="true" />

      <button
        type="button"
        class="doc-statusbar__fit-btn"
        :aria-pressed="fitWidth"
        aria-label="自适应页面宽度"
        @click="emit('toggle-fit')"
      >
        自适应
      </button>

      <button
        type="button"
        class="doc-statusbar__icon-btn"
        :disabled="zoom <= 0.5"
        aria-label="缩小页面"
        @click="emit('step-zoom', -0.1)"
      >
        <i class="rd-icon"><ZoomOut /></i>
      </button>

      <select
        class="doc-statusbar__zoom-select"
        aria-label="缩放比例"
        :value="zoom"
        @change="emit('set-zoom', Number(($event.target as HTMLSelectElement).value))"
      >
        <option v-if="!ZOOM_PRESETS.includes(zoom)" :value="zoom">
          {{ Math.round(zoom * 100) }}%
        </option>
        <option v-for="preset in ZOOM_PRESETS" :key="preset" :value="preset">
          {{ Math.round(preset * 100) }}%
        </option>
      </select>

      <button
        type="button"
        class="doc-statusbar__icon-btn"
        :disabled="zoom >= 1.5"
        aria-label="放大页面"
        @click="emit('step-zoom', 0.1)"
      >
        <i class="rd-icon"><ZoomIn /></i>
      </button>
    </div>
  </footer>
</template>

<style scoped lang="scss">
.doc-statusbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 6px 12px;
  padding: 4px 12px;
  border-bottom: 0;
  border-inline: 0;
  border-radius: 0;
  color: var(--text-secondary);
  font-size: 12px;
  min-width: 0;
}

.doc-statusbar__left,
.doc-statusbar__right,
.doc-statusbar__pager {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.doc-statusbar__page-text,
.doc-statusbar__stat,
.doc-statusbar__mode {
  white-space: nowrap;
}

.doc-statusbar__title {
  max-width: 180px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--text-muted);
}

.doc-statusbar__sep {
  width: 1px;
  height: 13px;
  background: var(--border-divider);
}

.doc-statusbar__icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  padding: 0;
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--text-secondary);
  cursor: pointer;

  &:hover:not(:disabled) {
    background: var(--surface-hover);
    color: var(--text-primary);
  }

  &:disabled {
    color: var(--text-disabled);
    cursor: not-allowed;
  }
}

.doc-statusbar__fit-btn {
  height: 22px;
  padding: 0 7px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--text-secondary);
  font-size: 11.5px;
  cursor: pointer;
  white-space: nowrap;

  &[aria-pressed='true'] {
    background: var(--surface-reading-current);
    color: var(--brand-on-surface);
    border-color: color-mix(in srgb, var(--brand-primary) 30%, transparent);
    font-weight: 600;
  }

  &:hover {
    background: var(--surface-hover);
  }
}

.doc-statusbar__zoom-select {
  height: 22px;
  padding: 0 4px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--surface-solid-control);
  color: var(--text-primary);
  font-size: 11.5px;
  outline: none;
}

.doc-statusbar__pill {
  height: 20px;
  padding: 0 7px;
  border: 1px solid transparent;
  border-radius: var(--radius-pill);
  font-size: 11px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;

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
