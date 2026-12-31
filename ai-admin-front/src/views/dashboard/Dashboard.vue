<template>
  <WorkbenchPage class="dashboard-page" density="compact" full-height>
    <div ref="dashboardRoot" class="ops-dashboard glass-workspace-adaptive" :class="{ 'is-fullscreen': isFullscreen }">
      <header class="ops-topbar" :class="{ 'ops-topbar--mobile': isMobile }">
        <div v-if="!isMobile" class="ops-heading">
          <h1>智能体运营中心</h1>
          <p>平台级 AI 运营态势与业务价值总览</p>
        </div>

        <div class="ops-topbar__controls glass-surface-frost" :class="{ 'ops-topbar__controls--mobile': isMobile }">
          <span
            v-if="scopeLabel !== '全部可见项目'"
            class="ops-scope-chip"
            :aria-label="`当前数据范围：${scopeLabel}`"
            :title="`当前数据范围为${scopeLabel}`"
          >{{ scopeLabel }}</span>
          <div v-if="!overviewDenied" class="ops-range" aria-label="统计时间范围">
            <button
              type="button"
              :class="{ 'is-active': rangeDays === 1 }"
              @click="selectRange(1)"
            >近 24 小时</button>
            <button
              type="button"
              :class="{ 'is-active': rangeDays === 7 }"
              @click="selectRange(7)"
            >近 7 天</button>
            <button
              type="button"
              :class="{ 'is-active': rangeDays === 30 }"
              @click="selectRange(30)"
            >近 30 天</button>
          </div>
          <button
            type="button"
            class="ops-icon-btn"
            :class="{ 'is-loading': refreshing }"
            :disabled="refreshing"
            aria-label="刷新运营数据"
            title="刷新运营数据"
            @click="refresh()"
          ><span class="ops-icon-btn__icon" aria-hidden="true">↻</span></button>
          <template v-if="!isMobile">
            <button
              v-if="!overviewDenied && !editor.editing.value && !layoutNarrow"
              type="button"
              class="ops-icon-btn"
              aria-label="编辑布局"
              title="编辑布局"
              data-testid="edit-layout"
              @click="editor.beginEdit()"
            ><span aria-hidden="true">✎</span></button>
            <span
              v-else-if="!overviewDenied && !editor.editing.value"
              class="ops-editing-badge"
              data-testid="narrow-edit-disabled"
            >内容区小于 1000px，布局编辑不可用</span>
            <span v-else-if="!overviewDenied" class="ops-editing-badge"><i aria-hidden="true" />布局编辑中</span>
            <button
              type="button"
              class="ops-action-btn is-primary"
              data-testid="toggle-fullscreen"
              @click="toggleFullscreen"
            ><span aria-hidden="true">⇱</span> {{ isFullscreen ? '退出大屏' : '进入大屏' }}</button>
          </template>
        </div>
      </header>

      <div class="ops-content">
        <DashboardPanelState
          v-if="overviewDenied"
          class="ops-project-entry glass-surface-frost"
          tone="disabled"
          title="平台总览不可查看"
          :detail="overviewDeniedDetail"
          role="status"
        >
          <nav v-if="availableTasks.length" class="ops-project-entry__links" aria-label="可用项目任务">
            <a v-for="entry in availableTasks" :key="entry.index" :href="entry.index"
              @click.prevent="go(entry.index)">{{ entry.label }}</a>
          </nav>
          <p v-else>当前账号没有可用的项目管理或 Workflow 入口，请联系管理员核对项目授权。</p>
        </DashboardPanelState>
        <div v-if="partialDeniedWarning" class="ops-data-warning" role="status">
          <i aria-hidden="true" />
          <span>{{ partialDeniedWarning }}。其余已授权数据继续展示和刷新；受限数据仅在显式刷新或会话授权变化后重查。</span>
        </div>
        <div v-if="dataWarning" class="ops-data-warning" role="status">
          <i aria-hidden="true" />
          <span>{{ dataWarning }}</span>
        </div>

        <DashboardLayoutContainer
          v-if="!overviewDenied || visibleLayout.items.length"
          :context="widgetContext"
          :layout="visibleLayout"
          :owner-key="platformSessionUser?.userId"
          :editing="editor.editing.value"
          :can-undo="editor.canUndo.value"
          :can-redo="editor.canRedo.value"
          :save-error="editor.saveError.value"
          @narrow-change="layoutNarrow = $event"
          @begin-edit="editor.beginEdit()"
          @cancel-edit="editor.cancelEdit()"
          @save-edit="editor.saveEdit()"
          @undo="editor.undo()"
          @redo="editor.redo()"
          @tidy="editor.tidyLayout()"
          @reset-default="editor.resetToDefault()"
          @add-widget="editor.addWidgetInstance"
          @remove-widget="editor.removeWidgetInstance"
          @move-widget="editor.moveWidgetInstanceBy"
          @resize-widget="editor.resizeWidgetInstanceBy"
          @commit-rect="editor.commitWidgetRect"
          @update-config="editor.updateWidgetConfig"
          @open-agent="openAgent"
          @open-project="openProject"
          @open-projects="go('/registry/projects')"
          @open-agents="go('/agent')"
          @open-runops="go('/runops')"
          @open-attention="(target) => go(target)"
          @retry-runs="loadRuns"
          @retry-all="refresh()"
        />
      </div>
    </div>
  </WorkbenchPage>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch, type Ref } from 'vue'
