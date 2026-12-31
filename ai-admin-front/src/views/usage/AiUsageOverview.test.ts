import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, inject, provide, reactive, toRef } from 'vue'
import AiUsageOverview from './AiUsageOverview.vue'
import { approvalSummary, completionRate, formatCost, formatRate, formatTokens } from './aiUsageView'
import type { AiUsagePerson, AiUsageReport } from '@/types/mcp'
import type { UsageQuery } from '@/api/mcp'

const mocks = vi.hoisted(() => ({
  profile: { value: { permissions: ['*'], permissionGrants: [] as { permissionCode: string; scopeType: string; scopeValue: string }[] } },
  getUsageEvidence: vi.fn(),
  getAiUsageReport: vi.fn(),
  getAiUsageRange: vi.fn(),
  getAiCostReport: vi.fn(),
  getAiDecisionRoutes: vi.fn(),
  downloadAiAuditExport: vi.fn(),
  push: vi.fn(),
  replace: vi.fn(),
}))
const routeState = reactive({ path: '/usage', hash: '', query: {} as Record<string, string | undefined> })

vi.mock('@/auth/platformSession', () => ({ platformSessionUser: mocks.profile }))
vi.mock('@/api/mcp', () => ({
  getUsageEvidence: (...args: unknown[]) => mocks.getUsageEvidence(...args),
  getAiUsageRange: (...args: unknown[]) => mocks.getAiUsageRange(...args),
  getAiUsageReport: (...args: unknown[]) => mocks.getAiUsageReport(...args),
  getAiDecisionRoutes: (...args: unknown[]) => mocks.getAiDecisionRoutes(...args),
  getAiCostReport: (...args: unknown[]) => mocks.getAiCostReport(...args),
  downloadAiAuditExport: (...args: unknown[]) => mocks.downloadAiAuditExport(...args),
}))
vi.mock('vue-router', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-router')>()),
  useRoute: () => routeState,
  useRouter: () => ({ push: mocks.push, replace: mocks.replace, afterEach: () => () => undefined }),
}))

const TableStub = defineComponent({
  props: { data: { type: Array, default: () => [] } },
  setup(props, { slots }) {
    provide('rows', toRef(props, 'data'))
    return () => h('div', { class: 'table-stub' }, slots.default?.())
  },
})
const ColumnStub = defineComponent({
  props: { label: String },
  setup(props, { slots }) {
    const rows = inject<{ value: unknown[] }>('rows')
    return () =>
      h(
        'div',
        { class: 'column-stub', 'data-label': props.label },
        (rows?.value ?? []).map((row) => h('div', { class: 'cell' }, slots.default?.({ row }))),
      )
  },
})

const TabsStub = defineComponent({
  props: ['modelValue'],
  emits: ['update:modelValue'],
  setup(_props, { emit, slots }) {
    provide('changeTab', (name: string) => emit('update:modelValue', name))
    return () => h('nav', { class: 'tabs-stub' }, slots.default?.())
  },
})
const TabPaneStub = defineComponent({
  props: ['name', 'label'],
  setup(props, { slots }) {
    const change = inject<(name: string) => void>('changeTab')!
    return () =>
      h(
        'button',
        { type: 'button', role: 'tab', onClick: () => change(props.name) },
        slots.label?.() ?? props.label,
      )
  },
})

const outcomes = { completed: 0, failed: 0, cancelled: 0, timedOut: 0, running: 0, suspended: 0 }
const asOf = 1793102400000
const none = { submitted: 0, succeeded: 0, failed: 0, rejected: 0, pending: 0, expired: 0 }

function person(overrides: Partial<AiUsagePerson>): AiUsagePerson {
  return {
    activeDays: 2,
    assistantCalls: 2,
    assistantFailed: 0,
    outcomes,
    chatAccounts: [],
    key: 'u:1',
    name: '张三',
    businessUserId: 1,
    accounts: ['yudao-erp · 101'],
    channels: ['CLAUDE_CODE'],
    systems: ['芋道 ERP'],
    connectionIds: [7],
    embedRuns: 0,
    embedSessions: 0,
    embedFailed: 0,
    toolCalls: 5,
    toolFailed: 1,
    approvals: { ...none, submitted: 2, succeeded: 1, rejected: 1 },
    lastActiveAt: '2026-10-27T10:00:00',
    topOperations: [],
    ...overrides,
  }
}

