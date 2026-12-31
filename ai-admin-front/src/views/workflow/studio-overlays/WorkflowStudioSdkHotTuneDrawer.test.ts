import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import WorkflowStudioSdkHotTuneDrawer from './WorkflowStudioSdkHotTuneDrawer.vue'
import WorkflowStudioSourceDrawer from './WorkflowStudioSourceDrawer.vue'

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
        { id: 'llm_1', type: 'LLM', name: '摘要生成', config: {
          modelInstanceId: 'm-1', modelParams: { temperature: 0.7 },
          messages: [{ role: 'system', content: '禁用', enabled: false }, { role: 'system', content: '首条规则' },
            { role: 'system', content: '第二条规则' }, { role: 'user', content: '上下文' }, { role: 'user', content: '旧提示词' }],
          sdkResourceAccess: { bindings: [{ kind: 'MODEL', target: 'm-1', alias: 'order-review' }] },
        } },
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
    expect(textareas[0].element.value).toBe('首条规则')
    expect(textareas[1].element.value).toBe('旧提示词')
    expect(wrapper.findComponent({ name: 'ElInputNumber' }).props('modelValue')).toBe(0.7)
    await textareas[1].setValue('新运营提示词')

    // Reading SDK source must leave the in-progress override alone and must
    // only export the effective working copy, never the unsubmitted change.
    const source = mount(WorkflowStudioSourceDrawer, {
      props: {
        open: true, activeTab: 'java', graphSpecSource: graphSpecJson, canvasSource: '{}',
        workflowCode: 'orders', readOnly: true, applying: false, changed: false,
      },
      global: { plugins: [ElementPlus], stubs: { AppDrawer: AppDrawerStub } },
    })
    for (const activeTab of ['java', 'python', 'typescript']) {
      await source.setProps({ activeTab })
      await flushPromises()
      const code = source.get<HTMLTextAreaElement>('textarea[readonly]').element.value
      expect(code).toContain('order-review')
      expect(code).toContain('旧提示词')
      expect(code).not.toMatch(/新运营提示词|sdkResourceAccess|"m-1"/)
    }
    source.unmount()
    expect(textareas[1].element.value).toBe('新运营提示词')
    expect(mocks.applyOverrides).not.toHaveBeenCalled()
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
