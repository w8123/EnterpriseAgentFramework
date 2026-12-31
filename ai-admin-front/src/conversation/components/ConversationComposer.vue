<template>
  <form
    class="reachai-composer"
    data-reachai-part="composer"
    :class="{
      'is-disabled': disabled,
      'reachai-composer--embed': surface === 'embed',
    }"
    novalidate
    @submit.prevent="onSubmit"
  >
    <div class="reachai-composer__box" data-reachai-part="composer-box">
      <slot name="above" />
      <div v-if="surface === 'embed'" class="reachai-composer__capsule-row">
        <div v-if="$slots['actions-start']" class="reachai-composer__actions-start">
          <slot name="actions-start" />
        </div>
        <textarea
          ref="inputEl"
          v-model="draft"
          class="reachai-composer__input resize-none"
          rows="1"
          :placeholder="placeholder"
          :disabled="disabled"
          :aria-label="placeholder"
          @input="syncEmbedHeight"
          @keydown="onKeydown"
        />
        <div class="reachai-composer__buttons">
          <button
            v-if="showStop"
            type="button"
            class="reachai-composer__stop"
            aria-label="停止"
            title="停止"
            @click="$emit('stop')"
          >
            <svg width="11" height="11" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><rect x="4" y="4" width="16" height="16" rx="3" /></svg>
          </button>
          <button
            v-else
            type="submit"
            class="reachai-composer__send"
            :disabled="disabled || !draft.trim()"
            aria-label="发送"
            title="发送"
          >
            <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.3" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M12 19V5" />
              <path d="m5 12 7-7 7 7" />
            </svg>
          </button>
        </div>
      </div>
      <template v-else>
        <textarea
          ref="inputEl"
          v-model="draft"
          class="reachai-composer__input resize-none"
          rows="2"
          :placeholder="placeholder"
          :disabled="disabled"
          :aria-label="placeholder"
          @keydown="onKeydown"
        />
        <div class="reachai-composer__actions">
          <div class="reachai-composer__actions-start">
            <slot name="actions-start" />
            <span class="reachai-composer__hint"><kbd>Ctrl</kbd><b>+</b><kbd>Enter</kbd><em>发送</em></span>
          </div>
          <div class="reachai-composer__buttons">
            <button
              v-if="showStop"
              type="button"
              class="reachai-composer__stop"
              @click="$emit('stop')"
            >
              停止
            </button>
            <button
              type="submit"
              class="reachai-composer__send"
              :class="{ 'is-busy': showStop }"
              :disabled="disabled || !draft.trim()"
            >
              {{ showStop ? '思考中' : '发送' }}
            </button>
          </div>
        </div>
      </template>
    </div>
  </form>
</template>

<script setup lang="ts">
import { inject, nextTick, onMounted, ref } from 'vue'
import { conversationDraft } from '../core/conversationDraft'

const props = withDefaults(defineProps<{
  placeholder?: string
  disabled?: boolean
  showStop?: boolean
  surface?: 'admin' | 'embed'
}>(), {
  placeholder: '输入消息',
  disabled: false,
  showStop: false,
  surface: 'admin',
})

const emit = defineEmits<{
  send: [text: string]
  stop: []
}>()

const draft = inject(conversationDraft, null) ?? ref('')
const inputEl = ref<HTMLTextAreaElement | null>(null)
onMounted(() => { if (draft.value) syncEmbedHeight() })

function syncEmbedHeight() {
  if (props.surface !== 'embed') return
  const el = inputEl.value
  if (!el) return
  el.style.height = 'auto'
  if (el.scrollHeight > 24) {
    el.style.height = `${Math.min(el.scrollHeight, 112)}px`
  }
}

function onSubmit() {
  const text = draft.value.trim()
  if (props.disabled || !text) return
  emit('send', text)
  draft.value = ''
  if (props.surface === 'embed' && inputEl.value) {
    inputEl.value.style.height = 'auto'
  }
}

