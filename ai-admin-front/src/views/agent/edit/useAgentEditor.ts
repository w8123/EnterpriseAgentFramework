import { readMarketTools } from '@/utils/marketBinding'
import { prepareBusinessDraft } from './businessSystems'
import { readConfigObject, withAgentPolicy } from './agentPolicy'
import { modelSelectionIssue, readModelSelection, validModelId } from './agentModelSelection'
import { defaultWorkflowPolicy, readWorkflowPolicies, writeWorkflowPolicies, type WorkflowPolicies } from './workflowPolicies'
import { confirmDraftPublication, confirmWorkflowUpdate, currentVersions } from './agentPublication'
import { computed, inject, onMounted, onUnmounted, provide, reactive, ref, watch } from 'vue'
import type { InjectionKey } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import type {
  AgentConfigDraft,
  AgentConfigVersion,
  AgentMemoryPolicy,
  AgentSandboxConfig,
  Agent,
  AgentA2aRemoteBindingConfig,
  AgentIdentityForm,
  AgentWorkflowFreshness,
  AgentWorkflowPinFreshness,
  AgentWorkflowToolConfig,
} from '@/types/agent'
import type { WorkflowWorkingCopy } from '@/types/workflow'
import type {
  AgentSkillBindingConfig,
  AgentSkillSummary,
  AgentSkillVersion,
} from '@/types/skill'
import {
  createAgent,
  copyAgentConfigToDraftIfUnchanged,
  getAgent,
  getAgentDraftEditContext,
  type AgentDraftEditContext,
  reviewAgentPublication,
  listAgents,
  listWorkflowVersions,
  listWorkflows,
  publishAgentConfigIfUnchanged,
  saveAgentDraftIfUnchanged,
  searchWorkflows,
} from '@/api/workflow'
import {
  createEmptyMiddlewareForm,
  mergeAgentP1Config,
  parseAgentP1Config,
  type AgentHandoffItem,
  type AgentMiddlewareForm,
} from './agentP1Config'
import {
  agentWorkflowFreshnessFailure,
  formatWorkflowVersionLabel,
  getAgentWorkflowFreshness,
  publishLatestAgentWorkflowVersions,
} from '@/api/agentWorkflowFreshness'
import { getAgentSkill, listBindableAgentSkillVersions } from '@/api/skill'
import { useSandboxOptions } from '@/composables/useSandboxOptions'
import {
  evaluateSandboxSelection,
  parseSkillSandboxContract,
  type ParsedSkillSandboxInfo,
} from '@/utils/sandboxConsumer'
import { attachKnowledgeToAgent, getKnowledgeList } from '@/api/knowledge'
import type { KnowledgeBase } from '@/types/knowledge'
import { getA2aRemoteAgent, listA2aPrincipals, listA2aRemoteAgents } from '@/api/a2aHub'
import type {
  A2aPrincipal,
  A2aRemoteAgent,
  A2aRemoteAgentDetail,
} from '@/types/a2aHub'
import { discoveryConfig, newBusinessDiscovery, summarizeBusinessDiscovery } from './businessDiscovery'
import { getModelInstances } from '@/api/model'
import { canCreateIndependent, independent } from '@/auth/independentResources'
import { canLoadModelCatalog } from '@/auth/modelCatalogAccess'
import type { ScanProject } from '@/types/scanProject'
import type { ModelInstance } from '@/types/model'
import { useProjectStore } from '@/store/project'
import { formatWorkflowKindLabel } from '@/utils/workflowLabels'
import { publishedWorkflowRisk } from './publishedWorkflowRisk'
import { normalizeActiveModelInstances } from '@/utils/modelSelection'
import { canUse, suitableModels } from '@/utils/modelCapabilities'
import { platformSessionUser } from '@/auth/platformSession'
import {
  hasPlatformPermission,
  hasPlatformResourcePermission,
  PLATFORM_PERMISSION_AGENT_DEBUG,
  PLATFORM_PERMISSION_AGENT_EVALUATE,
  PLATFORM_PERMISSION_AGENT_PUBLISH,
  PLATFORM_PERMISSION_RUNOPS_READ,
  PLATFORM_PERMISSION_AGENT_WRITE,
  PLATFORM_PERMISSION_EMBED_MANAGE,
  PLATFORM_PERMISSION_EMBED_READ,
} from '@/auth/platformAccess'


/* Agent 编辑页的全部状态和操作。AgentEdit.vue 创建并 provide，各配置分区组件 inject 使用。 */

export type AgentPageSection = 'overview' | 'config' | 'versions' | 'embed'
const validConfigSections = ['basic', 'decision', 'business', 'market', 'workflows', 'skills', 'knowledge', 'plugins', 'remote', 'sandbox', 'executor', 'memory', 'middleware', 'suggestions'] as const
export type AgentConfigSection = typeof validConfigSections[number]
export interface SkillPickerRow {
  rowKey: string
  skill: AgentSkillSummary
  version: AgentSkillVersion
}

export const KNOWLEDGE_QA_SLUG_PREFIX = 'kb-qa-'

/** 与 Runtime RuntimeKnowledgeQaWorkflowService.keySlug 保持一致。 */
export function knowledgeQaKeySlug(projectCode: string, knowledgeBaseCode: string) {
  const slug = `${KNOWLEDGE_QA_SLUG_PREFIX}${projectCode}-${knowledgeBaseCode}`
    .toLowerCase()
    .replace(/[^a-z0-9_-]+/g, '-')
    .replace(/-+/g, '-')
    .replace(/[-_]+$/, '')
  return slug.length > 128 ? slug.slice(0, 128).replace(/[-_]+$/, '') : slug
}