import { useRouter, type RouteLocationRaw } from 'vue-router'
import { controlRequest } from '@/api/request'
import { getRunOpsOverview } from '@/api/runops'
import { getScanProjects } from '@/api/scanProject'
import { getAgentStatistics, listAgents, listWorkflows } from '@/api/workflow'
import WorkbenchPage from '@/components/common/WorkbenchPage.vue'
import { filterSidebarMenu, sidebarMenu } from '@/components/common/sidebarMenu'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { useSidebarWorkspace } from '@/composables/useSidebarWorkspace'
import type {
  DashboardAgentRankingItem,
  DashboardAttentionSignal,
  DashboardDataDomain,
  DashboardDomainState,
  DashboardDomainStatus,
  DashboardMetricCardModel,
  DashboardProjectSummaryItem,
  DashboardRangeDays,
  DashboardServiceHealthSignal,
  DashboardWidgetContext,
} from '@/types/operationsDashboard'
import type { ScanProject } from '@/types/scanProject'
import type { RunOpsOverview } from '@/types/runops'
import type { Agent, AgentStatistics } from '@/types/workflow'
import {
  buildOverviewAgentRanking,
  buildOverviewProjectSummaries,
  buildOverviewTokenDistribution,
  buildOverviewTrendBuckets,
  createEmptyRunOpsOverview,
  formatCompactNumber,
  formatRunBreakdownDetail,
  requireRunOpsOverview,
  summarizeOverviewIdentities,
  summarizeOverviewOutcomes,
  summarizeOverviewTokens,
} from './dashboardModel'
import { createDashboardLayoutLocalRepository } from './dashboardLayoutLocalRepository'
import { dashboardDomainLabels, defaultConsoleLayout } from './widgetRegistry'
import { useDashboardLayoutEditor } from './useDashboardLayoutEditor'
import DashboardLayoutContainer from './components/DashboardLayoutContainer.vue'
import DashboardPanelState from './components/DashboardPanelState.vue'

interface InternalServicesHealthResponse {
  services?: Record<string, { status?: string } | undefined>
}

const router = useRouter()
const { currentWorkspace } = useSidebarWorkspace()
const repository = createDashboardLayoutLocalRepository(
  () => platformSessionUser.value?.userId,
  // 只按内置角色的工作台分开保存；「全部功能」和「我的」沿用账号自己的布局。
  () => (currentWorkspace.value.roleCode ? currentWorkspace.value.key : undefined),
)

const projects = ref<DashboardDomainState<ScanProject[]>>({ status: 'loading', data: [] })
const agents = ref<DashboardDomainState<Agent[]>>({ status: 'loading', data: [] })
const workflows = ref<DashboardDomainState<null>>({ status: 'loading', data: null })
const agentStats = ref<DashboardDomainState<AgentStatistics | null>>({ status: 'loading', data: null })
const runs = ref<DashboardDomainState<RunOpsOverview>>({ status: 'loading', data: createEmptyRunOpsOverview(1) })
const health = ref<DashboardDomainState<DashboardServiceHealthSignal[]>>({ status: 'loading', data: [] })

