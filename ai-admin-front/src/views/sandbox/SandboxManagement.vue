<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  ArrowRight,
  Box,
  CircleCheck,
  CircleCheckFilled,
  Clock,
  CopyDocument,
  Document,
  Monitor,
  Plus,
  Refresh,
  Search,
  VideoCamera,
} from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import WorkbenchPage from '@/components/common/WorkbenchPage.vue'
import {
  LiquidGlassButton,
  LiquidGlassCard,
  LiquidGlassEmptyState,
  LiquidGlassInput,
  LiquidGlassNotice,
  LiquidGlassSelect,
  LiquidGlassTabs,
} from '@/components/common/liquid-glass'
import { isCanceledRequestError } from '@/api/request'
import {
  deleteSandboxEnvironment,
  getSandboxOverview,
  runSandboxCheck,
  saveSandboxEnvironment,
  updateSandboxPolicy,
} from '@/api/sandbox'
import { listAgentSkills } from '@/api/skill'
import { parseSkillSandboxContract } from '@/utils/sandboxConsumer'
import type {
  SandboxEnvironment,
  SandboxOverview,
  SandboxPolicy,
  SandboxTask,
  SandboxWorker,
} from '@/types/sandbox'
import SandboxDrawerHost, {
  type SandboxDrawerPanel,
  type SandboxPresetSkillOption,
} from './components/SandboxDrawerHost.vue'
import SandboxExecutors from './components/SandboxExecutors.vue'
import SandboxPoolCard from './components/SandboxPoolCard.vue'
import SandboxTrendCard from './components/SandboxTrendCard.vue'
import {
  computePhysicalSlotPool,
  computeTaskTrend,
  dedupeLowerIds,
  environmentWorker,
  evaluatePublishedEnvironmentStatus,
  evaluateSandboxServiceHealth,
  formatChangeTime,
  formatDurationMs,
  formatEpochTime,
  formatSandboxImageRef,
  formatTaskStateLabel,
  countEnvTasks,
  environmentName,
  summarizeChecks,
  isPolicyEqual,
  normalizeComponentId,
  parseSandboxChangeMessage,
  SANDBOX_LANGUAGE_LABELS,
  SANDBOX_TASK_STATE_OPTIONS,
  taskStateTone,
  type SandboxEnvironmentReadiness,
  type SandboxTabKey,
  type SandboxTrendPeriod,
} from './sandboxModel'

const activeTab = ref<SandboxTabKey>('overview')
const trendPeriod = ref<SandboxTrendPeriod>('24h')

const loading = ref(true)
const loadError = ref('')
const overview = ref<SandboxOverview | null>(null)

const checking = ref(false)
const checkError = ref('')
const lastCheckedAt = ref('')

const submitting = ref(false)
const submitError = ref('')

const policySaving = ref(false)
const policyError = ref('')
const policyDraft = ref<SandboxPolicy>({
  limit: 2,
  queue: true,
  wait: 60,
  calls: 6,
})
const policyBaseRevision = ref(0)

const deleteTargetEnv = ref<SandboxEnvironment | null>(null)
const deletingEnv = ref(false)
const deleteEnvError = ref('')

const drawerPanel = ref<SandboxDrawerPanel>('')
const selectedEnvId = ref('')
const editingEnvId = ref<string | null>(null)
const selectedTask = ref<SandboxTask | null>(null)

const envKeyword = ref('')
const taskKeyword = ref('')
const route = useRoute()
watch(() => route?.query, query => {
  if (query?.tab !== 'tasks') return
  activeTab.value = 'tasks'
  taskKeyword.value = typeof query.keyword === 'string' ? query.keyword.slice(0, 256) : ''
}, { immediate: true })
const taskFilterEnv = ref('')
const taskFilterState = ref('')

const presetSkills = ref<SandboxPresetSkillOption[]>([])

let loadSeq = 0
let loadAbortController: AbortController | null = null

function extractErrorMessage(error: unknown, fallback: string): string {
  const err = error as {
    response?: { data?: { message?: unknown } }
    message?: unknown
  }
  const serverMsg = err?.response?.data?.message
  if (typeof serverMsg === 'string' && serverMsg.trim()) return serverMsg.trim()
  if (typeof err?.message === 'string' && err.message.trim()) return err.message.trim()
  return fallback
}

let refreshTimer: ReturnType<typeof setInterval> | undefined
const envBaseRevision = ref(0)

const isPolicyDirty = computed(() => (
  overview.value ? !isPolicyEqual(policyDraft.value, overview.value.policy) : false
))

function syncPolicyDraftFromOverview(next: SandboxOverview | null, force = false) {
  if (!next) return
  if (!force && isPolicyDirty.value && policyBaseRevision.value > 0) {
    policyBaseRevision.value = next.revision
    policyError.value = ''
    return
  }
  policyDraft.value = { ...next.policy }
  policyBaseRevision.value = next.revision
  policyError.value = ''
}

function applyOverview(next: SandboxOverview, forcePolicy = false) {
  // 先对照更新前的概览判断本地策略是否已编辑。
  syncPolicyDraftFromOverview(next, forcePolicy)
  overview.value = next
}

function resetPolicyDraft() {
  syncPolicyDraftFromOverview(overview.value, true)
}

function stopOverviewLoad() {
  loadSeq += 1
  loadAbortController?.abort()
  loading.value = false
}

async function loadOverview() {
  if (checking.value || submitting.value || policySaving.value || deletingEnv.value) return
  loadAbortController?.abort()
  const controller = new AbortController()
  loadAbortController = controller
  const currentSeq = ++loadSeq
  loading.value = true
  loadError.value = ''

  try {
    const res = await getSandboxOverview(controller.signal)
    if (currentSeq !== loadSeq) return
    applyOverview(res.data)
    envBaseRevision.value = res.data.revision
    submitError.value = ''
  } catch (error) {
    if (isCanceledRequestError(error) || currentSeq !== loadSeq) return
    loadError.value = extractErrorMessage(error, '沙箱总览加载失败，请稍后重试')
  } finally {
    if (currentSeq === loadSeq) {
      loading.value = false
    }
  }
}

async function loadPresetSkills() {
  try {
    const res = await listAgentSkills()
    const items = Array.isArray(res?.data) ? res.data : []
    const options: SandboxPresetSkillOption[] = []
    const seen = new Set<string>()
    for (const sk of items) {
      if (!sk?.publisher || !sk?.name) continue
      const refId = `${sk.publisher}/${sk.name}`
      if (seen.has(refId)) continue
      seen.add(refId)
      const displayName = sk.displayName?.trim() || sk.name
      const label = displayName !== sk.name ? `${refId}（${displayName}）` : refId
      const hasExplicitScripts = typeof sk.hasScripts === 'boolean' ? sk.hasScripts : undefined
      const parsedContract = sk.packageManifest
        ? parseSkillSandboxContract({
            hasScripts: Boolean(sk.hasScripts),
            packageManifest: sk.packageManifest,
          })
        : null
      options.push({
        value: refId,
        label,
        displayName,
        description: sk.description?.trim() || undefined,
        publisher: sk.publisher,
        visibility: sk.visibility,
        hasScripts: hasExplicitScripts,
        requiredRuntimes: parsedContract?.inferredRuntimes ?? [],
        requiredComponents: parsedContract?.required ?? [],
      })
    }
    presetSkills.value = options
  } catch {
    // Skill 目录不可达时不阻断沙箱总览，已关联 Skill 仍从环境快照回填
  }
}

onMounted(() => {
  void loadOverview()
  void loadPresetSkills()
  refreshTimer = setInterval(() => {
    if (
      !document.hidden
      && !drawerPanel.value
      && !deleteTargetEnv.value
      && !isPolicyDirty.value
      && !loading.value
      && overview.value
    ) {
      void loadOverview()
    }
  }, 15_000)
})

