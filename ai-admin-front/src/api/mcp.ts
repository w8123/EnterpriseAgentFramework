import { controlRequest } from './request'
import type {
  ActivityInsight,
  ActivityInsightGeneration,
  ActivityReport,
  ActivitySetting,
  AiCostReport,
  AiUsageReport,
  EvidenceSelection,
  UsageEvidencePage,
  McpWriteApproval,
  McpWriteApprovalPage,
  McpCallLogEntry,
  McpCallLogPageView,
  McpClientCredentialIssue,
  McpClientCreateRequest,
  McpClientUpdateRequest,
  McpClientView,
  McpEmployeeAccessView,
  McpEmployeeConnection,
  McpEmployeeConnectionPage,
  McpItemPageView,
  McpPrecheckReport,
  McpPublication,
  McpPublicationDetail,
  McpPublicationItem,
  McpPublicationItemAddRequest,
  McpPublicationItemBatchAddRequest,
  McpPublicationItemBatchAddResult,
  McpPublicationUpsertRequest,
  McpResolvePreviewRow,
} from '@/types/mcp'
const ROOT = '/api/mcp'

// ===== 发布管理 =====

export function listMcpPublications(params?: {
  search?: string
  state?: string
  limit?: number
  offset?: number
}) {
  return controlRequest.get<McpItemPageView<McpPublication>>(`${ROOT}/publications`, { params })
}

export function getMcpPublication(id: number) {
  return controlRequest.get<McpPublicationDetail>(`${ROOT}/publications/${id}`)
}

export function createMcpPublication(body: McpPublicationUpsertRequest) {
  return controlRequest.post<McpPublication>(`${ROOT}/publications`, body)
}

export function updateMcpPublication(id: number, body: McpPublicationUpsertRequest) {
  return controlRequest.put<McpPublication>(`${ROOT}/publications/${id}`, body)
}

export function addMcpPublicationItem(publicationId: number, body: McpPublicationItemAddRequest) {
  return controlRequest.post<McpPublicationItem>(`${ROOT}/publications/${publicationId}/items`, body)
}

export function addMcpPublicationItemsBatch(publicationId: number, body: McpPublicationItemBatchAddRequest) {
  return controlRequest.post<McpPublicationItemBatchAddResult>(`${ROOT}/publications/${publicationId}/items/batch`, body)
}

export function removeMcpPublicationItem(publicationId: number, itemId: number) {
  return controlRequest.delete<{ ok: boolean }>(`${ROOT}/publications/${publicationId}/items/${itemId}`)
}

export function resolveMcpPublicationPreview(publicationId: number, options: { quiet?: boolean } = {}) {
  return controlRequest.post<McpResolvePreviewRow[]>(`${ROOT}/publications/${publicationId}/resolve-preview`, undefined,
    options.quiet ? { errorFeedback: 'local' } : undefined)
}

export function precheckMcpPublication(publicationId: number) {
  return controlRequest.post<McpPrecheckReport>(`${ROOT}/publications/${publicationId}/precheck`)
}

export function publishMcpPublication(publicationId: number, body?: { irreversibleAcknowledged?: boolean }) {
  return controlRequest.post<McpPublicationDetail>(`${ROOT}/publications/${publicationId}/publish`, body)
}

export function suspendMcpPublication(publicationId: number) {
  return controlRequest.post<McpPublicationDetail>(`${ROOT}/publications/${publicationId}/suspend`)
}

export function resumeMcpPublication(publicationId: number) {
  return controlRequest.post<McpPublicationDetail>(`${ROOT}/publications/${publicationId}/resume`)
}

export function archiveMcpPublication(publicationId: number) {
  return controlRequest.post<McpPublicationDetail>(`${ROOT}/publications/${publicationId}/archive`)
}

export function rollbackMcpPublication(publicationId: number, revisionId: number) {
  return controlRequest.post<McpPublicationDetail>(
    `${ROOT}/publications/${publicationId}/revisions/${revisionId}/rollback`,
  )
}

// ===== 凭证管理（发布子资源） =====

export function listMcpClients(publicationId: number) {
  return controlRequest.get<McpClientView[]>(`${ROOT}/publications/${publicationId}/clients`)
}

