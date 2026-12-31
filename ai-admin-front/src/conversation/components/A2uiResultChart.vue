<template>
  <figure class="reachai-chart" :aria-label="description">
    <figcaption>
      <span>{{ metric }}</span>
      <span>{{ label }} · {{ rows.length }} 条<template v-if="orderBy"> · {{ orderBy }}</template></span>
    </figcaption>
    <div class="reachai-chart__viewport" role="region" :aria-label="description" tabindex="0">
      <div class="reachai-chart__plot" :style="{ minWidth: rows.length * pointWidth + 'px', maxWidth: rows.length * 140 + 'px' }">
        <svg width="100%" :height="height" aria-hidden="true" focusable="false">
          <line class="baseline" x1="0" x2="100%" :y1="zero" :y2="zero" />
          <text x="1" :y="zero - 3">0</text>
          <template v-if="chart === 'line'">
            <line
              v-for="(point, i) in points.slice(1)"
              :key="i"
              class="segment"
              :x1="points[i].x" :y1="points[i].y"
              :x2="point.x" :y2="point.y"
            />
          </template>
          <g v-for="(point, i) in points" :key="i" :class="{ selected: active === i }">
            <rect
              v-if="chart === 'bar' && point.value !== 0"
              :x="percent(i + 0.29)"
              :width="percent(0.42)"
              :y="Math.min(point.y, zero)"
              :height="Math.abs(point.y - zero)"
              rx="3"
            />
            <circle v-else :cx="point.x" :cy="point.y" r="4" />
          </g>
        </svg>
        <div class="reachai-chart__columns" role="group" aria-label="查看数据点" :style="{ '--plot-height': height + 'px' }">
          <button
            v-for="(point, i) in points"
            :key="i"
            type="button"
            :aria-pressed="active === i"
            :title="point.name + ' · ' + point.text"
            @click="active = active === i ? undefined : i"
          >
            <span>{{ point.name }}</span>
            <strong>{{ point.text }}</strong>
          </button>
        </div>
      </div>
    </div>
    <div role="status" class="reachai-chart__detail">
      <template v-if="active !== undefined">{{ points[active].name }} · {{ points[active].text }}</template>
    </div>
  </figure>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'

const props = defineProps<{
  chart: 'bar' | 'line'
  label: string
  metric: string
  rows: string[][]
  labelIndex: number
  valueIndex: number
  orderBy?: string
}>()
const description = computed(() => `${props.label} · ${props.metric}${props.chart === 'bar' ? '柱状图' : '折线图'}`)
// Keep short categories legible together. Longer labels and precise values
// retain a wider local scrolling area and the full keyboard-accessible detail.
const pointWidth = computed(() => props.rows.every(row =>
  [...row[props.labelIndex]].length <= 3 && row[props.valueIndex].length <= 5) ? 54 : 76)
const height = 144
const inset = 14
const active = ref<number>()
watch(() => props.rows, () => { active.value = undefined })

// Use a shared zero origin for both views. A flat zero series stays centered.
const domain = computed(() => {
  const values = props.rows.map(row => Number(row[props.valueIndex]))
  return { min: Math.min(0, ...values), max: Math.max(0, ...values) }
})
function project(value: number) {
  const { min, max } = domain.value
  return min === max ? height / 2 : inset + (max - value) / (max - min) * (height - 2 * inset)
}
function percent(position: number) {
  return (position / props.rows.length * 100) + '%'
}
const zero = computed(() => project(0))
const points = computed(() => props.rows.map((row, index) => {
  const text = row[props.valueIndex]
  const value = Number(text)
  return { name: row[props.labelIndex], value, text, x: percent(index + 0.5), y: project(value) }
}))
</script>

<style scoped>
.reachai-chart { margin: 0; padding: 10px; font-size: 13px; }
.reachai-chart figcaption {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  gap: 4px 8px;
  overflow-wrap: anywhere;
}
.reachai-chart figcaption span:first-child { font-weight: 600; }
.reachai-chart figcaption span:last-child { color: var(--reachai-chat-text-secondary); }
.reachai-chart__viewport { overflow-x: auto; overscroll-behavior-inline: contain; scrollbar-width: thin; }
.reachai-chart__plot { position: relative; margin-inline: auto; }
.reachai-chart svg { position: absolute; inset: 0; pointer-events: none; }
.reachai-chart text { fill: var(--reachai-chat-text-secondary); font-size: 10px; }
.reachai-chart .baseline { stroke: currentColor; stroke-opacity: 0.42; }
.reachai-chart .segment { stroke: var(--accent); stroke-width: 2; }
.reachai-chart g { fill: var(--accent); }
.reachai-chart .selected { stroke: var(--reachai-chat-text); stroke-width: 2; }
.reachai-chart__columns { display: flex; }
.reachai-chart button {
  min-width: 0;
  flex: 1;
  padding: var(--plot-height) 4px 6px;
  background: transparent;
  border: 0;
  border-radius: 6px;
  color: inherit;
  font: inherit;
  cursor: pointer;
}
.reachai-chart button:hover, .reachai-chart button[aria-pressed="true"] { background: var(--tint); }
.reachai-chart__viewport:focus-visible, .reachai-chart button:focus-visible {
  outline: 2px solid var(--reachai-chat-primary);
  outline-offset: -2px;
}
.reachai-chart button span, .reachai-chart button strong {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.reachai-chart button span { color: var(--reachai-chat-text-secondary); }
.reachai-chart__detail:not(:empty) {
  margin-top: 6px;
  padding: 6px 8px;
  background: var(--tint);
  border-radius: 6px;
  overflow-wrap: anywhere;
}
@media (forced-colors: active) {
  .reachai-chart g { fill: CanvasText; }
  .reachai-chart .segment { stroke: CanvasText; }
  .reachai-chart button[aria-pressed="true"] { outline: 1px solid Highlight; }
}
</style>
