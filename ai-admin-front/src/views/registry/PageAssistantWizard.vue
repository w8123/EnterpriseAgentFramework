<script setup lang="ts">
import AiHandoffDialog from '@/components/ai-access/AiHandoffDialog.vue'
import AiHandoffPanel from '@/components/ai-access/AiHandoffPanel.vue'
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  Check,
  Connection,
  Document,
  MagicStick,
  Plus,
  Promotion,
  Search,
} from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import AppDialog from '@/components/common/AppDialog.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import { LiquidGlassNotice, LiquidGlassTabs, LiquidGlassButton } from '@/components/common/liquid-glass'
import AiCodingProviderSelector from '@/components/ai-coding/AiCodingProviderSelector.vue'
import PageWorkbenchTabs, {
  type PageAccessCenterTab,
} from '@/views/registry/components/page-workbench/PageWorkbenchTabs.vue'
import PageWorkbenchMapPanel from '@/views/registry/components/page-workbench/PageWorkbenchMapPanel.vue'
import PageWorkbenchPageDetail from '@/views/registry/components/page-workbench/PageWorkbenchPageDetail.vue'
import PageWorkbenchAcceptanceDialog from '@/views/registry/components/page-workbench/PageWorkbenchAcceptanceDialog.vue'
import PageWorkbenchAiTaskDetailDrawer from '@/views/registry/components/page-workbench/PageWorkbenchAiTaskDetailDrawer.vue'
import PageWorkbenchAnalysisRecommendationDialog from '@/views/registry/components/page-workbench/PageWorkbenchAnalysisRecommendationDialog.vue'
import PageWorkbenchFindingDetailDrawer from '@/views/registry/components/page-workbench/PageWorkbenchFindingDetailDrawer.vue'
import PageWorkbenchHistoryDrawer from '@/views/registry/components/page-workbench/PageWorkbenchHistoryDrawer.vue'
import PageWorkbenchPageInfoDialog from '@/views/registry/components/page-workbench/PageWorkbenchPageInfoDialog.vue'
import PageWorkbenchPublishConfirmDialog from '@/views/registry/components/page-workbench/PageWorkbenchPublishConfirmDialog.vue'
import PageWorkbenchTasksPanel from '@/views/registry/components/page-workbench/PageWorkbenchTasksPanel.vue'
import PageWorkbenchPublishedPanel from '@/views/registry/components/page-workbench/PageWorkbenchPublishedPanel.vue'
import PageWorkbenchManualPageForm from '@/views/registry/components/page-workbench/PageWorkbenchManualPageForm.vue'
import AiCodingHandoffPanel from '@/views/registry/components/page-workbench/AiCodingHandoffPanel.vue'
import ProjectRouteMissingState from '@/views/registry/components/ProjectRouteMissingState.vue'
import ProjectWorkbenchLoadErrorState from '@/views/registry/components/ProjectWorkbenchLoadErrorState.vue'
import { useBusinessPageWorkbench } from '@/views/registry/composables/useBusinessPageWorkbench'
import {
  PAGE_TASK_TYPE_OPTIONS,
  usePageAssistantWizardActions,
} from '@/views/registry/composables/usePageAssistantWizardActions'
import type { AiCodingTask } from '@/types/aiCodingTask'
import type {
  PageDetailCapabilityWorkspace,
  ProjectPage,
} from '@/types/pageWorkbench'
import { aiCodingProviderLabel } from '@/utils/aiCodingPresentation'
import { normalizeBusinessPageUrl } from '@/utils/businessPageUrl'
import { getPageImplementationTask } from '@/utils/pageWorkbenchGoals'
import { pageWorkbenchPageName } from '@/utils/pageWorkbenchPresentation'

const route = useRoute()
const router = useRouter()
const activeTab = ref<PageAccessCenterTab>('pages')
const detailCapabilityWorkspace = ref<PageDetailCapabilityWorkspace>('goals')
const detailDebugActionId = ref<number | null>(null)

