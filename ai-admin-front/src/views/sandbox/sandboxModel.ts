import type {
  SandboxBuildManifest,
  SandboxCheckItem,
  SandboxComponent,
  SandboxComponentKind,
  SandboxEnvironment,
  SandboxHourlyMetric,
  SandboxOverview,
  SandboxPolicy,
  SandboxTask,
  SandboxTaskState,
  SandboxWorker,
} from '@/types/sandbox'

export type SandboxTabKey = 'overview' | 'environments' | 'executors' | 'tasks' | 'policy'

export type SandboxTrendPeriod = '24h' | '7d'

export type SandboxComponentFilterKind = 'all' | SandboxComponentKind

export type SandboxHealthTone = 'success' | 'warning' | 'danger' | 'neutral' | 'purple'

export interface SandboxLanguageOption {
  id: 'python' | 'node' | 'shell'
  label: string
}

export const SANDBOX_LANGUAGES: readonly SandboxLanguageOption[] = [
  { id: 'python', label: 'Python' },
  { id: 'node', label: 'Node.js' },
  { id: 'shell', label: 'Shell' },
]

export const SANDBOX_LANGUAGE_LABELS: Record<string, string> = {
  python: 'Python',
  node: 'Node.js',
  shell: 'Shell',
}

export const SANDBOX_COMPONENT_GROUPS: ReadonlyArray<{
  key: SandboxComponentFilterKind
  label: string
}> = [
  { key: 'all', label: '全部' },
  { key: 'language', label: '语言' },
  { key: 'python', label: 'Python 库' },
  { key: 'node', label: 'Node.js 库' },
  { key: 'system', label: '系统工具' },
]

export const SANDBOX_KIND_LABELS: Record<SandboxComponentKind, string> = {
  language: '语言',
  python: 'Python 库',
  node: 'Node.js 库',
  system: '系统工具',
}

export const SANDBOX_OUTPUT_LIMIT_OPTIONS = [64, 128, 256, 512, 1024, 2048] as const

export const SANDBOX_TASK_STATE_OPTIONS: ReadonlyArray<{
  value: SandboxTaskState
  label: string
}> = [
  { value: 'RUNNING', label: '运行中' },
  { value: 'QUEUED', label: '排队中' },
  { value: 'SUCCESS', label: '成功' },
  { value: 'FAILED', label: '失败' },
  { value: 'TIMEOUT', label: '超时' },
]

export function normalizeComponentId(value: string): string {
  return value.trim().toLowerCase()
}

export function dedupeLowerIds(values: readonly string[]): string[] {
  const seen = new Set<string>()
  const result: string[] = []
  for (const raw of values) {
    if (typeof raw !== 'string') continue
    const normalized = normalizeComponentId(raw)
    if (!normalized || seen.has(normalized)) continue
    seen.add(normalized)
    result.push(normalized)
  }
  return result
}

export function dedupeSkillRefs(values: readonly string[]): string[] {
  const seen = new Set<string>()
  const result: string[] = []
  for (const raw of values) {
    if (typeof raw !== 'string') continue
    const trimmed = raw.trim()
    if (!trimmed || seen.has(trimmed)) continue
    seen.add(trimmed)
    result.push(trimmed)
  }
  return result
}

export function formatTaskStateLabel(state: SandboxTaskState | string): string {
  switch (state) {
    case 'RUNNING':
      return '运行中'
    case 'QUEUED':
      return '排队中'
    case 'SUCCESS':
      return '成功'
    case 'FAILED':
      return '失败'
    case 'TIMEOUT':
      return '超时'
    default:
      return state || '未知'
  }
}

export function taskStateTone(state: SandboxTaskState | string): SandboxHealthTone {
  switch (state) {
    case 'RUNNING':
      return 'purple'
    case 'QUEUED':
      return 'warning'
    case 'SUCCESS':
      return 'success'
    case 'FAILED':
    case 'TIMEOUT':
      return 'danger'
    default:
      return 'neutral'
  }
}

export function formatDurationMs(durationMs?: number | null): string {
  if (typeof durationMs !== 'number' || !Number.isFinite(durationMs) || durationMs < 0) {
    return '不可用'
  }
  return `${(durationMs / 1000).toFixed(1)} s`
}

export function formatEpochTime(epochMs?: number | null, includeDate = false): string {
  if (typeof epochMs !== 'number' || !Number.isFinite(epochMs) || epochMs <= 0) {
    return '不可用'
  }
  const date = new Date(epochMs)
  if (Number.isNaN(date.getTime())) return '不可用'
  const pad = (n: number) => String(n).padStart(2, '0')
  const hhmmss = `${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
  if (!includeDate) return hhmmss
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${hhmmss}`
}

