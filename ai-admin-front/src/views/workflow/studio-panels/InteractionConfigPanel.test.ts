import { describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { reactive } from 'vue'
import ElementPlus, { ElMessageBox } from 'element-plus'
import InteractionConfigPanel from './InteractionConfigPanel.vue'
import { businessMethodFixture } from '@/test/fixtures/businessMethod'
import type { BusinessMethodInfo } from '@/types/businessMethod'
import type { CanvasNodeData } from '@/types/studio'

function data(): CanvasNodeData {
  return { label: '订单结果', kind: 'interaction', configVersion: 2, inputs: [], outputs: [],
    interactionConfig: { interactionType: 'PRESENT_OUTPUT', binding: { sourceKind: 'TOOL', ref: 'orders:read',
      assetType: 'BUSINESS_METHOD', assetId: 701, autoCreateCallNode: true },
      fields: [], component: 'DETAIL', outputAlias: 'result', title: '订单结果',
      dataExpression: 'lastOutput', dataSources: {}, behavior: {}, renderSchema: {} } }
}

describe('interaction business-method source identity', () => {
  it('stores a table preference without changing the source, and clears it for input nodes', async () => {
    const node = data()
    const config = node.interactionConfig!
    config.component = 'TABLE'
    config.renderSchema = { columns: ['team', 'hours'] }
    const wrapper = mount(InteractionConfigPanel, { props: { data: node,
      nodeTypeOptions: [{ type: 'INTERACTION', enabledVariants: ['PRESENT_OUTPUT', 'COLLECT_INPUT'] } as never],
    }, global: { plugins: [ElementPlus] } })
    const state = (wrapper.vm as unknown as { $: { setupState: {
      viewType: string
      setViewField: (key: string, value: string | number) => void
      selectInteractionType: (type: string) => void
    } } }).$.setupState
    state.viewType = 'line'
    await wrapper.vm.$nextTick()
    expect(config.renderSchema).toEqual({ columns: ['team', 'hours'], resultView: { type: 'line', labelIndex: 0, valueIndex: 1 } })
    state.setViewField('labelIndex', 1)
    await wrapper.vm.$nextTick()
    expect(wrapper.text()).toContain('请选择两个不同的有效展示列')
    state.viewType = 'component'
    state.setViewField('key', 'team.hours')
    await wrapper.vm.$nextTick()
    expect(config.renderSchema.resultView).toEqual({ type: 'component', key: 'team.hours' })
    expect(config.dataExpression).toBe('lastOutput')
    state.selectInteractionType('COLLECT_INPUT')
    expect(config.renderSchema).toEqual({ columns: ['team', 'hours'] })
    wrapper.unmount()
  })

  it('generates a call request with the accepted method identity', async () => {
    const owner = businessMethodFixture({ parameters: [{ name: 'orderId', type: 'string', required: true, description: '订单号' }] })
    const wrapper = mount(InteractionConfigPanel, { props: { data: data(), projectId: 7, projectCode: 'orders', toolOptions: [owner] },
      global: { plugins: [ElementPlus] } })
    const state = (wrapper.vm as unknown as { $: { setupState: { generateFieldsFromBinding: () => Promise<void> } } }).$.setupState
    await state.generateFieldsFromBinding()
    expect(wrapper.emitted('createCallNode')?.[0]?.[0]).toMatchObject({ sourceKind: 'TOOL', assetType: 'BUSINESS_METHOD',
      assetId: 701, qualifiedName: 'orders:read', projectCode: 'orders', ref: owner.name })
    expect(wrapper.text()).toContain('选择业务方法')
    expect(wrapper.text()).not.toContain('工具、组合或项目接口')
    wrapper.unmount()
  })

  it.each([
    { name: 'projection', qualifiedName: 'orders:read', projectId: 7, parameters: [], enabled: true, assetType: 'BUSINESS_METHOD' },
    businessMethodFixture({ projectId: 8, assetId: 701, projectCode: 'billing' }),
  ])('does not generate calls from a projection or another project: %j', async (record) => {
    const wrapper = mount(InteractionConfigPanel, { props: { data: data(), projectId: 7, projectCode: 'orders',
      toolOptions: [record as BusinessMethodInfo] }, global: { plugins: [ElementPlus] } })
    const state = (wrapper.vm as unknown as { $: { setupState: { generateFieldsFromBinding: () => Promise<void> } } }).$.setupState
    await state.generateFieldsFromBinding()
    expect(wrapper.emitted('createCallNode')).toBeUndefined()
    wrapper.unmount()
  })

  it('switches across PRESENT_OUTPUT, COLLECT_INPUT, USER_CHOICE, and CONFIRM_ACTION with valid component, behavior, and seeded options', async () => {
    const nodeData: CanvasNodeData = {
      label: '交互节点',
      kind: 'interaction',
      configVersion: 2,
      inputs: [],
      outputs: [],
      interactionConfig: {
        interactionType: 'PRESENT_OUTPUT',
        binding: { sourceKind: 'NONE' },
        title: '交互节点',
        component: 'DETAIL',
        outputAlias: 'ix_out',
        fields: [],
        behavior: { blocking: false, readonly: true },
        renderSchema: {},
      },
    }
    const wrapper = mount(InteractionConfigPanel, {
      props: {
        data: nodeData,
        nodeId: 'ix_1',
        nodeTypeOptions: [{
          type: 'INTERACTION',
          label: '智能交互',
          enabledVariants: ['PRESENT_OUTPUT', 'COLLECT_INPUT', 'USER_CHOICE', 'CONFIRM_ACTION', 'REVIEW_EDIT'],
        } as never],
      },
      global: { plugins: [ElementPlus] },
    })

    const state = (wrapper.vm as unknown as {
      $: {
        setupState: {
          availableComponentOptions: Array<{ value: string }>
          selectInteractionType: (value: string) => void
          addField: () => void
          handleFieldTypeChange: (field: unknown) => void
          renderSchemaText: string
          syncJson: (field: 'dataSources' | 'behavior' | 'renderSchema') => void
        }
      }
    }).$.setupState

    // PRESENT_OUTPUT must not allow FORM or REPORT
    expect(state.availableComponentOptions.map((item) => item.value)).toEqual([
      'DETAIL',
      'CARD',
      'TABLE',
      'LIST_CARD',
      'MARKDOWN',
    ])

    // Switch to USER_CHOICE -> seeds 2 default options, blocking=true, readonly=false, component=CHOICE
    state.selectInteractionType('USER_CHOICE')
    await wrapper.vm.$nextTick()
    expect(nodeData.interactionConfig?.component).toBe('CHOICE')
    expect(nodeData.interactionConfig?.behavior).toMatchObject({ blocking: true, readonly: false })
    expect(nodeData.interactionConfig?.options).toEqual([
      { value: 'option_1', label: '选项 1' },
      { value: 'option_2', label: '选项 2' },
    ])
    expect(wrapper.text()).toContain('候选项配置')

    // Switch to CONFIRM_ACTION -> component=CONFIRM, blocking=true, readonly=false
    state.selectInteractionType('CONFIRM_ACTION')
    await wrapper.vm.$nextTick()
    expect(nodeData.interactionConfig?.component).toBe('CONFIRM')
    expect(nodeData.interactionConfig?.behavior).toMatchObject({ blocking: true, readonly: false })
    expect(wrapper.text()).toContain('受保护动作标识')

    // Switch to COLLECT_INPUT -> component=FORM, blocking=true, readonly=false; select field seeds options editor
    state.selectInteractionType('COLLECT_INPUT')
    await wrapper.vm.$nextTick()
    expect(nodeData.interactionConfig?.component).toBe('FORM')
    expect(nodeData.interactionConfig?.behavior).toMatchObject({ blocking: true, readonly: false })
    state.addField()
    const firstField = nodeData.interactionConfig!.fields[0]!
    firstField.type = 'select'
    state.handleFieldTypeChange(firstField)
    await wrapper.vm.$nextTick()
    expect(firstField.options).toEqual([{ value: 'option_1', label: '选项 1' }])
    expect(wrapper.text()).toContain('枚举候选项（options）')

    // Switch to REVIEW_EDIT -> component=FORM, blocking=true, readonly=false, defaults dataExpression='lastOutput' and exposes reject/edited ports
    state.selectInteractionType('REVIEW_EDIT')
    await wrapper.vm.$nextTick()
    expect(nodeData.interactionConfig?.component).toBe('FORM')
    expect(nodeData.interactionConfig?.behavior).toMatchObject({ blocking: true, readonly: false })
    expect(nodeData.interactionConfig?.dataExpression).toBe('lastOutput')
    expect((nodeData.outputs ?? []).map((p) => p.id)).toEqual(expect.arrayContaining(['ix_out.edited', 'submit', 'reject']))

    // Switch back to PRESENT_OUTPUT -> resets disallowed FORM to DETAIL and sets blocking=false, readonly=true, skippable=false
    state.selectInteractionType('PRESENT_OUTPUT')
    await wrapper.vm.$nextTick()
    expect(nodeData.interactionConfig?.component).toBe('DETAIL')
    expect(nodeData.interactionConfig?.behavior).toMatchObject({
      blocking: false,
      readonly: true,
      skippable: false,
    })

    // Invalid renderSchema JSON emits validation-change { valid: false }
    state.renderSchemaText = '{bad json'
    state.syncJson('renderSchema')
    const invalidEvents = wrapper.emitted('validation-change')
    expect(invalidEvents?.[invalidEvents.length - 1]?.[0]).toMatchObject({
      nodeId: 'ix_1',
      valid: false,
    })

    // Fixing renderSchema JSON emits validation-change { valid: true }
    state.renderSchemaText = '{"titleField":"orderNo"}'
    state.syncJson('renderSchema')
    const validEvents = wrapper.emitted('validation-change')
    expect(validEvents?.[validEvents.length - 1]?.[0]).toEqual({
      nodeId: 'ix_1',
      valid: true,
    })
    expect(nodeData.interactionConfig?.renderSchema).toEqual({ titleField: 'orderNo' })

    wrapper.unmount()
  })
})

it('binds by accepted ID and cannot generate with an old method after switching', async () => {
  const value = reactive(data())
  const owner = businessMethodFixture()
  const next = businessMethodFixture({ assetId: 703, qualifiedName: 'orders:list', name: 'list', methodCode: 'orders.list' })
  const wrapper = mount(InteractionConfigPanel, { props: { data: value, projectId: 7, toolOptions: [owner, next] },
    global: { plugins: [ElementPlus] } })
  const state = (wrapper.vm as unknown as { $: { setupState: {
    handleBindingRefChange: (id?: number) => Promise<void>
  } } }).$.setupState
  try {
    await state.handleBindingRefChange(703)
    expect(value.interactionConfig!.binding).toMatchObject({ assetId: 703, ref: 'orders:list' })
    expect(value.interactionConfig!.fields[0]).not.toHaveProperty('key')
    expect(wrapper.emitted('createCallNode')).toHaveLength(1)
    expect(wrapper.emitted('createCallNode')![0][0]).toMatchObject({ assetId: 703, qualifiedName: 'orders:list' })
    expect(wrapper.emitted('createCallNode')![0][0]).not.toHaveProperty('autoCreateDisplayNode')
    value.interactionConfig!.fields[0].name = 'custom'
    value.interactionConfig!.fields[0].slotFilling!.strategies = ['RULE']
    let accept!: () => void
    vi.spyOn(ElMessageBox, 'confirm').mockImplementationOnce(() => new Promise(resolve => {
      accept = () => resolve('confirm' as Awaited<ReturnType<typeof ElMessageBox.confirm>>)
    }))
    const old = state.handleBindingRefChange(701)
    await state.handleBindingRefChange(undefined)
    accept()
    await old
    expect(value.interactionConfig!.binding?.assetId).toBeUndefined()
    expect(value.interactionConfig!.dataSources?.binding).toBeUndefined()
    expect(value.interactionConfig!.fields[0]).toMatchObject({ name: 'custom', slotFilling: { strategies: ['RULE'] } })
    expect(wrapper.emitted('createCallNode')).toHaveLength(1)
  } finally {
    vi.restoreAllMocks()
    wrapper.unmount()
  }
})
