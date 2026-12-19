import { controlRequest } from './request'
import type { AxiosRequestConfig } from 'axios'
import type {
  Agent,
  AgentStatistics,
  PublishWorkflowVersionRequest,
  WorkflowReleaseValidationResult,
  WorkflowGraphNodeTypeDescriptor,
  WorkflowWorkingCopy,
  WorkflowWorkingCopyInput,
  WorkflowDebugRunRequest,
  WorkflowDebugRunResult,
  WorkflowReadOnlyTrialResult,
  PageAssistantAttachContext,
  PageAssistantWorkflowAttachRequest,
  PageAssistantWorkflowAttachmentResult,
  WorkflowRuntimeValidationRequest,
  WorkflowRuntimeValidationResult,
  WorkflowNodeDebugRequest,
  WorkflowNodeDebugResult,
  WorkflowDebugSessionCreateRequest,
  WorkflowDebugSessionSubmitRequest,
  WorkflowDebugSessionView,
  SaveWorkflowWorkingCopyRequest,
  WorkflowWorkingCopyState,
  WorkflowVersion,
  WorkflowExternalApiAccess,
  WorkflowExternalApiKey,
  WorkflowExternalApiKeyCreateRequest,
  WorkflowExternalApiKeyCreationResult,
  WorkflowExternalApiMutationResult,
} from '@/types/workflow'
import type { AgentConfigDraft, AgentConfigVersion } from '@/types/agent'

export interface AgentDraftEditContext {
  agentId: string
  projectId: number | null
  projectCode: string | null
  revision: string
  base: AgentConfigVersion | null
  active: AgentConfigVersion | null
  identity: Pick<Agent, 'name' | 'keySlug' | 'description' | 'visibility' | 'allowedRolesJson' | 'enabled'>
}

export interface AgentIdentityEdit {
  name: string
  description: string
  allowedRoles: string[]
  projectId: number | null
  projectCode: string | null
}

export function getAgentConfigVersion(agentId: string, versionId: number) {
  return controlRequest.get<AgentConfigVersion>(
    '/api/agents/' + encodeURIComponent(agentId) + '/config-versions/' + versionId,
  )
}

export function getAgentVersionHistory(agentId: string, page: number, size: number) {
  return controlRequest.get<{ items: AgentConfigVersion[]; total: number }>(
    '/api/agents/' + encodeURIComponent(agentId) + '/config-versions/history', { params: { page, size } },
  )
}

export function listAgents(params?: {
  projectId?: number
  projectCode?: string
}, config?: AxiosRequestConfig) {
  return controlRequest.get<Agent[]>('/api/agents', { ...config, params })
}

export function getAgentStatistics(params?: {
  projectId?: number
  projectCode?: string
}, config?: AxiosRequestConfig) {
  return controlRequest.get<AgentStatistics>('/api/agents/statistics', { ...config, params })
}

export function getAgent(id: string) {
  return controlRequest.get<Agent>(`/api/agents/${encodeURIComponent(id)}`)
}

export function createAgent(data: Partial<Agent>) {
  return controlRequest.post<Agent>('/api/agents', data)
}

export function updateAgent(id: string, data: Partial<Agent>) {
  return controlRequest.put<Agent>(`/api/agents/${encodeURIComponent(id)}`, data)
}

export function deleteAgent(id: string) {
  return controlRequest.delete(`/api/agents/${encodeURIComponent(id)}`)
}

export function listAgentConfigVersions(agentId: string) {
  return controlRequest.get<AgentConfigVersion[]>(
    `/api/agents/${encodeURIComponent(agentId)}/config-versions`,
  )
}

export function getAgentDraftEditContext(agentId: string) {
  return controlRequest.get<AgentDraftEditContext>(
    `/api/agents/${encodeURIComponent(agentId)}/config-versions/draft-context`, { errorFeedback: 'local' },
  )
}

export function saveAgentDraftIfUnchanged(agentId: string, baseRevision: string, changes: AgentConfigDraft, identity: AgentIdentityEdit) {
  return controlRequest.put<AgentDraftEditContext>(
    `/api/agents/${encodeURIComponent(agentId)}/config-versions/draft-if-unchanged`,
    { baseRevision, changes, identity }, { errorFeedback: 'local' },
  )
}

export function copyAgentConfigToDraftIfUnchanged(agentId: string, configVersionId: number, baseRevision: string) {
  return controlRequest.post<AgentDraftEditContext>(
    `/api/agents/${encodeURIComponent(agentId)}/config-versions/${configVersionId}/copy-to-draft-if-unchanged`,
    { baseRevision }, { errorFeedback: 'local' },
  )
}

