<template>
  <div v-if="visible" class="eaf-shortcuts" role="region" :aria-label="t.region">
    <div v-if="tips.length" class="eaf-shortcuts__tips">
      <div v-for="tip in tips" :key="`tip-${tip.id}`" class="eaf-shortcuts__tip" role="note">
        <strong>{{ t.tip }}</strong>{{ tip.title }}：{{ tip.advice }}
      </div>
      <button
        v-if="!shortcuts.length"
        type="button"
        class="eaf-shortcuts__close eaf-shortcuts__close--tips"
        :aria-label="t.close"
        :title="t.close"
        @click="hidden = true"
      >×</button>
    </div>
    <div v-if="shortcuts.length" class="eaf-shortcuts__row">
      <span class="eaf-shortcuts__label">{{ t.label }}</span>
      <button
        v-for="item in shortcuts"
        :key="item.id"
        type="button"
        class="eaf-shortcuts__chip"
        :class="{ 'is-here': item.forThisPage }"
        :disabled="disabled"
        :title="item.prompt"
        @click="pick(item)"
      >
        {{ item.title }}
      </button>
      <button type="button" class="eaf-shortcuts__close" :aria-label="t.close" :title="t.close" @click="hidden = true">×</button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'

interface Shortcut {
  id: number
  kind: string
  title: string
  prompt: string
  forThisPage: boolean
}

interface Tip {
  id: number
  title: string
  advice: string
}

const props = withDefaults(defineProps<{
  apiBase: string
  getToken: () => Promise<string>
  route: string
  locale?: string
  disabled?: boolean
}>(), { locale: 'zh-CN', disabled: false })

const emit = defineEmits<{ pick: [prompt: string] }>()

const shortcuts = ref<Shortcut[]>([])
const tips = ref<Tip[]>([])
const hidden = ref(false)
let sequence = 0

const t = computed(() => props.locale === 'en-US'
  ? { region: 'Suggested shortcuts', label: 'Shortcuts', tip: 'Heads-up · ', close: 'Hide shortcuts' }
  : { region: '推荐的快捷操作', label: '快捷操作', tip: '容易出错 · ', close: '收起快捷操作' })
const visible = computed(() => !hidden.value && (shortcuts.value.length > 0 || tips.value.length > 0))

async function load() {
  const current = ++sequence
  try {
    const token = await props.getToken()
    const response = await fetch(
      `${props.apiBase}/activity/shortcuts?route=${encodeURIComponent(props.route || '/')}`,
      { headers: { Authorization: `Bearer ${token}` } },
    )
    const payload = await response.json().catch(() => ({}))
    if (current !== sequence) return
    if (!response.ok || !payload?.data) {
      shortcuts.value = []
      tips.value = []
      return
    }
    shortcuts.value = Array.isArray(payload.data.shortcuts) ? payload.data.shortcuts : []
    tips.value = Array.isArray(payload.data.tips) ? payload.data.tips : []
  } catch {
    // Shortcuts are a convenience: never surface an error in the chat.
    if (current === sequence) {
      shortcuts.value = []
      tips.value = []
    }
  }
}

function pick(item: Shortcut) {
  emit('pick', item.prompt)
  void props.getToken()
    .then((token) => fetch(`${props.apiBase}/activity/shortcuts/${item.id}/used`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${token}` },
    }))
    .catch(() => undefined)
}

watch(() => props.route, () => {
  hidden.value = false
  void load()
}, { immediate: true })

</script>

<style scoped>
.eaf-shortcuts {
  display: grid;
  gap: 6px;
  padding: 8px 12px 0;
}
.eaf-shortcuts__tips {
  display: flex;
  align-items: flex-start;
  gap: 6px;
}
.eaf-shortcuts__tip {
  flex: 1;
  font-size: 12px;
  line-height: 1.55;
  padding: 7px 11px;
  border: 1px solid color-mix(in srgb, var(--reachai-chat-warning, #d97706) 28%, transparent);
  border-radius: calc(var(--reachai-chat-card-radius, 12px) - 2px);
  color: var(--reachai-chat-text, #0f172a);
  background: color-mix(in srgb, var(--reachai-chat-warning, #f59e0b) 10%, var(--reachai-chat-surface, #ffffff));
}
.eaf-shortcuts__close--tips {
  flex: 0 0 auto;
  margin-left: 0;
  padding: 4px;
}
.eaf-shortcuts__tip strong {
  font-weight: 650;
  color: var(--reachai-chat-warning, #b45309);
}
.eaf-shortcuts__row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}
.eaf-shortcuts__label {
  font-size: 12px;
  font-weight: 500;
  color: var(--reachai-chat-text-muted, #64748b);
}
.eaf-shortcuts__chip {
  font: inherit;
  font-size: 12px;
  padding: 4px 10px;
  border-radius: 999px;
  border: 1px solid var(--reachai-chat-border, #e2e8f0);
  background: var(--reachai-chat-surface, #ffffff);
  color: var(--reachai-chat-text-secondary, #475569);
  box-shadow: 0 1px 2px rgb(15 23 42 / 0.03);
  cursor: pointer;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  transition: border-color 130ms ease, background 130ms ease, color 130ms ease;
}
.eaf-shortcuts__chip.is-here {
  border-color: color-mix(in srgb, var(--reachai-chat-primary, #6366f1) 42%, var(--reachai-chat-border, #e2e8f0));
  color: var(--reachai-chat-text, #0f172a);
}
.eaf-shortcuts__chip:hover:not(:disabled) {
  border-color: var(--reachai-chat-primary, #6366f1);
  color: var(--reachai-chat-primary, #6366f1);
  background: var(--reachai-chat-primary-soft, color-mix(in srgb, var(--reachai-chat-primary, #6366f1) 10%, #ffffff));
}
.eaf-shortcuts__chip:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}
.eaf-shortcuts__close {
  margin-left: auto;
  border: 0;
  background: transparent;
  color: var(--reachai-chat-text-muted, #64748b);
  cursor: pointer;
  font-size: 15px;
  line-height: 1;
}
.eaf-shortcuts__close:hover {
  color: var(--reachai-chat-text, #0f172a);
}
</style>
