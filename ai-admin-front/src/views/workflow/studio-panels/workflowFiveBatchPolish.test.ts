import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { reactive, ref } from 'vue'
import ElementPlus from 'element-plus'
import type { CanvasEdge, CanvasNode } from '@/types/studio'
import { createDefaultNodeData } from '@/utils/studio/defaultNode'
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

  it('unwraps AxiosResponse.data in SubWorkflowConfigPanel and auto-fills target inputSchema', async () => {
    workflowApi.listWorkflows.mockResolvedValue({
      data: [
        {
          id: 'wf-child',
          name: '库存查询子流程',
          keySlug: 'stock-check',
          inputSchemaJson: JSON.stringify({
            fields: [
              { name: 'sku', type: 'string', required: true },
              { name: 'warehouse', type: 'string', required: false },
            ],
          }),
        },
      ],
    })
    workflowApi.listWorkflowVersions.mockResolvedValue({
      data: [{ id: 12, version: 'v1.2.0', status: 'ACTIVE' }],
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
