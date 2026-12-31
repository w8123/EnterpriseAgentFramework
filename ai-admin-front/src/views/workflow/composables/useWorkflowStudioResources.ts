import { computed, getCurrentScope, onScopeDispose, ref, watch, type Ref } from 'vue'
import { getKnowledgeList } from '@/api/knowledge'
import { getModelInstances } from '@/api/model'
import { independent } from '@/auth/independentResources'
import { canLoadModelCatalog, sessionAllows } from '@/auth/modelCatalogAccess'
import { PLATFORM_PERMISSION_READ, PLATFORM_PERMISSION_WORKFLOW_CREDENTIAL_MANAGE } from '@/auth/platformAccess'
import { listAllBusinessMethods } from '@/api/businessMethod'
import { platformSessionId } from '@/auth/platformSession'
import { isBusinessMethodInfo, type BusinessMethodInfo } from '@/types/businessMethod'
import { isSelectableBusinessMethod } from '../businessMethodWorkflow'
import { getWorkflowGraphNodeTypes } from '@/api/workflow'
import { listWorkflowCredentials } from '@/api/workflowCredential'
import type { KnowledgeBase } from '@/types/knowledge'
import type { ModelInstance } from '@/types/model'
import type { WorkflowCredential } from '@/types/workflowCredential'
import type { WorkflowGraphNodeTypeDescriptor, WorkflowWorkingCopyState } from '@/types/workflow'
import { normalizeActiveModelInstances } from '@/utils/modelSelection'

export interface UseWorkflowStudioResourcesDeps {
  studio: Ref<WorkflowWorkingCopyState | null>
}

