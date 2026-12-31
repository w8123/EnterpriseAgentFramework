import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, reactive } from 'vue'
import { markPlatformSessionAnonymous, markPlatformSessionAuthenticated } from '@/auth/platformSession'
import type { PlatformPermissionGrant } from '@/utils/platformAuth'
import FlowEvolutionCenter from './FlowEvolutionCenter.vue'
import type { EvolutionOverview } from '@/api/flowEvolution'

enableAutoUnmount(afterEach)

const mocks = vi.hoisted(() => ({
  getWorkflowWorkingCopy: vi.fn(),
  getFlowEvolutionOverview: vi.fn(),
  listSopExperiences: vi.fn(),
  previewSopDraft: vi.fn(),
  analyzeSop: vi.fn(),
  saveSopDraft: vi.fn(),
  getSopEffects: vi.fn(),
  proposeSopExperience: vi.fn(),
  reviewSopExperience: vi.fn(),
  crystallizeFlowEvolution: vi.fn(),
  updateFlowEvolutionAutoDraft: vi.fn(),
  push: vi.fn(),
  replace: vi.fn(),
  resolve: vi.fn((path: string) => ({ href: `#${path}` })),
  windowOpen: vi.fn(),
}))

const routeState = reactive({
  path: '/evolution',
  hash: '',
  query: {} as Record<string, string | undefined>,
})

function grant(permissionCode: string, scopeValue = '*'): PlatformPermissionGrant {
  return { permissionCode, scopeType: scopeValue === '*' ? 'GLOBAL' : 'PROJECT', scopeValue }
}

function setGrants(grants: PlatformPermissionGrant[] | undefined, permissions = grants?.map(g => g.permissionCode)) {
  markPlatformSessionAuthenticated({
    sessionId: 'evolution-test', expiresAt: '2099-01-01T00:00:00Z',
    principal: { userId: 1, username: 'tester', permissions, permissionGrants: grants },
  })
}

vi.mock('@/api/workflow', () => ({
  getWorkflowWorkingCopy: (...args: unknown[]) => mocks.getWorkflowWorkingCopy(...args),
}))

