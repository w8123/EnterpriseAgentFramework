<template>
  <div v-if="waterfall.rows.length" class="wf-waterfall" :class="{ 'is-compact': compact }">
    <div class="wf-waterfall-summary">
      <div class="wf-waterfall-metric">
        <span class="wf-waterfall-metric-label">总耗时</span>
        <strong>{{ formatElapsed(waterfall.totalElapsedMs) }}</strong>
      </div>
      <div v-if="slowestRow" class="wf-waterfall-metric">
        <span class="wf-waterfall-metric-label">最慢节点</span>
        <strong class="wf-waterfall-bottleneck">{{ slowestRow.label }} ({{ slowestRow.sharePct }}%)</strong>
      </div>
      <div v-if="waterfall.totalTokens > 0" class="wf-waterfall-metric wf-waterfall-tokens-metric">
        <span class="wf-waterfall-metric-label">Token 拆分</span>
        <div class="wf-waterfall-token-stats">
          <span class="is-prompt">输入 {{ waterfall.promptTokens }}</span>
          <span class="is-completion">输出 {{ waterfall.completionTokens }}</span>
          <strong>合计 {{ waterfall.totalTokens }}</strong>
        </div>
        <div
          v-if="waterfall.promptTokens + waterfall.completionTokens > 0"
          class="wf-waterfall-token-bar"
          :title="`Prompt ${waterfall.promptRatioPct}% / Completion ${100 - waterfall.promptRatioPct}%`"
        >
          <span class="is-prompt" :style="{ width: `${waterfall.promptRatioPct}%` }" />
          <span class="is-completion" :style="{ width: `${100 - waterfall.promptRatioPct}%` }" />
        </div>
      </div>
    </div>

    <div class="wf-waterfall-rows" role="list" aria-label="节点耗时瀑布流">
      <button
        v-for="row in waterfall.rows"
        :key="`${row.nodeId}-${row.index}`"
        type="button"
        role="listitem"
        class="wf-waterfall-row"
        :class="[`is-${row.status}`, { 'is-selected': selectedIndex === row.index }]"
        @click="$emit('select-step', row.index)"
      >
        <span class="wf-waterfall-label">
          <span class="wf-waterfall-idx">#{{ row.index + 1 }}</span>
          <span class="wf-waterfall-name" :title="row.label">{{ row.label }}</span>
          <span v-if="row.isSlowest" class="wf-waterfall-slow-tag">瓶颈</span>
        </span>
        <span class="wf-waterfall-track" aria-hidden="true">
          <span
            class="wf-waterfall-bar"
            :class="`is-${row.status}`"
            :style="{ left: `${row.offsetPct}%`, width: `${row.widthPct}%` }"
          />
        </span>
        <span class="wf-waterfall-stats">
          <strong>{{ formatElapsed(row.elapsedMs) }}</strong>
          <small v-if="row.sharePct > 0" class="wf-waterfall-pct">{{ row.sharePct }}%</small>
          <small v-if="row.tokens.total > 0" class="wf-waterfall-tok">{{ formatTokenPair(row.tokens) }}</small>
        </span>
      </button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { WorkflowDebugStepResult } from '@/types/workflow'
import { formatElapsed } from '@/views/workflow/composables/workflowStudioTrace'
import { buildTraceWaterfall, formatTokenPair } from './workflowTraceMetrics'

const props = withDefaults(defineProps<{
  steps: WorkflowDebugStepResult[]
  selectedIndex?: number | null
  compact?: boolean
}>(), {
  selectedIndex: null,
  compact: false,
})

defineEmits<{
  (event: 'select-step', index: number): void
}>()

const waterfall = computed(() => buildTraceWaterfall(props.steps))
const slowestRow = computed(() => (
  waterfall.value.slowestIndex != null ? waterfall.value.rows[waterfall.value.slowestIndex] : null
))
</script>

<style scoped lang="scss">
.wf-waterfall {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px 12px;
  border: 1px solid var(--border-divider);
  border-radius: 10px;
  background: var(--surface-solid-control);
}

.wf-waterfall-summary {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px 18px;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--border-divider);
}

.wf-waterfall-metric {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 12px;
  color: var(--text-primary);
}

.wf-waterfall-metric-label {
  color: var(--text-muted);
  font-size: 11px;
}

.wf-waterfall-bottleneck {
  color: var(--status-warning);
}

.wf-waterfall-tokens-metric {
  min-width: 170px;
  flex: 1 1 auto;
}

.wf-waterfall-token-stats {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 11px;
}

.wf-waterfall-token-stats .is-prompt {
  color: var(--brand-primary);
}

.wf-waterfall-token-stats .is-completion {
  color: var(--status-success);
}

.wf-waterfall-token-bar {
  display: flex;
  height: 4px;
  margin-top: 3px;
  border-radius: 999px;
  overflow: hidden;
  background: var(--surface-glass-inset);
}

.wf-waterfall-token-bar .is-prompt {
  background: var(--brand-primary);
}

.wf-waterfall-token-bar .is-completion {
  background: var(--status-success);
}

.wf-waterfall-rows {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.wf-waterfall-row {
  appearance: none;
  display: grid;
  grid-template-columns: minmax(96px, 148px) minmax(80px, 1fr) auto;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 5px 6px;
  border: 1px solid transparent;
  border-radius: 6px;
  background: transparent;
  color: var(--text-primary);
  text-align: left;
  cursor: pointer;
  transition: background var(--transition-fast), border-color var(--transition-fast);
}

.wf-waterfall-row:hover {
  background: var(--surface-glass-inset);
}

.wf-waterfall-row.is-selected {
  border-color: color-mix(in srgb, var(--brand-primary) 42%, var(--border-subtle));
  background: color-mix(in srgb, var(--brand-primary) 8%, var(--surface-glass-inset));
}

.wf-waterfall-label {
  display: flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
  font-size: 12px;
}

.wf-waterfall-idx {
  color: var(--text-muted);
  font-family: Consolas, monospace;
  font-size: 11px;
  flex-shrink: 0;
}

.wf-waterfall-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-weight: 500;
}

.wf-waterfall-slow-tag {
  flex-shrink: 0;
  padding: 0 5px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--status-warning) 16%, transparent);
  color: var(--status-warning);
  font-size: 10px;
  font-weight: 700;
}

.wf-waterfall-track {
  position: relative;
  display: block;
  height: 10px;
  border-radius: 999px;
  background: var(--surface-glass-inset);
  overflow: hidden;
}

.wf-waterfall-bar {
  position: absolute;
  top: 0;
  bottom: 0;
  border-radius: 999px;
  background: var(--brand-primary);
}

.wf-waterfall-bar.is-success {
  background: var(--status-success);
}

.wf-waterfall-bar.is-error {
  background: var(--status-danger);
}

.wf-waterfall-bar.is-waiting {
  background: var(--status-warning);
}

.wf-waterfall-stats {
  display: flex;
  align-items: center;
  gap: 6px;
  font-family: Consolas, monospace;
  font-size: 11px;
  white-space: nowrap;
}

.wf-waterfall-pct {
  color: var(--text-muted);
}

.wf-waterfall-tok {
  padding: 1px 5px;
  border-radius: 4px;
  background: color-mix(in srgb, var(--brand-primary) 10%, transparent);
  color: var(--brand-primary);
}
</style>
