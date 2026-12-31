import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElMessage } from 'element-plus'
import AuthProviderSettings from '../AuthProviderSettings.vue'
import BusinessSsoProviderPanel from '../components/BusinessSsoProviderPanel.vue'

const api = vi.hoisted(() => ({
  listPlatformAuthProviders: vi.fn(), savePlatformAuthProvider: vi.fn(),
  listBusinessSsoProviders: vi.fn(), saveBusinessSsoProvider: vi.fn(),
}))
vi.mock('@/api/platformAuth', () => api)

let wrapper: ReturnType<typeof mount>
const global = {
  plugins: [ElementPlus],
  stubs: {
    ImSsoProviderPanel: true,
    AppDialog: { props: ['modelValue'], template: '<section v-if="modelValue"><slot /><slot name="footer" /></section>' },
  },
}

async function click(label: string) {
  const button = wrapper.findAll('button').find(item => item.text() === label)
  if (!button) throw new Error('未找到按钮 ' + label)
  await button.trigger('click')
  await flushPromises()
}

const provider = { code: 'shop', label: '商城', mode: 'PASSWORD', loginContentType: 'FORM',
  employeeToken: 'REQUIRED', active: true, extraHeaders: {}, clientSecretPresent: true }
function mockBusiness(row: object) {
  api.listBusinessSsoProviders.mockResolvedValue({ data: { providers: [row], encryptionAvailable: true } })
}

describe('认证源编辑', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.spyOn(ElMessage, 'warning').mockImplementation(() => ({ close: vi.fn() }))
    vi.spyOn(ElMessage, 'success').mockImplementation(() => ({ close: vi.fn() }))
  })
  afterEach(() => { wrapper?.unmount(); vi.restoreAllMocks() })

  it('只允许改本地登录名称，保持启用并显示服务端读回的名称', async () => {
    const local = { providerCode: 'LOCAL', providerName: '内部入口', providerType: 'LOCAL', status: 'ACTIVE' }
    api.listPlatformAuthProviders.mockResolvedValueOnce({ data: [local, { ...local, providerCode: 'HEADER', providerName: '错误入口' }] })
      .mockResolvedValue({ data: [{ ...local, providerName: '企业入口' }] })
    wrapper = mount(AuthProviderSettings, { global: { ...global, stubs: { ...global.stubs, BusinessSsoProviderPanel: true } } })
    await flushPromises()
    expect(wrapper.text()).toContain('内部入口')
    expect(wrapper.text()).not.toContain('错误入口')
    await click('编辑')
    await wrapper.find('input:not([disabled])').setValue('企业入口')
    await click('保存')
    expect(api.savePlatformAuthProvider).toHaveBeenCalledWith({ ...local, providerName: '企业入口', configJson: '{}' })
    expect(wrapper.text()).toContain('企业入口')
  })

  it.each([{ mode: 'unexpected' }, { loginContentType: undefined }, { employeeToken: 'unknown' }])('拒绝不完整的身份配置 %o', async invalid => {
    mockBusiness({ ...provider, ...invalid })
    wrapper = mount(BusinessSsoProviderPanel, { global })
    await flushPromises()
    await click('编辑')
    expect(ElMessage.warning).toHaveBeenCalledWith(expect.stringContaining('身份配置不完整'))
    expect(wrapper.findAll('button').some(button => button.text() === '保存')).toBe(false)
    expect(api.saveBusinessSsoProvider).not.toHaveBeenCalled()
  })

  it.each(['OAUTH', 'PASSWORD'])('保留 %s 模式与员工令牌要求', async mode => {
    mockBusiness({ ...provider, mode })
    wrapper = mount(BusinessSsoProviderPanel, { global })
    await flushPromises()
    await click('编辑')
    await click('保存')
    expect(api.saveBusinessSsoProvider).toHaveBeenCalledWith('shop', expect.objectContaining({
      mode, employeeToken: 'REQUIRED', ...(mode === 'PASSWORD' ? { loginContentType: 'FORM' } : { clientSecret: undefined }),
    }))
  })
})
