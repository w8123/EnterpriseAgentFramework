import { getCurrentInstance, onBeforeUnmount, ref, watch, type Ref } from 'vue'
import type { Router } from 'vue-router'
import { logoutPlatform } from '@/api/platformAuth'
import { findSidebarWorkspace, PLATFORM_AI_CONNECTIONS_PATH, type SidebarWorkspaceKey } from './sidebarWorkspaces'

export type SidebarFooterPanel = 'profile' | 'settings' | null

export interface UseSidebarFooterPopoverOptions {
  collapsed: Ref<boolean>
  router: Pick<Router, 'push' | 'replace'>
  setWorkspace: (key: SidebarWorkspaceKey) => void
  logout?: () => Promise<unknown>
}

export const footerPopoverOptions = {
  strategy: 'fixed' as const,
  modifiers: [{ name: 'preventOverflow', options: { padding: 12, altAxis: true, tether: false } }],
}

export function useSidebarFooterPopover({
  collapsed,
  router,
  setWorkspace,
  logout = logoutPlatform,
}: UseSidebarFooterPopoverOptions) {
  const activeFooterPanel = ref<SidebarFooterPanel>(null)
  const loggingOut = ref(false)
  const roleSwitchOpen = ref(false)
  const sidebarFooterRef = ref<HTMLElement>()
  const footerPopoverContentRef = ref<HTMLElement>()

  function toggleFooterPanel() {
    activeFooterPanel.value = activeFooterPanel.value ? null : 'profile'
  }

  function openRoleSwitch() {
    activeFooterPanel.value = null
    roleSwitchOpen.value = true
  }

  async function switchWorkspace(key: SidebarWorkspaceKey) {
    setWorkspace(key)
    await router.push(findSidebarWorkspace(key)?.home ?? '/dashboard')
  }

  function focusFooterPanel() {
    footerPopoverContentRef.value?.querySelector<HTMLElement>('.footer-popover-title')?.focus({ preventScroll: true })
  }

  function closeFooterPanel() {
    const entry = sidebarFooterRef.value?.querySelector<HTMLElement>('.footer-entry.active')
    activeFooterPanel.value = null
    entry?.focus({ preventScroll: true })
  }

  function closeFooterPanelOnOutsidePointer(event: PointerEvent) {
    const target = event.target as Node | null
    if (target && (sidebarFooterRef.value?.contains(target) || footerPopoverContentRef.value?.contains(target))) return
    activeFooterPanel.value = null
  }

  function closeFooterPanelOnEscape(event: KeyboardEvent) {
    if (event.key === 'Escape') closeFooterPanel()
  }

  function unbindFooterPanelDismiss() {
    document.removeEventListener('pointerdown', closeFooterPanelOnOutsidePointer, true)
    document.removeEventListener('keydown', closeFooterPanelOnEscape)
  }

  watch(activeFooterPanel, (panel) => {
    unbindFooterPanelDismiss()
    if (!panel) return
    document.addEventListener('pointerdown', closeFooterPanelOnOutsidePointer, true)
    document.addEventListener('keydown', closeFooterPanelOnEscape)
  })

  watch(collapsed, () => {
    activeFooterPanel.value = null
  })

  if (getCurrentInstance()) {
    onBeforeUnmount(unbindFooterPanelDismiss)
  }

  async function openMyAiConnections() {
    activeFooterPanel.value = null
    await router.push(PLATFORM_AI_CONNECTIONS_PATH)
  }

  async function handleLogout() {
    if (loggingOut.value) return
    loggingOut.value = true
    try {
      await logout()
      activeFooterPanel.value = null
      await router.replace('/login')
    } catch {
      // Keep the live cookie session available so the user can retry.
    } finally {
      loggingOut.value = false
    }
  }

  return {
    footerPopoverOptions,
    activeFooterPanel,
    loggingOut,
    roleSwitchOpen,
    sidebarFooterRef,
    footerPopoverContentRef,
    toggleFooterPanel,
    openRoleSwitch,
    switchWorkspace,
    focusFooterPanel,
    closeFooterPanel,
    unbindFooterPanelDismiss,
    openMyAiConnections,
    handleLogout,
  }
}
