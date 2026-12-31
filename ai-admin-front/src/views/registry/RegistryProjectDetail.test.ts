import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import { markPlatformSessionAuthenticated, resetPlatformSessionForTest } from '@/auth/platformSession'
import RegistryProjectDetail from './RegistryProjectDetail.vue'
import ProjectResourceGrantsDrawer from './components/ProjectResourceGrantsDrawer.vue'

const api = vi.hoisted(() => ({ get: vi.fn() }))
vi.mock('@/api/request', () => ({ controlRequest: api }))

const project = {
  id: 7, name: '商城', projectCode: 'mall', projectKind: 'REGISTERED', environment: 'dev',
  visibility: 'PRIVATE', owner: '王明', projectBackground: '仅在项目资料或编辑器可见',
}
const scan = { ...project, id: 8, projectCode: 'office', projectKind: 'SCAN', name: '办公' }
const scope = { projectId: project.id, projectCode: project.projectCode }
let view: VueWrapper
let pendingRegistrations: unknown[]
let pendingChanges: number

function authorize(permissions: string[]) {
  markPlatformSessionAuthenticated({
    sessionId: 'project-test',
    expiresAt: '2099-09-01T00:00:00Z',
    principal: {
      userId: 1, username: 'tester',
      permissionGrants: permissions.map(permissionCode => ({ permissionCode, scopeType: 'PROJECT', scopeValue: 'mall' })),
    },
  })
}

async function show(permissions: string[]) {
  authorize(permissions)
  const router = createRouter({ history: createMemoryHistory(), routes: [
    { path: '/projects/:projectCode', component: RegistryProjectDetail },
    { path: '/projects/:projectCode/resources', name: 'ProjectBusinessResources', component: { template: '<div />' } },
  ] })
  await router.push('/projects/mall')
  view = mount(RegistryProjectDetail, {
    global: {
      plugins: [router, createPinia(), ElementPlus],
      stubs: {
        ProjectResourceGrantsDrawer: true, ProjectEditDrawer: true, ProjectDetailActivity: true,
        AiHandoffButton: true, GlassDialog: true,
        AppDrawer: { props: ['modelValue'], template: '<section v-if="modelValue"><slot /></section>' },
        LiquidGlassDropdown: { name: 'LiquidGlassDropdown', template: '<div><slot/><slot name="dropdown"/></div>' },
        ElDropdownMenu: { template: '<ul><slot/></ul>' },
        ElDropdownItem: { template: '<li><slot/></li>' },
      },
    },
  })
  await flushPromises()
  return router
}

beforeEach(() => {
  pendingRegistrations = []
  pendingChanges = 0
  api.get.mockReset().mockImplementation(async (url: string) => {
    if (url === '/api/scan-projects') return { data: [project, scan] }
    if (url === '/api/scan-projects/7') return { data: project }
    if (url === '/api/scan-projects/8') return { data: scan }
    if (url.endsWith('/instances')) return { data: url.includes('/office/') ? [] : [
      { ...scope, id: 1, instanceId: 'a', status: 'ONLINE' },
      { ...scope, id: 2, instanceId: 'b', status: 'DISABLED' },
    ] }
    if (url.endsWith('/business-resources')) return { data: { ...scope, modules: [], resources: [] } }
    if (url.endsWith('/changes')) return { data: {
      records: pendingChanges ? [{ ...scope, name: '查询订单' }] : [], pending: pendingChanges, total: pendingChanges,
    } }
    if (url.endsWith('/sdk-registration-attempts')) return { data: { ...scope, items: pendingRegistrations } }
    if (url === '/api/agents') return { data: [{ ...scope, definitionAuthority: 'SDK', configStatus: 'PUBLISHED' }] }
    if (url.endsWith('/workflows/search')) return { data: { total: 0, records: [] } }
    return { data: {} }
  })
})

afterEach(() => {
  view?.unmount()
  resetPlatformSessionForTest()
})

