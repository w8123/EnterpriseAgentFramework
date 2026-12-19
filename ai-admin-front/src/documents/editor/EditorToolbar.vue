<script setup lang="ts">
import { ref } from 'vue'
import {
  Brush,
  ChatDotRound,
  DocumentAdd,
  Expand,
  Fold,
  Grid,
  Lock,
  MagicStick,
  Picture,
  RefreshLeft,
  RefreshRight,
  Scissor,
  Search,
} from '@element-plus/icons-vue'
import type { BlockKind } from '../types'
import {
  BLOCK_KIND_OPTIONS,
  FONT_FAMILY_OPTIONS,
  FONT_SIZE_OPTIONS,
  LINE_HEIGHT_OPTIONS,
  TEXT_COLOR_PRESETS,
} from './constants'

export interface ToolbarFormatState {
  kind: BlockKind
  isTextBlock: boolean
  fontFamily: string
  fontSize: number
  lineHeight: number
  align: 'left' | 'center' | 'right' | 'justify'
  bold: boolean
  italic: boolean
  underline: boolean
  color: string
}

defineProps<{
  readOnly: boolean
  sidebarOpen: boolean
  findOpen: boolean
  hasSelectionRange: boolean
  format: ToolbarFormatState
}>()

const emit = defineEmits<{
  (e: 'toggle-sidebar'): void
  (e: 'undo'): void
  (e: 'redo'): void
  (e: 'set-kind', kind: 'title' | 'heading' | 'paragraph'): void
  (e: 'set-font-family', family: string): void
  (e: 'set-font-size', size: number): void
  (e: 'step-font-size', delta: number): void
  (e: 'toggle-inline', flag: 'bold' | 'italic' | 'underline'): void
  (e: 'set-color', color: string): void
  (e: 'clear-format'): void
  (e: 'set-align', align: 'left' | 'center' | 'right' | 'justify'): void
  (e: 'set-line-height', lineHeight: number): void
  (e: 'insert-block', kind: 'paragraph' | 'heading' | 'table' | 'image' | 'pageBreak'): void
  (e: 'toggle-find'): void
  (e: 'comment'): void
  (e: 'ask'): void
}>()

const colorMenuOpen = ref(false)

function selectColor(color: string) {
  colorMenuOpen.value = false
  emit('set-color', color)
}
</script>

