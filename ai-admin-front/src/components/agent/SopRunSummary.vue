<template>
  <section v-if="runs.length" class="sop-runs" aria-label="流程执行与调整">
    <details v-for="(run, i) in runs" :key="i" :open="!!run.issues.length">
      <summary>
        <strong>{{ run.mode }}</strong>
        <span v-if="run.workflow">{{ run.workflow }}</span>
        <span v-if="run.routing">{{ run.routing }}</span>
        <span v-if="run.decisions.length">执行记录 {{ run.decisions.length }} 条</span>
        <span v-if="run.extraCalls">额外调用 {{ run.extraCalls }} 次</span>
        <span v-if="run.issues.length" class="issue">异常 {{ run.issues.length }} 项</span>
        <span v-if="run.suggestions.length">改进建议 {{ run.suggestions.length }} 条</span>
      </summary>
      <div class="sop-body">
        <span v-if="run.version">流程版本 ID {{ run.version }}</span>
        <span v-if="run.usage.length">引擎用量 · {{ run.usage.join(' · ') }}</span>
        <p v-for="(issue, index) in run.issues" :key="'issue' + index" class="issue">业务提示 · {{ issue }}</p>
        <ol v-if="run.decisions.length" aria-label="流程调整记录">
          <li v-for="(decision, j) in run.decisions" :key="j">
            <code v-if="decision.node">{{ decision.node }}</code>
            <span>{{ decision.action }}</span>
            <code v-if="decision.target && decision.target !== decision.node">{{ decision.target }}</code>
            <span :class="{ issue: !decision.accepted }">
              {{ decision.accepted ? (decision.reason || '已采纳') : '未采纳' + (decision.reason ? ' · ' + decision.reason : '') }}
            </span>
          </li>
        </ol>
        <p v-else>本次未记录步骤调整。</p>
        <p v-for="(tip, index) in run.suggestions" :key="'tip' + index">改进建议 · {{ tip }}</p>
      </div>
    </details>
  </section>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { RunSpan } from '@/types/runops'
import { sopRuns } from '@/utils/sopPresentation'

const props = defineProps<{ metadata?: Record<string, unknown> | null; spans?: RunSpan[] }>()
const runs = computed(() => sopRuns(props.metadata, props.spans))
</script>

<style scoped>
.sop-runs { min-width:0; color:var(--text-secondary); font-size:12px; line-height:1.7; overflow-wrap:anywhere; }
details { border-top:1px solid var(--border-divider); padding:9px 16px; }
summary { cursor:pointer; color:var(--text-secondary); }
summary::marker { color:var(--brand-active); }
summary strong { color:var(--text-primary); margin-left:6px; }
summary span { margin-left:12px; }
.sop-body { display:grid; gap:6px; margin-top:6px; }
ol, p { padding:0; margin:0; }
li { display:flex; flex-wrap:wrap; gap:4px 12px; padding-block:4px; }
li + li { border-top:1px solid var(--border-divider); }
li span:last-child { margin-left:auto; }
code { font-family:var(--font-family-mono); color:var(--text-primary); }
.issue { color:var(--status-warning); }
</style>
