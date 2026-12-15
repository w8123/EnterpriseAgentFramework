import { controlRequest } from './request'
import type {
  PromptTemplateSummary,
  PromptVersionDiffView,
  PromptVersionView,
  PublishPromptPayload,
  RenderedPromptView,
  RenderPromptPayload,
} from '@/types/prompt'

export function listPromptTemplates(projectCode: string) {
  return controlRequest.get<PromptTemplateSummary[]>('/api/prompts', {
    params: { projectCode },
  })
}

export function listPromptVersions(projectCode: string, promptKey: string) {
  return controlRequest.get<PromptVersionView[]>(
    `/api/prompts/${encodeURIComponent(promptKey)}/versions`,
    { params: { projectCode } },
  )
}

export function diffPromptVersions(
  projectCode: string,
  promptKey: string,
  fromVersion: number,
  toVersion: number,
) {
  return controlRequest.get<PromptVersionDiffView>(
    `/api/prompts/${encodeURIComponent(promptKey)}/diff`,
    { params: { projectCode, fromVersion, toVersion } },
  )
}

export function publishPromptVersion(payload: PublishPromptPayload) {
  return controlRequest.post<PromptVersionView>('/api/prompts', payload)
}

export function assignPromptLabel(
  projectCode: string,
  promptKey: string,
  label: string,
  version: number,
) {
  return controlRequest.put<PromptTemplateSummary>(
    `/api/prompts/${encodeURIComponent(promptKey)}/labels/${encodeURIComponent(label)}`,
    { projectCode, version },
  )
}

export function renderPromptPreview(promptKey: string, payload: RenderPromptPayload) {
  return controlRequest.post<RenderedPromptView>(
    `/api/prompts/${encodeURIComponent(promptKey)}/render`,
    payload,
  )
}