export function formatChangeTime(epochMs?: number | null): string {
  if (typeof epochMs !== 'number' || !Number.isFinite(epochMs) || epochMs <= 0) {
    return '时间未知'
  }
  const date = new Date(epochMs)
  if (Number.isNaN(date.getTime())) return '时间未知'
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

export interface SandboxServiceHealth {
  label: string
  tone: SandboxHealthTone
  hint?: string
}

export function isEphemeralProbeCacheCheck(check: SandboxCheckItem, backend?: string): boolean {
  if (backend !== 'opensandbox' || check.ok) return false
  return check.name.startsWith('环境组件依赖：') && /请先检测/.test(check.message || '')
}

export function isDisabledBackendCheck(check: SandboxCheckItem, backend?: string): boolean {
  return backend === 'disabled' && !check.ok && check.name === 'Skill 沙箱后端'
}

export function summarizeChecks(checks: readonly SandboxCheckItem[], backend?: string) {
  let realFailed = 0
  let cachePending = 0
  for (const check of checks) {
    if (isEphemeralProbeCacheCheck(check, backend)) cachePending++
    else if (!check.ok && !isDisabledBackendCheck(check, backend)) realFailed++
  }
  return { realFailed, cachePending }
}

export function countEnvTasks(tasks: readonly SandboxTask[], envId: string, includeQueued = false): number {
  return tasks.filter(task => task.envId === envId && (task.state === 'RUNNING' || (includeQueued && task.state === 'QUEUED'))).length
}

export function environmentName(environments: readonly SandboxEnvironment[], envId: string): string {
  return environments.find(env => env.id === envId)?.name || envId || '未知环境'
}

export function evaluateSandboxServiceHealth(
  overview: SandboxOverview | null,
  loading: boolean,
  loadError: string,
): SandboxServiceHealth {
  if (loading && !overview) return { label: '加载中', tone: 'neutral' }
  if (loadError && !overview) return { label: '不可用', tone: 'danger' }
  if (!overview) return { label: '待验证', tone: 'neutral' }

  if (overview.backend === 'disabled') return { label: '未启用', tone: 'neutral' }
  const workers = overview.workers ?? []
  const checks = overview.checks ?? []
  if (workers.length === 0) return { label: '待验证', tone: 'warning' }

  const upCount = workers.filter((w) => w.status === 'UP').length
  const downCount = workers.filter((w) => w.status === 'DOWN').length
  const realFailedChecks = checks.filter((c) => !c.ok && !isEphemeralProbeCacheCheck(c, overview.backend))
  const unprobedCacheChecks = checks.filter((c) => isEphemeralProbeCacheCheck(c, overview.backend))

  if (downCount === workers.length) return { label: '服务不可用', tone: 'danger' }
  if (downCount > 0 || realFailedChecks.length > 0) {
    const firstIssue = realFailedChecks[0]?.name || workers.find((w) => w.status === 'DOWN')?.id || ''
    return {
      label: '部分异常',
      tone: 'warning',
      hint: firstIssue ? `存在异常项：${firstIssue}` : undefined,
    }
  }
  if (upCount === 0) return { label: '待验证', tone: 'neutral' }
  if (upCount < workers.length) return { label: '部分待验证', tone: 'warning' }
  return {
    label: '服务正常',
    tone: 'success',
    hint: unprobedCacheChecks.length > 0 ? `${unprobedCacheChecks.length} 个环境镜像将按需自动复检` : undefined,
  }
}

export interface FormattedSandboxImageRef {
  full: string
  baseRef: string
  shortName: string
  shortDigest: string
  compact: string
}

export function formatSandboxImageRef(rawImage?: string | null): FormattedSandboxImageRef {
  const full = String(rawImage ?? '').trim()
  if (!full) {
    return { full: '', baseRef: '', shortName: '', shortDigest: '', compact: '' }
  }
  const atIndex = full.indexOf('@sha256:')
  const baseRef = atIndex > 0 ? full.slice(0, atIndex) : full
  const digestHex = atIndex > 0 ? full.slice(atIndex + '@sha256:'.length) : ''
  const shortDigest = digestHex ? `sha256:${digestHex.slice(0, 10)}…` : ''
  const slashParts = baseRef.split('/')
  const shortName = slashParts.length > 2 ? slashParts.slice(-2).join('/') : baseRef
  const compact = shortDigest ? `${baseRef}@${shortDigest}` : baseRef
  return { full, baseRef, shortName, shortDigest, compact }
}

export interface ParsedSandboxChange {
  actionLabel: string
  tone: SandboxHealthTone
  title: string
  versionTag: string
  metaItems: string[]
  imageRef: FormattedSandboxImageRef | null
}

export function parseSandboxChangeMessage(
  rawMessage?: string | null,
  backend?: string,
): ParsedSandboxChange {
  const raw = String(rawMessage ?? '').trim()
  if (!raw) {
    return {
      actionLabel: '配置变更',
      tone: 'neutral',
      title: '配置变更',
      versionTag: '',
      metaItems: [],
      imageRef: null,
    }
  }

  const envMatch = raw.match(/^(新建|更新|删除)沙箱环境「([^」]+)」（([^）]+)）$/)
  if (envMatch) {
    const verb = envMatch[1]!
    const envName = envMatch[2]!
    const inner = envMatch[3]!
    const parts = inner.split(/[，,]\s*/).map((s) => s.trim()).filter(Boolean)
    let versionTag = ''
    const metaItems: string[] = []
    let imageRef: FormattedSandboxImageRef | null = null
    const baseLabel = backend === 'opensandbox' ? '底座' : '节点'

    for (const part of parts) {
      const idVerMatch = part.match(/^(?:[a-z0-9_-]+\s+)?(v\d+)$/i)
      if (idVerMatch && !versionTag) {
        versionTag = idVerMatch[1]!
        continue
      }
      if (part.startsWith('Worker=')) {
        metaItems.push(`${baseLabel}: ${part.slice('Worker='.length)}`)
        continue
      }
      if (part.startsWith('镜像=')) {
        imageRef = formatSandboxImageRef(part.slice('镜像='.length))
        continue
      }
      if (part.startsWith('最大并发=')) {
        metaItems.push(`并发上限 ${part.slice('最大并发='.length)}`)
        continue
      }
      if (part.startsWith('超时=')) {
        metaItems.push(`超时 ${part.slice('超时='.length)}`)
        continue
      }
      metaItems.push(part)
    }

    return {
      actionLabel: `${verb}环境`,
      tone: verb === '新建' ? 'success' : verb === '删除' ? 'danger' : 'purple',
      title: envName,
      versionTag,
      metaItems,
      imageRef,
    }
  }

  const policyMatch = raw.match(/^更新全局并发策略（(r\d+)）[：:]\s*(.+)$/)
  if (policyMatch) {
    return {
      actionLabel: '分配策略',
      tone: 'purple',
      title: '全局共享与并发配额',
      versionTag: policyMatch[1]!,
      metaItems: policyMatch[2]!.split(/[，,]\s*/).filter(Boolean),
      imageRef: null,
    }
  }

  return {
    actionLabel: '配置变更',
    tone: 'neutral',
    title: raw,
    versionTag: '',
    metaItems: [],
    imageRef: null,
  }
}

export interface SandboxPhysicalSlot {
  key: string
  code: string
  workerId: string
  busy: boolean
  task: SandboxTask | null
  env: SandboxEnvironment | null
  hint: string
}

export interface SandboxWorkerCapacityRow {
  worker: SandboxWorker
  environments: SandboxEnvironment[]
  busy: number
  capacity: number | null
}

export interface SandboxPhysicalPoolSummary {
  capacityKnown: boolean
  unavailableReason: 'down' | 'unverified' | null
  physicalCapacity: number | null
  busyCount: number
  freeCount: number | null
  queuedCount: number
  logicalConcurrencySum: number
  sharedWorkerIds: string[]
  slots: SandboxPhysicalSlot[]
  workerRows: SandboxWorkerCapacityRow[]
}

/**
 * 计算物理沙箱并发池。
 * 严格依据预置 Worker 的物理 maxConcurrency 计算总容量，绝不把共享同一 Worker 的多个环境逻辑 max 相加冒充物理容量。
 */
export function computePhysicalSlotPool(overview: SandboxOverview | null): SandboxPhysicalPoolSummary {
  if (!overview) {
    return {
      capacityKnown: false,
      unavailableReason: 'unverified',
      physicalCapacity: null,
      busyCount: 0,
      freeCount: null,
      queuedCount: 0,
      logicalConcurrencySum: 0,
      sharedWorkerIds: [],
      slots: [],
      workerRows: [],
    }
  }

  const environments = overview.environments ?? []
  const tasks = overview.tasks ?? []
  const runningTasks = tasks.filter((t) => t.state === 'RUNNING')
  const queuedTasks = tasks.filter((t) => t.state === 'QUEUED')

  const workerMap = new Map<string, SandboxWorker>()
  for (const worker of overview.workers ?? []) {
    if (worker?.id && !workerMap.has(worker.id)) {
      workerMap.set(worker.id, worker)
    }
  }
  for (const env of environments) {
    if (env.worker && !workerMap.has(env.worker)) {
      workerMap.set(env.worker, { id: env.worker, status: 'UNKNOWN' })
    }
  }

  const envsByWorker = new Map<string, SandboxEnvironment[]>()
  for (const env of environments) {
    const list = envsByWorker.get(env.worker) ?? []
    list.push(env)
    envsByWorker.set(env.worker, list)
  }

  const sharedWorkerIds: string[] = []
  for (const [workerId, list] of envsByWorker.entries()) {
    if (list.length > 1) sharedWorkerIds.push(workerId)
  }

  const logicalConcurrencySum = environments.reduce(
    (sum, env) => sum + (typeof env.max === 'number' && Number.isFinite(env.max) && env.max > 0 ? env.max : 0),
    0,
  )

  const workers = [...workerMap.values()]
  const rawSlots: Omit<SandboxPhysicalSlot, 'code'>[] = []
  const workerRows: SandboxWorkerCapacityRow[] = []

  let knownPhysicalCapacity = 0
  let hasKnownUpWorker = false
  let totalBusy = 0

  for (const worker of workers) {
    const workerEnvs = envsByWorker.get(worker.id) ?? []
    const primaryEnv = workerEnvs.find((e) => e.id === 'default') ?? workerEnvs[0] ?? null
    const workerRunningTasks = runningTasks.filter((t) =>
      workerEnvs.some((e) => e.id === t.envId),
    )
    const reportedActive =
      typeof worker.activeExecutions === 'number' && Number.isFinite(worker.activeExecutions) && worker.activeExecutions >= 0
        ? worker.activeExecutions
        : 0
    const hasCap =
      worker.status === 'UP'
      && typeof worker.maxConcurrency === 'number'
      && Number.isFinite(worker.maxConcurrency)
      && worker.maxConcurrency > 0

    const cap = hasCap ? Math.floor(worker.maxConcurrency!) : null
    const busy = cap !== null
      ? Math.min(cap, Math.max(workerRunningTasks.length, reportedActive))
      : Math.max(workerRunningTasks.length, reportedActive)

    workerRows.push({
      worker,
      environments: workerEnvs,
      busy,
      capacity: cap,
    })

    if (cap !== null) {
      hasKnownUpWorker = true
      knownPhysicalCapacity += cap
      totalBusy += busy
      const sharedLabel = workerEnvs.length > 1
        ? `共享环境：${workerEnvs.map((e) => e.name).join(' / ')}`
        : primaryEnv
          ? primaryEnv.name
          : '未绑定环境'

      for (let i = 0; i < cap; i += 1) {
        const task = workerRunningTasks[i] ?? null
        const isBusy = i < busy
        const taskEnv = task
          ? environments.find((e) => e.id === task.envId) ?? primaryEnv
          : primaryEnv
        const hint = task
          ? `Worker ${worker.id} · ${taskEnv?.name ?? task.envId} · ${task.name} · ${task.user || '未知用户'}`
          : isBusy
            ? `Worker ${worker.id} · ${sharedLabel} · 运行中`
            : `Worker ${worker.id} · ${sharedLabel} · 空闲`

        rawSlots.push({
          key: `${worker.id}-${i}`,
          workerId: worker.id,
          busy: isBusy,
          task,
          env: taskEnv,
          hint,
        })
      }
    }
  }

  if (!hasKnownUpWorker) {
    const allDown = workers.length > 0 && workers.every((w) => w.status === 'DOWN')
    return {
      capacityKnown: false,
      unavailableReason: allDown ? 'down' : 'unverified',
      physicalCapacity: null,
      busyCount: runningTasks.length,
      freeCount: null,
      queuedCount: queuedTasks.length,
      logicalConcurrencySum,
      sharedWorkerIds,
      slots: [],
      workerRows,
    }
  }

  const sortedSlots = rawSlots
    .sort((a, b) => {
      if (a.busy !== b.busy) return a.busy ? -1 : 1
      if (Boolean(a.task) !== Boolean(b.task)) return a.task ? -1 : 1
      return 0
    })
    .map((slot, index) => ({
      ...slot,
      code: String(index + 1).padStart(2, '0'),
    }))

  return {
    capacityKnown: true,
    unavailableReason: null,
    physicalCapacity: knownPhysicalCapacity,
    busyCount: totalBusy,
    freeCount: Math.max(0, knownPhysicalCapacity - totalBusy),
    queuedCount: queuedTasks.length,
    logicalConcurrencySum,
    sharedWorkerIds,
    slots: sortedSlots,
    workerRows,
  }
}

export interface SandboxTrendBucket {
  index: number
  label: string
  count: number
}

export interface SandboxTrendSummary {
  hasRecordedTasks: boolean
  periodTaskCount: number
  totalText: string
  successRateText: string
  avgDurationText: string
  buckets: SandboxTrendBucket[]
  axisIndices: number[]
  curvePath: string
  areaPath: string
}

function trendPaths(buckets: readonly SandboxTrendBucket[]) {
  const maxCount = Math.max(1, ...buckets.map((b) => b.count))
  const stepX = 400 / Math.max(1, buckets.length - 1)
  let lastY = 0
  const curvePath = buckets
    .map((bucket, idx) => {
      const y = Number((78 - (70 * bucket.count) / maxCount).toFixed(2))
      const x = Number((idx * stepX).toFixed(2))
      const midX = Number(((idx - 0.5) * stepX).toFixed(2))
      const segment = idx > 0 ? ` C${midX} ${lastY} ${midX} ${y} ${x} ${y}` : `M0 ${y}`
      lastY = y
      return segment
    })
    .join('')
  return { curvePath, areaPath: `${curvePath} L400 80 H0 Z` }
}

/**
 * 优先聚合服务端持久化的按小时真实统计桶（hourlyMetrics，不受 50 条最近任务上限限制），
 * 未提供时回退对最近任务列表（overview.tasks）做真实聚合，绝不填充模拟曲线或假统计值。
 */
export function computeTaskTrend(
  tasks: readonly SandboxTask[] | null | undefined,
  period: SandboxTrendPeriod,
  nowMs = Date.now(),
  hourlyMetrics?: readonly SandboxHourlyMetric[] | null,
): SandboxTrendSummary {
  const pad = (n: number) => String(n).padStart(2, '0')
  const validTasks = (tasks ?? []).filter(
    (t) => typeof t.startedAt === 'number' && Number.isFinite(t.startedAt) && t.startedAt > 0,
  )

  const buckets: SandboxTrendBucket[] = []
  let windowStart = 0
  let windowEnd = 0
  let bucketSizeMs = 0

  if (period === '24h') {
    bucketSizeMs = 3_600_000
    const currentHourStart = Math.floor(nowMs / bucketSizeMs) * bucketSizeMs
    windowStart = currentHourStart - 23 * bucketSizeMs
    windowEnd = currentHourStart + bucketSizeMs
    for (let i = 0; i < 24; i += 1) {
      const ts = windowStart + i * bucketSizeMs
      const d = new Date(ts)
      buckets.push({ index: i, label: `${pad(d.getHours())}:00`, count: 0 })
    }
  } else {
    bucketSizeMs = 86_400_000
    const today = new Date(nowMs)
    today.setHours(0, 0, 0, 0)
    const todayStart = today.getTime()
    windowStart = todayStart - 6 * bucketSizeMs
    windowEnd = todayStart + bucketSizeMs
    for (let i = 0; i < 7; i += 1) {
      const ts = windowStart + i * bucketSizeMs
      const d = new Date(ts)
      buckets.push({ index: i, label: `${pad(d.getMonth() + 1)}/${pad(d.getDate())}`, count: 0 })
    }
  }

  const axisIndices = period === '24h' ? [0, 6, 12, 18, 23] : [0, 1, 2, 3, 4, 5, 6]

  const validHourly = Array.isArray(hourlyMetrics)
    ? hourlyMetrics.filter(
        (m) =>
          m
          && typeof m.hourEpochMs === 'number'
          && Number.isFinite(m.hourEpochMs)
          && m.hourEpochMs > 0
          && typeof m.total === 'number'
          && m.total >= 0,
      )
    : []

  if (validHourly.length > 0) {
    let totalCount = 0
    let settledCount = 0
    let successCount = 0
    let totalDurationMs = 0

    for (const metric of validHourly) {
      if (metric.hourEpochMs >= windowStart && metric.hourEpochMs < windowEnd) {
        const idx = Math.min(
          buckets.length - 1,
          Math.max(0, Math.floor((metric.hourEpochMs - windowStart) / bucketSizeMs)),
        )
        const count = Math.max(0, Math.floor(metric.total))
        buckets[idx].count += count
        totalCount += count
        settledCount += Math.max(0, Math.floor(metric.settled ?? 0))
        successCount += Math.max(0, Math.floor(metric.success ?? 0))
        totalDurationMs += Math.max(0, Number(metric.totalDurationMs ?? 0))
      }
    }

    if (totalCount === 0) {
      return {
        hasRecordedTasks: validHourly.some((m) => m.total > 0) || validTasks.length > 0,
        periodTaskCount: 0,
        totalText: '0',
        successRateText: '待验证',
        avgDurationText: '待验证',
        buckets,
        axisIndices,
        curvePath: '',
        areaPath: '',
      }
    }

    let successRateText = '待验证'
    let avgDurationText = '待验证'
    if (settledCount > 0) {
      const boundedSuccess = Math.min(settledCount, successCount)
      successRateText = `${((boundedSuccess / settledCount) * 100).toFixed(1)}%`
      avgDurationText = formatDurationMs(totalDurationMs / settledCount)
    }

    return {
      hasRecordedTasks: true,
      periodTaskCount: totalCount,
      totalText: totalCount.toLocaleString('en-US'),
      successRateText,
      avgDurationText,
      buckets,
      axisIndices,
      ...trendPaths(buckets),
    }
  }

  const periodTasks: SandboxTask[] = []
  for (const task of validTasks) {
    if (task.startedAt >= windowStart && task.startedAt < windowEnd) {
      const idx = Math.min(
        buckets.length - 1,
        Math.max(0, Math.floor((task.startedAt - windowStart) / bucketSizeMs)),
      )
      buckets[idx].count += 1
      periodTasks.push(task)
    }
  }

  if (periodTasks.length === 0) {
    return {
      hasRecordedTasks: validTasks.length > 0,
      periodTaskCount: 0,
      totalText: '0',
      successRateText: '待验证',
      avgDurationText: '待验证',
      buckets,
      axisIndices,
      curvePath: '',
      areaPath: '',
    }
  }

  const settled = periodTasks.filter(
    (t) => t.state === 'SUCCESS' || t.state === 'FAILED' || t.state === 'TIMEOUT',
  )
  let successRateText = '待验证'
  let avgDurationText = '待验证'

  if (settled.length > 0) {
    const successCount = settled.filter((t) => t.state === 'SUCCESS').length
    successRateText = `${((successCount / settled.length) * 100).toFixed(1)}%`
    const timed = settled.filter(
      (t) => typeof t.durationMs === 'number' && Number.isFinite(t.durationMs) && t.durationMs >= 0,
    )
    if (timed.length > 0) {
      const avgMs = timed.reduce((sum, t) => sum + t.durationMs, 0) / timed.length
      avgDurationText = formatDurationMs(avgMs)
    } else {
      avgDurationText = '不可用'
    }
  }

  return {
    hasRecordedTasks: true,
    periodTaskCount: periodTasks.length,
    totalText: periodTasks.length.toLocaleString('en-US'),
    successRateText,
    avgDurationText,
    buckets,
    axisIndices,
    ...trendPaths(buckets),
  }
}

export type SandboxEnvReadinessState = 'ready' | 'missing_deps' | 'worker_down' | 'unverified'

const OCI_IMAGE_URI_PATTERN =
  /^(?=.{1,270}$)(?:[A-Za-z0-9][A-Za-z0-9.-]*:[1-9][0-9]{0,4}\/)?[A-Za-z0-9][A-Za-z0-9._/-]{0,190}(:[A-Za-z0-9._-]{1,64}|@sha256:[0-9a-fA-F]{64})?$/

export function validateOpenSandboxCustomImage(
  rawImage: string | undefined,
  allowedPrefixes: readonly string[] = [],
): string {
  const trimmed = (rawImage ?? '').trim()
  if (!trimmed) return ''
  if (trimmed.includes('://') || trimmed.includes('..') || trimmed.includes('//') || !OCI_IMAGE_URI_PATTERN.test(trimmed)) {
    return '容器镜像 URI 格式不正确（请填写标准仓库镜像标签，如 registry/repo:tag，禁止填写 HTTP URL）'
  }
  if (allowedPrefixes.length > 0 && !allowedPrefixes.some((prefix) => prefix && trimmed.startsWith(prefix))) {
    return `容器镜像须匹配部署允许的前缀白名单：${allowedPrefixes.join('、')}`
  }
  return ''
}

/** Resolve only the inventory measured for this exact template and image. */
export function environmentWorker(
  overview: SandboxOverview | null,
  env: Pick<SandboxEnvironment, 'worker' | 'image'>,
): SandboxWorker | undefined {
  const worker = overview?.workers.find(w => w.id === env.worker)
  if (overview?.backend !== 'opensandbox' || !worker) return worker
  const image = env.image?.trim() || worker.image
  const test = overview.imageInspections?.find(t => t.worker === worker.id && t.image === image && t.expiresAt > Date.now())
  if (test && worker.status === 'UP') {
    return { ...worker, image, imageVerified: true, components: test.components }
  }
  return {
    ...worker, image, imageVerified: false,
    status: worker.status === 'DOWN' ? 'DOWN' : 'UNKNOWN',
    message: worker.status === 'DOWN' ? worker.message : '请先检测当前镜像，确认运行语言和所需组件可用。',
    components: worker.components?.map(c => ({ ...c, available: false, version: '' })),
  }
}

export interface SandboxEnvironmentReadiness {
  state: SandboxEnvReadinessState
  label: string
  tone: SandboxHealthTone
  canEnable: boolean
  reason: string
  missingComponentIds: string[]
  unsupportedLanguages: string[]
  pendingBuildIds: string[]
}

/**
 * 校验环境（或草稿 + 待添加组件）在目标预置 Worker 上的依赖满足情况。
 * 缺失依赖、Worker 离线或未验证时阻止启用发布。
 */
export function evaluateEnvironmentDependencies(params: {
  worker: SandboxWorker | undefined
  lang: readonly string[]
  required: readonly string[]
  pendingPicks?: readonly string[]
  backend?: string
  image?: string
}): SandboxEnvironmentReadiness {
  const { worker } = params
  const allLang = dedupeLowerIds(params.lang)
  const allRequired = dedupeLowerIds([...(params.required ?? []), ...(params.pendingPicks ?? [])])

  if (!worker) {
    return {
      state: 'unverified',
      label: '待验证',
      tone: 'warning',
      canEnable: false,
      reason: '所选预置 Worker 不存在或尚未注册，请先运行自检核对节点状态。',
      missingComponentIds: [],
      unsupportedLanguages: [],
      pendingBuildIds: [],
    }
  }

  if (worker.status === 'DOWN') {
    return {
      state: 'worker_down',
      label: '不可用',
      tone: 'danger',
      canEnable: false,
      reason: worker.message || `Worker「${worker.id}」当前不可用，请恢复节点并运行自检后再发布。`,
      missingComponentIds: [],
      unsupportedLanguages: [],
      pendingBuildIds: [],
    }
  }

  if (worker.status !== 'UP' || !Array.isArray(worker.components)
    || (params.backend === 'opensandbox' && (!worker.imageVerified || (params.image?.trim() && params.image.trim() !== worker.image)))) {
    return {
      state: 'unverified',
      label: '待验证',
      tone: 'neutral',
      canEnable: false,
      reason: worker.message || `Worker「${worker.id}」组件清单待验证，请先运行自检后再发布。`,
      missingComponentIds: [],
      unsupportedLanguages: [],
      pendingBuildIds: [],
    }
  }

  const effectiveComponents = worker.components

  const compMap = new Map<string, SandboxComponent>()
  for (const comp of effectiveComponents) {
    if (comp?.id) compMap.set(normalizeComponentId(comp.id), comp)
  }

  const allowedLower =
    Array.isArray(worker.allowedRuntimes) && worker.allowedRuntimes.length > 0
      ? new Set(worker.allowedRuntimes.map(normalizeComponentId))
      : null

  const unsupportedLanguages: string[] = []
  for (const langId of allLang) {
    const comp = compMap.get(langId)
    const runtimeDisallowed = allowedLower !== null && !allowedLower.has(langId)
    const compUnavailable = comp ? !comp.available : params.backend === 'opensandbox'
    if (runtimeDisallowed || compUnavailable) {
      unsupportedLanguages.push(langId)
    }
  }

  const missingComponentIds: string[] = []
  for (const compId of allRequired) {
    const comp = compMap.get(compId)
    if (!comp || !comp.available) {
      missingComponentIds.push(compId)
    }
  }

  const pendingBuildIds = dedupeLowerIds([...unsupportedLanguages, ...missingComponentIds])
  if (pendingBuildIds.length > 0) {
    return {
      state: 'missing_deps',
      label: '缺依赖',
      tone: 'warning',
      canEnable: false,
      reason: `当前环境缺少 ${pendingBuildIds.join('、')}。请选择满足依赖的运行环境，或由管理员更新后重新检测。`,
      missingComponentIds,
      unsupportedLanguages,
      pendingBuildIds,
    }
  }

  return {
    state: 'ready',
    label: '就绪',
    tone: 'success',
    canEnable: true,
    reason: '',
    missingComponentIds: [],
    unsupportedLanguages: [],
    pendingBuildIds: [],
  }
}

export function evaluatePublishedEnvironmentStatus(
  overview: SandboxOverview | null,
  env: SandboxEnvironment,
): SandboxEnvironmentReadiness {
  const result = evaluateEnvironmentDependencies({
    worker: environmentWorker(overview, env),
    lang: env.lang,
    required: env.required,
    backend: overview?.backend,
    image: env.image,
  })
  if (overview?.backend === 'disabled' && result.state === 'unverified') {
    return {
      ...result,
      label: '未启用',
      tone: 'neutral',
    }
  }
  if (overview?.backend === 'opensandbox' && result.state === 'unverified') {
    const rawWorker = overview.workers?.find((w) => w.id === env.worker)
    if (rawWorker?.status === 'UP') {
      return {
        ...result,
        label: '按需复检',
        tone: 'neutral',
        reason: '控制面已连接；镜像探测缓存（15 分钟）已过期，下次执行任务时自动复验，也可在编辑配置中手动检测镜像。',
      }
    }
  }
  return result
}

/**
 * 生成沙箱镜像构建清单 JSON：
 * { schema: 'reachai.sandbox.v1', components: ['小写id', ...] }
 * 按环境现有组件（语言 + 既有 required）与新增所选组件合并去重。
 */
export function buildSandboxManifest(params: {
  lang?: readonly string[]
  existingRequired?: readonly string[]
  draftRequired?: readonly string[]
  addedPicks?: readonly string[]
}): SandboxBuildManifest {
  return {
    schema: 'reachai.sandbox.v1',
    components: dedupeLowerIds([
      ...(params.lang ?? []),
      ...(params.existingRequired ?? []),
      ...(params.draftRequired ?? []),
      ...(params.addedPicks ?? []),
    ]),
  }
}

export function computeEnvironmentDiff(
  draft: SandboxEnvironment,
  original: SandboxEnvironment | null,
  backend?: string,
): string[] {
  const diffs: string[] = []
  const draftName = draft.name.trim()
  const baseLabel = backend === 'opensandbox' ? '运行底座' : '执行节点'

  if (!original) {
    diffs.push(`名称 · ${draftName}`)
    diffs.push(`${baseLabel} · ${draft.worker}`)
    if ((draft.image ?? '').trim()) {
      diffs.push(`运行镜像 · ${draft.image!.trim()}`)
    }
    diffs.push(`并发上限 · ${draft.max}`)
    diffs.push(`单次超时（秒） · ${draft.timeout}`)
    diffs.push(`输出上限（KB） · ${draft.out}`)
    diffs.push(
      `允许语言 · ${draft.lang.map((l) => SANDBOX_LANGUAGE_LABELS[l] || l).join('、')}`,
    )
    diffs.push(
      `关联专属 Skill · ${draft.skills.length ? draft.skills.join('、') : '未关联（可供 Agent / Workflow 显式指定或按依赖兼容匹配）'}`,
    )
    if (draft.required.length > 0) {
      diffs.push(`最低依赖要求 · ${draft.required.join('、')}`)
    }
    return diffs
  }

  if (draftName !== original.name) {
    diffs.push(`名称 · ${original.name} → ${draftName}`)
  }
  if (draft.worker !== original.worker) {
    diffs.push(`${baseLabel} · ${original.worker} → ${draft.worker}`)
  }
  const origImage = (original.image ?? '').trim()
  const nextImage = (draft.image ?? '').trim()
  if (origImage !== nextImage) {
    diffs.push(`运行镜像 · ${origImage || '跟随底座默认'} → ${nextImage || '跟随底座默认'}`)
  }
  if (draft.max !== original.max) {
    diffs.push(`并发上限 · ${original.max} → ${draft.max}`)
  }
  if (draft.timeout !== original.timeout) {
    diffs.push(`单次超时（秒） · ${original.timeout} → ${draft.timeout}`)
  }
  if (draft.out !== original.out) {
    diffs.push(`输出上限（KB） · ${original.out} → ${draft.out}`)
  }

  const origLang = dedupeLowerIds(original.lang)
  const nextLang = dedupeLowerIds(draft.lang)
  if (origLang.join(',') !== nextLang.join(',')) {
    diffs.push(
      `允许语言 · ${origLang.map((l) => SANDBOX_LANGUAGE_LABELS[l] || l).join('、') || '无'} → ${nextLang.map((l) => SANDBOX_LANGUAGE_LABELS[l] || l).join('、')}`,
    )
  }

  const origSkills = dedupeSkillRefs(original.skills)
  const nextSkills = dedupeSkillRefs(draft.skills)
  if (origSkills.join(',') !== nextSkills.join(',')) {
    diffs.push(
      `关联专属 Skill · ${origSkills.length ? origSkills.join('、') : '未关联'} → ${nextSkills.length ? nextSkills.join('、') : '未关联'}`,
    )
  }

  const origReq = dedupeLowerIds(original.required)
  const nextReq = dedupeLowerIds(draft.required)
  const added = nextReq.filter((id) => !origReq.includes(id))
  const removed = origReq.filter((id) => !nextReq.includes(id))
  if (added.length > 0) {
    diffs.push(`新增依赖要求 · ${added.join('、')}`)
  }
  if (removed.length > 0) {
    diffs.push(`移除依赖要求 · ${removed.join('、')}`)
  }

  return diffs
}

export function isPolicyEqual(a: SandboxPolicy, b: SandboxPolicy): boolean {
  return (
    a.limit === b.limit
    && a.queue === b.queue
    && (a.queue ? a.wait === b.wait : true)
    && a.calls === b.calls
  )
}
