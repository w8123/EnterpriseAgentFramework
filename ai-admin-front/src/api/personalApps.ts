import { controlRequest } from './request'
import type { ApplicationKind } from '@/auth/independentResources'

export interface PersonalApp {
  kind: ApplicationKind
  id: string
  name: string
  description?: string | null
}

export function listPersonalApps() {
  return controlRequest.get<PersonalApp[]>('/api/me/apps', { errorFeedback: 'local' })
}

export function runPersonalApp(app: PersonalApp, payload: { message: string } | { input: Record<string, unknown> }) {
  return executeApplication(app.kind, app.id, payload)
}

function executeApplication(kind: ApplicationKind, id: string, payload: { message: string } | { input: Record<string, unknown> }) {
  return controlRequest.post<{ output: string }>('/api/me/apps/' + kind + '/' + encodeURIComponent(id) + '/run',
    payload, { timeout: 300000, errorFeedback: 'local' })
}
