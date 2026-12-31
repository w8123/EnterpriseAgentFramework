<template>
  <div class="reachai-results" data-reachai-part="result-table">
    <div v-if="showTools" class="reachai-results__tools">
      <input
        ref="filter"
        v-model="query"
        type="search"
        aria-label="筛选当前结果"
        placeholder="筛选当前结果"
        autocomplete="off"
        @keydown.enter.stop="!$event.isComposing && $event.preventDefault()"
        @keydown.esc.stop.prevent="dismissFilter"
      >
      <div v-if="axes" class="reachai-results__views" role="group" aria-label="结果视图">
        <button
          v-for="option in views"
          :key="option.id"
          type="button"
          :aria-pressed="view === option.id"
          @click="view = option.id"
        >{{ option.label }}</button>
      </div>
      <button
        v-if="compact && view === 'table'"
        type="button"
        aria-label="清除筛选并收起工具"
        @click="closeTools"
      >收起</button>
    </div>
    <div v-if="keyword" class="reachai-results__matches" role="status">
      <span>{{ sorted.length ? `匹配 ${sorted.length} / ${table.rows.length} 条` : '没有匹配的记录' }}</span>
      <button type="button" @click="clearFilter">清除筛选</button>
    </div>
    <div v-if="view === 'table'" class="reachai-results__viewport" role="region" :aria-label="title || '查询明细'" tabindex="0">
      <table :aria-label="title || '查询明细'">
        <thead>
          <tr>
            <th
              v-for="(label, col) in table.headers"
              :key="col"
              scope="col"
              :aria-label="label"
              :aria-sort="order?.col === col ? order.direction : undefined"
              :class="{ numeric: table.numeric[col] }"
            >
              <div class="reachai-results__heading">
                <button
                  type="button"
                  class="reachai-results__sort"
                  :aria-label="sortLabel(label, col)"
                  :title="sortLabel(label, col)"
                  @click="sortBy(col)"
                >
                  {{ label }}
                  <svg width="10" height="14" viewBox="0 0 10 14" fill="currentColor" aria-hidden="true">
                    <path d="M5 1 9 6H1Z" class="ascending" />
                    <path d="M5 13 1 8H9Z" class="descending" />
                  </svg>
                </button>
                <button
                  v-if="col === 0 && !showTools"
                  ref="openers"
                  class="reachai-results__open"
                  type="button"
                  :title="toolsLabel"
                  :aria-label="toolsLabel"
                  @click="openTools"
                >
                  <svg width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.6" viewBox="0 0 20 20" aria-hidden="true">
                    <path d="M2 6H5M9 6H18M2 14H11M15 14H18" />
                    <circle cx="7" cy="6" r="2" /><circle cx="13" cy="14" r="2" />
                  </svg>
                </button>
              </div>
            </th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(row, index) in visibleRows" :key="index">
            <td v-for="(cell, col) in row" :key="col" :class="{ numeric: table.numeric[col] }">{{ cell }}</td>
          </tr>
        </tbody>
      </table>
    </div>
    <A2uiResultChart
      v-else-if="axes && sorted.length"
      :chart="view"
      :label="table.headers[axes.label]"
      :metric="table.headers[axes.value]"
      :rows="sorted"
      :label-index="axes.label"
      :value-index="axes.value"
      :order-by="order && `按${table.headers[order.col]}${order.direction === 'ascending' ? '升序' : '降序'}`"
    />
    <div v-if="view === 'table' && pages > 1" class="reachai-results__pager">
      <span role="status">{{ page * pageSize + 1 }}–{{ page * pageSize + visibleRows.length }} / {{ sorted.length }} 条</span>
      <button type="button" :disabled="page === 0" @click="page--">上一页</button>
      <button type="button" :disabled="page === pages - 1" @click="page++">下一页</button>
    </div>
    <div v-if="table.total && !keyword" class="reachai-results__total">
      <span>
        {{ divider > 0 ? table.total.slice(0, divider) : '' }}
        <small>本表 {{ table.rows.length }} 条</small>
      </span>
      <span class="reachai-results__value">{{ table.total.slice(divider + 1) }}</span>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import type { displayTable } from '../renderers/a2ui'
import A2uiResultChart from './A2uiResultChart.vue'

const props = defineProps<{
  chartDisabled?: boolean
  title?: string
  table: NonNullable<ReturnType<typeof displayTable>>
  chart?: 'bar' | 'line'
  labelIndex?: number
  valueIndex?: number
}>()
const divider = computed(() => props.table.total?.indexOf('　') ?? -1)
const views = [
  { id: 'table', label: '表格' }, { id: 'bar', label: '柱状图' }, { id: 'line', label: '折线图' },
] as const
const pageSize = 6
const compact = computed(() => props.table.rows.length <= pageSize)
const page = ref(0)
const expanded = ref(false)
const query = ref('')
const keyword = computed(() => query.value.trim().toLowerCase())
const order = ref<{ col: number; direction: 'ascending' | 'descending' }>()
const filter = ref<HTMLInputElement>()
const openers = ref<HTMLButtonElement[]>([])
const collator = new Intl.Collator('zh-CN', { numeric: true })
// Numeric columns contain signed decimal strings. Keep all digits, including
// balances or identifiers outside JavaScript's exact number range.
function decimalParts(text: string) {
  const [whole, fraction = ''] = text.replace(/^[+-]/, '').split('.')
  const integer = whole.replace(/^0+/, '')
  const decimal = fraction.replace(/0+$/, '')
  return { width: integer.length, digits: integer + decimal, negative: Boolean(integer || decimal) && text.startsWith('-') }
}

