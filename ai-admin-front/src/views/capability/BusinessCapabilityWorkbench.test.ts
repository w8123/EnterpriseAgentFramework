import { defineComponent, h, onBeforeUnmount, onMounted, computed, ref } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { createMemoryHistory, createRouter, onBeforeRouteLeave } from 'vue-router'
import type { RouteRecordRaw } from 'vue-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import App from '@/App.vue'
import BusinessCapabilityWorkbench from './BusinessCapabilityWorkbench.vue'
import { routes } from '@/router'
import { BUSINESS_CAPABILITY_ROOT, BUSINESS_METHOD_CATALOG_PATH, HTTP_API_CATALOG_PATH } from './businessCapabilityRoutes'
import { useCatalogClassificationMode } from './composables/useCatalogClassificationMode'
import { useCapabilityWorkbenchActions } from './composables/useCapabilityWorkbenchActions'

const scopeIsActive = ref(false)
const scopeCanLoadData = ref(false)
const scopeSelection = ref<number | 'all' | null>(null)
const readableProjects = ref([{ id: 35, name: '订单项目', projectCode: 'bzjs20', projectKind: 'REGISTERED' as const }])
const mocks = vi.hoisted(() => ({
  listChanges: vi.fn(),
  syncSdk: vi.fn(),
  rescan: vi.fn(),
  blockers: vi.fn(),
  sessionId: null as any,
  sessionUser: null as any,
}))

vi.mock('@/api/registry', () => ({
  listCapabilityChanges: mocks.listChanges,
  reviewCapabilityDiffItem: vi.fn(),
  rollbackCapabilityDiffItem: vi.fn(),
}))
vi.mock('@/api/scanProject', () => ({
  triggerSdkCapabilityScan: mocks.syncSdk,
  triggerRescan: mocks.rescan,
  getScanProjectOperationBlockers: mocks.blockers,
}))
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue')
  mocks.sessionId = ref('session-a')
  mocks.sessionUser = ref({ userId: 1, permissionGrants: [] as Array<{ permissionCode: string; scopeType: string; scopeValue: string }> })
  return { platformSessionId: mocks.sessionId, platformSessionUser: mocks.sessionUser }
})
vi.mock('@/composables/usePageProjectScope', () => ({ usePageProjectScope: () => ({
  currentScopeLabel: computed(() => '订单项目'),
  isActive: computed(() => scopeIsActive.value),
  canLoadData: computed(() => scopeCanLoadData.value),
  selection: computed(() => scopeSelection.value),
  resolution: computed(() => typeof scopeSelection.value === 'number'
    ? { kind: 'project', project: readableProjects.value[0] }
    : scopeSelection.value === 'all' ? { kind: 'all' } : null),
  requestParams: computed(() => typeof scopeSelection.value === 'number' ? { projectId: scopeSelection.value, projectCode: 'bzjs20' } : undefined),
  readableProjects: computed(() => readableProjects.value),
  canSelectAll: computed(() => true),
  isCatalogLoading: computed(() => false),
  requiresProjectCode: computed(() => false),
  selectScope: vi.fn(),
  refreshCatalog: vi.fn(),
}) }))

const wrappers: ReturnType<typeof mount>[] = []
beforeEach(() => {
  vi.clearAllMocks()
  mocks.listChanges.mockResolvedValue({ data: { records: [], total: 0, pending: 0 } })
  mocks.syncSdk.mockResolvedValue({ data: { projectId: 35, projectCode: 'bzjs20', instanceId: 'i1', targetUrl: 'http://127.0.0.1', capabilityCount: 6, businessResponse: {} } })
  mocks.sessionId.value = 'session-a'
  mocks.sessionUser.value = { userId: 1, permissionGrants: [] }
  readableProjects.value = [{ id: 35, name: '订单项目', projectCode: 'bzjs20', projectKind: 'REGISTERED' }]
})
afterEach(() => {
  wrappers.splice(0).forEach(wrapper => wrapper.unmount())
  scopeIsActive.value = false
  scopeCanLoadData.value = false
  scopeSelection.value = null
  document.body.innerHTML = ''
})