const rangeDays = ref<DashboardRangeDays>(1)
const refreshing = ref(false)
const dashboardRoot = ref<HTMLElement | null>(null)
const isFullscreen = ref(false)
const layoutNarrow = ref(false)
type Domain = DashboardDataDomain
const deniedDomains = ref<Partial<Record<Domain, boolean>>>({})
const requestVersions: Record<Domain, number> = { projects: 0, agents: 0, workflows: 0, agentStats: 0, runs: 0, health: 0 }
let accessVersion = 0
const localFeedback = { errorFeedback: 'local' as const }
// Only the four necessary operational reads being denied retires the overview.
// Auxiliary project/health reads and valid empty 200s cannot deny other domains.
const overviewDenied = computed(() =>
  (['agents', 'workflows', 'agentStats', 'runs'] as const).every(domain => deniedDomains.value[domain]),
)
const deniedLabels = computed(() => (Object.keys(dashboardDomainLabels) as Domain[])
  .filter(domain => deniedDomains.value[domain]).map(domain => dashboardDomainLabels[domain]))
const partialDeniedWarning = computed(() => !overviewDenied.value && deniedLabels.value.length
  ? `部分总览数据读取受限：${deniedLabels.value.join('、')}` : '')
const projectOnly = computed(() => {
  const grants = platformSessionUser.value?.permissionGrants ?? []
  return grants.length > 0 && grants.every(grant => grant.scopeType?.trim().toUpperCase() === 'PROJECT')
})
const scopeLabel = computed(() => overviewDenied.value
  ? projectOnly.value ? '已授权项目范围' : '平台总览读取受限'
  : deniedLabels.value.length ? '部分总览数据' : '全部可见项目')
const overviewDeniedDetail = computed(() => projectOnly.value
  ? '当前账号仅具项目范围；平台总览不可查看。请进入已授权的项目任务并选择项目。已拒绝的数据不会自动重试，可显式刷新重新检查。'
  : '当前账号没有所需的平台总览读取权限。可进入下方已授权任务；如需查看总览，请联系管理员核对授权。')
// Destination selection only: labels and availability belong to the shared menu.
const availableTasks = computed(() => filterSidebarMenu(sidebarMenu, platformSessionUser.value?.permissions ?? [])
  .filter(entry => entry.kind === 'item')
  .filter(entry => ['/registry/projects', '/workflows'].includes(entry.index)))

const editor = useDashboardLayoutEditor({ repository, fallback: () => defaultConsoleLayout })
editor.initialize()
watch(() => [platformSessionUser.value?.userId, currentWorkspace.value.key], () => editor.initialize())
const visibleLayout = computed(() => overviewDenied.value ? { ...editor.layoutForRender.value, items: [] } : editor.layoutForRender.value)

function requireArray<T>(value: unknown, label: string): T[] {
  if (!Array.isArray(value)) throw new Error(`${label}响应不是数组`)
  return value as T[]
}

function requireAgentStatistics(value: unknown): AgentStatistics {
  if (!value || typeof value !== 'object') throw new Error('Agent 统计响应无效')
  const candidate = value as Partial<AgentStatistics>
  const values = [
    candidate.totalAgents,
    candidate.enabledAgents,
    candidate.workflowToolAgents,
    candidate.activeWorkflowTools,
  ]
  if (values.some((item) => typeof item !== 'number' || !Number.isFinite(item) || item < 0)) {
    throw new Error('Agent 统计响应字段无效')
  }
  return candidate as AgentStatistics
}

function requireHealthServices(body: InternalServicesHealthResponse | null | undefined): DashboardServiceHealthSignal[] {
  const source = body?.services
  if (!source || typeof source !== 'object') throw new Error('服务健康响应无效')
  const definitions = [
    ['runtime', 'Runtime'],
    ['capability', 'Capability'],
    ['knowledge', 'Knowledge'],
    ['model', 'Model'],
  ] as const
  return definitions.map(([key, name]) => {
    const status = source[key]?.status
    if (typeof status !== 'string') throw new Error(`${name} 健康状态缺失`)
    return { key, name, status: status.toUpperCase() === 'UP' ? 'online' : 'offline' } as DashboardServiceHealthSignal
  })
}

async function loadDomain<T>(domain: Domain, state: Ref<DashboardDomainState<T>>, fetchData: () => Promise<T>,
  empty: T, recheckDenied: boolean) {
  if (!recheckDenied && deniedDomains.value[domain]) return
  const access = accessVersion
  const requestVersion = ++requestVersions[domain]
  const current = () => access === accessVersion && requestVersion === requestVersions[domain]
  try {
    const data = await fetchData()
    if (!current()) return
    deniedDomains.value[domain] = false
    state.value = { status: 'ready', data }
  } catch (error) {
    if (!current()) return
    deniedDomains.value[domain] = (error as { response?: { status?: number } })?.response?.status === 403
    state.value = { status: 'error', data: empty }
  }
}

