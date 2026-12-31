import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ModelInstances from './ModelInstances.vue'
import ModelCapabilityDialog from './components/ModelCapabilityDialog.vue'

const mocks = vi.hoisted(() => ({ list: vi.fn(), query: {} as Record<string, string>, user: { value: { permissionGrants: [] as object[] } } }))
vi.mock('@/api/model', () => ({ getModelInstances: mocks.list }))
vi.mock('@/auth/platformSession', () => ({ platformSessionUser: mocks.user }))
vi.mock('vue-router', () => ({ useRoute: () => ({ query: mocks.query }), useRouter: () => ({ replace: vi.fn() }) }))

const instances = [
  { id: 'a', name: '客服', modelType: 'LLM', provider: 'tongyi', providerAccountName: '研发账号',
    capabilities: ['chat', 'vision'], lastTestStatus: 'SUCCESS', status: 'ACTIVE' },
  { id: 'b', name: '文档', modelType: 'EMBEDDING', provider: 'tongyi', providerAccountName: '资料库',
    capabilities: ['embedding'], lastTestStatus: 'SUCCESS', status: 'DISABLED' },
  { id: 'c', name: '翻译', modelType: 'LLM', provider: 'custom', capabilities: ['chat'], status: 'ACTIVE' },
  { id: 'd', name: '旧版', modelType: 'OCR', provider: 'custom', status: 'ARCHIVED' },
]

async function openCenter() {
  const wrapper = mount(ModelInstances, { attachTo: document.body, global: { stubs: {
    LiquidGlassPage: { template: '<main><slot /></main>' },
    CollapsibleHeaderRegion: { template: '<div><slot /></div>' },
    PageHeader: { template: '<header><slot name="actions" /></header>' },
    LiquidGlassTable: { props: ['empty'], template: '<section><slot name="toolbar"/><slot v-if="empty" name="empty"/><slot v-else/></section>' },
    LiquidGlassEmptyState: { props: ['title'], template: '<div role="status">{{ title }}<slot /></div>' },
    LiquidGlassNav: { template: '<nav><slot /></nav>' },
    LiquidGlassInput: { props: ['modelValue'], template: '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />' },
    LiquidGlassSelect: { props: ['modelValue'], template: '<select :value="modelValue" @change="$emit(\'update:modelValue\', $event.target.value)"><slot /></select>' },
    ElOption: { props: ['label', 'value'], template: '<option :value="value">{{ label }}</option>' },
    LiquidGlassButton: { template: '<button><slot /></button>' },
    LiquidGlassDropdown: { template: '<div><slot/><slot name="dropdown"/></div>' },
    ElDropdownMenu: { template: '<menu><slot /></menu>' },
    ElDropdownItem: { template: '<button><slot /></button>' },
    ElButton: true, ElIcon: true, ElTooltip: { inheritAttrs: false, template: '<slot />' },
    ModelInstanceCard: { props: ['instance', 'editable'], template: '<article :data-editable="editable">{{ instance.name }}</article>' },
    ModelOnboardingDialog: true, ModelCapabilityDialog: true, ModelCatalogSettingsDialog: true, AiHandoffDialog: true,
  } } })
  await flushPromises()
  return wrapper
}

