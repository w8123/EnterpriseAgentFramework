import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import StudioInspector from './StudioInspector.vue'

function mountInspector(extraProps: Record<string, unknown> = {}) {
  return mount(StudioInspector, {
    props: {
      panel: 'variables',
      validationLabel: '可发布',
      validationTagType: 'success',
      validationValid: true,
      validationRequestError: '',
      graphLintItems: [],
      runtimeValidationItems: [],
      graphVariables: [
        { name: 'params.orderId', source: '用户输入', nodeId: 'input_1', valueType: 'string' },
      ],
      liveStateSnapshot: {
        nodeOutput: { llm_1: { risk: 'low', score: 0.2 } },
        params: { orderId: 'ORD-100' },
        var: { retryFlag: false },
        env: { region: 'cn' },
        sys: { userId: 'u-1' },
      },
      pinnedOutputs: {},
      variableOverrides: {},
      ...extraProps,
    },
    global: {
      stubs: {
        'el-icon': { template: '<span><slot /></span>' },
        'el-tag': { template: '<span><slot /></span>' },
      },
    },
  })
}

describe('StudioInspector variable live inspector', () => {
  it('shows live snapshot groups and supports inline editing nodeOutput to pin mock', async () => {
    const wrapper = mountInspector()
    expect(wrapper.text()).toContain('nodeOutput.llm_1')
    expect(wrapper.text()).toContain('params.orderId')
    expect(wrapper.text()).toContain('var.retryFlag')
    expect(wrapper.text()).toContain('env.region')

    const editBtn = wrapper.findAll('button').find((b) => b.text() === '编辑 / Mock')!
    await editBtn.trigger('click')
    const textarea = wrapper.get('.live-editor-textarea')
    await textarea.setValue('{"risk":"high","score":0.95}')
    const saveBtn = wrapper.findAll('button').find((b) => b.text() === '保存并生效')!
    await saveBtn.trigger('click')

    expect(wrapper.emitted('pin-node-output')).toEqual([['llm_1', { risk: 'high', score: 0.95 }]])
  })

  it('supports inline variable override edit, reset, and rerun with overrides', async () => {
    const wrapper = mountInspector({
      pinnedOutputs: { llm_1: { risk: 'high' } },
      variableOverrides: { 'params.orderId': 'ORD-999' },
    })

    expect(wrapper.text()).toContain('已启用 2 项 Mock / 覆盖')
    expect(wrapper.text()).toContain('已 Mock')
    expect(wrapper.text()).toContain('已覆盖')

    const editOverrideBtn = wrapper.findAll('button').find((b) => b.text() === '编辑覆盖')!
    await editOverrideBtn.trigger('click')
    await wrapper.get('.live-editor-textarea').setValue('ORD-2026')
    await wrapper.findAll('button').find((b) => b.text() === '保存并生效')!.trigger('click')
    expect(wrapper.emitted('update-variable-override')).toEqual([['params.orderId', 'ORD-2026']])

    const resetBtns = wrapper.findAll('button').filter((b) => b.text() === '重置')
    await resetBtns[0].trigger('click')
    expect(wrapper.emitted('unpin-node-output')).toEqual([['llm_1']])

    const runBtn = wrapper.findAll('button').find((b) => b.text() === '用当前覆盖试跑')!
    await runBtn.trigger('click')
    expect(wrapper.emitted('run-with-overrides')).toHaveLength(1)
  })
})
