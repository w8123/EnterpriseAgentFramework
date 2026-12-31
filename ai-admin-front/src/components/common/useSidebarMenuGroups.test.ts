import { nextTick, ref } from 'vue'
import { describe, expect, it } from 'vitest'
import { HomeFilled } from '@element-plus/icons-vue'
import type { SidebarEntry } from './sidebarMenu'
import { workspaceMenuGroup } from './sidebarWorkspaces'
import { useSidebarMenuGroups } from './useSidebarMenuGroups'

function sampleAdminMenu(): SidebarEntry[] {
  return [
    { kind: 'group', label: '智能化改造' },
    { kind: 'item', index: '/dashboard', label: '概览', icon: HomeFilled },
    { kind: 'group', label: 'AI 资产' },
    { kind: 'item', index: '/workflows', label: '工作流', icon: HomeFilled },
    {
      kind: 'item',
      index: '/integration-group',
      label: '集成',
      icon: HomeFilled,
      children: [{ index: '/plugins', label: '插件中心' }],
    },
    { kind: 'group', label: '运行与治理' },
    { kind: 'item', index: '/run-center', label: '运行中心', icon: HomeFilled },
    { kind: 'group', label: '个人空间' },
    { kind: 'item', index: '/me/documents', label: '文档工作台', icon: HomeFilled },
  ]
}

function sampleDeveloperMenu(): SidebarEntry[] {
  return [
    { kind: 'item', index: '/dashboard', label: '概览', icon: HomeFilled },
    { kind: 'item', index: '/me/ai-connections', label: 'AI 工具接入', icon: HomeFilled },
    { kind: 'group', label: '接入与能力' },
    { kind: 'item', index: '/registry/projects', label: '项目管理', icon: HomeFilled },
    { kind: 'group', label: '智能体开发' },
    { kind: 'item', index: '/workflows', label: 'Workflow', icon: HomeFilled },
  ]
}

describe('useSidebarMenuGroups', () => {
  it('collapses all groups by default while keeping the active group expanded', () => {
    const visible = ref(sampleAdminMenu())
    const active = ref('/dashboard')
    const workspaceKey = ref('admin')
    const collapsed = ref(false)

    const groups = useSidebarMenuGroups(visible, active, workspaceKey, collapsed)

    expect(workspaceMenuGroup(visible.value, active.value)).toBe('智能化改造')
    expect(groups.isGroupClosed('智能化改造')).toBe(false)
    expect(groups.isGroupClosed('AI 资产')).toBe(true)
    expect(groups.isGroupClosed('运行与治理')).toBe(true)
    expect(groups.isGroupClosed('个人空间')).toBe(true)
    expect(groups.displayedSidebarMenu.value.map(entry => entry.kind === 'group' ? `g:${entry.label}` : entry.index)).toEqual([
      'g:智能化改造',
      '/dashboard',
      'g:AI 资产',
      'g:运行与治理',
      'g:个人空间',
    ])
  })

  it('keeps ungrouped top entries visible and collapses all groups by default for non-admin workspaces', () => {
    const visible = ref(sampleDeveloperMenu())
    const active = ref('/dashboard')
    const workspaceKey = ref('developer')
    const collapsed = ref(false)

    const groups = useSidebarMenuGroups(visible, active, workspaceKey, collapsed)

    expect(workspaceMenuGroup(visible.value, active.value)).toBeUndefined()
    expect(groups.isGroupClosed('接入与能力')).toBe(true)
    expect(groups.isGroupClosed('智能体开发')).toBe(true)
    expect(groups.displayedSidebarMenu.value.map(entry => entry.kind === 'group' ? `g:${entry.label}` : entry.index)).toEqual([
      '/dashboard',
      '/me/ai-connections',
      'g:接入与能力',
      'g:智能体开发',
    ])

    active.value = '/workflows'
    expect(workspaceMenuGroup(visible.value, active.value)).toBe('智能体开发')
    expect(groups.isGroupClosed('智能体开发')).toBe(false)
    expect(groups.isGroupClosed('接入与能力')).toBe(true)
  })

  it('finds group for nested child items and auto-expands when active route changes', async () => {
    const visible = ref(sampleAdminMenu())
    const active = ref('/dashboard')
    const workspaceKey = ref('admin')
    const collapsed = ref(false)

    const groups = useSidebarMenuGroups(visible, active, workspaceKey, collapsed)
    active.value = '/unknown'
    expect(workspaceMenuGroup(visible.value, active.value)).toBeUndefined()
    await nextTick()
    expect(groups.isGroupClosed('AI 资产')).toBe(true)

    active.value = '/plugins'
    await nextTick()
    expect(workspaceMenuGroup(visible.value, active.value)).toBe('AI 资产')
    expect(groups.isGroupClosed('AI 资产')).toBe(false)
    expect(groups.isGroupClosed('智能化改造')).toBe(true)
    expect(groups.displayedSidebarMenu.value.some(entry => entry.kind === 'item' && entry.index === '/workflows')).toBe(true)

    // 手动折叠当前分组后，切到其他分组再回到该分组应重新自动展开
    groups.toggleGroup('AI 资产')
    expect(groups.isGroupClosed('AI 资产')).toBe(true)
    active.value = '/dashboard'
    await nextTick()
    active.value = '/plugins'
    await nextTick()
    expect(groups.isGroupClosed('AI 资产')).toBe(false)
  })

  it('does not leave a transient target group stuck open when switching workspace to dashboard', async () => {
    const visible = ref(sampleAdminMenu())
    const active = ref('/workflows')
    const workspaceKey = ref('admin')
    const collapsed = ref(false)

    const groups = useSidebarMenuGroups(visible, active, workspaceKey, collapsed)
    expect(groups.isGroupClosed('AI 资产')).toBe(false)

    // 模拟切换角色时先切换 workspaceKey/visible，路由在下一拍才跳到 /dashboard
    workspaceKey.value = 'developer'
    visible.value = sampleDeveloperMenu()
    await nextTick()
    active.value = '/dashboard'
    await nextTick()

    expect(groups.isGroupClosed('接入与能力')).toBe(true)
    expect(groups.isGroupClosed('智能体开发')).toBe(true)
  })

  it('toggles group state per workspace and exposes all entries when collapsed', () => {
    const visible = ref(sampleAdminMenu())
    const active = ref('/dashboard')
    const workspaceKey = ref('admin')
    const collapsed = ref(false)

    const groups = useSidebarMenuGroups(visible, active, workspaceKey, collapsed)

    groups.toggleGroup('AI 资产')
    expect(groups.isGroupClosed('AI 资产')).toBe(false)

    workspaceKey.value = 'developer'
    expect(groups.isGroupClosed('AI 资产')).toBe(true)

    collapsed.value = true
    expect(groups.displayedSidebarMenu.value).toEqual(visible.value)
  })
})
