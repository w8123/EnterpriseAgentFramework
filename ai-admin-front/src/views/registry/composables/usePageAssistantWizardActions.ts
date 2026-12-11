import { computed, reactive, ref, watch, type ComputedRef, type Ref } from 'vue'
import type { RouteLocationNormalizedLoaded, Router } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { PageAccessCenterTab } from '@/views/registry/components/page-workbench/PageWorkbenchTabs.vue'
import type {
  PageAiCodingTaskCommand,
  useBusinessPageWorkbench,
} from '@/views/registry/composables/useBusinessPageWorkbench'
import type {
  AiCodingExecutionMode,
  AiCodingExecutorProvider,
  AiCodingHandoffPackage,
  AiCodingTask,
  AiCodingTaskDetail,
} from '@/types/aiCodingTask'
import type {
  AnalysisFindingStatus,
  ManualProjectPageRequest,
  PageAccessJourney,
  PageAnalysisFinding,
  PageDetailCapabilityWorkspace,
  PageImplementationGoalDraft,
  PageImplementationGoalSelection,
  PageIntegrationReadiness,
  ProjectPage,
  ProjectPageAction,
  PublishedPageWorkflow,
  WorkflowEngineeringDraftResult,
} from '@/types/pageWorkbench'
import {
  buildPageImplementationGoalSelection,
  pageImplementationObjective,
  readPageImplementationGoalSelection,
} from '@/utils/aiCodingGoalSelection'
import { getPageActiveTasks, getPageImplementationTask } from '@/utils/pageWorkbenchGoals'
import {
  pageWorkbenchHumanText,
  pageWorkbenchPageName,
} from '@/utils/pageWorkbenchPresentation'

export type TaskMode = 'TARGET' | 'ANALYZE'
export type PageSourceTab = 'scan' | 'manual'
export type AiCodingDialogStage = 'FORM' | 'HANDOFF'

export const PAGE_TASK_TYPE_OPTIONS: Array<{
  value: PageAiCodingTaskCommand['taskKind']
  label: string
}> = [
  { value: 'WORKFLOW_ENGINEERING', label: '页面工作流建设' },
  { value: 'CODE_IMPLEMENTATION', label: '明确目标的代码实施' },
  { value: 'BROWSER_ACCEPTANCE', label: '浏览器验收' },
  { value: 'PRE_RELEASE_CHECK', label: '发布前检查' },
]

function isPageAiCodingTaskKind(value: string): value is PageAiCodingTaskCommand['taskKind'] {
  return [
    'PAGE_MAP_SCAN',
    'PAGE_READONLY_ANALYSIS',
    'WORKFLOW_ENGINEERING',
    'CODE_IMPLEMENTATION',
    'BROWSER_ACCEPTANCE',
    'PRE_RELEASE_CHECK',
  ].includes(value)
}

