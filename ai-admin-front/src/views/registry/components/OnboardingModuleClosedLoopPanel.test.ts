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
}))

const pushMock = vi.hoisted(() => vi.fn())

vi.mock('vue-router', () => ({
  useRouter: () => ({ push: pushMock }),
}))

vi.mock('@/api/projectOnboardingCheckpoint', () => ({
  getProjectOnboardingCheckpoint: api.getCheckpoint,
  updateOnboardingModuleSelection: api.updateSelection,
  resolveOnboardingRiskDecision: api.resolveRisk,
  confirmAndOpenOnboardingModules: api.confirmOpen,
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
      },
    })
    return wrapper
  }

  it.each(['OPENED', 'READY_TO_OPEN'] as const)('shows gaps including older projects in %s', async (stage) => {
    api.getCheckpoint.mockResolvedValueOnce(buildFixture({
      hasCheckpoint: true, stage,
      modules: [{ moduleKey: 'orders', moduleName: '订单', selected: true, status: 'DONE', pages: [], capabilities: [] }],
      coverage: {
        selectedModules: 1, unassessedModules: 0, required: 2, covered: 1, published: 0,
        excluded: 1, missing: 1, percent: 50, ready: false,
        items: [
          { moduleKey: 'orders', moduleName: '订单', title: '筛选', status: 'GAP', reason: '缺少参数 status' },
          { moduleKey: 'orders', moduleName: '订单', title: '删除', status: 'EXCLUDED', reason: '需人工操作' },
        ],
      },
    }))
    const view = mountPanel()
    await flushPromises()
    const details = view.get('[data-testid="operation-coverage"]').text()
    expect(details).toContain('50%')
    expect(details).toContain('缺少参数 status')
    expect(details).toContain('需人工操作')
    if (stage === 'READY_TO_OPEN') expect(view.get('[data-testid="confirm-open-btn"]').attributes('disabled')).toBeDefined()
  })

  it('reviews missing employee publication without automatically opening new tools', async () => {
    api.getCheckpoint.mockResolvedValueOnce(buildFixture({
      hasCheckpoint: true, stage: 'OPENED', revision: 18,
      modules: [{ moduleKey: 'orders', moduleName: '订单', selected: true, status: 'OPENED', pages: [], capabilities: [] }],
      coverage: { selectedModules: 1, unassessedModules: 0, required: 2, covered: 2,
        published: 1, excluded: 0, missing: 0, percent: 100, ready: true, items: [] },
    }))
    const view = mountPanel()
    await flushPromises()
    expect(view.find('[data-testid="confirm-open-btn"]').exists()).toBe(false)
    await view.get('[data-testid="review-increment"]').trigger('click')
    expect(view.find('[data-testid="confirm-open-btn"]').exists()).toBe(true)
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
    expect(view.find('.onboarding-progress-card').exists()).toBe(true)
    expect(view.text()).toContain('AI 工具 进度')
    expect(view.text()).not.toContain('WorkBuddy')
    expect(view.find('[data-testid="modules-analyzing"]').exists()).toBe(true)
    expect(view.text()).toContain('正在分析系统代码，识别业务页面与后端接口')
    const updatedStages = view.emitted('stage-change') ?? []
    expect(updatedStages[updatedStages.length - 1]).toEqual(['CONNECTING'])
  })

  it('supports clicking module cards directly on ReachAI and preserves unsaved selection across polls', async () => {
    const selectingFixture = buildFixture({
      hasCheckpoint: true,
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
    // Toggle finance ON and purchase OFF on the web page
    await view.find('[data-testid="module-card-finance"]').trigger('click')
    await view.find('[data-testid="module-card-purchase"]').trigger('click')

    // Background poll arrives before user clicks confirm: local draft selection must NOT be overwritten
    vi.advanceTimersByTime(5000)
    await flushPromises()

    expect(view.find('[data-testid="module-card-finance"]').classes()).toContain('is-selected')
    expect(view.find('[data-testid="module-card-purchase"]').classes()).not.toContain('is-selected')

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
    api.resolveRisk.mockResolvedValueOnce(
      buildFixture({
        hasCheckpoint: true,
        stage: 'READY_TO_OPEN',
        revision: 5,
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
      }),
    )

    await view.find('[data-testid="skip-risk-approveOrderDirectly"]').trigger('click')
    await flushPromises()

    expect(api.resolveRisk).toHaveBeenCalledWith('yudao-erp', {
      itemKey: 'approveOrderDirectly',
      resolution: 'SKIP',
      expectedRevision: 4,
    })

    // Stage 4: READY_TO_OPEN collapses left progress column and focuses on write policies + open button
    expect(view.find('[data-testid="ready-to-open-panel"]').exists()).toBe(true)
    expect(view.find('.onboarding-progress-card').exists()).toBe(false)
    expect(view.find('.onboarding-grid--single').exists()).toBe(true)
    expect(view.text()).toContain('提交类操作确认方式')

    api.confirmOpen.mockResolvedValueOnce(
      buildFixture({
        hasCheckpoint: true,
        stage: 'OPENED',
        revision: 6,
        progressPercent: 100,
        openedBy: 'alice',
        modules: [
          {
            moduleKey: 'purchase',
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

    expect(view.text()).toContain('另有 2 张页面未接入')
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

    // Open detail dialog for un-onboarded module -> explicitly displays 「该页面未接入」
    await view.find('[data-testid="module-card-finance"] .module-card__detail-btn').trigger('click')
    await flushPromises()
    expect(document.body.textContent).toContain('该页面未接入')
    expect(document.body.textContent).toContain('尚未生成前端 Page Bridge 代码与后端 @ReachCapability 注解')

    // Select finance for incremental onboarding and confirm
    await view.find('[data-testid="module-card-finance"]').trigger('click')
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

  it('auto-opens incremental selection for initialExpandModule and links to Page Access Center from module detail', async () => {
    const openedWithRemaining = buildFixture({
      hasCheckpoint: true,
      stage: 'OPENED',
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

    // Outer summary bar keeps Page Access Center out; module detail links directly to that module in Page Access Center
    expect(view.findAll('button').some((b) => b.text().trim() === '页面接入中心')).toBe(false)
    await view.find('[data-testid="module-card-user-profile"] .module-card__detail-btn').trigger('click')
    await flushPromises()
    const pageCenterLink = Array.from(document.body.querySelectorAll('button')).find(
      (b) => b.textContent?.trim() === '在页面接入中心查看',
    )
    expect(pageCenterLink).toBeDefined()
    pageCenterLink!.click()
    await flushPromises()
    expect(pushMock).toHaveBeenCalledWith({
      name: 'PageAssistantWizard',
      params: { projectCode: 'yudao-erp' },
      query: { module: 'user-profile' },
    })
  })
})
