<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { MagicStick, Refresh, VideoPlay } from '@element-plus/icons-vue'
import PageHeader from '@/components/common/PageHeader.vue'
import {
  LiquidGlassButton,
  LiquidGlassEmptyState,
  LiquidGlassNotice,
  LiquidGlassPage,
  LiquidGlassSelect,
} from '@/components/common/liquid-glass'
import {
  crystallizeFlowEvolution,
  getFlowEvolutionOverview,
  updateFlowEvolutionAutoEnable,
  type EvolutionHotspot,
  type EvolutionOverview,
  type EvolutionProjectSetting,
} from '@/api/flowEvolution'
import { useCatalogQuery } from '@/composables/useCatalogQuery'
import { usePlatformCan } from '@/auth/usePlatformCan'
import {
  PLATFORM_PERMISSION_AGENT_EVALUATE,
  PLATFORM_PERMISSION_AGENT_PUBLISH,
  PLATFORM_PERMISSION_AGENT_WRITE,
  PLATFORM_PERMISSION_WORKFLOW_PUBLISH,
  PLATFORM_PERMISSION_WORKFLOW_WRITE,
} from '@/auth/platformAccess'
import EvolutionThermalCanvas from './EvolutionThermalCanvas.vue'
import {
  EVOLUTION_PERIOD_OPTIONS,
  buildLatencySplineGeometry,
  categoryBadgeMeta,
  formatCompactTokens,
  formatLatencySec,
  gaugeDashOffset,
  matrixCellLevelClass,
  resolveHotspotAction,
} from './evolutionModel'

const router = useRouter()
const { can } = usePlatformCan()
const catalog = useCatalogQuery('evolution', ['days', 'system'])

const loading = ref(true)
const loadError = ref('')
const overview = ref<EvolutionOverview | null>(null)
const knownProjects = ref<EvolutionProjectSetting[]>([])
const refreshing = computed(() => loading.value && overview.value !== null)
const selectedId = ref('')
const busyAction = ref(false)
const togglingAuto = ref(false)
const rippleHotspotId = ref('')
const racing = ref(false)
let requestSeq = 0
let requestController: AbortController | undefined
let raceTimer: number | undefined

const days = computed(
  () => EVOLUTION_PERIOD_OPTIONS.find((opt) => String(opt.value) === catalog.filters.value.days)?.value ?? 30,
)
const projectCode = computed(() => catalog.filters.value.system)

const canPublish = computed(
  () => can(PLATFORM_PERMISSION_AGENT_PUBLISH) && can(PLATFORM_PERMISSION_WORKFLOW_PUBLISH),
)
const canDraft = computed(
  () => can(PLATFORM_PERMISSION_AGENT_WRITE) && can(PLATFORM_PERMISSION_WORKFLOW_WRITE),
)
const canToggleAuto = computed(() => can(PLATFORM_PERMISSION_AGENT_EVALUATE))

const hotspots = computed<EvolutionHotspot[]>(() => overview.value?.hotspots ?? [])
const matrixHotspots = computed<EvolutionHotspot[]>(() => hotspots.value.slice(0, 5))
const selectedHotspot = computed<EvolutionHotspot | null>(
  () => hotspots.value.find((h) => h.id === selectedId.value) ?? hotspots.value[0] ?? null,
)
const selectedProject = computed(
  () =>
    overview.value?.projects.find((p) => p.projectCode === projectCode.value) ??
    knownProjects.value.find((p) => p.projectCode === projectCode.value) ??
    null,
)
const spline = computed(() => buildLatencySplineGeometry(overview.value?.dailyTrend ?? []))
const arcOffset = computed(() => gaugeDashOffset(overview.value?.coverageRate ?? 0))

const primaryAction = computed(() =>
  selectedHotspot.value
    ? resolveHotspotAction(selectedHotspot.value, { canPublish: canPublish.value, canDraft: canDraft.value })
    : null,
)

const oldBarPct = computed(() => {
  const h = selectedHotspot.value
  if (!h) return 0
  const sec = (h.avgLatencyMs || 4000) / 1000
  return Math.min(95, Math.max(18, Math.round(sec * 10.5)))
})

const newBarPct = computed(() => {
  const h = selectedHotspot.value
  if (!h) return 0
  const sec = (h.estimatedDirectLatencyMs || 600) / 1000
  return Math.min(60, Math.max(9, Math.round(sec * 13)))
})

function extractError(error: unknown): string {
  const err = error as { response?: { data?: { message?: string } }; message?: string }
  return err?.response?.data?.message || err?.message || '请稍后重试'
}