function workbenchRouter(panel: (kind: string) => ReturnType<typeof defineComponent>) {
  const withPanels = (record: RouteRecordRaw): RouteRecordRaw => ({ ...record,
    ...('component' in record ? { component: record.name === 'BusinessCapabilityWorkbench'
      ? BusinessCapabilityWorkbench
      : record.name === 'BusinessMethodCatalog' ? panel('java')
      : record.name === 'HttpApiCatalog' ? panel('http')
      : defineComponent({ template: '<router-view />' }) } : {}),
    ...('children' in record ? { children: record.children?.map(withPanels) } : {}),
  }) as RouteRecordRaw
  return createRouter({ history: createMemoryHistory(), routes: routes.map(withPanels) })
}

async function goBack(router: ReturnType<typeof createRouter>) {
  const returned = new Promise<void>(resolve => { const stop = router.afterEach(() => { stop(); resolve() }) })
  router.back()
  await returned
  await flushPromises()
}

const projectQuery = { projectId: '35', projectCode: 'bzjs20', methodKeyword: '查询', methodEnabled: 'false',
  methodPage: '2', apiKeyword: '/orders', apiMethod: 'GET', apiEnvironment: 'dev', apiSourceStatus: 'CURRENT', apiPage: '3' }

function adjustmentPanel(allowed = ref(true), beforeExit = async () => true) {
  return (kind: string) => defineComponent({ setup() {
    const mode = useCatalogClassificationMode()!
    onBeforeUnmount(mode.register(allowed, beforeExit))
    return () => h('div', { 'data-adjustment': mode.active.value ? 'active' : 'browse' }, kind)
  } })
}

async function enterAdjustment(wrapper: ReturnType<typeof mount>) {
  const btn = wrapper.findAll('button').find(item => item.text() === '分类管理')
  expect(btn).toBeDefined()
  await btn!.trigger('click')
  await flushPromises()
}

async function exitAdjustment(wrapper: ReturnType<typeof mount>) {
  const button = wrapper.findAll('button').find(item => item.text() === '退出调整')
  expect(button).toBeDefined()
  await button!.trigger('click')
  await flushPromises()
}