const workbench = useBusinessPageWorkbench()
const {
  projectCode,
  project,
  pages,
  accessCenter,
  findings,
  tasks,
  published,
  pageMap,
  modules,
  selectedPageId,
  selectedPage,
  selectedTaskDetail,
  loading,
  projectMissing,
  loadError,
  tasksLoadError,
  tasksLoading,
  publishedUnavailable,
  loadAll,
  refreshPages,
  refreshTasks,
  refreshAccessCenter,
} = workbench

const selectedJourney = computed(
  () => accessCenter.value.pages.find((item) => item.pageId === selectedPageId.value) || null,
)

const selectedPageFindings = computed(
  () => findings.value.filter((item) => item.pageId === selectedPageId.value),
)

const selectedPageTask = computed(
  () => tasks.value.find((item) => item.taskId === selectedJourney.value?.activeTaskId)
    || (selectedTaskDetail.value?.task.taskId === selectedJourney.value?.activeTaskId
      ? selectedTaskDetail.value?.task
      : null)
    || null,
)

const availableGoalTasks = computed(() => selectedPageTask.value
  && !tasks.value.some((task) => task.taskId === selectedPageTask.value?.taskId)
  ? [...tasks.value, selectedPageTask.value]
  : tasks.value)

const selectedPageImplementationTask = computed(() => selectedPage.value
  ? getPageImplementationTask(availableGoalTasks.value, selectedPage.value.pageKey)
  : null)

const selectedPageTasksLoadError = computed(() => tasksLoadError.value || (
  selectedJourney.value?.activeTaskId && !selectedPageTask.value && !tasksLoading.value
    ? '当前活动记录不完整，请刷新后再调整接入目标'
    : ''
))

const selectedPageTaskDetail = computed(() => (
  selectedTaskDetail.value?.task.taskId === selectedJourney.value?.activeTaskId
    ? selectedTaskDetail.value
    : null
))

const selectedPageWorkflow = computed(() => {
  const workflowId = selectedJourney.value?.workflowId
  return published.value.find((item) => workflowId
    ? item.workflowId === workflowId
    : item.pageKey === selectedPage.value?.pageKey) || null
})

const selectedPagePublishedWorkflows = computed(() => published.value.filter(
  (workflow) => workflow.pageKey === selectedPage.value?.pageKey,
))

const detailPageId = computed(() => {
  const raw = Array.isArray(route.query.pageId) ? route.query.pageId[0] : route.query.pageId
  if (!raw) return null
  const value = Number(raw)
  return Number.isInteger(value) && value > 0 ? value : null
})

const detailMode = computed(() => detailPageId.value != null)

const initialModuleFilter = computed(() => {
  const raw = Array.isArray(route.query.module) ? route.query.module[0] : route.query.module
  return typeof raw === 'string' && raw.trim() ? raw.trim() : ''
})

const onboardedOnlinePages = computed(() => {
  const journeyByKey = new Map(accessCenter.value.pages.map((item) => [item.pageKey, item]))
  return pages.value.filter((page) => {
    const journey = journeyByKey.get(page.pageKey)
    return journey?.status === 'COMPLETE' && page.actions.length > 0
  })
})

const onlineCapabilityCount = computed(() => {
  const publishedKeys = new Set(published.value.map((item) => item.pageKey))
  const onboardedExtraCount = onboardedOnlinePages.value.filter(
    (page) => !publishedKeys.has(page.pageKey),
  ).length
  return published.value.length + onboardedExtraCount
})

function defaultDetailCapabilityWorkspace(page: ProjectPage): PageDetailCapabilityWorkspace {
  const journey = accessCenter.value.pages.find((item) => item.pageId === page.id)
  if (journey?.status === 'COMPLETE') return 'implementation'
  if (page.sourceType === 'AI_SCAN' && !page.resources.length && !page.actions.length) return 'goals'
  if (!page.resources.length) return 'resources'
  return journey?.stage === 'AI_IMPLEMENTATION' ? 'implementation' : 'goals'
}

