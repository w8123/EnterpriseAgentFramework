// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, reactive, ref } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import type { PlatformRoleManagementView } from '@/api/platformAuth'
import type { ScanProject } from '@/types/scanProject'
import {
  editorRowsToCommands,
  grantsToEditorRows,
  type PlatformGrantEditorRow,
} from '@/utils/platformUserGrants'
import PlatformGrantEditor from './PlatformGrantEditor.vue'

const projects: ScanProject[] = [
  {
    id: 10,
    name: '集团 ERP',
    projectCode: 'erp',
    baseUrl: 'http://erp.local',
    contextPath: '/',
    apiCount: 4,
    status: 'scanned',
  },
  {
    id: 20,
    name: '合同管理系统',
    projectCode: 'contract',
    baseUrl: 'http://contract.local',
    contextPath: '/',
    apiCount: 6,
    status: 'scanned',
  },
]

const storeMock = vi.hoisted(() => ({
  store: null as any,
}))

vi.mock('@/store/project', () => ({
  useProjectStore: () => storeMock.store,
}))

const roles: PlatformRoleManagementView[] = [
  {
    id: 1,
    roleCode: 'PLATFORM_ADMIN',
    roleName: '平台管理员',
    description: '全平台管理权限',
    roleKind: 'SYSTEM',
    status: 'ACTIVE',
    permissionIds: [1],
    permissionCodes: ['*'],
    userCount: 1,
    grantCount: 1,
  },
  {
    id: 2,
    roleCode: 'DEVELOPER',
    roleName: '开发人员',
    description: '接入业务系统与开发智能体',
    roleKind: 'SYSTEM',
    status: 'ACTIVE',
    permissionIds: [2],
    permissionCodes: ['platform:read'],
    userCount: 2,
    grantCount: 2,
  },
  {
    id: 3,
    roleCode: 'MANAGER',
    roleName: '管理人员',
    description: '上线运营与审批管理',
    roleKind: 'SYSTEM',
    status: 'ACTIVE',
    permissionIds: [2],
    permissionCodes: ['platform:read'],
    userCount: 1,
    grantCount: 1,
  },
  {
    id: 4,
    roleCode: 'PROJECT_ADMIN',
    roleName: '项目管理员',
    description: '维护项目成员与团队授权规则',
    roleKind: 'SYSTEM',
    status: 'ACTIVE',
    permissionIds: [2],
    permissionCodes: ['project:member:manage'],
    userCount: 1,
    grantCount: 1,
  },
  {
    id: 5,
    roleCode: 'DATA_ANALYST',
    roleName: '数据分析师',
    description: '自定义分析角色',
    roleKind: 'CUSTOM',
    status: 'ACTIVE',
    permissionIds: [2],
    permissionCodes: ['platform:read'],
    userCount: 0,
    grantCount: 0,
  },
  {
    id: 7, roleCode: 'APP_AUTHOR', roleName: '独立应用开发者', roleKind: 'CUSTOM', status: 'ACTIVE',
    permissionIds: [7, 8], permissionCodes: ['agent:write', 'workflow:read'], userCount: 0, grantCount: 0,
  },
  {
    id: 6,
    roleCode: 'LEGACY_ROLE',
    roleName: '历史停用角色',
    roleKind: 'CUSTOM',
    status: 'INACTIVE',
    permissionIds: [2],
    permissionCodes: ['platform:read'],
    userCount: 1,
    grantCount: 1,
  },
]

let wrapper: ReturnType<typeof mount> | undefined

function mountEditor(initialRows: PlatformGrantEditorRow[] = []) {
  const rowsRef = ref<PlatformGrantEditorRow[]>(initialRows)
  const Host = defineComponent({
    components: { PlatformGrantEditor },
    setup() {
      return { rows: rowsRef, roles }
    },
    template: '<PlatformGrantEditor v-model="rows" :roles="roles" />',
  })
  wrapper = mount(Host, {
    attachTo: document.body,
    global: { plugins: [ElementPlus] },
  })
  return { wrapper, rowsRef }
}

beforeEach(() => {
  vi.clearAllMocks()
  storeMock.store = reactive({
    projects,
    loading: false,
    fetchProjects: vi.fn(),
    projectLabel: (p: ScanProject) => `${p.name} / ${p.projectCode}`,
  })
})

afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  document.body.innerHTML = ''
})

describe('PlatformGrantEditor', () => {
  it('仅允许权限匹配的自定义角色选择独立资源，单独保存和读回，切回项目后恢复草稿', async () => {
    const { rowsRef } = mountEditor([{ roleId: 5, scopeType: 'PROJECT', projectIds: [10] }])
    const segment = () => wrapper!.findComponent({ name: 'ElSegmented' })
    segment().vm.$emit('update:modelValue', 'INDEPENDENT')
    await flushPromises()
    expect(rowsRef.value[0].scopeType).toBe('PROJECT')
    wrapper!.findAllComponents({ name: 'ElSelect' }).find(s => !s.props('multiple'))!.vm.$emit('update:modelValue', 7)
    await flushPromises()
    segment().vm.$emit('update:modelValue', 'INDEPENDENT')
    await flushPromises()
    const commands = editorRowsToCommands(rowsRef.value, projects)
    expect(commands).toEqual([{ roleId: 7, scopeType: 'INDEPENDENT', scopeValue: '*' }])
    const loaded = grantsToEditorRows([{ ...commands[0], roleCode: 'APP_AUTHOR', roleName: '独立应用开发者' }], projects)
    expect(loaded[0].scopeType).toBe('INDEPENDENT')
    expect(editorRowsToCommands(loaded, projects)).toEqual(commands)
    segment().vm.$emit('update:modelValue', 'PROJECT')
    await flushPromises()
    expect(rowsRef.value[0].projectIds).toEqual([10])
  })

  it('keeps PROJECT scope and selected projects when switching between developer, manager, custom and PROJECT_ADMIN roles', async () => {
    const { rowsRef } = mountEditor()
    await wrapper!.findAll('button').find((btn) => btn.text().includes('添加角色授权'))!.trigger('click')
    await flushPromises()

    expect(rowsRef.value).toHaveLength(1)
    expect(rowsRef.value[0].scopeType).toBe('PROJECT')

    const selects = () => wrapper!.findAllComponents({ name: 'ElSelect' })
    const roleSelect = () => selects().find((s) => !s.props('multiple'))!
    const projectSelect = () => selects().find((s: { props: (name: string) => unknown }) => Boolean(s.props('multiple')))!

    // Pick projects first, then switch across DEVELOPER -> MANAGER -> CUSTOM -> PROJECT_ADMIN
    projectSelect().vm.$emit('update:modelValue', [10, 20])
    await flushPromises()
    expect(rowsRef.value[0].projectIds).toEqual([10, 20])

    for (const nextRoleId of [2, 3, 5, 4]) {
      roleSelect().vm.$emit('update:modelValue', nextRoleId)
      await flushPromises()
      expect(rowsRef.value[0].roleId).toBe(nextRoleId)
      expect(rowsRef.value[0].scopeType).toBe('PROJECT')
      expect(rowsRef.value[0].projectIds).toEqual([10, 20])
    }

    // PROJECT_ADMIN locks scope to PROJECT only
    const segmented = wrapper!.findComponent({ name: 'ElSegmented' })
    expect(segmented.props('disabled')).toBe(true)
    segmented.vm.$emit('update:modelValue', 'GLOBAL')
    await flushPromises()
    expect(rowsRef.value[0].scopeType).toBe('PROJECT')
    expect(wrapper!.text()).toContain('内置项目角色仅限指定项目范围生效')
  })

  it('restricts PLATFORM_ADMIN to GLOBAL only and requires explicit GLOBAL choice for other roles', async () => {
    const { rowsRef } = mountEditor([
      { roleId: 2, roleCode: 'DEVELOPER', scopeType: 'PROJECT', projectIds: [10] },
    ])

    const roleSelect = () =>
      wrapper!.findAllComponents({ name: 'ElSelect' }).find((s) => !s.props('multiple'))!
    const segmented = () => wrapper!.findComponent({ name: 'ElSegmented' })

    // Switching to PLATFORM_ADMIN forces GLOBAL and locks scope
    roleSelect().vm.$emit('update:modelValue', 1)
    await flushPromises()
    expect(rowsRef.value[0].scopeType).toBe('GLOBAL')
    expect(segmented().props('disabled')).toBe(true)

    // Switching away from PLATFORM_ADMIN to custom role reverts to PROJECT and restores project [10]
    roleSelect().vm.$emit('update:modelValue', 5)
    await flushPromises()
    expect(rowsRef.value[0].scopeType).toBe('PROJECT')
    expect(rowsRef.value[0].projectIds).toEqual([10])

    // Explicit GLOBAL click promotes to GLOBAL and persists across FLEXIBLE role switch
    segmented().vm.$emit('update:modelValue', 'GLOBAL')
    await flushPromises()
    expect(rowsRef.value[0].scopeType).toBe('GLOBAL')

    roleSelect().vm.$emit('update:modelValue', 3)
    await flushPromises()
    expect(rowsRef.value[0].scopeType).toBe('GLOBAL')
  })

  it('allows a role on multiple distinct projects to be edited as a single row', async () => {
    const initial = ['erp', 'contract'].map(scopeValue => ({
      roleId: 3, roleCode: 'MANAGER', roleName: '管理人员', scopeType: 'PROJECT', scopeValue,
    }))
    const { rowsRef } = mountEditor(grantsToEditorRows(initial, projects))
    await flushPromises()
    expect(rowsRef.value).toHaveLength(1)
    expect(wrapper!.find('.grant-item [role="alert"]').exists()).toBe(false)
    expect(editorRowsToCommands(rowsRef.value, projects)).toEqual(initial.map(({ roleId, scopeType, scopeValue }) =>
      ({ roleId, scopeType, scopeValue })))
    const projectsSelect = wrapper!.findAllComponents({ name: 'ElSelect' }).find(select => select.props('multiple'))!
    projectsSelect.vm.$emit('update:modelValue', [20])
    await flushPromises()
    expect(editorRowsToCommands(rowsRef.value, projects)).toEqual([{ roleId: 3, scopeType: 'PROJECT', scopeValue: 'contract' }])
  })

  it('renders and preserves unknown projects and existing inactive role grants until explicitly removed', async () => {
    const initialRows = grantsToEditorRows(
      [
        {
          roleId: 3,
          roleCode: 'MANAGER',
          roleName: '管理人员',
          scopeType: 'PROJECT',
          scopeValue: 'unknown_archive_sys',
        },
        {
          roleId: 6,
          roleCode: 'LEGACY_ROLE',
          roleName: '历史停用角色',
          scopeType: 'PROJECT',
          scopeValue: 'erp',
        },
      ],
      projects,
    )

    const { rowsRef } = mountEditor(initialRows)
    await flushPromises()

    expect(wrapper!.text()).toContain('未知项目: unknown_archive_sys')
    expect(wrapper!.text()).toContain('当前角色已停用，保留原有授权记录')

    // Adding a known project to row 0 preserves unknown_archive_sys
    const firstRowProjectSelect = wrapper!
      .findAll('.grant-item')[0]
      .findAllComponents({ name: 'ElSelect' })
      .find((s: { props: (name: string) => unknown }) => Boolean(s.props('multiple')))!
    firstRowProjectSelect.vm.$emit('update:modelValue', [20])
    await flushPromises()

    expect(editorRowsToCommands(rowsRef.value, projects)).toEqual([
      { roleId: 3, scopeType: 'PROJECT', scopeValue: 'contract' },
      { roleId: 3, scopeType: 'PROJECT', scopeValue: 'unknown_archive_sys' },
      { roleId: 6, scopeType: 'PROJECT', scopeValue: 'erp' },
    ])

    // Closing the unknown project tag explicitly removes only that unknown project
    await wrapper!.find('.unknown-project-tag .el-tag__close').trigger('click')
    await flushPromises()
    expect(wrapper!.text()).not.toContain('未知项目: unknown_archive_sys')
    expect(editorRowsToCommands(rowsRef.value, projects)).toEqual([
      { roleId: 3, scopeType: 'PROJECT', scopeValue: 'contract' },
      { roleId: 6, scopeType: 'PROJECT', scopeValue: 'erp' },
    ])
  })
})
