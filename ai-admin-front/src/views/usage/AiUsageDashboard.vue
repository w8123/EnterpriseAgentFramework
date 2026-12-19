<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { LiquidGlassButton, LiquidGlassTabs } from '@/components/common/liquid-glass'
import { PLATFORM_PERMISSION_AGENT_READ } from '@/auth/platformAccess'
import type { AiUsageReport, EvidenceKind, EvidenceSelection } from '@/types/mcp'
import { canUseProjectPermission } from './usageAccess'
import { completionRate, formatCount } from './aiUsageView'
import AiUsageEvidence from './AiUsageEvidence.vue'

const props = defineProps<{ report: AiUsageReport }>()
defineEmits<{ system: [code: string] }>()
const router = useRouter()
const series = ref<'people' | 'runs' | 'calls'>('people')
const selected = ref<number>()
const evidence = ref<EvidenceSelection | null>(null)
const point = computed(() => props.report.trend[selected.value ?? props.report.trend.length - 1])
const peak = computed(() => Math.max(0, ...props.report.trend.map(row => row[series.value])))
const available = computed(() => props.report.embedIncluded || series.value !== 'runs')
const chatSummary = computed(() => {
  const stats = props.report.outcomes
  const labels = [
    ['完成', stats.completed], ['失败', stats.failed], ['超时', stats.timedOut], ['取消', stats.cancelled],
  ] as const
  const counts = labels.filter(([, n]) => n > 0).map(([label, n]) => label + ' ' + formatCount(n)).join(' · ')
  const ongoing = stats.running + stats.suspended
  const status = ongoing ? `运行中 ${stats.running} 轮、等待中 ${stats.suspended} 轮未计入完成率。` : ''
  return [`已结束对话完成率 ${completionRate(stats)}`, counts, status].filter(Boolean).join(' · ')
})
const unit = computed(() => ({ people: '人', runs: '轮', calls: '次' })[series.value])
const issues = computed(() => {
  const { outcomes, embedIncluded, summary, assistantFailed } = props.report
  return [
    { kind: 'CHAT', title: '对话失败或超时', count: embedIncluded ? outcomes.failed + outcomes.timedOut : null },
    { kind: 'CALL', title: '外部工具调用失败', count: summary.toolFailedCalls },
    { kind: 'ASSISTANT', title: '系统内助手调用失败', count: assistantFailed },
    { kind: 'APPROVAL', title: '审批后执行失败', count: summary.approvals.failed },
  ] satisfies { kind: EvidenceKind; title: string; count: number | null }[]
})

watch(() => props.report, () => { selected.value = undefined })
function focusDay(event: KeyboardEvent, index: number) {
  const group = (event.currentTarget as HTMLElement).parentElement
  const next = Math.max(0, Math.min(props.report.trend.length - 1, index))
  group?.querySelectorAll('button')[next]?.focus()
}
function goToEvolution() {
  const { days, projectCode } = props.report
  void router.push({ path: '/evolution', query: { evolutionDays: days, evolutionSystem: projectCode || undefined } })
}
</script>

<template>
  <div class="usage-dashboard">
    <section class="trend" aria-label="每日使用趋势">
      <header>
        <h3>每日趋势</h3>
        <LiquidGlassTabs v-model="series" presentation="segmented" aria-label="趋势指标">
          <el-tab-pane name="people" label="活跃人数" />
          <el-tab-pane name="runs" label="对话轮数" />
          <el-tab-pane name="calls" label="外部调用" />
        </LiquidGlassTabs>
      </header>
      <template v-if="available && point">
        <div class="reading" aria-live="polite">
          <span>{{ point.day }}</span>
          <strong>{{ formatCount(point[series]) }} {{ unit }}</strong>
          <span>单日最高 {{ formatCount(peak) }} {{ unit }}</span>
        </div>
        <div class="plot" role="group" aria-label="按日期查看用量，左右方向键切换">
          <button v-for="(day, index) in report.trend" :key="day.day" type="button"
            :aria-label="day.day + '，' + day[series] + unit"
            :aria-pressed="point === day" :tabindex="point === day ? 0 : -1"
            @mouseenter="selected = index" @focus="selected = index" @click="selected = index"
            @keydown.left.prevent="focusDay($event, index - 1)" @keydown.right.prevent="focusDay($event, index + 1)">
            <span :style="{ height: (day[series] / (peak || 1) * 100) + '%' }" :class="{ zero: !day[series] }" />
          </button>
        </div>
        <div class="dates">
          <span>{{ report.trend[0]?.day.slice(5) }}</span>
          <span>{{ report.trend[Math.floor(report.trend.length / 2)]?.day.slice(5) }}</span>
          <span>{{ report.trend[report.trend.length - 1]?.day.slice(5) }}</span>
        </div>
      </template>
      <p v-else>{{ available ? '当前范围暂无使用记录' : '系统内对话未纳入统计' }}</p>
    </section>
    <section class="issues" aria-label="失败记录">
      <header><h3>失败记录</h3><small>点击次数查看明细</small></header>
      <button v-for="item in issues" :key="item.kind" class="issue" :disabled="!item.count"
        @click="evidence = { kind: item.kind, title: item.title, failures: true }">
        <span>{{ item.title }}</span>
        <strong>{{ item.count == null ? '—' : formatCount(item.count) }}<span v-if="item.count"> ›</span></strong>
      </button>
    </section>
    <div class="context">
      <p v-if="report.embedIncluded && report.summary.embedRuns">
        {{ chatSummary }}
      </p>
      <p v-if="report.unlinkedAccounts || report.unattributedCalls">
        <template v-if="report.unlinkedAccounts">活跃人数中有 {{ formatCount(report.unlinkedAccounts) }} 个未关联员工的账号，按账号单独计数。</template>
        <template v-if="report.unattributedCalls">另有 {{ formatCount(report.unattributedCalls) }} 次调用无法关联员工，已计入调用量。</template>
      </p>
    </div>
    <section class="systems">
      <header>
        <h3>业务系统分布</h3>
        <LiquidGlassButton v-if="canUseProjectPermission(PLATFORM_PERMISSION_AGENT_READ, report.projectCode)"
          link type="primary" @click="goToEvolution">前往流程进化</LiquidGlassButton>
      </header>
      <p v-if="!report.systemUsage.length">当前范围暂无{{ report.embedIncluded ? '' : '可查看的' }}使用记录。可切换统计周期或业务系统。</p>
      <div v-else class="system-table">
        <table>
          <thead><tr><th>业务系统</th><th>活跃人数</th><th>对话轮数</th><th>外部工具调用</th><th>系统内助手调用</th><th>写操作审批</th><th>执行失败</th></tr></thead>
          <tbody>
            <tr v-for="row in report.systemUsage" :key="row.projectCode || ''">
              <th scope="row">
                <button v-if="row.projectCode && !report.projectCode" class="filter" :title="'只看' + row.name"
                  @click="$emit('system', row.projectCode)">{{ row.name }}</button>
                <span v-else>{{ row.name }}</span>
              </th>
              <td>{{ formatCount(row.people) }}</td><td>{{ report.embedIncluded ? formatCount(row.runs) : '—' }}</td>
              <td>{{ formatCount(row.calls) }}</td><td>{{ formatCount(row.assistantCalls) }}</td>
              <td>{{ formatCount(row.approvals.submitted) }}</td>
              <td><button v-if="row.approvals.failed" class="filter"
                @click="evidence = { kind: 'APPROVAL', title: row.name + ' · 审批后执行失败', failures: true, projectCode: row.projectCode || undefined, unassigned: !row.projectCode }"
              >{{ formatCount(row.approvals.failed) }}</button><span v-else>0</span></td>
            </tr>
          </tbody>
        </table>
      </div>
      <p v-if="report.systemUsage.length">同一员工跨系统使用时，概览只计一人。一轮对话可能触发多次助手调用。写入结果以审批记录为准。</p>
    </section>
    <AiUsageEvidence v-model="evidence" :report="report" />
  </div>
