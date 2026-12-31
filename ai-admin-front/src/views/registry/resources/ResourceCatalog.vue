<script setup lang="ts">
import { computed, nextTick, reactive, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowDown, Connection, Filter, Finished, MagicStick, Monitor, Plus, Search } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { retired, semanticFilters, useSemanticDirectory } from './semanticDirectory'
import BusinessMethodSearch from '@/views/capability/BusinessMethodSearch.vue'
import ResourceCapabilityDetail from './ResourceCapabilityDetail.vue'
import ResourceCapabilityToolbar from './ResourceCapabilityToolbar.vue'
import ResourceCatalogMenu from './ResourceCatalogMenu.vue'
import { useCapabilityOverlay } from './useCapabilityOverlay'
import type { PendingMethodChange } from '@/types/registry'
import type { ProjectSemantics } from '@/api/projectSemantics'
import { methodChangeLabel } from './methodChanges'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassInput, LiquidGlassNotice, LiquidGlassPagination, LiquidGlassSelect } from '@/components/common/liquid-glass'
import type { BusinessResource, ResourceWorkspace, StageFilter } from '@/api/projectBusinessResources'
import PageWorkbenchManualPageForm from '../components/page-workbench/PageWorkbenchManualPageForm.vue'
import { createWorkbenchPage } from '@/api/pageWorkbench'
import type { ManualProjectPageRequest, ProjectPage, ProjectPageAction } from '@/types/pageWorkbench'
import { pageWorkbenchRiskLabel } from '@/utils/pageWorkbenchPresentation'
import { accessLabels, capabilityStage, matchesStageFilter, pageStage, stageFilterLabels, type AccessState, type ReleaseSnapshot } from './resourceAccess'
import { projectError, belongsToPage, matchesKeywords, moduleLabels, resourceId, resourceStatus, resourceTypes,
  verificationLabel, reviewLabel, reviewLabels, reviewState, reviewSummary, sourceLabels, type ResourceTab } from './resourceModel'
import ResourcePageDrawer from './ResourcePageDrawer.vue'
import ResourceSemantics from './ResourceSemantics.vue'
import ResourceItemLinks from './ResourceItemLinks.vue'
import { matchesItem, useCatalogItems } from './useCatalogItems'

const props = defineProps<{
  workspace: ResourceWorkspace; rows: BusinessResource[]; scope: string; scopeLabel?: string; focus?: boolean
  tab: Exclude<ResourceTab, 'overview'>; pages: Map<number, ProjectPage>; loading: boolean; loadingPages: boolean
  stage?: StageFilter; release?: ReleaseSnapshot
}>()
const emit = defineEmits<{
  shared: [shared: boolean]; refresh: []; reviewed: []; assign: [rows: BusinessResource[]]; handoff: [rows: BusinessResource[]]
  clearStage: []; pendingMethods: [rows: PendingMethodChange[]]; semantics: [overview: ProjectSemantics | undefined]
}>()
const route = useRoute()
const router = useRouter()
const { detailRequested, detail, tool, inspect, inspectCreated, inspectSearchResult, setTool, reviewMethod, close } = useCapabilityOverlay(props)
const pageView = computed(() => props.tab === 'pages')
const canAssign = computed(() => props.workspace.canManage && !props.loading)
const queryText = (name: string) => typeof route.query[name] === 'string' ? String(route.query[name]) : ''
const capabilityView = computed(() => props.tab === 'capabilities')
const filters = reactive({ keyword: queryText('keyword'), kind: capabilityView.value ? queryText('type') : '',
  semantic: capabilityView.value && Object.prototype.hasOwnProperty.call(semanticFilters, queryText('semantic')) ? queryText('semantic') : '',
  status: '', methodEnabled: '', apiMethod: capabilityView.value ? queryText('apiMethod') : '',
  action: '', actionStatus: '', review: '', legacy: '', relation: '', risk: '' })
const manual = ref<{ page?: ProjectPage }>()
const savingManual = ref(false)
const manualError = ref('')
const activeModules = computed(() => props.workspace.modules.filter(item => item.status === 'ACTIVE'))
function editManual(page?: ProjectPage) {
  if (!props.workspace.canManage || savingManual.value) return
  manualError.value = ''
  manual.value = { page }
}
async function saveManual(request: ManualProjectPageRequest) {
  const draft = manual.value
  if (!draft || !props.workspace.canManage || savingManual.value || request.projectId !== props.workspace.projectId
    || request.expectedPageId !== draft.page?.id) return
  savingManual.value = true
  manualError.value = ''
  try {
    await createWorkbenchPage(props.workspace.projectCode, request)
    if (manual.value !== draft) return
    manual.value = undefined
    emit('refresh')
  } catch (error) {
    manualError.value = projectError(error, '保存失败，请核对页面键、动作来源与模块归属。')
  } finally {
    savingManual.value = false
  }
}
const actionView = ref(false)
const expanded = ref(false)
const activeFilters = computed(() => Object.entries(filters).filter(([key, value]) =>
  key !== 'keyword' && !(actionView.value && key === 'status') && value?.trim()).length)