async function reload(forceRefresh = false) {
  const seq = ++requestSeq
  requestController?.abort()
  const controller = new AbortController()
  requestController = controller
  loading.value = true
  loadError.value = ''
  try {
    const { data } = await getFlowEvolutionOverview(
      {
        days: days.value,
        projectCode: projectCode.value || undefined,
        refresh: forceRefresh ? true : undefined,
      },
      controller.signal,
    )
    if (seq !== requestSeq) return
    overview.value = data
    if (!projectCode.value) {
      knownProjects.value = data.projects
    } else if (data.projects.length) {
      const merged = new Map(knownProjects.value.map((p) => [p.projectCode, p]))
      for (const proj of data.projects) merged.set(proj.projectCode, proj)
      knownProjects.value = Array.from(merged.values())
    }
    if (!data.hotspots.some((h) => h.id === selectedId.value)) {
      selectedId.value = data.hotspots[0]?.id ?? ''
    }
  } catch (error) {
    if (seq !== requestSeq) return
    loadError.value = extractError(error)
  } finally {
    if (seq === requestSeq) loading.value = false
  }
}

function selectHotspot(id: string) {
  selectedId.value = id
}

function selectProject(code: string) {
  void catalog.applyField('system', code)
}

function openStudio(workflowId: string) {
  const resolved = router.resolve(`/workflows/${encodeURIComponent(workflowId)}/studio`)
  window.open(resolved.href, '_blank', 'noopener')
}

function triggerRace() {
  racing.value = true
  window.clearTimeout(raceTimer)
  raceTimer = window.setTimeout(() => {
    racing.value = false
  }, 50)
}

async function runPrimaryAction() {
  const hotspot = selectedHotspot.value
  const action = primaryAction.value
  if (!hotspot || !action || action.disabled || busyAction.value) return

  if (action.mode === 'studio' && hotspot.workflowId) {
    openStudio(hotspot.workflowId)
    return
  }
  if (action.mode === 'trace' && hotspot.sampleTraceIds.length) {
    void router.push(`/runops/${encodeURIComponent(hotspot.sampleTraceIds[0])}`)
    return
  }

  if (action.mode === 'enable') {
    try {
      await ElMessageBox.confirm(
        `「${hotspot.title}」近 ${days.value} 天已被触发 ${hotspot.runCount} 次。结晶后会发布直达工作流并挂载到「${hotspot.agentName}」（自动发布助手新版本），仅含只读能力，绝不修改业务数据。`,
        '结晶为直达工作流',
        { confirmButtonText: '确认结晶', cancelButtonText: '取消', type: 'info' },
      )
    } catch {
      return
    }
  }

  busyAction.value = true
  try {
    const autoEnable = action.mode === 'enable'
    const { data } = await crystallizeFlowEvolution({
      agentId: hotspot.agentId,
      sourceRefs: hotspot.sourceRefs,
      title: hotspot.title,
      autoEnable,
    })
    rippleHotspotId.value = ''
    requestAnimationFrame(() => {
      rippleHotspotId.value = hotspot.id
    })
    if (data.attached) {
      ElMessage.success(`已将「${hotspot.shortTitle}」结晶为直达工作流并挂载生效`)
    } else {
      ElMessage.success('已生成流程草稿（含写操作审批门禁），正在打开 Workflow Studio')
      if (data.workflowId) openStudio(data.workflowId)
    }
    triggerRace()
    await reload(true)
  } catch (error) {
    ElMessage.error(`操作失败：${extractError(error)}`)
  } finally {
    busyAction.value = false
  }
}

async function toggleProjectAutoEnable() {
  const proj = selectedProject.value
  if (!proj || togglingAuto.value || !canToggleAuto.value) return
  togglingAuto.value = true
  const next = !proj.autoEnableReadonlyFlows
  try {
    await updateFlowEvolutionAutoEnable(proj.projectCode, next)
    proj.autoEnableReadonlyFlows = next
    ElMessage.success(
      next
        ? `已为「${proj.name || proj.projectCode}」开启只读高频链自动结晶（≥3 次自动发布）`
        : `已为「${proj.name || proj.projectCode}」切换为人工确认后结晶`,
    )
  } catch (error) {
    ElMessage.error(`保存失败：${extractError(error)}`)
  } finally {
    togglingAuto.value = false
  }
}

watch(
  [days, projectCode],
  () => {
    void reload()
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  ++requestSeq
  requestController?.abort()
  window.clearTimeout(raceTimer)
})
</script>

