import type { CanvasNodeData } from '@/types/studio'
import type { BusinessMethodInfo } from '@/types/businessMethod'

type SopRequirement = NonNullable<CanvasNodeData['sopRequirement']>

export const requirementNames = { RECOMMENDED: '建议执行', REQUIRED: '必须执行', FIXED: '固定执行' }

export function readSopRequirement(value: unknown): { sopRequirement?: SopRequirement } {
  if (value === undefined) return {}
  if (value === 'RECOMMENDED' || value === 'REQUIRED' || value === 'FIXED') return { sopRequirement: value }
  throw new Error('智能执行约束无效，请检查节点的 sopRequirement')
}

// Mirrors GraphSpecSop. Runtime rechecks method pins, side effects and dependencies.
function structurallyFixed(data: CanvasNodeData) {
  switch (data.kind) {
    case 'template':
    case 'parameter':
    case 'aggregate':
    case 'listOperator':
      return false
    case 'knowledge':
      return data.knowledgeConfig?.evidencePolicy !== 'OPTIONAL'
    case 'llm':
      return !!(data.llmConfig?.agentTools?.length || data.llmConfig?.modelOperation || data.llmConfig?.publicUserOutput)
    case 'tool': {
      const tool = data.toolConfig
      const effect = String(tool?.runtimeConfigExtras?.sideEffect ?? '').trim().toUpperCase()
      return !!(tool?.businessBinding || tool?.httpApiAssetId || tool?.assetReference?.assetType === 'HTTP_API'
        || /^(http-api|internal-read):/.test(tool?.qualifiedName || tool?.ref || '')
        || (effect && !['READ', 'READ_ONLY'].includes(effect)))
    }
    default: return true
  }
}

export function graphSopRequirement(data: CanvasNodeData) {
  if (!data.sopRequirement) return {}
  return readSopRequirement(structurallyFixed(data) ? 'FIXED' : data.sopRequirement)
}

export function sopLockReason(data: CanvasNodeData, tools: BusinessMethodInfo[], loading = false) {
  if (structurallyFixed(data)) return '此类节点始终按流程图固定执行。'
  if (data.kind !== 'tool') return ''
  if (loading) return '正在核对业务方法的只读权限。'
  const tool = data.toolConfig
  const ref = tool?.assetReference
  const methods = tools.filter(method =>
    method.qualifiedName === (tool?.qualifiedName || tool?.ref)
    && (!tool?.projectCode || method.projectCode === tool.projectCode)
    && (!ref?.assetId || method.assetId === ref.assetId)
    && (!ref?.acceptedRevisionId || method.acceptedRevisionId === ref.acceptedRevisionId))
  const method = methods.length === 1 ? methods[0] : undefined
  if (!method || !method.enabled || method.status !== 'ACCEPTED' || method.sourceAvailability !== 'READY')
    return '无法核实业务方法的只读权限，暂不可调整。请核对绑定及当前项目。'
  return ['READ', 'READ_ONLY'].includes(method.sideEffect) ? '' : '仅明确只读的业务方法可调整，写入始终固定执行。'
}