function compareDecimals(a: string, b: string) {
  const left = decimalParts(a)
  const right = decimalParts(b)
  if (left.negative !== right.negative) return left.negative ? -1 : 1
  const magnitude = left.width - right.width ||
    (left.digits === right.digits ? 0 : left.digits < right.digits ? -1 : 1)
  return left.negative ? -magnitude : magnitude
}

const sorted = computed(() => {
  const rows = props.table.rows.filter(row => !keyword.value || row.some(value => value.toLowerCase().includes(keyword.value)))
  if (!order.value) return rows
  const { col, direction } = order.value
  const sign = direction === 'ascending' ? 1 : -1
  return rows.sort((a, b) => sign * (props.table.numeric[col]
    ? compareDecimals(a[col], b[col])
    : collator.compare(a[col], b[col])))
})
const pages = computed(() => Math.ceil(sorted.value.length / pageSize))
const visibleRows = computed(() => sorted.value.slice(page.value * pageSize, (page.value + 1) * pageSize))
watch([keyword, order], () => { page.value = 0 })

function sortLabel(label: string, col: number) {
  if (order.value?.col !== col) return `按${label}升序排列`
  return order.value.direction === 'ascending' ? `按${label}降序排列` : `取消按${label}排序，恢复原始顺序`
}
function sortBy(col: number) {
  if (order.value?.col !== col) order.value = { col, direction: 'ascending' }
  else if (order.value.direction === 'ascending') order.value = { col, direction: 'descending' }
  else order.value = undefined
}

// Reject identifiers with leading zeros and values whose precision would be
// lost on conversion to chart coordinates. Table cells always keep their text.
function safeMeasure(text: string) {
  if (typeof text !== 'string' || text.length > 24 || !/^[+-]?(?:0|[1-9]\d*)(?:\.\d+)?$/.test(text)) return false
  const value = Number(text)
  if (!Number.isFinite(value) || Math.abs(value) > Number.MAX_SAFE_INTEGER) return false
  const [integer, decimal = ''] = text.replace(/^[+-]/, '').split('.')
  const fraction = decimal.replace(/0+$/, '')
  return !fraction || (integer + fraction).replace(/^0+/, '').length <= 15
}

const axes = computed(() => {
  if (props.chartDisabled) return
  const { headers, rows } = props.table
  let label = props.labelIndex
  let value = props.valueIndex
  if (rows.length < 2 || rows.length > 48 || headers.length > 6 || rows.some(row => row.length !== headers.length)) return
  if (label === undefined && value === undefined) {
    // An unambiguous two-column series needs no knowledge of business names.
    if (headers.length !== 2) return
    const numeric = headers.map((_, col) => rows.every(row => safeMeasure(row[col])))
    if (numeric[0] === numeric[1]) return
    value = numeric[0] ? 0 : 1
    label = 1 - value
    const dimension = label
    if (rows.some(row => /^[+-]?\d+(?:\.\d+)?$/.test(row[dimension]))) return
  }
  if (label === undefined || value === undefined || label === value) return
  for (const col of [label, value]) {
    if (!Number.isInteger(col) || col < 0 || col >= headers.length || !headers[col].trim()) return
  }
  const labels = new Set<string>()
  for (const row of rows) {
    const name = row[label]?.trim()
    if (!name || labels.has(name) || !safeMeasure(row[value])) return
    labels.add(name)
  }
  return { label, value }
})
const view = ref<typeof views[number]['id']>('table')
const showTools = computed(() => !compact.value || expanded.value || view.value !== 'table')
const toolsLabel = computed(() => axes.value ? '筛选或切换视图' : '筛选当前结果')
watch([() => props.table, () => props.chart, axes], () => {
  query.value = ''
  order.value = undefined
  page.value = 0
  view.value = axes.value && (props.chart === 'bar' || props.chart === 'line') ? props.chart : 'table'
  expanded.value = view.value !== 'table'
}, { immediate: true })

async function openTools() {
  expanded.value = true
  await nextTick()
  filter.value?.focus()
}
function clearFilter() {
  query.value = ''
  filter.value?.focus()
}
async function closeTools() {
  query.value = ''
  expanded.value = false
  await nextTick()
  openers.value[0]?.focus()
}
function dismissFilter() {
  if (query.value) clearFilter()
  else if (compact.value && view.value === 'table' && expanded.value) void closeTools()
}
</script>

