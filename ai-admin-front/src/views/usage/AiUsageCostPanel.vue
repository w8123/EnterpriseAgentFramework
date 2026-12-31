<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { Coin } from '@element-plus/icons-vue'
import {
  LiquidGlassButton,
  LiquidGlassEmptyState,
  LiquidGlassNotice,
  LiquidGlassTable,
  LiquidGlassTabs,
} from '@/components/common/liquid-glass'
import { getAiCostReport, getAiDecisionRoutes, type AiDecisionRouteRow } from '@/api/mcp'
import type { AiCostLine } from '@/types/mcp'
import { costDimensions, formatCost, formatCount, formatTokens, type CostDimension } from './aiUsageView'
import { useMobileShell } from '@/utils/mobileShell'
import { canUseProjectPermission } from './usageAccess'
import { PLATFORM_PERMISSION_MODEL_MANAGE, PLATFORM_PERMISSION_MODEL_READ } from '@/auth/platformAccess'
import { useUsageReport } from './useUsageReport'

const props = defineProps<{ canReadPeople: boolean; days: number; projectCode?: string; refreshVersion?: number; asOf?: number }>()
const emit = defineEmits<{ systems: [codes: string[]] }>()
const { report, loading, loadError, load } = useUsageReport(props, (range, signal) =>
  getAiCostReport({ ...range, asOf: props.asOf }, signal),
)
const { report: routes, loadError: routeError, load: reloadRoutes } = useUsageReport(props, (range, signal) =>
  getAiDecisionRoutes({ ...range, asOf: props.asOf }, signal),
)
watch(report, (result) => {
  if (result?.available && result.systemCodes) emit('systems', result.systemCodes)
})

const router = useRouter()
const isMobile = useMobileShell()
const canEditPrices = computed(() => !isMobile.value &&
  canUseProjectPermission(PLATFORM_PERMISSION_MODEL_READ, props.projectCode) &&
  canUseProjectPermission(PLATFORM_PERMISSION_MODEL_MANAGE, props.projectCode))
const visibleDimensions = computed(() => costDimensions.filter(option => props.canReadPeople || option.value !== 'people'))
const dimension = ref<CostDimension>(props.canReadPeople ? 'people' : 'systems')
watch(() => props.canReadPeople, (allowed) => {
  if (!allowed && dimension.value === 'people') dimension.value = 'systems'
}, { flush: 'sync' })
const rows = computed<AiCostLine[]>(() => {
  const value = report.value
  if (!value) return []
  if (dimension.value === 'byDay') return [...value.byDay].reverse()
  return value[dimension.value]
})
const total = computed(() => report.value?.total)
const currency = computed(() => report.value?.currency)
const dimensionHint = computed(() => costDimensions.find((option) => option.value === dimension.value)?.hint ?? '')
const hasUsage = computed(() => Boolean(total.value?.calls))

function amountLabel(line?: AiCostLine) {
  if (!line) return '—'
  if (!line.amounts || typeof line.amounts !== 'object' || Array.isArray(line.amounts)) return '金额待核对'
  const entries = Object.entries(line.amounts)
  if (entries.some(([code, amount]) => !/^[A-Z]{3}$/.test(code) || !Number.isFinite(amount))) return '金额待核对'
  if (!entries.length) return '未填价格'
  const parts = entries.map(([code, amount]) => formatCost(amount, code))
  return parts.join(' · ') + (line.partialCost ? '（部分）' : '')
}

const routeLabels: Record<string, { label: string; hint: string }> = {
  REASONING: { label: '靠推理完成', hint: '模型自己查找并调用业务能力' },
  FLOW: { label: '走固定流程', hint: '命中已配置或沉淀的 Workflow' },
  CHAT: { label: '普通对话', hint: '没有调用业务能力' },
}
const routeRows = computed(() =>
  ['REASONING', 'FLOW', 'CHAT']
    .map((key) => routes.value?.find((row) => String(row.route).toUpperCase() === key))
    .filter((row): row is AiDecisionRouteRow => Boolean(row) && Number(row!.runs) > 0),
)

function formatLatency(ms: number) {
  const safe = Math.max(0, Number(ms) || 0)
  if (safe < 1000) return `${Math.max(1, Math.round(safe))} ms`
  return `${(safe / 1000).toFixed(1)} 秒`
}
</script>