<template>
  <LiquidGlassPage scrollable class="evolution-page">
    <PageHeader
      variant="overview"
      presentation="plain"
      action-presentation="inline"
      tag-placement="title"
      domain="governance"
      title="流程进化"
      description="可视化捕捉高频提问与多步推理，一键结晶为亚秒级直达工作流。"
    >
      <template #tags>
        <span v-if="overview" class="live-status-chip" :class="{ 'is-refreshing': refreshing }">
          <i class="live-status-chip__dot" aria-hidden="true" />
          {{ refreshing ? '正在同步最新轨迹…' : `${overview.totalConversations} 轮会话实时聚类` }}
        </span>
      </template>
      <template #actions>
        <LiquidGlassButton
          v-if="selectedProject && canToggleAuto"
          source="wallpaper"
          :loading="togglingAuto"
          :disabled="togglingAuto"
          @click="toggleProjectAutoEnable"
        >
          只读自动结晶：{{ selectedProject.autoEnableReadonlyFlows ? '已开启' : '人工确认' }}
        </LiquidGlassButton>
        <LiquidGlassSelect
          :model-value="days"
          source="wallpaper"
          class="period-select"
          dropdown-title="统计周期"
          aria-label="统计周期"
          @update:model-value="(val) => catalog.applyField('days', String(val))"
        >
          <el-option
            v-for="opt in EVOLUTION_PERIOD_OPTIONS"
            :key="opt.value"
            :label="opt.label"
            :value="opt.value"
          />
        </LiquidGlassSelect>
        <LiquidGlassSelect
          :model-value="projectCode"
          source="wallpaper"
          class="system-select"
          clearable
          filterable
          placeholder="全部业务系统"
          dropdown-title="业务系统"
          aria-label="业务系统"
          @update:model-value="(val) => selectProject(String(val || ''))"
        >
          <el-option
            v-if="projectCode && !knownProjects.some((p) => p.projectCode === projectCode)"
            :label="projectCode"
            :value="projectCode"
          />
          <el-option
            v-for="proj in knownProjects"
            :key="proj.projectCode"
            :label="proj.runCount ? `${proj.name || proj.projectCode} (${proj.runCount})` : (proj.name || proj.projectCode)"
            :value="proj.projectCode"
          />
        </LiquidGlassSelect>
        <LiquidGlassButton
          source="wallpaper"
          :icon="Refresh"
          :loading="loading"
          :disabled="loading"
          @click="reload(true)"
        >
          刷新
        </LiquidGlassButton>
      </template>
    </PageHeader>

    <LiquidGlassNotice
      v-if="loadError"
      source="wallpaper"
      type="error"
      title="流程进化数据加载失败"
      :description="loadError"
    >
      <template #actions>
        <LiquidGlassButton :disabled="loading" @click="reload(true)">重试</LiquidGlassButton>
      </template>
    </LiquidGlassNotice>

    <template v-if="!loadError || overview">
      <!-- Row 1: 3 Liquid-Glass Graphic Telemetry Bento Cards -->
      <section class="bento-row" :class="{ 'is-refreshing': refreshing }" aria-label="进化核心态势">
        <!-- Card 1: Superconducting Dual-Arc Gauge -->
        <article class="bento-card glass-surface-frost">
          <header class="bento-card__head">
            <span>直达工作流覆盖率</span>
            <strong v-if="overview?.speedupFactor" class="tone-pill is-success">
              ▲ {{ overview.speedupFactor }}× 提速
            </strong>
            <span v-else class="bento-card__meta">持续学习中</span>
          </header>

          <div class="gauge-layout">
            <div class="gauge-dial">
              <svg viewBox="0 0 160 92" class="gauge-dial__svg" aria-hidden="true">
                <defs>
                  <linearGradient id="evoArcBrand" x1="0" y1="0" x2="1" y2="0">
                    <stop offset="0%" stop-color="var(--brand-primary)" />
                    <stop offset="60%" stop-color="var(--brand-hover)" />
                    <stop offset="100%" stop-color="var(--status-info)" />
                  </linearGradient>
                </defs>
                <path
                  d="M 16 80 A 64 64 0 0 1 144 80"
                  fill="none"
                  stroke="var(--border-subtle)"
                  stroke-width="10"
                  stroke-linecap="round"
                />
                <path
                  d="M 16 80 A 64 64 0 0 1 144 80"
                  fill="none"
                  stroke="url(#evoArcBrand)"
                  stroke-width="10"
                  stroke-linecap="round"
                  stroke-dasharray="201"
                  :stroke-dashoffset="arcOffset"
                  class="gauge-dial__arc"
                />
              </svg>
              <div class="gauge-dial__value">
                <strong>{{ overview ? `${overview.coverageRate}%` : '—' }}</strong>
                <small>零规划直达</small>
              </div>
            </div>

            <div class="gauge-stats">
              <div>
                <span>直达平均耗时</span>
                <div class="gauge-stats__pair">
                  <strong class="is-brand">{{ formatLatencySec(overview?.directAvgLatencyMs) }}</strong>
                  <s v-if="overview?.reasoningAvgLatencyMs">{{ formatLatencySec(overview.reasoningAvgLatencyMs) }}</s>
                </div>
              </div>
              <div>
                <span>累计省去大模型</span>
                <div class="gauge-stats__pair">
                  <strong>{{ overview?.estimatedSavedRounds ?? 0 }} 轮</strong>
                  <small v-if="overview?.estimatedSavedTokens">
                    ~{{ formatCompactTokens(overview.estimatedSavedTokens) }} Token
                  </small>
                </div>
              </div>
            </div>
          </div>
        </article>

        <!-- Card 2: Latency Collapse Spline Wave -->
        <article class="bento-card glass-surface-frost">
          <header class="bento-card__head">
            <span>越用越快 · 耗时下降趋势</span>
            <span v-if="spline.points.length" class="bento-card__meta">
              {{ spline.startLatencyLabel }} → <b>{{ spline.endLatencyLabel }}</b>
            </span>
          </header>

          <div class="spline-wrap">
            <svg v-if="spline.linePath" viewBox="0 0 320 92" class="spline-svg" aria-label="每日平均响应耗时趋势">
              <defs>
                <linearGradient id="evoSplineFill" x1="0" y1="0" x2="0" y2="1">
                  <stop offset="0%" stop-color="var(--brand-primary)" stop-opacity="0.28" />
                  <stop offset="100%" stop-color="var(--brand-hover)" stop-opacity="0" />
                </linearGradient>
                <linearGradient id="evoSplineStroke" x1="0" y1="0" x2="1" y2="0">
                  <stop offset="0%" stop-color="var(--status-danger)" />
                  <stop offset="50%" stop-color="var(--brand-primary)" />
                  <stop offset="100%" stop-color="var(--status-success)" />
                </linearGradient>
              </defs>
              <line x1="0" y1="22" x2="320" y2="22" stroke="var(--border-divider)" stroke-dasharray="3 3" />
              <line x1="0" y1="52" x2="320" y2="52" stroke="var(--border-divider)" stroke-dasharray="3 3" />
              <line x1="0" y1="84" x2="320" y2="84" stroke="var(--border-subtle)" />
              <path :d="spline.areaPath" fill="url(#evoSplineFill)" />
              <path :d="spline.linePath" fill="none" stroke="url(#evoSplineStroke)" stroke-width="2.5" stroke-linecap="round" />
              <circle
                v-if="spline.points.length"
                :cx="spline.points[spline.points.length - 1].x"
                :cy="spline.points[spline.points.length - 1].y"
                r="4.5"
                fill="var(--status-success)"
                stroke="var(--surface-solid-control)"
                stroke-width="2"
              />
            </svg>
            <div v-else class="bento-placeholder">开始对话后将自动绘制每日耗时曲线</div>
          </div>

          <footer class="bento-card__foot">
            <span>{{ spline.firstLabel }}</span>
            <span>已固化 {{ overview?.activeDirectFlowCount ?? 0 }} 条 · 待固化 {{ overview?.pendingHotspotCount ?? 0 }} 条</span>
            <span>{{ spline.lastLabel }}</span>
          </footer>
        </article>

        <!-- Card 3: 5x12 Module Thermal Matrix -->
        <article class="bento-card glass-surface-frost">
          <header class="bento-card__head">
            <span>业务模块热度矩阵</span>
            <div class="matrix-legend" aria-hidden="true">
              <span>低</span>
              <i class="matrix-cell is-hot-low" />
              <i class="matrix-cell is-hot-mid" />
              <i class="matrix-cell is-hot-high" />
              <i class="matrix-cell is-hot-peak" />
              <span>高热</span>
            </div>
          </header>

          <div v-if="matrixHotspots.length" class="matrix-list">
            <button
              v-for="item in matrixHotspots"
              :key="item.id"
              type="button"
              class="matrix-row"
              :class="{ 'is-selected': item.id === selectedHotspot?.id }"
              @click="selectHotspot(item.id)"
            >
              <span class="matrix-row__label">{{ item.shortTitle }}</span>
              <span class="matrix-row__grid" aria-hidden="true">
                <i
                  v-for="(bucket, idx) in item.timeBuckets"
                  :key="idx"
                  class="matrix-cell"
                  :class="matrixCellLevelClass(bucket, item.category === 'DIRECT_COOL')"
                />
              </span>
              <span class="matrix-row__count" :class="{ 'is-cool': item.category === 'DIRECT_COOL' }">
                {{ item.runCount }}次
              </span>
            </button>
          </div>
          <div v-else class="bento-placeholder">近 {{ days }} 天暂无聚合热度矩阵</div>
        </article>
      </section>

      <!-- Row 2: Hero Split — Thermal Heatmap (7) + Liquid Glass Crystallizer (5) -->
      <div
        v-if="loading && !overview"
        v-loading="true"
        class="evolution-loading glass-surface-frost"
        element-loading-text="正在聚类高频会话与多步轨迹"
      />
      <section v-else-if="!hotspots.length" class="evolution-empty glass-surface-frost">
        <LiquidGlassEmptyState
          compact
          :icon="MagicStick"
          title="近期的会话里还没有高频模式"
          :description="`近 ${days} 天共观察到 ${overview?.totalConversations ?? 0} 轮业务系统内对话。员工在业务页面助手中查询数据、办理业务后，这里会自动浮现高频热区并生成可一键固化的工作流。`"
        >
          <LiquidGlassButton v-if="days < 90" type="primary" @click="catalog.applyField('days', '90')">
            扩大至近 90 天
          </LiquidGlassButton>
          <LiquidGlassButton v-if="projectCode" @click="selectProject('')">查看全部业务系统</LiquidGlassButton>
          <LiquidGlassButton @click="router.push('/agent')">去查看业务助手</LiquidGlassButton>
        </LiquidGlassEmptyState>
      </section>

      <section v-else class="hero-split" :class="{ 'is-refreshing': refreshing }">
        <!-- Left (7 cols): Interactive Thermal Heatmap Plate -->
        <article class="hero-panel glass-surface-frost">
          <header class="hero-panel__head">
            <div>
              <h2>高频问题热力分布</h2>
              <small>点击任意热区检视提炼出的工作流链路</small>
            </div>
            <div class="thermal-legend">
              <span><i class="dot is-danger" />高频慢推理</span>
              <span><i class="dot is-warning" />写操作 / 报错</span>
              <span><i class="dot is-brand" />已固化直达</span>
            </div>
          </header>

          <EvolutionThermalCanvas
            :hotspots="hotspots"
            :selected-id="selectedHotspot?.id ?? ''"
            :ripple-hotspot-id="rippleHotspotId"
            @select="selectHotspot"
          />

          <div class="hotspot-chips" role="listbox" aria-label="高频热区列表">
            <button
              v-for="item in hotspots"
              :key="item.id"
              type="button"
              role="option"
              :aria-selected="item.id === selectedHotspot?.id"
              class="hotspot-chip"
              :class="{ 'glass-surface-lens is-active': item.id === selectedHotspot?.id }"
              @click="selectHotspot(item.id)"
            >
              <i
                class="dot"
                :class="{
                  'is-brand': item.category === 'DIRECT_COOL',
                  'is-warning': item.category === 'ERROR_HOT' || item.category === 'WRITE_CHAIN',
                  'is-danger': item.category === 'REASONING_HOT',
                }"
              />
              <span>{{ item.shortTitle }}</span>
              <small>{{ item.runCount }}</small>
            </button>
          </div>
        </article>

        <!-- Right (5 cols): Liquid Glass Workflow Crystallizer -->
        <article v-if="selectedHotspot" class="hero-panel hero-panel--stage glass-surface-frost">
          <header class="stage-head">
            <div class="stage-head__info">
              <div class="stage-head__tags">
                <span class="meta-chip">{{ selectedHotspot.projectCode || selectedHotspot.agentName }}</span>
                <span class="tone-pill" :class="`is-${categoryBadgeMeta(selectedHotspot.category).tone}`">
                  {{ categoryBadgeMeta(selectedHotspot.category).label }} · {{ selectedHotspot.heatScore }}°
                </span>
              </div>
              <h3>{{ selectedHotspot.title }}</h3>
            </div>

            <LiquidGlassButton
              v-if="primaryAction"
              :type="primaryAction.mode === 'done' ? 'default' : 'primary'"
              :loading="busyAction"
              :disabled="primaryAction.disabled || busyAction"
              @click="runPrimaryAction"
            >
              {{ primaryAction.label }}
            </LiquidGlassButton>
          </header>

          <!-- Clustered Real Employee Questions -->
          <div v-if="selectedHotspot.sampleQuestions.length" class="stage-block">
            <div class="stage-block__head">
              <span>聚合的真实员工提问</span>
              <small>近 {{ days }} 天出现 {{ selectedHotspot.runCount }} 次</small>
            </div>
            <div class="phrase-list">
              <span v-for="(q, idx) in selectedHotspot.sampleQuestions" :key="idx" class="phrase-chip">
                “{{ q }}”
              </span>
            </div>
          </div>

          <!-- Error Summary for ERROR_HOT -->
          <LiquidGlassNotice
            v-if="selectedHotspot.errorSummary"
            type="warning"
            title="高频失败根因摘要"
            :description="selectedHotspot.errorSummary"
          />

          <!-- 3D Frosted Glass Workflow Nodes + Streamline Connectors -->
          <div class="node-canvas glass-surface-inset">
            <template v-for="(node, idx) in selectedHotspot.nodes" :key="idx">
              <div class="flow-node glass-surface-node">
                <span class="flow-node__bar" :class="`is-${node.tone}`" aria-hidden="true" />
                <div class="flow-node__copy">
                  <strong>{{ node.title }}</strong>
                  <small>{{ node.subtitle }}</small>
                </div>
                <span class="tone-pill" :class="`is-${node.tone}`">{{ node.badge }}</span>
              </div>
              <div v-if="idx < selectedHotspot.nodes.length - 1" class="node-connector" aria-hidden="true">
                <svg viewBox="0 0 32 20" fill="none">
                  <path d="M16 0 V18" stroke="var(--border-subtle)" stroke-width="1.6" />
                  <path d="M16 0 V18" stroke="var(--brand-primary)" stroke-width="2" class="stream-dash" />
                  <circle cx="16" cy="17.5" r="2" fill="var(--brand-primary)" />
                </svg>
              </div>
            </template>
          </div>

          <!-- Speed Comparison Race Bar -->
          <div class="race-box glass-surface-inset">
            <div class="race-box__head">
              <span>响应耗时对比</span>
              <button type="button" class="race-trigger" @click="triggerRace">
                <el-icon aria-hidden="true"><VideoPlay /></el-icon>
                <span>试跑测速</span>
              </button>
            </div>
            <div class="race-bars">
              <div class="race-bar">
                <div class="race-bar__meta">
                  <span>原推理链路</span>
                  <strong>
                    {{ formatLatencySec(selectedHotspot.avgLatencyMs) }}
                    <template v-if="selectedHotspot.avgTokens">
                      · {{ formatCompactTokens(selectedHotspot.avgTokens) }} Token
                    </template>
                  </strong>
                </div>
                <div class="race-bar__track">
                  <div
                    class="race-bar__fill is-hot"
                    :style="{ width: racing ? '2%' : `${oldBarPct}%` }"
                  />
                </div>
              </div>
              <div class="race-bar">
                <div class="race-bar__meta">
                  <span class="is-brand">固化直达工作流</span>
                  <strong class="is-success">
                    {{ formatLatencySec(selectedHotspot.estimatedDirectLatencyMs) }}
                    · {{ selectedHotspot.readOnly ? '免规划直达' : '内置审批门禁' }}
                  </strong>
                </div>
                <div class="race-bar__track">
                  <div
                    class="race-bar__fill is-cool"
                    :style="{ width: racing ? '2%' : `${newBarPct}%` }"
                  />
                </div>
              </div>
            </div>
          </div>
        </article>
      </section>
    </template>
  </LiquidGlassPage>
