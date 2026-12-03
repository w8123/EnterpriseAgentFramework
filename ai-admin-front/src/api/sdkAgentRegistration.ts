import { controlRequest } from './request'

export interface SdkAgentRegistrationAttempt {
  code: string
  revision: number
  diagnostic: string
  modelAlias?: string
  currentModelStatus?: string
  attemptedAt: string
}

export function getPendingAgentRegistrations(projectId: number, projectCode: string) {
  return controlRequest.get<{ projectId: number; projectCode: string; items: SdkAgentRegistrationAttempt[] }>(
    '/api/agents/sdk-registration-attempts', { params: { projectId, projectCode }, errorFeedback: 'local' })
}
