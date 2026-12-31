import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h, ref } from 'vue'
import { createMemoryHistory, createRouter, RouterView, type Router } from 'vue-router'
import ElementPlus from 'element-plus'
import type { BusinessResource, ResourceWorkspace } from '@/api/projectBusinessResources'
import { MOBILE_SHELL_INJECTION_KEY } from '@/utils/mobileShell'
import ProjectBusinessResources from '../ProjectBusinessResources.vue'
import ModuleEditor from './ModuleEditor.vue'
import type { ProjectPage } from '@/types/pageWorkbench'
import PageWorkbenchManualPageForm from '../components/page-workbench/PageWorkbenchManualPageForm.vue'
import ModuleSuggestions from './ModuleSuggestions.vue'
import { businessMethodFixture } from '@/test/fixtures/businessMethod'
import BusinessMethodDetailDialog from '@/views/capability/components/BusinessMethodDetailDialog.vue'
import { platformSessionUser } from '@/auth/platformSession'

const api = vi.hoisted(() => ({ getBusinessResources: vi.fn(), saveBusinessModule: vi.fn(), listCapabilityChanges: vi.fn(),
  confirmModuleSuggestions: vi.fn(), getInternalTools: vi.fn(),
  getBusinessMethod: vi.fn(), getHttpApi: vi.fn(), getHttpApiConnection: vi.fn(), batchAcceptHttpApis: vi.fn(),
  assignBusinessResources: vi.fn(), listWorkbenchPages: vi.fn(), getWorkbenchPageReadiness: vi.fn(),
  listPublishedPageWorkflows: vi.fn().mockResolvedValue({ data: [] }),
  listWorkbenchPageActionReferences: vi.fn().mockResolvedValue({ data: [] }),
  getProjectOnboardingCheckpoint: vi.fn(), getSemanticCards: vi.fn(), getProjectSemantics: vi.fn(), getBusinessMethodReferences: vi.fn() }))
vi.mock('@/api/projectBusinessResources', () => api)
vi.mock('@/api/registry', () => ({ ...api, reviewCapabilityDiffItem: vi.fn(), rollbackCapabilityDiffItem: vi.fn() }))
vi.mock('@/api/pageWorkbench', () => api)
vi.mock('@/api/projectOnboardingCheckpoint', () => api)
vi.mock('@/api/projectSemantics', () => api)
vi.mock('@/api/businessMethod', () => api)
vi.mock('@/api/httpApi', () => api)
vi.mock('./InternalToolAccessDialog.vue', () => ({ default: {
  name: 'InternalToolAccessDialog', props: ['workspace', 'scope', 'writable'], emits: ['close', 'saved'],
  template: '<div data-internal-access>{{ workspace.projectCode }} / {{ scope }} / {{ writable }}<button type="button" @click="$emit(\'saved\')">模拟保存开放</button></div>',
} }))
vi.mock('@/auth/platformSession', async () => ({ platformSessionId: (await import('vue')).ref('session'),
  platformSessionUser: (await import('vue')).ref(null) }))
vi.mock('@/components/ai-access/AiHandoffButton.vue', () => ({ default: { props: ['label'], template: '<button>{{ label }}</button>' } }))

const page: BusinessResource = { subjectType: 'PAGE', subjectId: 1, qualifiedName: 'orders.index', title: '订单列表', status: 'ACTIVE',
  primaryModuleKey: 'orders', referenceModuleKeys: ['goods'], revision: 2, manual: true,
  actionCount: 1, routePattern: '/orders' }
const method: BusinessResource = { ...page, subjectType: 'BUSINESS_METHOD', qualifiedName: 'shop:goods.search', title: '商品查找',
  primaryModuleKey: 'goods', referenceModuleKeys: [], status: 'ACCEPTED', actionCount: undefined }
const workspace: ResourceWorkspace = { projectId: 12, projectCode: 'shop', projectName: '测试项目', canManage: true,
  projectKind: 'REGISTERED', businessPageUrl: 'http://localhost:5173', openapiDocumentUploaded: false, modules: [
    { moduleKey: 'orders', name: '订单履约', status: 'ACTIVE', revision: 1 },
    { moduleKey: 'goods', name: '商品资料', status: 'ACTIVE', revision: 2 },
  ], resources: [page, method] }
const projectPage = { projectId: 12, projectCode: 'shop', id: 1, pageKey: 'orders.index', name: '订单列表',
  lifecycleStatus: 'ACTIVE', sourceType: 'SDK', actions: [{ id: 8, actionKey: 'readTable', title: '读取列表', status: 'ACTIVE', riskLevel: 'READ' }] }
const path = '/registry/projects/shop/resources'
let router: Router
let wrapper: ReturnType<typeof mount>
const button = (label: string) => [...document.querySelectorAll('button')].find(item =>
  item.textContent?.trim() === label || item.getAttribute('aria-label') === label)
async function click(label: string) {
  const target = button(label)
  expect(target, label).toBeDefined()
  target!.click()
  await flushPromises()
}
async function section(label: string) {
  const tab = wrapper.findAll('.knowledge [role="tab"]').find(item => item.text() === label)
  expect(tab, label).toBeDefined()
  await tab!.trigger('click')
  await flushPromises()
}
const semanticPage = { projectCode: 'shop', projectId: 12, revision: 3, page: 1, pageSize: 150, total: 1 }
const semanticCard = { assetKind: 'BUSINESS_METHOD', qualifiedName: method.qualifiedName, summary: '当前模块商品语义',
  humanLocked: false, coveredMetrics: ['商品库存'], pageLocations: [{ pageKey: page.qualifiedName }] }
async function start(suffix = '', keyByPath = false, mobile = false) {
  router = createRouter({ history: createMemoryHistory(), routes: [
    { path: '/registry/projects/:projectCode/resources/onboarding', name: 'ProjectResourceOnboarding', component: { template: '<div />' } },
    { path: '/registry/projects/:projectCode/resources', name: 'ProjectBusinessResources', component: ProjectBusinessResources },
    { path: '/registry/projects/:projectCode', name: 'RegistryProjectDetail', component: { template: '<div />' } },
    { path: '/agent', name: 'AgentList', component: { template: '<div />' } },
  ] })
  await router.push(path + suffix)
  await router.isReady()
  wrapper = mount(defineComponent({ render: () => h(RouterView, keyByPath ? { key: router.currentRoute.value.path } : {}) }), {
    attachTo: document.body, global: { plugins: [router, ElementPlus], provide: { [MOBILE_SHELL_INJECTION_KEY]: ref(mobile) } },
  })
  await flushPromises()
}
beforeEach(() => {
  vi.resetAllMocks()
  api.getBusinessResources.mockResolvedValue({ data: structuredClone(workspace) })
  api.getInternalTools.mockResolvedValue({ data: { projectCode: 'shop', projectId: 12, enabled: false,
    allowProject: false, operations: [] } })
  api.listCapabilityChanges.mockResolvedValue({ data: { pending: 0, pendingMethods: [], records: [], total: 0 } })
  api.listWorkbenchPages.mockResolvedValue({ data: [structuredClone(projectPage)] })
  api.getProjectSemantics.mockResolvedValue({ data: { ...semanticPage, domains: [], objects: [], registeredPages: [], glossary: [
    { key: 'stock', term: '可售库存', aliases: ['商品库存'], category: 'METRIC', definition: '在库数量扣除锁定量' },
    { key: 'color', term: '商品颜色', category: 'DIMENSION' },
  ], disputes: [], cardCount: 1, lockedCardCount: 0, openDisputeCount: 0 } })
  api.getSemanticCards.mockImplementation((_: string, query) => ({
    data: { ...semanticPage, pageSize: query.pageSize, domains: [], cards: [semanticCard] },
  }))
})
afterEach(() => { wrapper?.unmount(); document.body.innerHTML = '' })

it.each(['PAGE_ACTION', 'UNKNOWN', 'READ_ONLY', 'WRITE', 'IRREVERSIBLE'])('requires an explicit manual risk for %s', async riskLevel => {
  const page = { ...projectPage, actions: [{ ...projectPage.actions[0], sourceType: 'MANUAL', riskLevel, confirmRequired: true }] }
  const form = mount(PageWorkbenchManualPageForm, {
    props: { projectId: 12, page: page as ProjectPage, modules: [] }, global: { plugins: [ElementPlus] },
  })
  await form.get('.page-source-pane__actions .el-button--primary').trigger('click')
  if (riskLevel === 'PAGE_ACTION' || riskLevel === 'UNKNOWN') expect(form.emitted('submit')).toBeUndefined()
  else expect(form.emitted('submit')?.[0]?.[0]).toMatchObject({
    actions: [{ actionType: 'PAGE_ACTION', riskLevel: riskLevel === 'READ_ONLY' ? 'READ' : riskLevel }],
  })
  form.unmount()
})

