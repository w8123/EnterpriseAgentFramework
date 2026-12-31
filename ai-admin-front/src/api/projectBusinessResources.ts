import { controlRequest } from './request'

export type ResourceType = 'PAGE' | 'BUSINESS_METHOD' | 'HTTP_API'
export type ResourceStage = 'PENDING' | 'CLOSED' | 'OPEN' | 'RESTRICTED'
export type StageFilter = '' | 'pending' | 'closed' | 'open'

export interface ResourceReleaseSummary {
  revision: number
  enabled: boolean
  allowProject: boolean
  pagesEnabled: boolean
}

export interface BusinessModule {
  moduleKey: string
  name: string
  description?: string
  status: 'ACTIVE' | 'ARCHIVING' | 'ARCHIVED'
  revision: number
}

export interface BusinessResource {
  subjectType: ResourceType
  subjectId: number
  qualifiedName: string
  title: string
  status: string
  riskLevel?: string
  methodEnabled?: boolean | null
  methodDescription?: string | null
  sourceAvailability?: string | null
  primaryModuleKey: string | null
  referenceModuleKeys: string[]
  revision: number
  manual: boolean
  legacyModuleKey?: string
  legacyModuleName?: string
  routePattern?: string
  componentPath?: string
  actionCount?: number
  stage?: ResourceStage
  stageLabel?: string
}

export interface ResourceAssignment extends Pick<BusinessResource, 'subjectType' | 'subjectId' | 'primaryModuleKey' | 'referenceModuleKeys'> {
  expectedRevision: number
}

type ResourceIdentity = Pick<BusinessResource, 'subjectType' | 'subjectId'>

export interface ModuleSuggestionGroup {
  key: string
  name: string
  moduleKey: string | null
  items: Array<ResourceIdentity & { evidence: string; review: boolean }>
}

export interface ModuleSuggestionPlan {
  token: string
  groups: Array<{ name: string; moduleKey: string | null; items: ResourceIdentity[] }>
}

export interface ResourceWorkspace {
  projectId: number
  projectName: string
  projectCode: string
  canManage: boolean
  projectKind?: string | null
  businessPageUrl?: string | null
  openapiDocumentUploaded?: boolean
  release?: ResourceReleaseSummary | null
  modules: BusinessModule[]
  resources: BusinessResource[]
  moduleSuggestions?: { token: string; groups: ModuleSuggestionGroup[]; unresolved: number; unresolvedItems: ResourceIdentity[] } | null
}

const local = { errorFeedback: 'local' } as const

export function getBusinessResources(projectCode: string) {
  return controlRequest.get<ResourceWorkspace>(`/api/registry/projects/${encodeURIComponent(projectCode)}/business-resources`, local)
}

function updateBusinessModule(projectCode: string, moduleKey: string,
                              body: Pick<BusinessModule, 'name' | 'description' | 'status'> & { expectedRevision: number }) {
  return controlRequest.put<ResourceWorkspace>(`/api/registry/projects/${encodeURIComponent(projectCode)}/business-resources/modules/${encodeURIComponent(moduleKey)}`,
    body, local)
}

export function saveBusinessModule(projectCode: string, fields: { name: string; description: string },
                                   module?: BusinessModule, status: 'ACTIVE' | 'ARCHIVED' = 'ACTIVE') {
  if (module) {
    return updateBusinessModule(projectCode, module.moduleKey, { ...fields, expectedRevision: module.revision, status })
  }
  return controlRequest.post<ResourceWorkspace>(`/api/registry/projects/${encodeURIComponent(projectCode)}/business-resources/modules`,
    { name: fields.name, description: fields.description }, local)
}

export function assignBusinessResources(projectCode: string, items: ResourceAssignment[]) {
  return controlRequest.put<ResourceWorkspace>(`/api/registry/projects/${encodeURIComponent(projectCode)}/business-resources/assignments`, { items }, local)
}

