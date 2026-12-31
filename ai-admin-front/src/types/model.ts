export interface ModelChatRequest {
  modelInstanceId?: string
  messages: ModelChatMessage[]
  options?: Record<string, unknown>
  tools?: unknown[]
  toolChoice?: string | Record<string, unknown>
}

export interface ModelChatMessage {
  role: 'system' | 'user' | 'assistant' | 'tool'
  content: string
  imageUrls?: string[]
  reasoningContent?: string
  toolCalls?: ModelStreamToolCall[] | unknown[]
  toolCallId?: string
  name?: string
  finishReason?: string
  /** Present when stream ended via abort / interrupt / error with partial content. */
  incompleteReason?: 'aborted' | 'interrupted' | 'error'
  errorCode?: string
  errorMessage?: string
}

export interface ModelChatResponse {
  content: string
  model: string
  provider: string
  usage: TokenUsage
  reasoningContent?: string
  toolCalls?: unknown
  finishReason?: string
}

export interface TokenUsage {
  promptTokens: number
  completionTokens: number
  totalTokens: number
}

/** Structured model stream event types — mirror ModelStreamEvent on model-service. */
export type ModelStreamEventType =
  | 'content.delta'
  | 'reasoning.delta'
  | 'tool_call.delta'
  | 'usage'
  | 'completed'
  | 'error'

export interface ModelStreamToolCallDelta {
  index?: number | null
  id?: string | null
  type?: string | null
  name?: string | null
  arguments?: string | null
}

export interface ModelStreamToolCall {
  index: number
  id?: string
  type?: string
  name?: string
  arguments: string
}

export interface ModelStreamEvent {
  type: ModelStreamEventType | string
  text?: string | null
  toolCall?: ModelStreamToolCallDelta | null
  usage?: TokenUsage | null
  finishReason?: string | null
  message?: string | null
  code?: string | null
  raw?: unknown
}

export type ModelStreamTerminalReason = 'completed' | 'error' | 'aborted' | 'interrupted' | null

export interface ModelStreamState {
  content: string
  reasoningContent: string
  toolCalls: ModelStreamToolCall[]
  usage: TokenUsage | null
  finishReason: string | null
  errorCode: string | null
  errorMessage: string | null
  terminal: ModelStreamTerminalReason
}

export const MODEL_STREAM_INTERRUPTED = 'MODEL_STREAM_INTERRUPTED'

export type ModelType = 'LLM' | 'EMBEDDING' | 'RERANKER' | 'OCR' | 'TTS' | 'ASR'
export type ModelProtocol = 'OPENAI_COMPATIBLE' | 'MEDIA_JSON'
export type ModelInstanceStatus = 'ACTIVE' | 'DISABLED' | 'ARCHIVED'
export type ModelTestStatus = 'UNKNOWN' | 'SUCCESS' | 'FAILED'
export type ModelLifecycleStatus = 'UNKNOWN' | 'PREVIEW' | 'ACTIVE' | 'DEPRECATED' | 'RETIRED'
export type ModelRecommendationStatus = 'UNASSESSED' | 'EVAL_VERIFIED' | 'MANUAL'

export interface ModelConnectionConfig {
  baseUrl?: string
  chatPath?: string
  embeddingPath?: string
  rerankPath?: string
  mediaPath?: string
  apiKey?: string
  authHeader?: string
  authPrefix?: string
}

export interface ModelCredentialSchemaField {
  key: string
  label: string
  required?: boolean
  secret?: boolean
}

export interface ModelReferenceTarget {
  id: string
  name: string
}

export interface ModelReferences {
  /** Unreadable categories are omitted or null. Only an empty readable list means zero. */
  agents?: ModelReferenceTarget[] | null
  workflows?: ModelReferenceTarget[] | null
  incomplete: boolean
}

export interface ModelInstance {
  resourceRegistered?: boolean
  resourceActions?: string[]
  speechOptions?: { formats: ('mp3' | 'wav')[]; adjustableSpeed: boolean; defaultVoice: string } | null
  references?: ModelReferences
  capabilities?: string[]
  capabilityTests?: Record<string, string>
  capabilityTestTimes?: Record<string, number>
  capabilityLimits?: Record<string, number>
  capabilitySources?: Record<string, string>
  capabilityMode?: 'STANDARD' | 'DECISION' | 'DYNAMIC'
  id: string
  name: string
  provider: string
  modelType: ModelType
  modelName: string
  protocol: ModelProtocol | string
  projectCode?: string | null
  /** 引用的厂商账号；为空表示连接配置由实例自己保存 */
  providerAccountId?: string | null
  providerAccountName?: string | null
  connection: ModelConnectionConfig
  apiKeyConfigured?: boolean
  defaultOptions: Record<string, unknown>
  paramsSchema: unknown
  status: ModelInstanceStatus
  lastTestStatus: ModelTestStatus
  lastTestAt?: string | null
  lastTestLatencyMs?: number | null
  lastTestError?: string | null
  remark?: string | null
  createdAt?: string
  updatedAt?: string
}

