import { controlRequest } from './request'

export interface ProjectResourceGrantView {
  projectCode: string
  projectId: number | null
  workspaceId: string | null
  models: Record<string, string>
  executors: Record<string, string>
  knowledge: Record<string, number>
  hasYamlBaseline: boolean
  hasDynamicOverride: boolean
}

export interface UpsertProjectResourceGrantsRequest {
  projectId?: number | null
  workspaceId?: string | null
  models: Record<string, string>
  executors: Record<string, string>
  knowledge: Record<string, number>
}

export interface DeleteProjectResourceGrantsResponse {
  projectCode: string
  deleted: boolean
  hasYamlBaseline: boolean
}

export function getProjectResourceGrants(projectCode: string) {
  return controlRequest.get<ProjectResourceGrantView>(
    `/api/platform/project-resource-grants/${encodeURIComponent(projectCode)}`,
    { errorFeedback: 'local' },
  )
}

export function saveProjectResourceGrants(
  projectCode: string,
  data: UpsertProjectResourceGrantsRequest,
) {
  return controlRequest.put<ProjectResourceGrantView>(
    `/api/platform/project-resource-grants/${encodeURIComponent(projectCode)}`,
    data,
    { errorFeedback: 'local' },
  )
}

export function deleteProjectResourceGrants(projectCode: string) {
  return controlRequest.delete<DeleteProjectResourceGrantsResponse>(
    `/api/platform/project-resource-grants/${encodeURIComponent(projectCode)}`,
    { errorFeedback: 'local' },
  )
}