export function confirmModuleSuggestions(projectCode: string, plan: ModuleSuggestionPlan) {
  return controlRequest.post<ResourceWorkspace>(`/api/registry/projects/${encodeURIComponent(projectCode)}/business-resources/module-suggestions/confirm`,
    plan, local)
}

export interface InternalTool {
  sourceKind: 'CAPABILITY' | 'HTTP_API'
  sourceRef: string
  name: string
  riskLevel: 'READ' | 'WRITE'
  version: string
  available: boolean
  inputDefaults?: { revision: number; contractHash: string; fields: Array<{ key: string; label: string }> } | null
}
export interface InternalApplication {
  kind: 'AGENT' | 'WORKFLOW'
  id: string
  projectCode?: string | null
}
export interface ConditionRead {
  projectCode: string
  sourceKind: 'CAPABILITY' | 'HTTP_API' | 'MARKET_API'
  sourceRef: string
  resultPath: string
  bindings: Record<string,string>
  unchangedPaths: string[]
  version?: string
}
export interface MarketConditionOption { connectionId: string; operationId: string; revision: string }
export function listMarketConditionOptions(projectCode: string, params: Pick<InternalWriteGrant, 'agentId' | 'sourceKind' | 'sourceRef'> & { candidateVersion: string }) {
  return controlRequest.get<MarketConditionOption[]>(
    `/api/registry/projects/${encodeURIComponent(projectCode)}/internal-tools/write-preview`, { ...local, params })
}
export interface WriteCondition { writePath: string; primary: ConditionRead; subtract?: ConditionRead | null }
export interface InternalWriteGrant extends Pick<InternalTool, 'sourceKind' | 'sourceRef' | 'name' | 'version'> {
  agentId: string
  agentVersion: string
  candidateDigest: string
  policy: import('@/utils/businessWritePolicy').WritePolicy
  channels: import('@/utils/businessWritePolicy').WriteChannel[]
  condition?: WriteCondition | null
}
export function previewInternalWrite(projectCode: string, selection: Pick<InternalWriteGrant, 'agentId' | 'sourceKind' | 'sourceRef' | 'condition' | 'policy' | 'channels'> & {
  candidateVersion: string
}) {
  return controlRequest.post<InternalWriteGrant>(
    `/api/registry/projects/${encodeURIComponent(projectCode)}/internal-tools/write-preview`, selection, local)
}
export interface InternalToolAccess {
  projectId: number
  projectCode: string
  revision: number
  enabled: boolean
  pagesEnabled: boolean
  allowProject: boolean
  applications: InternalApplication[]
  writeGrants: InternalWriteGrant[]
  writeApprovalRequired: boolean
  operations: InternalTool[]
}
export function getInternalTools(projectCode: string) {
  return controlRequest.get<InternalToolAccess>(`/api/registry/projects/${encodeURIComponent(projectCode)}/internal-tools`, local)
}
export function listInternalApplications(projectCode: string) {
  return controlRequest.get<Array<InternalApplication & { name: string }>>(
    `/api/registry/projects/${encodeURIComponent(projectCode)}/internal-tools/applications`, local)
}
export type InternalToolChange = Pick<InternalToolAccess,
  'revision' | 'enabled' | 'pagesEnabled' | 'allowProject' | 'applications' | 'writeGrants'> &
  { operations: Array<Pick<InternalTool, 'sourceKind' | 'sourceRef'>> }
export type InternalToolReview = Pick<InternalToolAccess, 'projectId' | 'projectCode' | 'revision' | 'operations'> &
  { reviewDigest: string }
export function previewInternalTools(projectCode: string, body: InternalToolChange) {
  return controlRequest.post<InternalToolReview>(
    `/api/registry/projects/${encodeURIComponent(projectCode)}/internal-tools/preview`, body, local)
}
export function saveInternalTools(projectCode: string, body: InternalToolChange & { reviewDigest?: string }) {
  return controlRequest.put<InternalToolAccess>(`/api/registry/projects/${encodeURIComponent(projectCode)}/internal-tools`, body, local)
}
