export type PageSourceType = 'AI_SCAN' | 'AI_ONBOARDING' | 'MANUAL' | 'SDK'
export type PageLifecycleStatus = 'ACTIVE' | 'ARCHIVED'
export type PageResourceType =
  | 'ROUTE'
  | 'COMPONENT'
  | 'API'
  | 'CONFIG'
  | 'PERMISSION'
  | 'STORE'
  | 'STYLE'
  | 'TEST'
export type ResourceAccessMode = 'READ_ONLY' | 'READ_WRITE'

export interface PageResourceInput {
  resourceType: PageResourceType
  resourceKey: string
  displayName?: string
  location?: string
  httpMethod?: string
  accessMode?: ResourceAccessMode
  metadata?: Record<string, unknown>
}

export interface PageActionInput {
  actionKey: string
  title: string
  description?: string
  actionType?: string
  riskLevel?: 'READ' | 'WRITE' | 'IRREVERSIBLE'
  confirmRequired?: boolean
  permissionKey?: string
  inputSchema?: Record<string, unknown>
  outputSchema?: Record<string, unknown>
  sampleArgs?: Record<string, unknown>
  allowedAgentIds?: string[]
  implementationRef?: string
  metadata?: Record<string, unknown>
}

export interface ManualProjectPageRequest {
  expectedPageId?: number
  primaryModuleKey?: string
  projectId: number
  pageKey: string
  moduleKey?: string
  moduleName?: string
  name: string
  description?: string
  routePattern?: string
  businessPageUrl?: string
  componentPath?: string
  resources?: PageResourceInput[]
  actions?: PageActionInput[]
}

export interface ProjectPageResource {
  id: number
  resourceType: PageResourceType
  resourceKey: string
  displayName?: string
  location?: string
  httpMethod?: string
  accessMode: ResourceAccessMode
  metadata: Record<string, unknown>
}

export interface ProjectPageAction {
  id: number
  pageId: number
  projectId: number
  projectCode: string
  pageKey: string
  actionKey: string
  title: string
  description?: string
  actionType: string
  riskLevel: string
  confirmRequired: boolean
  submitPolicy?: string
  permissionKey?: string
  inputSchema: Record<string, unknown>
  outputSchema: Record<string, unknown>
  sampleArgs: Record<string, unknown>
  allowedAgentIds: string[]
  implementationRef?: string
  sourceType: PageSourceType
  status: string
  metadata: Record<string, unknown>
  lastVerifiedAt?: string
}

export type ActionReviewStatus = 'PENDING' | 'APPROVED' | 'CONTRACT_CHANGED'

export interface ProjectPage {
  id: number
  projectId: number
  projectCode: string
  pageKey: string
  moduleKey?: string
  moduleName?: string
  name: string
  description?: string
  routePattern?: string
  businessPageUrl?: string
  componentPath?: string
  sourceType: PageSourceType
  lifecycleStatus: PageLifecycleStatus
  lastDiscoveredAt?: string
  lastVerifiedAt?: string
  resources: ProjectPageResource[]
  actions: ProjectPageAction[]
  /** Console list projection, keyed by action id. Absent on older servers and single-page responses. */
  actionReviewStatuses?: Record<number, ActionReviewStatus>
  actionVerifications?: Record<number, { state: 'SUCCESS' | 'FAILED' | 'EXPIRED' | 'UNKNOWN'; completedAt?: string }>
}

export interface PublishedPageWorkflow {
  pageKey: string
  workflowId: string
  workflowKeySlug: string
  workflowName: string
  workflowDescription?: string
  workflowStatus: string
  workflowVersionId: number
  workflowVersion: string
  publishedBy?: string
  publishedAt?: string
  agentId: string
  agentKeySlug: string
  agentName: string
  agentConfigVersionId: number
  agentConfigVersion: number
  modelInstanceId?: string
  toolName: string
  riskLevel: string
  permissionKey?: string
  recentCallCount: number
  successRate?: number
  latestCallAt?: string
  latestCallStatus?: string
  latestTraceId?: string
}

export type PageIntegrationReadinessStatus = 'PASS' | 'PENDING' | 'FAIL' | 'WARN' | 'NOT_REQUIRED'

export interface PageIntegrationReadinessItem {
  key: string
  label: string
  status: PageIntegrationReadinessStatus
  message: string
  evidence: Record<string, unknown>
}

export interface PageIntegrationReadiness {
  schema: 'reachai.page-workbench.page-integration-readiness.v1'
  projectCode: string
  pageId: number
  pageKey: string
  status: 'PASS' | 'PENDING' | 'FAIL'
  message: string
  items: PageIntegrationReadinessItem[]
  checkedAt: string
}
