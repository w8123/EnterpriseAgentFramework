<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { Search, Filter, Share, List, ArrowLeft, ArrowRight, Switch, Close, Warning, Minus, Plus, Aim, EditPen, FolderOpened, Location } from '@element-plus/icons-vue'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassInput, LiquidGlassNav, LiquidGlassPagination, LiquidGlassSelect } from '@/components/common/liquid-glass'
import type { DisplayItem, ProjectSemantics } from '@/api/projectSemantics'
import type { BusinessResource, ResourceWorkspace, StageFilter } from '@/api/projectBusinessResources'
import type { PendingMethodChange } from '@/types/registry'
import { displayStatuses, inventoryScope, purposes, searchInventory } from './displayInventory'
import { capabilityStage, displayItemStage, stageFilterLabels, type AccessGroup, type ReleaseSnapshot } from './resourceAccess'
import { isCurrentResource } from './resourceModel'
import { indexDisplayPaths, relationNames, type DisplayNode, type Relation } from './displayPath'
import DisplayGraph from './DisplayGraph.vue'
import DisplayImpact from './DisplayImpact.vue'
import DisplayPathDetails from './DisplayPathDetails.vue'

const props = defineProps<{
  overview: ProjectSemantics; workspace: ResourceWorkspace; scope: string; keyword?: string; focus?: boolean
  stage?: StageFilter; release?: ReleaseSnapshot; pendingChanges?: Map<string, PendingMethodChange>
}>()
const emit = defineEmits<{ jump: [row: BusinessResource]; edit: [item?: DisplayItem]; clear: []; all: []; term: [key: string]; clearStage: [] }>()
const route = useRoute()
const query = ref('')
const status = ref('')
const purpose = ref('')
const association = ref('')
const batch = ref('')
const termKey = ref('')
const showFilter = ref(false)
const mode = ref<'graph' | 'list'>('graph')
const page = ref(1)
const size = ref(10)
const selected = ref('')
const field = ref(0)
const reverse = ref(false)
const panel = ref<DisplayNode | 'impact' | ''>('')
const relatedBy = ref<Relation>('field')
const limit = ref(20)
const chart = ref<InstanceType<typeof DisplayGraph>>()
const body = ref<HTMLElement>()
const detail = ref<HTMLElement>()
const filterCount = computed(() => [status.value, purpose.value, association.value, batch.value, termKey.value].filter(Boolean).length)
const scopeRows = computed(() => inventoryScope(props.overview.displayItems ?? [], props.scope))
const batches = computed(() => [...new Set(scopeRows.value.map(item => item.batch || ''))].sort())
// Prefix the filter value so an unlabelled batch remains distinct from all batches.
const capabilityStages = computed(() => {
  const map = new Map<string, AccessGroup>()
  for (const row of props.workspace.resources) {
    if (row.subjectType === 'PAGE' || !isCurrentResource(row)) continue
    const change = row.subjectType === 'BUSINESS_METHOD' ? props.pendingChanges?.get(row.qualifiedName) : undefined
    map.set(row.subjectType + '/' + row.qualifiedName,
      capabilityStage(row, props.release, props.workspace.release, change).group)
  }
  return map
})
const pagesOpen = computed(() => {
  const rel = props.release ?? props.workspace.release
  return Boolean(rel?.enabled && rel?.allowProject && rel?.pagesEnabled)
})
const rows = computed(() => {
  const base = inventoryScope(scopeRows.value, '', batch.value ? batch.value.slice(1) : undefined)
  return props.stage ? base.filter(row => displayItemStage(row, capabilityStages.value, pagesOpen.value) === props.stage) : base
})
const index = computed(() => indexDisplayPaths(rows.value, props.overview, props.workspace.resources))
const filtered = computed(() => {
  const scoped = searchInventory(rows.value, '', status.value, props.overview).filter(row => {
    return (!termKey.value || row.termKey === termKey.value) && (!purpose.value || row.purpose === purpose.value)
      && (!association.value || index.value.path(row).association === association.value)
  })
  const needle = query.value.trim().toLowerCase()
  if (!needle) return scoped
  const direct = new Set(searchInventory(scoped, needle, '', props.overview))
  return scoped.filter(row => {
    if (direct.has(row)) return true
    const path = index.value.path(row)
    return [path.purpose, path.pageTitle, ...path.sources.map(s => s.capability?.title)]
      .some(title => title?.toLowerCase().includes(needle))
  })
})
const position = computed(() => selected.value ? filtered.value.findIndex(row => row.key === selected.value) : 0)
const item = computed<DisplayItem | undefined>(() => filtered.value[position.value])
const path = computed(() => item.value && index.value.path(item.value))
const source = computed(() => path.value?.sources[field.value])
const pageRows = computed(() => filtered.value.slice((page.value - 1) * size.value, page.value * size.value).map(index.value.path))
const filterKeys = computed(() => new Set(filtered.value.map(row => row.key)))
const panelLabels = { page: '页面详情', term: '业务词条详情', item: '页面数据项详情', field: '返回字段详情', cap: '业务能力详情', impact: '影响分析' }
const relations = computed(() => item.value && index.value.related(item.value, source.value?.binding))
const options = computed(() => (Object.keys(relationNames) as Relation[]).filter(key => relations.value?.[key]?.size))
const relation = computed(() => options.value.includes(relatedBy.value) ? relatedBy.value : options.value[0])
const related = computed(() => [...relations.value?.[relation.value] ?? []])
const anchor = computed(() => ({ field: source.value?.binding.path, page: path.value?.pageTitle,
  term: path.value?.term?.term, cap: source.value?.binding.qualifiedName })[relation.value])
