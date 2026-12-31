import { controlRequest } from './request'

export interface ResourceGrantUsage {
  definitions: boolean
  direct: boolean
}

interface ProjectResourceGrantMaps {
  models: Record<string, ResourceGrantUsage & { instanceId: string }>
  executors: Record<string, string>
  knowledge: Record<string, ResourceGrantUsage & { baseId: number }>
}

export interface ProjectResourceGrantView extends ProjectResourceGrantMaps {
  projectCode: string
  projectId: number | null
  workspaceId: string | null
  hasYamlBaseline: boolean
  hasDynamicOverride: boolean
}

export interface UpsertProjectResourceGrantsRequest extends ProjectResourceGrantMaps {
  projectId?: number | null
  workspaceId?: string | null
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
