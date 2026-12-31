import { controlRequest } from './request'

export type OnboardingCheckpointStage =
  | 'NOT_STARTED'
  | 'CONNECTING'
  | 'SELECTING_MODULES'
  | 'RETROFITTING'
  | 'AWAITING_RISK_CONFIRM'
  | 'READY_TO_OPEN'
  | 'OPENED'

export interface OnboardingPageSummary {
  actions?: Array<{ actionKey: string; title: string; riskLevel?: string; confirmRequired?: boolean; targetAlias?: string }>
  pageKey: string
  title: string
  routePattern?: string
  componentPath?: string
  writeOperation?: boolean
  status?: 'IDLE' | 'DOING' | 'DONE' | string
}

export interface OnboardingCapabilitySummary {
  name: string
  title: string
  sideEffect?: 'READ' | 'WRITE' | 'IRREVERSIBLE' | string
  status?: 'IDLE' | 'DOING' | 'DONE' | string
}

export interface OnboardingModuleCard {
  moduleKey: string
  formalModuleKey?: string
  moduleName: string
  selected: boolean
  recommended?: boolean
  status: 'DISCOVERED' | 'SKIPPED' | 'QUEUED' | 'IN_PROGRESS' | 'DONE' | 'OPENED' | string
  summary?: string
  pageCount?: number
  capabilityCount?: number
  pages?: OnboardingPageSummary[]
  capabilities?: OnboardingCapabilitySummary[]
}

export interface OnboardingScopeGuidance {
  projectScale: 'SMALL' | 'LARGE' | string
  recommendedMode: 'FULL' | 'PILOT_INCREMENTAL' | string
  backendCapabilityMode?: 'ANNOTATION' | string
  thresholds?: {
    maxModules: number
    maxPages: number
    maxCapabilities: number
  }
  totalModules: number
  totalPages: number
  totalCapabilities: number
  selectedModulesCount: number
  openedModulesCount: number
  queuedModulesCount: number
  remainingModulesCount: number
  remainingPagesCount: number
  remainingCapabilitiesCount: number
  recommendedModuleKeys: string[]
  incrementalRound?: number
  summary: string
}

export interface OnboardingExcludedItem {
  target: string
  title?: string
  category?: string
  reason: string
}

export interface OnboardingRiskItem {
  itemKey: string
  moduleKey?: string
  title: string
  reason: string
  resolution: 'PENDING' | 'SKIP' | 'KEEP_WITH_APPROVAL' | string
  resolvedBy?: string
  resolvedAt?: string
}

export interface OnboardingQueueItem {
  status: 'DONE' | 'DOING' | 'WAIT' | 'WARN' | 'TODO' | string
  title: string
  meta?: string
}

export interface OnboardingWorkLogItem {
  eventId?: string
  time: string
  message: string
}

export interface OnboardingWriteOperationItem {
  targetKey: string
  targetKind: 'PAGE_ACTION' | 'CAPABILITY' | string
  moduleKey: string
  moduleName: string
  pageKey?: string
  actionKey?: string
  title: string
  policy: string
}

export interface OnboardingRepoContext {
  techStack?: string
  backendDir?: string
  frontendDir?: string
  verifyCommand?: string
  breakpointNote?: string
}

export interface OnboardingCoverage {
  selectedModules: number
  unassessedModules: number
  required: number
  covered: number
  published: number
  excluded: number
  missing: number
  percent: number | null
  ready: boolean
  items: Array<{
    moduleKey: string
    moduleName: string
    title: string
    status: 'GAP' | 'MISSING_INVENTORY' | 'ACCEPTED' | 'PUBLISHED' | 'EXCLUDED'
    reason: string
    source?: string
    capability?: string
  }>
}

interface ModuleReportCounts {
  total: number
  query: number
  write: number
}

export interface OnboardingModuleReport extends ModuleReportCounts {
  modules: Array<ModuleReportCounts & { name: string; summary: string }>
}