function onKeydown(event: KeyboardEvent) {
  if (event.isComposing) return
  if ((event.ctrlKey || event.metaKey) && event.key === 'Enter') {
    event.preventDefault()
    onSubmit()
    return
  }
  if (props.surface === 'embed' && event.key === 'Enter' && !event.shiftKey && !event.altKey) {
    event.preventDefault()
    onSubmit()
  }
}

defineExpose({
  focus() {
    inputEl.value?.focus()
  },
  setValue(value: string) {
    draft.value = value
    void nextTick(syncEmbedHeight)
  },
})
</script>

<style scoped>
.reachai-composer {
  display: flex;
  flex: 0 0 auto;
  flex-direction: column;
  gap: 0;
  margin: 0;
  padding: var(--reachai-chat-composer-padding, 12px 16px 14px);
  border-top: 1px solid var(--reachai-chat-glass-border, rgb(255 255 255 / 0.72));
  background: var(--reachai-chat-glass-composer);
  box-shadow:
    var(--reachai-chat-glass-highlight),
    var(--reachai-chat-glass-shadow-composer);
  -webkit-backdrop-filter: var(--reachai-chat-glass-blur-composer);
  backdrop-filter: var(--reachai-chat-glass-blur-composer);
  transition: box-shadow 160ms ease, border-color 160ms ease;
}

.reachai-composer:focus-within {
  border-top-color: rgb(var(--reachai-chat-primary-rgb, 99 102 241) / 0.28);
  box-shadow:
    var(--reachai-chat-glass-highlight),
    var(--reachai-chat-glass-focus-ring),
    var(--reachai-chat-glass-shadow-composer);
}

.reachai-composer.is-disabled {
  box-shadow: var(--reachai-chat-glass-inset-edge);
}

.reachai-composer.is-disabled .reachai-composer__send {
  filter: saturate(0.72);
  opacity: 0.55;
}

