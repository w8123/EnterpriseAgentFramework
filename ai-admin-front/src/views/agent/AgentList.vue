<template>
  <LiquidGlassPage class="agent-page">
    <CollapsibleHeaderRegion :collapsed="isAgentHeaderCollapsed">
      <PageHeader
        variant="overview"
        presentation="plain"
        action-presentation="inline"
        domain="agent"
        title="Agent 管理"
        description="配置 Agent 的职责、可调用 Workflow 和发布版本。"
        :collapsed="isAgentHeaderCollapsed"
      >
        <template #tags>
          <el-tag :type="scopeCanLoadData ? 'info' : 'warning'" effect="light">
            {{ agentScopeTagLabel }}
          </el-tag>
          <el-tag v-if="hasLoadedAgentList" type="success" effect="light">
            当前 {{ agentStatistics.totalAgents }} 个
          </el-tag>
        </template>
        <template #actions>
          <LiquidGlassViewToggle v-model="viewMode" source="wallpaper" />
          <LiquidGlassButton source="wallpaper" v-if="canOpenRunOps" :icon="Connection" @click="router.push('/runops')">运行中心</LiquidGlassButton>
          <ResourceAccessButton resource-type="AGENT" />
          <AiHandoffButton v-if="canCreateAgent" scenario="agent-config" />
          <LiquidGlassButton source="wallpaper" v-if="canCreateAgent" type="primary" :icon="Plus" @click="handleCreate">
            新建智能体
          </LiquidGlassButton>
        </template>
      </PageHeader>

      <template v-if="hasLoadedAgentList" #summary>
        <MetricStrip class="glass-workspace-adaptive" :items="metricItems" density="compact" aria-label="智能体指标概览" />
        <div v-if="statisticsError" class="agent-statistics-warning glass-workspace-adaptive" role="status" aria-live="polite">
          当前范围的 Agent 列表已加载，统计暂时不可用；可以稍后重试。
        </div>
      </template>
    </CollapsibleHeaderRegion>

    <LiquidGlassTable
      v-if="scopeCanLoadData"
      v-model:current-page="currentPage"
      v-model:page-size="pageSize"
      class="agent-shell workbench-list-surface"
      :loading="loading"
      :empty="!hasLoadedAgentList || filteredAgents.length === 0"
      empty-description="暂无符合条件的智能体"
      :total="filteredAgents.length"
      :page-sizes="[10, 20, 50]"
      :body-layout="viewMode === 'card' ? 'cards' : 'table'"
      :show-pagination="hasLoadedAgentList"
      show-empty-pagination
      pagination-label="Agent 分页"
    >
      <template #toolbar>
        <LiquidGlassFilterBar
          density="compact"
          :loading="loading"
          @query="handleQuery"
          @reset="resetFilters"
        >
          <PageProjectScopeSelect class="filter-control is-project-scope" all-label="全部可见" />
          <ApplicationFilter v-if="pageProjectScope.resolution.value?.kind === 'all'" v-model="applicationFilter" class="filter-control is-narrow" />
          <LiquidGlassInput
            v-model="filterKeyword"
            :prefix-icon="Search"
            placeholder="搜索名称、标识或 ID"
            clearable
            class="filter-control is-keyword"
          />
          <LiquidGlassSelect v-if="mountedSystems.length && pageProjectScope.resolution.value?.kind === 'all'"
            v-model="filterSystem" placeholder="已挂载系统" aria-label="已挂载系统" clearable filterable class="filter-control is-narrow">
            <el-option v-for="system in mountedSystems" :key="system.key" :value="system.key" :label="system.label" />
          </LiquidGlassSelect>
          <LiquidGlassSelect v-model="filterEnabled" placeholder="启用状态" clearable class="filter-control is-narrow">
            <el-option label="已启用" :value="true" />
            <el-option label="已停用" :value="false" />
          </LiquidGlassSelect>
        </LiquidGlassFilterBar>
      </template>

      <div v-if="viewMode === 'card'" class="agent-card-grid">
        <article
          v-for="agent in pagedAgents"
          :key="agent.id"
          class="agent-card glass-surface-frost"
          @click="handleEdit(agent.id)"
        >
          <div class="agent-card-top">
            <div class="agent-avatar">
              <el-icon><Cpu /></el-icon>
            </div>
            <div class="agent-title-area">
              <h3>{{ agent.name }}</h3>
              <span>{{ agent.keySlug || agent.id }}</span>
            </div>
            <el-switch
              :model-value="agent.enabled !== false"
              size="small"
              :disabled="!canToggleAgent(agent)"
              @change="(val: boolean) => handleToggle(agent, val)"
              @click.stop
            />
          </div>

          <p class="agent-card-description">{{ agent.description || '尚未填写智能体用途说明。' }}</p>

          <small v-if="mountLabel(agent)">{{ mountLabel(agent) }}</small>
          <div class="agent-card-meta">
            <el-tag v-if="agent.definitionAuthority === 'SDK'" size="small" effect="plain">代码定义</el-tag>
            <el-tag size="small" effect="plain">
              {{ agentProjectCode(agent) || (independent(agent) ? '独立应用' : '项目未确认') }}
            </el-tag>
            <el-tag size="small" effect="plain">{{ independent(agent) ? '按授权' : visibilityLabel(agent.visibility) }}</el-tag>
            <el-tag size="small" :type="agent.enabled !== false ? 'success' : 'info'" effect="plain">
              {{ agent.enabled !== false ? '启用' : '停用' }}
            </el-tag>
            <el-tag size="small" :type="configStatusType(agent.configStatus)" effect="plain">
              {{ configStatusLabel(agent) }}
            </el-tag>
            <el-tag size="small" effect="plain">{{ agent.workflowToolCount || 0 }} 个 Workflow</el-tag>
            <el-tag
              v-if="agent.staleWorkflowToolCount"
              size="small"
              type="warning"
              effect="light"
              class="workflow-update-tag"
              :title="staleWorkflowTitle(agent)"
            >
              有 Workflow 新版本
            </el-tag>
          </div>

          <div class="agent-card-footer" @click.stop>
            <ResourceAccessButton v-if="granted(agent, 'MANAGE')" resource-type="AGENT" :id="agent.id" :name="agent.name" />
            <AutomationLinks v-if="!independent(agent)" type="AGENT" :target-id="agent.id" :project-code="agentProjectCode(agent)"
              :version-id="agent.enabled !== false ? agent.activeConfigVersionId : null" />
            <el-button
              v-for="action in visibleAgentActions(agent)"
              :key="action.id"
              link
              :type="action.buttonType"
              size="small"
              @click="handleAgentAction(agent, action.id)"
            >
              {{ action.label }}
            </el-button>
          </div>
        </article>
      </div>

      <div v-else ref="agentTableShellRef" class="agent-table-shell">
        <el-table
          ref="agentTableRef"
          :data="pagedAgents"
          class="agent-table"
          row-key="id"
          :max-height="agentTableMaxHeight"
        >
          <el-table-column prop="name" label="名称" min-width="220" fixed="left">
            <template #default="{ row }">
              <button
                type="button"
                class="agent-name-cell"
                @click="handleEdit(row.id)"
              >
                <span class="agent-name-avatar">{{ agentInitial(row.name) }}</span>
                <span class="agent-name-copy">
                  <strong>{{ row.name }} <el-tag v-if="row.definitionAuthority === 'SDK'" size="small" effect="plain">代码定义</el-tag></strong>
                  <small>{{ row.description || row.keySlug }}</small>
                  <small v-if="mountLabel(row)" :title="mountLabel(row)">{{ mountLabel(row) }}</small>
                </span>
              </button>
            </template>
          </el-table-column>
          <el-table-column prop="keySlug" label="标识" min-width="170" show-overflow-tooltip />
          <el-table-column label="项目" width="126" show-overflow-tooltip>
            <template #default="{ row }">
              {{ agentProjectCode(row) || (independent(row) ? '独立应用' : '项目未确认') }}
            </template>
          </el-table-column>
          <el-table-column label="可见性" width="92">
            <template #default="{ row }">{{ independent(row) ? '按授权' : visibilityLabel(row.visibility) }}</template>
          </el-table-column>
          <el-table-column label="当前配置" min-width="158">
            <template #default="{ row }">
              <el-tag size="small" :type="configStatusType(row.configStatus)" effect="light">
                {{ configStatusLabel(row) }}
              </el-tag>
              <small class="config-tool-count">{{ row.workflowToolCount || 0 }} 个可调用 Workflow</small>
              <el-tag
                v-if="row.staleWorkflowToolCount"
                size="small"
                type="warning"
                effect="light"
                class="workflow-update-tag"
                :title="staleWorkflowTitle(row)"
              >
                有 Workflow 新版本
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="enabled" label="状态" width="86" align="center">
            <template #default="{ row }">
              <el-switch
                :model-value="row.enabled !== false"
                size="small"
                :disabled="!canToggleAgent(row)"
                @change="(val: boolean) => handleToggle(row, val)"
              />
            </template>
          </el-table-column>
          <el-table-column prop="updatedAt" label="更新时间" width="170">
            <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="310" fixed="right">
            <template #default="{ row }">
              <div class="row-actions" @click.stop>
                <ResourceAccessButton v-if="granted(row, 'MANAGE')" resource-type="AGENT" :id="row.id" :name="row.name" />
                <AutomationLinks v-if="!independent(row)" type="AGENT" :target-id="row.id" :project-code="agentProjectCode(row)"
                  :version-id="row.enabled !== false ? row.activeConfigVersionId : null" />
                <el-button
                  v-for="action in visibleAgentActions(row)"
                  :key="action.id"
                  link
                  :type="action.buttonType"
                  size="small"
                  @click.stop="handleAgentAction(row, action.id)"
                >
                  {{ action.label }}
                </el-button>
              </div>
            </template>
          </el-table-column>

          <template #empty><span /></template>
        </el-table>
      </div>

      <template #empty>
        <div v-if="listError" class="agent-list-error" role="alert" aria-live="assertive">
          <h3>智能体列表加载失败</h3>
          <p>当前范围的 Agent 数据未能加载，原范围保持不变。</p>
          <el-button type="primary" :loading="loading" @click="handleQuery">重试</el-button>
        </div>

        <div v-else-if="agentListStatus !== 'success'" class="agent-list-loading-state" role="status" aria-live="polite">
          <h3>正在加载当前范围</h3>
          <p>Agent 列表结果返回后，这里会显示真实数量和数据。</p>
        </div>

        <div v-else-if="agents.length === 0" class="agent-empty-guide">
          <div class="agent-empty-guide__visual">
            <img
              :src="agentSupervisorOnboardingIllustration"
              alt="Supervisor Agent 协调 Workflow、工具与知识检索的引导插画"
              width="1024"
              height="1024"
              decoding="async"
            />
          </div>

          <div class="agent-empty-guide__content">
            <h3>创建第一个 Agent</h3>
            <p>写好工作要求，再按需添加 Workflow 和知识库。</p>
            <el-button v-if="canCreateAgent" type="primary" :icon="Plus" @click="handleCreate">
              新建智能体
            </el-button>
          </div>
        </div>

        <el-empty v-else description="暂无符合条件的智能体">
          <el-button v-if="canCreateAgent" type="primary" :icon="Plus" @click="handleCreate">
            新建智能体
          </el-button>
        </el-empty>
      </template>

    </LiquidGlassTable>

    <section
      v-else
      class="agent-scope-panel glass-surface-panel glass-workspace-adaptive"
      :aria-label="agentScopeLabel"
    >
      <ProjectScopeState
        :title="scopeStateTitle"
        :message="scopeFeedbackMessage"
        :status="scopeStatus"
        :can-retry="scopeCanRetry"
        :retrying="scopeRetrying"
        :retry-label="scopeRecoveryLabel"
        @retry="retryScope"
      />
    </section>
  </LiquidGlassPage>
