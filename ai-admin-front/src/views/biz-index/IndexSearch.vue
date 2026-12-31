<template>
  <section ref="panel" class="search-test" aria-label="检索测试">
    <LiquidGlassEmptyState v-if="unavailable" compact :title="index.status === 'PENDING' ? '索引尚未激活' : '暂无可检索记录'"
      :description="stats?.recordCount ? '请在数据同步中查看处理进度和失败原因。' : '请先激活索引并通过 SDK 同步记录。'">
      <LiquidGlassButton v-if="stats?.recordCount" @click="emit('sync')">查看数据同步</LiquidGlassButton>
      <LiquidGlassButton v-else @click="emit('guide')">查看 SDK 接入</LiquidGlassButton>
    </LiquidGlassEmptyState>
    <div v-else class="workspace">
      <div class="query">
        <header>
          <div class="switch" role="group" aria-label="查询对象">
            <button type="button" :aria-pressed="!similar" @click="switchQuery(false)"><el-icon><Search /></el-icon>文本检索</button>
            <button type="button" :aria-pressed="similar" @click="switchQuery(true)"><el-icon><Connection /></el-icon>相似记录</button>
          </div>
          <span v-if="stats" class="ready">{{ stats.readyCount.toLocaleString() }} 条可检索</span>
        </header>
        <div class="input-line">
          <LiquidGlassInput ref="input" v-model="query" source="backdrop" clearable :maxlength="similar ? 128 : 2048"
            :placeholder="hint" aria-label="检索内容" @keydown.enter="onEnter" />
          <LiquidGlassButton type="primary" :icon="Search" :loading="loading" :disabled="!query.trim()" @click="search">检索</LiquidGlassButton>
        </div>
        <button class="parameters-summary" type="button" :aria-expanded="showSettings" @click="showSettings = !showSettings">
          <el-icon><Operation /></el-icon>
          <span>{{ modes[mode] }} · 最多 {{ topK || 10 }} 条<span v-if="threshold"> · ≥ {{ threshold }}</span><span v-if="filters.length"> · 过滤 {{ filters.length }}</span></span>
          <span>{{ showSettings ? '收起' : '设置' }}</span><el-icon><ArrowUp v-if="showSettings" /><ArrowDown v-else /></el-icon>
        </button>
      </div>

      <aside aria-label="检索设置" :class="{ expanded: showSettings }">
        <header><h3><el-icon><Operation /></el-icon>检索设置</h3>
          <LiquidGlassButton link :icon="RefreshLeft" :disabled="defaults" @click="reset">重置</LiquidGlassButton>
        </header>
        <div class="modes" role="group" aria-label="匹配方式" v-if="!similar">
          <button v-for="key in modeKeys" :key="key" type="button" :aria-pressed="mode === key" @click="textMode = key">
            <el-icon v-if="mode === key"><Check /></el-icon>{{ modes[key] }}
          </button>
        </div>
        <p class="help">{{ similar ? '使用参照记录的向量查找相似记录，结果排除它本身。' : descriptions[mode] }}</p>
        <div class="limits">
          <label>最多返回<el-input-number v-model="topK" :min="1" :max="50" :precision="0" controls-position="right" aria-label="最多返回" /></label>
          <label>最低得分<el-input-number v-model="threshold" :min="0" :max="1" :step="0.05" controls-position="right" aria-label="最低得分" /></label>
        </div>
        <div class="filters">
          <header><h4>过滤条件</h4><span v-if="filters.length">全部满足 · {{ filters.length }}/16</span></header>
          <div v-for="(filter, i) in filters" :key="i" class="filter">
            <el-select v-model="filter.field" :aria-label="`过滤字段 ${i + 1}`" @change="filter.op = 'EQ'; filter.raw = ''">
              <el-option v-for="f in filterable" :key="f.name" :value="f.name" :label="f.label || f.name" />
            </el-select>
            <el-select v-model="filter.op" :aria-label="`匹配条件 ${i + 1}`">
              <el-option v-for="op in allowedOperators(fieldType(filter.field))" :key="op" :value="op" :label="operators[op]" />
            </el-select>
            <el-button link :icon="Close" :aria-label="`移除条件 ${i + 1}`" @click="filters.splice(i, 1)" />
            <el-input v-model="filter.raw" :placeholder="placeholder(filter)" :aria-label="`过滤值 ${i + 1}`" @keydown.enter="onEnter" />
          </div>
          <button v-if="filterable.length" type="button" class="add" :disabled="filters.length >= 16" @click="addFilter()">
            <el-icon><Plus /></el-icon>添加过滤条件
          </button>
          <p v-else class="help">此索引没有可过滤字段。</p>
        </div>
      </aside>

      <div class="response" aria-live="polite">
        <LiquidGlassNotice v-if="error" type="error" title="检索未完成" :description="error" />
        <p v-else-if="loading" class="wait" role="status"><el-icon class="is-loading"><Loading /></el-icon>正在检索…</p>
        <template v-else-if="result">
          <header><h3>匹配记录</h3><span>返回 {{ result.total }} 条 · {{ result.costMs }} ms</span></header>
          <LiquidGlassEmptyState v-if="!result.results.length" compact title="没有符合条件的记录"
            description="试试其他关键词，或放宽过滤条件和最低得分。">
            <LiquidGlassButton v-if="!defaults" @click="reset">重置检索设置</LiquidGlassButton>
          </LiquidGlassEmptyState>
          <article v-for="(row, i) in result.results" :key="row.bizId">
            <span class="rank">{{ i + 1 }}</span>
            <div>
              <div class="identity">
                <button class="copy-id" type="button" :aria-label="'复制业务 ID ' + row.bizId" title="复制业务 ID" @click="copyId(row.bizId)">
                  业务 ID <strong :class="{ matched: row.matchSource === 'EXACT' && text.trim() === row.bizId }">{{ row.bizId }}</strong><el-icon><CopyDocument /></el-icon>
                </button>
                <span class="source">{{ sourceLabel(row.matchSource) }}</span>
                <span v-if="row.bizType">{{ row.bizType }}</span>
                <span v-if="row.sourceVersion">来源版本 {{ row.sourceVersion }}</span>
              </div>
              <p><template v-for="(piece, j) in fragments(row)" :key="j"><mark v-if="piece.hit">{{ piece.text }}</mark><template v-else>{{ piece.text }}</template></template></p>
              <LiquidGlassButton type="primary" link :icon="Connection" @click="switchQuery(true, row.bizId)">找相似</LiquidGlassButton>
            </div>
            <div class="score">得分 <b>{{ row.score.toFixed(4) }}</b>
              <meter :value="row.score" max="1" aria-label="匹配得分" />
            </div>
          </article>
        </template>
        <div v-else class="scope">
          <h3>{{ similar ? '选择参照记录' : '当前检索范围' }}</h3>
          <p v-if="similar">输入已就绪记录的业务 ID。也可以先用文本检索，在结果中点击「找相似」。</p>
          <template v-else>
            <dl>
              <div v-if="mode === 'HYBRID' || mode === 'VECTOR'">
                <dt><el-icon><MagicStick /></el-icon>语义字段</dt>
                <dd>{{ semanticNames || '未配置' }}</dd>
              </div>
              <div v-if="mode !== 'VECTOR'">
                <dt><el-icon><Key /></el-icon>{{ mode === 'EXACT' ? '精确匹配' : '关键词字段' }}</dt>
                <dd>{{ keywordNames }}</dd>
              </div>
              <div v-if="filterable.length">
                <dt><el-icon><Filter /></el-icon>可过滤字段</dt>
                <dd>
                  <button v-for="f in filterable" :key="f.name" type="button" class="chip" :disabled="filters.length >= 16"
                    :aria-label="'按' + (f.label || f.name) + '过滤'" @click="addFilter(f.name)">{{ f.label || f.name }}<el-icon><Plus /></el-icon></button>
                </dd>
              </div>
            </dl>
          </template>
        </div>
        <div class="privacy"><el-icon><Lock /></el-icon>仅展示索引摘要。面向员工的结果需按权限回源读取。</div>
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { copyAiCodingText } from '@/utils/aiCodingClipboard'
import { ArrowDown, ArrowUp, Check, Close, Connection, CopyDocument, Filter, Key, Loading, Lock, MagicStick, Operation, Plus, RefreshLeft, Search } from '@element-plus/icons-vue'
import { LiquidGlassButton, LiquidGlassEmptyState, LiquidGlassInput, LiquidGlassNotice } from '@/components/common/liquid-glass'
import { bizIndexSearch } from '@/api/bizIndex'
import type { BizIndex, BizIndexStats, BizSearchItem, BizSearchResponse, IndexField, SearchMode } from '@/types/bizIndex'
import { allowedOperators, modes, operators, parseConditions, type FilterInput } from './indexModel'
import { errorText } from './indexAccess'

