import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { ProjectResourceGrantView } from '@/api/projectResourceGrants'
import { LiquidGlassSelect } from '@/components/common/liquid-glass'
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
vi.mock('@/api/model', () => ({ getModelInstances: mocks.getModels }))
vi.mock('@/api/knowledge', () => ({ getKnowledgeList: mocks.getKnowledge }))

const OverlayStub = {
  props: ['modelValue', 'title', 'description'],
  emits: ['update:modelValue'],
  template: '<div v-if="modelValue"><h2>{{ title }}</h2>{{ description }}<slot /><slot name="footer" /></div>',
}

function grants(overrides: Partial<ProjectResourceGrantView> = {}): ProjectResourceGrantView {
  return {
    projectCode: 'orders',
    projectId: 7,
    workspaceId: 'default',
    models: { 'order-summary': { instanceId: 'llm-1', definitions: true, direct: false } },
    executors: { 'order-analysis': 'ANALYZE_READONLY' },
    knowledge: { 'return-policy': { baseId: 17, definitions: false, direct: true } },
    hasYamlBaseline: true,
    hasDynamicOverride: false,
    ...overrides,
  }
}

function render(props: Partial<InstanceType<typeof ProjectResourceGrantsDrawer>['$props']> = {}) {
  const wrapper = mount(ProjectResourceGrantsDrawer, {
    props: { modelValue: true, projectId: 7, projectCode: 'orders', canWrite: true, ...props },
    global: { plugins: [ElementPlus], stubs: { AppDrawer: OverlayStub, AppDialog: OverlayStub } },
  })
  const button = (label: string) => wrapper.findAll('button').find(b => b.text() === label)!
  const checks = () => wrapper.findAll<HTMLInputElement>('input[type="checkbox"]')
  const states = () => checks().map(c => c.element.checked)
  const save = async () => {
    await button('保存授权').trigger('click')
    await flushPromises()
  }
  return { wrapper, button, checks, states, save }
}

enableAutoUnmount(afterEach)

