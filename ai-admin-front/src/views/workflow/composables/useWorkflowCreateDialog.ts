import { computed, reactive, ref, watch, type ComputedRef } from 'vue'
import type { Router } from 'vue-router'
import { ElMessage } from 'element-plus'
import { createWorkflow } from '@/api/workflow'
import type { WorkflowWorkingCopyInput } from '@/types/workflow'
import type { ScanProject } from '@/types/scanProject'
import { WORKFLOW_TEMPLATES, templateDocuments } from '@/utils/workflowTemplates'
import {
  WORKFLOW_FILE_FORMAT,
  WORKFLOW_FILE_VERSION,
  parseWorkflowFile,
  stripEnvironmentBindings,
  workflowDependencies,
  type WorkflowFile,
} from '@/utils/workflowExchange'
import { convertForeignWorkflow, type ForeignImportReport } from '@/utils/workflowForeignImport'
import { PLATFORM_PERMISSION_WORKFLOW_WRITE } from '@/auth/platformAccess'
import { platformSessionId } from '@/auth/platformSession'
import type { usePageProjectScope } from '@/composables/usePageProjectScope'
import type {
  ProjectScopeQueryReference,
  ResolvedProjectScope,
  ResolvedProjectScopeSuccess,
} from '@/utils/projectScope'

type WorkflowCreateScopeSnapshot = {
  requestKey: string
  sessionId: string
  reference: ProjectScopeQueryReference
  resolution: ResolvedProjectScopeSuccess
}

type WorkflowCreateProjectIdentity = {
  id: number
  projectCode: string
}

export interface WorkflowCreateFormState {
  name: string
  keySlug: string
  projectId: number | null
  workflowKind: string
  description: string
  templateKey: string
}

