<template>
  <LiquidGlassPage class="workflow-list-page project-workbench-page">
    <CollapsibleHeaderRegion :collapsed="isWorkflowHeaderCollapsed">
      <PageHeader
        variant="overview"
        presentation="plain"
        action-presentation="inline"
        domain="workflow"
        :title="pageTitle"
        :description="pageDescription"
        :collapsed="isWorkflowHeaderCollapsed"
      >
        <template #actions>
          <ResourceAccessButton resource-type="WORKFLOW" />
          <LiquidGlassButton source="wallpaper" v-if="projectScoped" @click="backToProject">返回项目</LiquidGlassButton>
          <AiHandoffButton
            v-if="scopeCanLoadData"
            scenario="workflow-draft"
            :context="{ projectCode: pageProjectScope.resolution.value?.kind === 'project' ? pageProjectScope.resolution.value.project.projectCode : '' }"
          />
          <LiquidGlassButton source="wallpaper"
            v-if="scopeCanLoadData && canCreateWorkflowInCurrentScope"
            :icon="Upload"
            @click="importInputRef?.click()"
          >
            导入
          </LiquidGlassButton>
          <PluginPicker v-if="scopeCanLoadData && canCreateWorkflowInCurrentScope"
            :scope="pageProjectScope.requestKey.value" :kinds="['workflow', 'mcp', 'tool']" @select="importWorkflowFile" />
          <input
            ref="importInputRef"
            class="workflow-import-input"
            type="file"
            accept=".json,.yml,.yaml,application/json"
            aria-label="导入工作流文件（ReachAI、Dify DSL 或 n8n）"
            @change="handleImportFile"
          />
          <LiquidGlassButton source="wallpaper"
            v-if="scopeCanLoadData && canCreateWorkflowInCurrentScope"
            type="primary"
            :icon="Plus"
            @click="openCreateDialog()"
          >
            新建 Workflow
          </LiquidGlassButton>
        </template>
      </PageHeader>

      <template #summary>
        <MetricStrip v-if="workflowListStatus === 'success'" class="glass-workspace-adaptive" :items="metricItems" density="compact" aria-label="Workflow 指标概览" />
      </template>
    </CollapsibleHeaderRegion>

    <section
      v-if="!scopeCanLoadData"
      class="workflow-scope-panel glass-surface-panel glass-workspace-adaptive"
      :aria-label="workflowScopeLabel"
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

    <LiquidGlassTable
      v-else
      v-model:current-page="currentPage"
      v-model:page-size="pageSize"
      class="workflow-card workbench-list-surface"
      :loading="loading"
      :total="filteredWorkflows.length"
      :page-sizes="[5, 10, 20, 50]"
      :show-pagination="workflowListStatus === 'success'"
      pagination-label="Workflow 分页"
    >
      <template #toolbar>
        <LiquidGlassFilterBar :loading="loading" :show-reset="false" @query="searchWorkflows">
          <PageProjectScopeSelect class="filter-control is-project-scope" all-label="全部可见" />
          <ApplicationFilter v-if="pageProjectScope.resolution.value?.kind === 'all'" v-model="applicationFilter" class="filter-control is-narrow" />
          <LiquidGlassInput
            v-model="keyword"
            class="search-input"
            clearable
            placeholder="搜索 Workflow 名称、Key、描述、项目"
          />
          <LiquidGlassSelect v-model="filters.workflowKind" clearable placeholder="Workflow 形态">
            <el-option
              v-for="item in WORKFLOW_KIND_SELECT_OPTIONS"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </LiquidGlassSelect>
          <LiquidGlassSelect v-model="filters.status" clearable placeholder="发布状态">
            <el-option
              v-for="item in WORKFLOW_STATUS_SELECT_OPTIONS"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </LiquidGlassSelect>
        </LiquidGlassFilterBar>
      </template>

      <div v-if="workflowListStatus === 'error'" class="workflow-list-error" role="alert" aria-live="polite">
        <h3>Workflow 列表加载失败</h3>
        <p>{{ workflowErrorMessage }}</p>
        <el-button type="primary" :loading="loading" @click="loadWorkflows">重试</el-button>
      </div>

      <div v-else ref="workflowTableShellRef" class="workflow-table-shell">
        <el-table
          :data="pagedWorkflows"
          row-key="id"
          class="workflow-table"
          :max-height="workflowTableMaxHeight"
          @row-click="openWorkflow"
        >
          <el-table-column label="Workflow 名称" min-width="260">
            <template #default="{ row }">
              <button type="button" class="workflow-name-cell workflow-name-cell-btn" @click.stop="openWorkflow(row)">
                <div class="workflow-avatar" :class="workflowAvatarClass(effectiveWorkflowKind(row))">
                  {{ workflowInitial(row.name) }}
                </div>
                <div>
                  <strong>{{ row.name }}</strong>
                  <span>{{ row.keySlug }}</span>
                </div>
              </button>
            </template>
          </el-table-column>
          <el-table-column label="描述" min-width="220" show-overflow-tooltip>
            <template #default="{ row }">
              <span class="muted">{{ row.description || '暂无说明' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="项目" min-width="120">
            <template #default="{ row }">
              <span class="muted">{{ row.projectCode || (independent(row) ? '独立应用' : '项目未确认') }}</span>
            </template>
          </el-table-column>
          <el-table-column label="业务形态" width="130">
            <template #default="{ row }">
              <el-tag :type="workflowKindTagType(effectiveWorkflowKind(row))" effect="light">
                {{ formatWorkflowKindLabel(effectiveWorkflowKind(row)) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="112">
            <template #default="{ row }">
              <span class="status-pill" :class="workflowStatusClass(row.status)">
                <i />
                {{ formatWorkflowStatusLabel(row.status) }}
              </span>
            </template>
          </el-table-column>
          <el-table-column label="定义 / 来源" width="180">
            <template #default="{ row }">
              <span class="muted">
                {{ formatWorkflowDefinitionAuthorityLabel(row.definitionAuthority) }}
                · {{ formatWorkflowCreationChannelLabel(row.creationChannel) }}
              </span>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="238" fixed="right">
            <template #default="{ row }">
              <div class="row-actions" @click.stop>
                <ResourceAccessButton v-if="granted(row, 'MANAGE')" resource-type="WORKFLOW" :id="row.id" :name="row.name" />
                <AutomationLinks v-if="!independent(row)" type="WORKFLOW" :target-id="row.id" :project-code="row.projectCode"
                  :version-id="row.status === 'ACTIVE' ? row.activeVersion?.id : null" />
                <el-button
                  link
                  type="primary"
                  size="small"
                  @click.stop="openWorkflow(row)"
                >
                  {{ canWriteWorkflow(row) ? '编排' : '查看' }}
                </el-button>
                <el-button
                  link
                  type="primary"
                  size="small"
                  v-if="!independent(row)"
                  @click.stop="openExternalApi(row)"
                >
                  API
                </el-button>
                <el-button
                  v-if="canDeleteWorkflow(row)"
                  link
                  type="danger"
                  size="small"
                  :loading="deletingWorkflowId === row.id"
                  :disabled="Boolean(deletingWorkflowId && deletingWorkflowId !== row.id)"
                  @click.stop="handleDeleteWorkflow(row)"
                >
                  删除
                </el-button>
              </div>
            </template>
          </el-table-column>

          <template #empty>
            <div v-if="workflowListStatus === 'success'" class="workflow-table-empty-state">
              <div class="empty-main">
                <div class="empty-illustration" aria-hidden="true">
                  <img class="empty-illustration-img" src="/智能化.svg" alt="" />
                </div>
                <div class="empty-body">
                  <div class="empty-copy">
                    <h3>还没有匹配的 Workflow</h3>
                    <p>可以调整名称、类型或状态筛选，也可以新建一个可执行图资产。</p>
                  </div>
                  <div class="empty-actions">
                    <el-button
                      v-if="canCreateWorkflowInCurrentScope"
                      type="primary"
                      :icon="Plus"
                      @click="openCreateDialog()"
                    >
                      新建 Workflow
                    </el-button>
                    <el-button @click="resetFilters">重置筛选</el-button>
                  </div>
                </div>
              </div>
            </div>
          </template>
        </el-table>
      </div>
    </LiquidGlassTable>

    <WorkflowCreateDialog
      v-model:visible="createDialogVisible"
      :creating="creating"
      :create-catalog-retrying="createCatalogRetrying"
      :create-form="createForm"
      :imported-file="importedFile"
      :import-report="importReport"
      :selected-template="selectedTemplate"
      :import-dependency-lines="importDependencyLines"
      :can-create-independent-workflow="canCreateIndependentWorkflow"
      :create-project-options="createProjectOptions"
      :create-project-select-disabled="createProjectSelectDisabled"
      :create-project-placeholder="createProjectPlaceholder"
      :create-project-hint="createProjectHint"
      :create-catalog-retry-available="createCatalogRetryAvailable"
      :create-submit-disabled="createSubmitDisabled"
      @select-template="selectTemplate"
      @fill-key-slug="fillKeySlugFromName"
      @select-project="handleCreateProjectSelection"
      @retry-catalog="retryCreateCatalog"
      @submit="submitCreateWorkflow"
    />

    <WorkflowStudioExternalApiDrawer
      v-if="externalApiTarget"
      v-model:open="externalApiDrawerOpen"
      :workflow-id="externalApiTarget.id"
      :workflow-name="externalApiTarget.name || ''"
      :can-manage="externalApiCanManage"
    />
  </LiquidGlassPage>
</template>

<script setup lang="ts">
import ResourceAccessButton from '@/components/common/ResourceAccessButton.vue'
import ApplicationFilter from '@/components/common/ApplicationFilter.vue'
import { canCreateIndependent, granted, independent, matchesApplicationFilter } from '@/auth/independentResources'
import AutomationLinks from '@/views/automation/AutomationLinks.vue'
import PluginPicker from '@/views/plugins/PluginPicker.vue'
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import { computed, nextTick, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus, Upload } from '@element-plus/icons-vue'
import CollapsibleHeaderRegion from '@/components/common/CollapsibleHeaderRegion.vue'
import MetricStrip from '@/components/common/MetricStrip.vue'
import { LiquidGlassButton, LiquidGlassFilterBar, LiquidGlassInput, LiquidGlassSelect, LiquidGlassTable, LiquidGlassPage } from '@/components/common/liquid-glass'
import PageHeader from '@/components/common/PageHeader.vue'
import PageProjectScopeSelect from '@/components/common/PageProjectScopeSelect.vue'
import ProjectScopeState from '@/components/common/ProjectScopeState.vue'
import { deleteWorkflow, listWorkflows } from '@/api/workflow'
import type { WorkflowWorkingCopy } from '@/types/workflow'
import { useCollapsiblePageHeader } from '@/composables/useCollapsiblePageHeader'
import { usePageProjectScope } from '@/composables/usePageProjectScope'
import {
  WORKFLOW_STATUS_SELECT_OPTIONS,
  WORKFLOW_KIND_SELECT_OPTIONS,
  formatWorkflowCreationChannelLabel,
  formatWorkflowKindLabel,
  formatWorkflowDefinitionAuthorityLabel,
  formatWorkflowStatusLabel,
} from '@/utils/workflowLabels'
import {
  hasPlatformResourcePermission,
  PLATFORM_PERMISSION_WORKFLOW_PUBLISH,
  PLATFORM_PERMISSION_WORKFLOW_DELETE,
  PLATFORM_PERMISSION_WORKFLOW_WRITE,
} from '@/auth/platformAccess'
import WorkflowCreateDialog from '@/views/workflow/components/WorkflowCreateDialog.vue'
import WorkflowStudioExternalApiDrawer from '@/views/workflow/studio-overlays/WorkflowStudioExternalApiDrawer.vue'
import { useWorkflowCreateDialog } from '@/views/workflow/composables/useWorkflowCreateDialog'
import {
  effectiveWorkflowKind,
  extractWorkflowErrorMessage,
  useWorkflowListPresentation,
  workflowAvatarClass,
  workflowInitial,
  workflowKindTagType,
  workflowStatusClass,
} from '@/views/workflow/composables/useWorkflowListPresentation'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'

type WorkflowListStatus = 'idle' | 'loading' | 'success' | 'error'
type WorkflowListParams = {
  projectId?: number
  projectCode?: string
  workflowKind?: string
  status?: string
}

const router = useRouter()
const pageProjectScope = usePageProjectScope({ required: true })
const applicationFilter = ref('')
watch(pageProjectScope.requestKey, () => { applicationFilter.value = '' })
const scopeCanLoadData = pageProjectScope.canLoadData
const scopeStatus = pageProjectScope.status
const scopeFeedbackMessage = pageProjectScope.feedbackMessage
const scopeRecoveryLabel = pageProjectScope.recoveryLabel
const scopeRetrying = ref(false)

const scopeStateTitle = computed(() => (
  scopeStatus.value === 'pending' ? '正在确认项目范围' : '需要确认项目范围'
))
const scopeCanRetry = computed(() => (
  (pageProjectScope.recoveryAction.value === 'retry-catalog'
    || pageProjectScope.recoveryAction.value === 'retry-normalization')
    && !pageProjectScope.isCatalogLoading.value
))

function canUseWorkflowPermission(permission: string, projectCode?: string | null) {
  return hasPlatformResourcePermission(
    platformSessionUser.value?.permissionGrants,
    permission,
    'PROJECT',
    null,
    projectCode,
  )
}

const canCreateIndependentWorkflow = computed(() => canCreateIndependent(platformSessionUser.value, PLATFORM_PERMISSION_WORKFLOW_WRITE))

const canCreateWorkflowInCurrentScope = computed(() => {
  if (!scopeCanLoadData.value) return false
  const resolution = pageProjectScope.resolution.value
  if (resolution?.kind === 'all') {
    return canCreateIndependentWorkflow.value
      || pageProjectScope.readableProjects.value.some((project) => (
        Boolean(project.projectCode?.trim())
        && canUseWorkflowPermission(PLATFORM_PERMISSION_WORKFLOW_WRITE, project.projectCode)
      ))
  }
  return resolution?.kind === 'project'
    && Boolean(resolution.project.projectCode)
    && canUseWorkflowPermission(PLATFORM_PERMISSION_WORKFLOW_WRITE, resolution.project.projectCode)
})

function canWriteWorkflow(row: WorkflowWorkingCopy) {
  return independent(row) ? granted(row, 'WRITE') : canUseWorkflowPermission(PLATFORM_PERMISSION_WORKFLOW_WRITE, row.projectCode)
}

function canDeleteWorkflow(row: WorkflowWorkingCopy) {
  return row.deletable === true && (independent(row) ? granted(row, 'DELETE')
    : canUseWorkflowPermission(PLATFORM_PERMISSION_WORKFLOW_DELETE, row.projectCode))
}

function canPublishWorkflow(row: WorkflowWorkingCopy) {
  return canUseWorkflowPermission(PLATFORM_PERMISSION_WORKFLOW_PUBLISH, row.projectCode)
}

const externalApiDrawerOpen = ref(false)
const externalApiTarget = ref<WorkflowWorkingCopy | null>(null)
const externalApiCanManage = computed(() => (
  externalApiTarget.value ? canPublishWorkflow(externalApiTarget.value) : false
))

function openExternalApi(row: WorkflowWorkingCopy) {
  externalApiTarget.value = row
  externalApiDrawerOpen.value = true
}

const workflowListStatus = ref<WorkflowListStatus>('idle')
const loading = computed(() => workflowListStatus.value === 'loading')
const workflowErrorMessage = ref('')
const deletingWorkflowId = ref('')
const workflows = ref<WorkflowWorkingCopy[]>([])
const keyword = ref('')
const appliedKeyword = ref('')
const currentPage = ref(1)
const pageSize = ref(10)
const workflowTableMaxHeight = ref(480)
const workflowTableShellRef = ref<HTMLElement | null>(null)
const filters = reactive({
  workflowKind: '',
  status: '',
})
const appliedFilters = reactive({
  workflowKind: '',
  status: '',
})

let tableHeightRaf = 0
let tableShellObserver: ResizeObserver | null = null
let workflowDataGeneration = 0
let isUnmounted = false

const {
  creating,
  createDialogVisible,
  createCatalogRetrying,
  createForm,
  importInputRef,
  importedFile,
  importReport,
  selectedTemplate,
  importDependencyLines,
  createProjectOptions,
  createProjectSelectDisabled,
  createProjectPlaceholder,
  createProjectHint,
  createCatalogRetryAvailable,
  createSubmitDisabled,
  selectTemplate,
  handleImportFile,
  importWorkflowFile,
  handleCreateProjectSelection,
  retryCreateCatalog,
  openCreateDialog,
  fillKeySlugFromName,
  submitCreateWorkflow,
} = useWorkflowCreateDialog({
  router,
  pageProjectScope,
  canCreateIndependentWorkflow,
  canCreateWorkflowInCurrentScope,
  canUseWorkflowPermission,
  isUnmounted: () => isUnmounted,
})

const { filteredWorkflows, metricItems } = useWorkflowListPresentation(computed(() =>
  workflows.value.filter(row => matchesApplicationFilter(row, applicationFilter.value))), appliedKeyword)
watch(applicationFilter, () => { currentPage.value = 1 })

const projectScoped = computed(() => (
  scopeCanLoadData.value && pageProjectScope.resolution.value?.kind === 'project'
))
const workflowScopeLabel = computed(() => {
  if (!scopeCanLoadData.value) return '范围未确认'
  const resolution = pageProjectScope.resolution.value
  if (resolution?.kind === 'all') return '全部 Workflow'
  if (resolution?.kind === 'project') return resolution.project.name
  return '范围未确认'
})
const pageTitle = computed(() => (
  projectScoped.value ? '项目 Workflow' : 'Workflow 编排'
))
const pageDescription = computed(() => (
  projectScoped.value
    ? '当前项目下的可执行 Workflow 资产。'
    : '面向通用流程、页面助手和 SDK 同步图的可执行 Workflow 资产。'
))

const pagedWorkflows = computed(() => {
  const start = (currentPage.value - 1) * pageSize.value
  return filteredWorkflows.value.slice(start, start + pageSize.value)
})

const {
  collapsed: isWorkflowHeaderCollapsed,
  refreshScrollTargets: refreshWorkflowHeaderScrollTargets,
} = useCollapsiblePageHeader({
  rootSelector: '.workflow-list-page',
  scrollSelectors: [
    '.workflow-table .el-scrollbar__wrap',
    '.workflow-table .el-table__body-wrapper',
  ],
  onLayoutChange: scheduleUpdateWorkflowTableMaxHeight,
})

onMounted(() => {
  window.addEventListener('resize', scheduleUpdateWorkflowTableMaxHeight)
  nextTick(() => {
    refreshWorkflowHeaderScrollTargets()
    bindWorkflowTableShellObserver()
    scheduleUpdateWorkflowTableMaxHeight()
  })
})

onUnmounted(() => {
  isUnmounted = true
  workflowDataGeneration += 1
  window.removeEventListener('resize', scheduleUpdateWorkflowTableMaxHeight)
  tableShellObserver?.disconnect()
  tableShellObserver = null
  if (tableHeightRaf) cancelAnimationFrame(tableHeightRaf)
})

watch(
  () => [
    pageProjectScope.requestKey.value,
    pageProjectScope.canLoadData.value,
    pageProjectScope.isActive.value,
  ] as const,
  () => {
    invalidateWorkflowData()
    if (pageProjectScope.canLoadData.value) void loadWorkflows()
  },
  { immediate: true },
)

watch(pageSize, () => {
  currentPage.value = 1
})

watch(
  () => filteredWorkflows.value.length,
  () => {
    const maxPage = Math.max(1, Math.ceil(filteredWorkflows.value.length / pageSize.value))
    if (currentPage.value > maxPage) currentPage.value = maxPage
    nextTick(scheduleUpdateWorkflowTableMaxHeight)
  },
)

watch(
  workflowTableShellRef,
  () => {
    bindWorkflowTableShellObserver()
    nextTick(scheduleUpdateWorkflowTableMaxHeight)
  },
  { flush: 'post', immediate: true },
)

function scheduleUpdateWorkflowTableMaxHeight() {
  if (typeof window === 'undefined') return
  if (tableHeightRaf) return
  tableHeightRaf = requestAnimationFrame(() => {
    tableHeightRaf = 0
    updateWorkflowTableMaxHeight()
  })
}

function bindWorkflowTableShellObserver() {
  tableShellObserver?.disconnect()
  tableShellObserver = null
  if (typeof ResizeObserver === 'undefined' || !workflowTableShellRef.value) return
  tableShellObserver = new ResizeObserver(() => scheduleUpdateWorkflowTableMaxHeight())
  tableShellObserver.observe(workflowTableShellRef.value)
}

function updateWorkflowTableMaxHeight() {
  if (typeof window === 'undefined') return
  const root = document.querySelector('.workflow-list-page')
  const cardEl = root?.querySelector('.workflow-card') as HTMLElement | undefined
  const tableEl = root?.querySelector('.workflow-table') as HTMLElement | undefined
  const footerEl = root?.querySelector('.data-table-shell__pagination') as HTMLElement | undefined
  if (!tableEl) {
    workflowTableMaxHeight.value = Math.max(280, window.innerHeight - 420)
    return
  }
  const tableTop = tableEl.getBoundingClientRect().top
  const viewportPad = 16
  let bottomLimit = window.innerHeight - viewportPad
  if (cardEl) {
    const cardBottom = cardEl.getBoundingClientRect().bottom
    if (cardBottom > tableTop && cardBottom <= window.innerHeight) {
      bottomLimit = Math.min(bottomLimit, cardBottom - 12)
    }
  }
  if (footerEl && footerEl.offsetParent !== null) {
    const footerTop = footerEl.getBoundingClientRect().top
    if (footerTop > tableTop && footerTop < bottomLimit) {
      bottomLimit = footerTop - 12
    }
  }
  workflowTableMaxHeight.value = Math.max(260, Math.floor(bottomLimit - tableTop))
}

function invalidateWorkflowData() {
  workflowDataGeneration += 1
  workflows.value = []
  workflowListStatus.value = 'idle'
  workflowErrorMessage.value = ''
  currentPage.value = 1
}

function isCurrentWorkflowRequest(generation: number, scopeKey: string) {
  return !isUnmounted
    && generation === workflowDataGeneration
    && pageProjectScope.canLoadData.value
    && pageProjectScope.requestKey.value === scopeKey
}

function currentWorkflowListParams(): WorkflowListParams {
  const params: WorkflowListParams = {
    ...(pageProjectScope.requestParams.value || {}),
  }
  if (appliedFilters.workflowKind) params.workflowKind = appliedFilters.workflowKind
  if (appliedFilters.status) params.status = appliedFilters.status
  return params
}

async function loadWorkflows() {
  const scopeKey = pageProjectScope.requestKey.value
  const generation = ++workflowDataGeneration
  if (!pageProjectScope.canLoadData.value) {
    workflows.value = []
    workflowListStatus.value = 'idle'
    workflowErrorMessage.value = ''
    return
  }

  const params = currentWorkflowListParams()
  workflowListStatus.value = 'loading'
  workflowErrorMessage.value = ''
  workflows.value = []
  try {
    const response = await listWorkflows(params)
    if (!isCurrentWorkflowRequest(generation, scopeKey)) return
    if (!Array.isArray(response.data)) {
      workflowListStatus.value = 'error'
      workflowErrorMessage.value = 'Workflow 列表返回数据格式异常，请重试'
      return
    }
    workflows.value = response.data as WorkflowWorkingCopy[]
    workflowListStatus.value = 'success'
  } catch (error) {
    if (!isCurrentWorkflowRequest(generation, scopeKey)) return
    workflows.value = []
    workflowListStatus.value = 'error'
    workflowErrorMessage.value = error instanceof Error && error.message
      ? error.message
      : 'Workflow 列表加载失败，请重试'
  } finally {
    if (isCurrentWorkflowRequest(generation, scopeKey)) {
      nextTick(() => {
        refreshWorkflowHeaderScrollTargets()
        bindWorkflowTableShellObserver()
        scheduleUpdateWorkflowTableMaxHeight()
      })
    }
  }
}

function searchWorkflows() {
  appliedKeyword.value = keyword.value
  appliedFilters.workflowKind = filters.workflowKind
  appliedFilters.status = filters.status
  currentPage.value = 1
  void loadWorkflows()
}

function resetFilters() {
  keyword.value = ''
  appliedKeyword.value = ''
  filters.workflowKind = ''
  filters.status = ''
  appliedFilters.workflowKind = ''
  appliedFilters.status = ''
  currentPage.value = 1
  void loadWorkflows()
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

function openStudio(id: string) {
  if (!scopeCanLoadData.value) return
  void router.push(`/workflows/${id}/studio`)
}

function openWorkflow(row: WorkflowWorkingCopy) {
  openStudio(row.id)
}

async function handleDeleteWorkflow(row: WorkflowWorkingCopy) {
  if (!scopeCanLoadData.value || !canDeleteWorkflow(row) || deletingWorkflowId.value) return
  const generation = workflowDataGeneration
  const scopeKey = pageProjectScope.requestKey.value
  const sessionId = platformSessionId.value
  try {
    await ElMessageBox.confirm(
      `确认删除草稿「${row.name}」？删除后无法恢复。`,
      '删除 Workflow 草稿',
      {
        type: 'warning',
        confirmButtonText: '删除',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger',
      },
    )
  } catch {
    return
  }

  if (
    !isCurrentWorkflowRequest(generation, scopeKey)
    || platformSessionId.value !== sessionId
    || !canDeleteWorkflow(row)
  ) return

  deletingWorkflowId.value = row.id
  try {
    await deleteWorkflow(row.id)
    if (!isCurrentWorkflowRequest(generation, scopeKey) || platformSessionId.value !== sessionId) return
    ElMessage.success('Workflow 草稿已删除')
    await loadWorkflows()
  } catch (error) {
    if (isCurrentWorkflowRequest(generation, scopeKey) && platformSessionId.value === sessionId) {
      ElMessage.error(extractWorkflowErrorMessage(error, '删除 Workflow 草稿失败'))
    }
  } finally {
    if (!isUnmounted && deletingWorkflowId.value === row.id) {
      deletingWorkflowId.value = ''
    }
  }
}

function backToProject() {
  const resolution = pageProjectScope.resolution.value
  if (!scopeCanLoadData.value || resolution?.kind !== 'project' || !resolution.project.projectCode) return
  void router.push({
    name: 'RegistryProjectDetail',
    params: { projectCode: resolution.project.projectCode },
  })
}
</script>

<style scoped lang="scss">
.empty-actions {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.workflow-scope-panel {
  display: grid;
  min-width: 0;
  min-height: 260px;
  flex: 1 1 auto;
  place-items: center;
  padding: clamp(24px, 4vw, 48px);
  border-radius: var(--radius-lg);
}

.workflow-list-error {
  display: grid;
  width: min(620px, 100%);
  min-height: 210px;
  place-items: center;
  align-content: center;
  gap: 8px;
  margin: var(--layout-section-gap) var(--layout-panel-padding) 0;
  padding: var(--layout-panel-padding);
  border: 1px dashed color-mix(in srgb, var(--el-color-danger) 28%, var(--border-readable));
  border-radius: var(--radius-lg);
  text-align: center;
  background: color-mix(in srgb, var(--surface-solid-panel) 84%, transparent);

  h3,
  p {
    margin: 0;
    color: var(--el-color-danger);
  }

  p {
    max-width: 520px;
    font-size: 13px;
    line-height: 1.6;
  }
}

.workflow-table-shell {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
}

.workflow-table {
  width: 100%;
  flex: 1;
  min-height: 0;

  :deep(.el-table__row) { cursor: pointer; }
  :deep(.el-table__empty-text) { width: 100%; line-height: inherit; }
}

.workflow-name-cell {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;

  strong,
  span {
    display: block;
  }

  strong {
    color: var(--text-primary);
    font-weight: 700;
  }

  span {
    margin-top: 4px;
    color: var(--text-muted);
    font-size: 12px;
  }
}

.workflow-name-cell-btn {
  border: none;
  background: transparent;
  padding: 0;
  margin: 0;
  font: inherit;
  text-align: left;
  cursor: pointer;
  width: 100%;
  min-width: 0;

  &:hover strong {
    color: var(--brand-primary);
  }

  &:focus-visible {
    outline: 2px solid rgb(var(--brand-primary-rgb) / 0.35);
    outline-offset: 2px;
    border-radius: 10px;
  }
}

.workflow-avatar {
  display: grid;
  place-items: center;
  flex: 0 0 34px;
  width: 34px;
  height: 34px;
  border-radius: 10px;
  color: var(--text-on-brand);
  font-weight: 800;

  &.chat {
    background: linear-gradient(135deg, var(--brand-hover), var(--brand-active));
  }

  &.sdk-graph {
    background: linear-gradient(135deg, var(--status-success), var(--status-info));
  }

  &.page-action {
    background: linear-gradient(135deg, var(--status-warning), var(--status-warning));
  }
}

.muted {
  color: var(--text-muted);
}

.status-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 600;

  i {
    width: 7px;
    height: 7px;
    border-radius: 999px;
  }
}

.status-active {
  color: var(--status-success);

  i {
    background: var(--status-success);
  }
}

.status-draft {
  color: var(--status-warning);

  i {
    background: var(--status-warning);
  }
}

.status-archived {
  color: var(--text-muted);

  i {
    background: var(--surface-pressed);
  }
}

.workflow-table-empty-state {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  min-height: 320px;
  padding: 34px 24px 42px;
  box-sizing: border-box;

  h3 {
    margin: 0 0 8px;
    color: var(--text-primary);
    font-size: 18px;
    font-weight: 700;
  }

  p {
    margin: 0;
    color: var(--text-muted);
    line-height: 1.55;
  }
}

.empty-main {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 28px;
  width: min(760px, 100%);
  min-width: 0;
  margin: 0 auto;
  text-align: left;
}

.empty-body {
  display: flex;
  flex: 1;
  flex-direction: column;
  justify-content: center;
  gap: 18px;
  min-width: 0;
}

.empty-copy {
  flex: 0 0 auto;
  min-width: 0;
}

.empty-illustration {
  display: flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 220px;
  width: 220px;
  height: 160px;
  border-radius: 22px;
  overflow: hidden;
  background: linear-gradient(135deg, rgb(var(--brand-primary-rgb) / 0.08), var(--surface-solid-panel));
}

.empty-illustration-img {
  display: block;
  width: auto;
  height: auto;
  max-width: 100%;
  max-height: 100%;
  object-fit: contain;
}

@media (max-width: 1200px) {
  .empty-main {
    flex-direction: column;
    align-items: center;
    text-align: center;
  }

  .empty-body {
    align-items: center;
    width: 100%;
  }

  .empty-actions {
    justify-content: center;
  }

  .empty-illustration {
    align-self: center;
    flex: 0 0 auto;
    width: min(100%, 240px);
    height: 200px;
    min-height: 0;
  }
}

@media (max-width: 760px) {
  .empty-illustration {
    width: min(100%, 240px);
    height: 176px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .workflow-table,
  .workflow-table :deep(.el-scrollbar__wrap) {
    transition: none;
  }
}

.workflow-import-input {
  display: none;
}

.row-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}
</style>