<template>
  <div class="doc-toolbar glass-surface-frost" role="toolbar" aria-label="文档排版工具栏">
    <!-- 侧栏与撤销重做 -->
    <div class="doc-toolbar__group">
      <button
        type="button"
        class="doc-toolbar__icon-btn"
        :aria-pressed="sidebarOpen"
        aria-label="切换缩略图与大纲"
        title="页面缩略图与文档大纲"
        @click="emit('toggle-sidebar')"
      >
        <i class="rd-icon"><component :is="sidebarOpen ? Fold : Expand" /></i>
      </button>
      <button
        type="button"
        class="doc-toolbar__icon-btn"
        :disabled="readOnly"
        aria-label="撤销"
        title="撤销 (Ctrl+Z)"
        @mousedown.prevent
        @click="emit('undo')"
      >
        <i class="rd-icon"><RefreshLeft /></i>
      </button>
      <button
        type="button"
        class="doc-toolbar__icon-btn"
        :disabled="readOnly"
        aria-label="重做"
        title="重做 (Ctrl+Y)"
        @mousedown.prevent
        @click="emit('redo')"
      >
        <i class="rd-icon"><RefreshRight /></i>
      </button>
    </div>

    <span class="doc-toolbar__divider" aria-hidden="true" />

    <!-- 标题样式、字体、字号 -->
    <div class="doc-toolbar__group">
      <select
        class="doc-toolbar__select doc-toolbar__select--kind"
        aria-label="段落样式"
        :disabled="readOnly || !format.isTextBlock"
        :value="format.isTextBlock ? format.kind : 'paragraph'"
        @change="
          emit(
            'set-kind',
            ($event.target as HTMLSelectElement).value as 'title' | 'heading' | 'paragraph',
          )
        "
      >
        <option v-for="opt in BLOCK_KIND_OPTIONS" :key="opt.value" :value="opt.value">
          {{ opt.label }}
        </option>
      </select>

      <select
        class="doc-toolbar__select doc-toolbar__select--font"
        aria-label="字体"
        :disabled="readOnly || !format.isTextBlock"
        :value="format.fontFamily"
        @change="emit('set-font-family', ($event.target as HTMLSelectElement).value)"
      >
        <option v-for="opt in FONT_FAMILY_OPTIONS" :key="opt.label" :value="opt.value">
          {{ opt.label }}
        </option>
      </select>

      <select
        class="doc-toolbar__select doc-toolbar__select--size"
        aria-label="字号"
        :disabled="readOnly || !format.isTextBlock"
        :value="format.fontSize"
        @change="emit('set-font-size', Number(($event.target as HTMLSelectElement).value))"
      >
        <option v-for="sz in FONT_SIZE_OPTIONS" :key="sz" :value="sz">{{ sz }}px</option>
      </select>

      <button
        type="button"
        class="doc-toolbar__icon-btn doc-toolbar__glyph-btn"
        :disabled="readOnly || !format.isTextBlock"
        aria-label="增大字号"
        title="增大字号"
        @mousedown.prevent
        @click="emit('step-font-size', 2)"
      >
        A+
      </button>
      <button
        type="button"
        class="doc-toolbar__icon-btn doc-toolbar__glyph-btn"
        :disabled="readOnly || !format.isTextBlock"
        aria-label="减小字号"
        title="减小字号"
        @mousedown.prevent
        @click="emit('step-font-size', -2)"
      >
        A-
      </button>
    </div>

    <span class="doc-toolbar__divider" aria-hidden="true" />

    <!-- 富文本字形样式 -->
    <div class="doc-toolbar__group">
      <button
        type="button"
        class="doc-toolbar__icon-btn doc-toolbar__glyph-btn doc-toolbar__glyph-btn--bold"
        :disabled="readOnly || !format.isTextBlock"
        :aria-pressed="format.bold"
        aria-label="加粗"
        title="加粗 (Ctrl+B)"
        @mousedown.prevent
        @click="emit('toggle-inline', 'bold')"
      >
        B
      </button>
      <button
        type="button"
        class="doc-toolbar__icon-btn doc-toolbar__glyph-btn doc-toolbar__glyph-btn--italic"
        :disabled="readOnly || !format.isTextBlock"
        :aria-pressed="format.italic"
        aria-label="斜体"
        title="斜体 (Ctrl+I)"
        @mousedown.prevent
        @click="emit('toggle-inline', 'italic')"
      >
        I
      </button>
      <button
        type="button"
        class="doc-toolbar__icon-btn doc-toolbar__glyph-btn doc-toolbar__glyph-btn--underline"
        :disabled="readOnly || !format.isTextBlock"
        :aria-pressed="format.underline"
        aria-label="下划线"
        title="下划线 (Ctrl+U)"
        @mousedown.prevent
        @click="emit('toggle-inline', 'underline')"
      >
        U
      </button>

      <!-- 文字颜色选择 -->
      <div class="doc-toolbar__color-wrap">
        <button
          type="button"
          class="doc-toolbar__icon-btn doc-toolbar__glyph-btn"
          :disabled="readOnly || !format.isTextBlock"
          :aria-expanded="colorMenuOpen"
          aria-label="文字颜色"
          title="文字颜色"
          @mousedown.prevent
          @click="colorMenuOpen = !colorMenuOpen"
        >
          <span class="doc-toolbar__color-icon">
            A
            <i
              class="doc-toolbar__color-bar"
              :style="{ backgroundColor: format.color || 'currentColor' }"
            />
          </span>
        </button>
        <div
          v-if="colorMenuOpen && !readOnly"
          class="doc-toolbar__color-popover glass-surface-overlay"
          role="menu"
          aria-label="选择文字颜色"
        >
          <button
            v-for="preset in TEXT_COLOR_PRESETS"
            :key="preset.label"
            type="button"
            class="doc-toolbar__color-swatch"
            :title="preset.label"
            :aria-label="preset.label"
            @mousedown.prevent
            @click="selectColor(preset.value)"
          >
            <span
              class="doc-toolbar__color-dot"
              :style="{ backgroundColor: preset.value || 'var(--text-primary)' }"
            />
            <span class="doc-toolbar__color-label">{{ preset.label }}</span>
          </button>
        </div>
      </div>

      <button
        type="button"
        class="doc-toolbar__icon-btn"
        :disabled="readOnly || !format.isTextBlock"
        aria-label="清除格式"
        title="清除格式"
        @mousedown.prevent
        @click="emit('clear-format')"
      >
        <i class="rd-icon"><Brush /></i>
      </button>
    </div>

    <span class="doc-toolbar__divider" aria-hidden="true" />

    <!-- 对齐与行高 -->
    <div class="doc-toolbar__group">
      <button
        type="button"
        class="doc-toolbar__icon-btn"
        :disabled="readOnly"
        :aria-pressed="format.align === 'left'"
        aria-label="左对齐"
        title="左对齐"
        @mousedown.prevent
        @click="emit('set-align', 'left')"
      >
        <svg viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round">
          <path d="M2 3.5h12M2 6.5h8M2 9.5h12M2 12.5h7" />
        </svg>
      </button>
      <button
        type="button"
        class="doc-toolbar__icon-btn"
        :disabled="readOnly"
        :aria-pressed="format.align === 'center'"
        aria-label="居中对齐"
        title="居中对齐"
        @mousedown.prevent
        @click="emit('set-align', 'center')"
      >
        <svg viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round">
          <path d="M2 3.5h12M4 6.5h8M2 9.5h12M4.5 12.5h7" />
        </svg>
      </button>
      <button
        type="button"
        class="doc-toolbar__icon-btn"
        :disabled="readOnly"
        :aria-pressed="format.align === 'right'"
        aria-label="右对齐"
        title="右对齐"
        @mousedown.prevent
        @click="emit('set-align', 'right')"
      >
        <svg viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round">
          <path d="M2 3.5h12M6 6.5h8M2 9.5h12M7 12.5h7" />
        </svg>
      </button>
      <button
        type="button"
        class="doc-toolbar__icon-btn"
        :disabled="readOnly || !format.isTextBlock"
        :aria-pressed="format.align === 'justify'"
        aria-label="两端对齐"
        title="两端对齐"
        @mousedown.prevent
        @click="emit('set-align', 'justify')"
      >
        <svg viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round">
          <path d="M2 3.5h12M2 6.5h12M2 9.5h12M2 12.5h12" />
        </svg>
      </button>

      <select
        class="doc-toolbar__select doc-toolbar__select--lh"
        aria-label="行距"
        title="段落行距"
        :disabled="readOnly || !format.isTextBlock"
        :value="format.lineHeight"
        @change="emit('set-line-height', Number(($event.target as HTMLSelectElement).value))"
      >
        <option v-for="lh in LINE_HEIGHT_OPTIONS" :key="lh.value" :value="lh.value">
          {{ lh.label }}
        </option>
      </select>
    </div>

    <span class="doc-toolbar__divider" aria-hidden="true" />

    <!-- 插入元素 -->
    <div class="doc-toolbar__group">
      <button
        type="button"
        class="doc-toolbar__icon-btn"
        :disabled="readOnly"
        aria-label="插入段落"
        title="插入正文段落"
        @mousedown.prevent
        @click="emit('insert-block', 'paragraph')"
      >
        <i class="rd-icon"><DocumentAdd /></i>
      </button>
      <button
        type="button"
        class="doc-toolbar__icon-btn"
        :disabled="readOnly"
        aria-label="插入表格"
        title="插入表格"
        @mousedown.prevent
        @click="emit('insert-block', 'table')"
      >
        <i class="rd-icon"><Grid /></i>
      </button>
      <button
        type="button"
        class="doc-toolbar__icon-btn"
        :disabled="readOnly"
        aria-label="插入图片"
        title="插入图片"
        @mousedown.prevent
        @click="emit('insert-block', 'image')"
      >
        <i class="rd-icon"><Picture /></i>
      </button>
      <button
        type="button"
        class="doc-toolbar__icon-btn"
        :disabled="readOnly"
        aria-label="插入分页符"
        title="插入分页符"
        @mousedown.prevent
        @click="emit('insert-block', 'pageBreak')"
      >
        <i class="rd-icon"><Scissor /></i>
      </button>
    </div>

    <span class="doc-toolbar__divider" aria-hidden="true" />

    <!-- 查找、批注与智能体联动 -->
    <div class="doc-toolbar__group doc-toolbar__group--end">
      <button
        type="button"
        class="doc-toolbar__icon-btn"
        :aria-pressed="findOpen"
        aria-label="查找与替换"
        title="查找与替换 (Ctrl+F)"
        @mousedown.prevent
        @click="emit('toggle-find')"
      >
        <i class="rd-icon"><Search /></i>
      </button>
      <button
        type="button"
        class="doc-toolbar__action-btn"
        :disabled="readOnly || !hasSelectionRange"
        aria-label="添加批注"
        title="对选中文本添加批注"
        @mousedown.prevent
        @click="emit('comment')"
      >
        <i class="rd-icon"><ChatDotRound /></i>
        <span>批注</span>
      </button>
      <button
        type="button"
        class="doc-toolbar__action-btn doc-toolbar__action-btn--brand"
        :disabled="!hasSelectionRange"
        aria-label="问智能体"
        title="带选区提问"
        @mousedown.prevent
        @click="emit('ask')"
      >
        <i class="rd-icon"><MagicStick /></i>
      </button>

      <span v-if="readOnly" class="doc-toolbar__readonly-badge" role="status">
        <i class="rd-icon"><Lock /></i>
        <span>只读</span>
      </span>
    </div>
  </div>