vi.mock('@/api/flowEvolution', () => ({
  listSopExperiences: (...args: unknown[]) => mocks.listSopExperiences(...args),
  previewSopDraft: (...args: unknown[]) => mocks.previewSopDraft(...args),
  analyzeSop: (...args: unknown[]) => mocks.analyzeSop(...args),
  saveSopDraft: (...args: unknown[]) => mocks.saveSopDraft(...args),
  getSopEffects: (...args: unknown[]) => mocks.getSopEffects(...args),
  proposeSopExperience: (...args: unknown[]) => mocks.proposeSopExperience(...args),
  reviewSopExperience: (...args: unknown[]) => mocks.reviewSopExperience(...args),
  getFlowEvolutionOverview: (...args: unknown[]) => mocks.getFlowEvolutionOverview(...args),
  crystallizeFlowEvolution: (...args: unknown[]) => mocks.crystallizeFlowEvolution(...args),
  updateFlowEvolutionAutoDraft: (...args: unknown[]) => mocks.updateFlowEvolutionAutoDraft(...args),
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

function sampleOverview(): EvolutionOverview {
  return {
    days: 30,
    sampleLimit: 1000, truncated: false, readOnlyCount: 1, writeCount: 1, boundCount: 0, pairedRuns: 0,
    sopSuggestions: [],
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
        autoDraftReadonlyFlows: false,
      },
    ],
    dailyTrend: [
      { day: '2026-12-01', totalRuns: 30, directRuns: 3, reasoningRuns: 27, failedRuns: 0, avgLatencyMs: 6800 },
      { day: '2026-12-08', totalRuns: 50, directRuns: 25, reasoningRuns: 25, failedRuns: 0, avgLatencyMs: 2100 },
    ],
    hotspots: [
      {
        id: 'hot-ro', evidenceId: 'r1', routeStatus: 'CANDIDATE',
        projectCode: 'yudao-erp',
        agentId: 'agent-erp',
        agentName: 'ERP 助手',
        category: 'REASONING_HOT',
        sourceKind: 'CHAT_MULTI', agentConfigVersionId: 54, directRunCount: 0, directSampleTraceIds: [],
        title: '查询待发货订单 → 查库存',
        sourceRefs: ['bm:1', 'bm:2'],
        workflowId: null,
        workflowStatus: null,
        attached: false,
        readOnly: true,
        canDraft: true,
        runCount: 42,
        uniqueUsers: 9,
        avgLatencyMs: 6400,
        avgTokens: 3800,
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
        id: 'hot-write', evidenceId: 'w1', routeStatus: 'CANDIDATE',
        projectCode: 'yudao-erp',
        agentId: 'agent-erp',
        agentName: 'ERP 助手',
        category: 'WRITE_CHAIN',
        sourceKind: 'CHAT_MULTI', agentConfigVersionId: 54, directRunCount: 0, directSampleTraceIds: [],
        title: '查订单 → 创建退货单',
        sourceRefs: ['bm:1', 'bm:9'],
        workflowId: null,
        workflowStatus: null,
        attached: false,
        readOnly: false,
        canDraft: true,
        runCount: 15,
        uniqueUsers: 4,
        avgLatencyMs: 7100,
        avgTokens: 4200,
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

const source = {
  projectCode: 'erp', agentId: 'orders', workflowId: 'wf/1', workflowVersionId: 23,
  toolName: 'stock_check', nodeId: 'qty', action: 'ADJUST',
}
const request = { ...source, days: 30 }
const suggested = { ...source, id: "sop-row", evidenceId: "sop-row", count: 6, suggestion: '核对库存查询条件', traceId: 'trace/4' }
const candidate = {
  ...request, id: 'experience-id', version: 2, status: 'PENDING', count: 6, traceId: 'trace/4',
  advice: '只查询用户指定数量的记录', createdAt: '2026-07-12 10:00:00', usedCount: 0, matchedCount: 0,
}
const plan = {
  ...source, count: 6, traceId: 'trace/4', nodeName: '结果数量', summary: '调整结果数量', risk: '结果数量可能不足',
  benefit: '减少无关记录', changes: [{ field: 'limit', before: '5', after: '3' }],
  historicalCases: [{ traceId: 'old', status: 'COMPLETED', latencyMs: 1001, before: '原始数量', after: '调整数量', outcome: 'REVIEW' }],
  canApply: true, baseRevision: 'rev-1', proposalId: 'proposal-4',
}

function mountView() {
  return mount(FlowEvolutionCenter, {
    global: {
      directives: {
        loading: () => undefined,
      },
      stubs: {
        AppDialog: defineComponent({
          props: ['modelValue'],
          setup(props, { slots }) {
            return () => props.modelValue ? h('section', { role: 'dialog' }, [slots.default?.(), slots.footer?.()]) : null
          },
        }),
        AppDrawer: defineComponent({
          emits: ['update:modelValue'],
          setup(_, { slots, emit }) {
            return () => h('aside', [
              h('button', { onClick: () => emit('update:modelValue', false) }, '关闭面板'),
              slots.default?.(), slots.footer?.(),
            ])
          },
        }),
        LiquidGlassPage: SimpleSlotStub,
        LiquidGlassNotice: defineComponent({
          props: ['title', 'description'],
          setup(props, { slots }) {
            return () => h('section', [props.title, props.description, slots.default?.(), slots.actions?.()])
          },
        }),
        LiquidGlassEmptyState: defineComponent({
          props: ['title', 'description'],
          setup(props) {
            return () => h('div', { class: 'empty-stub' }, `${props.title} ${props.description}`)
          },
        }),
        LiquidGlassSelect: SimpleSlotStub,
        LiquidGlassButton: ButtonStub,
        PageHeader: PageHeaderStub,
        LiquidGlassInput: defineComponent({
          props: ['modelValue'],
          emits: ['update:modelValue'],
          setup(props, { emit }) {
            return () => h('input', { value: props.modelValue,
              onInput: (event: Event) => emit('update:modelValue', (event.target as HTMLInputElement).value) })
          },
        }),
        'el-option': SimpleSlotStub,
        'el-icon': SimpleSlotStub,
      },
    },
  })
}

async function click(wrapper: ReturnType<typeof mountView>, label: string) {
  const button = wrapper.findAll('button').find(item => item.text() === label)
  expect(button, label).toBeDefined()
  await button!.trigger('click')
  await flushPromises()
}

describe('FlowEvolutionCenter', () => {
  beforeEach(() => {
    routeState.query = {}
    mocks.getWorkflowWorkingCopy.mockReset()
    mocks.getFlowEvolutionOverview.mockReset()
    mocks.listSopExperiences.mockReset().mockResolvedValue({ data: { items: [] } })
    mocks.getFlowEvolutionOverview.mockResolvedValue({ data: { ...sampleOverview(), projects: [], sopSuggestions: [suggested] } })
    mocks.previewSopDraft.mockReset().mockResolvedValue({ data: plan })
    mocks.analyzeSop.mockReset()
    mocks.saveSopDraft.mockReset().mockResolvedValue({ data: { workflowId: source.workflowId, revision: 'rev-2', evidenceId: 'stored-id' } })
    mocks.getSopEffects.mockReset().mockResolvedValue({ data: {
      baseline: { workflowVersionId: 23, runs: 3, successRate: 80, changeRate: null },
      current: { workflowVersionId: 24, runs: 8, successRate: 97.5, changeRate: 0 },
      sufficient: false,
    } })
    mocks.proposeSopExperience.mockReset().mockResolvedValue({ data: candidate })
    mocks.reviewSopExperience.mockReset()
    mocks.crystallizeFlowEvolution.mockReset()
    mocks.updateFlowEvolutionAutoDraft.mockReset()
    setGrants([grant('*')])
    mocks.windowOpen.mockReset()
    vi.stubGlobal('open', mocks.windowOpen)
  })

  afterEach(() => {
    markPlatformSessionAnonymous(false)
    vi.unstubAllGlobals()
  })

  it('预览候选、核对推演与版本数据，人工确认后保存当前草稿，评测预选来源版本', async () => {
    const wrapper = mountView()
    await flushPromises()
    await click(wrapper, '预览改进')
    expect(mocks.previewSopDraft).toHaveBeenCalledWith(request, expect.any(AbortSignal))
    expect(mocks.getSopEffects).toHaveBeenCalledWith(request, expect.any(AbortSignal))
    const panel = wrapper.get('aside')
    for (const text of ['结果数量可能不足', '减少无关记录', 'limit', '需复核', '未重放业务请求', '样本不足', '97.5%', '当前助手没有生效的流程引用']) {
      expect(panel.text()).toContain(text)
    }
    await click(wrapper, '保存候选草稿')
    expect(mocks.saveSopDraft).not.toHaveBeenCalled()
    await click(wrapper, '确认保存草稿')
    expect(mocks.saveSopDraft).toHaveBeenCalledWith({ ...request, baseRevision: 'rev-1', proposalId: 'proposal-4', confirmed: true })
    expect(panel.text()).toContain('尚未发布')
    expect(panel.text()).not.toContain('确认保存草稿')
    await click(wrapper, '打开已保存草稿')
    expect(mocks.windowOpen).toHaveBeenLastCalledWith('#/workflows/wf%2F1/studio?nodeId=qty', '_blank', 'noopener')
    await click(wrapper, '对比评测')
    expect(mocks.windowOpen).toHaveBeenLastCalledWith(expect.stringContaining('#/runops/evals/workflows/wf%2F1?evolutionRevision=rev-2&evolutionItem=stored-id&evolutionAgent=orders&evolutionSystem=erp&evolutionDays=30&compareDraftTo=23&evolutionNode=qty'), '_blank', 'noopener')
    expect(mocks.crystallizeFlowEvolution).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it.each(['MODEL', 'RULES'])('按需归因并标明分析来源 %s，分析不会自动写入', async result => {
    mocks.analyzeSop.mockResolvedValue({ data: { source: result, reason: '该步经常被调整', advice: '请核对用户要求' } })
    const wrapper = mountView()
    await flushPromises()
    await click(wrapper, '预览改进')
    expect(mocks.analyzeSop).not.toHaveBeenCalled()
    await click(wrapper, 'AI 分析原因')
    expect(mocks.analyzeSop).toHaveBeenCalledWith(request, expect.any(AbortSignal))
    expect(wrapper.text()).toContain(result === 'MODEL' ? 'AI 归因参考' : '规则分析')
    expect(wrapper.text()).toContain('该步经常被调整')
    expect(mocks.saveSopDraft).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('保存冲突后必须重新预览，受保护节点不提供保存操作', async () => {
    mocks.saveSopDraft.mockRejectedValueOnce({ response: { status: 409 } })
    const wrapper = mountView()
    await flushPromises()
    await click(wrapper, '预览改进')
    await click(wrapper, '保存候选草稿')
    await click(wrapper, '确认保存草稿')
    expect(wrapper.text()).toContain('版本或证据已更新')
    expect(wrapper.text()).not.toContain('保存候选草稿')
    mocks.previewSopDraft.mockResolvedValueOnce({ data: { ...plan, canApply: false, blockedReason: '固定节点不能自动修改' } })
    await click(wrapper, '重新预览')
    expect(wrapper.text()).toContain('固定节点不能自动修改')
    expect(wrapper.text()).not.toContain('保存候选草稿')
    expect(mocks.saveSopDraft).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('连击首步只弹出确认，重复确认仅提交一次，取消后仍保留预览', async () => {
    let release!: () => void
    mocks.saveSopDraft.mockImplementationOnce(() => new Promise(resolve => {
      release = () => resolve({ data: { workflowId: source.workflowId, revision: 'rev-2', evidenceId: 'stored-id' } })
    }))
    const wrapper = mountView()
    await flushPromises()
    await click(wrapper, '预览改进')
    await click(wrapper, '保存候选草稿')
    await click(wrapper, '保存候选草稿')
    expect(wrapper.get('[role="dialog"]').text()).toContain('当前草稿')
    expect(mocks.saveSopDraft).not.toHaveBeenCalled()
    await click(wrapper, '返回核对')
    expect(wrapper.find('[role="dialog"]').exists()).toBe(false)
    await click(wrapper, '保存候选草稿')
    const confirm = wrapper.findAll('button').find(button => button.text() === '确认保存草稿')!
    await Promise.all([confirm.trigger('click'), confirm.trigger('click')])
    expect(mocks.saveSopDraft).toHaveBeenCalledTimes(1)
    release()
    await flushPromises()
    expect(wrapper.text()).toContain('尚未发布')
    wrapper.unmount()
  })

  it('提炼候选后分步审核启用及撤销，回显服务端证据和每次审核的新版本', async () => {
    const active = { ...candidate, version: 3, status: 'ACTIVE', usedCount: 8, matchedCount: 5 }
    mocks.reviewSopExperience.mockResolvedValueOnce({ data: active })
      .mockResolvedValueOnce({ data: { ...active, version: 4, status: 'REVOKED' } })
    const wrapper = mountView()
    await flushPromises()
    await click(wrapper, '提炼经验')
    expect(mocks.proposeSopExperience).not.toHaveBeenCalled()
    await click(wrapper, '生成待审候选')
    expect(mocks.proposeSopExperience).toHaveBeenCalledWith(request)
    expect(wrapper.get('aside').text()).toContain(candidate.advice)
    await click(wrapper, '审核启用')
    expect(mocks.reviewSopExperience).not.toHaveBeenCalled()
    await click(wrapper, '确认启用')
    expect(mocks.reviewSopExperience).toHaveBeenCalledWith('experience-id', { projectCode: 'erp', version: 2, decision: 'APPROVE' })
    expect(wrapper.get('aside').text()).toContain('5 次采纳了同类调整')
    await click(wrapper, '撤销经验')
    await click(wrapper, '确认撤销')
    expect(mocks.reviewSopExperience).toHaveBeenLastCalledWith('experience-id', { projectCode: 'erp', version: 3, decision: 'REVOKE' })
    expect(wrapper.get('aside').text()).toContain('已撤销')
    expect(wrapper.get('aside').text()).not.toContain('审核启用')
    await click(wrapper, '关闭面板')
    expect(wrapper.text()).toContain('提炼经验')
    wrapper.unmount()
  })

  it('不受近期建议限制展示经验，过滤其他项目，读权限不能审核、编辑或评测', async () => {
    routeState.query = { evolutionSystem: 'erp' }
    setGrants(['agent:read', 'workflow:read', 'runops:read', 'model:read'].map(code => grant(code, 'erp')))
    mocks.listSopExperiences.mockResolvedValueOnce({ data: { items: [
      { ...candidate, workflowVersionId: 22 }, { ...candidate, projectCode: 'other', id: 'other', advice: '其他系统的内容' },
    ] } })
    const wrapper = mountView()
    await flushPromises()
    expect(mocks.listSopExperiences).toHaveBeenCalledWith('erp', expect.any(AbortSignal))
    expect(wrapper.text()).not.toContain('其他系统的内容')
    expect(wrapper.text()).not.toContain('提炼经验')
    await wrapper.findAll('.entry').find(row => row.text().includes(candidate.advice))!.trigger('click')
    await click(wrapper, '查看经验')
    expect(wrapper.get('aside').text()).toContain('版本 ID 22')
    expect(wrapper.get('aside').text()).not.toContain('审核启用')
    await click(wrapper, '关闭面板')
    await wrapper.findAll('.entry').find(row => row.text().includes('核对库存查询条件'))!.trigger('click')
    await click(wrapper, '预览改进')
    expect(wrapper.get('aside').text()).not.toContain('保存候选草稿')
    expect(wrapper.get('aside').text()).not.toContain('对比评测')
    wrapper.unmount()
  })

  it('切换统计范围撤销待确认操作，过期的版本对比不能覆盖新面板', async () => {
    mocks.getSopEffects.mockImplementationOnce(() => new Promise(() => {}))
    const wrapper = mountView()
    await flushPromises()
    await click(wrapper, '预览改进')
    await click(wrapper, '保存候选草稿')
    expect(wrapper.text()).toContain('确认保存草稿')
    routeState.query = { evolutionDays: '7' }
    await flushPromises()
    expect(mocks.getSopEffects.mock.calls[0][1].aborted).toBe(true)
    expect(wrapper.find('aside').exists()).toBe(false)
    expect(mocks.saveSopDraft).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('流程异常不提供经验提炼，读取经验失败可单独重试且不影响预览', async () => {
    mocks.getFlowEvolutionOverview.mockResolvedValueOnce({ data: {
      ...sampleOverview(), sopSuggestions: [{ ...suggested, action: 'FAILED' }],
    } })
    mocks.listSopExperiences.mockRejectedValueOnce(new Error('读取暂不可用'))
    const wrapper = mountView()
    await flushPromises()
    expect(wrapper.text()).toContain('预览改进')
    expect(wrapper.text()).not.toContain('提炼经验')
    expect(wrapper.text()).toContain('读取暂不可用')
    await click(wrapper, '重试')
    expect(wrapper.text()).not.toContain('读取暂不可用')
    expect(wrapper.text()).not.toContain('提炼经验')
    expect(mocks.getFlowEvolutionOverview).toHaveBeenCalledTimes(1)
    expect(mocks.listSopExperiences).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('按流程版本展示调整建议，示例和 Studio 入口只读回查、按项目授权显示', async () => {
    const overview = { ...sampleOverview(), hotspots: [], sopSuggestions: [{
      projectCode: 'erp', agentId: 'orders', workflowId: 'wf/1', workflowVersionId: 23, toolName: 'stock_check',
      nodeId: 'stock', action: 'READ', count: 6, suggestion: '核对库存查询条件', traceId: 'trace/4',
    }] }
    mocks.getFlowEvolutionOverview.mockResolvedValue({ data: overview })
    const wrapper = mountView()
    await flushPromises()
    const suggestions = wrapper.get('.sop-suggestions')
    expect(wrapper.text()).toContain('核对库存查询条件')
    expect(suggestions.text()).toContain('补充查询 · 6 次运行')
    expect(suggestions.text()).toContain('版本 ID 23')
    await suggestions.findAll('button')[0].trigger('click')
    expect(mocks.push).toHaveBeenCalledWith('/runops/trace%2F4')
    await suggestions.findAll('button')[1].trigger('click')
    expect(mocks.windowOpen).toHaveBeenCalledWith('#/workflows/wf%2F1/studio?nodeId=stock', '_blank', 'noopener')
    expect(mocks.crystallizeFlowEvolution).not.toHaveBeenCalled()
    wrapper.unmount()
    setGrants([])
    const denied = mountView()
    await flushPromises()
    expect(denied.find('.sop-suggestions').exists()).toBe(false)
    denied.unmount()
  })

  it.each([
    { id: 'hot-ro', evidenceId: 'r1', label: '生成流程草稿' },
    { id: 'hot-write', evidenceId: 'w1', label: '生成带审批草稿' },
  ])('按证据生成待审草稿 $id，绝不提交发布请求，评测绑定保存修订', async ({ id, evidenceId, label }) => {
    const overview = sampleOverview()
    const item = overview.hotspots.find(h => h.id === id)!
    mocks.getFlowEvolutionOverview.mockResolvedValue({ data: overview })
    mocks.crystallizeFlowEvolution.mockResolvedValue({ data: {
      workflowId: 'draft/1', created: true, evidenceId, revision: 'R4+', workflowStatus: 'DRAFT', agentConfigVersionId: 54,
    } })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.findAll('.entry').find(row => row.text().includes(item.title))!.trigger('click')
    expect(wrapper.text()).not.toContain('× 提速')
    expect(wrapper.text()).not.toContain('固化为直达工作流')
    await click(wrapper, '核对建议改动')
    await click(wrapper, label)
    expect(mocks.crystallizeFlowEvolution).not.toHaveBeenCalled()
    await click(wrapper, '确认生成草稿')
    expect(mocks.crystallizeFlowEvolution).toHaveBeenCalledWith({
      agentId: item.agentId, projectCode: item.projectCode, days: 30, sourceRefs: item.sourceRefs, evidenceId,
    })
    expect(wrapper.text()).toContain('已生成待审草稿')
    expect(mocks.windowOpen).not.toHaveBeenCalled()
    await click(wrapper, '在 Studio 核对')
    expect(mocks.windowOpen).toHaveBeenCalledWith('#/workflows/draft%2F1/studio', '_blank', 'noopener')
    await click(wrapper, item.readOnly ? '查看评测要求' : '查看演练要求')
    if (!item.readOnly) expect(wrapper.text()).toContain('逐个拒绝、逐个工具失败')
    await click(wrapper, item.readOnly ? '评测草稿' : '进入审批演练')
    const href = mocks.windowOpen.mock.calls[mocks.windowOpen.mock.calls.length - 1][0]
    expect(href).toContain('evolutionRevision=R4%2B&evolutionItem=' + evidenceId)
    expect(href).not.toContain('compareDraftTo')
    await click(wrapper, '查看发布范围')
    if (!item.readOnly) expect(wrapper.text()).toContain('演练通过后仍需人工发布')
    wrapper.unmount()
  })

  it.each([{ grants: undefined }, { grants: [] }])('即使权限名含通配符，缺少范围授权时也不能改策略或操作项目 %#', async ({ grants }) => {
    setGrants(grants, ['*'])
    routeState.query = { evolutionSystem: 'yudao-erp' }
    mocks.getFlowEvolutionOverview.mockResolvedValue({ data: sampleOverview() })
    const wrapper = mountView()
    await flushPromises()
    expect(wrapper.findAll('.entry')).toHaveLength(0)
    expect(mocks.listSopExperiences).not.toHaveBeenCalled()
    await click(wrapper, '项目策略 · 人工起草')
    expect(wrapper.text()).toContain('调整策略需要该项目的助手和工作流发布权限')
    expect(wrapper.text()).not.toContain('确认自动生成只读草稿')
    expect(mocks.updateFlowEvolutionAutoDraft).not.toHaveBeenCalled()
  })

  it('策略要求两项发布授权都覆盖当前项目，并在授权撤回时收起确认入口', async () => {
    routeState.query = { evolutionSystem: 'yudao-erp' }
    const agent = grant('agent:publish', 'yudao-erp')
    setGrants([agent, grant('workflow:publish', 'other'), grant('agent:read', 'other')])
    mocks.getFlowEvolutionOverview.mockResolvedValue({ data: sampleOverview() })
    const wrapper = mountView()
    await flushPromises()
    await click(wrapper, '项目策略 · 人工起草')
    expect(wrapper.text()).not.toContain('确认自动生成只读草稿')
    expect(wrapper.findAll('.entry')).toHaveLength(0)
    setGrants([agent, grant('workflow:publish'), grant('agent:read', 'yudao-erp')])
    await flushPromises()
    expect(wrapper.text()).toContain('确认自动生成只读草稿')
    expect(wrapper.findAll('.entry')).toHaveLength(2)
    setGrants([], ['agent:publish', 'workflow:publish', 'agent:read'])
    await flushPromises()
    expect(wrapper.text()).not.toContain('确认自动生成只读草稿')
    expect(wrapper.findAll('.entry')).toHaveLength(0)
    expect(mocks.updateFlowEvolutionAutoDraft).not.toHaveBeenCalled()
  })

  it('单独确认项目自动起草，保存返回后才展示已开启', async () => {
    routeState.query = { evolutionSystem: 'yudao-erp' }
    mocks.getFlowEvolutionOverview.mockResolvedValue({ data: sampleOverview() })
    mocks.updateFlowEvolutionAutoDraft.mockResolvedValue({ data: {
      projectCode: 'yudao-erp', autoDraftReadonlyFlows: true,
    } })
    const wrapper = mountView()
    await flushPromises()
    await click(wrapper, '项目策略 · 人工起草')
    expect(mocks.updateFlowEvolutionAutoDraft).not.toHaveBeenCalled()
    expect(wrapper.get('[role="dialog"]').text()).toContain('近 30 天')
    await click(wrapper, '确认自动生成只读草稿')
    expect(mocks.updateFlowEvolutionAutoDraft).toHaveBeenCalledWith('yudao-erp', true)
    expect(wrapper.text()).toContain('项目策略 · 自动起草')
    wrapper.unmount()
  })

  it('切换周期或刷新失败后清除旧证据，不允许沿用旧草稿确认', async () => {
    mocks.getFlowEvolutionOverview.mockResolvedValueOnce({ data: sampleOverview() })
      .mockRejectedValueOnce(new Error('无法取样'))
    const wrapper = mountView()
    await flushPromises()
    await click(wrapper, '核对建议改动')
    await click(wrapper, '生成流程草稿')
    routeState.query = { evolutionDays: '7' }
    await flushPromises()
    expect(wrapper.find('[role="dialog"]').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('查询待发货订单')
    expect(wrapper.text()).toContain('无法取样')
    expect(mocks.crystallizeFlowEvolution).not.toHaveBeenCalled()
    mocks.getFlowEvolutionOverview.mockResolvedValueOnce({ data: { ...sampleOverview(), days: 7 } })
    await click(wrapper, '重试')
    expect(mocks.getFlowEvolutionOverview).toHaveBeenLastCalledWith(
      { days: 7, projectCode: undefined, refresh: true }, expect.any(AbortSignal))
    expect(wrapper.text()).toContain('查询待发货订单')
    wrapper.unmount()
  })

  it('无运行、发布、编辑权限时只能查看摘要和策略', async () => {
    routeState.query = { evolutionSystem: 'yudao-erp' }
    setGrants([grant('agent:read', 'yudao-erp')])
    mocks.getFlowEvolutionOverview.mockResolvedValue({ data: sampleOverview() })
    const wrapper = mountView()
    await flushPromises()
    expect(wrapper.text()).not.toContain('查看运行样本')
    await click(wrapper, '核对建议改动')
    expect(wrapper.text()).not.toContain('生成流程草稿')
    await click(wrapper, '项目策略 · 人工起草')
    expect(wrapper.text()).not.toContain('确认自动生成只读草稿')
    wrapper.unmount()
  })

  it.each([true, false])('审批流程只展示有可信来源的确认会话，拒绝和恢复分开统计 %s', async trusted => {
    const overview = sampleOverview()
    const item = overview.hotspots[1]
    Object.assign(item, { category: 'WRITE_BOUND', routeStatus: trusted ? 'APPROVAL' : 'DISABLED', workflowId: 'write',
      workflowVersionId: 19, attached: true, directRunCount: 9, directSampleTraceIds: ['not-a-write'],
      approvalObservation: trusted ? { runCount: 5, confirmationCount: 8, waiting: 1, resuming: 1, approved: 4,
        rejected: 1, cancelled: 0, expired: 1, completedAfterApproval: 2, failedAfterApproval: 1, unknown: 0,
        sampleTraceIds: ['review-trace'] } : null })
    mocks.getFlowEvolutionOverview.mockResolvedValue({ data: overview })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.findAll('nav.groups button').find(button => button.text().includes('上线观察'))!.trigger('click')
    expect(wrapper.get('article').text()).not.toContain('直达交付')
    expect(wrapper.text()).not.toContain('查看直达样本')
    expect(wrapper.text()).toContain('不能证明业务写入成功')
    if (trusted) {
      expect(wrapper.text()).toContain('5 次运行 · 8 个确认会话')
      expect(wrapper.get('[aria-label="审批决定"]').text()).toContain('已拒绝1')
      expect(wrapper.get('[aria-label="审批决定"]').text()).toContain('待确认或继续1')
      expect(wrapper.text()).toContain('原发起人继续')
      expect(wrapper.get('[aria-label="流程恢复与回执"]').text()).toContain('本次恢复已结束2')
      await click(wrapper, '核对审批记录 1')
      expect(mocks.windowOpen).toHaveBeenCalledWith('#/runops/review-trace', '_blank', 'noopener')
    } else {
      expect(wrapper.text()).toContain('已停用')
      expect(wrapper.text()).toContain('没有能可靠关联此版本的审批记录')
      expect(wrapper.text()).not.toContain('核对审批记录 1')
    }
    wrapper.unmount()
  })

  it('候选、改进、错误和观察同级可筛选，历史交付与当前绑定不混合', async () => {
    const overview = sampleOverview()
    const first = overview.hotspots[0]
    overview.hotspots.push({ ...first, id: 'old', title: '企业查询', routeStatus: 'DISABLED', category: 'DIRECT_COOL',
      directRunCount: 2, directAvgLatencyMs: 7700, latencySavedMs: -1300, directSampleTraceIds: ['sample'] },
    { ...first, id: 'err', title: '第三步报错', category: 'ERROR_HOT', routeStatus: 'ERROR' })
    mocks.getFlowEvolutionOverview.mockResolvedValue({ data: { ...overview, sopSuggestions: [suggested] } })
    const wrapper = mountView()
    await flushPromises()
    for (const label of ['改进已有流程', '提炼新流程', '问题排查', '上线观察']) {
      await wrapper.findAll('nav.groups button').find(button => button.text().includes(label))!.trigger('click')
      expect(wrapper.get('article header').text()).toContain(label)
    }
    expect(wrapper.text()).toContain('已停用')
    expect(wrapper.text()).toContain('平均慢 1.30s')
    expect(wrapper.text()).not.toContain('580ms')
    await click(wrapper, '查看直达样本 1')
    expect(mocks.windowOpen).toHaveBeenCalledWith('#/runops/sample', '_blank', 'noopener')
    await click(wrapper, '助手版本记录')
    expect(mocks.windowOpen).toHaveBeenCalledWith('#/agent/agent-erp/edit?tab=versions', '_blank', 'noopener')
    wrapper.unmount()
  })

  it.each([
    ['SUPERVISOR_PLAN_INCOMPLETE', 'Agent 没有执行完计划里的全部步骤'],
    ['RUNTIME_INTERACTION_EXPIRED', '等待用户操作超时，交互已失效'],
  ])('仅按错误码解释 %s，不展示内部节点明细', async (code, hint) => {
    const overview = sampleOverview()
    overview.hotspots = [{
      ...overview.hotspots[0], category: 'ERROR_HOT', routeStatus: 'ERROR', errorSummary: code,
      nodes: [{ badge: '失败', tone: 'danger', title: '内部节点明细', subtitle: '内部失败描述' }],
    }]
    mocks.getFlowEvolutionOverview.mockResolvedValue({ data: overview })
    const wrapper = mountView()
    await flushPromises()
    expect(wrapper.text()).toContain(hint)
    expect(wrapper.text()).toContain(code)
    expect(wrapper.text()).not.toMatch(/内部节点明细|内部失败描述/)
  })

  it.each([{ evidenceId: undefined }, { evidenceId: 'unrelated' }, { agentConfigVersionId: 88 }])(
    '生成回执与核对的建议或助手版本不一致时阻止后续操作 %o', async mismatch => {
      mocks.getFlowEvolutionOverview.mockResolvedValue({ data: sampleOverview() })
      mocks.crystallizeFlowEvolution.mockResolvedValue({ data: {
        workflowId: 'draft', created: true, evidenceId: 'r1', revision: 'R4', workflowStatus: 'DRAFT',
        agentConfigVersionId: 54, ...mismatch,
      } })
      const wrapper = mountView()
      await flushPromises()
      await click(wrapper, '核对建议改动')
      await click(wrapper, '生成流程草稿')
      await click(wrapper, '确认生成草稿')
      expect(wrapper.text()).toContain('未能核对草稿证据和助手版本')
      expect(wrapper.text()).not.toContain('已生成待审草稿')
      expect(mocks.windowOpen).not.toHaveBeenCalled()
    })

  it.each(['current', 'changed', 'another-experiment'])('评测回到指定建议时由工作副本复核结果 %s', async mode => {
    routeState.query = {
      evolutionAgent: 'orders', evolutionSystem: 'erp', evolutionDays: '30', evolutionItem: 'receipt',
      evolutionSuggestion: 'sop-row', evolutionWorkflow: 'wf/1', evolutionRevision: 'R2', evolutionNode: 'qty',
      evolutionExperiment: '88',
    }
    mocks.getFlowEvolutionOverview.mockResolvedValue({ data: { ...sampleOverview(), projects: [],
      sopSuggestions: [{ ...suggested, id: 'other-row', nodeId: 'name' }, { ...suggested, id: 'sop-row' }] } })
    const revision = mode === 'changed' ? 'R3' : 'R2'
    mocks.getWorkflowWorkingCopy.mockResolvedValue({ data: {
      projectCode: 'erp', workflowId: 'wf/1', revision, activeVersion: { id: 23 },
      improvementReview: { kind: 'FLOW_SOP', evidenceId: 'receipt', revision, baselineVersionId: 23,
        evaluation: { experimentId: mode === 'another-experiment' ? 99 : 88, passed: true, message: '已验证具体业务结果' } },
    } })
    const wrapper = mountView()
    await flushPromises()
    expect(mocks.getWorkflowWorkingCopy).toHaveBeenCalledWith('wf/1', expect.objectContaining({ signal: expect.any(AbortSignal) }))
    expect(wrapper.get('article').text()).toContain('节点 qty')
    expect(wrapper.text().includes('本次修订评测通过')).toBe(mode === 'current')
    expect(wrapper.text().includes('已验证具体业务结果')).toBe(mode === 'current')
    if (mode !== 'current') expect(wrapper.get('[role="alert"]').text()).toContain('核对')
    expect(mocks.saveSopDraft).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it.each(['receipt', 'stale'])('从 Studio 返回时按唯一工作流定位，仍要求本次草稿凭据匹配 %s', async evidenceId => {
    const overview = sampleOverview()
    const target = overview.hotspots[1]
    Object.assign(target, { workflowId: 'write', revision: 'r4' })
    routeState.query = { evolutionFromStudio: '1', evolutionSystem: target.projectCode, evolutionWorkflow: 'write',
      evolutionRevision: 'r4', evolutionItem: 'receipt', evolutionExperiment: '42' }
    mocks.getFlowEvolutionOverview.mockResolvedValue({ data: { ...overview, projects: [] } })
    mocks.getWorkflowWorkingCopy.mockResolvedValue({ data: {
      projectCode: target.projectCode, workflowId: 'write', revision: 'r4',
      improvementReview: { kind: 'FLOW_NEW', evidenceId, revision: 'r4', rehearsal: { approvalIds: ['a'], tools: [] },
        evaluation: { experimentId: 42, passed: true, message: '演练已核对' } },
    } })
    const wrapper = mountView()
    await flushPromises()
    expect(wrapper.get('article').text()).toContain(target.title)
    expect(wrapper.text().includes('审批演练未发送审批或业务请求')).toBe(evidenceId === 'receipt')
    wrapper.unmount()
  })

  it('缺失证据不允许生成草稿，已有工作流优先展示 Studio', async () => {
    const data = sampleOverview()
    data.hotspots[0].evidenceId = null
    data.hotspots[1].workflowId = 'existing'
    mocks.getFlowEvolutionOverview.mockResolvedValue({ data })
    const wrapper = mountView()
    await flushPromises()
    await click(wrapper, '核对建议改动')
    expect(wrapper.text()).toContain('当前证据不足')
    expect(wrapper.text()).not.toContain('生成流程草稿')
    await wrapper.findAll('.entry')[1].trigger('click')
    await click(wrapper, '核对建议改动')
    expect(wrapper.text()).not.toContain('生成带审批草稿')
    await click(wrapper, '在 Studio 核对')
    expect(mocks.windowOpen).toHaveBeenCalledWith('#/workflows/existing/studio', '_blank', 'noopener')
  })

  it('手动刷新保留筛选条件，同时关闭过期草稿确认', async () => {
    const wrapper = mountView()
    await flushPromises()
    await wrapper.findAll('nav.groups button').find(button => button.text().includes('提炼新流程'))!.trigger('click')
    await wrapper.get('input').setValue('退货单')
    await click(wrapper, '核对建议改动')
    await click(wrapper, '生成带审批草稿')
    expect(wrapper.find('[role="dialog"]').exists()).toBe(true)
    await click(wrapper, '刷新')
    expect(wrapper.find('[role="dialog"]').exists()).toBe(false)
    expect(wrapper.get('input').element.value).toBe('退货单')
    expect(wrapper.get('nav.groups button[aria-pressed="true"]').text()).toContain('提炼新流程')
    expect(wrapper.findAll('.entry')).toHaveLength(1)
    expect(wrapper.get('article').text()).toContain('退货单')
  })

  it('已有发布版本尚未绑定时核对引用，不评测不存在的草稿', async () => {
    const data = sampleOverview()
    Object.assign(data.hotspots[0], { workflowId: 'active', workflowStatus: 'ACTIVE', revision: 'old' })
    mocks.getFlowEvolutionOverview.mockResolvedValue({ data })
    const wrapper = mountView()
    await flushPromises()
    await click(wrapper, '核对建议改动')
    await click(wrapper, '查看引用要求')
    expect(wrapper.text()).not.toContain('评测草稿')
    await click(wrapper, '核对流程引用')
    expect(mocks.windowOpen).toHaveBeenCalledWith('#/agent/agent-erp/edit?tab=config&section=workflows', '_blank', 'noopener')
  })

  it('renders empty state when no hotspots are clustered yet', async () => {
    mocks.getFlowEvolutionOverview.mockResolvedValue({
      data: { ...sampleOverview(), hotspots: [], pendingHotspotCount: 0, activeDirectFlowCount: 0 },
    })

    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.find('.empty-stub').exists()).toBe(true)
    expect(wrapper.text()).toContain('暂无改进事项')
  })
})
