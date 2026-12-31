<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ArrowRight, Clock, Close, Collection, Connection, FullScreen, MoreFilled, Share,
  DataBoard, EditPen, Expand, Fold, Folder, Grid, MagicStick, Monitor, Plus, Search,
} from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { hasPlatformResourcePermission, PLATFORM_PERMISSION_READ } from '@/auth/platformAccess'
import { useWorkspaceFocus } from '@/composables/useWorkspaceFocus'
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import LiquidGlassLayer from '@/components/common/LiquidGlassLayer.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import {
  LiquidGlassButton, LiquidGlassCard, LiquidGlassDropdown,
  LiquidGlassInput, LiquidGlassNav, LiquidGlassNotice, LiquidGlassSelect,
} from '@/components/common/liquid-glass'
import {
  getBusinessResources, getInternalTools,
  type BusinessResource, type ResourceWorkspace, type StageFilter,
} from '@/api/projectBusinessResources'
import type { ProjectSemantics } from '@/api/projectSemantics'
import type { PendingMethodChange } from '@/types/registry'
import { listWorkbenchPages } from '@/api/pageWorkbench'
import type { ProjectPage } from '@/types/pageWorkbench'
import { useDesktopProjectLink } from './resources/useDesktopProjectLink'
import ResourceOverview from './resources/ResourceOverview.vue'
import ResourceCatalog from './resources/ResourceCatalog.vue'
import ModuleEditor from './resources/ModuleEditor.vue'
import ModuleSuggestions from './resources/ModuleSuggestions.vue'
import ResourceHandoff from './resources/ResourceHandoff.vue'
import {
  capabilityStage, displayItemStage, releaseIndex, resourceStage, stageFilterLabels,
  type AccessGroup, type ReleaseSnapshot,
} from './resources/resourceAccess'
import { inventoryScope } from './resources/displayInventory'
import {
  inModule, isCurrentResource, moduleLabels, projectError, tabLabels,
  UNASSIGNED, withoutCapabilityOverlay, workspaceMatches,
  type EditIntent, type ResourceTab,
} from './resources/resourceModel'

const route = useRoute()
const router = useRouter()
const projectCode = computed(() => String(route.params.projectCode || ''))
const tabs = { overview: DataBoard, pages: Monitor, capabilities: Connection, semantics: Collection, graph: Share }
const stages = ['pending', 'closed', 'open'] as const
const tab = computed<ResourceTab>(() => Object.keys(tabs).find(key => key === route.query.tab) as ResourceTab || 'overview')
const stage = computed<StageFilter>(() => {
  const raw = route.query.stage
  return raw === 'pending' || raw === 'closed' || raw === 'open' ? raw : ''
})
const focused = useWorkspaceFocus()
const shared = ref(false)
const knowledge = computed(() => tab.value === 'semantics' || tab.value === 'graph')
const scope = computed(() => typeof route.query.moduleKey === 'string' ? route.query.moduleKey : '')
const catalogKey = computed(() => JSON.stringify([projectCode.value, platformSessionId.value, tab.value,
  tab.value === 'semantics' ? undefined : scope.value]))
const workspace = shallowRef<ResourceWorkspace>()
const liveRelease = shallowRef<ReleaseSnapshot>()
const livePendingMethods = shallowRef<PendingMethodChange[]>([])
const liveSemantics = shallowRef<ProjectSemantics>()
const pendingChangesMap = computed(() => new Map(livePendingMethods.value.map(item => [item.qualifiedName, item])))
const canReadProject = computed(() => !!platformSessionId.value && !!projectCode.value
  && hasPlatformResourcePermission(platformSessionUser.value?.permissionGrants, PLATFORM_PERMISSION_READ, 'PROJECT', null, projectCode.value))
const mismatchedProject = computed(() => workspace.value && route.query.projectId !== undefined
  && route.query.projectId !== String(workspace.value.projectId))
const suggestionsOpen = ref(false)
const needsReadback = ref(false)
const suggestionLabel = computed(() => {
  const hints = workspace.value?.canManage && workspace.value.moduleSuggestions
  if (!hints || (!hints.groups.length && !hints.unresolved)) return ''
  if (needsReadback.value) return '重新读取模块建议'
  return hints.groups.length ? `模块建议 · ${hints.groups.length} 组` : `待分析 · ${hints.unresolved} 项`
})
const pages = shallowRef(new Map<number, ProjectPage>())
const loading = ref(false)
const loadingPages = ref(false)
const error = ref('')
const pageError = ref('')
const revision = ref(0)
const collapsed = ref(false)
const compact = computed(() => knowledge.value || focused.value || collapsed.value)
const selecting = ref(false)
const keyword = ref('')
const editor = shallowRef<EditIntent>()
const handoff = shallowRef<{ rows: BusinessResource[]; objective: string; scopeLabel?: string }>()
const modules = computed(() => workspace.value?.modules.filter(module => module.status !== 'ARCHIVED') || [])
const labels = computed(() => workspace.value && moduleLabels(workspace.value))
const current = computed(() => modules.value.find(module => module.moduleKey === scope.value))
const scopeLabel = computed(() => scope.value === UNASSIGNED ? '未归类' : scope.value ? labels.value?.get(scope.value) || '模块不可用' : '全部模块')
const invalidScope = computed(() => !!scope.value && scope.value !== UNASSIGNED && !current.value)
const activeResources = computed(() => (workspace.value?.resources ?? []).filter(isCurrentResource))
const rows = computed(() => activeResources.value.filter(row => inModule(row, scope.value)))
const pageCount = computed(() => rows.value.filter(row => row.subjectType === 'PAGE').length)
const actionCount = computed(() => rows.value.reduce((sum, row) => sum + (row.actionCount || 0), 0))
const methodCount = computed(() => rows.value.filter(row => row.subjectType === 'BUSINESS_METHOD').length)
const apiCount = computed(() => rows.value.length - pageCount.value - methodCount.value)