const cards = ref(false)
const size = ref([5, 10, 20, 50, 100].includes(Number(queryText('size'))) ? Number(queryText('size')) : 10)
const currentPage = ref(Number.isSafeInteger(Number(queryText('page'))) ? Math.max(1, Number(queryText('page'))) : 1)
const checked = ref<string[]>([])
const selecting = defineModel<boolean>('selecting', { default: false })
const batchTrigger = ref<InstanceType<typeof LiquidGlassButton>>()
const selectionBar = ref<HTMLElement>()
const list = ref<HTMLElement>()
const base = computed(() => props.rows.filter(row => (row.subjectType === 'PAGE') === pageView.value))
const names = computed(() => moduleLabels(props.workspace))
const legacyModules = computed(() => {
  const modules = new Map<string, string>()
  for (const row of base.value) {
    if (row.legacyModuleKey) modules.set(row.legacyModuleKey, row.legacyModuleName || row.legacyModuleKey)
    else modules.set('__ungrouped__', '未声明代码分组')
  }
  return [...modules]
})
const risks: Record<string, string> = { READ: '只读', WRITE: '写入', IRREVERSIBLE: '不可逆写入', UNKNOWN: '风险待核对' }
const getPage = (row: BusinessResource) => {
  const page = props.pages.get(row.subjectId)
  return belongsToPage(row, page) ? page : undefined
}
const pendingPage = (row: BusinessResource) => row.subjectType === 'PAGE' && props.loadingPages && !getPage(row)
const pendingMethods = shallowRef<PendingMethodChange[]>([])
function onPendingMethods(rows: PendingMethodChange[]) {
  if (!rows.length && !pendingMethods.value.length) return
  pendingMethods.value = rows
  emit('pendingMethods', rows)
}
const changesByName = computed(() => new Map(pendingMethods.value.map(item => [item.qualifiedName, item])))
const changeFor = (row: BusinessResource) => row.subjectType === 'BUSINESS_METHOD' ? changesByName.value.get(row.qualifiedName) : undefined
const pagesOpen = computed(() => {
  const rel = props.release ?? props.workspace.release
  return Boolean(rel?.enabled && rel?.allowProject && rel?.pagesEnabled)
})
function entryStage(row: BusinessResource, page?: ProjectPage, action?: ProjectPageAction): AccessState {
  if (action) {
    if (action.status !== 'ACTIVE' || reviewState(page, action) !== 'APPROVED') {
      const label = reviewLabel(page, action)
      return { group: 'pending', label, reason: label }
    }
    return pagesOpen.value
      ? { group: 'open', label: '已开放', reason: '已开放' }
      : { group: 'closed', label: '未开放', reason: '未开放' }
  }
  if (row.subjectType === 'PAGE') return pageStage(row, page, props.release ?? props.workspace.release)
  return capabilityStage(row, props.release, props.workspace.release, changeFor(row))
}
// New proposals have no asset identity yet. Only show them at project level, outside
// module assignment, semantic lookups, batch selection and AI handoff.
const proposals = computed(() => {
  if (!capabilityView.value || props.scope || !pendingMethods.value.length) return []
  const existing = new Set(props.rows.filter(row => row.subjectType === 'BUSINESS_METHOD').map(row => row.qualifiedName))
  return [...changesByName.value.values()].filter(item => item.changeType === 'ADDED' && !existing.has(item.qualifiedName))
})
const statuses = computed(() => {
  const labels = new Set<string>()
  if (proposals.value.length) labels.add('新增待确认')
  for (const row of base.value) {
    if (pendingPage(row)) continue
    const page = getPage(row)
    const st = entryStage(row, page)
    labels.add(accessLabels[st.group])
    const change = changeFor(row)
    if (change) labels.add(methodChangeLabel(change))
    if (pageView.value) labels.add(resourceStatus(row, page))
    else if (st.label && st.label !== accessLabels[st.group]) labels.add(st.label)
  }
  return [...labels]
})
const actionStatuses = computed(() => [...new Set(base.value.flatMap(row => getPage(row)?.actions.map(a => a.status) || []))])
const httpVerb = (row: BusinessResource) => row.subjectType === 'HTTP_API' ? row.title.split(' ')[0] : ''
const httpMethods = computed(() => [...new Set(base.value.map(httpVerb).filter(Boolean))])
function match(row: BusinessResource) {
  const page = getPage(row)
  if (!actionView.value && (props.stage || filters.status)) {
    const st = entryStage(row, page)
    if (props.stage && !(pendingPage(row) && !row.stage) && !matchesStageFilter(st.group, props.stage)) {
      return false
    }
    if (filters.status) {
      if (pendingPage(row)) return false
      const change = changeFor(row)
      const matched = accessLabels[st.group] === filters.status
        || st.label === filters.status
        || resourceStatus(row, page) === filters.status
        || Boolean(change && methodChangeLabel(change) === filters.status)
      if (!matched) return false
    }
  }
  if (filters.kind && (pageView.value ? page?.sourceType !== filters.kind : row.subjectType !== filters.kind)) return false
  if (filters.methodEnabled && (row.subjectType !== 'BUSINESS_METHOD' || String(row.methodEnabled) !== filters.methodEnabled)) return false
  if (filters.apiMethod && httpVerb(row) !== filters.apiMethod) return false
  if (filters.legacy && pageView.value && (row.legacyModuleKey || '__ungrouped__') !== filters.legacy) return false
  if (filters.relation === 'primary' && !row.primaryModuleKey) return false
  if (filters.relation === 'unassigned' && row.primaryModuleKey) return false
  if (filters.relation === 'reference' && !row.referenceModuleKeys.length) return false
  if (filters.risk && row.riskLevel !== filters.risk) return false
  return true
}
const candidates = computed(() => base.value.filter(match))
const additions = computed(() => {
  if (props.stage && props.stage !== 'pending') return []
  if ((filters.kind && filters.kind !== 'BUSINESS_METHOD') || (filters.status && !['新增待确认', '待处理'].includes(filters.status))
    || filters.methodEnabled || filters.apiMethod || filters.relation || filters.semantic) return []
  const terms = filters.keyword.trim().toLowerCase().split(/\s+/)
  return proposals.value.filter(item => (!filters.risk || item.riskLevel === filters.risk)
    && terms.every(term => [item.qualifiedName, item.title].join(' ').toLowerCase().includes(term)))
})
const pageStart = computed(() => (currentPage.value - 1) * size.value)
const additionCount = computed(() => additions.value.length)
const proposalSlice = computed(() => additions.value.slice(pageStart.value, pageStart.value + size.value))
function pageOf<T>(items: T[]) {
  const start = pageStart.value - additionCount.value
  return items.slice(Math.max(0, start), Math.max(0, start + size.value))
}
const links = useCatalogItems(props, () => (pageView.value || capabilityView.value) &&
  (!!filters.keyword.trim() && !actionView.value || !!queryText('pageKey') || !!queryText('pageId') || detailRequested.value))