</template>

<script setup lang="ts">
import ResourceAccessButton from '@/components/common/ResourceAccessButton.vue'
import ApplicationFilter from '@/components/common/ApplicationFilter.vue'
import { canCreateIndependent, granted, independent, matchesApplicationFilter } from '@/auth/independentResources'
import AutomationLinks from '@/views/automation/AutomationLinks.vue'
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import { formatDateTime } from '@/utils/dateTime'
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox, type TableInstance } from 'element-plus'
import { Connection, Cpu, Plus, Search } from '@element-plus/icons-vue'
import type { Agent, AgentStatistics } from '@/types/workflow'
import {
  deleteAgent,
  getAgentStatistics,
  listAgents,
  updateAgent,
} from '@/api/workflow'
import { LiquidGlassButton, LiquidGlassFilterBar, LiquidGlassInput, LiquidGlassSelect, LiquidGlassTable, LiquidGlassViewToggle, LiquidGlassPage } from '@/components/common/liquid-glass'
import { usePageProjectScope } from '@/composables/usePageProjectScope'
import { agentListActions, type AgentListActionId } from '@/utils/agentActions'
import CollapsibleHeaderRegion from '@/components/common/CollapsibleHeaderRegion.vue'
import MetricStrip from '@/components/common/MetricStrip.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import PageProjectScopeSelect from '@/components/common/PageProjectScopeSelect.vue'
import ProjectScopeState from '@/components/common/ProjectScopeState.vue'
import type { MetricStripItem } from '@/components/common/glassWorkbench'
import { useCollapsiblePageHeader } from '@/composables/useCollapsiblePageHeader'
import agentSupervisorOnboardingIllustration from '@/assets/illustrations/agent-supervisor-onboarding.webp'
import {
  hasPlatformGlobalPermissionGrant,
  hasPlatformResourcePermission,
  PLATFORM_PERMISSION_AGENT_DEBUG,
  PLATFORM_PERMISSION_AGENT_DELETE,
  PLATFORM_PERMISSION_AGENT_EVALUATE,
  PLATFORM_PERMISSION_AGENT_WRITE,
  PLATFORM_PERMISSION_RUNOPS_READ,
} from '@/auth/platformAccess'
import { platformSessionUser } from '@/auth/platformSession'

