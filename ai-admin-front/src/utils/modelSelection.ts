import type { ModelInstance, ModelType } from '@/types/model'

const MODEL_TYPE_LABELS: Record<ModelType, string> = {
  LLM: 'LLM',
  EMBEDDING: 'Embedding',
  RERANKER: 'Reranker',
  OCR: '文字识别', TTS: '语音合成', ASR: '语音识别',
}

export function modelTypeDisplayLabel(modelType: ModelType): string {
  return MODEL_TYPE_LABELS[modelType]
}

export function normalizeActiveModelInstances(
  payload: unknown,
  modelType?: ModelType,
): ModelInstance[] {
  if (!Array.isArray(payload)) return []
  return (payload as ModelInstance[]).filter((item) => (
    item?.status === 'ACTIVE'
    && item.capabilityMode !== 'DECISION'
    && (!modelType || item.modelType === modelType)
  ))
}

export function isSupportedModelType(value: unknown): value is ModelType {
  return typeof value === 'string' && Object.prototype.hasOwnProperty.call(MODEL_TYPE_LABELS, value)
}