<template>
  <div class="cost-panel">
    <p v-if="!isMobile" class="view-description">
      按当前模型单价估算 ReachAI 有用量记录的模型调用费用，调价会影响历史估算。员工自付的 Claude Code、Codex 等费用不计入。
    </p>

    <LiquidGlassNotice v-if="loadError" type="error" title="费用加载失败" :description="loadError">
      <template #actions><LiquidGlassButton :disabled="loading" @click="load">重试</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <LiquidGlassNotice
      v-else-if="report?.available && (currency === 'MIXED' || report.notice)"
      type="info"
      title="费用说明"
      :description="
        currency === 'MIXED' ? '多币种，未折算。各币种金额单列，按 Token 用量排序。' : report.notice || ''
      "
    />
    <LiquidGlassNotice
      v-if="report?.unpricedModels.length"
      type="warning"
      title="部分模型价格不完整"
      :description="`${report.unpricedModels.map((model) => model.name).join('、')} 存在未定价用量，${formatCount(report.unpricedTokens)} 个 Token 未纳入估算。${canEditPrices ? '到模型中心打开模型，在「价格」里填写每百万 Token 的价格。' : ''}`"
    >
      <template
        v-if="canEditPrices"
        #actions
      >
        <LiquidGlassButton @click="router.push('/model/instances')">去填价格</LiquidGlassButton>
      </template>
    </LiquidGlassNotice>

    <div v-if="report?.available && hasUsage" class="cost-summary" role="group" aria-label="费用合计">
      <div class="cost-summary__item">
        <span>估算费用</span>
        <strong>
          {{ amountLabel(total) }}
        </strong>
      </div>
      <div class="cost-summary__item">
        <span>Token</span>
        <strong>{{ formatTokens((total?.inputTokens ?? 0) + (total?.outputTokens ?? 0)) }}</strong>
        <small>
          输入 {{ formatTokens(total?.inputTokens ?? 0) }} · 输出 {{ formatTokens(total?.outputTokens ?? 0) }}
        </small>
      </div>
      <div class="cost-summary__item">
        <span>模型调用</span>
        <strong>{{ formatCount(total?.calls) }} 次</strong>
        <small>涉及 {{ formatCount(total?.runs) }} 次运行</small>
      </div>
    </div>

    <LiquidGlassTabs
      v-if="report && report.available && hasUsage"
      v-model="dimension"
      presentation="segmented"
      class="cost-tabs"
      aria-label="费用统计维度"
    >
      <el-tab-pane
        v-for="option in visibleDimensions"
        :key="option.value"
        :name="option.value"
        :label="option.label"
      />
    </LiquidGlassTabs>
    <p v-if="!isMobile && report && report.available && hasUsage" class="view-description">{{ dimensionHint }}</p>

    <div
      v-if="loading && !report"
      v-loading="true"
      class="cost-loading"
      element-loading-text="正在加载费用"
      role="status"
      aria-label="正在加载费用"
    />
    <LiquidGlassEmptyState
      v-else-if="report && (!report.available || !hasUsage)"
      compact
      :icon="Coin"
      :title="report.available ? '当前范围还没有模型用量' : '暂时看不到费用'"
      :description="
        report.available
          ? '员工在业务系统里对话、自动化任务运行或调用工作流后，这里会显示 Token 与费用统计。'
          : report.notice || ''
      "
    />
    <LiquidGlassTable
      v-else-if="report"
      :loading="loading"
      :empty="!rows.length"
      source="backdrop"
      presentation="collection"
      class="usage-data-table"
    >
      <el-table :data="rows" empty-text=" " row-key="key">
        <el-table-column
          :label="costDimensions.find((option) => option.value === dimension)?.column"
          min-width="180"
        >
          <template #default="{ row }">
            <div class="cell-stack">
              <strong>{{ row.name }}</strong>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="估算费用" min-width="130" align="right">
          <template #default="{ row }">
            <span :class="{ muted: !Object.keys(row.amounts || {}).length }">
              {{ amountLabel(row) }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="输入 Token" min-width="120" align="right">
          <template #default="{ row }">{{ formatTokens(row.inputTokens) }}</template>
        </el-table-column>
        <el-table-column label="输出 Token" min-width="120" align="right">
          <template #default="{ row }">{{ formatTokens(row.outputTokens) }}</template>
        </el-table-column>
        <el-table-column label="模型调用" min-width="100" align="right">
          <template #default="{ row }">{{ formatCount(row.calls) }}</template>
        </el-table-column>
      </el-table>
    </LiquidGlassTable>

    <LiquidGlassNotice v-if="routeError" type="warning" title="推理与流程统计加载失败" :description="routeError">
      <template #actions><LiquidGlassButton @click="reloadRoutes">重试</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <section v-if="routeRows.length" class="route-summary" aria-label="推理与流程">
      <header>
        <strong>推理与流程</strong>
        <small v-if="!isMobile">按系统内助手完成请求的方式对比平均耗时和 Token。</small>
      </header>
      <div class="route-summary__grid">
        <article v-for="row in routeRows" :key="row.route" class="route-summary__item">
          <span>{{ routeLabels[String(row.route).toUpperCase()]?.label || row.route }}</span>
          <strong>{{ formatCount(Number(row.runs)) }} 次</strong>
          <small>
            平均 {{ formatLatency(Number(row.avgLatencyMs)) }} · {{ formatTokens(Number(row.avgTokens)) }} Token
          </small>
          <small>{{ routeLabels[String(row.route).toUpperCase()]?.hint }}</small>
        </article>
      </div>
    </section>
  </div>
</template>

<style scoped lang="scss">
.cost-panel {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 12px;
  min-width: 0;
}
.view-description {
  margin: 0;
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.6;
}
.cost-summary {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 180px), 1fr));
  gap: 12px;
}
.cost-summary__item {
  display: grid;
  align-content: start;
  gap: 4px;
  padding: 12px 14px;
  border: 1px solid var(--border-divider);
  border-radius: 12px;
  min-width: 0;
}
.cost-summary__item span {
  color: var(--text-secondary);
  font-size: 12px;
}
.cost-summary__item strong {
  color: var(--text-primary);
  font-size: 20px;
  font-weight: 650;
  font-variant-numeric: tabular-nums;
}
.cost-summary__item small {
  color: var(--text-muted);
  font-size: 12px;
}
.cost-loading {
  min-height: 160px;
}
.cell-stack strong {
  color: var(--text-primary);
  font-weight: 600;
  overflow-wrap: anywhere;
}
.muted {
  color: var(--text-muted);
}

.route-summary {
  margin-block: 4px;
  padding: 12px 14px;
  border: 1px solid var(--border-divider);
  border-radius: 12px;

  header {
    display: flex;
    flex-direction: column;
    gap: 2px;

    small {
      color: var(--text-secondary);
    }
  }

  &__grid {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 180px), 1fr));
    gap: 12px;
    margin-top: 10px;
  }

  &__item {
    display: flex;
    flex-direction: column;
    gap: 2px;

    strong {
      font-size: 20px;
    }

    small {
      color: var(--text-secondary);
    }
  }
}
</style>
