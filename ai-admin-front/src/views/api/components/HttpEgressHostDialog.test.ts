import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'

const mocks = vi.hoisted(() => ({
  list: vi.fn(),
  add: vi.fn(),
  remove: vi.fn(),
}))

vi.mock('@/api/httpEgressHost', () => ({
  listHttpEgressHosts: mocks.list,
  addHttpEgressHost: mocks.add,
  removeHttpEgressHost: mocks.remove,
}))

import HttpEgressHostDialog from './HttpEgressHostDialog.vue'

describe('HttpEgressHostDialog', () => {
  beforeEach(() => {
    mocks.list.mockReset()
    mocks.add.mockReset()
    mocks.remove.mockReset()
    mocks.list.mockResolvedValue({
      data: {
        allowPrivateNetworks: false,
        environmentHosts: ['env.internal'],
        hosts: [
          { id: 1, host: '127.0.0.1', port: 48080, projectCode: 'yudao-erp', note: 'ERP' },
          { id: 2, host: 'erp.local', port: 0, projectCode: '', note: 'Legacy' },
        ],
      },
    })
    mocks.add.mockResolvedValue({ data: { id: 3, host: '127.0.0.1', port: 48080, projectCode: 'yudao-erp' } })
  })

  it('prefills suggested host/port, defaults to project scope, and renders scoped badges', async () => {
    const wrapper = mount(HttpEgressHostDialog, {
      props: {
        modelValue: true,
        suggestedHost: '127.0.0.1',
        suggestedPort: 48080,
        projectCode: 'yudao-erp',
      },
      global: {
        plugins: [ElementPlus],
        stubs: {
          AppDialog: {
            props: ['modelValue', 'title', 'description'],
            template: '<div class="app-dialog-stub"><slot /><slot name="footer" /></div>',
          },
        },
      },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('127.0.0.1:48080')
    expect(wrapper.text()).toContain('仅 yudao-erp')
    expect(wrapper.text()).toContain('全局')
    expect(wrapper.text()).toContain('不限端口')

    await wrapper.find('form.egress-add').trigger('submit.prevent')
    await flushPromises()

    expect(mocks.add).toHaveBeenCalledWith('127.0.0.1', '', {
      port: 48080,
      projectCode: 'yudao-erp',
    })
  })
})