export function usePageAssistantWizardActions(options: {
  route: RouteLocationNormalizedLoaded
  router: Router
  workbench: ReturnType<typeof useBusinessPageWorkbench>
  activeTab: Ref<PageAccessCenterTab>
  detailPageId: ComputedRef<number | null>
  detailMode: ComputedRef<boolean>
  detailCapabilityWorkspace: Ref<PageDetailCapabilityWorkspace>
  detailDebugActionId: Ref<number | null>
  selectedJourney: ComputedRef<PageAccessJourney | null>
  selectedPageTask: ComputedRef<AiCodingTask | null>
  availableGoalTasks: ComputedRef<AiCodingTask[]>
  selectedPageTasksLoadError: ComputedRef<string>
  defaultDetailCapabilityWorkspace: (page: ProjectPage) => PageDetailCapabilityWorkspace
  setInitializedDetailWorkspacePageId: (pageId: number | null) => void
}) {
  const {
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
    setInitializedDetailWorkspacePageId,
  } = options

  const {
    projectCode,
    pages,
    findings,
    tasks,
    published,
    pageMap,
    selectedPageId,
    selectedPage,
    selectedTaskDetail,
    loadError,
    tasksLoading,
    loadAll,
    refreshPages,
    refreshTasks,
    refreshAccessCenter,
    addManualPage,
    checkPageReadiness,
    deliverWorkflowTask,
    createTask,
    loadHandoffPrompt,
    changeFindingStatus,
    loadTaskDetail,
    answerQuestion,
    verifyTaskAcceptanceReadiness,
    finishTaskAcceptance,
    cancelTask,
  } = workbench

  const sourceDialogVisible = ref(false)
  const sourceDialogTab = ref<PageSourceTab>('scan')
  const sourceDialogStage = ref<AiCodingDialogStage>('FORM')
  const taskDialogVisible = ref(false)
  const taskDialogStage = ref<AiCodingDialogStage>('FORM')
  const handoffDialogVisible = ref(false)
  const findingDrawerVisible = ref(false)
  const taskDrawerVisible = ref(false)
  const manualSubmitting = ref(false)
  const scanSubmitting = ref(false)
  const taskSubmitting = ref(false)
  const taskDetailLoading = ref(false)
  const implementationTaskDetailLoading = ref(false)
  const handoffPackage = ref<AiCodingHandoffPackage | null>(null)
  const selectedFinding = ref<PageAnalysisFinding | null>(null)
  const manualPage = ref<ProjectPage | null>(null)
  const readinessPage = ref<ProjectPage | null>(null)
  const readinessResult = ref<PageIntegrationReadiness | null>(null)
  const readinessLoading = ref(false)
  const journeyBusy = ref(false)
  const retargetConfirming = ref(false)
  const analysisRecommendationVisible = ref(false)
  const pageInfoVisible = ref(false)
  const historyVisible = ref(false)
  const publishConfirmVisible = ref(false)
  const publishReviewLoading = ref(false)
  const publishResult = ref<WorkflowEngineeringDraftResult | null>(null)
  const acceptanceDialogVisible = ref(false)
  const acceptanceTargetPage = ref<ProjectPage | null>(null)
  const acceptanceTargetWorkflow = ref<PublishedPageWorkflow | null>(null)

  const selectedPageReadiness = computed(() => (
    readinessPage.value?.id === selectedPage.value?.id ? readinessResult.value : null
  ))

  const acceptanceModelReadiness = computed(() => (
    readinessPage.value?.id === acceptanceTargetPage.value?.id
      ? readinessResult.value?.items.find((item) => item.key === 'AGENT_MODEL_RUNTIME_READY') || null
      : null
  ))

  let implementationTaskDetailLoadSequence = 0

  async function loadImplementationTaskDetail(taskId: string) {
    const loadSequence = ++implementationTaskDetailLoadSequence
    implementationTaskDetailLoading.value = true
    try {
      await loadTaskDetail(taskId)
    } catch (error) {
      if (loadSequence === implementationTaskDetailLoadSequence) {
        ElMessage.error((error as Error).message || '加载 AI 实施详情失败')
      }
    } finally {
      if (loadSequence === implementationTaskDetailLoadSequence) {
        implementationTaskDetailLoading.value = false
      }
    }
  }

  const scanTaskForm = reactive<{
    provider: AiCodingExecutorProvider
    executionMode: AiCodingExecutionMode
    title: string
    objective: string
  }>({
    provider: 'CODEX',
    executionMode: 'EXTERNAL_CLIENT',
    title: '',
    objective: '',
  })

  const taskForm = reactive<{
    mode: TaskMode
    pageId: number | null
    taskType: PageAiCodingTaskCommand['taskKind']
    provider: AiCodingExecutorProvider
    executionMode: AiCodingExecutionMode
    title: string
    objective: string
    workflow: PublishedPageWorkflow | null
  }>({
    mode: 'TARGET',
    pageId: null,
    taskType: 'CODE_IMPLEMENTATION',
    provider: 'CODEX',
    executionMode: 'EXTERNAL_CLIENT',
    title: '',
    objective: '',
    workflow: null,
  })

  watch(
    [() => taskForm.taskType, () => taskForm.pageId],
    ([taskType, pageId]) => {
      if (!taskForm.workflow) return
      const page = pages.value.find((item) => item.id === pageId)
      if (taskType !== 'BROWSER_ACCEPTANCE' || page?.pageKey !== taskForm.workflow.pageKey) {
        taskForm.workflow = null
      }
    },
  )

  watch(
    () => taskForm.executionMode,
    (mode) => {
      if (mode === 'MANAGED_SANDBOX') taskForm.provider = 'CODEX'
    },
  )

  watch(
    () => scanTaskForm.executionMode,
    (mode) => {
      if (mode === 'MANAGED_SANDBOX') scanTaskForm.provider = 'CODEX'
    },
  )

  watch(
    [sourceDialogVisible, taskDialogVisible, handoffDialogVisible],
    ([sourceOpen, taskOpen, handoffOpen], [wasSourceOpen, wasTaskOpen, wasHandoffOpen]) => {
      if ((wasSourceOpen || wasTaskOpen || wasHandoffOpen) && !sourceOpen && !taskOpen && !handoffOpen) {
        handoffPackage.value = null
      }
    },
  )

  watch(projectCode, () => {
    handoffPackage.value = null
    handoffDialogVisible.value = false
    taskDialogVisible.value = false
    sourceDialogVisible.value = false
    void loadAll()
  }, { immediate: true })

  function resetScanTaskForm() {
    Object.assign(scanTaskForm, {
      provider: 'CODEX',
      executionMode: 'EXTERNAL_CLIENT',
      title: pageMap.value.scanned ? '增量更新页面地图' : '扫描项目并建立页面地图',
      objective: pageMap.value.scanned
        ? '基于当前分支增量同步业务模块、路由、页面组件和直接关联 API。'
        : '扫描当前项目，建立业务模块、路由、页面组件和直接关联 API 的页面地图。',
    })
  }

  function openPageSourceDialog(page?: ProjectPage) {
    manualPage.value = page || null
    sourceDialogTab.value = page ? 'manual' : 'scan'
    sourceDialogStage.value = 'FORM'
    resetScanTaskForm()
    sourceDialogVisible.value = true
  }

  function openPageDetail(page: ProjectPage) {
    selectedPageId.value = page.id
    detailCapabilityWorkspace.value = defaultDetailCapabilityWorkspace(page)
    detailDebugActionId.value = null
    setInitializedDetailWorkspacePageId(page.id)
    return router.push({
      name: 'PageAssistantWizard',
      params: { projectCode: projectCode.value },
      query: { ...route.query, pageId: String(page.id) },
    })
  }

  function closePageDetail() {
    detailCapabilityWorkspace.value = 'goals'
    detailDebugActionId.value = null
    const query = { ...route.query }
    delete query.pageId
    router.push({
      name: 'PageAssistantWizard',
      params: { projectCode: projectCode.value },
      query,
    })
  }

  function editPageFromDetail(page: ProjectPage) {
    pageInfoVisible.value = false
    openPageSourceDialog(page)
  }

  function analyzePageFromDetail(page: ProjectPage) {
    selectedPageId.value = page.id
    analysisRecommendationVisible.value = true
  }

  function openPageInformation(page: ProjectPage) {
    selectedPageId.value = page.id
    pageInfoVisible.value = true
  }

  async function loadPageReadiness(page: ProjectPage) {
    readinessPage.value = page
    readinessResult.value = null
    readinessLoading.value = true
    try {
      readinessResult.value = await checkPageReadiness(page)
      return readinessResult.value
    } catch (error) {
      ElMessage.error((error as Error).message || '页面接入检查失败')
      return null
    } finally {
      readinessLoading.value = false
    }
  }

  async function checkReadinessFromDetail(page: ProjectPage) {
    detailCapabilityWorkspace.value = 'diagnostics'
    await loadPageReadiness(page)
  }

  async function openInlineDiagnostics(page: ProjectPage) {
    selectedPageId.value = page.id
    if (detailPageId.value !== page.id) await openPageDetail(page)
    detailCapabilityWorkspace.value = 'diagnostics'
    await loadPageReadiness(page)
  }

  async function openInlineDebugWorkspace(page: ProjectPage, action?: ProjectPageAction | null) {
    selectedPageId.value = page.id
    if (detailPageId.value !== page.id) await openPageDetail(page)
    detailDebugActionId.value = action?.id || page.actions[0]?.id || null
    detailCapabilityWorkspace.value = 'debug'
  }

  function openJourneyHistory(page: ProjectPage) {
    selectedPageId.value = page.id
    historyVisible.value = true
  }

  function openJourneyOnline(_workflow: PublishedPageWorkflow) {
    closePageDetail()
    activeTab.value = 'online'
  }

  function openOnboardingWorkbench(moduleKey?: string) {
    if (!projectCode.value) return
    const query = moduleKey ? { expandModule: moduleKey } : undefined
    void router.push({
      name: 'SdkAccessWizard',
      params: { projectCode: projectCode.value },
      query,
    })
  }

  async function refreshPageAccessCenter() {
    try {
      await Promise.all([refreshPages(), refreshTasks()])
    } catch (error) {
      ElMessage.error((error as Error).message || '刷新页面接入状态失败')
    }
  }

  function implementationGoalSelection(page: ProjectPage, draft: PageImplementationGoalDraft) {
    return buildPageImplementationGoalSelection(
      findings.value.filter((item) => item.pageId === page.id),
      draft,
    )
  }

  async function syncImplementationGoalStatuses(
    page: ProjectPage,
    selection: PageImplementationGoalSelection,
  ) {
    const selectedIds = new Set(selection.findingIds)
    const pageFindings = findings.value.filter((item) => item.pageId === page.id)
    for (const finding of pageFindings) {
      const nextStatus = selectedIds.has(finding.id) ? 'KEPT' : 'UNREAD'
      if (finding.status === nextStatus || (finding.status === 'IGNORED' && nextStatus === 'UNREAD')) {
        continue
      }
      await changeFindingStatus(finding.id, nextStatus)
    }
  }

  function setTaskHandoff(handoff: AiCodingHandoffPackage) {
    handoffPackage.value = handoff
  }

  function showTaskHandoff(handoff: AiCodingHandoffPackage) {
    setTaskHandoff(handoff)
    handoffDialogVisible.value = true
  }

  async function openTaskDetail(task: AiCodingTask | string) {
    taskDrawerVisible.value = true
    taskDetailLoading.value = true
    try {
      const taskId = typeof task === 'string' ? task : task.taskId
      await loadTaskDetail(taskId)
    } catch (error) {
      ElMessage.error((error as Error).message || '加载任务详情失败')
      taskDrawerVisible.value = false
    } finally {
      taskDetailLoading.value = false
    }
  }

  async function createJourneyActivity(command: PageAiCodingTaskCommand) {
    const originProjectCode = projectCode.value
    journeyBusy.value = true
    try {
      const result = await createTask(command)
      if (originProjectCode !== projectCode.value) return
      if (result.handoff) {
        showTaskHandoff(result.handoff)
      } else {
        ElMessage.success('隔离执行已启动，可在任务详情查看进度与证据')
        await openTaskDetail(result.task)
      }
    } catch (error) {
      ElMessage.error((error as Error).message || '创建页面接入活动失败')
    } finally {
      journeyBusy.value = false
    }
  }

  async function createAcceptanceActivity(
    page: ProjectPage,
    workflow: PublishedPageWorkflow,
    confirmationCompleted = false,
  ) {
    if (!confirmationCompleted) {
      try {
        await ElMessageBox.confirm(
          `将锁定「${pageWorkbenchPageName(page)}」、${workflow.workflowName} ${workflow.workflowVersion}，并要求 AI 在真实业务页面验证可见结果与 Trace。是否开始？`,
          '开始真实业务验收',
          {
            type: 'warning',
            confirmButtonText: '确认并生成领取码',
            cancelButtonText: '取消',
          },
        )
      } catch {
        return
      }
    }
    await createJourneyActivity({
      page,
      workflow,
      taskKind: 'BROWSER_ACCEPTANCE',
      executorProvider: 'CODEX',
      title: `真实验收：${pageWorkbenchPageName(page)}`,
      objective: `在真实业务页面中验收 ${workflow.workflowName}（${workflow.workflowVersion}）的页面交互、业务请求、可见结果和对应 Trace。`,
    })
  }

  async function openAcceptancePreparation(page: ProjectPage, workflow: PublishedPageWorkflow) {
    selectedPageId.value = page.id
    acceptanceTargetPage.value = page
    acceptanceTargetWorkflow.value = workflow
    acceptanceDialogVisible.value = true
    await loadPageReadiness(page)
  }

  function openModelCenterFromAcceptance() {
    acceptanceDialogVisible.value = false
    void router.push({ name: 'ModelInstances' })
  }

  async function confirmAcceptanceActivity(page: ProjectPage, workflow: PublishedPageWorkflow) {
    await createAcceptanceActivity(page, workflow, true)
    acceptanceDialogVisible.value = false
  }

  async function createAnalysisRecommendation(page: ProjectPage) {
    analysisRecommendationVisible.value = false
    await createJourneyActivity({
      page,
      taskKind: 'PAGE_READONLY_ANALYSIS',
      executorProvider: 'CODEX',
      title: `分析${pageWorkbenchPageName(page)}`,
      objective: `只读分析${pageWorkbenchPageName(page)}当前可改进或可自动化的页面交互，并给出最多 3 条有真实代码、API、权限或交互依据的结果；不要修改代码，也不要自动加入实施目标。`,
    })
  }

  async function retryJourneyTask(page: ProjectPage, journey: PageAccessJourney) {
    const previous = tasks.value.find((item) => item.taskId === journey.activeTaskId)
    if (!previous) {
      ElMessage.error('上一次活动详情不可用，请刷新页面接入状态后重试')
      return
    }
    if (previous.taskKind === 'BROWSER_ACCEPTANCE') {
      const workflow = published.value.find((item) => item.workflowId === journey.workflowId)
        || published.value.find((item) => item.pageKey === page.pageKey)
      if (workflow) void openAcceptancePreparation(page, workflow)
      else ElMessage.error('当前页面的已发布工作流不可用，无法重新锁定验收版本')
      return
    }
    if (!isPageAiCodingTaskKind(previous.taskKind)) {
      ElMessage.error('上一次活动类型当前不支持从页面接入中心重新发起')
      return
    }
    try {
      await ElMessageBox.confirm(
        `将按上一次活动的目标重新发起「${previous.title}」，原活动记录会继续保留。是否继续？`,
        '重新发起页面接入活动',
        {
          type: 'warning',
          confirmButtonText: '确认重新发起',
          cancelButtonText: '取消',
        },
      )
    } catch {
      return
    }
    await createJourneyActivity({
      page,
      taskKind: previous.taskKind,
      executorProvider: previous.executorProvider,
      title: `重试：${previous.title}`,
      objective: previous.objective,
      goalSelection: previous.taskKind === 'CODE_IMPLEMENTATION'
        ? readPageImplementationGoalSelection(
            previous,
            findings.value.filter((item) => item.pageId === page.id),
          )
        : undefined,
    })
  }

  function workflowEngineeringResult(detail: AiCodingTaskDetail | null): WorkflowEngineeringDraftResult | null {
    if (detail?.task.taskKind !== 'WORKFLOW_ENGINEERING') return null
    const artifacts = [...(detail.artifacts || [])].reverse()
    for (const artifact of artifacts) {
      if (artifact.processingStatus !== 'APPLIED' || !artifact.applicationResult) continue
      const value = artifact.applicationResult as {
        workflowEngineering?: WorkflowEngineeringDraftResult
      }
      if (value.workflowEngineering?.workflow?.id) return value.workflowEngineering
    }
    return null
  }

  async function openPublishConfirmation(page: ProjectPage, journey: PageAccessJourney) {
    if (!journey.activeTaskId) {
      ElMessage.error('当前页面没有可供审阅的工作流建设活动')
      return
    }
    selectedPageId.value = page.id
    publishReviewLoading.value = true
    publishResult.value = null
    try {
      const detail = await loadTaskDetail(journey.activeTaskId)
      const result = workflowEngineeringResult(detail)
      if (!result) {
        ElMessage.warning('当前活动还没有已应用的页面助手草稿，请先在活动详情中完成审阅')
        taskDrawerVisible.value = true
        return
      }
      publishResult.value = result
      publishConfirmVisible.value = true
    } catch (error) {
      ElMessage.error((error as Error).message || '读取页面助手草稿失败')
    } finally {
      publishReviewLoading.value = false
    }
  }

  async function handleJourneyAction(
    page: ProjectPage,
    journey: PageAccessJourney,
    draft?: PageImplementationGoalDraft,
  ) {
    if (['SELECT_GOAL', 'START_IMPLEMENTATION'].includes(journey.nextAction.code)) {
      if (draft === undefined) {
        openPageDetail(page)
        return
      }
      const goalSelection = implementationGoalSelection(page, draft)
      if (journey.nextAction.code === 'SELECT_GOAL' && !goalSelection.items.length) {
        openPageDetail(page)
        return
      }
      await createJourneyActivity({
        page,
        taskKind: 'CODE_IMPLEMENTATION',
        executorProvider: 'CODEX',
        title: `接入：${pageWorkbenchPageName(page)}`,
        objective: pageImplementationObjective(goalSelection),
        goalSelection,
      })
      return
    }
    if (journey.nextAction.code === 'RETRY_TASK') {
      await retryJourneyTask(page, journey)
      return
    }
    if (journey.nextAction.code === 'OPEN_TASK') {
      if (journey.activeTaskId) await openTaskDetail(journey.activeTaskId)
      return
    }
    if (journey.nextAction.code === 'PUBLISH_WORKFLOW') {
      await openPublishConfirmation(page, journey)
      return
    }
    if (journey.nextAction.code === 'CHECK_PAGE_ACTIONS') {
      await openInlineDiagnostics(page)
      return
    }
    if (journey.nextAction.code === 'START_WORKFLOW_ENGINEERING') {
      await createJourneyActivity({
        page,
        taskKind: 'WORKFLOW_ENGINEERING',
        executorProvider: 'CODEX',
        title: `生成页面助手：${pageWorkbenchPageName(page)}`,
        objective: `基于当前已登记的页面操作（${page.actions.map((item) => item.actionKey).join('、')}）生成 PAGE_ASSISTANT 工作流草稿并完成确定性校验；不要自动发布或接入智能体。`,
      })
      return
    }
    if (['START_ACCEPTANCE', 'RETRY_ACCEPTANCE'].includes(journey.nextAction.code)) {
      const workflow = published.value.find((item) => item.workflowId === journey.workflowId)
        || published.value.find((item) => item.pageKey === page.pageKey)
      if (workflow) void openAcceptancePreparation(page, workflow)
      else ElMessage.error('当前页面的已发布工作流不可用，无法锁定验收版本')
      return
    }
    if (journey.nextAction.code === 'VIEW_ONLINE') {
      closePageDetail()
      activeTab.value = 'online'
      return
    }
    if (journey.nextAction.code === 'VIEW_PAGE_CAPABILITIES') {
      selectedPageId.value = page.id
      if (detailPageId.value !== page.id) await openPageDetail(page)
      detailCapabilityWorkspace.value = 'actions'
      return
    }
    if (journey.nextAction.code === 'OPEN_ONBOARDING_WORKBENCH') {
      openOnboardingWorkbench(page.moduleKey)
      return
    }
    if (journey.nextAction.code === 'REFRESH_STATUS') {
      await refreshAccessCenter()
    }
  }

  async function handleImplementationRetarget(
    page: ProjectPage,
    _journey: PageAccessJourney,
    draft: PageImplementationGoalDraft,
  ) {
    if (
      journeyBusy.value
      || retargetConfirming.value
      || tasksLoading.value
      || selectedPageTasksLoadError.value
      || _journey.status === 'UNAVAILABLE'
    ) return
    const originProjectCode = projectCode.value
    const currentTask = getPageImplementationTask(availableGoalTasks.value, page.pageKey)
    const activeTasks = getPageActiveTasks(availableGoalTasks.value, page.pageKey)
    const goalSelection = implementationGoalSelection(page, draft)
    if (!goalSelection.items.length) {
      ElMessage.warning('请至少保留一个接入目标')
      return
    }
    retargetConfirming.value = true
    try {
      await ElMessageBox.confirm(
        `${activeTasks.length
          ? `将取消当前页面仍在进行的 ${activeTasks.length} 个活动（${activeTasks.map((task) => task.title).join('、')}），再`
          : '将'}按调整后的 ${goalSelection.items.length} 个目标创建新的代码实施活动。原活动记录继续保留；已发布版本需重新发布和验收后才会更新。`,
        '确认调整接入目标',
        {
          type: 'warning',
          confirmButtonText: '确认并重新实施',
          cancelButtonText: '继续调整',
        },
      )
    } catch {
      return
    } finally {
      retargetConfirming.value = false
    }

    if (originProjectCode !== projectCode.value || selectedPageId.value !== page.id) return

    journeyBusy.value = true
    try {
      await refreshTasks()
      if (originProjectCode !== projectCode.value || selectedPageId.value !== page.id) return
      if (selectedPageTasksLoadError.value) throw new Error(selectedPageTasksLoadError.value)
      const latestActiveTasks = getPageActiveTasks(availableGoalTasks.value, page.pageKey)
      if (
        getPageImplementationTask(availableGoalTasks.value, page.pageKey)?.taskId !== currentTask?.taskId
        || latestActiveTasks.some((task) => !activeTasks.some((previous) => previous.taskId === task.taskId))
      ) {
        ElMessage.warning('当前页面活动已变化，请重新确认接入目标')
        return
      }
      for (const task of latestActiveTasks) {
        if (originProjectCode !== projectCode.value || selectedPageId.value !== page.id) return
        await cancelTask(task.taskId)
      }
      if (originProjectCode !== projectCode.value || selectedPageId.value !== page.id) return
      const result = await createTask({
        page,
        taskKind: 'CODE_IMPLEMENTATION',
        executorProvider: currentTask?.executorProvider || 'CODEX',
        title: `重新接入：${pageWorkbenchPageName(page)}`,
        objective: pageImplementationObjective(goalSelection),
        goalSelection,
      })
      if (originProjectCode !== projectCode.value || selectedPageId.value !== page.id) return
      if (result.handoff) {
        showTaskHandoff(result.handoff)
      } else {
        ElMessage.success('隔离执行已启动，可在任务详情查看进度与证据')
        await openTaskDetail(result.task)
      }
      try {
        await syncImplementationGoalStatuses(page, goalSelection)
      } catch (error) {
        ElMessage.warning(
          `新活动已创建且目标快照已保留，但目标选择状态同步失败：${(error as Error).message || '未知错误'}`,
        )
      }
    } catch (error) {
      ElMessage.error((error as Error).message || '重新创建 AI 实施活动失败')
    } finally {
      journeyBusy.value = false
    }
  }

  function openTaskComposer(composerOptions?: {
    page?: ProjectPage | null
    taskType?: PageAiCodingTaskCommand['taskKind']
    mode?: TaskMode
    title?: string
    objective?: string
    workflow?: PublishedPageWorkflow | null
  }) {
    const page = composerOptions?.page === undefined ? selectedPage.value : composerOptions.page
    Object.assign(taskForm, {
      mode: composerOptions?.mode || 'TARGET',
      pageId: page?.id || null,
      taskType: composerOptions?.taskType || 'CODE_IMPLEMENTATION',
      provider: 'CODEX',
      executionMode: 'EXTERNAL_CLIENT',
      title: composerOptions?.title || '',
      objective: composerOptions?.objective || '',
      workflow: composerOptions?.workflow || null,
    })
    taskDialogStage.value = 'FORM'
    taskDialogVisible.value = true
  }

  function openFindingTask(finding: PageAnalysisFinding) {
    const page = pages.value.find((item) => item.id === finding.pageId) || null
    const findingTitle = pageWorkbenchHumanText(finding.title, '当前页面分析结果')
    openTaskComposer({
      page,
      taskType: 'CODE_IMPLEMENTATION',
      mode: 'TARGET',
      title: `实施：${findingTitle}`,
      objective: [
        pageWorkbenchHumanText(
          finding.implementationReference || finding.title,
          '按照当前已保留的页面分析结果完成实施。',
        ),
        finding.acceptanceCriteria
          ? `验收条件：${pageWorkbenchHumanText(
              finding.acceptanceCriteria,
              '完成相关测试和真实浏览器自检。',
            )}`
          : '',
      ]
        .filter(Boolean)
        .join('\n'),
    })
  }

  function changeTaskMode(mode: TaskMode) {
    taskForm.mode = mode
    if (mode === 'ANALYZE') {
      taskForm.taskType = 'PAGE_READONLY_ANALYSIS'
      const page = pages.value.find((item) => item.id === taskForm.pageId)
      if (!taskForm.title && page) {
        taskForm.title = `分析${pageWorkbenchPageName(page)}`
      }
      if (!taskForm.objective && page) {
        taskForm.objective = `只读分析${pageWorkbenchPageName(page)}当前可改进或可自动化的页面交互，并给出最多 3 条有依据的结果。`
      }
    } else if (taskForm.taskType === 'PAGE_READONLY_ANALYSIS') {
      taskForm.taskType = 'CODE_IMPLEMENTATION'
      taskForm.title = ''
      taskForm.objective = ''
    }
  }

  async function submitManualPage(request: ManualProjectPageRequest) {
    manualSubmitting.value = true
    try {
      await addManualPage(request)
      sourceDialogVisible.value = false
    } catch (error) {
      ElMessage.error((error as Error).message || '保存页面失败')
    } finally {
      manualSubmitting.value = false
    }
  }

  function openWorkflowStudio(result: WorkflowEngineeringDraftResult) {
    router.push({
      name: 'WorkflowStudio',
      params: { workflowId: result.workflow.id },
    })
  }

  async function deliverWorkflow(
    result: WorkflowEngineeringDraftResult,
    confirmationCompleted = false,
    replaceWorkflowId: string | null = result.replaceWorkflowId || null,
  ) {
    const task = selectedTaskDetail.value?.task
    if (!task || task.taskId !== result.taskId) return
    if (!confirmationCompleted) {
      publishResult.value = result
      publishConfirmVisible.value = true
      return
    }
    taskDetailLoading.value = true
    try {
      const delivered = await deliverWorkflowTask(task.taskId, {
        pageKey: result.pageKey,
        version: 'v1.0.0',
        publishedBy: 'ReachAI Page Workbench',
        replaceWorkflowId,
      })
      ElMessage.success(`${delivered.workflowName} ${delivered.workflowVersion} 已发布并接入页面副驾驶`)
      taskDrawerVisible.value = false
      publishConfirmVisible.value = false
      if (!detailMode.value) {
        activeTab.value = 'online'
      }
    } catch (error) {
      ElMessage.error((error as Error).message || '工作流发布接入失败')
    } finally {
      taskDetailLoading.value = false
    }
  }

  async function confirmWorkflowDelivery(
    result: WorkflowEngineeringDraftResult,
    replaceWorkflowId: string | null,
  ) {
    await deliverWorkflow(result, true, replaceWorkflowId)
  }

  async function submitPageMapScan() {
    if (!scanTaskForm.objective.trim()) {
      ElMessage.warning('请填写这次扫描任务的目标')
      return
    }
    const originProjectCode = projectCode.value
    scanSubmitting.value = true
    try {
      const result = await createTask({
        taskKind: 'PAGE_MAP_SCAN',
        executorProvider: scanTaskForm.provider,
        executionMode: scanTaskForm.executionMode,
        title: scanTaskForm.title.trim() || '扫描项目并建立页面地图',
        objective: scanTaskForm.objective.trim(),
      })
      if (originProjectCode !== projectCode.value) return
      if (result.handoff) {
        setTaskHandoff(result.handoff)
        sourceDialogStage.value = 'HANDOFF'
      } else {
        sourceDialogVisible.value = false
        ElMessage.success('页面扫描已进入隔离执行')
        await openTaskDetail(result.task)
      }
    } catch (error) {
      ElMessage.error((error as Error).message || '创建页面地图扫描任务失败')
    } finally {
      scanSubmitting.value = false
    }
  }

  async function submitTask() {
    const effectiveType = taskForm.mode === 'ANALYZE' ? 'PAGE_READONLY_ANALYSIS' : taskForm.taskType
    if (effectiveType !== 'PAGE_MAP_SCAN' && !taskForm.pageId) {
      ElMessage.warning('请选择当前任务关联的页面')
      return
    }
    if (!taskForm.objective.trim()) {
      ElMessage.warning('请填写这次任务的目标')
      return
    }
    const originProjectCode = projectCode.value
    taskSubmitting.value = true
    try {
      const result = await createTask({
        page: pages.value.find((page) => page.id === taskForm.pageId) || null,
        taskKind: effectiveType,
        executorProvider: taskForm.provider,
        executionMode: taskForm.executionMode,
        title: taskForm.title.trim() || 'AI 编程任务',
        objective: taskForm.objective.trim(),
        workflow: effectiveType === 'BROWSER_ACCEPTANCE' ? taskForm.workflow : null,
      })
      if (originProjectCode !== projectCode.value) return
      if (result.handoff) {
        setTaskHandoff(result.handoff)
        taskDialogStage.value = 'HANDOFF'
      } else {
        taskDialogVisible.value = false
        ElMessage.success('隔离执行已启动')
        await openTaskDetail(result.task)
      }
    } catch (error) {
      ElMessage.error((error as Error).message || '创建 AI 编程任务失败')
    } finally {
      taskSubmitting.value = false
    }
  }

  async function reopenTaskHandoff(taskId: string) {
    const originProjectCode = projectCode.value
    try {
      const result = await loadHandoffPrompt(taskId)
      if (originProjectCode !== projectCode.value) return
      taskDrawerVisible.value = false
      showTaskHandoff(result)
    } catch (error) {
      ElMessage.error((error as Error).message || '生成任务领取码失败')
    }
  }

  async function updateFindingStatus(finding: PageAnalysisFinding, status: AnalysisFindingStatus) {
    try {
      const updated = await changeFindingStatus(finding.id, status)
      if (selectedFinding.value?.id === updated.id) selectedFinding.value = updated
      ElMessage.success(status === 'KEPT' ? '分析结果已保留' : '分析结果已忽略')
    } catch (error) {
      ElMessage.error((error as Error).message || '更新分析结果失败')
    }
  }

  function openFindingDetail(finding: PageAnalysisFinding) {
    selectedFinding.value = finding
    findingDrawerVisible.value = true
  }

  async function handleTaskAnswer(taskId: string, questionId: string, answer: string) {
    taskDetailLoading.value = true
    try {
      await answerQuestion(taskId, questionId, answer)
    } catch (error) {
      ElMessage.error((error as Error).message || '回答写回失败')
    } finally {
      taskDetailLoading.value = false
    }
  }

  async function handleTaskRefresh(taskId: string) {
    taskDetailLoading.value = true
    try {
      await loadTaskDetail(taskId)
      await refreshTasks()
    } catch (error) {
      ElMessage.error((error as Error).message || '刷新任务详情失败')
    } finally {
      taskDetailLoading.value = false
    }
  }

  async function handleTaskAcceptance(taskId: string, passed: boolean, message: string) {
    taskDetailLoading.value = true
    try {
      await finishTaskAcceptance(taskId, passed, message)
    } catch (error) {
      ElMessage.error((error as Error).message || '写入验收结果失败')
    } finally {
      taskDetailLoading.value = false
    }
  }

  async function handleTaskVerification(taskId: string) {
    taskDetailLoading.value = true
    try {
      const result = await verifyTaskAcceptanceReadiness(taskId)
      ElMessage[result.acceptanceReady ? 'success' : 'warning'](
        result.acceptanceReady
          ? '平台验证已通过，现在可以验收'
          : `仍有 ${result.blockers.length} 项未通过平台验证`,
      )
    } catch (error) {
      ElMessage.error((error as Error).message || '平台验证失败')
    } finally {
      taskDetailLoading.value = false
    }
  }

  async function handleTaskCancel(taskId: string) {
    taskDetailLoading.value = true
    try {
      await cancelTask(taskId)
    } catch (error) {
      ElMessage.error((error as Error).message || '取消任务失败')
    } finally {
      taskDetailLoading.value = false
    }
  }

  async function startPublishedAcceptance(workflow: PublishedPageWorkflow) {
    const page = pages.value.find((item) => item.pageKey === workflow.pageKey)
    if (!page) {
      ElMessage.error('发布绑定的页面不在当前页面地图中，无法发起验收')
      return
    }
    await openAcceptancePreparation(page, workflow)
  }

  function openPublishedRun(workflow: PublishedPageWorkflow) {
    if (!workflow.latestTraceId) return
    router.push({ name: 'RunOpsDetail', params: { traceId: workflow.latestTraceId } })
  }

  async function refreshWorkbenchStatus() {
    try {
      await loadAll()
      if (loadError.value) {
        ElMessage.error(loadError.value)
        return
      }
      const currentDetailPage = detailPageId.value == null
        ? null
        : pages.value.find((page) => page.id === detailPageId.value) || null
      if (currentDetailPage) {
        selectedPageId.value = currentDetailPage.id
        if (selectedJourney.value?.activeTaskId && !selectedPageTask.value) {
          await loadImplementationTaskDetail(selectedJourney.value.activeTaskId)
        }
        await loadPageReadiness(currentDetailPage)
      }
      ElMessage.success('已刷新当前项目的真实状态')
    } catch (error) {
      ElMessage.error((error as Error).message || '刷新当前项目状态失败')
    }
  }

  return {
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
    openTaskComposer,
    openFindingTask,
    changeTaskMode,
    submitManualPage,
    openWorkflowStudio,
    deliverWorkflow,
    confirmWorkflowDelivery,
    submitPageMapScan,
    submitTask,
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
  }
}