export function reviewAgentPublication(agentId: string, configVersionId: number, baseRevision: string) {
  return controlRequest.post<{ revision: string; workflowVersions: Record<string, number> }>(
    `/api/agents/${encodeURIComponent(agentId)}/config-versions/${configVersionId}/publication-context`,
    { baseRevision }, { errorFeedback: 'local' },
  )
}

export function publishAgentConfigIfUnchanged(agentId: string, configVersionId: number, baseRevision: string, workflowVersions: Record<string, number>) {
  return controlRequest.post<AgentDraftEditContext>(
    `/api/agents/${encodeURIComponent(agentId)}/config-versions/${configVersionId}/publish-if-unchanged`,
    { baseRevision, workflowVersions }, { errorFeedback: 'local' },
  )
}

export function listWorkflows(params?: {
  projectId?: number
  projectCode?: string
  workflowKind?: string
  definitionAuthority?: string
  status?: string
}, config?: AxiosRequestConfig) {
  return controlRequest.get<WorkflowWorkingCopy[]>('/api/workflows', { ...config, params })
}

export interface WorkflowSearchPage {
  records: WorkflowWorkingCopy[]
  total: number
  current: number
  size: number
}

export function searchWorkflows(params: {
  projectId?: number
  projectCode?: string
  workflowKind?: string
  definitionAuthority?: string
  status?: string
  keyword?: string
  current?: number
  size?: number
}) {
  return controlRequest.get<WorkflowSearchPage>('/api/workflows/search', { params })
}

export function getWorkflow(id: string) {
  return controlRequest.get<WorkflowWorkingCopy>(`/api/workflows/${encodeURIComponent(id)}`)
}

export function getWorkflowWorkingCopy(id: string, config?: AxiosRequestConfig) {
  return controlRequest.get<WorkflowWorkingCopyState>(`/api/workflows/${encodeURIComponent(id)}/working-copy`, config)
}

export function createWorkflow(data: WorkflowWorkingCopyInput) {
  return controlRequest.post<WorkflowWorkingCopy>('/api/workflows', normalizeWorkingCopyInput(data))
}

export function deleteWorkflow(id: string) {
  return controlRequest.delete(`/api/workflows/${encodeURIComponent(id)}`, { errorFeedback: 'local' })
}

export function saveWorkflowWorkingCopy(id: string, data: SaveWorkflowWorkingCopyRequest) {
  return controlRequest.put<WorkflowWorkingCopyState>(
    `/api/workflows/${encodeURIComponent(id)}/working-copy`,
    data,
  )
}

export interface SdkWorkflowParamOverridesRequest {
  baseRevision: string
  overrides: Record<string, Record<string, unknown>>
}

export function applySdkWorkflowParamOverrides(id: string, data: SdkWorkflowParamOverridesRequest) {
  return controlRequest.put<WorkflowWorkingCopy>(
    `/api/workflows/${encodeURIComponent(id)}/sdk-param-overrides`,
    data,
    { errorFeedback: 'local' },
  )
}

export function getWorkflowGraphNodeTypes() {
  return controlRequest.get<WorkflowGraphNodeTypeDescriptor[]>('/api/workflows/graph-node-types')
}

export function validateWorkflowRuntime(data: WorkflowRuntimeValidationRequest) {
  return controlRequest.post<WorkflowRuntimeValidationResult>('/api/workflows/runtime-validation', data)
}

export function debugWorkflowNode(data: WorkflowNodeDebugRequest) {
  return controlRequest.post<WorkflowNodeDebugResult>('/api/workflows/studio/debug-node', data)
}

export function debugWorkflowRun(data: WorkflowDebugRunRequest) {
  return controlRequest.post<WorkflowDebugRunResult>('/api/workflows/studio/debug-run', data)
}

export function runWorkflowReadOnlyTrial(data: {
  workflowId: string
  expectedRevision: string
  inputParams: Record<string, unknown>
  message?: string
}) {
  // 整稿试运行服务端上限 120s（WorkflowReadOnlyTrialPolicy.MAX_DURATION_MS），客户端多留 10s 余量。
  return controlRequest.post<WorkflowReadOnlyTrialResult>(
    '/api/workflows/studio/read-only-trials', data, { timeout: 130_000 },
  )
}

/** Workflow Studio 可恢复调试会话（GraphSpec-native，targetType=WORKFLOW_WORKING_COPY） */
export function createWorkflowDebugSession(data: WorkflowDebugSessionCreateRequest) {
  return controlRequest.post<WorkflowDebugSessionView>('/api/runtime/debug-sessions', data)
}

