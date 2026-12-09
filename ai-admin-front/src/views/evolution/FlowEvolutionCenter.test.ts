import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, reactive } from 'vue'
import FlowEvolutionCenter from './FlowEvolutionCenter.vue'
import type { EvolutionOverview } from '@/api/flowEvolution'

const mocks = vi.hoisted(() => ({
  getFlowEvolutionOverview: vi.fn(),
  crystallizeFlowEvolution: vi.fn(),
  updateFlowEvolutionAutoEnable: vi.fn(),
  confirm: vi.fn(),
  success: vi.fn(),
  error: vi.fn(),
  push: vi.fn(),
  replace: vi.fn(),
  resolve: vi.fn((path: string) => ({ href: `#${path}` })),
  can: vi.fn(() => true),
  windowOpen: vi.fn(),
}))

const routeState = reactive({
  path: '/evolution',
  hash: '',
  query: {} as Record<string, string | undefined>,
})

vi.mock('element-plus', () => ({
  ElMessage: {
    success: (...args: unknown[]) => mocks.success(...args),
    error: (...args: unknown[]) => mocks.error(...args),
  },
  ElMessageBox: {
    confirm: (...args: unknown[]) => mocks.confirm(...args),
  },
}))

vi.mock('@/auth/usePlatformCan', () => ({
  usePlatformCan: () => ({ can: mocks.can, canAny: () => true }),
}))

vi.mock('@/api/flowEvolution', () => ({
  getFlowEvolutionOverview: (...args: unknown[]) => mocks.getFlowEvolutionOverview(...args),
  crystallizeFlowEvolution: (...args: unknown[]) => mocks.crystallizeFlowEvolution(...args),
  updateFlowEvolutionAutoEnable: (...args: unknown[]) => mocks.updateFlowEvolutionAutoEnable(...args),
}))

vi.mock('vue-router', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-router')>()),
  useRoute: () => routeState,
  useRouter: () => ({
    push: mocks.push,
    replace: mocks.replace,
    resolve: mocks.resolve,
    afterEach: () => () => undefined,
  }),
}))

const SimpleSlotStub = defineComponent({
  setup(_props, { slots }) {
    return () => h('div', slots.default?.())
  },
})

const PageHeaderStub = defineComponent({
  props: ['title', 'description'],
  setup(props, { slots }) {
    return () => h('header', [h('h1', props.title), slots.tags?.(), slots.actions?.()])
  },
})

const ButtonStub = defineComponent({
  props: ['disabled', 'loading'],
  emits: ['click'],
  setup(props, { emit, slots }) {
    return () =>
      h(
        'button',
        {
          type: 'button',
          disabled: props.disabled,
          onClick: () => emit('click'),
        },
        slots.default?.(),
      )
  },
})

const ThermalCanvasStub = defineComponent({
  props: ['hotspots', 'selectedId', 'rippleHotspotId'],
  emits: ['select'],
  setup(props, { emit }) {
    return () =>
      h(
        'div',
        { class: 'thermal-canvas-stub' },
        (props.hotspots as Array<{ id: string; shortTitle: string }>).map((item) =>
          h(
            'button',
            {
              type: 'button',
              class: 'stub-hotspot',
              'data-id': item.id,
              onClick: () => emit('select', item.id),
            },
            item.shortTitle,
          ),
        ),
      )
  },
})

