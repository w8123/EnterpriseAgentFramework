import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { RunOpsOverview } from '@/types/runops'
import { buildOverview, mockAllReady, mocks } from './dashboardTestFixtures'
import Dashboard from './Dashboard.vue'
import { createEmptyRunOpsOverview } from './dashboardModel'

const wrappers: VueWrapper[] = []

function mountDashboard() {
  const wrapper = mount(Dashboard)
  wrappers.push(wrapper)
  return wrapper
}

describe('Dashboard 智能体运营中心', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  afterEach(() => {
    wrappers.splice(0).forEach((wrapper) => wrapper.unmount())
  })

  it('以全量聚合接口渲染 KPI、排行、项目入口和 Token 分布', async () => {
    mockAllReady()
    const wrapper = mountDashboard()
    await flushPromises()

    const text = wrapper.text()
    expect(text).toContain('智能体运营中心')
    expect(text).toContain('平台级 AI 运营态势与业务价值总览')
    expect(text).toContain('Agent 总数')
    expect(text).not.toContain('已启用 Agent')
    expect(text).toContain('使用人数')
    expect(text).toContain('运行次数')
    expect(wrapper.get('[data-grid-item="kpi.business-runs#default"] strong').attributes('aria-label')).toContain('近 24 小时全量统计 · Agent 2')
    expect(text).toContain('订单助手')
    expect(text).toContain('订单系统')
    expect(text).toContain('Token 使用分布')
    expect(wrapper.get('[data-grid-item="kpi.recorded-tokens#default"] strong').attributes('aria-label')).toContain('非零记录 1/2 条')
    expect(text).toContain('50.0%')
    expect(wrapper.findAll('.ops-metric')).toHaveLength(4)
    expect(wrapper.findAll('.ops-metric strong[tabindex="0"]')).toHaveLength(4)
    expect(wrapper.find('.ops-entity__icon').exists()).toBe(false)
    expect(text).not.toContain('身份覆盖')
    expect(text).not.toContain('接口上限')
    expect(wrapper.findAll('.ops-metric__signal')).toHaveLength(0)
    expect(wrapper.find('.ops-scope-chip').exists()).toBe(false)
    expect(wrapper.get('[data-testid="edit-layout"]').attributes('aria-label')).toBe('编辑布局')
    expect(wrapper.get('[data-testid="edit-layout"]').attributes('title')).toBe('编辑布局')
    expect(wrapper.find('.ops-filter-button').exists()).toBe(false)
    expect(mocks.getRunOpsOverview).toHaveBeenCalledWith({ days: 1 }, { errorFeedback: 'local' })
    expect(text).not.toContain('38.6M')
    expect(text).not.toContain('高频问题')
  })

  it('超过 100 条运行记录时全量统计并拆解构成，不再出现 100 条截断警告，存量挂起待办支持直达筛选', async () => {
    mockAllReady()
    mocks.listWorkflows.mockResolvedValue({ data: [] })
    mocks.getRunOpsOverview.mockResolvedValue({
      data: buildOverview({
        totalRuns: 1280,
        agentRuns: 900,
        workflowRuns: 260,
        otherRuns: 120,
        completedRuns: 1200,
        failedRuns: 50,
        timedOutRuns: 10,
        activeSuspendedRuns: 7,
        distinctUsers: 36,
        identifiedRuns: 1250,
        recordedTokens: 5_400_000,
        recordedTokenRuns: 1180,
      }),
    })
    const wrapper = mountDashboard()
    await flushPromises()

    expect(wrapper.text()).not.toContain('100 条接口上限')
    expect(wrapper.find('.ops-data-warning').exists()).toBe(false)
    expect(wrapper.get('[data-grid-item="kpi.business-runs#default"] strong').text()).toBe('1.3K')
    expect(wrapper.get('[data-grid-item="kpi.business-runs#default"] strong').attributes('aria-label'))
      .toContain('Agent 900 / Workflow 260 / 试调与其他 120')
    expect(wrapper.text()).toContain('当前待处理的人工确认')

    const suspendedBtn = wrapper.findAll('.ops-attention button').find((btn) => btn.text().includes('等待交互 / 审批'))!
    expect(suspendedBtn.text()).toContain('7')
    await suspendedBtn.trigger('click')
    expect(mocks.push).toHaveBeenCalledWith({ path: '/runops', query: { status: 'SUSPENDED', days: '90' } })
  })

  it('单个接口失败时保留其他区块并明确标记部分不可用', async () => {
    mockAllReady()
    mocks.getRunOpsOverview.mockRejectedValue(new Error('network down'))
    const wrapper = mountDashboard()
    await flushPromises()

    const text = wrapper.text()
    expect(text).toContain('部分数据暂不可用：运行数据')
    expect(text).toContain('运行态势暂不可用')
    expect(text).toContain('Agent 排名暂不可用')
    expect(text).toContain('Agent 总数')
    expect(text).toContain('2')
  })

  it('空数据时展示真实空态，不生成排行、趋势或 Token 数字', async () => {
    mocks.getScanProjects.mockResolvedValue({ data: [] })
    mocks.listAgents.mockResolvedValue({ data: [] })
    mocks.listWorkflows.mockResolvedValue({ data: [] })
    mocks.getAgentStatistics.mockResolvedValue({
      data: { totalAgents: 0, enabledAgents: 0, workflowToolAgents: 0, activeWorkflowTools: 0 },
    })
    mocks.getRunOpsOverview.mockResolvedValue({ data: createEmptyRunOpsOverview(1) })
    mocks.controlGet.mockResolvedValue({
      data: {
        services: {
          runtime: { status: 'UP' },
          capability: { status: 'UP' },
          model: { status: 'UP' },
          knowledge: { status: 'UP' },
        },
      },
    })
    const wrapper = mountDashboard()
    await flushPromises()

    const text = wrapper.text()
    expect(text).toContain('尚未接入业务系统')
    expect(text).toContain('当前范围暂无 Agent 运行记录')
    expect(text).toContain('当前时间范围暂无运行记录')
    expect(text).toContain('暂无可确认的 Token 记录')
    expect(text).not.toContain('尚未创建 Workflow')
    expect(wrapper.find('.ops-data-warning').exists()).toBe(false)
  })

  it('畸形 payload 进入错误态而不是伪装成空数据', async () => {
    mockAllReady()
    mocks.getScanProjects.mockResolvedValue({ data: { records: [] } })
    mocks.getAgentStatistics.mockResolvedValue({ data: { totalAgents: 'many' } })
    mocks.getRunOpsOverview.mockResolvedValue({ data: { totalRuns: 'invalid' } })
    const wrapper = mountDashboard()
    await flushPromises()

    const text = wrapper.text()
    expect(text).toContain('部分数据暂不可用：业务系统、Agent 统计、运行数据')
    expect(text).toContain('暂不可用')
    expect(text).not.toContain('尚未接入业务系统')
  })

  it('Token 为 0 时明确显示未知采集状态而不是 0 消耗', async () => {
    mockAllReady()
    mocks.getRunOpsOverview.mockResolvedValue({
      data: buildOverview({
        totalRuns: 1,
        agentRuns: 1,
        completedRuns: 1,
        failedRuns: 0,
        recordedTokens: 0,
        recordedTokenRuns: 0,
        projects: [{
          projectCode: 'ORDER',
          runs: 1,
          users: 1,
          tokens: 0,
          recordedTokenRuns: 0,
          completed: 1,
          terminal: 1,
          runSeries: [1],
        }],
      }),
    })
    const wrapper = mountDashboard()
    await flushPromises()

    expect(wrapper.get('[data-grid-item="kpi.recorded-tokens#default"] strong').attributes('aria-label')).toContain('非零记录 0/1 条')
    expect(wrapper.text()).toContain('暂无可确认的 Token 记录')
  })

  it('支持切换近 24 小时、近 7 天和近 30 天时间范围并仅重载运行统计', async () => {
    mockAllReady()
    const wrapper = mountDashboard()
    await flushPromises()
    const rangeButtons = wrapper.findAll('.ops-range button')
    expect(rangeButtons.map((btn) => btn.text())).toEqual(['近 24 小时', '近 7 天', '近 30 天'])

    await rangeButtons[1]!.trigger('click')
    await flushPromises()
    expect(mocks.getRunOpsOverview).toHaveBeenLastCalledWith({ days: 7 }, { errorFeedback: 'local' })

    await rangeButtons[2]!.trigger('click')
    await flushPromises()
    expect(mocks.getRunOpsOverview).toHaveBeenLastCalledWith({ days: 30 }, { errorFeedback: 'local' })
    expect(mocks.getScanProjects).toHaveBeenCalledTimes(1)
  })

  it('后台刷新时保留上一轮可用数据，避免整页骨架闪烁', async () => {
    mockAllReady()
    const wrapper = mountDashboard()
    await flushPromises()

    let resolveRuns!: (value: { data: RunOpsOverview }) => void
    mocks.getRunOpsOverview.mockImplementationOnce(
      () => new Promise((resolve) => { resolveRuns = resolve }),
    )
    await wrapper.find('.ops-icon-btn').trigger('click')

    expect(wrapper.get('[data-grid-item="kpi.recorded-tokens#default"] strong').attributes('aria-label')).toContain('非零记录 1/2 条')
    expect(wrapper.findAll('.ops-metric__skeleton')).toHaveLength(0)

    resolveRuns({ data: createEmptyRunOpsOverview(1) })
    await flushPromises()
  })

  it('Agent 与项目卡片钻取到现有真实路由', async () => {
    mockAllReady()
    const wrapper = mountDashboard()
    await flushPromises()

    await wrapper.find('.agent-ranking tbody tr').trigger('click')
    expect(mocks.push).toHaveBeenCalledWith('/agent/agent-1/edit')
    await wrapper.find('.project-ops-card').trigger('click')
    expect(mocks.push).toHaveBeenCalledWith('/registry/projects/ORDER')
  })
})
