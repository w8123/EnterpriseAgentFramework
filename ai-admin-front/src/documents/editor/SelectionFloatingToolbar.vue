<script setup lang="ts">
import { ChatDotRound, MagicStick } from '@element-plus/icons-vue'
import type { Anchor } from '../types'

defineProps<{
  anchor: Anchor | null
  position: { left: number; top: number } | null
  readOnly: boolean
  bold: boolean
  italic: boolean
  underline: boolean
}>()

const emit = defineEmits<{
  (e: 'toggle-inline', flag: 'bold' | 'italic' | 'underline'): void
  (e: 'comment', anchor: Anchor): void
  (e: 'ask', anchor: Anchor): void
}>()
</script>

<template>
  <div
    v-if="anchor && anchor.end > anchor.start && position"
    class="doc-floating-bar glass-surface-overlay"
    role="toolbar"
    aria-label="选区快捷操作"
    :style="{ left: `${position.left}px`, top: `${position.top}px` }"
    @mousedown.prevent
  >
    <template v-if="!readOnly">
      <button
        type="button"
        class="doc-floating-bar__fmt"
        :aria-pressed="bold"
        aria-label="选区加粗"
        @click="emit('toggle-inline', 'bold')"
      >
        <strong>B</strong>
      </button>
      <button
        type="button"
        class="doc-floating-bar__fmt"
        :aria-pressed="italic"
        aria-label="选区斜体"
        @click="emit('toggle-inline', 'italic')"
      >
        <em>I</em>
      </button>
      <button
        type="button"
        class="doc-floating-bar__fmt"
        :aria-pressed="underline"
        aria-label="选区下划线"
        @click="emit('toggle-inline', 'underline')"
      >
        <u>U</u>
      </button>
      <span class="doc-floating-bar__sep" aria-hidden="true" />
    </template>

    <button
      type="button"
      class="doc-floating-bar__action"
      aria-label="对选中内容添加批注"
      v-if="!readOnly"
      @click="emit('comment', anchor)"
    >
      <i class="rd-icon"><ChatDotRound /></i>
      <span>批注</span>
    </button>

    <button
      type="button"
      class="doc-floating-bar__action doc-floating-bar__action--brand"
      aria-label="对选中内容问智能体"
      title="带选区提问"
      @click="emit('ask', anchor)"
    >
      <i class="rd-icon"><MagicStick /></i>
    </button>
  </div>
</template>

<style scoped lang="scss">
.doc-floating-bar {
  position: absolute;
  z-index: 25;
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 4px 6px;
  border-radius: var(--radius-pill);
  transform: translate(-50%, -100%);
  white-space: nowrap;
}

.doc-floating-bar__fmt {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  padding: 0;
  border: 0;
  border-radius: var(--radius-pill);
  background: transparent;
  color: var(--text-primary);
  font-size: 12.5px;
  cursor: pointer;

  &:hover {
    background: var(--surface-hover);
  }

  &[aria-pressed='true'] {
    background: var(--surface-reading-current);
    color: var(--brand-on-surface);
  }
}

.doc-floating-bar__sep {
  width: 1px;
  height: 15px;
  margin-inline: 2px;
  background: var(--border-divider);
}

.doc-floating-bar__action {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 26px;
  padding: 0 9px;
  border: 0;
  border-radius: var(--radius-pill);
  background: transparent;
  color: var(--text-primary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;

  &:hover {
    background: var(--surface-hover);
  }

  &--brand {
    color: var(--brand-on-surface);
    background: var(--surface-reading-current);
    font-weight: 600;
  }
}
</style>