function loadProjects(recheckDenied = true) {
  return loadDomain('projects', projects, async () => {
    const { data } = await getScanProjects({}, localFeedback)
    return requireArray<ScanProject>(data, '业务系统')
  }, [], recheckDenied)
}

// Control 合并项目、独立资源和全局授权，浏览器不按项目重新拆分可见范围。
function loadAgents(recheckDenied = true) {
  return loadDomain('agents', agents, async () =>
    requireArray<Agent>((await listAgents(undefined, localFeedback)).data, 'Agent'), [], recheckDenied)
}

function loadWorkflows(recheckDenied = true) {
  return loadDomain('workflows', workflows, async () => {
    requireArray((await listWorkflows(undefined, localFeedback)).data, 'Workflow')
    return null
  }, null, recheckDenied)
}

function loadAgentStats(recheckDenied = true) {
  return loadDomain('agentStats', agentStats, async () =>
    requireAgentStatistics((await getAgentStatistics(undefined, localFeedback)).data), null, recheckDenied)
}

function loadRuns(recheckDenied = true) {
  const days = rangeDays.value
  return loadDomain('runs', runs, async () => {
    const { data } = await getRunOpsOverview({ days }, localFeedback)
    return requireRunOpsOverview(data)
  }, createEmptyRunOpsOverview(days), recheckDenied)
}

function loadHealth(recheckDenied = true) {
  return loadDomain('health', health, async () => {
    const { data } = await controlRequest.get<InternalServicesHealthResponse>('/api/internal-services/health', localFeedback)
    return requireHealthServices(data)
  }, [], recheckDenied)
}

async function refresh(recheckDenied = true) {
  if (refreshing.value) return
  const access = accessVersion
  refreshing.value = true
  await Promise.allSettled([
    loadProjects(recheckDenied),
    loadAgents(recheckDenied),
    loadWorkflows(recheckDenied),
    loadAgentStats(recheckDenied),
    loadRuns(recheckDenied),
    loadHealth(recheckDenied),
  ])
  if (access !== accessVersion) return
  refreshing.value = false
}

async function selectRange(days: DashboardRangeDays) {
  if (rangeDays.value === days) return
  rangeDays.value = days
  if (!deniedDomains.value.runs) runs.value = { status: 'loading', data: createEmptyRunOpsOverview(days) }
  await loadRuns(false)
}

function handleFullscreenChange() {
  isFullscreen.value = document.fullscreenElement === dashboardRoot.value
}

async function toggleFullscreen() {
  try {
    if (document.fullscreenElement) {
      await document.exitFullscreen()
    } else if (dashboardRoot.value?.requestFullscreen) {
      await dashboardRoot.value.requestFullscreen()
    }
  } catch {
    // 浏览器策略拒绝时保持当前页面状态，不伪装为已经进入大屏。
  }
}

onMounted(() => {
  void refresh()
  document.addEventListener('fullscreenchange', handleFullscreenChange)
})

onBeforeUnmount(() => {
  accessVersion++
  document.removeEventListener('fullscreenchange', handleFullscreenChange)
})

watch(() => JSON.stringify([platformSessionId.value, platformSessionUser.value]), () => {
  // A previous actor/scope response cannot restore data or denial after a session change.
  accessVersion++
  deniedDomains.value = {}
  projects.value = { status: 'loading', data: [] }
  agents.value = { status: 'loading', data: [] }
  workflows.value = { status: 'loading', data: null }
  agentStats.value = { status: 'loading', data: null }
  runs.value = { status: 'loading', data: createEmptyRunOpsOverview(rangeDays.value) }
  health.value = { status: 'loading', data: [] }
  refreshing.value = false
  if (platformSessionId.value) void refresh()
})