const props = defineProps<{ index: BizIndex; stats?: BizIndexStats; fields: IndexField[]; active: boolean }>()
const emit = defineEmits<{ guide: []; sync: []; searched: [] }>()
const panel = ref<HTMLElement>()
const input = ref<InstanceType<typeof LiquidGlassInput>>()
const showSettings = ref(false)
const similar = ref(false)
const text = ref('')
const reference = ref('')
const textMode = ref<SearchMode>('HYBRID')
const query = computed({
  get: () => similar.value ? reference.value : text.value,
  set(value: string) { if (similar.value) reference.value = value; else text.value = value },
})
const mode = computed(() => similar.value ? 'VECTOR' : textMode.value)
const modeKeys: SearchMode[] = ['HYBRID', 'EXACT', 'KEYWORD', 'VECTOR']
const descriptions: Record<SearchMode, string> = {
  HYBRID: '结合关键词和语义，优先返回精确匹配。',
  EXACT: '完整匹配业务 ID 或关键词字段的值。',
  KEYWORD: '根据关键词字段查找，也会匹配完整编号。',
  VECTOR: '按语义相似度查找，适合自然语言描述。',
}
const hint = computed(() => {
  if (similar.value) return '输入参照记录的业务 ID'
  if (mode.value === 'EXACT') return '输入完整业务 ID 或关键词字段值'
  if (mode.value === 'VECTOR') return '用自然语言描述想找的记录'
  return mode.value === 'KEYWORD' ? '输入关键词或业务 ID' : '输入业务描述、关键词或业务 ID'
})
const names = (field: IndexField) => field.label || field.name
const semanticNames = computed(() => {
  const template = props.index.textTemplate?.trim()
  const tokens = new Set(Array.from(template?.matchAll(/\{([^{}|]+)(?:\|[^{}]*)?\}/g) ?? [], m => m[1]))
  return props.fields.filter(f => f.semantic && (!template || tokens.has(f.name))).map(names).join('、')
})
const keywordNames = computed(() => ['业务 ID', ...props.fields.filter(f => f.keyword).map(names)].join('、'))
const topK = ref(10)
const threshold = ref(0)
const filters = ref<FilterInput[]>([])
const defaults = computed(() => !filters.value.length && topK.value === 10 && threshold.value === 0 && (similar.value || mode.value === 'HYBRID'))
const filterable = computed(() => props.fields.filter(field => field.filterable))
const unavailable = computed(() => props.index.status === 'PENDING' || props.stats?.readyCount === 0)
const loading = ref(false)
const error = ref('')
const result = ref<BizSearchResponse>()
let sequence = 0

