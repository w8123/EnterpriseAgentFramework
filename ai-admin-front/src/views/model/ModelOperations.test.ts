import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus, { ElMessage } from 'element-plus'
import ModelOperations from './ModelOperations.vue'

const http = vi.hoisted(() => ({ get: vi.fn(), put: vi.fn() }))
vi.mock('@/api/request', () => ({ modelRequest: http }))
vi.mock('@/api/model', () => ({ getModelInstances: vi.fn().mockResolvedValue({ data: [] }) }))

let wrapper: VueWrapper
const currentLimit = {
  projectCode: 'AGENT:Aa_1', perMinute: 12, tokensPerMinute: 0, concurrentCalls: 0,
  dailyCalls: 0, monthlyBudget: 10.2, currency: 'CNY', actionMode: 'BLOCK',
}
async function click(text: string) {
  const button = wrapper.findAll('button').find(item => item.text() === text)
  if (!button) throw new Error('找不到按钮 ' + text)
  await button.trigger('click')
  await flushPromises()
}
beforeEach(async () => {
  vi.clearAllMocks()
  http.get.mockResolvedValue({ data: { rows: [], limits: [currentLimit] } })
  http.put.mockResolvedValue({ data: {} })
  wrapper = mount(ModelOperations, {
    global: {
      plugins: [ElementPlus],
      stubs: {
        PageHeader: { template: '<header><slot name="actions" /></header>' },
        AppDrawer: { props: ['modelValue'], template: '<section v-if="modelValue"><slot /></section>' },
        LiquidGlassPage: { template: '<main><slot /></main>' },
        LiquidGlassButton: { template: '<button><slot /></button>' },
      },
    },
  })
  await flushPromises()
})
afterEach(() => { wrapper.unmount(); vi.restoreAllMocks() })

describe('独立应用模型预算', () => {
  it('原样读取和提交区分大小写的智能体 ID', async () => {
    await click('修改')
    expect(wrapper.get<HTMLInputElement>('input[aria-label="限额对象"]').element.value).toBe('AGENT:Aa_1')
    expect(wrapper.get('[role=note]').text()).toContain('BLOCK')
    expect(wrapper.get('[role=note]').text()).toContain('WARN')
    await click('保存限额')
    expect(http.put).toHaveBeenCalledWith('/catalog/governance', currentLimit)
    expect(http.get).toHaveBeenCalledTimes(2)
  })
  it('拒绝非规范前缀和空 ID，保存后回查工作流预算', async () => {
    await click('设置限额')
    const input = wrapper.get('input[aria-label="限额对象"]')
    for (const invalid of ['workflow:AbC', 'AGENT:', 'WORKFLOW:foo/bar']) {
      await input.setValue(invalid)
      await click('保存限额')
      expect(http.put).not.toHaveBeenCalled()
    }
    const projectCode = 'WORKFLOW:AbC_1'
    await input.setValue(projectCode)
    const fields = wrapper.findAllComponents({ name: 'ElInputNumber' })
    const mode = wrapper.findAllComponents({ name: 'ElRadioGroup' })[1]
    fields[3].vm.$emit('update:modelValue', 5)
    await click('保存限额')
    expect(http.put).not.toHaveBeenCalled()
    fields[3].vm.$emit('update:modelValue', 0)
    fields[1].vm.$emit('update:modelValue', 100)
    fields[4].vm.$emit('update:modelValue', 1)
    mode.vm.$emit('update:modelValue', 'BLOCK')
    await click('保存限额')
    expect(http.put).not.toHaveBeenCalled()
    fields[3].vm.$emit('update:modelValue', 5)
    await flushPromises()
    const warning = vi.spyOn(ElMessage, 'warning').mockImplementation(() => undefined as never)
    await click('保存限额')
    expect(http.put).toHaveBeenCalledWith('/catalog/governance', expect.objectContaining({ projectCode, actionMode: 'BLOCK', dailyCalls: 5 }))
    expect(http.get).toHaveBeenCalledTimes(2)
    expect(warning).toHaveBeenCalledWith(expect.stringContaining('无法核实'))
  })
})
