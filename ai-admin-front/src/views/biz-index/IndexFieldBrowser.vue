<template>
  <section class="field-browser" aria-label="字段与检索文本">
    <p v-if="!fields.length" role="alert">没有可显示的字段定义，请检查索引配置。</p>
    <div v-else class="columns">
      <div class="field-list">
        <header>
          <h3>字段定义 <small>{{ fields.length }} / 64</small></h3>
          <div class="filters" role="group" aria-label="按字段用途筛选">
            <button v-for="option in options" :key="option.key" type="button" :aria-pressed="filter === option.key"
              :disabled="!option.count" @click="filter = option.key">{{ option.label }} <span>{{ option.count }}</span></button>
          </div>
        </header>
        <LiquidGlassInput v-if="fields.length > 12" v-model="term" clearable :prefix-icon="Search"
          aria-label="搜索字段" placeholder="搜索字段名或显示名称" />
        <div ref="list" class="rows" role="group" aria-label="字段定义表">
          <div class="row heading" aria-hidden="true">
            <span>字段 <small v-if="requiredCount"><b v-if="requiredCount < fields.length">*</b>{{ requiredCount === fields.length ? '全部必填' : '必填' }}</small></span>
            <span>类型</span><span>检索用途</span><span>权重</span>
          </div>
          <button v-for="field in visible" :key="field.name" class="row" type="button"
            :aria-pressed="selected?.name === field.name" @click="chosen = field.name">
            <span class="name">
              <strong>{{ field.label || field.name }}<b v-if="field.required && requiredCount < fields.length" aria-hidden="true">*</b></strong>
              <span v-if="field.label && field.name !== field.label" class="key">{{ field.name }}</span>
              <span class="sr-only">{{ field.required ? '必填' : '可选' }}</span>
            </span>
            <span class="type">{{ fieldLabels[field.type] }}</span>
            <span class="roles">
              <span v-if="field.semantic" class="semantic">语义</span>
              <span v-if="field.keyword" class="keyword">关键词</span>
              <span v-if="field.filterable" class="filterable">过滤</span>
              <span v-if="!field.semantic && !field.keyword && !field.filterable">未参与检索</span>
            </span>
            <span class="weight" :class="{ boosted: field.keyword && field.weight > 1 }"><span>权重 </span>{{ field.weight }}</span>
          </button>
          <p v-if="!visible.length" class="empty" role="status">没有符合条件的字段 <button type="button" @click="reset">清空筛选</button></p>
        </div>
      </div>

      <aside aria-label="模板与预览">
        <header><h3>文本模板</h3><small>{{ template.trim() ? '自定义' : '自动组合' }}</small></header>
        <div class="mapping">
          <div class="source" v-if="parts.length">
            <template v-for="(part, i) in parts" :key="i">
              <button v-if="part.name" type="button" :class="{ current: part.name === selected?.name }"
                :aria-label="'定位字段 ' + part.name" @click="locate(part.name)">{{ part.raw }}</button>
              <template v-else>{{ part.raw }}</template>
            </template>
          </div>
          <p v-else>尚未配置语义字段。</p>
          <div v-if="parts.length" class="preview">
            <h4><el-icon aria-hidden="true"><Bottom /></el-icon>检索文本预览 <small>使用示例值</small></h4>
            <div class="rendered"><span v-for="(part, i) in parts" :key="i"
              :class="{ highlight: part.name && part.name === selected?.name }">{{ part.value }}</span></div>
          </div>
          <p v-if="selected" class="hint" role="status">
            <el-icon aria-hidden="true"><InfoFilled /></el-icon>
            <span><strong>{{ selected.label || selected.name }}</strong>{{ hint }}</span>
          </p>
        </div>
      </aside>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { Bottom, InfoFilled, Search } from '@element-plus/icons-vue'
import { LiquidGlassInput } from '@/components/common/liquid-glass'
import type { IndexField } from '@/types/bizIndex'
import { autoTemplate, fieldLabels, templatePreview } from './indexModel'

