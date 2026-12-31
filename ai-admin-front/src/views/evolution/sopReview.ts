import type { SopEvidenceRequest, SopScope } from '@/api/flowEvolution'

export type CanAccess = (permission: string, project: string) => boolean

export function evidenceRequest(item: SopScope, days: number): SopEvidenceRequest {
  const { projectCode, agentId, workflowId, workflowVersionId, toolName, nodeId, action } = item
  return { projectCode, agentId, workflowId, workflowVersionId, toolName, nodeId, action, days }
}

export function scopeKey(item: SopScope) {
  return JSON.stringify(evidenceRequest(item, 0))
}

export function reviewError(error: unknown): string {
  const e = error as { code?: number; response?: { status?: number; data?: { message?: string } }; message?: string }
  if (e?.response?.status === 409 || e?.code === 409) return '版本或证据已更新，请刷新后重新核对。'
  if (e?.response?.status === 403 || e?.code === 403) return '当前账号无权执行此操作，请核对项目授权。'
  return e?.response?.data?.message || e?.message || '请求失败，请刷新后重试。'
}