const router = useRouter()
const pageProjectScope = usePageProjectScope({ required: true })
const applicationFilter = ref('')
watch(pageProjectScope.requestKey, () => { applicationFilter.value = '' })
const scopeCanLoadData = pageProjectScope.canLoadData
const scopeStatus = pageProjectScope.status
const scopeFeedbackMessage = pageProjectScope.feedbackMessage
const scopeRecoveryLabel = pageProjectScope.recoveryLabel
const scopeRetrying = ref(false)
const agentScopeLabel = computed(() => (
  pageProjectScope.canLoadData.value && pageProjectScope.resolution.value?.kind === 'all'
    ? '全部 Agent'
    : pageProjectScope.currentScopeLabel.value
))
const agentScopeTagLabel = computed(() => (
  scopeCanLoadData.value ? `范围：${agentScopeLabel.value}` : '范围未确认'
))
const scopeStateTitle = computed(() => (
  scopeStatus.value === 'pending' ? '正在确认项目范围' : '需要确认项目范围'
))
const scopeCanRetry = computed(() => (
  (pageProjectScope.recoveryAction.value === 'retry-catalog'
    || pageProjectScope.recoveryAction.value === 'retry-normalization')
    && !pageProjectScope.isCatalogLoading.value
))

function canUseAgentPermission(permission: string, projectCode?: string | null) {
  return hasPlatformResourcePermission(
    platformSessionUser.value?.permissionGrants,
    permission,
    'PROJECT',
    null,
    projectCode,
  )
}

function agentProjectCode(agent: Agent) {
  return agent.projectCode || projectCodeById(agent.projectId)
}

