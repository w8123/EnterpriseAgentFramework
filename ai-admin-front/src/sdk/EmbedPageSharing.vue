<template>
  <section class="eaf-sharing" data-reachai-private data-reachai-part="page-sharing" @keydown.esc.stop="close()">
    <div class="sharing-bar" :inert="open">
      <button ref="trigger" type="button" class="sharing-trigger" :disabled="disabled || paused"
        :aria-expanded="open" @click="open ? close() : preview(false)">
        <span class="sharing-dot" :class="{ 'is-paused': paused, 'is-approved': approved }" aria-hidden="true" />
        <span class="sharing-summary-text">{{ paused ? t.off : approved ? t.ready : t.summary }}</span>
        <span v-if="!paused" class="sharing-more">{{ open ? t.hide : t.view }}</span>
      </button>
      <button type="button" class="sharing-pause" :disabled="disabled" @click="toggle">
        {{ paused ? t.resume : t.pause }}
      </button>
    </div>
    <div v-if="open" class="sharing-panel" role="dialog" :aria-label="t.view" @keydown.tab="moveFocus">
      <div class="sharing-panel__head">
        <strong>{{ detailed ? t.preview : t.summary }}</strong>
        <button ref="dismiss" type="button" class="sharing-panel__close" @click="close()">{{ t.hide }}</button>
      </div>
      <p class="sharing-panel__hint">{{ detailed ? t.detailHint : t.hint }}</p>
      <dl v-if="rows.length" tabindex="0">
        <template v-for="row in rows" :key="row.label">
          <dt>{{ row.label }}</dt><dd>{{ row.value }}</dd>
        </template>
      </dl>
      <p v-else class="sharing-panel__empty">{{ t.empty }}</p>
      <small v-if="sample?.truncated" class="sharing-panel__limit">{{ t.limited }}</small>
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
  flex: 1 1 auto;
  min-width: 0;
  margin: 0;
  color: var(--reachai-chat-text-secondary, #475569);
  font-size: 12px;
  line-height: 1.4;
}
.sharing-bar, .sharing-trigger, .sharing-options {
  display: flex;
  align-items: center;
  gap: 5px;
}
.sharing-bar {
  width: 100%;
  min-width: 0;
  flex-wrap: nowrap;
}
.sharing-trigger {
  min-width: 0;
}
.sharing-summary-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.sharing-dot {
  width: 6px;
  height: 6px;
  flex: 0 0 6px;
  border-radius: 50%;
  background: var(--reachai-chat-success, #10b981);
}
.sharing-dot.is-paused {
  background: #94a3b8;
}
.sharing-dot.is-approved {
  background: var(--reachai-chat-primary, #6366f1);
  box-shadow: 0 0 0 3px rgb(var(--reachai-chat-primary-rgb, 99 102 241) / 0.2);
}
.sharing-pause {
  margin-left: auto;
  color: var(--reachai-chat-text-muted, #94a3b8) !important;
}
.sharing-more {
  flex: 0 0 auto;
  font-weight: 600;
  color: var(--reachai-chat-primary, #6366f1);
}
.eaf-sharing button {
  font: inherit;
  cursor: pointer;
  background: transparent;
  color: inherit;
  border: none;
  padding: 2px 4px;
  border-radius: 6px;
}
.eaf-sharing button:not(.sharing-accept):hover:not(:disabled) {
  color: var(--reachai-chat-primary, #6366f1);
}
.eaf-sharing button:focus-visible, .sharing-panel dl:focus-visible {
  outline: 2px solid var(--reachai-chat-primary, #6366f1);
  outline-offset: 1px;
}
.eaf-sharing button:disabled { cursor: default; opacity: .65; }
.sharing-panel {
  display: flex;
  flex-direction: column;
  position: absolute;
  box-sizing: border-box;
  z-index: 6;
  inset: 0;
  padding: 0;
  gap: 0;
  background: var(--reachai-chat-surface, #ffffff);
  color: var(--reachai-chat-text, #0f172a);
  overflow: hidden;
}
.sharing-panel__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 13px 16px 11px;
  border-bottom: 1px solid var(--reachai-chat-border, #e2e8f0);
  background: var(--reachai-chat-surface-muted, #f8fafc);
  font-size: 13.5px;
}
.sharing-panel__close {
  padding: 4px 8px !important;
  border: 1px solid var(--reachai-chat-border, #e2e8f0) !important;
  background: var(--reachai-chat-surface, #ffffff) !important;
  font-size: 12px;
}
.sharing-panel__hint {
  color: var(--reachai-chat-text-secondary, #475569);
  font-size: 12px;
  line-height: 1.55;
}
.sharing-panel p, .sharing-panel dl, .sharing-panel dd { margin: 0; }
.sharing-panel__hint { margin: 10px 16px 8px; }
.sharing-panel__empty {
  margin: 20px 16px;
  color: var(--reachai-chat-text-muted, #64748b);
  text-align: center;
}
.sharing-panel__limit {
  margin: 6px 16px 0;
  color: var(--reachai-chat-text-muted, #64748b);
}
.sharing-panel dl {
  min-height: 80px;
  flex: 1;
  margin: 0 16px;
  padding: 4px 12px 12px;
  overflow: auto;
  border: 1px solid var(--reachai-chat-border, #e2e8f0);
  background: var(--reachai-chat-surface-muted, #f8fafc);
  border-radius: 10px;
}
.sharing-panel dt { font-weight: 600; margin: 10px 0 2px; color: var(--reachai-chat-text, #0f172a); }
.sharing-panel dd { white-space: pre-wrap; overflow-wrap: anywhere; color: var(--reachai-chat-text-secondary, #475569); }
.sharing-options {
  justify-content: flex-end;
  flex-wrap: wrap;
  padding: 12px 16px;
  margin-top: 10px;
  border-top: 1px solid var(--reachai-chat-border, #e2e8f0);
  background: var(--reachai-chat-surface, #ffffff);
}
.sharing-options button {
  padding: 6px 11px;
  border: 1px solid var(--reachai-chat-border-strong, #cbd5e1);
  border-radius: 8px;
  background: var(--reachai-chat-surface, #ffffff);
  color: var(--reachai-chat-text-secondary, #475569);
  font-weight: 500;
}
.sharing-options .sharing-accept {
  font-weight: 600;
  border-color: var(--reachai-chat-primary, #6366f1);
  color: var(--reachai-chat-primary-contrast, #ffffff);
  background: var(--reachai-chat-primary, #6366f1);
}
.sharing-notice {
  margin-top: 2px;
  color: var(--reachai-chat-warning, #b54708);
  font-size: 11.5px;
}
</style>
