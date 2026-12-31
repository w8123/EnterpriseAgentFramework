import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h, reactive } from 'vue'
import { createMemoryHistory, createRouter, RouterView, type Router } from 'vue-router'
import ElementPlus from 'element-plus'
import type { BusinessResource, ResourceWorkspace } from '@/api/projectBusinessResources'
import { markPlatformSessionAnonymous, markPlatformSessionAuthenticated } from '@/auth/platformSession'
import { businessMethodFixture } from '@/test/fixtures/businessMethod'
import CapabilitySemanticPanel from '@/components/semantics/CapabilitySemanticPanel.vue'
import BusinessMethodInvocationPanel from '@/views/capability/components/BusinessMethodInvocationPanel.vue'
import ResourceCapabilityDetail from './ResourceCapabilityDetail.vue'
import { useCapabilityOverlay } from './useCapabilityOverlay'

const api = vi.hoisted(() => ({ getBusinessMethod: vi.fn(), getHttpApi: vi.fn(),
  getBusinessMethodInvocationContext: vi.fn(), invokeBusinessMethod: vi.fn(), getBusinessMethodInvocation: vi.fn(),
  getHttpApiConnection: vi.fn(), getSemanticCards: vi.fn() }))
vi.mock('@/api/businessMethod', () => api)
vi.mock('@/api/businessMethodInvocation', () => api)
vi.mock('@/api/httpApi', () => api)
vi.mock('@/api/projectSemantics', () => api)

const tool = businessMethodFixture()
const method: BusinessResource = { subjectType: 'BUSINESS_METHOD', subjectId: tool.assetId, qualifiedName: tool.qualifiedName,
  title: '查询订单', primaryModuleKey: 'sales', referenceModuleKeys: [], status: 'ACCEPTED', manual: true, revision: 1 }
const http: BusinessResource = { ...method, subjectType: 'HTTP_API', qualifiedName: 'http-api:orders:dev:' + 'a'.repeat(64) }
let workspace: ResourceWorkspace
let overlay: ReturnType<typeof useCapabilityOverlay>
let router: Router
let wrapper: ReturnType<typeof mount>
const query = { tab: 'semantics', moduleKey: 'sales', keyword: '订单' }

function signIn(permissions: string[], sessionId = 'session', projectCode = 'orders') {
  markPlatformSessionAuthenticated({
    sessionId, expiresAt: '2099-01-01T00:00:00Z',
    principal: { userId: 1, username: 'tester', permissionGrants: permissions.map(permissionCode =>
      ({ permissionCode, scopeType: 'PROJECT', scopeValue: projectCode })) },
  })
}

beforeEach(async () => {
  vi.resetAllMocks()
  signIn(['platform:write'])
  workspace = reactive({ projectId: tool.projectId, projectCode: 'orders', projectName: '订单',
    modules: [], resources: [method, http], canManage: true })
  api.getBusinessMethod.mockResolvedValue({ data: tool })
  api.getHttpApi.mockResolvedValue({ data: { summary: { id: http.subjectId, qualifiedName: http.qualifiedName,
    projectId: tool.projectId, projectCode: 'orders', environment: 'dev', httpMethod: 'GET', routeTemplate: '/orders',
    sourceStatus: 'ACCEPTED', sourceKinds: ['MANUAL'], sourceConfirmed: true }, sources: [] } })
    api.getHttpApiConnection.mockResolvedValue({ data: { projectId: tool.projectId, projectCode: 'orders',
      environment: 'dev', qualifiedName: http.qualifiedName, status: 'CONFIGURED', authMode: 'NONE' } })
  const host = defineComponent({ setup() {
    overlay = useCapabilityOverlay({ workspace, rows: workspace.resources, tab: 'semantics' })
    return () => overlay.detailRequested.value
      ? h(ResourceCapabilityDetail, { workspace, row: overlay.detail.value, onClose: overlay.close }) : null
  } })
  router = createRouter({ history: createMemoryHistory(), routes: [
    { path: '/projects/:projectCode/resources', name: 'ProjectBusinessResources', component: host },
  ] })
  await router.push({ name: 'ProjectBusinessResources', params: { projectCode: 'orders' }, query })
  wrapper = mount(RouterView, { attachTo: document.body, global: { plugins: [router, ElementPlus] } })
})
afterEach(() => { wrapper?.unmount(); markPlatformSessionAnonymous(false); document.body.innerHTML = '' })
async function click(label: string) {
  const button = [...document.querySelectorAll('button')].find(item => item.textContent?.trim() === label)!
  button.click()
  await flushPromises()
}

