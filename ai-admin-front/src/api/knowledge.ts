import { controlRequest } from './request'
import type {
  KnowledgeBase,
  KnowledgeBaseForm,
  FileInfo,
  ChunkDetail,
  RetrievalTestRequest,
  RetrievalTestResponse,
  KnowledgeStats,
  ChunkUpdateForm,
  KnowledgeHitLog,
  KnowledgeOpsDashboard,
  KnowledgeQaAttachResult,
  KnowledgeUsage,
  ExternalKnowledgeProvider,
  ExternalKnowledgeConnectionForm,
  ExternalKnowledgeDataset,
} from '@/types/knowledge'
import type { DocumentImportJob } from '@/types/import'

// ==================== 知识库 CRUD ====================

export interface KnowledgeSettingsContext {
  contractVersion: 1
  kbCode: string
  knowledgeBaseId: number
  revision: string
  dimension?: number | null
  embeddingModelInstanceId?: string | null
  resource: { scope: string; workspaceId: string; projectCode?: string | null }
  before: Partial<KnowledgeBase>
}

export function getKnowledgeSettingsContext(kbCode: string) {
  return controlRequest.get<KnowledgeSettingsContext>(
    `/api/knowledge/bases/${encodeURIComponent(kbCode)}/settings-context`,
    { errorFeedback: 'local' },
  )
}

export function saveKnowledgeSettings(kbCode: string, baseRevision: string, changes: Record<string, unknown>) {
  return controlRequest.put<KnowledgeSettingsContext>(
    `/api/knowledge/bases/${encodeURIComponent(kbCode)}/settings-if-unchanged`,
    { baseRevision, changes },
    { errorFeedback: 'local' },
  )
}

export function getKnowledgeList() {
  return controlRequest.get<KnowledgeBase[]>('/api/knowledge/bases')
}

export function getKnowledgeBase(kbCode: string) {
  return controlRequest.get<KnowledgeBase>(`/api/knowledge/bases/${encodeURIComponent(kbCode)}`)
}

export function createKnowledge(data: KnowledgeBaseForm) {
  return controlRequest.post<void>('/api/knowledge/bases', data)
}

export function deleteKnowledge(code: string) {
  return controlRequest.delete<void>(`/api/knowledge/bases/${encodeURIComponent(code)}`)
}

// ==================== 外部知识库 ====================

export function getExternalKnowledgeProviders() {
  return controlRequest.get<ExternalKnowledgeProvider[]>('/api/knowledge/external/providers')
}

/** 测试连接并列出远端可选的库；连接失败时返回 code≠200 和中文原因。 */
export function testExternalKnowledge(data: ExternalKnowledgeConnectionForm) {
  return controlRequest.post<ExternalKnowledgeDataset[]>('/api/knowledge/external/test', data, {
    timeout: 60000,
    errorFeedback: 'local',
  })
}

export function updateExternalKnowledge(code: string, data: ExternalKnowledgeConnectionForm) {
  return controlRequest.put<void>(`/api/knowledge/bases/${encodeURIComponent(code)}/external`, data, {
    timeout: 60000,
    errorFeedback: 'local',
  })
}

// ==================== 知识库详情 & 配置 ====================

export function getKbFiles(kbCode: string) {
  return controlRequest.get<FileInfo[]>(`/api/knowledge/bases/${encodeURIComponent(kbCode)}/files`)
}

export function getKnowledgeStats(kbCode: string) {
  return controlRequest.get<KnowledgeStats>(`/api/knowledge/bases/${encodeURIComponent(kbCode)}/stats`)
}

export function getKnowledgeOpsDashboard(kbCode: string) {
  return controlRequest.get<KnowledgeOpsDashboard>(`/api/knowledge/bases/${encodeURIComponent(kbCode)}/ops-dashboard`)
}

export function getKnowledgeHitLogs(kbCode: string, params?: { limit?: number; lowConfidenceOnly?: boolean; source?: 'RUNTIME' | 'CONSOLE' }) {
  return controlRequest.get<KnowledgeHitLog[]>(`/api/knowledge/bases/${encodeURIComponent(kbCode)}/hit-logs`, { params })
}

// ==================== 文件管理 ====================

export function getFileChunks(fileId: string) {
  return controlRequest.get<ChunkDetail[]>(`/api/knowledge/files/${encodeURIComponent(fileId)}/chunks`)
}

// fileId lets Control check knowledge write on the chunk's own knowledge base before forwarding.
export function updateChunk(fileId: string, chunkId: number, data: ChunkUpdateForm) {
  return controlRequest.put<ChunkDetail>(`/api/knowledge/chunks/${chunkId}`, data, { params: { fileId } })
}

export function toggleChunk(fileId: string, chunkId: number, enabled: number) {
  return controlRequest.post<ChunkDetail>(`/api/knowledge/chunks/${chunkId}/toggle`, null, {
    params: { enabled, fileId },
  })
}

export function reembedChunk(fileId: string, chunkId: number) {
  return controlRequest.post<void>(`/api/knowledge/chunks/${chunkId}/reembed`, null, {
    params: { fileId },
    timeout: 120000,
  })
}

export function deleteFile(fileId: string) {
  return controlRequest.delete<void>(`/api/knowledge/files/${encodeURIComponent(fileId)}`)
}

export function reparseFile(fileId: string) {
  return controlRequest.post<DocumentImportJob>(`/api/knowledge/import-files/${encodeURIComponent(fileId)}/reparse-preview`)
}

// ==================== 检索测试 ====================

export function retrievalTest(data: RetrievalTestRequest) {
  return controlRequest.post<RetrievalTestResponse>('/api/knowledge/retrieval/test', data, {
    timeout: 120000,
  })
}

// ==================== 接入 Agent ====================

/** 用到这些知识库的 Workflow 及运行它们的 Agent（Runtime 只读视图）。 */
export function getKnowledgeUsage(knowledgeBaseCodes: string[]) {
  // 没有 Workflow 读取权限时静默处理：页面只是不显示使用情况。
  return controlRequest.get<KnowledgeUsage[]>('/api/workflows/knowledge-usage', {
    params: { knowledgeBaseCodes: knowledgeBaseCodes.join(',') },
    errorFeedback: 'local',
  })
}

/** 生成并发布本知识库的知识问答 Workflow，再加入 Agent 的可调用 Workflow 并发布。 */
export function attachKnowledgeToAgent(agentId: string, data: {
  knowledgeBaseCode: string
  knowledgeBaseName?: string
  modelInstanceId?: string
  publishedBy?: string
  /** false：只准备好知识问答 Workflow，不改 Agent 配置（配置页把它加入草稿）。 */
  attachToAgent?: boolean
}) {
  return controlRequest.post<KnowledgeQaAttachResult>(
    `/api/agents/${encodeURIComponent(agentId)}/knowledge-qa`, data, { timeout: 60000 })
}

export interface KnowledgeDependencyState {
  enabled: boolean
  address: string
  reachable: boolean
}

/** Milvus / Docling 当前是否可用；没有装时页面提前说明哪些功能暂时用不了。 */
export function getKnowledgeDependencies() {
  return controlRequest.get<Record<'milvus' | 'docling', KnowledgeDependencyState>>('/api/knowledge/dependencies', {
    errorFeedback: 'local',
  })
}
