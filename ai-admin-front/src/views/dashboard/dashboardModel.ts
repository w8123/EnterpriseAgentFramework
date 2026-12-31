import type { ScanProject } from '@/types/scanProject'
import type { RunOpsOverview } from '@/types/runops'
import type { Agent } from '@/types/workflow'
import type {
  DashboardAgentRankingItem,
  DashboardIdentitySummary,
  DashboardProjectSummaryItem,
  DashboardRangeDays,
  DashboardRunOutcomeSummary,
  DashboardTokenDistributionItem,
  DashboardTokenSummary,
  DashboardTrendBucket,
} from '@/types/operationsDashboard'

const TOKEN_COLORS = ['#2f91ff', '#8b6cff', '#22c4e8', '#4fcb7a', '#ff8b37', '#f5bd34']

function finiteNonNegative(value: unknown) {
  return typeof value === 'number' && Number.isFinite(value) && value >= 0 ? value : 0
}

function isNonNegativeNumber(value: unknown): value is number {
  return typeof value === 'number' && Number.isFinite(value) && value >= 0
}

function trimmed(value: string | null | undefined) {
  const result = value?.trim()
  return result || undefined
}

function percentage(part: number, total: number) {
  return total > 0 ? Math.round((part / total) * 1000) / 10 : null
}

export function createEmptyRunOpsOverview(days: DashboardRangeDays = 1): RunOpsOverview {
  return {
    days,
    totalRuns: 0,
    agentRuns: 0,
    workflowRuns: 0,
    otherRuns: 0,
    completedRuns: 0,
    failedRuns: 0,
    timedOutRuns: 0,
    cancelledRuns: 0,
    runningRuns: 0,
    windowSuspendedRuns: 0,
    activeSuspendedRuns: 0,
    guardDeniedCount: 0,
    distinctUsers: 0,
    identifiedRuns: 0,
    recordedTokens: 0,
    recordedTokenRuns: 0,
    trendBuckets: [],
    topAgents: [],
    projects: [],
  }
}

export function requireRunOpsOverview(value: unknown): RunOpsOverview {
  if (!value || typeof value !== 'object' || Array.isArray(value)) {
    throw new Error('运行概览统计响应无效')
  }
  const candidate = value as Partial<RunOpsOverview>
  const numericFields = [
    candidate.totalRuns,
    candidate.agentRuns,
    candidate.workflowRuns,
    candidate.otherRuns,
    candidate.completedRuns,
    candidate.failedRuns,
    candidate.timedOutRuns,
    candidate.cancelledRuns,
    candidate.runningRuns,
    candidate.windowSuspendedRuns,
    candidate.activeSuspendedRuns,
    candidate.guardDeniedCount,
    candidate.distinctUsers,
    candidate.identifiedRuns,
    candidate.recordedTokens,
    candidate.recordedTokenRuns,
  ]
  if (numericFields.some((item) => !isNonNegativeNumber(item))) {
    throw new Error('运行概览统计数值字段无效')
  }
  if (!Array.isArray(candidate.trendBuckets) || !Array.isArray(candidate.topAgents) || !Array.isArray(candidate.projects)) {
    throw new Error('运行概览统计集合字段无效')
  }
  return candidate as RunOpsOverview
}

export function summarizeOverviewOutcomes(overview: RunOpsOverview): DashboardRunOutcomeSummary {
  const completed = finiteNonNegative(overview.completedRuns)
  const failed = finiteNonNegative(overview.failedRuns)
  const timedOut = finiteNonNegative(overview.timedOutRuns)
  const cancelled = finiteNonNegative(overview.cancelledRuns)
  const running = finiteNonNegative(overview.runningRuns)
  const suspended = finiteNonNegative(overview.windowSuspendedRuns)
  const terminal = completed + failed + timedOut + cancelled
  return {
    completed,
    failed,
    timedOut,
    cancelled,
    running,
    suspended,
    terminal,
    technicalCompletionRate: percentage(completed, terminal),
  }
}

export function summarizeOverviewIdentities(overview: RunOpsOverview): DashboardIdentitySummary {
  const totalRuns = finiteNonNegative(overview.totalRuns)
  const identifiedRuns = finiteNonNegative(overview.identifiedRuns)
  return {
    distinctUsers: finiteNonNegative(overview.distinctUsers),
    identifiedRuns,
    totalRuns,
    coverage: percentage(identifiedRuns, totalRuns),
  }
}

