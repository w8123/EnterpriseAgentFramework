<script setup lang="ts">
import { computed } from 'vue'
import type { EvalOpsDatasetItem, EvalOpsExperimentDetail } from '@/types/agentEval'
import { formatJson, rehearsalValues, scenarioRows, type RehearsalGuide } from '../approvalRehearsal'

const props = defineProps<{ guide: RehearsalGuide; items: EvalOpsDatasetItem[]; experiment?: EvalOpsExperimentDetail }>()
function allScenariosPassed(checks: ReturnType<typeof scenarioRows>) {
  return checks.every(check => check.result?.passed)
}
function decision(value: unknown) {
  if (value === 'APPROVED') return '批准'
  return value === 'REJECTED' ? '拒绝' : value
}
const cases = computed(() => {
  const detail = props.experiment
  if (!detail) return props.items.map(item => ({ item, execution: undefined, variant: '', checks: [] }))
  return detail.items.map(execution => {
    const item = props.items.find(data => data.id === execution.datasetItemId)
    const variant = detail.variants.find(v => v.id === execution.variantId)
    const checks = scenarioRows(props.guide.contract, execution.executionMetadata?.rehearsal?.scenarios)
    return { item, execution, variant: variant?.displayName || variant?.variantKey || '#' + execution.variantId, checks }
  })
})
</script>

<template>
  <div class="rehearsal">
    <p v-if="experiment && !cases.length" role="status">暂未收到逐项演练结果，请检查实验状态并刷新。</p>
    <article v-for="{ item, execution, variant, checks } in cases" :key="execution?.id || item?.id">
      <header>
        <b>{{ item?.itemKey || '用例信息缺失' }}</b>
        <span v-if="execution">{{ variant }} · 第 {{ execution.repeatNo }} 轮</span>
        <span v-else-if="item?.enabled === false">未启用</span>
        <template v-if="execution">
          <strong v-if="execution.status !== 'COMPLETED'">{{ execution.status }}</strong>
          <strong v-else-if="execution.assertionPassed && execution.executionMetadata?.rehearsal?.passed && allScenariosPassed(checks)" class="pass">演练通过</strong>
          <strong v-else class="fail">未通过或缺少结果</strong>
        </template>
      </header>
      <p v-if="execution?.errorCode || execution?.errorMessage" class="fail">{{ execution.errorCode }} {{ execution.errorMessage }}</p>
      <pre v-if="execution?.answer">演练回复　{{ execution.answer }}</pre>
      <details v-if="item">
        <summary>{{ item.message || '未填写问题' }} · 查看预期</summary>
        <dl>
          <dt>流程输入</dt><dd>{{ formatJson(item.input) }}</dd>
          <dt>预期工具入参</dt><dd>{{ formatJson(rehearsalValues(item).inputs) }}</dd>
          <dt>模拟回执</dt><dd>{{ formatJson(rehearsalValues(item).outputs) }}</dd>
          <dt>全部批准</dt><dd>{{ item.expected.answerEquals || '缺少准确回复' }}</dd>
          <template v-for="(answer, id) in rehearsalValues(item).rejects" :key="id">
            <dt>拒绝 {{ id }}</dt><dd>{{ answer }}</dd>
          </template>
        </dl>
      </details>
      <ul v-if="execution">
        <li v-for="{ kind, nodeId, label, result } in checks" :key="kind + nodeId">
          <div>{{ label }} <code v-if="nodeId">{{ nodeId }}</code></div>
          <strong v-if="result" :class="result.passed ? 'pass' : 'fail'">{{ result.passed ? '通过' : '失败' }}</strong>
          <strong v-else class="fail">缺少场景结果</strong>
          <div v-if="result">
            {{ result.message }}
            <small v-if="Object.keys(result.approvals || {}).length">审批记录　{{ Object.entries(result.approvals).map(([id, value]) => id + ' · ' + decision(value)).join('，') }}</small>
            <small>模拟调用　{{ result.calls?.join(' → ') || '无' }}</small>
          </div>
        </li>
      </ul>
    </article>
  </div>
</template>

<style scoped>
.rehearsal { font-size: 13px; line-height: 1.6; overflow-wrap: anywhere; }
article + article { padding-top: 16px; margin-top: 16px; border-top: 1px solid var(--border-divider); }
header { display: flex; align-items: center; gap: 6px 16px; flex-wrap: wrap; }
header strong { margin-inline-start: auto; }
summary { cursor: pointer; margin: 6px 0; color: var(--brand-on-surface); }
summary:focus-visible { outline: 2px solid var(--border-focus); }
dl { margin: 8px 0; display: grid; grid-template-columns: minmax(90px, 20%) minmax(0, 1fr); gap: 8px 12px; padding: 14px; background: var(--surface-hover); }
dd { margin: 0; white-space: pre-wrap; font: 12px/1.5 var(--font-family-mono); }
code, small, dt, header span { color: var(--text-secondary); font-size: 12px; }
small, code { display: block; }
pre { white-space: pre-wrap; font: inherit; margin: 8px 0; }
ul { padding: 0; margin: 12px 0 0; }
li { display: grid; grid-template-columns: minmax(110px, 24%) 86px minmax(0, 1fr); gap: 4px 12px; padding: 10px 0; border-top: 1px solid var(--border-divider); }
.pass { color: var(--status-success); }
.fail { color: var(--status-danger); }
@media (max-width: 680px) {
  li { grid-template-columns: minmax(0, 1fr) auto; }
  li > div:last-child { grid-column: 1 / -1; }
  dl { grid-template-columns: minmax(0, 1fr); }
}
</style>
