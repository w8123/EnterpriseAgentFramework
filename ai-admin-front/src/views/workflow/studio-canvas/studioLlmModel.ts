import type { ModelInstance } from '@/types/model'
import type { CanvasNode } from '@/types/studio'

export interface StudioLlmModelContext {
  defaultModelInstanceId?: string | null
  modelOptions?: readonly (Pick<ModelInstance, 'id' | 'provider'> & Partial<Pick<ModelInstance, 'name' | 'modelName'>>)[]
}

export function resolveStudioLlmProvider(
  data: CanvasNode['data'] | null | undefined,
  context: StudioLlmModelContext,
): string {
  if (data?.kind !== 'llm') return ''
  const modelInstanceId = data.llmConfig?.modelInstanceId || context.defaultModelInstanceId
  if (!modelInstanceId) return ''
  return context.modelOptions?.find((item) => item.id === modelInstanceId)?.provider?.trim() || ''
}

export function resolveStudioLlmDisplayName(
  data: CanvasNode['data'] | null | undefined,
  context: StudioLlmModelContext,
): string {
  const modelInstanceId = data?.llmConfig?.modelInstanceId || context.defaultModelInstanceId
  if (!modelInstanceId) return '未选择'
  const matched = context.modelOptions?.find((item) => item.id === modelInstanceId)
  return matched?.name?.trim() || matched?.modelName?.trim() || modelInstanceId
}
