import { computed, ref, watch, type MaybeRefOrGetter, toValue } from 'vue'
import { listEmbedCredentialPolicies, type EmbedCredentialPolicyView } from '@/api/embedOps'
import { getBusinessResources, type ResourceWorkspace } from '@/api/projectBusinessResources'
import type { AiCodingTaskDetail } from '@/types/aiCodingTask'
import type { ProjectInstance } from '@/types/registry'
import type { ScanProject, SdkAccessCheckResponse } from '@/types/scanProject'
import type { AiOnboardingDisplayStep } from './useSdkAccessWizardData'
import type { SdkAccessWizardManualChecks, SdkAccessWizardStepKey } from './useSdkAccessWizardProgress'
import type { ProjectSdkAccessState } from '../sdkAccessWizardViewModel'

export type SdkCapabilityIconName =
  | 'sdk'
  | 'gateway'
  | 'identity'
  | 'embed-chat'
  | 'page-bridge'
  | 'capabilities'

export type SdkCapabilityTone = 'brand' | 'info' | 'teal' | 'emerald' | 'amber' | 'violet'

export interface SdkCapabilityModuleCard {
  key: 'backend-sdk' | 'gateway-callback' | 'business-identity' | 'embed-chat' | 'page-bridge' | 'business-capabilities'
  icon: SdkCapabilityIconName
  tone: SdkCapabilityTone
  title: string
  description: string
  connected: boolean
  recommendedFirst?: boolean
  statusBadge: string
  factSummary: string
  tags?: string[]
  promptLabel: string
  prompt: string
  manualStep?: SdkAccessWizardStepKey
  actionRoute?: 'resources' | 'pages'
  actionLabel?: string
}

export interface BuildSdkCapabilityModulesInput {
  projectCode: string
  project: ScanProject | null
  instances: ProjectInstance[]
  projectSdkAccessState: ProjectSdkAccessState
  checkResult: SdkAccessCheckResponse | null
  taskDetail: AiCodingTaskDetail | null
  aiDisplaySteps: AiOnboardingDisplayStep[]
  aiReportAvailable: boolean
  manualChecks: SdkAccessWizardManualChecks
  resourceWorkspace: ResourceWorkspace | null
  embedPolicies: EmbedCredentialPolicyView[]
}

function parseInstanceServiceName(instance: ProjectInstance): string | null {
  if (instance.metadataJson) {
    try {
      const parsed: unknown = JSON.parse(instance.metadataJson)
      if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
        const record = parsed as Record<string, unknown>
        const candidates = [record.serviceCode, record.serviceName, record.applicationName, record.appName]
        for (const item of candidates) {
          if (typeof item === 'string' && item.trim()) return item.trim()
        }
      }
    } catch {
      // Ignore malformed metadata JSON
    }
  }
  return null
}

function findReadinessStatus(
  checkResult: SdkAccessCheckResponse | null,
  taskDetail: AiCodingTaskDetail | null,
  key: string,
): string | null {
  const fromCheck = checkResult?.readiness.find(item => item.key === key)?.status
  if (fromCheck) return fromCheck.toUpperCase()
  const fromTask = taskDetail?.readiness.find(item => item.key === key)?.status
  if (fromTask) return fromTask.toUpperCase()
  return null
}

function findReportStep(
  aiReportAvailable: boolean,
  steps: AiOnboardingDisplayStep[],
  stepKey: string,
): AiOnboardingDisplayStep | undefined {
  if (!aiReportAvailable) return undefined
  return steps.find(item => item.stepKey === stepKey)
}

