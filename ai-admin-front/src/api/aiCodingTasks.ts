import { splitSseBuffer } from '@/utils/sseFrames'
import { controlRequest } from './request'
import type {
  AiCodingAcceptanceVerification,
  AiCodingAcceptanceRequest,
  AiCodingCredentialPolicy,
  AiCodingCredentialPolicyUpdateRequest,
  AiCodingHandoffPackage,
  AiCodingTask,
  AiCodingTaskDetail,
  AiCodingTaskQuestion,
  AiCodingManagedExecutionDetail,
  ManagedApprovalDecisionRequest,
  ManagedExecutionStartRequest,
  ManagedExecutionProgressEvent,
} from '@/types/aiCodingTask'
import { handlePlatformSessionFailure } from '@/auth/platformSession'

const ROOT = '/api/ai-coding-console/tasks'
const PROJECT_ROOT = '/api/ai-coding-console/projects'

export function listAiCodingTasks(params: {
  projectId?: number
  projectCode?: string
  taskKind?: string
  executionStatus?: string
  limit?: number
}) {
  return controlRequest.get<AiCodingTask[]>(ROOT, { params })
}

export function getAiCodingTask(taskId: string, view?: 'workbench') {
  return controlRequest.get<AiCodingTaskDetail>(
    `${ROOT}/${encodeURIComponent(taskId)}`,
    view ? { params: { view } } : undefined,
  )
}

export function startManagedAiCodingExecution(
  taskId: string,
  data: ManagedExecutionStartRequest = {},
) {
  return controlRequest.post<AiCodingManagedExecutionDetail>(
    `${ROOT}/${encodeURIComponent(taskId)}/managed-execution`,
    data,
  )
}

export function getManagedAiCodingExecution(taskId: string) {
  return controlRequest.get<AiCodingManagedExecutionDetail>(
    `${ROOT}/${encodeURIComponent(taskId)}/managed-execution`,
  )
}

/**
 * Authenticated SSE transport using the shared HttpOnly platform session.
 * Fetch streaming is retained for bounded parsing and abort support.
 */
export async function streamManagedAiCodingExecution(
  taskId: string,
  onSnapshot: (snapshot: ManagedExecutionProgressEvent) => void,
  signal: AbortSignal,
) {
  const response = await fetch(
    `${ROOT}/${encodeURIComponent(taskId)}/managed-execution/events`,
    {
      method: 'GET',
      headers: {
        Accept: 'text/event-stream',
      },
      cache: 'no-store',
      credentials: 'same-origin',
      signal,
    },
  )
  if (response.status === 401
    && response.headers.get('x-reachai-auth-failure') === 'PLATFORM_SESSION_INVALID') {
    handlePlatformSessionFailure()
  }
  if (!response.ok) {
    throw new Error(`隔离执行进度流连接失败（HTTP ${response.status}）`)
  }
  if (!response.headers.get('content-type')?.toLowerCase().includes('text/event-stream')) {
    throw new Error('隔离执行进度流返回了无效媒体类型')
  }
  if (!response.body) throw new Error('浏览器不支持隔离执行进度流')

  const reader = response.body.getReader()
  const decoder = new TextDecoder('utf-8', { fatal: true })
  let buffer = ''
  const dispatch = (eventName: string, raw: string) => {
    if (eventName === 'managed.snapshot') {
      if (raw.length > 64 * 1024) throw new Error('隔离执行进度事件超过安全上限')
      const parsed = JSON.parse(raw) as Partial<ManagedExecutionProgressEvent>
      if (
        parsed.schema !== 'reachai.ai-coding.managed-progress.v1'
        || parsed.taskId !== taskId
        || typeof parsed.executionId !== 'string'
        || typeof parsed.status !== 'string'
        || typeof parsed.lastEventSequence !== 'number'
      ) {
        throw new Error('隔离执行进度事件契约无效')
      }
      onSnapshot(parsed as ManagedExecutionProgressEvent)
    } else if (eventName === 'managed.error') {
      throw new Error('隔离执行进度流暂时不可用')
    }
  }

  try {
    while (true) {
      const { done, value } = await reader.read()
      buffer += decoder.decode(value || new Uint8Array(), { stream: !done })
      if (buffer.length > 128 * 1024) {
        throw new Error('隔离执行进度缓冲超过安全上限')
      }
      const parsed = splitSseBuffer(done ? buffer + '\n\n' : buffer, raw => raw)
      buffer = parsed.rest
      for (const frame of parsed.frames) dispatch(frame.event, frame.rawData)
      if (done) return
    }
  } finally {
    try {
      await reader.cancel()
    } catch {
      // The stream may already be closed or aborted.
    }
    try {
      reader.releaseLock()
    } catch {
      // Ignore an already released reader.
    }
  }
}

export function resolveManagedAiCodingApproval(
  taskId: string,
  interactionId: string,
  data: ManagedApprovalDecisionRequest,
) {
  return controlRequest.post<AiCodingManagedExecutionDetail>(
    `${ROOT}/${encodeURIComponent(taskId)}/managed-execution/approvals/${encodeURIComponent(interactionId)}:resolve`,
    data,
  )
}

export function downloadManagedAiCodingArtifact(
  taskId: string,
  artifactId: string,
) {
  return controlRequest.get<Blob>(
    `${ROOT}/${encodeURIComponent(taskId)}/managed-execution/artifacts/${encodeURIComponent(artifactId)}`,
    { responseType: 'blob' },
  )
}

export function issueAiCodingHandoff(taskId: string) {
  return controlRequest.post<AiCodingHandoffPackage>(
    `${ROOT}/${encodeURIComponent(taskId)}/claim-codes`,
  )
}

export function answerAiCodingQuestion(
  taskId: string,
  questionId: string,
  answer: string,
) {
  return controlRequest.post<AiCodingTaskQuestion>(
    `${ROOT}/${encodeURIComponent(taskId)}/questions/${encodeURIComponent(questionId)}/answer`,
    { answer },
  )
}

export function cancelAiCodingTask(taskId: string) {
  return controlRequest.post<AiCodingTask>(
    `${ROOT}/${encodeURIComponent(taskId)}/cancel`,
    {},
  )
}

export function finishAiCodingAcceptance(
  taskId: string,
  data: AiCodingAcceptanceRequest,
) {
  return controlRequest.post<AiCodingTask>(
    `${ROOT}/${encodeURIComponent(taskId)}/acceptance`,
    { passed: data.passed, message: data.message },
  )
}

export function verifyAiCodingAcceptanceReadiness(taskId: string) {
  return controlRequest.post<AiCodingAcceptanceVerification>(
    `${ROOT}/${encodeURIComponent(taskId)}/acceptance-verification`,
  )
}

export function getAiCodingCredentialPolicy(projectId: number) {
  return controlRequest.get<AiCodingCredentialPolicy>(
    `${PROJECT_ROOT}/${projectId}/credential-policy`,
  )
}

export function updateAiCodingCredentialPolicy(
  projectId: number,
  data: AiCodingCredentialPolicyUpdateRequest,
) {
  return controlRequest.put<AiCodingCredentialPolicy>(
    `${PROJECT_ROOT}/${projectId}/credential-policy`,
    data,
  )
}