function canDeleteAgent(agent: Agent) {
  return agent.definitionAuthority !== 'SDK' && (independent(agent) ? granted(agent, 'DELETE')
    : canUseAgentPermission(PLATFORM_PERMISSION_AGENT_DELETE, agentProjectCode(agent)))
}

function canWriteAgent(agent: Agent) {
  return agent.definitionAuthority !== 'SDK' && canToggleAgent(agent)
}

function canToggleAgent(agent: Agent) {
  return independent(agent) ? granted(agent, 'WRITE') : canUseAgentPermission(PLATFORM_PERMISSION_AGENT_WRITE, agentProjectCode(agent))
}

function visibleAgentActions(agent: Agent) {
  const projectCode = agentProjectCode(agent)
  return agentListActions().filter((action) => {
    if (action.id === 'delete') return canDeleteAgent(agent)
    if (action.id === 'edit') {
      return canWriteAgent(agent)
    }
    if (action.id === 'debug') {
      return independent(agent) ? granted(agent, 'DEBUG') : canUseAgentPermission(PLATFORM_PERMISSION_AGENT_DEBUG, projectCode)
    }
    if (independent(agent)) return false
    if (action.id === 'eval') {
      return canUseAgentPermission(PLATFORM_PERMISSION_AGENT_EVALUATE, projectCode)
    }
    return canUseAgentPermission(PLATFORM_PERMISSION_RUNOPS_READ, projectCode)
  })
}

type AgentDataStatus = 'idle' | 'loading' | 'success' | 'error'

const agents = ref<Agent[]>([])
const statistics = ref<AgentStatistics | null>(null)
const agentListStatus = ref<AgentDataStatus>('idle')
const agentStatisticsStatus = ref<AgentDataStatus>('idle')
const loading = computed(() => agentListStatus.value === 'loading')
const listError = computed(() => agentListStatus.value === 'error')
const statisticsError = computed(() => agentStatisticsStatus.value === 'error')
const route = useRoute()
const agentQuery = route?.query?.agent
const filterKeyword = ref(typeof agentQuery === 'string' ? agentQuery : '')
watch(() => route?.query?.agent, (nextAgent) => {
  if (typeof nextAgent === 'string' && nextAgent !== filterKeyword.value) {
    filterKeyword.value = nextAgent
    currentPage.value = 1
  }
})
const filterEnabled = ref<boolean | ''>('')
const viewMode = ref<'table' | 'card'>('table')
const currentPage = ref(1)
const pageSize = ref(10)
const agentTableRef = ref<TableInstance>()
const agentTableShellRef = ref<HTMLElement | null>(null)
/** 限制表格主体高度，搜索栏/表头固定，仅表体滚动。 */
const agentTableMaxHeight = ref(480)

const canCreateAgent = computed(() => (
  scopeCanLoadData.value
  && (
    pageProjectScope.resolution.value?.kind === 'all'
      ? canCreateIndependent(platformSessionUser.value, PLATFORM_PERMISSION_AGENT_WRITE)
        || pageProjectScope.readableProjects.value.some((project) => (
          canUseAgentPermission(PLATFORM_PERMISSION_AGENT_WRITE, project.projectCode)
        ))
      : pageProjectScope.resolution.value?.kind === 'project'
        && canUseAgentPermission(
          PLATFORM_PERMISSION_AGENT_WRITE,
          pageProjectScope.resolution.value.project.projectCode,
        )
  )
))
const canOpenRunOps = computed(() => (
  hasPlatformGlobalPermissionGrant(
    platformSessionUser.value?.permissionGrants,
    PLATFORM_PERMISSION_RUNOPS_READ,
  )
  || pageProjectScope.readableProjects.value.some((project) => (
    canUseAgentPermission(PLATFORM_PERMISSION_RUNOPS_READ, project.projectCode)
  ))
))

let layoutRaf = 0
let layoutFreezeUntil = 0
let layoutFreezeTimer = 0
let tableShellObserver: ResizeObserver | null = null

function scheduleAgentListLayout() {
  if (typeof window === 'undefined') return
  const remaining = layoutFreezeUntil - performance.now()
  if (remaining > 0) {
    window.clearTimeout(layoutFreezeTimer)
    layoutFreezeTimer = window.setTimeout(() => {
      scheduleAgentListLayout()
    }, remaining + 16)
    return
  }
  if (layoutRaf) return
  layoutRaf = requestAnimationFrame(() => {
    layoutRaf = 0
    updateAgentTableMaxHeight()
    agentTableRef.value?.doLayout()
  })
}

function freezeAgentListLayout(ms = 300) {
  layoutFreezeUntil = performance.now() + ms
}

const {
  collapsed: isAgentHeaderCollapsed,
  refreshScrollTargets: refreshAgentHeaderScrollTargets,
} = useCollapsiblePageHeader({
  rootSelector: '.agent-page',
  scrollSelectors: [
    '.agent-table .el-scrollbar__wrap',
    '.agent-table .el-table__body-wrapper',
  ],
  onLayoutChange: scheduleAgentListLayout,
})