.reachai-composer__input {
  width: 100%;
  min-height: 56px;
  resize: none;
  border: 0;
  border-radius: 0;
  padding: 10px 4px;
  font: inherit;
  font-size: 13px;
  font-weight: 500;
  line-height: 1.6;
  color: var(--reachai-chat-text, #1e293b);
  background: transparent;
  box-shadow: none;
}

.reachai-composer__input::placeholder {
  color: var(--reachai-chat-text-muted, #64748b);
  opacity: 1;
}

.reachai-composer__input:focus {
  outline: none;
}

.reachai-composer__input:disabled {
  cursor: not-allowed;
  opacity: 1;
  color: var(--reachai-chat-text-secondary, #526176);
}

.reachai-composer__actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-top: 10px;
  border-top: 1px solid var(--reachai-chat-glass-border-soft, rgb(115 133 172 / 0.14));
}

.reachai-composer__hint {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--reachai-chat-text-muted, #5b6b69);
  font-size: 11px;
  font-weight: 650;
}

.reachai-composer__hint kbd {
  padding: 1px 5px;
  border-radius: 4px;
  border: 1px solid var(--reachai-chat-glass-border-soft);
  background: var(--reachai-chat-glass-control);
  font: inherit;
  font-size: 10px;
}

.reachai-composer__hint b {
  font-weight: 700;
}

.reachai-composer__hint em {
  font-style: normal;
  margin-left: 2px;
}

.reachai-composer__buttons {
  display: flex;
  gap: 8px;
  align-items: center;
}

.reachai-composer__send,
.reachai-composer__stop {
  border: none;
  border-radius: 13px;
  padding: 8px 16px;
  font: inherit;
  font-size: 13px;
  font-weight: 650;
  cursor: pointer;
}

.reachai-composer__send {
  min-width: 94px;
  color: var(--reachai-chat-primary-contrast, #fff);
  background: linear-gradient(
    135deg,
    var(--reachai-chat-primary-soft, #818cf8),
    var(--reachai-chat-primary, #6366f1)
  );
  box-shadow: 0 10px 24px rgb(var(--reachai-chat-primary-rgb, 99 102 241) / 0.22);
}

.reachai-composer__send:disabled {
  opacity: 0.55;
  cursor: not-allowed;
  box-shadow: none;
}

.reachai-composer__send.is-busy {
  opacity: 0.92;
}

.reachai-composer__stop {
  background: transparent;
  border: 1px solid var(--reachai-chat-glass-border-soft);
  color: var(--reachai-chat-text);
}

.reachai-composer__box {
  position: relative;
  display: flex;
  flex-direction: column;
}

.reachai-composer__actions-start {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

/* Embed 紧凑单行胶囊输入框：左侧精巧附件图标 + 自适应输入区 + 右侧圆角上箭头发送钮 */
.reachai-composer--embed {
  padding: var(--reachai-chat-composer-padding, 6px 12px 12px);
  border-top: 0;
  background: transparent;
  box-shadow: none;
  -webkit-backdrop-filter: none;
  backdrop-filter: none;
}

.reachai-composer--embed:focus-within {
  border-top-color: transparent;
  box-shadow: none;
}

.reachai-composer--embed .reachai-composer__box {
  padding: 5px 7px 5px 8px;
  gap: 4px;
  border: 1px solid var(--reachai-chat-border-strong, rgb(15 23 42 / 0.14));
  border-radius: calc(var(--reachai-chat-card-radius, 12px) + 2px);
  background: var(--reachai-chat-surface, #ffffff);
  box-shadow: 0 2px 8px rgb(15 23 42 / 0.04);
  transition: border-color 140ms ease, box-shadow 140ms ease;
}

.reachai-composer--embed .reachai-composer__box:focus-within {
  border-color: var(--reachai-chat-primary, #6366f1);
  box-shadow: 0 0 0 3px rgb(var(--reachai-chat-primary-rgb, 99 102 241) / 0.12);
}

.reachai-composer--embed .reachai-composer__capsule-row {
  display: flex;
  align-items: flex-end;
  gap: 6px;
  min-width: 0;
}

.reachai-composer--embed .reachai-composer__actions-start {
  flex: 0 0 auto;
  height: 30px;
}

.reachai-composer--embed .reachai-composer__input,
.reachai-conversation--compact .reachai-composer--embed .reachai-composer__input {
  flex: 1 1 auto;
  min-width: 0;
  min-height: 30px;
  max-height: 112px;
  padding: 5px 2px;
  font-size: 13px;
  font-weight: 450;
  line-height: 1.5;
  overflow-y: auto;
}

.reachai-composer--embed .reachai-composer__buttons {
  flex: 0 0 auto;
  height: 30px;
}

.reachai-composer--embed .reachai-composer__send,
.reachai-conversation--compact .reachai-composer--embed .reachai-composer__send {
  display: grid;
  place-items: center;
  min-width: 30px;
  width: 30px;
  height: 30px;
  padding: 0;
  border-radius: 8px;
  background: var(--reachai-chat-primary, #6366f1);
  color: var(--reachai-chat-primary-contrast, #ffffff);
  box-shadow: 0 2px 6px rgb(var(--reachai-chat-primary-rgb, 99 102 241) / 0.26);
}

.reachai-composer--embed .reachai-composer__send:hover:not(:disabled) {
  background: var(--reachai-chat-primary-deep, #4f46e5);
}

.reachai-composer--embed .reachai-composer__send:disabled,
.reachai-composer--embed.is-disabled .reachai-composer__send {
  opacity: 1;
  filter: none;
  box-shadow: none;
  background: var(--reachai-chat-surface-muted, #f1f5f9);
  color: var(--reachai-chat-text-muted, #94a3b8);
}

.reachai-composer--embed .reachai-composer__stop {
  display: grid;
  place-items: center;
  width: 30px;
  height: 30px;
  padding: 0;
  border-radius: 8px;
  border: 1px solid var(--reachai-chat-border-strong, rgb(15 23 42 / 0.14));
  background: var(--reachai-chat-surface-muted, #f1f5f9);
  color: var(--reachai-chat-text, #0f172a);
}

.reachai-conversation--compact .reachai-composer__input {
  min-height: 44px;
  font-size: 13px;
}

.reachai-conversation--compact .reachai-composer__send {
  min-width: 72px;
  padding: 7px 12px;
  border-radius: 10px;
}
</style>