let initializedDetailWorkspacePageId: number | null = null

const {
  sourceDialogVisible,
  sourceDialogTab,
  sourceDialogStage,
  taskDialogVisible,
  taskDialogStage,
  handoffDialogVisible,
  findingDrawerVisible,
  taskDrawerVisible,
  manualSubmitting,
  scanSubmitting,
  taskSubmitting,
  taskDetailLoading,
  implementationTaskDetailLoading,
  handoffPackage,
  selectedFinding,
  manualPage,
  readinessLoading,
  journeyBusy,
  retargetConfirming,
  analysisRecommendationVisible,
  pageInfoVisible,
  historyVisible,
  publishConfirmVisible,
  publishReviewLoading,
  publishResult,
  acceptanceDialogVisible,
  acceptanceTargetPage,
  acceptanceTargetWorkflow,
  selectedPageReadiness,
  acceptanceModelReadiness,
  scanTaskForm,
  taskForm,
  loadImplementationTaskDetail,
  loadPageReadiness,
  openPageSourceDialog,
  openPageDetail,
  closePageDetail,
  editPageFromDetail,
  analyzePageFromDetail,
  openPageInformation,
  checkReadinessFromDetail,
  openInlineDebugWorkspace,
  openJourneyHistory,
  openJourneyOnline,
  openOnboardingWorkbench,
  refreshPageAccessCenter,
  openModelCenterFromAcceptance,
  confirmAcceptanceActivity,
  createAnalysisRecommendation,
  handleJourneyAction,
  handleImplementationRetarget,
  openFindingTask,
  changeTaskMode,
  submitManualPage,
  openWorkflowStudio,
  deliverWorkflow,
  confirmWorkflowDelivery,
  submitPageMapScan,
  submitTask,
  openTaskComposer,
  reopenTaskHandoff,
  updateFindingStatus,
  openFindingDetail,
  openTaskDetail,
  handleTaskAnswer,
  handleTaskRefresh,
  handleTaskAcceptance,
  handleTaskVerification,
  handleTaskCancel,
  startPublishedAcceptance,
  openPublishedRun,
  refreshWorkbenchStatus,
} = usePageAssistantWizardActions({
  route,
  router,
  workbench,
  activeTab,
  detailPageId,
  detailMode,
  detailCapabilityWorkspace,
  detailDebugActionId,
  selectedJourney,
  selectedPageTask,
  availableGoalTasks,
  selectedPageTasksLoadError,
  defaultDetailCapabilityWorkspace,
  setInitializedDetailWorkspacePageId: (pageId) => {
    initializedDetailWorkspacePageId = pageId
  },
})

watch(
  [
    detailMode,
    detailCapabilityWorkspace,
    () => selectedJourney.value?.activeTaskId || null,
    taskDrawerVisible,
  ],
  ([isDetail, workspace, taskId, drawerVisible]) => {
    if (
      !isDetail
      || workspace !== 'implementation'
      || !taskId
      || drawerVisible
      || selectedTaskDetail.value?.task.taskId === taskId
    ) return
    void loadImplementationTaskDetail(taskId)
  },
  { immediate: true },
)

watch(
  [detailPageId, pages],
  ([pageId, currentPages]) => {
    if (pageId == null) {
      initializedDetailWorkspacePageId = null
      detailCapabilityWorkspace.value = 'goals'
      detailDebugActionId.value = null
      return
    }
    if (initializedDetailWorkspacePageId === pageId) return
    const page = currentPages.find((item) => item.id === pageId)
    if (!page) return
    detailCapabilityWorkspace.value = defaultDetailCapabilityWorkspace(page)
    detailDebugActionId.value = null
    initializedDetailWorkspacePageId = pageId
  },
  { immediate: true },
)

