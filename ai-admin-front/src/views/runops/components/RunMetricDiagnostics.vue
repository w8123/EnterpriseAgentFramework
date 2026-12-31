<script setup lang="ts">
import { computed } from 'vue'
import type { RunSpan } from '@/types/runops'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { metricDiagnostics } from '../metricDiagnostics'

const props = defineProps<{ spans: RunSpan[] }>()
defineEmits<{ select: [span: RunSpan] }>()
const entries = computed(() => metricDiagnostics(props.spans))
</script>

<template>
  <section class="data-view trace-metrics" aria-label="本次业务查询依据">
    <h2>检索与取数依据</h2>
    <p>只展示当次运行保存的证据。检索未命中不能证明员工无权限，调用成功也不代表已与业务页面对照。</p>
    <p v-if="!entries.length" role="status">这次运行没有保存业务查询链路，检索和取数情况未知。</p>
    <article v-for="row in entries" :key="row.span.id">
      <header>
        <strong>{{ row.search ? '检索能力' : row.span.toolName || '业务调用' }} · {{ row.outcome }}</strong>
        <LiquidGlassButton link type="primary" @click="$emit('select', row.span)">定位执行节点</LiquidGlassButton>
      </header>
      <p>语义修订 {{ row.revision }}<template v-if="!row.search"> · 来源修订 {{ row.source }}</template></p>
      <template v-if="row.search">
        <p v-if="!row.candidates.length">{{ row.outcome === '检索未命中' ? '未返回可用候选。' : '当次候选与筛选原因未知。' }}</p>
        <div v-for="(candidate, index) in row.candidates" :key="index">
          <b>{{ candidate.name }}</b> · {{ candidate.reason }}
          <p v-if="candidate.path || candidate.term || candidate.display">{{ [candidate.display, candidate.term, candidate.path].filter(Boolean).join(' → ') }}</p>
        </div>
      </template>
      <template v-else>
        <p v-if="!row.fields.length">本次记录未提供已核实字段。</p>
        <p v-for="(field, index) in row.fields" :key="index">
          <b>{{ field.path }}</b> · 指标 {{ field.term || '未知' }} · 单位 {{ field.unit || '未知' }} · 页面数据项 {{ field.display || '未知' }}
        </p>
      </template>
    </article>
  </section>
</template>

<style scoped>
.trace-metrics { overflow-y: auto; display: block; overflow-wrap: anywhere; font-size: 13px; line-height: 1.65; }
h2 { font-size: 16px; }
h2, p { margin: 0 0 6px; }
p { color: var(--text-secondary); }
article { border-top: 1px solid var(--border-divider); padding-block: 12px; }
header { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 6px; }
b, strong { color: var(--text-primary); }
</style>
