import { ref } from 'vue'
import { describe, expect, it, vi } from 'vitest'
import type { WorkflowDebugStepResult } from '@/types/workflow'
import { useWorkflowDebugMocking } from './useWorkflowDebugMocking'

function createSetup(
  pinned: Record<string, unknown> = {},
  overrides: Record<string, unknown> = {},
) {
  const pinnedOutputs = ref<Record<string, unknown> | undefined>(pinned)
  const variableOverrides = ref<Record<string, unknown> | undefined>(overrides)
  const onPinNodeOutput = vi.fn()
  const onUnpinNodeOutput = vi.fn()
  const onUpdateVariableOverrides = vi.fn()
  const onClearVariableOverrides = vi.fn()
  const notify = { success: vi.fn(), warning: vi.fn(), info: vi.fn() }

  const mocking = useWorkflowDebugMocking({
    pinnedOutputs,
    variableOverrides,
    onPinNodeOutput,
    onUnpinNodeOutput,
    onUpdateVariableOverrides,
    onClearVariableOverrides,
    notify,
  })

  return {
    pinnedOutputs,
    variableOverrides,
    onPinNodeOutput,
    onUnpinNodeOutput,
    onUpdateVariableOverrides,
    onClearVariableOverrides,
    notify,
    mocking,
  }
}

describe('useWorkflowDebugMocking', () => {
  it('computes pinned/override/activeMock counts and step pin lookup', () => {
    const { mocking, pinnedOutputs } = createSetup({ llm_1: { text: 'ok' } }, { 'var.flag': true })

    expect(mocking.pinnedNodeCount.value).toBe(1)
    expect(mocking.variableOverrideCount.value).toBe(1)
    expect(mocking.activeMockCount.value).toBe(2)
    expect(mocking.isStepPinned('llm_1')).toBe(true)
    expect(mocking.isStepPinned('other')).toBe(false)

    pinnedOutputs.value = { llm_1: 'a', tool_1: 'b' }
    expect(mocking.activeMockCount.value).toBe(3)
  })

  it('parses JSON or falls back to raw string when adding a manual pin', () => {
    const { mocking, onPinNodeOutput, notify } = createSetup()

    mocking.handleAddPin()
    expect(notify.warning).toHaveBeenCalledTimes(1)
    expect(onPinNodeOutput).not.toHaveBeenCalled()

    mocking.pinNodeIdInput.value = ' llm_1 '
    mocking.pinOutputInput.value = '{"priority":1}'
    mocking.handleAddPin()
    expect(onPinNodeOutput).toHaveBeenCalledWith('llm_1', { priority: 1 })
    expect(mocking.pinNodeIdInput.value).toBe('')
    expect(mocking.pinOutputInput.value).toBe('')

    mocking.pinNodeIdInput.value = 'http_1'
    mocking.pinOutputInput.value = 'plain text'
    mocking.handleAddPin()
    expect(onPinNodeOutput).toHaveBeenCalledWith('http_1', 'plain text')
  })

  it('pins only real node outputs and ignores state patches and truncation notices', () => {
    const { mocking, onPinNodeOutput, onUnpinNodeOutput, notify } = createSetup()

    const emptyStep: WorkflowDebugStepResult = { index: 0, nodeId: 'n1', status: 'SUCCESS' }
    mocking.pinStepOutput(emptyStep)
    expect(onPinNodeOutput).not.toHaveBeenCalled()

    const patchStep: WorkflowDebugStepResult = { index: 1, nodeId: 'n2', nodeName: '赋值', status: 'SUCCESS', statePatch: { a: 1 } }
    mocking.pinStepOutput(patchStep)
    mocking.pinStepOutput({ ...patchStep, output: { nodeOutput: '输出较大（16500 字符），请在「变量」里查看 nodeOutput.n2' } })
    expect(onPinNodeOutput).not.toHaveBeenCalled()
    for (const value of [{ a: 1 }, {}, false, 0, '']) {
      mocking.pinStepOutput({ ...patchStep, output: { nodeOutput: value, answer: 'other' } })
      expect(onPinNodeOutput).toHaveBeenLastCalledWith('n2', value)
    }
    expect(notify.success).toHaveBeenCalled()

    mocking.unpinStepOutput('n2')
    expect(onUnpinNodeOutput).toHaveBeenCalledWith('n2')
    expect(notify.info).toHaveBeenCalled()
  })

  it('validates and applies JSON object variable overrides and clears', () => {
    const { mocking, onUpdateVariableOverrides, onClearVariableOverrides, notify } = createSetup()

    mocking.variableOverridesInput.value = '   '
    mocking.handleApplyVariableOverrides()
    expect(onClearVariableOverrides).toHaveBeenCalledTimes(1)

    mocking.variableOverridesInput.value = '[1, 2]'
    mocking.handleApplyVariableOverrides()
    expect(notify.warning).toHaveBeenCalledWith('变量覆盖必须是 JSON 对象，例如 {"params.user":"alice"}')
    expect(onUpdateVariableOverrides).not.toHaveBeenCalled()

    mocking.variableOverridesInput.value = '{invalid'
    mocking.handleApplyVariableOverrides()
    expect(notify.warning).toHaveBeenCalledWith('变量覆盖 JSON 格式无效')

    mocking.variableOverridesInput.value = '{"params.user":"alice","var.flag":true}'
    mocking.handleApplyVariableOverrides()
    expect(onUpdateVariableOverrides).toHaveBeenCalledWith({ 'params.user': 'alice', 'var.flag': true })

    mocking.handleClearVariableOverrides()
    expect(mocking.variableOverridesInput.value).toBe('')
    expect(onClearVariableOverrides).toHaveBeenCalledTimes(2)
  })
})
