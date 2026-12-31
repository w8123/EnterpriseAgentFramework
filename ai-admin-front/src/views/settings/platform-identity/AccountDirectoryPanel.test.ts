// @vitest-environment happy-dom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import type { PlatformAccountUserView } from '@/api/platformAuth'
import ProjectMultiSelect from '@/components/ProjectMultiSelect.vue'
import { emptyDirectory } from '../personnel/directory'
import AccountDirectoryPanel from './AccountDirectoryPanel.vue'

const put = vi.hoisted(() => vi.fn().mockResolvedValue({ data: [] }))
vi.mock('@/api/request', () => ({
  controlRequest: { get: vi.fn().mockResolvedValue({ data: { providers: [] } }), put },
}))
vi.mock('@/store/project', () => ({
  useProjectStore: () => ({
    projects: [{ id: 10, projectCode: 'erp', name: '集团 ERP' }, { id: 20, projectCode: null, name: '未分配编码' }],
    projectLabel: (project: { name: string }) => project.name,
  }),
}))

const directory = { ...emptyDirectory(), revision: '17' }
const account = {
  id: 9, username: 'staff', displayName: '测试人员', sourceProvider: 'LOCAL',
  status: 'ACTIVE', activeSessionCount: 0, grants: [],
}
const grant = { roleId: 3, scopeType: 'PROJECT', scopeValue: '10' }
const path = '/api/platform/account-management/users/9/grants'
const options = { headers: { 'X-ReachAI-Directory-Revision': '17' } }

enableAutoUnmount(afterEach)
afterEach(() => {
  put.mockClear()
  document.body.innerHTML = ''
})

async function openPanel(grants: unknown) {
  const wrapper = mount(AccountDirectoryPanel, {
    attachTo: document.body,
    props: {
      accounts: [{ ...account, grants } as PlatformAccountUserView], roles: [], loading: false, directory,
    },
    global: {
      plugins: [ElementPlus],
      stubs: {
        AppDialog: { props: ['modelValue'], template: '<div v-if="modelValue"><slot/><slot name="footer"/></div>' },
        ResourceImpactPanel: true,
      },
    },
  })
  await flushPromises()
  const button = (label: string) => wrapper.findAll('button').find(item => item.text() === label)!
  await button('授权').trigger('click')
  return { wrapper, button }
}

describe('人员目录直接授权', () => {
  it.each([undefined, null, {}, [null], [{ roleId: 3 }]].map(grants => ({ grants })))('拒绝不完整授权快照 $grants', async ({ grants }) => {
    const { wrapper, button } = await openPanel(grants)
    expect(button('授权').element.disabled).toBe(true)
    expect(wrapper.text()).toContain('授权数据不完整')
    expect(wrapper.text()).not.toContain('保存授权')
    expect(put).not.toHaveBeenCalled()
  })

  it('允许编辑真实的空授权', async () => {
    const { wrapper, button } = await openPanel([])
    expect(wrapper.text()).toContain('尚未授权')
    await button('保存授权').trigger('click')
    expect(put).toHaveBeenCalledWith(path, [], options)
  })

  it('保留未解析的数字编码，不会授予同 ID 的其他项目', async () => {
    const { wrapper, button } = await openPanel([grant])
    expect(wrapper.text()).toContain('未知项目: 10')
    await button('保存授权').trigger('click')
    expect(put).toHaveBeenCalledWith(path, [grant], options)
  })

  it.each([
    [{ ...grant, scopeType: 'WORKSPACE', scopeValue: 'team-a' }],
    [{ ...grant, scopeType: 'GLOBAL', scopeValue: '*' }, grant],
  ].map(grants => ({ grants })))('不提交同角色冲突范围，允许明确移除整行 $grants', async ({ grants }) => {
    const { wrapper, button } = await openPanel(grants)
    const conflict = wrapper.get('.grant-item [role="alert"]')
    expect(conflict.text()).toContain('无法保存')
    for (const item of grants) expect(conflict.text()).toContain(item.scopeType + ':' + item.scopeValue)
    expect(wrapper.text()).not.toContain('已显式选择全部项目范围')
    await button('保存授权').trigger('click')
    expect(put).not.toHaveBeenCalled()
    await conflict.get('button[aria-label="删除授权"]').trigger('click')
    await button('保存授权').trigger('click')
    expect(put).toHaveBeenCalledWith(path, [], options)
  })

  it('允许明确删除最后一条授权，并携带目录修订号', async () => {
    const { wrapper, button } = await openPanel([grant])
    await wrapper.get('button[aria-label="删除授权"]').trigger('click')
    await button('保存授权').trigger('click')
    expect(put).toHaveBeenCalledWith(path, [], options)
  })

  it('选中缺少项目编码的选项时不发送部分授权或伪造 ID', async () => {
    const { wrapper, button } = await openPanel([grant])
    wrapper.getComponent(ProjectMultiSelect).vm.$emit('update:modelValue', [20])
    await flushPromises()
    await button('保存授权').trigger('click')
    expect(put).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('保存授权')
  })

  it('拒绝在编辑时丢失快照、停用账号或切换修订的保存', async () => {
    const { wrapper, button } = await openPanel([grant])
    await wrapper.setProps({ accounts: [{ ...account, grants: undefined } as unknown as PlatformAccountUserView] })
    await button('保存授权').trigger('click')
    await wrapper.setProps({ accounts: [{ ...account, status: 'INACTIVE' }] })
    await button('保存授权').trigger('click')
    await wrapper.setProps({ accounts: [account], directory: { ...directory, revision: '18' } })
    await button('保存授权').trigger('click')
    expect(put).not.toHaveBeenCalled()
  })
})