function report({ view, days, projectCode, asOf: snapshot = asOf, channel, keyword }: UsageQuery = { view: 'overview', days: 30 }): AiUsageReport {
  const data: AiUsageReport = {
    days,
    asOf: snapshot,
    peopleTotal: 2,
    operationsTotal: 1,
    assistantCalls: 5,
    assistantFailed: 2,
    outcomes: { ...outcomes, completed: 12 },
    trend: [{ day: '2026-10-27', people: 2, runs: 12, calls: 5, chatFailures: 0, callFailures: 1 }],
    systemUsage: [{ projectCode: 'yudao-erp', name: '芋道 ERP', people: 2, runs: 12, calls: 5,
      assistantCalls: 5, assistantFailed: 2, chatFailures: 0, callFailures: 1, approvals: none }],
    unlinkedAccounts: 0,
    unattributedCalls: 0,
    since: new Date(snapshot - days * 86400000).toISOString().slice(0, 19),
    projectCode: projectCode ?? null,
    summary: {
      activePeople: 2,
      embedRuns: 12,
      embedSessions: 4,
      toolCalls: 5,
      toolFailedCalls: 1,
      activeConnections: 1,
      approvals: { ...none, submitted: 2, succeeded: 1, rejected: 1 },
      capturedSkills: view === 'skills' ? 1 : 0,
    },
    channels: [
      { channel: 'EMBED', people: 1, uses: 12, failed: 0, approvals: none },
      {
        channel: 'CLAUDE_CODE',
        people: 1,
        uses: 5,
        failed: 1,
        approvals: { ...none, submitted: 2, succeeded: 1, rejected: 1 },
      },
      { channel: 'CODEX', people: 0, uses: 0, failed: 0, approvals: none },
      { channel: 'OTHER', people: 0, uses: 0, failed: 0, approvals: none },
    ],
    people: view === 'people' ? [
      person({
        topOperations: [
          {
            projectCode: 'yudao-erp',
            systemName: '芋道 ERP',
            assistantCalls: 2, assistantFailed: 0, approvals: none,
            toolName: 'yudao_erp_create_customer',
            label: '新建客户',
            calls: 3,
            failed: 0,
            writes: 2,
            people: 1,
          },
        ],
      }),
      person({
        key: 'u:2',
        name: '李四',
        businessUserId: 2,
        accounts: ['yudao-erp · 102'],
        channels: ['EMBED'],
        connectionIds: [],
        embedRuns: 12,
        embedSessions: 4,
        toolCalls: 0,
        toolFailed: 0,
        approvals: none,
      }),
    ] : [],
    operations: view === 'operations' ? [
      {
        projectCode: 'yudao-erp',
        systemName: '芋道 ERP',
        assistantCalls: 2, assistantFailed: 0, approvals: none,
        toolName: 'yudao_erp_create_customer',
        label: '新建客户',
        calls: 3,
        failed: 0,
        writes: 2,
        people: 1,
      },
    ] : [],
    skills: view === 'skills' ? [
      {
        skillId: 4,
        name: 'yudao-erp-erp-customer-create',
        displayName: '在芋道 ERP 中新建客户',
        version: '1.0.0',
        status: 'PUBLISHED',
        projectCode: 'yudao-erp',
        systemName: '芋道 ERP',
        createdBy: 'admin',
        createdAt: '2026-10-26T08:00:00',
      },
    ] : [],
    systems: [{ projectCode: 'yudao-erp', name: '芋道 ERP' }],
    embedIncluded: true,
    embedNotice: null,
  }
  if (view === 'people') {
    data.people = data.people.filter(row => (!channel || row.channels.some(value => value === channel))
      && (!keyword || row.name.includes(keyword)))
    data.peopleTotal = data.people.length
  }
  return data
}

const wrappers: VueWrapper[] = []

function mountPage() {
  const wrapper = mount(AiUsageOverview, {
    global: {
      stubs: {
        LiquidGlassPage: { template: '<main><slot /></main>' },
        PageHeader: { template: '<header><slot name="actions" /></header>' },
        MetricStrip: {
          props: ['items'],
          template:
            '<ul class="metrics"><li v-for="item in items" :key="item.key">{{ item.label }} {{ item.value }} {{ item.hint }}</li></ul>',
        },
        WorkbenchPanel: {
          props: ['title'],
          template:
            '<section class="panel" :data-title="title"><slot name="actions" /><slot /><slot name="footer" /></section>',
        },
        LiquidGlassNotice: {
          props: ['title', 'description'],
          template: '<div class="notice">{{ title }} {{ description }}<slot name="actions" /></div>',
        },
        LiquidGlassEmptyState: {
          props: ['title', 'description'],
          template: '<div class="empty">{{ title }} {{ description }}<slot /></div>',
        },
        LiquidGlassInput: {
          props: ['modelValue'],
          emits: ['update:modelValue'],
          methods: { focus() {} },
          template:
            '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />',
        },
        LiquidGlassSelect: {
          props: ['modelValue'],
          emits: ['update:modelValue'],
          template:
            '<select :value="modelValue" @change="$emit(\'update:modelValue\', $event.target.value)"><slot /></select>',
        },
        LiquidGlassFilterBar: {
          emits: ['query'],
          template: '<form @submit.prevent="$emit(\'query\')"><slot /><slot name="actions" /></form>',
        },
        LiquidGlassTable: {
          props: ['total', 'currentPage', 'pageSize', 'empty', 'loading'],
          emits: ['change'],
          template:
            '<div class="glass-table" :data-total="total" :data-page="currentPage"><slot v-if="!empty" /><slot v-else name="empty" /><button v-if="total > currentPage * pageSize" class="next-page" @click="$emit(\'change\', currentPage + 1, pageSize)">下一页</button><button class="change-size" @click="$emit(\'change\', 1, 20)">每页20条</button></div>',
        },
        LiquidGlassTabs: TabsStub,
        ElTabPane: TabPaneStub,
        LiquidGlassButton: {
          emits: ['click'],
          template: '<button class="glass-button" @click="$emit(\'click\')"><slot /></button>',
        },
        AppDrawer: {
          props: ['modelValue', 'title'],
          template: '<aside v-if="modelValue" class="drawer" :data-title="title"><slot /></aside>',
        },
        ElOption: { props: ['label', 'value'], template: '<option :value="value">{{ label }}</option>' },
        ElTable: TableStub,
        ElTableColumn: ColumnStub,
        ElTag: { template: '<span class="el-tag"><slot /></span>' },
        ElButton: {
          emits: ['click'],
          template: '<button class="row-action" @click="$emit(\'click\', $event)"><slot /></button>',
        },
        ElIcon: { template: '<i><slot /></i>' },
      },
      directives: { loading: () => undefined },
    },
  })
  wrappers.push(wrapper)
  return wrapper
}