const { directory, error: semanticError, loading: semanticLoading, reload: reloadDirectory,
  searching, searchError, semanticMatch } = useSemanticDirectory(props, () => filters.keyword.trim(),
    () => {
      if (filters.semantic) return
      const keyword = filters.keyword.trim()
      if (!keyword) return pageOf(candidates.value)
      // Complex multi-term searches can match across fields, aliases and page references.
      if (/\s/.test(keyword) || keyword.length > 120) return
      const local = candidates.value.filter(row => matchesKeywords(row, undefined, keyword) || matchesRelation(row))
      return local.length <= size.value ? local : undefined
    }, links.metadataFor)
function reloadSemantics() {
  links.reload()
  reloadDirectory()
}
const linkError = computed(() => links.error.value || (links.revision.value !== undefined && directory.value &&
  links.revision.value !== directory.value.revision ? '项目语义已更新，请刷新后核对关联。' : ''))
function pathsFor(row: BusinessResource) {
  return linkError.value ? [] : links.byResource.value.get(row) ?? []
}
function matchesRelation(row: BusinessResource) {
  if (!filters.keyword.trim()) return false
  const words = filters.keyword.trim().toLowerCase().split(/\s+/)
  return links.byResource.value.get(row)?.some(path => matchesItem(path, words, row)) ?? false
}
function semanticLabel(row: BusinessResource) {
  const card = directory.value?.cardFor(row)
  if (!card) return retired(row) ? '' : '缺少语义'
  const count = new Set(card.termKeys).size
  return [card.humanLocked ? '人工锁定' : '已登记', card.domainName || (count ? count + ' 个业务词条' : '')]
    .filter(Boolean).join(' · ')
}
type Entry = { row: BusinessResource; page?: ProjectPage; action?: ProjectPageAction; change?: PendingMethodChange; stage: ReturnType<typeof entryStage> }
const filtered = computed(() => {
  const result: Entry[] = []
  for (const row of candidates.value) {
    if (filters.semantic && !directory.value?.matches(row, filters.semantic)) continue
    const page = getPage(row)
    const matches = (action?: ProjectPageAction) => matchesKeywords(row, page, filters.keyword,
      filters.action, filters.actionStatus, filters.review, action)
    if (actionView.value) {
      for (const action of page?.actions || []) {
        const st = entryStage(row, page, action)
        if ((!props.stage || matchesStageFilter(st.group, props.stage)) && matches(action)) {
          result.push({ row, page, action, stage: st })
        }
      }
    } else if (matches() || (!linkError.value && matchesRelation(row)) || (capabilityView.value && semanticMatch(row, filters.keyword.trim()))) {
      result.push({ row, page, change: changeFor(row), stage: entryStage(row, page) })
    }
  }
  return result
})
const slice = computed(() => pageOf(filtered.value))
const total = computed(() => filtered.value.length + additions.value.length)
const pageRows = computed(() => actionView.value ? [] : slice.value.map(entry => entry.row))
const selected = computed(() => {
  const keys = new Set(checked.value)
  return pageRows.value.filter(row => keys.has(resourceId(row)))
})
const allSelected = computed(() => selected.value.length > 0 && selected.value.length === pageRows.value.length)
function beginSelection() {
  if (!canAssign.value || !pageRows.value.length) return
  expanded.value = false
  selecting.value = true
  void nextTick(() => selectionBar.value?.querySelector('input')?.focus({ preventScroll: true }))
}
function endSelection(restoreFocus = false) {
  checked.value = []
  selecting.value = false
  if (restoreFocus) void nextTick(() => batchTrigger.value?.focus())
}
function activate(row: BusinessResource, action?: ProjectPageAction) {
  if (!selecting.value) {
    open(row, action ? 'actions' : '', action?.actionKey)
    return
  }
  if (!canAssign.value || action) return
  const id = resourceId(row)
  checked.value = checked.value.includes(id) ? checked.value.filter(key => key !== id) : [...checked.value, id]
}
// 搜索和语义补全可能异步改变本页成员，不能沿用上次看到的选择范围。
watch(() => pageRows.value.map(resourceId).join('|'), () => endSelection())
watch([filters, actionView], () => { currentPage.value = 1 })
watch([filters, actionView, currentPage, size, () => props.workspace, () => props.loading], () => {
  endSelection()
  if (list.value) list.value.scrollTop = 0
})
watch(() => filters.kind, kind => {
  if (kind === 'BUSINESS_METHOD') filters.apiMethod = ''
  if (kind === 'HTTP_API') filters.methodEnabled = ''
})
watch(() => filters.methodEnabled, value => { if (value) filters.apiMethod = '' })
watch(() => filters.apiMethod, value => { if (value) filters.methodEnabled = '' })
watch([total, semanticLoading, searching, size], ([count, pending, querying]) => {
  if (pending && (filters.semantic || filters.keyword) || querying) return
  currentPage.value = Math.max(1, Math.min(currentPage.value, Math.ceil(count / size.value)))
}, { immediate: true })