const props = defineProps<{ fields: IndexField[]; template: string }>()
const roles = [
  { key: 'semantic', label: '语义' },
  { key: 'keyword', label: '关键词' },
  { key: 'filterable', label: '过滤' },
] as const
type Filter = 'all' | typeof roles[number]['key']
const filter = ref<Filter>('all')
const term = ref('')
const chosen = ref('')
const list = ref<HTMLElement>()
const options = computed(() => [
  { key: 'all' as const, label: '全部', count: props.fields.length },
  ...roles.map(role => ({ ...role, count: props.fields.filter(f => f[role.key]).length })),
])
const requiredCount = computed(() => props.fields.filter(f => f.required).length)
const visible = computed(() => {
  const role = filter.value
  const query = term.value.trim().toLowerCase()
  return props.fields.filter(f => (role === 'all' || f[role])
    && (!query || f.label.toLowerCase().includes(query) || f.name.toLowerCase().includes(query)))
})
const parts = computed(() => {
  const raw = props.template.trim() || autoTemplate(props.fields)
  if (!raw) return []
  const semantic = new Set(props.fields.filter(f => f.semantic).map(f => f.name))
  return raw.split(/(\{[^{}]+\})/g).filter(Boolean).map(piece => {
    const key = piece.match(/^\{([^{}|]+)(?:\|[^{}]*)?\}$/)?.[1]
    return { name: key && semantic.has(key) ? key : '', raw: piece, value: key ? templatePreview(piece, props.fields) : piece }
  })
})
const used = computed(() => new Set(parts.value.map(p => p.name).filter(Boolean)))
const selected = computed(() => visible.value.find(f => f.name === chosen.value)
  ?? visible.value.find(f => used.value.has(f.name)) ?? visible.value[0])
const hint = computed(() => {
  const field = selected.value
  if (!field?.semantic) return '未参与语义检索，不会写入检索文本。'
  if (!used.value.has(field.name)) return '已勾选语义，当前模板未引用该字段。'
  return '的值会填入模板，参与语义检索。'
})

function reset() {
  filter.value = 'all'
  term.value = ''
}
async function locate(name: string) {
  if (!visible.value.some(f => f.name === name)) reset()
  chosen.value = name
  await nextTick()
  list.value?.querySelector<HTMLButtonElement>('[aria-pressed="true"]')?.focus()
}
watch(() => props.fields, () => {
  if (props.fields.length <= 12) term.value = ''
  if (!options.value.some(o => o.key === filter.value && o.count)) reset()
})
</script>

