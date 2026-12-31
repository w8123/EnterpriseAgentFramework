import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import OnboardingModuleClosedLoopPanel from './OnboardingModuleClosedLoopPanel.vue'
import type { ProjectOnboardingCheckpointView } from '@/api/projectOnboardingCheckpoint'

const api = vi.hoisted(() => ({
  getCheckpoint: vi.fn(),
  updateSelection: vi.fn(),
  resolveRisk: vi.fn(),
  confirmOpen: vi.fn(),
  takeOver: vi.fn(),
  invalidate: vi.fn(),
}))

vi.mock('@/store/personalWork', () => ({
  usePersonalWork: () => ({ invalidate: api.invalidate }),
}))

const pushMock = vi.hoisted(() => vi.fn())

vi.mock('vue-router', () => ({
  useRoute: () => ({ query: {} }),
  useRouter: () => ({ push: pushMock }),
}))

vi.mock('@/api/projectSemantics', () => ({
  getProjectSemantics: async (projectCode: string) => ({ data: { projectCode, projectId: 7, revision: 3, displayItems: [
    { key: 'orders', title: '当月订单', purpose: 'VALUE', status: 'UNMAPPED', batch: 'batch_one' },
    { key: 'old', title: '历史展示项', purpose: 'VALUE', status: 'UNMAPPED', batch: 'batch_other' },
  ] } }),
}))

vi.mock('@/api/projectOnboardingCheckpoint', () => ({
  getProjectOnboardingCheckpoint: api.getCheckpoint,
  updateOnboardingModuleSelection: api.updateSelection,
  resolveOnboardingRiskDecision: api.resolveRisk,
  confirmAndOpenOnboardingModules: api.confirmOpen,
  takeOverOnboardingBatch: api.takeOver,
}))

function buildFixture(
  overrides: Partial<ProjectOnboardingCheckpointView> = {},
): ProjectOnboardingCheckpointView {
  return {
    project: {
      projectId: 7,
      projectCode: 'yudao-erp',
      projectName: '芋道 ERP',
      sourceType: 'SDK',
      sdkLanguage: 'java',
      businessPageUrl: 'https://erp.example.com',
      instanceOnline: false,
    },
    hasCheckpoint: false,
    stage: 'NOT_STARTED',
    revision: 1,
    toolKind: 'WORKBUDDY',
    toolLabel: 'WorkBuddy',
    lastHeartbeatAt: '2026-12-09 16:00:00',
    disconnected: false,
    disconnectTimeoutMinutes: 5,
    progressPercent: 0,
    selectionConfirmed: false,
    repoContext: {
      techStack: 'Spring Boot + Vue 3',
      backendDir: 'yudao-server',
      frontendDir: 'yudao-ui-admin-vue3',
      breakpointNote: '已完成商品中心模块改造',
    },
    modules: [],
    excludedItems: [],
    pendingRiskItems: [],
    queueItems: [],
    recentLogs: [],
    workLogs: [],
    writeOperations: [],
    resumePrompt: '请调用 reachai_onboarding_checkpoint 读取项目 yudao-erp 断点并继续接入。',
    startPrompt: '帮我接入项目 yudao-erp',
    ...overrides,
  }
}

function waitingReport(): ProjectOnboardingCheckpointView {
  return buildFixture({
    hasCheckpoint: true, stage: 'READY_TO_OPEN', revision: 14, batchId: 'batch_one',
    modules: [{ moduleKey: 'orders', moduleName: '订单', selected: true, status: 'DONE', pageCount: 3, capabilityCount: 1 }],
    reportSummary: { total: 1, query: 1, write: 0, modules: [
      { name: '订单', summary: '查询订单', total: 1, query: 1, write: 0 },
    ] },
  })
}

function verifiedReport(): ProjectOnboardingCheckpointView {
  return buildFixture({
    ...waitingReport(), reportSummary: undefined, moduleReport: waitingReport().reportSummary,
    coverage: { selectedModules: 1, unassessedModules: 0, required: 1, covered: 1,
      published: 0, excluded: 1, missing: 0, percent: 100, ready: true, items: [
        { moduleKey: 'orders', moduleName: '订单', status: 'EXCLUDED', title: '删除', reason: '需人工操作' },
      ] },
  })
}