const stageOf = (row: BusinessResource) => resourceStage(row, {
  pages: pages.value,
  release: liveRelease.value,
  releaseSummary: workspace.value?.release,
  changes: pendingChangesMap.value,
})

const addedProposals = computed(() => {
  if (scope.value || !livePendingMethods.value.length) return []
  const existing = new Set(activeResources.value.filter(row => row.subjectType === 'BUSINESS_METHOD').map(row => row.qualifiedName))
  return livePendingMethods.value.filter(item => item.changeType === 'ADDED' && !existing.has(item.qualifiedName))
})

const domainStageCounts = computed(() => {
  const cap = { total: 0, pending: addedProposals.value.length, closed: 0, open: 0, restricted: 0 }
  const pg = { total: 0, pending: 0, closed: 0, open: 0, restricted: 0 }
  for (const row of rows.value) {
    const group = stageOf(row).group
    if (row.subjectType === 'PAGE') pg[group]++
    else cap[group]++
  }
  cap.total = cap.pending + cap.closed + cap.open + cap.restricted
  pg.total = pg.pending + pg.closed + pg.open + pg.restricted

  const all = {
    pending: cap.pending + pg.pending,
    closed: cap.closed + pg.closed,
    open: cap.open + pg.open,
    restricted: cap.restricted + pg.restricted,
    total: cap.total + pg.total,
  }

  let sem: { total: number; pending: number; closed: number; open: number } | null = null
  if (liveSemantics.value) {
    const s = { total: 0, pending: 0, closed: 0, open: 0 }
    const capStages = new Map<string, AccessGroup>()
    for (const row of activeResources.value) {
      if (row.subjectType === 'PAGE') continue
      capStages.set(row.subjectType + '/' + row.qualifiedName,
        capabilityStage(row, liveRelease.value, workspace.value?.release, pendingChangesMap.value.get(row.qualifiedName)).group)
    }
    const rel = liveRelease.value ?? workspace.value?.release
    const pagesOpen = Boolean(rel?.enabled && rel?.allowProject && rel?.pagesEnabled)
    for (const item of inventoryScope(liveSemantics.value.displayItems ?? [], scope.value)) {
      s[displayItemStage(item, capStages, pagesOpen)]++
    }
    if (!scope.value) s.pending += (liveSemantics.value.disputes ?? []).filter(d => d.status === 'OPEN').length
    s.total = s.pending + s.closed + s.open
    sem = s
  }

  return { all, capabilities: cap, pages: pg, semantics: sem }
})

const stepperCounts = computed(() => {
  if (tab.value === 'pages') return domainStageCounts.value.pages
  if (tab.value === 'capabilities') return domainStageCounts.value.capabilities
  if ((tab.value === 'semantics' || tab.value === 'graph') && domainStageCounts.value.semantics) {
    return domainStageCounts.value.semantics
  }
  return domainStageCounts.value.all
})

function tabStageCount(key: ResourceTab): number | null {
  if (!stage.value) return null
  if (key === 'pages') return domainStageCounts.value.pages[stage.value]
  if (key === 'capabilities') return domainStageCounts.value.capabilities[stage.value]
  if (key === 'semantics' && domainStageCounts.value.semantics) return domainStageCounts.value.semantics[stage.value]
  return null
}

// 做法 B：所有页签共用同一份正式业务模块列表，选中某阶段时显示「当前状态数 / 模块总数」
const options = computed(() => {
  const primaryCounts = new Map<string, number>()
  const hitCounts = new Map<string, number>()
  const refCounts = new Map<string, number>()
  const all = activeResources.value.filter(row => {
    if (tab.value === 'pages') return row.subjectType === 'PAGE'
    if (tab.value === 'capabilities') return row.subjectType !== 'PAGE'
    return true
  })
  let totalHits = 0
  for (const item of all) {
    const ownerKey = item.primaryModuleKey || UNASSIGNED
    primaryCounts.set(ownerKey, (primaryCounts.get(ownerKey) || 0) + 1)
    if (stage.value && stageOf(item).group === stage.value) {
      hitCounts.set(ownerKey, (hitCounts.get(ownerKey) || 0) + 1)
      totalHits++
    }
    for (const refKey of item.referenceModuleKeys) {
      if (refKey !== ownerKey) refCounts.set(refKey, (refCounts.get(refKey) || 0) + 1)
    }
  }
  return [
    { key: '', label: '全部模块', count: all.length, hit: totalHits, refCount: 0 },
    ...modules.value.map(m => ({
      key: m.moduleKey,
      label: labels.value?.get(m.moduleKey) || m.name,
      count: primaryCounts.get(m.moduleKey) || 0,
      hit: hitCounts.get(m.moduleKey) || 0,
      refCount: refCounts.get(m.moduleKey) || 0,
    })),
    {
      key: UNASSIGNED,
      label: '未归类',
      count: primaryCounts.get(UNASSIGNED) || 0,
      hit: hitCounts.get(UNASSIGNED) || 0,
      refCount: 0,
    },
  ]
})
const filteredOptions = computed(() => options.value.filter(m => !m.key || m.key === UNASSIGNED ||
  m.label.toLowerCase().includes(keyword.value.trim().toLowerCase())))
