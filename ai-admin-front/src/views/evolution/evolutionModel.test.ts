import { describe, expect, it } from 'vitest'
import type { EvolutionHotspot } from '@/api/flowEvolution'
import {
  buildLatencySplineGeometry,
  formatCompactTokens,
  formatLatencySec,
  gaugeDashOffset,
  matrixCellLevelClass,
  resolveHotspotAction,
} from './evolutionModel'

function sampleHotspot(partial: Partial<EvolutionHotspot>): EvolutionHotspot {
  return {
    id: 'hs-1',
    projectCode: 'yudao-erp',
    agentId: 'agent-1',
    agentName: 'ERP 助手',
    title: '查商品SKU → 查库存余量',
    shortTitle: '查库存余量',
    category: 'REASONING_HOT',
    sourceKind: 'CHAT_MULTI',
    sourceRefs: ['yudao-erp:searchSku', 'yudao-erp:getStock'],
    workflowId: null,
    workflowStatus: null,
    attached: false,
    readOnly: true,
    canAutoCrystallize: true,
    canDraft: true,
    runCount: 18,
    uniqueUsers: 4,
    avgLatencyMs: 7400,
    estimatedDirectLatencyMs: 580,
    avgTokens: 2840,
    heatScore: 94,
    timeBuckets: [0, 2, 4, 6, 8, 10, 9, 8, 7, 10, 9, 10],
    sampleQuestions: ['A102 蓝牙耳机还有多少库存'],
    nodes: [],
    errorSummary: null,
    sampleTraceIds: ['trace-1'],
    ...partial,
  }
}

describe('evolutionModel', () => {
  it('formats latencies, compact tokens, and dual-arc dash offsets', () => {
    expect(formatLatencySec(0)).toBe('—')
    expect(formatLatencySec(580)).toBe('580ms')
    expect(formatLatencySec(7400)).toBe('7.40s')
    expect(formatCompactTokens(2840)).toBe('2,840')
    expect(formatCompactTokens(24800)).toBe('2.5万')
    expect(gaugeDashOffset(0)).toBe(201)
    expect(gaugeDashOffset(100)).toBe(0)
    expect(gaugeDashOffset(50)).toBe(101)
  })

  it('builds smooth spline geometry for empty, single-point, and multi-day series', () => {
    expect(buildLatencySplineGeometry([]).linePath).toBe('')
    const single = buildLatencySplineGeometry([
      { day: '2026-12-08', totalRuns: 10, directRuns: 4, reasoningRuns: 6, failedRuns: 0, avgLatencyMs: 3200 },
    ])
    expect(single.linePath).toContain('M 8')
    expect(single.firstLabel).toBe('12-08')

    const multi = buildLatencySplineGeometry([
      { day: '2026-12-01', totalRuns: 12, directRuns: 2, reasoningRuns: 10, failedRuns: 0, avgLatencyMs: 8100 },
      { day: '2026-12-08', totalRuns: 24, directRuns: 20, reasoningRuns: 4, failedRuns: 0, avgLatencyMs: 1100 },
    ])
    expect(multi.linePath).toContain('C ')
    expect(multi.startLatencyLabel).toBe('8.10s')
    expect(multi.endLatencyLabel).toBe('1.10s')
  })

  it('maps hotspot categories and permissions to safe primary actions', () => {
    const readHot = sampleHotspot({ category: 'REASONING_HOT', canAutoCrystallize: true })
    expect(resolveHotspotAction(readHot, { canPublish: true, canDraft: true })).toEqual({
      label: '结晶为直达流',
      mode: 'enable',
      disabled: false,
    })
    expect(resolveHotspotAction(readHot, { canPublish: false, canDraft: true }).mode).toBe('draft')

    const writeChain = sampleHotspot({ category: 'WRITE_CHAIN', readOnly: false, canAutoCrystallize: false })
    expect(resolveHotspotAction(writeChain, { canPublish: true, canDraft: true })).toEqual({
      label: '生成带审批草稿',
      mode: 'draft',
      disabled: false,
    })

    const errHot = sampleHotspot({ category: 'ERROR_HOT', canAutoCrystallize: false, sampleTraceIds: ['t-err-1'] })
    expect(resolveHotspotAction(errHot, { canPublish: true, canDraft: true })).toEqual({
      label: '查看失败轨迹',
      mode: 'trace',
      disabled: false,
    })

    const cool = sampleHotspot({ category: 'DIRECT_COOL', workflowId: 'wf-9', attached: true })
    expect(resolveHotspotAction(cool, { canPublish: true, canDraft: true })).toEqual({
      label: '在 Studio 查看',
      mode: 'studio',
      disabled: false,
    })
  })

  it('assigns semantic thermal classes for hot and cool matrix cells', () => {
    expect(matrixCellLevelClass(0, false)).toBe('is-empty')
    expect(matrixCellLevelClass(10, false)).toBe('is-hot-peak')
    expect(matrixCellLevelClass(8, true)).toBe('is-cool-high')
  })
})
