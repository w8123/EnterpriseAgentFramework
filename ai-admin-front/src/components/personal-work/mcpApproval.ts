import type { McpWriteApproval } from '@/types/mcp'
import { platformSessionUser } from '@/auth/platformSession'
import { hasPlatformResourcePermission, PLATFORM_PERMISSION_MCP_HUB_READ, PLATFORM_PERMISSION_MCP_WRITE_APPROVAL_MANAGE } from '@/auth/platformAccess'
import { aiToolLabel } from '@/components/ai-access/aiAccess'

export function canDecide(row: McpWriteApproval) {
  return row.state === 'PENDING' && !row.ownRequest &&
    [PLATFORM_PERMISSION_MCP_HUB_READ, PLATFORM_PERMISSION_MCP_WRITE_APPROVAL_MANAGE].every(permission =>
      hasPlatformResourcePermission(platformSessionUser.value?.permissionGrants, permission, 'PROJECT', null, row.projectCode))
}

export const stateLabels: Record<string, string> = {
  PENDING: '待审批',
  EXECUTING: '执行中',
  SUCCEEDED: '已执行',
  FAILED: '执行失败',
  REJECTED: '已驳回',
  EXPIRED: '已过期',
}
export const stateTones: Record<string, 'success' | 'info' | 'warning' | 'danger' | 'primary'> = {
  PENDING: 'warning',
  EXECUTING: 'primary',
  SUCCEEDED: 'success',
  FAILED: 'danger',
  REJECTED: 'info',
  EXPIRED: 'info',
}
export function formatToolKind(kind?: string | null): string {
  const normalized = kind?.trim().toUpperCase()
  if (!normalized) return '-'
  if (normalized === 'ASSISTANT') return '业务系统内的助手'
  return aiToolLabel(normalized)
}
export function systemName(row: McpWriteApproval) {
  return row.systemName || row.projectCode
}

export function formatDateTime(value?: string | null): string {
  if (!value) return '-'
  const parsed = new Date(value)
  return Number.isNaN(parsed.getTime()) ? value : parsed.toLocaleString('zh-CN', { hour12: false })
}

export function extractErrorMessage(error: unknown): string {
  const anyError = error as { response?: { data?: { message?: string; detail?: string } }; message?: string }
  return anyError?.response?.data?.detail
    || anyError?.response?.data?.message
    || anyError?.message
    || '请求失败'
}
