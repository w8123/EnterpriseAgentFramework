import type { ToolInfo } from '@/types/tool'
import type { RegistrySdkLanguage, SdkRegistrationStatus } from '@/types/registry'

export type ScanStatus = 'created' | 'scanning' | 'scanned' | 'failed'

/** 与后端 ScanSettings 枚举值一致；说明来源顺序由 SDK Starter 拉取使用 */
export type DescriptionSource =
  | 'SWAGGER_API_OPERATION'
  | 'OPENAPI_OPERATION'
  | 'METHOD_NAME'

export type ParamDescriptionSource =
  | 'SCHEMA_ANNO'
  | 'PARAMETER_ANNO'
  | 'FIELD_NAME'

export interface ScanDefaultFlags {
  enabled: boolean
}

/** 各说明源是否参与解析；未列出或为 true=开启，为 false=不参与（优先级行仍可排序） */
export type SourceEnabledMap<T extends string> = Partial<Record<T, boolean>>

export interface ScanSettings {
  descriptionSourceOrder: DescriptionSource[]
  paramDescriptionSourceOrder: ParamDescriptionSource[]
  /** 缺省或 true=解析该源；false=跳过。未出现的 key 视为 true（兼容旧数据） */
  descriptionSourceEnabled: SourceEnabledMap<DescriptionSource>
  paramDescriptionSourceEnabled: SourceEnabledMap<ParamDescriptionSource>
  httpMethodWhitelist: string[]
  skipDeprecated: boolean
  defaultFlags: ScanDefaultFlags
}

export function getDefaultScanSettings(): ScanSettings {
  return {
    descriptionSourceOrder: ['SWAGGER_API_OPERATION', 'OPENAPI_OPERATION', 'METHOD_NAME'],
    paramDescriptionSourceOrder: ['PARAMETER_ANNO', 'SCHEMA_ANNO', 'FIELD_NAME'],
    descriptionSourceEnabled: {
      SWAGGER_API_OPERATION: true,
      OPENAPI_OPERATION: true,
      METHOD_NAME: true,
    },
    paramDescriptionSourceEnabled: {
      SCHEMA_ANNO: true,
      PARAMETER_ANNO: true,
      FIELD_NAME: true,
    },
    httpMethodWhitelist: [],
    skipDeprecated: false,
    defaultFlags: { enabled: false },
  }
}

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
  /** 与后端一致；缺省时前端用 getDefaultScanSettings() */
  scanSettings?: ScanSettings
  /** 列表展示描述，由后端按项目环境、地址等统一生成 */
  description?: string | null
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

export interface SdkArtifact {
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
    reconcileToolsUrl: string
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

/** GET tools 返回的敏感扫描摘要（来自 scan_project_tool.sensitive_data_json） */
export interface ScanToolSensitiveData {
  types: string[]
  summary?: string | null
  scannedAt?: string | null
  modelName?: string | null
}

export type SensitiveScanTaskStage = 'QUEUED' | 'RUNNING' | 'DONE' | 'FAILED'

export interface SensitiveScanTask {
  taskId: string
  projectId: number
  stage: SensitiveScanTaskStage
  totalSteps: number
  completedSteps: number
  failedCount: number
  currentStep: string | null
  errorMessage: string | null
  totalTokens: number
  startedAt: string | null
  finishedAt: string | null
}

export interface SourceModuleSummary { moduleId: number | null; moduleDisplayName: string; count: number }
export interface SourceStatistics { total: number; removed: number }
export interface SourcePageQuery { current: number; size: number; keyword?: string; moduleId?: number; ungrouped?: boolean;
  observationIds?: number[]; focusObservationId?: number; defer?: boolean }
export interface SourcePage { records: ProjectToolInfo[]; total: number; current: number; size: number;
  stats: SourceStatistics; modules: SourceModuleSummary[] }

export interface ProjectToolInfo extends ToolInfo {
  /** 扫描表 capability_scan_project_tool.id，仅用于来源详情、重扫与语义证据。 */
  scanToolId: number
  projectId?: number | null
  /** 扫描模块 scan_module.id，与语义文档模块一致 */
  moduleId?: number | null
  /** 模块展示名（优先 displayName） */
  moduleDisplayName?: string | null
  /** SDK 自动或历史人工技术投影关联，不代表当前接纳、连接或调用授权。 */
  globalToolDefinitionId?: number | null
  /** 运行时执行定义的 name（与项目内名可能不同） */
  globalToolName?: string | null
  /** 扫描行与运行时执行定义在可同步字段上是否不一致（需“更新能力定义”） */
  globalToolOutOfSync?: boolean
  /** SDK/扫描源中是否已不存在该接口（墓碑行） */
  removedFromSource?: boolean
  /** 只读历史投影关联状态，与后端技术枚举一致。 */
  toolLinkStatus?: string
  toolLinkMessage?: string | null
  /** 与运行时执行定义不一致的字段名列表 */
  toolSyncDiffFields?: string[]
  /** 最近一次能力快照中存在待评审的 SDK diff（与 qualifiedName 匹配） */
  sdkCapabilityReviewPending?: boolean
  /** GET tools 返回的敏感扫描摘要 */
  sensitiveData?: ScanToolSensitiveData | null
  /** summary 视图不返回完整参数树，首屏用该字段展示参数数量 */
  parameterCount?: number
}

/** 单条来源刷新只在唯一匹配时确认所属 HTTP API；其余结果要求完整项目同步。 */
export interface SourceObservationRescanResult {
  sourceObservation: ProjectToolInfo
  httpApiRefresh: {
    confirmed: boolean
    observed: number
    reason: string | null
    fullSyncRequired: boolean
  }
}

/** POST /api/scan-projects/:id/tools/reconcile 汇总 */
export interface ToolReconcileSummary {
  sdkMirrorsEnsured: number
  notLinked: number
  inSync: number
  pendingUpdate: number
  apiRemovedStale: number
  globalMissing: number
  sdkReviewPendingRows: number
}

export interface SdkCapabilityScanResult {
  projectId: number
  projectCode: string
  instanceId: string
  targetUrl: string
  capabilityCount: number
  businessResponse: Record<string, unknown>
}