let sequence = 0
let pageSequence = 0
let releaseSequence = 0

async function loadPages() {
  const data = workspace.value
  if (!data) return
  const request = ++pageSequence
  loadingPages.value = true
  pageError.value = ''
  try {
    const result = await listWorkbenchPages(data.projectCode, true)
    if (request !== pageSequence) return
    if (!Array.isArray(result.data) || result.data.some(page => page.projectId !== data.projectId || page.projectCode !== data.projectCode)) {
      throw new Error('Page owner mismatch')
    }
    pages.value = new Map(result.data.map(page => [page.id, page]))
  } catch (cause) {
    if (request === pageSequence) {
      pages.value = new Map()
      pageError.value = projectError(cause, '页面动作详情加载失败，暂时无法按动作检索。')
    }
  } finally {
    if (request === pageSequence) loadingPages.value = false
  }
}

async function ensureReleaseSnapshot() {
  const data = workspace.value
  if (!data || tab.value === 'overview' || liveRelease.value || data.release || !stage.value
      || !canReadProject.value || typeof getInternalTools !== 'function') return
  const request = ++releaseSequence
  try {
    const response = await getInternalTools(data.projectCode)
    if (request === releaseSequence && workspace.value === data) {
      liveRelease.value = releaseIndex(data, response.data)
    }
  } catch {
    // Fallback stage remains conservative when release snapshot cannot be fetched.
  }
}

function applyWorkspace(data: ResourceWorkspace) {
  suggestionsOpen.value = false
  needsReadback.value = false
  liveRelease.value = undefined
  workspace.value = data
  revision.value++
  pages.value = new Map()
  pageError.value = ''
  if (data.resources.some(row => row.subjectType === 'PAGE') && tab.value === 'pages') void loadPages()
  void ensureReleaseSnapshot()
}
async function load() {
  const code = projectCode.value
  const request = ++sequence
  pageSequence++
  releaseSequence++
  loadingPages.value = false
  loading.value = true
  suggestionsOpen.value = false
  error.value = ''
  editor.value = undefined
  handoff.value = undefined
  try {
    if (!code) throw new Error('Missing project')
    const { data } = await getBusinessResources(code)
    if (request !== sequence) return
    if (!workspaceMatches(data, code, workspace.value?.projectId)) throw new Error('Owner mismatch')
    applyWorkspace(data)
  } catch (cause) {
    if (request === sequence) error.value = projectError(cause, '业务资源读取失败。请刷新后核对项目与目录。')
  } finally {
    if (request === sequence) loading.value = false
  }
}
// MainLayout keys the view by path. Let it unmount the previous project before fetching the next one.
watch([projectCode, platformSessionId], () => {
  focused.value = false
  workspace.value = undefined
  liveRelease.value = undefined
  livePendingMethods.value = []
  liveSemantics.value = undefined
  pages.value = new Map()
  keyword.value = ''
  void load()
}, { immediate: true })
watch(() => route.fullPath, () => {
  suggestionsOpen.value = false
  editor.value = undefined
  handoff.value = undefined
})
watch([workspace, scope, tab, stage, loading, mismatchedProject], () => { selecting.value = false })
watch(tab, () => { shared.value = false })
watch([scope, tab], () => {
  if (tab.value !== 'pages') {
    pageSequence++
    loadingPages.value = false
  } else if (!loadingPages.value && !pages.value.size && workspace.value?.resources.some(row => row.subjectType === 'PAGE')) {
    void loadPages()
  }
})
watch([stage, tab, canReadProject], () => { void ensureReleaseSnapshot() })

function onAccessSync(payload: { release?: ReleaseSnapshot; pendingMethods: PendingMethodChange[] }) {
  if (payload.release) liveRelease.value = payload.release
  livePendingMethods.value = payload.pendingMethods
}

function leaveFocus(event: KeyboardEvent) {
  if (event.key !== 'Escape' || !focused.value || event.defaultPrevented || event.isComposing || selecting.value) return
  if (document.querySelector('.el-overlay:not([style*="display: none"]), [role="combobox"][aria-expanded="true"]')) return
  focused.value = false
}
watch([error, mismatchedProject], () => { if (error.value || mismatchedProject.value) focused.value = false })
onMounted(() => window.addEventListener('keydown', leaveFocus))
onBeforeUnmount(() => {
  sequence++
  pageSequence++
  releaseSequence++
  window.removeEventListener('keydown', leaveFocus)
})

