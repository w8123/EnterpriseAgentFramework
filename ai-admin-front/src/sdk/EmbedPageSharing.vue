<template>
  <section class="eaf-sharing" data-reachai-private @keydown.esc.stop="close()">
    <div class="sharing-bar" :inert="open">
      <button ref="trigger" type="button" class="sharing-trigger" :disabled="disabled || paused"
        :aria-expanded="open" @click="open ? close() : preview(false)">
        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor"
          stroke-width="1.7" stroke-linecap="round" aria-hidden="true">
          <rect x="2.5" y="4" width="19" height="16" rx="3" /><path d="M3 9h18M7 13h6M7 16h4"/>
        </svg>
        <span>{{ paused ? t.off : approved ? t.ready : t.summary }}</span>
        <span v-if="!paused" class="sharing-more">{{ open ? t.hide : t.view }}</span>
      </button>
      <button type="button" class="sharing-pause" :disabled="disabled" @click="toggle">
        {{ paused ? t.resume : t.pause }}
      </button>
    </div>
    <div v-if="open" class="sharing-panel" role="dialog" :aria-label="t.view" @keydown.tab="moveFocus">
      <div class="sharing-bar">
        <strong>{{ detailed ? t.preview : t.summary }}</strong>
        <button ref="dismiss" type="button" @click="close()">{{ t.hide }}</button>
      </div>
      <p>{{ detailed ? t.detailHint : t.hint }}</p>
      <dl v-if="rows.length" tabindex="0">
        <template v-for="row in rows" :key="row.label">
          <dt>{{ row.label }}</dt><dd>{{ row.value }}</dd>
        </template>
      </dl>
      <p v-else>{{ t.empty }}</p>
      <small v-if="sample?.truncated">{{ t.limited }}</small>
      <div class="sharing-options">
        <button type="button" @click="preview(detailed)">{{ t.refresh }}</button>
        <button v-if="!detailed" type="button" @click="preview(true)">{{ t.preview }}</button>
        <button v-else type="button" @click="preview(false)">{{ t.back }}</button>
        <button v-if="detailed && hasDetails" type="button" class="sharing-accept" @click="approve">{{ t.accept }}</button>
      </div>
    </div>
    <div v-if="notice" role="status" class="sharing-notice">{{ notice }}</div>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { createPageAwareness, type PageObservation } from './pageAwareness'

const props = defineProps<{ active: boolean; disabled: boolean; locale: string }>()
const english = computed(() => props.locale === 'en-US')
const t = computed(() => english.value ? {
  summary: 'Sharing page summary', view: 'Preview', hide: 'Hide', off: 'Page sharing paused',
  pause: 'Pause', resume: 'Resume', refresh: 'Refresh', preview: 'Preview values', back: 'Summary',
  hint: 'Each message includes the current page structure, alerts and recent actions. Check the page before sending.',
  detailHint: 'Review the visible rows and field values. Shared details may appear in replies and chat history.',
  ready: 'Details for next message', accept: 'Share once', limited: 'Partial view. Some content is omitted.',
  empty: 'No shareable content found.', changed: 'Page changed. Details were withheld. Preview them again to share.',
} : {
  summary: '共享页面概况', view: '预览', hide: '收起', off: '页面共享已暂停',
  pause: '暂停', resume: '恢复', refresh: '刷新', preview: '预览表格和表单', back: '只发概况',
  hint: '发送消息时附上页面结构、提示和近期操作。请留意页面上的敏感信息。',
  detailHint: '请核对表格和表单内容。分享的明细可能出现在回答和对话记录中。',
  ready: '下条消息含页面明细', accept: '仅分享一次', limited: '仅展示部分内容，已省略过长或敏感信息。',
  empty: '未识别到可分享的页面内容。', changed: '页面已变化，本次未分享明细。如有需要，请重新预览。',
})
const labels: Partial<Record<keyof PageObservation, [string, string]>> = {
  title: ['页面', 'Page'], breadcrumbs: ['导航', 'Navigation'], tabs: ['标签页', 'Tabs'],
  dialog: ['弹窗', 'Dialog'], pagination: ['分页', 'Pagination'], selectedCount: ['选中数量', 'Selected count'],
  alerts: ['页面提示', 'Alerts'], recent: ['近期操作', 'Recent actions'], selectedRows: ['选中行', 'Selected rows'],
  visibleRows: ['可见行', 'Visible rows'], formValues: ['表单值', 'Values'], fields: ['字段', 'Fields'],
  columns: ['列名', 'Columns'], actions: ['页面按钮', 'Buttons'],
}
const paused = ref(false)
const open = ref(false)
const detailed = ref(false)
const sample = shallowRef<PageObservation>()
const trigger = ref<HTMLButtonElement>()
const dismiss = ref<HTMLButtonElement>()

