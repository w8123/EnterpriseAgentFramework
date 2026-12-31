import type { ModelReferences } from '@/types/model'
import { ElMessageBox } from 'element-plus'
import type { ModelInstance } from '@/types/model'

export async function confirmModelDisable(instance: ModelInstance) {
  const summary = modelReferenceLabel(instance.references)
  const notice = modelReferenceNotice(instance.references)
  try {
    await ElMessageBox.confirm(
      `停用「${instance.name}」后，依赖该模型的调用可能失败。当前可见引用为 ${summary}。${notice}`,
      '确认停用模型',
      { type: 'warning', confirmButtonText: '确认停用', cancelButtonText: '取消' },
    )
    return true
  } catch {
    return false
  }
}

export function modelReferenceLabel(refs?: ModelReferences) {
  if (!refs) return '引用暂不可用'
  const parts: string[] = []
  if (refs.agents) parts.push(`${refs.agents.length} 个 Agent`)
  if (refs.workflows) parts.push(`${refs.workflows.length} 个工作流`)
  if (!parts.length) return '无引用查看权限'
  if (refs.incomplete) return '引用未完全核实'
  return parts.join(' · ')
}

export function modelReferenceNotice(refs?: ModelReferences) {
  if (!refs) return '暂时无法获取引用，请稍后刷新。'
  const notes = []
  if (!refs.agents) notes.push('无权查看 Agent 引用。')
  if (!refs.workflows) notes.push('无权查看工作流引用。')
  if (refs.incomplete) notes.push('部分配置未能读取，引用可能不完整。')
  return notes.join('')
}

export const referenceScope = '仅统计有权查看的直接引用，包含当前配置、草稿和仍在使用的发布版本，同一对象只计一次。'
