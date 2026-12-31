import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import ElementPlus from 'element-plus'
import ProjectBusinessResources from '../ProjectBusinessResources.vue'
import ModuleEditor from './ModuleEditor.vue'
import ResourceHandoff from './ResourceHandoff.vue'
import PageWorkbenchManualPageForm from '../components/page-workbench/PageWorkbenchManualPageForm.vue'
import PageWorkbenchActionPanel from '../components/page-workbench/PageWorkbenchActionPanel.vue'
import PageActionEffectReviewDialog from '../components/page-workbench/PageActionEffectReviewDialog.vue'

const api = vi.hoisted(() => ({ getBusinessResources: vi.fn(), getProjectSemantics: vi.fn(), createWorkbenchPage: vi.fn(), listWorkbenchPages: vi.fn() }))
vi.mock('@/api/projectBusinessResources', () => api)
vi.mock('@/api/pageWorkbench', () => api)
vi.mock('@/api/projectSemantics', () => api)
vi.mock('@/api/embedOps', () => ({ listPageRegistry: vi.fn().mockResolvedValue({ data: [] }) }))
const page = { projectId: 12, projectCode: 'shop', id: 1, pageKey: 'shop.order', name: '订单列表',
  lifecycleStatus: 'ACTIVE', sourceType: 'SDK', lastVerifiedAt: '2026-03-04', actions: [
    { id: 7, actionKey: 'readTable', title: '读取列表', status: 'ACTIVE', riskLevel: 'READ' },
    { id: 8, actionKey: 'filter', title: '条件筛选', status: 'ACTIVE', riskLevel: 'READ' },
    { id: 9, actionKey: 'draft', title: '草稿', status: 'ACTIVE', riskLevel: 'WRITE' },
  ], actionReviewStatuses: { 7: 'APPROVED', 8: 'CONTRACT_CHANGED', 9: 'PENDING' } }
const entry = { subjectType: 'PAGE', subjectId: 1, qualifiedName: page.pageKey, title: page.name, actionCount: 3,
  referenceModuleKeys: [], revision: 0 }
const workspace = { projectId: 12, projectCode: 'shop', projectName: '测试商城', canManage: true,
  projectKind: 'REGISTERED', businessPageUrl: 'http://localhost:5173', modules: [],
  resources: [entry, { ...entry, subjectId: 2, qualifiedName: 'shop.product', title: '商品', actionCount: 0 }] }
let router: Router
let wrapper: ReturnType<typeof mount>
async function click(label: string) {
  await wrapper.findAll('button').find(item => item.text() === label)!.trigger('click')
  await flushPromises()
}
beforeEach(async () => {
  vi.resetAllMocks()
  api.getBusinessResources.mockResolvedValue({ data: workspace })
  api.getProjectSemantics.mockResolvedValue({ data: { projectId: workspace.projectId, projectCode: workspace.projectCode,
    revision: 1, glossary: [], disputes: [], displayItems: [] } })
  api.listWorkbenchPages.mockResolvedValue({ data: [page] })
  router = createRouter({ history: createMemoryHistory(), routes: [
    { path: '/projects/:projectCode/resources', name: 'ProjectBusinessResources', component: ProjectBusinessResources },
  ] })
  await router.push('/projects/shop/resources?tab=pages')
  wrapper = mount(ProjectBusinessResources, { attachTo: document.body, global: { plugins: [router, ElementPlus] } })
  await flushPromises()
})
afterEach(() => { wrapper?.unmount(); document.body.innerHTML = '' })

