import { controlRequest } from './request'

export type RetrofitStage = 'PLANNED' | 'IMPLEMENTED'
export type RetrofitMode = 'SDK_DECLARATION' | 'OPENAPI_IMPORT' | 'HYBRID'
export type RetrofitDeliveryStatus =
  | 'PLAN_ONLY'
  | 'WAITING_SYNC'
  | 'PENDING_REVIEW'
  | 'READY_TO_OPEN'
  | 'LIVE'
  | 'DISABLED'

export interface RetrofitProjectMeta {
  projectId: number
  projectCode: string
  projectName: string
  sdkBacked: boolean
  sdkLanguage?: string | null
  instanceOnline: boolean
  lastHeartbeatAt?: string | null
}

export interface RetrofitRecordSummaryCounts {
  total: number
  actionRequired: number
  live: number
  planOnly: number
  archived: number
  availableTools: string[]
}

export interface RetrofitPublishedMcpRef {
  id: number
  name: string
}

export interface RetrofitCapabilityItem {
  name: string
  kind: 'BUSINESS_METHOD' | 'HTTP_API' | string
  title: string
  description?: string | null
  sideEffect: 'READ' | 'WRITE' | 'IRREVERSIBLE' | string
  businessIdentityRequired?: boolean | null
  sourceFile?: string | null
  symbol?: string | null
  httpMethod?: string | null
  path?: string | null
  designNote?: string | null
  risk?: string | null
  platformState: 'NOT_SYNCED' | 'PENDING_REVIEW' | 'ACCEPTED' | 'DISABLED' | 'UNKNOWN' | string
  actualTitle?: string | null
  actualSideEffect?: string | null
  qualifiedName?: string | null
  catalogToolName?: string | null
  contractMismatch: boolean
  riskDowngrade: boolean
  mismatchMessage?: string | null
  publishedMcps: RetrofitPublishedMcpRef[]
}

export interface RetrofitExcludedItem {
  target: string
  title?: string | null
  reason: string
  risk?: string | null
}

export interface RetrofitRelatedAsset {
  kind: 'PAGE_ACTION' | 'WORKFLOW' | 'AGENT' | 'IDENTITY_BRIDGE' | 'EMBED_PAGE' | 'PAGE' | 'OTHER' | string
  key: string
  title?: string | null
  note?: string | null
  platformState?: 'NOT_SYNCED' | 'DISCOVERED' | 'PENDING_REVIEW' | 'APPROVED' | 'VERIFIED' | 'DISABLED' | string | null
  actualTitle?: string | null
  matchedPageId?: number | null
  matchedPageKey?: string | null
  matchedActionKey?: string | null
  reviewStatus?: string | null
  verificationState?: string | null
}

export interface RetrofitTestItem {
  name: string
  status: 'PASS' | 'FAIL' | 'NOT_RUN' | string
  command?: string | null
  summary?: string | null
}

export interface RetrofitSdkSyncSnapshot {
  status: 'PASS' | 'FAIL' | string
  syncedAt?: string | null
  message?: string | null
  httpStatus?: number | null
}

export interface RetrofitNextAction {
  kind:
    | 'IMPLEMENT_IN_AI'
    | 'TRIGGER_SDK_SYNC'
    | 'IMPORT_HTTP_API'
    | 'REVIEW_CAPABILITIES'
    | 'REVIEW_PAGES'
    | 'VERIFY_PAGES'
    | 'FIX_CONTRACT_MISMATCH'
    | 'PUBLISH_TO_MCP'
    | 'NONE'
    | string
  tone: 'info' | 'warning' | 'error' | 'success' | 'neutral' | string
  message: string
}

export interface RetrofitRecordStats {
  totalCapabilities: number
  readCount: number
  writeCount: number
  irreversibleCount: number
  syncedCount: number
  pendingReviewCount: number
  acceptedCount: number
  disabledCount: number
  publishedCount: number
  mismatchCount: number
  riskDowngradeCount: number
  totalPageAssets?: number
  syncedPageAssets?: number
  pendingReviewPageAssets?: number
  verifiedPageAssets?: number
  excludedCount: number
  changedFileCount: number
}

export interface ProjectRetrofitRecord {
  recordCode: string
  projectId: number
  projectCode: string
  title: string
  objective: string
  stage: RetrofitStage | string
  mode: RetrofitMode | string
  deliveryStatus: RetrofitDeliveryStatus | string
  hasContractMismatch: boolean
  hasRiskDowngrade: boolean
  planSummary: string
  toolKind: string
  toolLabel?: string | null
  revision: number
  reviewerNote?: string | null
  reviewerUpdatedBy?: string | null
  reviewerUpdatedAt?: string | null
  archived: boolean
  archivedBy?: string | null
  archivedAt?: string | null
  createdBy: string
  updatedBy: string
  createdAt?: string | null
  updatedAt?: string | null
  stats: RetrofitRecordStats
  capabilities: RetrofitCapabilityItem[]
  excludedItems: RetrofitExcludedItem[]
  relatedAssets: RetrofitRelatedAsset[]
  changedFiles: string[]
  gitBranch?: string | null
  gitCommit?: string | null
  tests: RetrofitTestItem[]
  lastSdkSync?: RetrofitSdkSyncSnapshot | null
  nextAction?: RetrofitNextAction | null
  project?: RetrofitProjectMeta
}

export interface ProjectRetrofitRecordListResponse {
  project: RetrofitProjectMeta
  summary: RetrofitRecordSummaryCounts
  items: ProjectRetrofitRecord[]
}

export interface ListProjectRetrofitRecordsParams {
  includeArchived?: boolean
  stage?: string
  deliveryStatus?: string
  toolKind?: string
  keyword?: string
  limit?: number
}

export interface PatchProjectRetrofitRecordRequest {
  reviewerNote?: string | null
  clearReviewerNote?: boolean
  archived?: boolean
  expectedRevision: number
}

function projectRecordsRoot(projectCode: string) {
  return `/api/registry/projects/${encodeURIComponent(projectCode)}/retrofit-records`
}

export function listProjectRetrofitRecords(
  projectCode: string,
  params: ListProjectRetrofitRecordsParams = {},
) {
  return controlRequest.get<ProjectRetrofitRecordListResponse>(projectRecordsRoot(projectCode), {
    params,
  })
}

export function getProjectRetrofitRecord(projectCode: string, recordCode: string) {
  return controlRequest.get<ProjectRetrofitRecord>(
    `${projectRecordsRoot(projectCode)}/${encodeURIComponent(recordCode)}`,
  )
}

export function patchProjectRetrofitRecord(
  projectCode: string,
  recordCode: string,
  data: PatchProjectRetrofitRecordRequest,
) {
  return controlRequest.patch<ProjectRetrofitRecord>(
    `${projectRecordsRoot(projectCode)}/${encodeURIComponent(recordCode)}`,
    data,
  )
}

export function triggerProjectRetrofitSdkSync(projectCode: string, recordCode?: string) {
  return controlRequest.post<{ sdkSync: RetrofitSdkSyncSnapshot; record?: ProjectRetrofitRecord }>(
    `${projectRecordsRoot(projectCode)}/sdk-sync`,
    recordCode ? { recordCode } : {},
  )
}
