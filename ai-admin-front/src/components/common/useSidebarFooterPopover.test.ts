import { nextTick, ref } from 'vue'
import { describe, expect, it, vi } from 'vitest'
import { useSidebarFooterPopover } from './useSidebarFooterPopover'

describe('useSidebarFooterPopover', () => {
  it('toggles panels, switches workspace, and navigates to AI connections', async () => {
    const collapsed = ref(false)
    const router = { push: vi.fn().mockResolvedValue(undefined), replace: vi.fn().mockResolvedValue(undefined) }
    const setWorkspace = vi.fn()
    const popover = useSidebarFooterPopover({ collapsed, router, setWorkspace, logout: vi.fn() })

    popover.toggleFooterPanel()
    expect(popover.activeFooterPanel.value).toBe('profile')

    popover.activeFooterPanel.value = 'settings'
    expect(popover.activeFooterPanel.value).toBe('settings')
    popover.toggleFooterPanel()
    expect(popover.activeFooterPanel.value).toBeNull()

    await popover.switchWorkspace('developer')
    expect(setWorkspace).toHaveBeenCalledWith('developer')
    expect(router.push).toHaveBeenCalledWith('/dashboard')

    popover.toggleFooterPanel()
    await popover.openMyAiConnections()
    expect(popover.activeFooterPanel.value).toBeNull()
    expect(router.push).toHaveBeenCalledWith('/me/ai-connections')

    popover.openRoleSwitch()
    expect(popover.roleSwitchOpen.value).toBe(true)
    popover.unbindFooterPanelDismiss()
  })

  it('closes on Escape, outside pointerdown, and collapse changes, restoring focus on close', async () => {
    const collapsed = ref(false)
    const router = { push: vi.fn().mockResolvedValue(undefined), replace: vi.fn().mockResolvedValue(undefined) }
    const popover = useSidebarFooterPopover({ collapsed, router, setWorkspace: vi.fn(), logout: vi.fn() })

    const footer = document.createElement('footer')
    const trigger = document.createElement('button')
    trigger.className = 'footer-entry active'
    footer.appendChild(trigger)
    document.body.appendChild(footer)

    const content = document.createElement('div')
    const title = document.createElement('h2')
    title.className = 'footer-popover-title'
    title.tabIndex = -1
    content.appendChild(title)
    document.body.appendChild(content)

    popover.sidebarFooterRef.value = footer
    popover.footerPopoverContentRef.value = content

    popover.toggleFooterPanel()
    await nextTick()
    popover.focusFooterPanel()
    expect(document.activeElement).toBe(title)

    content.dispatchEvent(new Event('pointerdown', { bubbles: true }))
    await nextTick()
    expect(popover.activeFooterPanel.value).toBe('profile')

    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await nextTick()
    expect(popover.activeFooterPanel.value).toBeNull()
    expect(document.activeElement).toBe(trigger)

    popover.toggleFooterPanel()
    popover.activeFooterPanel.value = 'settings'
    await nextTick()
    document.body.dispatchEvent(new Event('pointerdown', { bubbles: true }))
    await nextTick()
    expect(popover.activeFooterPanel.value).toBeNull()

    popover.toggleFooterPanel()
    await nextTick()
    collapsed.value = true
    await nextTick()
    expect(popover.activeFooterPanel.value).toBeNull()

    popover.unbindFooterPanelDismiss()
    footer.remove()
    content.remove()
  })

  it('guards concurrent logout and retains panel when logout fails', async () => {
    const collapsed = ref(false)
    const router = { push: vi.fn().mockResolvedValue(undefined), replace: vi.fn().mockResolvedValue(undefined) }
    let rejectLogout!: (reason?: unknown) => void
    const logout = vi.fn().mockImplementationOnce(() => new Promise((_, reject) => { rejectLogout = reject }))
      .mockResolvedValueOnce(undefined)
    const popover = useSidebarFooterPopover({ collapsed, router, setWorkspace: vi.fn(), logout })

    popover.toggleFooterPanel()
    const first = popover.handleLogout()
    const second = popover.handleLogout()
    expect(logout).toHaveBeenCalledTimes(1)
    expect(popover.loggingOut.value).toBe(true)

    rejectLogout(new Error('network'))
    await first
    await second
    expect(popover.loggingOut.value).toBe(false)
    expect(popover.activeFooterPanel.value).toBe('profile')
    expect(router.replace).not.toHaveBeenCalled()

    await popover.handleLogout()
    expect(popover.activeFooterPanel.value).toBeNull()
    expect(router.replace).toHaveBeenCalledWith('/login')
  })
})
