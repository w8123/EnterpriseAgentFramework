import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { reactive, ref } from 'vue'
import ElementPlus from 'element-plus'
import type { CanvasEdge, CanvasNode, CanvasNodeData } from '@/types/studio'
import { createDefaultNodeData } from '@/utils/studio/defaultNode'
import { canvasNodeToGraphNode } from '@/utils/studio/toGraphNode'
import { graphConfigToNodeData } from '@/utils/studio/fromGraphNode'
import StudioVariableSelect from './StudioVariableSelect.vue'
import { upstreamNodeIds } from '@/utils/studioUpstream'
import { useWorkflowStudioGraphAnalysis } from '@/views/workflow/composables/useWorkflowStudioGraphAnalysis'
import SubWorkflowConfigPanel from './SubWorkflowConfigPanel.vue'
import VariableAggregateConfigPanel from './VariableAggregateConfigPanel.vue'
import ErrorHandlingSection from './ErrorHandlingSection.vue'
import ParallelConfigPanel from './ParallelConfigPanel.vue'

const workflowApi = vi.hoisted(() => ({
  listWorkflows: vi.fn(),
  listWorkflowVersions: vi.fn(),
}))

vi.mock('@/api/workflow', () => workflowApi)
vi.mock('vue-router', () => ({
  useRoute: () => ({ params: { workflowId: 'wf-parent' } }),
}))

function makeNode(id: string, kind: CanvasNode['data']['kind']): CanvasNode {
  return {
    id,
    type: kind,
    position: { x: 0, y: 0 },
    data: createDefaultNodeData(kind, id),
  } as CanvasNode
}

