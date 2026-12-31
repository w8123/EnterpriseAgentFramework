import { computed, ref, type Ref } from 'vue'
import { ElMessage } from 'element-plus'
import type { WorkflowDebugStepResult } from '@/types/workflow'
import { debugNodeOutput } from './workflowStudioTrace'

export interface UseWorkflowDebugMockingOptions {
  pinnedOutputs: Ref<Record<string, unknown> | undefined>
  variableOverrides: Ref<Record<string, unknown> | undefined>
  onPinNodeOutput: (nodeId: string, output: unknown) => void
  onUnpinNodeOutput: (nodeId: string) => void
  onUpdateVariableOverrides: (overrides: Record<string, unknown>) => void
  onClearVariableOverrides: () => void
  notify?: {
    success: (message: string) => unknown
    warning: (message: string) => unknown
    info: (message: string) => unknown
  }
}

export function useWorkflowDebugMocking({
  pinnedOutputs,
  variableOverrides,
  onPinNodeOutput,
  onUnpinNodeOutput,
  onUpdateVariableOverrides,
  onClearVariableOverrides,
  notify = ElMessage,
}: UseWorkflowDebugMockingOptions) {
  const pinNodeIdInput = ref('')
  const pinOutputInput = ref('')
  const pinnedNodeCount = computed(() => Object.keys(pinnedOutputs.value || {}).length)
  const variableOverridesInput = ref('')
  const variableOverrideCount = computed(() => Object.keys(variableOverrides.value || {}).length)
  const activeMockCount = computed(() => pinnedNodeCount.value + variableOverrideCount.value)

  function handleApplyVariableOverrides() {
    const raw = variableOverridesInput.value.trim()
    if (!raw) {
      onClearVariableOverrides()
      notify.success('已清空变量覆盖')
      return
    }
    try {
      const parsed = JSON.parse(raw)
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
        notify.warning('变量覆盖必须是 JSON 对象，例如 {"params.user":"alice"}')
        return
      }
      onUpdateVariableOverrides(parsed as Record<string, unknown>)
      notify.success(`已应用 ${Object.keys(parsed).length} 项变量覆盖`)
    } catch {
      notify.warning('变量覆盖 JSON 格式无效')
    }
  }

  function handleClearVariableOverrides() {
    variableOverridesInput.value = ''
    onClearVariableOverrides()
    notify.success('已清空变量覆盖')
  }

  function handleAddPin() {
    const id = pinNodeIdInput.value.trim()
    if (!id) {
      notify.warning('请填写要固定输出的节点 ID')
      return
    }
    const raw = pinOutputInput.value.trim()
    let parsed: unknown = raw
    if (raw) {
      try {
        parsed = JSON.parse(raw)
      } catch {
        parsed = raw
      }
    }
    onPinNodeOutput(id, parsed)
    pinNodeIdInput.value = ''
    pinOutputInput.value = ''
    notify.success(`已固定节点 ${id} 的调试输出`)
  }

  function isStepPinned(nodeId: string) {
    return Boolean(nodeId && Object.prototype.hasOwnProperty.call(pinnedOutputs.value || {}, nodeId))
  }

  function pinStepOutput(step: WorkflowDebugStepResult) {
    const payload = debugNodeOutput(step)
    if (payload === undefined) return
    onPinNodeOutput(step.nodeId, payload)
    notify.success(`已固定节点「${step.nodeName || step.nodeId}」的输出作为 Mock`)
  }

  function unpinStepOutput(nodeId: string) {
    onUnpinNodeOutput(nodeId)
    notify.info(`已取消节点 ${nodeId} 的 Mock 固定`)
  }

  return {
    pinNodeIdInput,
    pinOutputInput,
    pinnedNodeCount,
    variableOverridesInput,
    variableOverrideCount,
    activeMockCount,
    handleApplyVariableOverrides,
    handleClearVariableOverrides,
    handleAddPin,
    isStepPinned,
    pinStepOutput,
    unpinStepOutput,
  }
}
