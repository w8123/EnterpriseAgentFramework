<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { Refresh } from '@element-plus/icons-vue'
import PageHeader from '@/components/common/PageHeader.vue'
import AppDialog from '@/components/common/AppDialog.vue'
import {
  LiquidGlassButton, LiquidGlassNotice, LiquidGlassPage, LiquidGlassSelect,
} from '@/components/common/liquid-glass'
import {
  getFlowEvolutionOverview, updateFlowEvolutionAutoDraft,
  type EvolutionOverview, type EvolutionProjectSetting,
} from '@/api/flowEvolution'
import { useCatalogQuery } from '@/composables/useCatalogQuery'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import {
  hasPlatformResourcePermission, PLATFORM_PERMISSION_AGENT_PUBLISH, PLATFORM_PERMISSION_WORKFLOW_PUBLISH,
} from '@/auth/platformAccess'
import { EVOLUTION_PERIOD_OPTIONS, formatLatencySec, type Group } from './evolutionModel'
import { reviewError } from './sopReview'
import EvolutionWorkspace from './EvolutionWorkspace.vue'

const catalog = useCatalogQuery('evolution', ['days', 'system', 'agent'])
const days = computed(() => EVOLUTION_PERIOD_OPTIONS.find(opt => String(opt.value) === catalog.filters.value.days)?.value ?? 30)
const projectCode = computed(() => catalog.filters.value.system)
const agentId = computed(() => catalog.filters.value.agent)
const user = computed(() => platformSessionUser.value?.userId)
const loading = ref(true)
const loadError = ref('')
const overview = ref<EvolutionOverview>()
const projects = ref<EvolutionProjectSetting[]>([])
const project = computed(() => overview.value?.projects.find(p => p.projectCode === projectCode.value))
const unknownProject = computed(() => !!projectCode.value && !projects.value.some(p => p.projectCode === projectCode.value))
const agentLabel = computed(() => overview.value?.hotspots.find(h => h.agentId === agentId.value &&
  (!projectCode.value || h.projectCode === projectCode.value))?.agentName || agentId.value)
const policyOpen = ref(false)
const policyBusy = ref(false)
const policyError = ref('')
const notice = ref('')
const refreshId = ref(0)
const group = ref<Group>('all')
const keyword = ref('')
let controller: AbortController | undefined

function canAccess(permission: string, code: string): boolean {
  return hasPlatformResourcePermission(platformSessionUser.value?.permissionGrants, permission, 'PROJECT', null, code)
}
const canSetPolicy = computed(() => !!project.value &&
  canAccess(PLATFORM_PERMISSION_AGENT_PUBLISH, project.value.projectCode) &&
  canAccess(PLATFORM_PERMISSION_WORKFLOW_PUBLISH, project.value.projectCode))

function change(field: 'system' | 'days' | 'agent', value: string) {
  catalog.draft[field] = value
  if (field === 'system') catalog.draft.agent = ''
  void catalog.applyFields(['system', 'days', 'agent'], [
    'evolutionItem', 'evolutionWorkflow', 'evolutionNode', 'evolutionRevision', 'evolutionExperiment', 'evolutionSuggestion', 'evolutionFromStudio',
  ])
}

async function reload(force = false) {
  controller?.abort()
  const current = controller = new AbortController()
  refreshId.value++
  loading.value = true
  loadError.value = notice.value = policyError.value = ''
  policyOpen.value = policyBusy.value = false
  try {
    const { data } = await getFlowEvolutionOverview({
      days: days.value, projectCode: projectCode.value || undefined, refresh: force || undefined,
    }, current.signal)
    if (current.signal.aborted) return
    if (data.days !== days.value || (projectCode.value && data.projects.some(p => p.projectCode !== projectCode.value))) {
      throw new Error('返回的统计范围已变化，请重新加载。')
    }
    if (!Array.isArray(data.sopSuggestions) || data.projects.some(p => typeof p.autoDraftReadonlyFlows !== 'boolean')) {
      throw new Error('流程改进数据不完整，请刷新后重试。')
    }
    overview.value = data
    const indexed = new Map((projectCode.value ? projects.value : []).map(p => [p.projectCode, p]))
    for (const p of data.projects) indexed.set(p.projectCode, p)
    projects.value = Array.from(indexed.values())
  } catch (cause) {
    if (!current.signal.aborted) loadError.value = reviewError(cause)
  } finally {
    if (!current.signal.aborted) loading.value = false
  }
}