describe('OnboardingModuleClosedLoopPanel', () => {
  let wrapper: ReturnType<typeof mount> | null = null

  beforeEach(() => {
    vi.resetAllMocks()
    vi.useFakeTimers()
  })

  afterEach(() => {
    wrapper?.unmount()
    wrapper = null
    vi.useRealTimers()
    vi.restoreAllMocks()
  })

  function mountPanel(props: Record<string, unknown> = {}) {
    wrapper = mount(OnboardingModuleClosedLoopPanel, {
      props: {
        projectCode: 'yudao-erp',
        canWrite: true,
        active: true,
        ...props,
      },
      global: {
        plugins: [ElementPlus],
        stubs: {
          AppDrawer: { template: '<aside><slot /><slot name="footer" /></aside>' },
        },
      },
    })
    return wrapper
  }

  it.each(['READY_TO_OPEN', 'OPENED'] as const)('loads and refreshes only module totals in %s', async stage => {
    api.getCheckpoint.mockResolvedValue({ ...waitingReport(), stage })
    const view = mountPanel()
    await flushPromises()
    expect(view.get('.report tbody tr').text()).toContain('查询订单')
    expect(view.get('[aria-label="页面数据项覆盖度"]').text()).toContain('核对 1 项缺口')
    expect(view.text()).not.toMatch(/预览|导出报告|排除操作|搜索模块或能力/)
    expect(view.find('[data-testid="employee-checks"]').exists()).toBe(false)
    expect(view.findAll('[data-testid="go-business-resources"]')).toHaveLength(1)
    await vi.advanceTimersByTimeAsync(30000)
    window.dispatchEvent(new Event('focus'))
    await flushPromises()
    expect(api.getCheckpoint).toHaveBeenCalledTimes(1)
    if (stage === 'OPENED') {
      await view.get('[data-testid="toggle-opened-modules-btn"]').trigger('click')
      const card = view.get('[data-testid="module-card-orders"]')
      expect(card.text()).toContain('页面 3')
      expect(card.find('.module-card__detail-btn').exists()).toBe(false)
    }
    await view.get('[aria-label="刷新接入进度"]').trigger('click')
    await flushPromises()
    expect(api.getCheckpoint.mock.calls).toEqual([
      ['yudao-erp', { view: 'workbench' }],
      ['yudao-erp', { view: 'workbench' }],
    ])
    expect(api.confirmOpen).not.toHaveBeenCalled()
  })

  it.each([
    { revision: 15 }, { batchId: 'other' }, { coverage: undefined }, { reportSummary: waitingReport().reportSummary },
    { coverage: { ...verifiedReport().coverage!, ready: false, missing: 1 } },
  ])('does not open review for an unverified or different snapshot: %j', async (change) => {
    api.getCheckpoint.mockResolvedValueOnce(waitingReport()).mockResolvedValueOnce({ ...verifiedReport(), ...change })
    const view = mountPanel()
    await flushPromises()
    await view.get('[data-testid="open-publish-review"]').trigger('click')
    await flushPromises()
    expect(api.getCheckpoint).toHaveBeenLastCalledWith('yudao-erp')
    expect(view.find('[data-testid="ready-to-open-panel"]').exists()).toBe(false)
    expect(api.confirmOpen).not.toHaveBeenCalled()
  })

  it('drops review details on a same-revision workbench refresh and always rechecks before publishing', async () => {
    const full = verifiedReport()
    api.getCheckpoint.mockResolvedValueOnce(waitingReport()).mockResolvedValueOnce(full)
      .mockResolvedValueOnce(waitingReport()).mockResolvedValueOnce(full)
    const view = mountPanel()
    await flushPromises()
    await view.get('[data-testid="open-publish-review"]').trigger('click')
    await flushPromises()
    expect(view.find('[data-testid="ready-to-open-panel"]').exists()).toBe(true)
    await view.get('[aria-label="刷新接入进度"]').trigger('click')
    await flushPromises()
    expect(api.getCheckpoint).toHaveBeenLastCalledWith('yudao-erp', { view: 'workbench' })
    expect(view.find('[data-testid="ready-to-open-panel"]').exists()).toBe(false)
    expect(view.text()).not.toContain('需人工操作')
    await view.get('[data-testid="open-publish-review"]').trigger('click')
    await flushPromises()
    expect(api.getCheckpoint).toHaveBeenLastCalledWith('yudao-erp')
    expect(api.getCheckpoint).toHaveBeenCalledTimes(4)
    expect(api.confirmOpen).not.toHaveBeenCalled()
  })

  it('discards delayed review results across projects and reads the new scope immediately', async () => {
    let resolve!: (response: ProjectOnboardingCheckpointView) => void
    api.getCheckpoint.mockResolvedValueOnce(waitingReport())
      .mockReturnValueOnce(new Promise(done => { resolve = done }))
      .mockResolvedValueOnce(buildFixture({ project: { projectId: 9, projectCode: 'new', projectName: '新项目' },
        hasCheckpoint: true, stage: 'CONNECTING', revision: 1 }))
    const view = mountPanel()
    await flushPromises()
    await view.get('[data-testid="open-publish-review"]').trigger('click')
    await view.setProps({ projectCode: 'new' })
    await flushPromises()
    expect(api.getCheckpoint).toHaveBeenLastCalledWith('new', { view: 'workbench' })
    expect(view.text()).toContain('正在分析新项目')
    resolve(verifiedReport())
    await flushPromises()
    expect(view.text()).toContain('正在分析新项目')
    expect(view.find('[data-testid="ready-to-open-panel"]').exists()).toBe(false)
  })

  it('retains active progress on an unchanged heartbeat, pauses while hidden and stops on publication', async () => {
    const hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(false)
    api.getCheckpoint.mockResolvedValueOnce(buildFixture({ stage: 'RETROFITTING', hasCheckpoint: true, revision: 7 }))
      .mockResolvedValueOnce({ unchanged: true, revision: 7, disconnected: true })
      .mockResolvedValueOnce(buildFixture({ stage: 'OPENED', hasCheckpoint: true, revision: 8 }))
    const view = mountPanel()
    await flushPromises()
    vi.advanceTimersByTime(5000)
    await flushPromises()
    expect(api.getCheckpoint).toHaveBeenLastCalledWith('yudao-erp', { view: 'workbench', knownRevision: 7 })
    expect(view.text()).toContain('连接已断开')
    expect(view.text()).toContain('复制接续提示词')
    hidden.mockReturnValue(true)
    document.dispatchEvent(new Event('visibilitychange'))
    vi.advanceTimersByTime(30000)
    expect(api.getCheckpoint).toHaveBeenCalledTimes(2)
    hidden.mockReturnValue(false)
    document.dispatchEvent(new Event('visibilitychange'))
    window.dispatchEvent(new Event('focus'))
    await flushPromises()
    expect(view.text()).toContain('业务模块已确认开放')
    vi.advanceTimersByTime(30000)
    expect(api.getCheckpoint).toHaveBeenCalledTimes(3)
  })

  it('never offers actions from another batch when following a stale personal link', async () => {
    api.getCheckpoint.mockResolvedValue(buildFixture({
      hasCheckpoint: true, stage: 'READY_TO_OPEN', batchId: 'new', myBatch: false,
    }))
    const view = mountPanel({ workBatch: 'previous' })
    await flushPromises()
    expect(view.text()).toContain('当前接入批次已变化')
    expect(view.vm).toHaveProperty('currentCheckpoint', null)
    expect(view.find('[data-testid="confirm-open-btn"]').exists()).toBe(false)
    expect(view.text()).not.toContain('接手提醒')
    await view.setProps({ workBatch: 'new' })
    expect(view.vm).toHaveProperty('currentCheckpoint.batchId', 'new')
    expect(view.text()).toContain('接手提醒')
    await view.setProps({ canWrite: false })
    expect(view.text()).not.toContain('接手提醒')
    expect(api.takeOver).not.toHaveBeenCalled()
  })

  it.each(['OPENED', 'READY_TO_OPEN'] as const)('keeps only unresolved issues in the on-demand drawer in %s', async (stage) => {
    api.getCheckpoint.mockResolvedValueOnce(buildFixture({
      hasCheckpoint: true, stage,
      modules: [{ moduleKey: 'orders', moduleName: '订单', selected: true, status: 'DONE', pages: [], capabilities: [] }],
      coverage: {
        selectedModules: 1, unassessedModules: 0, required: 2, covered: 1, published: 0,
        excluded: 1, missing: 1, percent: 50, ready: false,
        items: [
          { moduleKey: 'orders', moduleName: '订单', title: '筛选', status: 'GAP', reason: '缺少参数 status' },
          { moduleKey: 'orders', moduleName: '订单', title: '查询', status: 'ACCEPTED', reason: '已接纳，员工版本尚未核实' },
          { moduleKey: 'orders', moduleName: '订单', title: '删除', status: 'EXCLUDED', reason: '需人工操作' },
        ],
      },
    }))
    const view = mountPanel()
    await flushPromises()
    expect(view.find('[data-testid="operation-coverage"]').exists()).toBe(false)
    expect(view.find('[data-testid="coverage-issues"]').exists()).toBe(false)
    await view.get('[data-testid="open-coverage-issues"]').trigger('click')
    const details = view.get('[data-testid="coverage-issues"]').text()
    expect(details).toContain('1 项操作待补齐')
    expect(details).toContain('缺少参数 status')
    expect(details).not.toContain('需人工操作')
    expect(details).not.toContain('员工版本尚未核实')
    expect(view.text()).toContain('复制补齐任务')
    await view.setProps({ canWrite: false })
    expect(view.text()).not.toContain('复制补齐任务')
    expect(view.text()).toContain('重新核对')
    await view.setProps({ canWrite: true })
    if (stage === 'READY_TO_OPEN') {
      expect(view.get('[data-testid="open-publish-review"]').attributes('disabled')).toBeDefined()
      expect(view.find('[data-testid="confirm-open-btn"]').exists()).toBe(false)
    }
  })

  it('lists missing inventories only on demand and clears resolved issues after rechecking', async () => {
    const pending = buildFixture({
      hasCheckpoint: true, stage: 'RETROFITTING', batchId: 'batch_1',
      coverage: {
        selectedModules: 1, unassessedModules: 1, required: 0, covered: 0, published: 0,
        excluded: 0, missing: 0, percent: null, ready: false,
        items: [{ moduleKey: 'orders', moduleName: '订单', title: '待盘点', status: 'MISSING_INVENTORY', reason: '尚未提交原业务操作清单' }],
      },
    })
    api.getCheckpoint.mockResolvedValueOnce(pending).mockResolvedValueOnce({
      ...pending, revision: 2, coverage: { ...pending.coverage, unassessedModules: 0, required: 1, covered: 1, ready: true, items: [] },
    })
    const view = mountPanel()
    await flushPromises()
    expect(view.text()).not.toContain('0/0')
    expect(view.text()).not.toContain('尚未提交原业务操作清单')
    const open = view.get('[data-testid="open-coverage-issues"]')
    expect(open.text()).toContain('查看待盘点模块')
    await open.trigger('click')
    expect(view.get('[data-testid="coverage-issues"]').text()).toContain('尚未提交原业务操作清单')
    await view.findAll('button').find(b => b.text() === '重新核对')!.trigger('click')
    await flushPromises()
    expect(view.get('[data-testid="coverage-issues"]').text()).toContain('核对通过')
    expect(view.find('[data-testid="open-coverage-issues"]').exists()).toBe(false)
    expect(view.text()).not.toContain('复制补齐任务')
    expect(api.confirmOpen).not.toHaveBeenCalled()
  })

  it.each(['RETROFITTING', 'READY_TO_OPEN', 'OPENED'] as const)('links to project resources without a coverage card in %s', async (stage) => {
    api.getCheckpoint.mockResolvedValueOnce(buildFixture({
      hasCheckpoint: true, stage,
      moduleReport: stage === 'RETROFITTING' ? undefined : { total: 0, query: 0, write: 0, modules: [] },
      coverage: {
        selectedModules: 4, unassessedModules: 0, required: 268, covered: 268, published: stage === 'OPENED' ? 268 : 0,
        excluded: 1065, missing: 0, percent: 100, ready: true,
        items: [{ moduleKey: 'orders', moduleName: '订单', title: '删除', status: 'EXCLUDED', reason: '需人工操作' }],
      },
    }))
    const view = mountPanel()
    await flushPromises()
    expect(view.text()).not.toContain('业务能力覆盖率')
    expect(view.text()).not.toContain('268/268')
    expect(view.find('[data-testid="open-coverage-issues"]').exists()).toBe(false)
    const links = view.findAll('[data-testid="go-business-resources"]')
    expect(links).toHaveLength(1)
    await links[0]!.trigger('click')
    expect(pushMock).toHaveBeenCalledWith({
      name: 'ProjectBusinessResources', params: { projectCode: 'yudao-erp' }, query: { projectId: '7' },
    })
    if (stage === 'RETROFITTING') {
      await view.get('[data-testid="open-excluded-btn"]').trigger('click')
      await flushPromises()
      expect(document.body.textContent).toContain('需人工操作')
    }
  })

  it.each(['SELECTING_MODULES', 'OPENED'] as const)('counts shared pages and SDK methods once in %s', async (stage) => {
    api.getCheckpoint.mockResolvedValueOnce(buildFixture({
      hasCheckpoint: true, stage, revision: 12,
      reportSummary: stage === 'OPENED' ? { total: 3, query: 2, write: 1, modules: [
        { name: 'orders', summary: '订单', total: 2, query: 1, write: 1 },
        { name: 'approvals', summary: '审核', total: 2, query: 1, write: 1 },
      ] } : undefined,
      modules: ['orders', 'approvals'].map(moduleKey => ({
        moduleKey, moduleName: moduleKey, selected: true, status: stage === 'OPENED' ? 'OPENED' : 'DISCOVERED',
        pages: [{ pageKey: 'review', title: '审批', writeOperation: true }],
        capabilities: [{ name: 'approve', title: '同意' }, { name: moduleKey + '.list', title: '列表' }],
      })),
    }))
    const view = mountPanel()
    await flushPromises()
    expect(view.text()).toContain(stage === 'OPENED' ? '3 项业务方法' : '共 1 张页面、3 个接口')
  })

  it('reviews missing employee publication without automatically opening new tools', async () => {
    api.getCheckpoint.mockResolvedValue(buildFixture({
      hasCheckpoint: true, stage: 'OPENED', revision: 18,
      moduleReport: { total: 0, write: 0, query: 0, modules: [] },
      modules: [{ moduleKey: 'orders', moduleName: '订单', selected: true, status: 'OPENED', pages: [], capabilities: [] }],
      coverage: { selectedModules: 1, unassessedModules: 0, required: 2, covered: 2,
        published: 1, excluded: 0, missing: 0, percent: 100, ready: true, items: [] },
    }))
    const view = mountPanel()
    await flushPromises()
    expect(view.find('[data-testid="confirm-open-btn"]').exists()).toBe(false)
    expect(view.get('.phase-overview').text()).toContain('员工 MCP 还有 1 项待核对')
    const lastStage = () => view.emitted('stage-change')?.slice(-1)[0]
    expect(lastStage()).toEqual(['OPENED'])
    await view.get('[data-testid="review-increment"]').trigger('click')
    expect(lastStage()).toEqual(['READY_TO_OPEN'])
    await view.get('[data-testid="review-increment"]').trigger('click')
    expect(lastStage()).toEqual(['OPENED'])
    await view.get('[data-testid="review-increment"]').trigger('click')
    expect(view.get('.phase-overview').text()).toContain('待核对增量开放')
    await view.get('[data-testid="open-publish-review"]').trigger('click')
    await flushPromises()
    expect(view.get('[data-testid="ready-to-open-panel"]').text()).toContain('页面助手需单独授权')
    await view.get('[data-testid="review-policies"]').trigger('click')
    expect(view.find('[data-testid="confirm-open-btn"]').exists()).toBe(true)
    expect(api.confirmOpen).not.toHaveBeenCalled()
  })

  it('requires live coverage before reviewing a summary and discards confirmation on a revision change', async () => {
    const ready = verifiedReport()
    api.getCheckpoint.mockResolvedValueOnce(waitingReport()).mockResolvedValueOnce(ready).mockResolvedValueOnce({ ...ready, revision: 15 })
    const view = mountPanel({ projectOnline: false })
    await flushPromises()
    expect(view.get('.phase-overview').text()).toContain('可先发布')
    await view.get('[data-testid="open-publish-review"]').trigger('click')
    await flushPromises()
    expect(api.getCheckpoint).toHaveBeenLastCalledWith('yudao-erp')
    await view.get('[data-testid="review-policies"]').trigger('click')
    expect(view.find('[data-testid="confirm-open-btn"]').exists()).toBe(true)
    await view.get('[aria-label="刷新接入进度"]').trigger('click')
    await flushPromises()
    expect(view.find('[data-testid="ready-to-open-panel"]').exists()).toBe(false)
    expect(api.confirmOpen).not.toHaveBeenCalled()
  })

  it('requires a positive coverage check before opening publication', async () => {
    api.getCheckpoint.mockResolvedValueOnce(buildFixture({ hasCheckpoint: true, stage: 'READY_TO_OPEN' }))
    const view = mountPanel()
    await flushPromises()
    expect(view.get('.phase-overview').text()).toContain('尚未获取业务能力覆盖清单')
    expect(view.get('[data-testid="open-publish-review"]').attributes('disabled')).toBeDefined()
    expect(api.confirmOpen).not.toHaveBeenCalled()
  })

  it('keeps the report and submission rules readable without granting permission to publish', async () => {
    api.getCheckpoint.mockResolvedValueOnce(waitingReport()).mockResolvedValueOnce(buildFixture({
      ...waitingReport(), reportSummary: undefined, moduleReport: waitingReport().reportSummary,
      coverage: { selectedModules: 1, unassessedModules: 0, required: 1, covered: 1,
        published: 0, excluded: 0, missing: 0, percent: 100, ready: true, items: [] },
      writeOperations: [{
        moduleKey: 'orders', moduleName: '订单', targetKey: 'create', targetKind: 'CAPABILITY',
        title: '新建订单', policy: 'WRITE_APPROVAL',
      }],
    }))
    const view = mountPanel({ canWrite: false })
    await flushPromises()
    expect(view.get('.phase-report').text()).toContain('AI 改造报告')
    expect(view.get('.phase-overview').text()).toContain('请联系项目管理员发布')
    expect(view.find('[data-testid="open-publish-review"]').exists()).toBe(false)
    await view.get('[data-testid="view-publish-rules"]').trigger('click')
    await flushPromises()
    expect(api.getCheckpoint).toHaveBeenLastCalledWith('yudao-erp')
    expect(view.get('[data-testid="ready-to-open-panel"]').text()).toContain('新建订单')
    expect(view.get('.onboarding-policy-select .el-select__wrapper').classes()).toContain('is-disabled')
    expect(view.find('[data-testid="review-policies"]').exists()).toBe(false)
    expect(view.find('[data-testid="confirm-open-btn"]').exists()).toBe(false)
    expect(api.confirmOpen).not.toHaveBeenCalled()
  })

  it('fetches live publication evidence only when an employee check is requested', async () => {
    api.getCheckpoint.mockResolvedValueOnce({ ...waitingReport(), stage: 'OPENED' }).mockResolvedValueOnce(buildFixture({
      stage: 'OPENED', revision: 14, batchId: 'batch_one', hasCheckpoint: true, employeeMcp: { employeeAccessEnabled: true, publicationId: 41 },
      modules: [{
        moduleKey: 'orders', moduleName: '订单', selected: true, status: 'OPENED', pages: [],
        capabilities: [
          { name: 'create', title: '新建订单', sideEffect: 'WRITE' },
          { name: 'list', title: '查询订单', sideEffect: 'READ' },
        ],
      }],
      coverage: {
        selectedModules: 1, unassessedModules: 0, required: 2, covered: 2, published: 2,
        excluded: 0, missing: 0, percent: 100, ready: true, items: [
          { moduleKey: 'orders', moduleName: '订单', title: '新建订单', capability: 'create', status: 'PUBLISHED', reason: '' },
          { moduleKey: 'orders', moduleName: '订单', title: '查询订单', capability: 'list', status: 'PUBLISHED', reason: '' },
        ],
      },
    }))
    const view = mountPanel({ projectOnline: true })
    await flushPromises()
    expect(view.find('[data-testid="employee-checks"]').exists()).toBe(false)
    await view.findAll('.publication-tabs button')[1]!.trigger('click')
    await flushPromises()
    expect(api.getCheckpoint).toHaveBeenCalledTimes(2)
    expect(api.getCheckpoint).toHaveBeenLastCalledWith('yudao-erp')
    expect(view.get('[data-testid="employee-checks"]').text()).toContain('查询订单')
    expect(view.text()).not.toContain('预览')
    expect(api.confirmOpen).not.toHaveBeenCalled()
  })

  it.each([42, undefined])('opens the correct MCP destination for publication %s', async (publicationId) => {
    const snapshot = buildFixture({
      stage: 'OPENED', hasCheckpoint: true, employeeMcp: { employeeAccessEnabled: false, publicationId },
      moduleReport: { total: 0, write: 0, query: 0, modules: [] },
    })
    api.getCheckpoint.mockResolvedValueOnce({ ...snapshot, reportSummary: snapshot.moduleReport, moduleReport: undefined })
      .mockResolvedValueOnce(snapshot)
    const view = mountPanel()
    await flushPromises()
    await view.findAll('.publication-tabs button')[1]!.trigger('click')
    await flushPromises()
    await view.get('[data-testid="employee-checks"] .checks-note button').trigger('click')
    expect(pushMock).toHaveBeenCalledWith(publicationId
      ? { name: 'McpHubPublicationDetail', params: { id: '42' }, query: { tab: 'employees' } }
      : { name: 'McpHubPublications' })
  })

  it('separates employee checks, capabilities and the recorded publication snapshot', async () => {
    const snapshot = buildFixture({
      stage: 'OPENED', hasCheckpoint: true, openedBy: 'alice',
      employeeMcp: { employeeAccessEnabled: false, publicationName: 'ERP 员工服务' },
      moduleReport: { total: 0, write: 0, query: 0, modules: [] },
    })
    api.getCheckpoint.mockResolvedValueOnce({ ...snapshot, reportSummary: snapshot.moduleReport, moduleReport: undefined })
      .mockResolvedValueOnce(snapshot)
    const view = mountPanel()
    await flushPromises()
    expect(view.get('.phase-overview h2').text()).not.toContain('已发布到员工 AI 工具')
    expect(view.find('[data-testid="employee-checks"]').exists()).toBe(false)
    expect(view.find('.phase-report').exists()).toBe(true)
    const tabs = view.findAll('.publication-tabs button')
    await tabs[1]!.trigger('click')
    await flushPromises()
    expect(view.find('[data-testid="employee-checks"]').exists()).toBe(true)
    expect(view.find('.phase-report').exists()).toBe(false)
    await tabs[2]!.trigger('click')
    expect(view.get('.onboarding-context-dl').text()).toContain('ERP 员工服务')
    expect(view.get('.onboarding-context-dl').text()).toContain('未启用')
    expect(api.confirmOpen).not.toHaveBeenCalled()
  })

  it('stays hidden before onboarding starts and reveals analyzing state with neutral AI tool label once AI reports', async () => {
    api.getCheckpoint.mockResolvedValueOnce(buildFixture({ stage: 'NOT_STARTED', hasCheckpoint: false, toolLabel: null }))
    const view = mountPanel()
    await flushPromises()

    expect(view.find('.onboarding-loop').exists()).toBe(false)
    const initialStages = view.emitted('stage-change') ?? []
    expect(initialStages[initialStages.length - 1]).toEqual([null])

    api.getCheckpoint.mockResolvedValueOnce(
      buildFixture({ stage: 'CONNECTING', hasCheckpoint: true, toolLabel: null, progressPercent: 25 }),
    )
    vi.advanceTimersByTime(5000)
    await flushPromises()

    expect(view.find('.onboarding-loop').exists()).toBe(true)
    expect(api.getCheckpoint).toHaveBeenLastCalledWith('yudao-erp', { view: 'workbench' })
    expect(view.find('.onboarding-progress-card').exists()).toBe(true)
    expect(view.get('.phase-overview h2').text()).toContain('AI 工具 正在分析芋道 ERP')
    expect(view.get('[role="progressbar"]').attributes('aria-valuenow')).toBe('25')
    expect(view.text()).not.toContain('WorkBuddy')
    expect(view.find('[data-testid="modules-analyzing"]').exists()).toBe(true)
    expect(view.text()).toContain('正在分析系统代码，识别业务页面与后端接口')
    const updatedStages = view.emitted('stage-change') ?? []
    expect(updatedStages[updatedStages.length - 1]).toEqual(['CONNECTING'])
  })

  it('uses the same read, write and unknown classification in module details as employee verification', async () => {
    api.getCheckpoint.mockResolvedValue(buildFixture({
      hasCheckpoint: true, batchId: 'batch_one', myBatch: true, stage: 'SELECTING_MODULES', revision: 2,
      modules: [{ moduleKey: 'orders', moduleName: '订单', selected: true, status: 'DISCOVERED', pages: [],
        capabilities: ['READ_ONLY', 'IDEMPOTENT_WRITE', 'IRREVERSIBLE', 'UNKNOWN'].map(sideEffect =>
          ({ name: sideEffect, title: sideEffect, sideEffect })) }],
    }))
    const view = mountPanel()
    await flushPromises()
    await view.get('[data-testid="module-card-orders"] .module-card__detail-btn').trigger('click')
    await flushPromises()
    expect(Array.from(document.querySelectorAll('.onboarding-dialog-body .onboarding-mini-tag'), tag => tag.textContent?.trim())).toEqual(
      ['只读查询', '写操作', '不可撤销', '待核对'])
  })

  it('supports clicking module cards directly on ReachAI and preserves unsaved selection across polls', async () => {
    const selectingFixture = buildFixture({
      hasCheckpoint: true,
      batchId: 'batch_one',
      myBatch: true,
      stage: 'SELECTING_MODULES',
      revision: 2,
      progressPercent: 40,
      modules: [
        {
          moduleKey: 'product',
          moduleName: '商品中心',
          selected: true,
          status: 'DISCOVERED',
          pages: [{ pageKey: 'mall.product.list', title: '商品列表', writeOperation: false }],
          capabilities: [{ name: 'productSearch', title: '搜索商品', sideEffect: 'READ' }],
        },
        {
          moduleKey: 'purchase',
          moduleName: '采购订单',
          selected: true,
          status: 'DISCOVERED',
          pages: [{ pageKey: 'purchase.order.create', title: '新建采购单', writeOperation: true }],
          capabilities: [{ name: 'purchaseCreate', title: '创建采购单', sideEffect: 'WRITE' }],
        },
        {
          moduleKey: 'finance',
          moduleName: '财务结算',
          selected: false,
          status: 'DISCOVERED',
          pages: [{ pageKey: 'finance.bill.list', title: '结算单', writeOperation: false }],
          capabilities: [],
        },
      ],
      excludedItems: [{ target: '/system/auth/login', reason: '登录鉴权接口' }],
    })
    api.getCheckpoint.mockResolvedValue(selectingFixture)

    const view = mountPanel()
    await flushPromises()

    expect(view.text()).toContain('已跳过 1 项底层/敏感接口')
    const details = view.get('[data-testid="module-card-finance"] .module-card__detail-btn')
    const tile = view.get('[data-testid="module-card-finance"]')
    expect(tile.attributes('aria-pressed')).toBeUndefined()
    expect(tile.get('button.module-card__check').attributes('aria-pressed')).toBe('false')
    expect(tile.find('button button').exists()).toBe(false)
    await details.trigger('keydown.enter')
    await details.trigger('keydown.space')
    expect(view.get('[data-testid="module-card-finance"]').classes()).not.toContain('is-selected')
    // Toggle finance ON and purchase OFF on the web page
    await view.find('[data-testid="module-card-finance"] .module-card__check').trigger('click')
    await view.find('[data-testid="module-card-purchase"] .module-card__check').trigger('click')

    // Background poll arrives before user clicks confirm: local draft selection must NOT be overwritten
    vi.advanceTimersByTime(5000)
    await flushPromises()

    expect(view.find('[data-testid="module-card-finance"]').classes()).toContain('is-selected')
    expect(view.find('[data-testid="module-card-purchase"]').classes()).not.toContain('is-selected')

    expect(api.invalidate).not.toHaveBeenCalled()
    api.updateSelection.mockResolvedValueOnce(
      buildFixture({
        ...selectingFixture,
        stage: 'RETROFITTING',
        revision: 3,
        selectionConfirmed: true,
      }),
    )

    await view.find('[data-testid="confirm-module-selection-btn"]').trigger('click')
    await flushPromises()

    expect(api.invalidate).toHaveBeenCalledTimes(1)
    expect(api.updateSelection).toHaveBeenCalledWith('yudao-erp', {
      selectedModuleKeys: ['product', 'finance'],
      confirmStart: true,
      expectedRevision: 2,
    })
  })

  it('surfaces disconnection resume prompt, resolves sensitive write endpoints, and confirms open', async () => {
    api.getCheckpoint.mockResolvedValueOnce(
      buildFixture({
        hasCheckpoint: true,
        stage: 'AWAITING_RISK_CONFIRM',
        revision: 4,
        disconnected: true,
        progressPercent: 72,
        modules: [
          {
            moduleKey: 'purchase',
            moduleName: '采购订单',
            selected: true,
            status: 'IN_PROGRESS',
            pages: [{ pageKey: 'purchase.order.create', title: '新建采购单', writeOperation: true }],
            capabilities: [{ name: 'purchaseCreate', title: '创建采购单', sideEffect: 'WRITE' }],
          },
        ],
        pendingRiskItems: [
          {
            itemKey: 'approveOrderDirectly',
            moduleKey: 'purchase',
            title: '直接终审采购单',
            reason: '可能绕过审批流',
            resolution: 'PENDING',
          },
        ],
      }),
    )

    const view = mountPanel()
    await flushPromises()

    // Disconnection banner & resume prompt button visible
    expect(view.text()).toContain('连接已断开')
    expect(view.find('[data-testid="copy-resume-prompt-btn"]').exists()).toBe(true)

    // Resolve sensitive interface by clicking "跳过该接口"
    const resolved = buildFixture({
        hasCheckpoint: true,
        stage: 'READY_TO_OPEN',
      moduleReport: { total: 0, query: 0, write: 0, modules: [] },
        revision: 5,
        coverage: { selectedModules: 1, unassessedModules: 0, required: 1, covered: 1,
          published: 0, excluded: 0, missing: 0, percent: 100, ready: true, items: [] },
        disconnected: false,
        progressPercent: 100,
        modules: [
          {
            moduleKey: 'purchase',
            moduleName: '采购订单',
            selected: true,
            status: 'DONE',
            pages: [{ pageKey: 'purchase.order.create', title: '新建采购单', writeOperation: true, status: 'DONE' }],
            capabilities: [],
          },
        ],
        writeOperations: [
          {
            targetKey: 'purchase.order.create#submitForm',
            targetKind: 'PAGE_ACTION',
            moduleKey: 'purchase',
            moduleName: '采购订单',
            pageKey: 'purchase.order.create',
            actionKey: 'submitForm',
            title: '新建采购单 · 提交',
            policy: 'PAGE_CONFIRM',
          },
        ],
      })
    api.resolveRisk.mockResolvedValueOnce(resolved)
    api.getCheckpoint.mockResolvedValueOnce(resolved)
    await view.find('[data-testid="skip-risk-approveOrderDirectly"]').trigger('click')
    await flushPromises()

    expect(api.resolveRisk).toHaveBeenCalledWith('yudao-erp', {
      itemKey: 'approveOrderDirectly',
      resolution: 'SKIP',
      expectedRevision: 4,
    })

    // The report comes first. Opening the policy review must not publish anything.
    expect(view.find('[data-testid="ready-to-open-panel"]').exists()).toBe(false)
    expect(view.find('.onboarding-progress-card').exists()).toBe(false)
    expect(view.get('.phase-report').text()).toContain('AI 改造报告')
    await view.get('[data-testid="open-publish-review"]').trigger('click')
    await flushPromises()
    expect(view.find('[data-testid="confirm-open-btn"]').exists()).toBe(false)
    expect(view.text()).toContain('提交类操作确认方式')
    expect(view.text()).toContain('匹配或新建正式业务模块')
    const review = view.get('[data-testid="ready-to-open-panel"]').text()
    expect(review).toContain('将所选模块的已接纳方法发布到员工 MCP')
    expect(review).toContain('页面助手需单独授权')
    await view.get('[data-testid="review-policies"]').trigger('click')
    expect(view.text()).toContain('员工在页面确认')
    expect(api.confirmOpen).not.toHaveBeenCalled()

    api.confirmOpen.mockResolvedValueOnce(
      buildFixture({
        hasCheckpoint: true,
        stage: 'OPENED',
      moduleReport: { total: 1, query: 1, write: 0, modules: [] },
        revision: 6,
        progressPercent: 100,
        openedBy: 'alice',
        modules: [
          {
            moduleKey: 'purchase',
            formalModuleKey: 'm_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
            moduleName: '采购订单',
            selected: true,
            status: 'OPENED',
            pages: [{ pageKey: 'purchase.order.create', title: '新建采购单', writeOperation: true, status: 'DONE' }],
            capabilities: [],
          },
        ],
      }),
    )

    await view.find('[data-testid="confirm-open-btn"]').trigger('click')
    await flushPromises()

    expect(api.confirmOpen).toHaveBeenCalledWith('yudao-erp', {
      writePolicies: [
        {
          targetKey: 'purchase.order.create#submitForm',
          targetKind: 'PAGE_ACTION',
          pageKey: 'purchase.order.create',
          actionKey: 'submitForm',
          policy: 'PAGE_CONFIRM',
        },
      ],
      writeApprovalRequired: false,
      expectedRevision: 5,
    })
    // Stage 6: OPENED hides the 4-step wizard and shows a compact summary card with toggleable modules
    expect(view.find('[data-testid="opened-summary-bar"]').exists()).toBe(true)
    const opened = view.get('[data-testid="opened-summary-bar"]')
    expect(opened.text()).toContain('已关联正式模块 1/1')
    expect(opened.text()).toContain('已确认开放')
    expect(opened.text()).toContain('查看业务能力 → 配置开放')
    expect(opened.text()).toContain('开启能力开放')
    expect(opened.text()).toContain('本系统 AI 助手')
    expect(opened.text()).toContain('按当前目录重新选择并发布')
    await opened.get('[data-testid="go-capabilities-btn"]').trigger('click')
    expect(pushMock).toHaveBeenCalledWith({
      name: 'ProjectBusinessResources',
      params: { projectCode: 'yudao-erp' },
      query: { tab: 'capabilities', projectId: '7' },
    })
    expect(view.find('.onboarding-steps').exists()).toBe(false)
    expect(view.find('[data-testid="module-card-purchase"]').exists()).toBe(false)
    await view.find('[data-testid="toggle-opened-modules-btn"]').trigger('click')
    expect(view.find('[data-testid="module-card-purchase"]').exists()).toBe(true)
    expect(view.emitted('opened')).toBeTruthy()
  })

  it('displays large-project pilot guidance, un-onboarded page badges, and incremental expansion from OPENED', async () => {
    const openedWithRemaining = buildFixture({
      hasCheckpoint: true,
      stage: 'OPENED',
      moduleReport: { total: 1, query: 1, write: 0, modules: [] },
      revision: 8,
      progressPercent: 100,
      openedBy: 'alice',
      scopeGuidance: {
        projectScale: 'LARGE',
        recommendedMode: 'PILOT_INCREMENTAL',
        backendCapabilityMode: 'ANNOTATION',
        thresholds: { maxModules: 6, maxPages: 15, maxCapabilities: 30 },
        totalModules: 8,
        totalPages: 18,
        totalCapabilities: 36,
        selectedModulesCount: 2,
        openedModulesCount: 2,
        queuedModulesCount: 0,
        remainingModulesCount: 1,
        remainingPagesCount: 2,
        remainingCapabilitiesCount: 3,
        recommendedModuleKeys: ['product'],
        incrementalRound: 0,
        summary: '大项目：建议分批接入。',
      },
      modules: [
        {
          moduleKey: 'product',
          moduleName: '商品中心',
          selected: true,
          recommended: true,
          status: 'OPENED',
          pages: [{ pageKey: 'mall.product.list', title: '商品列表', routePattern: '/products', writeOperation: false, status: 'DONE' }],
          capabilities: [{ name: 'productSearch', title: '搜索商品', sideEffect: 'READ', status: 'DONE' }],
        },
        {
          moduleKey: 'finance',
          moduleName: '财务结算',
          selected: false,
          recommended: false,
          status: 'SKIPPED',
          pages: [
            { pageKey: 'finance.bill.list', title: '结算单列表', routePattern: '/finance/bills', writeOperation: false, status: 'IDLE' },
            { pageKey: 'finance.invoice.list', title: '发票管理', routePattern: '/finance/invoices', writeOperation: true, status: 'IDLE' },
          ],
          capabilities: [{ name: 'financeBillList', title: '查询结算单', sideEffect: 'READ', status: 'IDLE' }],
        },
      ],
    })
    api.getCheckpoint.mockResolvedValueOnce(openedWithRemaining)

    const view = mountPanel()
    await flushPromises()

    // Collapsed bar stays clean: incremental trigger lives inside expanded "查看模块" panel
    expect(view.find('[data-testid="start-incremental-expand-btn"]').exists()).toBe(false)
    expect(view.find('[data-testid="remaining-modules-pill"]').text()).toContain('1 个未接入')

    await view.find('[data-testid="toggle-opened-modules-btn"]').trigger('click')
    const expandBtn = view.find('[data-testid="start-incremental-expand-btn"]')
    expect(expandBtn.exists()).toBe(true)
    expect(expandBtn.text()).toContain('继续接入剩余 1 个模块')

    await expandBtn.trigger('click')
    expect(view.find('[data-testid="incremental-action-bar"]').exists()).toBe(true)
    expect(view.find('[data-testid="module-card-finance"]').text()).toContain('未接入')

    expect(view.find('.module-card__detail-btn').exists()).toBe(false)
    expect(view.find('.module-chip').exists()).toBe(false)

    await view.get('[data-testid="go-retrofit-records-btn"]').trigger('click')
    expect(pushMock).toHaveBeenCalledWith({ name: 'ProjectRetrofitRecords', params: { projectCode: 'yudao-erp' } })
    expect(api.updateSelection).not.toHaveBeenCalled()

    // Select finance for incremental onboarding and confirm
    await view.find('[data-testid="module-card-finance"] .module-card__check').trigger('click')
    api.updateSelection.mockResolvedValueOnce(
      buildFixture({
        ...openedWithRemaining,
        stage: 'RETROFITTING',
        revision: 9,
        resumePrompt: '继续增量接入 ReachAI 项目 yudao-erp：仅针对 财务结算',
        modules: [
          openedWithRemaining.modules[0],
          { ...openedWithRemaining.modules[1], selected: true, status: 'QUEUED' },
        ],
      }),
    )

    await view.find('[data-testid="confirm-incremental-selection-btn"]').trigger('click')
    await flushPromises()

    expect(api.updateSelection).toHaveBeenCalledWith('yudao-erp', {
      selectedModuleKeys: ['product', 'finance'],
      confirmStart: true,
      expectedRevision: 8,
    })
    expect(view.find('[data-testid="copy-incremental-prompt-btn"]').exists()).toBe(true)
  })

  it.each(['m_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa', undefined])('preselects an incremental module without opening page details, formal key %s', async (formalModuleKey) => {
    const openedWithRemaining = buildFixture({
      hasCheckpoint: true,
      stage: 'OPENED',
      moduleReport: { total: 1, query: 1, write: 0, modules: [] },
      revision: 8,
      progressPercent: 100,
      openedBy: 'alice',
      modules: [
        {
          moduleKey: 'product',
          moduleName: '商品中心',
          selected: true,
          status: 'OPENED',
          pages: [{ pageKey: 'mall.product.list', title: '商品列表', routePattern: '/products', writeOperation: false, status: 'DONE' }],
          capabilities: [{ name: 'productSearch', title: '搜索商品', sideEffect: 'READ', status: 'DONE' }],
        },
        {
          moduleKey: 'user-profile',
          formalModuleKey,
          moduleName: '个人中心',
          selected: false,
          status: 'SKIPPED',
          pages: [{ pageKey: 'user.profile', title: '个人中心', routePattern: '/user', writeOperation: false, status: 'IDLE' }],
          capabilities: [],
        },
      ],
    })
    api.getCheckpoint.mockResolvedValueOnce(openedWithRemaining)

    const view = mountPanel({ initialExpandModule: 'user-profile' })
    await flushPromises()

    expect(view.find('[data-testid="incremental-action-bar"]').exists()).toBe(true)
    expect(view.find('[data-testid="module-card-user-profile"]').classes()).toContain('is-selected')

    expect(view.find('.module-card__detail-btn').exists()).toBe(false)
    await view.get('[data-testid="go-business-resources"]').trigger('click')
    expect(pushMock).toHaveBeenCalledWith({
      name: 'ProjectBusinessResources',
      params: { projectCode: 'yudao-erp' },
      query: { projectId: '7' },
    })
  })
})
