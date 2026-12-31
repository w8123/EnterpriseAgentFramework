import { controlRequest } from './request'
import type {
  PromptTemplateSummary,
  PromptVersionDiffView,
  PromptVersionView,
  PublishPromptPayload,
  RenderedPromptView,
  RenderPromptPayload,
} from '@/types/prompt'

const independentPrompts = '/api/prompts/resources/templates'

export function listIndependentPromptTemplates() {
  return controlRequest.get<PromptTemplateSummary[]>(independentPrompts)
}

const resourcePath = (id: number) => independentPrompts + '/' + id

function requireTemplateId(id: number) {
  if (!Number.isSafeInteger(id) || id <= 0) throw new Error('缺少有效的提示词模板 ID')
}

export function publishIndependentPrompt(payload: Omit<PublishPromptPayload, 'projectCode' | 'projectId'>, templateId?: number) {
  if (templateId !== undefined) requireTemplateId(templateId)
  return controlRequest.post<PromptVersionView>(
    templateId === undefined ? independentPrompts : resourcePath(templateId) + '/versions', payload,
  )
}

export function listPromptTemplates(projectCode: string) {
  return controlRequest.get<PromptTemplateSummary[]>('/api/prompts', {
    params: { projectCode },
  })
}

export function listPromptVersions(projectCode: string, promptKey: string | number) {
  if (typeof promptKey === 'number') {
    requireTemplateId(promptKey)
    return controlRequest.get<PromptVersionView[]>(resourcePath(promptKey) + '/versions')
  }
  return controlRequest.get<PromptVersionView[]>(
    `/api/prompts/${encodeURIComponent(promptKey)}/versions`,
    { params: { projectCode } },
  )
}

export function diffPromptVersions(
  projectCode: string,
  promptKey: string | number,
  fromVersion: number,
  toVersion: number,
) {
  if (typeof promptKey === 'number') {
    requireTemplateId(promptKey)
    return controlRequest.get<PromptVersionDiffView>(resourcePath(promptKey) + '/diff', { params: { fromVersion, toVersion } })
  }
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
  promptKey: string | number,
  label: string,
  version: number,
) {
  if (typeof promptKey === 'number') {
    requireTemplateId(promptKey)
    return controlRequest.put<PromptTemplateSummary>(resourcePath(promptKey) + '/labels/' + encodeURIComponent(label), { version })
  }
  return controlRequest.put<PromptTemplateSummary>(
    `/api/prompts/${encodeURIComponent(promptKey)}/labels/${encodeURIComponent(label)}`,
    { projectCode, version },
  )
}

export function renderPromptPreview(promptKey: string | number, payload: RenderPromptPayload) {
  if (typeof promptKey === 'number') {
    requireTemplateId(promptKey)
    const { projectCode, ...body } = payload
    return controlRequest.post<RenderedPromptView>(resourcePath(promptKey) + '/render', body)
  }
  return controlRequest.post<RenderedPromptView>(
    `/api/prompts/${encodeURIComponent(promptKey)}/render`,
    payload,
  )
}
