import { controlRequest } from './request'

export type EvolutionHotspotCategory = 'REASONING_HOT' | 'WRITE_CHAIN' | 'ERROR_HOT' | 'DIRECT_COOL' | 'WRITE_BOUND'

export interface ApprovalObservation {
  runCount: number
  confirmationCount: number
  waiting: number
  resuming: number
  approved: number
  rejected: number
  cancelled: number
  expired: number
  completedAfterApproval: number
  failedAfterApproval: number
  unknown: number
  sampleTraceIds: string[]
}

export interface EvolutionDailyPoint {
  day: string
  totalRuns: number
  directRuns: number
  reasoningRuns: number
  failedRuns: number
  avgLatencyMs: number | null
}

export interface EvolutionProjectSetting {
  projectCode: string
  name: string
  autoDraftReadonlyFlows: boolean
  runCount: number
  agentCount: number
}

export interface EvolutionNodePreview {
  badge: string
  tone: 'brand' | 'info' | 'warning' | 'danger' | 'success'
  title: string
  subtitle: string
  capabilityRef?: string | null
}

export interface EvolutionHotspot {
  id: string
  evidenceId?: string | null
  blockedReason?: string | null
  routeStatus: 'CANDIDATE' | 'ERROR' | 'BOUND' | 'POLICY' | 'DELIVERED' | 'HISTORICAL' | 'DISABLED' | 'APPROVAL'
  approvalObservation?: ApprovalObservation | null
  workflowVersionId?: number | null
  agentConfigVersionId?: number | null
  revision?: string | null
  directRunCount: number
  directAvgLatencyMs?: number | null
  directAvgTokens?: number | null
  latencySavedMs?: number | null
  directSampleTraceIds: string[]
  projectCode: string
  agentId: string
  agentName: string
  title: string
  category: EvolutionHotspotCategory
  sourceKind: string
  sourceRefs: string[]
  workflowId?: string | null
  workflowStatus?: string | null
  attached: boolean
  readOnly: boolean
  canDraft: boolean
  runCount: number
  uniqueUsers: number
  avgLatencyMs: number | null
  avgTokens: number | null
  nodes: EvolutionNodePreview[]
  errorSummary?: string | null
  sampleTraceIds: string[]
}

export interface SopScope {
  projectCode: string
  agentId: string
  workflowId: string
  workflowVersionId: number
  toolName: string
  nodeId: string
  action: string
}

export interface EvolutionSopSuggestion extends SopScope {
  id: string
  evidenceId: string
  count: number
  suggestion: string
  traceId: string
}

export interface SopEvidenceRequest extends SopScope {
  days: number
}

export interface SopPreview {
  workflowId: string
  workflowVersionId: number
  nodeId: string
  nodeName: string
  action: string
  count: number
  traceId: string
  summary: string
  benefit: string
  risk: string
  changes: { field: string; before: string; after: string }[]
  historicalCases: {
    traceId: string
    status: string
    latencyMs: number
    before: string
    after: string
    outcome: 'IMPROVED' | 'UNCHANGED' | 'REVIEW'
  }[]
  canApply: boolean
  blockedReason?: string
  baseRevision: string
  proposalId: string
}

export interface SopVersionStats {
  workflowVersionId: number
  runs: number
  changedRuns: number
  successRate: number | null
  changeRate: number | null
  avgLatencyMs: number | null
  avgTokens: number | null
}

export interface SopEffects {
  pinnedVersionId?: number | null
  baseline: SopVersionStats
  current: SopVersionStats
  sufficient: boolean
}

export interface SopAnalysis {
  source: 'MODEL' | 'RULES'
  reason: string
  advice: string
}

export interface SopExperience extends SopEvidenceRequest {
  id: string
  advice: string
  status: 'PENDING' | 'ACTIVE' | 'REVOKED'
  version: number
  count: number
  traceId: string
  createdAt: string
  reviewedAt?: string
  usedCount: number
  matchedCount: number
}