export function useWorkflowStudioResources(deps: UseWorkflowStudioResourcesDeps) {
  const nodeTypesLoading = ref(false)
  const nodeTypes = ref<WorkflowGraphNodeTypeDescriptor[]>([])
  const modelOptions = ref<ModelInstance[]>([])
  const modelOptionsLoading = ref(false)
  const modelOptionsLoadError = ref(false)
  const knowledgeOptions = ref<KnowledgeBase[]>([])
  const knowledgeOptionsLoading = ref(false)
  const knowledgeOptionsLoadError = ref(false)
  const toolOptions = ref<BusinessMethodInfo[]>([])
  const toolOptionsLoading = ref(false)
  const toolOptionsLoadError = ref(false)
  const credentialOptions = ref<WorkflowCredential[]>([])
  const graphNodeTypeCapabilitiesLoaded = ref(false)
  let toolOptionsSequence = 0
  let credentialOptionsSequence = 0
  let modelOptionsSequence = 0
  let knowledgeOptionsSequence = 0
  let graphResourceScope = ''
  let graphModelsRequested = false
  let graphKnowledgeRequested = false

  // Catalogs belong to the document/project, not a particular saved draft object.
  const resourceScope = () => [
    platformSessionId.value, deps.studio.value?.workflowId, deps.studio.value?.projectId, deps.studio.value?.projectCode,
  ].join('\u0000')
  const invalidateCatalogRequests = () => {
    ++modelOptionsSequence
    ++knowledgeOptionsSequence
    ++toolOptionsSequence
    ++credentialOptionsSequence
  }
  function resetGraphResourceScope(scope: string) {
    graphResourceScope = scope
    graphModelsRequested = false
    graphKnowledgeRequested = false
    invalidateCatalogRequests()
    modelOptions.value = []
    knowledgeOptions.value = []
    toolOptions.value = []
    credentialOptions.value = []
    toolOptionsLoading.value = false
    toolOptionsLoadError.value = false
    modelOptionsLoading.value = false
    modelOptionsLoadError.value = false
    knowledgeOptionsLoading.value = false
    knowledgeOptionsLoadError.value = false
  }
  // Observe real switches synchronously, including away/back in one Vue tick.
  watch(resourceScope, resetGraphResourceScope, { flush: 'sync' })
  if (getCurrentScope()) onScopeDispose(() => {
    invalidateCatalogRequests()
    modelOptionsLoading.value = false
    knowledgeOptionsLoading.value = false
    toolOptionsLoading.value = false
  })

  const availableTools = computed(() =>
    toolOptions.value.filter((method) => isSelectableBusinessMethod(method, deps.studio.value?.projectId)
      && method.projectCode === deps.studio.value?.projectCode),
  )

  async function loadNodeTypes() {
    nodeTypesLoading.value = true
    try {
      const { data } = await getWorkflowGraphNodeTypes()
      nodeTypes.value = Array.isArray(data) ? data : []
      graphNodeTypeCapabilitiesLoaded.value = true
    } catch {
      nodeTypes.value = []
      graphNodeTypeCapabilitiesLoaded.value = false
    } finally {
      nodeTypesLoading.value = false
    }
  }

  async function loadToolOptions(state: WorkflowWorkingCopyState | null = deps.studio.value) {
    const sequence = ++toolOptionsSequence
    const scope = resourceScope()
    const projectId = state?.projectId
    const projectCode = state?.projectCode
    const isCurrent = () => sequence === toolOptionsSequence && scope === resourceScope()
      && deps.studio.value?.projectId === projectId && deps.studio.value?.projectCode === projectCode
    toolOptions.value = []
    toolOptionsLoading.value = false
    toolOptionsLoadError.value = false
    if (!projectId || !projectCode || !sessionAllows(PLATFORM_PERMISSION_READ)) return
    toolOptionsLoading.value = true
    try {
      const methods = await listAllBusinessMethods(projectId)
      if (!isCurrent()) return
      if (!Array.isArray(methods) || methods.some(method => !isBusinessMethodInfo(method)
        || method.projectId !== projectId || method.projectCode !== projectCode)) {
        throw new Error('业务方法来源身份不匹配。')
      }
      toolOptions.value = methods
    } catch {
      if (!isCurrent()) return
      toolOptions.value = []
      toolOptionsLoadError.value = true
    } finally {
      if (sequence === toolOptionsSequence) toolOptionsLoading.value = false
    }
  }

  async function loadModelOptions() {
    const state = deps.studio.value
    const forUse = !!state && independent(state)
    if ((forUse && (!state?.workflowId || !state.resourceActions?.includes('WRITE'))) || (!forUse && !canLoadModelCatalog())) return
    const sequence = ++modelOptionsSequence
    const scope = resourceScope()
    const isCurrent = () => sequence === modelOptionsSequence && scope === resourceScope()
    modelOptionsLoading.value = true
    modelOptionsLoadError.value = false
    try {
      const { data } = await getModelInstances(forUse && state?.workflowId
        ? { modelType: 'LLM', forUse: true, appId: state.workflowId, appKind: 'WORKFLOW' } : { modelType: 'LLM' })
      if (!isCurrent()) return
      modelOptions.value = normalizeActiveModelInstances(data, 'LLM')
        .filter(model => !deps.studio.value || !independent(deps.studio.value) || !model.projectCode)
      // An empty selection follows the Workflow default; catalog refreshes must not pin it.
    } catch {
      if (!isCurrent()) return
      modelOptions.value = []
      modelOptionsLoadError.value = true
    } finally {
      if (sequence === modelOptionsSequence) modelOptionsLoading.value = false
    }
  }

  async function loadKnowledgeOptions() {
    const sequence = ++knowledgeOptionsSequence
    const scope = resourceScope()
    const isCurrent = () => sequence === knowledgeOptionsSequence && scope === resourceScope()
    knowledgeOptionsLoading.value = true
    knowledgeOptionsLoadError.value = false
    try {
      const { data } = await getKnowledgeList()
      if (!isCurrent()) return
      knowledgeOptions.value = Array.isArray(data) ? data.filter(kb =>
        !!deps.studio.value && independent(deps.studio.value) === (kb.scope === 'RESOURCE')) : []
      knowledgeOptionsLoadError.value = false
    } catch {
      if (!isCurrent()) return
      knowledgeOptions.value = []
      knowledgeOptionsLoadError.value = true
      graphKnowledgeRequested = false
    } finally {
      if (sequence === knowledgeOptionsSequence) knowledgeOptionsLoading.value = false
    }
  }

  async function reloadKnowledgeOptions() {
    graphKnowledgeRequested = true
    await loadKnowledgeOptions()
  }

  // A deterministic method/API graph does not use these optional catalogs.
  // Explicit model-picker retries still call loadModelOptions; catalog failure
  // remains failure, not a fabricated successful empty result.
  async function loadGraphResourceOptions(kinds: readonly string[]) {
    const state = deps.studio.value
    if (!state?.workflowId) return
    const scope = resourceScope()
    if (scope !== graphResourceScope) {
      resetGraphResourceScope(scope)
    }
    const requests: Promise<void>[] = []
    if (!graphModelsRequested && kinds.some((kind) => ['llm', 'classifier', 'parameter', 'skill'].includes(kind))) {
      graphModelsRequested = true
      requests.push(loadModelOptions())
    }
    if (!graphKnowledgeRequested && kinds.some((kind) => ['knowledge', 'knowledgeWrite'].includes(kind))) {
      graphKnowledgeRequested = true
      requests.push(loadKnowledgeOptions())
    }
    await Promise.all(requests)
  }

  async function loadCredentialOptions(
    state: WorkflowWorkingCopyState | null = deps.studio.value,
    shouldApply: () => boolean = () => true,
  ) {
    const sequence = ++credentialOptionsSequence
    const scope = resourceScope()
    const isCurrent = () => shouldApply() && sequence === credentialOptionsSequence && scope === resourceScope()
    if (!state || independent(state) || !sessionAllows(PLATFORM_PERMISSION_WORKFLOW_CREDENTIAL_MANAGE)) {
      credentialOptions.value = []
      return
    }
    try {
      const { data } = await listWorkflowCredentials({
        projectId: state?.projectId || null,
        projectCode: state?.projectCode || null,
      })
      if (!isCurrent()) return
      credentialOptions.value = Array.isArray(data) ? data : []
    } catch {
      if (!isCurrent()) return
      credentialOptions.value = []
    }
  }

  function handleCredentialCreated(credential: WorkflowCredential) {
    credentialOptions.value = [
      credential,
      ...credentialOptions.value.filter((item) => item.credentialRef !== credential.credentialRef),
    ]
  }

  return {
    nodeTypes,
    modelOptions,
    modelOptionsLoading,
    modelOptionsLoadError,
    knowledgeOptions,
    knowledgeOptionsLoading,
    knowledgeOptionsLoadError,
    credentialOptions,
    toolOptionsLoading,
    toolOptionsLoadError,
    graphNodeTypeCapabilitiesLoaded,
    availableTools,
    loadNodeTypes,
    loadToolOptions,
    loadModelOptions,
    loadKnowledgeOptions,
    reloadKnowledgeOptions,
    loadGraphResourceOptions,
    loadCredentialOptions,
    handleCredentialCreated,
  }
}
