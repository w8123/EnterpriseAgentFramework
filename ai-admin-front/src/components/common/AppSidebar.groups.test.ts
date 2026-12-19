import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { createPinia } from 'pinia'
import { nextTick } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import AppSidebar from './AppSidebar.vue'
import { markPlatformSessionAnonymous, markPlatformSessionAuthenticated } from '@/auth/platformSession'

vi.mock('@/api/scanProject', () => ({ getScanProjects: vi.fn().mockResolvedValue({ data: [] }) }))
vi.mock('@/api/platformAuth', () => ({ logoutPlatform: vi.fn().mockResolvedValue(undefined) }))
vi.mock('@/api/workflowApprovals', () => ({ countWorkflowApprovals: async () => ({ data: { count: 0 } }) }))
vi.mock('@/api/platformAiApprovals', () => ({ countPlatformAiApprovals: async () => ({ data: { count: 1 } }) }))

const wrappers: VueWrapper[] = []

function session(roles: string[] = ['PLATFORM_ADMIN'], permissions = ['*']) {
  markPlatformSessionAuthenticated({
    sessionId: 'sidebar-groups-test',
    expiresAt: '2030-01-01T00:00:00Z',
    principal: { userId: 1, username: 'admin', roles, permissions, permissionGrants: [] },
  })
}

async function settle() {
  await nextTick()
  await flushPromises()
  await nextTick()
}

async function setup(initialRoute = '/dashboard', collapsed = false) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/:pathMatch(.*)*', component: { template: '<div />' } },
    ],
  })
  await router.push(initialRoute)
  const wrapper = mount(AppSidebar, {
    attachTo: document.body,
    props: { collapsed },
    global: { plugins: [createPinia(), router, ElementPlus] },
  })
  wrappers.push(wrapper)
  await settle()
  return { wrapper, router }
}