function sampleOverview(): EvolutionOverview {
  return {
    days: 30,
    totalConversations: 240,
    directRuns: 108,
    reasoningRuns: 132,
    failedRuns: 0,
    activeDirectFlowCount: 1,
    pendingHotspotCount: 2,
    errorHotspotCount: 0,
    coverageRate: 45,
    directAvgLatencyMs: 620,
    reasoningAvgLatencyMs: 6400,
    speedupFactor: 10.3,
    estimatedSavedRounds: 216,
    estimatedSavedTokens: 540000,
    projects: [
      {
        projectCode: 'yudao-erp',
        name: '芋道 ERP',
        runCount: 240,
        agentCount: 1,
        autoEnableReadonlyFlows: false,
      },
    ],
    dailyTrend: [
      { day: '2026-12-01', totalRuns: 30, directRuns: 3, reasoningRuns: 27, failedRuns: 0, avgLatencyMs: 6800 },
      { day: '2026-12-08', totalRuns: 50, directRuns: 25, reasoningRuns: 25, failedRuns: 0, avgLatencyMs: 2100 },
    ],
    hotspots: [
      {
        id: 'hot-ro',
        projectCode: 'yudao-erp',
        agentId: 'agent-erp',
        agentName: 'ERP 助手',
        category: 'REASONING_HOT',
        sourceKind: 'CAPABILITY_CHAIN',
        title: '查询待发货订单 → 查库存',
        shortTitle: '查待发货订单',
        sourceRefs: ['bm:1', 'bm:2'],
        workflowId: null,
        workflowStatus: null,
        attached: false,
        readOnly: true,
        canAutoCrystallize: true,
        canDraft: true,
        runCount: 42,
        uniqueUsers: 9,
        avgLatencyMs: 6400,
        estimatedDirectLatencyMs: 580,
        avgTokens: 3800,
        heatScore: 94,
        timeBuckets: [0, 2, 3, 5, 4, 6, 3, 5, 4, 6, 2, 2],
        sampleQuestions: ['查一下待发货订单和库存'],
        nodes: [
          { badge: '触发', tone: 'brand', title: '员工提问', subtitle: '意图路由' },
          { badge: '只读', tone: 'info', title: '查订单', subtitle: 'bm:1', capabilityRef: 'bm:1' },
          { badge: '只读', tone: 'info', title: '查库存', subtitle: 'bm:2', capabilityRef: 'bm:2' },
          { badge: '直达', tone: 'success', title: '直达回复', subtitle: '跳过二次规划' },
        ],
        errorSummary: null,
        sampleTraceIds: ['trace-1'],
      },
      {
        id: 'hot-write',
        projectCode: 'yudao-erp',
        agentId: 'agent-erp',
        agentName: 'ERP 助手',
        category: 'WRITE_CHAIN',
        sourceKind: 'CAPABILITY_CHAIN',
        title: '查订单 → 创建退货单',
        shortTitle: '退货审批链',
        sourceRefs: ['bm:1', 'bm:9'],
        workflowId: null,
        workflowStatus: null,
        attached: false,
        readOnly: false,
        canAutoCrystallize: false,
        canDraft: true,
        runCount: 15,
        uniqueUsers: 4,
        avgLatencyMs: 7100,
        estimatedDirectLatencyMs: 900,
        avgTokens: 4200,
        heatScore: 80,
        timeBuckets: [0, 1, 0, 2, 2, 1, 2, 1, 2, 2, 1, 1],
        sampleQuestions: ['帮我给这个订单建退货单'],
        nodes: [
          { badge: '触发', tone: 'brand', title: '员工提问', subtitle: '意图路由' },
          { badge: '只读', tone: 'info', title: '查订单', subtitle: 'bm:1', capabilityRef: 'bm:1' },
          { badge: '审批', tone: 'warning', title: '人工审批门禁', subtitle: '写操作前强拦截' },
          { badge: '写入', tone: 'danger', title: '创建退货单', subtitle: 'bm:9', capabilityRef: 'bm:9' },
        ],
        errorSummary: null,
        sampleTraceIds: ['trace-2'],
      },
    ],
  }
}

function mountView() {
  return mount(FlowEvolutionCenter, {
    global: {
      directives: {
        loading: () => undefined,
      },
      stubs: {
        LiquidGlassPage: SimpleSlotStub,
        LiquidGlassNotice: SimpleSlotStub,
        LiquidGlassEmptyState: defineComponent({
          props: ['title', 'description'],
          setup(props) {
            return () => h('div', { class: 'empty-stub' }, `${props.title} ${props.description}`)
          },
        }),
        LiquidGlassSelect: SimpleSlotStub,
        LiquidGlassButton: ButtonStub,
        PageHeader: PageHeaderStub,
        EvolutionThermalCanvas: ThermalCanvasStub,
        'el-option': SimpleSlotStub,
        'el-icon': SimpleSlotStub,
      },
    },
  })
}

