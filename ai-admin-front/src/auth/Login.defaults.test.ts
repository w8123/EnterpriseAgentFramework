import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElMessage } from 'element-plus'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { applyPlatformLogin, loginPlatform } from '@/api/platformAuth'
import Login from '@/views/Login.vue'

const replace = vi.hoisted(() => vi.fn())
vi.mock('vue-router', () => ({
  useRoute: () => ({ query: { redirect: '/workflows', im_skip: '1' } }),
  useRouter: () => ({ replace }),
}))
vi.mock('@/api/platformAuth', () => ({
  listBusinessLoginButtons: vi.fn().mockResolvedValue({ data: [{ code: 'erp', label: 'ERP' }] }),
  businessLoginStartUrl: () => '/sso/erp',
  businessPasswordLogin: vi.fn(),
  getPublicImLoginStatus: vi.fn().mockResolvedValue({ data: { providers: [{ code: 'wecom', label: '企业微信' }] } }),
  imLoginStartUrl: () => '/sso/wecom',
  loginPlatform: vi.fn().mockResolvedValue({ data: { sessionId: 'test' } }),
  applyPlatformLogin: vi.fn(),
}))

afterEach(() => {
  vi.restoreAllMocks()
  vi.clearAllMocks()
})

describe('平台登录', () => {
  it.each(['Windows NT', 'Android wxwork'])('%s 打开时不预填凭据，只提交手动输入的账号密码', async userAgent => {
    vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue(userAgent)
    const wrapper = mount(Login, { global: { plugins: [ElementPlus], stubs: { AppDialog: true } } })
    try {
      await flushPromises()
      const form = wrapper.get('form.login-form')
      const username = form.get<HTMLInputElement>('input[name="username"]')
      const password = form.get<HTMLInputElement>('input[name="password"]')
      expect(username.element.value).toBe('')
      expect(password.element.value).toBe('')
      expect(wrapper.find('.dev-hint').exists()).toBe(false)
      expect(wrapper.get('.business-login-button').attributes('href')).toBe('/sso/erp')
      if (userAgent.includes('wxwork')) {
        expect(wrapper.get('[data-testid="im-direct-login-btn"]').attributes('href')).toBe('/sso/wecom')
      }
      await form.trigger('submit')
      expect(loginPlatform).not.toHaveBeenCalled()
      await username.setValue('operator')
      await password.setValue('typed-by-user')
      await form.trigger('submit')
      await flushPromises()
      expect(loginPlatform).toHaveBeenCalledExactlyOnceWith({ username: 'operator', password: 'typed-by-user' })
      expect(applyPlatformLogin).toHaveBeenCalledWith({ sessionId: 'test' })
      expect(replace).toHaveBeenCalledWith('/workflows')
    } finally {
      wrapper.unmount()
      ElMessage.closeAll()
    }
  })
})
