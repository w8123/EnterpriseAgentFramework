// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElMessageBox } from 'element-plus'
import type { PlatformPermissionView, PlatformRoleManagementView } from '@/api/platformAuth'
import RolePermissionPanel from './RolePermissionPanel.vue'

const api = vi.hoisted(() => ({ create: vi.fn(), update: vi.fn() }))
vi.mock('@/api/platformAuth', () => ({ createPlatformRole: api.create, updatePlatformRole: api.update }))

const permissions: PlatformPermissionView[] = [
  {
    id: 1,
    permissionCode: 'platform:admin',
    permissionName: '管理平台',
    resourceType: 'PLATFORM',
    action: 'ADMIN',
    reservedForSystemRole: true,
  },
  {
    id: 2,
    permissionCode: 'platform:read',
    permissionName: '查看项目与业务能力',
    resourceType: 'PROJECT',
    action: 'READ',
    reservedForSystemRole: false,
  },
  {
    id: 3,
    permissionCode: 'knowledge:read',
    permissionName: '查看知识库',
    resourceType: 'KNOWLEDGE',
    action: 'READ',
    reservedForSystemRole: false,
  },
  {
    id: 4,
    permissionCode: 'knowledge:write',
    permissionName: '维护知识库',
    resourceType: 'KNOWLEDGE',
    action: 'WRITE',
    reservedForSystemRole: false,
  },
  {
    id: 5,
    permissionCode: 'a2a-hub:task:operate',
    permissionName: '操作 A2A 任务',
    resourceType: 'A2A_TASK',
    action: 'OPERATE',
    reservedForSystemRole: false,
  },
  {
    id: 6,
    permissionCode: 'vendor:test',
    permissionName: '扩展权限',
    resourceType: 'VENDOR_EXTENSION',
    reservedForSystemRole: false,
  },
  {
    id: 7,
    permissionCode: 'project:member:manage',
    permissionName: '管理项目成员与自动授权',
    resourceType: 'PROJECT',
    action: 'MANAGE_MEMBERS',
    reservedForSystemRole: true,
  },
]

const roles: PlatformRoleManagementView[] = [
  {
    id: 1,
    roleCode: 'PLATFORM_ADMIN',
    roleName: '平台管理员',
    roleKind: 'SYSTEM',
    status: 'ACTIVE',
    permissionIds: [1, 2, 3, 4, 5, 7],
    permissionCodes: [],
    userCount: 1,
    grantCount: 1,
  },
  {
    id: 2,
    roleCode: 'PROJECT_ADMIN',
    roleName: '项目管理员',
    description: '仅在受委派的业务系统内维护成员、团队授权规则与项目配置',
    roleKind: 'SYSTEM',
    status: 'ACTIVE',
    permissionIds: [2, 7],
    permissionCodes: ['platform:read', 'project:member:manage'],
    userCount: 2,
    grantCount: 3,
  },
  {
    id: 3,
    roleCode: 'READER',
    roleName: '知识库读者',
    roleKind: 'CUSTOM',
    status: 'ACTIVE',
    permissionIds: [3],
    permissionCodes: ['knowledge:read'],
    userCount: 0,
    grantCount: 0,
  },
]

let wrapper: ReturnType<typeof mount>

function start() {
  wrapper = mount(RolePermissionPanel, {
    attachTo: document.body,
    props: { roles, permissions, loading: false },
    global: {
      plugins: [ElementPlus],
      stubs: {
        LiquidGlassLayer: true,
        LiquidGlassDropdownSurface: true,
      },
    },
  })
  return wrapper
}

function button(text: string) {
  const result = wrapper.findAll('button').find((item) => item.text().trim() === text)
  if (!result) throw new Error(`Missing button: ${text}`)
  return result
}

function listRow(code: string) {
  const result = wrapper
    .findAll('.permission-row')
    .find((item) => item.find('.permission-code').text() === code)
  if (!result) throw new Error(`Missing permission: ${code}`)
  return result
}

async function switchToDetailList() {
  await button('分类明细').trigger('click')
}

beforeEach(() => {
  vi.clearAllMocks()
  api.create.mockImplementation(async (body) => ({ data: { ...roles[2], ...body, id: 9 } }))
  api.update.mockResolvedValue({ data: roles[2] })
})

afterEach(() => {
  vi.restoreAllMocks()
  wrapper?.unmount()
  document.body.innerHTML = ''
})