function origin(row: BusinessResource) {
  return row.legacyModuleName || row.legacyModuleKey || ''
}
function primaryName(row: BusinessResource) {
  return names.value.get(row.primaryModuleKey || '') || row.primaryModuleKey || '未归类'
}
function source(row: BusinessResource) {
  const page = getPage(row)
  if (row.subjectType !== 'PAGE') return resourceTypes[row.subjectType]
  return page ? sourceLabels[page.sourceType] || page.sourceType : props.loadingPages ? '读取中…' : '页面'
}
function clearFilters() {
  Object.assign(filters, { keyword: '', semantic: '', kind: '', status: '', methodEnabled: '', apiMethod: '', action: '', actionStatus: '', review: '', legacy: '', relation: '', risk: '' })
}
const pageLink = computed(() => queryText('pageId') || queryText('pageKey'))
const focused = computed(() => pageLink.value ? base.value.find(row => row.subjectType === 'PAGE'
  && (!queryText('pageId') || String(row.subjectId) === queryText('pageId'))
  && (!queryText('pageKey') || row.qualifiedName === queryText('pageKey'))) : undefined)
const detailPage = computed(() => focused.value && getPage(focused.value))
const initialPanel = computed(() => queryText('panel') || 'overview')
function closeDetail() {
  void router.replace({ query: { ...route.query, pageKey: undefined, pageId: undefined, actionKey: undefined, panel: undefined } })
}
function open(row: BusinessResource, panel = '', actionKey?: string) {
  if (row.subjectType === 'PAGE') {
    const page = getPage(row)
    const priority = page?.actions.find(item => reviewState(page, item) === 'CONTRACT_CHANGED')
      || page?.actions.find(item => reviewState(page, item) === 'PENDING')
    void router.push({ query: { ...route.query, pageKey: row.qualifiedName, pageId: String(row.subjectId),
      panel: panel || undefined, actionKey: actionKey || (panel === 'actions' ? priority?.actionKey : undefined) } })
  } else {
    inspect(row)
  }
}
function openProjectAccess() {
  void router.push({
    name: 'ProjectBusinessResources',
    params: { projectCode: props.workspace.projectCode },
    query: {
      tab: 'capabilities',
      tool: 'internal-tools',
      projectId: String(props.workspace.projectId),
      moduleKey: props.scope || undefined,
      stage: props.stage || undefined,
      mobile: route.query.mobile === '1' ? '1' : undefined,
    },
  })
}
function assign(rows: BusinessResource[]) {
  if (!canAssign.value || !rows.length || rows.length > 100) return
  emit('assign', rows)
}
</script>