async function copyId(id: string) {
  if ((await copyAiCodingText(id)).copied) ElMessage.success('已复制业务 ID')
  else ElMessage.warning('请选中业务 ID 手动复制')
}
function fragments({ matchContent: content, matchSource }: BizSearchItem) {
  const term = text.value.trim()
  if (!content) return [{ text: '没有可展示的匹配摘要', hit: false }]
  if (similar.value || !term || !['KEYWORD', 'HYBRID'].includes(matchSource)) return [{ text: content, hit: false }]
  const pieces = content.split(term)
  return pieces.flatMap((part, i) => i ? [{ text: term, hit: true }, { text: part, hit: false }] : [{ text: part, hit: false }])
}
function reset() {
  if (!similar.value) textMode.value = 'HYBRID'
  topK.value = 10
  threshold.value = 0
  filters.value = []
  input.value?.focus()
}
function switchQuery(value: boolean, id?: string) {
  if (id) reference.value = id
  similar.value = value
  void nextTick(() => input.value?.focus())
}
function sourceLabel(source: string) { return modes[source as SearchMode] || source || '未提供匹配依据' }
function fieldType(name: string) { return filterable.value.find(f => f.name === name)?.type }
function addFilter(name?: string) {
  if (!filterable.value.length || filters.value.length >= 16) return
  showSettings.value = true
  filters.value.push({ field: name || filterable.value[0].name, op: 'EQ', raw: '' })
  const last = filters.value.length
  void nextTick(() => panel.value?.querySelector<HTMLInputElement>(`[aria-label="过滤值 ${last}"]`)?.focus())
}
function placeholder(filter: FilterInput) {
  const type = fieldType(filter.field)
  const text = type === 'date' ? 'yyyy-MM-dd' : type === 'boolean' ? 'true 或 false' : type === 'number' ? '数值' : '过滤值'
  return filter.op === 'IN' ? text + '，多个值用逗号隔开' : text
}