function taskPageKey(task?: AiCodingTask) {
  return task?.targets.find(
    (target) => target.targetRole === 'PRIMARY' && target.targetType === 'PAGE',
  )?.targetKey
}

const selectedPageTasks = computed(() => tasks.value.filter(
  (item) => taskPageKey(item) === selectedPage.value?.pageKey,
))

const selectedBusinessPageUrl = computed(() => normalizeBusinessPageUrl(selectedPage.value?.businessPageUrl))

watch(
  [detailPageId, pages, loading],
  ([pageId, currentPages, isLoading]) => {
    if (pageId == null) return
    const page = currentPages.find((item) => item.id === pageId)
    if (page) {
      selectedPageId.value = page.id
      return
    }
    if (!isLoading && currentPages.length) {
      ElMessage.warning('链接中的页面已不在当前页面地图中，已返回页面列表')
      closePageDetail()
    }
  },
  { immediate: true },
)

watch(activeTab, async (tab) => {
  if (loadError.value) return
  try {
    if (tab === 'pages') {
      await refreshPages()
    } else if (tab === 'activities') {
      await Promise.all([refreshTasks(), refreshAccessCenter()])
    } else {
      await refreshAccessCenter()
    }
  } catch (error) {
    ElMessage.error((error as Error).message || '刷新当前工作区失败')
  }
})

defineExpose({
  openPageSourceDialog,
  submitPageMapScan,
  openTaskComposer,
  taskForm,
  submitTask,
})
</script>

