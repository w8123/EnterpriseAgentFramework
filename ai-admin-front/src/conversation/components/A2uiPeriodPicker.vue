<template>
  <div class="period-picker">
    <input
      v-if="hint.kind === 'date'" type="date" :aria-label="label" :disabled="disabled" :value="value"
      :min="minimum" :max="hint.max" :aria-required="hint.required !== false"
      @change="choose(($event.target as HTMLInputElement).value)"
    >
    <template v-else>
      <div v-if="paired" class="summary">
        <button ref="toggle" type="button" :aria-expanded="open" :disabled="disabled" @click="open = !open">
          <strong>{{ label }}{{ hint.required === false ? '（选填）' : '' }}</strong>
          <span>{{ value ? format(value) : '请选择' }} <span aria-hidden="true">{{ open ? '⌃' : '⌄' }}</span></span>
        </button>
        <button v-if="value && !disabled" type="button" :aria-label="'清除' + label" @click="choose('')">清除</button>
      </div>
      <template v-if="!paired || open">
        <div class="nav">
          <button type="button" :aria-label="showYears ? '前一组年份' : '上一年'" :disabled="disabled || first <= firstYear" @click="jump(-1)">‹</button>
          <span v-if="showYears" aria-live="polite">{{ yearString(first) }} – {{ yearString(last) }} 年</span>
          <button v-else type="button" :disabled="disabled" aria-label="切换年份" @click="browsingYears = true">{{ yearString(cursor) }} 年 ▾</button>
          <button type="button" :aria-label="showYears ? '后一组年份' : '下一年'" :disabled="disabled || last >= lastYear" @click="jump(1)">›</button>
        </div>
        <div class="grid" :class="{ quarters: !showYears && hint.kind === 'quarter' }">
          <button
            v-for="cell in cells" :key="cell.value" type="button"
            :disabled="disabled || cell.disabled" :aria-label="format(cell.value)"
            :aria-pressed="cell.value === value" @click="pickCell(cell.value)"
          >{{ cell.label }}</button>
        </div>
        <button
          v-if="hint.kind === 'yearOrMonth' && !showYears" type="button"
          :disabled="disabled || !available(yearString(cursor))" :aria-pressed="value === yearString(cursor)"
          @click="choose(yearString(cursor))"
        >选择 {{ yearString(cursor) }} 全年</button>
      </template>
    </template>
    <div v-if="(!paired || open || hint.kind === 'date') && shortcuts.length" class="quick">
      <button
        v-for="shortcut in shortcuts" :key="shortcut.value" type="button"
        :disabled="disabled" :aria-label="shortcut.label + ' ' + format(shortcut.value)"
        @click="choose(shortcut.value)"
      >{{ shortcut.label }} · {{ shortcut.value }}</button>
    </div>
    <small v-if="!paired && value && hint.kind !== 'date'" role="status">已选 {{ format(value) }}</small>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { formatPeriod as format, validPeriod, withinBounds, type InputHint } from '../renderers/typedInput'
const props = defineProps<{ label: string; hint: InputHint; value: string; start?: string; disabled: boolean }>()
const emit = defineEmits<{ edit: [value: string] }>()
const today = new Date()
const toggle = ref<HTMLButtonElement>()
const paired = computed(() => !!(props.hint.rangeStartKey || props.hint.rangeEndKey))
const open = ref(!props.value && (!props.hint.rangeStartKey || !!props.start))
const minimum = computed(() => props.start && (!props.hint.min || props.start > props.hint.min) ? props.start : props.hint.min)
const firstYear = computed(() => Number(minimum.value?.slice(0, 4) || 1))
const lastYear = computed(() => Number(props.hint.max?.slice(0, 4) || 9999))
const cursor = ref(today.getFullYear())
const browsingYears = ref(false)
const showYears = computed(() => props.hint.kind === 'year' || browsingYears.value)
const first = computed(() => showYears.value ? Math.floor(cursor.value / 12) * 12 : cursor.value)
const last = computed(() => Math.min(9999, first.value + (showYears.value ? 11 : 0)))
const two = (i: number) => String(i).padStart(2, '0')
const yearString = (i: number) => String(i).padStart(4, '0')

