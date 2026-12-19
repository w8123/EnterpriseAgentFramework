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
  moduleName: string
  selected: boolean
  recommended?: boolean
  status: 'DISCOVERED' | 'SKIPPED' | 'QUEUED' | 'IN_PROGRESS' | 'DONE' | 'OPENED' | string
  summary?: string
  pages: OnboardingPageSummary[]
  capabilities: OnboardingCapabilitySummary[]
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

export interface ProjectOnboardingCheckpointView {
  coverage?: OnboardingCoverage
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
  expectedRevision?: number
}

export interface ResolveRiskDecisionPayload {
  itemKey: string
  resolution: 'SKIP' | 'KEEP_WITH_APPROVAL'
  expectedRevision?: number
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
  expectedRevision?: number
}

export function getProjectOnboardingCheckpoint(projectCode: string): Promise<ProjectOnboardingCheckpointView> {
  return controlRequest
    .get<ProjectOnboardingCheckpointView>(
      `/api/registry/projects/${encodeURIComponent(projectCode)}/onboarding-checkpoint`,
      { errorFeedback: 'local' },
    )
    .then((res) => res.data)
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