</template>

<style scoped lang="scss">
.doc-toolbar {
  position: relative;
  z-index: 12;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 6px;
  padding: 6px 10px;
  border-top: 0;
  border-inline: 0;
  border-radius: 0;
  min-width: 0;
}

.doc-toolbar__group {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 3px;
  min-width: 0;

  &--end {
    margin-left: auto;
  }
}

.doc-toolbar__divider {
  width: 1px;
  height: 18px;
  margin-inline: 2px;
  background: var(--border-divider);
  flex-shrink: 0;
}

.doc-toolbar__icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  padding: 0;
  border: 1px solid transparent;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--text-secondary);
  font-size: 14px;
  cursor: pointer;
  transition: background-color var(--motion-duration-fast) ease, color var(--motion-duration-fast) ease;

  &:hover:not(:disabled) {
    background: var(--surface-hover);
    color: var(--text-primary);
  }

  &[aria-pressed='true'] {
    background: var(--surface-reading-current);
    color: var(--brand-on-surface);
    border-color: color-mix(in srgb, var(--brand-primary) 26%, transparent);
  }

  &:focus-visible {
    outline: none;
    box-shadow: var(--focus-ring);
  }

  &:disabled {
    color: var(--text-disabled);
    cursor: not-allowed;
  }
}

