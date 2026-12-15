import { controlRequest } from './request'
import type {
  WorkflowCheckpointDetail,
  WorkflowCheckpointListResponse,
  WorkflowExecutionFeedbackItem,
  WorkflowExecutionFeedbackListResponse,
  WorkflowExecutionGovernanceView,
  WorkflowRecoverPayload,
  WorkflowSubmitFeedbackPayload,
  WorkflowUpdateStatePayload,
  WorkflowUpdateStateResult,
} from '@/types/workflowExecutionGovernance'

export function getConsoleWorkflowExecution(executionId: string, projectCode: string) {
  return controlRequest.get<WorkflowExecutionGovernanceView>(
    `/api/runops/workflow-executions/${encodeURIComponent(executionId)}`,
    { params: { projectCode } },
  )
}

export function getConsoleWorkflowExecutionTrace(executionId: string, projectCode: string) {
  return controlRequest.get<Record<string, unknown>>(
    `/api/runops/workflow-executions/${encodeURIComponent(executionId)}/trace`,
    { params: { projectCode } },
  )
}

export function listConsoleWorkflowCheckpoints(executionId: string, projectCode: string) {
  return controlRequest.get<WorkflowCheckpointListResponse>(
    `/api/runops/workflow-executions/${encodeURIComponent(executionId)}/checkpoints`,
    { params: { projectCode } },
  )
}

export function getConsoleWorkflowCheckpoint(executionId: string, checkpointId: string, projectCode: string) {
  return controlRequest.get<WorkflowCheckpointDetail>(
    `/api/runops/workflow-executions/${encodeURIComponent(executionId)}/checkpoints/${encodeURIComponent(checkpointId)}`,
    { params: { projectCode } },
  )
}

export function updateConsoleWorkflowExecutionState(executionId: string, data: WorkflowUpdateStatePayload) {
  return controlRequest.post<WorkflowUpdateStateResult>(
    `/api/runops/workflow-executions/${encodeURIComponent(executionId)}/state`,
    data,
  )
}

export function recoverConsoleWorkflowExecution(executionId: string, data: WorkflowRecoverPayload) {
  return controlRequest.post<WorkflowExecutionGovernanceView>(
    `/api/runops/workflow-executions/${encodeURIComponent(executionId)}/recover`,
    data,
  )
}

export function listConsoleWorkflowFeedback(executionId: string, projectCode: string) {
  return controlRequest.get<WorkflowExecutionFeedbackListResponse>(
    `/api/runops/workflow-executions/${encodeURIComponent(executionId)}/feedback`,
    { params: { projectCode } },
  )
}

export function submitConsoleWorkflowFeedback(executionId: string, data: WorkflowSubmitFeedbackPayload) {
  return controlRequest.post<WorkflowExecutionFeedbackItem>(
    `/api/runops/workflow-executions/${encodeURIComponent(executionId)}/feedback`,
    data,
  )
}
