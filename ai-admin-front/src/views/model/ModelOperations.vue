<script setup lang="ts">
import { ref, onMounted, computed } from 'vue'
import { ElMessage } from 'element-plus'
import { modelRequest } from '@/api/request'
import { getModelInstances } from '@/api/model'
import type { ModelInstance } from '@/types/model'
import { normalizeListPayload, unitLabel } from './modelCenterUi'
import PageHeader from '@/components/common/PageHeader.vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassPage, LiquidGlassButton, LiquidGlassNotice } from '@/components/common/liquid-glass'
const blank = () => ({
  projectCode: '',
  perMinute: 0,
  tokensPerMinute: 0,
  concurrentCalls: 0,
  dailyCalls: 0,
  monthlyBudget: 0,
  currency: 'CNY',
  actionMode: 'WARN',
})
type Limit = ReturnType<typeof blank>
type Row = {
  instanceId: string
  projectCode?: string
  alias?: string
  source: string
  operation: string
  requests: number
  attempts: number
  failures: number
  input?: number
  output?: number
  cost?: number
  currency?: string
  unit: string
  unpriced: number
  latency: number
}
const names = ref<Record<string, string>>({})
const report = ref<{ rows: Row[]; limits: Limit[] }>({ rows: [], limits: [] })
const days = ref(7)
const project = ref('')
const saving = ref(false)
const edit = ref(false)
const busy = ref(false)
const error = ref('')
const limit = ref(blank())
// ModelMeter keeps project codes and independent application IDs in one case-sensitive field.
const validTarget = computed(() => /^(?:[a-z0-9][a-z0-9_-]{0,95}|(?:AGENT|WORKFLOW):[A-Za-z0-9_-]{1,32})$/.test(limit.value.projectCode))
const independentLimit = computed(() => /^(AGENT|WORKFLOW):/.test(limit.value.projectCode))
const missingRequestLimit = computed(() => independentLimit.value && (limit.value.actionMode !== 'BLOCK'
  || !(limit.value.perMinute > 0 || limit.value.dailyCalls > 0)))
const originalTarget = ref('')
const duplicate = computed(() => originalTarget.value !== limit.value.projectCode
  && report.value.limits.some(row => row.projectCode === limit.value.projectCode))