describe('业务方法变更与目录', () => {
  const auth = platformSessionUser as ReturnType<typeof ref>
  const add = { id: 1, qualifiedName: 'shop:new', title: '新建订单', changeType: 'ADDED', fields: [], riskLevel: 'WRITE' }
  const change = { ...add, id: 2, qualifiedName: method.qualifiedName, changeType: 'CHANGED', fields: ['parameters'] }
  beforeEach(() => {
    auth.value = { permissionGrants: [{ permissionCode: 'platform:read', scopeType: 'PROJECT', scopeValue: 'shop' }] }
    api.listCapabilityChanges.mockImplementation((_code, params) => Promise.resolve({
      data: { pending: 2, pendingMethods: params.includePending ? [add, change] : undefined, records: [], total: 0 },
    }))
  })
  afterEach(() => { auth.value = null })
  it('显示待接纳方法，不能对它批量归类或编辑语义，行链接精确打开新增项', async () => {
    await start('?tab=capabilities')
    expect(wrapper.get('.footer').text()).toContain('共 2 项，含 1 项待接纳')
    expect(wrapper.get('.proposal').text()).toContain('新增待确认')
    expect(wrapper.get('.proposal').find('.semantic-link').exists()).toBe(false)
    expect(wrapper.get('.entries').text()).toContain('参数变化')
    await click('批量选择')
    expect(wrapper.findAll('.entries input[type="checkbox"]')).toHaveLength(1)
    await wrapper.get('.proposal').trigger('click')
    expect(wrapper.get('.selection').text()).toContain('已选 0 项')
    await click('退出批量')
    await wrapper.get('.keyword input').setValue('新建')
    expect(wrapper.findAll('.entries article')).toHaveLength(1)
    await click('核对新增')
    expect(api.getBusinessMethod).not.toHaveBeenCalled()
    expect(router.currentRoute.value.query).toMatchObject({ tool: 'changes', changeMethod: 'shop:new' })
    expect(api.listCapabilityChanges).toHaveBeenCalledWith('shop', expect.objectContaining({ state: 'PENDING', qualifiedName: 'shop:new' }))
  })
  it('模块仅标注本模块的变化，项目总数不变，单项历史保留模块', async () => {
    api.getBusinessMethod.mockResolvedValue({ data: businessMethodFixture({ assetId: 1, projectId: 12, projectCode: 'shop', qualifiedName: method.qualifiedName }) })
    await start('?tab=capabilities&moduleKey=goods')
    expect(wrapper.text()).toContain('待确认变更 (2)')
    expect(wrapper.text()).not.toContain('新建订单')
    await click('查看影响')
    expect(router.currentRoute.value.query).toMatchObject({ moduleKey: 'goods', changeMethod: method.qualifiedName })
    router.back()
    await flushPromises()
    await click('商品查找')
    await click('变更记录')
    expect(router.currentRoute.value.query).toEqual({ tab: 'capabilities', moduleKey: 'goods', changeMethod: method.qualifiedName, tool: 'changes', changes: 'history' })
    expect(api.listCapabilityChanges).toHaveBeenCalledWith('shop', expect.objectContaining({ state: 'PROCESSED', qualifiedName: method.qualifiedName }))
  })
  it('新增项与正式目录共用分页，翻页不丢失目录项', async () => {
    const resources = Array.from({ length: 5 }, (_, index) => ({ ...method, title: '方法' + index, subjectId: 1 + index, qualifiedName: 'shop:f' + index }))
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, resources } })
    await start('?tab=capabilities&size=5')
    expect(wrapper.findAll('.entries article')).toHaveLength(5)
    expect(wrapper.get('.entries').text()).toContain('方法3')
    await wrapper.get('.footer .btn-next').trigger('click')
    await flushPromises()
    expect(wrapper.findAll('.entries article')).toHaveLength(1)
    expect(wrapper.get('.entries').text()).toContain('方法4')
  })
})

describe('项目授权入口', () => {
  const auth = platformSessionUser as ReturnType<typeof ref>
  const read = { permissionCode: 'platform:read', scopeType: 'PROJECT', scopeValue: 'shop' }
  const write = { ...read, permissionCode: 'platform:write' }
  beforeEach(() => {
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, resources: [
      { ...method, riskLevel: 'READ', methodEnabled: true, sourceAvailability: 'READY' },
    ] } })
  })
  afterEach(() => { auth.value = null })
  it.each([true, false])('未开放数字旁进入配置时保留项目、模块与手机模式并在保存后即时刷新目录 mobile=%s', async mobile => {
    auth.value = { permissionGrants: [read, write, { ...read, permissionCode: 'agent:read' }] }
    await start('?moduleKey=goods' + (mobile ? '&mobile=1' : ''), false, mobile)
    expect(wrapper.get('[data-access="closed"]').text()).toBe('1未开放')
    expect(wrapper.get('.access-configure button').text()).toBe('配置开放')
    expect(wrapper.get('.access-summary').text()).not.toContain('管理助手')
    await click('配置开放')
    expect(router.currentRoute.value.params.projectCode).toBe('shop')
    expect(router.currentRoute.value.query).toEqual({ projectId: '12', tab: 'capabilities', tool: 'internal-tools',
      moduleKey: 'goods', ...(mobile ? { mobile: '1' } : {}) })
    expect(wrapper.get('[data-internal-access]').text()).toContain('shop / goods / true')
    expect(api.getBusinessResources).toHaveBeenCalledTimes(1)
    await click('模拟保存开放')
    expect(api.getBusinessResources).toHaveBeenCalledTimes(2)
  })
  it('其他项目写权限不能开放当前项目，开放明细保留只读查看入口', async () => {
    auth.value = { permissionGrants: [read, { ...write, scopeValue: 'other' }] }
    await start('?moduleKey=goods')
    expect(wrapper.get('.access-configure button').text()).toBe('查看项目授权')
    expect(wrapper.text()).not.toContain('配置开放')
    expect(wrapper.text()).not.toContain('管理助手')
    await click('核对明细')
    expect(document.querySelector('.access-list')?.textContent).toContain('商品查找')
    const action = [...document.querySelectorAll('button')].find(node => node.textContent?.trim() === '查看项目授权' && !node.closest('.access-summary'))
    expect(action).toBeDefined()
    action!.click()
    await flushPromises()
    expect(wrapper.get('[data-internal-access]').text()).toContain('shop / goods / false')
  })
})