describe('ProjectResourceGrantsDrawer', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    mocks.getGrants.mockResolvedValue({ data: grants() })
    mocks.getModels.mockResolvedValue({
      data: [
        { id: 'llm-1', name: 'GPT-4o', modelType: 'LLM', status: 'ACTIVE', projectCode: null },
        { id: 'llm-2', name: 'DeepSeek', modelType: 'LLM', status: 'ACTIVE', projectCode: 'orders' },
      ],
    })
    mocks.getKnowledge.mockResolvedValue({
      data: [
        { id: 17, name: '售后政策', code: 'return-policy', status: 1, sourceType: 'LOCAL', scope: 'PROJECT', projectCode: 'orders' },
        { id: 18, name: '外部库', code: 'external-kb', status: 1, sourceType: 'EXTERNAL', scope: 'WORKSPACE' },
      ],
    })
    mocks.saveGrants.mockImplementation(async (projectCode, request) => ({
      data: grants({ projectCode, ...request, hasDynamicOverride: true }),
    }))
    mocks.deleteGrants.mockResolvedValue({ data: { projectCode: 'orders', hasYamlBaseline: true, deleted: true } })
  })

  it('shows distinct uses, prefills missing code aliases and saves a full grant without expanding other rows', async () => {
    const { wrapper, states, save } = render({
      initialModelAlias: 'customer-service', initialUsage: 'direct',
    })
    await flushPromises()
    expect(mocks.getGrants).toHaveBeenCalledWith('orders')
    expect(wrapper.text()).toContain('SDK 资源授权')
    expect(wrapper.text()).toContain('普通 Agent')
    expect(wrapper.text()).toContain('当前使用 YAML 基线')
    expect(wrapper.text()).toContain('审计日志')
    expect(wrapper.findAll('.grants-usage').map(row => row.text())).toEqual([
      expect.stringContaining('代码定义的 Agent / Workflow'),
      expect.stringContaining('代码定义的 Agent / Workflow'),
      expect.stringContaining('代码定义的 Workflow'),
    ])
    expect(states()).toEqual([true, false, true, false, false, true])
    wrapper.findAllComponents(LiquidGlassSelect)[1].vm.$emit('update:modelValue', 'llm-2')
    await save()
    expect(mocks.saveGrants).toHaveBeenCalledWith('orders', {
      projectId: 7, workspaceId: 'default',
      models: { ...grants().models, 'customer-service': { instanceId: 'llm-2', definitions: true, direct: false } },
      executors: grants().executors,
      knowledge: grants().knowledge,
    })
    expect(wrapper.emitted('saved')).toHaveLength(1)
    expect(wrapper.emitted('update:modelValue')).toEqual([[false]])
  })

  it('keeps an existing direct-only alias unchanged when opening the code Agent shortcut', async () => {
    const models = { 'order-summary': { instanceId: 'llm-1', definitions: false, direct: true } }
    mocks.getGrants.mockResolvedValue({ data: grants({ models }) })
    const { wrapper, states, save } = render({ initialModelAlias: 'order-summary' })
    await flushPromises()
    expect(states()).toEqual([false, true, false, true])
    expect(wrapper.text()).toContain('该别名仅允许业务代码直调')
    expect(wrapper.findAll('.grants-executor')).toHaveLength(1)
    await save()
    expect(mocks.saveGrants.mock.calls[0][1].models).toEqual(models)
  })

  it.each([undefined, 'definitions', 'direct'] as const)('defaults new rows to one use for initialUsage=%s', async initialUsage => {
    const { button, checks, states } = render({ initialUsage })
    await flushPromises()
    await button('添加模型别名').trigger('click')
    await button('添加知识库别名').trigger('click')
    const scope = initialUsage === 'direct' ? [false, true] : [true, false]
    expect(states()).toEqual([true, false, ...scope, false, true, ...scope])
    expect(checks().every(c => !c.element.disabled)).toBe(true)
  })

  it('revokes only direct access for a model and only definition access for a knowledge base', async () => {
    mocks.getGrants.mockResolvedValue({ data: grants({
      models: { 'order-summary': { instanceId: 'llm-1', definitions: true, direct: true } },
      knowledge: { 'return-policy': { baseId: 17, definitions: true, direct: true } },
    }) })
    const { checks, save } = render()
    await flushPromises()
    await checks()[1].setValue(false)
    await checks()[2].setValue(false)
    await save()
    expect(mocks.saveGrants).toHaveBeenCalledWith('orders', expect.objectContaining({
      models: grants().models, knowledge: grants().knowledge, executors: grants().executors,
    }))
  })

  it('blocks empty uses for either resource, accepts both uses and supports deleting a binding', async () => {
    const { wrapper, checks, save } = render()
    await flushPromises()
    await checks()[0].setValue(false)
    await save()
    expect(wrapper.text()).toContain('请为「order-summary」至少选择一种用途')
    await checks()[0].setValue(true)
    await checks()[1].setValue(true)
    await checks()[3].setValue(false)
    await save()
    expect(wrapper.text()).toContain('请为「return-policy」至少选择一种用途')
    expect(mocks.saveGrants).not.toHaveBeenCalled()
    await wrapper.get('button[aria-label="删除知识库别名"]').trigger('click')
    await save()
    expect(mocks.saveGrants).toHaveBeenCalledWith('orders', expect.objectContaining({
      models: { 'order-summary': { instanceId: 'llm-1', definitions: true, direct: true } },
      knowledge: {},
    }))
  })

  it('confirms reset, re-reads the YAML baseline and does not reinsert prefilled aliases', async () => {
    mocks.getGrants.mockResolvedValueOnce({ data: grants({ hasDynamicOverride: true }) })
    const { wrapper, button } = render({ initialModelAlias: 'customer-service' })
    await flushPromises()
    await button('恢复 YAML 基线').trigger('click')
    expect(mocks.deleteGrants).not.toHaveBeenCalled()
    await button('确认恢复 YAML 基线').trigger('click')
    await flushPromises()
    expect(mocks.deleteGrants).toHaveBeenCalledWith('orders')
    expect(mocks.getGrants).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).toContain('当前使用 YAML 基线')
    expect(wrapper.findAll('.grants-usage')).toHaveLength(2)
  })

  it('does not show draft rows to a read-only user and dismisses an expired reset confirmation', async () => {
    mocks.getGrants.mockResolvedValue({ data: grants({ hasDynamicOverride: true }) })
    const { wrapper, button, checks } = render({ initialModelAlias: 'customer-service' })
    await flushPromises()
    await button('恢复 YAML 基线').trigger('click')
    await wrapper.setProps({ canWrite: false })
    await flushPromises()
    expect(button('确认恢复 YAML 基线')).toBeUndefined()
    expect(button('保存授权')).toBeUndefined()
    expect(button('添加模型别名')).toBeUndefined()
    expect(checks()).toHaveLength(4)
    expect(checks().every(c => c.element.disabled)).toBe(true)
    expect(mocks.deleteGrants).not.toHaveBeenCalled()
  })

  it('requires confirmation to drop edited grants and preserves edits after cancelling', async () => {
    const { wrapper, button, checks, states } = render()
    await flushPromises()
    await checks()[1].setValue(true)
    await button('取消').trigger('click')
    expect(wrapper.emitted('update:modelValue')).toBeUndefined()
    await button('继续编辑').trigger('click')
    expect(states()).toEqual([true, true, false, true])
    await button('取消').trigger('click')
    await button('放弃更改').trigger('click')
    expect(wrapper.emitted('update:modelValue')).toEqual([[false]])
  })

  it('rejects a legacy or incomplete grant before any full-list update', async () => {
    mocks.getGrants.mockResolvedValueOnce({ data: { ...grants(), models: { summary: 'llm-1' } } })
    const { wrapper, button, save } = render()
    await flushPromises()
    expect(wrapper.text()).toContain('无法核对当前项目的授权清单')
    await save()
    expect(mocks.saveGrants).not.toHaveBeenCalled()
    await button('重新加载').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('当前使用 YAML 基线')
  })

  it('keeps the edited draft while retrying unavailable catalogs and reports save errors locally', async () => {
    mocks.getKnowledge.mockRejectedValueOnce(new Error('offline'))
    mocks.saveGrants.mockRejectedValueOnce(new Error('模型未启用'))
    const { wrapper, button, checks, states, save } = render()
    await flushPromises()
    expect(wrapper.text()).toContain('未能读取知识库目录')
    await checks()[1].setValue(true)
    await button('重试').trigger('click')
    await flushPromises()
    expect(mocks.getGrants).toHaveBeenCalledTimes(1)
    expect(states()).toEqual([true, true, false, true])
    await save()
    expect(wrapper.text()).toContain('模型未启用')
    expect(mocks.saveGrants.mock.calls[0][1].knowledge).toEqual(grants().knowledge)
    expect(wrapper.emitted('saved')).toBeUndefined()
  })

  it('ignores a late save after a project switch and prevents duplicate writes', async () => {
    let finish!: () => void
    mocks.saveGrants.mockImplementationOnce(() => new Promise(resolve => {
      finish = () => resolve({ data: grants({ hasDynamicOverride: true }) })
    }))
    const { wrapper, checks, save } = render()
    await flushPromises()
    await checks()[1].setValue(true)
    await save()
    await save()
    expect(mocks.saveGrants).toHaveBeenCalledTimes(1)
    mocks.getGrants.mockResolvedValue({ data: grants({ projectCode: 'stock', projectId: 23, models: {} }) })
    await wrapper.setProps({ projectCode: 'stock', projectId: 23 })
    finish()
    await flushPromises()
    expect(wrapper.text()).toContain('stock')
    expect(wrapper.text()).toContain('尚未授权模型别名')
    expect(wrapper.emitted('saved')).toBeUndefined()
    expect(wrapper.emitted('update:modelValue')).toBeUndefined()
  })
})
