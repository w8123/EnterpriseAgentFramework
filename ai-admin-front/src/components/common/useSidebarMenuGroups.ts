import { computed, ref, watch, type Ref } from 'vue'
import type { SidebarEntry } from './sidebarMenu'
import type { SidebarWorkspaceKey } from './sidebarWorkspaces'

/**
 * 管理侧边栏一级分组的展开/折叠状态：
 * - 所有工作台的一级分组进入页面时均默认折叠，仅自动展开当前路由所属分组；
 * - 未归入分组的顶部入口（如开发人员/管理人员的「概览」「AI 工具接入」）与「我的」平铺项保持直接显示。
 */
export function useSidebarMenuGroups(
  visibleSidebarMenu: Ref<SidebarEntry[]>,
  activeMenu: Ref<string>,
  workspaceKey: Ref<SidebarWorkspaceKey | string>,
  collapsed: Ref<boolean>,
) {
  function findGroupForIndex(index: string): string | null {
    let currentGroup: string | null = null
    for (const entry of visibleSidebarMenu.value) {
      if (entry.kind === 'group') {
        currentGroup = entry.label
      } else if (entry.kind === 'item') {
        if (entry.index === index) return currentGroup
        if (entry.children?.some(child => child.index === index)) return currentGroup
      }
    }
    return null
  }

  const activeGroupLabel = computed(() => findGroupForIndex(activeMenu.value))
  const manualGroupStates = ref<Map<string, boolean>>(new Map())
  const groupKey = (label: string) => `${workspaceKey.value}:${label}`

  // 路由进入某个此前被用户手动折叠的分组时，清除手动折叠覆盖，使其自动展开。
  // 不主动写入 true，避免切换工作台时的短暂中间态把目标工作台的分组永久置为展开。
  watch([activeGroupLabel, workspaceKey], ([group]) => {
    if (!group) return
    const key = groupKey(group)
    if (manualGroupStates.value.get(key) === false) {
      const next = new Map(manualGroupStates.value)
      next.delete(key)
      manualGroupStates.value = next
    }
  }, { immediate: true })

  const isGroupClosed = (label: string) => {
    const key = groupKey(label)
    const manual = manualGroupStates.value.get(key)
    if (manual !== undefined) {
      return !manual
    }
    return activeGroupLabel.value !== label
  }

  function toggleGroup(label: string) {
    const key = groupKey(label)
    const currentlyClosed = isGroupClosed(label)
    const next = new Map(manualGroupStates.value)
    next.set(key, currentlyClosed)
    manualGroupStates.value = next
  }

  const displayedSidebarMenu = computed(() => {
    if (collapsed.value) return visibleSidebarMenu.value
    let groupClosed = false
    return visibleSidebarMenu.value.filter(entry => {
      if (entry.kind === 'group') {
        groupClosed = isGroupClosed(entry.label)
        return true
      }
      return !groupClosed
    })
  })

  return {
    findGroupForIndex,
    activeGroupLabel,
    manualGroupStates,
    isGroupClosed,
    toggleGroup,
    displayedSidebarMenu,
  }
}
