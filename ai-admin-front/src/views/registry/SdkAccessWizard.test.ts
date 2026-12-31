import { enableAutoUnmount, flushPromises, shallowMount } from '@vue/test-utils'
import { shallowRef } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'
import { markPlatformSessionAuthenticated, resetPlatformSessionForTest } from '@/auth/platformSession'
import SdkAccessWizard from './SdkAccessWizard.vue'
import ProjectResourceGrantsDrawer from './components/ProjectResourceGrantsDrawer.vue'
import ProjectResourceOnboarding from './ProjectResourceOnboarding.vue'

const projects = [
  { id: 7, name: '商城', projectCode: 'mall', projectKind: 'HYBRID' },
  { id: 8, name: '接口', projectCode: 'office', projectKind: 'SCAN' },
]
vi.mock('@/api/scanProject', () => ({
  getScanProjects: async () => ({ data: projects }),
  getScanProjectDetail: async (id: number) => ({ data: projects.find(item => item.id === id) }),
  getAiOnboardingManifest: async () => ({ data: null }),
  runSdkAccessCheck: async () => ({ data: null }),
}))
vi.mock('@/api/registry', () => ({ listRegistryProjectInstances: async () => ({ data: [] }) }))
vi.mock('@/api/projectBusinessResources', () => ({ getBusinessResources: async () => ({ data: null }) }))
vi.mock('@/api/embedOps', () => ({ listEmbedCredentialPolicies: async () => ({ data: [] }) }))
const tasks = vi.hoisted(() => ({
  list: vi.fn(async (): Promise<{ data: unknown[] }> => ({ data: [] })),
  detail: vi.fn(),
}))
vi.mock('@/api/aiCodingTasks', () => ({ listAiCodingTasks: tasks.list, getAiCodingTask: tasks.detail }))

function authorize(permissions: string[]) {
  markPlatformSessionAuthenticated({
    sessionId: 'wizard', expiresAt: '2099-09-01T00:00:00Z',
    principal: { userId: 1, username: 'tester',
      permissionGrants: permissions.map(permissionCode => ({ permissionCode, scopeType: 'PROJECT', scopeValue: 'mall' })) },
  })
}
async function render(permissions = ['*'], path = '/mall/sdk-access', batch?: ReturnType<typeof testBatch>) {
  authorize(permissions)
  const router = createRouter({ history: createMemoryHistory(), routes: [
    { path: '/:projectCode/sdk-access', name: 'SdkAccessWizard', component: SdkAccessWizard, meta: { breadcrumbActions: true } },
    { path: '/:projectCode/resources/onboarding', name: 'ProjectResourceOnboarding', component: ProjectResourceOnboarding },
    { path: '/:projectCode/resources', name: 'ProjectBusinessResources', component: { template: '<div />' } },
  ] })
  await router.push(path)
  const view = shallowMount(batch ? ProjectResourceOnboarding : SdkAccessWizard, { attachTo: document.body, global: {
    plugins: [router, ElementPlus],
    stubs: {
      teleport: true,
      HeaderModeSwitch: false,
      LiquidGlassCard: { template: '<div><slot/></div>' },
      AppDrawer: { name: 'AppDrawer', props: ['modelValue', 'title'], template: '<aside v-if="modelValue"><slot/></aside>' },
      OnboardingModuleClosedLoopPanel: {
        name: 'OnboardingModuleClosedLoopPanel',
        setup: () => ({ currentCheckpoint: batch }),
        template: '<div class="live-panel"><slot name="task"/></div>',
      },
      PageHeader: { template: '<header><slot name="mode"/><slot name="actions"/></header>' },
      LiquidGlassDropdown: { name: 'LiquidGlassDropdown', template: '<div><slot/><slot name="dropdown"/></div>' },
      LiquidGlassButton: { template: '<button><slot/></button>' },
      ElDropdownMenu: { template: '<ul><slot/></ul>' },
      ElDropdownItem: { template: '<li><slot/></li>' },
    },
  } })
  await flushPromises()
  return { view, router }
}
enableAutoUnmount(afterEach)
afterEach(resetPlatformSessionForTest)
afterEach(() => {
  tasks.list.mockReset()
  tasks.detail.mockReset()
})