onBeforeUnmount(() => {
  clearInterval(refreshTimer)
  stopOverviewLoad()
})

const serviceHealth = computed(() => (
  evaluateSandboxServiceHealth(overview.value, loading.value, loadError.value)
))

const isOpenSandboxMode = computed(() => overview.value?.backend === 'opensandbox')
const baseConceptLabel = computed(() => (isOpenSandboxMode.value ? '运行底座' : '执行节点'))

const checkCounts = computed(() => summarizeChecks(overview.value?.checks ?? [], overview.value?.backend))

const checkHeaderHint = computed(() => {
  const list = overview.value?.checks ?? []
  const backend = overview.value?.backend
  const { realFailed, cachePending } = checkCounts.value
  if (backend === 'disabled' && realFailed === 0) return '沙箱未启用'
  if (lastCheckedAt.value && realFailed === 0) return `上次自检 ${lastCheckedAt.value}`
  if (list.length > 0) {
    if (realFailed > 0) return `自检 ${realFailed} 项异常`
    if (cachePending > 0) return `控制面正常 · 镜像按需复检`
    return `自检 ${list.length}/${list.length} 通过`
  }
  return '自检待验证'
})

const checkSummaryTone = computed<'success' | 'warning' | 'neutral'>(() => {
  const list = overview.value?.checks ?? []
  const backend = overview.value?.backend
  if (list.length === 0) return 'neutral'
  const { realFailed } = checkCounts.value
  if (realFailed > 0) return 'warning'
  if (backend === 'disabled') return 'neutral'
  return 'success'
})

const environments = computed(() => overview.value?.environments ?? [])
const workers = computed(() => overview.value?.workers ?? [])
const tasks = computed(() => overview.value?.tasks ?? [])
const changes = computed(() => overview.value?.changes ?? [])

const skillDisplayMap = computed(() => {
  const map = new Map<string, string>()
  for (const sk of presetSkills.value) {
    map.set(sk.value, sk.displayName || sk.value)
  }
  return map
})

const workerMap = computed(() => {
  const map = new Map<string, SandboxWorker>()
  for (const w of workers.value) {
    if (w?.id) map.set(w.id, w)
  }
  return map
})

const physicalPool = computed(() => computePhysicalSlotPool(overview.value))

const trendSummary = computed(() => (
  computeTaskTrend(tasks.value, trendPeriod.value, Date.now(), overview.value?.hourlyMetrics)
))

const liveTasks = computed(() => (
  tasks.value.filter((t) => t.state === 'RUNNING' || t.state === 'QUEUED')
))

function envReadiness(env: SandboxEnvironment): SandboxEnvironmentReadiness {
  return evaluatePublishedEnvironmentStatus(overview.value, env)
}

function envRunningCount(envId: string): number {
  return countEnvTasks(tasks.value, envId)
}

function envActiveOrQueuedCount(envId: string): number {
  return countEnvTasks(tasks.value, envId, true)
}

function envDisplayChips(env: SandboxEnvironment): Array<{ id: string; label: string; pending: boolean }> {
  const worker = environmentWorker(overview.value, env)
  const hasCatalog = worker?.status === 'UP' && Array.isArray(worker.components)
  const compMap = new Map(
    (worker?.components ?? []).map((c) => [normalizeComponentId(c.id), c]),
  )
  const sourceIds = dedupeLowerIds([
    ...env.required, ...env.lang,
    ...(hasCatalog ? (worker?.components ?? []).filter((c) => c.available).map((c) => c.id) : []),
  ])
  return sourceIds.map((id) => {
    const found = compMap.get(id)
    const pending = hasCatalog ? !found?.available && (env.required.includes(id) || (found !== undefined && !found.available)) : false
    return {
      id,
      label: found?.name || SANDBOX_LANGUAGE_LABELS[id] || id,
      pending,
    }
  })
}

function envTileStyle(env: SandboxEnvironment, index: number) {
  if (env.id === 'default') return { tone: 'blue', icon: Monitor }
  const text = `${env.id} ${env.name} ${env.required.join(' ')}`.toLowerCase()
  if (/ffmpeg|video|media|ocr|tesseract|音视频|多媒体/.test(text)) {
    return { tone: 'teal', icon: VideoCamera }
  }
  if (/doc|excel|office|openpyxl|pandas|财务|报表|办公/.test(text)) {
    return { tone: 'violet', icon: Document }
  }
  const tones = [
    { tone: 'violet', icon: Document },
    { tone: 'blue', icon: Monitor },
    { tone: 'teal', icon: VideoCamera },
  ]
  return tones[index % tones.length]
}

function envEffectiveImage(env: SandboxEnvironment): string {
  return (env.image ?? '').trim() || (workerMap.value.get(env.worker)?.image ?? '').trim()
}

function envFormattedImage(env: SandboxEnvironment) {
  return formatSandboxImageRef(envEffectiveImage(env))
}

async function copyImageUri(uri: string) {
  const clean = uri.trim()
  if (!clean) return
  try {
    await navigator.clipboard.writeText(clean)
    ElMessage.success('已复制完整镜像地址')
  } catch {
    ElMessage.info(clean)
  }
}

function envUsageHint(env: SandboxEnvironment): string {
  if (env.id === 'default') return '承接未指定专属环境的任务'
  if (env.skills.length > 0) {
    if (env.skills.length === 1) {
      const refId = env.skills[0]!
      const name = skillDisplayMap.value.get(refId)
      return `专属 Skill：${name && name !== refId ? `${name} (${refId})` : refId}`
    }
    return `已关联 ${env.skills.length} 个专属 Skill`
  }
  return '未关联专属 Skill（支持显式指定或按依赖匹配）'
}

function resolveEnvName(envId: string): string {
  return environmentName(environments.value, envId)
}

const parsedChanges = computed(() => (
  changes.value.map((change) => ({
    raw: change,
    parsed: parseSandboxChangeMessage(change.message, overview.value?.backend),
  }))
))

const filteredEnvironments = computed(() => {
  const kw = envKeyword.value.trim().toLowerCase()
  if (!kw) return environments.value
  return environments.value.filter((env) => {
    const haystack = [
      env.id,
      env.name,
      env.worker,
      envEffectiveImage(env),
      ...env.lang,
      ...envDisplayChips(env).map((chip) => chip.label),
      ...env.required,
      ...env.skills,
      ...env.skills.map((s) => skillDisplayMap.value.get(s) ?? ''),
    ]
      .join(' ')
      .toLowerCase()
    return haystack.includes(kw)
  })
})

const taskEnvFilterOptions = computed(() => {
  const map = new Map<string, string>()
  for (const env of environments.value) {
    map.set(env.id, env.name)
  }
  for (const task of tasks.value) {
    if (task.envId && !map.has(task.envId)) {
      map.set(task.envId, task.envId)
    }
  }
  return [...map.entries()].map(([id, name]) => ({ id, name }))
})

const filteredTasks = computed(() => {
  const kw = taskKeyword.value.trim().toLowerCase()
  return tasks.value.filter((task) => {
    if (taskFilterEnv.value && task.envId !== taskFilterEnv.value) return false
    if (taskFilterState.value && task.state !== taskFilterState.value) return false
    if (!kw) return true
    const haystack = [
      task.id,
      task.name,
      task.user,
      task.source,
      task.file,
      task.errorCode ?? '',
      resolveEnvName(task.envId),
    ]
      .join(' ')
      .toLowerCase()
    return haystack.includes(kw)
  })
})

function switchTab(tab: SandboxTabKey) {
  activeTab.value = tab
}

function openInspectEnv(env: SandboxEnvironment) {
  submitError.value = ''
  selectedEnvId.value = env.id
  drawerPanel.value = 'env'
}