watch(() => [props.value, props.start, props.hint.min, props.hint.max], () => {
  const selected = props.value || props.start
  const year = selected ? Number(selected.slice(0, 4)) : today.getFullYear()
  cursor.value = Math.min(lastYear.value, Math.max(firstYear.value, year))
}, { immediate: true })
watch(() => props.start, start => {
  if (start && (!props.value || !available(props.value))) open.value = true
})

function available(value: string) {
  return validPeriod(props.hint.kind, value) && withinBounds(props.hint, value)
    && (!props.start || props.start.length === value.length && props.start <= value)
}
function jump(step: number) {
  const year = cursor.value + (showYears.value ? 12 : 1) * step
  cursor.value = Math.min(lastYear.value, Math.max(firstYear.value, year))
}
function choose(value: string) {
  if (props.disabled || (value && !available(value))) return
  emit('edit', value)
  browsingYears.value = false
  if (paired.value && value && toggle.value) {
    open.value = false
    void nextTick(() => toggle.value?.focus({ preventScroll: true }))
  }
}
function pickCell(value: string) {
  if (!browsingYears.value) return choose(value)
  cursor.value = Number(value)
  browsingYears.value = false
}
const cells = computed(() => {
  if (showYears.value) {
    return Array.from({ length: last.value - first.value + 1 }, (_, i) => {
      const year = i + first.value
      return { label: yearString(year), value: yearString(year), disabled: year < firstYear.value || year > lastYear.value }
    }).filter(cell => cell.value !== '0000')
  }
  const quarters = props.hint.kind === 'quarter'
  return Array.from({ length: quarters ? 4 : 12 }, (_, i) => {
    const value = yearString(cursor.value) + '-' + (quarters ? 'Q' + (i + 1) : two(i + 1))
    const label = quarters ? '第 ' + (i + 1) + ' 季度' : (i + 1) + ' 月'
    return { value, label, disabled: !available(value) }
  })
})

// Calendar shortcuts are explicit choices, never inferred data availability.
const shortcuts = computed(() => [0, -1].map(offset => {
  const year = today.getFullYear()
  const month = today.getMonth()
  const current = offset === 0
  if (props.hint.kind === 'year') return { label: current ? '今年' : '去年', value: yearString(year + offset) }
  const day = props.hint.kind === 'date'
  const quarter = props.hint.kind === 'quarter'
  const date = day ? new Date(year, month, today.getDate() + offset)
    : new Date(year, month + offset * (quarter ? 3 : 1), 1)
  const y = yearString(date.getFullYear())
  const m = date.getMonth()
  if (quarter) return { label: current ? '本季度' : '上季度', value: y + '-Q' + (Math.floor(m / 3) + 1) }
  const ym = y + '-' + two(m + 1)
  if (day) return { label: current ? '今天' : '昨天', value: ym + '-' + two(date.getDate()) }
  return { label: current ? '本月' : '上月', value: ym }
}).filter(item => available(item.value)))
</script>

<style scoped>
.period-picker { display: grid; grid-template-columns: minmax(0, 1fr); gap: 6px; min-width: 0; font-variant-numeric: tabular-nums; }
.nav, .quick, .summary { display: flex; align-items: center; justify-content: space-between; gap: 6px; }
.summary button:first-child { display: flex; flex: 1; justify-content: space-between; flex-wrap: wrap; gap: 4px; }
.grid {
  display: grid;
  gap: 5px;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  /* Four cells and three gaps fit from 237px. Narrow cards wrap independently of viewport size. */
  grid-template-columns: repeat(auto-fit, minmax(max(55.5px, 25% - 3.75px), 1fr));
}
.grid button { padding-inline: 2px; }
.grid.quarters { grid-template-columns: repeat(2, minmax(0, 1fr)); }
.nav button:first-child, .nav button:last-child { width: 36px; font-size: 18px; line-height: 1; }
.quick { flex-wrap: wrap; }
.quick button { flex: 1 1 auto; font-size: 12px; }
.period-picker small { color: var(--reachai-chat-text-secondary); font-size: 12px; }
</style>