export function getWorkflowDebugSession(sessionId: string) {
  return controlRequest.get<WorkflowDebugSessionView>(
    `/api/runtime/debug-sessions/${encodeURIComponent(sessionId)}`,
  )
}

export function submitWorkflowDebugSession(sessionId: string, data: WorkflowDebugSessionSubmitRequest) {
  return controlRequest.post<WorkflowDebugSessionView>(
    `/api/runtime/debug-sessions/${encodeURIComponent(sessionId)}/submit`,
    data,
  )
}

export function cancelWorkflowDebugSession(sessionId: string) {
  return controlRequest.post<WorkflowDebugSessionView>(
    `/api/runtime/debug-sessions/${encodeURIComponent(sessionId)}/cancel`,
  )
}

export function listWorkflowVersions(workflowId: string) {
  return controlRequest.get<WorkflowVersion[]>(
    `/api/workflows/${encodeURIComponent(workflowId)}/versions`,
  )
}

export function publishWorkflowVersion(workflowId: string, data: PublishWorkflowVersionRequest,
  options?: Pick<AxiosRequestConfig, 'errorFeedback'>) {
  return controlRequest.post<WorkflowVersion>(
    `/api/workflows/${encodeURIComponent(workflowId)}/versions/publish`,
    data,
    options,
  )
}

export function validateWorkflowVersion(workflowId: string) {
  return controlRequest.post<WorkflowReleaseValidationResult>(
    `/api/workflows/${encodeURIComponent(workflowId)}/versions/validate`,
  )
}

export function rollbackWorkflowVersion(workflowId: string, versionId: number | string, baseRevision: string) {
  return controlRequest.post<WorkflowVersion>(
    `/api/workflows/${encodeURIComponent(workflowId)}/versions/${versionId}/rollback`,
    { baseRevision },
  )
}

export function getPageAssistantAttachContext(workflowId: string) {
  return controlRequest.get<PageAssistantAttachContext>(
    `/api/workflows/${encodeURIComponent(workflowId)}/page-assistant/attach-context`,
  )
}

export function attachPageAssistantWorkflowTool(workflowId: string, data: PageAssistantWorkflowAttachRequest) {
  return controlRequest.post<PageAssistantWorkflowAttachmentResult>(
    `/api/workflows/${encodeURIComponent(workflowId)}/page-assistant/attach-tool`,
    data,
  )
}

export function getWorkflowDebugSessionByCreationKey(key: string) {
  return controlRequest.get<WorkflowDebugSessionView>(
    `/api/runtime/debug-sessions/by-creation-key/${encodeURIComponent(key)}`,
  )
}

export function getWorkflowExternalApiAccess(workflowId: string) {
  return controlRequest.get<WorkflowExternalApiAccess>(
    `/api/workflows/${encodeURIComponent(workflowId)}/external-api`,
    { errorFeedback: 'local' },
  )
}

export function updateWorkflowExternalApiEnabled(workflowId: string, enabled: boolean) {
  return controlRequest.put<WorkflowExternalApiMutationResult>(
    `/api/workflows/${encodeURIComponent(workflowId)}/external-api`,
    { enabled },
    { errorFeedback: 'local' },
  )
}

export function rotateWorkflowExternalApiSecret(workflowId: string) {
  return controlRequest.post<WorkflowExternalApiMutationResult>(
    `/api/workflows/${encodeURIComponent(workflowId)}/external-api/rotate-secret`,
    {},
    { errorFeedback: 'local' },
  )
}

export function listWorkflowExternalApiKeys(workflowId: string) {
  return controlRequest.get<WorkflowExternalApiKey[]>(
    `/api/workflows/${encodeURIComponent(workflowId)}/external-api/keys`,
    { errorFeedback: 'local' },
  )
}

export function createWorkflowExternalApiKey(
  workflowId: string,
  data: WorkflowExternalApiKeyCreateRequest,
) {
  return controlRequest.post<WorkflowExternalApiKeyCreationResult>(
    `/api/workflows/${encodeURIComponent(workflowId)}/external-api/keys`,
    data,
    { errorFeedback: 'local' },
  )
}

export function revokeWorkflowExternalApiKey(workflowId: string, keyId: string) {
  return controlRequest.delete<WorkflowExternalApiKey>(
    `/api/workflows/${encodeURIComponent(workflowId)}/external-api/keys/${encodeURIComponent(keyId)}`,
    { errorFeedback: 'local' },
  )
}

function normalizeWorkingCopyInput(data: WorkflowWorkingCopyInput) {
  if (!data.graphSpec) {
    return data
  }
  const { graphSpec, ...rest } = data
  return {
    ...rest,
    graphSpecJson: rest.graphSpecJson ?? JSON.stringify(graphSpec),
  }
}