export interface ModelTemplate {
  id: string
  name: string
  provider: string
  modelType: ModelType
  modelName: string
  protocol: ModelProtocol | string
  connectionDefaults: ModelConnectionConfig
  credentialSchema: ModelCredentialSchemaField[] | unknown
  defaultOptions: Record<string, unknown>
  paramsSchema: unknown
  capabilities?: unknown
  sourceKey?: string | null
  lifecycleStatus?: ModelLifecycleStatus
  recommendationStatus?: ModelRecommendationStatus
  recommendationTier?: string | null
  recommendationReason?: string | null
  officialPositioning?: string | null
  releasedAt?: string | null
  deprecatedAt?: string | null
  retireAt?: string | null
  replacementModelName?: string | null
  lastSeenAt?: string | null
  lastVerifiedAt?: string | null
  sourceUrl?: string | null
  sourceRevision?: string | null
  syncManaged?: boolean
  iconKey?: string | null
  enabled: boolean
  sortOrder?: number
  remark?: string | null
  createdAt?: string
  updatedAt?: string
}

export interface ModelInstanceUpdateRequest {
  name: string
  provider?: string
  modelName?: string
  connection?: ModelConnectionConfig
  defaultOptions?: Record<string, unknown>
  paramsSchema?: unknown
  status?: 'ACTIVE' | 'DISABLED'
  remark?: string | null
}

export interface ModelInstanceDraftTestRequest {
  id?: string
  name?: string
  provider: string
  modelType: ModelType
  modelName: string
  protocol?: ModelProtocol
  connection: ModelConnectionConfig
  defaultOptions?: Record<string, unknown>
}

export interface ModelInstanceTestResult {
  success: boolean
  latencyMs: number
  message: string
  modelInstanceId?: string
  provider?: string
  modelName?: string
  modelType?: string
  lastTestStatus?: ModelTestStatus
  dimension?: number
}

export interface ModelInstanceListParams {
  forUse?: boolean
  appId?: string
  appKind?: 'AGENT' | 'WORKFLOW'
  includeReferences?: boolean
  provider?: string
  modelType?: ModelType | string
  projectCode?: string
  includeArchived?: boolean
}

export interface ModelTemplateListParams {
  keyword?: string
  provider?: string
  modelType?: ModelType | string
  enabled?: boolean
}

export interface ModelCatalogSourceStatus {
  sourceKey: string
  provider: string
  name: string
  sourceKind: string
  sourceUrl: string
  lastCheckedAt?: string | null
  lastSuccessAt?: string | null
  lastRunStatus?: string | null
  attemptCount?: number | null
  candidateCount?: number | null
  publishedCount?: number | null
  reviewCount?: number | null
  errorCode?: string | null
  errorMessage?: string | null
}

export interface ModelCatalogStatus {
  autoSyncEnabled: boolean
  zoneId: string
  businessDate: string
  analyzerConfigured: boolean
  analyzerModelInstanceId?: string | null
  stale: boolean
  catalogVerifiedAt?: string | null
  lastAnySuccessfulAt?: string | null
  sourceCount: number
  completedToday: number
  message: string
  sources: ModelCatalogSourceStatus[]
}

export interface ModelCatalogSettingsRequest {
  autoSyncEnabled?: boolean
  /** 空字符串清除界面设置，回退到部署环境变量 */
  analyzerModelInstanceId?: string
}

export type UpstreamModelType = ModelType | 'OTHER'

export interface UpstreamModel {
  id: string
  ownedBy?: string | null
  /** epoch 秒 */
  created?: number | null
  inferredType: UpstreamModelType
}

export interface ModelDiscoveryResult {
  success: boolean
  message: string
  provider?: string | null
  total: number
  models: UpstreamModel[]
}

export interface ModelCatalogManualSyncResponse {
  businessDate: string
  accepted: boolean
  sourceCount: number
  completedToday: number
  queuedCount: number
  message: string
}

/** 厂商账号：同一厂商的地址和 API Key 只存一次，供多个模型实例引用 */
export interface ModelProviderAccount {
  id: string
  name: string
  provider: string
  connection: ModelConnectionConfig
  apiKeyConfigured: boolean
  status: string
  remark?: string | null
  instanceCount: number
  createdAt?: string
  updatedAt?: string
}

export interface ModelProviderAccountRequest {
  name?: string
  provider?: string
  connection?: Partial<ModelConnectionConfig>
  remark?: string
}

export interface ProviderConnectedModel {
  modelName: string
  modelType: ModelType
  instanceId: string
  instanceName: string
}

export interface ProviderModelsResult {
  success: boolean
  message: string
  provider?: string | null
  total: number
  models: UpstreamModel[]
  recommendedModelNames: string[]
  connected: ProviderConnectedModel[]
}

export interface ProviderAccountInstancesRequest {
  models: Array<{ modelName: string; modelType: ModelType; name?: string; protocol?: ModelProtocol }>
}

export interface ProviderAccountInstancesResult {
  created: ModelInstance[]
  skipped: Array<{ modelName: string; reason: string }>
}