const rangeLabel = computed(() => (rangeDays.value === 1 ? '近 24 小时' : rangeDays.value === 7 ? '近 7 天' : '近 30 天'))
const runOutcome = computed(() => summarizeOverviewOutcomes(runs.value.data))
const identitySummary = computed(() => summarizeOverviewIdentities(runs.value.data))
const tokenSummary = computed(() => summarizeOverviewTokens(runs.value.data))
const trendBuckets = computed(() => buildOverviewTrendBuckets(runs.value.data, rangeDays.value))
const agentRanking = computed(() =>
  buildOverviewAgentRanking(runs.value.data, agents.value.data, projects.value.data, 10),
)
const allProjectSummaries = computed(() =>
  buildOverviewProjectSummaries(
    projects.value.data,
    agents.value.data,
    runs.value.data,
    rangeDays.value,
    Number.MAX_SAFE_INTEGER,
  ),
)
const projectSummaries = computed(() => allProjectSummaries.value.slice(0, 6))
const tokenDistribution = computed(() =>
  buildOverviewTokenDistribution(allProjectSummaries.value, runs.value.data.recordedTokens),
)

function combineStatus(...states: DashboardDomainStatus[]): DashboardDomainStatus {
  if (states.includes('error')) return 'error'
  if (states.includes('loading')) return 'loading'
  return 'ready'
}

const projectStatus = computed(() =>
  combineStatus(projects.value.status, agents.value.status, runs.value.status),
)

const activeConfigCount = computed(() =>
  agents.value.data.filter((agent) => agent.activeConfigVersionId != null).length,
)

function percentage(part: number, total: number) {
  return total > 0 ? Math.round((part / total) * 1000) / 10 : null
}

const metricCards = computed<DashboardMetricCardModel[]>(() => {
  const stats = agentStats.value.data
  const outcomes = runOutcome.value
  const identities = identitySummary.value
  const tokens = tokenSummary.value
  return [
    {
      key: 'agent-inventory',
      label: 'Agent 总数',
      value: stats ? formatCompactNumber(stats.totalAgents) : '—',
      detail: stats
        ? `${stats.enabledAgents} 个已启用${agents.value.status === 'ready' ? ` · ${activeConfigCount.value} 个有发布配置` : ''}`
        : '等待 Agent 统计',
      status: agentStats.value.status,
      tone: 'blue',
      icon: 'agent',
      progress: stats && agents.value.status === 'ready'
        ? percentage(activeConfigCount.value, stats.totalAgents)
        : null,
    },
    {
      key: 'enabled-agents',
      label: '已启用 Agent',
      value: stats ? formatCompactNumber(stats.enabledAgents) : '—',
      detail: '当前处于启用状态的智能体配置',
      status: agentStats.value.status,
      tone: 'green',
      icon: 'enabled',
      progress: stats ? percentage(stats.enabledAgents, stats.totalAgents) : null,
    },
    {
      key: 'business-runs',
      label: '运行次数',
      value: formatCompactNumber(runs.value.data.totalRuns),
      detail: formatRunBreakdownDetail(rangeLabel.value, runs.value.data),
      status: runs.value.status,
      tone: 'cyan',
      icon: 'runs',
      series: trendBuckets.value.map((bucket) => bucket.runs),
    },
    {
      key: 'active-runtime-users',
      label: '使用人数',
      value: identities.identifiedRuns ? formatCompactNumber(identities.distinctUsers) : '—',
      detail: identities.coverage == null
        ? '暂无运行记录'
        : `${rangeLabel.value}去重人数 · 可识别率 ${identities.coverage.toFixed(1)}%`,
      status: runs.value.status,
      tone: 'violet',
      icon: 'users',
      series: trendBuckets.value.map((bucket) => bucket.users),
    },
    {
      key: 'recorded-tokens',
      label: '已记录 Token',
      value: tokens.recordedRuns ? formatCompactNumber(tokens.total) : '—',
      detail: tokens.coverage == null
        ? '暂无运行记录'
        : `非零记录 ${formatCompactNumber(tokens.recordedRuns)}/${formatCompactNumber(tokens.totalRuns)} 条`,
      status: runs.value.status,
      tone: 'orange',
      icon: 'tokens',
      series: trendBuckets.value.map((bucket) => bucket.tokens),
    },
    {
      key: 'technical-completion-rate',
      label: '运行完成率',
      value: outcomes.technicalCompletionRate == null ? '—' : `${outcomes.technicalCompletionRate.toFixed(1)}%`,
      detail: `${formatCompactNumber(outcomes.completed)}/${formatCompactNumber(outcomes.terminal)} 次已结束运行的状态为完成，不代表业务成功率`,
      status: runs.value.status,
      tone: 'green',
      icon: 'success',
      progress: outcomes.technicalCompletionRate,
    },
  ]
})