async function savePolicy() {
  const target = project.value
  if (!target || !policyOpen.value || policyBusy.value || policyError.value || !canSetPolicy.value || loading.value) return
  const active = controller
  policyBusy.value = true
  const next = !target.autoDraftReadonlyFlows
  try {
    const { data } = await updateFlowEvolutionAutoDraft(target.projectCode, next)
    if (active?.signal.aborted || target !== project.value) return
    if (data.projectCode !== target.projectCode || data.autoDraftReadonlyFlows !== next) {
      throw new Error('未能核对项目策略，请刷新确认。')
    }
    target.autoDraftReadonlyFlows = next
    policyOpen.value = false
    notice.value = (target.name || target.projectCode) + (next ? '已开启自动生成只读草稿。' : '已停止自动生成草稿。')
  } catch (cause) {
    if (!active?.signal.aborted) policyError.value = reviewError(cause)
  } finally {
    if (!active?.signal.aborted) policyBusy.value = false
  }
}

watch([days, projectCode, agentId, user, platformSessionId], ([, , , owner, session], [, , , before, previousSession]) => {
  if (before !== owner || previousSession !== session) projects.value = []
  group.value = 'all'
  keyword.value = ''
  overview.value = undefined
  void reload()
}, { immediate: true })
onBeforeUnmount(() => controller?.abort())
</script>

