import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import A2aHubLayout from './A2aHubLayout.vue'
import A2aPublicationList from './publications/A2aPublicationList.vue'
import A2aRemoteAgentCatalog from './remote-agents/A2aRemoteAgentCatalog.vue'
import A2aTaskCenter from './tasks/A2aTaskCenter.vue'

const mocks = vi.hoisted(() => ({
  status: vi.fn(), tasks: vi.fn(), publications: vi.fn(), remoteAgents: vi.fn(),
  agents: vi.fn(), profiles: vi.fn(), create: vi.fn(), createRevision: vi.fn(),
  discover: vi.fn(), taskDetail: vi.fn(), remoteDetail: vi.fn(), credentials: vi.fn(),
  permissions: ['*'],
}))
vi.mock('@/api/a2aHub', () => ({
  getA2aHubStatus: mocks.status, listA2aTasks: mocks.tasks,
  listA2aPublications: mocks.publications, listA2aRemoteAgents: mocks.remoteAgents,
  listA2aTrustProfiles: mocks.profiles, createA2aPublication: mocks.create,
  createA2aPublicationRevision: mocks.createRevision,
  discoverA2aRemoteAgent: mocks.discover,
  getA2aPublication: vi.fn(), preflightA2aPublication: vi.fn(), publishA2aPublication: vi.fn(),
  resumeA2aPublication: vi.fn(), suspendA2aPublication: vi.fn(),
  approveA2aRemoteAgentRevision: vi.fn(), disableA2aRemoteAgent: vi.fn(),
  enableA2aRemoteAgent: vi.fn(), getA2aRemoteAgent: mocks.remoteDetail, listA2aCredentials: mocks.credentials,
  rediscoverA2aRemoteAgent: vi.fn(), rejectA2aRemoteAgentRevision: vi.fn(),
  cancelA2aTask: vi.fn(), getA2aArtifactPayload: vi.fn(), getA2aMessagePayload: vi.fn(), getA2aTask: mocks.taskDetail,
}))
vi.mock('@/api/workflow', () => ({ listAgents: mocks.agents, getAgentConfigVersion: vi.fn() }))
vi.mock('@/auth/usePlatformCan', () => ({
  usePlatformCan: () => ({ can: (permission: string) => mocks.permissions.includes('*') || mocks.permissions.includes(permission) }),
}))
vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), warning: vi.fn(), error: vi.fn() },
  ElMessageBox: { confirm: vi.fn() },
}))

const slot = { template: '<div><slot /></div>' }
const wrappers: VueWrapper[] = []
async function openHub(path = '/a2a-hub/publications') {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/a2a-hub', component: A2aHubLayout, redirect: '/a2a-hub/publications', children: [
      { path: 'publications', component: A2aPublicationList },
      { path: 'remote-agents', component: A2aRemoteAgentCatalog },
      { path: 'tasks', component: A2aTaskCenter },
      { path: 'trust', component: { template: '<div>信任工作区</div>' } },
    ] }],
  })
  await router.push(path)
  await router.isReady()
  const wrapper = mount({ template: '<router-view />' }, {
    global: {
      plugins: [router], directives: { loading: () => {} },
      stubs: {
        WorkbenchPage: slot,
        PageHeader: { template: '<header><slot name="actions" /></header>' },
        WorkbenchPanel: { props: ['title', 'description'], template: '<section><h2>{{ title }}</h2><p>{{ description }}</p><slot name="actions" /><slot /><slot name="footer" /></section>' },
        LiquidGlassNav: { template: '<nav><slot /></nav>' },
        LiquidGlassDropdown: { name: 'LiquidGlassDropdown', emits: ['command'], template: '<div><slot /><slot name="dropdown" /></div>' },
        LiquidGlassButton: { emits: ['click'], template: '<button @click="$emit(\'click\')"><slot /></button>' },
        LiquidGlassControl: slot, LiquidGlassFilterBar: slot, LiquidGlassSelect: true, LiquidGlassInput: true,
        LiquidGlassTable: { template: '<section><slot name="toolbar" /><slot /></section>' },
        LiquidGlassNotice: { props: ['title', 'description'], template: '<aside class="notice">{{ title }} {{ description }}</aside>' },
        LiquidGlassEmptyState: { props: ['title'], template: '<div>{{ title }}<slot /></div>' },
        AppDialog: { props: ['modelValue', 'title'], template: '<section v-if="modelValue" class="dialog"><h3>{{ title }}</h3><slot /><slot name="footer" /></section>' },
        AppDrawer: { props: ['modelValue'], template: '<section v-if="modelValue" class="drawer"><slot /></section>' },
        AgentCardPreview: true, TaskTimeline: true,
        ElIcon: slot, ElDropdownMenu: slot, ElDropdownItem: slot,
        ElForm: slot, ElFormItem: slot, ElSteps: slot, ElStep: true,
        ElSelect: true, ElOption: true, ElInput: true,
        ElButton: slot, ElTag: slot, ElDescriptions: slot, ElDescriptionsItem: slot,
        ElDivider: true, ElCheckbox: true, ElInputNumber: true, ElDatePicker: true, ElTabPane: true,
        ElTable: { name: 'ElTable', props: ['data'], template: '<div class="table" />' }, ElTableColumn: true,
      },
    },
  })
  wrappers.push(wrapper)
  await flushPromises()
  return { wrapper, router }
}
async function click(wrapper: VueWrapper, text: string) {
  const button = wrapper.findAll('button').find(item => item.text().trim() === text)
  expect(button, `missing button: ${text}`).toBeDefined()
  await button!.trigger('click')
  await flushPromises()
}