const modelFilter = ref('')
const source = ref('')
const sources = computed(() => [...new Set(report.value.rows.map((row) => row.source))])
const rows = computed(() =>
  report.value.rows.filter(
    (row) =>
      (!project.value || row.projectCode === project.value) &&
      (!source.value || row.source === source.value) &&
      (!modelFilter.value || row.instanceId === modelFilter.value),
  ),
)
const overview = computed(() => {
  let attempts = 0,
    failures = 0,
    unpriced = 0
  const amounts: Record<string, number> = {}
  for (const row of rows.value) {
    attempts += row.attempts
    failures += row.failures
    unpriced += row.unpriced
    if (row.cost != null && row.currency)
      amounts[row.currency] = (amounts[row.currency] || 0) + Number(row.cost)
  }
  const cost = Object.entries(amounts)
    .map(([code, value]) => code + ' ' + value.toLocaleString('zh-CN', { maximumFractionDigits: 8 }))
    .join(' · ')
  return { attempts, failures, unpriced, cost }
})
const projects = computed(
  () =>
    [
      ...new Set([...report.value.rows, ...report.value.limits].map((r) => r.projectCode).filter(Boolean)),
    ] as string[],
)
let seq = 0
async function load() {
  const ticket = ++seq
  busy.value = true
  error.value = ''
  try {
    const [res, models] = await Promise.all([
      modelRequest.get('/catalog/governance', { params: { days: days.value } }),
      getModelInstances({ includeArchived: true }),
    ])
    if (ticket !== seq) return
    report.value = res.data
    names.value = Object.fromEntries(
      normalizeListPayload<ModelInstance>(models.data).map((i) => [i.id, i.name]),
    )
  } catch {
    if (ticket === seq) error.value = '读取模型用量失败，请核对全局模型管理权限及数据库升级状态。'
  } finally {
    if (ticket === seq) busy.value = false
  }
}
function open(code: string) {
  limit.value = {
    ...(report.value.limits.find((l) => l.projectCode === code) || { ...blank(), projectCode: code }),
  }
  originalTarget.value = code
  edit.value = true
}
async function save() {
  if (saving.value || !validTarget.value || missingRequestLimit.value || duplicate.value) return
  saving.value = true
  try {
    const submitted = { ...limit.value }
    await modelRequest.put('/catalog/governance', submitted)
    edit.value = false
    await load()
    const stored = report.value.limits.find(item => item.projectCode === submitted.projectCode)
    if (error.value || !stored || Object.keys(blank()).some(key => {
      const field = key as keyof Limit
      return typeof submitted[field] === 'number'
        ? Number(stored[field]) !== submitted[field] : stored[field] !== submitted[field]
    })) {
      ElMessage.warning('无法核实保存结果，请刷新限额列表后检查。')
    } else ElMessage.success('已保存限额')
  } finally {
    saving.value = false
  }
}
const fields = {
  perMinute: '每分钟请求',
  tokensPerMinute: '每分钟已用 Token',
  concurrentCalls: '并发数',
  dailyCalls: '每日请求',
  monthlyBudget: '每月预算',
}
onMounted(load)
</script>
<template>
  <LiquidGlassPage>
    <PageHeader
      title="用量与限额"
      description="按上游实际请求计量并核对项目和独立应用的调用频率、并发数与月度预算。未定价或未返回用量的请求单独标记。"
      domain="platform"
      variant="overview"
      presentation="plain"
    >
      <template #actions>
        <LiquidGlassButton @click="load">刷新</LiquidGlassButton>
        <LiquidGlassButton type="primary" @click="open(project)">设置限额</LiquidGlassButton>
      </template>
    </PageHeader>
    <div v-loading="busy" class="ledger">
      <LiquidGlassNotice v-if="error" type="error" title="用量与限额加载失败" :description="error" />
      <div class="filters">
        <el-select v-model="days" aria-label="统计时间" @change="load"
          ><el-option
            v-for="d in [1, 7, 30, 90]"
            :key="d"
            :value="d"
            :label="d === 1 ? '今天' : '近 ' + d + ' 天'"
        /></el-select>
        <el-select v-model="project" placeholder="全部项目和应用" clearable filterable aria-label="筛选项目或独立应用"
          ><el-option v-for="p in projects" :key="p" :value="p" :label="p"
        /></el-select>
        <el-select v-model="modelFilter" clearable filterable placeholder="全部实例" aria-label="筛选实例">
          <el-option v-for="(label, id) in names" :key="id" :value="id" :label="label" />
        </el-select>
        <el-select v-model="source" clearable placeholder="全部来源" aria-label="筛选来源">
          <el-option v-for="value in sources" :key="value" :value="value" :label="value" />
        </el-select>
      </div>
      <div class="overview">
        <div>
          <small>上游请求</small><strong>{{ overview.attempts.toLocaleString() }}</strong>
        </div>
        <div>
          <small>失败次数</small><strong>{{ overview.failures.toLocaleString() }}</strong>
        </div>
        <div>
          <small>未计价次数</small><strong>{{ overview.unpriced.toLocaleString() }}</strong>
        </div>
        <div>
          <small>已计价部分估算</small><strong>{{ overview.cost || '—' }}</strong>
        </div>
      </div>
      <el-table :data="rows" empty-text="统计周期内没有调用记录" class="quota-table">
        <el-table-column label="实际实例 / 操作" min-width="200">
          <template #default="{ row: r }">
            {{ names[r.instanceId] || r.instanceId }}<small>{{ r.operation }}</small>
          </template>
        </el-table-column>
        <el-table-column prop="source" label="来源" min-width="120" />
        <el-table-column label="项目或独立应用 / 别名" min-width="160">
          <template #default="{ row: r }">
            {{ r.projectCode || '未归属' }}<small v-if="r.alias">{{ r.alias }}</small>
          </template>
        </el-table-column>
        <el-table-column label="请求组 / 尝试" min-width="120">
          <template #default="{ row: r }">{{ r.requests }} / {{ r.attempts }}</template>
        </el-table-column>
        <el-table-column prop="failures" label="失败" width="90" />
        <el-table-column label="平均耗时" min-width="110">
          <template #default="{ row: r }">{{ Math.round(r.latency) }} ms</template>
        </el-table-column>
        <el-table-column label="输入 / 输出" min-width="160">
          <template #default="{ row: r }">{{ r.input ?? '—' }} / {{ r.output ?? '—' }} {{ unitLabel(r.unit) }}</template>
        </el-table-column>
        <el-table-column label="估算费用" min-width="140">
          <template #default="{ row: r }">
            {{ r.cost == null ? '—' : r.currency + ' ' + r.cost
            }}<small v-if="r.unpriced">{{ r.unpriced }} 次未计价</small>
          </template>
        </el-table-column>
      </el-table>
      <p class="ledger-hint">请求组按行去重；一次调用若回退尝试多个实例，不跨行重复相加。</p>
      <h3>项目和独立应用限额</h3>
      <p v-if="!report.limits.length">尚未配置限额。可设置请求频率、并发数、每日调用量和每月预算。</p>
      <div v-for="l in report.limits" :key="l.projectCode" class="limit">
        <strong>{{ l.projectCode }}</strong
        ><span>{{ l.actionMode === 'BLOCK' ? '超限拦截' : '日志提醒' }}</span>
        <span>月预算 {{ l.monthlyBudget ? l.currency + ' ' + l.monthlyBudget : '不限' }}</span>
        <LiquidGlassButton @click="open(l.projectCode)">修改</LiquidGlassButton>
      </div>
    </div>
    <AppDrawer v-model="edit" title="设置限额" size="min(460px,100vw)">
      <p>0 表示不限。按已计量用量检查后续请求，月预算仅统计所选币种，未计价请求不扣减预算。</p>
      <el-form label-position="top" :disabled="saving" @submit.prevent>
        <el-form-item label="项目编码或独立应用">
          <el-input v-model.trim="limit.projectCode" aria-label="限额对象" placeholder="项目编码、AGENT:应用ID 或 WORKFLOW:应用ID" />
          <small>独立应用按稳定 ID 单独计费。填写 AGENT:&lt;id&gt; 或 WORKFLOW:&lt;id&gt;，保留 ID 的大小写。</small>
          <span v-if="limit.projectCode && !validTarget" role="alert">请核对项目编码，或使用大写前缀及 1 至 32 位应用 ID（字母、数字、下划线或短横线）。</span>
          <el-button v-if="duplicate" link type="primary" @click="open(limit.projectCode)">该对象已有限额，读取后修改</el-button>
        </el-form-item>
        <p v-if="independentLimit" role="note">
          独立应用调用模型需选择「拦截调用」（BLOCK），每分钟请求或每日请求至少一项须为正数。未配置或仅记录警告（WARN）均无法调用模型。部分供应商不返回 Token，可在请求次数限额上叠加每分钟 Token 上限和月预算，预算币种需与模型计价币种一致。
        </p>
        <el-form-item v-for="(label, k) in fields" :key="k" :label="label"
          ><el-input-number v-model="limit[k]" :min="0" :precision="k === 'monthlyBudget' ? 4 : 0"
        /></el-form-item>
        <el-form-item label="预算币种"
          ><el-radio-group v-model="limit.currency"
            ><el-radio-button value="CNY">人民币</el-radio-button
            ><el-radio-button value="USD">美元</el-radio-button></el-radio-group
          ></el-form-item
        >
        <el-form-item label="超限策略"
          ><el-radio-group v-model="limit.actionMode"
            ><el-radio-button value="WARN">记录警告日志</el-radio-button
            ><el-radio-button value="BLOCK">拦截调用</el-radio-button></el-radio-group
          ></el-form-item
        >
        <LiquidGlassButton type="primary" :loading="saving" :disabled="!validTarget || missingRequestLimit || duplicate" @click="save"
          >保存限额</LiquidGlassButton
        >
      </el-form>
    </AppDrawer>
  </LiquidGlassPage>
</template>
<style scoped>
.overview {
  display: grid;
  gap: 12px;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 180px), 1fr));
  margin: 16px 0;
}
.overview > div {
  display: grid;
  gap: 6px;
  padding: 16px;
  background: var(--surface-glass-inset);
  border: 1px solid var(--border-glass-edge);
  border-radius: var(--radius-md);
}
.overview strong {
  font-size: 20px;
  line-height: 1.4;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
.ledger {
  padding: 18px;
  background: var(--surface-glass-frost);
  border-radius: var(--radius-lg);
  overflow: auto;
  min-height: 0;
}
.filters,
.limit {
  display: flex;
  gap: 16px;
  align-items: center;
  flex-wrap: wrap;
  margin-bottom: 16px;
}
.filters > * {
  max-width: 200px;
}
small {
  display: block;
  margin-top: 5px;
}
p,
small {
  color: var(--text-secondary);
  font-size: 13px;
}
h3 {
  margin: 28px 0 16px;
}
</style>