function updateAgentTableMaxHeight() {
  if (typeof window === 'undefined') return
  if (viewMode.value !== 'table') return

  let nextHeight = 0
  const shellEl = agentTableShellRef.value
  if (shellEl && shellEl.clientHeight >= 260) {
    nextHeight = Math.floor(shellEl.clientHeight)
  } else {
    const root = document.querySelector('.agent-page')
    const tableEl = root?.querySelector('.agent-table') as HTMLElement | undefined
    const paginationEl = root?.querySelector('.data-table-shell__pagination') as HTMLElement | undefined
    if (!tableEl) {
      nextHeight = Math.max(280, window.innerHeight - 420)
    } else {
      const tableTop = tableEl.getBoundingClientRect().top
      const viewportPad = 16
      const paginationGap = 12
      const paginationVisible = Boolean(paginationEl && paginationEl.offsetParent !== null)
      const paginationHeight = paginationVisible
        ? paginationEl!.getBoundingClientRect().height
        : 0
      let bottomLimit = window.innerHeight - viewportPad
      if (paginationVisible) {
        const paginationTop = paginationEl!.getBoundingClientRect().top
        if (paginationTop > tableTop && paginationTop < window.innerHeight) {
          bottomLimit = Math.min(bottomLimit, paginationTop - paginationGap)
        } else {
          bottomLimit -= paginationHeight + paginationGap
        }
      }
      nextHeight = Math.floor(bottomLimit - tableTop)
    }
  }

  nextHeight = Math.max(260, nextHeight)
  if (Math.abs(nextHeight - agentTableMaxHeight.value) < 2) return
  agentTableMaxHeight.value = nextHeight
}

function bindAgentTableShellObserver() {
  tableShellObserver?.disconnect()
  tableShellObserver = null
  if (typeof ResizeObserver === 'undefined') return
  const shellEl = agentTableShellRef.value
  if (!shellEl) return
  tableShellObserver = new ResizeObserver(() => {
    scheduleAgentListLayout()
  })
  tableShellObserver.observe(shellEl)
}

const filterSystem = ref('')
function systemsOf(agent: Agent) {
  return (independent(agent) ? agent.mountedSystems ?? [] : []).map(row => ({
    key: row.projectId + ':' + row.projectCode, label: row.projectCode + ' · #' + row.projectId,
  }))
}
function mountLabel(agent: Agent) {
  const labels = systemsOf(agent).map(item => item.label)
  if (!labels.length) return ''
  const status = agent.configStatus === 'DRAFT' ? '草稿' : agent.configStatus === 'ACTIVE' ? '发布版' : '当前版本'
  return status + '挂载 · ' + labels.join('、')
}
const mountedSystems = computed(() => Array.from(new Map(agents.value.flatMap(systemsOf).map(row => [row.key, row])).values()))
watch(mountedSystems, rows => {
  if (!rows.some(row => row.key === filterSystem.value)) filterSystem.value = ''
})

const filteredAgents = computed(() => {
  const keyword = filterKeyword.value.trim().toLowerCase()
  return agents.value.filter((agent) => {
    if (!matchesApplicationFilter(agent, applicationFilter.value)) return false
    if (filterSystem.value && !systemsOf(agent).some(item => item.key === filterSystem.value)) return false
    if (filterEnabled.value !== '' && (agent.enabled !== false) !== filterEnabled.value) return false
    if (!keyword) return true
    const haystack = [agent.name, agent.keySlug, agent.id, agent.description]
      .filter(Boolean)
      .join(' ')
      .toLowerCase()
    return haystack.includes(keyword)
  })
})

const pagedAgents = computed(() => {
  const start = (currentPage.value - 1) * pageSize.value
  return filteredAgents.value.slice(start, start + pageSize.value)
})

const fallbackStatistics = computed<AgentStatistics>(() => {
  const enabledAgents = agents.value.filter((agent) => agent.enabled !== false).length
  return {
    totalAgents: agents.value.length,
    enabledAgents,
    workflowToolAgents: 0,
    activeWorkflowTools: 0,
  }
})

const agentStatistics = computed(() => statistics.value ?? fallbackStatistics.value)
const scopeLabel = computed(() => agentScopeLabel.value)
const hasLoadedAgentList = computed(() => (
  scopeCanLoadData.value && agentListStatus.value === 'success'
))

const metricItems = computed<MetricStripItem[]>(() => {
  const stats = agentStatistics.value
  const disabled = Math.max(0, stats.totalAgents - stats.enabledAgents)
  const withoutTools = Math.max(0, stats.totalAgents - stats.workflowToolAgents)
  const hasWorkflowToolStatistics = statistics.value !== null
  return [
    {
      key: 'agent-total',
      label: '智能体总数',
      value: stats.totalAgents,
      hint: scopeLabel.value,
      iconKey: 'agent-total',
      tone: 'brand',
    },
    {
      key: 'agent-enabled',
      label: '已启用',
      value: stats.enabledAgents,
      hint: disabled ? `${disabled} 个已停用` : '全部处于启用状态',
      iconKey: 'agent-enabled',
      tone: 'success',
    },
    {
      key: 'agent-workflow-tools',
      label: '已配置 Workflow 工具',
      value: hasWorkflowToolStatistics ? `${stats.workflowToolAgents} / ${stats.totalAgents}` : '—',
      hint: hasWorkflowToolStatistics
        ? (stats.activeWorkflowTools
            ? `${stats.activeWorkflowTools} 个已发布工具`
            : `${withoutTools} 个 Agent 未配置工具`)
        : '统计服务待加载',
      iconKey: 'agent-workflow-tools',
      tone: hasWorkflowToolStatistics ? (withoutTools ? 'warning' : 'success') : 'neutral',
    },
  ]
})

