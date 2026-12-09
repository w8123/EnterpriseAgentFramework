import type { EvolutionDailyPoint, EvolutionHotspot, EvolutionHotspotCategory } from '@/api/flowEvolution'

export const EVOLUTION_PERIOD_OPTIONS = [
  { value: 7, label: '近 7 天' },
  { value: 30, label: '近 30 天' },
  { value: 90, label: '近 90 天' },
] as const

export function formatLatencySec(ms?: number | null): string {
  const safe = Math.max(0, Number(ms) || 0)
  if (safe === 0) return '—'
  if (safe < 1000) return `${Math.round(safe)}ms`
  return `${(safe / 1000).toFixed(safe >= 10000 ? 1 : 2).replace(/\.00$/, '.0')}s`
}

export function formatCompactTokens(tokens?: number | null): string {
  const safe = Math.max(0, Number(tokens) || 0)
  if (safe >= 10000) return `${(safe / 10000).toFixed(1)}万`
  return safe.toLocaleString('zh-CN')
}

export function gaugeDashOffset(coverageRate: number, arcLength = 201): number {
  const clamped = Math.max(0, Math.min(100, Number(coverageRate) || 0))
  return Math.round(arcLength * (1 - clamped / 100))
}

export interface SplineChartGeometry {
  linePath: string
  areaPath: string
  points: Array<{ x: number; y: number; day: string; avgLatencyMs: number }>
  firstLabel: string
  lastLabel: string
  startLatencyLabel: string
  endLatencyLabel: string
}

export function buildLatencySplineGeometry(
  dailyTrend: EvolutionDailyPoint[],
  width = 320,
  height = 84,
): SplineChartGeometry {
  const valid = dailyTrend.filter((p) => p.totalRuns > 0 || p.avgLatencyMs > 0)
  if (!valid.length) {
    return {
      linePath: '',
      areaPath: '',
      points: [],
      firstLabel: '—',
      lastLabel: '—',
      startLatencyLabel: '—',
      endLatencyLabel: '—',
    }
  }
  const padX = 8
  const padTop = 14
  const padBottom = 8
  const maxLatency = Math.max(1500, ...valid.map((p) => p.avgLatencyMs))
  const spanX = Math.max(1, width - padX * 2)
  const spanY = Math.max(1, height - padTop - padBottom)

  const coords = valid.map((point, index) => {
    const ratioX = valid.length === 1 ? 0.5 : index / (valid.length - 1)
    const ratioY = Math.min(1, Math.max(0, point.avgLatencyMs / maxLatency))
    return {
      x: Number((padX + ratioX * spanX).toFixed(1)),
      y: Number((padTop + (1 - ratioY) * spanY).toFixed(1)),
      day: point.day,
      avgLatencyMs: point.avgLatencyMs,
    }
  })

  if (coords.length === 1) {
    const p = coords[0]
    const linePath = `M ${padX} ${p.y} L ${width - padX} ${p.y}`
    const areaPath = `${linePath} L ${width - padX} ${height} L ${padX} ${height} Z`
    return {
      linePath,
      areaPath,
      points: coords,
      firstLabel: p.day.slice(5),
      lastLabel: p.day.slice(5),
      startLatencyLabel: formatLatencySec(p.avgLatencyMs),
      endLatencyLabel: formatLatencySec(p.avgLatencyMs),
    }
  }

  let linePath = `M ${coords[0].x} ${coords[0].y}`
  for (let i = 1; i < coords.length; i++) {
    const prev = coords[i - 1]
    const curr = coords[i]
    const midX = Number(((prev.x + curr.x) / 2).toFixed(1))
    linePath += ` C ${midX} ${prev.y}, ${midX} ${curr.y}, ${curr.x} ${curr.y}`
  }
  const areaPath = `${linePath} L ${coords[coords.length - 1].x} ${height} L ${coords[0].x} ${height} Z`

  return {
    linePath,
    areaPath,
    points: coords,
    firstLabel: coords[0].day.slice(5),
    lastLabel: coords[coords.length - 1].day.slice(5),
    startLatencyLabel: formatLatencySec(coords[0].avgLatencyMs),
    endLatencyLabel: formatLatencySec(coords[coords.length - 1].avgLatencyMs),
  }
}

export function categoryBadgeMeta(category: EvolutionHotspotCategory): {
  label: string
  tone: 'danger' | 'warning' | 'brand' | 'success'
} {
  switch (category) {
    case 'REASONING_HOT':
      return { label: '高频慢推理', tone: 'danger' }
    case 'WRITE_CHAIN':
      return { label: '含写操作审批', tone: 'warning' }
    case 'ERROR_HOT':
      return { label: '报错热点', tone: 'warning' }
    case 'DIRECT_COOL':
      return { label: '已固化直达', tone: 'success' }
  }
}

export function matrixCellLevelClass(value: number, isCool: boolean): string {
  if (value <= 0) return 'is-empty'
  if (isCool) {
    if (value >= 7) return 'is-cool-high'
    if (value >= 4) return 'is-cool-mid'
    return 'is-cool-low'
  }
  if (value >= 9) return 'is-hot-peak'
  if (value >= 7) return 'is-hot-high'
  if (value >= 4) return 'is-hot-mid'
  return 'is-hot-low'
}

export function resolveHotspotAction(
  hotspot: EvolutionHotspot,
  options: { canPublish: boolean; canDraft: boolean },
): {
  label: string
  mode: 'enable' | 'draft' | 'studio' | 'trace' | 'done'
  disabled: boolean
} {
  if (hotspot.category === 'DIRECT_COOL') {
    if (hotspot.workflowId) {
      return { label: '在 Studio 查看', mode: 'studio', disabled: false }
    }
    return { label: '已直达生效', mode: 'done', disabled: true }
  }
  if (hotspot.category === 'ERROR_HOT') {
    return {
      label: hotspot.sampleTraceIds.length ? '查看失败轨迹' : '暂无轨迹',
      mode: 'trace',
      disabled: hotspot.sampleTraceIds.length === 0,
    }
  }
  if (hotspot.category === 'WRITE_CHAIN') {
    if (hotspot.workflowId) {
      return { label: '在 Studio 审阅草稿', mode: 'studio', disabled: false }
    }
    return {
      label: '生成带审批草稿',
      mode: 'draft',
      disabled: !options.canDraft || !hotspot.canDraft || hotspot.sourceRefs.length === 0,
    }
  }
  if (hotspot.canAutoCrystallize && options.canPublish) {
    return { label: '结晶为直达流', mode: 'enable', disabled: false }
  }
  if (hotspot.workflowId) {
    return { label: '查看流程草稿', mode: 'studio', disabled: false }
  }
  return {
    label: '生成流程草稿',
    mode: 'draft',
    disabled: !options.canDraft || !hotspot.canDraft || hotspot.sourceRefs.length === 0,
  }
}
