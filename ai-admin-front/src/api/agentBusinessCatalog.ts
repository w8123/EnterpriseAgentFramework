import { controlRequest } from './request'

export interface BusinessItem {
  key: string
  name: string
  type: 'CAPABILITY' | 'HTTP_API' | 'WORKFLOW' | 'PAGE' | 'ACTION'
  title: string
  description?: string
  readOnly: boolean
  approval: boolean
  groups: Record<string, string>
  versions?: string[]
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

export interface BusinessApplication {
  kind: 'AGENT' | 'WORKFLOW'
  id: string
}
export interface BusinessSystem {
  projectId: number
  projectCode: string
  name: string
}

export function listBusinessSystems(params: BusinessApplication, signal?: AbortSignal) {
  return controlRequest.get<BusinessSystem[]>('/api/agents/business-systems', { params, signal, errorFeedback: 'local' })
}

export function loadBusinessCatalog(input: (BusinessApplication & {
  projectId: number
  projectCode: string
  platformUserId?: number
}) | {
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
