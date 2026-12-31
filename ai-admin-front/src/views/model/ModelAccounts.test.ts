import { enableAutoUnmount, flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import ModelAccounts from './ModelAccounts.vue'

const api = vi.hoisted(() => ({
  getProviderAccounts: vi.fn(), getModelInstances: vi.fn(), updateProviderAccount: vi.fn(),
  confirm: vi.fn(), copy: vi.fn(),
}))
vi.mock('@/api/model', () => api)
vi.mock('@/utils/aiCodingClipboard', () => ({ copyAiCodingText: api.copy }))
vi.mock('vue-router', () => ({ onBeforeRouteLeave: vi.fn() }))
vi.mock('element-plus', () => ({ ElMessage: { success: vi.fn() }, ElMessageBox: { confirm: api.confirm } }))

const accounts = [
  { id: 'a', provider: 'tongyi', name: '研发', instanceCount: 3, apiKeyConfigured: true, connection: { baseUrl: 'https://a.example/v1' } },
  { id: 'b', provider: 'tongyi', name: '知识库', instanceCount: 1, apiKeyConfigured: false, connection: { baseUrl: 'https://b.example/v1' } },
]
const rows = [
  { id: '1', providerAccountId: 'a', name: '客服', modelName: 'qwen-plus', modelType: 'LLM', lastTestStatus: 'SUCCESS', status: 'ACTIVE' },
  { id: '2', providerAccountId: 'a', name: '翻译', modelName: 'qwen-max', modelType: 'LLM', lastTestStatus: 'FAILED', status: 'DISABLED' },
  { id: '3', providerAccountId: 'b', name: '论文检索', modelName: 'embedding', modelType: 'EMBEDDING', status: 'ACTIVE' },
  { id: '4', providerAccountId: 'a', name: '旧模型', modelType: 'LLM', status: 'ARCHIVED' },
]
enableAutoUnmount(afterEach)
beforeEach(() => {
  vi.resetAllMocks()
  api.getProviderAccounts.mockResolvedValue({ data: accounts })
  api.getModelInstances.mockResolvedValue({ data: rows })
  api.copy.mockResolvedValue({ copied: true })
})

async function openPage() {
  const page = mount(ModelAccounts, { global: { stubs: {
    PageHeader: { template: '<header><slot name="actions" /></header>' },
    LiquidGlassPage: { template: '<main><slot /></main>' },
    LiquidGlassCard: { template: '<section><slot /></section>' },
    LiquidGlassEmptyState: { props: ['title', 'description'], template: '<div role="status">{{ title }}{{ description }}<slot /></div>' },
    LiquidGlassNotice: { props: ['title'], template: '<div role="alert">{{ title }}</div>' },
    LiquidGlassButton: { props: ['icon'], template: '<button><slot /></button>' },
    LiquidGlassInput: { props: ['modelValue', 'prefixIcon'], template: '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />' },
    LiquidGlassSelect: true, ElOption: true, ElIcon: true, ElSkeleton: true, ModelProviderIcon: true,
    ElForm: { template: '<form><slot /></form>' },
    ElFormItem: { template: '<label><slot /></label>' },
    AppDrawer: { props: ['modelValue'], template: '<aside v-if="modelValue"><slot /><slot name="footer" /></aside>' },
    RouterLink: RouterLinkStub,
  } } })
  await flushPromises()
  const button = (text: string) => page.findAll('button').find(node => node.text().startsWith(text))!
  return { page, button }
}

describe('厂商账号', () => {
  it('按账号 ID 隔离未归档实例，可组合搜索和测试筛选，编辑时显示全部影响范围', async () => {
    const { page, button } = await openPage()
    expect(page.findAll('.instance-row')).toHaveLength(2)
    expect(page.text()).toContain('当前可见 2 个实例')
    await page.get('input[aria-label="搜索关联实例"]').setValue('QWEN')
    await button('测试失败').trigger('click')
    expect(page.get('.instance-row').text()).toContain('翻译')
    expect(page.getComponent(RouterLinkStub).props('to')).toEqual({ name: 'ModelInstanceDetail', params: { id: '2' } })
    await button('编辑连接').trigger('click')
    const impact = page.get('aside').text()
    expect(impact).toContain('3 个实例')
    expect(impact).toContain('客服')
    expect(impact).not.toMatch(/旧模型|论文检索/)
  })

  it('按地址定位账号，清空搜索与刷新保留显式选择，切换账号清除局部筛选', async () => {
    const { page, button } = await openPage()
    await button('测试失败').trigger('click')
    const search = page.get('input[aria-label="搜索账号"]')
    await search.setValue('missing')
    expect(page.text()).toContain('没有匹配的账号')
    await search.setValue('b.example')
    await page.get('.account-option').trigger('click')
    await search.setValue('')
    await button('刷新').trigger('click')
    await flushPromises()
    expect(page.get('.instance-row').text()).toContain('论文检索')
    expect(page.get('.connection').text()).toContain('密钥未配置')
    await page.get('button[aria-label="复制服务地址"]').trigger('click')
    expect(api.copy).toHaveBeenCalledWith('https://b.example/v1')
  })

  it('分别处理权限不足、实例暂不可用和空账号，支持原地重试', async () => {
    api.getProviderAccounts.mockRejectedValueOnce({ response: { status: 403 } })
    const { page, button } = await openPage()
    expect(page.text()).toContain('没有查看厂商账号的权限')
    api.getModelInstances.mockRejectedValueOnce(new Error('offline'))
    await button('重试').trigger('click')
    await flushPromises()
    expect(page.text()).toContain('关联实例加载失败')
    expect(button('编辑连接').attributes('disabled')).toBeDefined()
    await button('重新加载').trigger('click')
    await flushPromises()
    expect(button('编辑连接').attributes('disabled')).toBeUndefined()
    api.getProviderAccounts.mockResolvedValueOnce({ data: [] })
    await button('刷新').trigger('click')
    await flushPromises()
    expect(page.text()).toContain('还没有厂商账号')
  })

  it('地址校验与原密钥保护，路径变化不提交空密钥，保存后重新读取', async () => {
    const { page, button } = await openPage()
    await button('编辑连接').trigger('click')
    const field = page.get('[aria-label="服务地址"]')
    const save = button('保存连接')
    expect(save.attributes('disabled')).toBeDefined()
    for (const value of ['invalid', 'https://a.example/?q=x', 'https://b.example/', 'http://a.example/', 'https://a.example:8443']) {
      await field.setValue(value)
      expect(save.attributes('disabled')).toBeDefined()
    }
    await field.setValue('https://a.example:443/v2')
    await save.trigger('click')
    await flushPromises()
    expect(api.updateProviderAccount).toHaveBeenCalledWith('a', { connection: { baseUrl: 'https://a.example:443/v2' } })
    expect(page.find('aside').exists()).toBe(false)
    expect(api.getProviderAccounts).toHaveBeenCalledTimes(2)
  })

  it('提交失败保留输入，取消时二次确认，下一次打开不残留密钥', async () => {
    const { page, button } = await openPage()
    await button('编辑连接').trigger('click')
    const key = page.get('input[type="password"]')
    await key.setValue('******')
    expect(button('保存连接').attributes('disabled')).toBeDefined()
    await key.setValue('sample')
    api.updateProviderAccount.mockRejectedValueOnce({ response: { status: 403 } })
    await button('保存连接').trigger('click')
    await flushPromises()
    expect(page.get('aside').text()).toContain('没有修改此账号的权限')
    api.confirm.mockRejectedValueOnce('cancel')
    await button('取消').trigger('click')
    await flushPromises()
    expect((key.element as HTMLInputElement).value).toBe('sample')
    await button('取消').trigger('click')
    await flushPromises()
    await page.findAll('.account-option')[1].trigger('click')
    await button('编辑连接').trigger('click')
    expect((page.get('input[type="password"]').element as HTMLInputElement).value).toBe('')
  })

  it('编辑地址期间不重复提交，旧地址不再匹配时仍显示刚刚修改的账号', async () => {
    const { page, button } = await openPage()
    await page.get('input[aria-label="搜索账号"]').setValue('b.example')
    await button('编辑连接').trigger('click')
    const baseUrl = 'https://new.example/v2'
    await page.get('[aria-label="服务地址"]').setValue(baseUrl)
    let finish!: () => void
    api.updateProviderAccount.mockReturnValueOnce(new Promise<void>(resolve => { finish = resolve }))
    api.getProviderAccounts.mockResolvedValueOnce({ data: [accounts[0], { ...accounts[1], connection: { baseUrl } }] })
    const save = button('保存连接')
    await Promise.all([save.trigger('click'), save.trigger('click')])
    expect(api.updateProviderAccount).toHaveBeenCalledTimes(1)
    expect(api.updateProviderAccount).toHaveBeenCalledWith('b', { connection: { baseUrl } })
    finish()
    await flushPromises()
    expect(page.get('.connection').text()).toContain(baseUrl)
    expect(page.get('.account-option[aria-pressed="true"]').text()).toContain('知识库')
  })
})