function select(key: string, view: ResourceTab = tab.value, nextStage: StageFilter = stage.value) {
  void router.push({
    name: 'ProjectBusinessResources',
    params: { projectCode: projectCode.value },
    query: {
      moduleKey: key || undefined,
      tab: view === 'overview' ? undefined : view,
      stage: nextStage || undefined,
      mobile: route.query.mobile === '1' ? '1' : undefined,
    },
  })
}

function setStage(next: StageFilter) {
  const target: StageFilter = stage.value === next ? '' : next
  const cleaned = withoutCapabilityOverlay({ ...route.query })
  delete cleaned.pageKey
  delete cleaned.pageId
  delete cleaned.actionKey
  delete cleaned.panel
  void router.push({
    name: 'ProjectBusinessResources',
    params: { projectCode: projectCode.value },
    query: {
      ...cleaned,
      stage: target || undefined,
    },
  })
}

function saved(data: ResourceWorkspace, createdKey?: string) {
  editor.value = undefined
  applyWorkspace(data)
  ElMessage.success('业务资源已更新')
  if (createdKey) { keyword.value = ''; select(createdKey) }
  else if (data.modules.some(item => item.moduleKey === scope.value && item.status === 'ARCHIVED')) select('', 'overview')
}
const handoffDisabled = computed(() => !workspace.value || loading.value || !!error.value || invalidScope.value || !!mismatchedProject.value)
function openHandoff(targets = rows.value, objective = '') {
  if (workspace.value && !invalidScope.value) handoff.value = { rows: targets, objective }
}
function reviewSuggestions() {
  if (loading.value || !suggestionLabel.value) return
  if (needsReadback.value) void load()
  else suggestionsOpen.value = true
}
function analyzeModules(targets: BusinessResource[]) {
  if (!targets.length || !suggestionsOpen.value) return
  handoff.value = { rows: targets, scopeLabel: '全项目 · 待分析资源',
    objective: '只读核对这些资源的业务含义与现有正式模块，逐项提出主归属、可复用的模块及依据。标明证据不足或互相冲突的项。仅提供建议，未经我确认不要创建模块、调整归属或写入平台。' }
}
const { mobile, openDesktop, linkLabel } = useDesktopProjectLink()
const inProjectSummary = computed(() => tab.value === 'overview' && !scope.value && !stage.value && !mismatchedProject.value)
function openResourceOnboarding() {
  if (!workspace.value || mismatchedProject.value || loading.value || error.value) return
  void openDesktop({ name: 'ProjectResourceOnboarding', params: { projectCode: projectCode.value } })
}
function headerAction(action: string) {
  if (action === 'onboarding') return openResourceOnboarding()
  if (action === 'handoff') {
    openHandoff(rows.value, knowledge.value ? '只读核对当前范围的业务词条、业务对象、页面数据项、返回字段与业务能力，列出数据来源、规则分歧、影响范围和证据，不写入平台。' : '')
  } else if (action === 'project' || action === 'records') {
    void openDesktop({ name: action === 'project' ? 'RegistryProjectDetail' : 'ProjectRetrofitRecords',
      params: { projectCode: projectCode.value } })
  }
}
function back() {
  if (!mobile.value) void openDesktop({ name: 'RegistryProjectDetail', params: { projectCode: projectCode.value } })
  else if (inProjectSummary.value) void router.push('/dashboard')
  else select('', 'overview', '')
}
</script>

