import { describe, expect, it } from 'vitest'
import {
  buildOverviewAgentRanking,
  buildOverviewProjectSummaries,
  buildOverviewTokenDistribution,
  buildOverviewTrendBuckets,
  createEmptyRunOpsOverview,
  formatRunBreakdownDetail,
  requireRunOpsOverview,
  summarizeOverviewIdentities,
  summarizeOverviewOutcomes,
  summarizeOverviewTokens,
} from './dashboardModel'

describe('dashboardModel', () => {
  it('技术完成率只使用终态运行作为分母', () => {
    const overviewSummary = summarizeOverviewOutcomes({
      ...createEmptyRunOpsOverview(1),
      completedRuns: 950,
      failedRuns: 30,
      timedOutRuns: 20,
      runningRuns: 15,
      windowSuspendedRuns: 8,
    })
    expect(overviewSummary.terminal).toBe(1000)
    expect(overviewSummary.technicalCompletionRate).toBe(95)
  })

  it('用户与 Token 同时返回覆盖率', () => {
    const overview = { ...createEmptyRunOpsOverview(), totalRuns: 3, distinctUsers: 1, identifiedRuns: 2, recordedTokens: 10, recordedTokenRuns: 1 }
    expect(summarizeOverviewIdentities(overview)).toMatchObject({
      distinctUsers: 1,
      identifiedRuns: 2,
      coverage: 66.7,
    })
    expect(summarizeOverviewTokens(overview)).toMatchObject({
      total: 10,
      recordedRuns: 1,
      coverage: 33.3,
    })
  })

  it('趋势支持 24 小时、7 天和 30 天时间桶及服务端全量桶映射', () => {
    const now = new Date(2026, 7, 26, 12)
    const buckets = buildOverviewTrendBuckets(createEmptyRunOpsOverview(), 1, now)
    expect(buckets).toHaveLength(24)
    expect(buckets[0].label).toBe('13:00')
    expect(buckets[buckets.length - 1]?.label).toBe('12:00')
    expect(buckets.every(bucket => bucket.runs === 0 && bucket.tokens === 0 && bucket.technicalCompletionRate === null)).toBe(true)
    const recorded = buildOverviewTrendBuckets({ ...createEmptyRunOpsOverview(1), trendBuckets: [
      { key: '10', label: '10:00', runs: 2, users: 1, tokens: 20, completed: 1, terminal: 2 },
    ] }, 1, now)
    expect(recorded).toEqual([{ key: '10', label: '10:00', runs: 2, users: 1, tokens: 20, completed: 1, terminal: 2, technicalCompletionRate: 50 }])

    const thirtyDayEmpty = buildOverviewTrendBuckets(createEmptyRunOpsOverview(30), 30, now)
    expect(thirtyDayEmpty).toHaveLength(30)
  })

  it('运行次数说明透明拆解 Agent、Workflow 与试调评测流量', () => {
    const detail = formatRunBreakdownDetail('近 24 小时', {
      ...createEmptyRunOpsOverview(1),
      totalRuns: 1280,
      agentRuns: 900,
      workflowRuns: 260,
      otherRuns: 120,
    })
    expect(detail).toBe('近 24 小时全量统计 · Agent 900 / Workflow 260 / 试调与其他 120')
  })

  it('全量概览聚合支持超过 100 条运行、项目微趋势与未归属 Token 分布', () => {
    const overview = requireRunOpsOverview({
      ...createEmptyRunOpsOverview(7),
      totalRuns: 1500,
      agentRuns: 1200,
      workflowRuns: 300,
      recordedTokens: 600_000,
      recordedTokenRuns: 1400,
      topAgents: [
        {
          key: 'agent-1',
          agentId: 'agent-1',
          agentName: '订单助手',
          projectCode: 'ORDER',
          runs: 1200,
          completed: 1140,
          terminal: 1200,
        },
      ],
      projects: [
        {
          projectCode: 'ORDER',
          runs: 1450,
          users: 28,
          tokens: 550_000,
          recordedTokenRuns: 1380,
          completed: 1390,
          terminal: 1450,
          runSeries: [100, 200, 150, 300, 250, 200, 250],
        },
      ],
    })

    const ranking = buildOverviewAgentRanking(
      overview,
      [{ id: 'agent-1', keySlug: 'order-agent', name: '订单助手', projectCode: 'ORDER', enabled: true }],
      [{ id: 1, name: '订单系统', projectCode: 'ORDER', baseUrl: '', contextPath: '', apiCount: 5, status: 'scanned' }],
    )
    expect(ranking[0]).toMatchObject({
      name: '订单助手',
      projectName: '订单系统',
      runs: 1200,
      technicalCompletionRate: 95,
    })

    const projects = buildOverviewProjectSummaries(
      [{ id: 1, name: '订单系统', projectCode: 'ORDER', baseUrl: '', contextPath: '', apiCount: 5, status: 'scanned' }],
      [{ id: 'agent-1', keySlug: 'order-agent', name: '订单助手', projectCode: 'ORDER', enabled: true }],
      overview,
      7,
    )
    expect(projects[0]?.runs).toBe(1450)
    expect(projects[0]?.runSeries).toEqual([100, 200, 150, 300, 250, 200, 250])

    const distribution = buildOverviewTokenDistribution(projects, overview.recordedTokens)
    expect(distribution.map((item) => [item.name, item.tokens])).toEqual([
      ['订单系统', 550_000],
      ['未归属项目', 50_000],
    ])
  })

  it('Token 分布保留无法归属到项目的已记录 Token', () => {
    const distribution = buildOverviewTokenDistribution(
      [
        {
          key: 'ORDER',
          projectCode: 'ORDER',
          name: '订单系统',
          agentCount: 0,
          runs: 1,
          users: 0,
          tokens: 20,
          tokenCoverage: 100,
          technicalCompletionRate: 100,
          runSeries: [1],
        },
      ],
      25,
    )
    expect(distribution.map((item) => [item.name, item.tokens])).toEqual([
      ['订单系统', 20],
      ['未归属项目', 5],
    ])
    expect(distribution.reduce((sum, item) => sum + item.tokens, 0)).toBe(25)
  })
})