export interface EvolutionOverview {
  days: number
  sampleLimit: number
  truncated: boolean
  readOnlyCount: number
  writeCount: number
  boundCount: number
  pairedRuns: number
  totalConversations: number
  directRuns: number
  reasoningRuns: number
  failedRuns: number
  activeDirectFlowCount: number
  pendingHotspotCount: number
  errorHotspotCount: number
  coverageRate: number | null
  directAvgLatencyMs: number | null
  reasoningAvgLatencyMs: number | null
  speedupFactor: number | null
  estimatedSavedRounds: number | null
  estimatedSavedTokens: number | null
  dailyTrend: EvolutionDailyPoint[]
  projects: EvolutionProjectSetting[]
  hotspots: EvolutionHotspot[]
  sopSuggestions: EvolutionSopSuggestion[]
}

export interface CrystallizeRequest {
  days: number
  projectCode: string
  evidenceId: string
  agentId: string
  sourceRefs: string[]
}

export interface CrystallizeResult {
  workflowId: string
  workflowName: string
  workflowStatus: string
  created: boolean
  revision: string
  agentConfigVersionId: number | null
  evidenceId: string
}

export function getFlowEvolutionOverview(
  params: { projectCode?: string; days?: number; refresh?: boolean },
  signal?: AbortSignal,
) {
  return controlRequest.get<EvolutionOverview>('/api/flow-evolution/overview', {
    params,
    signal,
    errorFeedback: 'local',
  })
}

export function crystallizeFlowEvolution(data: CrystallizeRequest) {
  return controlRequest.post<CrystallizeResult>('/api/flow-evolution/crystallize', data, {
    timeout: 60000,
    errorFeedback: 'local',
  })
}

export function updateFlowEvolutionAutoDraft(projectCode: string, autoDraftReadonlyFlows: boolean) {
  return controlRequest.put<{ projectCode: string; autoDraftReadonlyFlows: boolean }>(
    `/api/flow-evolution/projects/${encodeURIComponent(projectCode)}/auto-draft`,
    { autoDraftReadonlyFlows },
    { errorFeedback: 'local' },
  )
}

const evolution = '/api/flow-evolution'

export function previewSopDraft(request: SopEvidenceRequest, signal: AbortSignal) {
  return controlRequest.post<SopPreview>(`${evolution}/sop/preview`, request, { signal, errorFeedback: 'local' })
}

export function analyzeSop(request: SopEvidenceRequest, signal: AbortSignal) {
  return controlRequest.post<SopAnalysis>(`${evolution}/sop/analyze`, request, {
    signal, timeout: 60000, errorFeedback: 'local',
  })
}

export function saveSopDraft(request: SopEvidenceRequest & { baseRevision: string; proposalId: string; confirmed: true }) {
  return controlRequest.post<{ workflowId: string; revision: string; evidenceId: string }>(
    `${evolution}/sop/apply`, request, { errorFeedback: 'local' },
  )
}

export function getSopEffects(request: SopEvidenceRequest, signal: AbortSignal) {
  return controlRequest.post<SopEffects>(`${evolution}/sop/effects`, request, { signal, errorFeedback: 'local' })
}

export function listSopExperiences(projectCode: string | undefined, signal: AbortSignal) {
  return controlRequest.get<{ items: SopExperience[] }>(`${evolution}/experience`, {
    params: { projectCode }, signal, errorFeedback: 'local',
  })
}

export function proposeSopExperience(request: SopEvidenceRequest) {
  return controlRequest.post<SopExperience>(`${evolution}/experience/propose`, request, { errorFeedback: 'local' })
}

export function reviewSopExperience(id: string, request: {
  projectCode: string
  version: number
  decision: 'APPROVE' | 'REVOKE'
}) {
  return controlRequest.post<SopExperience>(
    `${evolution}/experience/${encodeURIComponent(id)}/review`, request, { errorFeedback: 'local' },
  )
}