describe('business method invocation from the resource detail', () => {
  const permissions = ['platform:read', 'capability:invoke']
  const context = { ...tool, contractVersion: 1, credentialAvailable: true, businessIdentityRequired: false,
    executable: true, currentContractHash: tool.contractHash, acceptedContractHash: tool.contractHash,
    sourceContractHash: tool.contractHash, executionRevision: 'd'.repeat(64), targetDescription: '订单试调用目标' }
  async function selectTab(tab: string) {
    document.querySelector<HTMLElement>('#tab-' + tab)!.click()
    await flushPromises()
  }
  const contextKey = () => wrapper.getComponent(BusinessMethodInvocationPanel).props('contextKey')

  it('loads the verified method only on opening the tab and keeps its context while navigating tabs', async () => {
    signIn(permissions)
    api.getBusinessMethodInvocationContext.mockResolvedValue({ data: context })
    overlay.inspect(method)
    await flushPromises()
    expect(api.getBusinessMethodInvocationContext).not.toHaveBeenCalled()
    await selectTab('invocation')
    expect(api.getBusinessMethodInvocationContext).toHaveBeenCalledWith(tool.name)
    expect(document.querySelector('.invocation-context')?.textContent).toContain(context.targetDescription)
    const key = contextKey()
    expect(key).toBeTruthy()
    expect(key).not.toBe('project:' + tool.projectCode)
    await selectTab('contract')
    await selectTab('invocation')
    expect(contextKey()).toBe(key)
    expect(api.getBusinessMethodInvocationContext).toHaveBeenCalledTimes(1)
    expect(api.invokeBusinessMethod).not.toHaveBeenCalled()
  })

  it('requires both grants in the current project and discards a response arriving after revocation', async () => {
    signIn(['platform:read'])
    overlay.inspect(method)
    await flushPromises()
    await selectTab('invocation')
    signIn(permissions, 'session', 'other')
    await flushPromises()
    expect(api.getBusinessMethodInvocationContext).not.toHaveBeenCalled()
    let finish!: (result: unknown) => void
    api.getBusinessMethodInvocationContext.mockReturnValueOnce(new Promise(resolve => { finish = resolve }))
    signIn(permissions)
    await flushPromises()
    expect(api.getBusinessMethodInvocationContext).toHaveBeenCalledTimes(1)
    signIn(['platform:read'])
    await flushPromises()
    expect(document.body.textContent).toContain('当前账号不能试调用该业务方法')
    expect(document.querySelector('.invocation-context')).toBeNull()
    api.getBusinessMethodInvocationContext.mockResolvedValue({ data: { ...context, targetDescription: '重新授权的目标' } })
    signIn(permissions)
    await flushPromises()
    finish({ data: context })
    await flushPromises()
    expect(document.querySelector('.invocation-context')?.textContent).toContain('重新授权的目标')
    expect(api.invokeBusinessMethod).not.toHaveBeenCalled()
  })

  it('does not attach a late method detail to a signed-out or replacement session', async () => {
    signIn(permissions)
    let finish!: (result: unknown) => void
    api.getBusinessMethod.mockReturnValueOnce(new Promise(resolve => { finish = resolve }))
    overlay.inspect(method)
    await flushPromises()
    markPlatformSessionAnonymous(false)
    await flushPromises()
    expect(api.getBusinessMethod).toHaveBeenCalledTimes(1)
    expect(wrapper.findComponent(BusinessMethodInvocationPanel).exists()).toBe(false)
    signIn(permissions, 'next-session')
    await flushPromises()
    const current = contextKey()
    finish({ data: { ...tool, name: 'stale_method' } })
    await flushPromises()
    expect(contextKey()).toBe(current)
    expect(wrapper.getComponent(BusinessMethodInvocationPanel).props('methodName')).toBe(tool.name)
  })

  it('revalidates the owner on session and project changes and isolates the next method', async () => {
    signIn(permissions)
    overlay.inspect(method)
    await flushPromises()
    const first = contextKey()
    signIn(permissions, 'next-session')
    await flushPromises()
    const renewed = contextKey()
    expect(renewed).not.toBe(first)
    expect(api.getBusinessMethod).toHaveBeenCalledTimes(2)
    workspace.projectId++
    await flushPromises()
    expect(wrapper.findComponent(BusinessMethodInvocationPanel).exists()).toBe(false)
    expect(document.body.textContent).toContain('该方法与当前项目的资产标识不一致')
    const other = businessMethodFixture({ projectId: workspace.projectId, qualifiedName: 'orders:list', name: 'orders_list' })
    const row = { ...method, subjectId: other.assetId, qualifiedName: other.qualifiedName }
    workspace.resources.push(row)
    api.getBusinessMethod.mockResolvedValue({ data: other })
    api.getBusinessMethodInvocationContext.mockResolvedValue({ data: { ...context, ...other } })
    overlay.inspect(row)
    await flushPromises()
    expect(contextKey()).not.toBe(renewed)
    await selectTab('invocation')
    expect(api.getBusinessMethodInvocationContext).toHaveBeenCalledTimes(1)
    expect(api.getBusinessMethodInvocationContext).toHaveBeenCalledWith(other.name)
  })
})

