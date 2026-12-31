import { flushPromises, mount } from '@vue/test-utils'
import { h, nextTick, reactive } from 'vue'
import ElementPlus from 'element-plus'
import { describe, expect, it } from 'vitest'
import NodeConfigPanel from '../studio-panels/NodeConfigPanel.vue'
import StudioPropertyPanel from './StudioPropertyPanel.vue'
import { clampPropertyWidth, STUDIO_PROPERTY_WIDTH_MAX, STUDIO_PROPERTY_WIDTH_MIN } from './studioPropertyPanel'
import type { CanvasNode } from '@/types/studio'
import type { ModelInstance } from '@/types/model'

function variableNode(): CanvasNode {
  return reactive({
    id: 'variable-node',
    type: 'variable',
    position: { x: 0, y: 0 },
    data: { label: '下游状态', kind: 'variable', configVersion: 2, outputAlias: 'variable_output',
      inputs: [], outputs: [], assignments: { order_state: 'nodeOutput.api-node.state' } },
  }) as unknown as CanvasNode
}

function render(node: CanvasNode | null, extra: Record<string, unknown> = {}) {
  return mount(StudioPropertyPanel, {
    attachTo: document.body,
    props: {
      collapsed: false, width: 480, tab: 'config', readOnly: false, node, edge: null, edgeLabel: '',
      edgeConditionOptions: [], edgeAllowsCustomRoute: false, canvasNodes: node ? [node] : [],
      meta: reactive({ name: '产品库存查询', keySlug: 'product-stock-query', workflowKind: 'GENERAL', description: '', defaultModelInstanceId: '' }),
      modelOptions: [], modelOptionsLoading: false, modelOptionsLoadError: false,
      kindColor: () => ({ bg: '#fff', border: '#000' }), nodeIcon: () => undefined,
      debugMessage: '', debugStateText: '{}', debugLoading: false, debugResult: null, trace: null,
      canReadPublishedRuns: false, ...extra,
    },
    slots: {
      'node-config': ({ node: current }: { node: CanvasNode }) => h(NodeConfigPanel, {
        data: current.data, nodeId: current.id, modelOptions: [], modelOptionsLoading: false,
        modelOptionsLoadError: false, knowledgeOptions: [], toolOptions: [],
        variableOptions: ['nodeOutput.api-node.state'], credentialOptions: [],
      }),
    },
    global: { plugins: [ElementPlus], stubs: { ModelSelectEmptyState: true } },
  })
}

describe('StudioPropertyPanel', () => {
  it('keeps the header vendor in sync with the node model, workflow default and catalog', async () => {
    const node = variableNode()
    node.data.kind = 'llm'
    node.data.llmConfig = { modelInstanceId: '' }
    const meta = reactive({ name: '测试', keySlug: 'test', workflowKind: 'GENERAL', description: '', defaultModelInstanceId: 'model-a' })
    const modelOptions: ModelInstance[] = ['deepseek', 'openai'].map((provider, index) => ({
      id: index === 0 ? 'model-a' : 'model-b', name: provider, provider, modelType: 'LLM',
      modelName: provider, protocol: 'OPENAI_COMPATIBLE', connection: {}, defaultOptions: {},
      paramsSchema: {}, status: 'ACTIVE', lastTestStatus: 'UNKNOWN',
    }))
    const wrapper = render(node, { meta })
    const vendor = () => wrapper.find('.node-property-icon .model-provider-icon')
    try {
      expect(vendor().exists()).toBe(false)
      await wrapper.setProps({ modelOptions })
      expect(vendor().find('img').attributes('src')).toContain('/deepseek.png')
      node.data.llmConfig.modelInstanceId = 'model-b'
      await nextTick()
      expect(vendor().find('img').attributes('src')).toContain('/openai.png')
      node.data.llmConfig.modelInstanceId = 'missing-model'
      await nextTick()
      expect(vendor().exists()).toBe(false)
      node.data.llmConfig.modelInstanceId = ''
      await nextTick()
      expect(vendor().find('img').attributes('src')).toContain('/deepseek.png')
      meta.defaultModelInstanceId = ''
      await nextTick()
      expect(vendor().exists()).toBe(false)
      expect(wrapper.find('.node-property-icon svg').exists()).toBe(true)
      meta.defaultModelInstanceId = 'model-a'
      node.data.kind = 'variable'
      await nextTick()
      expect(vendor().exists()).toBe(false)
    } finally { wrapper.unmount() }
  })

  it('edits the selected node in place with config / test / trace tabs', async () => {
    const node = variableNode()
    const wrapper = render(node, { canDebug: true })
    try {
      await nextTick(); await flushPromises()
      const tabs = wrapper.find('.node-property-tabs').findAll('.el-tabs__item').slice(0, 3).map((item) => item.text())
      expect(tabs).toEqual(['配置', '测试', '调试记录'])
      expect(document.body.querySelector('[role="dialog"]')).toBeNull()
      const inputs = wrapper.findAll('input')
      expect(inputs.map((input) => (input.element as HTMLInputElement).value)).toContain('order_state')
      await inputs[0].setValue('库存状态')
      await inputs[0].trigger('change')
      expect(node.data.label).toBe('库存状态')
      expect(wrapper.emitted('mark-dirty')).toBeTruthy()
      await wrapper.setProps({ canDebug: false })
      expect(wrapper.find('.node-property-tabs').findAll('.el-tabs__item').map(item => item.text())).not.toContain('测试')
    } finally { wrapper.unmount() }
  })

  it('shows workflow info with a readable kind picker when nothing is selected', async () => {
    const wrapper = render(null)
    try {
      await nextTick()
      const text = wrapper.text()
      expect(text).toContain('标识')
      expect(text).not.toContain('keySlug')
      expect(wrapper.find('.el-select').exists()).toBe(true)
    } finally { wrapper.unmount() }
  })

  it('keeps the panel width inside a usable range', () => {
    expect(clampPropertyWidth(100, 1600)).toBe(STUDIO_PROPERTY_WIDTH_MIN)
    expect(clampPropertyWidth(5000, 2600)).toBe(STUDIO_PROPERTY_WIDTH_MAX)
    expect(clampPropertyWidth(900, 1200)).toBe(720)
    expect(clampPropertyWidth(Number.NaN, 1600)).toBe(480)
  })

  it('starts at the top when selecting another node and disables its configuration in read-only mode', async () => {
    const first = variableNode()
    const wrapper = render(first, { readOnly: true })
    try {
      await nextTick(); await flushPromises()
      const editor = wrapper.get('input[placeholder="目标，如 customer_id、var.order.status 或 conversation.turnCount"]')
      expect(editor.attributes('disabled')).toBeDefined()
      const scroll = wrapper.get('.node-property-tabs > .el-tabs__content').element
      scroll.scrollTop = 400
      const second = variableNode()
      second.id = 'another-node'
      await wrapper.setProps({ node: second, canvasNodes: [first, second] })
      await nextTick()
      expect(scroll.scrollTop).toBe(0)
    } finally { wrapper.unmount() }
  })

  it('renders a compact floating summary pill when collapsed and emits expand on click', async () => {
    const wrapper = render(null, { collapsed: true })
    try {
      const pill = wrapper.get('.property-collapsed-pill')
      expect(pill.text()).toContain('画布摘要')
      expect(pill.text()).toContain('0 节点')
      expect(wrapper.find('.property-panel').exists()).toBe(false)
      await pill.trigger('click')
      expect(wrapper.emitted('update:collapsed')).toEqual([[false]])
    } finally { wrapper.unmount() }
  })
})
