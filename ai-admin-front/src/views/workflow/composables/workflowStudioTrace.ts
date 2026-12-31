import type { WorkflowDebugStepResult } from '@/types/workflow'

export interface WorkflowNodeTraceState {
  nodeId: string
  status: 'success' | 'error' | 'waiting' | 'running' | 'unknown'
  elapsedMs?: number
  tokenCost?: number
  spanType?: string
  toolName?: string
  input?: string
  output?: string
  errorCode?: string
  route?: string
  interactionId?: string
  createdAt?: string
}

export function debugStepStatus(status?: string): WorkflowNodeTraceState['status'] {
  const normalized = (status || '').trim().toUpperCase()
  if (['RUNNING', 'EXECUTING'].includes(normalized)) return 'running'
  if (['SUSPENDED', 'WAITING', 'WAITING_USER', 'WAITING_INPUT', 'WAITING_APPROVAL'].includes(normalized)) return 'waiting'
  if (['ERROR', 'FAILED', 'FAILURE', 'FAIL', 'EXPIRED', 'CANCELLED', 'TIMEOUT', 'TIMED_OUT', 'RESULT_STALE_AFTER_DISPATCH'].includes(normalized)) return 'error'
  if (['SUCCESS', 'SUCCEEDED', 'OK', 'COMPLETED'].includes(normalized)) return 'success'
  return 'unknown'
}

export function stringifyDebugPayload(value: unknown) {
  if (value === null || value === undefined || value === '') return '-'
  if (typeof value === 'string') return value
  try {
    return JSON.stringify(value, null, 2)
  } catch {
    return String(value)
  }
}

export function formatElapsed(value?: number) {
  if (value === null || value === undefined) return '-'
  if (value < 1000) return `${value}ms`
  return `${(value / 1000).toFixed(2)}s`
}

export function debugNodeOutput(step?: WorkflowDebugStepResult): unknown {
  if (!step) return undefined
  const value = objectPayload(step.output).nodeOutput ?? objectPayload(step.rawOutput).nodeOutput
  if (typeof value === 'string' && /^输出较大（\d+ 字符），请在「变量」里查看 nodeOutput\./.test(value)) return undefined
  return value ?? undefined
}

export function debugWaitingOutput(step: WorkflowDebugStepResult) {
  const raw = objectPayload(step.rawOutput)
  if (raw.status === 'WAITING') return raw
  const output = objectPayload(step.output)
  const lastOutput = objectPayload(output.lastOutput)
  return lastOutput.status === 'WAITING' ? lastOutput : null
}

function objectPayload(value: unknown): Record<string, unknown> {
  return value && typeof value === 'object' && !Array.isArray(value)
    ? value as Record<string, unknown>
    : {}
}