export function useAgentEditor() {
  const route = useRoute()
  const router = useRouter()
  const advancedSettingsVisible = ref(false)
  const systemPromptDialogVisible = ref(false)
  const systemPromptDraft = ref('')
  const workflowPickerVisible = ref(false)
  const workflowPickerApplying = ref(false)
  let workflowSelectionRequest = 0
  const workflowPickerKeyword = ref('')
  const workflowPickerSelection = ref<string[]>([])
  const workflowPickerPage = ref(1)
  const workflowPickerPageSize = ref(10)
  const workflowPickerRows = ref<WorkflowWorkingCopy[]>([])
  const workflowPickerTotal = ref(0)
  const workflowPickerLoading = ref(false)
  const projectStore = useProjectStore()
  const agentId = route.params.id as string
  const isNew = agentId === 'new'
  const initialSection: AgentPageSection = route.query.tab === 'config'
    ? 'config'
    : route.query.tab === 'versions'
      ? 'versions'
      : route.query.tab === 'embed'
        ? 'embed'
        : 'config'
  const activeSection = ref<AgentPageSection>(isNew ? 'config' : initialSection)
  const queryConfigSection = typeof route.query.section === 'string' && validConfigSections.includes(route.query.section as AgentConfigSection)
    ? (route.query.section as AgentConfigSection)
    : 'decision'
  const activeConfigSection = ref<AgentConfigSection>(queryConfigSection === 'basic' ? 'decision' : queryConfigSection)
  const basicDialog = ref<'edit' | 'save' | null>(null)

  const formRef = ref<FormInstance>()
  const pageLoading = ref(true)
  const saving = ref(false)
  const publishing = ref(false)
  const publishingLatestWorkflows = ref(false)
  const workflowFreshness = ref<AgentWorkflowFreshness | null>(null)
  const scanProjects = ref<ScanProject[]>([])
  const llmModelInstances = ref<ModelInstance[]>([])
  const llmModelInstancesLoading = ref(false)
  const llmModelInstancesLoadError = ref(false)
  const modelCatalogReady = ref(false)
  const publishedWorkflows = ref<WorkflowWorkingCopy[]>([])
  const workflowTools = ref<AgentWorkflowToolConfig[]>([])
  const workflowPolicies = ref<WorkflowPolicies>({})
  const requiredWorkflow = computed(() => workflowTools.value.find(row =>
    workflowPolicies.value[row.workflowId]?.routing === 'REQUIRED'))
  const remoteAgentBindings = ref<AgentA2aRemoteBindingConfig[]>([])
  let loadedRemotes = '[]'
  let loadedSkills = '[]'
  const a2aBindingDialogVisible = ref(false)
  const a2aBindingLoading = ref(false)
  const trustedRemoteAgents = ref<A2aRemoteAgent[]>([])
  const localAgentPrincipals = ref<A2aPrincipal[]>([])
  const selectedRemoteAgentDetail = ref<A2aRemoteAgentDetail | null>(null)
  const DEFAULT_A2A_TIMEOUT_MS = 120_000
  const a2aBindingForm = reactive<AgentA2aRemoteBindingConfig>({
    principalId: 0,
    remoteAgentId: 0,
    remoteAgentRevisionId: 0,
    toolName: '',
    allowedSkillIds: [],
    riskLevel: 'READ',
    permissionKey: '',
    timeoutMs: DEFAULT_A2A_TIMEOUT_MS,
    enabled: true,
  })
  const a2aPrincipalSelection = computed<number | undefined>({
    get: () => a2aBindingForm.principalId || undefined,
    set: (value) => { a2aBindingForm.principalId = value || 0 },
  })
  const a2aRemoteAgentSelection = computed<number | undefined>({
    get: () => a2aBindingForm.remoteAgentId || undefined,
    set: (value) => { a2aBindingForm.remoteAgentId = value || 0 },
  })
  const a2aTimeoutSeconds = computed({
    get: () => Math.round((a2aBindingForm.timeoutMs ?? DEFAULT_A2A_TIMEOUT_MS) / 1000),
    set: (value: number) => {
      a2aBindingForm.timeoutMs = Number.isFinite(value) ? value * 1000 : DEFAULT_A2A_TIMEOUT_MS
    },
  })
  const selectedA2aRemoteAgent = computed(() => trustedRemoteAgents.value.find((item) =>
    item.id === a2aBindingForm.remoteAgentId,
  ))
  const selectedA2aRemoteRevision = computed(() => selectedRemoteAgentDetail.value?.revisions.find((item) =>
    item.id === a2aBindingForm.remoteAgentRevisionId,
  ))
  const a2aBindingReady = computed(() => Boolean(
    a2aBindingForm.principalId
    && a2aBindingForm.remoteAgentId
    && a2aBindingForm.remoteAgentRevisionId
    && a2aBindingForm.allowedSkillIds.length
    && a2aBindingForm.toolName?.trim()
    && a2aBindingForm.permissionKey?.trim(),
  ))
  const skillBindings = ref<AgentSkillBindingConfig[]>([])
  const skillPickerVisible = ref(false)
  const skillPickerKeyword = ref('')
  const skillPickerLoading = ref(false)
  const skillPickerRows = ref<SkillPickerRow[]>([])
  const skillReplaceTargetIndex = ref<number | null>(null)
  const configVersions = ref<AgentConfigVersion[]>([])
  const policyText = ref('{}')
  const draftRevision = ref<string | null>(null)
  const sourceDefinition = ref<Pick<Agent, 'sourceCode' | 'sourceRevision'> | null>(null)
  const codeDefined = computed(() => sourceDefinition.value !== null)
  const sdkReadinessRefresh = ref(0)
  const createdAgentId = ref<string | null>(null)
  const slugEditable = computed(() => isNew && !createdAgentId.value)
  const entryConfigText = ref(isNew ? JSON.stringify({ businessDiscovery: newBusinessDiscovery }, null, 2) : '{}')
  const middlewareForm = reactive<AgentMiddlewareForm>(createEmptyMiddlewareForm())
  const handoffAgents = ref<AgentHandoffItem[]>([])
  const sameProjectAgents = ref<Agent[]>([])
  const sameProjectAgentsLoading = ref(false)
  let sameProjectAgentsReqSeq = 0
  let knowledgeOptionsReqSeq = 0
  let a2aDetailReqSeq = 0
  let skillPickerReqSeq = 0
  const handoffDraft = reactive<{ agentCode: string; description: string }>({
    agentCode: '',
    description: '',
  })

  function syncAgentP1ToEntryConfig() {
    entryConfigText.value = mergeAgentP1Config(entryConfigText.value, middlewareForm, handoffAgents.value)
  }

  async function loadSameProjectAgents() {
    const projectCode = form.projectCode
    if (!projectCode) {
      sameProjectAgentsReqSeq += 1
      sameProjectAgents.value = []
      sameProjectAgentsLoading.value = false
      return
    }
    const seq = ++sameProjectAgentsReqSeq
    sameProjectAgentsLoading.value = true
    try {
      const { data } = await listAgents({ projectCode })
      if (seq !== sameProjectAgentsReqSeq || form.projectCode !== projectCode) return
      const rows = Array.isArray(data) ? data : []
      sameProjectAgents.value = rows.filter(
        (item) => item.id !== agentId && item.id !== createdAgentId.value && item.enabled !== false,
      )
    } catch {
      if (seq !== sameProjectAgentsReqSeq || form.projectCode !== projectCode) return
      sameProjectAgents.value = []
    } finally {
      if (seq === sameProjectAgentsReqSeq) {
        sameProjectAgentsLoading.value = false
      }
    }
  }

  function addSameProjectHandoff() {
    const code = handoffDraft.agentCode.trim()
    if (!code) return
    if (handoffAgents.value.some((item) => item.agentCode === code)) {
      ElMessage.warning(`同项目移交目标 ${code} 已存在`)
      return
    }
    if (handoffAgents.value.length >= 16) {
      ElMessage.warning('最多可添加 16 个同项目移交目标')
      return
    }
    const matched = sameProjectAgents.value.find(
      (item) => item.sourceCode === code || item.keySlug === code || item.id === code,
    )
    handoffAgents.value.push({
      agentCode: code,
      description: handoffDraft.description.trim() || matched?.description || '',
    })
    handoffDraft.agentCode = ''
    handoffDraft.description = ''
    syncAgentP1ToEntryConfig()
  }

  function removeSameProjectHandoff(index: number) {
    handoffAgents.value.splice(index, 1)
    syncAgentP1ToEntryConfig()
  }
  const sourceDependencies = computed<{ workflows: string[]; executor?: string }>(() => {
    if (!codeDefined.value) return { workflows: [] }
    try {
      const config = JSON.parse(entryConfigText.value)
      const codes: unknown = config.sdkWorkflowCodes
      return {
        workflows: Array.isArray(codes) ? codes.filter((item): item is string => typeof item === 'string') : [],
        executor: typeof config.sdkExecutorAlias === 'string' ? config.sdkExecutorAlias : undefined,
      }
    } catch { return { workflows: [] } }
  })
  const DEFAULT_TOTAL_TIMEOUT_MS = 300_000
  const DEFAULT_WORKFLOW_TIMEOUT_MS = 180_000
  const DEFAULT_PAGE_BRIDGE_TIMEOUT_MS = 30_000


  const supervisor = reactive({
    systemPrompt: '',
    modelInstanceId: '',
    modelSelection: readModelSelection(),
    engineProfile: '',
    interactivePlanner: '',
    maxPlanSteps: 6,
    maxWorkflowCalls: 4,
    maxReplans: 2,
    totalTimeoutMs: DEFAULT_TOTAL_TIMEOUT_MS,
    workflowTimeoutMs: DEFAULT_WORKFLOW_TIMEOUT_MS,
    pageBridgeTimeoutMs: DEFAULT_PAGE_BRIDGE_TIMEOUT_MS,
    parallelReadOnly: true,
    policyProfile: 'STANDARD',
    // Publication fixes the reviewed selection. Direct writes require an explicit contract choice.
    toolCatalogMode: 'PROJECT_CAPABILITIES',
  })
  const useProjectCapabilities = computed({
    get: () => supervisor.toolCatalogMode === 'PROJECT_CAPABILITIES',
    set: (enabled: boolean) => { supervisor.toolCatalogMode = enabled ? 'PROJECT_CAPABILITIES' : 'ALLOW_LIST' },
  })

  const businessSummary = computed(() => {
    const systems = discoveryConfig(entryConfigText.value)?.root.businessDiscovery?.systems
    if (independentAgent.value && Array.isArray(systems) && systems.length)
      return { badge: systems.length + ' 个系统', text: '只读系统 · ' + systems.map(item => item?.projectCode).join('、') }
    return summarizeBusinessDiscovery(useProjectCapabilities.value && !independentAgent.value, entryConfigText.value)
  })

  const DEFAULT_MEMORY_POLICY: AgentMemoryPolicy = {
    sessionMemoryEnabled: true,
    sessionMemoryWindow: 40,
    sessionCompactionEnabled: false,
    personalMemoryRead: false,
    personalMemoryWrite: 'OFF',
  }
  const memoryPolicy = reactive<AgentMemoryPolicy>({ ...DEFAULT_MEMORY_POLICY })
  const DEFAULT_SANDBOX_CONFIG: AgentSandboxConfig = {
    enabled: false,
    environmentId: '',
    python: false,
    javascript: false,
    visionEnabled: false,
    readFiles: false,
    writeFiles: false,
    reuseFiles: false,
  }
  const sandboxConfig = reactive<AgentSandboxConfig>({ ...DEFAULT_SANDBOX_CONFIG })
  const {
    options: sandboxOptions,
    loading: sandboxOptionsLoading,
    errorMessage: sandboxOptionsError,
    isPlatformAdmin: isSandboxPlatformAdmin,
    canSelect: canSelectSandboxEnv,
    canApprove: canApproveSkillScripts,
    canGenerate: canGenerateDynamicCode,
    reload: reloadSandboxOptions,
  } = useSandboxOptions()

  const boundSkillVersionMap = ref<Record<number, AgentSkillVersion>>({})
  const loadingSkillContractIds = new Set<number>()

  async function ensureBoundSkillContractLoaded(skillId: number) {
    if (!skillId || loadingSkillContractIds.has(skillId)) return
    loadingSkillContractIds.add(skillId)
    try {
      const res = await getAgentSkill(skillId)
      const versions = res.data?.versions ?? []
      if (versions.length > 0) {
        const nextMap = { ...boundSkillVersionMap.value }
        for (const ver of versions) {
          nextMap[ver.id] = ver
        }
        boundSkillVersionMap.value = nextMap
      }
    } catch {
      // Best-effort contract enrichment; backend still performs authoritative verification.
    } finally {
      loadingSkillContractIds.delete(skillId)
    }
  }

  watch(
    () => skillBindings.value.map(item => `${item.skillId}:${item.skillVersionId}:${item.hasScripts}:${item.scriptPolicy}`),
    () => {
      for (const binding of skillBindings.value) {
        if (!binding.skillId || !binding.skillVersionId) continue
        if (!binding.hasScripts) continue
        if (boundSkillVersionMap.value[binding.skillVersionId]) continue
        void ensureBoundSkillContractLoaded(binding.skillId)
      }
    },
    { immediate: true },
  )

  function boundSkillSandboxInfo(binding: Pick<AgentSkillBindingConfig, 'skillVersionId' | 'hasScripts'>): ParsedSkillSandboxInfo {
    const version = boundSkillVersionMap.value[binding.skillVersionId]
    return parseSkillSandboxContract(version ?? { hasScripts: Boolean(binding.hasScripts), packageManifest: null })
  }

  const activeReviewedSkillBindings = computed(() => (
    skillBindings.value.filter(item => item.enabled !== false && item.hasScripts && item.scriptPolicy === 'SANDBOX_REVIEWED')
  ))

  const sandboxExecutionActive = computed(() => (
    Boolean(sandboxConfig.enabled)
  ))

  const sandboxRequiresDynamicCode = computed(() => (
    Boolean(sandboxConfig.enabled && (sandboxConfig.python || sandboxConfig.javascript))
  ))

  const sandboxRequiredLanguages = computed(() => {
    const langs = new Set<string>()
    if (sandboxConfig.enabled && sandboxConfig.python) langs.add('python')
    if (sandboxConfig.enabled && sandboxConfig.javascript) langs.add('node')
    for (const binding of activeReviewedSkillBindings.value) {
      const info = boundSkillSandboxInfo(binding)
      for (const rt of info.inferredRuntimes) {
        langs.add(rt)
      }
    }
    return [...langs]
  })

  const sandboxRequiredComponents = computed(() => {
    const comps = new Set<string>()
    for (const binding of activeReviewedSkillBindings.value) {
      const info = boundSkillSandboxInfo(binding)
      for (const req of info.required) {
        comps.add(req)
      }
    }
    return [...comps]
  })

  const sandboxSkillIdentities = computed(() => (
    activeReviewedSkillBindings.value
      .map(item => (item.publisher && item.name ? `${item.publisher}/${item.name}` : ''))
      .filter(Boolean)
  ))

  const sandboxEvaluation = computed(() => evaluateSandboxSelection({
    options: sandboxOptions.value,
    loading: sandboxOptionsLoading.value,
    loadError: sandboxOptionsError.value,
    environmentId: sandboxConfig.environmentId,
    executionEnabled: sandboxExecutionActive.value,
    requiredLanguages: sandboxRequiredLanguages.value,
    requiredComponents: sandboxRequiredComponents.value,
    skillIdentities: sandboxSkillIdentities.value,
    requiresDynamicCode: sandboxRequiresDynamicCode.value,
  }))

  const sandboxSummaryLabel = computed(() => {
    if (!sandboxExecutionActive.value) return '关'
    if (sandboxEvaluation.value.blocking) return '异常'
    if (sandboxRequiresDynamicCode.value) return '代码'
    return '已开'
  })

  const totalTimeoutSeconds = computed({
    get: () => Math.round(supervisor.totalTimeoutMs / 1000),
    set: (value: number) => { supervisor.totalTimeoutMs = value * 1000 },
  })
  const workflowTimeoutSeconds = computed({
    get: () => Math.round(supervisor.workflowTimeoutMs / 1000),
    set: (value: number) => { supervisor.workflowTimeoutMs = value * 1000 },
  })
  const pageBridgeTimeoutSeconds = computed({
    get: () => Math.round(supervisor.pageBridgeTimeoutMs / 1000),
    set: (value: number) => { supervisor.pageBridgeTimeoutMs = value * 1000 },
  })
  function canWriteProject(projectCode?: string | null) {
    return hasPlatformResourcePermission(
      platformSessionUser.value?.permissionGrants,
      PLATFORM_PERMISSION_AGENT_WRITE,
      'PROJECT',
      null,
      projectCode,
    )
  }
  const writableScanProjects = computed(() => scanProjects.value.filter(project => canWriteProject(project.projectCode)))
  const resourceActions = ref<string[]>([])
  const unconfirmedProject = ref(false)
  const independentAgent = computed(() => !unconfirmedProject.value && independent(form))
  const canCreateIndependentAgent = computed(() => canCreateIndependent(platformSessionUser.value, PLATFORM_PERMISSION_AGENT_WRITE))
  const canManageAgent = computed(() => !isNew && independentAgent.value && resourceActions.value.includes('MANAGE'))
  const canWriteAgent = computed(() => !codeDefined.value && !unconfirmedProject.value && (independentAgent.value
    ? isNew ? canCreateIndependentAgent.value : resourceActions.value.includes('WRITE')
    : !!form.projectCode && canWriteProject(form.projectCode)))
  const canDebugAgent = computed(() => independentAgent.value ? resourceActions.value.includes('DEBUG') : hasPlatformResourcePermission(
    platformSessionUser.value?.permissionGrants,
    PLATFORM_PERMISSION_AGENT_DEBUG,
    'PROJECT',
    null,
    form.projectCode,
  ))
  const canPublishAgent = computed(() => independentAgent.value ? resourceActions.value.includes('PUBLISH') : hasPlatformResourcePermission(
    platformSessionUser.value?.permissionGrants,
    PLATFORM_PERMISSION_AGENT_PUBLISH,
    'PROJECT',
    null,
    form.projectCode,
  ))
  const canReadEmbed = computed(() => independentAgent.value ? canManageAgent.value : hasPlatformPermission(
    platformSessionUser.value?.permissions,
    PLATFORM_PERMISSION_EMBED_READ,
  ))
  const canManageEmbed = computed(() => hasPlatformPermission(
    platformSessionUser.value?.permissions,
    PLATFORM_PERMISSION_EMBED_MANAGE,
  ))
  const canBindRemote = computed(() => !isNew && !independentAgent.value && canWriteAgent.value &&
    hasPlatformPermission(platformSessionUser.value?.permissions, 'a2a-hub:remote-agent:manage'))
  const canBindSkills = computed(() => canWriteAgent.value && (independentAgent.value
    ? !isNew && canCreateIndependent(platformSessionUser.value, 'skill:bind')
    : hasPlatformPermission(platformSessionUser.value?.permissions, 'skill:bind')))
  function openSystemPromptEditor() {
    systemPromptDraft.value = supervisor.systemPrompt || ''
    systemPromptDialogVisible.value = true
  }

  function applySystemPromptDraft() {
    if (!canWriteAgent.value) return
    supervisor.systemPrompt = systemPromptDraft.value
    systemPromptDialogVisible.value = false
  }
  const isDevelopmentPolicy = computed(() => supervisor.policyProfile === 'DEV_ALLOW_ALL')
  function openPolicySettings() {
    showConfigSection('decision')
    advancedSettingsVisible.value = true
  }
  const policyProfileHint = computed(() => supervisor.policyProfile === 'DEV_ALLOW_ALL'
    ? '研发模式会放宽租户与角色映射检查，但页面操作仍需用户明确要求，修改操作仍需确认，不可撤销操作仍默认禁止。'
    : '运行前会检查项目、租户、可使用角色、所需权限和操作类型，并记录审核信息。')
  let workflowPickerSearchTimer: ReturnType<typeof setTimeout> | null = null
  let workflowPickerRequestSequence = 0

  const form = reactive<AgentIdentityForm>({
    keySlug: '',
    name: '',
    description: '',
    projectId: null,
    projectCode: null,
    visibility: 'PROJECT',
    allowedRoles: [],
    enabled: true,
  })

  // Options belong to the saved Agent and project. Never reuse them for a prospective project.
  const profileContext = ref<Pick<AgentDraftEditContext, 'projectId' | 'projectCode' | 'plannerProfiles' | 'engineProfiles'>>()
  const authorizedProfiles = computed(() => {
    const owner = profileContext.value
    return owner && owner.projectId === form.projectId && owner.projectCode === form.projectCode ? owner : undefined
  })
  const plannerProfiles = computed(() => authorizedProfiles.value?.plannerProfiles ?? [])
  const engineProfiles = computed(() => authorizedProfiles.value?.engineProfiles ?? [])
  const scopedModels = computed(() => llmModelInstances.value.filter(item =>
    !item.projectCode || (!independentAgent.value && item.projectCode === form.projectCode)))
  const requiredModelFeatures = computed(() => {
    const features: string[] = []
    if (sandboxConfig.enabled && sandboxConfig.readFiles && sandboxConfig.visionEnabled) features.push('vision')
    const business = discoveryConfig(entryConfigText.value)?.root.businessDiscovery
    if (useProjectCapabilities.value || business?.systems?.length || business?.writeRequests?.length
      || workflowTools.value.some(tool => tool.enabled !== false)
      || remoteAgentBindings.value.some(binding => binding.enabled !== false)
      || skillBindings.value.some(binding => binding.enabled !== false)) features.push('tools')
    return features
  })
  const recommendedModels = computed(() => {
    const required = ['chat', ...requiredModelFeatures.value]
    const fixed = supervisor.modelSelection.mode === 'FIXED'
    const candidates = scopedModels.value.filter(item => validModelId(item.id) && canUse(item, 'chat')
      && (fixed || required.every(feature => item.capabilities?.includes(feature))))
    return suitableModels(candidates, requiredModelFeatures.value)
  })

  const rules: FormRules = {
    name: [{ required: true, whitespace: true, message: '请输入智能体名称', trigger: 'blur' }],
    keySlug: [{ required: true, whitespace: true, message: '请输入唯一标识', trigger: 'blur' }],
  }

  const activeConfig = computed(() => configVersions.value.find((item) => item.status === 'ACTIVE') || null)
  const draftConfig = computed(() => configVersions.value.find((item) => item.status === 'DRAFT') || null)
  const staleWorkflowTools = computed(() => (workflowFreshness.value?.tools || []).filter((tool) => tool.stale))

  /** Latest published version of this card's Workflow when the card is pinned to a different one. */
  function newerWorkflowVersion(row: AgentWorkflowToolConfig): AgentWorkflowPinFreshness | null {
    const latest = (workflowFreshness.value?.tools || []).find((tool) => tool.workflowId === row.workflowId)
    if (!latest?.latestWorkflowVersionId || !row.workflowVersionId) return null
    return latest.latestWorkflowVersionId !== row.workflowVersionId ? latest : null
  }

  async function refreshWorkflowFreshness() {
    if (isNew) return
    try {
      const { data } = await getAgentWorkflowFreshness(agentId, { errorFeedback: 'local' })
      workflowFreshness.value = data && Array.isArray(data.tools) ? data : null
    } catch {
      workflowFreshness.value = null
    }
  }

  async function handlePublishLatestWorkflows() {
    const expected = workflowFreshness.value?.activeConfigVersionId
    if (codeDefined.value || !canPublishAgent.value || !expected || publishingLatestWorkflows.value) return
    const review = workflowFreshness.value
    if (!review || hasChanges.value || publishing.value || saving.value) return
    publishingLatestWorkflows.value = true
    try {
      const pins = await confirmWorkflowUpdate(review)
      if (hasChanges.value || review !== workflowFreshness.value) return
      const { data } = await publishLatestAgentWorkflowVersions(agentId, expected, pins, { errorFeedback: 'local' })
      if (data.published) {
        draftRevision.value = null
        try { await loadAgentConfig() } catch {
          ElMessage.warning('线上版本已更新，但草稿刷新失败，请重新加载后编辑。')
          return
        }
      }
      ElMessage.success(data.published
        ? `已发布配置 v${data.config.versionNo}，开始使用最新 Workflow 版本`
        : '线上配置已在使用最新 Workflow 版本')
    } catch (error) {
      if (error !== 'cancel' && error !== 'close') ElMessage.error(agentWorkflowFreshnessFailure(error))
    } finally {
      publishingLatestWorkflows.value = false
      await refreshWorkflowFreshness()
    }
  }
  const selectedModelLabel = computed(() => {
    const modelId = supervisor.modelInstanceId
    if (!modelId) return '尚未配置'
    const model = scopedModels.value.find((item) => item.id === modelId)
    return model?.name || model?.modelName || '已配置模型'
  })
  const projectSummaryLabel = computed(() => {
    if (independentAgent.value) return '独立应用'
    const project = scanProjects.value.find((item) => item.id === form.projectId)
    return project?.name || form.projectCode || '项目未确认'
  })
  function showConfigSection(section: AgentConfigSection) {
    if (codeDefined.value || (section === 'remote' && independentAgent.value)) return
    activeSection.value = 'config'
    if (section === 'basic') {
      basicDialog.value = 'edit'
      return
    }
    activeConfigSection.value = section
  }

  async function showVersionSection() {
    activeSection.value = 'versions'
  }

  function riskLabel(value?: string | null) {
    return ({
      READ: '只查询',
      WRITE: '会修改数据',
      PAGE_ACTION: '会操作页面',
      IRREVERSIBLE: '可能无法撤销',
    } as Record<string, string>)[value || ''] || value || '未标注'
  }

  function riskToneClass(value?: string | null) {
    if (value === 'READ') return 'is-read'
    if (value === 'PAGE_ACTION') return 'is-info'
    if (value === 'IRREVERSIBLE') return 'is-danger'
    return 'is-warning'
  }

  function workflowSummary(row: AgentWorkflowToolConfig) {
    return row.descriptionOverride
      || row.description
      || workflowById(row.workflowId)?.description
      || '按需执行已发布流程'
  }

  function projectOptionLabel(project?: ScanProject | null) {
    if (!project) return ''
    const code = project.projectCode ? ` / ${project.projectCode}` : ''
    const env = project.environment ? ` · ${project.environment}` : ''
    return `${project.name}${code}${env}`
  }

  function projectCodeById(projectId?: number | null) {
    if (projectId == null) return null
    return scanProjects.value.find((project) => project.id === projectId)?.projectCode || null
  }

  function parseAllowedRoles(json?: string | null): string[] {
    if (!json?.trim()) return []
    try {
      const parsed = JSON.parse(json)
      return Array.isArray(parsed) ? parsed.map(String) : []
    } catch {
      return []
    }
  }

  function entryToForm(entry: Agent): void {
    resourceActions.value = Array.isArray(entry.resourceActions) ? entry.resourceActions : []
    sourceDefinition.value = entry.definitionAuthority === 'SDK'
      ? { sourceCode: entry.sourceCode, sourceRevision: entry.sourceRevision }
      : null
    Object.assign(form, {
      keySlug: entry.keySlug || '',
      name: entry.name || '',
      description: entry.description || '',
      projectId: entry.projectId ?? null,
      projectCode: entry.projectCode ?? null,
      visibility: entry.visibility || 'PROJECT',
      allowedRoles: parseAllowedRoles(entry.allowedRolesJson),
      enabled: entry.enabled !== false,
    })
  }

  function buildPayload(): Partial<Agent> {
    return {
      keySlug: form.keySlug?.trim(),
      name: form.name?.trim(),
      description: form.description || null,
      projectId: form.projectId ?? null,
      projectCode: form.projectCode ?? projectCodeById(form.projectId) ?? null,
      visibility: independentAgent.value ? 'PRIVATE' : form.visibility || 'PROJECT',
      allowedRolesJson: !independentAgent.value && form.allowedRoles?.length ? JSON.stringify(form.allowedRoles) : null,
      enabled: form.enabled !== false,
    }
  }

  function workflowToolName(workflow: WorkflowWorkingCopy): string {
    const raw = (workflow.keySlug || workflow.id || 'workflow').replace(/[^A-Za-z0-9_]/g, '_')
    const prefixed = /^[A-Za-z]/.test(raw) ? raw : `wf_${raw}`
    return prefixed.length >= 2 ? prefixed.slice(0, 128) : `wf_${prefixed}`
  }

  function workflowById(workflowId: string) {
    return publishedWorkflows.value.find((item) => item.id === workflowId)
  }

  function openWorkflowPicker() {
    workflowSelectionRequest++
    workflowPickerApplying.value = false
    if (workflowPickerSearchTimer) {
      clearTimeout(workflowPickerSearchTimer)
      workflowPickerSearchTimer = null
    }
    workflowPickerKeyword.value = ''
    workflowPickerSelection.value = workflowTools.value.map(tool => tool.workflowId)
    workflowPickerPage.value = 1
    workflowPickerRows.value = []
    workflowPickerTotal.value = 0
    workflowPickerVisible.value = true
    void loadWorkflowPickerPage()
  }

  function scheduleWorkflowPickerSearch() {
    workflowPickerPage.value = 1
    if (workflowPickerSearchTimer) clearTimeout(workflowPickerSearchTimer)
    workflowPickerSearchTimer = setTimeout(() => {
      workflowPickerSearchTimer = null
      void loadWorkflowPickerPage()
    }, 300)
  }

  function toggleWorkflowPickerRow(workflowId: string, selected?: boolean) {
    const next = new Set(workflowPickerSelection.value)
    const shouldSelect = selected ?? !next.has(workflowId)
    if (shouldSelect) next.add(workflowId)
    else next.delete(workflowId)
    workflowPickerSelection.value = [...next]
  }

  async function applyWorkflowPickerSelection() {
    if (workflowPickerApplying.value) return
    const selected = [...workflowPickerSelection.value]
    const added = selected.filter(id => !workflowTools.value.some(tool => tool.workflowId === id))
    const project = form.projectId
    const request = ++workflowSelectionRequest
    workflowPickerApplying.value = true
    try {
      const versions = await Promise.all(added.map(id => listWorkflowVersions(id)))
      if (request !== workflowSelectionRequest || !workflowPickerVisible.value || form.projectId !== project
          || selected.join('\u0000') !== workflowPickerSelection.value.join('\u0000')) return
      const risks = new Map(added.map((id, index) => [id, publishedWorkflowRisk(versions[index].data || [])]))
      syncWorkflowSelection(selected, risks)
      workflowPickerVisible.value = false
    } catch {
      if (request === workflowSelectionRequest && workflowPickerVisible.value) {
        ElMessage.error('无法读取已发布的 Workflow 版本，请重试。')
      }
    } finally {
      if (request === workflowSelectionRequest) workflowPickerApplying.value = false
    }
  }

  function workflowInitial(value?: string | null) {
    return (value || 'W').trim().slice(0, 1).toUpperCase()
  }

  function workflowKindKey(value?: string | null) {
    return String(value || 'GENERAL').toUpperCase()
  }

  function workflowAvatarClass(kind?: string | null, authority?: string | null) {
    if (workflowKindKey(kind) === 'PAGE_ASSISTANT') return 'page-action'
    if (String(authority || '').toUpperCase() === 'SDK') return 'sdk-graph'
    return 'chat'
  }

  function workflowKindTagType(kind?: string | null) {
    if (workflowKindKey(kind) === 'PAGE_ASSISTANT') return 'success'
    return 'info'
  }

  function cachePublishedWorkflows(workflows: WorkflowWorkingCopy[]) {
    const cached = new Map(publishedWorkflows.value.map((workflow) => [workflow.id, workflow]))
    for (const workflow of workflows) cached.set(workflow.id, workflow)
    publishedWorkflows.value = [...cached.values()]
  }

  async function loadWorkflowPickerPage() {
    const requestSequence = ++workflowPickerRequestSequence
    workflowPickerLoading.value = true
    try {
      const keyword = workflowPickerKeyword.value.trim()
      const current = workflowPickerPage.value
      const size = workflowPickerPageSize.value
      const code = form.projectCode
      if (independentAgent.value) {
        const { data } = await listWorkflows({ status: 'ACTIVE' })
        if (requestSequence !== workflowPickerRequestSequence || !independentAgent.value) return
        // Apply the standalone filter before pagination, including when projects are also visible.
        const subset = Array.isArray(data) ? data.filter(item => independent(item)
          && [item.name, item.keySlug, item.description, item.id].join(' ').toLowerCase().includes(keyword.toLowerCase())) : []
        workflowPickerRows.value = subset.slice((current - 1) * size, current * size)
        workflowPickerTotal.value = subset.length
      } else {
        if (!code || !form.projectId) return
        const { data } = await searchWorkflows({
          projectCode: code, projectId: form.projectId, status: 'ACTIVE', keyword: keyword || undefined, current, size,
        })
        if (requestSequence !== workflowPickerRequestSequence || code !== form.projectCode) return
        workflowPickerRows.value = Array.isArray(data?.records) ? data.records.filter(item => item.projectCode === code) : []
        workflowPickerTotal.value = Math.max(Number(data?.total) || 0, 0)
      }
      cachePublishedWorkflows(workflowPickerRows.value)

      const maxPage = Math.max(1, Math.ceil(workflowPickerTotal.value / workflowPickerPageSize.value))
      if (workflowPickerPage.value > maxPage) {
        workflowPickerPage.value = maxPage
        void loadWorkflowPickerPage()
      }
    } catch {
      if (requestSequence !== workflowPickerRequestSequence) return
      workflowPickerRows.value = []
      workflowPickerTotal.value = 0
      ElMessage.error('加载可选 Workflow 失败')
    } finally {
      if (requestSequence === workflowPickerRequestSequence) {
        workflowPickerLoading.value = false
      }
    }
  }

  function defaultWorkflowTool(workflow: WorkflowWorkingCopy, risk?: 'READ' | 'WRITE' | 'IRREVERSIBLE'): AgentWorkflowToolConfig {
    return {
      workflowId: workflow.id,
      workflowKeySlug: workflow.keySlug,
      workflowName: workflow.name,
      toolName: workflowToolName(workflow),
      riskLevel: risk,
      permissionKey: `workflow:${workflow.keySlug}`,
      readOnly: risk === undefined ? undefined : risk === 'READ',
      enabled: true,
      priority: workflowTools.value.length,
    }
  }

  function syncWorkflowSelection(workflowIds: string[], risks: Map<string, 'READ' | 'WRITE' | 'IRREVERSIBLE' | undefined>) {
    const current = new Map(workflowTools.value.map((tool) => [tool.workflowId, tool]))
    workflowTools.value = workflowIds.flatMap((workflowId, priority) => {
      const existing = current.get(workflowId)
      const workflow = workflowById(workflowId)
      if (!existing && !workflow) return []
      if (!existing) workflowPolicies.value[workflowId] = defaultWorkflowPolicy()
      return [{ ...(existing || defaultWorkflowTool(workflow!, risks.get(workflowId))), priority }]
    })
    const selected = new Set(workflowIds)
    for (const id of current.keys()) if (!selected.has(id)) delete workflowPolicies.value[id]
  }

  function syncReadOnly(tool: AgentWorkflowToolConfig) {
    tool.readOnly = tool.riskLevel === 'READ'
  }

  function removeWorkflowTool(index: number) {
    delete workflowPolicies.value[workflowTools.value[index].workflowId]
    workflowTools.value = workflowTools.value
      .filter((_, itemIndex) => itemIndex !== index)
      .map((tool, priority) => ({ ...tool, priority }))
  }

  // 知识库以「知识问答」Workflow（kb-qa-*）接入，单独在「知识库」分区展示和维护。
  const knowledgePickerVisible = ref(false)
  const knowledgeOptions = ref<KnowledgeBase[]>([])
  const knowledgeOptionsLoading = ref(false)
  const knowledgeLoadError = ref('')
  const knowledgeAddingKey = ref('')
  const independentKnowledgeWorkflows = reactive(new Map<number, string>())

  function knowledgeOptionKey(kb: KnowledgeBase) {
    return independentAgent.value ? 'resource:' + kb.id : 'project:' + kb.code
  }

  function isKnowledgeQaTool(row: AgentWorkflowToolConfig) {
    const slug = row.workflowKeySlug || workflowById(row.workflowId)?.keySlug || ''
    return slug.startsWith(KNOWLEDGE_QA_SLUG_PREFIX)
  }

  const knowledgeTools = computed(() => workflowTools.value.filter(isKnowledgeQaTool))
  const generalWorkflowEntries = computed(() => workflowTools.value
    .map((row, index) => ({ row, index }))
    .filter(({ row }) => !isKnowledgeQaTool(row)))

  const generalWorkflowTools = computed(() => generalWorkflowEntries.value.map(({ row }) => row))

  function knowledgeToolLabel(row: AgentWorkflowToolConfig) {
    const name = row.workflowName || workflowById(row.workflowId)?.name || row.workflowKeySlug || row.workflowId
    return name.replace(/^知识问答[:：]\s*/, '')
  }

  function knowledgeOptionAttached(kb: KnowledgeBase) {
    if (independentAgent.value) {
      const workflowId = independentKnowledgeWorkflows.get(kb.id)
      return Boolean(workflowId && workflowTools.value.some(row => row.workflowId === workflowId))
    }
    const slug = knowledgeQaKeySlug(form.projectCode || projectCodeById(form.projectId) || '', kb.code)
    return workflowTools.value.some((row) => row.workflowKeySlug === slug)
  }

  async function loadKnowledgeOptions() {
    const seq = ++knowledgeOptionsReqSeq
    knowledgeOptionsLoading.value = true
    knowledgeLoadError.value = ''
    try {
      const { data } = await getKnowledgeList()
      if (seq !== knowledgeOptionsReqSeq) return
      knowledgeOptions.value = Array.isArray(data) ? data.filter(item =>
        independentAgent.value ? item.scope === 'RESOURCE' && item.resourceActions?.includes('MANAGE')
          : item.scope !== 'RESOURCE') : []
    } catch {
      if (seq !== knowledgeOptionsReqSeq) return
      knowledgeOptions.value = []
      knowledgeLoadError.value = '知识库列表加载失败，请稍后重试。'
    } finally {
      if (seq === knowledgeOptionsReqSeq) {
        knowledgeOptionsLoading.value = false
      }
    }
  }

  async function openKnowledgePicker() {
    knowledgePickerVisible.value = true
    await loadKnowledgeOptions()
  }

  /** 准备好知识问答 Workflow 后只加入草稿，保存草稿、调试后再随 Agent 一起发布。 */
  async function addKnowledgeBase(kb: KnowledgeBase) {
    if (isNew || knowledgeAddingKey.value || !canWriteAgent.value) return
    if (independentAgent.value && (!canManageAgent.value || kb.scope !== 'RESOURCE'
      || !kb.resourceActions?.includes('MANAGE') || !Number.isSafeInteger(kb.id) || kb.id <= 0)) return
    knowledgeAddingKey.value = knowledgeOptionKey(kb)
    try {
      const { data } = await attachKnowledgeToAgent(agentId, {
        knowledgeBaseCode: kb.code,
        ...(independentAgent.value ? { knowledgeBaseId: kb.id } : {}),
        knowledgeBaseName: kb.name,
        modelInstanceId: supervisor.modelInstanceId || undefined,
        attachToAgent: false,
      })
      if (independentAgent.value) independentKnowledgeWorkflows.set(kb.id, data.workflowId)
      if (workflowTools.value.some((row) => row.workflowId === data.workflowId)) {
        ElMessage.info(`「${kb.name}」已在知识库列表中`)
        return
      }
      workflowPolicies.value[data.workflowId] = defaultWorkflowPolicy()
      workflowTools.value = [...workflowTools.value, {
        workflowId: data.workflowId,
        workflowKeySlug: data.workflowKeySlug,
        workflowName: data.workflowName,
        toolName: workflowToolName({ id: data.workflowId, keySlug: data.workflowKeySlug } as WorkflowWorkingCopy),
        descriptionOverride: data.toolDescription || null,
        riskLevel: 'READ',
        permissionKey: `workflow:${data.workflowKeySlug}`,
        readOnly: true,
        enabled: true,
        priority: workflowTools.value.length,
      }]
      ElMessage.success(`已加入「${kb.name}」，保存草稿后可调试`)
    } catch {
      // 请求层已提示失败原因
    } finally {
      knowledgeAddingKey.value = ''
    }
  }

  function removeWorkflowToolById(workflowId: string) {
    const index = workflowTools.value.findIndex((row) => row.workflowId === workflowId)
    if (index >= 0) removeWorkflowTool(index)
  }

  /** 在「可调用 Workflow」可见列表里上下移动（跳过知识库条目）。 */
  function moveGeneralWorkflowTool(position: number, delta: number) {
    const entries = generalWorkflowEntries.value
    const from = entries[position]
    const to = entries[position + delta]
    if (!from || !to) return
    const next = [...workflowTools.value]
    ;[next[from.index], next[to.index]] = [next[to.index], next[from.index]]
    workflowTools.value = next.map((tool, priority) => ({ ...tool, priority }))
  }

  // 已保存的协作 Agent 只存任务 ID，按外部 Agent 详情补上任务名称。
  const a2aSkillNames = ref<Record<string, string>>({})
  const requestedA2aRemoteAgents = new Set<number>()
  watch(remoteAgentBindings, (bindings) => {
    for (const binding of bindings) {
      if (!binding.remoteAgentId || requestedA2aRemoteAgents.has(binding.remoteAgentId)) continue
      requestedA2aRemoteAgents.add(binding.remoteAgentId)
      getA2aRemoteAgent(binding.remoteAgentId, { quiet: true }).then(({ data }) => {
        const names = { ...a2aSkillNames.value }
        for (const revision of data?.revisions || []) {
          for (const skill of revision.protocolSkills || []) {
            if (skill.name) names[`${revision.id}:${skill.id}`] = skill.name
          }
        }
        a2aSkillNames.value = names
      }).catch(() => undefined)
    }
  }, { immediate: true })

  function a2aSkillLabel(binding: AgentA2aRemoteBindingConfig, skillId: string) {
    return a2aSkillNames.value[`${binding.remoteAgentRevisionId}:${skillId}`] || skillId
  }

  function safeA2aToolName(remoteAgentKey: string) {
    const normalized = `delegate_${remoteAgentKey}`.replace(/[^A-Za-z0-9_]/g, '_')
    return normalized.slice(0, 128)
  }

  function openA2aTrustWorkspace() {
    a2aBindingDialogVisible.value = false
    router.push('/a2a-hub/trust')
  }

  function openA2aRemoteAgentCatalog() {
    a2aBindingDialogVisible.value = false
    router.push('/a2a-hub/remote-agents')
  }

  async function openA2aBindingDialog() {
    if (isNew) {
      ElMessage.info('请先保存当前 Agent，再配置 Agent 协作')
      return
    }
    if (!canBindRemote.value) return
    a2aBindingLoading.value = true
    try {
      const [remoteResult, principalResult] = await Promise.all([
        listA2aRemoteAgents({ status: 'TRUSTED', limit: 100 }),
        listA2aPrincipals({ status: 'ACTIVE', limit: 100 }),
      ])
      trustedRemoteAgents.value = remoteResult.data?.items ?? []
      localAgentPrincipals.value = (principalResult.data?.items ?? []).filter((principal) =>
        principal.principalType === 'LOCAL_AGENT' && principal.attributes?.runtimeAgentId === agentId,
      )
      a2aDetailReqSeq += 1
      selectedRemoteAgentDetail.value = null
      Object.assign(a2aBindingForm, {
        principalId: localAgentPrincipals.value[0]?.id ?? 0,
        remoteAgentId: 0,
        remoteAgentRevisionId: 0,
        toolName: '',
        allowedSkillIds: [],
        riskLevel: 'READ',
        permissionKey: '',
        timeoutMs: DEFAULT_A2A_TIMEOUT_MS,
        enabled: true,
      })
      a2aBindingDialogVisible.value = true
    } catch {
      ElMessage.error('加载可协作的外部 Agent 失败')
    } finally {
      a2aBindingLoading.value = false
    }
  }

  async function handleA2aRemoteAgentChanged(remoteAgentId?: number) {
    const seq = ++a2aDetailReqSeq
    selectedRemoteAgentDetail.value = null
    a2aBindingForm.remoteAgentRevisionId = 0
    a2aBindingForm.allowedSkillIds = []
    a2aBindingForm.toolName = ''
    a2aBindingForm.permissionKey = ''
    if (!remoteAgentId) {
      a2aBindingLoading.value = false
      return
    }
    const remote = trustedRemoteAgents.value.find((item) => item.id === remoteAgentId)
    if (!remote?.currentRevisionId) {
      a2aBindingLoading.value = false
      return
    }
    if (!canBindRemote.value) return
    a2aBindingLoading.value = true
    try {
      const { data } = await getA2aRemoteAgent(remoteAgentId)
      if (seq !== a2aDetailReqSeq || a2aBindingForm.remoteAgentId !== remoteAgentId) return
      selectedRemoteAgentDetail.value = data
      const revision = data.revisions.find((item) => item.id === remote.currentRevisionId
        && item.reviewStatus === 'APPROVED')
      if (!revision) throw new Error('该外部 Agent 当前没有已审核可用的版本')
      a2aBindingForm.remoteAgentRevisionId = revision.id
      a2aBindingForm.allowedSkillIds = revision.protocolSkills.map((skill) => skill.id)
      a2aBindingForm.toolName = safeA2aToolName(remote.remoteAgentKey)
      a2aBindingForm.permissionKey = `a2a:remote-agent:${remote.remoteAgentKey}:invoke`
    } catch {
      if (seq !== a2aDetailReqSeq || a2aBindingForm.remoteAgentId !== remoteAgentId) return
      ElMessage.error('加载外部 Agent 可用版本失败')
    } finally {
      if (seq === a2aDetailReqSeq) {
        a2aBindingLoading.value = false
      }
    }
  }

  function addA2aBinding() {
    if (!a2aBindingForm.principalId || !a2aBindingForm.remoteAgentId
      || !a2aBindingForm.remoteAgentRevisionId || !a2aBindingForm.allowedSkillIds.length) {
      ElMessage.warning('请选择当前 Agent 的协作身份、外部 Agent，以及至少一项可委派任务')
      return
    }
    if (!/^[A-Za-z][A-Za-z0-9_]{1,127}$/.test(a2aBindingForm.toolName || '')) {
      ElMessage.warning('调用标识格式不正确：需以英文字母开头，只能包含字母、数字和下划线')
      return
    }
    if (remoteAgentBindings.value.some((item) => item.remoteAgentRevisionId
      === a2aBindingForm.remoteAgentRevisionId)) {
      ElMessage.warning('这个外部 Agent 版本已添加')
      return
    }
    remoteAgentBindings.value.push({
      ...a2aBindingForm,
      allowedSkillIds: [...a2aBindingForm.allowedSkillIds],
      priority: remoteAgentBindings.value.length,
    })
    a2aBindingDialogVisible.value = false
  }

  function removeA2aBinding(index: number) {
    remoteAgentBindings.value = remoteAgentBindings.value
      .filter((_, itemIndex) => itemIndex !== index)
      .map((binding, priority) => ({ ...binding, priority }))
  }

  function moveA2aBinding(index: number, delta: number) {
    const target = index + delta
    if (target < 0 || target >= remoteAgentBindings.value.length) return
    const next = [...remoteAgentBindings.value]
    ;[next[index], next[target]] = [next[target], next[index]]
    remoteAgentBindings.value = next.map((binding, priority) => ({ ...binding, priority }))
  }

  function openSkillPicker(replaceIndex?: number) {
    if (!canBindSkills.value) {
      ElMessage.warning('当前账号只能查看，不能修改 Skill')
      return
    }
    const normalizedIndex = Number.isInteger(replaceIndex) ? Number(replaceIndex) : null
    skillReplaceTargetIndex.value = normalizedIndex
    const target = normalizedIndex == null ? null : skillBindings.value[normalizedIndex]
    skillPickerKeyword.value = target?.name || ''
    skillPickerRows.value = []
    skillPickerVisible.value = true
    void loadSkillPicker()
  }

  async function loadSkillPicker() {
    const seq = ++skillPickerReqSeq
    const search = skillPickerKeyword.value.trim() || undefined
    const agentProjectCode = form.projectCode || projectCodeById(form.projectId) || undefined
    skillPickerLoading.value = true
    try {
      const { data } = await listBindableAgentSkillVersions({
        search,
        agentProjectCode,
        ...(independentAgent.value && !isNew ? { agentId } : {}),
      })
      if (seq !== skillPickerReqSeq) return
      skillPickerRows.value = (Array.isArray(data) ? data : []).map(({ skill, version }) => ({
        rowKey: `${skill.id}:${version.id}`,
        skill,
        version,
      }))
    } catch {
      if (seq !== skillPickerReqSeq) return
      skillPickerRows.value = []
      ElMessage.error('加载可添加的 Skill 失败')
    } finally {
      if (seq === skillPickerReqSeq) {
        skillPickerLoading.value = false
      }
    }
  }

  function canChooseSkillRow(row: SkillPickerRow) {
    const replaceIndex = skillReplaceTargetIndex.value
    if (replaceIndex != null) {
      const target = skillBindings.value[replaceIndex]
      return Boolean(target)
        && target.skillId === row.skill.id
        && target.skillVersionId !== row.version.id
    }
    return !skillBindings.value.some((binding) =>
      binding.publisher?.toLowerCase() === row.skill.publisher.toLowerCase()
        && binding.name === row.skill.name,
    )
  }

  function chooseSkillRow(row: SkillPickerRow) {
    if (!canChooseSkillRow(row)) return
    const replaceIndex = skillReplaceTargetIndex.value
    const previous = replaceIndex == null ? null : skillBindings.value[replaceIndex]
    const wasReviewed = previous?.scriptPolicy === 'SANDBOX_REVIEWED' && previous.skillVersionId !== row.version.id
    boundSkillVersionMap.value = {
      ...boundSkillVersionMap.value,
      [row.version.id]: row.version,
    }
    const next: AgentSkillBindingConfig = {
      skillId: row.skill.id,
      skillVersionId: row.version.id,
      publisher: row.skill.publisher,
      name: row.skill.name,
      displayName: row.skill.displayName,
      version: row.version.version,
      sourceSha256: row.version.sourceSha256,
      hasScripts: row.version.hasScripts,
      activationMode: previous?.activationMode || 'MODEL_SELECTED',
      scriptPolicy: 'DENY',
      required: previous?.required || false,
      enabled: previous?.enabled ?? true,
      priority: replaceIndex == null ? skillBindings.value.length : replaceIndex,
    }
    if (replaceIndex == null) {
      skillBindings.value = [...skillBindings.value, next]
    } else {
      const bindings = [...skillBindings.value]
      bindings[replaceIndex] = next
      skillBindings.value = bindings
    }
    skillPickerVisible.value = false
    if (wasReviewed) {
      ElMessage.warning('Skill 版本已更换，脚本执行策略已重置为暂不执行，请核对新版本后重新授权')
    } else {
      ElMessage.success(replaceIndex == null ? 'Skill 已添加到当前草稿' : 'Skill 版本已更换')
    }
  }

  function toggleSkillScriptPolicy(binding: AgentSkillBindingConfig, approved: boolean) {
    if (!binding.hasScripts) return
    if (!canWriteAgent.value || !canApproveSkillScripts.value) {
      ElMessage.warning('需要当前项目 Agent 写权限与全局 skill:script:approve 权限才能修改脚本执行策略')
      return
    }
    binding.scriptPolicy = approved ? 'SANDBOX_REVIEWED' : 'DENY'
    if (approved && !sandboxConfig.enabled) {
      sandboxConfig.enabled = true
    }
  }

  function openSkillDetail(binding: Pick<AgentSkillBindingConfig, 'skillId' | 'skillVersionId'>) {
    if (!binding.skillId) return
    router.push({
      path: `/skills/${binding.skillId}`,
      query: binding.skillVersionId ? { versionId: String(binding.skillVersionId) } : undefined,
    })
  }

  function openSandboxRecords() {
    const slugOrId = form.keySlug?.trim() || (!isNew ? agentId : '')
    router.push({
      path: '/sandbox',
      query: {
        tab: 'tasks',
        ...(slugOrId ? { keyword: `agent/${slugOrId}` } : {}),
      },
    })
  }

  function handleSkillRequiredChange(binding: AgentSkillBindingConfig) {
    if (binding.required) binding.enabled = true
  }

  function moveSkillBinding(index: number, delta: number) {
    const target = index + delta
    if (target < 0 || target >= skillBindings.value.length) return
    const next = [...skillBindings.value]
    ;[next[index], next[target]] = [next[target], next[index]]
    skillBindings.value = next.map((binding, priority) => ({ ...binding, priority }))
  }

  function removeSkillBinding(index: number) {
    skillBindings.value = skillBindings.value
      .filter((_, itemIndex) => itemIndex !== index)
      .map((binding, priority) => ({ ...binding, priority }))
  }

  function validateJson(value: string, label: string) {
    if (!value.trim()) return
    try {
      JSON.parse(value)
    } catch {
      throw new Error(`${label} JSON 格式无效`)
    }
  }

  function buildConfigDraft(): AgentConfigDraft {
    const root = withAgentPolicy(entryConfigText.value, policyText.value)
    const usesSystems = prepareBusinessDraft(root, independentAgent.value ? undefined
      : { code: form.projectCode || '', enabled: useProjectCapabilities.value })
    if (usesSystems && isNew) throw new Error('先保存 Agent，再挂载已授权的业务系统')
    if (usesSystems && (remoteAgentBindings.value.some(row => row.enabled !== false)
      || skillBindings.value.some(row => row.enabled !== false)))
      throw new Error('业务系统查询不能与外部 Agent 或 Skill 混用，请先核对绑定')
    if (usesSystems && (sandboxConfig.enabled || root.managedExecutor?.enabled || handoffAgents.value.length
      || middlewareForm.beforeModelCapability.trim() || middlewareForm.afterModelCapability.trim()))
      throw new Error('业务系统查询不能同时启用执行器、沙箱、能力钩子或应用委派，请先核对配置')
    if (usesSystems && workflowTools.value.some(tool => tool.enabled !== false && (tool.riskLevel !== 'READ' || tool.readOnly === false)))
      throw new Error('挂载业务系统的智能体只能绑定经核验的本地只读 Workflow')
    if (root.marketTools !== undefined) {
      if (isNew) throw new Error('市场连接须绑定已经保存的应用。')
      root.marketTools = readMarketTools(root.marketTools)
    }
    if (supervisor.engineProfile && supervisor.interactivePlanner)
      throw new Error('请在「对话与决策」重新选择主引擎，专用主引擎不能与交互式查询引擎同时启用。')
    const creatingIndependent = isNew && independentAgent.value
    const modelInstanceId = creatingIndependent ? '' : supervisor.modelInstanceId || ''
    const selection = readModelSelection(creatingIndependent ? undefined : supervisor.modelSelection)
    const issue = modelSelectionIssue(selection, modelInstanceId, supervisor.engineProfile)
    if (issue) throw new Error(issue)
    const previousId = (draftConfig.value ?? activeConfig.value)?.modelInstanceId || ''
    if (modelCatalogReady.value && (selection.mode !== 'FIXED' || previousId !== modelInstanceId)) {
      const ids = new Set(recommendedModels.value.map(item => item.id))
      if ((modelInstanceId && !ids.has(modelInstanceId)) || selection.modelInstanceIds.some(id => !ids.has(id)))
        throw new Error('原模型已不可用或不满足当前能力要求，请在「模型与决策」中重新选择。')
    }
    // An unrelated edit must preserve instance routing when no selection policy was configured.
    if (isNew || root.modelSelection !== undefined || selection.mode !== 'FIXED' || previousId !== modelInstanceId)
      root.modelSelection = selection.mode === 'LIMITED' ? selection : { mode: selection.mode }
    // Runtime binds the currently authorized profile on save. Never replay an older version's binding.
    delete root.engineBinding
    if (supervisor.engineProfile) root.engineProfile = supervisor.engineProfile
    else delete root.engineProfile
    if (supervisor.interactivePlanner) root.interactivePlanner = supervisor.interactivePlanner
    else delete root.interactivePlanner
    writeWorkflowPolicies(root, workflowTools.value, workflowPolicies.value)
    const business = discoveryConfig(independentAgent.value ? '{}' : entryConfigText.value)
    if (!business) throw new Error('请检查扩展配置中的业务能力范围')
    if (business.settings.scope && business.settings.scope.projectCode !== form.projectCode)
      throw new Error('能力范围与当前项目不匹配，请在能力管理中重新选择')
    const executor = root?.managedExecutor
    if (executor?.enabled === true && executor.executorProvider === '') {
      throw new Error('请在任务委派中选择托管执行器，或选择禁用委派')
    }
    const toolNames = new Set<string>()
    for (const tool of workflowTools.value) {
      if (!tool.riskLevel) throw new Error(`请确认 Workflow“${tool.workflowName || tool.workflowId}”的操作类型`)
      if (!/^[A-Za-z][A-Za-z0-9_]{1,127}$/.test(tool.toolName || '')) {
        throw new Error(`Workflow“${tool.workflowName || tool.workflowId}”的调用标识格式不正确`)
      }
      if (toolNames.has(tool.toolName)) throw new Error(`调用标识重复：${tool.toolName}`)
      toolNames.add(tool.toolName)
      validateJson(tool.inputSchemaOverrideJson || '', `${tool.toolName} 自定义输入格式`)
      validateJson(tool.outputSchemaOverrideJson || '', `${tool.toolName} 自定义输出格式`)
    }
    for (const binding of remoteAgentBindings.value) {
      if (!/^[A-Za-z][A-Za-z0-9_]{1,127}$/.test(binding.toolName || '')) {
        throw new Error(`外部 Agent“${binding.remoteAgentKey || binding.remoteAgentId}”的调用标识格式不正确`)
      }
      if (toolNames.has(binding.toolName)) throw new Error(`调用标识重复：${binding.toolName}`)
      toolNames.add(binding.toolName)
      if (!binding.allowedSkillIds.length) throw new Error(`${binding.toolName} 至少需要选择一项可委派任务`)
    }
    if (sandboxExecutionActive.value && sandboxEvaluation.value.blocking) {
      throw new Error(`沙箱运行要求未满足：${sandboxEvaluation.value.title}（${sandboxEvaluation.value.detail}）`)
    }
    // RuntimeAgentConfigViewMapper persists this setting from the structured memory policy.
    if (root.memory && typeof root.memory === 'object' && !Array.isArray(root.memory)) {
      delete (root.memory as Record<string, unknown>).compactionEnabled
      if (!Object.keys(root.memory).length) delete root.memory
    }
    return {
      systemPrompt: supervisor.systemPrompt || '',
      modelInstanceId,
      maxPlanSteps: supervisor.maxPlanSteps,
      maxWorkflowCalls: supervisor.maxWorkflowCalls,
      maxReplans: supervisor.maxReplans,
      totalTimeoutMs: supervisor.totalTimeoutMs,
      workflowTimeoutMs: supervisor.workflowTimeoutMs,
      pageBridgeTimeoutMs: supervisor.pageBridgeTimeoutMs,
      parallelReadOnly: supervisor.parallelReadOnly,
      policyProfile: supervisor.policyProfile,
      toolCatalogMode: usesSystems ? 'PROJECT_CAPABILITIES' : independentAgent.value ? 'ALLOW_LIST' : supervisor.toolCatalogMode,
      memory: { ...memoryPolicy },
      sandbox: {
        enabled: Boolean(sandboxConfig.enabled),
        environmentId: String(sandboxConfig.environmentId ?? '').trim(),
        python: Boolean(sandboxConfig.enabled && sandboxConfig.python),
        javascript: Boolean(sandboxConfig.enabled && sandboxConfig.javascript),
        visionEnabled: Boolean(sandboxConfig.enabled && sandboxConfig.readFiles && sandboxConfig.visionEnabled),
        readFiles: Boolean(sandboxConfig.enabled && sandboxConfig.readFiles),
        writeFiles: Boolean(sandboxConfig.enabled && sandboxConfig.writeFiles),
        reuseFiles: Boolean(sandboxConfig.enabled && sandboxConfig.reuseFiles),
      },
      configJson: mergeAgentP1Config(JSON.stringify(root), middlewareForm, handoffAgents.value).trim() || null,
      tools: workflowTools.value.map(({ knowledgeBaseId: _readOnly, ...tool }, priority) => ({ ...tool, priority })),
      remoteAgents: remoteAgentBindings.value.map((binding, priority) => ({
        principalId: binding.principalId,
        remoteAgentId: binding.remoteAgentId,
        remoteAgentRevisionId: binding.remoteAgentRevisionId,
        remoteAgentKey: binding.remoteAgentKey,
        toolName: binding.toolName,
        allowedSkillIds: [...binding.allowedSkillIds],
        riskLevel: binding.riskLevel,
        permissionKey: binding.permissionKey,
        timeoutMs: binding.timeoutMs,
        enabled: binding.enabled !== false,
        priority,
      })),
      skills: skillBindings.value.map((binding, priority) => ({
        skillId: binding.skillId,
        skillVersionId: binding.skillVersionId,
        activationMode: binding.activationMode || 'MODEL_SELECTED',
        scriptPolicy: binding.scriptPolicy === 'SANDBOX_REVIEWED' ? 'SANDBOX_REVIEWED' : 'DENY',
        required: Boolean(binding.required),
        enabled: binding.enabled !== false,
        priority,
      })),
    }
  }

  async function handleProjectChange(projectId: number | null | undefined) {
    unconfirmedProject.value = false
    form.projectCode = projectCodeById(projectId)
    if (isNew) {
      useProjectCapabilities.value = !independentAgent.value
      if (independentAgent.value) {
        form.allowedRoles = []
        supervisor.modelInstanceId = ''
        supervisor.modelSelection = readModelSelection()
      }
    }
    const scope = discoveryConfig(entryConfigText.value)?.settings.scope
    if (!independentAgent.value && scope && scope.projectCode !== form.projectCode) {
      ElMessage.warning('原项目的能力选择已保留。请切回原项目，或在能力管理中重新选择。')
    }
  }

  const snapshot = computed(() => JSON.stringify([
    form, supervisor, workflowTools.value, workflowPolicies.value, skillBindings.value, remoteAgentBindings.value,
    entryConfigText.value, policyText.value, middlewareForm, handoffAgents.value, memoryPolicy, sandboxConfig,
  ]))
  const baseline = ref<string>()
  const hasChanges = computed(() => baseline.value !== undefined && baseline.value !== snapshot.value)
  const debugRevision = ref(0)
  function markSaved(value = snapshot.value) {
    baseline.value = value
    debugRevision.value++
  }

  function handleSave() {
    return saveDraft()
  }

  function requireIdentity() {
    if (form.name.trim() && form.keySlug.trim()) return true
    basicDialog.value = 'save'
    return false
  }

  function applyContext(context: AgentDraftEditContext) {
    if (!context.revision) throw new Error('草稿修订无效，请重新加载')
    draftRevision.value = context.revision
    profileContext.value = {
      projectId: context.projectId,
      projectCode: context.projectCode,
      plannerProfiles: context.plannerProfiles ?? [],
      engineProfiles: context.engineProfiles ?? [],
    }
    configVersions.value = currentVersions(context.base, context.active)
    if (context.identity) {
      Object.assign(form, {
        name: context.identity.name, keySlug: context.identity.keySlug,
        enabled: context.identity.enabled, visibility: context.identity.visibility,
        projectId: context.projectId, projectCode: context.projectCode,
        description: context.identity.description || '',
        allowedRoles: parseAllowedRoles(context.identity.allowedRolesJson),
      })
    }
    if (context.base) loadConfigToForm(context.base)
    else {
      supervisor.modelInstanceId = ''
      supervisor.modelSelection = readModelSelection()
      supervisor.interactivePlanner = ''
      supervisor.engineProfile = ''
      workflowPolicies.value = {}
    }
    markSaved()
  }

  async function saveDraft(): Promise<boolean> {
    if (saving.value || publishing.value || publishingLatestWorkflows.value || !requireIdentity()) return false
    if (!canWriteAgent.value) {
      ElMessage.warning('当前账号无权编辑此 Agent，请核对应用授权或所属项目')
      return false
    }
    saving.value = true
    try {
      const payload = buildPayload()
      const changes = buildConfigDraft()
      // Missing means unchanged. Sending an empty array is an explicit unbind and requires its own permission.
      if (!canBindRemote.value) {
        if (JSON.stringify(remoteAgentBindings.value) !== loadedRemotes) throw new Error('当前账号无权变更外部 Agent 绑定。')
        delete changes.remoteAgents
      }
      if (!canBindSkills.value) {
        if (JSON.stringify(skillBindings.value) !== loadedSkills) throw new Error('当前账号无权变更 Skill 绑定。')
        delete changes.skills
      }
      const identity = {
        name: form.name.trim(), description: form.description || '', allowedRoles: independentAgent.value ? [] : [...(form.allowedRoles || [])],
        projectId: payload.projectId ?? null, projectCode: payload.projectCode ?? null,
      }
      if (isNew && !createdAgentId.value) {
        const { data } = await createAgent(payload)
        createdAgentId.value = data.id
      }
      const id = createdAgentId.value || agentId
      if (isNew && !draftRevision.value) {
        const { data: context } = await getAgentDraftEditContext(id)
        if (context.base) throw new Error('Agent 已创建且配置发生变化，请重新打开后合并修改。')
        draftRevision.value = context.revision
      }
      if (!draftRevision.value) throw new Error('请重新加载最新草稿后再保存。')
      const { data } = await saveAgentDraftIfUnchanged(id, draftRevision.value, changes, identity)
      if (!data.base) throw new Error('配置保存结果无效，请重新打开 Agent 核对。')
      applyContext(data)
      if (isNew) {
        ElMessage.success('Agent 已创建，配置已保存为草稿')
        const section = activeConfigSection.value === 'decision' ? '' : `?section=${activeConfigSection.value}`
        await router.replace(`/agent/${id}/edit${section}`)
      } else {
        ElMessage.success(`草稿 v${data.base.versionNo} 已保存，基本信息已生效，未发布配置。`)
      }
      return true
    } catch (error) {
      const response = (error as { response?: { data?: { code?: string; message?: string } } })?.response
      if (response?.data?.code === 'AGENT_DRAFT_CHANGED') {
        ElMessage.error({ message: '基本信息、草稿或线上版本已变化。当前输入仍保留，请先复制需要保留的内容，再重新加载并合并。',
          duration: 0, showClose: true, grouping: true })
      } else {
        const message = error instanceof Error ? error.message : '保存失败'
        ElMessage.error(`${isNew && createdAgentId.value ? 'Agent 已创建，' : ''}${response?.data?.message || message}`)
      }
      return false
    } finally {
      saving.value = false
    }
  }

  async function handlePublish() {
    if (isNew || !canPublishAgent.value || publishing.value || publishingLatestWorkflows.value || saving.value) return
    if (hasChanges.value) {
      ElMessage.warning('请先保存草稿，核对版本后再发布。')
      return
    }
    const draft = draftConfig.value
    const revision = draftRevision.value
    if (!revision || !draft) {
      ElMessage.warning('没有已保存的待发布草稿。')
      return
    }
    publishing.value = true
    try {
      const { data: review } = await reviewAgentPublication(agentId, draft.id, revision)
      if (review.revision !== revision || !review.workflowVersions) throw new Error('草稿已变化，请重新加载并核对。')
      if (draft.toolCatalogMode === 'PROJECT_CAPABILITIES' && !review.businessReview?.digest)
        throw new Error('业务能力范围尚未核对，已停止发布，请检查服务版本。')
      await confirmDraftPublication(draft, review.workflowVersions, review.businessReview)
      if (hasChanges.value || revision !== draftRevision.value) throw new Error('配置已变化，请重新核对。')
      const { data } = await publishAgentConfigIfUnchanged(agentId, draft.id, revision, review.workflowVersions,
        review.businessReview?.digest)
      if (data.base?.status !== 'ACTIVE') throw new Error('配置发布结果无效，请重新加载后核对。')
      applyContext(data)
      sdkReadinessRefresh.value++
      void refreshWorkflowFreshness()
      activeSection.value = codeDefined.value ? 'overview' : 'config'
      ElMessage.success(`Agent 配置 v${data.base.versionNo} 已发布`)
    } catch (error) {
      if (error === 'cancel' || error === 'close') return
      if ((error as { response?: { status?: number } })?.response?.status === 409) {
        ElMessage.error({ message: '草稿、业务范围或 Workflow 版本已变化，发布已停止。请重新加载并核对。', duration: 0, showClose: true })
      } else ElMessage.error(error instanceof Error ? error.message : '发布失败')
    } finally {
      publishing.value = false
    }
  }

  function openDebug() {
    if (!isNew && canDebugAgent.value) router.push(`/agent/${agentId}/debug`)
  }

  const canReadRuns = computed(() => !independentAgent.value && hasPlatformResourcePermission(
    platformSessionUser.value?.permissionGrants,
    PLATFORM_PERMISSION_RUNOPS_READ,
    'PROJECT',
    null,
    form.projectCode,
  ))
  const canEvaluateAgent = computed(() => !independentAgent.value && hasPlatformResourcePermission(
    platformSessionUser.value?.permissionGrants,
    PLATFORM_PERMISSION_AGENT_EVALUATE,
    'PROJECT',
    null,
    form.projectCode,
  ))

  function openRunRecords(traceId?: string) {
    if (isNew) return
    if (traceId) router.push(`/runops/${encodeURIComponent(traceId)}`)
    else router.push({ path: '/runops', query: { agentId } })
  }

  function openAgentEval() {
    if (!isNew) router.push(`/runops/evals/${agentId}`)
  }

  function openKnowledgeFromOverview() {
    activeSection.value = 'config'
    showConfigSection('knowledge')
    void openKnowledgePicker()
  }

  function loadConfigToForm(config: AgentConfigVersion) {
    Object.assign(supervisor, {
      systemPrompt: config.systemPrompt || '',
      modelInstanceId: config.modelInstanceId || '',
      maxPlanSteps: config.maxPlanSteps ?? 6,
      maxWorkflowCalls: config.maxWorkflowCalls ?? 4,
      maxReplans: config.maxReplans ?? 2,
      totalTimeoutMs: config.totalTimeoutMs ?? DEFAULT_TOTAL_TIMEOUT_MS,
      workflowTimeoutMs: config.workflowTimeoutMs ?? DEFAULT_WORKFLOW_TIMEOUT_MS,
      pageBridgeTimeoutMs: config.pageBridgeTimeoutMs ?? DEFAULT_PAGE_BRIDGE_TIMEOUT_MS,
      parallelReadOnly: config.parallelReadOnly !== false,
      policyProfile: config.policyProfile || 'STANDARD',
      toolCatalogMode: config.toolCatalogMode === 'PROJECT_CAPABILITIES' ? 'PROJECT_CAPABILITIES' : 'ALLOW_LIST',
    })
    entryConfigText.value = config.configJson || '{}'
    if (discoveryConfig(entryConfigText.value)?.root.businessDiscovery?.ownerEnabled === false)
      useProjectCapabilities.value = false
    const root = readConfigObject(entryConfigText.value, '扩展配置')
    Object.assign(memoryPolicy, DEFAULT_MEMORY_POLICY, config.memory || {})
    supervisor.modelSelection = readModelSelection(root.modelSelection)
    supervisor.engineProfile = typeof root.engineProfile === 'string' ? root.engineProfile : ''
    supervisor.interactivePlanner = typeof root.interactivePlanner === 'string' ? root.interactivePlanner : ''
    workflowPolicies.value = readWorkflowPolicies(root.workflowPolicies)
    policyText.value = JSON.stringify(root.policy ?? {}, null, 2)
    const parsedP1 = parseAgentP1Config(entryConfigText.value)
    Object.assign(middlewareForm, parsedP1.middleware)
    handoffAgents.value = parsedP1.handoffAgents
    independentKnowledgeWorkflows.clear()
    workflowTools.value = (config.tools || []).map(({ knowledgeBaseId, ...tool }, priority) => {
      if (Number.isSafeInteger(knowledgeBaseId) && Number(knowledgeBaseId) > 0
        && Number.isSafeInteger(tool.workflowVersionId) && Number(tool.workflowVersionId) > 0 && tool.workflowId?.trim()) {
        independentKnowledgeWorkflows.set(Number(knowledgeBaseId), tool.workflowId)
      }
      return { ...tool, priority }
    })
    remoteAgentBindings.value = (config.remoteAgents || []).map((binding, priority) => ({
      ...binding,
      allowedSkillIds: [...(binding.allowedSkillIds || [])],
      enabled: binding.enabled !== false,
      priority,
    }))
    skillBindings.value = (config.skills || []).map((binding, priority) => ({
      ...binding,
      activationMode: binding.activationMode || 'MODEL_SELECTED',
      scriptPolicy: binding.scriptPolicy === 'SANDBOX_REVIEWED' ? 'SANDBOX_REVIEWED' : 'DENY',
      required: Boolean(binding.required),
      enabled: binding.enabled !== false,
      priority,
    }))
    loadedRemotes = JSON.stringify(remoteAgentBindings.value)
    loadedSkills = JSON.stringify(skillBindings.value)
    Object.assign(sandboxConfig, DEFAULT_SANDBOX_CONFIG, config.sandbox || {})
  }

  async function handleCopyVersion(config: AgentConfigVersion) {
    if (!canWriteAgent.value || publishing.value || saving.value || publishingLatestWorkflows.value) return
    try {
      await ElMessageBox.confirm(
        `将 v${config.versionNo} 复制为新的可编辑草稿；现有草稿和未保存的配置会被替换。确认继续？`,
        '复制配置版本',
        { type: 'warning' },
      )
      if (!draftRevision.value) throw new Error('尚未读取当前草稿，请重新加载后再复制。')
      const { data } = await copyAgentConfigToDraftIfUnchanged(agentId, config.id, draftRevision.value)
      if (!data.base) throw new Error('草稿复制结果无效，请重新加载后核对。')
      applyContext(data)
      activeSection.value = 'config'
      activeConfigSection.value = 'decision'
      ElMessage.success(`已从 v${config.versionNo} 创建草稿 v${data.base.versionNo}`)
    } catch (error) {
      if (error !== 'cancel' && error !== 'close') {
        const response = (error as { response?: { data?: { code?: string } } })?.response
        if (response?.data?.code === 'AGENT_DRAFT_CHANGED') {
          ElMessage.error({ message: '草稿已被其他人或 AI 修改，未复制版本。当前输入仍保留，请先复制需要保留的内容，再重新加载并合并。',
            duration: 0, showClose: true, grouping: true })
        } else {
          ElMessage.error(error instanceof Error && error.message ? error.message : '复制配置版本失败')
        }
      }
    }
  }

  async function loadAgent() {
    if (isNew) return
    pageLoading.value = true
    try {
      const { data } = await getAgent(agentId)
      entryToForm(data)
      if (codeDefined.value || (!canWriteAgent.value && !route.query.tab && !route.query.section)) {
        if (activeSection.value === 'config') activeSection.value = 'overview'
      }
      await loadAgentConfig()
    } catch {
      ElMessage.error('加载 Agent 失败')
    } finally {
      pageLoading.value = false
    }
  }

  async function loadAgentConfig() {
    if (isNew) return
    const { data: context } = await getAgentDraftEditContext(agentId)
    applyContext(context)
    void refreshWorkflowFreshness()
  }

  async function loadScanProjects() {
    scanProjects.value = await projectStore.fetchProjects() ?? []
    if (!isNew) return
    const { projectId, projectCode } = route.query
    if (projectId !== undefined || projectCode !== undefined) {
      const matches = scanProjects.value.filter(item =>
        (projectId === undefined || String(item.id) === projectId) && (projectCode === undefined || item.projectCode === projectCode))
      if (matches.length !== 1 || !matches[0].projectCode || route.query.scope === 'all') {
        unconfirmedProject.value = true
        form.projectCode = null
        ElMessage.warning('地址中的项目无法确认，请重新选择所属范围。')
        return
      }
      form.projectId = matches[0].id
      form.projectCode = matches[0].projectCode
    } else if (!canCreateIndependentAgent.value) {
      unconfirmedProject.value = true
    }
    useProjectCapabilities.value = !independentAgent.value
  }

  let modelRequest = 0
  async function loadModelInstances() {
    const request = ++modelRequest
    const forUse = independentAgent.value
    if ((forUse && (isNew || !canWriteAgent.value)) || (!forUse && !canLoadModelCatalog())) {
      modelCatalogReady.value = false
      llmModelInstances.value = []
      llmModelInstancesLoading.value = false
      return
    }
    llmModelInstancesLoading.value = true
    llmModelInstancesLoadError.value = false
    try {
      const { data } = await getModelInstances(forUse
        ? { modelType: 'LLM', forUse: true, appId: agentId, appKind: 'AGENT' }
        : { modelType: 'LLM' })
      if (request === modelRequest) {
        llmModelInstances.value = normalizeActiveModelInstances(data, 'LLM')
        modelCatalogReady.value = true
      }
    } catch {
      if (request !== modelRequest) return
      llmModelInstances.value = []
      modelCatalogReady.value = false
      llmModelInstancesLoadError.value = true
    } finally {
      if (request === modelRequest) llmModelInstancesLoading.value = false
    }
  }

  watch(independentAgent, () => {
    if (independentAgent.value && activeConfigSection.value === 'remote') activeConfigSection.value = 'decision'
    modelRequest++
    llmModelInstances.value = []
    modelCatalogReady.value = false
    llmModelInstancesLoadError.value = false
    if (!pageLoading.value) void loadModelInstances()
  })

  function handleModelSelectVisible(visible: boolean) {
    if (visible) void loadModelInstances()
  }

  onMounted(async () => {
    try {
      await Promise.all([loadScanProjects(), loadAgent()])
      await loadModelInstances()
      if (isNew) markSaved()
      if (independentAgent.value && activeConfigSection.value === 'remote') activeConfigSection.value = 'decision'
      if (queryConfigSection === 'basic' && !codeDefined.value) showConfigSection('basic')
    } finally {
      pageLoading.value = false
    }
  })

  onUnmounted(() => {
    modelRequest++
    workflowSelectionRequest++
    sameProjectAgentsReqSeq++
    knowledgeOptionsReqSeq++
    a2aDetailReqSeq++
    skillPickerReqSeq++
    if (workflowPickerSearchTimer) clearTimeout(workflowPickerSearchTimer)
  })

  return {
    route,
    router,
    a2aSkillLabel,
    canReadRuns,
    canEvaluateAgent,
    openRunRecords,
    openAgentEval,
    openKnowledgeFromOverview,
    generalWorkflowTools,
    knowledgePickerVisible,
    knowledgeOptions,
    knowledgeOptionsLoading,
    knowledgeLoadError,
    knowledgeAddingKey,
    knowledgeOptionKey,
    knowledgeTools,
    generalWorkflowEntries,
    useProjectCapabilities,
    businessSummary,
    knowledgeToolLabel,
    knowledgeOptionAttached,
    loadKnowledgeOptions,
    openKnowledgePicker,
    addKnowledgeBase,
    removeWorkflowToolById,
    moveGeneralWorkflowTool,
    advancedSettingsVisible,
    systemPromptDialogVisible,
    systemPromptDraft,
    workflowPickerVisible,
    workflowPickerApplying,
    workflowPickerKeyword,
    workflowPickerSelection,
    workflowPickerPage,
    workflowPickerPageSize,
    workflowPickerRows,
    workflowPickerTotal,
    workflowPickerLoading,
    agentId,
    isNew,
    activeSection,
    activeConfigSection,
    formRef,
    basicDialog,
    slugEditable,
    pageLoading,
    saving,
    publishing,
    publishingLatestWorkflows,
    workflowFreshness,
    scanProjects,
    llmModelInstances: scopedModels,
    recommendedModels,
    requiredModelFeatures,
    modelCatalogReady,
    llmModelInstancesLoading,
    llmModelInstancesLoadError,
    publishedWorkflows,
    workflowTools,
    workflowPolicies,
    requiredWorkflow,
    remoteAgentBindings,
    a2aBindingDialogVisible,
    a2aBindingLoading,
    trustedRemoteAgents,
    localAgentPrincipals,
    a2aBindingForm,
    a2aPrincipalSelection,
    a2aRemoteAgentSelection,
    a2aTimeoutSeconds,
    selectedA2aRemoteAgent,
    selectedA2aRemoteRevision,
    a2aBindingReady,
    skillBindings,
    skillPickerVisible,
    skillPickerKeyword,
    skillPickerLoading,
    skillPickerRows,
    skillReplaceTargetIndex,
    policyText,
    entryConfigText,
    plannerProfiles,
    engineProfiles,
    supervisor,
    memoryPolicy,
    sandboxConfig,
    sandboxOptions,
    sandboxOptionsLoading,
    sandboxOptionsError,
    isSandboxPlatformAdmin,
    canSelectSandboxEnv,
    canApproveSkillScripts,
    canGenerateDynamicCode,
    reloadSandboxOptions,
    boundSkillSandboxInfo,
    activeReviewedSkillBindings,
    sandboxExecutionActive,
    sandboxRequiresDynamicCode,
    sandboxRequiredLanguages,
    sandboxRequiredComponents,
    sandboxSkillIdentities,
    sandboxEvaluation,
    sandboxSummaryLabel,
    toggleSkillScriptPolicy,
    openSkillDetail,
    openSandboxRecords,
    totalTimeoutSeconds,
    workflowTimeoutSeconds,
    pageBridgeTimeoutSeconds,
    writableScanProjects,
    canCreateIndependentAgent,
    unconfirmedProject,
    independentAgent,
    canManageAgent,
    canWriteAgent,
    codeDefined,
    sdkReadinessRefresh,
    sourceDefinition,
    sourceDependencies,
    canDebugAgent,
    canPublishAgent,
    canReadEmbed,
    canManageEmbed,
    canBindRemote,
    canBindSkills,
    openSystemPromptEditor,
    applySystemPromptDraft,
    isDevelopmentPolicy,
    openPolicySettings,
    policyProfileHint,
    form,
    rules,
    activeConfig,
    draftConfig,
    staleWorkflowTools,
    newerWorkflowVersion,
    refreshWorkflowFreshness,
    handlePublishLatestWorkflows,
    selectedModelLabel,
    projectSummaryLabel,
    showConfigSection,
    showVersionSection,
    riskLabel,
    riskToneClass,
    workflowSummary,
    projectOptionLabel,
    projectCodeById,
    workflowById,
    openWorkflowPicker,
    scheduleWorkflowPickerSearch,
    toggleWorkflowPickerRow,
    applyWorkflowPickerSelection,
    workflowInitial,
    workflowAvatarClass,
    workflowKindTagType,
    loadWorkflowPickerPage,
    syncReadOnly,
    openA2aTrustWorkspace,
    openA2aRemoteAgentCatalog,
    openA2aBindingDialog,
    handleA2aRemoteAgentChanged,
    addA2aBinding,
    removeA2aBinding,
    moveA2aBinding,
    middlewareForm,
    handoffAgents,
    sameProjectAgents,
    sameProjectAgentsLoading,
    handoffDraft,
    syncAgentP1ToEntryConfig,
    loadSameProjectAgents,
    addSameProjectHandoff,
    removeSameProjectHandoff,
    openSkillPicker,
    loadSkillPicker,
    canChooseSkillRow,
    chooseSkillRow,
    handleSkillRequiredChange,
    moveSkillBinding,
    removeSkillBinding,
    buildConfigDraft,
    handleProjectChange,
    hasChanges,
    debugRevision,
    handleSave,
    saveDraft,
    handlePublish,
    openDebug,
    handleCopyVersion,
    loadAgent,
    loadAgentConfig,
    loadModelInstances,
    handleModelSelectVisible,
    formatWorkflowVersionLabel,
    formatWorkflowKindLabel,
  }
}

export type AgentEditor = ReturnType<typeof useAgentEditor>

const AGENT_EDITOR_KEY: InjectionKey<AgentEditor> = Symbol('agentEditor')

export function provideAgentEditor(editor: AgentEditor) {
  provide(AGENT_EDITOR_KEY, editor)
}

export function useAgentEditorContext(): AgentEditor {
  const editor = inject(AGENT_EDITOR_KEY)
  if (!editor) throw new Error('useAgentEditorContext() must be used inside AgentEdit')
  return editor
}