const hasUncertainLink = computed(() => !!path.value?.pageWarning || (!!item.value?.termKey && !path.value?.term)
  || (source.value && (!source.value.capability || item.value?.status !== 'MAPPED')))

function clearFilters() {
  status.value = purpose.value = association.value = termKey.value = batch.value = ''
  selected.value = ''
}
function reset() {
  clearFilters()
  query.value = ''
  showFilter.value = false
  emit('clear')
  if (!scopeRows.value.length && props.scope) emit('all')
}
function closePanel() {
  panel.value = ''
  reverse.value = false
}
function openPanel(node: DisplayNode) {
  if (panel.value === node) closePanel()
  else panel.value = node
}
function analyze(by: Relation = 'field') {
  relatedBy.value = by
  panel.value = 'impact'
  reverse.value = true
}
function select(row: DisplayItem) {
  selected.value = row.key
  page.value = Math.max(1, Math.ceil((position.value + 1) / size.value))
}
function jumpTo(row: DisplayItem) {
  // Reverse lookups ignore text and status filters but never change the module or batch.
  if (!filterKeys.value.has(row.key)) {
    query.value = status.value = purpose.value = association.value = termKey.value = ''
    emit('clear')
  }
  select(row)
  closePanel()
  mode.value = 'graph'
}
function step(offset: number) {
  const n = filtered.value.length
  if (n) select(filtered.value[(position.value + offset + n) % n])
}
function goToPage(value: number) {
  page.value = value
  selected.value = filtered.value[(value - 1) * size.value]?.key || ''
}
function escape(event: KeyboardEvent) {
  if (event.key !== 'Escape' || event.isComposing || event.defaultPrevented || (!panel.value && !showFilter.value)) return
  if (document.querySelector('.el-overlay:not([style*="display: none"]), [role=combobox][aria-expanded=true]')) return
  if (panel.value) closePanel()
  else showFilter.value = false
  event.preventDefault()
  event.stopPropagation()
}
onMounted(() => document.addEventListener('keydown', escape))
onBeforeUnmount(() => document.removeEventListener('keydown', escape))
watch([query, status, purpose, association, termKey, batch], () => {
  selected.value = ''
  page.value = 1
  closePanel()
  chart.value?.fit()
}, { flush: 'sync' })
watch(() => props.keyword, value => { query.value = value ?? '' }, { immediate: true })
watch([() => route.query.view, () => route.query.displayKey, () => route.query.termKey, () => route.query.displayBatch, () => route.query.displayStatus,
  () => props.scope, () => props.workspace.projectId], ([view, key, term, group, state]) => {
  closePanel()
  query.value = props.keyword ?? ''
  purpose.value = association.value = ''
  batch.value = typeof group === 'string' ? '=' + group : ''
  status.value = typeof state === 'string' && (state === 'GAP' || Object.prototype.hasOwnProperty.call(displayStatuses, state)) ? state : ''
  termKey.value = typeof term === 'string' ? term : ''
  selected.value = typeof key === 'string' ? key : ''
  mode.value = view === 'displays' ? 'list' : 'graph'
  page.value = Math.max(1, Math.ceil((position.value + 1) / size.value))
  showFilter.value = !!(status.value || termKey.value)
}, { immediate: true })
watch([mode, size], () => {
  if (mode.value === 'list') closePanel()
  page.value = Math.max(1, Math.ceil((position.value + 1) / size.value))
})
watch(item, () => {
  field.value = 0
  if (panel.value !== 'impact' || !options.value.length) closePanel()
  chart.value?.fit()
})
watch([item, relation, field, panel], () => {
  limit.value = 20
  if (detail.value) detail.value.scrollTop = 0
})
watch([page, size, filtered], () => {
  if (body.value) body.value.scrollTop = 0
})
watch(mode, async value => {
  if (value !== 'list') return
  await nextTick()
  body.value?.querySelector('.highlight')?.scrollIntoView?.({ block: 'nearest' })
})
</script>