<template>
  <main class="project-workbench-page workbench-page--list resource-workspace" :class="{ 'is-focused': focused, 'is-knowledge': knowledge }">
    <PageHeader v-if="!focused" class="resource-header" :class="{ 'is-mobile': mobile }"
      :title="mobile ? workspace?.projectName || projectCode : '业务资源管理'" domain="project" variant="entity" presentation="plain"
      action-presentation="inline" tag-placement="title" show-back
      :back-label="!mobile ? '返回项目详情' : inProjectSummary ? '返回概览' : '返回项目摘要'" @back="back">
      <template v-if="!mobile || workspace && !workspace.canManage" #tags>
        <el-tag v-if="!mobile" effect="plain">{{ workspace?.projectName || projectCode }}</el-tag>
        <el-tag v-if="workspace && !workspace.canManage" type="info" effect="plain">归属只读</el-tag>
      </template>
      <template v-if="!mobile" #meta>
        <div v-if="workspace" class="scope-summary">
          <span>当前范围 <b>{{ scopeLabel }}</b></span>
          <span v-if="stage">阶段 <b>{{ stageFilterLabels[stage] }}</b></span>
          <template v-if="!invalidScope && !error">
            <template v-if="pageCount && tab !== 'capabilities'"><span>页面 <b>{{ pageCount }}</b></span><span>动作 <b>{{ actionCount }}</b></span></template>
            <span v-if="methodCount && tab !== 'pages'">业务方法 <b>{{ methodCount }}</b></span><span v-if="apiCount && tab !== 'pages'">HTTP API <b>{{ apiCount }}</b></span>
            <span v-if="tab === 'pages' ? !pageCount : tab === 'capabilities' ? !apiCount && !methodCount : !rows.length">暂无资源</span>
          </template>
        </div>
      </template>
      <template #actions>
        <nav v-if="!mobile && workspace && !invalidScope && !mismatchedProject && !error"
          class="stage-stepper glass-surface-lens liquid-glass-host glass-workspace-adaptive" aria-label="资源开放阶段">
          <LiquidGlassLayer source="wallpaper" :bezel="8" :depth="12" />
          <div class="stage-stepper__items">
            <button type="button" class="stage-pill" :aria-pressed="!stage" @click="setStage('')">
              <span>全部</span><small class="stage-count">{{ stepperCounts.total }}</small>
            </button>
            <span class="stage-divider" aria-hidden="true" />
            <template v-for="(key, index) in stages" :key="key">
              <button type="button" class="stage-pill" :data-stage="key" :aria-pressed="stage === key" @click="setStage(key)">
                <span>{{ stageFilterLabels[key] }}</span><small class="stage-count">{{ stepperCounts[key] }}</small>
              </button>
              <el-icon v-if="index < stages.length - 1" class="stage-chevron" aria-hidden="true"><ArrowRight /></el-icon>
            </template>
          </div>
        </nav>
        <LiquidGlassDropdown v-if="mobile" trigger="click" placement="bottom-end" @command="headerAction">
          <LiquidGlassButton source="wallpaper" link :icon="MoreFilled" aria-label="项目操作" title="项目操作" />
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item v-if="workspace && !mismatchedProject" command="onboarding" :icon="MagicStick">{{ linkLabel('业务资源接入') }}</el-dropdown-item>
              <el-dropdown-item v-if="!selecting" command="handoff" :icon="MagicStick" :disabled="handoffDisabled">交给我的 AI</el-dropdown-item>
              <el-dropdown-item command="project">{{ linkLabel('项目详情') }}</el-dropdown-item>
              <el-dropdown-item command="records" :icon="Clock">{{ linkLabel('AI 改造记录') }}</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </LiquidGlassDropdown>
        <template v-else>
          <LiquidGlassButton source="wallpaper" link :icon="Clock" @click="headerAction('records')">AI 改造记录</LiquidGlassButton>
          <LiquidGlassButton v-if="!selecting" source="wallpaper" link :disabled="handoffDisabled" aria-haspopup="dialog"
            @click="headerAction('handoff')">交给我的 AI</LiquidGlassButton>
          <template v-if="workspace && !selecting && !mismatchedProject && !error">
            <LiquidGlassDropdown v-if="workspace.canManage" trigger="click" placement="bottom-end" @command="select(scope, $event)">
              <LiquidGlassButton source="wallpaper" :icon="Plus">手动接入</LiquidGlassButton>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item command="pages">页面与动作</el-dropdown-item>
                  <el-dropdown-item command="capabilities">业务方法与 HTTP API</el-dropdown-item>
                  <el-dropdown-item command="semantics">业务语义</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </LiquidGlassDropdown>
            <LiquidGlassButton source="wallpaper" type="primary" :icon="MagicStick" :disabled="loading" @click="openResourceOnboarding">
              {{ workspace.canManage ? 'AI 接入业务资源' : '查看接入进度' }}
            </LiquidGlassButton>
          </template>
        </template>
      </template>
    </PageHeader>

    <LiquidGlassNotice v-if="error" type="error" :title="error" source="wallpaper">
      <template #actions><LiquidGlassButton :loading="loading" @click="load">重新加载</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <el-skeleton v-else-if="!workspace" :rows="7" animated />
    <LiquidGlassNotice v-else-if="mismatchedProject" type="warning" title="链接中的项目编号与当前项目不符，已停止打开资源。">
      <template #actions><LiquidGlassButton @click="select('', 'capabilities', '')">查看当前项目的业务能力</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <template v-else>
      <LiquidGlassNotice v-if="current?.status === 'ARCHIVING'" type="warning" title="模块归档尚未完成，请在编辑模块中重新核对引用。" />
      <div v-if="(focused || mobile) && !invalidScope" class="stage-bar">
        <nav class="stage-stepper glass-surface-lens liquid-glass-host glass-workspace-adaptive" aria-label="资源开放阶段">
          <LiquidGlassLayer source="wallpaper" :bezel="8" :depth="12" />
          <div class="stage-stepper__items">
            <button type="button" class="stage-pill" :aria-pressed="!stage" @click="setStage('')">
              <span>全部</span><small class="stage-count">{{ stepperCounts.total }}</small>
            </button>
            <span class="stage-divider" aria-hidden="true" />
            <template v-for="(key, index) in stages" :key="key">
              <button type="button" class="stage-pill" :data-stage="key" :aria-pressed="stage === key" @click="setStage(key)">
                <span>{{ stageFilterLabels[key] }}</span><small class="stage-count">{{ stepperCounts[key] }}</small>
              </button>
              <el-icon v-if="index < stages.length - 1" class="stage-chevron" aria-hidden="true"><ArrowRight /></el-icon>
            </template>
          </div>
        </nav>
      </div>
      <div class="navigation">
        <LiquidGlassNav source="wallpaper" aria-label="业务资源视图">
          <button v-for="(icon, key) in tabs" :key="key" type="button" :aria-pressed="tab === key" @click="tab !== key && select(scope, key)">
            <el-icon><component :is="icon" /></el-icon>{{ tabLabels[key] }}<small v-if="tabStageCount(key) !== null" class="tab-stage-count">{{ tabStageCount(key) }}</small>
          </button>
        </LiquidGlassNav>
        <div class="view-actions">
          <div v-if="!(tab === 'semantics' && shared) || invalidScope" class="compact-scope" :class="{ 'is-collapsed': compact }">
            <LiquidGlassButton v-if="collapsed && !knowledge && !focused" class="expand" source="wallpaper" link :icon="Expand" aria-label="展开模块栏" @click="collapsed = false" />
            <LiquidGlassSelect :model-value="scope" source="wallpaper" filterable placeholder="全部模块" aria-label="当前业务模块"
              @update:model-value="select($event)">
              <el-option v-for="option in options" :key="option.key" :label="option.label" :value="option.key">
                {{ option.label }} · {{ stage ? `${option.hit} / ${option.count}` : option.count }}
              </el-option>
            </LiquidGlassSelect>
            <LiquidGlassButton v-if="!knowledge && workspace.canManage && current" link source="wallpaper" :icon="EditPen" aria-label="编辑模块" @click="editor = { kind: 'rename' }" />
            <LiquidGlassButton v-if="!knowledge && workspace.canManage" link source="wallpaper" :icon="Plus" aria-label="新建模块" @click="editor = { kind: 'new' }" />
            <LiquidGlassButton v-if="!knowledge && suggestionLabel" class="suggestions" link source="wallpaper" :icon="MagicStick"
              :disabled="loading" @click="reviewSuggestions">{{ suggestionLabel }}</LiquidGlassButton>
          </div>
          <AiHandoffButton v-if="tab === 'semantics' && !invalidScope && workspace.canManage" :key="scope"
            class="extract" scenario="business-semantics" :context="{ projectCode, scopeLabel }" label="提取业务语义" />
          <LiquidGlassButton class="focus-button" source="wallpaper" :icon="focused ? Close : FullScreen" :aria-pressed="focused"
            :aria-label="focused ? '退出专注' : '进入专注模式'" :title="focused ? '退出专注（Esc）' : '进入专注模式'"
            @click="focused = !focused">{{ focused ? '退出专注' : '专注' }}</LiquidGlassButton>
        </div>
      </div>

      <div class="resource-layout" :class="{ 'is-collapsed': compact }">
        <LiquidGlassCard v-if="!collapsed && !knowledge" v-show="!focused" source="wallpaper" class="rail">
          <header><h2>业务模块</h2>
            <LiquidGlassButton v-if="workspace.canManage && current" link :icon="EditPen" aria-label="编辑模块" title="编辑模块" @click="editor = { kind: 'rename' }" />
            <LiquidGlassButton link :icon="Fold" aria-label="折叠模块栏" title="折叠模块栏" @click="collapsed = true" />
          </header>
          <LiquidGlassInput v-if="modules.length" v-model="keyword" :prefix-icon="Search" placeholder="搜索模块" aria-label="搜索模块" clearable />
          <LiquidGlassButton v-if="suggestionLabel" class="suggestions" link :icon="MagicStick" :disabled="loading" title="查看整个项目的模块建议"
            @click="reviewSuggestions">{{ suggestionLabel }}</LiquidGlassButton>
          <nav aria-label="选择业务模块">
            <button v-for="option in filteredOptions" :key="option.key" type="button" :aria-pressed="scope === option.key"
              :title="option.refCount ? `主归属 ${option.count} 项，跨模块引用 ${option.refCount} 项` : undefined"
              @click="select(option.key)">
              <el-icon><Grid v-if="!option.key" /><Folder v-else /></el-icon><span>{{ option.label }}</span>
              <small v-if="stage">
                <b :class="{ 'is-pending': stage === 'pending' && option.hit > 0, 'is-open': stage === 'open' && option.hit > 0 }">{{ option.hit }}</b><i class="mod-total"> / {{ option.count }}</i>
              </small>
              <small v-else>{{ option.count }}</small>
            </button>
            <p v-if="keyword && filteredOptions.length === 2">无匹配模块</p>
          </nav>
          <LiquidGlassButton v-if="workspace.canManage" :icon="Plus" @click="editor = { kind: 'new' }">新建模块</LiquidGlassButton>
        </LiquidGlassCard>
        <section class="content" :aria-label="tabLabels[tab]">
          <LiquidGlassNotice v-if="invalidScope" source="wallpaper" type="warning" title="当前模块已不可用，请切换业务模块。">
            <template #actions><LiquidGlassButton @click="select('')">全部模块</LiquidGlassButton></template>
          </LiquidGlassNotice>
          <ResourceOverview v-else-if="tab === 'overview'" :workspace="workspace" :rows="rows" :scope="scope"
            :stage="stage" :revision="revision" :pages="pages"
            @select="select" @stage="setStage" @handoff="openHandoff([], $event)"
            @sync-access="onAccessSync" @sync-semantics="liveSemantics = $event" />
          <template v-else>
            <LiquidGlassNotice v-if="pageError && tab === 'pages'" source="wallpaper" type="warning" :title="pageError">
              <template #actions><LiquidGlassButton :loading="loadingPages" @click="loadPages">重试</LiquidGlassButton></template>
            </LiquidGlassNotice>
            <ResourceCatalog :key="catalogKey" v-model:selecting="selecting" :workspace="workspace" :tab="tab"
              :focus="focused" :stage="stage" :release="liveRelease"
              @shared="shared = $event" @clear-stage="setStage('')"
              @pending-methods="livePendingMethods = $event" @semantics="liveSemantics = $event"
              :rows="rows" :scope="scope" :scope-label="scopeLabel" :pages="pages" :loading="loading" :loading-pages="loadingPages"
              @refresh="load" @reviewed="loadPages" @assign="editor = { kind: 'assign', rows: $event }" @handoff="openHandoff($event)" />
          </template>
        </section>
      </div>
      <ModuleEditor v-if="editor" :intent="editor" :workspace="workspace" :current="current" @close="editor = undefined" @saved="saved" @refresh="load" />
      <ModuleSuggestions v-if="suggestionsOpen && suggestionLabel && workspace.moduleSuggestions" :workspace="workspace"
        :suggestions="workspace.moduleSuggestions" @close="suggestionsOpen = false" @saved="saved" @handoff="analyzeModules"
        @submitted="needsReadback = true" @refresh="load" />
      <ResourceHandoff v-if="handoff" :workspace="workspace" :scope-label="handoff.scopeLabel || scopeLabel" :rows="handoff.rows"
        :objective="handoff.objective" @close="handoff = undefined" />
    </template>
  </main>
