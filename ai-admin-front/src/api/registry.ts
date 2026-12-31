import { controlRequest } from './request'
import type {
  CapabilityDiffReviewItem,
  CapabilityChangePage,
  ProjectInstance,
  RegistryEnrollmentRequest,
  RegistryEnrollmentToken,
} from '@/types/registry'
export function issueRegistryEnrollment(request: RegistryEnrollmentRequest) {
  return controlRequest.post<RegistryEnrollmentToken>('/api/platform/registry-enrollments', request, { errorFeedback: 'local' })
}

export function listRegistryProjectInstances(projectCode: string, onlineOnly = false) {
  return controlRequest.get<ProjectInstance[]>(`/api/registry/projects/${encodeURIComponent(projectCode)}/instances`,
    onlineOnly ? { params: { onlineOnly: true }, errorFeedback: 'local' } : undefined)
}

export function updateRegistryProjectInstanceStatus(projectCode: string, data: { instanceId: string; status: ProjectInstance['status'] }) {
  return controlRequest.post<ProjectInstance>(`/api/registry/projects/${projectCode}/instances/status`, data)
}

export function purgeRegistryProjectOfflineInstances(projectCode: string, minIdleMinutes = 0) {
  return controlRequest.post<{ removed: number }>(
    `/api/registry/projects/${projectCode}/instances/purge-offline`,
    { minIdleMinutes },
  )
}

export function listCapabilityChanges(projectCode: string, params: {
  state: 'PENDING' | 'PROCESSED'; keyword?: string; qualifiedName?: string; includePending?: boolean; current: number; size: number
}) {
  return controlRequest.get<CapabilityChangePage>(
    `/api/capability-review/projects/${encodeURIComponent(projectCode)}/changes`, { params, errorFeedback: 'local' },
  )
}

export function reviewCapabilityDiffItem(projectCode: string, diffItemId: number, data: { action: 'APPLY' | 'IGNORE'; note?: string }) {
  return controlRequest.post<CapabilityDiffReviewItem>(
    `/api/capability-review/projects/${encodeURIComponent(projectCode)}/diff-items/${diffItemId}/review`,
    data,
    { errorFeedback: 'local' },
  )
}

export function rollbackCapabilityDiffItem(projectCode: string, diffItemId: number, data: { note?: string } = {}) {
  return controlRequest.post<CapabilityDiffReviewItem>(
    `/api/capability-review/projects/${projectCode}/diff-items/${diffItemId}/rollback`,
    { action: 'ROLLBACK', ...data },
  )
}