function openEditEnv(envId: string | null) {
  if (!overview.value || checking.value || submitting.value) return
  stopOverviewLoad()
  envBaseRevision.value = overview.value.revision
  submitError.value = ''
  editingEnvId.value = envId
  if (envId) selectedEnvId.value = envId
  drawerPanel.value = 'envEdit'
}

function promptDeleteEnv(env: SandboxEnvironment) {
  if (!overview.value || env.id === 'default' || deletingEnv.value) return
  deleteEnvError.value = ''
  deleteTargetEnv.value = env
}

async function confirmDeleteEnv() {
  const target = deleteTargetEnv.value
  if (!overview.value || !target || target.id === 'default' || deletingEnv.value) return
  deletingEnv.value = true
  deleteEnvError.value = ''
  stopOverviewLoad()

  try {
    const res = await deleteSandboxEnvironment(target.id, overview.value.revision)
    applyOverview(res.data)
    if (selectedEnvId.value === target.id && drawerPanel.value === 'env') {
      drawerPanel.value = ''
    }
    deleteTargetEnv.value = null
    ElMessage.success(`运行环境「${target.name}」已删除`)
  } catch (error) {
    deleteEnvError.value = extractErrorMessage(error, '删除运行环境失败')
  } finally {
    deletingEnv.value = false
  }
}

function openTaskDetail(task: SandboxTask) {
  submitError.value = ''
  selectedTask.value = task
  drawerPanel.value = 'task'
}

async function executeCheck() {
  if (checking.value || submitting.value) return
  checking.value = true
  checkError.value = ''
  stopOverviewLoad()

  try {
    const res = await runSandboxCheck()
    applyOverview(res.data)
    envBaseRevision.value = res.data.revision
    loadError.value = ''
    lastCheckedAt.value = new Date().toLocaleTimeString('zh-CN', { hour12: false })
  } catch (error) {
    checkError.value = extractErrorMessage(error, '运行自检失败，请检查沙箱服务连通性')
  } finally {
    checking.value = false
  }
}

function openAndRunCheck() {
  drawerPanel.value = 'check'
  void executeCheck()
}

function openCheckSummary() {
  drawerPanel.value = 'check'
  if ((overview.value?.checks?.length ?? 0) === 0) {
    void executeCheck()
  }
}

function handlePoolCheckAction() {
  if (overview.value?.backend === 'disabled' && (overview.value.checks?.length ?? 0) > 0) {
    openCheckSummary()
    return
  }
  openAndRunCheck()
}

function isValidInt(value: unknown, min: number, max: number): boolean {
  return typeof value === 'number' && Number.isInteger(value) && value >= min && value <= max
}

async function handleSaveInlinePolicy() {
  if (!overview.value || policySaving.value || checking.value) return
  policyError.value = ''
  if (!isValidInt(policyDraft.value.limit, 1, 64)) {
    policyError.value = '每人并发上限请输入 1–64 之间的整数'
    return
  }
  if (!isValidInt(policyDraft.value.calls, 1, 50)) {
    policyError.value = '每轮脚本调用上限请输入 1–50 之间的整数'
    return
  }
  if (policyDraft.value.queue && !isValidInt(policyDraft.value.wait, 1, 300)) {
    policyError.value = '最长排队等待秒数请输入 1–300 之间的整数'
    return
  }

  policySaving.value = true
  stopOverviewLoad()
  try {
    const res = await updateSandboxPolicy({
      revision: policyBaseRevision.value || overview.value.revision,
      policy: {
        limit: policyDraft.value.limit,
        queue: policyDraft.value.queue,
        wait: policyDraft.value.wait,
        calls: policyDraft.value.calls,
      },
    })
    applyOverview(res.data, true)
    ElMessage.success('沙箱分配策略已保存')
  } catch (error) {
    policyError.value = extractErrorMessage(error, '保存分配策略失败')
  } finally {
    policySaving.value = false
  }
}

async function handlePublishEnv(environment: SandboxEnvironment) {
  if (!overview.value || submitting.value || checking.value) return
  submitting.value = true
  submitError.value = ''
  stopOverviewLoad()

  try {
    const res = await saveSandboxEnvironment({
      revision: envBaseRevision.value || overview.value.revision,
      environment,
    })
    applyOverview(res.data)
    envBaseRevision.value = res.data.revision
    drawerPanel.value = ''
    activeTab.value = 'environments'
    ElMessage.success(`运行环境「${environment.name}」已发布`)
  } catch (error) {
    submitError.value = extractErrorMessage(error, '发布运行环境失败')
  } finally {
    submitting.value = false
  }
}

const securityBoundaries = computed(() => [
  '脚本须经管理员授权',
  '默认禁止外网访问',
  '只读系统镜像',
  isOpenSandboxMode.value ? '单任务独立容器隔离' : '单任务独立临时目录与自动销毁',
  '执行记录留痕审计',
])
</script>