describe('semantic links in the project workspace', () => {
  it.each([method, http])('opens $subjectType at its own semantics and protects the draft on close', async row => {
    api.getSemanticCards.mockResolvedValue({ data: { projectCode: 'orders', domains: [], cards: [
      { assetKind: row.subjectType, qualifiedName: row.qualifiedName, summary: '订单口径' },
    ] } })
    overlay.inspect(row, 'semantics')
    await flushPromises()
    expect(router.currentRoute.value.query).toMatchObject({ ...query, capabilityPanel: 'semantics' })
    expect(document.querySelector('#tab-semantics')?.getAttribute('aria-selected')).toBe('true')
    expect(document.querySelector('#pane-semantics')?.textContent).toContain('订单口径')
    wrapper.getComponent(CapabilitySemanticPanel).vm.$emit('saved')
    expect(wrapper.getComponent(ResourceCapabilityDetail).emitted('semantic-saved')).toEqual([[]])
    await click('编辑语义')
    overlay.close()
    await flushPromises()
    expect(document.body.textContent).toContain('业务语义尚未保存')
    await click('继续编辑')
    expect(router.currentRoute.value.query.capabilityPanel).toBe('semantics')
    await click('取消')
    overlay.close()
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual(query)
  })

  it.each([
    [{ pageKey: 'order.list', routePath: '/orders' }, { pageKey: 'order.list' }],
    [{ routePath: '/orders' }, { keyword: '/orders' }],
  ])('keeps a page association %o within the original project', async (location, destination) => {
    api.getSemanticCards.mockResolvedValue({ data: { projectCode: 'orders', domains: [], cards: [
      { assetKind: method.subjectType, qualifiedName: method.qualifiedName, pageLocations: [location] },
    ] } })
    await router.push({ query: { ...query, methodDetail: tool.qualifiedName, capabilityPanel: 'semantics' } })
    await flushPromises()
    await click('在页面管理中查看')
    expect(router.currentRoute.value).toMatchObject({ name: 'ProjectBusinessResources', params: { projectCode: 'orders' } })
    expect(router.currentRoute.value.query).toEqual({ tab: 'pages', ...destination })
  })

  it('ignores unsupported panel values and cleans up a direct link without a prior history entry', async () => {
    await router.replace({ query: { ...query, methodDetail: tool.qualifiedName, capabilityPanel: 'invocation' } })
    await flushPromises()
    expect(document.querySelector('#tab-contract')?.getAttribute('aria-selected')).toBe('true')
    expect(api.getSemanticCards).not.toHaveBeenCalled()
    overlay.close()
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual(query)
  })
})