function moveFocus(event: KeyboardEvent) {
  const panel = event.currentTarget as HTMLElement
  const stops = Array.from(panel.querySelectorAll<HTMLElement>('button, [tabindex="0"]'))
  const next = stops.indexOf(event.target as HTMLElement) + (event.shiftKey ? -1 : 1)
  event.preventDefault()
  stops[(next + stops.length) % stops.length]?.focus()
}
const approved = ref(false)
const notice = ref('')
const hasDetails = computed(() => sample.value?.selectedRows?.length || sample.value?.visibleRows?.length || sample.value?.formValues?.length)
const rows = computed(() => Object.entries(labels).flatMap(([key, names]) => {
  const value = sample.value?.[key as keyof PageObservation]
  if (value == null || (Array.isArray(value) && !value.length)) return []
  return [{ label: names[english.value ? 1 : 0], value: Array.isArray(value) ? value.join('\n') : String(value) }]
}))
let sensor: ReturnType<typeof createPageAwareness> | undefined
let locationAtPreview = ''
let expires: ReturnType<typeof setTimeout> | undefined

function reset() {
  close(false)
  notice.value = ''
  sensor?.reset()
}

function close(returnFocus = true) {
  clearTimeout(expires)
  open.value = detailed.value = approved.value = false
  sample.value = undefined
  locationAtPreview = ''
  if (returnFocus) void nextTick(() => trigger.value?.focus())
}

function toggle() {
  paused.value = !paused.value
}

watch(() => props.active && !paused.value, (enabled) => {
  if (!enabled) {
    reset()
    sensor?.destroy()
    sensor = undefined
  } else if (typeof document !== 'undefined') {
    sensor = createPageAwareness({
      exclude: (el) => Boolean(el.closest('.eaf-chat, .eaf-chat-host, reachai-chat, [data-reachai-private]')),
    })
  }
}, { immediate: true, flush: 'sync' })

function read(details: boolean) {
  // A host widget with broken DOM accessors must not prevent normal chat.
  try { return sensor?.snapshot(details) } catch { return undefined }
}

function preview(details: boolean) {
  close(false)
  notice.value = ''
  open.value = true
  void nextTick(() => dismiss.value?.focus())
  detailed.value = details
  sample.value = read(details)
  locationAtPreview = location.href
  expires = setTimeout(() => close(false), 120000)
}

function approve() {
  if (!detailed.value || !hasDetails.value) return
  open.value = false
  approved.value = true
  void nextTick(() => trigger.value?.focus())
}

function take(interactive: boolean, boundPage: boolean) {
  if (!sensor || paused.value || !props.active) return
  const include = interactive && approved.value
  const reviewed = include && location.href === locationAtPreview ? read(true) : undefined
  const matches = reviewed && JSON.stringify(reviewed) === JSON.stringify(sample.value)
  const observation = matches ? reviewed : read(false)
  notice.value = include && !matches ? t.value.changed : ''
  close(false)
  return observation ? { ...observation, boundPage, includeDetails: Boolean(matches) } : undefined
}

onBeforeUnmount(() => {
  close(false)
  sensor?.destroy()
  sensor = undefined
})
defineExpose({ take, reset })
</script>

<style scoped>
.eaf-sharing {
  flex: none;
  margin: 6px 12px 0;
  color: var(--reachai-chat-text-secondary);
  font-size: 12px;
  line-height: 1.5;
}
.sharing-bar, .sharing-trigger, .sharing-options {
  display: flex;
  align-items: center;
  gap: 6px;
}
.sharing-bar { justify-content: space-between; flex-wrap: wrap; }
.eaf-sharing button {
  font: inherit;
  cursor: pointer;
  background: transparent;
  color: inherit;
  border: none;
  padding: 3px 4px;
  border-radius: 6px;
}
.eaf-sharing button:not(.sharing-accept):hover:not(:disabled), .sharing-more { color: var(--reachai-chat-primary); }
.eaf-sharing button:focus-visible, .sharing-panel dl:focus-visible { outline: 2px solid var(--reachai-chat-primary); }
.eaf-sharing button:disabled { cursor: default; opacity: .65; }
.sharing-panel {
  display: flex;
  flex-direction: column;
  position: absolute;
  box-sizing: border-box;
  z-index: 6;
  inset: 0;
  padding: 14px;
  gap: 10px;
  border-radius: 12px;
  background: var(--reachai-chat-surface);
  overflow: auto;
}
.sharing-panel p, .sharing-panel dl, .sharing-panel dd { margin: 0; }
.sharing-panel dl {
  min-height: 80px;
  flex: 1;
  padding: 0 12px 10px;
  overflow: auto;
  background: var(--reachai-chat-surface-muted);
  border-radius: 10px;
}
.sharing-panel dt { font-weight: 600; margin: 10px 0 2px; color: var(--reachai-chat-text); }
.sharing-panel dd { white-space: pre-wrap; overflow-wrap: anywhere; }
.sharing-options { justify-content: flex-end; flex-wrap: wrap; }
.sharing-options button { padding: 6px 10px; background: var(--reachai-chat-surface-muted); }
.sharing-options .sharing-accept { font-weight: 600; color: var(--reachai-chat-primary-contrast); background: var(--reachai-chat-primary-deep); }
.sharing-notice { color: var(--reachai-chat-text-secondary); }
</style>