export function summarizeOverviewTokens(overview: RunOpsOverview): DashboardTokenSummary {
  const totalRuns = finiteNonNegative(overview.totalRuns)
  const recordedRuns = finiteNonNegative(overview.recordedTokenRuns)
  return {
    total: finiteNonNegative(overview.recordedTokens),
    recordedRuns,
    totalRuns,
    coverage: percentage(recordedRuns, totalRuns),
  }
}

export function formatRunBreakdownDetail(rangeLabel: string, overview: RunOpsOverview): string {
  const total = finiteNonNegative(overview.totalRuns)
  if (total === 0) {
    return `${rangeLabel}全量统计（含调试与评测）`
  }
  const parts: string[] = []
  const agentRuns = finiteNonNegative(overview.agentRuns)
  const workflowRuns = finiteNonNegative(overview.workflowRuns)
  const otherRuns = finiteNonNegative(overview.otherRuns)
  if (agentRuns > 0) parts.push(`Agent ${formatCompactNumber(agentRuns)}`)
  if (workflowRuns > 0) parts.push(`Workflow ${formatCompactNumber(workflowRuns)}`)
  if (otherRuns > 0) parts.push(`试调与其他 ${formatCompactNumber(otherRuns)}`)
  return parts.length
    ? `${rangeLabel}全量统计 · ${parts.join(' / ')}`
    : `${rangeLabel}全量统计`
}

export function buildOverviewTrendBuckets(
  overview: RunOpsOverview,
  days: DashboardRangeDays,
  now = new Date(),
): DashboardTrendBucket[] {
  if (!overview.trendBuckets.length) {
    return emptyTrendBuckets(days, now)
  }
  return overview.trendBuckets.map((bucket) => {
    const completed = finiteNonNegative(bucket.completed)
    const terminal = finiteNonNegative(bucket.terminal)
    return {
      key: bucket.key,
      label: bucket.label,
      runs: finiteNonNegative(bucket.runs),
      tokens: finiteNonNegative(bucket.tokens),
      users: finiteNonNegative(bucket.users),
      completed,
      terminal,
      technicalCompletionRate: percentage(completed, terminal),
    }
  })
}

export function buildOverviewAgentRanking(
  overview: RunOpsOverview,
  agents: Agent[],
  projects: ScanProject[],
  limit = 10,
): DashboardAgentRankingItem[] {
  const projectNames = new Map(
    projects
      .map((project) => [trimmed(project.projectCode), project.name] as const)
      .filter((entry): entry is readonly [string, string] => Boolean(entry[0])),
  )
  return overview.topAgents
    .map((item) => {
      const agent = agents.find(
        (candidate) =>
          (item.agentId && candidate.id === item.agentId)
          || (item.agentKeySlug && candidate.keySlug === item.agentKeySlug)
          || candidate.id === item.key
          || candidate.keySlug === item.key,
      )
      const runs = finiteNonNegative(item.runs)
      const completed = finiteNonNegative(item.completed)
      const terminal = finiteNonNegative(item.terminal)
      const projectCode = trimmed(item.projectCode) || trimmed(agent?.projectCode)
      return {
        key: item.key,
        agentId: trimmed(item.agentId) || agent?.id,
        name: trimmed(item.agentName) || agent?.name || trimmed(item.agentKeySlug) || '未命名 Agent',
        projectCode,
        projectName: (projectCode && projectNames.get(projectCode)) || projectCode || '未归属项目',
        enabled: typeof agent?.enabled === 'boolean' ? agent.enabled : null,
        runs,
        completed,
        terminal,
        technicalCompletionRate: percentage(completed, terminal),
      }
    })
    .sort((a, b) => b.runs - a.runs || b.completed - a.completed || a.name.localeCompare(b.name, 'zh-CN'))
    .slice(0, Math.max(0, limit))
}

