import { describe, expect, it } from 'vitest'
import type { EvolutionHotspot } from '@/api/flowEvolution'
import { buildWorkItems, formatLatencySec, formatCompactTokens, evaluationPath, reviewCategory } from './evolutionModel'

function sampleHotspot(partial: Partial<EvolutionHotspot>): EvolutionHotspot {
  return {
    id: 'hs-1', routeStatus: 'CANDIDATE', directRunCount: 0, directSampleTraceIds: [],
    projectCode: 'yudao-erp',
    agentId: 'agent-1',
    agentName: 'ERP 助手',
    title: '查商品SKU → 查库存余量',
    category: 'REASONING_HOT',
    sourceKind: 'CHAT_MULTI',
    sourceRefs: ['yudao-erp:searchSku', 'yudao-erp:getStock'],
    workflowId: null,
    workflowStatus: null,
    attached: false,
    readOnly: true,
    canDraft: true,
    runCount: 18,
    uniqueUsers: 4,
    avgLatencyMs: 7400,
    avgTokens: 2840,
    nodes: [],
    errorSummary: null,
    sampleTraceIds: ['trace-1'],
    ...partial,
  }
}

describe('evolutionModel', () => {
  it('仅路由状态为 ERROR 时也对热点进行脱敏', () => {
    const item = sampleHotspot({ routeStatus: 'ERROR', errorSummary: 'sensitive text', title: 'sensitive text' })
    const rows = buildWorkItems({
      days: 7, sampleLimit: 100, truncated: false, readOnlyCount: 1, writeCount: 0, boundCount: 0,
      pairedRuns: 0, totalConversations: 18, directRuns: 0, reasoningRuns: 18, failedRuns: 1,
      activeDirectFlowCount: 0, pendingHotspotCount: 0, errorHotspotCount: 1, coverageRate: 0,
      directAvgLatencyMs: null, reasoningAvgLatencyMs: 7400, speedupFactor: null,
      estimatedSavedRounds: null, estimatedSavedTokens: null, dailyTrend: [], projects: [],
      hotspots: [item], sopSuggestions: [],
    }, [])
    expect(rows[0].category).toBe('inspect')
    expect(JSON.stringify(rows[0])).not.toContain('sensitive text')
  })

  it('区分缺失和真实零值，保留实测时间', () => {
    expect(formatLatencySec(0)).toBe('—')
    expect(formatLatencySec(580)).toBe('580ms')
    expect(formatLatencySec(7400)).toBe('7.40s')
    expect(formatCompactTokens(2840)).toBe('2,840')
    expect(formatCompactTokens(24800)).toBe('2.5万')
    expect(formatCompactTokens(null)).toBe('—')
    expect(formatCompactTokens(0)).toBe('0')
  })

  it('禁用、策略限制和历史路径都归入观察，不会生成新草稿', () => {
    for (const routeStatus of ['DISABLED', 'HISTORICAL', 'BOUND', 'DELIVERED', 'POLICY'] as const) {
      expect(reviewCategory(sampleHotspot({ routeStatus }))).toBe('observe')
    }
    expect(reviewCategory(sampleHotspot({ category: 'ERROR_HOT' }))).toBe('inspect')
    expect(reviewCategory(sampleHotspot({ category: 'WRITE_CHAIN' }))).toBe('create')
  })

  it('评测地址固定修订、样本、来源和节点，保留参数中的特殊字符', () => {
    const path = evaluationPath({ workflowId: 'a/b', agentId: 'ag', projectCode: 'prod', days: 7, baseline: 12,
      evidenceId: 'ref/33', revision: '2026-04-06T11:19:23+08:00', nodeId: 'x&y' })
    const url = new URL(path, 'http://localhost/')
    expect(url.pathname).toBe('/runops/evals/workflows/a%2Fb')
    expect(Object.fromEntries(url.searchParams)).toMatchObject({
      evolutionAgent: 'ag', evolutionSystem: 'prod', evolutionRevision: '2026-04-06T11:19:23+08:00', evolutionDays: '7',
      evolutionNode: 'x&y', compareDraftTo: '12', evolutionItem: 'ref/33',
    })
  })
})