</template>

<style scoped>
.resource-workspace { min-width: 0; container: resources / inline-size; }
.resource-workspace.is-focused .focus-button { color: var(--brand-on-surface); }
.view-actions { display: flex; min-width: 0; max-width: 100%; align-items: center; flex-wrap: wrap; margin-inline-start: auto; gap: var(--layout-control-gap); }
.resource-workspace .resource-header.is-mobile :deep(.app-page-header__leading) { align-self: center; }
.resource-workspace .resource-header.is-mobile.has-leading.has-trailing { min-height: var(--layout-page-header-action-height); grid-template-columns: auto minmax(0, 1fr) auto; align-items: center; }
.resource-header.is-mobile :deep(.app-page-header__trailing) { grid-column: 3; grid-row: 1; width: auto; }
.resource-header.is-mobile :deep(.app-page-header__title) { font-size: 16px; }
.resource-header.is-mobile :deep(.app-page-header__actions button) { width: 38px; font-size: 18px; }
.resource-header { flex: none; column-gap: var(--layout-control-gap); }
.resource-header:not(.is-mobile).has-leading.has-trailing { grid-template-columns: auto auto minmax(0, 1fr); }
.resource-header:not(.is-mobile) :deep(.app-page-header__action-dock),
.resource-header:not(.is-mobile) :deep(.app-page-header__actions) { flex: 1; width: 100%; }
.resource-header :deep(.app-page-header__actions > .stage-stepper) { margin-inline: auto; }
.resource-header :deep(.app-page-header__back) {
  width: var(--layout-page-header-title-line-height);
  height: var(--layout-page-header-title-line-height);
  border: 0;
  background: transparent;
  box-shadow: none;
  color: var(--text-on-wallpaper);
  font-size: 18px;
}
.resource-header :deep(.app-page-header__back:hover) { color: var(--brand-on-surface); }
.resource-header :deep(.app-page-header__back:focus-visible) { outline-offset: -2px; }