<template>
  <WorkbenchPage class="sandbox-page">
    <PageHeader
      variant="overview"
      height-preset="compact"
      presentation="plain"
      action-presentation="inline"
      tag-placement="title"
      domain="platform"
      title="沙箱管理"
      description="监控并发任务与服务自检状态，配置全平台共享的沙箱运行环境与并发配额。"
    >
      <template #tags>
        <button
          type="button"
          class="sandbox-header-status is-clickable"
          :class="`is-${serviceHealth.tone}`"
          :title="serviceHealth.hint || '点击查看沙箱自检明细'"
          data-testid="sandbox-service-status"
          @click="openCheckSummary"
        >
          {{ serviceHealth.label }}
        </button>
      </template>

      <template #actions>
        <button
          type="button"
          class="sandbox-check-chip"
          :class="`is-${checkSummaryTone}`"
          data-testid="sandbox-check-hint"
          title="查看沙箱自检明细"
          @click="openCheckSummary"
        >
          {{ checkHeaderHint }}
        </button>
        <LiquidGlassButton
          circle
          source="wallpaper"
          aria-label="刷新沙箱状态"
          title="刷新状态（每 15 秒自动刷新）"
          :disabled="loading || checking || submitting"
          data-testid="sandbox-refresh"
          @click="loadOverview"
        >
          <el-icon aria-hidden="true"><Refresh /></el-icon>
        </LiquidGlassButton>
        <LiquidGlassButton
          source="wallpaper"
          :loading="checking"
          data-testid="sandbox-run-check-btn"
          @click="openAndRunCheck"
        >
          <el-icon v-if="!checking" aria-hidden="true"><CircleCheck /></el-icon>
          <span>运行自检</span>
        </LiquidGlassButton>
      </template>
    </PageHeader>

    <LiquidGlassNotice
      v-if="loadError && overview"
      source="wallpaper"
      type="error"
      title="同步最新沙箱状态失败"
      :description="loadError"
    >
      <template #actions>
        <LiquidGlassButton size="small" :loading="loading" @click="loadOverview">
          <el-icon aria-hidden="true"><Refresh /></el-icon>
          <span>重试</span>
        </LiquidGlassButton>
      </template>
    </LiquidGlassNotice>

    <LiquidGlassCard
      v-if="loading && !overview"
      as="section"
      source="wallpaper"
      class="sandbox-loading-card"
      role="status"
      aria-busy="true"
      data-testid="sandbox-loading-state"
    >
      <p>正在加载沙箱运行概览与环境配置…</p>
    </LiquidGlassCard>

    <LiquidGlassEmptyState
      v-else-if="loadError && !overview"
      source="wallpaper"
      :icon="Box"
      title="沙箱管理数据暂不可用"
      :description="loadError"
      data-testid="sandbox-error-state"
    >
      <LiquidGlassButton type="primary" :loading="loading" data-testid="sandbox-retry-btn" @click="loadOverview">
        <el-icon aria-hidden="true"><Refresh /></el-icon>
        <span>重试加载</span>
      </LiquidGlassButton>
    </LiquidGlassEmptyState>

    <section v-else-if="overview" class="sandbox-workspace" aria-label="沙箱管理工作区">
      <LiquidGlassTabs v-model="activeTab" source="wallpaper" class="sandbox-tabs">
        <!-- TAB 1: 运行概览 -->
        <el-tab-pane name="overview" label="运行概览">
          <div class="sandbox-tab-stack">
            <div class="sandbox-top-grid">
              <SandboxPoolCard
                :pool="physicalPool"
                :backend="overview.backend"
                :checking="checking"
                @select-task="openTaskDetail"
                @inspect-env="openInspectEnv"
                @go-policy="switchTab('policy')"
                @run-check="handlePoolCheckAction"
              />
              <SandboxTrendCard
                v-model:period="trendPeriod"
                :trend="trendSummary"
              />
            </div>

            <LiquidGlassCard as="section" source="wallpaper" class="sandbox-sheet">
              <div class="sandbox-sheet__head">
                <div class="sandbox-sheet__title">
                  <h2>运行中的任务</h2>
                  <span class="sandbox-count-badge">{{ liveTasks.length }}</span>
                </div>
                <LiquidGlassButton link source="backdrop" type="primary" @click="switchTab('tasks')">
                  <span>全部记录</span>
                  <el-icon aria-hidden="true"><ArrowRight /></el-icon>
                </LiquidGlassButton>
              </div>

              <div v-if="liveTasks.length === 0" class="sandbox-empty-row" data-testid="sandbox-no-live-tasks">
                <span class="sandbox-empty-row__icon" aria-hidden="true">
                  <el-icon><Clock /></el-icon>
                </span>
                <span>当前没有正在运行或排队的沙箱任务</span>
              </div>
              <div v-else class="sandbox-table-scroll">
                <table class="sandbox-table">
                  <thead>
                    <tr>
                      <th>任务名称</th>
                      <th>发起人</th>
                      <th>运行环境</th>
                      <th>开始时间</th>
                      <th>耗时</th>
                      <th>状态</th>
                      <th>操作</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr
                      v-for="task in liveTasks"
                      :key="task.id"
                      :data-testid="`sandbox-live-task-${task.id}`"
                      @click="openTaskDetail(task)"
                    >
                      <td>
                        <div class="sandbox-task-cell">
                          <b>{{ task.name }}</b>
                          <small>{{ task.source || '未知来源' }} · {{ task.file || '—' }}</small>
                        </div>
                      </td>
                      <td>{{ task.user || '未知用户' }}</td>
                      <td>{{ resolveEnvName(task.envId) }} · v{{ task.version }}</td>
                      <td>{{ formatEpochTime(task.startedAt) }}</td>
                      <td>{{ formatDurationMs(task.durationMs) }}</td>
                      <td>
                        <span class="sandbox-status-pill" :class="`is-${taskStateTone(task.state)}`">
                          {{ formatTaskStateLabel(task.state) }}
                        </span>
                      </td>
                      <td>
                        <div class="sandbox-row-actions" @click.stop>
                          <LiquidGlassButton link source="backdrop" type="primary" @click="openTaskDetail(task)">详情</LiquidGlassButton>
                        </div>
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </LiquidGlassCard>
          </div>
        </el-tab-pane>

        <!-- TAB 2: 运行环境 -->
        <el-tab-pane name="environments" label="运行环境">
          <div class="sandbox-tab-stack">
            <LiquidGlassCard as="section" source="wallpaper" class="sandbox-sheet">
              <div class="sandbox-sheet__head">
                <div class="sandbox-sheet__title">
                  <h2>运行环境</h2>
                  <span class="sandbox-count-badge">{{ filteredEnvironments.length }}</span>
                </div>
                <div class="sandbox-sheet__filters">
                  <LiquidGlassInput
                    v-model="envKeyword"
                    clearable
                    class="sandbox-search-input"
                    placeholder="搜索环境、镜像、组件或关联 Skill"
                    aria-label="搜索环境或组件"
                    data-testid="sandbox-env-search"
                  >
                    <template #prefix>
                      <el-icon aria-hidden="true"><Search /></el-icon>
                    </template>
                  </LiquidGlassInput>
                  <LiquidGlassButton
                    type="primary"
                    :disabled="!overview || checking || submitting"
                    data-testid="sandbox-create-env-btn"
                    @click="openEditEnv(null)"
                  >
                    <el-icon aria-hidden="true"><Plus /></el-icon>
                    <span>新建环境</span>
                  </LiquidGlassButton>
                </div>
              </div>

              <div v-if="filteredEnvironments.length === 0" class="sandbox-empty-row">
                <span class="sandbox-empty-row__icon" aria-hidden="true">
                  <el-icon><Monitor /></el-icon>
                </span>
                <span>{{ environments.length === 0 ? '暂无已配置的沙箱运行环境' : '没有匹配的运行环境、镜像或组件' }}</span>
                <LiquidGlassButton v-if="envKeyword" link source="backdrop" type="primary" @click="envKeyword = ''">清空搜索</LiquidGlassButton>
              </div>
              <div v-else class="sandbox-table-scroll">
                <table class="sandbox-table is-env-table">
                  <thead>
                    <tr>
                      <th>环境名称</th>
                      <th>状态</th>
                      <th>语言与依赖组件</th>
                      <th>并发占用</th>
                      <th>操作</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr
                      v-for="(env, idx) in filteredEnvironments"
                      :key="env.id"
                      :data-testid="`sandbox-env-row-${env.id}`"
                      @click="openInspectEnv(env)"
                    >
                      <td>
                        <div class="sandbox-env-cell">
                          <span class="sandbox-tile" :class="`is-${envTileStyle(env, idx).tone}`" aria-hidden="true">
                            <el-icon><component :is="envTileStyle(env, idx).icon" /></el-icon>
                          </span>
                          <div class="sandbox-env-cell__copy">
                            <div class="sandbox-env-cell__title">
                              <b>{{ env.name }}</b>
                              <span class="sandbox-ver-tag">v{{ env.version }}</span>
                              <span v-if="env.id === 'default'" class="sandbox-default-tag">默认</span>
                            </div>
                            <small class="sandbox-env-cell__sub">
                              <span>{{ baseConceptLabel }}: {{ env.worker }}</span>
                              <template v-if="envFormattedImage(env).full">
                                <span class="sandbox-sep">·</span>
                                <span class="sandbox-inline-image" :title="envFormattedImage(env).full">
                                  镜像: {{ envFormattedImage(env).baseRef }}
                                  <code v-if="envFormattedImage(env).shortDigest" class="sandbox-digest-tag">
                                    {{ envFormattedImage(env).shortDigest }}
                                  </code>
                                </span>
                                <button
                                  type="button"
                                  class="sandbox-inline-copy"
                                  title="复制完整镜像地址"
                                  aria-label="复制完整镜像地址"
                                  @click.stop="copyImageUri(envFormattedImage(env).full)"
                                >
                                  <el-icon aria-hidden="true"><CopyDocument /></el-icon>
                                </button>
                              </template>
                              <span class="sandbox-sep">·</span>
                              <span>{{ envUsageHint(env) }}</span>
                            </small>
                          </div>
                        </div>
                      </td>
                      <td>
                        <span
                          class="sandbox-status-pill"
                          :class="`is-${envReadiness(env).tone}`"
                          :title="envReadiness(env).reason || undefined"
                        >
                          {{ envReadiness(env).label }}
                        </span>
                      </td>
                      <td>
                        <div class="sandbox-chip-row">
                          <span
                            v-for="chip in envDisplayChips(env).slice(0, 3)"
                            :key="chip.id"
                            class="sandbox-mini-chip"
                            :class="{ 'is-pending': chip.pending }"
                          >
                            {{ chip.label }}{{ chip.pending ? ' · 缺失' : '' }}
                          </span>
                          <span
                            v-if="envDisplayChips(env).length > 3"
                            class="sandbox-mini-chip"
                            :title="envDisplayChips(env).slice(3).map((c) => c.label).join('、')"
                          >
                            +{{ envDisplayChips(env).length - 3 }}
                          </span>
                          <span v-if="envDisplayChips(env).length === 0" class="sandbox-muted">
                            未声明组件
                          </span>
                        </div>
                      </td>
                      <td>
                        <div class="sandbox-bar-cell">
                          <span class="sandbox-bar-cell__num">{{ envRunningCount(env.id) }} / {{ env.max }}</span>
                          <span class="sandbox-progress">
                            <span
                              class="sandbox-progress__fill"
                              :style="{ width: `${Math.min(100, env.max > 0 ? (envRunningCount(env.id) / env.max) * 100 : 0)}%` }"
                            />
                          </span>
                        </div>
                      </td>
                      <td>
                        <div class="sandbox-row-actions" @click.stop>
                          <LiquidGlassButton
                            link
                            source="backdrop"
                            type="primary"
                            :data-testid="`sandbox-env-inspect-${env.id}`"
                            @click="openInspectEnv(env)"
                          >
                            详情
                          </LiquidGlassButton>
                          <LiquidGlassButton
                            link
                            source="backdrop"
                            type="primary"
                            :data-testid="`sandbox-env-edit-${env.id}`"
                            @click="openEditEnv(env.id)"
                          >
                            编辑
                          </LiquidGlassButton>
                          <LiquidGlassButton
                            v-if="env.id !== 'default'"
                            link
                            source="backdrop"
                            type="danger"
                            :disabled="envActiveOrQueuedCount(env.id) > 0 || deletingEnv"
                            :title="envActiveOrQueuedCount(env.id) > 0 ? '该环境当前有运行中或排队的任务，暂不可删除' : '删除此运行环境'"
                            :data-testid="`sandbox-env-delete-${env.id}`"
                            @click="promptDeleteEnv(env)"
                          >
                            删除
                          </LiquidGlassButton>
                        </div>
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </LiquidGlassCard>

            <LiquidGlassCard as="section" source="wallpaper" class="sandbox-sheet">
              <div class="sandbox-sheet__head">
                <h2>配置变更记录</h2>
                <small class="sandbox-muted">新配置仅对新提交的任务生效，在途任务不受影响</small>
              </div>
              <div v-if="parsedChanges.length === 0" class="sandbox-empty-row" data-testid="sandbox-no-changes">
                <span class="sandbox-empty-row__icon" aria-hidden="true">
                  <el-icon><Document /></el-icon>
                </span>
                <span>暂无环境或策略变更记录</span>
              </div>
              <div v-else class="sandbox-change-list">
                <div
                  v-for="(entry, idx) in parsedChanges"
                  :key="`${entry.raw.at}-${idx}`"
                  class="sandbox-change-row"
                  data-testid="sandbox-change-item"
                >
                  <div class="sandbox-change-row__msg">
                    <div class="sandbox-change-row__head">
                      <span class="sandbox-change-tag" :class="`is-${entry.parsed.tone}`">
                        {{ entry.parsed.actionLabel }}
                      </span>
                      <b>{{ entry.parsed.title }}</b>
                      <span v-if="entry.parsed.versionTag" class="sandbox-ver-tag">
                        {{ entry.parsed.versionTag }}
                      </span>
                    </div>
                    <div
                      v-if="entry.parsed.metaItems.length > 0 || entry.parsed.imageRef"
                      class="sandbox-change-row__meta"
                    >
                      <span v-for="meta in entry.parsed.metaItems" :key="meta" class="sandbox-change-meta-item">
                        {{ meta }}
                      </span>
                      <span
                        v-if="entry.parsed.imageRef"
                        class="sandbox-change-meta-item is-image"
                        :title="entry.parsed.imageRef.full"
                      >
                        镜像: {{ entry.parsed.imageRef.shortName }}
                        <code v-if="entry.parsed.imageRef.shortDigest" class="sandbox-digest-tag">
                          {{ entry.parsed.imageRef.shortDigest }}
                        </code>
                        <button
                          type="button"
                          class="sandbox-inline-copy"
                          title="复制完整镜像地址"
                          aria-label="复制完整镜像地址"
                          @click="copyImageUri(entry.parsed.imageRef.full)"
                        >
                          <el-icon aria-hidden="true"><CopyDocument /></el-icon>
                        </button>
                      </span>
                    </div>
                  </div>
                  <small>{{ entry.raw.actorName || entry.raw.actor || '管理员' }} · {{ formatChangeTime(entry.raw.at) }}</small>
                </div>
              </div>
            </LiquidGlassCard>
          </div>
        </el-tab-pane>

        <el-tab-pane name="executors" label="执行器">
          <SandboxExecutors v-if="activeTab === 'executors'" :environments="environments" />
        </el-tab-pane>

        <!-- 执行记录 -->
        <el-tab-pane name="tasks" label="执行记录">
          <div class="sandbox-tab-stack">
            <LiquidGlassCard as="section" source="wallpaper" class="sandbox-sheet">
              <div class="sandbox-sheet__head">
                <div class="sandbox-sheet__title">
                  <h2>执行记录</h2>
                  <span class="sandbox-count-badge">{{ filteredTasks.length }}</span>
                </div>
                <div class="sandbox-sheet__filters">
                  <LiquidGlassInput
                    v-model="taskKeyword"
                    clearable
                    class="sandbox-search-input"
                    placeholder="任务、脚本、发起人、错误码"
                    aria-label="搜索任务"
                    data-testid="sandbox-task-search"
                  >
                    <template #prefix>
                      <el-icon aria-hidden="true"><Search /></el-icon>
                    </template>
                  </LiquidGlassInput>

                  <LiquidGlassSelect
                    v-model="taskFilterEnv"
                    clearable
                    class="sandbox-filter-select"
                    placeholder="全部环境"
                    dropdown-title="运行环境筛选"
                    aria-label="环境筛选"
                    data-testid="sandbox-task-env-filter"
                  >
                    <el-option value="" label="全部环境" />
                    <el-option
                      v-for="opt in taskEnvFilterOptions"
                      :key="opt.id"
                      :value="opt.id"
                      :label="opt.name"
                    />
                  </LiquidGlassSelect>

                  <LiquidGlassSelect
                    v-model="taskFilterState"
                    clearable
                    class="sandbox-filter-select"
                    placeholder="全部状态"
                    dropdown-title="任务状态筛选"
                    aria-label="状态筛选"
                    data-testid="sandbox-task-state-filter"
                  >
                    <el-option value="" label="全部状态" />
                    <el-option
                      v-for="st in SANDBOX_TASK_STATE_OPTIONS"
                      :key="st.value"
                      :value="st.value"
                      :label="st.label"
                    />
                  </LiquidGlassSelect>
                </div>
              </div>

              <div v-if="filteredTasks.length === 0" class="sandbox-empty-row" data-testid="sandbox-no-tasks">
                <span class="sandbox-empty-row__icon" aria-hidden="true">
                  <el-icon><Clock /></el-icon>
                </span>
                <span>{{ tasks.length === 0 ? '暂无最近沙箱执行记录' : '没有匹配筛选条件的任务记录' }}</span>
                <LiquidGlassButton
                  v-if="taskKeyword || taskFilterEnv || taskFilterState"
                  link
                  source="backdrop"
                  type="primary"
                  @click="taskKeyword = ''; taskFilterEnv = ''; taskFilterState = ''"
                >
                  重置筛选
                </LiquidGlassButton>
              </div>
              <div v-else class="sandbox-table-scroll">
                <table class="sandbox-table">
                  <thead>
                    <tr>
                      <th>任务名称</th>
                      <th>发起人</th>
                      <th>运行环境</th>
                      <th>开始时间</th>
                      <th>耗时</th>
                      <th>状态</th>
                      <th>操作</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr
                      v-for="task in filteredTasks"
                      :key="task.id"
                      :data-testid="`sandbox-task-row-${task.id}`"
                      @click="openTaskDetail(task)"
                    >
                      <td>
                        <div class="sandbox-task-cell">
                          <b>{{ task.name }}</b>
                          <small>
                            {{ task.source || '未知来源' }} · {{ task.file || '—' }}
                            <template v-if="task.errorCode"> · {{ task.errorCode }}</template>
                          </small>
                        </div>
                      </td>
                      <td>{{ task.user || '未知用户' }}</td>
                      <td>{{ resolveEnvName(task.envId) }} · v{{ task.version }}</td>
                      <td>{{ formatEpochTime(task.startedAt, true) }}</td>
                      <td>{{ formatDurationMs(task.durationMs) }}</td>
                      <td>
                        <span class="sandbox-status-pill" :class="`is-${taskStateTone(task.state)}`">
                          {{ formatTaskStateLabel(task.state) }}
                        </span>
                      </td>
                      <td>
                        <div class="sandbox-row-actions" @click.stop>
                          <LiquidGlassButton
                            link
                            source="backdrop"
                            type="primary"
                            :data-testid="`sandbox-task-detail-${task.id}`"
                            @click="openTaskDetail(task)"
                          >
                            详情
                          </LiquidGlassButton>
                        </div>
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>

              <div class="sandbox-sheet__foot">
                列表展示本实例最近 50 条沙箱任务明细；概览趋势按持久化的每小时统计桶聚合
              </div>
            </LiquidGlassCard>
          </div>
        </el-tab-pane>

        <!-- TAB 4: 分配策略（页内直接编辑配额，精简静态科普水文） -->
        <el-tab-pane name="policy" label="分配策略">
          <div class="sandbox-tab-stack">
            <LiquidGlassCard as="section" source="wallpaper" class="sandbox-padded-card" data-testid="sandbox-policy-card">
              <div class="sandbox-card-split">
                <div>
                  <h2>全局共享与并发配额</h2>
                  <p class="sandbox-lead is-compact">
                    当前生效：每人并发 {{ overview.policy.limit }} 个任务 ·
                    {{ overview.policy.queue ? `资源繁忙时排队（最长等待 ${overview.policy.wait} 秒）` : '资源繁忙时不排队' }} ·
                    每轮最多调用 {{ overview.policy.calls }} 次脚本
                  </p>
                </div>
                <span class="sandbox-header-status is-success">按任务分配 · 即用即释</span>
              </div>

              <div class="sandbox-policy-form-grid">
                <div class="sandbox-policy-field">
                  <label for="sandbox-policy-limit">每人并发上限</label>
                  <LiquidGlassInput
                    id="sandbox-policy-limit"
                    v-model.number="policyDraft.limit"
                    type="number"
                    min="1"
                    max="64"
                    aria-label="每人并发上限"
                    data-testid="sandbox-policy-limit"
                  />
                  <small>1–64 个任务，实际并发总上限受{{ baseConceptLabel }}物理容量约束</small>
                </div>

                <div class="sandbox-policy-field">
                  <label for="sandbox-policy-calls">每轮对话脚本调用上限</label>
                  <LiquidGlassInput
                    id="sandbox-policy-calls"
                    v-model.number="policyDraft.calls"
                    type="number"
                    min="1"
                    max="50"
                    aria-label="每轮脚本调用上限"
                    data-testid="sandbox-policy-calls"
                  />
                  <small>1–50 次，防止单轮对话异常循环耗尽并发名额</small>
                </div>

                <div class="sandbox-policy-field">
                  <label>并发名额不足时</label>
                  <LiquidGlassSelect
                    v-model="policyDraft.queue"
                    dropdown-title="并发名额不足时"
                    aria-label="并发名额不足时"
                    data-testid="sandbox-policy-queue"
                  >
                    <el-option :value="true" label="排队等待空闲名额" />
                    <el-option :value="false" label="不排队，直接返回繁忙提示" />
                  </LiquidGlassSelect>
                  <small>决定高并发高峰期任务是短暂排队还是立即快速失败</small>
                </div>

                <div class="sandbox-policy-field">
                  <label for="sandbox-policy-wait">最长排队等待时间（秒）</label>
                  <LiquidGlassInput
                    id="sandbox-policy-wait"
                    v-model.number="policyDraft.wait"
                    type="number"
                    min="1"
                    max="300"
                    :disabled="!policyDraft.queue"
                    aria-label="最长等待时间（秒）"
                    data-testid="sandbox-policy-wait"
                  />
                  <small>{{ policyDraft.queue ? '1–300 秒，超时未等到空闲名额则返回排队超时' : '已关闭排队，此项不生效' }}</small>
                </div>
              </div>

              <div v-if="policyError" role="alert" class="sandbox-inline-error" data-testid="sandbox-policy-error">
                <span>{{ policyError }}</span>
                <LiquidGlassButton link source="backdrop" type="primary" size="small" @click="loadOverview">
                  刷新最新策略
                </LiquidGlassButton>
              </div>

              <div class="sandbox-policy-actions">
                <LiquidGlassButton
                  :disabled="!isPolicyDirty || policySaving"
                  data-testid="sandbox-reset-policy-btn"
                  @click="resetPolicyDraft"
                >
                  恢复当前值
                </LiquidGlassButton>
                <LiquidGlassButton
                  type="primary"
                  :loading="policySaving"
                  :disabled="!isPolicyDirty || policySaving || checking"
                  data-testid="sandbox-save-policy-btn"
                  @click="handleSaveInlinePolicy"
                >
                  {{ policySaving ? '保存中…' : '保存策略' }}
                </LiquidGlassButton>
              </div>
            </LiquidGlassCard>

            <LiquidGlassCard as="section" source="wallpaper" class="sandbox-padded-card">
              <h2>运行环境与安全边界</h2>

              <dl class="sandbox-policy-dl">
                <dt>沙箱运行时</dt>
                <dd>
                  执行后端：<code>{{ overview.backend || '不可用' }}</code> ·
                  Workflow 轻量 Python：<code>{{ overview.workflowMode || '不可用' }}</code>（独立配置，仅显式选「独立沙箱」的代码节点纳入本页并发与记录） ·
                  办公文件存储：<code>{{ overview.officeStorage || '未启用' }}</code>
                </dd>

                <dt>环境路由规则</dt>
                <dd>
                  显式指定环境的 Agent / Workflow 优先使用指定环境；自动匹配时优先命中「关联专属 Skill」的环境，其余走默认环境或兼容的共享环境。
                </dd>

                <dt>对话成果保留说明</dt>
                <dd>
                  每次执行独占并发名额与临时工作区，等待模型推理或人工审批期间不占名额；任务结束后临时目录立即销毁，仅明确生成的交付文件按原对话权限归档保留。
                </dd>
              </dl>

              <div class="sandbox-boundary-checks">
                <span v-for="item in securityBoundaries" :key="item">
                  <el-icon aria-hidden="true"><CircleCheckFilled /></el-icon>
                  {{ item }}
                </span>
              </div>
            </LiquidGlassCard>
          </div>
        </el-tab-pane>
      </LiquidGlassTabs>
    </section>

    <SandboxDrawerHost
      @copy-image="copyImageUri"
      v-model:panel="drawerPanel"
      :overview="overview"
      :selected-env-id="selectedEnvId"
      :editing-env-id="editingEnvId"
      :selected-task="selectedTask"
      :skill-options="presetSkills"
      :checking="checking"
      :check-error="checkError"
      :last-checked-at="lastCheckedAt"
      :submitting="submitting"
      :submit-error="submitError"
      @run-check="executeCheck"
      @reload-overview="loadOverview"
      @inspections="items => { if (overview) overview.imageInspections = items }"
      @inspect-env="openInspectEnv"
      @edit-env="openEditEnv"
      @publish-env="handlePublishEnv"
      @delete-env="promptDeleteEnv"
    />

    <AppDialog
      :model-value="Boolean(deleteTargetEnv)"
      title="删除运行环境？"
      :description="deleteTargetEnv
        ? `确认删除自定义运行环境「${deleteTargetEnv.name}」（v${deleteTargetEnv.version}）？删除后，其关联的专属 Skill 将回退至默认环境匹配；若已有 Agent 或 Workflow 显式指定了该环境，需重新调整环境绑定。`
        : ''"
      width="460px"
      @update:model-value="(val) => { if (!val && !deletingEnv) deleteTargetEnv = null }"
    >
      <div v-if="deleteEnvError" role="alert" class="sandbox-inline-error" data-testid="sandbox-delete-env-error">
        {{ deleteEnvError }}
      </div>
      <template #footer>
        <div class="sandbox-dialog-actions">
          <LiquidGlassButton :disabled="deletingEnv" @click="deleteTargetEnv = null">
            取消
          </LiquidGlassButton>
          <LiquidGlassButton
            type="danger"
            :loading="deletingEnv"
            data-testid="sandbox-confirm-delete-env"
            @click="confirmDeleteEnv"
          >
            {{ deletingEnv ? '删除中…' : '确认删除' }}
          </LiquidGlassButton>
        </div>
      </template>
    </AppDialog>
  </WorkbenchPage>
