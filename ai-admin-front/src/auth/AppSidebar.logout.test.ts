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

vi.mock('@/composables/useTheme', () => ({
  DARK_THEME_ENTRY_READY: true,
  useTheme: () => ({
    theme: { value: 'light' },
    themeMode: { value: 'light' },
    themeModeOptions: [],
    setThemeMode: vi.fn(),
    brand: { value: 'metro-green' },
    brandOptions: [],
    setBrand: vi.fn(),
    density: { value: 'comfortable' },
    densityOptions: [],
    setDensity: vi.fn(),
    glassRefraction: { value: false },
    setGlassRefraction: vi.fn(),
    reduceTransparency: { value: false },
    setReduceTransparency: vi.fn(),
  }),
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

  it('shows AI 工具接入 and 外观设置 in personal panel without 我的记忆', async () => {
    const wrapper = mountSidebar()

    await wrapper.findAll('.footer-entry')[0].trigger('click')
    const links = wrapper.findAll('.profile-link').map(item => item.text())

    expect(links).toEqual(['AI 工具接入', '外观设置'])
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

  it('uses the Capability platform positioning and hides unavailable theme modes', async () => {
    const wrapper = mountSidebar()

    expect(wrapper.get('.brand-sub').text()).toBe('企业 AI 能力中台')
    await openAppearance(wrapper)

    expect(wrapper.text()).toContain('主题配色')
    expect(wrapper.find('.appearance-mode').exists()).toBe(false)
    expect(wrapper.find('.appearance-mode-button').exists()).toBe(false)
    expect(wrapper.find('[aria-label="明暗模式"]').exists()).toBe(true)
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