describe('business resources workbench', () => {
  const owned = businessMethodFixture({ assetId: 1, projectId: 12, projectCode: 'shop', qualifiedName: method.qualifiedName })
  it('keeps the collapsed module picker after the tabs and preserves the selection on expand', async () => {
    await start('?moduleKey=orders')
    await click('折叠模块栏')
    const nav = wrapper.get('.navigation')
    expect(nav.find('.compact-scope [aria-label="当前业务模块"]').exists()).toBe(true)
    expect(nav.find('[aria-label="业务资源视图"] + .view-actions .compact-scope').exists()).toBe(true)
    await click('页面管理')
    await click('展开模块栏')
    expect(router.currentRoute.value.query).toMatchObject({ moduleKey: 'orders', tab: 'pages' })
    expect(wrapper.get('.rail nav [aria-pressed="true"]').text()).toContain('订单履约')
  })
  it('returns to the current project from the title without a second back button', async () => {
    await start('?tab=pages')
    expect(wrapper.get('.app-page-header__actions').text()).not.toContain('返回项目详情')
    await wrapper.get('.app-page-header__leading [aria-label="返回项目详情"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/registry/projects/shop')
  })
  it('keeps mobile back in the same project and marks desktop-only links before tapping', async () => {
    await start('?tab=pages&moduleKey=orders', false, true)
    await click('项目操作')
    expect(document.body.textContent).toContain('复制项目详情链接（电脑端）')
    expect(document.body.textContent).toContain('复制AI 改造记录链接（电脑端）')
    await click('返回项目摘要')
    expect(router.currentRoute.value.fullPath).toBe(path)
    expect(wrapper.text()).toContain('页面数据项覆盖度')
    expect(wrapper.find('[aria-label="返回项目详情"]').exists()).toBe(false)
  })
  it('preserves module and filter when opening details and keeps batch clicks local', async () => {
    api.getBusinessMethod.mockResolvedValue({ data: owned })
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, resources: [{ ...method, methodEnabled: true,
      sourceAvailability: 'CONTRACT_DRIFT', methodDescription: '可搜索说明' }] } })
    await start('?tab=capabilities&moduleKey=goods')
    await wrapper.get('.keyword input').setValue('可搜索说明')
    expect(wrapper.get('.entries').text()).toContain('契约已变化')
    expect(wrapper.find('.entries input[type="checkbox"]').exists()).toBe(false)
    expect(wrapper.get('.headings').text()).toContain('业务语义')
    expect(wrapper.find('.identity .semantic-link').exists()).toBe(false)
    await click('批量选择')
    await wrapper.get('.entries article').trigger('click')
    expect(wrapper.get('.selection').text()).toContain('已选 1 项')
    expect(api.getBusinessMethod).not.toHaveBeenCalled()
    await click('退出批量')
    await click('商品查找')
    expect(router.currentRoute.value.path).toBe(path)
    expect(router.currentRoute.value.query).toMatchObject({ tab: 'capabilities', moduleKey: 'goods',
      methodDetail: method.qualifiedName, methodAssetId: '1' })
    expect(api.getBusinessMethod).toHaveBeenCalledTimes(1)
    expect(wrapper.getComponent(BusinessMethodDetailDialog).props('method')).toMatchObject(owned)
    wrapper.getComponent(BusinessMethodDetailDialog).vm.$emit('update:modelValue', false)
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ tab: 'capabilities', moduleKey: 'goods' })
    expect(wrapper.find('.selection').exists()).toBe(false)
    expect((wrapper.get('.keyword input').element as HTMLInputElement).value).toBe('可搜索说明')
    expect(api.getBusinessResources).toHaveBeenCalledTimes(1)
  })

  it('rejects assets outside the module, mismatching projects and foreign results', async () => {
    await start('?tab=capabilities&moduleKey=orders&methodDetail=shop:goods.search&methodAssetId=1')
    expect(document.body.textContent).toContain('当前范围内没有唯一匹配的能力')
    await router.push(path + '?tab=capabilities&projectId=2&methodDetail=shop:goods.search')
    await flushPromises()
    expect(wrapper.text()).toContain('项目编号与当前项目不符')
    expect(api.getBusinessMethod).not.toHaveBeenCalled()
    api.getBusinessMethod.mockResolvedValue({ data: { ...owned, projectId: 2 } })
    await router.push(path + '?tab=capabilities&methodDetail=shop:goods.search')
    await flushPromises()
    expect(document.body.textContent).toContain('资产标识不一致')
    expect(wrapper.findComponent(BusinessMethodDetailDialog).exists()).toBe(false)
  })

  it('checks HTTP ownership without a global project selector before loading connections', async () => {
    const row = { ...method, subjectType: 'HTTP_API', title: 'GET /goods', qualifiedName: 'shop:api:goods' }
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, resources: [method, row] } })
    api.getHttpApi.mockResolvedValue({ data: { summary: { id: 1, projectId: 12, projectCode: 'shop', qualifiedName: 'foreign' } } })
    await start('?tab=capabilities&apiMethod=GET&type=HTTP_API')
    expect(wrapper.findAll('article')).toHaveLength(1)
    await wrapper.get('article button.title').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.apiDetail).toBe('1')
    expect(api.getHttpApi).toHaveBeenCalledWith(1)
    expect(api.getHttpApiConnection).not.toHaveBeenCalled()
    expect(document.body.textContent).toContain('此 API 不属于当前项目')
  })

  it('retains semantic results and ignores late detail responses after a tab change', async () => {
    let reply!: (value: unknown) => void
    api.getBusinessMethod.mockImplementation(() => new Promise(resolve => { reply = resolve }))
    await start('?tab=semantics&moduleKey=goods')
    await section('意图与资源关联')
    await wrapper.get('.topic-links button[title="shop:goods.search"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.tab).toBe('semantics')
    expect(router.currentRoute.value.query.capabilityPanel).toBe('semantics')
    expect(api.getBusinessMethod).toHaveBeenCalledWith(method.qualifiedName)
    await click('页面管理')
    reply({ data: owned })
    await flushPromises()
    expect(wrapper.findComponent(BusinessMethodDetailDialog).exists()).toBe(false)
  })

  it.each(['HTTP_API', 'BUSINESS_METHOD'] as const)('limits overview metrics to %s when that is the only asset type', async kind => {
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, resources: [{ ...method, subjectType: kind }] } })
    await start('?moduleKey=goods')
    const wanted = kind === 'HTTP_API' ? 'HTTP API' : '业务方法'
    expect(wrapper.text()).toContain('页面数据项覆盖度')
    expect(wrapper.get('.scope-summary').text()).toContain(wanted)
    expect(wrapper.get('.scope-summary').text()).not.toContain('页面')
    expect(wrapper.findAll('th').map(th => th.text())).toEqual(['业务模块', wanted, '待处理', '未开放', '已开放', '跨模块引用', '操作'])
    expect(api.listWorkbenchPages).not.toHaveBeenCalled()
  })

  it('opens the correct legacy page/action without marking it verified', async () => {
    await start()
    await router.push(path + '?tab=pages&pageKey=orders.index&actionKey=readTable')
    await flushPromises()
    expect(document.body.textContent).toContain('审核操作效果')
    expect(document.body.textContent).toContain('待验证')
    expect(api.getWorkbenchPageReadiness).not.toHaveBeenCalled()
    expect(api.assignBusinessResources).not.toHaveBeenCalled()
  })

  it('opens resource onboarding directly and reuses existing tabs for manual setup', async () => {
    await start('?moduleKey=goods')
    await click('手动接入')
    const pages = Array.from(document.querySelectorAll<HTMLElement>('.el-dropdown-menu__item')).find(node => node.textContent?.trim() === '页面与动作')
    expect(pages).toBeDefined()
    pages!.click()
    await flushPromises()
    expect(router.currentRoute.value.query).toMatchObject({ moduleKey: 'goods', tab: 'pages' })
    expect(button('添加页面')).toBeDefined()
    await click('AI 接入业务资源')
    expect(router.currentRoute.value.path).toBe('/registry/projects/shop/resources/onboarding')
  })

  it('shows current authorization and data item coverage without requesting the onboarding snapshot', async () => {
    await start()
    expect(wrapper.find('.access-summary').exists()).toBe(true)
    expect(wrapper.get('.display-coverage').text()).toContain('当前范围暂无页面数据项盘点')
    expect(wrapper.text()).not.toContain('接入时的盘点')
    expect(api.getProjectOnboardingCheckpoint).not.toHaveBeenCalled()
  })

  it('groups missing sources, disabled methods, and unaccepted additions into pending stage', async () => {
    const known = { ...method, riskLevel: 'READ', methodEnabled: true, sourceAvailability: 'READY' }
    const held = { ...known, subjectId: 3, qualifiedName: 'shop:limited', title: '待核实查询',
      methodDescription: '仅返回汇总，数据范围尚待确认' }
    const missing = { ...known, subjectId: 4, qualifiedName: 'shop:legacy', title: '旧查询', sourceAvailability: 'SOURCE_MISSING' }
    const disabled = { ...known, subjectId: 5, qualifiedName: 'shop:disabled', title: '另一查询',
      methodEnabled: false, methodDescription: '已暂停提供服务' }
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, resources: [page, known, held, missing, disabled] } })
    api.getInternalTools.mockResolvedValue({ data: { projectCode: 'shop', projectId: 12, enabled: true, allowProject: true,
      operations: [known, missing, disabled].map(row => ({ sourceRef: row.qualifiedName, sourceKind: 'CAPABILITY',
        riskLevel: 'READ', version: 'a'.repeat(64), available: true })) } })
    api.listCapabilityChanges.mockResolvedValue({ data: { pending: 1, pendingMethods: [{ id: 5, qualifiedName: 'shop:new',
      changeType: 'ADDED', fields: [], title: '新增待审方法' }] } })
    await start()
    expect(wrapper.get('[data-access="pending"]').text()).toBe('3待处理')
    expect(wrapper.get('[data-access="closed"]').text()).toBe('1未开放')
    expect(wrapper.get('[data-access="open"]').text()).toBe('1已开放')
    expect(wrapper.find('[data-access="restricted"]').exists()).toBe(false)
    expect(wrapper.text()).toContain('待确认变更 (1)')
    await click('核对明细')
    const filterSelect = Array.from(document.querySelectorAll('.access-filters .liquid-glass-select'))[0]
    expect(filterSelect).toBeTruthy()
    expect(document.body.textContent).toContain('仅返回汇总，数据范围尚待确认')
    expect(document.body.textContent).toContain('新增待审方法')
    const search = document.querySelector<HTMLInputElement>('.access-filters input')!
    search.value = '无匹配结果'
    search.dispatchEvent(new Event('input', { bubbles: true }))
    await flushPromises()
    expect(document.body.textContent).toContain('没有符合条件的能力')
    await router.push(path + '?moduleKey=orders')
    await flushPromises()
    expect(wrapper.text()).toContain('当前范围暂无业务能力')
    expect(wrapper.text()).toContain('待确认变更 (1)')
  })

  it('counts irreversible methods separately and limits the detail list to current ungrantable operations', async () => {
    const methods = Array.from({ length: 1333 }, (_, i) => ({ ...method, subjectId: i + 1, qualifiedName: 'shop:item' + i,
      title: '操作' + i, riskLevel: i < 863 ? 'READ' : i < 1303 ? 'WRITE' : 'IRREVERSIBLE', methodEnabled: true, sourceAvailability: 'READY' }))
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, resources: [
      ...methods, { ...methods[1332]!, subjectId: 9000, qualifiedName: 'shop:retired', status: 'REMOVED' },
    ] } })
    api.getInternalTools.mockResolvedValue({ data: { projectCode: 'shop', projectId: 12, enabled: true, allowProject: true,
      operations: methods.slice(0, 300).map(row => ({ sourceRef: row.qualifiedName, sourceKind: 'CAPABILITY',
        riskLevel: 'READ', version: 'a'.repeat(64), available: true })) } })
    await start()
    expect(wrapper.findAll('[data-access]').map(node => node.text())).toEqual(['0待处理', '1003未开放', '300已开放', '30不可开放'])
    await wrapper.get('[data-access="restricted"]').trigger('click')
    await flushPromises()
    expect(document.querySelectorAll('.access-list article')).toHaveLength(20)
    expect(document.querySelector('.access-list article')?.textContent).toContain('不可逆写入不支持开放')
    const search = document.querySelector<HTMLInputElement>('.access-filters input')!
    search.value = 'shop:item1332'
    search.dispatchEvent(new Event('input', { bubbles: true }))
    await flushPromises()
    expect(document.querySelectorAll('.access-list article')).toHaveLength(1)
    expect(document.querySelector('.access-list article')?.textContent).toContain('不可开放')
  })

  it('filters irreversible operations separately from ordinary writes in the capability catalog', async () => {
    const restricted = { ...method, title: '终结订单', riskLevel: 'IRREVERSIBLE' }
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, resources: [
      restricted, { ...method, subjectId: 2, qualifiedName: 'shop:update', title: '修改订单', riskLevel: 'WRITE' },
    ] } })
    await start('?tab=capabilities')
    await click('筛选')
    const risk = wrapper.findAllComponents({ name: 'LiquidGlassSelect' }).find(item => item.classes().includes('risk'))!
    risk.vm.$emit('update:modelValue', 'IRREVERSIBLE')
    await flushPromises()
    expect(wrapper.findAll('.entries article')).toHaveLength(1)
    expect(wrapper.get('.entries').text()).toContain('不可逆写入')
    expect(wrapper.get('.entries').text()).toContain('不可开放')
    expect(wrapper.get('.entries').text()).not.toContain('修改订单')
    risk.vm.$emit('update:modelValue', 'WRITE')
    await flushPromises()
    expect(wrapper.get('.entries').text()).toContain('修改订单')
    expect(wrapper.get('.entries').text()).not.toContain('终结订单')
  })

  it.each([true, false])('counts only current methods on every tab including unassigned=%s', async unassigned => {
    const loose = { ...method, subjectId: 3, qualifiedName: 'shop:disabled', primaryModuleKey: unassigned ? null : 'orders',
      methodEnabled: false, sourceAvailability: 'DISABLED' }
    const retired = { ...method, subjectId: 4, qualifiedName: 'shop:previous', status: 'REMOVED', sourceAvailability: 'SOURCE_MISSING',
      referenceModuleKeys: ['orders'] }
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, resources: [method, loose, retired] } })
    await start()
    const counts = () => wrapper.findAll('.rail nav small').map(count => count.text())
    expect(wrapper.get('.scope-summary').text()).toContain('业务方法 2')
    expect(counts()).toEqual(['2', unassigned ? '0' : '1', '1', unassigned ? '1' : '0'])
    expect(wrapper.text().includes('1 项资源尚无主归属')).toBe(unassigned)
    expect(wrapper.text()).not.toContain('历史记录')
    await router.push(path + '?moduleKey=goods')
    await flushPromises()
    expect(wrapper.get('.scope-summary').text()).toContain('业务方法 1')
    await click('业务能力')
    expect(wrapper.get('.scope-summary').text()).toContain('业务方法 1')
    expect(counts()).toEqual(['2', unassigned ? '0' : '1', '1', unassigned ? '1' : '0'])
    await click('页面管理')
    expect(counts()).toEqual(['0', '0', '0', '0'])
    expect(wrapper.get('.scope-summary').text()).toContain('暂无资源')
    for (const tab of ['业务语义', '关系图谱']) {
      await click(tab)
      expect(wrapper.get('.scope-summary').text()).toContain('业务方法 1')
      expect(wrapper.find('.rail').exists()).toBe(false)
    }
  })

  it('never matches removed methods in access checks or the catalog even with identical titles', async () => {
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, resources: [
      method, { ...method, subjectId: 2, qualifiedName: 'shop:withdrawn', status: 'REMOVED' },
    ] } })
    await start()
    expect(wrapper.findAll('.overview h2')[0].text()).toBe('项目资源开放概览')
    await click('核对明细')
    const search = document.querySelector<HTMLInputElement>('.access-filters input')!
    search.value = method.title
    search.dispatchEvent(new Event('input', { bubbles: true }))
    await flushPromises()
    expect(document.querySelectorAll('.access-list article')).toHaveLength(1)
    expect(document.querySelector('.access-list')?.textContent).toContain(method.qualifiedName)
    expect(document.querySelector('.access-list')?.textContent).not.toContain('shop:withdrawn')
    await router.push(path + '?moduleKey=goods')
    await flushPromises()
    expect(wrapper.text()).not.toContain('历史记录')
    await click('业务能力')
    await wrapper.get('.keyword input').setValue(method.title)
    expect(wrapper.findAll('.entries article')).toHaveLength(1)
    expect(wrapper.get('.footer').text()).toContain('共 1 项')
    expect(wrapper.get('.entries article').text()).toContain(method.qualifiedName)
    await wrapper.get('.keyword input').setValue('shop:withdrawn')
    expect(wrapper.findAll('.entries article')).toHaveLength(0)
  })

  it('never reports failed or cross-project release lookups as zero grants', async () => {
    api.getInternalTools.mockResolvedValueOnce({ data: { projectCode: 'other', projectId: 13,
      enabled: true, allowProject: true, operations: [] } })
    await start()
    expect(wrapper.text()).toContain('无法核对项目授权')
    expect(wrapper.find('[data-access="open"]').exists()).toBe(false)
    expect(wrapper.find('.display-coverage').exists()).toBe(true)
    await click('重试授权')
    expect(wrapper.find('[data-access="open"]').exists()).toBe(true)
  })

  it('loads only the selected pending version and keeps candidate text distinct from accepted metadata', async () => {
    const candidate = { id: 23, qualifiedName: method.qualifiedName, changeType: 'CHANGED', fields: ['description'] }
    const item = { ...candidate, projectCode: workspace.projectCode, reviewStatus: 'PENDING',
      impactJson: JSON.stringify({ currentCandidate: true, candidate: { description: '<em>仍需确认权限</em>', ignored: '未指定的内部内容' } }) }
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, resources: [
      { ...method, methodDescription: '旧版本用途' }, { ...method, subjectId: 2, qualifiedName: 'shop:another' },
    ] } })
    api.listCapabilityChanges.mockResolvedValueOnce({ data: { pending: 2, pendingMethods: [
      candidate, { ...candidate, id: 24, qualifiedName: 'shop:another' },
    ] } }).mockResolvedValueOnce({ data: { total: 1, records: [{ ...item, projectCode: 'another' }] } })
      .mockResolvedValueOnce({ data: { total: 1, records: [item] } })
    await start()
    await click('核对明细')
    expect(api.listCapabilityChanges).toHaveBeenCalledTimes(1)
    expect(document.body.textContent).toContain('已接纳版本说明')
    expect(document.body.textContent).toContain('旧版本用途')
    await click('查看待确认说明')
    expect(api.listCapabilityChanges).toHaveBeenCalledTimes(2)
    expect(api.listCapabilityChanges).toHaveBeenLastCalledWith('shop',
      { state: 'PENDING', qualifiedName: method.qualifiedName, current: 1, size: 1 })
    expect(document.body.textContent).toContain('待确认记录发生变化')
    expect(document.body.textContent).not.toContain('仍需确认权限')
    await click('重试读取')
    expect(document.body.textContent).toContain('本次上报说明（待确认，未生效）')
    expect(document.body.textContent).toContain('<em>仍需确认权限</em>')
    expect(document.body.textContent).not.toContain('未指定的内部内容')
    expect(document.querySelector('.access-list em')).toBeNull()
    await click('收起待确认说明')
    expect(document.body.textContent).not.toContain('仍需确认权限')
    expect(api.listCapabilityChanges).toHaveBeenCalledTimes(3)
  })

  it('keeps the five resource views available in focus and preserves local state on toggle', async () => {
    await start('?tab=pages&moduleKey=goods')
    const views = ['概览', '页面管理', '业务能力', '业务语义', '关系图谱']
    expect(wrapper.findAll('.liquid-glass-nav__items > button').map(node => node.text())).toEqual(views)
    await wrapper.get('.keyword input').setValue('订单')
    await click('专注')
    expect(wrapper.find('.resource-header').exists()).toBe(false)
    expect(wrapper.get('.rail').isVisible()).toBe(false)
    expect((wrapper.get('.keyword input').element as HTMLInputElement).value).toBe('订单')
    for (const view of views) {
      await click(view)
      expect(wrapper.get('.navigation [aria-pressed="true"]').text()).toBe(view)
      expect(wrapper.find('.resource-workspace.is-focused').exists()).toBe(true)
      expect(router.currentRoute.value.query.moduleKey).toBe('goods')
      expect(button('退出专注')).toBeDefined()
    }
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await flushPromises()
    expect(wrapper.find('.resource-header').exists()).toBe(true)
    expect(wrapper.find('.resource-workspace.is-focused').exists()).toBe(false)
    expect(router.currentRoute.value.query.tab).toBe('graph')
  })

  it('drives overview, capability table, and shared module counts (stageHit / total) from the top stage controller', async () => {
    const openMethod: BusinessResource = {
      ...method, subjectId: 11, qualifiedName: 'shop:goods.open', title: '已开放查询',
      riskLevel: 'READ', methodEnabled: true, sourceAvailability: 'READY', stage: 'OPEN', stageLabel: '已开放',
    }
    const closedMethod: BusinessResource = {
      ...method, subjectId: 12, qualifiedName: 'shop:goods.closed', title: '未开放查询',
      riskLevel: 'READ', methodEnabled: true, sourceAvailability: 'READY', stage: 'CLOSED', stageLabel: '未开放',
    }
    const pendingMethod: BusinessResource = {
      ...method, subjectId: 13, qualifiedName: 'shop:orders.pending', title: '待接纳查询',
      primaryModuleKey: 'orders', status: 'DISCOVERED', riskLevel: 'READ', stage: 'PENDING', stageLabel: '契约待接纳',
    }
    api.getBusinessResources.mockResolvedValue({
      data: {
        ...workspace,
        release: { revision: 2, enabled: true, allowProject: true, pagesEnabled: false },
        resources: [
          { ...page, stage: 'PENDING', stageLabel: '动作待审核' },
          openMethod,
          closedMethod,
          pendingMethod,
        ],
      },
    })
    api.getInternalTools.mockResolvedValue({
      data: {
        projectCode: 'shop', projectId: 12, enabled: true, allowProject: true, pagesEnabled: false,
        operations: [{ sourceRef: openMethod.qualifiedName, sourceKind: 'CAPABILITY', riskLevel: 'READ', version: 'a'.repeat(64), available: true }],
      },
    })
    await start()
    const counts = () => wrapper.findAll('.rail nav small').map(count => count.text().replace(/\s+/g, ' ').trim())
    expect(counts()).toEqual(['4', '2', '2', '0'])

    const stepperPills = () => wrapper.findAll('.stage-stepper .stage-pill')
    expect(stepperPills().map(b => b.text())).toEqual(['全部4', '待处理2', '未开放1', '已开放1'])

    // Click 待处理 in the top stage controller
    await stepperPills()[1]!.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.stage).toBe('pending')
    // 做法 B: left module rail keeps all modules and displays <stageHit> / <total>
    expect(counts()).toEqual(['2 / 4', '2 / 2', '0 / 2', '0 / 0'])
    expect(wrapper.find('.stage-overview').exists()).toBe(true)

    // Switch to 业务能力 while keeping stage=pending
    await wrapper.findAll('.liquid-glass-nav__items > button').find(b => b.text().startsWith('业务能力'))!.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toMatchObject({ tab: 'capabilities', stage: 'pending' })
    expect(counts()).toEqual(['1 / 3', '1 / 1', '0 / 2', '0 / 0'])
    expect(wrapper.findAll('.entries article')).toHaveLength(1)
    expect(wrapper.get('.entries article').text()).toContain('待接纳查询')

    // Click 已开放 in the top stage controller
    await stepperPills()[3]!.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toMatchObject({ tab: 'capabilities', stage: 'open' })
    expect(counts()).toEqual(['1 / 3', '0 / 1', '1 / 2', '0 / 0'])
    expect(wrapper.findAll('.entries article')).toHaveLength(1)
    expect(wrapper.get('.entries article').text()).toContain('已开放查询')
    expect(wrapper.get('.entries article .state').text()).toContain('已开放')

    // Click 查看全部 in the stage action strip to return to all stages
    await click('查看全部')
    expect(router.currentRoute.value.query.stage).toBeUndefined()
    expect(counts()).toEqual(['3', '1', '2', '0'])
    expect(wrapper.findAll('.entries article')).toHaveLength(3)
  })

  it('counts primary module ownership consistently across tabs while annotating cross-references', async () => {
    const loose = { ...method, subjectId: 2, qualifiedName: 'shop:other', primaryModuleKey: null, referenceModuleKeys: ['orders'] }
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, resources: [page, method, loose] } })
    await start()
    const counts = () => wrapper.findAll('.rail nav small').map(count => count.text())
    expect(counts()).toEqual(['3', '1', '1', '1'])
    await click('页面管理')
    expect(counts()).toEqual(['1', '1', '0', '0'])
    await click('业务能力')
    expect(counts()).toEqual(['2', '0', '1', '1'])
  })

  it.each(['pages', 'capabilities'])('links exact scoped data items from %s and preserves focus', async tab => {
    const item = { key: 'stock-balance', title: '库存余额', pageKey: page.qualifiedName, termKey: 'stock',
      purpose: 'VALUE', status: 'PENDING', module: 'goods',
      bindings: [{ assetKind: 'BUSINESS_METHOD', qualifiedName: method.qualifiedName, path: 'result.currentUnits' }] }
    api.getBusinessMethod.mockResolvedValue({ data: owned })
    api.getProjectSemantics.mockResolvedValue({ data: { ...semanticPage, domains: [], objects: [], disputes: [],
      glossary: [{ key: 'stock', category: 'METRIC', term: '库存量' }], registeredPages: [{ pageKey: page.qualifiedName, title: page.title }],
      displayItems: [item, { ...item, module: 'orders', key: 'other', title: '其他模块库存' }] } })
    await start('?moduleKey=goods&tab=' + tab)
    expect(api.getProjectSemantics).not.toHaveBeenCalled()
    await click('专注')
    await wrapper.get('.keyword input').setValue(tab === 'pages' ? '库存余额' : 'currentUnits')
    await flushPromises()
    expect(wrapper.findAll('.entries article')).toHaveLength(1)
    await click(tab === 'pages' ? page.title : method.title)
    await flushPromises()
    const linked = document.querySelector('.linked-items')
    expect(linked?.textContent).toContain('库存余额')
    expect(linked?.textContent).not.toContain('其他模块库存')
    expect(api.getProjectSemantics).toHaveBeenCalledTimes(1)
    await click('查看关系图')
    expect(router.currentRoute.value.query).toMatchObject({ tab: 'graph', projectId: '12', moduleKey: 'goods', displayKey: item.key })
    expect(wrapper.find('.resource-workspace.is-focused').exists()).toBe(true)
    expect(wrapper.get('.atlas').text()).toContain('库存余额')
  })

  it('does not attach another project’s item to a same-named page', async () => {
    api.getProjectSemantics.mockResolvedValue({ data: { ...semanticPage, projectId: 111, glossary: [],
      displayItems: [{ key: 'other', title: '外部库存', pageKey: page.qualifiedName, purpose: 'VALUE', status: 'PENDING' }] } })
    await start('?tab=pages&pageKey=orders.index')
    expect(wrapper.text()).toContain('未能核对关联的页面数据项')
    expect(document.body.textContent).not.toContain('外部库存')
    expect(document.querySelector('.linked-items')).toBeNull()
  })

  it('keeps the current semantic section when switching modules and hides module controls for shared terms', async () => {
    await start('?tab=semantics&moduleKey=orders')
    expect(wrapper.find('.compact-scope').exists()).toBe(false)
    await section('意图与资源关联')
    expect(wrapper.find('.compact-scope').exists()).toBe(true)
    await router.push(path + '?tab=semantics&moduleKey=goods')
    await flushPromises()
    expect(wrapper.get('.knowledge [role="tab"][aria-selected="true"]').text()).toBe('意图与资源关联')
    expect(wrapper.get('.scope-summary').text()).toContain('商品资料')
  })

  it('requests labels only for visible assets and switches to a complete scope for semantic filtering', async () => {
    const resources = Array.from({ length: 1183 }, (_, index) => ({ ...method, subjectId: index + 1,
      qualifiedName: 'shop:lookup' + index, title: '商品查询' + index }))
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, resources } })
    api.getSemanticCards.mockImplementation((_: string, query) => {
      const names: string[] = query.qualifiedName || ['shop:lookup1182']
      return { data: { ...semanticPage, pageSize: query.pageSize, total: names.length,
        cards: names.map(qualifiedName => ({ ...semanticCard, qualifiedName, humanLocked: qualifiedName === 'shop:lookup1182' })) } }
    })
    await start('?tab=capabilities')
    expect(api.getSemanticCards).toHaveBeenCalledTimes(1)
    expect(api.getSemanticCards).toHaveBeenCalledWith('shop', expect.objectContaining({ projection: 'directory',
      pageSize: 10, qualifiedName: resources.slice(0, 10).map(row => row.qualifiedName) }))
    expect(wrapper.findAll('.entries .semantic-link')).toHaveLength(10)
    wrapper.getComponent({ name: 'LiquidGlassPagination' }).vm.$emit('update:currentPage', 2)
    await flushPromises()
    expect(api.getSemanticCards).toHaveBeenCalledTimes(2)
    expect(api.getSemanticCards).toHaveBeenLastCalledWith('shop', expect.objectContaining({
      qualifiedName: resources.slice(10, 20).map(row => row.qualifiedName) }))
    await router.push(path + '?tab=capabilities&moduleKey=goods')
    await flushPromises()
    expect(api.getSemanticCards).toHaveBeenCalledTimes(3)
    expect(api.getSemanticCards).toHaveBeenLastCalledWith('shop', expect.objectContaining({ module: 'project-module:goods',
      qualifiedName: resources.slice(0, 10).map(row => row.qualifiedName) }))
    await click('筛选')
    wrapper.findAllComponents({ name: 'LiquidGlassSelect' }).find(item => item.classes().includes('semantic'))!
      .vm.$emit('update:modelValue', 'locked')
    await flushPromises()
    expect(api.getSemanticCards).toHaveBeenLastCalledWith('shop', expect.not.objectContaining({ qualifiedName: expect.anything() }))
    expect(wrapper.findAll('.entries article')).toHaveLength(1)
    expect(wrapper.get('.entries article').text()).toContain('商品查询1182')
    expect(wrapper.get('.semantic-link').text()).toContain('人工锁定')
  })

  it('preserves the module across views and queries exact semantic scope', async () => {
    await start('?tab=pages&moduleKey=goods')
    expect(wrapper.text()).toContain('订单列表')
    await click('业务能力')
    expect(router.currentRoute.value.query.moduleKey).toBe('goods')
    expect(wrapper.text()).toContain('商品查找')
    expect(wrapper.text()).not.toContain('订单列表')
    await click('业务语义')
    expect(wrapper.get('.view-actions').text()).toContain('提取业务语义')
    expect(api.getSemanticCards).toHaveBeenCalledWith('shop', expect.objectContaining({ module: 'project-module:goods' }))
    expect(wrapper.text()).toContain('1 项关联能力')
    expect(wrapper.text()).not.toContain('语义卡与资源关联')
    expect(wrapper.text()).not.toContain('当前模块商品语义')
    await router.push(path + '?tab=semantics&moduleKey=~unassigned')
    await flushPromises()
    expect(api.getSemanticCards).toHaveBeenLastCalledWith('shop', expect.objectContaining({ module: 'project-module:unclassified' }))
    expect(wrapper.text()).not.toContain('1 项关联能力')
    expect(wrapper.text()).toContain('可售库存')
  })

  it('keeps object inspection read-only, searches links and opens the exact scoped semantics panel', async () => {
    const pair = { object: 'product', identifier: 'name' }
    const objects = [{ key: 'product', name: '产品', aliases: ['货品'],
      identifiers: [{ key: 'name', name: '产品名称', lookupOnly: true }] }]
    const disputes = [{ id: 'biz', title: '类型冲突', status: 'OPEN', qualifiedNames: [method.qualifiedName] }]
    api.getProjectSemantics.mockResolvedValue({ data: { ...semanticPage, domains: [], glossary: [], objects, disputes } })
    api.getSemanticCards.mockImplementation((_, query) => ({ data: {
      ...semanticPage, pageSize: query.pageSize, domains: [], objects, disputes, cards: [{
        ...semanticCard, acceptsObjects: [pair], providesObjects: [pair],
      }],
    } }))
    api.getBusinessMethod.mockResolvedValue({ data: owned })
    await start('?tab=semantics&moduleKey=goods')
    await section('业务对象与关联')
    const content = wrapper.get('.knowledge')
    expect(content.text()).toContain('已识别 1 个业务对象')
    expect(content.text()).toContain('关联 1 项能力')
    expect(content.text()).toContain('仅限局部查询')
    expect(content.text()).toContain('分歧未决，暂停自动绑定')
    expect(content.text()).not.toContain('编辑')
    const input = content.get('.search input')
    await input.setValue('不存在的对象')
    expect(content.text()).toContain('没有匹配结果')
    for (const term of ['货品', '产品名称', '商品查找']) {
      await input.setValue(term)
      expect(button('提供标识能力 商品查找')).toBeDefined()
      expect(button('使用标识能力 商品查找')).toBeDefined()
    }
    await click('1 项能力暂停自动绑定')
    expect(content.text()).toContain('类型冲突')
    await section('业务对象与关联')
    await click('使用标识能力 商品查找')
    expect(router.currentRoute.value.query).toMatchObject({ moduleKey: 'goods', capabilityPanel: 'semantics' })
    expect(wrapper.findComponent(BusinessMethodDetailDialog).exists()).toBe(true)
    expect(api.assignBusinessResources).not.toHaveBeenCalled()
  })

  it('searches perspective and metric aliases, and opens the metric definition for that project', async () => {
    const glossary = [{ key: 'stock', term: '可售库存', aliases: ['可卖数量'], category: 'METRIC', unit: '件',
      objectKeys: ['product'], measureKind: 'STOCK', changeMode: 'ABSOLUTE', polarity: 'NEUTRAL' }]
    const objects = [{ key: 'product', name: '商品', identifiers: [{ key: 'id', name: '商品编号' }],
      perspectives: [{ key: 'sell', name: '备货', aliases: ['补货'], metricKeys: ['stock'], evidence: ['Stock.vue'] }] }]
    api.getProjectSemantics.mockResolvedValue({ data: { ...semanticPage, domains: [], glossary, objects, disputes: [] } })
    await start('?tab=semantics')
    await section('口径与计算规则')
    const input = wrapper.get('.knowledge .search input')
    await input.setValue('商品')
    expect(wrapper.text()).toContain('单位 件 · 时点存量 · 绝对变化量 · 无优劣方向 · 适用于商品')
    await section('业务对象与关联')
    for (const term of ['补货', '可卖数量']) {
      await input.setValue(term)
      expect(wrapper.get('.perspectives').text()).toContain('备货')
      expect(wrapper.get('.perspectives').text()).toContain('Stock.vue')
    }
    await click('查看指标 可售库存')
    expect(document.body.textContent).toContain('查看全部指标与规则')
    expect(document.body.textContent).toContain('适用于商品')
  })

  it.each([undefined, {}])('rejects missing or malformed objects (%s) and recovers on refresh', async objects => {
    api.getProjectSemantics.mockResolvedValueOnce({ data: { ...semanticPage, domains: [], glossary: [], disputes: [], objects } })
    await start('?tab=semantics')
    expect(wrapper.find('.knowledge').exists()).toBe(false)
    await click('刷新业务语义')
    await section('业务对象与关联')
    expect(wrapper.text()).toContain('从源码自动提取业务对象与接口关联，无需手工逐项配置')
  })

  it('isolates unmatched cards without hiding valid cards or exposing a foreign module', async () => {
    api.getSemanticCards.mockResolvedValue({ data: { ...semanticPage, total: 2, cards: [
      semanticCard,
      { ...semanticCard, assetKind: 'HTTP_API', summary: '其他模块的摘要' },
    ] } })
    await start('?tab=semantics&moduleKey=goods')
    expect(wrapper.text()).toContain('1 项关联能力')
    expect(wrapper.text()).toContain('1 项语义未匹配')
    await section('分歧与异常')
    expect(wrapper.text()).not.toContain('其他模块的摘要')
  })

  it('keeps shared definitions and links to the exact scoped page without creating an action mapping', async () => {
    await start('?tab=semantics&moduleKey=goods')
    expect(wrapper.text()).toContain('商品颜色')
    await section('口径与计算规则')
    expect(wrapper.text()).toContain('在库数量扣除锁定量')
    expect(wrapper.text()).not.toContain('商品颜色')
    await click('1 项关联能力')
    expect(wrapper.get('.topic-links').text()).toContain('商品查找')
    await wrapper.get('.topic-links button[title="orders.index"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toMatchObject({ tab: 'pages', moduleKey: 'goods', pageKey: 'orders.index', pageId: '1', panel: 'actions' })
    expect(api.assignBusinessResources).not.toHaveBeenCalled()
  })

  it('reports missing sources without counting unbound or removed cards', async () => {
    const other = { ...method, subjectId: 3, qualifiedName: 'shop:removed', sourceAvailability: 'SOURCE_MISSING', title: '下线的商品查询' }
    const withdrawn = { ...method, subjectId: 4, qualifiedName: 'shop:withdrawn', status: 'REMOVED' }
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, resources: [page, method, other, withdrawn] } })
    api.getSemanticCards.mockResolvedValue({ data: { ...semanticPage, total: 3, cards: [
      { ...semanticCard, qualifiedName: other.qualifiedName }, { ...semanticCard, qualifiedName: 'shop:orphan' },
      { ...semanticCard, qualifiedName: withdrawn.qualifiedName },
    ] } })
    await start('?tab=semantics')
    expect(wrapper.find('.stats').exists()).toBe(false)
    await section('分歧与异常')
    expect(wrapper.text()).toContain('下线的商品查询')
    expect(wrapper.text()).not.toContain('shop:orphan')
    expect(wrapper.text()).not.toContain(withdrawn.qualifiedName)
    await router.push(path + '?tab=capabilities&semantic=missing')
    await flushPromises()
    expect(router.currentRoute.value.query).toMatchObject({ tab: 'capabilities', semantic: 'missing' })
    expect(wrapper.get('.entries').text()).toContain('商品查找')
    expect(wrapper.text()).not.toContain('下线的商品查询')
  })

  it('searches by business meaning and refreshes a locked status without losing filters on save', async () => {
    api.getBusinessMethod.mockResolvedValue({ data: owned })
    await start('?tab=capabilities&moduleKey=goods&semantic=registered')
    await wrapper.get('.keyword input').setValue('商品库存')
    await click('查看业务语义 商品查找')
    expect(router.currentRoute.value.query.capabilityPanel).toBe('semantics')
    api.getSemanticCards.mockResolvedValue({ data: { ...semanticPage, domains: [], cards: [{ ...semanticCard, humanLocked: true }] } })
    wrapper.getComponent(BusinessMethodDetailDialog).vm.$emit('semantic-saved')
    await flushPromises()
    expect(wrapper.find('.entries').exists()).toBe(false)
    wrapper.getComponent(BusinessMethodDetailDialog).vm.$emit('update:modelValue', false)
    await flushPromises()
    expect((wrapper.get('.keyword input').element as HTMLInputElement).value).toBe('商品库存')
    expect(router.currentRoute.value.query).toEqual({ tab: 'capabilities', moduleKey: 'goods', semantic: 'registered' })
  })

  it('does not present an incomplete read as missing semantics', async () => {
    api.getSemanticCards.mockRejectedValue(new Error('offline'))
    await start('?tab=capabilities&semantic=missing')
    expect(wrapper.text()).toContain('未能完整读取')
    expect(wrapper.find('.entries').exists()).toBe(false)
    api.getSemanticCards.mockResolvedValue({ data: { ...semanticPage, total: 0, cards: [] } })
    await click('重新读取语义')
    expect(wrapper.get('.entries').text()).toContain('缺少语义')
  })

  it('does not open orphaned cards through a historical semantic view', async () => {
    const orphan = { ...semanticCard, qualifiedName: 'shop:orphan' }
    api.getSemanticCards.mockResolvedValue({ data: { ...semanticPage, domains: [], cards: [orphan] } })
    await start('?tab=semantics')
    await section('分歧与异常')
    expect(button('查看历史语义')).toBeUndefined()
    expect(document.body.textContent).not.toContain(orphan.qualifiedName)
    expect(document.body.textContent).not.toContain(orphan.summary)
    expect(button('编辑语义')).toBeUndefined()
    expect(api.getBusinessMethod).not.toHaveBeenCalled()
  })

  it('does not allow a read-only project to start a semantic write or modify a term', async () => {
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, canManage: false } })
    await start('?tab=semantics')
    expect(button('提取')).toBeUndefined()
    await click('交给我的 AI')
    expect(document.body.textContent).toContain('复制任务说明')
    expect(button('项目扫描任务')).toBeUndefined()
    const prompt = document.querySelector<HTMLTextAreaElement>('textarea[aria-label="任务说明"]')
    expect(prompt?.value).toContain('只读核对当前范围的业务词条')
    await click('查看词条 可售库存')
    expect(document.body.textContent).toContain('当前为只读模式')
    expect(button('编辑词条 可售库存')).toBeUndefined()
  })

  it('opens the module just created when another editor also added a module', async () => {
    const other = { moduleKey: 'a', name: '供应商', status: 'ACTIVE', revision: 1 }
    const mine = { moduleKey: 'z', name: '客户资料', status: 'ACTIVE', revision: 1 }
    api.saveBusinessModule.mockResolvedValue({ data: { ...workspace, modules: [other, ...workspace.modules, mine] } })
    await start('?tab=capabilities')
    await click('新建模块')
    wrapper.getComponent(ModuleEditor).findAllComponents({ name: 'LiquidGlassInput' })[0].vm.$emit('update:modelValue', ' 客户资料 ')
    await flushPromises()
    await click('保存')
    expect(api.saveBusinessModule).toHaveBeenCalledWith('shop', { name: '客户资料', description: '' }, undefined)
    expect(router.currentRoute.value.query.moduleKey).toBe('z')
    expect(wrapper.get('.scope-summary').text()).toContain('客户资料')
  })

  it('does not treat an unrelated module in the response as a confirmed creation', async () => {
    const other = { moduleKey: 'a', name: '供应商', status: 'ACTIVE', revision: 1 }
    api.saveBusinessModule.mockResolvedValue({ data: { ...workspace, modules: [other, ...workspace.modules] } })
    await start('?tab=capabilities&moduleKey=goods')
    await click('新建模块')
    wrapper.getComponent(ModuleEditor).findAllComponents({ name: 'LiquidGlassInput' })[0].vm.$emit('update:modelValue', '客户资料')
    await flushPromises()
    await click('保存')
    expect(router.currentRoute.value.query.moduleKey).toBe('goods')
    expect(document.body.textContent).toContain('未能确认保存结果')
    expect(button('保存')?.disabled).toBe(true)
  })

  it('does not report a page assignment as saved when only the method with the same id has the new owner', async () => {
    api.assignBusinessResources.mockResolvedValue({ data: structuredClone(workspace) })
    wrapper = mount(ModuleEditor, { props: { workspace, intent: { kind: 'assign', rows: [page] } },
      attachTo: document.body, global: { plugins: [ElementPlus] } })
    await flushPromises()
    wrapper.findAllComponents({ name: 'LiquidGlassSelect' })[0].vm.$emit('update:modelValue', 'goods')
    await flushPromises()
    await click('预览影响')
    await click('保存')
    expect(api.assignBusinessResources).toHaveBeenCalledTimes(1)
    expect(wrapper.emitted('saved')).toBeUndefined()
    expect(document.body.textContent).toContain('未能确认保存结果')
  })

  it('confirms the updated owner and revision of the selected page', async () => {
    const updated = { ...page, primaryModuleKey: 'goods', referenceModuleKeys: [], revision: page.revision + 1 }
    const result = { ...workspace, resources: [method, updated] }
    api.assignBusinessResources.mockResolvedValue({ data: result })
    wrapper = mount(ModuleEditor, { props: { workspace, intent: { kind: 'assign', rows: [page] } },
      attachTo: document.body, global: { plugins: [ElementPlus] } })
    await flushPromises()
    wrapper.findAllComponents({ name: 'LiquidGlassSelect' })[0].vm.$emit('update:modelValue', 'goods')
    await flushPromises()
    await click('预览影响')
    await click('保存')
    expect(wrapper.emitted('saved')).toEqual([[result]])
  })

  it('keeps the selected module after a verified rename even if another editor added a module', async () => {
    const other = { moduleKey: 'a', name: '供应商', status: 'ACTIVE', revision: 1 }
    const updated = { ...workspace.modules[1], name: '商品目录', revision: 3 }
    api.saveBusinessModule.mockResolvedValue({ data: { ...workspace, modules: [other, workspace.modules[0], updated] } })
    await start('?tab=capabilities&moduleKey=goods')
    await click('编辑模块')
    wrapper.getComponent(ModuleEditor).findAllComponents({ name: 'LiquidGlassInput' })[0].vm.$emit('update:modelValue', '商品目录')
    await flushPromises()
    await click('保存')
    expect(router.currentRoute.value.query.moduleKey).toBe('goods')
    expect(wrapper.get('.scope-summary').text()).toContain('商品目录')
  })

  it('requires confirmation to archive an empty module and leaves its scope after success', async () => {
    const empty = { moduleKey: 'empty', name: '空模块', status: 'ACTIVE' as const, revision: 7 }
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, modules: [...workspace.modules, empty] } })
    api.saveBusinessModule.mockResolvedValue({ data: { ...workspace, modules: [...workspace.modules, { ...empty, status: 'ARCHIVED' }] } })
    await start('?moduleKey=empty')
    await click('编辑模块')
    await click('归档空模块')
    expect(api.saveBusinessModule).not.toHaveBeenCalled()
    await click('确认归档')
    expect(api.saveBusinessModule).toHaveBeenCalledWith('shop', { name: '空模块', description: '' }, empty, 'ARCHIVED')
    expect(router.currentRoute.value.query.moduleKey).toBeUndefined()
  })

  it('hides archive when a module has even a single cross-reference', async () => {
    wrapper = mount(ModuleEditor, { props: { workspace: { ...workspace, resources: [page] },
      current: workspace.modules[1], intent: { kind: 'rename' } }, attachTo: document.body, global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect(document.body.textContent).toContain('解除跨模块引用')
    expect(button('归档空模块')).toBeUndefined()
  })

  it('requires preview before assignment and keeps conflicts visible without retry', async () => {
    api.assignBusinessResources.mockRejectedValue({ response: { status: 409 } })
    wrapper = mount(ModuleEditor, { props: { workspace, intent: { kind: 'assign', rows: [page] } },
      attachTo: document.body, global: { plugins: [ElementPlus] } })
    await flushPromises()
    wrapper.findAllComponents({ name: 'LiquidGlassSelect' })[0].vm.$emit('update:modelValue', 'goods')
    await flushPromises()
    await click('预览影响')
    expect(document.body.textContent).toContain('订单履约 → 商品资料')
    expect(document.body.textContent).toContain('商品资料 → 无')
    expect(api.assignBusinessResources).not.toHaveBeenCalled()
    await click('保存')
    expect(api.assignBusinessResources).toHaveBeenCalledWith('shop', [{ subjectType: 'PAGE', subjectId: 1, primaryModuleKey: 'goods',
      referenceModuleKeys: [], expectedRevision: 2 }])
    expect(document.body.textContent).toContain('数据已经变更')
    expect(button('保存')?.disabled).toBe(true)
    expect(api.assignBusinessResources).toHaveBeenCalledTimes(1)
  })

  it('does not expose mutations to read-only users and rejects an unknown module', async () => {
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, canManage: false } })
    await start('?tab=pages')
    expect(button('添加页面')).toBeUndefined()
    expect(button('调整归属')).toBeUndefined()
    expect(button('批量选择')).toBeUndefined()
    expect(wrapper.find('.owner').exists()).toBe(false)
    expect(button('新建模块')).toBeUndefined()
    await router.push(path + '?tab=pages&moduleKey=gone')
    await flushPromises()
    expect(wrapper.text()).toContain('当前模块已不可用')
    expect(wrapper.text()).not.toContain('订单列表')
  })

  it('requests the target workspace only once when MainLayout remounts the page by project path', async () => {
    await start('?tab=capabilities', true)
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, projectCode: 'other', projectId: 14,
      projectName: '另一项目', resources: [], modules: [] } })
    await router.push('/registry/projects/other/resources?tab=capabilities')
    await flushPromises()
    expect(wrapper.text()).toContain('另一项目')
    expect(api.getBusinessResources.mock.calls.map(([code]) => code)).toEqual(['shop', 'other'])
  })
  it('discards an old project response even if it returns after a new project', async () => {
    let release!: (value: unknown) => void
    api.getBusinessResources.mockImplementationOnce(() => new Promise(resolve => { release = resolve }))
    await start('?tab=pages')
    api.getBusinessResources.mockResolvedValueOnce({ data: { ...workspace, projectCode: 'other', projectId: 14,
      projectName: '另一项目', resources: [], modules: [] } })
    await router.push('/registry/projects/other/resources?tab=pages')
    await flushPromises()
    release({ data: workspace })
    await flushPromises()
    expect(wrapper.text()).toContain('另一项目')
    expect(wrapper.text()).not.toContain('订单列表')
    expect(api.listWorkbenchPages).not.toHaveBeenCalled()
  })
})