</template>

<style scoped lang="scss">
.sandbox-page {
  color: var(--text-primary);
}

.sandbox-header-status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 3px 10px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-readable);
  background: color-mix(in srgb, var(--surface-solid-control) 84%, transparent);
  color: var(--text-secondary);
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;

  &.is-clickable {
    cursor: pointer;
  }

  &::before {
    content: '';
    width: 6px;
    height: 6px;
    border-radius: 50%;
    background: currentColor;
  }

  &.is-success {
    border-color: color-mix(in srgb, var(--status-success) 32%, transparent);
    background: color-mix(in srgb, var(--status-success-soft) 80%, var(--surface-solid-control));
    color: var(--status-success);
  }

  &.is-warning {
    border-color: color-mix(in srgb, var(--status-warning) 32%, transparent);
    background: color-mix(in srgb, var(--status-warning-soft) 80%, var(--surface-solid-control));
    color: var(--status-warning);
  }

  &.is-danger {
    border-color: color-mix(in srgb, var(--status-danger) 32%, transparent);
    background: color-mix(in srgb, var(--status-danger-soft) 80%, var(--surface-solid-control));
    color: var(--status-danger);
  }
}

.sandbox-check-chip {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  height: 32px;
  padding: 0 12px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-glass-edge);
  background: color-mix(in srgb, var(--surface-solid-control) 74%, transparent);
  box-shadow: var(--inner-highlight);
  color: var(--text-primary);
  font-size: 12.5px;
  font-weight: 550;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  cursor: pointer;
  transition:
    border-color var(--motion-duration-fast) ease,
    background-color var(--motion-duration-fast) ease;

  &::before {
    content: '';
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: var(--status-neutral);
  }

  &.is-success::before {
    background: var(--status-success);
  }

  &.is-warning::before {
    background: var(--status-warning);
  }

  &:hover {
    border-color: var(--border-focus);
    background: var(--surface-solid-control);
  }

  &:focus-visible {
    outline: 2px solid var(--border-focus);
    outline-offset: 2px;
  }
}

