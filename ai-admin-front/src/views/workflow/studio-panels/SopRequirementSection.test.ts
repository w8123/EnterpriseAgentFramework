import { mount } from '@vue/test-utils'
import ElementPlus, { ElSelect } from 'element-plus'
import { reactive } from 'vue'
import { describe, expect, it } from 'vitest'
import type { WorkflowCanvasSource } from '@/types/agent'
import type { BusinessMethodInfo } from '@/types/businessMethod'
import type { CanvasNodeData } from '@/types/studio'
import { canvasToDefinition, createDefaultNodeData } from '@/utils/studio'
import { graphConfigToNodeData } from '@/utils/studio/fromGraphNode'
import { sopLockReason } from '@/utils/studio/sopRequirement'
import SopRequirementSection from './SopRequirementSection.vue'

const base = { keySlug: 'orders' } satisfies WorkflowCanvasSource

function save(data: CanvasNodeData) {
  return canvasToDefinition(base, {
    version: 2,
    nodes: [{ id: 'step', type: data.kind, position: { x: 30, y: 30 }, data }],
    edges: [],
  })
}

describe('智能执行的节点约束', () => {
  it('持久化到 GraphSpec，旧节点未编辑时保留缺省，画布布局不保存约束', async () => {
    const data = reactive(createDefaultNodeData('template', '订单摘要'))
    const wrapper = mount(SopRequirementSection, { props: { data, tools: [] }, global: { plugins: [ElementPlus] } })
    expect(save(data).graphSpec?.nodes[0].config?.sopRequirement).toBeUndefined()
    expect(wrapper.get('summary').text()).toContain('建议执行')
    const select = wrapper.getComponent(ElSelect)
    select.vm.$emit('update:modelValue', 'REQUIRED')
    const output = save(data)
    expect(output.canvasJson).not.toContain('sopRequirement')
    const config = output.graphSpec!.nodes[0].config!
    expect(config.sopRequirement).toBe('REQUIRED')
    expect(graphConfigToNodeData('template', '订单摘要', config, base).sopRequirement).toBe('REQUIRED')
    await wrapper.setProps({ data: reactive(createDefaultNodeData('approval', '经理审批')) })
    expect(select.props('disabled')).toBe(true)
    select.vm.$emit('update:modelValue', 'RECOMMENDED')
    expect(wrapper.get('summary').text()).toContain('固定执行')
    expect(wrapper.props('data').sopRequirement).toBeUndefined()
    wrapper.unmount()
  })

  it('改绑业务读取后保留绑定、输入与输出别名，锁定并移除旧节点约束', () => {
    const data = createDefaultNodeData('tool', '查询库存')
    data.sopRequirement = 'REQUIRED'
    const businessBinding = { projectId: 12, projectCode: 'wms', key: 'CAPABILITY:query', version: 'b'.repeat(64) }
    const inputMapping = { sku: 'params.sku' }
    data.toolConfig = { businessBinding, inputMapping }
    expect(sopLockReason(data, [])).toBeTruthy()
    expect(save(data).graphSpec!.nodes[0].config).toEqual({ businessBinding, inputMapping, outputAlias: 'tool_output' })
    data.outputAlias = ''
    expect(save(data).graphSpec!.nodes[0].config).toEqual({ businessBinding, inputMapping })
  })

  it('写入、审批、API、调用工具的模型与强制证据节点不可降低约束', () => {
    const llm = createDefaultNodeData('llm', '模型')
    llm.llmConfig!.agentTools = ['get_order']
    const knowledge = createDefaultNodeData('knowledge', '检索')
    knowledge.knowledgeConfig!.evidencePolicy = 'REQUIRED'
    const api = createDefaultNodeData('tool', 'API')
    api.toolConfig!.httpApiAssetId = 17
    for (const data of [llm, knowledge, api, createDefaultNodeData('approval', '确认'), createDefaultNodeData('knowledgeWrite', '写入')]) {
      data.sopRequirement = 'RECOMMENDED'
      expect(sopLockReason(data, [])).toBeTruthy()
      expect(save(data).graphSpec?.nodes[0].config?.sopRequirement).toBe('FIXED')
    }
  })

  it('只允许当前范围中可核验的只读方法，修改后不会从旧工具扩展字段恢复过期约束', () => {
    const data: CanvasNodeData = graphConfigToNodeData('tool', '查询订单', { sopRequirement: 'FIXED' }, base,
      { kind: 'TOOL', assetId: 4, projectCode: 'orders', qualifiedName: 'orders:get', acceptedRevisionId: 9 })
    const method = { qualifiedName: 'orders:get', status: 'ACCEPTED', enabled: true, sourceAvailability: 'READY',
      projectCode: 'orders', assetId: 4, acceptedRevisionId: 9, sideEffect: 'READ_ONLY' } as BusinessMethodInfo
    expect(sopLockReason(data, [])).toBeTruthy()
    expect(sopLockReason(data, [method], true)).toBeTruthy()
    expect(sopLockReason(data, [{ ...method, sideEffect: 'WRITE' }])).toBeTruthy()
    expect(sopLockReason(data, [{ ...method, acceptedRevisionId: 10 }])).toBeTruthy()
    expect(sopLockReason(data, [method])).toBe('')
    expect(data.toolConfig?.runtimeConfigExtras?.sopRequirement).toBeUndefined()
    data.sopRequirement = 'REQUIRED'
    expect(save(data).graphSpec?.nodes[0].config?.sopRequirement).toBe('REQUIRED')
  })
})
