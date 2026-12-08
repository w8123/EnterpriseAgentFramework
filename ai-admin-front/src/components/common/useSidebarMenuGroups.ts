import { computed, ref, watch, type Ref } from 'vue'
import type { SidebarEntry } from './sidebarMenu'
import type { SidebarWorkspaceKey } from './sidebarWorkspaces'

export const DEFAULT_COLLAPSED_GROUP_LABELS = new Set(['AI 资产', '运行与治理', '平台资源'])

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

  watch(activeGroupLabel, (group) => {
    if (group) {
      const key = groupKey(group)
      const next = new Map(manualGroupStates.value)
      next.set(key, true)
      manualGroupStates.value = next
    }
  }, { immediate: true })

  const isGroupClosed = (label: string) => {
    const key = groupKey(label)
    const manual = manualGroupStates.value.get(key)
    if (manual !== undefined) {
      return !manual
    }
    if (activeGroupLabel.value === label) {
      return false
    }
    return DEFAULT_COLLAPSED_GROUP_LABELS.has(label)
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