<style scoped>
.reachai-results {
  --rule: var(--reachai-chat-border, color-mix(in srgb, currentColor 12%, transparent));
  --tint: rgb(var(--reachai-chat-primary-rgb, 99 102 241) / 0.08);
  --accent: color-mix(in srgb, var(--reachai-chat-primary, currentColor) 72%, var(--reachai-chat-text, currentColor));
  min-width: 0;
  max-width: 100%;
  border-radius: calc(var(--reachai-chat-card-radius, 12px) - 2px);
  border: 1px solid var(--rule);
  background: var(--reachai-chat-glass-interaction, var(--reachai-chat-surface, transparent));
  font-variant-numeric: tabular-nums;
  line-height: 1.45;
  overflow: hidden;
}
.reachai-results__tools, .reachai-results__pager, .reachai-results__matches {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  padding: 7px 10px;
  font-size: 12px;
  color: var(--reachai-chat-text-secondary);
  background: color-mix(in srgb, currentColor 3%, transparent);
}
.reachai-results__tools { border-block-end: 1px solid var(--rule); }
.reachai-results input {
  flex: 1 1 108px;
  min-width: 0;
  padding: 5px 8px;
  border: 1px solid var(--rule);
  border-radius: 7px;
  font: inherit;
  font-size: 12.5px;
  background: var(--reachai-chat-glass-control, var(--reachai-chat-surface, #ffffff));
  color: var(--reachai-chat-text);
}
.reachai-results__pager { border-block-start: 1px solid var(--rule); }
.reachai-results__pager span, .reachai-results__matches span { margin-inline-end: auto; }
.reachai-results__views {
  display: inline-flex;
  flex-wrap: wrap;
  gap: 2px;
  padding: 2px;
  border-radius: 7px;
  background: color-mix(in srgb, currentColor 7%, transparent);
}
.reachai-results button {
  border: 0;
  background: transparent;
  border-radius: 5px;
  padding: 3px 8px;
  min-height: 26px;
  color: inherit;
  font: inherit;
  cursor: pointer;
  transition: background 120ms ease, color 120ms ease;
}
.reachai-results button:hover:enabled { background: var(--tint); }
.reachai-results button:disabled { color: var(--reachai-chat-text-muted); cursor: default; opacity: 0.55; }
.reachai-results button[aria-pressed="true"] {
  background: var(--reachai-chat-surface, #ffffff);
  color: var(--accent);
  font-weight: 650;
  box-shadow: 0 1px 2px rgb(15 23 42 / 0.08);
}
.reachai-results button:focus-visible, .reachai-results input:focus-visible {
  outline: 2px solid var(--reachai-chat-primary);
  outline-offset: -2px;
}
.reachai-results__viewport {
  overflow-x: auto;
  overscroll-behavior-inline: contain;
  scrollbar-width: thin;
}
.reachai-results__viewport:focus-visible {
  outline: 2px solid var(--reachai-chat-primary, currentColor);
  outline-offset: -2px;
}
.reachai-results table { width: 100%; border-collapse: collapse; font-size: 13px; color: inherit; }
.reachai-results th, .reachai-results td {
  min-width: 4.2em;
  padding: 7px 10px;
  text-align: start;
  word-break: normal;
  overflow-wrap: anywhere;
}
.reachai-results th {
  padding-block: 4px;
  font-size: 12px;
  font-weight: 600;
  color: var(--reachai-chat-text-secondary);
  background: color-mix(in srgb, currentColor 4%, transparent);
}
.reachai-results__heading, .reachai-results .reachai-results__sort {
  display: flex;
  gap: 5px;
  align-items: center;
}
.reachai-results .reachai-results__sort {
  padding-inline: 0;
  text-align: inherit;
  overflow-wrap: anywhere;
  font-weight: 600;
}
.reachai-results .reachai-results__open {
  display: grid;
  place-items: center;
  min-width: 26px;
  color: var(--reachai-chat-text-secondary);
}
.reachai-results .numeric .reachai-results__heading { justify-content: flex-end; }
.reachai-results__sort svg { flex: none; }
.reachai-results__sort path { opacity: 0.34; }
[aria-sort="ascending"] .ascending, [aria-sort="descending"] .descending { opacity: 1; fill: var(--accent); }
.reachai-results td { border-top: 1px solid var(--rule); }
.reachai-results .numeric { text-align: end; }
.reachai-results td.numeric { font-weight: 600; white-space: nowrap; }
.reachai-results__total {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 4px 12px;
  padding: 7px 10px;
  background: var(--tint);
  border-top: 1px solid var(--rule);
  font-size: 12.5px;
  font-weight: 550;
  overflow-wrap: anywhere;
}
.reachai-results__value {
  margin-inline-start: auto;
  font-size: 14.5px;
  font-weight: 700;
  color: var(--accent);
}
.reachai-results__total small { margin-inline-start: 4px; font-weight: 400; color: var(--reachai-chat-text-secondary); }
@media (forced-colors: active) {
  .reachai-results button[aria-pressed="true"] { outline: 1px solid Highlight; }
}
</style>
