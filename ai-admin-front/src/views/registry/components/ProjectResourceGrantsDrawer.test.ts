import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ProjectResourceGrantsDrawer from './ProjectResourceGrantsDrawer.vue'

const mocks = vi.hoisted(() => ({
  getGrants: vi.fn(),
  saveGrants: vi.fn(),
  deleteGrants: vi.fn(),
  getModels: vi.fn(),
  getKnowledge: vi.fn(),
}))

vi.mock('@/api/projectResourceGrants', () => ({
  getProjectResourceGrants: mocks.getGrants,
  saveProjectResourceGrants: mocks.saveGrants,
  deleteProjectResourceGrants: mocks.deleteGrants,
}))
vi.mock('@/api/model', () => ({
  getModelInstances: mocks.getModels,
}))
vi.mock('@/api/knowledge', () => ({
  getKnowledgeList: mocks.getKnowledge,
}))

const AppDrawerStub = {
  props: ['modelValue', 'title', 'description'],
  emits: ['update:modelValue'],
  template: '<div v-if="modelValue" class="drawer-stub"><slot /><slot name="footer" /></div>',
}

describe('ProjectResourceGrantsDrawer', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    mocks.getGrants.mockResolvedValue({
      data: {
        projectCode: 'orders',
        projectId: 7,
        workspaceId: 'default',
        models: { 'order-summary': 'llm-1' },
        executors: { 'order-analysis': 'ANALYZE_READONLY' },
        knowledge: { 'return-policy': 17 },
        hasYamlBaseline: true,
        hasDynamicOverride: false,
      },
    })
    mocks.getModels.mockResolvedValue({
      data: [
        { id: 'llm-1', name: 'GPT-4o', modelName: 'gpt-4o', modelType: 'LLM', status: 'ACTIVE', projectCode: null },
        { id: 'llm-2', name: 'DeepSeek', modelName: 'deepseek-chat', modelType: 'LLM', status: 'ACTIVE', projectCode: 'orders' },
      ],
    })
    mocks.getKnowledge.mockResolvedValue({
      data: [
        { id: 17, name: '售后政策', code: 'return-policy', status: 1, sourceType: 'LOCAL', scope: 'PROJECT', projectCode: 'orders' },
        { id: 18, name: '外部库', code: 'external-kb', status: 1, sourceType: 'EXTERNAL', scope: 'WORKSPACE' },
      ],
    })
    mocks.saveGrants.mockResolvedValue({ data: {} })
    mocks.deleteGrants.mockResolvedValue({ data: { deleted: true } })
  })

  it('loads grants, pre-fills missing initialModelAlias, and saves sanitized maps', async () => {
    const wrapper = mount(ProjectResourceGrantsDrawer, {
      props: {
        modelValue: true,
        projectId: 7,
        projectCode: 'orders',
        canWrite: true,
        initialModelAlias: 'customer-service',
      },
      global: {
        plugins: [ElementPlus],
        stubs: { AppDrawer: AppDrawerStub },
      },
    })
    await flushPromises()
    expect(mocks.getGrants).toHaveBeenCalledWith('orders')
    expect(wrapper.text()).toContain('当前使用 YAML 基线')

    // Fill the newly pre-populated model alias target and save
    const inputs = wrapper.findAll('input')
    expect(inputs.some((i) => (i.element as HTMLInputElement).value === 'order-summary')).toBe(true)
    expect(inputs.some((i) => (i.element as HTMLInputElement).value === 'customer-service')).toBe(true)

    // Remove the empty pre-filled row so remaining valid rows save cleanly
    const deleteButtons = wrapper.findAll('button[aria-label="删除模型别名"]')
    await deleteButtons[1].trigger('click')
    const saveBtn = wrapper.findAll('button').find((b) => b.text().includes('保存授权'))!
    await saveBtn.trigger('click')
    await flushPromises()

    expect(mocks.saveGrants).toHaveBeenCalledWith('orders', {
      projectId: 7,
      workspaceId: 'default',
      models: { 'order-summary': 'llm-1' },
      executors: { 'order-analysis': 'ANALYZE_READONLY' },
      knowledge: { 'return-policy': 17 },
    })
    expect(wrapper.emitted('saved')).toHaveLength(1)
  })

  it('supports resetting dynamic overrides back to YAML baseline', async () => {
    mocks.getGrants.mockResolvedValue({
      data: {
        projectCode: 'orders',
        projectId: 7,
        workspaceId: 'default',
        models: { 'order-summary': 'llm-2' },
        executors: {},
        knowledge: {},
        hasYamlBaseline: true,
        hasDynamicOverride: true,
      },
    })
    const wrapper = mount(ProjectResourceGrantsDrawer, {
      props: { modelValue: true, projectId: 7, projectCode: 'orders', canWrite: true },
      global: { plugins: [ElementPlus], stubs: { AppDrawer: AppDrawerStub } },
    })
    await flushPromises()
    const resetBtn = wrapper.findAll('button').find((b) => b.text().includes('恢复 YAML 基线'))!
    await resetBtn.trigger('click')
    await flushPromises()
    expect(mocks.deleteGrants).toHaveBeenCalledWith('orders')
  })
})