export function buildSdkAccessCapabilityModules(
  input: BuildSdkCapabilityModulesInput,
): SdkCapabilityModuleCard[] {
  const code = input.project?.projectCode?.trim() || input.projectCode.trim() || '当前项目'
  const onlineInstances = input.instances.filter(item => item.status === 'ONLINE')
  const totalInstances = input.instances.length
  const serviceNames = [...new Set(
    input.instances.map(parseInstanceServiceName).filter((name): name is string => Boolean(name)),
  )]
  const latestSdkVersion = onlineInstances.find(item => item.sdkVersion)?.sdkVersion
    || input.instances.find(item => item.sdkVersion)?.sdkVersion
    || input.project?.sdkVersion
    || ''

  // 1. Backend SDK & Multi-Service Heartbeat
  const sdkConnected = input.projectSdkAccessState === 'connected' || totalInstances > 0
  const sdkFactParts: string[] = []
  if (onlineInstances.length > 0) {
    sdkFactParts.push(`${onlineInstances.length} 个实例在线`)
  } else if (totalInstances > 0) {
    sdkFactParts.push(`已注册 ${totalInstances} 个实例（当前离线）`)
  } else if (sdkConnected) {
    sdkFactParts.push('已完成项目注册与凭据配置')
  } else {
    sdkFactParts.push('尚未收到后端服务注册与实例心跳')
  }
  if (latestSdkVersion) sdkFactParts.push(`SDK ${latestSdkVersion}`)

  const sdkCard: SdkCapabilityModuleCard = {
    key: 'backend-sdk',
    icon: 'sdk',
    tone: 'brand',
    title: '后端 SDK 与多服务连接',
    description: '建立业务后端与 ReachAI 的安全通信和实时心跳；多服务项目可按服务编码逐个接入仓库内的其他微服务。',
    connected: sdkConnected,
    recommendedFirst: !sdkConnected,
    statusBadge: onlineInstances.length > 0 ? '已在线' : (sdkConnected ? '已注册' : '待接入'),
    factSummary: sdkFactParts.join(' · '),
    tags: serviceNames.slice(0, 4),
    promptLabel: sdkConnected ? '继续接入其他子服务' : 'AI 一句话接入',
    prompt: sdkConnected
      ? `帮我检查项目 ${code} 仓库中还有哪些后端子服务未接入 ReachAI，按各自 service-code 补齐 SDK 注册与心跳`
      : '帮我把当前项目接入 ReachAI',
    manualStep: 'starter',
  }

  // 2. Gateway Route & Signed Callback
  const callbackStatus = findReadinessStatus(input.checkResult, input.taskDetail, 'SDK_CALLBACK_READY')
  const gatewayReport = findReportStep(input.aiReportAvailable, input.aiDisplaySteps, 'GATEWAY')
  const gatewayConnected = callbackStatus === 'PASS' || gatewayReport?.status === 'PASS' || input.manualChecks.gateway
  const gatewayCard: SdkCapabilityModuleCard = {
    key: 'gateway-callback',
    icon: 'gateway',
    tone: 'info',
    title: '网关路由与双向回调',
    description: '放行 Nginx 或微服务网关对 /reachai/** 的转发与签名请求头，确保平台能反向调用业务服务且不被登录拦截器误拦。',
    connected: gatewayConnected,
    statusBadge: callbackStatus === 'PASS' ? '回调已验证' : (gatewayConnected ? '已配置' : '按需接入'),
    factSummary: callbackStatus === 'PASS'
      ? '平台到业务服务的签名回调已验证通过'
      : (gatewayConnected ? '已完成网关路由核对，触发调用后将记录回调验证' : '待验证平台到业务服务的反向签名回调链路'),
    promptLabel: gatewayConnected ? '排查或调整网关路由' : 'AI 接入提示词',
    prompt: `帮我检查并打通项目 ${code} 的网关路由与安全放行配置，确保 ReachAI 服务端能正常签名回调 /reachai/** 接口`,
    manualStep: 'gateway',
  }

  // 3. Business Identity Bridge
  const e2eStatus = findReadinessStatus(input.checkResult, input.taskDetail, 'E2E_READY')
  const starterReport = findReportStep(input.aiReportAvailable, input.aiDisplaySteps, 'STARTER')
  const identityMentionedInReport = Boolean(
    starterReport?.status === 'PASS'
    && starterReport.message
    && /身份|identity|SecurityContextBridge|Principal/i.test(starterReport.message),
  )
  const identityConnected = input.manualChecks.identity || e2eStatus === 'PASS' || identityMentionedInReport
  const identityCard: SdkCapabilityModuleCard = {
    key: 'business-identity',
    icon: 'identity',
    tone: 'amber',
    title: '业务身份桥（员工本人权限）',
    description: '将 AI 的每次查询与操作还原为当前登录员工的真实身份、租户与角色，严格沿用原业务系统的行级数据权限校验。',
    connected: identityConnected,
    statusBadge: identityConnected ? '已接入' : '按需接入',
    factSummary: identityConnected
      ? '已接通业务登录态与员工身份上下文还原'
      : '接入后可让业务方法以员工本人身份与权限执行',
    promptLabel: identityConnected ? '核对员工租户与权限隔离' : 'AI 接入提示词',
    prompt: `帮我为项目 ${code} 接入 ReachAI 业务身份桥，从现有登录鉴权体系还原当前员工身份、租户与数据权限`,
    manualStep: 'identity',
  }

  // 4. Embedded Page AI Assistant
  const activePolicies = input.embedPolicies.filter(
    item => item.projectCode === code && item.status === 'ACTIVE',
  )
  const embedTokenReport = findReportStep(input.aiReportAvailable, input.aiDisplaySteps, 'EMBED_TOKEN')
  const embedConnected = e2eStatus === 'PASS'
    || activePolicies.length > 0
    || embedTokenReport?.status === 'PASS'
    || input.manualChecks.frontend
  let embedFact = '尚未在业务前端挂载 AI 助手对话框'
  if (e2eStatus === 'PASS') {
    embedFact = '已完成业务页面真实登录后的对话收发验证'
  } else if (activePolicies.length > 0) {
    embedFact = `已启用 ${activePolicies.length} 条嵌入来源授权策略 · 登录页面发消息即可完成验证`
  } else if (embedConnected) {
    embedFact = '已完成前端对话框与后端换票接口配置'
  }
  const embedCard: SdkCapabilityModuleCard = {
    key: 'embed-chat',
    icon: 'embed-chat',
    tone: 'violet',
    title: '页面嵌入式 AI 助手',
    description: '在业务系统网页右下角或侧栏挂载 AI 助手对话框，员工无需切出业务页面，登录即用、退出自动销毁会话。',
    connected: embedConnected,
    statusBadge: e2eStatus === 'PASS' ? '对话已验证' : (embedConnected ? '已配置' : '按需接入'),
    factSummary: embedFact,
    promptLabel: embedConnected ? '调整嵌入来源或样式挂载' : 'AI 接入提示词',
    prompt: `帮我在项目 ${code} 的前端页面嵌入 ReachAI 助手对话框，接通后端换票接口并配置允许访问的页面来源`,
    manualStep: 'frontend',
  }

  // 5. Page Awareness & Page Bridge Actions
  const resources = input.resourceWorkspace?.resources ?? []
  const pages = resources.filter(item => item.subjectType === 'PAGE')
  const pageActionCount = pages.reduce((sum, page) => sum + (page.actionCount ?? 0), 0)
  const pageBridgeConnected = pages.length > 0
  const pageBridgeCard: SdkCapabilityModuleCard = {
    key: 'page-bridge',
    icon: 'page-bridge',
    tone: 'teal',
    title: '页面感知与交互动作（Page Bridge）',
    description: '让页面助手看懂员工当前打开的列表和表单上下文，支持一句话帮员工自动筛选表格、跨页面跳转和预填单据。',
    connected: pageBridgeConnected,
    statusBadge: pageBridgeConnected ? `已接入 ${pages.length} 页` : '按需接入',
    factSummary: pageBridgeConnected
      ? `已登记 ${pages.length} 个业务页面 · ${pageActionCount} 项页面交互动作`
      : '尚未登记页面感知与 Page Bridge 交互动作',
    promptLabel: pageBridgeConnected ? '继续接入更多业务页面动作' : 'AI 接入提示词',
    prompt: `帮我为项目 ${code} 开启前端全局页面感知，并为常用业务页面接入 Page Bridge 筛选、跳转或填单动作`,
    manualStep: 'frontend',
    actionRoute: pageBridgeConnected ? 'pages' : undefined,
    actionLabel: pageBridgeConnected ? '查看页面资源' : undefined,
  }

  // 6. Business Capabilities & Domain Semantics
  const activeModules = (input.resourceWorkspace?.modules ?? []).filter(item => item.status === 'ACTIVE')
  const capabilities = resources.filter(
    item => item.subjectType === 'BUSINESS_METHOD' || item.subjectType === 'HTTP_API',
  )
  const openCapabilities = capabilities.filter(item => item.stage === 'OPEN')
  const capabilitiesConnected = capabilities.length > 0 || activeModules.length > 0
  const capabilityFactParts: string[] = []
  if (activeModules.length > 0) capabilityFactParts.push(`${activeModules.length} 个业务模块`)
  if (capabilities.length > 0) {
    capabilityFactParts.push(
      openCapabilities.length > 0
        ? `${capabilities.length} 项能力（${openCapabilities.length} 项已开放）`
        : `${capabilities.length} 项已登记能力`,
    )
  }
  const capabilitiesCard: SdkCapabilityModuleCard = {
    key: 'business-capabilities',
    icon: 'capabilities',
    tone: 'emerald',
    title: '业务能力与语义词典',
    description: '开放后端业务查询、统计报表与受控办理接口，并从源码提取术语词典与指标口径，让 AI 真正懂业务、能办事。',
    connected: capabilitiesConnected,
    statusBadge: capabilitiesConnected
      ? (openCapabilities.length > 0 ? `已开放 ${openCapabilities.length} 项` : '已登记')
      : '按需接入',
    factSummary: capabilityFactParts.length > 0
      ? capabilityFactParts.join(' · ')
      : '尚未接入业务模块、查询办理能力与业务语义',
    tags: activeModules.slice(0, 5).map(item => item.name),
    promptLabel: capabilitiesConnected ? '继续扩充业务模块与语义' : 'AI 接入提示词',
    prompt: `帮我盘点项目 ${code} 的业务模块与接口，挑选适合开放的查询和办理能力接入 ReachAI，并提取业务语义`,
    actionRoute: 'resources',
    actionLabel: capabilitiesConnected ? '管理业务资源' : '业务资源管理',
  }

  return [
    sdkCard,
    gatewayCard,
    identityCard,
    embedCard,
    pageBridgeCard,
    capabilitiesCard,
  ]
}