<template>
  <div class="business-page-workbench project-workbench-page">
    <PageHeader
      v-if="!detailMode"
      title="页面接入中心"
      description="接入业务页面，配置页面动作并查看当前接入状态。"
      variant="workbench"
      presentation="plain"
      height-preset="standard"
      domain="project"
    >
      <template #tags>
        <el-tag effect="light">页面接入</el-tag>
        <el-tag type="info" effect="light">{{ projectCode }}</el-tag>
      </template>
      <template #actions>
        <el-button
          v-if="projectCode"
          :icon="Connection"
          @click="openOnboardingWorkbench()"
        >
          项目接入工作台
        </el-button>
        <el-button type="primary" :icon="Plus" @click="openPageSourceDialog()">
          扫描新页面
        </el-button>
      </template>
    </PageHeader>

    <ProjectRouteMissingState
      v-if="projectMissing"
      :project-code="projectCode"
    />

    <main v-else-if="detailMode" class="page-access-detail-route">
      <ProjectWorkbenchLoadErrorState
        v-if="loadError"
        title="页面接入中心加载失败"
        :message="loadError"
        :loading="loading"
        @retry="loadAll"
      />
      <PageWorkbenchPageDetail
        v-else-if="selectedPage"
        :page="selectedPage"
        :journey="selectedJourney"
        :findings="selectedPageFindings"
        :task="selectedPageTask"
        :implementation-task="selectedPageImplementationTask"
        :task-detail="selectedPageTaskDetail"
        :task-detail-loading="implementationTaskDetailLoading"
        :tasks="selectedPageTasks"
        :tasks-loading="tasksLoading"
        :tasks-load-error="selectedPageTasksLoadError"
        :workflow="selectedPageWorkflow"
        :readiness="selectedPageReadiness"
        :readiness-loading="readinessLoading"
        v-model:capability-workspace="detailCapabilityWorkspace"
        :debug-action-id="detailDebugActionId"
        :business-page-url="selectedBusinessPageUrl"
        :runtime-available="accessCenter.runtimeAvailable"
        :runtime-message="accessCenter.runtimeMessage"
        :busy="journeyBusy || retargetConfirming || taskDetailLoading || implementationTaskDetailLoading"
        @back="closePageDetail"
        @edit-page="editPageFromDetail"
        @page-info="openPageInformation"
        @debug-action="openInlineDebugWorkspace"
        @check-readiness="checkReadinessFromDetail"
        @debug-success="loadPageReadiness"
        @analyze="analyzePageFromDetail"
        @finding-status="updateFindingStatus"
        @finding-detail="openFindingDetail"
        @primary="handleJourneyAction"
        @retarget="handleImplementationRetarget"
        @history="openJourneyHistory"
        @refresh="refreshWorkbenchStatus"
        @online="openJourneyOnline"
        @open-workbench="openOnboardingWorkbench"
        @task-refresh="handleTaskRefresh"
        @task-answer="handleTaskAnswer"
        @task-reissue="reopenTaskHandoff"
        @task-verify="handleTaskVerification"
        @task-acceptance="handleTaskAcceptance"
        @task-cancel="handleTaskCancel"
      />
      <section v-else v-loading="loading" class="page-detail-route-loading">
        <el-skeleton :rows="8" animated />
      </section>
    </main>

    <main v-else class="page-workbench-shell">
      <PageWorkbenchTabs
        v-model="activeTab"
        :page-count="accessCenter.summary.discoveredCount"
        :activity-count="accessCenter.activities.length"
        :online-count="onlineCapabilityCount"
      />

      <ProjectWorkbenchLoadErrorState
        v-if="loadError"
        title="页面接入中心加载失败"
        :message="loadError"
        :loading="loading"
        @retry="loadAll"
      />

      <template v-else>
        <LiquidGlassNotice
          v-if="!accessCenter.runtimeAvailable"
          class="page-access-runtime-warning"
          type="warning"
          :title="accessCenter.runtimeMessage"
          description="页面、资源与活动仍可使用；系统不会把运行数据不可用误判为未发布。"
        />

        <PageWorkbenchMapPanel
          v-if="activeTab === 'pages'"
          :pages="pages"
          :journeys="accessCenter.pages"
          :summary="accessCenter.summary"
          :modules="modules"
          :initial-module="initialModuleFilter"
          :loading="loading"
          @scan="openPageSourceDialog"
          @detail="openPageDetail"
          @action="handleJourneyAction"
          @refresh="refreshPageAccessCenter"
        />

        <PageWorkbenchTasksPanel
          v-else-if="activeTab === 'activities'"
          variant="activity"
          :tasks="tasks"
          :loading="tasksLoading"
          :unavailable="tasksLoadError"
          @detail="openTaskDetail"
          @refresh="refreshPageAccessCenter"
        />

        <PageWorkbenchPublishedPanel
          v-else
          :workflows="published"
          :onboarded-pages="onboardedOnlinePages"
          :unavailable="publishedUnavailable"
          :loading="loading"
          @refresh="refreshAccessCenter"
          @accept="startPublishedAcceptance"
          @run="openPublishedRun"
          @open-page="openPageDetail"
          @debug-page="openInlineDebugWorkspace"
        />
      </template>
    </main>

    <AppDialog
      v-model="sourceDialogVisible"
      :title="sourceDialogStage === 'FORM' ? '扫描 / 添加页面' : '交给 AI 编程工具'"
      width="min(820px, calc(100vw - 32px))"
      class="page-workbench-dialog page-source-dialog"
      :close-on-click-modal="sourceDialogStage === 'FORM'"
      destroy-on-close
    >
      <section
        v-if="sourceDialogStage === 'HANDOFF'"
        class="page-source-pane page-source-pane--handoff"
      >
        <AiCodingHandoffPanel :handoff="handoffPackage" />
        <AiHandoffPanel
          :active="sourceDialogVisible && sourceDialogStage === 'HANDOFF'"
          scenario="page-workbench"
          :context="{ projectCode, taskId: handoffPackage?.taskId, claimCode: handoffPackage?.activationCode }"
        />
        <footer class="page-source-pane__footer">
          <p>领取码仅能使用一次；稍后可从任务详情重新生成。</p>
          <div class="page-source-pane__actions">
            <el-button @click="sourceDialogVisible = false">
              稍后处理
            </el-button>
          </div>
        </footer>
      </section>
      <LiquidGlassTabs v-else v-model="sourceDialogTab" class="page-source-tabs" stretch>
        <el-tab-pane name="scan">
          <template #label>
            <span class="page-source-tab-label">
              <span class="page-source-tab-label__icon"><el-icon><MagicStick /></el-icon></span>
              <strong>AI 编程扫描</strong>
              <small>推荐</small>
            </span>
          </template>

          <section class="page-source-pane page-source-pane--form">
            <el-form class="page-source-form" label-position="top">
              <el-form-item label="执行方式" required>
                <el-radio-group v-model="scanTaskForm.executionMode">
                  <el-radio-button label="EXTERNAL_CLIENT">
                    外部工具交接
                  </el-radio-button>
                  <el-radio-button label="MANAGED_SANDBOX">
                    ReachAI 隔离执行
                  </el-radio-button>
                </el-radio-group>
              </el-form-item>
              <div class="form-grid form-grid--two">
                <el-form-item label="AI 编程工具" required>
                  <AiCodingProviderSelector
                    v-if="scanTaskForm.executionMode === 'EXTERNAL_CLIENT'"
                    v-model="scanTaskForm.provider"
                    aria-label="选择页面扫描使用的 AI 编程工具"
                  />
                  <el-tag v-else type="primary" effect="plain" round>
                    Codex Harness · 只读沙箱
                  </el-tag>
                </el-form-item>
                <el-form-item label="任务标题">
                  <el-input
                    v-model="scanTaskForm.title"
                    placeholder="便于团队识别这次扫描任务"
                  />
                </el-form-item>
              </div>

              <el-form-item label="任务目标" required>
                <el-input
                  v-model="scanTaskForm.objective"
                  type="textarea"
                  :rows="4"
                  placeholder="描述扫描范围、边界和期望结果"
                />
              </el-form-item>

              <div class="task-contract-note">
                <el-icon><Connection /></el-icon>
                <span>
                  <template v-if="scanTaskForm.executionMode === 'MANAGED_SANDBOX'">
                    创建后由 Runtime 在一次性只读工作区启动 Codex；网络默认关闭，
                    进度、审批和独立校验后的证据会回到当前任务。
                  </template>
                  <template v-else>
                    创建后通过平台 AI 连接将任务交给
                    {{ aiCodingProviderLabel(scanTaskForm.provider) }}。
                    会话激活后，进度、问题和结果会回到当前任务。
                  </template>
                </span>
              </div>
            </el-form>
            <footer class="page-source-pane__footer">
              <p>{{ pageMap.scanned ? '仅同步当前分支中的页面变化。' : '首次扫描只建立页面地图。' }}</p>
              <div class="page-source-pane__actions">
                <el-button @click="sourceDialogVisible = false">取消</el-button>
                <el-button
                  type="primary"
                  :icon="Promotion"
                  :loading="scanSubmitting"
                  @click="submitPageMapScan"
                >
                  {{ scanTaskForm.executionMode === 'MANAGED_SANDBOX'
                    ? '创建并启动隔离执行'
                    : '创建并生成领取码' }}
                </el-button>
              </div>
            </footer>
          </section>
        </el-tab-pane>

        <el-tab-pane name="manual">
          <template #label>
            <span class="page-source-tab-label">
              <span class="page-source-tab-label__icon"><el-icon><Document /></el-icon></span>
              <strong>手动添加</strong>
            </span>
          </template>

          <PageWorkbenchManualPageForm
            v-if="project?.id"
            :project-id="project.id"
            :page="manualPage"
            :submitting="manualSubmitting"
            @submit="submitManualPage"
            @cancel="sourceDialogVisible = false"
          />
        </el-tab-pane>
      </LiquidGlassTabs>
    </AppDialog>

    <AppDialog
      v-model="taskDialogVisible"
      :title="taskDialogStage === 'FORM' ? '新建 AI 编程任务' : '交给 AI 编程工具'"
      width="760px"
      class="page-workbench-dialog task-editor-dialog"
      :close-on-click-modal="taskDialogStage === 'FORM'"
    >
      <template v-if="taskDialogStage === 'HANDOFF'">
        <AiCodingHandoffPanel :handoff="handoffPackage" />
        <AiHandoffPanel
          :active="taskDialogVisible && taskDialogStage === 'HANDOFF'"
          scenario="page-workbench"
          :context="{ projectCode, taskId: handoffPackage?.taskId, claimCode: handoffPackage?.activationCode }"
        />
      </template>
      <el-form v-else label-position="top">
        <el-form-item label="执行方式" required>
          <el-radio-group v-model="taskForm.executionMode">
            <el-radio-button label="EXTERNAL_CLIENT">
              外部工具交接
            </el-radio-button>
            <el-radio-button label="MANAGED_SANDBOX">
              ReachAI 隔离执行
            </el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="taskForm.taskType !== 'PAGE_MAP_SCAN'" label="任务方式">
          <div class="task-mode-options">
            <button
              :class="{ 'is-active': taskForm.mode === 'TARGET' }"
              type="button"
              @click="changeTaskMode('TARGET')"
            >
              <el-icon><Check /></el-icon>
              <span>
                <strong>我有明确目标</strong>
                <small>工作流建设、代码实施、浏览器验收或发布前检查</small>
              </span>
            </button>
            <button
              :class="{ 'is-active': taskForm.mode === 'ANALYZE' }"
              type="button"
              @click="changeTaskMode('ANALYZE')"
            >
              <el-icon><Search /></el-icon>
              <span>
                <strong>先分析当前页面</strong>
                <small>限定当前页面的只读分析，最多返回 3 条结果</small>
              </span>
            </button>
          </div>
        </el-form-item>

        <div class="form-grid form-grid--two">
          <el-form-item label="AI 编程工具" required>
            <AiCodingProviderSelector
              v-if="taskForm.executionMode === 'EXTERNAL_CLIENT'"
              v-model="taskForm.provider"
              aria-label="选择任务使用的 AI 编程工具"
            />
            <el-tag v-else type="primary" effect="plain" round>
              Codex Harness · {{ taskForm.mode === 'ANALYZE' ? '只读沙箱' : '工作区补丁沙箱' }}
            </el-tag>
          </el-form-item>
          <el-form-item
            v-if="taskForm.taskType !== 'PAGE_MAP_SCAN'"
            label="当前页面"
            required
          >
            <el-select v-model="taskForm.pageId" filterable placeholder="选择页面">
              <el-option
                v-for="page in pages"
                :key="page.id"
                :label="pageWorkbenchPageName(page)"
                :value="page.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item
            v-if="taskForm.mode === 'TARGET' && taskForm.taskType !== 'PAGE_MAP_SCAN'"
            label="任务类型"
            required
          >
            <el-select v-model="taskForm.taskType">
              <el-option
                v-for="option in PAGE_TASK_TYPE_OPTIONS"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="任务标题">
            <el-input v-model="taskForm.title" placeholder="便于团队识别这次任务" />
          </el-form-item>
        </div>

        <div
          v-if="taskForm.taskType === 'BROWSER_ACCEPTANCE' && taskForm.workflow"
          class="task-bound-workflow"
        >
          <span>本次验收目标</span>
          <strong>{{ taskForm.workflow.workflowName }}</strong>
          <small>{{ taskForm.workflow.workflowVersion }}</small>
        </div>

        <el-form-item label="任务目标" required>
          <el-input
            v-model="taskForm.objective"
            type="textarea"
            :rows="5"
            placeholder="描述你的业务目标、边界和期望结果"
          />
        </el-form-item>

        <div class="task-contract-note">
          <el-icon><Connection /></el-icon>
          <span>
            <template v-if="taskForm.executionMode === 'MANAGED_SANDBOX'">
              创建后由 Runtime 启动一次性 Codex 沙箱；默认无网络、无宿主机挂载，
              命令审批、补丁、测试报告与证据清单会回到当前任务。
            </template>
            <template v-else>
              创建后通过平台 AI 连接将任务交给
              {{ aiCodingProviderLabel(taskForm.provider) }}。
              会话激活后，进度、问题、结果和验收材料会通过当前任务接口回到 ReachAI。
            </template>
          </span>
        </div>
      </el-form>
      <template #footer>
        <template v-if="taskDialogStage === 'FORM'">
          <LiquidGlassButton @click="taskDialogVisible = false">取消</LiquidGlassButton>
          <LiquidGlassButton type="primary" :loading="taskSubmitting" @click="submitTask">
            {{ taskForm.executionMode === 'MANAGED_SANDBOX'
              ? '创建并启动隔离执行'
              : '创建并生成领取码' }}
          </LiquidGlassButton>
        </template>
        <template v-else>
          <LiquidGlassButton @click="taskDialogVisible = false">
            稍后处理
          </LiquidGlassButton>
        </template>
      </template>
    </AppDialog>

    <AiHandoffDialog
      v-model="handoffDialogVisible"
      scenario="page-workbench"
      :context="{ projectCode, taskId: handoffPackage?.taskId, claimCode: handoffPackage?.activationCode }"
    >
      <template #notice>
        <AiCodingHandoffPanel :handoff="handoffPackage" />
      </template>
      <template #footer>
        <LiquidGlassButton @click="handoffDialogVisible = false">
          稍后处理
        </LiquidGlassButton>
      </template>
    </AiHandoffDialog>

    <PageWorkbenchAnalysisRecommendationDialog
      v-model="analysisRecommendationVisible"
      :page="selectedPage"
      :busy="journeyBusy"
      @create="createAnalysisRecommendation"
    />

    <PageWorkbenchPageInfoDialog
      v-model="pageInfoVisible"
      :page="selectedPage"
      @edit="editPageFromDetail"
    />

    <PageWorkbenchHistoryDrawer
      v-model="historyVisible"
      :page="selectedPage"
      :tasks="selectedPageTasks"
      :workflow="selectedPageWorkflow"
      @task="openTaskDetail"
      @run="openPublishedRun"
    />

    <PageWorkbenchPublishConfirmDialog
      v-model="publishConfirmVisible"
      :page="selectedPage"
      :result="publishResult"
      :existing-workflows="selectedPagePublishedWorkflows"
      :busy="taskDetailLoading || publishReviewLoading"
      @studio="openWorkflowStudio"
      @confirm="confirmWorkflowDelivery"
    />

    <PageWorkbenchAcceptanceDialog
      v-model="acceptanceDialogVisible"
      :page="acceptanceTargetPage"
      :workflow="acceptanceTargetWorkflow"
      :model-readiness="acceptanceModelReadiness"
      :preflight-loading="readinessLoading"
      :busy="journeyBusy"
      @confirm="confirmAcceptanceActivity"
      @model-center="openModelCenterFromAcceptance"
    />

    <PageWorkbenchFindingDetailDrawer
      v-model="findingDrawerVisible"
      :finding="selectedFinding"
      @status-change="updateFindingStatus"
      @create-task="openFindingTask"
    />

    <PageWorkbenchAiTaskDetailDrawer
      v-model="taskDrawerVisible"
      :detail="selectedTaskDetail"
      :loading="taskDetailLoading"
      @open-studio="openWorkflowStudio"
      @deliver="deliverWorkflow"
      @refresh="handleTaskRefresh"
      @answer="handleTaskAnswer"
      @reissue="reopenTaskHandoff"
      @verify="handleTaskVerification"
      @acceptance="handleTaskAcceptance"
      @cancel="handleTaskCancel"
    />
  </div>
</template>

<style src="./styles/PageWorkbench.scss" lang="scss"></style>