describe('资源目录选择与效果审核', () => {
  it('在当前目录添加页面，主归属直接使用正式模块键', async () => {
    const moduleKey = 'm_' + 'c'.repeat(32)
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace,
      modules: [{ name: '订单管理', moduleKey, status: 'ACTIVE', revision: 1 }] } })
    await (wrapper.vm as any).load()
    await router.replace({ query: { tab: 'pages', moduleKey } })
    await flushPromises()
    await click('添加页面')
    const form = wrapper.getComponent(PageWorkbenchManualPageForm)
    const inputs = form.findAll('input')
    await inputs[0]!.setValue('order.detail')
    await inputs[1]!.setValue('订单详情')
    await form.get('footer .el-button--primary').trigger('click')
    await flushPromises()
    expect(api.createWorkbenchPage).toHaveBeenCalledWith('shop', expect.objectContaining({
      primaryModuleKey: moduleKey, pageKey: 'order.detail', name: '订单详情', expectedPageId: undefined,
    }))
    expect(router.currentRoute.value.name).toBe('ProjectBusinessResources')
  })
  it('补充 SDK 页面手动动作时锁定来源字段且阻止同键覆盖', async () => {
    await router.replace({ query: { tab: 'pages', panel: 'settings', pageKey: page.pageKey } })
    await flushPromises()
    const edit = Array.from(document.querySelectorAll<HTMLButtonElement>('.page-drawer button'))
      .find(button => button.textContent?.trim() === '编辑页面与手动动作')
    expect(edit).toBeTruthy()
    edit!.click()
    await flushPromises()
    const form = wrapper.getComponent(PageWorkbenchManualPageForm)
    expect(form.find('input[placeholder="例如 订单详情"]').exists()).toBe(false)
    expect(form.text()).toContain(page.pageKey)
    const vm = form.vm as any
    vm.addAction()
    const item = vm.form.actions[0]
    item.actionKey = 'filter'
    item.title = '筛选'
    vm.submit()
    expect(api.createWorkbenchPage).not.toHaveBeenCalled()
    item.actionKey = 'searchLocal'
    vm.submit()
    await flushPromises()
    expect(api.createWorkbenchPage).toHaveBeenCalledWith('shop', expect.objectContaining({
      pageKey: page.pageKey, expectedPageId: page.id, primaryModuleKey: undefined,
      actions: [expect.objectContaining({ actionKey: 'searchLocal' })],
    }))
  })
  it('动作视图暂停页面聚合状态，返回页面后恢复筛选', async () => {
    expect(wrapper.find('.filters').exists()).toBe(false)
    await click('筛选')
    const filter = wrapper.findAllComponents({ name: 'LiquidGlassSelect' }).find(item => item.classes().includes('resource-status'))!
    filter.vm.$emit('update:modelValue', '待核对')
    await flushPromises()
    expect(wrapper.get('.entries article').text()).toContain('商品')
    expect(wrapper.get('.query button').text()).toContain('筛选 (1)')
    await click('按动作')
    expect(wrapper.get('.query button').text()).toBe('筛选')
    expect(wrapper.find('.resource-status').exists()).toBe(false)
    expect(wrapper.find('.review').exists()).toBe(true)
    expect(wrapper.findAll('.entries article')).toHaveLength(3)
    await click('按页面')
    await click('收起筛选')
    expect(wrapper.get('.query button').text()).toContain('筛选 (1)')
    expect(wrapper.findAll('.entries article')).toHaveLength(1)
    expect(wrapper.get('.entries article').text()).toContain('商品')
  })
  it('等待页面明细时保留目录，避免提前显示待核对和空结果', async () => {
    let finish!: (response: unknown) => void
    api.listWorkbenchPages.mockReturnValueOnce(new Promise(resolve => { finish = resolve }))
    await (wrapper.vm as any).load()
    await flushPromises()
    const first = wrapper.get('.entries article')
    expect(first.text()).toContain('订单列表')
    expect(first.get('.state').text()).toBe('读取中…')
    expect(first.text()).not.toContain('待核对')
    expect(first.text()).not.toContain('页面')
    await click('按动作')
    expect(wrapper.text()).toContain('正在读取页面动作与审核状态')
    expect(wrapper.find('.empty').exists()).toBe(false)
    expect(wrapper.find('.footer').exists()).toBe(false)
    finish({ data: [page] })
    await flushPromises()
    expect(wrapper.findAll('.entries article')).toHaveLength(3)
    await click('按页面')
    expect(wrapper.get('.entries article').text()).toContain('SDK')
    expect(wrapper.get('.entries article').text()).toContain('待验证')
    expect(wrapper.findAll('.entries article')[1]!.text()).toContain('待核对')
  })
  it('按资源标识独立选择，支持全选与取消，不打开详情', async () => {
    expect(wrapper.find('.entries input[type="checkbox"]').exists()).toBe(false)
    expect(wrapper.find('.selection').exists()).toBe(false)
    await click('批量选择')
    expect(wrapper.get('.selection').text()).toContain('已选 0 项')
    expect(wrapper.find('.resource-header [aria-haspopup="dialog"]').exists()).toBe(false)
    expect(wrapper.get('.selection .el-button--primary').attributes('disabled')).toBeDefined()
    const boxes = wrapper.findAll('.entries input[type="checkbox"]')
    expect(boxes).toHaveLength(2)
    await boxes[0]!.setValue(true)
    expect(wrapper.get('.selection').text()).toContain('已选 1 项')
    expect((boxes[1]!.element as HTMLInputElement).checked).toBe(false)
    await wrapper.get('.selection input[type="checkbox"]').setValue(true)
    expect(wrapper.get('.selection').text()).toContain('已选 2 项')
    await boxes[1]!.setValue(false)
    expect(wrapper.get('.selection').text()).toContain('已选 1 项')
    expect(router.currentRoute.value.query.pageKey).toBeUndefined()
    await wrapper.get('.entries article .title').trigger('click')
    expect(wrapper.get('.selection').text()).toContain('已选 0 项')
    await wrapper.get('.entries article').trigger('click')
    expect(wrapper.get('.selection').text()).toContain('已选 1 项')
    expect(router.currentRoute.value.query.pageKey).toBeUndefined()
    await click('退出批量')
    expect(wrapper.find('.entries input[type="checkbox"]').exists()).toBe(false)
    await click('按动作')
    expect(wrapper.find('.selection').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('批量选择')
    await click('按页面')
    await click('批量选择')
    expect(wrapper.get('.selection').text()).toContain('已选 0 项')
    await wrapper.get('.selection input').trigger('keydown', { key: 'Escape' })
    expect(wrapper.find('.selection').exists()).toBe(false)
  })
  it('区分详情、单条调整与批量交接，交接只包含本页勾选项', async () => {
    const first = wrapper.get('.entries article')
    expect(first.get('code').attributes('title')).toBe(page.pageKey)
    expect(first.text()).not.toContain('详情')
    await first.get('.owner').trigger('click')
    expect(wrapper.getComponent(ModuleEditor).props('intent')).toEqual({ kind: 'assign', rows: [entry] })
    expect(router.currentRoute.value.query.pageKey).toBeUndefined()
    wrapper.getComponent(ModuleEditor).vm.$emit('close')
    await click('批量选择')
    await first.trigger('click')
    await click('交给我的 AI')
    expect(wrapper.getComponent(ResourceHandoff).props('rows')).toEqual([entry])
    wrapper.getComponent(ResourceHandoff).vm.$emit('close')
    await flushPromises()
    await click('调整归属')
    expect(wrapper.getComponent(ModuleEditor).props('intent')).toEqual({ kind: 'assign', rows: [entry] })
    wrapper.getComponent(ModuleEditor).vm.$emit('close')
    await click('退出批量')
    await first.get('button.title').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.pageKey).toBe(page.pageKey)
  })
  it('分页、换模块和切换页签都退出批量模式', async () => {
    api.getBusinessResources.mockResolvedValue({ data: { ...workspace, resources: Array.from({ length: 13 }, (_, i) =>
      ({ ...entry, subjectId: i + 1, qualifiedName: 'page.' + i })) } })
    await (wrapper.vm as any).load()
    await flushPromises()
    await click('批量选择')
    await wrapper.get('.selection input').setValue(true)
    expect(wrapper.get('.selection').text()).toContain('已选 10 项')
    wrapper.getComponent({ name: 'LiquidGlassPagination' }).vm.$emit('update:currentPage', 2)
    await flushPromises()
    expect(wrapper.find('.selection').exists()).toBe(false)
    await click('批量选择')
    await wrapper.get('.selection input').setValue(true)
    expect(wrapper.get('.selection').text()).toContain('已选 3 项')
    await router.push({ query: { tab: 'pages', moduleKey: '~unassigned' } })
    await flushPromises()
    expect(wrapper.find('.selection').exists()).toBe(false)
    await click('批量选择')
    await click('业务能力')
    expect(wrapper.find('.selection').exists()).toBe(false)
    expect(wrapper.get('.resource-header').text()).toContain('交给我的 AI')
  })
  it('按动作时点击所属页面打开页面详情，点击动作名称定位到该动作', async () => {
    await click('按动作')
    const row = wrapper.findAll('.entries article')[1]!
    await row.get('button[aria-label="页面详情 订单列表"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.pageKey).toBe(page.pageKey)
    expect(router.currentRoute.value.query.panel).toBeUndefined()
    expect(router.currentRoute.value.query.actionKey).toBeUndefined()
    await router.replace({ query: { tab: 'pages' } })
    await flushPromises()
    await row.get('button.title').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toMatchObject({ pageKey: page.pageKey, panel: 'actions', actionKey: 'filter' })
  })
  it('动作已移除时不自动改选其他动作，手动选择后详情与审核对象保持一致', async () => {
    await router.replace({ query: { tab: 'pages', pageKey: page.pageKey, actionKey: 'removed' } })
    await flushPromises()
    const panel = wrapper.getComponent(PageWorkbenchActionPanel)
    expect(panel.text()).toContain('链接中的动作已不在当前页面')
    expect(panel.text()).not.toContain('审核操作效果')
    panel.getComponent({ name: 'LiquidGlassSelect' }).vm.$emit('update:modelValue', 'draft')
    await flushPromises()
    expect(panel.get('.operation-contract-detail h3').text()).toBe('草稿')
    expect(panel.getComponent(PageActionEffectReviewDialog).props('actionKey')).toBe('draft')
  })
  it('区分验证、目录启用和动作效果，按动作定位并在审核后重新读取状态', async () => {
    expect(wrapper.get('.entries').text()).toContain('待验证')
    expect(wrapper.get('.entries').text()).toContain('契约变化待重审 1')
    await click('按动作')
    const entries = wrapper.findAll('.entries article')
    expect(entries).toHaveLength(3)
    expect(entries[0]!.text()).toContain('已审核')
    expect(entries[1]!.text()).toContain('契约变化待重审')
    expect(entries[2]!.text()).toContain('待审核')
    await wrapper.get('.keyword input').setValue('订单 filter')
    expect(wrapper.findAll('.entries article')).toHaveLength(1)
    await click('核对效果')
    expect(router.currentRoute.value.query).toMatchObject({ pageKey: page.pageKey, actionKey: 'filter', panel: 'actions' })
    api.listWorkbenchPages.mockResolvedValueOnce({ data: [{ ...page, actionReviewStatuses: { 8: 'APPROVED' } }] })
    wrapper.getComponent(PageActionEffectReviewDialog).vm.$emit('reviewed')
    await flushPromises()
    expect(api.listWorkbenchPages).toHaveBeenCalledTimes(2)
    expect(wrapper.get('.entries article').text()).toContain('已审核')
    expect(document.body.querySelector('.page-drawer')?.textContent).toContain('已审核')
    expect(document.body.querySelector('.page-drawer')?.textContent).not.toContain('契约变化待重审')
    expect(router.currentRoute.value.query.actionKey).toBe('filter')
  })
  it('效果审核过滤和关键词必须命中同一动作', async () => {
    await click('筛选')
    const review = wrapper.findAllComponents({ name: 'LiquidGlassSelect' })
      .find(item => item.classes().includes('review'))
    expect(review).toBeDefined()
    review!.vm.$emit('update:modelValue', 'PENDING')
    await wrapper.get('.keyword input').setValue('filter')
    expect(wrapper.find('.entries').exists()).toBe(false)
    await wrapper.get('.keyword input').setValue('')
    await click('按动作')
    expect(wrapper.findAll('.entries article')).toHaveLength(1)
    expect(wrapper.get('.entries article').text()).toContain('草稿')
  })
})
