// @vitest-environment happy-dom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import BusinessUserDirectory from '../BusinessUserDirectory.vue'

const api = vi.hoisted(() => ({ get: vi.fn(), post: vi.fn().mockResolvedValue({}) }))
const actor = vi.hoisted(() => ({ value: { permissions: [] as string[] } }))
vi.mock('@/api/request', () => ({ controlRequest: api }))
vi.mock('@/auth/platformSession', () => ({ platformSessionUser: actor }))

const user = { id: 7, tenantId: 'default', displayName: '测试人员', globalUserId: 'u7', status: 'ACTIVE' }
const identity = {
  id: 11, tenantId: 'default', businessUserId: 7, appId: 'erp', externalUserId: 'staff',
  externalUserName: '测试人员', deptId: 'D01', deptName: '原部门', status: 'DISABLED',
  roles: [
    { id: 21, roleCode: 'APPROVER', roleName: '审批人', source: 'BUSINESS_SYSTEM_SYNC', status: 'DISABLED' },
    { id: 22, roleCode: 'READER', roleName: '读者', source: 'MANUAL', status: 'ACTIVE' },
  ],
}
const path = '/api/platform/business-users/7/identities'

enableAutoUnmount(afterEach)
afterEach(() => {
  vi.clearAllMocks()
  document.body.innerHTML = ''
})

async function openDrawer(row: unknown = identity, manage = true) {
  actor.value.permissions = manage ? ['identity:business-user:manage'] : []
  api.get.mockImplementation(async (url: string) => ({
    data: url === path ? [row] : { records: [user], total: 1 },
  }))
  const wrapper = mount(BusinessUserDirectory, {
    attachTo: document.body,
    global: {
      plugins: [ElementPlus],
      stubs: {
        AppDialog: true, MemoryIdentityAdmin: true, PageHeader: true,
        AppDrawer: { props: ['modelValue'], template: '<div v-if="modelValue"><slot/></div>' },
      },
    },
  })
  const button = (label: string) => wrapper.findAll('button').find(item => item.text() === label)!
  await flushPromises()
  await button(manage ? '身份映射' : '查看映射').trigger('click')
  await flushPromises()
  return { wrapper, button }
}

describe('业务用户外部身份映射', () => {
  it('只改部门时省略原角色并保留停用状态', async () => {
    const { wrapper, button } = await openDrawer()
    await button('编辑').trigger('click')
    await wrapper.get('input[placeholder="部门名称"]').setValue('研发部')
    await button('保存映射').trigger('click')
    expect(api.post).toHaveBeenCalledWith(path, {
      id: 11, appId: 'erp', externalUserId: 'staff', externalUserName: '测试人员',
      deptId: 'D01', deptName: '研发部', status: 'DISABLED',
    })
    expect(api.post.mock.calls[0][1]).not.toHaveProperty('roles')
  })

  it.each([
    { raw: 'READER， APPROVER, READER', expected: undefined },
    { raw: '', expected: [] },
    { raw: 'APPROVER, WRITER，WRITER', expected: ['APPROVER', 'WRITER'] },
  ])('区分角色重排、清空和修改 $raw', async ({ raw, expected }) => {
    const { wrapper, button } = await openDrawer()
    await button('编辑').trigger('click')
    await wrapper.get('input[placeholder^="多个角色"]').setValue(raw)
    await button('保存映射').trigger('click')
    expect(api.post).toHaveBeenCalledTimes(1)
    expect(api.post.mock.calls[0][1].roles).toEqual(expected)
  })

  it('换绑需明确确认，不把原身份角色默认交给新身份', async () => {
    const { wrapper, button } = await openDrawer()
    await button('编辑').trigger('click')
    await wrapper.get('input[placeholder="bzsdk / portal"]').setValue('crm')
    expect(wrapper.get<HTMLInputElement>('input[placeholder^="新身份"]').element.value).toBe('')
    await button('保存映射').trigger('click')
    expect(api.post).not.toHaveBeenCalled()
    await wrapper.get('.identity-form input[type="checkbox"]').setValue(true)
    await button('保存映射').trigger('click')
    expect(api.post).toHaveBeenCalledWith(path, expect.objectContaining({ id: 11, appId: 'crm', roles: [] }))
  })

  it.each([{ roles: undefined }, { status: '' }, { tenantId: 'other' }, { businessUserId: 8 }])(
    '不允许编辑不完整或不属于本人的映射 %j', async patch => {
      const { wrapper, button } = await openDrawer({ ...identity, ...patch })
      expect(button('编辑').element.disabled).toBe(true)
      expect(wrapper.text()).toContain('映射数据不完整')
      expect(api.post).not.toHaveBeenCalled()
    },
  )

  it('查看权限不显示编辑或保存入口', async () => {
    const { wrapper } = await openDrawer(identity, false)
    expect(wrapper.text()).toContain('erp:staff')
    expect(wrapper.text()).not.toContain('保存映射')
    expect(wrapper.text()).not.toContain('编辑')
    expect(api.post).not.toHaveBeenCalled()
  })
})
