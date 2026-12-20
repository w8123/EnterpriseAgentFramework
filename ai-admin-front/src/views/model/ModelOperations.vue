<script setup lang="ts">
import { ref, onMounted, computed } from 'vue'
import { ElMessage } from 'element-plus'
import { modelRequest } from '@/api/request'
import { getModelInstances } from '@/api/model'
import type { ModelInstance } from '@/types/model'
import { normalizeListPayload, unitLabel } from './modelCenterUi'
import PageHeader from '@/components/common/PageHeader.vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassPage, LiquidGlassButton } from '@/components/common/liquid-glass'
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
  edit.value = true
}
async function save() {
  if (saving.value) return
  saving.value = true
  try {
    await modelRequest.put('/catalog/governance', limit.value)
    ElMessage.success('已保存项目限额')
    edit.value = false
    await load()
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
      description="按上游实际请求计量，费用按调用时单价估算。未定价、未返回用量的请求单独标记。"
      domain="platform"
      variant="overview"
      presentation="plain"
    >
      <template #actions>
        <LiquidGlassButton @click="load">刷新</LiquidGlassButton>
        <LiquidGlassButton type="primary" @click="open(project)">设置项目限额</LiquidGlassButton>
      </template>
    </PageHeader>
    <div v-loading="busy" class="ledger">
      <p v-if="error" role="alert">{{ error }}</p>
      <div class="filters">
        <el-select v-model="days" aria-label="统计时间" @change="load"
          ><el-option
            v-for="d in [1, 7, 30, 90]"
            :key="d"
            :value="d"
            :label="d === 1 ? '今天' : '近 ' + d + ' 天'"
        /></el-select>
        <el-select v-model="project" placeholder="全部项目" clearable filterable aria-label="筛选项目"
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
      <div class="table-scroll">
        <table>
          <thead>
            <tr>
              <th>实际实例 / 操作</th>
              <th>来源</th>
              <th>项目 / 别名</th>
              <th>请求组 / 尝试</th>
              <th>失败</th>
              <th>平均耗时</th>
              <th>输入 / 输出</th>
              <th>估算费用</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(r, i) in rows" :key="i">
              <td>
                {{ names[r.instanceId] || r.instanceId }}<small>{{ r.operation }}</small>
              </td>
              <td>{{ r.source }}</td>
              <td>
                {{ r.projectCode || '未归属' }}<small>{{ r.alias }}</small>
              </td>
              <td>{{ r.requests }} / {{ r.attempts }}</td>
              <td>{{ r.failures }}</td>
              <td>{{ Math.round(r.latency) }} ms</td>
              <td>{{ r.input ?? '—' }} / {{ r.output ?? '—' }} {{ unitLabel(r.unit) }}</td>
              <td>
                {{ r.cost == null ? '—' : r.currency + ' ' + r.cost
                }}<small v-if="r.unpriced">{{ r.unpriced }} 次未计价</small>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <el-empty v-if="!rows.length && !error" description="统计周期内没有调用记录" />
      <p>请求组按行去重。一次调用可能尝试多个模型，不跨行相加。这里与「AI 使用情况」的运行费用存在重叠。</p>
      <h3>项目限额</h3>
      <p v-if="!report.limits.length">尚未配置项目限额。可设置请求频率、并发数、每日调用量和每月预算。</p>
      <div v-for="l in report.limits" :key="l.projectCode" class="limit">
        <strong>{{ l.projectCode }}</strong
        ><span>{{ l.actionMode === 'BLOCK' ? '超限拦截' : '日志提醒' }}</span>
        <span>月预算 {{ l.monthlyBudget ? l.currency + ' ' + l.monthlyBudget : '不限' }}</span>
        <LiquidGlassButton @click="open(l.projectCode)">修改</LiquidGlassButton>
      </div>
    </div>
    <AppDrawer v-model="edit" title="设置项目限额" size="min(460px,100vw)">
      <p>0 表示不限。按已计量用量检查后续请求，月预算仅统计所选币种，未计价请求不扣减预算。</p>
      <el-form label-position="top" :disabled="saving" @submit.prevent>
        <el-form-item label="项目编码"
          ><el-input v-model.trim="limit.projectCode" placeholder="填写业务系统项目编码"
        /></el-form-item>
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
        <LiquidGlassButton type="primary" :loading="saving" :disabled="!limit.projectCode" @click="save"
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
.table-scroll {
  overflow: auto;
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
table {
  width: 100%;
  border-collapse: collapse;
  text-align: left;
  white-space: nowrap;
  font-size: 14px;
  font-variant-numeric: tabular-nums;
}
td,
th {
  padding: 14px;
  border-bottom: 1px solid var(--border-glass-edge);
}
small {
  display: block;
  margin-top: 5px;
}
p,
small,
th {
  color: var(--text-secondary);
  font-size: 13px;
}
h3 {
  margin: 28px 0 16px;
}
</style>