function onEnter(event: KeyboardEvent) {
  if (!event.isComposing && event.keyCode !== 229) void search()
}

async function search() {
  if (!props.active || loading.value || unavailable.value || !query.value.trim()) return
  const request = ++sequence
  result.value = undefined
  error.value = ''
  loading.value = true
  try {
    const conditions = parseConditions(filters.value, props.fields)
    showSettings.value = false
    const { data } = await bizIndexSearch(props.index.indexCode, {
      ...(similar.value ? { similarBizId: query.value.trim() } : { query: query.value.trim() }),
      topK: topK.value || 10,
      mode: mode.value,
      scoreThreshold: threshold.value || 0,
      conditions,
    })
    if (request !== sequence || !props.active) return
    if (!Array.isArray(data?.results) || data.results.some(item => !item?.bizId || !Number.isFinite(item.score))) {
      throw new Error('检索结果格式异常，请重试。')
    }
    result.value = data
    emit('searched')
  } catch (e) {
    if (request === sequence) error.value = errorText(e)
  } finally { if (request === sequence) loading.value = false }
}

function clearResults() {
  sequence++
  result.value = undefined
  error.value = ''
  loading.value = false
}
watch([similar, query, mode, topK, threshold, filters, () => props.index.updateTime, unavailable, () => props.active],
  clearResults, { deep: true, flush: 'sync' })
watch(() => props.index.fieldSchema, () => { filters.value = [] })
onBeforeUnmount(() => { sequence++ })
</script>