describe('business capability workbench', () => {
  it('exposes direct classification management without retired sub-workspace switches or AI/graph tools', async () => {
    const router = workbenchRouter(kind => defineComponent({ template: `<div>${kind}</div>` }))
    await router.push({ path: BUSINESS_METHOD_CATALOG_PATH, query: projectQuery })
    const wrapper = mount(App, { global: { plugins: [router, ElementPlus] } }); wrappers.push(wrapper)
    await flushPromises()
    expect(wrapper.find('.app-page-header .business-capability-catalog-actions').exists()).toBe(true)
    expect(wrapper.find('.business-capability-workspaces').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('接入与变更')
    expect(wrapper.text()).not.toContain('批量整理说明')
    expect(wrapper.text()).not.toContain('关联分析')
    const trigger = wrapper.findAll('button').find(item => item.text() === '分类管理')!
    expect(trigger.attributes('disabled')).toBeDefined()
    await trigger.trigger('click'); await flushPromises()
    expect(wrapper.findAll('button').some(item => item.text() === '退出调整')).toBe(false)
  })

  it('enters and exits classification management in place without changing the catalog query or pane', async () => {
    scopeIsActive.value = true
    scopeCanLoadData.value = true
    scopeSelection.value = 35
    const router = workbenchRouter(adjustmentPanel())
    await router.push({ path: BUSINESS_METHOD_CATALOG_PATH, query: projectQuery })
    const wrapper = mount(App, { attachTo: document.body, global: { plugins: [router, ElementPlus] } }); wrappers.push(wrapper)
    await flushPromises()
    const pane = wrapper.get('[data-adjustment]').element
    expect(wrapper.get('[data-adjustment]').attributes('data-adjustment')).toBe('browse')
    expect(wrapper.find('.capability-header-scope-select').exists()).toBe(true)
    await enterAdjustment(wrapper)
    expect(wrapper.get('[data-adjustment]').attributes('data-adjustment')).toBe('active')
    expect(wrapper.get('[data-adjustment]').element).toBe(pane)
    expect(router.currentRoute.value.query).toEqual(projectQuery)
    expect(wrapper.find('.capability-header-scope-select').exists()).toBe(false)
    expect(wrapper.findAll('[role="tab"]').map(tab => tab.text())).toEqual(['业务方法', 'HTTP API'])
    expect(wrapper.findAll('button').filter(item => item.text() === '退出调整')).toHaveLength(1)
    await exitAdjustment(wrapper)
    expect(wrapper.get('[data-adjustment]').attributes('data-adjustment')).toBe('browse')
    expect(router.currentRoute.value.query).toEqual(projectQuery)
    expect(wrapper.find('.capability-header-scope-select').exists()).toBe(true)
    expect(document.activeElement).toBe(wrapper.findAll('button').find(item => item.text() === '分类管理')!.element)
  })

  it('retains adjustment when a draft rejects exit and exits after the guard allows it', async () => {
    const guard = vi.fn().mockResolvedValue(false)
    const router = workbenchRouter(adjustmentPanel(ref(true), guard))
    await router.push({ path: HTTP_API_CATALOG_PATH, query: projectQuery })
    const wrapper = mount(App, { global: { plugins: [router, ElementPlus] } }); wrappers.push(wrapper)
    await flushPromises(); await enterAdjustment(wrapper); await exitAdjustment(wrapper)
    expect(wrapper.get('[data-adjustment]').attributes('data-adjustment')).toBe('active')
    guard.mockResolvedValue(true)
    await exitAdjustment(wrapper)
    expect(wrapper.get('[data-adjustment]').attributes('data-adjustment')).toBe('browse')
  })

  it('keeps adjustment through filtering but resets it on tab and project changes', async () => {
    const router = workbenchRouter(adjustmentPanel())
    await router.push({ path: BUSINESS_METHOD_CATALOG_PATH, query: projectQuery })
    const wrapper = mount(App, { global: { plugins: [router, ElementPlus] } }); wrappers.push(wrapper)
    await flushPromises(); await enterAdjustment(wrapper)
    await router.push({ query: { ...projectQuery, methodKeyword: '订单', methodPage: '1' } }); await flushPromises()
    expect(wrapper.get('[data-adjustment]').attributes('data-adjustment')).toBe('active')
    await wrapper.get('#tab-http-apis').trigger('click'); await flushPromises()
    expect(wrapper.get('[data-adjustment]').attributes('data-adjustment')).toBe('browse')
    await enterAdjustment(wrapper)
    await router.push({ query: { ...router.currentRoute.value.query, projectId: '36', projectCode: 'bzjs21' } }); await flushPromises()
    expect(wrapper.get('[data-adjustment]').attributes('data-adjustment')).toBe('browse')
  })

  it('resets adjustment when the current project write permission is revoked', async () => {
    const allowed = ref(true)
    const router = workbenchRouter(adjustmentPanel(allowed))
    await router.push({ path: BUSINESS_METHOD_CATALOG_PATH, query: projectQuery })
    const wrapper = mount(App, { global: { plugins: [router, ElementPlus] } }); wrappers.push(wrapper)
    await flushPromises(); await enterAdjustment(wrapper)
    allowed.value = false; await flushPromises()
    expect(wrapper.get('[data-adjustment]').attributes('data-adjustment')).toBe('browse')
  })

  it('keeps the current pane visible while its unsaved editor guards a tab switch', async () => {
    let resolveLeave!: (value: boolean) => void
    const router = workbenchRouter(kind => defineComponent({ setup() {
      const guarding = ref(false)
      if (kind === 'java') onBeforeRouteLeave(() => {
        guarding.value = true
        return new Promise<boolean>(resolve => { resolveLeave = value => { guarding.value = false; resolve(value) } })
      })
      return { kind, guarding }
    }, template: '<div><textarea v-if="kind === \'java\'">未保存的分类输入</textarea><p v-if="guarding">保留编辑或放弃输入</p>{{ kind }}</div>' }))
    await router.push({ path: BUSINESS_METHOD_CATALOG_PATH, query: projectQuery })
    const wrapper = mount(App, { global: { plugins: [router, ElementPlus] } }); wrappers.push(wrapper)
    await flushPromises()
    await wrapper.get('#tab-http-apis').trigger('click'); await flushPromises()
    expect(router.currentRoute.value.path).toBe(BUSINESS_METHOD_CATALOG_PATH)
    expect(wrapper.get('#tab-java-methods').attributes('aria-selected')).toBe('true')
    resolveLeave(false); await flushPromises()
    expect(wrapper.get('#tab-java-methods').attributes('aria-selected')).toBe('true')
    await wrapper.get('#tab-http-apis').trigger('click'); await flushPromises()
    resolveLeave(true); await flushPromises()
    expect(router.currentRoute.value.path).toBe(HTTP_API_CATALOG_PATH)
    expect(wrapper.get('#tab-http-apis').attributes('aria-selected')).toBe('true')
  })

  it('surfaces SDK sync, conditional pending-changes warning notice and changes drawer for authorized projects', async () => {
    scopeIsActive.value = true
    scopeCanLoadData.value = true
    scopeSelection.value = 35
    mocks.sessionUser.value = {
      userId: 1,
      permissionGrants: [
        { permissionCode: 'platform:read', scopeType: 'PROJECT', scopeValue: 'bzjs20' },
        { permissionCode: 'platform:write', scopeType: 'PROJECT', scopeValue: 'bzjs20' },
      ],
    }
    mocks.listChanges.mockResolvedValue({ data: { records: [], total: 2, pending: 2 } })
    const router = workbenchRouter(kind => defineComponent({ template: `<div>${kind}</div>` }))
    await router.push({ path: BUSINESS_METHOD_CATALOG_PATH, query: projectQuery })
    const wrapper = mount(App, { attachTo: document.body, global: { plugins: [router, ElementPlus] } }); wrappers.push(wrapper)
    await flushPromises()

    expect(wrapper.text()).toContain('同步 SDK')
    expect(wrapper.text()).toContain('待确认变更 (2)')
    expect(wrapper.text()).toContain('当前项目有 2 项契约变化待确认')

    const syncBtn = wrapper.findAll('button').find(item => item.text() === '同步 SDK')!
    await syncBtn.trigger('click'); await flushPromises()
    expect(mocks.syncSdk).toHaveBeenCalledWith(35)

    const reviewBtn = wrapper.findAll('button').find(item => item.text() === '立即处理')!
    await reviewBtn.trigger('click'); await flushPromises()
    expect(document.body.textContent).toContain('契约变更确认')
  })

  it('shows HTTP API auth and add actions in the page header only on the HTTP API tab', async () => {
    scopeIsActive.value = true
    scopeCanLoadData.value = true
    scopeSelection.value = 35
    mocks.sessionUser.value = {
      userId: 1,
      permissionGrants: [
        { permissionCode: 'platform:read', scopeType: 'PROJECT', scopeValue: 'bzjs20' },
        { permissionCode: 'platform:write', scopeType: 'PROJECT', scopeValue: 'bzjs20' },
      ],
    }
    const openAddApi = vi.fn()
    const openApiAuth = vi.fn()
    const router = workbenchRouter(kind => defineComponent({
      setup() {
        if (kind === 'http') {
          const actions = useCapabilityWorkbenchActions()
          const stop = actions?.registerHttpApiActions({ openAddApi, openApiAuth })
          onBeforeUnmount(() => stop?.())
        }
        return () => h('div', kind)
      },
    }))
    await router.push({ path: BUSINESS_METHOD_CATALOG_PATH, query: projectQuery })
    const wrapper = mount(App, { global: { plugins: [router, ElementPlus] } }); wrappers.push(wrapper)
    await flushPromises()

    expect(wrapper.findAll('button').some(item => item.text() === '接口鉴权')).toBe(false)
    expect(wrapper.findAll('button').some(item => item.text() === '添加 API')).toBe(false)
    expect(wrapper.findAll('button').some(item => item.text() === '同步 SDK')).toBe(true)
    expect(wrapper.findAll('button').some(item => item.text() === '变更记录')).toBe(true)

    await wrapper.get('#tab-http-apis').trigger('click'); await flushPromises()
    expect(wrapper.findAll('button').some(item => item.text() === '同步 SDK')).toBe(false)
    expect(wrapper.findAll('button').some(item => item.text() === '变更记录')).toBe(false)
    const authBtn = wrapper.findAll('button').find(item => item.text() === '接口鉴权')
    const addBtn = wrapper.findAll('button').find(item => item.text() === '添加 API')
    expect(authBtn).toBeDefined()
    expect(addBtn).toBeDefined()

    await authBtn!.trigger('click')
    expect(openApiAuth).toHaveBeenCalledTimes(1)
    await addBtn!.trigger('click')
    expect(openAddApi).toHaveBeenCalledTimes(1)
  })

  it('shares a compact header and restores catalog state across tabs and Back', async () => {
    const mounted = vi.fn(), unmounted = vi.fn()
    const panel = (kind: string) => defineComponent({ setup() {
      onMounted(() => mounted(kind)); onBeforeUnmount(() => unmounted(kind))
      return () => kind
    } })
    const router = workbenchRouter(panel)
    await router.push({ path: BUSINESS_METHOD_CATALOG_PATH, query: projectQuery })
    const wrapper = mount(App, { global: { plugins: [router, ElementPlus] } })
    wrappers.push(wrapper)
    await flushPromises()
    expect(wrapper.findAll('h1')).toHaveLength(1)
    expect(wrapper.get('h1').text()).toBe('业务能力')
    expect(wrapper.findAll('.app-page-header')).toHaveLength(1)
    expect(wrapper.get('.app-page-header').classes()).toContain('app-page-header--standard')
    expect(wrapper.get('.app-page-header').classes()).toContain('is-compact')
    expect(wrapper.get('.app-page-header').attributes('data-presentation')).toBe('plain')
    expect(wrapper.findAll('[role="tab"]').map(tab => tab.text())).toEqual(['业务方法', 'HTTP API'])
    expect(mounted.mock.calls).toEqual([['java']])
    const header = wrapper.get('h1').element

    await wrapper.get('#tab-http-apis').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe(HTTP_API_CATALOG_PATH)
    expect(wrapper.get('h1').element).toBe(header)
    expect(wrapper.get('#tab-http-apis').attributes('aria-selected')).toBe('true')
    expect(router.currentRoute.value.query).toEqual(projectQuery)

    await goBack(router)
    expect(router.currentRoute.value.path).toBe(BUSINESS_METHOD_CATALOG_PATH)
    expect(wrapper.get('#tab-java-methods').attributes('aria-selected')).toBe('true')
    expect(unmounted).toHaveBeenCalledWith('http')
    expect(router.currentRoute.value.query).toEqual(projectQuery)
  })

  it.each(['java-methods', 'http-apis'] as const)('redirects retired %s sub-workspaces and groups bookmarks into the unified catalog', async category => {
    const router = workbenchRouter(kind => defineComponent({ template: `<div data-panel="${kind}">${kind}</div>` }))
    for (const workspace of ['sources', 'semantics', 'graph'] as const) {
      await router.push({
        path: `${BUSINESS_CAPABILITY_ROOT}/${category}/${workspace}`,
        query: { ...projectQuery, ...(workspace === 'sources' ? { sourceSection: 'changes' } : {}) },
      })
      await flushPromises()
      expect(router.currentRoute.value.path).toBe(`${BUSINESS_CAPABILITY_ROOT}/${category}`)
      if (workspace === 'sources') {
        expect(router.currentRoute.value.query.changes).toBe('open')
        expect(router.currentRoute.value.query.sourceSection).toBeUndefined()
      }
    }

    await router.push({
      path: `${BUSINESS_CAPABILITY_ROOT}/${category}/groups`,
      query: { ...projectQuery, subjectType: 'GROUP', subjectId: '361', subjectKey: 'group:361' },
    })
    await flushPromises()
    expect(router.currentRoute.value.path).toBe(`${BUSINESS_CAPABILITY_ROOT}/${category}`)
    expect(router.currentRoute.value.query).toMatchObject({ ...projectQuery, classificationId: '361' })
    expect(router.currentRoute.value.query.subjectType).toBeUndefined()
  })

  it('redirects legacy HTTP API detail routes into the in-place apiDetail dialog query', async () => {
    const router = workbenchRouter(kind => defineComponent({ template: `<div data-panel="${kind}">${kind}</div>` }))
    expect(router.resolve(`${HTTP_API_CATALOG_PATH}/42`).name).toBe('HttpApiDetail')
    await router.push({ path: `${HTTP_API_CATALOG_PATH}/42`, query: { projectId: '35', projectCode: 'bzjs20' } })
    await flushPromises()
    expect(router.currentRoute.value.path).toBe(HTTP_API_CATALOG_PATH)
    expect(router.currentRoute.value.query).toEqual({ projectId: '35', projectCode: 'bzjs20', apiDetail: '42' })

    await router.push({ path: '/apis/77', query: { keyword: 'orders' } })
    await flushPromises()
    expect(router.currentRoute.value.path).toBe(HTTP_API_CATALOG_PATH)
    expect(router.currentRoute.value.query).toEqual({ apiKeyword: 'orders', apiDetail: '77' })
  })
})
