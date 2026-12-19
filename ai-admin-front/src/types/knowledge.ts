export type KnowledgeScope = 'WORKSPACE' | 'PROJECT' | 'SHARED'

/** 知识库实体 */
export interface KnowledgeBase {
  id: number
  name: string
  code: string
  description: string
  embeddingModelInstanceId: string
  rerankModelInstanceId?: string | null
  workspaceId: string
  projectCode?: string | null
  scope: string
  dimension: number
  chunkSize: number
  chunkOverlap: number
  splitType: string
  searchMode: string
  topK: number
  similarityThreshold: number
  rerankEnabled: boolean
  vectorWeight: number
  keywordWeight: number
  status: number
  fileCount: number
  chunkCount: number
  hitCount: number
  createTime: string
  updateTime: string
  /** LOCAL：本平台向量库；EXTERNAL：外部知识库（RAGFlow / ima / Dify），检索时实时调用。 */
  sourceType?: KnowledgeSourceType
  externalProvider?: string
  external?: ExternalKnowledgeView | null
}

export type KnowledgeSourceType = 'LOCAL' | 'EXTERNAL'

export interface ExternalKnowledgeDataset {
  id: string
  name: string
}

/** 外部连接摘要；密钥永不返回，只告诉你是否已配置。 */
export interface ExternalKnowledgeView {
  provider: string
  providerName: string
  baseUrl: string
  clientId?: string | null
  datasets: ExternalKnowledgeDataset[]
  apiKeyConfigured: boolean
}

export interface ExternalKnowledgeProvider {
  type: string
  name: string
  defaultBaseUrl?: string | null
  requiresClientId: boolean
}

/** 外部连接草稿；apiKey 留空时沿用 kbCode 已保存的密钥。 */
export interface ExternalKnowledgeConnectionForm {
  provider: string
  baseUrl: string
  clientId?: string
  apiKey?: string
  datasets: ExternalKnowledgeDataset[]
  kbCode?: string
  scope?: string
  workspaceId?: string
  projectCode?: string
}

/** 知识库创建/编辑表单 */
export interface KnowledgeBaseForm {
  name: string
  code: string
  description: string
  embeddingModelInstanceId: string
  rerankModelInstanceId?: string
  workspaceId?: string
  projectCode?: string | null
  scope?: string
  searchMode?: string
  topK?: number
  similarityThreshold?: number
  rerankEnabled?: boolean
  vectorWeight?: number
  keywordWeight?: number
  sourceType?: KnowledgeSourceType
  external?: ExternalKnowledgeConnectionForm
}

/** 文件信息 */
export interface FileInfo {
  id: number
  fileId: string
  fileName: string
  fileType: string
  fileSize: number
  chunkCount: number
  activeChunkCount?: number
  status: number
  parseProvider?: string
  parseProviderVersion?: string
  importJobId?: string
  createTime: string
  updateTime: string
}

/** Chunk 详细信息 */
export interface ChunkDetail {
  id: number
  fileId: string
  title?: string
  content: string
  chunkIndex: number
  length: number
  vectorId: string
  hitCount: number
  enabled: number
  elementType?: string
  sectionPath?: string
  sourceLocatorJson?: string
  createTime: string
}

/** chunk 与检索策略配置 */
export interface KbConfig {
  scope?: string
  projectCode?: string | null
  chunkSize: number
  chunkOverlap: number
  splitType: string
  searchMode?: string
  topK?: number
  similarityThreshold?: number
  rerankEnabled?: boolean
  vectorWeight?: number
  keywordWeight?: number
}

/** 检索测试请求 */
export interface RetrievalTestRequest {
  query: string
  knowledgeBaseCodes?: string[]
  topK?: number
  scoreThreshold?: number
  searchMode?: string
  rerankEnabled?: boolean
  vectorWeight?: number
  keywordWeight?: number
  recordHit?: boolean
}

/** 检索结果条目 */
export interface RetrievalItem {
  title?: string
  sectionPath?: string
  sourceLocatorJson?: string
  elementType?: string
  parentContext?: string
  chunkId: string
  chunkDbId: number
  content: string
  score: number
  vectorScore: number
  keywordScore: number
  rerankScore: number
  fileName: string
  fileId: string
  knowledgeBaseCode: string
  chunkIndex: number
  hitCount: number
  reason: string
  /** 来自外部知识库时为 RAGFLOW / IMA / DIFY。 */
  externalProvider?: string | null
}

/** 检索测试响应 */
export interface RetrievalTestResponse {
  query: string
  searchMode: string
  totalResults: number
  costMs: number
  items: RetrievalItem[]
  diagnostics?: Record<string, number | boolean>
}

export interface ChunkUpdateForm {
  expectedVectorId?: string
  expectedTitle?: string
  expectedEnabled?: number
  title?: string
  content?: string
  enabled?: number
}

export interface KnowledgeStats {
  knowledgeBaseCode: string
  fileCount: number
  chunkCount: number
  activeChunkCount: number
  hitCount: number
}

export interface KnowledgeHitLog {
  id: number
  chunkId?: number
  queryText: string
  searchMode?: string
  score?: number
  /** RUNTIME：真实对话；CONSOLE：管理端检索测试。 */
  source?: 'RUNTIME' | 'CONSOLE'
  fileId?: string
  fileName?: string
  chunkIndex?: number
  userId?: string
  traceId?: string
  createTime: string
}

export interface PipelineStepStatus {
  name: string
  label: string
  status: 'done' | 'running' | 'failed'
  durationMs?: number
}

export interface PipelineFileStatus {
  fileId: string
  fileName: string
  status: number
  chunkCount: number
  steps: PipelineStepStatus[]
}

export interface KnowledgeOpsDashboard {
  hotChunks: ChunkDetail[]
  zeroHitChunks: ChunkDetail[]
}

/** 一个用到某知识库的 Workflow，以及当前运行它的 Agent。 */
export interface WorkflowRetrievalProfile {
  version: string
  nodeId: string
  searchMode?: string | null
  topK?: number | null
  similarityThreshold?: number | null
  rerankEnabled?: boolean | null
}

export interface KnowledgeWorkflowUsage {
  retrievalProfiles?: WorkflowRetrievalProfile[]
  publishedWriteReference?: boolean
  publishedReference?: boolean
  draftReference?: boolean
  id: string
  name: string
  keySlug: string
  status: string
  projectId?: number
  projectCode?: string
  agents: Array<{ id: string; name: string; projectCode?: string; workflowVersion?: string; configVersion?: number }>
}

export interface KnowledgeUsage {
  knowledgeBaseCode: string
  workflows: KnowledgeWorkflowUsage[]
  /** 调用方没有读取权限的项目里的 Workflow 数量。 */
  hiddenWorkflowCount?: number
}

export interface KnowledgeQaAttachResult {
  knowledgeBaseCode: string
  workflowId: string
  workflowKeySlug: string
  workflowName: string
  workflowCreated: boolean
  agentId: string
  agentName: string
  agentConfigVersion?: number
  toolName?: string | null
  alreadyAttached: boolean
  /** 加入 Agent 时使用的调用说明（含出处转述规则）。 */
  toolDescription?: string
}