<style scoped lang="scss">
.search-test { container-type: inline-size; font-size: 14px; }
.workspace {
  display: grid; grid-template-columns: minmax(0, 1fr) clamp(300px, 29cqi, 360px); gap: 0 clamp(18px, 2.4cqi, 36px);
  grid-template-rows: auto 1fr; align-items: start;
}
aside { grid-area: 1 / 2 / 3 / 3; background: var(--surface-reading-header); padding: 18px; border: 1px solid var(--border-divider); border-radius: 12px; }
header, .switch, button, .input-line, h3, dt, dd, .identity, .wait, .privacy { display: flex; align-items: center; gap: 8px; }
header { justify-content: space-between; flex-wrap: wrap; }
header span, .help, .privacy, .scope p, .parameters-summary, .wait { color: var(--text-secondary); font-size: 13px; line-height: 1.6; }
header .ready { color: var(--status-success); }
button { cursor: pointer; }
button:disabled { opacity: .6; cursor: default; }
button:focus-visible { outline: 2px solid var(--border-focus); outline-offset: 2px; }
h3, h4 { margin: 0; font-size: 16px; font-weight: 620; }
h4 { font-size: 14px; }
h3 .el-icon, dt .el-icon { font-size: 17px; color: var(--brand-on-surface); }
.switch { background: var(--surface-reading-stripe); padding: 3px; border-radius: 9px; gap: 2px; border: 1px solid var(--border-divider); }
.switch button, .modes button, .add, .chip {
  background: transparent; border: 1px solid transparent; color: var(--text-secondary); font: inherit;
  justify-content: center; font-size: 13px; padding: 0 14px; min-height: 32px; border-radius: 7px; gap: 5px;
}
.switch button[aria-pressed=true] { color: var(--brand-on-surface); font-weight: 600; background: var(--surface-reading-sticky); border-color: var(--border-divider); }
.switch .el-icon { font-size: 16px; }
.input-line { gap: 12px; margin-top: 18px; }
.input-line > :first-child { min-width: 0; flex: 1; }
.input-line > :last-child { flex: none; }
.parameters-summary { display: none; background: none; border: 0; padding: 0; width: 100%; text-align: start; font-size: 12px; }
.parameters-summary > span:first-of-type { flex: 1; }
.parameters-summary > span:last-of-type, .parameters-summary .el-icon { color: var(--brand-on-surface); }
.copy-id { border: 0; padding: 0; gap: 5px; font: inherit; background: none; color: inherit; min-width: 0; }
.copy-id:hover { color: var(--brand-on-surface); }
.identity strong.matched, mark { background: var(--surface-reading-current); color: var(--brand-on-surface); font-weight: 610; }
.modes, .limits { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; margin-top: 16px; }
.modes button, .chip { background: var(--surface-reading-header); border-color: var(--border-readable); }
.modes button[aria-pressed=true], .switch button:hover, .modes button:hover, .chip:hover, .add:hover {
  border-color: var(--border-focus); color: var(--brand-on-surface); background: var(--surface-reading-hover);
}
.modes button[aria-pressed=true] { font-weight: 600; }
.help { font-size: 12px; margin: 9px 0; }
.limits { gap: 14px; }
.limits label { min-width: 0; font-size: 13px; }
.limits :deep(.el-input-number) { width: 100%; margin-top: 8px; }
.filters { margin-top: 18px; padding-top: 16px; border-top: 1px solid var(--border-divider); }
.filter { display: grid; grid-template-columns: minmax(0,1fr) minmax(94px,.85fr) 22px; gap: 8px; margin: 12px 0; }
.filter > :last-child { grid-column: 1 / -1; }
.add { margin-top: 12px; color: var(--brand-on-surface); border: 1px dashed var(--border-readable); width: 100%; min-height: 36px; }
.response { padding-top: 22px; margin-top: 24px; border-top: 1px solid var(--border-divider); min-width: 0; }
.scope dl { margin: 12px 0; }
.scope dl > div { display: flex; align-items: flex-start; padding-block: 10px; line-height: 1.7; }
dt { width: 124px; flex: none; color: var(--text-secondary); font-size: 13px; }
dd { flex-wrap: wrap; margin: 0; overflow-wrap: anywhere; }
.chip { padding-inline: 9px; min-height: 28px; }
.privacy { border-top: 1px solid var(--border-divider); margin-top: 22px; padding: 16px 0 4px; font-size: 12px; }
.privacy .el-icon { font-size: 15px; flex: none; }
article { display: grid; grid-template-columns: 26px minmax(0, 1fr) auto; gap: 12px; padding: 18px 0 10px; }
article + article { border-top: 1px solid var(--border-divider); }
.rank { display: grid; place-items: center; height: 24px; font-weight: 600; border-radius: 6px; background: var(--surface-reading-current); color: var(--brand-on-surface); }
article p { line-height: 1.6; white-space: pre-wrap; overflow-wrap: anywhere; margin: 8px 0 2px; }
.identity { flex-wrap: wrap; overflow-wrap: anywhere; font-size: 12px; color: var(--text-secondary); }
.identity strong { font: 600 14px/1.6 var(--font-family-mono); color: var(--text-primary); }
.source { padding: 2px 6px; border-radius: 5px; background: var(--status-info-soft); color: var(--status-info); }
.score { color: var(--text-secondary); font-size: 12px; font-variant-numeric: tabular-nums; }
.score b { font-size: 15px; color: var(--brand-on-surface); }
meter { display: block; width: 100%; height: 8px; margin-top: 5px; }
meter::-webkit-meter-bar { background: var(--border-divider); border: 0; }
meter::-webkit-meter-optimum-value { background: var(--brand-on-surface); }
@container (max-width: 815px) {
  .workspace { grid-template-columns: minmax(0,1fr); gap: 18px; }
  aside { grid-area: auto; padding: 14px; }
  .modes { grid-template-columns: repeat(4, minmax(0, 1fr)); }
  .modes button { padding: 0 4px; }
  .response { margin: 0; padding-top: 4px; border: 0; }
  .parameters-summary { display: flex; margin-top: 10px; min-height: 32px; }
  aside:not(.expanded) { display: none; }
}
@container (max-width: 540px) {
  .modes { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .switch button { padding-inline: 8px; }
  .scope dl > div { flex-direction: column; gap: 6px; }
  .filters:has(.filter) { padding-top: 10px; }
  .filter { grid-template-columns: minmax(0,1fr) 91px 20px; gap: 6px; }
  .copy-id strong { overflow-wrap: anywhere; }
  .input-line { margin-top: 12px; gap: 6px; }
  article { grid-template-columns: 24px minmax(0,1fr); gap: 10px; }
  .score { grid-column: 2; grid-row: 1; justify-self: end; align-self: start; }
  .identity { min-height: 24px; padding-right: 84px; gap: 4px; }
  article > div:nth-child(2) { grid-column: 2; grid-row: 1; }
  meter { display: none; }
}
</style>