function visibilityLabel(visibility?: string | null) {
  if (visibility === 'PRIVATE') return '私有'
  if (visibility === 'PUBLIC') return '公开'
  return '项目'
}

function configStatusType(status?: string | null) {
  if (status === 'ACTIVE') return 'success'
  if (status === 'DRAFT') return 'warning'
  return 'info'
}

function staleWorkflowTitle(agent: Agent) {
  return `${agent.staleWorkflowToolCount} 个 Workflow 已发布新版本，线上配置仍在使用旧版本；重新发布 Agent 后生效`
}

function configStatusLabel(agent: Agent) {
  if (!agent.configStatus || agent.configStatus === 'NONE') return '未配置'
  const version = agent.displayConfigVersionNo ? ` v${agent.displayConfigVersionNo}` : ''
  const statusLabels: Record<string, string> = {
    ACTIVE: '已激活',
    DRAFT: '草稿',
    ARCHIVED: '已归档',
  }
  return `${statusLabels[agent.configStatus] || agent.configStatus}${version}`
}

function agentInitial(name?: string | null) {
  return name?.trim().slice(0, 1).toUpperCase() || 'A'
}

function projectCodeById(projectId?: number | null) {
  if (projectId == null) return null
  return pageProjectScope.readableProjects.value.find((project) => project.id === projectId)?.projectCode || null
}

let dataRequestGeneration = 0

function isCurrentDataRequest(generation: number, requestKey: string) {
  return generation === dataRequestGeneration
    && pageProjectScope.canLoadData.value
    && pageProjectScope.requestKey.value === requestKey
}

function invalidateAgentData() {
  dataRequestGeneration += 1
  agents.value = []
  statistics.value = null
  agentListStatus.value = 'idle'
  agentStatisticsStatus.value = 'idle'
  currentPage.value = 1
}

async function fetchData() {
  if (!pageProjectScope.canLoadData.value) return
  const generation = ++dataRequestGeneration
  const requestKey = pageProjectScope.requestKey.value
  const params = pageProjectScope.requestParams.value
  agents.value = []
  statistics.value = null
  agentListStatus.value = 'loading'
  agentStatisticsStatus.value = 'loading'
  currentPage.value = 1

  const listRequest = Promise.resolve()
    .then(() => listAgents(params))
    .then((result) => {
      if (!isCurrentDataRequest(generation, requestKey)) return
      if (!Array.isArray(result.data)) {
        agents.value = []
        agentListStatus.value = 'error'
        return
      }
      agents.value = result.data
      agentListStatus.value = 'success'
    })
    .catch(() => {
      if (!isCurrentDataRequest(generation, requestKey)) return
      agents.value = []
      agentListStatus.value = 'error'
    })

  const statisticsRequest = Promise.resolve()
    .then(() => getAgentStatistics(params))
    .then((result) => {
      if (!isCurrentDataRequest(generation, requestKey)) return
      statistics.value = result.data
      agentStatisticsStatus.value = 'success'
    })
    .catch(() => {
      if (!isCurrentDataRequest(generation, requestKey)) return
      statistics.value = null
      agentStatisticsStatus.value = 'error'
    })

  await Promise.all([listRequest, statisticsRequest])
  if (!isCurrentDataRequest(generation, requestKey)) return
  await nextTick()
  refreshAgentHeaderScrollTargets()
  scheduleAgentListLayout()
}

watch(
  () => [filteredAgents.value.length, currentPage.value, pageSize.value] as const,
  async () => {
    await nextTick()
    scheduleAgentListLayout()
  },
)

function handleQuery() {
  if (!pageProjectScope.canLoadData.value) return
  currentPage.value = 1
  void fetchData()
}

function resetFilters() {
  applicationFilter.value = ''
  filterKeyword.value = ''
  filterSystem.value = ''
  filterEnabled.value = ''
  currentPage.value = 1
  if (pageProjectScope.canLoadData.value) void fetchData()
}

function handleCreate() {
  if (!canCreateAgent.value) return
  const scopeQuery = pageProjectScope.scopeQuery.value
  if (!scopeQuery) return
  router.push({
    path: '/agent/new/edit',
    query: scopeQuery,
  })
}

/** 有写权限时进入编辑；只读角色进入同一页面查看配置。 */
function handleEdit(id: string) {
  router.push(`/agent/${id}/edit`)
}

function handleAgentAction(agent: Agent, actionId: AgentListActionId) {
  if (!visibleAgentActions(agent).some((action) => action.id === actionId)) return
  if (actionId === 'edit') return handleEdit(agent.id)
  if (actionId === 'debug') return router.push(`/agent/${agent.id}/debug`)
  if (actionId === 'eval') return router.push(`/runops/evals/${agent.id}`)
  if (actionId === 'runops') return router.push({ path: '/runops', query: { agentId: agent.id } })
  return handleDelete(agent.id)
}

async function handleToggle(agent: Agent, enabled: boolean) {
  if (!pageProjectScope.canLoadData.value || !canToggleAgent(agent)) return
  const generation = dataRequestGeneration
  const requestKey = pageProjectScope.requestKey.value
  try {
    await updateAgent(agent.id, { enabled })
    if (!isCurrentDataRequest(generation, requestKey)) return
    agent.enabled = enabled
    ElMessage.success(enabled ? '已启用' : '已停用')
    await fetchData()
  } catch {
    if (isCurrentDataRequest(generation, requestKey)) ElMessage.error('操作失败')
  }
}

