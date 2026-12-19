import { controlRequest } from './request'

export interface BusinessItem {
  key: string
  name: string
  type: 'CAPABILITY' | 'WORKFLOW' | 'PAGE' | 'ACTION'
  title: string
  description?: string
  readOnly: boolean
  approval: boolean
  groups: Record<string, string>
  bytes?: number | null
}
export interface BusinessCatalog {
  opened: boolean
  items: BusinessItem[]
  maxBytes: number
  modulesComplete: boolean
  canPreview: boolean
  references?: {
    complete: boolean
    items: Array<{ key: string; workflowId: string; versionId: string; stage: string }>
  } | null
}

export function loadBusinessCatalog(input: {
  projectId: number
  projectCode: string
  agentId: string
  externalUserId?: string
  allowedRoles?: string[]
  permissionRoles?: Record<string, string[]>
  allowedTenantIds?: string[]
  workflowReferences: boolean
}, signal: AbortSignal) {
  return controlRequest.post<BusinessCatalog>('/api/agents/business-catalog', input, { signal, errorFeedback: 'local' })
}