<template>
  <ResourceSemantics v-if="tab === 'semantics' || tab === 'graph'" :graph="tab === 'graph'" :focus="focus"
    :stage="stage" :release="release" :pending-changes="changesByName"
    @shared="emit('shared', $event)" @clear-stage="emit('clearStage')" @semantics="emit('semantics', $event)"
    :workspace="workspace" :scope="scope" :scope-label="scopeLabel"
    :directory="directory" :directory-error="semanticError" :loading="semanticLoading"
    @refresh="reloadSemantics" @detail="inspect($event, 'semantics')" />
  <template v-else>
    <LiquidGlassNotice v-if="pageLink && !detailPage && !loadingPages" type="warning" source="wallpaper"
      title="当前范围无法核实链接中的页面，请核对项目、模块与页面标识。">
      <template #actions><LiquidGlassButton @click="closeDetail">返回目录</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <LiquidGlassCard source="wallpaper" class="catalog" @keydown.esc="selecting && endSelection(true)">
      <div v-if="stage && !selecting" class="stage-filter-bar" role="status">
        <span class="stage-dot" :data-stage="stage" aria-hidden="true" />
        <span>阶段筛选：<b>{{ stageFilterLabels[stage] }}</b>（共 {{ total }} 项）</span>
        <div class="stage-filter-bar__actions">
          <LiquidGlassButton v-if="capabilityView && stage === 'pending' && pendingMethods.length" size="small" type="primary"
            @click="setTool('changes')">核对待确认变更 ({{ pendingMethods.length }})</LiquidGlassButton>
          <LiquidGlassButton v-else-if="capabilityView && (stage === 'closed' || stage === 'open')" size="small" type="primary"
            @click="setTool('internal-tools')">{{ workspace.canManage ? '配置开放' : '查看项目授权' }}</LiquidGlassButton>
          <LiquidGlassButton v-else-if="pageView && (stage === 'closed' || stage === 'open')" size="small" type="primary"
            @click="openProjectAccess">{{ workspace.canManage ? '配置页面开放' : '查看项目授权' }}</LiquidGlassButton>
          <LiquidGlassButton link type="primary" @click="emit('clearStage')">查看全部</LiquidGlassButton>
        </div>
      </div>
      <div v-show="!selecting" class="toolbar">
        <div v-if="pageView" class="page-mode" role="group" aria-label="页面目录视图">
          <button type="button" :aria-pressed="!actionView" @click="actionView = false">按页面</button>
          <button type="button" :aria-pressed="actionView" @click="actionView = true">按动作</button>
        </div>
        <div class="query">
          <LiquidGlassInput v-model="filters.keyword" class="keyword" :prefix-icon="Search" clearable aria-label="搜索资源"
            :placeholder="pageView ? actionView ? '搜索页面、路由、组件或动作' : '搜索页面、路由、动作或数据项' : '搜索名称、标识、业务词条或返回字段'" />
          <LiquidGlassButton link :icon="Filter" :aria-expanded="expanded" :type="expanded || activeFilters ? 'primary' : undefined"
            @click="expanded = !expanded">筛选{{ activeFilters ? ' (' + activeFilters + ')' : '' }}</LiquidGlassButton>
        </div>
        <LiquidGlassButton v-if="canAssign && !actionView" ref="batchTrigger" link :icon="Finished"
          :disabled="!pageRows.length" @click="beginSelection">批量选择</LiquidGlassButton>
        <ResourceCapabilityToolbar v-if="capabilityView" :workspace="workspace" :scope="scope" :tool="tool"
          :cards="cards" :refreshing="loading" @toggle-view="cards = !cards"
          @tool="setTool" @pending-methods="onPendingMethods"
          @changed="emit('refresh')" @search="setTool('search')" @detail="emit('refresh'); inspectCreated($event)" />
        <template v-else>
          <ResourceCatalogMenu :cards="cards" :loading="loading" @refresh="emit('refresh')" @toggle-view="cards = !cards" />
          <LiquidGlassButton v-if="workspace.canManage" type="primary" :icon="Plus" @click="editManual()">添加页面</LiquidGlassButton>
        </template>
      </div>
      <div v-if="selecting" ref="selectionBar" class="selection" role="group" aria-label="本页批量操作">
        <el-checkbox :model-value="allSelected" :indeterminate="!!selected.length && !allSelected"
          @change="checked = $event ? pageRows.map(resourceId) : []">全选本页</el-checkbox>
        <span role="status">已选 {{ selected.length }} 项</span>
        <LiquidGlassButton link @click="endSelection(true)">退出批量</LiquidGlassButton>
        <LiquidGlassButton link :icon="MagicStick" :disabled="!selected.length" @click="emit('handoff', selected)">交给我的 AI</LiquidGlassButton>
        <LiquidGlassButton type="primary" :disabled="!selected.length" @click="assign(selected)">调整归属</LiquidGlassButton>
      </div>
      <div v-if="expanded" class="filters" role="group" aria-label="筛选条件">
        <LiquidGlassSelect v-model="filters.kind" class="choice" :placeholder="pageView ? '全部来源' : '全部类型'" clearable aria-label="资源类型或来源">
          <template v-if="pageView"><el-option v-for="(label, value) in sourceLabels" :key="value" :value="value" :label="label" /></template>
          <template v-else>
            <el-option label="业务方法" value="BUSINESS_METHOD" /><el-option label="HTTP API" value="HTTP_API" />
          </template>
        </LiquidGlassSelect>
        <LiquidGlassSelect v-if="!actionView" v-model="filters.status" class="choice resource-status" :placeholder="pageView ? '页面状态' : '全部状态'" clearable aria-label="资源状态">
          <el-option v-for="value in statuses" :key="value" :value="value" :label="value" />
        </LiquidGlassSelect>
        <LiquidGlassSelect v-if="pageView" v-model="filters.review" class="choice review" clearable placeholder="效果审核" aria-label="效果审核">
          <el-option v-for="(label, value) in reviewLabels" :key="value" :value="value" :label="label" />
        </LiquidGlassSelect>
        <LiquidGlassSelect v-if="capabilityView" v-model="filters.semantic" class="choice semantic" clearable placeholder="全部语义" aria-label="语义状态">
          <el-option v-for="(label, value) in semanticFilters" :key="value" :value="value" :label="label" />
        </LiquidGlassSelect>
        <template v-if="pageView">
          <LiquidGlassInput v-model="filters.action" clearable placeholder="动作名称或标识" aria-label="动作名称或标识" />
          <LiquidGlassSelect v-model="filters.actionStatus" clearable placeholder="动作状态" aria-label="动作状态">
            <el-option v-for="value in actionStatuses" :key="value" :value="value" :label="value === 'ACTIVE' ? '已启用' : '未启用'" />
          </LiquidGlassSelect>
          <LiquidGlassSelect v-model="filters.legacy" clearable filterable placeholder="代码声明分组" aria-label="代码声明分组">
            <el-option v-for="[value, label] in legacyModules" :key="value" :label="label" :value="value" />
          </LiquidGlassSelect>
        </template>
        <template v-else>
          <LiquidGlassSelect v-if="capabilityView && filters.kind !== 'HTTP_API'" v-model="filters.methodEnabled" clearable placeholder="方法启用状态" aria-label="方法启用状态">
            <el-option label="已启用" value="true" /><el-option label="已停用" value="false" />
          </LiquidGlassSelect>
          <LiquidGlassSelect v-if="capabilityView && filters.kind !== 'BUSINESS_METHOD'" v-model="filters.apiMethod" clearable placeholder="HTTP 方法" aria-label="HTTP 方法">
            <el-option v-for="method in httpMethods" :key="method" :label="method" :value="method" />
          </LiquidGlassSelect>
          <LiquidGlassSelect v-model="filters.risk" class="risk" clearable placeholder="执行风险" aria-label="执行风险">
            <el-option v-for="(label, value) in risks" :key="value" :value="value" :label="label" />
          </LiquidGlassSelect>
        </template>
        <LiquidGlassSelect v-model="filters.relation" clearable placeholder="归属与引用" aria-label="归属与引用">
          <el-option label="已指定主归属" value="primary" /><el-option label="未指定主归属" value="unassigned" /><el-option label="存在跨模块引用" value="reference" />
        </LiquidGlassSelect>
        <div class="filter-actions">
          <LiquidGlassButton link @click="clearFilters">清空筛选</LiquidGlassButton>
          <LiquidGlassButton link type="primary" @click="expanded = false">收起筛选</LiquidGlassButton>
        </div>
      </div>
      <LiquidGlassNotice v-if="semanticError || searchError || linkError" type="warning" :title="semanticError || searchError || linkError">
        <template #actions><LiquidGlassButton @click="reloadSemantics">重新读取语义</LiquidGlassButton></template>
      </LiquidGlassNotice>
      <p v-else-if="searching && total" role="status">正在检索语义全文…</p>
      <p v-if="loadingPages" role="status">正在读取页面动作与审核状态…</p>
      <div v-if="slice.length || proposalSlice.length" ref="list" class="catalog-scroll">
        <el-checkbox-group v-model="checked" class="entries" :class="{ cards, capabilities: capabilityView }" aria-label="资源目录">
          <div v-if="!cards" class="line headings" aria-hidden="true">
            <span>{{ actionView ? '动作名称' : pageView ? '页面名称' : '资源名称' }}</span>
            <span>{{ actionView ? '所属页面' : pageView ? '来源 / 路由' : '类型 / 来源' }}</span><span>主归属</span>
            <span>{{ actionView ? '风险 / 目录' : pageView ? '动作' : '执行风险' }}</span>
            <span v-if="capabilityView">业务语义</span>
            <span>{{ actionView ? '效果审核' : '当前状态' }}</span>
          </div>
          <article v-for="proposal in proposalSlice" :key="'proposal:' + proposal.id" class="line proposal"
            @click="!selecting && reviewMethod(proposal.qualifiedName)">
            <div class="identity">
              <span class="marker"><el-icon><Plus /></el-icon></span>
              <div class="identity-text">
                <component :is="selecting ? 'span' : 'button'" class="title" :type="selecting ? undefined : 'button'"
                  :title="proposal.title || proposal.name">{{ proposal.title || proposal.name }}</component>
                <code :title="proposal.qualifiedName">{{ proposal.qualifiedName }}</code>
              </div>
            </div>
            <div>业务方法<small>SDK 上报</small></div>
            <div>尚未入目录</div>
            <div>{{ risks[proposal.riskLevel] || risks.UNKNOWN }}</div>
            <div class="unavailable">—</div>
            <div class="state">
              <span data-review="PENDING">新增待确认</span>
              <small v-if="!selecting"><button type="button" class="text-link" @click.stop="reviewMethod(proposal.qualifiedName)">核对新增</button></small>
            </div>
          </article>
          <article v-for="{ row, page, action, change, stage: rowStage } in slice" :key="action ? 'action:' + action.id : resourceId(row)" class="line"
            :class="{ 'is-selected': selecting && checked.includes(resourceId(row)) }" @click="activate(row, action)">
            <div class="identity">
              <span class="marker">
                <el-checkbox v-if="selecting" :value="resourceId(row)" :aria-label="`选择${row.title || row.qualifiedName}`" @click.stop />
                <el-icon v-else><Monitor v-if="row.subjectType === 'PAGE'" /><Connection v-else /></el-icon>
              </span>
              <div class="identity-text">
                <component :is="selecting ? 'span' : 'button'" class="title" :type="selecting ? undefined : 'button'"
                  :title="action?.title || row.title || row.qualifiedName">{{ action?.title || row.title || row.qualifiedName }}</component>
                <code :title="action?.actionKey || row.qualifiedName">{{ action?.actionKey || row.qualifiedName }}</code>
              </div>
            </div>
            <div>
              <button v-if="action" type="button" class="text-link" :aria-label="'页面详情 ' + row.title" @click.stop="open(row)">{{ row.title }}</button>
              <template v-else>{{ source(row) }}</template>
              <small class="secondary" :title="action ? row.qualifiedName : row.routePattern || origin(row)">{{ action ? row.qualifiedName : row.routePattern || origin(row) }}</small>
            </div>
            <div>
              <span class="compact-label">主归属 </span>
              <button v-if="canAssign && !action && !selecting" type="button" class="owner" aria-haspopup="dialog"
                :aria-label="`调整归属 ${row.title || row.qualifiedName}，当前${primaryName(row)}`" title="调整归属" @click.stop="assign([row])">
                {{ primaryName(row) }}<el-icon><ArrowDown /></el-icon>
              </button>
              <template v-else>{{ primaryName(row) }}</template>
              <small v-if="row.referenceModuleKeys.length">引用 {{ row.referenceModuleKeys.map(key => names.get(key) || key).join('、') }}</small>
              <small v-else-if="!row.primaryModuleKey && origin(row)">代码声明 · {{ origin(row) }}</small>
            </div>
            <div v-if="action">{{ pageWorkbenchRiskLabel(action.riskLevel) }}<small>{{ action.status === 'ACTIVE' ? '已启用' : '未启用' }}</small></div>
            <div v-else-if="row.subjectType === 'PAGE'">
              <button v-if="!selecting && (page?.actions.length ?? row.actionCount)" type="button" class="text-link"
                @click.stop="open(row, 'actions')">{{ page?.actions.length ?? row.actionCount }} 个动作</button>
              <span v-else>{{ page?.actions.length ?? row.actionCount ?? 0 }} 个动作</span>
            </div>
            <div v-else>
              {{ risks[row.riskLevel || 'UNKNOWN'] || row.riskLevel }}
              <small v-if="row.riskLevel === 'IRREVERSIBLE'" class="restricted" title="本系统助手不支持不可逆写入">不可开放</small>
            </div>
            <div v-if="capabilityView">
              <span class="compact-label">业务语义 </span>
              <button v-if="!selecting && directory && semanticLabel(row)" type="button" class="text-link semantic-link"
                :aria-label="'查看业务语义 ' + row.title" @click.stop="inspect(row, 'semantics')">{{ semanticLabel(row) }}</button>
              <span v-else>{{ directory ? semanticLabel(row) || '—' : semanticLoading ? '读取中…' : '暂不可用' }}</span>
            </div>
            <div class="state">
              <span v-if="action" :data-review="reviewState(page, action)">{{ reviewLabel(page, action) }}</span>
              <small v-if="action">{{ verificationLabel(page, action) }}
                <button type="button" class="text-link" @click.stop="open(row, 'actions', action.actionKey)">核对效果</button>
              </small>
              <small v-else-if="pendingPage(row)">读取中…</small>
              <template v-else-if="change">
                <span data-stage="pending" data-review="PENDING" :class="{ removed: change.changeType === 'DELETED' }">{{ methodChangeLabel(change) }}</span>
                <small v-if="!selecting">
                  <button type="button" class="text-link" @click.stop="reviewMethod(row.qualifiedName)">
                    {{ change.changeType === 'DELETED' ? '核对下线' : change.changeType === 'ADDED' ? '核对新增' : '查看影响' }}
                  </button>
                </small>
              </template>
              <template v-else>
                <span :data-stage="rowStage.group" :data-review="rowStage.group === 'pending' ? 'PENDING' : undefined">{{ accessLabels[rowStage.group] }}</span>
                <template v-if="pageView">
                  <small>{{ resourceStatus(row, page) }}</small>
                  <small v-if="reviewSummary(page)">{{ reviewSummary(page) }}</small>
                </template>
                <small v-else-if="rowStage.group === 'pending' && rowStage.label !== accessLabels.pending" :title="rowStage.reason">
                  {{ rowStage.label }}
                </small>
              </template>
            </div>
          </article>
        </el-checkbox-group>
      </div>
      <section v-else-if="!loadingPages" class="empty">
        <p v-if="semanticError && filters.semantic">语义状态暂不可用，可以清空筛选查看目录。</p>
        <p v-else>{{ loading || semanticLoading || searching || links.pending.value ? '正在读取资源…' : base.length || proposals.length ? '未找到符合条件的资源。' : '当前范围暂无资源。' }}</p>
        <div v-if="base.length || proposals.length" class="filter-actions">
          <LiquidGlassButton v-if="activeFilters || filters.keyword.trim()" @click="clearFilters">清空筛选</LiquidGlassButton>
          <LiquidGlassButton v-if="stage" @click="emit('clearStage')">查看全部状态</LiquidGlassButton>
          <LiquidGlassButton v-if="!stage && !activeFilters && !filters.keyword.trim()" @click="clearFilters">清空筛选</LiquidGlassButton>
        </div>
      </section>
      <div v-if="!loadingPages || total" class="footer">
        <p>共 {{ total }} 项<template v-if="additions.length">，含 {{ additions.length }} 项待接纳</template></p>
        <LiquidGlassPagination v-if="total" v-model:current-page="currentPage" v-model:page-size="size" :page-sizes="[5, 10, 20, 50, 100]" :total="total" />
      </div>
    </LiquidGlassCard>
    <ResourcePageDrawer v-if="focused && detailPage && !loading" :key="JSON.stringify([detailPage.id, initialPanel, queryText('actionKey')])"
      :workspace="workspace" :row="focused" :page="detailPage" :initial-panel="initialPanel" :initial-action="queryText('actionKey')"
      @assign="assign([focused])" @handoff="emit('handoff', [focused])" @close="closeDetail" @reviewed="emit('reviewed')"
      @manual="editManual(detailPage)" @deleted="closeDetail(); emit('refresh')">
      <template #relations>
        <ResourceItemLinks :owner="focused" :paths="pathsFor(focused)" :workspace="workspace" :scope="scope" />
      </template>
    </ResourcePageDrawer>
    <AppDialog v-if="manual" :model-value="true" :title="manual.page ? '编辑页面与手动动作' : '添加页面'"
      width="min(900px, 96vw)" :close-on-click-modal="false" :close-on-press-escape="!savingManual"
      :show-close="!savingManual" @update:model-value="!savingManual && (manual = undefined)">
      <LiquidGlassNotice v-if="manualError" type="error" :title="manualError" />
      <PageWorkbenchManualPageForm :project-id="workspace.projectId" :page="manual.page" :modules="activeModules"
        :initial-module-key="scope" :submitting="savingManual" @submit="saveManual" @cancel="manual = undefined" />
    </AppDialog>
  </template>
  <AppDialog v-if="tool === 'search'" :model-value="true" title="跨项目检索业务方法" width="min(760px, 94vw)"
    description="选择方法，查看所属项目中的能力详情。" @update:model-value="!$event && close()">
    <BusinessMethodSearch :initial-keyword="filters.keyword" @select="inspectSearchResult" />
  </AppDialog>
  <ResourceCapabilityDetail v-if="detailRequested && (detail || !loading)" :key="detail ? resourceId(detail) : 'missing'"
    :row="detail" :workspace="workspace" :pending-change="detail && !!changeFor(detail)"
    @close="close" @changed="emit('refresh')" @semantic-saved="reloadSemantics">
    <template #relations>
      <ResourceItemLinks v-if="detail" :owner="detail" :paths="pathsFor(detail)" :workspace="workspace" :scope="scope" />
    </template>
  </ResourceCapabilityDetail>
