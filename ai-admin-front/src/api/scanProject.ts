import { controlRequest } from './request'
import type { AxiosRequestConfig } from 'axios'
import type {
  ScanProject,
  AiOnboardingManifest,
  AiCodingAccessResponse,
  AiCodingAccessUpdateRequest,
  ScanProjectBlockers,
  ScanProjectOperation,
  ScanProjectRegistryCredentialSaveRequest,
  SdkAccessCheckResponse,
  SdkCapabilityScanResult,
  ScanProjectScanResult,
  ScanProjectUpsertRequest,
} from '@/types/scanProject'

export interface ScanProjectListQuery {
  keyword?: string
  projectKind?: ScanProject['projectKind'] | ''
  status?: ScanProject['status'] | ''
  sdkRegistrationStatus?: NonNullable<ScanProject['sdkRegistrationStatus']> | ''
}

export function getScanProjects(query: ScanProjectListQuery = {}, config?: AxiosRequestConfig) {
  const keyword = query.keyword?.trim()
  return controlRequest.get<ScanProject[]>('/api/scan-projects', {
    ...config,
    params: {
      keyword: keyword || undefined,
      projectKind: query.projectKind || undefined,
      status: query.status || undefined,
      sdkRegistrationStatus: query.sdkRegistrationStatus || undefined,
    },
  })
}

export function getScanProjectDetail(id: number, config?: AxiosRequestConfig) {
  return controlRequest.get<ScanProject>(`/api/scan-projects/${id}`, config)
}

/** 删除核对源资产和引用；重扫仅核对受保护的引用。 */
export function getScanProjectOperationBlockers(id: number, operation: ScanProjectOperation) {
  return controlRequest.get<ScanProjectBlockers>(`/api/scan-projects/${id}/operation-blockers`, { params: { operation } })
}

export function createScanProject(data: ScanProjectUpsertRequest) {
  return controlRequest.post<ScanProject>('/api/scan-projects', data)
}

export function updateScanProject(id: number, data: ScanProjectUpsertRequest) {
  return controlRequest.put<ScanProject>(`/api/scan-projects/${id}`, data)
}

export function updateScanProjectRegistryCredential(id: number, data: ScanProjectRegistryCredentialSaveRequest) {
  return controlRequest.patch<ScanProject>(`/api/scan-projects/${id}/registry-credential`, data)
}

export function runSdkAccessCheck(id: number) {
  return controlRequest.post<SdkAccessCheckResponse>(`/api/scan-projects/${id}/sdk-access-check`, {}, { errorFeedback: 'local' })
}

export function getAiOnboardingManifest(id: number, language?: 'csharp' | 'python' | 'node' | 'go' | 'php') {
  return controlRequest.get<AiOnboardingManifest>(`/api/ai-assist/projects/${id}/onboarding-manifest`, {
    params: language ? { language } : undefined,
  })
}

export function getSdkArtifactManifest() {
  return controlRequest.get<{
    sdkArtifacts: NonNullable<AiOnboardingManifest['sdkArtifacts']>
    skillPackageUrl: string
  }>('/api/ai-assist/artifacts/manifest', { errorFeedback: 'local' })
}

export function provisionProjectAgent(id: number, requestedBy: string) {
  return controlRequest.post<Record<string, unknown>>(
    `/api/ai-assist/projects/${id}/agents/provision`,
    { requestedBy },
  )
}

export function updateAiCodingAccess(id: number, data: AiCodingAccessUpdateRequest) {
  return controlRequest.patch<AiCodingAccessResponse>(`/api/ai-assist/projects/${id}/ai-coding-access`, data)
}

export function deleteScanProject(id: number) {
  return controlRequest.delete(`/api/scan-projects/${id}`)
}

export function triggerRescan(id: number) {
  return controlRequest.post<ScanProjectScanResult>(`/api/scan-projects/${id}/rescan`)
}

export function triggerSdkCapabilityScan(projectId: number) {
  // Keep this full-inventory request outside the SDK 120s / callback 125s / proxy 135s leases.
  return controlRequest.post<SdkCapabilityScanResult>(`/api/scan-projects/${projectId}/sdk-sync/scan`, undefined, { timeout: 150000 })
}