</template>

<style scoped lang="scss">
.evolution-page {
  display: flex;
  flex-direction: column;
  gap: var(--layout-section-gap);
}

.live-status-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: var(--radius-pill);
  font-size: 12px;
  font-weight: 500;
  color: var(--brand-on-surface);
  background: var(--brand-selected);
  font-variant-numeric: tabular-nums;

  &__dot {
    width: 6px;
    height: 6px;
    border-radius: 50%;
    background: var(--brand-primary);
  }

  &.is-refreshing &__dot {
    animation: evoPulse 1.1s ease-in-out infinite;
  }
}

@keyframes evoPulse {
  0%,
  100% {
    opacity: 1;
    transform: scale(1);
  }
  50% {
    opacity: 0.35;
    transform: scale(0.75);
  }
}

.period-select {
  width: 120px;
}

.system-select {
  width: 220px;
}

.bento-row {
  flex: 0 0 auto;
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 14px;
  transition: opacity 0.2s ease;

  &.is-refreshing {
    opacity: 0.72;
  }

  @media (max-width: 1080px) {
    grid-template-columns: 1fr;
  }
}

.bento-card {
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  gap: 10px;
  padding: 16px;
  border-radius: var(--radius-lg);
  min-height: 174px;
  min-width: 0;

  &__head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    font-size: 13px;
    font-weight: 600;
    color: var(--text-secondary);
  }

  &__meta {
    font-size: 12px;
    font-weight: 500;
    color: var(--text-muted);
    font-variant-numeric: tabular-nums;

    b {
      color: var(--status-success);
    }
  }

  &__foot {
    display: flex;
    align-items: center;
    justify-content: space-between;
    font-size: 12px;
    color: var(--text-muted);
    font-variant-numeric: tabular-nums;
  }
}

