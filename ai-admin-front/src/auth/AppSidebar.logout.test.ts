import { flushPromises, shallowMount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import AppSidebar from '@/components/common/AppSidebar.vue'

const mocks = vi.hoisted(() => ({
  logoutPlatform: vi.fn(),
  replace: vi.fn(),
}))

vi.mock('@/api/platformAuth', () => ({
  logoutPlatform: mocks.logoutPlatform,
}))

vi.mock('vue-router', () => ({
  useRoute: () => ({ path: '/dashboard', meta: {} }),
  useRouter: () => ({ replace: mocks.replace }),
}))

function mountSidebar() {
  return shallowMount(AppSidebar, {
    global: {
      stubs: {
        ElIcon: true,
        ElMenu: true,
        ElMenuItem: true,
        ElOption: true,
        ElPopover: { template: '<div><slot /></div>' },
        ElScrollbar: true,
        ElSelect: true,
        ElSubMenu: true,
        ElSwitch: true,
        LiquidGlassLayer: true,
      },
    },
  })
}

async function openAppearance(wrapper: ReturnType<typeof mountSidebar>) {
  await wrapper.findAll('.footer-entry')[0].trigger('click')
  await wrapper.findAll('.profile-link').find(button => button.text().includes('外观设置'))!.trigger('click')
}

describe('AppSidebar account actions', () => {
  beforeEach(() => {
    mocks.logoutPlatform.mockReset()
    mocks.replace.mockReset()
    mocks.replace.mockResolvedValue(undefined)
  })

  it('keeps shortcuts in the workspace and appearance in the account panel', async () => {
    const wrapper = mountSidebar()

    await wrapper.findAll('.footer-entry')[0].trigger('click')
    const links = wrapper.findAll('.profile-link').map(item => item.text())

    expect(links).toEqual(['外观设置'])
    expect(links).not.toContain('我的记忆')
  })

  it('shows 退出账号 in the personal panel and returns to login after logout', async () => {
    mocks.logoutPlatform.mockResolvedValue(undefined)
    const wrapper = mountSidebar()

    await wrapper.findAll('.footer-entry')[0].trigger('click')
    const logoutButton = wrapper.get('.profile-action')

    expect(logoutButton.text()).toBe('退出账号')

    await logoutButton.trigger('click')
    await flushPromises()

    expect(mocks.logoutPlatform).toHaveBeenCalledTimes(1)
    expect(mocks.replace).toHaveBeenCalledWith('/login')
    expect(wrapper.find('.sidebar-footer-popover').exists()).toBe(false)
  })

  it('uses the Capability platform positioning and switches among all theme modes', async () => {
    const wrapper = mountSidebar()

    expect(wrapper.get('.brand-sub').text()).toBe('企业 AI 能力中台')
    await openAppearance(wrapper)

    expect(wrapper.text()).toContain('主题配色')
    const modes = wrapper.get('[aria-label="明暗模式"]').findAll('[role="radio"]')
    expect(modes.map(button => button.text())).toEqual(['浅色', '深色', '跟随系统'])
    for (const button of [modes[1], modes[2], modes[0]]) {
      await button.trigger('click')
      expect(button.attributes('aria-checked')).toBe('true')
    }
    expect(wrapper.find('[aria-label="显示密度"]').exists()).toBe(true)
  })

  it('closes the settings panel on Escape and on a click outside the sidebar footer', async () => {
    const wrapper = mountSidebar()

    await openAppearance(wrapper)
    expect(wrapper.find('.sidebar-footer-popover').exists()).toBe(true)
    wrapper.get('.appearance-panel').element.dispatchEvent(new Event('pointerdown', { bubbles: true }))
    await flushPromises()
    expect(wrapper.find('.sidebar-footer-popover').exists()).toBe(true)
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await flushPromises()
    expect(wrapper.find('.sidebar-footer-popover').exists()).toBe(false)

    await openAppearance(wrapper)
    document.body.dispatchEvent(new Event('pointerdown', { bubbles: true }))
    await flushPromises()
    expect(wrapper.find('.sidebar-footer-popover').exists()).toBe(false)
  })

  it('keeps the current session when the server logout request fails', async () => {
    mocks.logoutPlatform.mockRejectedValue(new Error('network unavailable'))
    const wrapper = mountSidebar()

    await wrapper.findAll('.footer-entry')[0].trigger('click')
    await wrapper.get('.profile-action').trigger('click')
    await flushPromises()

    expect(mocks.replace).not.toHaveBeenCalled()
    expect(wrapper.get('.profile-action').attributes('disabled')).toBeUndefined()
  })

  it('does not render a project scope panel above the global navigation menu', () => {
    const wrapper = mountSidebar()
    expect(wrapper.find('.sidebar-project-panel').exists()).toBe(false)
    wrapper.unmount()
  })
})