function testBatch(stage: string) {
  return shallowRef({
    stage, project: { projectCode: 'mall', projectId: 7 }, batchId: 'b1',
    modules: [{ moduleName: '订单管理', selected: true }], disconnected: true,
  })
}

describe('接入阶段导航', () => {
  it('工作台保留基础接入任务详情，历史记录只读并隔离当前报告', async () => {
    const task = { taskId: 'task-a', executionStatus: 'RUNNING', connection: { status: 'TIMED_OUT' } }
    const past = { taskId: 'past', executionStatus: 'COMPLETED', connection: { status: 'CLOSED' } }
    const report = { codingReport: { steps: [
      { stepKey: 'PROJECT', status: 'PASS' },
      { stepKey: 'STARTER', status: 'PASS', message: '已安装 SDK' },
      { stepKey: 'GATEWAY', status: 'PASS' },
      { stepKey: 'EMBED_TOKEN', status: 'SKIPPED' },
      { stepKey: 'FINAL_CHECK', status: 'PASS' },
    ] } }
    tasks.list.mockResolvedValue({ data: [task, past] })
    tasks.detail.mockImplementation(async (taskId: string) => ({ data: {
      task: taskId === 'task-a' ? task : past, events: [], readiness: [], questions: [],
      artifacts: taskId === 'task-a'
        ? [{ contractKey: 'reachai.project-onboarding-report', processingStatus: 'APPLIED', applicationResult: report }]
        : [],
    } }))
    const { view } = await render()
    expect(view.get('.sdk-context-actions').text()).toBe('业务资源管理')
    expect(view.find('.live-panel').exists()).toBe(false)
    expect(view.text()).not.toMatch(/平台接入检查|运行状态|业务服务心跳/)
    expect(view.findAllComponents({ name: 'AppDrawer' }).map(drawer => drawer.props('title'))).toEqual(['AI Coding 任务详情'])
    await view.findAll('button').find(button => button.text() === '任务详情')!.trigger('click')
    await flushPromises()
    expect(tasks.detail).toHaveBeenLastCalledWith('task-a')
    expect(view.get('aside [aria-label="AI 接入结果"]').text()).toContain('已安装 SDK')
    const panel = view.getComponent({ name: 'AiCodingTaskDetailPanel' })
    const selector = view.get('aside').getComponent({ name: 'LiquidGlassSelect' })
    expect(panel.props('readOnly')).toBe(false)
    selector.vm.$emit('update:modelValue', 'past')
    await flushPromises()
    expect(panel.props()).toMatchObject({ readOnly: true, detail: { task: past } })
    expect(view.find('aside [aria-label="AI 接入结果"]').exists()).toBe(false)
    selector.vm.$emit('update:modelValue', 'task-a')
    await flushPromises()
    expect(panel.props()).toMatchObject({ readOnly: false, detail: { task } })
    expect(view.get('aside [aria-label="AI 接入结果"]').text()).toContain('已安装 SDK')
  })

  it.each([
    ['NOT_STARTED', '接入准备'], ['CONNECTING', '正在改造'], ['SELECTING_MODULES', '正在改造'],
    ['RETROFITTING', '正在改造'], ['AWAITING_RISK_CONFIRM', '正在改造'],
    ['READY_TO_OPEN', '等待发布'], ['OPENED', '已发布'],
  ])('按批次 %s 选中%s，断线不改变接入阶段', async (status, label) => {
    const { view } = await render(['platform:read'], '/mall/resources/onboarding', testBatch(status))
    const stages = view.get('header [aria-label="接入阶段"]')
    expect(stages.findAll('[role="tab"]').map(t => t.text())).toEqual(['接入准备', '正在改造', '等待发布', '已发布'])
    expect(stages.get('[aria-selected="true"]').text()).toBe(label)
    expect(view.find('[data-testid="stage-preview"]').exists()).toBe(false)
  })

  it('查看其他阶段不卸载当前面板，返回或批次更新时恢复真实阶段', async () => {
    const batch = testBatch('RETROFITTING')
    const { view, router } = await render(['*'], '/mall/resources/onboarding', batch)
    const live = view.get('.live-panel').element
    const tabs = view.findAll('.sdk-stage-switch button')
    await tabs[2]!.trigger('click')
    expect(tabs[2]!.attributes('aria-selected')).toBe('true')
    expect(view.get('[data-testid="stage-preview"]').text()).toContain('当前阶段 · 正在改造')
    expect(view.get('[data-testid="stage-preview"]').text()).toContain('订单管理')
    expect(view.get('.live-panel').element).toBe(live)
    expect(view.get('.live-panel').isVisible()).toBe(false)
    await view.get('[data-testid="stage-preview"] button').trigger('click')
    expect(view.get('.live-panel').isVisible()).toBe(true)
    expect(tabs[1]!.attributes('aria-selected')).toBe('true')
    await tabs[3]!.trigger('click')
    batch.value = { ...batch.value }
    await flushPromises()
    expect(tabs[3]!.attributes('aria-selected')).toBe('true')
    batch.value = { ...batch.value, batchId: 'b2' }
    await flushPromises()
    expect(tabs[1]!.attributes('aria-selected')).toBe('true')
    await tabs[0]!.trigger('click')
    view.getComponent({ name: 'OnboardingModuleClosedLoopPanel' }).vm.$emit('stage-change', 'READY_TO_OPEN')
    await flushPromises()
    expect(tabs[2]!.attributes('aria-selected')).toBe('true')
    expect(view.find('[data-testid="stage-preview"]').exists()).toBe(false)
    expect(router.currentRoute.value.fullPath).toBe('/mall/resources/onboarding')
  })

  it('基础步骤不加载业务资源批次，手动与 AI 两种方式可切换', async () => {
    const { view, router } = await render()
    expect(view.find('.live-panel').exists()).toBe(false)
    expect(view.find('.sdk-stage-switch').exists()).toBe(false)
    const modes = view.findAll('[aria-label="SDK 接入方式"] button')
    await modes[1]!.trigger('click')
    expect(view.findAll('.progress-step')).toHaveLength(5)
    expect(view.text()).not.toMatch(/声明业务方法|改造报告|同步 SDK|等待发布/)
    expect(view.text()).toContain('嵌入对话框与页面桥')
    await view.get('.sdk-context-actions button').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.name).toBe('ProjectBusinessResources')
  })
})