.sandbox-loading-card {
  display: grid;
  min-height: 200px;
  place-items: center;
  color: var(--text-secondary);

  p {
    margin: 0;
  }
}

.sandbox-workspace {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.sandbox-tabs :deep(.el-tabs__header) {
  margin-bottom: var(--layout-section-gap);
}

.sandbox-tab-stack {
  display: flex;
  flex-direction: column;
  gap: var(--layout-section-gap);
  min-width: 0;
}

.sandbox-top-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.32fr) minmax(340px, 1fr);
  align-items: stretch;
  gap: var(--layout-section-gap);
}

.sandbox-sheet {
  padding: 0;
  overflow: hidden;
}

.sandbox-sheet__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  padding: 14px var(--layout-panel-padding) 13px;

  h2 {
    margin: 0;
    color: var(--text-primary);
    font-size: 16px;
    font-weight: 650;
    line-height: 1.35;
  }
}

.sandbox-sheet__title {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.sandbox-sheet__filters {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--layout-control-gap);
}

.sandbox-search-input {
  width: 244px;
}

.sandbox-filter-select {
  width: 156px;
}

.sandbox-count-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 22px;
  height: 20px;
  padding: 0 7px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-subtle);
  background: color-mix(in srgb, var(--text-primary) 7%, transparent);
  color: var(--text-secondary);
  font-size: 11.5px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.sandbox-table-scroll {
  overflow-x: auto;
}