describe('模型中心工具栏', () => {
  beforeEach(() => {
    mocks.list.mockReset().mockResolvedValue({ data: instances })
    mocks.query = {}
    mocks.user.value.permissionGrants = [{ permissionCode: 'model:manage', scopeType: 'GLOBAL', scopeValue: '*' }]
  })

  it('默认收起筛选，按中文供应商和账号即时搜索，保留当前选中的零结果类型', async () => {
    const page = await openCenter()
    expect(page.get('#model-filters').isVisible()).toBe(false)
    expect(page.findAll('nav button').map(item => item.text())).toEqual(['全部 3', '大语言模型 2', '向量模型 1'])
    await page.get('input').setValue('通义千问')
    expect(page.findAll('article').map(item => item.text())).toEqual(['客服', '文档'])
    await page.get('nav button:last-child').trigger('click')
    await page.get('input').setValue('研发')
    expect(page.get('nav [aria-pressed="true"]').text()).toBe('向量模型 0')
    expect(page.text()).toContain('没有匹配的模型')
    await page.get('nav button:first-child').trigger('click')
    expect(page.get('article').text()).toBe('客服')
    expect(mocks.list).toHaveBeenCalledTimes(1)
    page.unmount()
  })

  it('组合条件在刷新后保留，收起后可单独移除，批量检测限于当前结果', async () => {
    const page = await openCenter()
    const toggle = page.get('[aria-controls="model-filters"]')
    await toggle.trigger('click')
    expect(page.get('#model-filters').isVisible()).toBe(true)
    for (const [field, value] of [
      ['供应商', 'tongyi'], ['厂商账号', '研发账号'], ['模型能力', 'vision'], ['运行状态', 'ACTIVE'], ['测试状态', 'SUCCESS'],
    ]) {
      await page.get('select[aria-label="' + field + '"]').setValue(value)
    }
    await toggle.trigger('click')
    await page.get('button[aria-label="刷新"]').trigger('click')
    await flushPromises()
    expect(mocks.list).toHaveBeenCalledTimes(2)
    expect(page.findAll('.filter-chip')).toHaveLength(5)
    expect(page.findAll('article')).toHaveLength(1)
    await page.get('header menu button').trigger('click')
    const dialog = page.getComponent(ModelCapabilityDialog)
    expect(dialog.props('modelValue')).toBe(true)
    expect(dialog.props('items')).toEqual([instances[0]])
    await page.get('button[aria-label="移除筛选 启用"]').trigger('click')
    expect(page.findAll('.filter-chip')).toHaveLength(4)
    expect((page.get('select[aria-label="运行状态"]').element as HTMLSelectElement).value).toBe('current')
    await page.get('.filter-summary button:last-child').trigger('click')
    expect(page.find('.filter-summary').exists()).toBe(false)
    expect(page.findAll('article')).toHaveLength(3)
    page.unmount()
  })

  it('只读用户可切换类型和查看归档，不能操作管理菜单', async () => {
    mocks.user.value.permissionGrants = []
    mocks.query = { create: '1' }
    const page = await openCenter()
    expect(page.find('header button').exists()).toBe(false)
    expect(page.find('model-onboarding-dialog-stub').exists()).toBe(false)
    expect(page.findComponent(ModelCapabilityDialog).exists()).toBe(false)
    await page.get('select[aria-label="模型类型"]').setValue('LLM')
    expect(page.findAll('article')).toHaveLength(2)
    await page.get('select[aria-label="模型类型"]').setValue('')
    await page.get('[aria-controls="model-filters"]').trigger('click')
    await page.get('select[aria-label="运行状态"]').setValue('ARCHIVED')
    expect(page.findAll('article').map(item => item.text())).toEqual(['旧版'])
    page.unmount()
  })

  it('按项目范围与模型独立授权决定行操作，不能推断空权限', async () => {
    mocks.user.value.permissionGrants = [{ permissionCode: 'model:manage', scopeType: 'PROJECT', scopeValue: 'mine' }]
    mocks.list.mockResolvedValue({ data: [
      { ...instances[0], projectCode: 'mine' },
      { ...instances[1], projectCode: 'other' },
      { ...instances[2], resourceActions: ['WRITE'] },
      { ...instances[2], id: 'u', resourceRegistered: false },
    ] })
    const page = await openCenter()
    const permissions = page.findAll('article').map(row => row.attributes('data-editable'))
    expect(permissions).toEqual(['true', 'false', 'true', 'false'])
    page.unmount()
  })

  it('刷新失败时可重试，保留搜索词，不提示重新接入', async () => {
    const page = await openCenter()
    await page.get('input').setValue('客服')
    mocks.list.mockRejectedValueOnce(new Error('无法连接'))
    await page.get('button[aria-label="刷新"]').trigger('click')
    await flushPromises()
    expect(page.get('[role="status"]').text()).toContain('模型列表加载失败')
    expect(page.text()).not.toContain('尚未接入模型')
    await page.get('[role="status"] button').trigger('click')
    await flushPromises()
    expect(page.findAll('article').map(item => item.text())).toEqual(['客服'])
    page.unmount()
  })
})