</template>

<style scoped lang="scss">
.catalog { display: flex; flex-direction: column; flex: 1; min-height: 0; gap: var(--layout-section-gap); container-type: inline-size; }
.catalog > :not(.catalog-scroll, .empty) { flex-shrink: 0; }
.catalog-scroll { flex: 1; min-height: 132px; overflow: auto; scroll-padding-top: var(--row-height); }
p, small, code { color: var(--text-secondary); margin: 0; font-size: 13px; line-height: 1.55; }
small, code { display: block; font-size: 12px; font-weight: 400; }
.toolbar, .query, .filter-actions, .footer, .selection, .identity, .stage-filter-bar, .stage-filter-bar__actions { display: flex; align-items: center; gap: var(--layout-control-gap); flex-wrap: wrap; }
.stage-filter-bar { justify-content: space-between; padding-bottom: 10px; border-bottom: 1px solid var(--border-divider); font-size: 13px; color: var(--text-secondary); }
.stage-filter-bar b { color: var(--text-primary); }
.stage-dot { width: 8px; height: 8px; border-radius: 50%; background: var(--text-secondary); flex-shrink: 0; }
.stage-dot[data-stage="pending"] { background: var(--status-warning); }
.stage-dot[data-stage="open"] { background: var(--brand-on-surface); }
.toolbar, .selection { min-height: var(--layout-page-header-action-height); justify-content: flex-end; }
.toolbar > .el-button, .selection > .el-button { margin-left: 0; }
.query { flex: 1 1 240px; min-width: 0; flex-wrap: nowrap; }
.keyword { flex: 1; min-width: 0; }
.filters { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 170px), 1fr)); gap: var(--layout-control-gap); }
.filters > * { min-width: 0; }
.filter-actions { justify-content: end; }
.page-mode { display: flex; margin-right: auto; padding: 3px; background: var(--surface-glass-inset); border-radius: var(--radius-md); }
.page-mode button { border: 0; background: transparent; padding: 7px 12px; cursor: pointer; color: var(--text-secondary); font-size: 13px; }
.page-mode button[aria-pressed="true"] { background: var(--surface-hover); color: var(--brand-on-surface); font-weight: 600; border-radius: var(--radius-md); }
.selection { color: var(--text-secondary); font-size: 13px; gap: 6px 14px; }
.selection :deep(.el-checkbox) { height: 24px; }
.selection [role="status"] { margin-right: auto; }
.footer { margin-top: auto; justify-content: space-between; }
.empty { flex: 1; display: grid; place-content: center; justify-items: center; padding: 24px 6px; gap: 14px; }
.entries { display: grid; grid-template-columns: minmax(0, 1fr); gap: 0; }
.entries.cards { grid-template-columns: repeat(auto-fit, minmax(min(100%, 310px), 1fr)); gap: 12px; }
.line {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(0, 1.2fr) minmax(0, 1.1fr) minmax(78px, .65fr) minmax(124px, 1fr);
  align-items: center;
  gap: 10px;
  padding: 9px 10px;
  font-size: 13px;
  line-height: 1.5;
  border-bottom: 1px solid var(--border-divider);
  cursor: pointer;
  overflow-wrap: anywhere;
}
.capabilities .line { grid-template-columns: minmax(0, 2.35fr) minmax(84px, .8fr) minmax(0, 1fr) minmax(70px, .6fr) minmax(0, 1fr) minmax(92px, .85fr); }
.line > div { min-width: 0; }
article:hover { background: var(--surface-hover); }
article.is-selected { background: var(--surface-reading-current); }
.headings { position: sticky; top: 0; z-index: 1; padding-block: 9px; font-weight: 600; font-size: 12px; color: var(--text-secondary); background: var(--surface-reading-sticky); border-radius: var(--radius-md); border: none; cursor: default; }
.identity { flex-wrap: nowrap; }
.identity-text { min-width: 0; }
.marker { display: grid; place-items: center; flex: none; width: 24px; height: 30px; font-size: 16px; color: var(--brand-on-surface); }
.marker :deep(.el-checkbox) { height: 100%; }
.text-link, .owner, .title { background: none; padding: 0; border: 0; cursor: pointer; text-align: start; color: inherit; font: inherit; overflow-wrap: anywhere; }
.text-link, .owner:hover, button.title:hover { color: var(--brand-on-surface); }
.text-link:hover, .owner:hover { text-decoration: underline; }
.owner .el-icon { margin-left: 4px; vertical-align: middle; color: var(--text-secondary); }
.semantic-link { font-size: 12px; }
.title { font-weight: 650; }
.title, code, .secondary { display: block; max-width: 100%; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
code { padding: 0; background: transparent; }
.state span { font-size: 12px; font-weight: 600; color: var(--brand-on-surface); }
.state [data-stage="closed"] { color: var(--text-secondary); }
.state [data-stage="restricted"] { color: var(--text-muted); }
.state [data-review="PENDING"], .state [data-review="CONTRACT_CHANGED"], .state [data-stage="pending"] { color: var(--status-warning); }
.state .removed[data-review] { color: var(--status-danger); }
.proposal .marker, .line .restricted { color: var(--status-warning); }
.line .restricted { display: block; }
.selection ~ .catalog-scroll .proposal { cursor: default; }
.state span::before { content: ''; display: inline-block; margin-right: 6px; height: 6px; width: 6px; border-radius: 50%; background: currentColor; }
.compact-label { display: none; }
@mixin compact {
  .proposal .unavailable { display: none; }
  .line { display: flex; flex-wrap: wrap; gap: 8px 14px; padding: 14px 6px; font-size: 12px; }
  .headings { display: none; }
  .identity { width: 100%; font-size: 14px; }
  .compact-label { display: inline; color: var(--text-secondary); }
}
.cards { @include compact; }
.cards article { border: 1px solid var(--border-divider); border-radius: var(--radius-lg); padding-inline: 12px; }
@media (min-width: 901px) {
  .catalog { overflow: auto; }
}
@container (max-width: 690px) { @include compact; }
@container (max-width: 760px) {
  .query { order: 1; flex-basis: 100%; }
  .toolbar :deep(.capability-tools > :not(.actions)) { order: 2; }
  .page-mode button { padding-inline: 8px; }
}
@container (max-width: 440px) {
  .toolbar, .selection { gap: 6px; }
  .page-mode { flex-basis: 100%; }
  .page-mode button { flex: 1; }
  .filters { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .filter-actions { grid-column: 1 / -1; }
  .footer :deep(.liquid-pagination) { width: 100%; justify-content: center; }
}
@media (max-width: 900px) {
  .catalog, .catalog-scroll { flex: auto; }
  .catalog-scroll { overflow: visible; }
  .headings { position: static; }
}
</style>
