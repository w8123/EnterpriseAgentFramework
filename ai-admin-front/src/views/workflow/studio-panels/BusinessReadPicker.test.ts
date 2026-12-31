import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { reactive, ref } from 'vue'
import ElementPlus from 'element-plus'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import BusinessReadPicker from './BusinessReadPicker.vue'
import ToolConfigPanel from './ToolConfigPanel.vue'
import HttpConfigPanel from './HttpConfigPanel.vue'
import { canvasToDefinition, createDefaultNodeData } from '@/utils/studio'
import { graphConfigToNodeData } from '@/utils/studio/fromGraphNode'
import { canvasNodeToGraphNode } from '@/utils/studio/toGraphNode'
import type { WorkflowCanvasSource } from '@/types/agent'
import type { CanvasNodeData } from '@/types/studio'

const api = vi.hoisted(() => ({
  listBusinessSystems: vi.fn(), loadBusinessCatalog: vi.fn(), marketOptions: vi.fn(),
}))
vi.mock('@/api/agentBusinessCatalog', () => api)
vi.mock('@/api/httpApiMarket', () => api)
vi.mock('@/auth/platformSession', () => ({ platformSessionId: ref('fixture') }))
const erp = { projectCode: 'erp', projectId: 11 }
const wms = { projectCode: 'wms', projectId: 12 }
const systems = [{ ...erp, name: '订单' }, { ...wms, name: '库存' }]
const query = { key: 'CAPABILITY:query', name: 'query', title: '查询', type: 'CAPABILITY', approval: false, readOnly: true }
const version = 'a'.repeat(64)
const binding = { ...erp, key: query.key, version }
const app = { kind: 'WORKFLOW', id: 'wf-1' }
const base = { keySlug: 'query-two' } satisfies WorkflowCanvasSource
let wrapper: VueWrapper
const global = { plugins: [ElementPlus] }
async function open(data: CanvasNodeData, workflowId?: string) {
  wrapper = mount(ToolConfigPanel, { props: { data, workflowId, nodeId: 'lookup', options: [], credentialOptions: [] }, global })
  await flushPromises()
  return wrapper.getComponent(BusinessReadPicker)
}
async function select(index: number, value: number | string) {
  wrapper.getComponent(BusinessReadPicker).findAllComponents({ name: 'ElSelect' })[index].vm.$emit('change', value)
  await flushPromises()
}
beforeEach(() => {
  vi.resetAllMocks()
  api.listBusinessSystems.mockResolvedValue({ data: systems })
  api.loadBusinessCatalog.mockImplementation(({ projectCode }) => Promise.resolve({ data: { opened: true,
    items: [{ ...query, versions: [projectCode === 'erp' ? version : 'b'.repeat(64)] }] } }))
})
afterEach(() => wrapper?.unmount())