.stage-bar { display: flex; align-items: center; min-width: 0; }
.stage-stepper {
  display: inline-flex; position: relative; max-width: 100%; min-width: 0; padding: 4px;
  border-radius: var(--radius-pill); isolation: isolate; overflow-x: auto; scrollbar-width: none;
}
.stage-stepper::-webkit-scrollbar { display: none; }
.stage-stepper__items { position: relative; z-index: 1; display: flex; align-items: center; gap: 3px; }
.stage-divider { width: 1px; height: 18px; background: var(--border-divider); margin-inline: 4px; flex-shrink: 0; }
.stage-chevron { color: var(--text-on-wallpaper-secondary); opacity: 0.55; font-size: 12px; flex-shrink: 0; }
.stage-pill {
  display: inline-flex; align-items: center; gap: 7px; min-height: 32px; padding: 3px 13px;
  border: 1px solid transparent; border-radius: var(--radius-pill); background: transparent;
  color: var(--text-on-wallpaper-secondary); font: inherit; font-size: 13px; font-weight: 550;
  white-space: nowrap; cursor: pointer; transition: background var(--motion-duration-fast) ease, color var(--motion-duration-fast) ease;
}
.stage-pill:hover { color: var(--text-on-wallpaper); background: var(--surface-hover); }
.stage-pill[aria-pressed="true"] {
  color: var(--text-on-wallpaper); background: var(--surface-glass-inset);
  border-color: var(--border-focus); box-shadow: var(--glass-rim-double); font-weight: 700;
}
.stage-pill:focus-visible { outline: 2px solid var(--border-focus); outline-offset: -2px; }
.stage-count {
  padding: 1px 7px; border-radius: var(--radius-pill); background: var(--surface-glass-inset);
  font-size: 12px; font-weight: 700; font-variant-numeric: tabular-nums; color: var(--text-secondary);
}
.stage-pill[data-stage="pending"] .stage-count { color: var(--status-warning); }
.stage-pill[data-stage="open"] .stage-count { color: var(--brand-on-surface); }