export function createMcpClient(publicationId: number, body: McpClientCreateRequest) {
  return controlRequest.post<McpClientCredentialIssue>(`${ROOT}/publications/${publicationId}/clients`, body)
}

export function rotateMcpClient(publicationId: number, clientId: number) {
  return controlRequest.post<McpClientCredentialIssue>(
    `${ROOT}/publications/${publicationId}/clients/${clientId}/rotate`,
  )
}

export function revokeMcpClient(publicationId: number, clientId: number) {
  return controlRequest.post<McpClientView>(`${ROOT}/publications/${publicationId}/clients/${clientId}/revoke`)
}

export function updateMcpClient(publicationId: number, clientId: number, body: McpClientUpdateRequest) {
  return controlRequest.put<McpClientView>(`${ROOT}/publications/${publicationId}/clients/${clientId}`, body)
}

// ===== 调用流水 =====

export function listMcpCallLogs(params?: {
  direction?: string
  publicationId?: number
  clientId?: number
  connectionId?: number
  method?: string
  toolName?: string
  success?: boolean
  errorCategory?: string
  days?: number
  limit?: number
  offset?: number
}) {
  return controlRequest.get<McpCallLogPageView>(`${ROOT}/call-logs`, { params })
}

export function getMcpCallLog(id: number) {
  return controlRequest.get<McpCallLogEntry>(`${ROOT}/call-logs/${id}`)
}

// ===== 员工使用（员工在自己的 AI 工具里办业务） =====

export function getMcpEmployeeAccess(publicationId: number) {
  return controlRequest.get<McpEmployeeAccessView>(`${ROOT}/publications/${publicationId}/employee-access`)
}

export function saveMcpEmployeeAccess(
  publicationId: number,
  body: { projectId?: number; projectCode: string; displayName?: string; enabled: boolean; writeApprovalRequired?: boolean },
) {
  return controlRequest.put<McpEmployeeAccessView>(`${ROOT}/publications/${publicationId}/employee-access`, body)
}

export function listMcpEmployeeConnections(params?: {
  projectCode?: string
  state?: string
  keyword?: string
  limit?: number
  offset?: number
}) {
  return controlRequest.get<McpEmployeeConnectionPage>(`${ROOT}/employee-connections`, { params })
}

export function revokeMcpEmployeeConnection(id: number) {
  return controlRequest.post<McpEmployeeConnection>(`${ROOT}/employee-connections/${id}/revoke`)
}

// ===== AI 使用情况 =====

/** 管理人员看员工的 AI 使用情况：按人、按 AI 工具、办了哪些事、写操作审批。 */
export interface UsageQuery {
  days: number
  projectCode?: string
  asOf?: number
  view: string
  keyword?: string
  sort?: string
  channel?: string
  page?: number
  size?: number
}

export function getUsageEvidence(
  params: Omit<EvidenceSelection, 'title'> & { days: number; asOf: number; offset: number },
  signal: AbortSignal,
) {
  return controlRequest.get<UsageEvidencePage>(`${ROOT}/usage/evidence`, { params, signal, errorFeedback: 'local' })
}

export function getAiUsageRange(params: { days: number; projectCode?: string }, signal: AbortSignal) {
  return controlRequest.get<Pick<AiUsageReport, 'asOf' | 'systems'>>(`${ROOT}/usage/range`, {
    params, signal, errorFeedback: 'local',
  })
}

export function getAiUsageReport(params: UsageQuery, signal?: AbortSignal) {
  return controlRequest.get<AiUsageReport>(`${ROOT}/usage/query`, { params, signal, errorFeedback: 'local' })
}

export function getAiCostReport(params?: { days?: number; projectCode?: string; asOf?: number }, signal?: AbortSignal) {
  return controlRequest.get<AiCostReport>(`${ROOT}/usage/cost`, { params, signal, errorFeedback: 'local' })
}

/** 推理与流程：业务系统内的助手按回答方式统计的次数、平均耗时和 Token。 */
export interface AiDecisionRouteRow {
  route: 'REASONING' | 'FLOW' | 'CHAT' | string
  runs: number
  avgLatencyMs: number
  avgTokens: number
  totalTokens: number
}