it('keeps the three sections and shows healthy SDK agents in the grid without an extra notice', async () => {
  await show(['*'])
  expect(view.findAll('h2').map(el => el.text())).toEqual(['接入与上报', '项目资源', '编排与发布'])
  expect(view.findAll('.task-entry')).toHaveLength(9)
  expect(view.text()).toContain('配置 SDK、业务身份和对话框嵌入')
  expect(view.text()).toContain('接入和维护页面、业务能力与语义')
  expect(view.text()).toContain('1 / 2 实例在线')
  expect(view.text()).toContain('代码 Agent 接入状态')
  expect(view.text()).not.toMatch(/项目资源授权|SDK 资源授权/)
  expect(view.text()).toContain('业务数据索引')
  expect(view.text()).not.toMatch(/项目背景|业务语义|已通过代码声明/)
  expect(api.get.mock.calls.filter(([url]) => url === '/api/agents')).toHaveLength(1)
  expect(api.get.mock.calls.some(([url]) => url.endsWith('/onboarding-manifest'))).toBe(false)
  await view.findAll('.task-entry').find(item => item.text().includes('AI Coding'))!.trigger('click')
  await flushPromises()
  expect(api.get.mock.calls.some(([url]) => url.endsWith('/onboarding-manifest'))).toBe(true)
  authorize(['platform:read'])
  await flushPromises()
  expect(view.find('glass-dialog-stub').exists()).toBe(false)
  expect(view.text()).not.toMatch(/AI Coding|项目成员|业务数据索引|代码 Agent 接入状态/)
})

it('仅在业务资源管理旁显示非零待确认数，读者点击直达业务能力的待确认列表', async () => {
  const router = await show(['platform:read'])
  expect(view.find('.task-row .pending').exists()).toBe(false)
  pendingChanges = 3
  await view.get('button[aria-label="刷新"]').trigger('click')
  await flushPromises()
  const pending = view.get('.task-row .pending')
  expect(pending.text()).toBe('3 项待确认')
  expect(pending.element.parentElement?.textContent).toContain('业务资源管理')
  expect(view.text()).not.toMatch(/查询订单|变更摘要|处理记录/)
  expect(api.get.mock.calls.filter(([url]) => url.endsWith('/changes')).map(([, options]) => options.params))
    .toEqual(Array(2).fill({ state: 'PENDING', current: 1, size: 0 }))
  await pending.trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.name).toBe('ProjectBusinessResources')
  expect(router.currentRoute.value.params).toEqual({ projectCode: 'mall' })
  expect(router.currentRoute.value.query).toEqual({ tab: 'capabilities', tool: 'changes' })
  authorize([])
  await flushPromises()
  expect(view.find('.task-row .pending').exists()).toBe(false)
})

it('opens code definition grants only from the affected Agent, taking the rejected alias along', async () => {
  pendingRegistrations.push({
    code: 'stock', revision: 7, diagnostic: 'SDK_AGENT_MODEL_GRANT_REQUIRED', modelAlias: 'catalog', currentModelStatus: 'NOT_GRANTED',
  })
  await show(['*'])
  expect(view.get('.workbench-grid').text()).not.toMatch(/项目资源授权|SDK 资源授权/)
  const drawer = view.getComponent(ProjectResourceGrantsDrawer)
  expect(drawer.props('modelValue')).toBe(false)
  await view.findAll('button').find(item => item.text() === '立即授权模型别名')!.trigger('click')
  expect(drawer.props()).toMatchObject({
    modelValue: true, projectId: 7, projectCode: 'mall', initialModelAlias: 'catalog', initialUsage: 'definitions',
  })
  authorize(['platform:read', 'agent:read'])
  await flushPromises()
  expect(drawer.props('modelValue')).toBe(false)
  expect(view.text()).not.toContain('立即授权模型别名')
})

it('allows a reader to look up background without requesting any credentials or write actions', async () => {
  await show(['platform:read'])
  expect(view.text()).toContain('查看项目资料')
  expect(view.findAll('.task-entry:disabled').map(button => button.get('strong').text())).toEqual(['Agent 管理', 'Workflow 编排'])
  expect(view.text()).not.toMatch(/项目背景|AI Coding|编辑项目|删除项目|配置系统地址|项目成员|业务数据索引/)
  expect(api.get.mock.calls.map(([url]) => url).join(' ')).not.toMatch(/agents|workflows|credential|manifest|biz-index/)
  view.findComponent({ name: 'LiquidGlassDropdown' }).vm.$emit('command', 'view')
  await flushPromises()
  expect(view.text()).toContain(project.projectBackground)
})

it('keeps member administration independent and drops SDK-only actions when changing projects', async () => {
  const router = await show(['platform:read', 'project:member:manage'])
  expect(view.text()).toContain('项目成员')
  expect(view.text()).not.toContain('编辑项目')
  await router.push('/projects/office')
  await flushPromises()
  expect(view.text()).toContain('办公')
  expect(view.text()).not.toMatch(/项目接入工作台|项目成员|项目资源授权|代码 Agent 接入状态/)
  expect(view.text()).toContain('AI 改造记录')
})