<template>
  <LiquidGlassCard source="wallpaper" class="atlas" :class="{ wideFocus: focus }" aria-label="页面数据项与数据来源">
    <div v-if="stage" class="stage-filter-bar" role="status">
      <span class="stage-dot" :data-stage="stage" aria-hidden="true" />
      <span>阶段筛选：<b>{{ stageFilterLabels[stage] }}</b>（{{ filtered.length }} 个页面数据项）</span>
      <LiquidGlassButton link type="primary" @click="emit('clearStage')">查看全部</LiquidGlassButton>
    </div>
    <div class="graph-tools">
      <LiquidGlassNav class="view" aria-label="页面数据项视图">
        <button type="button" :aria-pressed="mode === 'list'" @click="mode = 'list'"><el-icon><List /></el-icon>页面数据项列表</button>
        <button type="button" :aria-pressed="mode === 'graph'" @click="mode = 'graph'"><el-icon><Share /></el-icon>关系图</button>
      </LiquidGlassNav>
      <LiquidGlassInput v-model="query" class="graph-search" clearable :prefix-icon="Search"
        placeholder="搜索页面数据项、业务词条、页面或返回字段" aria-label="搜索页面数据项、业务词条、页面或返回字段" />
      <LiquidGlassButton :icon="Filter" :type="showFilter || filterCount ? 'primary' : undefined"
        :aria-expanded="showFilter" @click="showFilter = !showFilter">筛选{{ filterCount ? ' · ' + filterCount : '' }}</LiquidGlassButton>
      <div class="graph-end">
        <span class="amount">{{ filtered.length }} 个页面数据项</span>
        <template v-if="mode === 'graph'">
          <span class="cut" />
          <LiquidGlassButton :disabled="!options.length" :icon="Switch" :type="reverse ? 'primary' : undefined"
            @click="reverse ? closePanel() : analyze()">{{ reverse ? '查看来源' : '影响分析' }}</LiquidGlassButton>
        </template>
        <LiquidGlassButton v-else-if="workspace.canManage" class="register" :icon="EditPen" @click="emit('edit')">登记或更新页面数据项</LiquidGlassButton>
      </div>
    </div>
    <div v-if="showFilter" class="filters">
      <LiquidGlassSelect v-model="status" clearable placeholder="全部状态" aria-label="映射状态">
        <el-option label="待处理缺口" value="GAP" />
        <el-option v-for="(label, key) in displayStatuses" :key="key" :label="label" :value="key" />
      </LiquidGlassSelect>
      <LiquidGlassSelect v-model="purpose" clearable placeholder="全部用途" aria-label="数据项用途">
        <el-option v-for="(label, key) in purposes" :key="key" :label="key === 'VALUE' ? '本值 / 字段值' : label" :value="key" />
      </LiquidGlassSelect>
      <LiquidGlassSelect v-model="association" clearable placeholder="词条关联状态" aria-label="词条关联状态">
        <el-option v-for="label in ['已关联', '未关联', '词条失效']" :key="label" :label="label" :value="label" />
      </LiquidGlassSelect>
      <LiquidGlassSelect v-if="batches.length > 1 || batch" v-model="batch" clearable placeholder="全部批次" aria-label="盘点批次">
        <el-option v-for="name in batches" :key="name" :label="name || '未标注批次'" :value="'=' + name" />
      </LiquidGlassSelect>
      <el-tag v-if="termKey" closable @close="termKey = ''">词条 · {{ index.terms.get(termKey)?.term || termKey }}</el-tag>
      <LiquidGlassButton link @click="clearFilters">清空筛选</LiquidGlassButton>
      <span v-if="!batch && batches.length === 1">批次 · {{ batches[0] || '未标注批次' }}</span>
    </div>
    <div v-if="!item || !path" class="zero">
      <el-icon :size="39"><FolderOpened /></el-icon>
      <b>{{ selected ? '当前范围找不到指定的页面数据项' : scopeRows.length ? '没有匹配的页面数据项' : '当前范围没有页面数据项记录' }}</b>
      <LiquidGlassButton v-if="scopeRows.length || scope" @click="reset">查看全部页面数据项</LiquidGlassButton>
      <LiquidGlassButton v-if="workspace.canManage && mode === 'graph'" @click="emit('edit')">登记或更新页面数据项</LiquidGlassButton>
    </div>
    <template v-else>
      <div v-show="mode === 'list'" class="table-wrap">
        <div ref="body" class="list-body">
          <table>
            <thead><tr><th>页面数据项</th><th>用途</th><th>所在页面</th><th>返回字段</th><th>映射状态</th><th>操作</th></tr></thead>
            <tbody>
              <tr v-for="entry in pageRows" :key="entry.row.key" :class="{ highlight: entry.row.key === item.key }" @click="jumpTo(entry.row)">
                <td><b>{{ entry.row.title }}</b>
                  <small class="term-state" :class="{ warn: entry.row.termKey && !entry.term }">
                    {{ entry.term ? '已关联词条 · ' + entry.term.term : entry.row.termKey ? '词条失效 · ' + entry.row.termKey : '未关联业务词条' }}
                  </small>
                  <small v-if="!batch && batches.length > 1" class="term-state">{{ entry.row.batch || '未标注批次' }}</small>
                </td>
                <td>{{ entry.purpose }}</td>
                <td>{{ entry.pageTitle || '未登记页面' }}</td>
                <td><code>{{ entry.sources[0]?.binding.path || '—' }}</code>
                  <small v-if="entry.sources.length > 1"> 等 {{ entry.sources.length }} 个字段</small>
                </td>
                <td><el-tag size="small" effect="plain" :type="entry.row.status === 'CONFLICT' ? 'danger' : entry.row.status === 'MAPPED' ? 'success' : 'warning'">
                  {{ displayStatuses[entry.row.status] }}</el-tag></td>
                <td><LiquidGlassButton link type="primary" @click.stop="jumpTo(entry.row)">查看关系图</LiquidGlassButton></td>
              </tr>
            </tbody>
          </table>
        </div>
        <div class="table-end">
          <span>批次 {{ !batch && batches.length > 1 ? '全部' : item.batch || '未标注批次' }} · 语义修订 {{ overview.revision }}</span>
          <LiquidGlassPagination :current-page="page" v-model:page-size="size" :total="filtered.length" @update:current-page="goToPage" />
        </div>
      </div>
      <div v-show="mode === 'graph'" class="investigate">
        <div class="canvas">
          <div class="canvas-head">
            <div class="map-kind">
              <h3>{{ reverse ? '影响分析' : '数据来源' }}</h3>
              <span class="pending" :class="{ danger: item.status === 'CONFLICT', mapped: item.status === 'MAPPED' }">
                <el-icon v-if="item.status !== 'MAPPED'"><Warning /></el-icon>{{ displayStatuses[item.status] }}
              </span>
            </div>
            <div v-if="filtered.length > 1" class="switcher">
              <button type="button" aria-label="上一个页面数据项" @click="step(-1)"><el-icon><ArrowLeft /></el-icon></button>
              <span>{{ position + 1 }} / {{ filtered.length }}</span>
              <button type="button" aria-label="下一个页面数据项" @click="step(1)"><el-icon><ArrowRight /></el-icon></button>
            </div>
          </div>
          <LiquidGlassSelect v-if="path.sources.length > 1" v-model="field" class="field-picker" aria-label="选择返回字段">
            <el-option v-for="({ binding }, i) in path.sources" :key="i" :value="i"
              :label="'字段 ' + (i + 1) + ' · ' + binding.path + ' · ' + binding.qualifiedName" />
          </LiquidGlassSelect>
          <DisplayGraph ref="chart" :path="path" :field="field" :reverse="reverse" :panel="panel" @node="openPanel" />
          <div class="canvas-foot">
            <span class="line-key"><i />资源关联</span>
            <span v-if="hasUncertainLink" class="line-key"><i class="dashed" />待核实关联</span>
            <span class="controls">
              <button type="button" aria-label="缩小关系图" @click="chart?.zoom(-1)"><el-icon><Minus /></el-icon></button>
              <button type="button" aria-label="重置缩放" @click="chart?.fit()">{{ chart?.percentage ?? 100 }}%</button>
              <button type="button" aria-label="放大关系图" @click="chart?.zoom(1)"><el-icon><Plus /></el-icon></button>
              <i class="cut" /><button type="button" aria-label="适应画布" @click="chart?.fit()"><el-icon><Aim /></el-icon><span>适应画布</span></button>
            </span>
          </div>
        </div>
        <aside v-if="panel" ref="detail" class="detail" aria-label="节点详情">
          <div class="detail-top">
            <h3>{{ panelLabels[panel] }}</h3>
            <LiquidGlassButton :icon="Close" link aria-label="关闭节点详情" @click="closePanel" />
          </div>
          <div v-if="panel === 'impact'" class="impact">
            <div class="choices">
              <button v-for="key in options" :key="key" type="button" :aria-pressed="relation === key" @click="relatedBy = key">{{ relationNames[key] }}</button>
            </div>
            <code>{{ anchor }}</code>
            <p>当前范围{{ batch ? '、当前批次' : '、全部批次' }}内有 {{ related.length }} 个相关页面数据项，包含当前项。
              {{ relation === 'field' ? '按同一能力与返回字段匹配。' : '关联范围仍需逐项核实。' }}</p>
            <button v-for="other in related.slice(0, limit)" :key="other.key" type="button" class="affected" @click="jumpTo(other)">
              <b>{{ other.title }}</b><el-icon><ArrowRight /></el-icon>
              <small>{{ index.path(other).pageTitle || '未登记页面' }} · {{ index.path(other).purpose }} · {{ displayStatuses[other.status] }}
                {{ filterKeys.has(other.key) ? '' : ' · 筛选外' }}</small>
            </button>
            <LiquidGlassButton v-if="related.length > limit" link @click="limit += 20">查看更多</LiquidGlassButton>
          </div>
          <DisplayPathDetails v-else :path="path" :field="field" :panel="panel" :can-manage="workspace.canManage" :can-analyze="!!options.length"
            @impact="analyze" @term="emit('term', $event)" @jump="emit('jump', $event)" @edit="emit('edit', item)" />
          <DisplayImpact v-if="source?.capability && ['impact', 'cap', 'field'].includes(panel)"
            :key="JSON.stringify([workspace.projectId, overview.revision, source.capability.subjectType, source.capability.subjectId])"
            :resource="source.capability" :project-code="workspace.projectCode" :project-id="workspace.projectId" />
        </aside>
      </div>
      <div v-if="mode === 'graph' && !focus" class="bottom">
        <span class="location">
          <el-icon><Location /></el-icon><span>{{ path.pageTitle || '未登记页面' }}</span><el-icon><ArrowRight /></el-icon><b>{{ item.title }}</b><span>· {{ path.purpose }}</span>
        </span>
        <span class="version">批次 {{ item.batch || '未标注批次' }} <i class="cut" /> 语义修订 {{ overview.revision }}</span>
        <LiquidGlassButton v-if="workspace.canManage" link :icon="EditPen" @click="emit('edit', item)">核对与修订</LiquidGlassButton>
      </div>
    </template>
  </LiquidGlassCard>