export function useWorkflowCreateDialog(options: {
  router: Router
  pageProjectScope: NonNullable<ReturnType<typeof usePageProjectScope>>
  canCreateIndependentWorkflow: ComputedRef<boolean>
  canCreateWorkflowInCurrentScope: ComputedRef<boolean>
  canUseWorkflowPermission: (permission: string, projectCode?: string | null) => boolean
  isUnmounted: () => boolean
}) {
  const {
    router,
    pageProjectScope,
    canCreateIndependentWorkflow,
    canCreateWorkflowInCurrentScope,
    canUseWorkflowPermission,
    isUnmounted,
  } = options

  const creating = ref(false)
  const createDialogVisible = ref(false)
  const createCatalogRetrying = ref(false)
  const importInputRef = ref<HTMLInputElement | null>(null)
  const importedFile = ref<WorkflowFile | null>(null)
  const importReport = ref<ForeignImportReport | null>(null)
  const createScopeSnapshot = ref<WorkflowCreateScopeSnapshot | null>(null)
  const createTargetIdentity = ref<WorkflowCreateProjectIdentity | null>(null)

  const createForm = reactive<WorkflowCreateFormState>({
    name: '',
    keySlug: '',
    projectId: null,
    workflowKind: 'GENERAL',
    description: '',
    templateKey: '',
  })

  const selectedTemplate = computed(() => (
    WORKFLOW_TEMPLATES.find((item) => item.key === createForm.templateKey) || null
  ))

  const importDependencyLines = computed(() => {
    const deps = importedFile.value?.dependencies
    if (!deps) return []
    const lines: string[] = []
    if (deps.tools.length) lines.push(`业务能力：${deps.tools.join('、')}`)
    if (deps.knowledgeBases.length) lines.push(`知识库：${deps.knowledgeBases.join('、')}`)
    if (deps.subWorkflows.length) lines.push(`子流程：${deps.subWorkflows.join('、')}`)
    return lines
  })

  watch(createDialogVisible, (visible) => {
    if (!visible) {
      createScopeSnapshot.value = null
      createTargetIdentity.value = null
    }
  })

  function selectTemplate(key: string) {
    const previous = selectedTemplate.value
    createForm.templateKey = key
    const next = selectedTemplate.value
    if (!createForm.name.trim() || createForm.name === previous?.name) createForm.name = next?.name || ''
    if (!createForm.description.trim() || createForm.description === previous?.description) {
      createForm.description = next?.description || ''
    }
  }

  async function handleImportFile(event: Event) {
    const input = event.target as HTMLInputElement
    const file = input.files?.[0]
    input.value = ''
    if (!file) return
    await importWorkflowFile(file)
  }

  async function importWorkflowFile(file: File) {
    const scope = pageProjectScope.requestKey.value
    const session = platformSessionId.value
    try {
      const content = await file.text()
      if (scope !== pageProjectScope.requestKey.value || session !== platformSessionId.value || isUnmounted()) return
      const foreign = convertForeignWorkflow(content, file.name)
      if (foreign) {
        openCreateDialog({
          format: WORKFLOW_FILE_FORMAT,
          version: WORKFLOW_FILE_VERSION,
          exportedAt: '',
          workflow: {
            name: foreign.name,
            keySlug: foreign.keySlug,
            description: foreign.description || null,
            workflowKind: 'GENERAL',
          },
          graphSpec: foreign.graphSpec,
          canvas: foreign.canvas,
          dependencies: workflowDependencies(foreign.graphSpec),
        }, foreign.report)
        return
      }
      openCreateDialog(parseWorkflowFile(content))
    } catch (error) {
      ElMessage.error(error instanceof Error ? error.message : '导入失败')
    }
  }

  function snapshotResolution(resolution: ResolvedProjectScopeSuccess): ResolvedProjectScopeSuccess {
    if (resolution.kind === 'all') return { kind: 'all' }
    return { kind: 'project', project: { ...resolution.project } }
  }

  function sameResolvedScope(current: ResolvedProjectScope | null, snapshot: ResolvedProjectScopeSuccess) {
    if (!current || (current.kind !== 'all' && current.kind !== 'project') || current.kind !== snapshot.kind) {
      return false
    }
    if (current.kind === 'all' && snapshot.kind === 'all') return true
    return current.kind === 'project'
      && snapshot.kind === 'project'
      && current.project.id === snapshot.project.id
      && current.project.projectCode === snapshot.project.projectCode
  }

  function snapshotScopeReference(reference: ProjectScopeQueryReference): ProjectScopeQueryReference {
    if (reference.kind === 'project') {
      return {
        kind: 'project',
        ...(reference.projectId !== undefined ? { projectId: reference.projectId } : {}),
        ...(reference.projectCode !== undefined ? { projectCode: reference.projectCode } : {}),
      }
    }
    if (reference.kind === 'invalid') return { kind: 'invalid', reason: reference.reason }
    return { kind: reference.kind }
  }

  function sameScopeReference(current: ProjectScopeQueryReference | null, snapshot: ProjectScopeQueryReference) {
    if (!current || current.kind !== snapshot.kind) return false
    if (current.kind === 'project' && snapshot.kind === 'project') {
      return current.projectId === snapshot.projectId && current.projectCode === snapshot.projectCode
    }
    if (current.kind === 'invalid' && snapshot.kind === 'invalid') return current.reason === snapshot.reason
    return true
  }

  const createProjectOptions = computed(() => {
    const snapshot = createScopeSnapshot.value
    if (!snapshot) return [] as ScanProject[]
    const readableProjects = pageProjectScope.readableProjects.value
      .filter((project) => Boolean(project.projectCode?.trim()))
      .filter((project) => canUseWorkflowPermission(PLATFORM_PERMISSION_WORKFLOW_WRITE, project.projectCode))
    const snapRes = snapshot.resolution
    if (snapRes.kind === 'project') {
      return readableProjects.filter((project) => (
        project.id === snapRes.project.id && project.projectCode?.trim() === snapRes.project.projectCode
      ))
    }
    return readableProjects
  })

  const createTargetProject = computed(() => (
    createForm.projectId === null
      ? null
      : pageProjectScope.readableProjects.value.find((project) => project.id === createForm.projectId) || null
  ))

  const createScopeAddressIsCurrent = computed(() => {
    const snapshot = createScopeSnapshot.value
    return Boolean(
      createDialogVisible.value
        && snapshot
        && !isUnmounted()
        && platformSessionId.value === snapshot.sessionId
        && pageProjectScope.isActive.value
        && sameScopeReference(pageProjectScope.reference.value, snapshot.reference),
    )
  })

  const createScopeIsCurrent = computed(() => {
    if (!createScopeAddressIsCurrent.value) return false
    if (pageProjectScope.isCatalogLoading.value || pageProjectScope.hasCatalogError.value) return true
    return pageProjectScope.requestKey.value === createScopeSnapshot.value!.requestKey
      && sameResolvedScope(pageProjectScope.resolution.value, createScopeSnapshot.value!.resolution)
  })

  const createTargetIdentityMatches = computed(() => {
    const identity = createTargetIdentity.value
    const project = createTargetProject.value
    return Boolean(
      identity && project && project.id === identity.id && project.projectCode?.trim() === identity.projectCode,
    )
  })

  const createProjectSelectDisabled = computed(() => (
    creating.value || createScopeSnapshot.value?.resolution.kind === 'project'
  ))

  const createProjectPlaceholder = computed(() => {
    if (createScopeSnapshot.value?.resolution.kind === 'project') {
      return createTargetProject.value?.name || '当前项目'
    }
    return canCreateIndependentWorkflow.value ? '独立应用（不绑定系统）' : '请选择项目'
  })

  const createProjectHint = computed(() => {
    const snapshot = createScopeSnapshot.value
    if (!snapshot) return ''
    if (!createScopeAddressIsCurrent.value) {
      return '项目地址或登录会话已变化，请关闭此窗口后重新打开。'
    }
    if (createIndependent.value) return '创建后可查看应用 ID。调用模型前，须为该工作流授予模型使用权并在「用量与限额」配置独立限额。'
    if (pageProjectScope.isCatalogLoading.value) {
      return '正在刷新项目目录，已保留输入；完成后可继续创建。'
    }
    if (pageProjectScope.hasCatalogError.value) {
      return '项目目录暂时不可用，已保留输入；可在此重试目录后继续创建。'
    }
    if (!createScopeIsCurrent.value) {
      const currentResolution = pageProjectScope.resolution.value
      if (snapshot.resolution.kind === 'project' && currentResolution?.kind === 'blocked') {
        if (currentResolution.reason === 'project-not-found') {
          return '当前项目已不在项目目录中，请关闭窗口后重新打开。'
        }
        if (currentResolution.reason === 'invalid-reference' || currentResolution.reason === 'project-code-missing') {
          return '当前项目编码已变化或缺失，请关闭窗口后重新打开。'
        }
        if (currentResolution.reason === 'project-forbidden') {
          return '当前项目的 Workflow 范围权限已变化，请关闭窗口后重新打开。'
        }
      }
      return '项目范围已变化，请关闭此窗口后重新打开。'
    }
    if (snapshot.resolution.kind === 'project') {
      const project = createTargetProject.value
      if (!project) return '当前项目已不在项目目录中，请关闭窗口后重新打开。'
      if (project.projectCode?.trim() !== snapshot.resolution.project.projectCode) {
        return '当前项目编码已变化，请关闭窗口后重新打开。'
      }
      if (!canUseWorkflowPermission(PLATFORM_PERMISSION_WORKFLOW_WRITE, project.projectCode)) {
        return '当前项目的 Workflow 写权限已变化，请关闭窗口后重新打开。'
      }
      return `仅可创建到当前项目：${snapshot.resolution.project.name}`
    }
    if (createForm.projectId !== null) {
      if (!createTargetIdentity.value) return '请重新选择一个有 Workflow 写权限的项目。'
      if (!createTargetProject.value) return '所选项目已不在项目目录中，请重新选择项目。'
      if (!createTargetIdentityMatches.value) return '所选项目编码已变化，请重新选择项目。'
      if (!canUseWorkflowPermission(PLATFORM_PERMISSION_WORKFLOW_WRITE, createTargetProject.value.projectCode)) {
        return '所选项目的 Workflow 写权限已变化，请重新选择项目。'
      }
    }
    if (createForm.projectId != null) return '使用所选项目的资源与授权。'
    return '请选择一个有 Workflow 写权限的项目。'
  })

  const createCatalogRetryAvailable = computed(() => (
    createScopeAddressIsCurrent.value
      && (pageProjectScope.hasCatalogError.value || createCatalogRetrying.value)
  ))

  const createTargetPermissionValid = computed(() => {
    const snapshot = createScopeSnapshot.value
    if (!snapshot || !createScopeIsCurrent.value) return false
    if (snapshot.resolution.kind === 'project') {
      const project = createTargetProject.value
      return createForm.projectId === snapshot.resolution.project.id
        && project?.projectCode?.trim() === snapshot.resolution.project.projectCode
        && canUseWorkflowPermission(PLATFORM_PERMISSION_WORKFLOW_WRITE, project?.projectCode)
    }
    if (createForm.projectId === null) return canCreateIndependentWorkflow.value
    const project = createTargetProject.value
    return Boolean(
      createTargetIdentityMatches.value
        && project?.projectCode?.trim()
        && canUseWorkflowPermission(PLATFORM_PERMISSION_WORKFLOW_WRITE, project.projectCode),
    )
  })

  const createIndependent = computed(() => createScopeSnapshot.value?.resolution.kind === 'all'
    && createForm.projectId === null && canCreateIndependentWorkflow.value)

  const createSubmitDisabled = computed(() => (
    creating.value
      || !createTargetPermissionValid.value
      || (!createIndependent.value && (pageProjectScope.isCatalogLoading.value || pageProjectScope.hasCatalogError.value))
  ))

  function normalizeCreateProjectId(value: unknown): number | null {
    if (value === null || value === undefined || value === '') return null
    if (typeof value === 'number') {
      return Number.isSafeInteger(value) && value > 0 ? value : null
    }
    if (typeof value === 'string' && /^\d+$/.test(value)) {
      const projectId = Number(value)
      return Number.isSafeInteger(projectId) && projectId > 0 ? projectId : null
    }
    return null
  }

  function handleCreateProjectSelection(value: unknown) {
    if (createScopeSnapshot.value?.resolution.kind === 'project') return
    const projectId = normalizeCreateProjectId(value)
    if (projectId === null && value !== 'independent') {
      createTargetIdentity.value = null
      ElMessage.warning('请选择有效项目或独立应用')
      return
    }
    createForm.projectId = projectId
    if (projectId === null) {
      createTargetIdentity.value = null
      return
    }
    const project = pageProjectScope.readableProjects.value.find((item) => item.id === projectId)
    const projectCode = project?.projectCode?.trim()
    if (!project || !projectCode || !canUseWorkflowPermission(PLATFORM_PERMISSION_WORKFLOW_WRITE, projectCode)) {
      createTargetIdentity.value = null
      return
    }
    createTargetIdentity.value = { id: project.id, projectCode }
  }

  async function retryCreateCatalog() {
    if (!createCatalogRetryAvailable.value || createCatalogRetrying.value) return
    createCatalogRetrying.value = true
    try {
      await pageProjectScope.refreshCatalog()
    } finally {
      createCatalogRetrying.value = false
    }
  }

  function openCreateDialog(imported: WorkflowFile | null = null, report: ForeignImportReport | null = null) {
    if (!canCreateWorkflowInCurrentScope.value) return
    const resolution = pageProjectScope.resolution.value
    const reference = pageProjectScope.reference.value
    if (!resolution || (resolution.kind !== 'all' && resolution.kind !== 'project') || !reference) return
    createScopeSnapshot.value = {
      requestKey: pageProjectScope.requestKey.value,
      sessionId: platformSessionId.value,
      reference: snapshotScopeReference(reference),
      resolution: snapshotResolution(resolution),
    }
    createForm.name = ''
    createForm.keySlug = ''
    createForm.projectId = resolution.kind === 'project' ? resolution.project.id : null
    createTargetIdentity.value = resolution.kind === 'project' && resolution.project.projectCode
      ? { id: resolution.project.id, projectCode: resolution.project.projectCode }
      : null
    createForm.workflowKind = imported?.workflow.workflowKind || 'GENERAL'
    createForm.description = imported?.workflow.description || ''
    createForm.templateKey = ''
    importedFile.value = imported
    importReport.value = imported ? report : null
    if (imported) {
      createForm.name = imported.workflow.name
        ? (report ? imported.workflow.name : `${imported.workflow.name}（导入）`)
        : ''
      createForm.keySlug = imported.workflow.keySlug ? `${imported.workflow.keySlug}-import`.slice(0, 128) : ''
    }
    createDialogVisible.value = true
  }

  function fillKeySlugFromName() {
    if (createForm.keySlug.trim() || !createForm.name.trim()) return
    createForm.keySlug = createForm.name
      .trim()
      .toLowerCase()
      .replace(/[^a-z0-9_-]+/g, '-')
      .replace(/^-+|-+$/g, '')
      .slice(0, 128)
  }

  function validateCreateForm() {
    if (!createForm.name.trim()) {
      ElMessage.warning('请输入 Workflow 名称')
      return false
    }
    fillKeySlugFromName()
    if (!/^[A-Za-z0-9][A-Za-z0-9_-]{1,127}$/.test(createForm.keySlug.trim())) {
      ElMessage.warning('Key 需为 2-128 位，仅支持字母、数字、下划线或连字符')
      return false
    }
    return true
  }

  function resolveCreateTarget() {
    const snapshot = createScopeSnapshot.value
    const resolution = pageProjectScope.resolution.value
    if (!snapshot || !createScopeAddressIsCurrent.value) {
      ElMessage.warning('项目地址或登录会话已变化，请关闭窗口后重新打开')
      return null
    }
    if (!createIndependent.value && (pageProjectScope.isCatalogLoading.value || pageProjectScope.hasCatalogError.value)) {
      ElMessage.warning('项目目录暂时不可用，请恢复后再试')
      return null
    }
    if (!resolution || !createScopeIsCurrent.value || !sameResolvedScope(resolution, snapshot.resolution)) {
      ElMessage.warning(createProjectHint.value || '项目范围已变化，请关闭窗口后重新打开')
      return null
    }
    if (snapshot.resolution.kind === 'project') {
      const project = createTargetProject.value
      if (!project) {
        ElMessage.warning('当前项目已不在项目目录中，请关闭窗口后重新打开')
        return null
      }
      if (
        createForm.projectId !== snapshot.resolution.project.id
        || project.projectCode?.trim() !== snapshot.resolution.project.projectCode
      ) {
        ElMessage.warning('当前项目编码已变化，请关闭窗口后重新打开')
        return null
      }
      if (!canUseWorkflowPermission(PLATFORM_PERMISSION_WORKFLOW_WRITE, project.projectCode)) {
        ElMessage.warning('当前项目的 Workflow 写权限已变化，请关闭窗口后重新打开')
        return null
      }
      return { projectId: project.id, projectCode: project.projectCode.trim() }
    }

    if (createForm.projectId === null) {
      if (!canCreateIndependentWorkflow.value) {
        ElMessage.warning('请选择一个有 Workflow 写权限的项目')
        return null
      }
      return { projectId: null, projectCode: null }
    }

    const project = createTargetProject.value
    if (!createTargetIdentity.value) {
      ElMessage.warning('请重新选择一个有 Workflow 写权限的项目')
      return null
    }
    if (!project) {
      ElMessage.warning('所选项目已不在项目目录中，请重新选择项目')
      return null
    }
    if (project.projectCode?.trim() !== createTargetIdentity.value.projectCode) {
      ElMessage.warning('所选项目编码已变化，请重新选择项目')
      return null
    }
    if (!canUseWorkflowPermission(PLATFORM_PERMISSION_WORKFLOW_WRITE, project.projectCode)) {
      ElMessage.warning('所选项目的 Workflow 写权限已变化，请重新选择项目')
      return null
    }
    return { projectId: project.id, projectCode: project.projectCode.trim() }
  }

  function isCreateOperationCurrent(
    snapshot: WorkflowCreateScopeSnapshot,
    target: { projectId: number | null; projectCode: string | null },
  ) {
    if (
      !createScopeIsCurrent.value
        || createScopeSnapshot.value !== snapshot
        || pageProjectScope.requestKey.value !== snapshot.requestKey
        || (target.projectId !== null && (pageProjectScope.isCatalogLoading.value || pageProjectScope.hasCatalogError.value))
    ) return false
    const resolution = pageProjectScope.resolution.value
    if (!resolution || !sameResolvedScope(resolution, snapshot.resolution)) return false
    if (target.projectId === null) return canCreateIndependentWorkflow.value
    const project = pageProjectScope.readableProjects.value.find((item) => item.id === target.projectId)
    return Boolean(
      project
        && createTargetIdentity.value?.id === target.projectId
        && createTargetIdentity.value.projectCode === target.projectCode
        && project.projectCode?.trim() === target.projectCode
        && canUseWorkflowPermission(PLATFORM_PERMISSION_WORKFLOW_WRITE, target.projectCode),
    )
  }

  function createDocuments(): { graphSpecJson: string; canvasJson: string } {
    if (importedFile.value) {
      return {
        graphSpecJson: JSON.stringify(stripEnvironmentBindings(importedFile.value.graphSpec)),
        canvasJson: importedFile.value.canvas
          ? JSON.stringify(importedFile.value.canvas)
          : '{"schemaVersion":1,"layoutVersion":1,"nodes":[],"edges":[]}',
      }
    }
    if (selectedTemplate.value) return templateDocuments(selectedTemplate.value)
    return {
      graphSpecJson: '{"schemaVersion":2,"nodes":[],"edges":[],"entryNodeId":"","exitNodeIds":[]}',
      canvasJson: '{"schemaVersion":1,"layoutVersion":1,"nodes":[],"edges":[]}',
    }
  }

  async function submitCreateWorkflow() {
    if (creating.value || !validateCreateForm()) return
    const target = resolveCreateTarget()
    if (!target) return
    if (!target.projectId && createForm.workflowKind === 'PAGE_ASSISTANT') {
      ElMessage.warning('页面助手需要明确选择所属项目。')
      return
    }
    const snapshot = createScopeSnapshot.value
    if (!snapshot) return

    const payload: WorkflowWorkingCopyInput = {
      name: createForm.name.trim(),
      keySlug: createForm.keySlug.trim(),
      projectId: target.projectId,
      projectCode: target.projectCode,
      workflowKind: createForm.workflowKind,
      executionEngine: 'GRAPH_SPEC',
      definitionAuthority: 'USER',
      creationChannel: 'STUDIO',
      description: createForm.description.trim() || null,
      status: 'DRAFT',
      ...createDocuments(),
    }
    creating.value = true
    try {
      const { data } = await createWorkflow(payload)
      if (!data?.id || !isCreateOperationCurrent(snapshot, target)) return
      createDialogVisible.value = false
      ElMessage.success('Workflow 已创建')
      void router.push(`/workflows/${data.id}/studio`)
    } catch (error) {
      if (isCreateOperationCurrent(snapshot, target)) {
        ElMessage.error(error instanceof Error && error.message ? error.message : '创建 Workflow 失败')
      }
    } finally {
      if (!isUnmounted()) creating.value = false
    }
  }

  return {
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
  }
}