<style scoped lang="scss">
.field-browser { container: field-browser / inline-size; font-size: 14px; color: var(--text-primary); }
.columns { display: grid; grid-template-columns: minmax(0, 2fr) minmax(0, 1fr); gap: 24px; }
.field-list { min-width: 0; container: field-list / inline-size; }
header, h3, h4, .roles, .filters, .name, .hint { display: flex; align-items: center; gap: 8px; }
header { justify-content: space-between; flex-wrap: wrap; margin-bottom: 12px; min-height: 34px; }
h3, h4, p { margin: 0; }
h3 { font-size: 16px; font-weight: 600; }
small, .heading, .type, .hint, .empty { font-size: 13px; font-weight: 400; color: var(--text-secondary); }
button { appearance: none; margin: 0; background: transparent; border: 0; color: inherit; font: inherit; cursor: pointer; }
button:focus-visible { outline: 2px solid var(--border-focus); outline-offset: -2px; }
.filters { border-radius: 9px; gap: 2px; padding: 3px; background: var(--surface-reading-stripe); }
.filters button { padding: 5px 10px; border-radius: 7px; font-size: 13px; color: var(--text-secondary); }
.filters button span, .weight, small { font-variant-numeric: tabular-nums; }
.filters button:disabled { color: var(--text-disabled); cursor: default; }
.filters button[aria-pressed='true'] { color: var(--brand-on-surface); background: var(--surface-reading-current); font-weight: 600; }
.filters button:not(:disabled,[aria-pressed='true']):hover, button.row:hover { background: var(--surface-reading-hover); }
.field-list :deep(.liquid-glass-input) { margin-bottom: 12px; }
.rows, .mapping { background: var(--surface-reading-header); border-radius: 12px; border: 1px solid var(--border-divider); }
.rows { overflow: hidden auto; max-height: 520px; }
.row { display: grid; width: 100%; grid-template-columns: minmax(0,1fr) 14% minmax(170px, 31%) 66px; gap: 8px; align-items: center; padding: 10px 16px; min-height: 52px; text-align: left; }
.row > :last-child { text-align: right; }
.heading { position: sticky; top: 0; z-index: 1; background: var(--surface-reading-sticky); min-height: 40px; }
.heading small { font-size: 12px; margin-left: 6px; }
button.row { border-top: 1px solid var(--border-divider); scroll-margin-top: 44px; }
button.row[aria-pressed='true'] { background: var(--surface-reading-hover); border-inline-start: 3px solid var(--brand-on-surface); padding-inline-start: 13px; }
.name, .roles { flex-wrap: wrap; row-gap: 3px; overflow-wrap: anywhere; }
.name strong { font-weight: 550; }
b { color: var(--status-danger); margin-inline: 2px; }
.key { font: 13px var(--font-family-mono); color: var(--text-secondary); }
.roles { gap: 5px; font-size: 12px; color: var(--text-muted); }
.roles span { padding: 3px 7px; border-radius: 5px; }
.semantic, .source button { color: var(--brand-on-surface); background: var(--surface-reading-current); }
.keyword { color: color-mix(in srgb, var(--status-info) 80%, var(--text-primary)); background: var(--status-info-soft); }
.filterable { color: color-mix(in srgb, var(--status-success) 76%, var(--text-primary)); background: var(--status-success-soft); }
.boosted { color: var(--brand-on-surface); font-weight: 650; }
.weight span { display: none; }
.sr-only { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
.empty { text-align: center; padding: 22px 0; }
.empty button { color: var(--brand-on-surface); }
.mapping { padding: 18px; overflow-wrap: anywhere; }
.source, .rendered { white-space: pre-wrap; line-height: 2; }
.source { font-family: var(--font-family-mono); font-size: 13px; }
.source button { padding: 0 5px; max-width: 100%; overflow-wrap: anywhere; border-radius: 5px; line-height: 1.75; }
.source button.current, .source button:hover { color: var(--text-on-brand); background: var(--brand-active); }
h4 { margin: 18px 0 12px; font-size: 14px; font-weight: 600; }
h4 :deep(.el-icon) { color: var(--brand-on-surface); }
h4 small { margin-left: auto; }
.rendered { padding: 12px; border-radius: 8px; background: var(--surface-reading-stripe); }
.highlight { color: var(--brand-on-surface); font-weight: 600; }
.hint { align-items: flex-start; border-top: 1px solid var(--border-divider); padding-top: 14px; margin-top: 18px; line-height: 1.65; }
.hint :deep(.el-icon) { margin-top: 4px; flex: none; }
@container field-browser (max-width: 820px) {
  .columns { grid-template-columns: minmax(0,1fr); gap: 18px; }
  .mapping { display: grid; grid-template-columns: repeat(2, minmax(0,1fr)); gap: 16px; }
  h4 { margin-top: 0; }
  .hint { grid-column: 1/-1; margin: 0; }
}
@container field-browser (max-width: 570px) {
  .mapping { display: block; padding: 14px; }
  h4 { margin-top: 14px; }
  .hint { margin-top: 12px; }
}
@container field-list (max-width: 480px) {
  .filters { width: 100%; }
  .filters button { flex: 1; padding: 7px 1px; font-size: 12px; }
  .heading { display: none; }
  .row { grid-template-columns: minmax(0,1fr) auto; padding: 12px; }
  button.row { scroll-margin-top: 2px; }
  button.row[aria-pressed='true'] { padding-inline-start: 9px; }
  .type { text-align: right; }
  .weight { font-size: 12px; }
  .weight span { display: inline; }
  .name .sr-only { position: static; width: auto; height: auto; clip-path: none; font-size: 12px; color: var(--text-secondary); }
  .name b { display: none; }
}
</style>