.sandbox-table {
  width: 100%;
  border-spacing: 0;
  text-align: left;
  white-space: nowrap;
  font-size: 13.5px;
  font-variant-numeric: tabular-nums;

  th,
  td {
    padding: 12px;
    border-top: 1px solid var(--border-divider);
    vertical-align: middle;
  }

  th {
    padding-block: 9px;
    background: var(--surface-reading-header);
    color: var(--text-secondary);
    font-size: 12px;
    font-weight: 600;
  }

  th:first-child,
  td:first-child {
    padding-left: var(--layout-panel-padding);
  }

  th:last-child,
  td:last-child {
    padding-right: var(--layout-panel-padding);
    text-align: right;
  }

  tbody tr {
    cursor: pointer;
    transition: background-color var(--motion-duration-fast) ease;

    &:hover {
      background: var(--surface-reading-hover);
    }
  }
}

.sandbox-table.is-env-table {
  th:first-child {
    width: 40%;
  }

  th:nth-child(2) {
    width: 11%;
  }

  th:nth-child(3) {
    width: 23%;
  }

  th:nth-child(4) {
    width: 14%;
  }
}

.sandbox-env-cell {
  display: flex;
  align-items: center;
  gap: 12px;
}

.sandbox-env-cell__copy small {
  white-space: normal;
  overflow-wrap: anywhere;
}

.sandbox-env-cell__sub {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
}

.sandbox-sep {
  color: var(--text-muted);
}

.sandbox-inline-image {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
}

.sandbox-digest-tag {
  padding: 1px 6px;
  border-radius: var(--radius-sm);
  border: 1px solid color-mix(in srgb, var(--brand-primary) 24%, var(--border-subtle));
  background: color-mix(in srgb, var(--brand-primary) 10%, var(--surface-solid-control));
  color: var(--brand-on-surface);
  font-family: var(--font-family-mono);
  font-size: 11px;
}

.sandbox-inline-copy {
  display: inline-grid;
  place-items: center;
  width: 20px;
  height: 20px;
  padding: 0;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--surface-solid-control);
  color: var(--text-muted);
  cursor: pointer;

  &:hover {
    color: var(--text-primary);
    border-color: var(--border-focus);
  }
}

.sandbox-env-cell__copy,
.sandbox-task-cell {
  min-width: 0;

  b {
    display: block;
    color: var(--text-primary);
    font-weight: 600;
    white-space: normal;
    overflow-wrap: anywhere;
  }

  small {
    margin-top: 3px;
    color: var(--text-secondary);
    font-size: 12px;
  }
}

.sandbox-env-cell__title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.sandbox-ver-tag,
.sandbox-default-tag {
  display: inline-flex;
  align-items: center;
  height: 19px;
  padding: 0 6px;
  border-radius: var(--radius-sm);
  font-size: 11px;
  font-weight: 600;
  line-height: 1;
}