describe('role permission matrix and workbench', () => {
  it('renders categorized read-only matrix for system roles including PROJECT_ADMIN project-only metadata', async () => {
    start()
    expect(wrapper.text()).toContain('系统预置 · 只读')
    expect(wrapper.text()).toContain('仅平台全局')
    expect(wrapper.findAll('input[type="checkbox"]')).toHaveLength(0)
    expect(wrapper.find('.selected-summary').text()).toBe('已包含 6 / 7 项')

    // Categories are explicitly rendered in the matrix
    expect(wrapper.text()).toContain('项目与业务能力')
    expect(wrapper.text()).toContain('AI 资产与编排')
    expect(wrapper.text()).toContain('开放协议与业务接入')
    expect(wrapper.text()).toContain('平台资源与安全合规')
    expect(wrapper.text()).toContain('扩展与其他权限')
    expect(wrapper.findAll('.permission-matrix-table').length).toBe(1)

    // Switch to built-in PROJECT_ADMIN: read-only, project-only scope constraint, no editable controls
    await wrapper.findAll('.role-item')[1].trigger('click')
    expect(wrapper.get('.role-title').text()).toBe('项目管理员')
    expect(wrapper.text()).toContain('系统预置 · 只读')
    expect(wrapper.text()).toContain('仅项目范围')
    expect(wrapper.text()).toContain('仅限授权到指定业务系统项目范围')
    expect(wrapper.findAll('input[type="checkbox"]')).toHaveLength(0)
    expect(wrapper.findAll('button').some((item) => item.text().trim() === '保存角色变更')).toBe(false)
  })

  it('shows independent scope only for eligible custom permissions', async () => {
    start()
    await wrapper.findAll('.role-item')[2].trigger('click')
    expect(wrapper.text()).toContain('项目 / 全局 / 独立资源')
    await wrapper.setProps({ roles: [...roles.slice(0, 2), { ...roles[2], permissionCodes: ['platform:read'], permissionIds: [2] }] })
    expect(wrapper.text()).not.toContain('独立资源')
  })

  it('confirms existing grants when editing an already inactive role and honors cancellation', async () => {
    const confirm = vi.spyOn(ElMessageBox, 'confirm').mockRejectedValueOnce('cancel')
      .mockResolvedValueOnce('confirm' as Awaited<ReturnType<typeof ElMessageBox.confirm>>)
    start()
    const role = { ...roles[2], status: 'INACTIVE', userCount: 1, grantCount: 2 }
    await wrapper.setProps({ roles: [role] })
    await button('保存角色变更').trigger('click')
    await flushPromises()
    expect(confirm).toHaveBeenCalledWith(expect.stringContaining('2 条授权涉及 1 个账号'), '确认停用角色', expect.anything())
    expect(api.update).not.toHaveBeenCalled()
    await button('保存角色变更').trigger('click')
    await flushPromises()
    expect(api.update).toHaveBeenCalledWith(3, expect.objectContaining({ status: 'INACTIVE', acknowledgeAssignedUsers: true }))
  })

  it('supports matrix row bulk toggle, category filtering, and reserved permission protection on custom roles', async () => {
    start()
    await wrapper.findAll('.role-item')[2].trigger('click')
    expect(wrapper.get('.role-title').text()).toBe('知识库读者')

    // System-reserved platform:admin in special block is disabled
    expect(listRow('platform:admin').get('input[type="checkbox"]').attributes('disabled')).toBeDefined()
    expect(listRow('platform:admin').find('.permission-status').text()).toContain('仅限系统')

    // Click module name in matrix ("知识库与文档") to select whole module row (knowledge:read + knowledge:write)
    const knowledgeRowBtn = wrapper
      .findAll('.module-bulk-btn')
      .find((item) => item.text().includes('知识库与文档'))!
    await knowledgeRowBtn.trigger('click')

    // Filter matrix by category pill ("项目与业务能力") and toggle whole category
    const projectCategoryPill = wrapper
      .findAll('.category-pill')
      .find((item) => item.text().includes('项目与业务能力'))!
    await projectCategoryPill.trigger('click')
    expect(wrapper.findAll('.matrix-category-band')).toHaveLength(1)
    await wrapper.get('.category-toggle-btn').trigger('click')

    await button('保存角色变更').trigger('click')
    await flushPromises()
    expect(api.update).toHaveBeenCalledWith(
      3,
      expect.objectContaining({
        permissionIds: expect.arrayContaining([3, 4, 2]),
      }),
    )
    const updatedIds: number[] = api.update.mock.calls[0][1].permissionIds
    expect(updatedIds).not.toContain(1)
    expect(updatedIds).not.toContain(7)
    expect(wrapper.emitted('changed')).toHaveLength(1)
  })

  it('copies a built-in role excluding reserved permissions, blocks reserved PROJECT_ADMIN code, and creates custom role', async () => {
    start()
    await wrapper.get('button[aria-label="复制当前角色为自定义角色"]').trigger('click')
    expect(wrapper.get('.role-title').text()).toBe('新建自定义角色')
    expect(wrapper.find('.selected-summary').text()).toBe('已包含 4 / 7 项')

    // Attempting to use reserved code PROJECT_ADMIN is rejected
    await wrapper.get('input[placeholder="例如 DATA_ANALYST"]').setValue('project_admin')
    await button('创建角色').trigger('click')
    await flushPromises()
    expect(api.create).not.toHaveBeenCalled()

    // Valid custom code succeeds
    await wrapper.get('input[placeholder="例如 DATA_ANALYST"]').setValue('team_coordinator')
    await wrapper.get('input[placeholder="例如 数据分析师"]').setValue('团队协调员')
    await button('创建角色').trigger('click')
    await flushPromises()

    expect(api.create).toHaveBeenCalledWith(
      expect.objectContaining({
        roleCode: 'TEAM_COORDINATOR',
        roleName: '团队协调员',
        permissionIds: [2, 3, 4, 5],
        status: 'ACTIVE',
      }),
    )
    expect(wrapper.get('.role-title').text()).toBe('团队协调员')
  })

  it('compares permissions between two roles and filters diffs', async () => {
    start()
    const compareSelect = wrapper.find('.compare-role-select').findComponent({ name: 'ElSelect' })
    compareSelect.vm.$emit('update:modelValue', 2)
    await flushPromises()

    expect(wrapper.text()).toContain('与「项目管理员」权限对比')
    // PLATFORM_ADMIN has [1, 2, 3, 4, 5, 7]; PROJECT_ADMIN has [2, 7] -> 4 diffs ([1, 3, 4, 5])
    expect(wrapper.find('.selected-summary').text()).toContain('4')
    expect(wrapper.findAll('.compare-table tbody tr')).toHaveLength(4)

    await button('退出对比').trigger('click')
    expect(wrapper.findAll('.compare-table')).toHaveLength(0)
    expect(wrapper.findAll('.permission-matrix-table')).toHaveLength(1)
  })

  it('preserves collapsible categorized detail list view, domain search, and filtered bulk creation', async () => {
    start()
    await switchToDetailList()

    const firstGroup = wrapper.find('.group-disclosure')
    await firstGroup.trigger('click')
    expect(firstGroup.attributes('aria-expanded')).toBe('false')
    await button('全部收起').trigger('click')
    expect(wrapper.findAll('.permission-rows').every((group) => !group.isVisible())).toBe(true)

    await wrapper.setProps({
      permissions: [
        ...permissions,
        {
          id: 8,
          permissionCode: 'a2a-hub:credential:manage',
          permissionName: '管理 A2A 凭证',
          resourceType: 'A2A_CREDENTIAL',
          reservedForSystemRole: false,
        },
      ],
    })

    await wrapper.get('input[aria-label="搜索权限"]').setValue('A2A 互联')
    expect(wrapper.findAll('.permission-group')).toHaveLength(1)
    expect(wrapper.find('.group-disclosure').attributes('aria-expanded')).toBe('true')
    expect(wrapper.findAll('.permission-row')).toHaveLength(2)

    await wrapper.get('input[aria-label="搜索权限"]').setValue('A2A_CREDENTIAL')
    expect(wrapper.findAll('.permission-row')).toHaveLength(1)
    expect(wrapper.get('.permission-code').text()).toBe('a2a-hub:credential:manage')

    await wrapper.get('input[aria-label="搜索权限"]').setValue('没有此权限')
    expect(wrapper.text()).toContain('没有符合当前筛选条件的权限项')

    // Filtered bulk creation
    await wrapper.get('button[aria-label="新建自定义角色"]').trigger('click')
    await wrapper.get('input[placeholder="例如 DATA_ANALYST"]').setValue('report_viewer')
    await wrapper.get('input[placeholder="例如 数据分析师"]').setValue('报表查看员')
    await wrapper.get('input[aria-label="搜索权限"]').setValue('知识库')
    await button('全选筛选结果').trigger('click')
    await button('创建角色').trigger('click')
    await flushPromises()

    expect(api.create).toHaveBeenCalledWith(
      expect.objectContaining({
        roleCode: 'REPORT_VIEWER',
        roleName: '报表查看员',
        permissionIds: [3, 4],
        status: 'ACTIVE',
      }),
    )
  })
})
