import { flushPromises, mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import type { ModelInstance } from '@/types/model'
import ModelCapabilityDialog from './ModelCapabilityDialog.vue'

const post = vi.hoisted(() => vi.fn())
vi.mock('@/api/request', () => ({ modelRequest: { post } }))

async function open() {
  post.mockReset()
  const model = (id: string, props: Partial<ModelInstance> = {}) => ({
    id, name: id, modelType: 'LLM', status: 'ACTIVE', providerAccountId: 'shared', ...props,
  } as ModelInstance)
  const wrapper = mount(ModelCapabilityDialog, {
    props: {
      modelValue: false,
      items: [model('a'), model('b', { capabilitySources: { vision: 'DISABLED' } }),
        model('off', { status: 'DISABLED' }), model('special', { capabilityMode: 'DECISION' }),
        model('old', { status: 'ARCHIVED' }), model('media', { modelType: 'ASR' })],
    },
    global: { stubs: {
      AppDialog: { template: '<div><slot/><slot name="footer"/></div>' },
      LiquidGlassButton: { template: '<button><slot/></button>' },
      ElRadioGroup: { template: '<div class="mode" @click="$emit(\'update:modelValue\', \'verify\')"><slot/></div>' },
      ElRadioButton: true, ElSelect: true, ElOption: true, ElCheckbox: true,
      ElCheckboxGroup: { name: 'ElCheckboxGroup', template: '<div class="options" @click="$emit(\'update:modelValue\', [\'vision\',\'tools\'])"/>' },
    } },
  })
  await wrapper.setProps({ modelValue: true })
  const click = (text: string) => wrapper.findAll('button').find(b => b.text().startsWith(text))!.trigger('click')
  return { wrapper, click }
}

describe('单个和批量能力检测', () => {
  it('按账号合并查询，打开面板和选中实例不会调用上游', async () => {
    const { wrapper, click } = await open()
    expect(wrapper.text()).toContain('已选 3 个')
    expect(post).not.toHaveBeenCalled()
    post.mockResolvedValue({ data: { message: '匹配本地目录' } })
    await click('识别能力')
    await flushPromises()
    expect(post).toHaveBeenCalledTimes(1)
    expect(post.mock.calls[0][0]).toContain('/discover-capabilities')
    expect(wrapper.text()).toContain('匹配本地目录')
    expect(wrapper.emitted('refresh')).toHaveLength(1)
  })

  it('跳过禁用能力，隔离失败并且只传实例和验证项', async () => {
    const { wrapper, click } = await open()
    await wrapper.get('.mode').trigger('click')
    await click('全选当前范围')
    await wrapper.get('.options').trigger('click')
    expect(wrapper.text()).toContain('预计发起 3 次')
    expect(post).not.toHaveBeenCalled()
    post.mockRejectedValueOnce(new Error('请求超时')).mockResolvedValue({})
    await click('确认验证')
    await flushPromises()
    expect(post.mock.calls.map(([url, body]) => [url, body])).toEqual([
      ['/chat/probe', { modelInstanceId: 'a', operation: 'vision' }],
      ['/chat/probe', { modelInstanceId: 'a', operation: 'verify-tools' }],
      ['/chat/probe', { modelInstanceId: 'b', operation: 'verify-tools' }],
    ])
    expect(wrapper.text()).toContain('1 项需复核')
    expect(wrapper.text()).toContain('请求超时')
  })

  it('disables parallel verification when tools are disabled', async () => {
    const { wrapper } = await open()
    await wrapper.setProps({ items: [{ ...wrapper.props('items')[0], capabilitySources: { tools: 'DISABLED' } }] })
    await wrapper.get('.mode').trigger('click')
    wrapper.findComponent({ name: 'ElCheckboxGroup' }).vm.$emit('update:modelValue', ['parallel'])
    await flushPromises()
    expect(wrapper.text()).toContain('预计发起 0 次')
    expect(post).not.toHaveBeenCalled()
  })

  it('停止后不再提交剩余验证', async () => {
    const { wrapper, click } = await open()
    await wrapper.get('.mode').trigger('click')
    await click('全选当前范围')
    await wrapper.get('.options').trigger('click')
    let done!: () => void
    post.mockImplementation(() => new Promise<void>(resolve => { done = resolve }))
    await click('确认验证')
    await click('停止后续请求')
    done()
    await flushPromises()
    expect(post).toHaveBeenCalledTimes(1)
    expect(wrapper.text()).toContain('已停止 1 / 3')
  })
})