.sandbox-ver-tag {
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);
  color: var(--text-secondary);
  font-family: var(--font-family-mono);
}

.sandbox-default-tag {
  border: 1px solid color-mix(in srgb, var(--brand-primary) 26%, transparent);
  background: color-mix(in srgb, var(--brand-primary) 11%, transparent);
  color: var(--brand-on-surface);
}

.sandbox-tile {
  display: grid;
  width: 38px;
  height: 38px;
  place-items: center;
  flex-shrink: 0;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-glass-edge);
  box-shadow: var(--inner-highlight);
  font-size: 19px;
  background: color-mix(in srgb, var(--brand-primary) 14%, var(--surface-solid-control));
  color: var(--brand-on-surface);

  &.is-blue {
    background: color-mix(in srgb, var(--status-info) 14%, var(--surface-solid-control));
    color: var(--status-info);
  }

  &.is-teal {
    background: color-mix(in srgb, var(--status-success) 14%, var(--surface-solid-control));
    color: var(--status-success);
  }
}

.sandbox-status-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 2px 9px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-subtle);
  background: color-mix(in srgb, var(--text-primary) 6%, transparent);
  color: var(--text-secondary);
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;

  &::before {
    content: '';
    width: 6px;
    height: 6px;
    border-radius: 50%;
    background: currentColor;
  }

  &.is-success {
    border-color: color-mix(in srgb, var(--status-success) 26%, transparent);
    background: var(--status-success-soft);
    color: var(--status-success);
  }

  &.is-warning {
    border-color: color-mix(in srgb, var(--status-warning) 26%, transparent);
    background: var(--status-warning-soft);
    color: var(--status-warning);
  }

  &.is-danger {
    border-color: color-mix(in srgb, var(--status-danger) 26%, transparent);
    background: var(--status-danger-soft);
    color: var(--status-danger);
  }

  &.is-purple {
    border-color: color-mix(in srgb, var(--brand-primary) 26%, transparent);
    background: color-mix(in srgb, var(--brand-primary) 12%, transparent);
    color: var(--brand-on-surface);
  }
}

.sandbox-chip-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.sandbox-mini-chip {
  padding: 2px 8px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-subtle);
  background: color-mix(in srgb, var(--surface-solid-control) 72%, transparent);
  color: var(--text-primary);
  font-size: 12px;
  font-weight: 500;

  &.is-pending {
    border-color: color-mix(in srgb, var(--status-warning) 42%, transparent);
    background: var(--status-warning-soft);
    color: var(--status-warning);
    font-weight: 600;
  }
}

.sandbox-bar-cell {
  display: inline-flex;
  align-items: center;
  gap: 10px;
}

.sandbox-bar-cell__num {
  min-width: 40px;
  color: var(--text-primary);
  font-weight: 600;
}

.sandbox-progress {
  display: inline-block;
  width: 76px;
  height: 6px;
  overflow: hidden;
  border-radius: var(--radius-pill);
  background: color-mix(in srgb, var(--text-primary) 11%, transparent);
  box-shadow: inset 0 0 0 1px var(--border-subtle);
}

.sandbox-progress__fill {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: var(--brand-primary);
}

.sandbox-row-actions {
  display: inline-flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
}

.sandbox-empty-row {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 9px;
  padding: 20px var(--layout-panel-padding);
  border-top: 1px solid var(--border-divider);
  color: var(--text-secondary);
  font-size: 13px;
}

.sandbox-empty-row__icon {
  display: grid;
  place-items: center;
  width: 26px;
  height: 26px;
  flex: 0 0 26px;
  border-radius: var(--radius-pill);
  background: color-mix(in srgb, var(--text-primary) 7%, transparent);
  color: var(--text-secondary);
  font-size: 14px;
}

.sandbox-sheet__foot {
  padding: 11px var(--layout-panel-padding);
  border-top: 1px solid var(--border-divider);
  color: var(--text-muted);
  font-size: 12px;
}

.sandbox-change-list {
  display: flex;
  flex-direction: column;
}

.sandbox-change-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  padding: 13px var(--layout-panel-padding);
  border-top: 1px solid var(--border-divider);

  &__msg {
    display: grid;
    gap: 5px;
    min-width: 0;

    b {
      color: var(--text-primary);
      font-size: 13.5px;
      font-weight: 600;
    }
  }

  small {
    flex-shrink: 0;
    color: var(--text-muted);
    font-size: 12px;
    white-space: nowrap;
  }
}

.sandbox-change-row__head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
}

.sandbox-change-row__meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.sandbox-change-tag {
  display: inline-flex;
  align-items: center;
  height: 20px;
  padding: 0 7px;
  border-radius: var(--radius-sm);
  background: var(--status-neutral-soft);
  color: var(--status-neutral);
  font-size: 11px;
  font-weight: 650;

  &.is-success {
    background: var(--status-success-soft);
    color: var(--status-success);
  }

  &.is-purple {
    background: color-mix(in srgb, var(--brand-primary) 13%, transparent);
    color: var(--brand-on-surface);
  }

  &.is-danger {
    background: var(--status-danger-soft);
    color: var(--status-danger);
  }
}

.sandbox-change-meta-item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 8px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);
  color: var(--text-secondary);
  font-size: 12px;
}

.sandbox-muted {
  color: var(--text-muted);
  font-size: 12.5px;
}

.sandbox-padded-card {
  display: flex;
  flex-direction: column;
  gap: 16px;

  h2 {
    margin: 0;
    color: var(--text-primary);
    font-size: 16px;
    font-weight: 650;
  }
}

.sandbox-card-split {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.sandbox-lead {
  margin: 4px 0 0;
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.6;
}

.sandbox-policy-form-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.sandbox-policy-field {
  display: grid;
  gap: 6px;
  padding: 12px 14px;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);

  label {
    color: var(--text-primary);
    font-size: 13px;
    font-weight: 600;
  }

  small {
    color: var(--text-muted);
    font-size: 12px;
    line-height: 1.45;
  }
}

.sandbox-policy-actions,
.sandbox-dialog-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
}

.sandbox-inline-error {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 9px 12px;
  border-radius: var(--radius-md);
  background: var(--status-danger-soft);
  color: var(--status-danger);
  font-size: 12.5px;
}

.sandbox-policy-dl {
  display: grid;
  grid-template-columns: minmax(136px, 20%) minmax(0, 1fr);
  margin: 0;
  font-size: 13px;

  dt,
  dd {
    padding: 10px 0;
    border-top: 1px solid var(--border-divider);
  }

  dt:first-of-type,
  dd:first-of-type {
    padding-top: 2px;
    border-top: 0;
  }

  dt {
    color: var(--text-secondary);
    font-weight: 600;
  }

  dd {
    margin: 0;
    color: var(--text-primary);
    line-height: 1.6;

    code {
      padding: 1px 6px;
      border-radius: var(--radius-sm);
      border: 1px solid var(--border-subtle);
      background: var(--code-surface);
      color: var(--code-text);
      font-family: var(--font-family-mono);
      font-size: 12px;
    }
  }
}

.sandbox-boundary-checks {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;

  span {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    padding: 5px 11px;
    border-radius: var(--radius-pill);
    border: 1px solid var(--border-subtle);
    background: var(--surface-glass-inset);
    color: var(--text-primary);
    font-size: 12.5px;
    font-weight: 500;
  }

  .el-icon {
    color: var(--status-success);
  }
}

@media (max-width: 1020px) {
  .sandbox-top-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 760px) {
  .sandbox-policy-form-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .sandbox-check-chip {
    display: none;
  }

  .sandbox-search-input,
  .sandbox-filter-select {
    width: 100%;
  }

  .sandbox-policy-dl {
    grid-template-columns: minmax(0, 1fr);

    dt {
      padding-bottom: 2px;
    }

    dd {
      padding-top: 0;
      border-top: 0;
    }
  }
}
</style>