async function handleDelete(id: string) {
  const agent = agents.value.find((item) => item.id === id)
  if (!agent || !pageProjectScope.canLoadData.value || !canDeleteAgent(agent)) return
  const generation = dataRequestGeneration
  const requestKey = pageProjectScope.requestKey.value
  try {
    await ElMessageBox.confirm('确认删除该 Agent？', '删除 Agent', { type: 'warning' })
    if (!isCurrentDataRequest(generation, requestKey)) return
    await deleteAgent(id)
    if (!isCurrentDataRequest(generation, requestKey)) return
    ElMessage.success('删除成功')
    void fetchData()
  } catch (error) {
    if (isCurrentDataRequest(generation, requestKey) && error !== 'cancel' && error !== 'close') {
      ElMessage.error('删除失败')
    }
  }
}

async function retryScope() {
  if (!scopeCanRetry.value || scopeRetrying.value) return
  scopeRetrying.value = true
  try {
    await pageProjectScope.retryScope()
  } finally {
    scopeRetrying.value = false
  }
}

onMounted(() => {
  window.addEventListener('resize', scheduleAgentListLayout)
})

onUnmounted(() => {
  dataRequestGeneration += 1
  window.removeEventListener('resize', scheduleAgentListLayout)
  tableShellObserver?.disconnect()
  tableShellObserver = null
  if (layoutRaf) cancelAnimationFrame(layoutRaf)
  window.clearTimeout(layoutFreezeTimer)
})

watch(
  agentTableShellRef,
  () => {
    bindAgentTableShellObserver()
    scheduleAgentListLayout()
  },
  { flush: 'post', immediate: true },
)

watch(
  () => [pageProjectScope.requestKey.value, pageProjectScope.canLoadData.value, pageProjectScope.isActive.value] as const,
  () => {
    invalidateAgentData()
    if (pageProjectScope.canLoadData.value) void fetchData()
  },
  { immediate: true },
)

watch([filterKeyword, filterSystem, filterEnabled, applicationFilter, pageSize], () => {
  currentPage.value = 1
})

watch(viewMode, async () => {
  await nextTick()
  bindAgentTableShellObserver()
  refreshAgentHeaderScrollTargets()
  scheduleAgentListLayout()
})

watch(isAgentHeaderCollapsed, () => {
  // Freeze table relayout while header/summary CSS transitions run; mid-animation
  // doLayout was canceling the transition and causing visible flicker.
  freezeAgentListLayout()
})
</script>

<style scoped lang="scss">
.agent-statistics-warning {
  margin-top: 10px;
  padding: 8px 12px;
  border: 1px solid color-mix(in srgb, var(--el-color-warning) 24%, var(--border-divider));
  border-radius: 9px;
  color: var(--status-warning);
  background: color-mix(in srgb, var(--el-color-warning) 7%, transparent);
  font-size: 12px;
}

.agent-shell :deep(.data-table-shell__empty) {
  padding: var(--layout-panel-padding);
}

.agent-scope-panel {
  display: grid;
  min-width: 0;
  min-height: 260px;
  flex: 1 1 auto;
  place-items: center;
  padding: clamp(24px, 4vw, 48px);
  border-radius: var(--radius-lg);
}

.agent-list-error,
.agent-list-loading-state {
  display: grid;
  width: min(620px, 100%);
  min-height: 210px;
  place-items: center;
  align-content: center;
  gap: 8px;
  margin: 0 auto;
  padding: 26px;
  border: 1px dashed var(--border-readable);
  border-radius: var(--radius-lg);
  text-align: center;
  background: color-mix(in srgb, var(--surface-solid-panel) 84%, transparent);

  h3,
  p {
    margin: 0;
  }

  h3 {
    color: var(--text-primary);
    font-size: 17px;
  }

  p {
    max-width: 520px;
    color: var(--text-muted);
    font-size: 13px;
    line-height: 1.6;
  }
}

.agent-list-error {
  border-color: color-mix(in srgb, var(--el-color-danger) 28%, var(--border-readable));

  h3,
  p {
    color: var(--el-color-danger);
  }
}

.agent-list-loading-state {
  min-height: 160px;

  h3 {
    color: var(--text-primary);
  }
}

.agent-shell.is-empty :deep(.data-table-shell__empty) {
  min-height: 0;
  flex: 1 1 auto;
  overflow: hidden;
}

.agent-empty-guide {
  display: grid;
  width: min(980px, 100%);
  min-height: clamp(280px, 32vh, 340px);
  grid-template-columns: minmax(200px, clamp(220px, 26vh, 280px)) minmax(0, 1fr);
  align-items: center;
  gap: clamp(28px, 4vw, 52px);
  margin: 0 auto;
  padding: clamp(22px, 3vh, 36px);
  overflow: hidden;
  border: 1px dashed var(--border-readable);
  border-radius: var(--radius-lg);
  background:
    linear-gradient(
      135deg,
      color-mix(in srgb, var(--brand-primary) 6%, var(--surface-solid-panel)),
      color-mix(in srgb, var(--surface-solid-control) 82%, transparent)
    );
}

.agent-empty-guide__visual {
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-lg);
  background: var(--surface-solid-panel);
  box-shadow: var(--shadow-card), var(--inner-highlight);
}