</template>

<style scoped lang="scss">
.usage-dashboard {
  display: grid;
  grid-template-columns: minmax(0, 1.85fr) minmax(280px, 1fr);
  column-gap: 28px;
  row-gap: 14px;
  font-variant-numeric: tabular-nums;
  color: var(--text-primary);
}
section { min-width: 0; }
header, .reading, .dates, .issue {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
header { flex-wrap: wrap; min-height: 36px; margin-block-end: 10px; }
h3 { margin: 0; font-size: 16px; font-weight: 650; }
small, p, .reading, .dates { color: var(--text-secondary); font-size: 12px; line-height: 1.65; }
p { margin: 0; }
.reading { justify-content: flex-start; gap: 12px; flex-wrap: wrap; }
.reading strong { font-size: 16px; color: var(--text-primary); }
.reading span:last-child { margin-inline-start: auto; }
button { font: inherit; color: inherit; background: none; border: 0; padding: 0; cursor: pointer; }
button:focus-visible { outline: 2px solid var(--brand-primary); outline-offset: 2px; }
.plot {
  display: flex;
  height: 104px;
  margin-block: 8px 4px;
  border-block: 1px solid var(--border-divider);
  background: linear-gradient(transparent calc(50% - .5px), var(--border-divider) 50%, transparent calc(50% + .5px));
}
.plot button { flex: 1; min-width: 0; display: flex; align-items: end; justify-content: center; }
.plot button[aria-pressed="true"] { background: var(--surface-reading-hover); }
.plot span {
  flex: 0 0 74%;
  max-width: 34px;
  min-height: 3px;
  background: var(--brand-primary);
  opacity: .55;
  border-radius: 4px 4px 0 0;
}
.plot .zero { background: var(--text-muted); min-height: 2px; opacity: .35; }
.plot button[aria-pressed="true"] span { opacity: 1; }
.issues { padding-inline-start: 24px; border-inline-start: 1px solid var(--border-divider); }
.issue { width: 100%; min-height: 40px; font-size: 14px; text-align: start; }
.issue:not(:last-child) { border-block-end: 1px solid var(--border-divider); }
.issue strong { font-size: 16px; color: var(--status-danger); }
.issue:disabled { color: var(--text-secondary); cursor: default; }
.issue:disabled strong { color: inherit; }
.issue:enabled:hover, .filter:hover { text-decoration: underline; }
.systems, .context { grid-column: 1 / -1; }
.context:empty { display: none; }
.systems { border-block-start: 1px solid var(--border-divider); padding-block-start: 12px; }
.system-table { overflow-x: auto; margin-block-end: 10px; }
table { width: 100%; border-collapse: collapse; font-size: 14px; }
th, td { text-align: end; padding: 10px 12px; white-space: nowrap; }
th:first-child { text-align: start; padding-inline-start: 2px; }
th { font-weight: 550; }
thead { color: var(--text-secondary); font-size: 13px; }
tbody tr { border-block-start: 1px solid var(--border-divider); }
tbody tr:hover { background: var(--surface-reading-hover); }
.filter { color: var(--brand-primary); font-weight: 600; }
@media (max-width: 1000px) {
  .usage-dashboard { grid-template-columns: minmax(0, 1fr); }
  .issues { border: none; padding: 0; }
  .system-table th:first-child { min-width: 126px; max-width: 180px; white-space: normal; overflow-wrap: anywhere; }
}
</style>