describe('FlowEvolutionCenter', () => {
  beforeEach(() => {
    routeState.query = {}
    mocks.getFlowEvolutionOverview.mockReset()
    mocks.crystallizeFlowEvolution.mockReset()
    mocks.updateFlowEvolutionAutoEnable.mockReset()
    mocks.confirm.mockReset()
    mocks.success.mockReset()
    mocks.error.mockReset()
    mocks.can.mockReturnValue(true)
    mocks.windowOpen.mockReset()
    vi.stubGlobal('open', mocks.windowOpen)
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('loads overview telemetry and crystallizes a read-only hotspot after confirmation', async () => {
    mocks.getFlowEvolutionOverview.mockResolvedValue({ data: sampleOverview() })
    mocks.confirm.mockResolvedValue('confirm')
    mocks.crystallizeFlowEvolution.mockResolvedValue({
      data: {
        workflowId: 'wf-1',
        workflowKeySlug: 'chain-1',
        workflowName: '查待发货订单',
        workflowStatus: 'PUBLISHED',
        created: true,
        attached: true,
        requiresStudioReview: false,
        title: '查询待发货订单 → 查库存',
      },
    })

    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.text()).toContain('45%')
    expect(wrapper.text()).toContain('10.3× 提速')
    expect(wrapper.text()).toContain('查询待发货订单 → 查库存')

    const crystallizeBtn = wrapper.findAll('button').find((b) => b.text().includes('结晶为直达流'))
    expect(crystallizeBtn).toBeDefined()
    await crystallizeBtn!.trigger('click')
    await flushPromises()

    expect(mocks.confirm).toHaveBeenCalledTimes(1)
    expect(mocks.crystallizeFlowEvolution).toHaveBeenCalledWith({
      agentId: 'agent-erp',
      sourceRefs: ['bm:1', 'bm:2'],
      title: '查询待发货订单 → 查库存',
      autoEnable: true,
    })
    expect(mocks.success).toHaveBeenCalled()
  })

  it('generates a HUMAN_APPROVAL draft without silent auto-enable for write-containing chains', async () => {
    mocks.getFlowEvolutionOverview.mockResolvedValue({ data: sampleOverview() })
    mocks.crystallizeFlowEvolution.mockResolvedValue({
      data: {
        workflowId: 'wf-write',
        workflowKeySlug: 'chain-write',
        workflowName: '退货审批链',
        workflowStatus: 'DRAFT',
        created: true,
        attached: false,
        requiresStudioReview: true,
        title: '查订单 → 创建退货单',
      },
    })

    const wrapper = mountView()
    await flushPromises()

    const writeBtn = wrapper.find('button[data-id="hot-write"]')
    await writeBtn.trigger('click')
    await flushPromises()

    const draftBtn = wrapper.findAll('button').find((b) => b.text().includes('生成带审批草稿'))
    expect(draftBtn).toBeDefined()
    await draftBtn!.trigger('click')
    await flushPromises()

    expect(mocks.confirm).not.toHaveBeenCalled()
    expect(mocks.crystallizeFlowEvolution).toHaveBeenCalledWith({
      agentId: 'agent-erp',
      sourceRefs: ['bm:1', 'bm:9'],
      title: '查订单 → 创建退货单',
      autoEnable: false,
    })
    expect(mocks.windowOpen).toHaveBeenCalledWith('#/workflows/wf-write/studio', '_blank', 'noopener')
  })

  it('toggles project auto-enable when a specific business system is selected', async () => {
    routeState.query = { evolutionSystem: 'yudao-erp' }
    mocks.getFlowEvolutionOverview.mockResolvedValue({ data: sampleOverview() })
    mocks.updateFlowEvolutionAutoEnable.mockResolvedValue({
      data: { projectCode: 'yudao-erp', autoEnableReadonlyFlows: true },
    })

    const wrapper = mountView()
    await flushPromises()

    const toggleBtn = wrapper.findAll('button').find((b) => b.text().includes('只读自动结晶'))
    expect(toggleBtn).toBeDefined()
    await toggleBtn!.trigger('click')
    await flushPromises()

    expect(mocks.updateFlowEvolutionAutoEnable).toHaveBeenCalledWith('yudao-erp', true)
    expect(toggleBtn!.text()).toContain('已开启')
  })

  it('keeps rendered dashboard visible during manual refresh and forwards refresh=true', async () => {
    let resolveRefresh: ((value: { data: EvolutionOverview }) => void) | undefined
    mocks.getFlowEvolutionOverview
      .mockResolvedValueOnce({ data: sampleOverview() })
      .mockImplementationOnce(
        () =>
          new Promise<{ data: EvolutionOverview }>((resolve) => {
            resolveRefresh = resolve
          }),
      )

    const wrapper = mountView()
    await flushPromises()
    expect(wrapper.text()).toContain('查询待发货订单 → 查库存')

    const refreshBtn = wrapper.findAll('button').find((b) => b.text().trim() === '刷新')
    expect(refreshBtn).toBeDefined()
    await refreshBtn!.trigger('click')

    // Previous data stays visible with non-blocking refresh indicator instead of blank screen
    expect(wrapper.text()).toContain('正在同步最新轨迹…')
    expect(wrapper.text()).toContain('查询待发货订单 → 查库存')
    expect(mocks.getFlowEvolutionOverview).toHaveBeenLastCalledWith(
      { days: 30, projectCode: undefined, refresh: true },
      expect.any(AbortSignal),
    )

    resolveRefresh?.({ data: { ...sampleOverview(), totalConversations: 256 } })
    await flushPromises()
    expect(wrapper.text()).toContain('256 轮会话实时聚类')
  })

  it('renders empty state when no hotspots are clustered yet', async () => {
    mocks.getFlowEvolutionOverview.mockResolvedValue({
      data: { ...sampleOverview(), hotspots: [], pendingHotspotCount: 0, activeDirectFlowCount: 0 },
    })

    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.find('.empty-stub').exists()).toBe(true)
    expect(wrapper.text()).toContain('近期的会话里还没有高频模式')
  })
})