beforeEach(() => {
  mocks.profile.value = { permissions: ['*'], permissionGrants: [{ permissionCode: '*', scopeType: 'GLOBAL', scopeValue: '*' }] }
  mocks.getUsageEvidence.mockReset().mockResolvedValue({ data: { rows: [], offset: 0, hasMore: false } })
  mocks.getAiUsageRange.mockReset().mockResolvedValue({ data: { asOf, systems: report().systems } })
  mocks.getAiUsageReport.mockReset().mockImplementation((query: UsageQuery) => ({ data: report(query) }))
  mocks.downloadAiAuditExport.mockReset()
  mocks.getAiCostReport.mockReset()
  mocks.getAiDecisionRoutes.mockReset().mockResolvedValue({ data: [] })
  mocks.push.mockReset()
  mocks.replace
    .mockReset()
    .mockImplementation(async (location: { query: Record<string, string | number | undefined> }) => {
      routeState.query = Object.fromEntries(
        Object.entries(location.query).map(([key, value]) => [
          key,
          value == null ? undefined : String(value),
        ]),
      )
    })
  routeState.query = {}
})

afterEach(() => {
  wrappers.splice(0).forEach((wrapper) => wrapper.unmount())
})

describe('AI 使用情况', () => {
  it('shows cost by person and asks for missing model prices', async () => {
    const line = (key: string, name: string, cost: number | null, partial = false) => ({
      key, name, calls: 3, runs: 2, inputTokens: 120_000, outputTokens: 30_000, cost, partialCost: partial,
      amounts: cost == null ? {} : { CNY: cost },
    })
    mocks.getAiCostReport.mockResolvedValue({
      data: {
        days: 30, projectCode: null, currency: 'CNY',
        total: line('total', '合计', 1.5, true),
        byDay: [line('2026-11-08', '2026-11-08', 1.5, true)],
        people: [line('u:1', '张三', 1.2), line('x:AUTOMATION', '自动化任务', 0.3, true)],
        systems: [], channels: [], models: [],
        systemCodes: ['only-model'], unpricedTokens: 560, unpricedModels: [{ modelInstanceId: 'pro', name: 'DeepSeek Pro' }],
        notice: null, available: true,
      },
    })
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.findAll('[role="tab"]').find((tab) => tab.text() === '模型费用')!.trigger('click')
    await flushPromises()

    expect(mocks.getAiCostReport).toHaveBeenCalledWith({ days: 30, projectCode: undefined, asOf }, expect.any(AbortSignal))
    const panel = wrapper.find('.usage-detail-panel').text()
    expect(mocks.getAiUsageRange).not.toHaveBeenCalled()
    expect(wrapper.get('[aria-label="业务系统"]').text()).toContain('only-model')
    expect(panel).toContain('¥1.50（部分）')
    expect(panel).toContain('张三')
    expect(panel).toContain('自动化任务')
    expect(panel).toContain('560 个 Token 未纳入估算')
  })

  it('refreshes the active cost report and clears old figures immediately on scope changes', async () => {
    routeState.query = { usageTab: 'cost' }
    const total = { cost: 777, amounts: { CNY: 777 }, calls: 4, runs: 2, inputTokens: 20, outputTokens: 10 }
    mocks.getAiCostReport.mockResolvedValue({ data: { available: true, total, currency: 'CNY', unpricedModels: [], people: [] } })
    mocks.getAiDecisionRoutes.mockResolvedValue({ data: [{ route: 'CHAT', runs: 44 }] })
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.findAll('button').find((b) => b.text() === '刷新')!.trigger('click')
    await flushPromises()
    expect(mocks.getAiCostReport).toHaveBeenCalledTimes(2)
    expect(mocks.getAiDecisionRoutes).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).toContain('¥777.00')
    expect(wrapper.text()).toContain('44 次')
    mocks.getAiCostReport.mockImplementation(() => new Promise(() => {}))
    mocks.getAiDecisionRoutes.mockImplementation(() => new Promise(() => {}))
    await wrapper.get('[aria-label="统计周期"]').setValue('7')
    await flushPromises()
    expect(wrapper.text()).not.toContain('¥777.00')
    expect(wrapper.text()).not.toContain('44 次')
  })

  it('does not widen a project wildcard grant to global scope', async () => {
    mocks.profile.value = { permissions: ['*'], permissionGrants: [{ permissionCode: '*', scopeType: 'PROJECT', scopeValue: 'crm' }] }
    mountPage()
    await flushPromises()
    expect(mocks.getAiUsageReport).toHaveBeenCalledWith(expect.objectContaining({ projectCode: 'crm' }), expect.any(AbortSignal))
  })

  it('does not expose usage, audit or cost reports to model catalog readers', async () => {
    const permissionCode = 'model:read'
    mocks.profile.value = { permissions: [permissionCode], permissionGrants: [
      { permissionCode, scopeType: 'GLOBAL', scopeValue: '*' },
    ] }
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.text()).not.toContain('导出审计记录')
    expect(mocks.getAiUsageReport).not.toHaveBeenCalled()
    expect(mocks.getAiUsageRange).not.toHaveBeenCalled()
    expect(mocks.getAiCostReport).not.toHaveBeenCalled()
  })

  it('checks employee visibility separately from global run access when switching systems', async () => {
    mocks.profile.value = { permissions: ['runops:read', 'mcp-hub:read'], permissionGrants: [
      { permissionCode: 'runops:read', scopeType: 'GLOBAL', scopeValue: '*' },
      { permissionCode: 'mcp-hub:read', scopeType: 'PROJECT', scopeValue: 'crm' },
    ] }
    routeState.query = { usageTab: 'people' }
    mocks.getAiUsageRange.mockResolvedValue({ data: { asOf, systems: [] } })
    mocks.getAiCostReport.mockResolvedValue({ data: {
      available: true, total: { calls: 2, amounts: {} }, unpricedModels: [],
      systems: [], people: [{ key: 'u:1', name: '张三', amounts: {} }], channels: [], models: [], byDay: [],
    } })
    const wrapper = mountPage()
    await flushPromises()
    expect(mocks.getAiUsageReport).not.toHaveBeenCalled()
    expect(mocks.getAiCostReport).toHaveBeenCalled()
    expect(wrapper.text()).not.toContain('导出审计记录')
    expect(wrapper.text()).not.toContain('员工使用')
    expect(wrapper.text()).not.toContain('按人员')
    expect(wrapper.text()).not.toContain('张三')
    expect(wrapper.text()).toContain('按业务系统')
    await wrapper.get('[aria-label="业务系统"]').setValue('crm')
    await flushPromises()
    expect(mocks.getAiUsageReport).toHaveBeenCalledWith(expect.objectContaining({ projectCode: 'crm', view: 'people' }), expect.any(AbortSignal))
    expect(wrapper.text()).toContain('导出审计记录')
  })

  it('keeps an MCP-only viewer on usage and hides cross-project Skill detail links', async () => {
    mocks.profile.value = { permissions: ['mcp-hub:read', 'skill:read'], permissionGrants: [
      { permissionCode: 'mcp-hub:read', scopeType: 'PROJECT', scopeValue: 'yudao-erp' },
      { permissionCode: 'skill:read', scopeType: 'PROJECT', scopeValue: 'crm' },
    ] }
    routeState.query = { usageTab: 'cost' }
    const wrapper = mountPage()
    await flushPromises()
    expect(mocks.getAiUsageReport).toHaveBeenCalledWith(expect.objectContaining({ projectCode: 'yudao-erp', view: 'overview' }), expect.any(AbortSignal))
    expect(mocks.getAiCostReport).not.toHaveBeenCalled()
    expect(mocks.getAiDecisionRoutes).not.toHaveBeenCalled()
    expect(wrapper.text()).not.toContain('模型费用')
    await wrapper.findAll('button').find(button => button.text().includes('沉淀 Skill'))!.trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('在芋道 ERP 中新建客户')
    expect(wrapper.text()).not.toContain('查看 Skill 管理')
    expect(wrapper.find('.skill-item button').exists()).toBe(false)
  })

  it('uses the granted project on first load, including a deep link to costs', async () => {
    const permissionCode = 'runops:read'
    mocks.profile.value = { permissions: [permissionCode], permissionGrants: [
      { permissionCode, scopeType: 'PROJECT', scopeValue: 'yudao-erp' },
    ] }
    routeState.query = { usageTab: 'cost' }
    mocks.getAiUsageRange.mockResolvedValue({ data: { asOf, systems: [{ projectCode: 'other', name: '其他项目' }] } })
    mocks.getAiCostReport.mockRejectedValue(new Error('费用查询失败'))
    const wrapper = mountPage()
    await flushPromises()
    const params = { days: 30, projectCode: 'yudao-erp' }
    expect(mocks.getAiUsageRange).toHaveBeenCalledWith(params, expect.any(AbortSignal))
    expect(mocks.getAiUsageReport).not.toHaveBeenCalled()
    expect(mocks.getAiCostReport).toHaveBeenCalledWith({ ...params, asOf }, expect.any(AbortSignal))
    expect(mocks.getAiDecisionRoutes).toHaveBeenCalledWith({ ...params, asOf }, expect.any(AbortSignal))
    expect(wrapper.get('[aria-label="业务系统"]').text()).not.toContain('其他项目')
    expect(wrapper.text()).toContain('费用查询失败')
    expect(wrapper.find('.metrics').exists()).toBe(false)
  })

  it('does not request all projects for scoped users or accept a stale project link', async () => {
    const permissionCode = 'runops:read'
    mocks.profile.value = { permissions: [permissionCode], permissionGrants: ['crm', 'warehouse'].map(scopeValue =>
      ({ permissionCode, scopeType: 'PROJECT', scopeValue })) }
    routeState.query = { usageSystem: 'other', usageTab: 'cost' }
    mocks.getAiCostReport.mockRejectedValue(new Error('unavailable'))
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.text()).toContain('请选择有权限的业务系统')
    expect(mocks.getAiUsageReport).not.toHaveBeenCalled()
    expect(mocks.getAiCostReport).not.toHaveBeenCalled()
    expect(mocks.getAiUsageRange).not.toHaveBeenCalled()
    await wrapper.get('[aria-label="业务系统"]').setValue('crm')
    await flushPromises()
    expect(mocks.getAiUsageRange).toHaveBeenCalledWith(expect.objectContaining({ days: 30, projectCode: 'crm' }), expect.any(AbortSignal))
  })

  it.each([undefined, 'unknown'])('uses overview for missing or invalid tabs despite leftover filters (%s)', async usageTab => {
    routeState.query = { usageTab, usageChannel: 'CLAUDE_CODE', usageKeyword: '张', usageSort: 'activity', usageOrder: 'failed' }
    mountPage()
    await flushPromises()
    expect(mocks.getAiUsageReport.mock.calls[0][0]).toEqual({ days: 30, projectCode: undefined, view: 'overview', asOf: undefined })
  })

  it('uses recent for obsolete people sort and ignores unrelated operation filters', async () => {
    routeState.query = { usageTab: 'people', usageSort: 'activity', usageOrder: 'failed', usageOperation: 'CRM' }
    mountPage()
    await flushPromises()
    expect(mocks.getAiUsageReport.mock.calls[0][0]).toMatchObject({ view: 'people', sort: 'recent', keyword: '' })
  })

  it.each([0, 10, 35])('shows the latest skills once despite a small URL page size (%s)', async count => {
    routeState.query = { usageTab: 'skills', usagePage: '3', usageSize: '2' }
    mocks.getAiUsageReport.mockImplementation(query => {
      const data = report(query)
      data.summary.capturedSkills = count
      data.skills = Array.from({ length: Math.min(count, 10) }, (_, i) => ({ ...data.skills[0], skillId: i + 1 }))
      return { data }
    })
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.findAll('.skill-item')).toHaveLength(Math.min(count, 10))
    expect(wrapper.find('.skills-view .next-page').exists()).toBe(false)
    if (!count) expect(wrapper.text()).toContain('暂无沉淀的 Skill')
  })

  it.each([
    { amounts: undefined, label: '金额待核对' },
    { amounts: { '': 5 }, label: '金额待核对' },
    { amounts: {}, label: '未填价格' },
    { amounts: { USD: 0 }, label: '$0.00' },
    { amounts: { EUR: 4 }, label: 'EUR 4.00' },
  ])('does not infer an amount or currency when rendering $label', async ({ amounts, label }) => {
    routeState.query = { usageTab: 'cost' }
    const total = { amounts, cost: 999, calls: 1, runs: 1, inputTokens: 1, outputTokens: 1 }
    mocks.getAiCostReport.mockResolvedValue({ data: { available: true, total, unpricedModels: [], people: [] } })
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.text()).toContain(label)
    expect(wrapper.text()).not.toContain('¥999')
  })

  it('keeps channel filters inside the employee tab and preserves them on return', async () => {
    routeState.query = { usageTab: 'people', usageChannel: 'CLAUDE_CODE', usageKeyword: '张' }
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.findAll('[role="tab"]').find(t => t.text() === '业务操作')!.trigger('click')
    await flushPromises()
    expect(wrapper.find('.channel-list').exists()).toBe(false)
    expect(wrapper.text()).toContain('新建客户')
    await wrapper.findAll('[role="tab"]').find(t => t.text() === '员工使用')!.trigger('click')
    await flushPromises()
    expect(wrapper.get('.channel-choice[aria-pressed="true"]').text()).toContain('Claude Code')
    expect(wrapper.text()).toContain('张三')
    expect(wrapper.text()).not.toContain('李四')
    expect(mocks.getAiUsageReport).toHaveBeenCalledTimes(3)
  })

  it('keeps costs readable when range initialization fails and avoids adding amounts in different currencies', async () => {
    routeState.query = { usageTab: 'cost' }
    mocks.getAiUsageRange.mockRejectedValue(new Error('范围超时'))
    mocks.getAiDecisionRoutes.mockRejectedValue(new Error('路由超时'))
    const line = { key: 'u1', name: '张三', calls: 12, runs: 4, inputTokens: 1200, outputTokens: 300, cost: 333.33, amounts: { CNY: 110, USD: 2.35 } }
    mocks.getAiCostReport.mockResolvedValue({
      data: { total: line, available: true, currency: 'MIXED', people: [line], unpricedModels: [] },
    })
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.text()).toContain('暂时无法同步统计范围')
    expect(wrapper.text()).toContain('¥110.00 · $2.35')
    expect(wrapper.text()).toContain('路由超时')
    expect(wrapper.text()).toContain('多币种，未折算')
    expect(wrapper.text()).not.toContain('333.33')
    expect(wrapper.text()).toContain('1,500')
    expect(wrapper.text()).toContain('张三')
  })

  it('exports the report scope once regardless of employee filters and leaves a local retry on failure', async () => {
    routeState.query = { usageTab: 'people', usageDays: '7', usageSystem: 'yudao-erp', usageChannel: 'CLAUDE_CODE', usageKeyword: '张三' }
    let reject!: (reason: Error) => void
    mocks.downloadAiAuditExport.mockImplementation(() => new Promise((_resolve, fail) => { reject = fail }))
    const wrapper = mountPage()
    await flushPromises()
    const button = wrapper.findAll('button').find(b => b.text() === '导出审计记录')!
    await button.trigger('click')
    await button.trigger('click')
    expect(mocks.downloadAiAuditExport).toHaveBeenCalledTimes(1)
    expect(mocks.downloadAiAuditExport).toHaveBeenCalledWith({ days: 7, projectCode: 'yudao-erp', asOf })
    reject(new Error('下载失败'))
    await flushPromises()
    expect(wrapper.text()).toContain('重新导出')
    expect(wrapper.text()).toContain('下载失败')
    await wrapper.get('[aria-label="统计周期"]').setValue('90')
    await flushPromises()
    expect(wrapper.text()).not.toContain('下载失败')
  })

  it('keeps partial audit warnings in view after the download', async () => {
    mocks.downloadAiAuditExport.mockResolvedValue({
      blob: new Blob(), fileName: 'audit.csv', rows: 10, notices: '本次不含登录记录。', truncated: false,
    })
    const download = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    const original = URL
    class DownloadURL extends original {
      static createObjectURL() { return 'blob:example' }
      static revokeObjectURL() {}
    }
    vi.stubGlobal('URL', DownloadURL)
    try {
      const wrapper = mountPage()
      await flushPromises()
      await wrapper.findAll('button').find(b => b.text() === '导出审计记录')!.trigger('click')
      await flushPromises()
      expect(download).toHaveBeenCalledTimes(1)
      expect(wrapper.text()).toContain('本次不含登录记录')
      await wrapper.get('[aria-label="统计周期"]').setValue('7')
      await flushPromises()
      expect(wrapper.text()).not.toContain('本次不含登录记录')
    } finally {
      download.mockRestore()
      vi.unstubAllGlobals()
    }
  })

  it('searches the full operation list and scopes assistant evidence by tool and project', async () => {
    routeState.query = { usageTab: 'operations', usagePage: '2', usageSize: '10' }
    mocks.getAiUsageReport.mockImplementation(query => {
      const data = report(query)
      data.operationsTotal = 33
      return { data }
    })
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.get('.glass-table').attributes('data-total')).toBe('33')
    await wrapper.get('[aria-label="搜索业务操作"]').setValue('客户')
    await flushPromises()
    await wrapper.findAll('button').find(b => b.text() === '失败最多优先')!.trigger('click')
    await flushPromises()
    expect(mocks.getAiUsageReport).toHaveBeenLastCalledWith(expect.objectContaining({
      view: 'operations', sort: 'failed', keyword: '客户', page: 1, asOf,
    }), expect.any(AbortSignal))
    await wrapper.get('[aria-label="新建客户 · 助手调用"]').trigger('click')
    await flushPromises()
    expect(mocks.getUsageEvidence).toHaveBeenCalledWith(expect.objectContaining({
      projectCode: 'yudao-erp', tool: 'yudao_erp_create_customer', kind: 'ASSISTANT', asOf,
    }), expect.any(AbortSignal))
  })

  it('formats tokens and cost for people who read Chinese', () => {
    expect(formatTokens(12_345)).toBe('12,345')
    expect(formatTokens(1_234_567)).toBe('123.5 万')
    expect(formatCost(null, 'CNY')).toBe('未填价格')
    expect(formatCost(0.004, 'CNY')).toBe('< ¥0.01')
    expect(formatCost(12.3, 'USD')).toBe('$12.30')
  })

  it('loads the last 30 days for all systems and shows the headline figures', async () => {
    const wrapper = mountPage()
    await flushPromises()

    expect(mocks.getAiUsageReport).toHaveBeenCalledWith(
      expect.objectContaining({ days: 30, projectCode: undefined, view: 'overview' }),
      expect.any(AbortSignal),
    )
    const metrics = wrapper.find('.metrics').text()
    expect(metrics).toContain('活跃人数 2')
    expect(metrics).toContain('业务系统内对话 12')
    expect(metrics).toContain('成功率 80%')
    expect(metrics).toContain('执行成功 1 · 拒绝 1')
    expect(wrapper.find('.channel-list').exists()).toBe(false)
    expect(wrapper.get('.reading').text()).toContain('2 人')
    await wrapper.findAll('[role="tab"]').find(t => t.text() === '对话轮数')!.trigger('click')
    expect(wrapper.get('.reading').text()).toContain('12 轮')
    await wrapper
      .findAll('[role="tab"]')
      .find((tab) => tab.text().includes('业务操作'))!
      .trigger('click')
    await flushPromises()
    expect(wrapper.find('.usage-detail-panel').text()).toContain('新建客户')
    await wrapper.findAll('[role="tab"]').find(t => t.text() === '使用概览')!.trigger('click')
    await flushPromises()
    await wrapper
      .findAll('button')
      .find((tab) => tab.text().includes('沉淀 Skill'))!
      .trigger('click')
    await flushPromises()
    expect(wrapper.find('.usage-detail-panel').text()).toContain('在芋道 ERP 中新建客户')
  })

  it('opens person records by id within the entire 90-day window and keeps a stable cutoff', async () => {
    routeState.query = { usageTab: 'people', usageDays: '90', usageSystem: 'yudao-erp' }
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.find('[aria-label="查看张三的使用详情"]').trigger('click')
    const drawer = wrapper.find('.drawer')
    expect(drawer.attributes('data-title')).toBe('张三的使用详情')
    const links = drawer.findAll('.glass-button')
    for (const [label, kind] of [['外部工具调用记录', 'CALL'], ['助手调用记录', 'ASSISTANT'], ['写操作审批记录', 'APPROVAL']]) {
      await links.find(b => b.text() === label)!.trigger('click')
      await flushPromises()
      expect(mocks.getUsageEvidence).toHaveBeenLastCalledWith(
        { businessUserId: 1, days: 90, projectCode: 'yudao-erp', asOf, kind, offset: 0 }, expect.any(AbortSignal),
      )
    }
  })

  it('drills into failures, pages them and applies a system filter without leaking earlier evidence', async () => {
    mocks.getUsageEvidence.mockResolvedValueOnce({ data: {
      rows: [{ id: 10, label: '新建客户', status: 'FAILED', errorCode: 'TEST_FAILURE' }], hasMore: true,
    } })
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.findAll('.issue').find(b => b.text().includes('助手调用'))!.trigger('click')
    await flushPromises()
    expect(wrapper.get('.drawer').text()).toContain('TEST_FAILURE')
    await wrapper.findAll('.drawer button').find(b => b.text() === '下一页')!.trigger('click')
    await flushPromises()
    expect(mocks.getUsageEvidence).toHaveBeenLastCalledWith(expect.objectContaining({
      kind: 'ASSISTANT', failures: true, offset: 20, asOf,
    }), expect.any(AbortSignal))
    await wrapper.get('.system-table .filter').trigger('click')
    await flushPromises()
    expect(wrapper.find('.drawer').exists()).toBe(false)
    expect(mocks.getAiUsageReport).toHaveBeenLastCalledWith(expect.objectContaining({
      projectCode: 'yudao-erp', asOf: undefined,
    }), expect.any(AbortSignal))
  })

  it('explains when the embedded chat is not included', async () => {
    mocks.getAiUsageReport.mockImplementation(query => ({
      data: {
        ...report(query),
        embedIncluded: false,
        embedNotice: '你没有查看运行记录的权限，这里不含业务系统里的 AI 对话。',
      },
    }))
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.find('.notice').text()).toContain('不含业务系统里的 AI 对话')
    expect(wrapper.find('.metrics').text()).toContain('业务系统内对话 — 未纳入统计')
    await wrapper.findAll('[role="tab"]').find(t => t.text() === '员工使用')!.trigger('click')
    await flushPromises()
    expect(
      wrapper
        .findAll('.channel-choice')
        .find((button) => button.text().includes('业务系统内对话'))!
        .attributes('disabled'),
    ).toBeDefined()
  })

  it('shows the load error with a retry', async () => {
    mocks.getAiUsageReport.mockRejectedValueOnce({
      response: { data: { message: 'platform permission is required' } },
    })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.find('.notice').text()).toContain('使用情况加载失败')
    await wrapper.find('.notice .glass-button').trigger('click')
    await flushPromises()
    expect(wrapper.find('.metrics').exists()).toBe(true)
  })

  it('filters people by tool, toggles the filter off and preserves it in the URL across server queries', async () => {
    routeState.query = { usageTab: 'people' }
    const wrapper = mountPage()
    await flushPromises()
    const claude = wrapper.findAll('.channel-choice').find((button) => button.text().includes('Claude Code'))!
    await claude.trigger('click')
    await flushPromises()
    expect(routeState.query.usageChannel).toBe('CLAUDE_CODE')
    expect(wrapper.find('.people-view').text()).toContain('张三')
    expect(wrapper.find('.people-view').text()).not.toContain('李四')
    expect(claude.attributes('aria-pressed')).toBe('true')
    await claude.trigger('click')
    await flushPromises()
    expect(wrapper.find('.people-view').text()).toContain('李四')
    expect(mocks.getAiUsageReport).toHaveBeenCalledTimes(3)
  })

  it('distinguishes an unmatched search from no activity and clears the search', async () => {
    routeState.query = { usageTab: 'people' }
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.find('[aria-label="搜索员工"]').setValue('不存在的员工')
    await flushPromises()
    expect(wrapper.find('.people-view').text()).toContain('没有匹配的员工')
    expect(wrapper.find('.usage-onboarding').exists()).toBe(false)
    expect(routeState.query.usageKeyword).toBe('不存在的员工')
    await wrapper.find('.people-view .glass-button').trigger('click')
    await flushPromises()
    expect(wrapper.find('.people-view').text()).toContain('张三')
    expect(routeState.query.usageKeyword).toBeUndefined()
    expect(mocks.getAiUsageReport).toHaveBeenCalledTimes(3)
  })

  it('shows one useful empty state and can expand the reporting period', async () => {
    routeState.query = { usageTab: 'people' }
    const empty = report({ view: 'people', days: 30 })
    empty.summary = {
      activePeople: 0,
      activeConnections: 0,
      embedRuns: 0,
      embedSessions: 0,
      toolCalls: 0,
      toolFailedCalls: 0,
      approvals: none,
      capturedSkills: 0,
    }
    empty.people = []
    empty.operations = []
    empty.skills = []
    mocks.getAiUsageReport.mockImplementation(query => ({
      data: { ...report(query), summary: empty.summary, peopleTotal: 0, operationsTotal: 0, people: [] },
    }))
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.findAll('.empty')).toHaveLength(1)
    expect(wrapper.find('.channel-panel').exists()).toBe(false)
    expect(wrapper.find('.empty').text()).toContain('当前范围暂无使用记录')
    await wrapper
      .findAll('.empty .glass-button')
      .find((button) => button.text() === '查看近 90 天')!
      .trigger('click')
    await flushPromises()
    expect(mocks.getAiUsageReport).toHaveBeenLastCalledWith(
      expect.objectContaining({ days: 90, projectCode: undefined, view: 'people' }),
      expect.any(AbortSignal),
    )
  })

  it('forwards filters and pagination to the server and does not re-sort its page', async () => {
    routeState.query = { usageTab: 'people', usageDays: '7', usageSystem: 'yudao-erp', usageSort: 'recent', usageSize: '10' }
    mocks.getAiUsageReport.mockImplementation(query => {
      const sample = report(query)
      sample.summary.activePeople = 250
      const { page, size, keyword } = query
      sample.peopleTotal = keyword ? 1 : 250
      sample.people = keyword ? [person({ name: '员工249' })] :
        Array.from({ length: size }, (_, i) => person({ name: '员工' + ((page - 1) * size + i), key: String((page - 1) * size + i) }))
      return { data: sample }
    })
    const wrapper = mountPage()
    await flushPromises()
    const params = { days: 7, projectCode: 'yudao-erp', view: 'people', size: 10, sort: 'recent' }
    expect(mocks.getAiUsageReport).toHaveBeenCalledWith(
      expect.objectContaining({ ...params, page: 1 }), expect.any(AbortSignal),
    )
    expect(wrapper.find('.glass-table').attributes('data-total')).toBe('250')
    expect(wrapper.findAll('.row-action')).toHaveLength(10)
    await wrapper.find('.next-page').trigger('click')
    await flushPromises()
    expect(mocks.getAiUsageReport).toHaveBeenLastCalledWith(
      expect.objectContaining({ ...params, page: 2, asOf }), expect.any(AbortSignal),
    )
    expect(wrapper.findAll('.row-action')[0].attributes('aria-label')).toBe('查看员工10的使用详情')
    await wrapper.find('[aria-label="搜索员工"]').setValue('员工249')
    await flushPromises()
    expect(mocks.getAiUsageReport).toHaveBeenLastCalledWith(
      expect.objectContaining({ ...params, page: 1, keyword: '员工249', asOf }), expect.any(AbortSignal),
    )
    expect(wrapper.get('.row-action').attributes('aria-label')).toBe('查看员工249的使用详情')
    expect(wrapper.find('.glass-table').attributes('data-page')).toBe('1')
  })

  it('ignores an older successful request after a newer scope has loaded', async () => {
    let resolveFirst!: (value: { data: AiUsageReport }) => void
    mocks.getAiUsageReport.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveFirst = resolve
        }),
    )
    const wrapper = mountPage()
    await flushPromises()
    const firstSignal = mocks.getAiUsageReport.mock.calls[0][1] as AbortSignal
    const latest = report({ view: 'overview', days: 7 })
    latest.summary.activePeople = 9
    mocks.getAiUsageReport.mockResolvedValueOnce({ data: latest })
    await wrapper.find('[aria-label="统计周期"]').setValue('7')
    await flushPromises()
    expect(firstSignal.aborted).toBe(true)
    expect(wrapper.find('.metrics').text()).toContain('活跃人数 9')
    const older = report()
    older.summary.activePeople = 99
    resolveFirst({ data: older })
    await flushPromises()
    expect(wrapper.find('.metrics').text()).toContain('活跃人数 9')
    expect(wrapper.find('.metrics').text()).not.toContain('活跃人数 99')
  })

  it('changes the page size and resets the page in one URL update', async () => {
    const sample = report({ view: 'people', days: 30 })
    sample.people = Array.from({ length: 25 }, (_, index) =>
      person({ key: `u:${index}`, name: `员工${index}` }),
    )
    sample.summary.activePeople = 25
    sample.peopleTotal = 25
    routeState.query = { usageTab: 'people', usagePage: '2', usageSize: '10' }
    mocks.getAiUsageReport.mockImplementation(({ page, size }) => ({
      data: { ...sample, people: sample.people.slice((page - 1) * size, page * size) },
    }))
    const wrapper = mountPage()
    await flushPromises()
    mocks.replace.mockClear()
    await wrapper.find('.change-size').trigger('click')
    await flushPromises()
    expect(mocks.replace).toHaveBeenCalledTimes(1)
    expect(routeState.query).toMatchObject({ usagePage: '1', usageSize: '20' })
    expect(wrapper.findAll('.row-action')).toHaveLength(20)
    expect(mocks.getAiUsageReport).toHaveBeenCalledTimes(2)
  })

  it('does not commit a search while Enter belongs to IME composition', async () => {
    routeState.query = { usageTab: 'people' }
    const wrapper = mountPage()
    await flushPromises()
    const input = wrapper.find<HTMLInputElement>('[aria-label="搜索员工"]')
    input.element.value = '张'
    await input.trigger('input')
    await input.trigger('keydown', { key: 'Enter', isComposing: true })
    await flushPromises()
    expect(routeState.query.usageKeyword).toBeUndefined()
    await input.trigger('keydown', { key: 'Enter', isComposing: false })
    await flushPromises()
    expect(routeState.query.usageKeyword).toBe('张')
    expect(mocks.getAiUsageReport).toHaveBeenCalledTimes(2)
  })

  it('ignores an older failure and closes the person drawer when the scope changes', async () => {
    routeState.query = { usageTab: 'people' }
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.find('[aria-label="查看张三的使用详情"]').trigger('click')
    expect(wrapper.find('.drawer').exists()).toBe(true)
    let rejectOld!: (reason: Error) => void
    mocks.getAiUsageReport.mockImplementationOnce(
      () =>
        new Promise((_resolve, reject) => {
          rejectOld = reject
        }),
    )
    await wrapper.find('[aria-label="统计周期"]').setValue('7')
    await flushPromises()
    expect(wrapper.find('.drawer').exists()).toBe(false)
    await wrapper.find('[aria-label="统计周期"]').setValue('90')
    await flushPromises()
    rejectOld(new Error('旧请求失败'))
    await flushPromises()
    expect(wrapper.find('.notice').exists()).toBe(false)
    expect(wrapper.find('.people-view').exists()).toBe(true)
  })

  it('does not misreport unavailable embedded data as zero use or show links without permission', async () => {
    mocks.getAiUsageReport.mockImplementation(query => ({ data: {
      ...report(query), embedIncluded: false, embedNotice: '暂时读不到业务系统里的 AI 对话数据',
    } }))
    mocks.profile.value = { permissions: ['mcp-hub:read'], permissionGrants: [
      { permissionCode: 'mcp-hub:read', scopeType: 'GLOBAL', scopeValue: '*' },
    ] }
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.find('.metrics').text()).toContain('业务系统内对话 — 未纳入统计')
    await wrapper.findAll('[role="tab"]').find(t => t.text() === '员工使用')!.trigger('click')
    await flushPromises()
    await wrapper.find('[aria-label="查看李四的使用详情"]').trigger('click')
    expect(wrapper.find('.drawer .detail-links').text()).not.toContain('业务系统内对话')
    await wrapper.findAll('[role="tab"]').find(t => t.text() === '使用概览')!.trigger('click')
    await flushPromises()
    await wrapper
      .findAll('button')
      .find((tab) => tab.text().includes('沉淀 Skill'))!
      .trigger('click')
    await flushPromises()
    expect(wrapper.text()).not.toContain('查看 Skill 管理')
    expect(wrapper.find('.skill-item button').exists()).toBe(false)
  })
})

describe('aiUsageView helpers', () => {
  it('summarises approvals in words and hides zero states', () => {
    expect(approvalSummary({ ...none })).toBe('无审批记录')
    expect(approvalSummary({ ...none, submitted: 4, succeeded: 2, pending: 1, expired: 1 })).toBe(
      '执行成功 2 · 处理中 1 · 已过期 1',
    )
  })

  it('computes success rate only with samples', () => {
    expect(formatRate(0, 0)).toBe('—')
    expect(formatRate(4, 1)).toBe('75%')
    expect(formatRate(3000, 1)).toBe('>99.9%')
    expect(formatRate(3000, 2999)).toBe('<0.1%')
  })

  it('counts completed, failed, timed out and cancelled runs in the completion rate', () => {
    expect(completionRate({ ...outcomes, completed: 7, failed: 1, timedOut: 1, cancelled: 1, running: 10, suspended: 8 })).toBe('70%')
    expect(completionRate({ ...outcomes, running: 2 })).toBe('—')
  })
})