describe('AppSidebar menu groups collapse behavior', () => {
  beforeEach(() => {
    localStorage.clear()
    sessionStorage.clear()
    session()
  })

  afterEach(() => {
    wrappers.splice(0).forEach(wrapper => wrapper.unmount())
    document.body.replaceChildren()
    markPlatformSessionAnonymous(false)
    vi.restoreAllMocks()
  })

  it('gives platform admin all role entries including 个人空间 while collapsing non-active groups by default', async () => {
    const { wrapper } = await setup('/dashboard')
    const groupLabels = wrapper.findAll<HTMLButtonElement>('.menu-group-label')
    const findGroup = (label: string) => groupLabels.find(item => item.text().trim() === label)!

    const transformation = findGroup('智能化改造')
    expect(transformation.attributes('aria-expanded')).toBe('true')
    expect(transformation.find('.menu-group-arrow').exists()).toBe(false)
    expect(wrapper.find('[data-sidebar-index="/dashboard"]').exists()).toBe(true)
    expect(wrapper.find('[data-sidebar-index="/me/ai-connections"]').exists()).toBe(true)
    expect(wrapper.find('[data-sidebar-index="/getting-started"]').exists()).toBe(true)
    expect(wrapper.find('[data-sidebar-index="/registry/projects"]').exists()).toBe(true)

    for (const label of ['AI 资产', '运行与治理', '平台资源', '个人空间']) {
      const button = findGroup(label)
      expect(button, `group ${label} should exist`).toBeDefined()
      expect(button.attributes('aria-expanded')).toBe('false')
      expect(button.find('.menu-group-arrow').exists()).toBe(true)
    }

    // 子项在默认折叠状态下不呈现
    expect(wrapper.find('[data-sidebar-index="/business-capabilities"]').exists()).toBe(false)
    expect(wrapper.find('[data-sidebar-index="/workflows"]').exists()).toBe(false)
    expect(wrapper.find('[data-sidebar-index="/agent"]').exists()).toBe(false)
    expect(wrapper.find('[data-sidebar-index="/automations"]').exists()).toBe(false)
    expect(wrapper.find('[data-sidebar-index="/me/documents"]').exists()).toBe(false)

    // 展开「个人空间」后，平台管理员可直接进入「我的首页」「文档工作台」「待办与审核」「我的记忆」
    await findGroup('个人空间').trigger('click')
    await settle()
    expect(wrapper.find('[data-sidebar-index="/me"]').exists()).toBe(true)
    expect(wrapper.find('[data-sidebar-index="/me/documents"]').exists()).toBe(true)
    expect(wrapper.find('[data-sidebar-index="/me/ai-approvals"]').exists()).toBe(true)
    expect(wrapper.find('[data-sidebar-index="/me/ai-approvals"] [aria-label="1 条待审批"]').exists()).toBe(true)
    expect(wrapper.find('[data-sidebar-index="/me/memories"]').exists()).toBe(true)
  })

  it('toggles group collapse state when clicking the group header button', async () => {
    const { wrapper } = await setup('/dashboard')
    const findGroup = (label: string) => wrapper.findAll<HTMLButtonElement>('.menu-group-label')
      .find(item => item.text().trim() === label)!

    // 点击「AI 资产」展开
    await findGroup('AI 资产').trigger('click')
    await settle()
    expect(findGroup('AI 资产').attributes('aria-expanded')).toBe('true')
    expect(findGroup('AI 资产').find('.menu-group-arrow').exists()).toBe(false)
    expect(wrapper.find('[data-sidebar-index="/business-capabilities"]').exists()).toBe(true)
    expect(wrapper.find('[data-sidebar-index="/workflows"]').exists()).toBe(true)

    // 再次点击「AI 资产」折叠
    await findGroup('AI 资产').trigger('click')
    await settle()
    expect(findGroup('AI 资产').attributes('aria-expanded')).toBe('false')
    expect(findGroup('AI 资产').find('.menu-group-arrow').exists()).toBe(true)
    expect(wrapper.find('[data-sidebar-index="/business-capabilities"]').exists()).toBe(false)
  })

  it('automatically keeps only the active group expanded when visiting a sub-route directly', async () => {
    // 直接进入属于「AI 资产」分组的 /workflows 页面
    const { wrapper } = await setup('/workflows')
    const findGroup = (label: string) => wrapper.findAll<HTMLButtonElement>('.menu-group-label')
      .find(item => item.text().trim() === label)!

    // 「AI 资产」包含当前活跃项，保持展开
    expect(findGroup('AI 资产').attributes('aria-expanded')).toBe('true')
    expect(wrapper.find('[data-sidebar-index="/workflows"]').exists()).toBe(true)

    // 其他所有分组默认折叠（含「智能化改造」和「个人空间」）
    expect(findGroup('智能化改造').attributes('aria-expanded')).toBe('false')
    expect(findGroup('运行与治理').attributes('aria-expanded')).toBe('false')
    expect(findGroup('平台资源').attributes('aria-expanded')).toBe('false')
    expect(findGroup('个人空间').attributes('aria-expanded')).toBe('false')
  })

  it('collapses all top-level groups by default for developer and manager roles on dashboard while keeping top entries visible', async () => {
    session(['DEVELOPER'], [
      'platform:read', 'agent:read', 'workflow:read', 'skill:read', 'knowledge:read',
      'mcp-hub:read', 'a2a-hub:read', 'model:read',
    ])
    const dev = await setup('/dashboard')
    expect(dev.wrapper.find('[data-sidebar-index="/dashboard"]').exists()).toBe(true)
    expect(dev.wrapper.find('[data-sidebar-index="/me/ai-connections"]').exists()).toBe(true)
    for (const label of ['接入与能力', '智能体开发', '开放与互联', '平台资源']) {
      const button = dev.wrapper.findAll<HTMLButtonElement>('.menu-group-label').find(item => item.text().trim() === label)!
      expect(button, `developer group ${label} should exist`).toBeDefined()
      expect(button.attributes('aria-expanded')).toBe('false')
    }
    expect(dev.wrapper.find('[data-sidebar-index="/registry/projects"]').exists()).toBe(false)
    expect(dev.wrapper.find('[data-sidebar-index="/agent"]').exists()).toBe(false)

    const devAgent = await setup('/agent')
    const devAgentGroups = (label: string) => devAgent.wrapper.findAll<HTMLButtonElement>('.menu-group-label').find(item => item.text().trim() === label)!
    expect(devAgentGroups('智能体开发').attributes('aria-expanded')).toBe('true')
    expect(devAgentGroups('接入与能力').attributes('aria-expanded')).toBe('false')
    expect(devAgentGroups('开放与互联').attributes('aria-expanded')).toBe('false')
    expect(devAgentGroups('平台资源').attributes('aria-expanded')).toBe('false')

    session(['MANAGER'], [
      'agent:read', 'workflow:read', 'skill:read', 'knowledge:read',
      'mcp-hub:read', 'runops:read', 'automation:read', 'identity:business-user:read', 'tool-acl:read',
    ])
    const mgr = await setup('/dashboard')
    expect(mgr.wrapper.find('[data-sidebar-index="/dashboard"]').exists()).toBe(true)
    expect(mgr.wrapper.find('[data-sidebar-index="/me/ai-connections"]').exists()).toBe(true)
    for (const label of ['使用与审批', '智能体', '员工与权限']) {
      const button = mgr.wrapper.findAll<HTMLButtonElement>('.menu-group-label').find(item => item.text().trim() === label)!
      expect(button, `manager group ${label} should exist`).toBeDefined()
      expect(button.attributes('aria-expanded')).toBe('false')
    }
    expect(mgr.wrapper.find('[data-sidebar-index="/usage"]').exists()).toBe(false)
    expect(mgr.wrapper.find('[data-sidebar-index="/agent"]').exists()).toBe(false)

    const mgrUsage = await setup('/usage')
    const mgrUsageGroups = (label: string) => mgrUsage.wrapper.findAll<HTMLButtonElement>('.menu-group-label').find(item => item.text().trim() === label)!
    expect(mgrUsageGroups('使用与审批').attributes('aria-expanded')).toBe('true')
    expect(mgrUsageGroups('智能体').attributes('aria-expanded')).toBe('false')
    expect(mgrUsageGroups('员工与权限').attributes('aria-expanded')).toBe('false')
  })

  it('keeps personal workspace flat without collapsible group headers and collapses non-active groups for custom roles', async () => {
    session([], [])
    const my = await setup('/me')
    expect(my.wrapper.findAll('.menu-group-label')).toHaveLength(0)
    expect(my.wrapper.find('[data-sidebar-index="/me"]').exists()).toBe(true)
    expect(my.wrapper.find('[data-sidebar-index="/me/documents"]').exists()).toBe(true)
    expect(my.wrapper.find('[data-sidebar-index="/me/memories"]').exists()).toBe(true)

    session(['CUSTOM'], ['knowledge:read'])
    const custom = await setup('/dashboard')
    const findGroup = (label: string) => custom.wrapper.findAll<HTMLButtonElement>('.menu-group-label').find(item => item.text().trim() === label)!
    expect(findGroup('智能化改造').attributes('aria-expanded')).toBe('true')
    expect(findGroup('AI 资产').attributes('aria-expanded')).toBe('false')
  })

  it('keeps the sidebar free of any project scope switcher across general and asset routes', async () => {
    const dashboard = await setup('/dashboard', false)
    expect(dashboard.wrapper.find('.sidebar-project-panel').exists()).toBe(false)

    const agent = await setup('/agent', false)
    expect(agent.wrapper.find('.sidebar-project-panel').exists()).toBe(false)
  })

  it('labels the resource section as 平台资源 instead of 参考 in developer workspace', async () => {
    const { wrapper } = await setup('/dashboard', false)
    const vm = wrapper.vm as any
    vm.setWorkspace('developer')
    await settle()

    const groups = wrapper.findAll<HTMLButtonElement>('.menu-group-label').map(item => item.text().trim())
    expect(groups).toContain('平台资源')
    expect(groups).not.toContain('参考')
  })
})