.bento-placeholder {
  display: flex;
  align-items: center;
  justify-content: center;
  flex: 1;
  min-height: 76px;
  font-size: 12px;
  color: var(--text-muted);
}

.gauge-layout {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
}

.gauge-dial {
  position: relative;
  width: 144px;
  height: 82px;
  flex-shrink: 0;

  &__svg {
    width: 100%;
    height: 100%;
    overflow: visible;
  }

  &__arc {
    transition: stroke-dashoffset 0.75s cubic-bezier(0.22, 1, 0.36, 1);
  }

  &__value {
    position: absolute;
    inset-inline: 0;
    bottom: 0;
    text-align: center;

    strong {
      display: block;
      font-size: 22px;
      line-height: 1;
      font-weight: 700;
      color: var(--text-primary);
      font-variant-numeric: tabular-nums;
    }

    small {
      display: block;
      margin-top: 3px;
      font-size: 11px;
      color: var(--text-muted);
    }
  }
}

.gauge-stats {
  flex: 1;
  min-width: 0;
  padding-left: 12px;
  border-left: 1px solid var(--border-divider);
  display: grid;
  gap: 8px;

  span {
    display: block;
    font-size: 12px;
    color: var(--text-muted);
  }

  &__pair {
    display: flex;
    align-items: baseline;
    flex-wrap: wrap;
    gap: 6px;
    font-variant-numeric: tabular-nums;

    strong {
      font-size: 16px;
      font-weight: 700;
      color: var(--text-primary);

      &.is-brand {
        color: var(--brand-on-surface);
      }
    }

    s,
    small {
      font-size: 12px;
      color: var(--text-muted);
    }
  }
}

