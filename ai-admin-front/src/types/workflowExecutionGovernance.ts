export interface WorkflowExecutionGovernanceView {
  executionId: string
  traceId?: string | null
  projectCode?: string | null
  workflowId?: string | null
  workflowCode?: string | null
  workflowName?: string | null
  versionId?: number | null
  version?: string | null
  status: string
  code?: string | null
  answer?: string | null
  errorMessage?: string | null
  businessKey?: string | null
  interactionId?: string | null
  output?: Record<string, unknown> | null
  startedAt?: string | null
  completedAt?: string | null
}

export interface WorkflowCheckpointSummary {
  checkpointId: string
  executionId: string
  parentCheckpointId?: string | null
  stepIndex: number
  phase: 'BEFORE_NODE' | 'AFTER_NODE' | 'STATE_PATCH' | string
  nodeId: string
  nodeType?: string | null
  nextNodeId?: string | null
  status: string
  sideEffectCommitted: boolean
  variables?: Record<string, unknown> | null
  conversationVariables?: Record<string, unknown> | null
  nodeOutput?: unknown
  createdAt?: string | null
}

export interface WorkflowCheckpointListResponse {
  projectCode: string
  executionId: string
  items: WorkflowCheckpointSummary[]
}

export interface WorkflowCheckpointDetail extends WorkflowCheckpointSummary {
  projectCode?: string | null
  workflowId?: string | null
  versionId?: number | null
  params?: Record<string, unknown> | null
  nodeOutputs?: Record<string, unknown> | null
  lastOutput?: unknown
}

export interface WorkflowUpdateStatePayload {
  projectCode: string
  checkpointId?: string
  values?: Record<string, unknown>
  conversationVariables?: Record<string, unknown>
  nodeOutputs?: Record<string, unknown>
  asNode?: string
  resumeNodeId?: string
  forkAndRun?: boolean
  allowSideEffectReplay?: boolean
  interruptBefore?: string[]
  interruptAfter?: string[]
}

export interface WorkflowUpdateStateResult {
  checkpoint: WorkflowCheckpointDetail
  forkedExecution?: WorkflowExecutionGovernanceView | null
}

export interface WorkflowRecoverPayload {
  projectCode: string
  checkpointId?: string
  allowSideEffectReplay?: boolean
  interruptBefore?: string[]
  interruptAfter?: string[]
}

export interface WorkflowExecutionFeedbackItem {
  feedbackId: string
  executionId: string
  traceId?: string | null
  projectCode: string
  workflowId?: string | null
  key: string
  score?: number | null
  value?: string | null
  comment?: string | null
  correction?: Record<string, unknown> | null
  source: string
  actorId?: string | null
  createdAt?: string | null
}

export interface WorkflowExecutionFeedbackListResponse {
  projectCode: string
  executionId: string
  count: number
  averageScores?: Record<string, number>
  items: WorkflowExecutionFeedbackItem[]
}

export interface WorkflowSubmitFeedbackPayload {
  projectCode: string
  key: string
  score?: number | null
  value?: string
  comment?: string
  correction?: Record<string, unknown>
}
