<template>
  <div ref="root" class="agent-split" :style="{ '--fraction': percent / 100 }">
    <slot name="left" />
    <div class="divider" role="separator" tabindex="0" aria-label="调整左右栏宽度" aria-orientation="vertical"
      :aria-valuemin="minimum" :aria-valuemax="maximum" :aria-valuenow="Math.round(percent)"
      title="拖动或用方向键调整宽度，双击恢复三分之一"
      @pointerdown="start" @pointermove="move" @dblclick="reset"
      @keydown.left.prevent="resize(percent - 3)" @keydown.right.prevent="resize(percent + 3)"
      @keydown.home.prevent="resize(minimum)" @keydown.end.prevent="resize(maximum)" @keydown.enter.prevent="reset" />
    <slot />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
const root = ref<HTMLElement>()
const width = ref(1200)
const preferred = ref(100 / 3)
const minimum = computed(() => Math.min(45, Math.ceil(26000 / width.value)))
const maximum = computed(() => 100 - Math.min(50, Math.ceil(32000 / width.value)))
const limit = (value: number) => Math.max(minimum.value, Math.min(maximum.value, value))
const percent = computed(() => limit(preferred.value))
function resize(value: number) { preferred.value = limit(value) }
function reset() { preferred.value = 100 / 3 }
function start(e: PointerEvent) {
  if (e.button === 0) (e.currentTarget as HTMLElement).setPointerCapture(e.pointerId)
}
function move(e: PointerEvent) {
  if (!(e.currentTarget as HTMLElement).hasPointerCapture(e.pointerId)) return
  const box = root.value!.getBoundingClientRect()
  resize((e.clientX - box.left - 9) * 100 / width.value)
}
let observer: ResizeObserver | undefined
onMounted(() => {
  if (!root.value || typeof ResizeObserver === 'undefined') return
  observer = new ResizeObserver(([entry]) => {
    if (entry && entry.contentRect.width > 18) width.value = entry.contentRect.width - 18
  })
  observer.observe(root.value)
})
onUnmounted(() => observer?.disconnect())
</script>

<style scoped>
.agent-split { display:grid; grid-template-columns:minmax(0,calc((100% - 18px) * var(--fraction))) 18px minmax(0,1fr); grid-template-rows:minmax(0,1fr); min-height:0; height:100%; }
.agent-split > :deep(.workbench-panel) { overflow-y:auto; min-height:0; container-type:inline-size; }
.divider { display:grid; place-items:center; touch-action:none; cursor:col-resize; user-select:none; }
.divider::after { content:'⠿'; display:grid; place-items:center; width:12px; height:42px; font-size:11px; border-radius:8px; background:var(--surface-glass-panel); border:1px solid var(--border-divider); color:var(--text-muted); }
.divider:is(:hover,:focus-visible,:active)::after { color:var(--brand-active); border-color:currentColor; }
@container editor (max-width:650px) {
  .agent-split { grid-template-columns:minmax(0,1fr); grid-template-rows:auto auto; gap:12px; height:auto; }
  .agent-split > :deep(.workbench-panel) { overflow:visible; }
  .divider { display:none; }
}
</style>