.spline-wrap {
  flex: 1;
  display: flex;
  align-items: center;
}

.spline-svg {
  width: 100%;
  height: 86px;
  overflow: visible;
}

.matrix-legend {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11px;
  font-weight: 400;
  color: var(--text-muted);

  .matrix-cell {
    width: 10px;
    height: 10px;
  }
}

.matrix-list {
  display: grid;
  gap: 4px;
}

.matrix-row {
  display: grid;
  grid-template-columns: 96px 1fr 38px;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 4px 6px;
  border-radius: var(--radius-md);
  border: 1px solid transparent;
  background: transparent;
  cursor: pointer;
  transition: background 0.15s ease, border-color 0.15s ease;

  &:hover {
    background: var(--surface-hover);
  }

  &.is-selected {
    background: var(--surface-reading-current);
    border-color: var(--border-focus);
  }

  &__label {
    font-size: 12px;
    color: var(--text-primary);
    text-align: left;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  &__grid {
    display: grid;
    grid-template-columns: repeat(12, 1fr);
    gap: 3px;
  }

  &__count {
    font-size: 12px;
    font-weight: 600;
    text-align: right;
    font-variant-numeric: tabular-nums;
    color: var(--status-danger);

    &.is-cool {
      color: var(--brand-on-surface);
    }
  }
}

.matrix-cell {
  display: block;
  height: 11px;
  border-radius: 3px;

  &.is-empty {
    background: var(--border-divider);
  }
  &.is-hot-low {
    background: color-mix(in srgb, var(--brand-primary) 24%, transparent);
  }
  &.is-hot-mid {
    background: var(--brand-primary);
  }
  &.is-hot-high {
    background: var(--status-warning);
  }
  &.is-hot-peak {
    background: var(--status-danger);
  }
  &.is-cool-low {
    background: color-mix(in srgb, var(--brand-primary) 20%, transparent);
  }
  &.is-cool-mid {
    background: color-mix(in srgb, var(--brand-primary) 48%, transparent);
  }
  &.is-cool-high {
    background: var(--status-info);
  }
}

.evolution-loading {
  flex: 1 0 auto;
  min-height: 280px;
  border-radius: var(--radius-lg);
}

.evolution-empty {
  flex: 1 0 auto;
  display: flex;
  flex-direction: column;
  justify-content: center;
  min-height: 280px;
  padding: 28px 20px;
  border-radius: var(--radius-lg);
}

.hero-split {
  flex: 1 0 auto;
  min-height: 0;
  display: grid;
  grid-template-columns: minmax(0, 7fr) minmax(0, 5fr);
  gap: 14px;
  align-items: stretch;
  transition: opacity 0.2s ease;

  &.is-refreshing {
    opacity: 0.72;
  }

  @media (max-width: 1080px) {
    grid-template-columns: 1fr;
  }
}

.hero-panel {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 18px;
  border-radius: var(--radius-lg);
  min-width: 0;

  &__head {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 8px;

    h2 {
      margin: 0;
      font-size: 15px;
      font-weight: 700;
      color: var(--text-primary);
    }

    small {
      font-size: 12px;
      color: var(--text-muted);
    }
  }
}

.thermal-legend {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  font-size: 12px;
  color: var(--text-secondary);

  span {
    display: inline-flex;
    align-items: center;
    gap: 5px;
  }
}

.dot {
  display: inline-block;
  width: 8px;
  height: 8px;
  border-radius: 50%;

  &.is-danger {
    background: var(--status-danger);
  }
  &.is-warning {
    background: var(--status-warning);
  }
  &.is-brand {
    background: var(--brand-primary);
  }
}

.hotspot-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.hotspot-chip {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 11px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-control);
  color: var(--text-secondary);
  font-size: 12px;
  cursor: pointer;

  &.is-active {
    color: var(--text-primary);
    font-weight: 600;
  }

  small {
    color: var(--text-muted);
    font-variant-numeric: tabular-nums;
  }
}

