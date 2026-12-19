<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { ChatDotRound, EditPen } from '@element-plus/icons-vue'
import type { ReviewIssue, LayoutInfo } from './types'
import type { EditorApi } from './useWorkspace'

const props = defineProps<{
  items: ReviewIssue[]
  editor?: EditorApi
  layout?: LayoutInfo
  active: string
  showCard: boolean
}>()
const emit = defineEmits<{ pick: [string] }>()
interface Marker {
  left: number
  top: number
  issues: ReviewIssue[]
}
const root = ref<HTMLElement>()
const markers = shallowRef<Marker[]>([])
const card = shallowRef<Record<string, string>>()
let frame = 0
let viewport: HTMLElement | null = null
let resize: ResizeObserver | undefined
let paint: MutationObserver | undefined
function schedule() {
  if (!frame) frame = requestAnimationFrame(measure)
}
function measure() {
  frame = 0
  if (!root.value || !viewport) return
  const base = root.value.getBoundingClientRect()
  const view = viewport.getBoundingClientRect()
  const list: Marker[] = []
  const seen = new Set<string>()
  function record(issue: ReviewIssue | undefined, el: HTMLElement, page: HTMLElement | null) {
    if (!issue || !page || seen.has(issue.id)) return
    const rect = el.getBoundingClientRect()
    if (rect.bottom <= view.top || rect.top >= view.bottom || !rect.height) return
    const edge = page.getBoundingClientRect().right
    seen.add(issue.id)
    list.push({
      top: Math.max(view.top + 1, Math.min(view.bottom - 28, rect.top + rect.height / 2 - 13)) - base.top,
      left: Math.min(edge + 8, view.right - 44) - base.left,
      issues: [issue],
    })
  }
  // Read only rendered highlight rectangles. Never infer a selection from a page number.
  if (props.editor?.markFor) {
    const byId = new Map(props.items.map(item => [item.id, item]))
    for (const el of viewport.querySelectorAll<HTMLElement>('[data-highlight-set="reachai"] [data-highlight-index]')) {
      const id = props.editor.markFor(Number(el.dataset.highlightIndex))
      if (id) record(byId.get(id), el, el.closest('.docx-text-highlight-overlay'))
    }
  } else {
    const nodes = new Map(Array.from(viewport.querySelectorAll<HTMLElement>('.doc-block-item[data-block-id]'),
      el => [el.dataset.blockId, el]))
    for (const issue of props.items) {
      const el = nodes.get(issue.blockId)
      if (el) record(issue, el, el.closest('.doc-page'))
    }
  }
  const grouped: Marker[] = []
  for (const item of list.sort((a, b) => a.top - b.top)) {
    const prev = grouped[grouped.length - 1]
    if (prev && item.top < prev.top + 29) prev.issues.push(...item.issues)
    else grouped.push(item)
  }
  markers.value = grouped
  const here = grouped.find(m => m.issues.some(i => i.id === props.active))
  card.value = undefined
  if (!here || !props.showCard) return
  const left = Math.max(view.left - base.left + 6, Math.min(here.left + 32, view.right - base.left - 314))
  const start = view.top - base.top + 6
  const end = view.bottom - base.top - 6
  const below = end - here.top - 34
  const above = here.top - start - 8
  const down = below >= 240 || below >= above
  const height = Math.min(end - start, Math.max(150, down ? below : above))
  card.value = {
    left: left + 'px', width: Math.min(296, view.width - 18) + 'px', maxHeight: height + 'px',
    ...(down ? { top: Math.min(here.top + 34, end - height) + 'px' }
      : { bottom: base.height - Math.max(here.top - 8, start + height) + 'px' }),
  }
}
function pick(items: ReviewIssue[]) {
  const index = items.findIndex(item => item.id === props.active)
  emit('pick', items[(index + 1) % items.length]!.id)
}
function label(items: ReviewIssue[]) {
  return items.map(item => 'status' in item ? item.title || '修订' : '批注 · ' + item.author).join('、')
}
onMounted(() => {
  viewport = root.value?.parentElement?.querySelector<HTMLElement>('.word-viewport, .doc-editor__viewport') ?? null
  if (!viewport) return
  viewport.addEventListener('scroll', schedule, { passive: true })
  resize = new ResizeObserver(schedule)
  resize.observe(viewport)
  paint = new MutationObserver(schedule)
  paint.observe(viewport, { childList: true, subtree: true, attributes: true, attributeFilter: ['style'] })
  schedule()
})
watch(() => [props.layout, props.active, props.showCard, props.items, props.editor], schedule, { flush: 'post' })
onBeforeUnmount(() => {
  if (frame) cancelAnimationFrame(frame)
  viewport?.removeEventListener('scroll', schedule)
  resize?.disconnect()
  paint?.disconnect()
})
</script>
<template>
  <div ref="root" class="margin">
    <button
      v-for="m in markers"
      :key="m.issues[0]!.id"
      :style="{ top: m.top + 'px', left: m.left + 'px' }"
      :class="{
        active: m.issues.some(i => i.id === active),
        risk: m.issues.some(i => 'level' in i && i.level === 'high'),
        comment: m.issues.every(i => 'text' in i),
      }"
      :title="label(m.issues)"
      :aria-label="'查看' + label(m.issues)"
      @mousedown.prevent
      @click.stop="pick(m.issues)"
    >
      <span v-if="m.issues.length > 1">{{ m.issues.length }}</span>
      <ChatDotRound v-else-if="'text' in m.issues[0]!" />
      <EditPen v-else />
    </button>
    <div v-if="card" class="margin-card" :style="card" @click.stop><slot /></div>
  </div>
</template>
<style scoped>
.margin {
  position: absolute;
  inset: 0;
  pointer-events: none;
  z-index: 15;
}
button, .margin-card {
  pointer-events: auto;
  position: absolute;
  background: var(--paper);
  color: var(--ink);
  border-radius: 12px;
  box-shadow: 0 3px 12px color-mix(in srgb, var(--ink) 9%, transparent);
  border: 1px solid var(--line);
}
button {
  width: 26px;
  height: 26px;
  border-radius: 9px;
  display: grid;
  place-items: center;
  cursor: pointer;
  font: inherit;
  font-size: 12px;
  font-weight: 600;
  color: var(--iris);
  padding: 0;
}
button.comment { color: #158477 }
button.risk { color: #cb4345 }
button.active, button:hover { border-color: currentColor; background: var(--soft) }
button svg { width: 15px; height: 15px }
.margin-card {
  overflow: auto;
  padding: 13px;
  box-sizing: border-box;
  box-shadow: 0 8px 30px color-mix(in srgb, var(--ink) 17%, transparent);
}
</style>
