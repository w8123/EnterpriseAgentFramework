import { controlRequest } from './request'
import type {
  AgentSkillAccessCapabilities,
  AgentSkillAgentBinding,
  AgentSkillBundleDiscovery,
  AgentSkillCaptureDraft,
  AgentSkillCaptureSource,
  AgentSkillDetail,
  AgentSkillDownloadLink,
  AgentSkillFilePreview,
  AgentSkillImportResult,
  AgentSkillReview,
  AgentSkillSummary,
  AgentSkillVersion,
} from '@/types/skill'

export function listAgentSkills(params?: { search?: string; status?: string }) {
  return controlRequest.get<AgentSkillSummary[]>('/api/skills', { params })
}

export function getAgentSkillAccess() {
  return controlRequest.get<AgentSkillAccessCapabilities>('/api/skills/access')
}

export function discoverAgentSkillBundle(file: File) {
  const form = new FormData()
  form.append('file', file)
  return controlRequest.post<AgentSkillBundleDiscovery>('/api/skills/discoveries', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 120000,
  })
}

export function listBindableAgentSkillVersions(params?: { search?: string; agentProjectCode?: string }) {
  return controlRequest.get<Array<{ skill: AgentSkillSummary; version: AgentSkillVersion }>>(
    '/api/skills/bindable-versions',
    { params },
  )
}

export function getAgentSkill(skillId: number) {
  return controlRequest.get<AgentSkillDetail>(`/api/skills/${skillId}`)
}

export function updateAgentSkillMetadata(
  skillId: number,
  body: { displayName: string; description: string },
) {
  return controlRequest.patch<AgentSkillSummary>(`/api/skills/${skillId}`, body)
}

export function authorAgentSkill(body: {
  publisher?: string
  name: string
  displayName: string
  description?: string
  visibility: string
  projectCode?: string
  version?: string
  skillMd: string
  publishImmediately?: boolean
}) {
  return controlRequest.post<AgentSkillImportResult>('/api/skills/author', body, { timeout: 60000 })
}

export function editAgentSkillVersionFile(
  skillId: number,
  versionId: number,
  body: {
    path: string
    content: string
    version?: string
    releaseNote?: string
    publishImmediately?: boolean
  },
) {
  return controlRequest.post<AgentSkillImportResult>(
    `/api/skills/${skillId}/versions/${versionId}/edit`,
    body,
    { timeout: 60000 },
  )
}

export function approveAndPublishAgentSkill(
  skillId: number,
  versionId: number,
  body?: { comment?: string; setDefault?: boolean },
) {
  return controlRequest.post<AgentSkillVersion>(
    `/api/skills/${skillId}/versions/${versionId}/approve-and-publish`,
    body || {},
  )
}

export function listAgentSkillAgentBindings(skillId: number) {
  return controlRequest.get<AgentSkillAgentBinding[]>(`/api/skills/${skillId}/agent-bindings`, {
    errorFeedback: 'local',
  })
}

export function createAgentSkillDownloadLink(
  skillId: number,
  versionId: number,
  body?: { ttlSeconds?: number },
) {
  return controlRequest.post<AgentSkillDownloadLink>(
    `/api/skills/${skillId}/versions/${versionId}/download-links`,
    body || {},
  )
}

export function buildPublicSkillDownloadUrl(
  skill: Pick<AgentSkillSummary, 'publisher' | 'name'>,
  version?: string | null,
  origin?: string,
) {
  const base = (origin ?? (typeof window !== 'undefined' ? window.location.origin : '')).replace(/\/+$/, '')
  const publisher = encodeURIComponent(skill.publisher)
  const name = encodeURIComponent(skill.name)
  if (version?.trim()) {
    return `${base}/api/skills/public/${publisher}/${name}/versions/${encodeURIComponent(version.trim())}.zip`
  }
  return `${base}/api/skills/public/${publisher}/${name}/latest.zip`
}

export function getAgentSkillReviews(skillId: number, versionId: number) {
  return controlRequest.get<AgentSkillReview[]>(
    `/api/skills/${skillId}/versions/${versionId}/reviews`,
  )
}

export function getAgentSkillFilePreview(skillId: number, versionId: number, path: string) {
  return controlRequest.get<AgentSkillFilePreview>(
    `/api/skills/${skillId}/versions/${versionId}/files`,
    { params: { path } },
  )
}

export function importAgentSkill(
  file: File,
  metadata: {
    publisher?: string
    version?: string
    displayName?: string
    visibility?: string
    projectCode?: string
    sourceRoot?: string
  },
) {
  const form = new FormData()
  form.append('file', file)
  Object.entries(metadata).forEach(([key, value]) => {
    if (value?.trim()) form.append(key, value.trim())
  })
  return controlRequest.post<AgentSkillImportResult>('/api/skills/imports', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 120000,
  })
}

export function reviewAgentSkill(
  skillId: number,
  versionId: number,
  body: { decision: 'APPROVE' | 'REJECT'; comment?: string },
) {
  return controlRequest.post<AgentSkillVersion>(
    `/api/skills/${skillId}/versions/${versionId}/reviews`,
    body,
  )
}

export function publishAgentSkill(skillId: number, versionId: number) {
  return controlRequest.post<AgentSkillVersion>(
    `/api/skills/${skillId}/versions/${versionId}/publish`,
  )
}

export function setDefaultAgentSkillVersion(skillId: number, versionId: number) {
  return controlRequest.post<AgentSkillVersion>(
    `/api/skills/${skillId}/versions/${versionId}/default`,
  )
}

export function deprecateAgentSkill(skillId: number, versionId: number) {
  return controlRequest.post<AgentSkillVersion>(
    `/api/skills/${skillId}/versions/${versionId}/deprecate`,
  )
}

export function revokeAgentSkill(skillId: number, versionId: number) {
  return controlRequest.post<AgentSkillVersion>(
    `/api/skills/${skillId}/versions/${versionId}/revoke`,
  )
}

export function downloadAgentSkillPackage(skillId: number, versionId: number) {
  return controlRequest.get<Blob>(`/api/skills/${skillId}/versions/${versionId}/package`, {
    responseType: 'blob',
  })
}

export function previewAgentSkillCapture(body: {
  source: AgentSkillCaptureSource
  callLogIds?: number[]
  traceId?: string
  goal?: string
}) {
  return controlRequest.post<AgentSkillCaptureDraft>('/api/skills/captures/preview', body, { timeout: 60000 })
}

export function createAgentSkillCapture(body: {
  projectCode: string
  displayName?: string
  skillMd: string
  visibility?: string
  version?: string
  sourceRef?: string
}) {
  return controlRequest.post<AgentSkillImportResult>('/api/skills/captures', body, { timeout: 60000 })
}