describe('独立 Workflow 逐节点挂载', () => {
  it('首次保存前不查授权，不展示项目工具、地址或凭据', async () => {
    const picker = await open(reactive(createDefaultNodeData('tool', '查询')))
    expect(picker.text()).toContain('先保存独立工作流')
    expect(wrapper.text()).not.toContain('选择业务方法')
    expect(api.listBusinessSystems).not.toHaveBeenCalled()
    wrapper.unmount()
    wrapper = mount(HttpConfigPanel, { props: { data: createDefaultNodeData('http', '接口'), credentialOptions: [] }, global })
    await flushPromises()
    expect(wrapper.text()).toContain('先保存应用')
    expect(wrapper.text()).not.toContain('请求地址')
    expect(api.marketOptions).not.toHaveBeenCalled()
  })

  it('两个系统的同名操作保留各自身份，切换时清空参数与原输入字段', async () => {
    const data = reactive(createDefaultNodeData('tool', '查询'))
    const picker = await open(data, app.id)
    expect(api.listBusinessSystems).toHaveBeenCalledWith(app, expect.anything())
    await select(0, 11)
    expect(api.loadBusinessCatalog).toHaveBeenCalledWith({ ...app, ...erp }, expect.anything())
    await select(1, query.key)
    expect(data.toolConfig?.businessBinding).toEqual(binding)
    expect(data.toolConfig?.ref).toBe('internal-read:erp:CAPABILITY:query')
    data.toolConfig!.inputMapping = { id: 'params.order' }
    data.inputMapping = { id: 'params.order' }
    data.inputs = [{ id: 'id', source: 'params.order' }]
    data.inputSchema = { id: 'number' }
    await select(0, 12)
    expect(api.loadBusinessCatalog).toHaveBeenLastCalledWith({ ...app, ...wms }, expect.anything())
    expect(data.toolConfig?.businessBinding).toEqual(binding)
    await select(1, query.key)
    expect(data.toolConfig?.businessBinding).toEqual({ ...wms, key: query.key, version: 'b'.repeat(64) })
    expect(data.toolConfig?.ref).toBe('internal-read:wms:CAPABILITY:query')
    expect(data.toolConfig?.inputMapping).toEqual({})
    expect(data.inputMapping).toEqual({})
    expect(data.inputs).toEqual([])
    expect(data.inputSchema).toEqual({})
    const next = canvasToDefinition(base, { version: 2, edges: [], nodes: [
      { id: 'lookup', type: 'tool', position: { x: 0, y: 0 }, data },
    ] })
    expect(next.graphSpec?.nodes[0].inputs).toEqual([])
    expect(next.graphSpec?.nodes[0].config?.inputMapping).toEqual({})
    await picker.findAll('button').find(button => button.text() === '移除绑定')!.trigger('click')
    expect(data.toolConfig?.businessBinding).toBeUndefined()
    expect(data.needsConfiguration).toBe(true)
  })

  it('版本变化时必须重新选择，移除系统授权后仍保留原绑定供核对', async () => {
    const data = reactive(createDefaultNodeData('tool', '查询'))
    data.toolConfig = { businessBinding: binding, inputMapping: { sku: 'params.sku' } }
    api.loadBusinessCatalog.mockResolvedValue({ data: { opened: true, items: [{ ...query, versions: ['d'.repeat(64)] }] } })
    const picker = await open(data, app.id)
    expect(picker.text()).toContain('原授权已失效')
    expect(data.toolConfig.businessBinding).toEqual(binding)
    await select(1, query.key)
    expect(data.toolConfig?.inputMapping).toEqual({})
    expect(data.toolConfig?.businessBinding?.version).toEqual('d'.repeat(64))
    api.listBusinessSystems.mockResolvedValueOnce({ data: [systems[1]] })
    await picker.findAll('button').find(button => button.text() === '重新读取')!.trigger('click')
    await flushPromises()
    expect(picker.text()).toContain('原授权已失效')
    expect(data.toolConfig?.businessBinding?.projectCode).toBe('erp')
  })

  it('切换应用后忽略旧目录，拒绝写入、审批、缺版本和混淆来源', async () => {
    let finish!: (result: unknown) => void
    api.listBusinessSystems.mockReturnValueOnce(new Promise(resolve => { finish = resolve }))
    const panel = await open(reactive(createDefaultNodeData('tool', '查询')), app.id)
    await wrapper.setProps({ workflowId: 'wf-2' })
    await flushPromises()
    finish({ data: [] })
    await flushPromises()
    expect(panel.text()).not.toContain('尚未获得系统授权')
    api.loadBusinessCatalog.mockResolvedValueOnce({ data: { opened: true, items: [
      { ...query, readOnly: false, versions: [version] },
      { ...query, key: 'CAPABILITY:approve', approval: true, versions: [version] },
      { ...query, key: 'CAPABILITY:no-version' },
      { ...query, key: 'HTTP_API:fake', versions: [version] },
    ] } })
    await select(0, 11)
    expect(api.loadBusinessCatalog).toHaveBeenLastCalledWith({ ...erp, kind: 'WORKFLOW', id: 'wf-2' }, expect.anything())
    expect(panel.text()).toContain('没有可绑定的只读操作')
    await select(1, query.key)
    expect(panel.emitted('change')).toBeUndefined()
  })

  it.each(['CAPABILITY:query', 'HTTP_API:query'])('GraphSpec %s 往返仅保留来源、操作与输入，不携带发布凭证', key => {
    const ref = { kind: 'TOOL' as const, projectCode: 'erp', qualifiedName: 'internal-read:erp:' + key }
    const config = { businessBinding: { ...binding, key }, inputMapping: { sku: 'params.sku' } }
    const published = { ...ref, assetType: 'INTERNAL_READ' as const, contractHash: version }
    const data: CanvasNodeData = graphConfigToNodeData('tool', '查询', config, base, published)
    expect(data.toolConfig?.businessBinding).toEqual(config.businessBinding)
    expect(data.inputs?.map(port => port.id)).toEqual(['sku'])
    const saved = canvasNodeToGraphNode({ id: 'lookup', type: 'tool', position: { x: 0, y: 0 }, data }, base)
    expect(saved.config).toEqual(config)
    expect(saved.ref).toEqual(ref)
    const fromDraft: CanvasNodeData = graphConfigToNodeData('tool', '查询', saved.config!, base, saved.ref)
    expect(fromDraft.toolConfig).toEqual(data.toolConfig)
    expect(() => graphConfigToNodeData('tool', '查询', config, base, { ...ref, projectCode: 'wms' })).toThrow('来源标识')
    expect(() => graphConfigToNodeData('tool', '查询', config, base, { ...published, contractHash: 'd'.repeat(64) })).toThrow('来源标识')
    expect(() => graphConfigToNodeData('tool', '查询', { businessBinding: { ...binding, version: '' } }, base, ref)).toThrow('来源标识')
  })
})
