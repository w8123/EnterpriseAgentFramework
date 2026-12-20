import type { RegistrySdkLanguage, SdkRegistrationStatus } from '@/types/registry'

export type ScanStatus = 'created' | 'scanning' | 'scanned' | 'failed'

/** 项目级 HTTP 鉴权；与能力目录管理无关，测试扫描接口及带 projectId 的运行时调用时附加 */
export type ScanProjectAuthType = 'none' | 'api_key'
export type ScanProjectAuthApiKeyIn = 'header' | 'query'

export interface ScanProject {
  id: number
  name: string
  projectCode?: string | null
  projectKind?: 'SCAN' | 'REGISTERED' | 'HYBRID'
  sdkRegistrationStatus?: SdkRegistrationStatus | null
  sdkLanguage?: RegistrySdkLanguage | null
  environment?: string
  owner?: string | null
  visibility?: 'PRIVATE' | 'PROJECT' | 'SHARED' | 'PUBLIC'
  baseUrl: string
  businessPageUrl?: string | null
  contextPath: string
  /** 已上传 OpenAPI 文档的文件名，仅作展示 */
  specFile?: string | null
  /** 是否已上传 OpenAPI 文档；文档内容不随项目返回 */
  openapiDocumentUploaded?: boolean
  toolCount: number
  status: ScanStatus
  errorMessage?: string | null
  authType?: ScanProjectAuthType
  authApiKeyIn?: ScanProjectAuthApiKeyIn | null
  authApiKeyName?: string | null
  authApiKeyValue?: string | null
  /** 列表展示描述，由后端按项目环境、地址等统一生成 */
  description?: string | null
  /** 项目级共享业务背景（最大 3000 UTF-16 字符），供本项目智能体理解业务上下文 */
  projectBackground?: string | null
  /** SDK 注册项目最近心跳上报的 SDK 版本，无实例时为后端 fallback */
  sdkVersion?: string | null
  /** 列表展示 API 数量；默认等同 toolCount */
  apiCount?: number
  /** 列表展示状态摘要 */
  registryStatusSummary?: string | null
  /** 仅 GET /api/scan-projects/:id 返回；列表不含 */
  registryCredentialConfigured?: boolean
  registryAppKey?: string | null
  registryAppSecret?: string | null
  lastScannedAt?: string | null
}

export interface ScanProjectUpsertRequest {
  name: string
  projectCode?: string | null
  projectKind?: 'SCAN' | 'REGISTERED' | 'HYBRID'
  environment?: string
  owner?: string | null
  visibility?: 'PRIVATE' | 'PROJECT' | 'SHARED' | 'PUBLIC'
  baseUrl: string
  businessPageUrl?: string | null
  contextPath: string
  /** OpenAPI 文档文件名；与 specContent 一起提交，留空则保留已上传的文档 */
  specFile?: string | null
  /** OpenAPI 文档内容（JSON 或 YAML），最大 5MB */
  specContent?: string | null
  /** 项目级共享业务背景（最大 3000 UTF-16 字符；省略保留原值，显式空白字符串清空） */
  projectBackground?: string | null
}

/** PATCH /api/scan-projects/:id/registry-credential */
export interface ScanProjectRegistryCredentialSaveRequest {
  appKey: string
  appSecret: string
}

export type SdkAccessCheckStatus = 'PASS' | 'WARN' | 'FAIL' | 'PENDING'

export interface SdkAccessCheckItem {
  key: string
  label: string
  status: SdkAccessCheckStatus
  message: string
  evidence?: string | null
}

export type SdkAccessReadinessKey =
  | 'CODE_READY'
  | 'RUNTIME_READY'
  | 'SDK_CALLBACK_READY'
  | 'E2E_READY'

export interface SdkAccessReadiness {
  key: SdkAccessReadinessKey | string
  label: string
  status: SdkAccessCheckStatus
  message: string
  evidence?: {
    scope?: 'PROJECT' | 'TASK_WINDOW'
    observedAt?: string
    timeKind?: 'LAST_HEARTBEAT' | 'LAST_SUCCESSFUL_CALLBACK'
  } | null
}

export interface SdkAccessCheckResponse {
  projectId: number
  projectCode: string
  overallStatus: SdkAccessCheckStatus
  readiness: SdkAccessReadiness[]
  checks: SdkAccessCheckItem[]
}

export interface SdkRelease {
  version: string
  protocol: number
  runtime: string
  dependencies: string
  notes: string
  upgrade: string
  requirements: Record<string, string>
  sha256: Record<string, string>
}