describe('项目接入工作台的 SDK 资源授权', () => {
  it('高级开发入口使用代码定义，Java 示例选择业务代码直调', async () => {
    const { view } = await render()
    expect(view.get('header').text()).toContain('高级开发')
    expect(view.get('header').text()).toContain('SDK 资源授权')
    const drawer = view.getComponent(ProjectResourceGrantsDrawer)
    expect(drawer.props('modelValue')).toBe(false)
    view.getComponent({ name: 'LiquidGlassDropdown' }).vm.$emit('command', 'grants')
    await flushPromises()
    expect(drawer.props()).toMatchObject({ modelValue: true, projectId: 7, projectCode: 'mall', canWrite: true, initialUsage: 'definitions' })
    drawer.vm.$emit('update:modelValue', false)
    view.getComponent({ name: 'HeaderModeSwitch' }).vm.$emit('update:modelValue', 'manual')
    await flushPromises()
    await view.findAll('button').find(button => button.text() === '配置 SDK 资源授权')!.trigger('click')
    expect(drawer.props()).toMatchObject({ modelValue: true, initialModelAlias: '', initialUsage: 'direct' })
  })

  it('从模型中心进入时仅消费一次直调参数，保留其他上下文和只读权限，失去读取权限后关闭', async () => {
    const { view, router } = await render(['platform:read'], '/mall/sdk-access?sdkResourceGrants=direct&keep=1')
    expect(view.getComponent(ProjectResourceGrantsDrawer).props()).toMatchObject({ modelValue: true, canWrite: false, initialUsage: 'direct' })
    expect(router.currentRoute.value.query).toEqual({ keep: '1' })
    authorize(['agent:read'])
    await flushPromises()
    expect(view.findComponent(ProjectResourceGrantsDrawer).exists()).toBe(false)
    expect(view.get('header').text()).not.toContain('高级开发')
  })

  it.each(['/office/sdk-access', '/missing/sdk-access'])('无有效 SDK 项目时不打开授权 %s', async path => {
    const { view } = await render(['*'], path + '?sdkResourceGrants=direct')
    expect(view.findComponent(ProjectResourceGrantsDrawer).exists()).toBe(false)
    expect(view.get('header').text()).not.toContain('高级开发')
  })
})