.doc-toolbar__glyph-btn {
  font-family: var(--font-family-sans);
  font-size: 12.5px;
  font-weight: 600;

  &--bold {
    font-weight: 800;
  }

  &--italic {
    font-style: italic;
    font-family: Georgia, serif;
  }

  &--underline {
    text-decoration: underline;
  }
}

.doc-toolbar__select {
  height: 28px;
  padding: 0 6px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--surface-solid-control);
  color: var(--text-primary);
  font-size: 12.5px;
  outline: none;
  cursor: pointer;

  &:hover:not(:disabled) {
    border-color: var(--border-readable);
  }

  &:focus-visible {
    border-color: var(--border-focus);
    box-shadow: var(--focus-ring);
  }

  &:disabled {
    color: var(--text-disabled);
    background: var(--surface-solid-disabled);
    cursor: not-allowed;
  }

  &--kind {
    width: 98px;
  }

  &--font {
    width: 96px;
  }

  &--size {
    width: 64px;
  }

  &--lh {
    width: 74px;
  }
}

.doc-toolbar__color-wrap {
  position: relative;
}

.doc-toolbar__color-icon {
  display: inline-flex;
  flex-direction: column;
  align-items: center;
  line-height: 1;
  font-weight: 700;
  font-size: 12px;
}

.doc-toolbar__color-bar {
  display: block;
  width: 13px;
  height: 3px;
  margin-top: 1px;
  border-radius: 2px;
}

.doc-toolbar__color-popover {
  position: absolute;
  top: calc(100% + 6px);
  left: 0;
  z-index: 30;
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 124px;
  padding: 6px;
  border-radius: var(--radius-md);
}

.doc-toolbar__color-swatch {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 5px 8px;
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--text-primary);
  font-size: 12px;
  cursor: pointer;
  text-align: left;

  &:hover {
    background: var(--surface-hover);
  }
}

.doc-toolbar__color-dot {
  width: 12px;
  height: 12px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-readable);
  flex-shrink: 0;
}

.doc-toolbar__action-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 28px;
  padding: 0 9px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-pill);
  background: var(--surface-solid-control);
  color: var(--text-primary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;

  &:hover:not(:disabled) {
    border-color: var(--border-readable);
    background: var(--surface-hover);
  }

  &--brand:not(:disabled) {
    border-color: color-mix(in srgb, var(--brand-primary) 34%, transparent);
    background: var(--surface-reading-current);
    color: var(--brand-on-surface);
  }

  &:disabled {
    color: var(--text-disabled);
    opacity: 0.65;
    cursor: not-allowed;
  }
}

.doc-toolbar__readonly-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 24px;
  padding: 0 8px;
  border-radius: var(--radius-pill);
  background: var(--status-neutral-soft);
  color: var(--text-secondary);
  font-size: 11.5px;
  font-weight: 600;
}
</style>
