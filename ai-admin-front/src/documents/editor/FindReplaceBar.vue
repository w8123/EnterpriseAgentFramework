<script setup lang="ts">
import { nextTick, ref, watch } from 'vue'
import { ArrowDown, ArrowUp, Close } from '@element-plus/icons-vue'

const props = defineProps<{
  visible: boolean
  readOnly: boolean
  query: string
  replacement: string
  caseSensitive: boolean
  currentIndex: number
  totalMatches: number
}>()

const emit = defineEmits<{
  (e: 'update:query', value: string): void
  (e: 'update:replacement', value: string): void
  (e: 'update:caseSensitive', value: boolean): void
  (e: 'next'): void
  (e: 'prev'): void
  (e: 'replace-one'): void
  (e: 'replace-all'): void
  (e: 'close'): void
}>()

const findInputRef = ref<HTMLInputElement | null>(null)

watch(
  () => props.visible,
  async (open) => {
    if (open) {
      await nextTick()
      findInputRef.value?.focus()
      findInputRef.value?.select()
    }
  },
)

function focusInput() {
  findInputRef.value?.focus()
  findInputRef.value?.select()
}

defineExpose({ focusInput })
</script>

<template>
  <div
    v-if="visible"
    class="doc-find-bar glass-surface-panel"
    role="region"
    aria-label="查找与替换"
    @keydown.esc.stop.prevent="emit('close')"
  >
    <div class="doc-find-bar__row">
      <input
        ref="findInputRef"
        type="text"
        class="doc-find-bar__input"
        :value="query"
        placeholder="查找文档内容..."
        aria-label="查找内容"
        @input="emit('update:query', ($event.target as HTMLInputElement).value)"
        @keydown.enter.exact.prevent="emit('next')"
        @keydown.enter.shift.prevent="emit('prev')"
      />
      <button
        type="button"
        class="doc-find-bar__btn doc-find-bar__btn--case"
        :aria-pressed="caseSensitive"
        aria-label="区分大小写"
        title="区分大小写"
        @click="emit('update:caseSensitive', !caseSensitive)"
      >
        Aa
      </button>
      <span class="doc-find-bar__count" aria-live="polite">
        {{ totalMatches > 0 ? `${currentIndex + 1} / ${totalMatches}` : query ? '无匹配' : '0 / 0' }}
      </span>
      <button
        type="button"
        class="doc-find-bar__icon-btn"
        :disabled="totalMatches === 0"
        aria-label="上一个匹配"
        title="上一个 (Shift+Enter)"
        @click="emit('prev')"
      >
        <i class="rd-icon"><ArrowUp /></i>
      </button>
      <button
        type="button"
        class="doc-find-bar__icon-btn"
        :disabled="totalMatches === 0"
        aria-label="下一个匹配"
        title="下一个 (Enter)"
        @click="emit('next')"
      >
        <i class="rd-icon"><ArrowDown /></i>
      </button>
    </div>

    <div v-if="!readOnly" class="doc-find-bar__row">
      <input
        type="text"
        class="doc-find-bar__input"
        :value="replacement"
        placeholder="替换为..."
        aria-label="替换为"
        @input="emit('update:replacement', ($event.target as HTMLInputElement).value)"
        @keydown.enter.exact.prevent="emit('replace-one')"
      />
      <button
        type="button"
        class="doc-find-bar__btn"
        :disabled="totalMatches === 0"
        @click="emit('replace-one')"
      >
        替换
      </button>
      <button
        type="button"
        class="doc-find-bar__btn"
        :disabled="totalMatches === 0"
        @click="emit('replace-all')"
      >
        全部替换
      </button>
    </div>

    <button
      type="button"
      class="doc-find-bar__icon-btn doc-find-bar__close"
      aria-label="关闭查找与替换"
      title="关闭 (Esc)"
      @click="emit('close')"
    >
      <i class="rd-icon"><Close /></i>
    </button>
  </div>
</template>

<style scoped lang="scss">
.doc-find-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 12px;
  padding: 6px 12px;
  border-top: 0;
  border-inline: 0;
  border-radius: 0;
}

.doc-find-bar__row {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.doc-find-bar__input {
  width: 176px;
  max-width: 42vw;
  height: 28px;
  padding: 0 8px;
  border: 1px solid var(--border-readable);
  border-radius: var(--radius-sm);
  background: var(--surface-solid-control);
  color: var(--text-primary);
  font-size: 12.5px;
  outline: none;

  &:focus {
    border-color: var(--border-focus);
    box-shadow: var(--focus-ring);
  }
}

.doc-find-bar__count {
  min-width: 48px;
  color: var(--text-muted);
  font-size: 12px;
  text-align: center;
  white-space: nowrap;
}

.doc-find-bar__btn {
  height: 28px;
  padding: 0 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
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

  &[aria-pressed='true'] {
    background: var(--surface-reading-current);
    color: var(--brand-on-surface);
    border-color: color-mix(in srgb, var(--brand-primary) 34%, transparent);
    font-weight: 700;
  }

  &:disabled {
    color: var(--text-disabled);
    cursor: not-allowed;
  }

  &--case {
    padding: 0 7px;
    font-family: var(--font-family-mono);
  }
}

.doc-find-bar__icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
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

.doc-find-bar__close {
  margin-left: auto;
}
</style>