.stage-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;

  &__info {
    min-width: 0;
  }

  &__tags {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 6px;
  }

  h3 {
    margin: 6px 0 0;
    font-size: 16px;
    font-weight: 700;
    color: var(--text-primary);
    line-height: 1.35;
  }
}

.meta-chip {
  display: inline-flex;
  padding: 2px 8px;
  border-radius: var(--radius-sm);
  font-size: 12px;
  color: var(--text-secondary);
  background: var(--surface-glass-inset);
  border: 1px solid var(--border-subtle);
}

.tone-pill {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: var(--radius-pill);
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;

  &.is-brand {
    background: var(--brand-selected);
    color: var(--brand-on-surface);
  }
  &.is-info {
    background: var(--status-info-soft);
    color: var(--status-info);
  }
  &.is-success {
    background: var(--status-success-soft);
    color: var(--status-success);
  }
  &.is-warning {
    background: var(--status-warning-soft);
    color: var(--status-warning);
  }
  &.is-danger {
    background: var(--status-danger-soft);
    color: var(--status-danger);
  }
}

.stage-block {
  display: grid;
  gap: 6px;

  &__head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    font-size: 12px;
    color: var(--text-muted);

    small {
      color: var(--text-secondary);
      font-variant-numeric: tabular-nums;
    }
  }
}