export function buildOverviewProjectSummaries(
  projects: ScanProject[],
  agents: Agent[],
  overview: RunOpsOverview,
  days: DashboardRangeDays,
  limit = 6,
): DashboardProjectSummaryItem[] {
  const bucketCount = overview.trendBuckets.length || (days === 1 ? 24 : days)
  const zeroSeries = () => Array.from({ length: bucketCount }, () => 0)
  const knownProjects = new Map<string, ScanProject>()
  projects.forEach((project) => {
    const key = trimmed(project.projectCode) || `project-id:${project.id}`
    knownProjects.set(key, project)
  })
  const statsByProject = new Map(
    overview.projects
      .filter((item) => Boolean(trimmed(item.projectCode)))
      .map((item) => [trimmed(item.projectCode)!, item] as const),
  )
  statsByProject.forEach((_, code) => {
    if (!knownProjects.has(code)) {
      knownProjects.set(code, {
        id: 0,
        name: code,
        projectCode: code,
        baseUrl: '',
        contextPath: '',
        apiCount: 0,
        status: 'created',
      })
    }
  })

  return [...knownProjects.entries()]
    .map(([key, project]) => {
      const projectCode = trimmed(project.projectCode)
      const stat = projectCode ? statsByProject.get(projectCode) : undefined
      const runs = finiteNonNegative(stat?.runs)
      const recordedTokenRuns = finiteNonNegative(stat?.recordedTokenRuns)
      const completed = finiteNonNegative(stat?.completed)
      const terminal = finiteNonNegative(stat?.terminal)
      const runSeries = Array.isArray(stat?.runSeries) && stat.runSeries.length
        ? stat.runSeries.map((val) => finiteNonNegative(val))
        : zeroSeries()
      return {
        key,
        projectId: project.id > 0 ? project.id : undefined,
        projectCode,
        name: project.name,
        agentCount: agents.filter((agent) => projectCode && trimmed(agent.projectCode) === projectCode).length,
        runs,
        users: finiteNonNegative(stat?.users),
        tokens: finiteNonNegative(stat?.tokens),
        tokenCoverage: percentage(recordedTokenRuns, runs),
        technicalCompletionRate: percentage(completed, terminal),
        runSeries,
      }
    })
    .sort((a, b) => b.runs - a.runs || b.agentCount - a.agentCount || a.name.localeCompare(b.name, 'zh-CN'))
    .slice(0, Math.max(0, limit))
}

export function buildOverviewTokenDistribution(
  projects: DashboardProjectSummaryItem[],
  recordedTotalTokens: number,
): DashboardTokenDistributionItem[] {
  const withTokens = projects.filter((project) => project.tokens > 0)
  const attributedTotal = withTokens.reduce((sum, project) => sum + project.tokens, 0)
  const recordedTotal = Math.max(attributedTotal, finiteNonNegative(recordedTotalTokens))
  const unassigned = Math.max(0, recordedTotal - attributedTotal)
  const total = attributedTotal + unassigned
  const items: DashboardTokenDistributionItem[] = withTokens.map((project, index) => ({
    key: project.key,
    name: project.name,
    projectCode: project.projectCode,
    tokens: project.tokens,
    ratio: percentage(project.tokens, total) ?? 0,
    color: TOKEN_COLORS[index % TOKEN_COLORS.length],
  }))
  if (unassigned > 0) {
    items.push({
      key: 'unassigned',
      name: '未归属项目',
      tokens: unassigned,
      ratio: percentage(unassigned, total) ?? 0,
      color: '#71869a',
    })
  }
  return items
}

function startOfBucket(now: Date, days: DashboardRangeDays) {
  const start = new Date(now)
  if (days === 1) {
    start.setMinutes(0, 0, 0)
    start.setHours(start.getHours() - 23)
  } else {
    start.setHours(0, 0, 0, 0)
    start.setDate(start.getDate() - (days - 1))
  }
  return start
}

function emptyTrendBuckets(days: DashboardRangeDays, now: Date): DashboardTrendBucket[] {
  const bucketCount = days === 1 ? 24 : days
  const bucketMs = days === 1 ? 60 * 60 * 1000 : 24 * 60 * 60 * 1000
  const start = startOfBucket(now, days)
  return Array.from({ length: bucketCount }, (_, index) => {
    const date = new Date(start.getTime() + index * bucketMs)
    return {
      key: date.toISOString(),
      label:
        days === 1
          ? `${String(date.getHours()).padStart(2, '0')}:00`
          : `${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`,
      runs: 0,
      tokens: 0,
      users: 0,
      completed: 0,
      terminal: 0,
      technicalCompletionRate: null,
    }
  })
}

export function formatCompactNumber(value: number) {
  if (!Number.isFinite(value)) return '—'
  if (Math.abs(value) >= 1_000_000) {
    return `${(value / 1_000_000).toFixed(value >= 10_000_000 ? 1 : 2).replace(/\.0$/, '')}M`
  }
  if (Math.abs(value) >= 1_000) {
    return `${(value / 1_000).toFixed(value >= 100_000 ? 0 : 1).replace(/\.0$/, '')}K`
  }
  return new Intl.NumberFormat('zh-CN').format(value)
}
