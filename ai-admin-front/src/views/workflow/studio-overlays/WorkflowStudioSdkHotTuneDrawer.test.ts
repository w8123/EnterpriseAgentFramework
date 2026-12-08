import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import WorkflowStudioSdkHotTuneDrawer from './WorkflowStudioSdkHotTuneDrawer.vue'

const mocks = vi.hoisted(() => ({
  applyOverrides: vi.fn(),
}))

vi.mock('@/api/workflow', () => ({
  applySdkWorkflowParamOverrides: mocks.applyOverrides,
}))

const AppDrawerStub = {
  props: ['modelValue', 'title', 'description'],
  emits: ['update:modelValue'],
  template: '<div v-if="modelValue" class="drawer-stub"><slot /><slot name="footer" /></div>',
}

describe('WorkflowStudioSdkHotTuneDrawer', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    mocks.applyOverrides.mockResolvedValue({ data: {} })
  })

  it('lists only whitelisted tunable nodes and submits diff overrides to backend', async () => {
    const graphSpecJson = JSON.stringify({
      schemaVersion: 2,
      entryNodeId: 'fetch',
      exitNodeIds: ['reply'],
      nodes: [
        { id: 'fetch', type: 'TOOL', name: '查订单', config: {} },
        { id: 'llm_1', type: 'LLM', name: '摘要生成', config: { modelInstanceId: 'm-1', userPrompt: '旧提示词', temperature: 0.7 } },
        { id: 'reply', type: 'ANSWER', name: '输出', config: { template: '{{ nodeOutput.llm_1 }}' } },
      ],
      edges: [],
    })
    const wrapper = mount(WorkflowStudioSdkHotTuneDrawer, {
      props: {
        modelValue: true,
        workflowId: 'wf-sdk-1',
        baseRevision: 'rev-1',
        graphSpecJson,
        extraJson: '{}',
        canWrite: true,
      },
      global: {
        plugins: [ElementPlus],
        stubs: { AppDrawer: AppDrawerStub },
      },
    })
    await flushPromises()

    // TOOL node is excluded; LLM and ANSWER nodes are shown
    expect(wrapper.text()).toContain('llm_1')
    expect(wrapper.text()).toContain('reply')
    expect(wrapper.text()).not.toContain('查订单')

    const textareas = wrapper.findAll('textarea')
    // systemPrompt is textarea[0], userPrompt is textarea[1]
    await textareas[1].setValue('新运营提示词')
    const saveBtn = wrapper.findAll('button').find((b) => b.text().includes('保存热调参数'))!
    await saveBtn.trigger('click')
    await flushPromises()

    expect(mocks.applyOverrides).toHaveBeenCalledWith('wf-sdk-1', {
      baseRevision: 'rev-1',
      overrides: {
        llm_1: { userPrompt: '新运营提示词' },
      },
    })
    expect(wrapper.emitted('applied')).toHaveLength(1)
  })
})