.phrase-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.phrase-chip {
  padding: 4px 10px;
  border-radius: var(--radius-md);
  font-size: 12px;
  color: var(--text-primary);
  background: var(--surface-glass-control);
  border: 1px solid var(--border-subtle);
  line-height: 1.45;
}

.node-canvas {
  flex: 1;
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: 14px;
  border-radius: var(--radius-lg);
  border: 1px solid var(--border-glass-edge);
  background-image: radial-gradient(color-mix(in srgb, var(--brand-primary) 16%, transparent) 1px, transparent 1px);
  background-size: 16px 16px;
}

.flow-node {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 12px;
  border-radius: var(--radius-md);

  &__bar {
    width: 4px;
    height: 30px;
    border-radius: var(--radius-pill);
    flex-shrink: 0;

    &.is-brand {
      background: var(--brand-primary);
    }
    &.is-info {
      background: var(--status-info);
    }
    &.is-success {
      background: var(--status-success);
    }
    &.is-warning {
      background: var(--status-warning);
    }
    &.is-danger {
      background: var(--status-danger);
    }
  }

  &__copy {
    flex: 1;
    min-width: 0;
    display: grid;
    gap: 2px;

    strong {
      font-size: 13px;
      font-weight: 600;
      color: var(--text-primary);
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }

    small {
      font-size: 12px;
      color: var(--text-muted);
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }
  }
}

.node-connector {
  display: flex;
  justify-content: center;
  padding: 2px 0;

  svg {
    width: 32px;
    height: 20px;
  }
}

.stream-dash {
  stroke-dasharray: 5 9;
  animation: evolution-stream 1.1s linear infinite;
}

@keyframes evolution-stream {
  to {
    stroke-dashoffset: -28;
  }
}

@media (prefers-reduced-motion: reduce) {
  .stream-dash {
    animation: none;
  }
}

.race-box {
  padding: 12px 14px;
  border-radius: var(--radius-lg);
  border: 1px solid var(--border-glass-edge);
  display: grid;
  gap: 8px;

  &__head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    font-size: 12px;
    font-weight: 600;
    color: var(--text-secondary);
  }
}

.race-trigger {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: 0;
  background: transparent;
  color: var(--brand-on-surface);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;

  &:hover {
    text-decoration: underline;
  }
}

.race-bars {
  display: grid;
  gap: 8px;
}

.race-bar {
  display: grid;
  gap: 4px;

  &__meta {
    display: flex;
    justify-content: space-between;
    font-size: 12px;
    color: var(--text-muted);
    font-variant-numeric: tabular-nums;

    strong {
      color: var(--text-secondary);
      font-weight: 600;

      &.is-success {
        color: var(--status-success);
      }
    }

    span.is-brand {
      color: var(--brand-on-surface);
      font-weight: 600;
    }
  }

  &__track {
    height: 7px;
    border-radius: var(--radius-pill);
    background: var(--border-divider);
    overflow: hidden;
  }

  &__fill {
    height: 100%;
    border-radius: var(--radius-pill);
    transition: width 0.8s cubic-bezier(0.22, 1, 0.36, 1);

    &.is-hot {
      background: linear-gradient(90deg, var(--status-warning), var(--status-danger));
    }

    &.is-cool {
      background: linear-gradient(90deg, var(--brand-primary), var(--brand-hover), var(--status-info));
      transition-duration: 0.28s;
    }
  }
}
</style>