const attentionItems = computed<DashboardAttentionSignal[]>(() => {
  const outcome = runOutcome.value
  const activeSuspended = runs.value.data.activeSuspendedRuns
  const guardDenied = runs.value.data.guardDeniedCount
  return [
    {
      key: 'failed',
      label: '失败运行',
      value: outcome.failed,
      detail: `${rangeLabel.value}执行失败`,
      tone: outcome.failed ? 'risk' : 'ok',
      to: { path: '/runops', query: { status: 'FAILED', days: String(rangeDays.value) } },
    },
    {
      key: 'timed-out',
      label: '超时运行',
      value: outcome.timedOut,
      detail: `${rangeLabel.value}执行超时`,
      tone: outcome.timedOut ? 'risk' : 'ok',
      to: { path: '/runops', query: { status: 'TIMED_OUT', days: String(rangeDays.value) } },
    },
    {
      key: 'suspended',
      label: '等待交互 / 审批',
      value: activeSuspended,
      detail: '当前待处理的人工确认',
      tone: activeSuspended ? 'warning' : 'ok',
      to: { path: '/runops', query: { status: 'SUSPENDED', days: '90' } },
    },
    {
      key: 'guard',
      label: '安全护栏拦截',
      value: guardDenied,
      detail: `${rangeLabel.value}累计拦截次数`,
      tone: guardDenied ? 'warning' : 'ok',
      to: { path: '/runops', query: { days: String(rangeDays.value) } },
    },
  ]
})
const attentionHasSignals = computed(() => attentionItems.value.some((item) => item.value > 0))

const widgetContext = computed<DashboardWidgetContext>(() => ({
  deniedDomains: deniedDomains.value,
  metrics: Object.fromEntries(metricCards.value.map((metric) => [`kpi.${metric.key}`, metric])),
  runsStatus: runs.value.status,
  totalRuns: runs.value.data.totalRuns,
  distinctUsers: identitySummary.value.identifiedRuns ? identitySummary.value.distinctUsers : null,
  agentRanking: agentRanking.value,
  projectStatus: projectStatus.value,
  projectSummaries: projectSummaries.value,
  tokenDistributionStatus:
    runs.value.status === 'ready' && projects.value.status === 'error' ? 'error' : runs.value.status,
  tokenDistribution: tokenDistribution.value,
  attentionItems: attentionItems.value,
  attentionHasSignals: attentionHasSignals.value,
  trendBuckets: trendBuckets.value,
  rangeLabel: rangeLabel.value,
  health: health.value,
}))

const failedDomains = computed(() => {
  const domains = [
    [projects.value.status, '业务系统', 'projects'],
    [agents.value.status, 'Agent 列表', 'agents'],
    [agentStats.value.status, 'Agent 统计', 'agentStats'],
    [workflows.value.status, 'Workflow', 'workflows'],
    [runs.value.status, '运行数据', 'runs'],
    [health.value.status, '服务健康', 'health'],
  ] as const
  return domains.filter(([status, , domain]) => status === 'error' && !deniedDomains.value[domain]).map(([, label]) => label)
})

const dataWarning = computed(() => {
  const warnings: string[] = []
  if (failedDomains.value.length) warnings.push(`部分数据暂不可用：${failedDomains.value.join('、')}`)
  return warnings.join('；')
})

import { isMobileShellForced, isMobileUserAgent, useMobileShell } from '@/utils/mobileShell'

const isMobile = useMobileShell()

function go(target: RouteLocationRaw) {
  void router.push(target)
}

function openAgent(agent: DashboardAgentRankingItem) {
  if (isMobileUserAgent() || isMobileShellForced()) {
    go({ path: '/runops', query: { agentId: agent.agentId || agent.key, days: String(rangeDays.value) } })
    return
  }
  if (agent.agentId) {
    go(`/agent/${encodeURIComponent(agent.agentId)}/edit`)
    return
  }
  go({ path: '/runops', query: { agentId: agent.key, days: String(rangeDays.value) } })
}

function openProject(project: DashboardProjectSummaryItem) {
  if (isMobileUserAgent() || isMobileShellForced()) {
    go({ path: '/runops', query: { projectCode: project.projectCode, days: String(rangeDays.value) } })
    return
  }
  if (project.projectCode) {
    go(`/registry/projects/${encodeURIComponent(project.projectCode)}`)
    return
  }
  go({ path: '/runops', query: { projectCode: project.projectCode, days: String(rangeDays.value) } })
}
</script>

<style lang="scss" src="./dashboardOperations.scss"></style>
