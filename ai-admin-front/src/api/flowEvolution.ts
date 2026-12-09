import { controlRequest } from './request'

export type EvolutionHotspotCategory = 'REASONING_HOT' | 'WRITE_CHAIN' | 'ERROR_HOT' | 'DIRECT_COOL'

export interface EvolutionDailyPoint {
  day: string
  totalRuns: number
  directRuns: number
  reasoningRuns: number
  failedRuns: number
  avgLatencyMs: number
}

export interface EvolutionProjectSetting {
  projectCode: string
  name: string
  autoEnableReadonlyFlows: boolean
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
  projectCode: string
  agentId: string
  agentName: string
  title: string
  shortTitle: string
  category: EvolutionHotspotCategory
  sourceKind: string
  sourceRefs: string[]
  workflowId?: string | null
  workflowStatus?: string | null
  attached: boolean
  readOnly: boolean
  canAutoCrystallize: boolean
  canDraft: boolean
  runCount: number
  uniqueUsers: number
  avgLatencyMs: number
  estimatedDirectLatencyMs: number
  avgTokens: number
  heatScore: number
  timeBuckets: number[]
  sampleQuestions: string[]
  nodes: EvolutionNodePreview[]
  errorSummary?: string | null
  sampleTraceIds: string[]
}

export interface EvolutionOverview {
  days: number
  totalConversations: number
  directRuns: number
  reasoningRuns: number
  failedRuns: number
  activeDirectFlowCount: number
  pendingHotspotCount: number
  errorHotspotCount: number
  coverageRate: number
  directAvgLatencyMs: number
  reasoningAvgLatencyMs: number
  speedupFactor: number
  estimatedSavedRounds: number
  estimatedSavedTokens: number
  dailyTrend: EvolutionDailyPoint[]
  projects: EvolutionProjectSetting[]
  hotspots: EvolutionHotspot[]
}

export interface CrystallizeRequest {
  agentId: string
  sourceRefs: string[]
  title?: string
  autoEnable: boolean
}

export interface CrystallizeResult {
  workflowId: string
  workflowKeySlug: string
  workflowName: string
  workflowStatus: string
  created: boolean
  attached: boolean
  requiresStudioReview: boolean
  toolName?: string | null
  agentConfigVersion?: number | null
  title: string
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
  })
}

export function updateFlowEvolutionAutoEnable(projectCode: string, autoEnableReadonlyFlows: boolean) {
  return controlRequest.put<{ projectCode: string; autoEnableReadonlyFlows: boolean }>(
    `/api/flow-evolution/projects/${encodeURIComponent(projectCode)}/auto-enable`,
    { autoEnableReadonlyFlows },
  )
}
