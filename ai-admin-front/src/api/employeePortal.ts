/** Employee credentials stay in the existing, independently authenticated portal domain. */
export const EMPLOYEE_PORTAL_TOKEN_KEY = 'reachai.employee-portal.token'

export interface EmployeeProfile {
  userName?: string
  account: string
  projectCode: string
  systemName: string
}

export interface EmployeeCapabilities {
  projectCode: string
  name: string
  tools: { name: string; description?: string | null; readOnly: boolean; approvalRequired: boolean }[]
}

export interface EmployeeCall {
  id: number
  toolName?: string | null
  businessSystem?: string | null
  success: boolean
  errorCategory?: string | null
  createdAt?: string | null
}

export interface EmployeeApproval {
  approvalId: number
  approvalStatus: string
  tool: string
  businessSystem: string
  comment?: string
}

export class EmployeePortalError extends Error {
  constructor(message: string, public readonly status: number) { super(message) }
}

export interface EmployeeWorkflowField {
  name: string
  type: string
  required?: boolean
  description?: string
  defaultValue?: unknown
  options?: Array<{ label: string; value: string | number | boolean }>
}

export interface EmployeeWorkflowApp {
  workflowId: string
  projectCode: string
  systemName: string
  name: string
  description?: string | null
  versionId?: number | null
  version?: string | null
  fields: EmployeeWorkflowField[]
  inputSchema?: Record<string, unknown>
}

export interface EmployeeWorkflowRunResult {
  executionId?: string
  traceId?: string
  status?: string
  success: boolean
  waiting?: boolean
  answer?: string | null
  structuredOutput?: unknown
  errorMessage?: string | null
  startedAt?: string | null
  updatedAt?: string | null
  conversationId?: string | null
  conversationVariables?: Record<string, unknown> | null
}

export interface EmployeeWorkflowUploadedFile {
  fileId: string
  fileRef: string
  fileName: string
  contentType?: string
  sizeBytes?: number
}

export async function employeePortalRequest<T>(token: string, path: string, signal?: AbortSignal): Promise<T> {
  const response = await fetch(`/api/employee-portal${path}`, {
    headers: { Authorization: `Bearer ${token}` },
    signal,
    credentials: 'omit',
  })
  const payload = await response.json().catch(() => ({}))
  if (!response.ok || (payload.code != null && payload.code !== 200 && payload.code !== 0)) {
    throw new EmployeePortalError(payload.message || '暂时无法读取业务系统，请稍后重试。', response.status)
  }
  return payload.data as T
}

export function listEmployeeWorkflowApps(token: string, signal?: AbortSignal): Promise<EmployeeWorkflowApp[]> {
  return employeePortalRequest<EmployeeWorkflowApp[]>(token, '/workflows', signal)
}

export async function runEmployeeWorkflowApp(
  token: string,
  workflowId: string,
  body: { inputs?: Record<string, unknown>; message?: string; conversationId?: string },
): Promise<EmployeeWorkflowRunResult> {
  const response = await fetch(`/api/employee-portal/workflows/${encodeURIComponent(workflowId)}/run`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${token}`,
    },
    credentials: 'omit',
    body: JSON.stringify(body),
  })
  const payload = await response.json().catch(() => ({}))
  if (!response.ok || (payload.code != null && payload.code !== 200 && payload.code !== 0)) {
    throw new EmployeePortalError(payload.message || '工作流执行失败，请稍后重试。', response.status)
  }
  return payload.data as EmployeeWorkflowRunResult
}

export async function uploadEmployeeWorkflowFile(
  token: string,
  workflowId: string,
  file: File,
): Promise<EmployeeWorkflowUploadedFile> {
  const form = new FormData()
  form.append('file', file)
  const response = await fetch(`/api/employee-portal/workflows/${encodeURIComponent(workflowId)}/files/upload`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}` },
    credentials: 'omit',
    body: form,
  })
  const payload = await response.json().catch(() => ({}))
  if (!response.ok || (payload.code != null && payload.code !== 200 && payload.code !== 0)) {
    throw new EmployeePortalError(payload.message || '文件上传失败，请稍后重试。', response.status)
  }
  return payload.data as EmployeeWorkflowUploadedFile
}
