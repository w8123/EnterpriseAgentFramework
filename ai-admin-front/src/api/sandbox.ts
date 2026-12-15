import { controlRequest } from './request'
import type {
  SandboxEnvironmentSavePayload,
  SandboxOptions,
  SandboxOverview,
  SandboxPolicyUpdatePayload,
} from '@/types/sandbox'

export function getSandboxOptions(signal?: AbortSignal) {
  return controlRequest.get<SandboxOptions>('/api/sandbox/options', {
    signal,
    errorFeedback: 'local',
  })
}

export function getSandboxOverview(signal?: AbortSignal) {
  return controlRequest.get<SandboxOverview>('/api/sandbox/overview', {
    signal,
    errorFeedback: 'local',
  })
}

export function probeSandboxImage(worker: string, image: string) {
  return controlRequest.post<SandboxOverview>(
    '/api/sandbox/probe-image',
    { worker, image },
    { timeout: 190_000, errorFeedback: 'local' },
  )
}

export function runSandboxCheck() {
  return controlRequest.post<SandboxOverview>(
    '/api/sandbox/check',
    {},
    { errorFeedback: 'local' },
  )
}

export function updateSandboxPolicy(payload: SandboxPolicyUpdatePayload) {
  return controlRequest.put<SandboxOverview>('/api/sandbox/policy', payload, {
    errorFeedback: 'local',
  })
}

export function saveSandboxEnvironment(payload: SandboxEnvironmentSavePayload) {
  return controlRequest.post<SandboxOverview>('/api/sandbox/environments', payload, {
    errorFeedback: 'local',
  })
}

export function deleteSandboxEnvironment(environmentId: string, revision: number) {
  return controlRequest.delete<SandboxOverview>(
    `/api/sandbox/environments/${encodeURIComponent(environmentId)}`,
    {
      params: { revision },
      errorFeedback: 'local',
    },
  )
}