export interface ProjectOnboardingCheckpointView {
  coverage?: OnboardingCoverage
  /** Saved totals only. A live coverage check is required before publishing. */
  reportSummary?: OnboardingModuleReport
  /** Also supplied with the detailed snapshot for review and employee verification. */
  moduleReport?: OnboardingModuleReport
  project: {
    projectId: number
    projectCode: string
    projectName: string
    sourceType?: string
    sdkLanguage?: string
    businessPageUrl?: string
    instanceOnline?: boolean
  }
  hasCheckpoint: boolean
  batchId?: string | null
  myBatch?: boolean
  stage: OnboardingCheckpointStage
  revision: number
  toolKind?: string | null
  toolLabel?: string | null
  lastHeartbeatAt?: string | null
  disconnected: boolean
  disconnectTimeoutMinutes: number
  progressPercent: number
  selectionConfirmed: boolean
  scopeGuidance?: OnboardingScopeGuidance
  repoContext: OnboardingRepoContext
  modules: OnboardingModuleCard[]
  excludedItems: OnboardingExcludedItem[]
  pendingRiskItems: OnboardingRiskItem[]
  queueItems: OnboardingQueueItem[]
  recentLogs: OnboardingWorkLogItem[]
  workLogs: OnboardingWorkLogItem[]
  writeOperations: OnboardingWriteOperationItem[]
  resumePrompt: string
  startPrompt: string
  openedBy?: string | null
  openedAt?: string | null
  employeeMcp?: {
    publicationId?: number
    publicationName?: string
    employeeAccessEnabled?: boolean
    writeApprovalRequired?: boolean
  }
}

export interface UpdateModuleSelectionPayload {
  selectedModuleKeys: string[]
  confirmStart: boolean
  expectedRevision: number
}

export interface ResolveRiskDecisionPayload {
  itemKey: string
  resolution: 'SKIP' | 'KEEP_WITH_APPROVAL'
  expectedRevision: number
}

export interface WritePolicyChoicePayload {
  targetKey: string
  targetKind: string
  pageKey?: string
  actionKey?: string
  policy: string
}

export interface ConfirmOpenOnboardingPayload {
  writePolicies: WritePolicyChoicePayload[]
  writeApprovalRequired?: boolean
  expectedRevision: number
}

interface WorkbenchQuery {
  view: 'workbench'
  knownRevision?: number
}

interface UnchangedCheckpoint {
  unchanged: true
  revision: number
  disconnected: boolean
  lastHeartbeatAt?: string | null
}

function checkpointPath(projectCode: string) {
  return `/api/registry/projects/${encodeURIComponent(projectCode)}/onboarding-checkpoint`
}

export function getProjectOnboardingCheckpoint(projectCode: string): Promise<ProjectOnboardingCheckpointView>
export function getProjectOnboardingCheckpoint(projectCode: string, params: WorkbenchQuery): Promise<ProjectOnboardingCheckpointView | UnchangedCheckpoint>
export async function getProjectOnboardingCheckpoint(projectCode: string, params?: WorkbenchQuery) {
  const { data } = await controlRequest.get<ProjectOnboardingCheckpointView | UnchangedCheckpoint>(
    checkpointPath(projectCode), { params, errorFeedback: 'local' },
  )
  return data
}

export function updateOnboardingModuleSelection(
  projectCode: string,
  payload: UpdateModuleSelectionPayload,
): Promise<ProjectOnboardingCheckpointView> {
  return controlRequest
    .put<ProjectOnboardingCheckpointView>(
      `/api/registry/projects/${encodeURIComponent(projectCode)}/onboarding-checkpoint/module-selection`,
      payload,
    )
    .then((res) => res.data)
}

export function takeOverOnboardingBatch(projectCode: string, batchId: string | null, expectedRevision: number) {
  return controlRequest.post<ProjectOnboardingCheckpointView>(
    `/api/registry/projects/${encodeURIComponent(projectCode)}/onboarding-checkpoint/take-over`,
    { batchId, expectedRevision }, { errorFeedback: 'local' },
  ).then(res => res.data)
}

export function resolveOnboardingRiskDecision(
  projectCode: string,
  payload: ResolveRiskDecisionPayload,
): Promise<ProjectOnboardingCheckpointView> {
  return controlRequest
    .post<ProjectOnboardingCheckpointView>(
      `/api/registry/projects/${encodeURIComponent(projectCode)}/onboarding-checkpoint/risk-decisions`,
      payload,
    )
    .then((res) => res.data)
}

export function confirmAndOpenOnboardingModules(
  projectCode: string,
  payload: ConfirmOpenOnboardingPayload,
): Promise<ProjectOnboardingCheckpointView> {
  return controlRequest
    .post<ProjectOnboardingCheckpointView>(
      `/api/registry/projects/${encodeURIComponent(projectCode)}/onboarding-checkpoint/open`,
      payload,
    )
    .then((res) => res.data)
}
