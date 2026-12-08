import { ref } from 'vue'
import { describe, expect, it } from 'vitest'
import { HomeFilled } from '@element-plus/icons-vue'
import type { SidebarEntry } from './sidebarMenu'
import { useSidebarMenuGroups } from './useSidebarMenuGroups'

function sampleMenu(): SidebarEntry[] {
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
      children: [{ index: '/api-market', label: 'API 市场' }],
    },
    { kind: 'group', label: '运行与治理' },
    { kind: 'item', index: '/runops', label: '运行中心', icon: HomeFilled },
  ]
}

describe('useSidebarMenuGroups', () => {
  it('collapses default-collapsed groups while keeping active group expanded', () => {
    const visible = ref(sampleMenu())
    const active = ref('/dashboard')
    const workspaceKey = ref('admin')
    const collapsed = ref(false)

    const groups = useSidebarMenuGroups(visible, active, workspaceKey, collapsed)

    expect(groups.activeGroupLabel.value).toBe('智能化改造')
    expect(groups.isGroupClosed('智能化改造')).toBe(false)
    expect(groups.isGroupClosed('AI 资产')).toBe(true)
    expect(groups.isGroupClosed('运行与治理')).toBe(true)
    expect(groups.displayedSidebarMenu.value.map(entry => entry.kind === 'group' ? `g:${entry.label}` : entry.index)).toEqual([
      'g:智能化改造',
      '/dashboard',
      'g:AI 资产',
      'g:运行与治理',
    ])
  })

  it('finds group for nested child items and auto-expands when active route changes', () => {
    const visible = ref(sampleMenu())
    const active = ref('/dashboard')
    const workspaceKey = ref('admin')
    const collapsed = ref(false)

    const groups = useSidebarMenuGroups(visible, active, workspaceKey, collapsed)
    expect(groups.findGroupForIndex('/api-market')).toBe('AI 资产')
    expect(groups.findGroupForIndex('/unknown')).toBeNull()

    active.value = '/api-market'
    expect(groups.activeGroupLabel.value).toBe('AI 资产')
    expect(groups.isGroupClosed('AI 资产')).toBe(false)
    expect(groups.displayedSidebarMenu.value.some(entry => entry.kind === 'item' && entry.index === '/workflows')).toBe(true)
  })

  it('toggles group state per workspace and exposes all entries when collapsed', () => {
    const visible = ref(sampleMenu())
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