export interface UseSdkAccessCapabilityModulesDeps {
  projectCode: MaybeRefOrGetter<string>
  project: MaybeRefOrGetter<ScanProject | null>
  isSdkBackedProject: MaybeRefOrGetter<boolean>
  instances: MaybeRefOrGetter<ProjectInstance[]>
  projectSdkAccessState: MaybeRefOrGetter<ProjectSdkAccessState>
  checkResult: MaybeRefOrGetter<SdkAccessCheckResponse | null>
  taskDetail: MaybeRefOrGetter<AiCodingTaskDetail | null>
  aiDisplaySteps: MaybeRefOrGetter<AiOnboardingDisplayStep[]>
  aiReportAvailable: MaybeRefOrGetter<boolean>
  manualChecks: SdkAccessWizardManualChecks
}

export function useSdkAccessCapabilityModules(deps: UseSdkAccessCapabilityModulesDeps) {
  const resourceWorkspace = ref<ResourceWorkspace | null>(null)
  const embedPolicies = ref<EmbedCredentialPolicyView[]>([])
  let loadSeq = 0

  async function refreshModuleFacts() {
    const code = toValue(deps.project)?.projectCode?.trim() || toValue(deps.projectCode).trim()
    if (!code || !toValue(deps.isSdkBackedProject)) {
      resourceWorkspace.value = null
      embedPolicies.value = []
      return
    }
    const seq = ++loadSeq
    const [resourcesRes, policiesRes] = await Promise.all([
      getBusinessResources(code).then(res => res.data).catch(() => null),
      listEmbedCredentialPolicies({ projectCode: code, limit: 50 }, { silent: true })
        .then(res => (Array.isArray(res.data) ? res.data : []))
        .catch(() => []),
    ])
    if (seq !== loadSeq) return
    const latestCode = toValue(deps.project)?.projectCode?.trim() || toValue(deps.projectCode).trim()
    if (latestCode !== code) return
    resourceWorkspace.value = resourcesRes
    embedPolicies.value = policiesRes
  }

  watch(
    () => [toValue(deps.project)?.id ?? null, toValue(deps.project)?.projectCode ?? '', toValue(deps.isSdkBackedProject)] as const,
    ([projectId, code, sdkBacked]) => {
      loadSeq += 1
      resourceWorkspace.value = null
      embedPolicies.value = []
      if (projectId && code && sdkBacked) {
        void refreshModuleFacts()
      }
    },
    { immediate: true },
  )

  const allModules = computed(() =>
    buildSdkAccessCapabilityModules({
      projectCode: toValue(deps.projectCode),
      project: toValue(deps.project),
      instances: toValue(deps.instances),
      projectSdkAccessState: toValue(deps.projectSdkAccessState),
      checkResult: toValue(deps.checkResult),
      taskDetail: toValue(deps.taskDetail),
      aiDisplaySteps: toValue(deps.aiDisplaySteps),
      aiReportAvailable: toValue(deps.aiReportAvailable),
      manualChecks: deps.manualChecks,
      resourceWorkspace: resourceWorkspace.value,
      embedPolicies: embedPolicies.value,
    }),
  )

  const connectedModules = computed(() => allModules.value.filter(item => item.connected))
  const availableModules = computed(() => allModules.value.filter(item => !item.connected))

  return {
    allModules,
    connectedModules,
    availableModules,
    resourceWorkspace,
    embedPolicies,
    refreshModuleFacts,
  }
}
