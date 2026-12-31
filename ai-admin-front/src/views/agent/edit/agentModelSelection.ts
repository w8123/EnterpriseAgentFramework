import { readConfigObject } from './agentPolicy'

export const modelModes = [
  { label: '固定', value: 'FIXED' },
  { label: '限定', value: 'LIMITED' },
  { label: '全部', value: 'ALL' },
] as const

export type ModelMode = typeof modelModes[number]['value']
export interface ModelSelection {
  mode: ModelMode | 'INVALID'
  modelInstanceIds: string[]
}

export function validModelId(id: unknown): id is string {
  return typeof id === 'string' && !!id && id === id.trim() && id.length <= 64
    && !/[\u0000-\u001f\u007f-\u009f]/.test(id)
}

// FIXED is the editor default. Invalid policies must remain visible as invalid.
export function readModelSelection(value?: unknown): ModelSelection {
  if (value === undefined) return { mode: 'FIXED', modelInstanceIds: [] }
  const invalid: ModelSelection = { mode: 'INVALID', modelInstanceIds: [] }
  if (!value || typeof value !== 'object' || Array.isArray(value)) return invalid
  if (Object.keys(value).some(key => key !== 'mode' && key !== 'modelInstanceIds')) return invalid
  const { mode, modelInstanceIds } = value as Record<string, unknown>
  if (mode === 'FIXED' || mode === 'ALL') {
    if (modelInstanceIds !== undefined && (!Array.isArray(modelInstanceIds) || modelInstanceIds.length)) return invalid
    return { mode, modelInstanceIds: [] }
  }
  if (mode !== 'LIMITED' || !Array.isArray(modelInstanceIds)
    || !modelInstanceIds.every(validModelId)
    || new Set(modelInstanceIds).size !== modelInstanceIds.length) return invalid
  return { mode, modelInstanceIds: [...modelInstanceIds] }
}

export function versionModelSelection(configJson?: string | null): ModelSelection {
  try {
    return readModelSelection(readConfigObject(configJson || '{}', '扩展配置').modelSelection)
  } catch {
    return { mode: 'INVALID', modelInstanceIds: [] }
  }
}

export function modelSelectionSummary(selection: ModelSelection) {
  switch (selection.mode) {
    case 'FIXED': return '固定'
    case 'LIMITED': return '限定 ' + selection.modelInstanceIds.length + ' 个'
    case 'ALL': return '全部可用模型'
    default: return '选模配置异常'
  }
}

export function modelSelectionIssue(selection: ModelSelection, defaultId: string, engineProfile: string) {
  if (selection.mode === 'INVALID') return '无法识别原选模配置，请重新选择员工选模范围。'
  if (selection.mode === 'FIXED') return ''
  if (engineProfile) return '已指定主引擎，请将员工选模范围改为固定，或切回默认主引擎。'
  if (selection.mode === 'LIMITED') {
    if (selection.modelInstanceIds.length < 2) return '限定至少选择两个模型。只用一个请选择「固定」。'
    if (!selection.modelInstanceIds.includes(defaultId)) return '请从可选模型中选择默认模型。'
  }
  return ''
}
