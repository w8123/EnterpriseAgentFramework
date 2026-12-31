<script setup lang="ts">
import { computed, nextTick, reactive, ref, watch } from 'vue'
import { ArrowRight, CircleCheck, Close, Connection, Refresh, Search, Share } from '@element-plus/icons-vue'
import type { BusinessResource, ResourceWorkspace, StageFilter } from '@/api/projectBusinessResources'
import type { ProjectSemantics } from '@/api/projectSemantics'
import type { PendingMethodChange } from '@/types/registry'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassInput, LiquidGlassPagination, LiquidGlassSelect, LiquidGlassTabs } from '@/components/common/liquid-glass'
import SemanticEvidence from '@/components/semantics/SemanticEvidence.vue'
import { displayStatuses } from './displayInventory'
import { capabilityStage, displayItemStage, stageFilterLabels, type AccessGroup, type ReleaseSnapshot } from './resourceAccess'
import { isCurrentResource } from './resourceModel'
import type { SemanticDirectory } from './semanticDirectory'
import SemanticObjectLinks from './SemanticObjectLinks.vue'
import { columns, resourceLabel, sections, semanticWorkbench, type SemanticRow, type SemanticTab } from './semanticWorkbench'

const props = defineProps<{
  overview: ProjectSemantics; workspace: ResourceWorkspace; scope: string; scopeLabel?: string; directory?: SemanticDirectory
  pending: boolean; inventoryValid: boolean; termKey: string
  stage?: StageFilter; release?: ReleaseSnapshot; pendingChanges?: Map<string, PendingMethodChange>
}>()
const emit = defineEmits<{
  refresh: []; manage: [target: 'dictionary' | 'rules' | 'disputes', key?: string]
  jump: [row: BusinessResource]; graph: [query: { termKey?: string; displayKey?: string }]
  clearStage: []
}>()
const section = defineModel<SemanticTab>('section', { required: true })
const tagTone = { METRIC: 'primary', DIMENSION: 'success', STATUS: 'info', RULE: 'warning' } as const
const hints = {
  dictionary: '搜索业务词条、别名、定义或编码', objects: '搜索业务对象、标识、关联词条或能力',
  rules: '搜索业务词条、单位、适用范围或规则', topics: '搜索意图、页面数据项或数据来源', issues: '搜索分歧、异常或资源标识',
}
const model = computed(() => semanticWorkbench(props.overview, props.workspace.resources, props.scope, props.directory, props.inventoryValid))
const insights = computed(() => model.value.insights)
const shared = computed(() => section.value === 'dictionary' || section.value === 'rules')
const moduleName = computed(() => props.scopeLabel || (props.scope ? '当前模块' : '全部模块'))
const openCount = computed(() => props.overview.disputes.filter(d => d.status === 'OPEN').length)
const history = ref(false)
const inHistory = computed(() => section.value === 'issues' && history.value)
const header = computed(() => inHistory.value ? ['历史记录', '类型', '分歧与裁决结果', '适用范围'] : columns[section.value])
const filters = () => ({ word: '', kind: '', page: 1, size: 10 })
const state = reactive({ dictionary: filters(), objects: filters(), topics: filters(), rules: filters(), issues: filters() })
const current = computed(() => state[section.value])
const selected = ref<string | null>()
const pinned = ref('')
const body = ref<HTMLDivElement>()
const side = ref<HTMLElement>()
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
const openDisputeGlossaryKeys = computed(() => new Set(
  props.overview.disputes.filter(d => d.status === 'OPEN' && d.glossaryKey).map(d => d.glossaryKey!),
))
function semanticStageOf(row: SemanticRow): Exclude<StageFilter, ''> {
  if (section.value === 'issues') return inHistory.value ? 'open' : 'pending'
  if (row.display) return displayItemStage(row.display, capabilityStages.value, pagesOpen.value)
  if (row.dispute?.status === 'OPEN' || (row.term && openDisputeGlossaryKeys.value.has(row.term.key))) return 'pending'
  if (row.object && ([...row.object.providers.values(), ...row.object.consumers.values()].some(v => v.suspended))) return 'pending'
  if ((row.displays ?? []).some(d => displayItemStage(d, capabilityStages.value, pagesOpen.value) === 'pending')) return 'pending'
  const caps = row.linked
    ? [...row.linked.capabilities]
    : row.sources ?? (row.object ? [...row.object.providers.keys(), ...row.object.consumers.keys()] : [])
  if (!caps.length) return 'pending'
  const stages = caps.map(c => capabilityStages.value.get(c.subjectType + '/' + c.qualifiedName) || 'closed')
  if (stages.includes('pending')) return 'pending'
  if (stages.includes('open')) return 'open'
  return 'closed'
}
const allRows = computed(() => {
  const base = model.value.rows(section.value, '', inHistory.value)
  return props.stage ? base.filter(row => semanticStageOf(row) === props.stage) : base
})
const kinds = computed(() => [...new Set(allRows.value.map(row => row.kind).filter(Boolean))])
const filterLabel = computed(() => section.value === 'rules' ? '类型' : header.value[1])
const results = computed(() => {
  if (pinned.value && section.value === 'dictionary') return allRows.value.filter(row => row.key === pinned.value)
  const { word, kind } = current.value
  const searched = word.trim() ? model.value.rows(section.value, word, inHistory.value) : allRows.value
  const rows = props.stage && word.trim() ? searched.filter(row => semanticStageOf(row) === props.stage) : searched
  return kind ? rows.filter(row => row.kind === kind) : rows
})
const visible = computed(() => {
  const { page, size } = current.value
  return results.value.slice((page - 1) * size, page * size)
})
const chosen = computed(() => {
  if (selected.value === undefined && section.value === 'objects' && results.value.length === 1) return results.value[0]
  return visible.value.find(item => item.key === selected.value)
})
const linkedResources = computed(() => {
  const row = chosen.value
  if (!row) return []
  return row.linked ? [...row.linked.pages, ...row.linked.capabilities] : [...row.pages ?? [], ...row.sources ?? []]
})
const mapping = computed(() => {
  const codes = chosen.value?.term?.codeMapping
  return typeof codes === 'string' ? codes : Object.entries(codes ?? {}).map(([code, label]) => label + ' = ' + code).join(' · ')
})
const query = computed({
  get: () => current.value.word,
  set: (word: string) => {
    pinned.value = ''
    current.value.word = word
    current.value.page = 1
  },
})
function clear() {
  query.value = ''
  current.value.kind = ''
}
function showIssues(resolved: boolean) {
  state.issues = filters()
  selected.value = undefined
  history.value = resolved
  section.value = 'issues'
}
function openTopic(row: SemanticRow) {
  if (!row.term) return
  state.topics.word = row.term.term
  state.topics.kind = ''
  state.topics.page = 1
  section.value = 'topics'
}
function showGraph(row: SemanticRow) {
  if (row.display) emit('graph', { displayKey: row.display.key })
  else if (row.term && row.displays?.length) emit('graph', { termKey: row.term.key })
}
function manage(key?: string) {
  emit('manage', section.value === 'rules' ? 'rules' : 'dictionary', key)
}
function closeDetail() {
  const index = visible.value.findIndex(item => item.key === chosen.value?.key)
  selected.value = null
  nextTick(() => body.value?.querySelectorAll<HTMLButtonElement>('.semantic-title')[index]?.focus({ preventScroll: true }))
}
function select(row: SemanticRow) {
  if (row.key === chosen.value?.key) return closeDetail()
  selected.value = row.key
  nextTick(() => side.value?.focus({ preventScroll: true }))
}
watch([section, () => props.scope, () => current.value.word, () => current.value.kind, () => current.value.page, () => current.value.size], () => {
  selected.value = undefined
  if (body.value) body.value.scrollTop = 0
}, { flush: 'sync' })
watch(() => props.scope, () => {
  for (const data of Object.values(state)) {
    data.page = 1
    data.kind = ''
  }
})
watch(() => props.termKey, key => {
  pinned.value = key
  if (!key) return
  section.value = 'dictionary'
  state.dictionary.kind = ''
  state.dictionary.page = 1
  state.dictionary.word = props.overview.glossary.find(t => t.key === key)?.term ?? key
  selected.value = key
}, { immediate: true })
watch([results, () => props.pending], ([rows, pending]) => {
  if (!pending) current.value.page = Math.min(current.value.page, Math.max(1, Math.ceil(rows.length / current.value.size)))
})
</script>