.agent-empty-guide__visual img {
  display: block;
  width: 100%;
  height: auto;
  aspect-ratio: 1;
  border-radius: inherit;
  object-fit: cover;
}

.agent-empty-guide__content {
  display: flex;
  min-width: 0;
  flex-direction: column;
  align-items: flex-start;
}

.agent-empty-guide__content h3,
.agent-empty-guide__content p {
  margin: 0;
}

.agent-empty-guide__content h3 {
  color: var(--text-primary);
  font-size: 1.25rem;
  line-height: 1.35;
}

.agent-empty-guide__content > p {
  margin-top: 10px;
  color: var(--text-muted);
  font-size: 0.85rem;
  line-height: 1.55;
}

.agent-empty-guide__content > .el-button {
  min-width: 118px;
  height: 40px;
  margin-top: 20px;
  border-radius: 10px;
  font-weight: 700;
}

.agent-table-shell {
  display: flex;
  min-height: 0;
  flex: 1;
  flex-direction: column;
  overflow: hidden;
}

.agent-table { width: 100%; }

.agent-name-cell {
  display: flex;
  width: 100%;
  align-items: center;
  gap: 10px;
  padding: 0;
  border: 0;
  color: inherit;
  background: transparent;
  text-align: left;
  cursor: pointer;
}

.agent-name-avatar {
  display: inline-grid;
  width: 32px;
  height: 32px;
  place-items: center;
  flex: 0 0 32px;
  border: 1px solid rgb(var(--brand-primary-rgb) / 0.28);
  border-radius: 9px;
  color: var(--brand-on-surface);
  background: linear-gradient(
    90deg,
    var(--surface-solid-control) 0%,
    rgb(var(--brand-selected-rgb) / 0.82) 100%
  );
  box-shadow: 0 8px 16px -12px rgb(var(--brand-primary-rgb) / 0.22);
  font-weight: 700;
  transition:
    border-color var(--motion-duration-fast) ease,
    box-shadow var(--motion-duration-fast) ease,
    transform var(--motion-duration-fast) ease;
}

.agent-name-cell:hover .agent-name-avatar {
  color: var(--brand-primary);
  border-color: rgb(var(--brand-primary-rgb) / 0.42);
  box-shadow:
    var(--inner-highlight),
    0 10px 18px -14px rgb(var(--brand-primary-rgb) / 0.46);
  transform: translateY(-1px);
}

.agent-name-copy {
  display: grid;
  min-width: 0;
  gap: 2px;

  strong,
  small {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  strong {
    color: var(--text-primary);
    font-weight: 650;
  }

  small {
    color: var(--text-muted);
    font-size: 12px;
  }
}

.row-actions,
.agent-card-footer,
.agent-card-top,
.agent-card-meta {
  display: flex;
  align-items: center;
}

.row-actions {
  gap: 2px;
}

.config-tool-count {
  display: block;
  margin-top: 4px;
  color: var(--text-muted);
  font-size: 11px;
}

.config-tool-count + .workflow-update-tag {
  margin-top: 4px;
}

.agent-card-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(100%, 320px), 1fr));
  gap: var(--section-gap);
}

.agent-card {
  display: flex;
  min-height: 188px;
  flex-direction: column;
  padding: var(--panel-padding);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-lg);
  cursor: pointer;
  transition:
    border-color var(--motion-duration-fast) ease,
    box-shadow var(--motion-duration-fast) ease,
    transform var(--motion-duration-fast) ease;

  &:hover {
    border-color: var(--brand-primary);
    box-shadow: var(--shadow-overlay);
    transform: translateY(-1px);
  }
}

.agent-card-top {
  gap: 12px;
}

.agent-avatar {
  display: grid;
  width: 44px;
  height: 44px;
  place-items: center;
  flex-shrink: 0;
  border: 1px solid var(--border-subtle);
  border-radius: 12px;
  color: var(--brand-on-surface);
  background: var(--surface-glass-selected);
  box-shadow: var(--inner-highlight);
}

.agent-title-area {
  min-width: 0;
  flex: 1;

  h3,
  span {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  h3 {
    margin: 0;
    color: var(--text-primary);
    font-size: 16px;
  }

  span {
    display: block;
    margin-top: 4px;
    color: var(--text-muted);
    font-size: 12px;
  }
}

.agent-card-description {
  display: -webkit-box;
  min-height: 40px;
  margin: 14px 0 0;
  overflow: hidden;
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.55;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
}

.agent-card-meta {
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 12px;
}

.agent-card-footer {
  justify-content: flex-end;
  gap: 8px;
  margin-top: auto;
  padding-top: 12px;
  border-top: 1px solid var(--border-divider);
}

@media (max-width: 1080px) {
  .agent-empty-guide {
    grid-template-columns: minmax(190px, 220px) minmax(0, 1fr);
  }
}

@media (max-width: 760px) {
  .agent-shell :deep(.data-table-shell__empty) {
    padding: var(--layout-panel-padding);
  }

  .agent-empty-guide {
    grid-template-columns: 1fr;
    justify-items: center;
    padding: 22px;
    text-align: center;
  }

  .agent-empty-guide__visual {
    width: min(220px, 100%);
  }

  .agent-empty-guide__content {
    align-items: center;
  }

}
</style>