export interface SdkArtifact {
  /** Matching version first. Older Control servers omit release history. */
  releases?: SdkRelease[]
  type: 'maven' | 'npm' | string
  language: 'java' | 'browser' | string
  coordinates: string
  groupId?: string | null
  artifactId?: string | null
  packageName?: string | null
  version: string
  sourcePolicy: string
  repositoryUrls: string[]
  localInstallCommand?: string | null
  notes?: string | null
  format?: string | null
  downloadUrl?: string | null
  integritySha256?: string | null
  installCommand?: string | null
  fallbackPolicy?: string | null
  requiredFiles?: string[] | null
  /** Path of the tarball inside the extracted onboarding skill zip, e.g. reachai-onboarding/artifacts/...tgz */
  artifactPathWithinSkill?: string | null
  /** Where to run install: business frontend directory that contains package.json */
  installWorkingDirectory?: string | null
  /** Stable installer template; replace {skillExtractDir} with absolute Skill extract root */
  installCommandTemplate?: string | null
  /** Standalone consumer POM served by ReachAI for source-independent Maven local installation */
  pomDownloadUrl?: string | null
  /** SHA-256 for pomDownloadUrl */
  pomIntegritySha256?: string | null
}

export interface GatewayChecklistItem {
  id: string
  description: string
  required: boolean
  verificationHint: string
  failureImpact: string
}

export interface ResponseShape {
  wrapper: 'ApiResult' | 'bare-json' | string
  fields: Record<string, string>
  notes?: string | null
}

export interface AiOnboardingManifest {
  schema: string
  project: {
    id: number
    name: string
    projectCode?: string | null
    projectKind?: string | null
    environment?: string | null
    baseUrl?: string | null
    contextPath?: string | null
    registryAppKey?: string | null
    registryCredentialConfigured: boolean
  }
  aiCodingAccess: {
    enabled: boolean
    accessKey?: string | null
  }
  sdk: {
    version: string
    dependencies: Array<{
      groupId: string
      artifactId: string
      version: string
    }>
    config: {
      registryUrl: string
      appKey?: string | null
      appSecretEnv: string
      projectCode?: string | null
      projectName?: string | null
      projectBaseUrl?: string | null
      projectContextPath?: string | null
      environment?: string | null
    }
  }
  sdkArtifacts?: SdkArtifact[]
  responseShapes?: Record<string, ResponseShape>
  /** Top-level machine checklist; not a ResponseShape comma string */
  gatewayChecklist?: GatewayChecklistItem[]
  endpoints: {
    skillPackageUrl: string
    manifestUrl: string
    sdkAccessCheckUrl: string
  }
  embed: {
    tokenPath: string
    defaultAgentId?: string | null
    defaultAgentKeySlug?: string | null
    allowedAgents: Array<{
      id: string
      keySlug?: string | null
      name: string
      projectCode?: string | null
      enabled: boolean
    }>
  }
  agentProvisioning?: {
    model: string
    defaultKeySlug?: string | null
    provisionAgentUrl?: string | null
    idempotent?: boolean
    createsSupervisorConfig?: boolean
    activatesSupervisorConfig?: boolean
    modelSelection?: string | null
    requiredSteps?: string[]
  }
  agentSupervisor?: {
    model: string
    globalAgentKeySlug?: string | null
    runtimeType?: string | null
    workflowToolCatalog?: string | null
    endpoints?: {
      agentsUrl?: string | null
      configVersionsUrlTemplate?: string | null
      configDraftUrlTemplate?: string | null
      workflowToolAttachUrlTemplate?: string | null
      executeUrl?: string | null
    }
    workflowAiCoding?: {
      skillPackageUrl?: string | null
      createUrl?: string | null
      contextUrlTemplate?: string | null
      patchUrlTemplate?: string | null
      validateUrlTemplate?: string | null
      runUrlTemplate?: string | null
      versionsUrlTemplate?: string | null
      publishUrlTemplate?: string | null
      runsUrlTemplate?: string | null
      requiredSteps?: string[]
    }
    requiredSteps?: string[]
  }
  security: {
    appSecretEnv: string
    secretSetupScriptWithinSkill?: string | null
    secretSetupCommandTemplate?: string | null
    message: string
  }
}

export interface AiCodingAccessUpdateRequest {
  enabled: boolean
  accessKey?: string | null
}

export interface AiCodingAccessResponse {
  enabled: boolean
  accessKey?: string | null
}

export interface ScanProjectScanResult {
  projectId: number
  projectName: string
  toolCount: number
  toolNames: string[]
}

/** GET /api/scan-projects/:id/operation-blockers；与 409 响应体结构一致 */
export interface ScanProjectBlockers {
  blocked: boolean
  tools: string[]
  agents: { agentId: string; agentName: string }[]
  assets: { assetType: 'BUSINESS_METHOD' | 'HTTP_API'; assetId: number; qualifiedName: string; title: string | null }[]
}

export type ScanProjectOperation = 'DELETE' | 'RESCAN'

export interface SdkCapabilityScanResult {
  projectId: number
  projectCode: string
  instanceId: string
  targetUrl: string
  capabilityCount: number
  businessResponse: Record<string, unknown>
}