</template>

<style scoped>
.atlas { overflow: auto; flex: 1; min-height: 0; display: flex; flex-direction: column; gap: 13px; padding: 13px var(--layout-panel-padding) 10px; container: atlas / inline-size; font-size: 13px; }
.atlas.wideFocus { padding: 10px 12px 12px; gap: 10px; }
.graph-tools,.graph-end,.canvas-head,.switcher,.canvas-foot,.controls,.bottom,.location,.version,.map-kind,.filters,.detail-top,.table-end,.choices,.line-key,.pending { display: flex; align-items: center; gap: 10px; }
.graph-tools,.filters,.bottom,.table-end,.stage-filter-bar { flex: none; flex-wrap: wrap; }
.stage-filter-bar { display: flex; align-items: center; gap: 8px; font-size: 13px; color: var(--text-secondary); }
.stage-filter-bar b { color: var(--text-primary); }
.stage-filter-bar .el-button { margin-left: auto; }
.stage-dot { width: 8px; height: 8px; border-radius: 50%; background: var(--text-secondary); flex-shrink: 0; }
.stage-dot[data-stage="pending"] { background: var(--status-warning); }
.stage-dot[data-stage="open"] { background: var(--brand-on-surface); }
.graph-tools { gap: 12px; }
.graph-search { max-width: 405px; flex: 1 1 180px; min-width: 0; }
.graph-end { margin-left: auto; gap: 15px; }
.amount,.bottom,.canvas-foot,.filters,.table-end { color: var(--text-secondary); font-size: 13px; }
.cut { display: inline-block; height: 15px; width: 1px; background: var(--border-readable); flex-shrink: 0; }
.filters :deep(.liquid-glass-select) { width: 160px; }
.filters>span { margin-left: auto; }
.zero { flex: 1; display: flex; align-items: center; justify-content: center; flex-direction: column; gap: 15px; color: var(--text-secondary); }
.investigate { display: flex; position: relative; flex: 1; min-height: 290px; min-width: 0; }
.canvas { position: relative; flex: 1; isolation: isolate; min-width: 0; min-height: 0; display: flex; flex-direction: column; overflow: hidden; border-radius: var(--radius-lg); border: 1px solid var(--border-subtle); background-color: var(--surface-hover); background-image: radial-gradient(circle,color-mix(in srgb,var(--text-secondary) 17%,transparent) .8px,transparent 1.1px),var(--surface-glass-canvas); background-size: 20px 20px,cover; container: canvas / inline-size; }
.canvas-head,.canvas-foot { position: relative; z-index: 3; flex: none; justify-content: space-between; }
.canvas-head { padding: 15px 18px 0; }
.canvas-foot { padding: 0 17px 14px; font-size: 12px; justify-content: flex-start; gap: 18px; }
h3 { margin: 0; font-size: 16px; color: var(--text-primary); line-height: 1.5; }
.pending { color: var(--status-warning); border: 1px solid color-mix(in srgb,currentColor 22%,transparent); background: color-mix(in srgb,var(--status-warning) 8%,var(--surface-solid-opaque)); font-size: 12px; gap: 4px; padding: 2px 8px; border-radius: 14px; font-weight: 500; }
.field-picker { align-self: center; width: min(90%, 420px); margin-top: 4px; z-index: 1; }
.pending.mapped { color: var(--status-success); background: var(--surface-solid-control); }
.pending.danger { color: var(--status-danger); }
.switcher,.controls { background: var(--surface-solid-control); padding: 3px; border-radius: 24px; border: 1px solid var(--border-glass-edge); font-variant-numeric: tabular-nums; gap: 2px; font-size: 12px; box-shadow: var(--shadow-glass-inset); color: var(--text-secondary); }
.switcher span { min-width: 46px; text-align: center; font-size: 13px; }
.controls { margin-left: auto; }
.controls button,.switcher button,.choices button { display: inline-flex; align-items: center; justify-content: center; gap: 5px; min-height: 28px; min-width: 28px; padding: 0 7px; border: none; background: transparent; border-radius: 20px; color: inherit; font: inherit; cursor: pointer; }
.controls button:last-child { padding-inline: 9px; }
.controls .el-icon,.switcher .el-icon { font-size: 15px; }
.controls button:hover,.switcher button:hover,.choices button:hover,.choices button[aria-pressed=true] { background: var(--surface-reading-current); color: var(--brand-on-surface); }
.line-key { gap: 7px; white-space: nowrap; }
.line-key i { width: 24px; border-top: 1.6px solid var(--text-secondary); }
.line-key .dashed { border-top: 2px dashed var(--brand-on-surface); }
.bottom { gap: 12px; min-height: 26px; font-size: 12px; }
.location { gap: 7px; min-width: 0; flex: 1; }
.location b { color: var(--text-primary); font-size: 13px; font-weight: 600; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.location>span { white-space: nowrap; min-width: 0; max-width: 45%; overflow: hidden; text-overflow: ellipsis; }
.version { margin-left: auto; }
.bottom :deep(.el-button) { font-size: 13px; }
.detail { display: flex; flex-direction: column; flex-shrink: 0; width: clamp(290px,25%,385px); min-height: 0; overflow: auto; padding: 0 2px 0 16px; gap: 13px; overflow-wrap: anywhere; }
.detail-top { flex: none; justify-content: space-between; border-bottom: 1px solid var(--border-divider); padding: 4px 0 12px; }
.impact p { color: var(--text-secondary); font-size: 12px; line-height: 1.65; }
code { font: 13px/1.55 Consolas,monospace; overflow-wrap: anywhere; color: var(--brand-on-surface); }
.impact { display: grid; gap: 12px; line-height: 1.6; }
.choices { flex-wrap: wrap; gap: 4px; }
.choices button { font-size: 12px; padding-inline: 8px; }
.affected { display: grid; grid-template-columns: 1fr auto; align-items: center; gap: 5px; background: transparent; border: none; border-top: 1px solid var(--border-divider); padding: 11px 5px 0; font: inherit; text-align: left; color: var(--text-primary); cursor: pointer; }
.affected:hover { color: var(--brand-on-surface); }
.affected small { font-size: 12px; color: var(--text-secondary); grid-column: 1/-1; }
.table-wrap { flex: 1; min-height: 180px; display: flex; flex-direction: column; gap: 12px; }
.list-body { flex: 1; overflow: auto; border-radius: var(--radius-md); }
table { border-collapse: collapse; table-layout: fixed; width: 100%; min-width: 810px; text-align: left; }
th,td { padding: 14px 12px; overflow-wrap: anywhere; border-bottom: 1px solid var(--border-divider); }
th { font-weight: 550; color: var(--text-secondary); background: var(--surface-reading-sticky); position: sticky; top: 0; z-index: 1; }
th:nth-child(1) { width: 24%; }
th:nth-child(2) { width: 8%; }
th:nth-child(3) { width: 18%; }
th:nth-child(4) { width: 26%; }
th:nth-child(5) { width: 12%; }
.term-state { display: block; margin-top: 4px; color: var(--text-secondary); font-size: 12px; line-height: 1.5; }
.warn { color: var(--status-warning); }
tbody tr { cursor: pointer; }
tbody tr:hover { background: var(--surface-hover); }
.highlight { background: var(--surface-reading-current); }
.table-end { justify-content: space-between; }
@container atlas (width < 975px) {
  .graph-tools { gap: 8px; }
  .view :deep(.liquid-glass-nav__items>button) { padding-inline: 10px; }
  .graph-end { gap: 9px; }
  .graph-search { flex-basis: 145px; }
  .detail { width: 270px; padding-left: 12px; }
}
@container atlas (width < 870px) {
  .bottom .version { display: none; }
  .detail { position: absolute; right: 0; top: 0; bottom: 0; width: min(365px,100%); padding: 12px 15px; z-index: 6; background: var(--surface-solid-opaque); border-radius: var(--radius-lg); box-shadow: var(--shadow-overlay); }
}
@container atlas (width < 950px) {
  .wideFocus .amount,.wideFocus .cut { display: none; }
}
@container atlas (width < 745px) {
  .graph-end .amount,.graph-end .cut { display: none; }
  .graph-tools .graph-search { flex-basis: 145px; }
  .canvas-head { padding: 10px 10px 0; }
  .canvas-foot { padding: 0 10px 10px; }
  .graph-tools :deep(.el-button) { padding-inline: 12px; }
}
@container atlas (width < 820px) {

  .list-body table,.list-body tbody { min-width: 0; width: 100%; display: block; }
  .list-body thead { display: none; }
  .list-body tr { display: grid; grid-template-columns: minmax(0,1fr) max-content; gap: 7px 9px; padding: 13px 8px; border-bottom: 1px solid var(--border-divider); }
  .list-body td { display: block; width: auto; min-width: 0; padding: 0; border: none; font-size: 12px; line-height: 1.55; }
  .list-body td:first-child { font-size: 14px; }
  .list-body td:nth-child(2) { grid-area: 2/2; text-align: right; color: var(--text-secondary); }
  .list-body td:nth-child(3) { grid-area: 2/1; color: var(--text-secondary); }
  .list-body td:nth-child(3):before { content: '所在页面　'; }
  .list-body td:nth-child(4) { grid-area: 3/1; align-self: center; }
  .list-body td:nth-child(4):before { content: '返回字段　'; color: var(--text-secondary); }
  .list-body td:nth-child(5) { grid-area: 1/2; text-align: right; }
  .list-body td:nth-child(6) { grid-area: 3/2; align-self: center; }
  .list-body td code { font-size: 12px; overflow-wrap: anywhere; }
}
@container atlas (width < 600px) {
  .graph-tools .graph-search { order: 3; flex: 1 1 54%; }
  .graph-tools>.liquid-glass-button { order: 4; }
  .view :deep(.liquid-glass-nav__items>button) { font-size: 12px; padding-inline: 8px; gap: 4px; }
  .graph-end :deep(.el-button) { font-size: 12px; padding: 0 9px; }
  .filters :deep(.liquid-glass-select) { width: 118px; }
  .filters>span,.table-end>span { display: none; }
  .table-end { justify-content: center; }
  .table-wrap { overflow: hidden; }
  .location { font-size: 11px; }
  .location>span { display: none; }
}
@container canvas (width < 560px) {
  .canvas-foot { gap: 9px; }
  .line-key { font-size: 11px; gap: 4px; }
  .line-key i { width: 15px; }
  .controls button span { display: none; }
  .controls button { padding-inline: 4px; }
  .controls button:last-child { padding-inline: 5px; }
  .canvas-head h3 { font-size: 14px; }
}
@container canvas (width < 390px) {
  .canvas-foot .line-key:first-child { display: none; }
  .map-kind { gap: 6px; }
  .canvas-head,.canvas-foot { padding-inline: 8px; }
  .switcher span { min-width: 34px; font-size: 12px; }
}
@container atlas (width < 400px) {
  .view :deep(.liquid-glass-nav__items>button .el-icon) { display: none; }
  .view :deep(.liquid-glass-nav__items>button) { padding-inline: 6px; }
  .filters { gap: 5px; }
  .filters :deep(.liquid-glass-select) { flex: 1 1 42%; min-width: 0; }
}
@media(max-width: 610px) {
  .atlas { padding: 9px; gap: 9px; }
  .graph-end { max-width: 45%; }
  .wideFocus .graph-end { gap: 4px; max-width: 55%; }
  .wideFocus .graph-end :deep(.el-button .el-icon) { display: none; }
  .wideFocus .graph-end :deep(.el-button>span) { margin: 0; }
  .wideFocus .graph-end :deep(.el-button) { padding-inline: 7px; }
  .graph-end .register :deep(.el-button>span) { font-size: 0; }
  .graph-end .register :deep(.el-button>span)::after { content: '登记数据项'; font-size: 12px; }
  .graph-end :deep(.el-button) { overflow: hidden; max-width: 100%; }
  .graph-end :deep(.el-button>span) { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
}
</style>
