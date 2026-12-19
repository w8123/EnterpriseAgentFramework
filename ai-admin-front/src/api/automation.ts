import { controlRequest } from './request'
import type {
  AutomationDetail,
  AutomationPreview,
  AutomationOccurrence,
  AutomationReadiness,
  AutomationStatus,
  AutomationSummary,
  AutomationUpsertCommand,
} from '@/types/automation'

export function listAutomations(params?: {
  tenantId?: string
  projectCode?: string
  status?: AutomationStatus | ''
  keyword?: string
  limit?: number
}) {
  return controlRequest.get<AutomationSummary[]>('/api/automations', { params })
}

export function getAutomationReadiness() {
  return controlRequest.get<AutomationReadiness>('/api/automations/readiness')
}

export function getAutomation(automationKey: string) {
  return controlRequest.get<AutomationDetail>(`/api/automations/${encodeURIComponent(automationKey)}`)
}

export function createAutomation(data: AutomationUpsertCommand) {
  return controlRequest.post<AutomationDetail>('/api/automations', data)
}

export function updateAutomation(automationKey: string, data: AutomationUpsertCommand) {
  return controlRequest.put<AutomationDetail>(`/api/automations/${encodeURIComponent(automationKey)}`, data)
}

export function pauseAutomation(automationKey: string, expectedRevision: number) {
  return controlRequest.post<AutomationDetail>(`/api/automations/${encodeURIComponent(automationKey)}:pause`, {
    expectedRevision,
  })
}

export function resumeAutomation(automationKey: string, expectedRevision: number) {
  return controlRequest.post<AutomationDetail>(`/api/automations/${encodeURIComponent(automationKey)}:resume`, {
    expectedRevision,
  })
}

export function rotateAutomationWebhookSecret(automationKey: string, expectedRevision: number) {
  return controlRequest.post<AutomationDetail>(
    `/api/automations/${encodeURIComponent(automationKey)}:rotate-webhook-secret`,
    { expectedRevision },
  )
}

export function archiveAutomation(automationKey: string, expectedRevision: number) {
  return controlRequest.delete<AutomationDetail>(`/api/automations/${encodeURIComponent(automationKey)}`, {
    params: { expectedRevision },
  })
}

export function runAutomationNow(automationKey: string, expectedRevision: number, requestId: string) {
  return controlRequest.post<AutomationOccurrence>(`/api/automations/${encodeURIComponent(automationKey)}:run`, {
    expectedRevision,
    requestId,
  })
}

export function listAutomationOccurrences(automationKey: string, params?: { status?: string; limit?: number }) {
  return controlRequest.get<AutomationOccurrence[]>(
    `/api/automations/${encodeURIComponent(automationKey)}/occurrences`,
    { params },
  )
}

export function retryAutomationOccurrence(automationKey: string, occurrenceId: number) {
  return controlRequest.post<AutomationOccurrence>(
    `/api/automations/${encodeURIComponent(automationKey)}/occurrences/${occurrenceId}:retry`,
  )
}

export function cancelAutomationOccurrence(automationKey: string, occurrenceId: number, reason?: string) {
  return controlRequest.post<AutomationOccurrence>(
    `/api/automations/${encodeURIComponent(automationKey)}/occurrences/${occurrenceId}:cancel`,
    { reason },
  )
}

interface AutomationPage<T> {
  items: T[]
  total: number
  page: number
  size: number
}

export function automationPage(params: {
  projectCode?: string
  status?: AutomationStatus | ''
  keyword?: string
  attention: boolean
  targetType?: string
  targetId?: string
  page: number
  size: number
}) {
  return controlRequest.get<AutomationPage<AutomationSummary>>('/api/automations/page', { params })
}

export function occurrencePage(key: string, params: { status?: string; page: number; size: number }) {
  return controlRequest.get<AutomationPage<AutomationOccurrence>>(
    `/api/automations/${encodeURIComponent(key)}/occurrences/page`,
    { params },
  )
}

export function previewAutomation(
  data: Pick<AutomationUpsertCommand, 'target' | 'projectCode' | 'projectId' | 'schedule'>,
) {
  return controlRequest.post<AutomationPreview>('/api/automations/preview', data)
}

export function reviewOccurrence(key: string, id: number, note: string) {
  return controlRequest.post<AutomationOccurrence>(
    `/api/automations/${encodeURIComponent(key)}/occurrences/${id}:review`,
    { note },
  )
}