<template>
  <LiquidGlassCard source="wallpaper" class="knowledge" :class="{ 'has-detail': !!chosen }">
    <div v-if="stage" class="stage-filter-bar" role="status">
      <span class="stage-dot" :data-stage="stage" aria-hidden="true" />
      <span>阶段筛选：<b>{{ stageFilterLabels[stage] }}</b>（当前页签 {{ results.length }} 条）</span>
      <LiquidGlassButton link type="primary" @click="emit('clearStage')">查看全部</LiquidGlassButton>
    </div>
    <LiquidGlassTabs v-model="section" class="knowledge-tabs" presentation="underline" aria-label="项目语义视图">
      <el-tab-pane v-for="(title, key) in sections" :key="key" :name="key" :label="title" />
    </LiquidGlassTabs>
    <div class="toolbar">
      <template v-if="section === 'issues'">
        <LiquidGlassButton :type="!history ? 'primary' : undefined" :aria-pressed="!history" @click="showIssues(false)">待处理</LiquidGlassButton>
        <LiquidGlassButton :type="history ? 'primary' : undefined" :aria-pressed="history" @click="showIssues(true)">历史记录</LiquidGlassButton>
      </template>
      <LiquidGlassInput v-model="query" clearable :prefix-icon="Search" class="search" aria-label="搜索项目语义" :placeholder="hints[section]" />
      <LiquidGlassSelect v-if="kinds.length > 1 || current.kind" v-model="current.kind" clearable class="filter" :key="section"
        :aria-label="'筛选' + filterLabel" :placeholder="'全部' + filterLabel" @change="current.page = 1; pinned = ''">
        <el-option v-for="kind in kinds" :key="kind" :value="kind" :label="kind" />
      </LiquidGlassSelect>
      <div class="context">
        <span v-if="shared"><el-icon><Connection /></el-icon> 项目共享</span>
        <template v-else-if="section === 'objects' && insights">
          <span>项目已识别 {{ insights.objects.size }} 个业务对象 · 当前范围关联 {{ insights.linkedCount }} 项能力</span>
          <LiquidGlassButton v-if="insights.suspendedCount" link class="warning" @click="showIssues(false)">
            {{ insights.suspendedCount }} 项能力暂停自动绑定
          </LiquidGlassButton>
        </template>
        <span v-else-if="inHistory">项目共享 · 已裁决 {{ allRows.length }} 项</span>
        <span v-else-if="section === 'issues'">口径分歧 {{ openCount }} 项待确认 · 关联异常 {{ insights?.issues.length ?? '—' }} 项</span>
        <span v-else>{{ moduleName }}</span>
      </div>
      <LiquidGlassButton v-if="shared" @click="manage()">
        {{ section === 'rules' ? '管理口径与规则' : '管理领域与词典' }}
      </LiquidGlassButton>
      <LiquidGlassButton v-if="section === 'issues'" @click="emit('manage', 'disputes')">
        {{ !history && openCount && workspace.canManage ? '查看与裁决' : '查看分歧记录' }}
      </LiquidGlassButton>
      <LiquidGlassButton :icon="Refresh" aria-label="刷新业务语义" :loading="pending" @click="emit('refresh')" />
    </div>
    <p v-if="insights?.hidden" role="alert">有 {{ insights.hidden }} 项语义未匹配当前模块，已隐藏。请刷新资源目录后核对。</p>
    <p v-if="!pending && !inventoryValid && section === 'topics'" role="alert">页面数据项盘点不完整或修订不一致，暂不展示相关数据来源。</p>
    <el-skeleton v-if="!shared && pending" :rows="3" animated />
    <div v-else-if="!results.length" class="empty" role="status">
      <p v-if="pinned && section === 'dictionary'">项目词典未找到该业务词条，请刷新或核对来源。</p>
      <p v-else-if="!shared && !inHistory && !insights">关联数据暂不可用，请刷新后核对。</p>
      <p v-else-if="current.word || current.kind">没有匹配结果。</p>
      <p v-else-if="inHistory">暂无已裁决的口径分歧。</p>
      <p v-else-if="section === 'objects'">项目尚未识别业务对象。{{ workspace.canManage
        ? '可点击右上角「提取业务语义」由 AI 编程工具从源码自动提取业务对象与接口关联，无需手工逐项配置。'
        : '可请项目维护人员通过 AI 编程工具从源码提取业务对象与接口关联。' }}</p>
      <p v-else-if="section === 'topics'">当前范围暂无意图关联。可在业务能力中登记词条、别名和页面位置。</p>
      <template v-else-if="section === 'issues'">
        <el-icon :size="38" color="var(--status-success)"><CircleCheck /></el-icon>
        <h3>暂无待处理的口径分歧或关联异常</h3>
        <p>口径分歧由项目共享，关联异常按{{ moduleName }}统计。</p>
        <LiquidGlassButton @click="showIssues(true)">查看历史记录</LiquidGlassButton>
      </template>
      <p v-else>{{ section === 'rules' ? '项目尚未登记口径或规则。' : '项目尚未登记业务词条。' }}{{ workspace.canManage ? '可以交给 AI 提取，或手动补充。' : '' }}</p>
      <LiquidGlassButton v-if="current.word || current.kind" @click="clear">清空筛选</LiquidGlassButton>
    </div>
    <div v-else class="semantic-space">
      <div class="semantic-list">
        <div class="semantic-scroll" ref="body">
          <table :aria-label="sections[section]">
            <thead><tr><th v-for="title in header" :key="title" scope="col">{{ title }}</th><th scope="col">关联</th></tr></thead>
            <tbody>
              <tr v-for="item in visible" :key="item.key" :class="{ picked: chosen?.key === item.key, 'topic-links': section === 'topics' }"
                @click="select(item)">
                <td>
                  <button type="button" class="semantic-title" @click.stop="select(item)" :aria-expanded="chosen?.key === item.key">{{ item.title }}</button>
                  <small v-if="item.term?.humanLocked || item.object?.definition.humanLocked">人工锁定</small>
                </td>
                <td>
                  <el-tag v-if="section === 'dictionary' && item.term" size="small" effect="plain" :type="tagTone[item.term.category]">{{ item.kind }}</el-tag>
                  <template v-else>{{ section === 'rules' ? item.term?.unit || '—' : item.kind || '—' }}</template>
                </td>
                <td v-if="section === 'topics'">
                  <button v-for="row in item.pages?.slice(0, 1)" :key="row.qualifiedName" type="button" :title="row.qualifiedName" @click.stop="emit('jump', row)">{{ row.title || row.qualifiedName }}</button>
                  <span v-if="(item.pages?.length ?? 0) > 1"> 等 {{ item.pages?.length }} 页</span>
                  <span v-else-if="!item.pages?.length">{{ item.description || '—' }}</span>
                  <small v-if="item.display">{{ item.display.title }} · {{ displayStatuses[item.display.status] }}</small>
                </td>
                <td v-else>
                  <div class="summary-cell">{{ item.description || (item.object ? '暂无关联词条' : '—') }}</div>
                  <small v-if="(section === 'rules' || inHistory) && item.summary">{{ item.summary }}</small>
                </td>
                <td v-if="section === 'topics'">
                  <button v-for="row in item.sources?.slice(0, 1)" :key="row.qualifiedName" type="button" :title="row.qualifiedName" @click.stop="emit('jump', row)">{{ row.title || row.qualifiedName }}</button>
                  <span v-if="(item.sources?.length ?? 0) > 1"> 等 {{ item.sources?.length }} 项</span>
                  <span v-else-if="!item.sources?.length">待核实</span>
                </td>
                <td v-else><div class="summary-cell">{{ item.resource ? moduleName : item.extra || '—' }}</div></td>
                <td>
                  <div class="row-actions">
                    <button v-if="item.linked" type="button" @click.stop="openTopic(item)">{{ item.linked.capabilities.size }} 项关联能力</button>
                    <button v-if="item.display || item.displays?.length" type="button" @click.stop="showGraph(item)"><el-icon><Share /></el-icon>关系图</button>
                    <button v-else-if="shared" type="button" :aria-label="'查看词条 ' + item.title" @click.stop="manage(item.key)">查看词条</button>
                    <button v-else-if="item.resource" type="button" @click.stop="emit('jump', item.resource)">查看能力语义</button>
                    <button v-else-if="item.dispute && !inHistory" type="button" @click.stop="emit('manage', 'disputes')">{{ workspace.canManage ? '查看与裁决' : '查看分歧' }}</button>
                    <button v-else type="button" @click.stop="select(item)">查看详情<el-icon><ArrowRight /></el-icon></button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <footer>
          <span>共 {{ results.length }} 条</span>
          <LiquidGlassPagination v-if="results.length > 10 || current.size !== 10" v-model:current-page="current.page" v-model:page-size="current.size"
            :total="results.length" :page-sizes="[10, 20, 50]" />
        </footer>
      </div>
      <aside v-if="chosen" ref="side" :key="chosen.key" class="semantic-side" tabindex="-1" aria-label="业务语义详情"
        @keydown.esc.stop="closeDetail">
        <header>
          <span>{{ sections[section] }}</span>
          <LiquidGlassButton link :icon="Close" aria-label="关闭详情" @click="closeDetail" />
        </header>
        <SemanticObjectLinks v-if="chosen.object" :insight="chosen.object" :keyword="query"
          @jump="emit('jump', $event)" @metric="emit('manage', 'rules', $event)" />
        <template v-else>
          <h3>{{ chosen.title }}</h3>
          <small v-if="chosen.term">{{ chosen.term.key }}</small>
          <dl>
            <dt>{{ section === 'topics' ? '意图类型' : '类型' }}</dt><dd>{{ chosen.kind }}</dd>
            <template v-if="chosen.description"><dt>{{ chosen.display ? '业务页面' : header[2] }}</dt><dd>{{ chosen.description }}</dd></template>
            <template v-if="chosen.extra"><dt>{{ header[3] }}</dt><dd>{{ chosen.extra }}</dd></template>
            <template v-if="mapping"><dt>编码映射</dt><dd>{{ mapping }}</dd></template>
            <template v-if="chosen.summary"><dt>{{ inHistory ? '裁决结果' : '口径说明' }}</dt><dd>{{ chosen.summary }}</dd></template>
            <template v-if="section === 'topics' && chosen.term"><dt>关联词条</dt><dd>{{ chosen.term.term }}</dd></template>
            <template v-if="chosen.display">
              <dt>页面数据项</dt><dd>{{ chosen.display.title }}</dd>
              <dt>映射状态</dt><dd>{{ displayStatuses[chosen.display.status] }}</dd>
              <template v-if="chosen.display.aggregation"><dt>统计口径</dt><dd>{{ chosen.display.aggregation }}</dd></template>
              <template v-if="chosen.display.bindings?.length"><dt>返回字段</dt>
                <dd v-for="(field, i) in chosen.display.bindings" :key="i">{{ field.qualifiedName }} · {{ field.path }}</dd>
              </template>
            </template>
            <template v-if="linkedResources.length">
              <dt>关联资源</dt><dd class="topic-links">
                <button v-for="row in linkedResources" :key="row.subjectType + row.subjectId" type="button" :title="row.qualifiedName"
                  @click="emit('jump', row)">{{ resourceLabel(row) }}</button>
              </dd>
            </template>
            <template v-if="chosen.displays?.length">
              <dt>页面数据项</dt><dd class="topic-links">
                <button v-for="item in chosen.displays" :key="item.key" type="button" @click="emit('graph', { displayKey: item.key })">
                  {{ item.title }} · {{ displayStatuses[item.status] }}
                </button>
              </dd>
            </template>
          </dl>
          <SemanticEvidence :items="chosen.display?.evidence || chosen.term?.evidence || chosen.dispute?.evidence" />
          <div class="detail-actions">
            <LiquidGlassButton v-if="chosen.displays?.length || chosen.display" type="primary" :icon="Share" @click="showGraph(chosen)">查看关系图</LiquidGlassButton>
            <LiquidGlassButton v-if="chosen.term" @click="manage(chosen.term.key)">查看词条</LiquidGlassButton>
            <LiquidGlassButton v-if="chosen.dispute" @click="emit('manage', 'disputes')">{{ !history && workspace.canManage ? '查看与裁决' : '查看分歧' }}</LiquidGlassButton>
            <LiquidGlassButton v-if="chosen.resource" @click="emit('jump', chosen.resource)">查看能力语义</LiquidGlassButton>
          </div>
        </template>
      </aside>
    </div>
  </LiquidGlassCard>