export function getAiDecisionRoutes(params: { days?: number; projectCode?: string; asOf?: number }, signal?: AbortSignal) {
  return controlRequest.get<AiDecisionRouteRow[]>(`${ROOT}/usage/routes`, { params, signal, errorFeedback: 'local' })
}

/** 主动感知：员工在业务系统里的操作、搜索和失败。 */
export function getActivityReport(params: { days?: number; projectCode?: string }, signal?: AbortSignal) {
  return controlRequest.get<ActivityReport>(`${ROOT}/usage/activity`, { params, signal, errorFeedback: 'local' })
}

export function getActivitySetting(projectCode: string) {
  return controlRequest.get<ActivitySetting>(`${ROOT}/usage/activity/settings`, {
    params: { projectCode },
    errorFeedback: 'local',
  })
}

export function updateActivitySetting(projectCode: string, data: Partial<ActivitySetting>) {
  return controlRequest.put<ActivitySetting>(`${ROOT}/usage/activity/settings`, data, {
    params: { projectCode },
    errorFeedback: 'local',
  })
}

export function getActivityInsights(projectCode: string) {
  return controlRequest.get<ActivityInsight[]>(`${ROOT}/usage/activity/insights`, {
    params: { projectCode },
    errorFeedback: 'local',
  })
}

export function generateActivityInsights(projectCode: string, data: { days?: number; modelInstanceId?: string }) {
  return controlRequest.post<ActivityInsightGeneration>(`${ROOT}/usage/activity/insights/generate`, data, {
    params: { projectCode },
    errorFeedback: 'local',
    timeout: 180000,
  })
}

export function updateActivityInsight(
  projectCode: string,
  id: number,
  data: { status?: string; title?: string; advice?: string; shortcutPrompt?: string },
) {
  return controlRequest.put<ActivityInsight>(`${ROOT}/usage/activity/insights/${id}`, data, {
    params: { projectCode },
    errorFeedback: 'local',
  })
}

export function deleteActivityInsight(projectCode: string, id: number) {
  return controlRequest.delete<{ deleted: boolean }>(`${ROOT}/usage/activity/insights/${id}`, {
    params: { projectCode },
    errorFeedback: 'local',
  })
}

/** 审计记录 CSV；文件名和行数在响应头里。 */
export async function downloadAiAuditExport(params: { days?: number; projectCode?: string; asOf?: number }) {
  const response = await controlRequest.get(`${ROOT}/usage/audit-export`, {
    params,
    responseType: 'blob',
    errorFeedback: 'local',
  })
  const headers = (response.headers ?? {}) as Record<string, string>
  const disposition = headers['content-disposition'] ?? ''
  const encoded = /filename\*=UTF-8''([^;]+)/i.exec(disposition)?.[1]
  return {
    blob: response.data as Blob,
    fileName: encoded ? decodeURIComponent(encoded) : 'ai-audit.csv',
    rows: Number(headers['x-audit-rows'] ?? 0),
    truncated: headers['x-audit-truncated'] === 'true',
    notices: decodeURIComponent((headers['x-audit-notices'] || '').replace(/\+/g, ' ')),
  }
}

// ===== 写操作审批（员工 AI 工具发起的写操作） =====

export function listMcpWriteApprovals(params?: {
  projectCode?: string
  state?: string
  keyword?: string
  limit?: number
  offset?: number
}) {
  return controlRequest.get<McpWriteApprovalPage>(`${ROOT}/write-approvals`, { params })
}

export function getMcpWriteApproval(id: number) {
  return controlRequest.get<McpWriteApproval>(`${ROOT}/write-approvals/${id}`)
}

export function approveMcpWriteApproval(id: number, comment?: string) {
  // 通过后会立即以员工身份执行一次，留足执行时间。
  return controlRequest.post<McpWriteApproval>(`${ROOT}/write-approvals/${id}/approve`, { comment }, { timeout: 130000 })
}

export function rejectMcpWriteApproval(id: number, comment?: string) {
  return controlRequest.post<McpWriteApproval>(`${ROOT}/write-approvals/${id}/reject`, { comment })
}