.tab-stage-count {
  padding: 0 6px; border-radius: var(--radius-pill); background: var(--surface-hover);
  font-size: 11.5px; font-weight: 650; font-variant-numeric: tabular-nums;
}

.scope-summary, .navigation, header, .compact-scope { display: flex; align-items: center; gap: var(--layout-control-gap); }
.scope-summary { gap: 6px 0; flex-wrap: wrap; color: var(--text-on-wallpaper-secondary); font-size: 13px; overflow-wrap: anywhere; }
.scope-summary span { padding-inline: 12px; border-inline-start: 1px solid var(--border-divider); }
.scope-summary span:first-child { padding-inline-start: 0; border: none; }
.scope-summary b { color: var(--text-on-wallpaper); margin-inline-start: 4px; }
.navigation, .compact-scope { flex-wrap: wrap; }
.resource-layout { flex: 1; display: grid; grid-template-columns: clamp(196px, 15vw, 230px) minmax(0, 1fr); gap: var(--layout-page-gap); }
.resource-layout.is-collapsed { grid-template-columns: minmax(0, 1fr); }
.rail, .content { display: flex; flex-direction: column; gap: var(--layout-section-gap); min-width: 0; min-height: 0; }
.rail { padding: var(--layout-page-gap); }
.rail > :not(nav), .navigation, .compact-scope { flex-shrink: 0; }
h2 { margin: 0 auto 0 2px; font-size: 16px; }
.rail nav { flex: 1; display: grid; align-content: start; min-height: 0; overflow: auto; gap: 4px; }
.rail nav button { display: flex; align-items: center; text-align: start; gap: 10px; min-block-size: 42px; padding: 9px 10px; border: 1px solid transparent; border-radius: var(--radius-md); background: transparent; color: var(--text-secondary); font-size: 13px; cursor: pointer; overflow-wrap: anywhere; }
.rail nav button:hover { background: var(--surface-hover); }
.rail nav button[aria-pressed="true"] { background: var(--surface-glass-inset); color: var(--brand-on-surface); font-weight: 600; border-color: var(--border-focus); }
.rail small { margin-inline-start: auto; flex-shrink: 0; font-variant-numeric: tabular-nums; }
.rail small b { font-weight: 700; color: var(--text-primary); }
.rail small b.is-pending { color: var(--status-warning); }
.rail small b.is-open { color: var(--brand-on-surface); }
.rail small .mod-total { font-style: normal; color: var(--text-muted); font-weight: 400; }
.rail p { color: var(--text-muted); font-size: 13px; text-align: center; }
.compact-scope { display: none; max-width: 100%; }
.compact-scope.is-collapsed { display: flex; }
.compact-scope .liquid-glass-select { width: 156px; }
.resource-workspace .suggestions { margin: 0; color: var(--brand-on-surface); font-size: 13px; }
.rail .suggestions { justify-content: flex-start; padding-inline: 10px; }
@media (min-width: 901px) {
  /* MainLayout 已扣除面包屑高度。短窗口允许外层继续滚动，避免切掉工具栏。 */
  .resource-workspace { height: 100%; }
  .resource-layout { min-height: 360px; grid-template-rows: minmax(0, 1fr); }
}
@container resources (max-width: 1120px) {
  .resource-header:not(.is-mobile).has-leading.has-trailing { grid-template-columns: auto minmax(0, 1fr); }
  .resource-header:not(.is-mobile) :deep(.app-page-header__trailing) { grid-column: 1 / -1; justify-content: flex-start; }
  .resource-header :deep(.app-page-header__actions > .stage-stepper) { margin-inline: 0 auto; }
}
@container resources (max-width: 945px) {
  .compact-scope { display: flex; }
  .resource-layout { grid-template-columns: minmax(0, 1fr); }
  .rail, .expand { display: none; }
}
@container resources (max-width: 840px) {
  .view-actions { width: 100%; }
  .compact-scope { flex: 1; min-width: min(128px, 100%); }
  .focus-button { margin-inline-start: auto; }
  .navigation :deep(.liquid-glass-nav__items > button) { padding-inline: 12px; }
}
@container resources (max-width: 600px) {
  .compact-scope .liquid-glass-select { flex: 1; max-width: 156px; }
  .compact-scope .suggestions { flex: 1 0 100%; }
  .navigation :deep(.liquid-glass-nav) { width: 100%; border-radius: var(--radius-xl); }
  .navigation :deep(.liquid-glass-nav__items) { display: grid; grid-template-columns: repeat(5, minmax(0, 1fr)); gap: 0; }
  .navigation :deep(.liquid-glass-nav__items > button) { flex-direction: column; font-size: 12px; padding: 6px 0; gap: 4px; border-radius: var(--radius-md); }
  .scope-summary span { padding-inline: 7px; }
}
</style>