</template>

<style scoped>
.knowledge {
  display: flex; flex-direction: column; flex: 1; min-width: 0; min-height: 0; overflow: hidden;
  container: semantic / inline-size; gap: var(--layout-section-gap); padding-block: 0 var(--layout-section-gap); font-size: 13px;
}
.knowledge-tabs, .toolbar, footer, .stage-filter-bar { flex-shrink: 0; }
.stage-filter-bar { display: flex; align-items: center; gap: 8px; padding-top: 10px; font-size: 13px; color: var(--text-secondary); }
.stage-filter-bar b { color: var(--text-primary); }
.stage-filter-bar .el-button { margin-left: auto; }
.stage-dot { width: 8px; height: 8px; border-radius: 50%; background: var(--text-secondary); flex-shrink: 0; }
.stage-dot[data-stage="pending"] { background: var(--status-warning); }
.stage-dot[data-stage="open"] { background: var(--brand-on-surface); }
.toolbar, .context, .row-actions, .detail-actions, header, footer {
  display: flex; align-items: center; gap: var(--layout-control-gap); flex-wrap: wrap;
}
.context, footer, header, p, small { color: var(--text-secondary); line-height: 1.55; }
.context { margin-left: auto; }
.context .el-icon { vertical-align: middle; }
.search { flex: 1 1 215px; max-width: 420px; }
.filter { width: 145px; }
.semantic-space, .semantic-list { display: flex; flex: 1; min-width: 0; min-height: 0; }
.semantic-list { flex-direction: column; }
.semantic-scroll { flex: 1; min-height: 0; overflow: auto; border-radius: var(--radius-md) var(--radius-md) 0 0; container: list / inline-size; }
table { border-spacing: 0; width: 100%; table-layout: fixed; color: var(--text-secondary); }
th, td { padding: 10px 14px; border-bottom: 1px solid var(--border-divider); text-align: left; line-height: 1.6; overflow-wrap: anywhere; }
th { position: sticky; top: 0; z-index: 1; font-size: 12px; background: var(--surface-reading-sticky); font-weight: 600; }
th:nth-child(1) { width: 20%; }
th:nth-child(2) { width: 13%; }
th:nth-child(4) { width: 18%; }
th:last-child { width: clamp(132px, 17%, 215px); }
td { height: var(--row-height); }
tbody tr { cursor: pointer; }
tbody tr:hover { background: var(--surface-reading-hover); }
tbody tr.picked { background: var(--surface-reading-current); }
.knowledge button {
  display: inline-flex; align-items: center; gap: 4px; padding: 2px 0; max-width: 100%; min-height: 24px; border: none;
  color: var(--brand-on-surface); font: inherit; text-align: start; background: none; cursor: pointer; overflow-wrap: anywhere;
}
.knowledge .semantic-title { color: var(--text-primary); font-weight: 600; font-size: 14px; }
.picked .semantic-title, .knowledge button:hover { color: var(--brand-on-surface); }
.knowledge button:hover { text-decoration: underline; text-underline-offset: 4px; }
.knowledge button:focus-visible { outline: 2px solid var(--border-focus); outline-offset: 2px; }
.row-actions { gap: 2px 12px; }
.row-actions button { white-space: nowrap; }
.summary-cell, td small {
  display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden;
}
small { font-size: 12px; }
p, h3 { margin: 0; }
footer { justify-content: space-between; padding-top: var(--layout-section-gap); font-size: 12px; }
.semantic-side {
  flex: 0 0 clamp(290px, 28%, 395px); padding: 4px 5px 16px 20px; border-left: 1px solid var(--border-divider);
  margin-left: var(--layout-panel-padding); min-width: 0; overflow: auto; overflow-wrap: anywhere; container-type: inline-size;
}
.semantic-side:focus-visible { outline: 2px solid var(--border-focus); outline-offset: -2px; }
header { justify-content: space-between; font-weight: 500; margin-bottom: 12px; }
h3 { font-size: 16px; margin-bottom: 4px; line-height: 1.5; }
dl { margin: 14px 0; border-top: 1px solid var(--border-divider); }
dt { margin: 13px 0 4px; color: var(--text-secondary); font-size: 12px; }
dd { margin: 0; line-height: 1.65; }
dd.topic-links { display: grid; justify-items: start; }
.detail-actions { margin-top: var(--layout-panel-padding); }
.warning { color: var(--status-warning); }
.empty { flex: 1; display: grid; place-content: center; justify-items: center; text-align: center; gap: 10px; min-height: 0; overflow: auto; padding-block: 18px; }
@container list (max-width: 820px) {
  th, td { padding: 9px; }
  th:last-child { width: 108px; }
  th:nth-child(4) { width: 16%; }
}
@container list (max-width: 620px) {
  table, tbody { display: block; }
  thead { display: none; }
  tbody tr { display: grid; grid-template-columns: minmax(0, 1fr) auto; align-items: center; gap: 4px; border-bottom: 1px solid var(--border-divider); padding: 10px 4px; }
  tbody td { display: block; padding: 0; border: none; height: auto; }
  tbody td:nth-child(3), tbody td:nth-child(4), tbody td:last-child { grid-column: 1 / -1; }
  tbody td:nth-child(2) { max-width: 112px; }
  .row-actions { gap: 8px 16px; }
}
@container semantic (max-width: 900px) {
  .has-detail .semantic-list { display: none; }
  .semantic-side { flex: 1; padding: 0 6px; border: none; margin: 0; }
}
@container semantic (max-width: 650px) {
  .knowledge-tabs :deep(.el-tabs__nav) { display: grid; grid-template-columns: repeat(6, minmax(0, 1fr)); width: 100%; gap: 0; }
  .knowledge-tabs :deep(.el-tabs__item) { grid-column: span 2; height: 36px; font-size: 12px; }
  .knowledge-tabs :deep(.el-tabs__item:nth-last-child(n+4)) { grid-column: span 3; }
  .context { order: 2; margin-left: 0; font-size: 12px; }
  .filter { width: 108px; }
  .search { flex-basis: 145px; max-width: none; }
  footer { padding-top: 6px; }
}
@container semantic (max-width: 295px) {
  .knowledge-tabs :deep(.el-tabs__item) { grid-column: span 3; }
}
</style>
