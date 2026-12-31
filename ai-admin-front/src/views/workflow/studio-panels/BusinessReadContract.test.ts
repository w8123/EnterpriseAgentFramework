import { afterEach, describe, expect, it } from 'vitest'
import { reactive } from 'vue'
import ElementPlus, { ElMessage } from 'element-plus'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import type { WorkflowCanvasSource } from '@/types/agent'
import type { CanvasNodeData } from '@/types/studio'
import { canvasToDefinition, createDefaultNodeData, definitionToCanvas } from '@/utils/studio'
import NodeConfigPanel from './NodeConfigPanel.vue'

const base = { keySlug: 'query-two' } satisfies WorkflowCanvasSource
const binding = { projectId: 81, projectCode: 'erp', key: 'CAPABILITY:query', version: 'a'.repeat(64) }
let wrapper: VueWrapper

function save(data: CanvasNodeData) {
  return canvasToDefinition(base, {
    version: 2, edges: [],
    nodes: [{ id: 'lookup', type: 'tool', position: { x: 0, y: 0 }, data }],
  })
}

function reopen(data: CanvasNodeData) {
  return definitionToCanvas(JSON.parse(JSON.stringify(save(data)))).nodes.find(n => n.id === 'lookup')!.data
}

function open(mapping: Record<string, unknown>) {
  const initial = createDefaultNodeData('tool', '查询')
  initial.toolConfig = { businessBinding: binding, inputMapping: mapping }
  initial.inputs = Object.keys(mapping).map(id => ({ id, name: id }))
  const data = reactive(reopen(initial))
  wrapper = mount(NodeConfigPanel, {
    props: {
      data, workflowId: 'wf-1', nodeId: 'lookup', modelOptions: [], modelOptionsLoading: false,
      modelOptionsLoadError: false, knowledgeOptions: [], toolOptions: [], variableOptions: [], credentialOptions: [],
    },
    global: { plugins: [ElementPlus], stubs: { ToolConfigPanel: true, SopRequirementSection: true, ErrorHandlingSection: true } },
  })
  return data
}

async function rename(value: string) {
  const field = wrapper.get('input[placeholder="目标字段，如 query"]')
  await field.setValue(value)
  await field.trigger('change')
  await flushPromises()
}

afterEach(() => {
  wrapper?.unmount()
  ElMessage.closeAll()
})

describe('独立工作流业务查询契约', () => {
  it('导入的端口声明缺项时也展示全部实际参数，同时保留未绑定的端口', () => {
    const data = createDefaultNodeData('tool', '查询')
    data.toolConfig = { businessBinding: binding, inputMapping: { product: 'params.id', sku: 'var.sku' } }
    data.inputs = [{ id: 'sku' }, { id: 'qty' }]
    expect(reopen(data).inputs?.map(port => port.id)).toEqual(['sku', 'qty', 'product'])
  })

  it('输入改名后移动原变量，重新绑定再删除不留下隐式请求参数', async () => {
    const data = open({ product: 'var.product' })
    await rename('sku')
    expect(reopen(data).toolConfig?.inputMapping).toEqual({ sku: 'var.product' })
    expect(data.toolConfig?.inputMapping).toEqual({ sku: 'var.product' })
    expect(data.inputMapping).toEqual({})
    wrapper.get('.input-contract-row').findAllComponents({ name: 'ElSelect' })[1].vm.$emit('change', 'var.new')
    await flushPromises()
    expect(reopen(data).toolConfig?.inputMapping).toEqual({ sku: 'var.new' })
    await wrapper.get('.input-contract-row button').trigger('click')
    expect(data.inputs).toEqual([])
    expect(data.inputMapping).toEqual({})
    expect(reopen(data).inputs).toEqual([])
    expect(reopen(data).toolConfig?.inputMapping).toEqual({})
  })

  it('重名和空名称不得覆盖其他参数，改名保留结构化值', async () => {
    const mapping = { product: { sku: 'params.sku' }, qty: 0 }
    const data = open(mapping)
    await rename('qty')
    await rename('  ')
    expect(reopen(data).toolConfig?.inputMapping).toEqual(mapping)
    await rename('item')
    expect(reopen(data).toolConfig?.inputMapping).toEqual({ item: mapping.product, qty: 0 })
  })

  it('输出别名随 GraphSpec 保存并回读，不带入多余配置，清空后保留来源和版本', async () => {
    const data = open({ product: 'var.product' })
    const field = wrapper.get('input[placeholder="如 intent_result / business_result"]')
    await field.setValue('inventory')
    expect(save(data).graphSpec?.nodes[0].config).toEqual({
      businessBinding: binding, inputMapping: { product: 'var.product' }, outputAlias: 'inventory',
    })
    expect(reopen(data).outputAlias).toBe('inventory')
    await field.setValue('')
    expect(save(data).graphSpec?.nodes[0].config).not.toHaveProperty('outputAlias')
    expect(reopen(data).toolConfig?.businessBinding).toEqual(binding)
  })
})