describe('Workflow five-batch frontend hardening', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('preserves native sub-workflow values across edits, rename, schema fill, deletion, save and node switches', async () => {
    workflowApi.listWorkflows.mockResolvedValue({ data: [] })
    workflowApi.listWorkflowVersions.mockResolvedValue({ data: [{
      id: 12, workflowId: 'wf-child', status: 'ACTIVE', version: '1',
      graphSpecSnapshotJson: JSON.stringify({ inputSchema: { properties: { sku: {}, note: {} } } }),
    }] })
    const original = {
      enabled: false, limit: 2, items: ['x', 2, null], options: { flags: [false], filters: { min: 3 } },
      empty: null, expression: '{{ params.source }}', text: 'false', edit: 'old', remove: 'extra',
    }
    const node = reactive(makeNode('sub-a', 'subWorkflow'))
    node.data.subWorkflowConfig = { workflowId: 'wf-child', versionId: 12, inputs: { ...original } }
    const wrapper = mount(SubWorkflowConfigPanel, {
      props: { nodeId: node.id, data: node.data }, global: { plugins: [ElementPlus] },
    })
    const rows = () => wrapper.findAll('.subflow-input-row')
    const row = (key: string) => rows().find(item => (item.get('input').element as HTMLInputElement).value === key)!
    const select = (key: string) => row(key).getComponent(StudioVariableSelect)
    const current = () => node.data.subWorkflowConfig!.inputs
    const saved = () => JSON.parse(JSON.stringify(canvasNodeToGraphNode(node, {}).config))
    try {
      await flushPromises()
      expect(current()).toEqual(original)
      select('edit').vm.$emit('update:modelValue', 'params.replaced')
      await flushPromises()
      expect(current()).toEqual({ ...original, edit: 'params.replaced' })
      expect(select('items').props('modelValue')).toBe(JSON.stringify(original.items))
      expect(select('options').props('modelValue')).toBe(JSON.stringify(original.options))
      expect(select('empty').props('modelValue')).toBe('null')
      await row('options').get('input').setValue('filters')
      const { options, remove, ...kept } = original
      const renamed = { ...kept, edit: 'params.replaced', filters: options }
      expect(current()).toEqual({ ...renamed, remove })
      await wrapper.findAll('button').find(b => b.text().includes('补齐子流程入参'))!.trigger('click')
      const expected = { ...renamed, sku: 'params.sku', note: 'params.note' }
      expect(current()).toEqual({ ...expected, remove })
      await row('remove').get('button').trigger('click')
      expect(saved().inputs).toEqual(expected)
      const reopened: CanvasNodeData = graphConfigToNodeData('subWorkflow', '重开', saved(), {})
      expect(reopened.subWorkflowConfig?.inputs).toEqual(expected)

      await wrapper.findAll('button').find(b => b.text() === '添加参数')!.trigger('click')
      expect(rows()).toHaveLength(Object.keys(expected).length + 1)
      const other = reactive(makeNode('sub-b', 'subWorkflow'))
      const strings = Object.fromEntries(Object.entries(expected).map(([key, value]) =>
        [key, typeof value === 'string' ? value : JSON.stringify(value)]))
      other.data.subWorkflowConfig = { workflowId: 'wf-child', versionId: 12, inputs: strings }
      await wrapper.setProps({ data: other.data, nodeId: other.id })
      expect(rows()).toHaveLength(Object.keys(strings).length)
      select('edit').vm.$emit('update:modelValue', 'params.other')
      expect(other.data.subWorkflowConfig.inputs).toEqual({ ...strings, edit: 'params.other' })
      await wrapper.setProps({ data: node.data, nodeId: node.id })
      select('edit').vm.$emit('update:modelValue', 'params.final')
      expect(saved().inputs).toEqual({ ...expected, edit: 'params.final' })
    } finally { wrapper.unmount() }
  })

  it('fills sub-workflow inputs only from the selected published version', async () => {
    workflowApi.listWorkflows.mockResolvedValue({
      data: [
        {
          id: 'wf-child',
          name: '库存查询子流程',
          keySlug: 'stock-check',
          inputSchemaJson: JSON.stringify({ properties: { draft: {} } }),
        },
      ],
    })
    workflowApi.listWorkflowVersions.mockResolvedValue({
      data: [
        { id: 12, version: 'v1.2.0', status: 'ACTIVE',
          graphSpecSnapshotJson: JSON.stringify({ inputSchema: { properties: { sku: {}, warehouse: {} } } }) },
        { id: 11, version: 'v1.1.0', status: 'RETIRED',
          snapshotJson: JSON.stringify({ inputSchemaJson: JSON.stringify({ properties: { order: {} } }) }) },
        { id: 10, version: 'v1.0.0', status: 'RETIRED',
          snapshotJson: JSON.stringify({ graphSpec: { inputSchema: { properties: { stale: {} } } } }) },
      ],
    })
    const data = reactive(createDefaultNodeData('subWorkflow', '调子流程'))
    const wrapper = mount(SubWorkflowConfigPanel, {
      props: { data, variableOptions: ['params.sku', 'env.DEFAULT_WH'] },
      global: { plugins: [ElementPlus] },
    })
    await flushPromises()
    expect(workflowApi.listWorkflows).toHaveBeenCalledTimes(1)

    const selects = wrapper.findAllComponents({ name: 'ElSelect' })
    const options = selects[0]!.findAllComponents({ name: 'ElOption' })
    expect(options.map((o) => o.props('label'))).toContain('库存查询子流程')

    selects[0]!.vm.$emit('update:modelValue', 'wf-child')
    await flushPromises()
    expect(workflowApi.listWorkflowVersions).toHaveBeenCalledWith('wf-child')
    expect(data.subWorkflowConfig?.workflowId).toBe('wf-child')
    expect(data.subWorkflowConfig?.workflowName).toBe('库存查询子流程')
    expect(data.subWorkflowConfig?.versionId).toBe(12)
    const fillBtn = wrapper.findAll('button').find((b) => b.text().includes('补齐子流程入参'))
    expect(fillBtn).toBeTruthy()
    await fillBtn!.trigger('click')
    await flushPromises()
    expect(data.subWorkflowConfig?.inputs).toEqual({ sku: 'params.sku', warehouse: 'params.warehouse' })
    data.subWorkflowConfig!.inputs = {}
    data.subWorkflowConfig!.versionId = 11
    await flushPromises()
    await wrapper.findAll('button').find(b => b.text().includes('补齐子流程入参'))!.trigger('click')
    expect(data.subWorkflowConfig?.inputs).toEqual({ order: 'params.order' })
    data.subWorkflowConfig!.versionId = 10
    await flushPromises()
    expect(wrapper.text()).not.toContain('draft')
    expect(wrapper.findAll('button').find(b => b.text().includes('补齐子流程入参'))).toBeUndefined()
    wrapper.unmount()
  })

  it('supports Dify-style first_non_empty mode in VariableAggregateConfigPanel without mutating on mount', async () => {
    const data = reactive(createDefaultNodeData('aggregate', '聚合'))
    const before = JSON.stringify(data)
    const wrapper = mount(VariableAggregateConfigPanel, {
      props: { data, variableOptions: ['nodeOutput.branch_a', 'nodeOutput.branch_b'] },
      global: { plugins: [ElementPlus] },
    })
    expect(JSON.stringify(data)).toBe(before)
    expect(wrapper.text()).toContain('取首个非空')
    wrapper.findComponent({ name: 'ElSegmented' }).vm.$emit('update:modelValue', 'first_non_empty')
    await flushPromises()
    expect(data.aggregateConfig?.mode).toBe('first_non_empty')
    wrapper.unmount()
  })

  it('isolates loop-body sibling upstream visibility by directed edges', () => {
    const loop = makeNode('loop_1', 'loop')
    loop.data.loopConfig!.bodyNodeIds = ['b1', 'b2']
    loop.data.loopConfig!.bodyEntry = 'b1'
    loop.data.loopConfig!.bodyExit = 'b2'
    const nodes: CanvasNode[] = [
      makeNode('start', 'start'),
      makeNode('pre', 'variable'),
      loop,
      makeNode('b1', 'code'),
      makeNode('b2', 'template'),
      makeNode('after', 'answer'),
    ]
    const edges: CanvasEdge[] = [
      { id: 'e1', source: 'start', target: 'pre', condition: 'always' },
      { id: 'e2', source: 'pre', target: 'loop_1', condition: 'always' },
      { id: 'e3', source: 'b1', target: 'b2', condition: 'always' },
      { id: 'e4', source: 'loop_1', target: 'after', condition: 'always' },
    ]
    const upB1 = upstreamNodeIds('b1', nodes, edges)
    const upB2 = upstreamNodeIds('b2', nodes, edges)
    expect(upB1.has('pre')).toBe(true)
    expect(upB1.has('loop_1')).toBe(true)
    expect(upB1.has('b2')).toBe(false)
    expect(upB2.has('b1')).toBe(true)
    expect(upB2.has('pre')).toBe(true)
  })

  it('validates WHILE loop, listOperator, parallel, and subWorkflow lint rules cleanly', () => {
    const loop = makeNode('loop_w', 'loop')
    loop.data.loopConfig = {
      mode: 'WHILE',
      collection: '',
      itemAlias: 'item',
      indexAlias: 'index',
      maxIterations: 60,
      bodyNodeIds: ['body_1'],
      bodyEntry: 'body_1',
      bodyExit: 'body_1',
      bodyOutput: '',
      breakConditions: [],
      outputAlias: 'while_out',
    }
    const list = makeNode('list_1', 'listOperator')
    list.data.listConfig = { source: '', operations: [] }
    const sub = makeNode('sub_1', 'subWorkflow')
    sub.data.subWorkflowConfig = { workflowId: '', inputs: {} }
    const nodes = ref<CanvasNode[]>([
      makeNode('start', 'start'),
      loop,
      makeNode('body_1', 'variable'),
      list,
      sub,
      makeNode('end', 'end'),
    ])
    const edges = ref<CanvasEdge[]>([
      { id: 'e1', source: 'start', target: 'loop_w', condition: 'always' },
      { id: 'e2', source: 'loop_w', target: 'list_1', condition: 'always' },
      { id: 'e3', source: 'list_1', target: 'sub_1', condition: 'always' },
      { id: 'e4', source: 'sub_1', target: 'end', condition: 'always' },
    ])
    const analysis = useWorkflowStudioGraphAnalysis({
      nodes,
      edges,
      decorateWorkflowNode: (n) => n,
      markCanvasDirty: vi.fn(),
      syncJsonFromCanvas: vi.fn(),
      waitForNodeMeasurements: vi.fn(async () => undefined),
      getNodeMeasurement: () => undefined,
    })
    const messages = analysis.graphLintItems.value.map((i) => i.message)
    expect(messages.some((m) => m.includes('按条件重复至少需要 1 个退出条件'))).toBe(true)
    expect(messages.some((m) => m.includes('必须在 1–50'))).toBe(true)
    expect(messages.some((m) => m.includes('未配置集合表达式'))).toBe(false)
    expect(messages.some((m) => m.includes('未选择要处理的列表'))).toBe(true)
    expect(messages.some((m) => m.includes('未选择要调用的子流程'))).toBe(true)
    // Loop body node should NOT get false "no incoming/outgoing edges" warnings
    expect(messages.some((m) => m.includes('body_1') && m.includes('没有入边'))).toBe(false)
  })

  it('excludes end node from ErrorHandlingSection fallback targets and validates JSON defaultOutput', async () => {
    const http = makeNode('http_1', 'http')
    const httpData = reactive(http.data)
    httpData.httpConfig!.method = 'POST'
    httpData.errorPolicy = { strategy: 'CONTINUE' }
    const nodes: CanvasNode[] = [makeNode('start', 'start'), { ...http, data: httpData }, makeNode('ans', 'answer'), makeNode('end', 'end')]
    const wrapper = mount(ErrorHandlingSection, {
      props: { data: httpData, nodeId: 'http_1', canvasNodes: nodes },
      global: { plugins: [ElementPlus] },
    })
    const textarea = wrapper.get('textarea')
    await textarea.setValue('{bad json')
    await flushPromises()
    const emitted = wrapper.emitted('validation-change')
    expect(emitted?.[emitted.length - 1]?.[0]).toMatchObject({ nodeId: 'http_1', valid: false })

    httpData.errorPolicy = { strategy: 'FALLBACK' }
    await flushPromises()
    const options = wrapper.findComponent({ name: 'ElSelect' }).findAllComponents({ name: 'ElOption' })
    expect(options.map((o) => o.props('value'))).toEqual(['ans'])
    wrapper.unmount()
  })

  it('renders live branch topology preview in ParallelConfigPanel', () => {
    const p = makeNode('p1', 'parallel')
    const nodes: CanvasNode[] = [p, makeNode('a', 'code'), makeNode('b', 'template'), makeNode('j', 'answer')]
    const edges: CanvasEdge[] = [
      { id: 'e1', source: 'p1', target: 'a', condition: 'always' },
      { id: 'e2', source: 'p1', target: 'b', condition: 'always' },
      { id: 'e3', source: 'a', target: 'j', condition: 'always' },
      { id: 'e4', source: 'b', target: 'j', condition: 'always' },
    ]
    const wrapper = mount(ParallelConfigPanel, {
      props: { data: p.data, nodeId: 'p1', canvasNodes: nodes, canvasEdges: edges },
      global: { plugins: [ElementPlus] },
    })
    expect(wrapper.text()).toContain('2 条分支')
    expect(wrapper.text()).toContain('汇合到 j')
    wrapper.unmount()
  })
})
