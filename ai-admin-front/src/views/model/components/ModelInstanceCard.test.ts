import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import type { ModelInstance } from '@/types/model'
import ModelInstanceCard from './ModelInstanceCard.vue'

const base: ModelInstance = {
  id: 'm', name: 'vision-1', modelName: 'vision-1', modelType: 'LLM', provider: 'custom',
  providerAccountName: '研发账号', status: 'ACTIVE', lastTestStatus: 'UNKNOWN',
  capabilities: ['chat'], protocol: 'OPENAI_COMPATIBLE', connection: {}, apiKeyConfigured: true,
  defaultOptions: {}, paramsSchema: null,
  references: { agents: [{ id: 'x', name: '客服助手' }], workflows: [], incomplete: false },
}
function render(patch: Partial<ModelInstance> = {}, editable = true) {
  return mount(ModelInstanceCard, {
    props: { instance: { ...base, ...patch }, editable },
    global: { stubs: {
      ModelProviderIcon: true, ElIcon: true,
      LiquidGlassButton: { template: '<button><slot /></button>' },
      LiquidGlassDropdown: { template: '<div><slot /><slot name="dropdown" /></div>' },
      ElDropdownMenu: { template: '<menu><slot /></menu>' },
      ElDropdownItem: { template: '<button><slot /></button>' },
      ElPopover: { template: '<div><slot name="reference" /><slot /></div>' },
      ElTooltip: { inheritAttrs: false, template: '<slot />' },
    } },
  })
}

describe('模型实例摘要', () => {
  it('only offers registration for explicitly unregistered models', async () => {
    const card = render()
    await card.setProps({ canRegister: true })
    expect(card.text()).not.toContain('登记独立授权')
    await card.setProps({ instance: { ...base, resourceRegistered: true, resourceActions: [] } })
    expect(card.get('.scope').text()).toBe('独立授权')
    expect(card.text()).not.toContain('登记独立授权')
    await card.setProps({ instance: { ...base, resourceRegistered: false } })
    expect(card.text()).toContain('登记独立授权')
    await card.setProps({ canRegister: false })
    expect(card.text()).not.toContain('登记独立授权')
  })

  it('名称打开详情，调试直接进入调试台，测试与启停留在菜单中', async () => {
    const card = render()
    await card.get('.model-name').trigger('click')
    await card.get('.debug-btn').trigger('click')
    expect(card.emitted('manage')).toEqual([[base]])
    expect(card.emitted('debug')).toEqual([[base]])
    expect(card.get('.test-line').text()).not.toContain('立即测试')
    expect(card.findAll('menu button').map(button => button.text())).toEqual(['管理', '立即测试', '能力检测', '停用'])
    expect(card.emitted('test')).toBeUndefined()
    expect(card.emitted('toggle')).toBeUndefined()
    const dedicated = render({ capabilityMode: 'DECISION' })
    expect(dedicated.find('.debug-btn').exists()).toBe(false)
    expect(dedicated.find('.test-action').exists()).toBe(false)
    expect(dedicated.text()).not.toContain('能力检测')
  })

  it('合并重复标识，未测试时隐藏空字段，保留直接引用和查询入口', async () => {
    const card = render({ updatedAt: '2026-12-20 17:08:31' })
    expect(card.text().match(/vision-1/g)).toHaveLength(1)
    expect(card.text()).not.toContain('2026')
    expect(card.find('time').exists()).toBe(false)
    expect(card.text()).toContain('尚未测试')
    expect(card.get('.reference-button').text()).toBe('1 个 Agent · 0 个工作流')
    expect(card.text()).toContain('客服助手')
    await card.get('.test-action').trigger('click')
    expect(card.emitted('test')).toHaveLength(1)
  })

  it('测试结果与视觉验证分开显示，折叠更多能力', () => {
    const card = render({ name: '图文助手', lastTestStatus: 'SUCCESS',
      lastTestAt: '2026-12-18T18:30:55', lastTestLatencyMs: 0,
      capabilities: ['vision', 'tools', 'schema', 'stream', 'chat'], capabilityTests: { 'vision-check': 'OK' } })
    expect(card.get('.model-id').text()).toBe('vision-1')
    expect(card.get('.test-line').text()).toContain('0 ms')
    expect(card.get('time').text()).toBe('12/18 18:30')
    expect(card.get('.verified').text()).toBe('✓ 图片理解')
    expect(card.get('.extra').text()).toBe('+1')
    expect(card.get('.extra').attributes('aria-label')).toContain('严格 JSON Schema')
  })

  it('失败不展示原始厂商响应，无权限或查询异常不冒充零', () => {
    const card = render({ lastTestStatus: 'FAILED', lastTestError: 'custom upstream private payload',
      references: { incomplete: false, workflows: [{ id: 'w', name: '业务审批' }] } }, false)
    expect(card.find('.test-error').exists()).toBe(true)
    expect(card.text()).not.toContain('private payload')
    expect(card.get('.reference-button').text()).toBe('1 个工作流')
    expect(card.text()).toContain('无权查看 Agent')
    expect(card.text()).not.toContain('停用')
    expect(card.find('.test-action').exists()).toBe(false)
    expect(render({ references: { incomplete: true, workflows: [], agents: [] } })
      .get('.reference-button').text()).toContain('未完全核实')
    expect(render({ references: undefined }).get('.reference-button').text()).toBe('引用暂不可用')
  })

  it('录音测试进入调试台，归档后只能查看', async () => {
    const card = render({ modelType: 'ASR' })
    await card.get('.test-action').trigger('click')
    expect(card.emitted('debug')).toHaveLength(1)
    expect(card.emitted('test')).toBeUndefined()
    const archived = render({ status: 'ARCHIVED' })
    expect(archived.get('.action-buttons').text()).toBe('查看详情')
    expect(archived.find('.test-action').exists()).toBe(false)
  })
})