<template>
  <LiquidGlassPage scrollable class="evolution-page">
    <PageHeader variant="overview" presentation="plain" action-presentation="inline" tag-placement="title"
      domain="governance" title="流程改进" description="从助手的实际运行中发现问题，核对已有流程或提炼新流程。">
      <template #actions>
        <LiquidGlassSelect :model-value="projectCode" source="wallpaper" class="system-select" clearable filterable
          aria-label="业务系统" dropdown-title="业务系统" placeholder="全部业务系统"
          @update:model-value="(val: unknown) => change('system', String(val || ''))">
          <el-option v-if="unknownProject"
            :label="projectCode" :value="projectCode" />
          <el-option v-for="p in projects" :key="p.projectCode" :label="p.name || p.projectCode" :value="p.projectCode" />
        </LiquidGlassSelect>
        <LiquidGlassSelect :model-value="days" source="wallpaper" class="period-select" dropdown-title="统计周期"
          aria-label="统计周期" @update:model-value="(val: unknown) => change('days', String(val))">
          <el-option v-for="opt in EVOLUTION_PERIOD_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
        </LiquidGlassSelect>
        <LiquidGlassButton v-if="project && !loadError" source="wallpaper" :disabled="loading || policyBusy"
          @click="policyOpen = true">项目策略 · {{ project.autoDraftReadonlyFlows ? '自动起草' : '人工起草' }}</LiquidGlassButton>
        <LiquidGlassButton source="wallpaper" :icon="Refresh" :loading="loading" :disabled="loading || policyBusy"
          @click="reload(true)">刷新</LiquidGlassButton>
      </template>
    </PageHeader>
    <LiquidGlassNotice v-if="loadError" source="wallpaper" type="error" title="流程改进数据加载失败" :description="loadError">
      <template #actions><LiquidGlassButton @click="reload(true)">重试</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <div v-else-if="loading" v-loading="loading" class="loading" role="status">正在核对运行样本…</div>
    <template v-else-if="overview">
      <div class="scope-line">
        <span v-if="agentId" class="restriction">当前助手 · {{ agentLabel }}
          <LiquidGlassButton size="small" link @click="change('agent', '')">查看全部助手</LiquidGlassButton>
        </span>
        <details>
          <summary>{{ project?.name || projectCode || '全部业务系统' }} · 近 {{ days }} 天 · {{ overview.truncated ? '最近 ' : '' }}{{ overview.totalConversations }} 轮嵌入对话 · 取样说明</summary>
          <p>按授权项目取样{{ overview.sampleLimit ? '，最多 ' + overview.sampleLimit + ' 轮' : '' }}。{{ agentId ? '列表再按助手筛选。' : '' }}运行完成和直达交付都不能证明业务结果正确。执行经验按项目查询，不受周期限制。</p>
          <p>直达交付 {{ overview.directRuns }} 轮 · 其他业务推理 {{ overview.reasoningRuns }} 轮 · 运行失败 {{ overview.failedRuns }} 轮</p>
          <p v-if="overview.coverageRate != null && overview.directRuns + overview.reasoningRuns">
            已完成业务轮次中直达回答占 {{ overview.coverageRate }}%。两组请求可能不同，不能据此判断提速。
          </p>
          <details v-if="overview.dailyTrend.length">
            <summary>按天查看运行</summary>
            <table>
              <thead><tr><th>日期</th><th>总轮数</th><th>直达</th><th>失败</th><th>平均耗时</th></tr></thead>
              <tbody><tr v-for="day in overview.dailyTrend" :key="day.day">
                <td>{{ day.day }}</td><td>{{ day.totalRuns }}</td><td>{{ day.directRuns }}</td>
                <td>{{ day.failedRuns }}</td><td>{{ formatLatencySec(day.avgLatencyMs) }}</td>
              </tr></tbody>
            </table>
          </details>
        </details>
        <span v-if="notice" role="status">{{ notice }}</span>
      </div>
      <EvolutionWorkspace :key="refreshId" :overview="overview" :days="days" :project-code="projectCode"
        v-model:group="group" v-model:keyword="keyword"
        :agent-id="agentId" :can-access="canAccess" @refresh="reload(true)"
        @expand="change('days', '90')" @all-projects="change('system', '')" />
    </template>

    <AppDialog v-if="project && policyOpen" v-model="policyOpen" title="项目策略" width="min(480px, 94vw)"
      :close-on-click-modal="false" :close-on-press-escape="!policyBusy" :show-close="!policyBusy">
      <div class="policy">
        <strong>{{ project.name || project.projectCode }} · {{ project.autoDraftReadonlyFlows ? '自动起草' : '人工起草' }}</strong>
        <p>策略适用于此项目的全部助手。自动起草只为近 30 天出现至少 3 次、符合条件的单步只读调用生成待审草稿。已有草稿、已绑定和人工停用的流程不会自动恢复。</p>
        <p>发布流程和变更助手引用都要另行审核。关闭策略会保留已有草稿。</p>
        <p v-if="policyError" role="alert">{{ policyError }}</p>
        <p v-else-if="!canSetPolicy">调整策略需要该项目的助手和工作流发布权限。</p>
      </div>
      <template #footer>
        <LiquidGlassButton :disabled="policyBusy" @click="policyOpen = false">关闭</LiquidGlassButton>
        <LiquidGlassButton v-if="policyError" @click="reload(true)">刷新确认</LiquidGlassButton>
        <LiquidGlassButton v-else-if="canSetPolicy" type="primary" :loading="policyBusy" :disabled="policyBusy"
          @click="savePolicy">{{ project.autoDraftReadonlyFlows ? '确认关闭自动起草' : '确认自动生成只读草稿' }}</LiquidGlassButton>
      </template>
    </AppDialog>
  </LiquidGlassPage>
</template>

<style scoped lang="scss">
.evolution-page { display: flex; flex-direction: column; gap: var(--layout-section-gap); color: var(--text-primary); }
.system-select { width: min(200px, 80vw); }
.period-select { width: 126px; }
.loading { display: grid; place-items: center; min-height: 220px; }
.scope-line {
  display: flex; align-items: baseline; flex-wrap: wrap; gap: 8px 20px; flex: 0 0 auto; padding-inline: 4px;
  font-size: 13px; color: var(--wallpaper-ink-muted); line-height: 1.6;
  details { min-width: 0; overflow-wrap: anywhere; }
  summary { cursor: pointer; }
  table { width: 100%; border-collapse: collapse; font-variant-numeric: tabular-nums; }
  td, th { text-align: start; padding: 5px; border-bottom: 1px solid var(--border-divider); }
  p { margin: 6px 0; }
}
.restriction { font-weight: 600; overflow-wrap: anywhere; }
.policy { line-height: 1.7; overflow-wrap: anywhere; p { margin: 10px 0; } }
[role="alert"] { color: var(--status-danger); }
</style>