describe('A2A four-tab workspace', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.permissions = ['*']
    mocks.status.mockResolvedValue({ data: { protocolEnabled: true } })
    for (const list of [mocks.tasks, mocks.publications, mocks.remoteAgents, mocks.profiles]) list.mockResolvedValue({ data: { items: [], total: 0 } })
    mocks.agents.mockResolvedValue({ data: [] })
  })
  afterEach(() => wrappers.splice(0).forEach(wrapper => wrapper.unmount()))

  it('exposes the four streamlined workspace tabs with publications at the root', async () => {
    const { wrapper, router } = await openHub('/a2a-hub')
    expect(router.currentRoute.value.path).toBe('/a2a-hub/publications')
    expect(wrapper.findAll('nav a').map(link => link.text().trim())).toEqual(['对外服务', '外部 Agent', '协作任务', '信任与策略'])
    await router.push('/a2a-hub/trust')
    await flushPromises()
    expect(wrapper.find('nav [aria-current="page"]').text().trim()).toBe('信任与策略')
  })

  it('surfaces an explicit warning notice when the public A2A protocol gateway is disabled', async () => {
    mocks.status.mockResolvedValue({ data: { protocolEnabled: false } })
    const { wrapper } = await openHub()
    expect(wrapper.find('.notice').text()).toContain('reachai.a2a-hub.enabled=false')
  })

  it('opens usage guidance directly from the header button', async () => {
    const { wrapper } = await openHub('/a2a-hub/remote-agents')
    expect(wrapper.find('.dialog').exists()).toBe(false)
    await click(wrapper, '使用说明')
    expect(wrapper.find('.dialog h3').text()).toBe('A2A 使用说明')
    expect(wrapper.find('.dialog').text()).toContain('对外服务')
  })

  it('restores all directions when returning to the main task view and follows direction history', async () => {
    const { router } = await openHub('/a2a-hub/tasks?direction=OUTBOUND')
    expect(mocks.tasks).toHaveBeenLastCalledWith(expect.objectContaining({ direction: 'OUTBOUND' }))
    await router.push('/a2a-hub/tasks')
    await flushPromises()
    expect(mocks.tasks).toHaveBeenLastCalledWith(expect.objectContaining({ direction: undefined }))
    await router.push('/a2a-hub/tasks?direction=INBOUND&state=TASK_STATE_AUTH_REQUIRED')
    await flushPromises()
    expect(mocks.tasks).toHaveBeenLastCalledWith(expect.objectContaining({ direction: 'INBOUND', state: 'TASK_STATE_AUTH_REQUIRED' }))
    await router.push('/a2a-hub/tasks?direction=INVALID&state=INVALID')
    await flushPromises()
    expect(mocks.tasks).toHaveBeenLastCalledWith(expect.objectContaining({ direction: undefined, state: undefined }))
  })
it('shows a pending revision to readers without management controls or credential lookups', async () => {
    mocks.permissions = ['a2a-hub:read']
    const remoteAgent = { id: 17, displayName: '外部服务', status: 'TRUSTED', remoteAgentKey: 'sample' }
    mocks.remoteAgents.mockResolvedValue({ data: { items: [remoteAgent], total: 1 } })
    mocks.remoteDetail.mockResolvedValue({ data: { remoteAgent, revisions: [{
      id: 3, revisionNo: 2, agentCardSha256: 'b'.repeat(64), name: '候选修订', reviewStatus: 'PENDING', supportedInterfaces: [], authenticationOptions: [],
      defaultInputModes: [], defaultOutputModes: [], protocolSkills: [],
    }] } })
    const { wrapper } = await openHub('/a2a-hub/remote-agents')
    wrapper.getComponent({ name: 'ElTable' }).vm.$emit('row-click', remoteAgent)
    await flushPromises()
    const drawer = wrapper.get('.drawer')
    expect(drawer.text()).toContain('候选修订')
    expect(drawer.text()).not.toContain('重新发现')
    expect(drawer.text()).not.toContain('停用')
    expect(drawer.find('.approval-box').exists()).toBe(false)
    expect(mocks.credentials).not.toHaveBeenCalled()
    expect(mocks.profiles).not.toHaveBeenCalled()
  })

  it('prevents read-only callers from triggering create dialogs via query parameters', async () => {
    mocks.permissions = ['a2a-hub:read']
    const { wrapper, router } = await openHub('/a2a-hub/publications?action=create')
    expect(wrapper.find('.dialog').exists()).toBe(false)
    expect(mocks.agents).not.toHaveBeenCalled()
    await router.push('/a2a-hub/remote-agents?action=create')
    await flushPromises()
    expect(wrapper.find('.dialog').exists()).toBe(false)
  })
})