describe('module suggestions in the project workspace', () => {
  const free = (row: BusinessResource): BusinessResource => ({
    ...row, primaryModuleKey: null, referenceModuleKeys: [], manual: false, revision: 0,
  })
  const pending: ResourceWorkspace = {
    ...workspace, resources: [free(page), free(method), free({ ...method, subjectId: 2, title: '待归类方法', qualifiedName: 'shop:unknown' }),
      free({ ...method, subjectType: 'HTTP_API', title: '重算接口', qualifiedName: 'POST /total' })],
    moduleSuggestions: {
      token: 'verified', unresolved: 1, unresolvedItems: [{ subjectType: 'BUSINESS_METHOD', subjectId: 2 }],
      groups: [
        { key: 'p', name: '订单处理', moduleKey: null, items: [
          { subjectType: 'PAGE', subjectId: 1, evidence: '页面声明', review: false },
          { subjectType: 'HTTP_API', subjectId: 1, evidence: '来源不一致', review: true },
        ] },
        { key: 'm', name: '商品查询', moduleKey: null, items: [
          { subjectType: 'BUSINESS_METHOD', subjectId: 1, evidence: '语义分类', review: false },
        ] },
      ],
    },
  }
  const field = async (label: string, value: string) => {
    const input = document.querySelector<HTMLInputElement>('input[aria-label="' + label + '"]')!
    input.value = value
    input.dispatchEvent(new Event('input', { bubbles: true }))
    await flushPromises()
  }
  async function openSuggestions() {
    api.getBusinessResources.mockResolvedValueOnce({ data: structuredClone(pending) })
    await start()
    await click('模块建议 · 2 组')
  }

  it('requires opt-in from the server, management rights and a nonempty review', async () => {
    await start()
    expect(wrapper.find('.suggestions').exists()).toBe(false)
    for (const [index, item] of [
      { canManage: false }, { moduleSuggestions: null },
      { moduleSuggestions: { token: 'none', groups: [], unresolved: 0, unresolvedItems: [] } },
    ].entries()) {
      const projectCode = 'other' + index
      api.getBusinessResources.mockResolvedValueOnce({ data: { ...pending, ...item, projectCode } })
      await router.push('/registry/projects/' + projectCode + '/resources')
      await flushPromises()
      expect(wrapper.find('.suggestions').exists()).toBe(false)
    }
    expect(api.confirmModuleSuggestions).not.toHaveBeenCalled()
  })

  it('opens from the compact toolbar and hands only unselected weak or unresolved resources to the existing AI dialog', async () => {
    api.getBusinessResources.mockResolvedValueOnce({ data: structuredClone(pending) })
    await start('?moduleKey=orders')
    expect(wrapper.text()).not.toContain('查看并一键归类')
    await click('折叠模块栏')
    await wrapper.get('.compact-scope button.suggestions').trigger('click')
    await flushPromises()
    expect(document.body.textContent).toContain('共选 2 项')
    expect(document.body.textContent).toContain('来源不一致')
    document.querySelector<HTMLButtonElement>('.suggestion-panel .help button')!.click()
    await flushPromises()
    const task = document.querySelector<HTMLTextAreaElement>('textarea[aria-label="任务说明"]')!.value
    expect(task).toContain('全项目 · 待分析资源')
    expect(task).toContain('POST /total')
    expect(task).toContain('shop:unknown')
    expect(task).not.toContain('orders.index')
    expect(task).toContain('未经我确认不要创建模块')
    expect(api.confirmModuleSuggestions).not.toHaveBeenCalled()
  })

  it('offers analysis only when there is no supported group to apply', async () => {
    api.getBusinessResources.mockResolvedValueOnce({ data: { ...pending,
      moduleSuggestions: { ...pending.moduleSuggestions, groups: [] } } })
    await start()
    await click('待分析 · 1 项')
    expect(document.body.textContent).toContain('暂无可直接归类的建议')
    expect(document.querySelector('.suggestion-panel .help button')).toBeTruthy()
    expect(button('预览变更')).toBeUndefined()
    expect(api.confirmModuleSuggestions).not.toHaveBeenCalled()
  })

  it('blocks a selection above the server limit and pages through the underlying evidence', async () => {
    const resources = Array.from({ length: 5001 }, (_, index) => ({
      ...free(method), subjectId: index + 1, qualifiedName: 'shop:item.' + index,
    }))
    api.getBusinessResources.mockResolvedValueOnce({ data: { ...workspace, resources, moduleSuggestions: {
      token: 'large', unresolved: 0, unresolvedItems: [], groups: [{ key: 'items', name: '商品资料', moduleKey: 'goods',
        items: resources.map(row => ({ subjectType: row.subjectType, subjectId: row.subjectId, evidence: '语义分类', review: false })) }],
    } } })
    await start()
    await click('模块建议 · 1 组')
    expect(button('预览变更')?.disabled).toBe(true)
    expect(document.querySelectorAll('.details article')).toHaveLength(15)
    await click('下一页')
    expect(document.querySelector('.details')?.textContent).toContain('shop:item.15')
    document.querySelector<HTMLInputElement>('.details input[type="checkbox"]')!.click()
    await flushPromises()
    expect(button('预览变更')?.disabled).toBe(false)
    expect(api.confirmModuleSuggestions).not.toHaveBeenCalled()
  })

  it('searches evidence, excludes weak entries by default, merges new names and applies only after preview', async () => {
    await openSuggestions()
    await field('建议模块名称', '商品订单')
    await field('搜索模块建议', '语义分类')
    expect(document.querySelector('.details')?.textContent).toContain('商品查找')
    await field('建议模块名称', ' 商品订单 ')
    await click('预览变更')
    expect(api.confirmModuleSuggestions).not.toHaveBeenCalled()
    expect(document.body.textContent).toContain('涉及 1 个模块')
    expect(document.querySelector('.plan')?.textContent).toContain('商品订单')
    api.confirmModuleSuggestions.mockResolvedValueOnce({ data: {
      ...workspace, modules: [...workspace.modules, { name: '商品订单', moduleKey: 'merged', status: 'ACTIVE', revision: 1 }],
      resources: pending.resources.map(row => row.subjectId === 1 && row.subjectType !== 'HTTP_API' ? { ...row, primaryModuleKey: 'merged' } : row),
    } })
    await click('确认归类')
    expect(api.confirmModuleSuggestions).toHaveBeenCalledWith('shop', { token: 'verified', groups: [
      { moduleKey: null, name: '商品订单', items: [{ subjectType: 'PAGE', subjectId: 1 }, { subjectType: 'BUSINESS_METHOD', subjectId: 1 }] },
    ] })
    expect(wrapper.get('.rail nav').text()).toContain('商品订单')
    expect(wrapper.find('.suggestions').exists()).toBe(false)
  })

  it('allows individual and whole-group exclusion, requires existing names to use their keys, and blocks blind retry after conflict', async () => {
    api.confirmModuleSuggestions.mockRejectedValueOnce({ response: { status: 409 } })
    await openSuggestions()
    const checks = document.querySelectorAll<HTMLInputElement>('.details input[type="checkbox"]')
    checks[0].click()
    checks[1].click()
    await flushPromises()
    await field('建议模块名称', '商品资料')
    expect(document.body.textContent).toContain('已有同名模块')
    expect(button('预览变更')?.disabled).toBe(true)
    const detail = wrapper.getComponent(ModuleSuggestions)
    detail.findAllComponents({ name: 'LiquidGlassSelect' })[0].vm.$emit('update:modelValue', 'goods')
    await flushPromises()
    document.querySelectorAll<HTMLButtonElement>('.suggestion-layout nav button')[1].click()
    await flushPromises()
    await click('排除整组')
    await click('预览变更')
    await click('确认归类')
    expect(api.confirmModuleSuggestions).toHaveBeenCalledWith('shop', { token: 'verified', groups: [
      { moduleKey: 'goods', name: '商品资料', items: [{ subjectType: 'HTTP_API', subjectId: 1 }] },
    ] })
    expect(document.body.textContent).toContain('部分变更可能已经生效')
    expect(button('确认归类')).toBeUndefined()
    expect(api.getBusinessResources).toHaveBeenCalledTimes(1)
    await click('重新读取目录')
    expect(api.getBusinessResources).toHaveBeenCalledTimes(2)
    expect(api.confirmModuleSuggestions).toHaveBeenCalledTimes(1)
  })

  it('does not report partial results as success or reopen the same plan after closing an error', async () => {
    api.confirmModuleSuggestions.mockResolvedValueOnce({ data: pending })
    await openSuggestions()
    await click('预览变更')
    await click('确认归类')
    expect(document.body.textContent).toContain('无法确认所有资源')
    await click('关闭')
    await click('重新读取模块建议')
    expect(api.confirmModuleSuggestions).toHaveBeenCalledTimes(1)
    expect(api.getBusinessResources).toHaveBeenCalledTimes(2)
    expect(wrapper.findComponent(ModuleSuggestions).exists()).toBe(false)
  })

  it('drops a late confirmation after navigating to a different project', async () => {
    let resolve!: (response: unknown) => void
    api.confirmModuleSuggestions.mockImplementationOnce(() => new Promise(done => { resolve = done }))
    await openSuggestions()
    await click('预览变更')
    await click('确认归类')
    api.getBusinessResources.mockResolvedValueOnce({ data: { ...workspace, projectCode: 'other', projectId: 14, projectName: '另一个项目' } })
    await router.push('/registry/projects/other/resources')
    await flushPromises()
    resolve({ data: workspace })
    await flushPromises()
    expect(wrapper.text()).toContain('另一个项目')
    expect(wrapper.findComponent(ModuleSuggestions).exists()).toBe(false)
  })
})
