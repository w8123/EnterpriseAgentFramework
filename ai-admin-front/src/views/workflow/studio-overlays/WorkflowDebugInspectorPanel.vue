<template>
  <section class="debug-steps-panel">
    <div class="debug-section-head">
      <div class="debug-panel-tabs" role="tablist">
        <button
          v-for="item in PANEL_TABS"
          :key="item.value"
          type="button"
          role="tab"
          :aria-selected="panelTab === item.value"
          :class="{ active: panelTab === item.value }"
          @click="panelTab = item.value"
        >{{ item.label }}<em v-if="item.value === 'steps' && steps.length">{{ steps.length }}</em></button>
      </div>
      <el-button v-if="panelTab === 'steps'" size="small" text :disabled="!session && !runResult" @click="$emit('clear-session-view')">
        清空视图
      </el-button>
      <el-button v-else-if="panelTab === 'runs'" size="small" text :loading="recentRunsLoading" @click="$emit('load-recent-runs')">
        刷新
      </el-button>
    </div>
    <div v-if="panelTab === 'steps'" class="workflow-debug-steps">
      <div v-if="runSummaryMeta" class="debug-run-summary-bar" :class="runSummaryMeta.statusClass">
        <span class="summary-pill">{{ runSummaryMeta.statusText }}</span>
        <span class="summary-stat">{{ runSummaryMeta.stepCount }} 步</span>
        <span class="summary-stat">{{ formatElapsed(runSummaryMeta.totalElapsedMs) }}</span>
        <span v-if="runSummaryMeta.totalTokens > 0" class="summary-stat">
          <template v-if="runSummaryMeta.promptTokens > 0 || runSummaryMeta.completionTokens > 0">
            输入 {{ runSummaryMeta.promptTokens }} / 输出 {{ runSummaryMeta.completionTokens }} · 共 {{ runSummaryMeta.totalTokens }} tok
          </template>
          <template v-else>{{ runSummaryMeta.totalTokens }} tokens</template>
        </span>
        <button
          v-if="steps.length"
          type="button"
          class="summary-waterfall-toggle"
          :aria-expanded="showWaterfall"
          @click="showWaterfall = !showWaterfall"
        >
          {{ showWaterfall ? '收起瀑布流' : '展开瀑布流' }}
        </button>
        <button
          v-if="runSummaryMeta.traceId"
          type="button"
          class="summary-trace-copy"
          :title="`复制 Trace ID: ${runSummaryMeta.traceId}`"
          @click="copyText(runSummaryMeta.traceId, 'Trace ID')"
        >
          Trace {{ runSummaryMeta.traceId.slice(0, 12) }}…
        </button>
      </div>
      <WorkflowTraceWaterfall
        v-if="showWaterfall && steps.length"
        :steps="steps"
        :selected-index="selectedStepIndex"
        compact
        @select-step="handleSelectWaterfallStep"
      />
      <el-empty v-if="!steps.length" :image-size="72" description="运行一次后，这里按顺序列出每个节点的结果" />
      <article
        v-for="(step, index) in steps"
        :key="step.nodeId + ':' + index"
        class="workflow-debug-step-card"
        :class="[debugStepStatusClass(step.status), { selected: selectedStepIndex === index }]"
      >
        <button
          class="workflow-debug-step"
          :class="debugStepStatusClass(step.status)"
          type="button"
          @click="handleSelectStep(index, step)"
        >
          <span class="step-marker">
            <span
              class="step-running-icon"
              :class="{ active: isStepRunning(step) }"
              aria-label="运行中"
            ></span>
            <span class="step-index">{{ index + 1 }}</span>
          </span>
          <span class="step-main">
            <strong>
              {{ step.nodeName || step.nodeId }}
              <small v-if="stepOccurrence[index] > 1" class="step-repeat">第 {{ stepOccurrence[index] }} 次</small>
              <small v-if="extractStructuredOutput(step)" class="step-json-badge">JSON</small>
              <small v-if="isStepPinned(step.nodeId)" class="step-pin-badge">Mock</small>
            </strong>
            <em>{{ formatDebugNodeType(step.nodeType) || step.eventType || '-' }}</em>
          </span>
          <span class="step-route">
            <template v-if="step.route">路由 {{ step.route }}</template>
            <template v-else>{{ step.eventType || '节点' }}</template>
            <small v-if="step.nextNodeId">→ {{ step.nextNodeId }}</small>
          </span>
          <span class="step-time">
            <span>{{ formatElapsed(step.elapsedMs) }}</span>
            <small v-if="formatStepTokens(step)" class="step-tokens">{{ formatStepTokens(step) }}</small>
          </span>
        </button>
        <div v-if="selectedStepIndex === index" class="debug-step-inline">
          <div
            v-if="stepMetricsFor(step)"
            class="debug-step-metrics-strip"
          >
            <span v-if="stepMetricsFor(step)!.model" class="step-metric-chip">
              模型 {{ stepMetricsFor(step)!.model }}
            </span>
            <span v-if="stepMetricsFor(step)!.tokens.total > 0" class="step-metric-chip is-prompt">
              Prompt {{ stepMetricsFor(step)!.tokens.prompt }}
            </span>
            <span v-if="stepMetricsFor(step)!.tokens.total > 0" class="step-metric-chip is-completion">
              Completion {{ stepMetricsFor(step)!.tokens.completion }}
            </span>
            <span v-if="stepMetricsFor(step)!.tokens.total > 0" class="step-metric-chip">
              合计 {{ stepMetricsFor(step)!.tokens.total }} tok
            </span>
            <span v-if="stepMetricsFor(step)!.sharePct > 0" class="step-metric-chip">
              耗时占比 {{ stepMetricsFor(step)!.sharePct }}%
            </span>
          </div>
          <div
            v-if="formatStepSandboxBadges(step).length"
            class="debug-step-metrics-strip"
            data-testid="debug-step-sandbox-badges"
          >
            <span
              v-for="badge in formatStepSandboxBadges(step)"
              :key="badge"
              class="step-metric-chip"
            >
              {{ badge }}
            </span>
          </div>
          <LiquidGlassTabs v-model="activeInlineStepTab">
            <el-tab-pane label="输出" name="output">
              <div v-if="step.uiRequest || waitingOutput(step)" class="debug-waiting-card">
                <strong>{{ step.status === 'WAITING' ? '等待用户补充' : '输出卡片' }}</strong>
                <span>{{ step.uiRequest?.message || waitingOutput(step)?.message || step.uiRequest?.title || '已生成交互 UI' }}</span>
              </div>
              <div v-if="extractStructuredOutput(step)" class="debug-structured-block">
                <div class="debug-structured-head">
                  <strong>结构化输出（JSON）</strong>
                  <el-button
                    size="small"
                    text
                    @click="copyPayload(extractStructuredOutput(step), '结构化输出')"
                  >复制 JSON</el-button>
                </div>
                <StudioJsonTree :value="extractStructuredOutput(step)" :root-path="`nodeOutput.${step.nodeId}`" compact />
              </div>
              <div class="debug-payload-wrap">
                <el-button
                  class="debug-copy-btn"
                  size="small"
                  text
                  @click="copyPayload(step.output ?? step.statePatch, '输出')"
                >复制</el-button>
                <StudioJsonTree
                  v-if="isStructuredPayload(step.output ?? step.statePatch)"
                  :value="step.output ?? step.statePatch"
                  :root-path="`nodeOutput.${step.nodeId}`"
                  compact
                />
                <pre v-else>{{ stringifyDebugPayload(step.output ?? step.statePatch) }}</pre>
              </div>
              <div v-if="extractStepLogs(step).length" class="debug-console-logs">
                <strong>控制台日志（console.log）</strong>
                <pre>{{ extractStepLogs(step).join('\n') }}</pre>
              </div>
            </el-tab-pane>
            <el-tab-pane v-if="hasContent(step.input)" label="输入" name="input">
              <div class="debug-payload-wrap">
                <el-button
                  class="debug-copy-btn"
                  size="small"
                  text
                  @click="copyPayload(step.input, '输入')"
                >复制</el-button>
                <StudioJsonTree
                  v-if="isStructuredPayload(step.input)"
                  :value="step.input"
                  compact
                />
                <pre v-else>{{ stringifyDebugPayload(step.input) }}</pre>
              </div>
            </el-tab-pane>
            <el-tab-pane v-if="hasContent(step.statePatch)" label="状态变化" name="statePatch">
              <div class="debug-payload-wrap">
                <el-button
                  class="debug-copy-btn"
                  size="small"
                  text
                  @click="copyPayload(step.statePatch, '状态变化')"
                >复制</el-button>
                <StudioJsonTree
                  v-if="isStructuredPayload(step.statePatch)"
                  :value="step.statePatch"
                  compact
                />
                <pre v-else>{{ stringifyDebugPayload(step.statePatch) }}</pre>
              </div>
            </el-tab-pane>
            <el-tab-pane v-if="step.errorMessage" label="错误" name="error">
              <div class="debug-payload-wrap">
                <el-button
                  class="debug-copy-btn"
                  size="small"
                  text
                  @click="copyText(`${step.errorCode || ''} ${step.errorMessage || ''}`.trim(), '错误信息')"
                >复制</el-button>
                <pre class="debug-error-pre">{{ step.errorCode }} {{ step.errorMessage }}</pre>
              </div>
            </el-tab-pane>
          </LiquidGlassTabs>
          <div class="debug-step-actions">
            <el-button
              size="small"
              :disabled="!step.input || !Object.keys(step.input).length || conversationBusy"
              @click="$emit('rerun-from', step.nodeId)"
            >从这里重新运行</el-button>
            <el-button
              v-if="!isStepPinned(step.nodeId)"
              size="small"
              plain
              :disabled="step.output === undefined && step.rawOutput === undefined && step.statePatch === undefined"
              @click="$emit('pin-step-output', step)"
            >Pin 此步输出</el-button>
            <el-button
              v-else
              size="small"
              type="warning"
              plain
              @click="$emit('unpin-step-output', step.nodeId)"
            >取消 Pin</el-button>
            <span>沿用这次的数据重跑，或将此步输出固定为 Mock。</span>
          </div>
        </div>
      </article>
    </div>
    <div v-else-if="panelTab === 'variables'" class="workflow-debug-variables">
      <el-empty v-if="!variableGroups.length" :image-size="72" description="运行结束后，这里能看到所有变量的值" />
      <details v-for="group in variableGroups" :key="group.key" class="debug-variable-group" open>
        <summary>
          <strong>{{ group.label }}</strong>
          <span>{{ group.hint }}</span>
        </summary>
        <div v-for="item in group.items" :key="group.key + '.' + item.name" class="debug-variable-row">
          <div class="debug-variable-row-head">
            <code>{{ item.path }}</code>
            <el-button size="small" text @click="copyPayload(item.value, item.path)">复制</el-button>
          </div>
          <StudioJsonTree
            v-if="isStructuredPayload(item.value)"
            :value="item.value"
            :root-path="item.path"
            :initial-expand-depth="1"
            compact
          />
          <pre v-else>{{ stringifyDebugPayload(item.value) }}</pre>
        </div>
      </details>
    </div>
    <div v-else class="workflow-debug-runs">
      <el-empty v-if="!recentRuns.length" :image-size="72" description="最近 7 天没有运行记录" />
      <button
        v-for="run in recentRuns"
        :key="run.traceId"
        type="button"
        class="debug-run-row"
        :class="{ active: run.traceId === currentTraceId }"
        @click="$emit('recent-trace-change', run.traceId)"
      >
        <span class="debug-run-status" :class="runStatusClass(run.status)">{{ runStatusText(run.status) }}</span>
        <span class="debug-run-main">
          <strong>{{ recentRunLabel(run) }}</strong>
        </span>
      </button>
      <div v-if="currentTraceId && nodeTraceList.length" class="node-run-summary">
        <button
          v-for="item in nodeTraceList"
          :key="item.nodeId"
          class="node-run-item"
          :class="item.status"
          type="button"
          @click="$emit('open-node-trace', item.nodeId)"
        >
          <span>{{ item.nodeId }}</span>
          <em>{{ formatElapsed(item.elapsedMs) }}</em>
        </button>
      </div>
      <el-button v-if="currentTraceId" size="small" type="primary" plain @click="$emit('open-runops', currentTraceId)">
        在运行中心查看完整详情
      </el-button>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { LiquidGlassTabs } from '@/components/common/liquid-glass'
import type { RunSummary } from '@/types/runops'
import type {
  WorkflowDebugRunResult,
  WorkflowDebugSessionView,
  WorkflowDebugStepResult,
} from '@/types/workflow'
import StudioJsonTree from '@/views/workflow/studio-canvas/StudioJsonTree.vue'
import WorkflowTraceWaterfall from '@/views/workflow/studio-canvas/WorkflowTraceWaterfall.vue'
import {
  formatElapsed,
  stringifyDebugPayload,
  type WorkflowNodeTraceState,
} from '@/views/workflow/composables/workflowStudioTrace'
import {
  PANEL_TABS,
  buildVariableGroups,
  computeRunSummaryMeta,
  computeStepOccurrence,
  debugStepStatusClass,
  extractStepLogs,
  extractStructuredOutput,
  formatDebugNodeType,
  formatStepSandboxBadges,
  formatStepTokens,
  hasContent,
  isStructuredPayload,
  runStatusClass,
  runStatusText,
  stepMetricsInfo,
  type DebugPanelTab,
} from '@/views/workflow/composables/workflowDebugPresentation'

const props = defineProps<{
  runResult: WorkflowDebugRunResult | null
  session: WorkflowDebugSessionView | null
  steps: WorkflowDebugStepResult[]
  selectedStepIndex: number | null
  currentTraceId: string
  recentRuns: RunSummary[]
  nodeTraceList: WorkflowNodeTraceState[]
  recentRunsLoading: boolean
  conversationBusy: boolean
  recentRunLabel: (run: RunSummary) => string
  isStepRunning: (step: WorkflowDebugStepResult) => boolean
  waitingOutput: (step: WorkflowDebugStepResult) => Record<string, unknown> | null
  isStepPinned: (nodeId: string) => boolean
}>()

const emit = defineEmits<{
  (event: 'clear-session-view'): void
  (event: 'load-recent-runs'): void
  (event: 'select-step', index: number): void
  (event: 'rerun-from', nodeId: string): void
  (event: 'pin-step-output', step: WorkflowDebugStepResult): void
  (event: 'unpin-step-output', nodeId: string): void
  (event: 'recent-trace-change', value: string | number | boolean | undefined): void
  (event: 'open-node-trace', nodeId: string): void
  (event: 'open-runops', traceId: string): void
}>()

const panelTab = ref<DebugPanelTab>('steps')
const activeInlineStepTab = ref('output')
const showWaterfall = ref(true)

const runSummaryMeta = computed(() =>
  computeRunSummaryMeta(props.steps, props.runResult, props.session, props.currentTraceId),
)
const stepOccurrence = computed(() => computeStepOccurrence(props.steps))
const variableGroups = computed(() => buildVariableGroups(props.runResult?.stateSnapshot))

function stepMetricsFor(step: WorkflowDebugStepResult) {
  return stepMetricsInfo(step, runSummaryMeta.value?.totalElapsedMs || 0)
}

function handleSelectStep(index: number, step: WorkflowDebugStepResult) {
  activeInlineStepTab.value = step.errorMessage ? 'error' : 'output'
  emit('select-step', index)
}

function handleSelectWaterfallStep(index: number) {
  const step = props.steps[index]
  if (step) {
    handleSelectStep(index, step)
  }
}

async function copyText(text: string, label: string) {
  if (!text) return
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success(`已复制${label}`)
  } catch {
    ElMessage.warning('当前浏览器环境不支持自动复制')
  }
}

function copyPayload(value: unknown, label: string) {
  void copyText(stringifyDebugPayload(value), label)
}
</script>

<style scoped lang="scss">
.debug-steps-panel {
  min-width: 0;
  min-height: 0;
  height: 100%;
  padding: 14px;
  border: 1px solid var(--border-readable);
  border-radius: 16px;
  background: var(--surface-solid-panel);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  box-shadow: 0 18px 46px rgba(15, 23, 42, 0.07);
}

.debug-section-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;
}

.debug-panel-tabs {
  display: inline-flex;
  gap: 4px;
  padding: 3px;
  border-radius: 10px;
  background: var(--surface-glass-inset);

  button {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    padding: 4px 10px;
    border: none;
    border-radius: 8px;
    background: transparent;
    color: var(--text-secondary);
    font-size: 13px;
    cursor: pointer;

    &.active {
      background: var(--surface-glass-strong, rgba(255, 255, 255, 0.7));
      color: var(--text-primary);
      font-weight: 700;
    }

    em {
      font-style: normal;
      font-size: 11px;
      color: var(--text-secondary);
    }
  }
}

.workflow-debug-steps {
  display: grid;
  align-content: start;
  grid-auto-rows: max-content;
  flex: 1;
  gap: 8px;
  min-height: 0;
  padding-right: 2px;
  overflow: auto;
}

.workflow-debug-step-card {
  overflow: hidden;
  border: 1px solid var(--border-readable);
  border-left: 3px solid color-mix(in srgb, var(--status-success) 40%, transparent);
  border-radius: 14px;
  background:
    linear-gradient(135deg, var(--surface-glass-control), var(--surface-glass-control)),
    var(--surface-glass-control);
  box-shadow: 0 10px 26px rgba(15, 23, 42, 0.055);
  backdrop-filter: blur(12px) saturate(1.12);
  transition: border-color 0.16s ease, box-shadow 0.16s ease, transform 0.16s ease;

  &:hover {
    transform: translateY(-1px);
    border-color: rgb(var(--brand-primary-rgb) / 0.34);
    box-shadow: 0 14px 32px rgba(15, 23, 42, 0.08);
  }

  &.selected {
    border-color: rgb(var(--brand-primary-rgb) / 0.36);
    box-shadow: 0 0 0 2px rgb(var(--brand-primary-rgb) / 0.14), 0 16px 36px rgb(var(--brand-primary-rgb) / 0.1);
  }

  &.is-error {
    border-left-color: color-mix(in srgb, var(--status-danger) 40%, transparent);
  }

  &.is-waiting {
    border-left-color: color-mix(in srgb, var(--status-warning) 40%, transparent);
  }
}

.workflow-debug-step {
  display: grid;
  grid-template-columns: 42px minmax(0, 1fr) auto;
  gap: 7px 8px;
  align-items: start;
  width: 100%;
  padding: 10px 12px;
  border: 0;
  background: transparent;
  color: var(--el-text-color-primary);
  cursor: pointer;
  text-align: left;
}

.workflow-debug-step .step-route {
  grid-column: 2 / -1;
}

.workflow-debug-step .step-time {
  grid-column: 3;
  grid-row: 1;
}

.step-marker {
  display: inline-flex;
  position: relative;
  align-items: center;
  justify-content: center;
  width: 32px;
}

.step-running-icon {
  position: absolute;
  left: -4px;
  width: 14px;
  height: 14px;
  border: 2px solid rgb(var(--brand-primary-rgb) / 0.22);
  border-top-color: rgb(var(--brand-primary-rgb) / 0.4);
  border-radius: 999px;
  opacity: 0;

  &.active {
    opacity: 1;
    animation: debugStepSpin 0.86s linear infinite;
  }
}

.step-index {
  display: grid;
  width: 26px;
  height: 26px;
  place-items: center;
  border-radius: 50%;
  background: var(--surface-glass-selected);
  color: var(--text-muted);
  font-size: 12px;
  font-weight: 700;
}

.workflow-debug-step-card.is-success .step-index {
  background: color-mix(in srgb, var(--status-success) 15%, transparent);
  color: var(--status-success);
}

.workflow-debug-step-card.is-running {
  border-left-color: rgb(var(--brand-primary-rgb) / 0.4);
}

.workflow-debug-step-card.is-running .step-index {
  background: rgb(var(--brand-primary-rgb) / 0.16);
  color: var(--brand-on-surface);
}

.workflow-debug-step-card.is-waiting .step-index {
  background: color-mix(in srgb, var(--status-warning) 16%, transparent);
  color: var(--status-warning);
}

.workflow-debug-step-card.is-error .step-index {
  background: color-mix(in srgb, var(--status-danger) 15%, transparent);
  color: var(--status-danger);
}

.step-main,
.step-route {
  min-width: 0;

  strong,
  em,
  small {
    display: block;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  em,
  small {
    color: var(--el-text-color-secondary);
    font-size: 12px;
    font-style: normal;
  }

  strong {
    color: var(--text-primary);
    font-size: 13px;
    line-height: 1.22;
  }
}

.step-time {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.2;
  text-align: right;
}

.debug-step-inline {
  padding: 0 12px 12px 54px;
  border-top: 1px solid var(--border-glass-edge);
}

.debug-step-inline pre {
  margin: 0;
  padding: 10px;
  border-radius: 6px;
  background: var(--surface-glass-selected);
  color: var(--el-text-color-primary);
  font-size: 12px;
  white-space: pre-wrap;
  word-break: break-all;
}

.debug-waiting-card {
  display: grid;
  gap: 4px;
  margin-bottom: 8px;
  padding: 10px;
  border: 1px solid color-mix(in srgb, var(--status-warning) 35%, transparent);
  border-radius: 6px;
  background: color-mix(in srgb, var(--status-warning) 8%, transparent);

  strong {
    color: var(--status-warning);
    font-size: 13px;
  }

  span {
    color: var(--el-text-color-primary);
    font-size: 13px;
  }
}

.node-run-summary {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 12px;
}

.node-run-item {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  max-width: 220px;
  padding: 6px 9px;
  border: 1px solid color-mix(in srgb, var(--status-success) 40%, transparent);
  border-radius: 999px;
  background: var(--surface-glass-selected);
  color: var(--status-success);
  cursor: pointer;
  font-size: 12px;

  span,
  em {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  span {
    font-weight: 700;
  }

  em {
    color: var(--text-muted);
    font-style: normal;
  }

  &.error {
    border-color: color-mix(in srgb, var(--status-danger) 40%, transparent);
    background: var(--surface-glass-selected);
    color: var(--status-danger);
  }

  &.waiting {
    border-color: color-mix(in srgb, var(--status-warning) 40%, transparent);
    background: var(--status-warning-soft);
    color: var(--status-warning);
  }
}

@keyframes debugStepSpin {
  to {
    transform: rotate(360deg);
  }
}

.step-repeat {
  margin-left: 6px;
  font-size: 11px;
  font-weight: 500;
  color: var(--text-secondary);
}

.debug-step-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: 8px;

  span {
    font-size: 12px;
    color: var(--text-secondary);
  }
}

.workflow-debug-variables,
.workflow-debug-runs {
  display: flex;
  flex: 1;
  min-height: 0;
  flex-direction: column;
  gap: 8px;
  overflow: auto;
}

.debug-variable-group {
  border: 1px solid var(--border-readable);
  border-radius: 12px;
  padding: 8px 10px;

  summary {
    display: flex;
    align-items: baseline;
    gap: 8px;
    cursor: pointer;

    span {
      font-size: 12px;
      color: var(--text-secondary);
    }
  }
}

.debug-variable-row {
  margin-top: 8px;

  code {
    font-size: 12px;
    color: var(--brand-primary);
  }

  pre {
    margin: 4px 0 0;
    max-height: 220px;
    overflow: auto;
    font-size: 12px;
    white-space: pre-wrap;
    word-break: break-all;
  }
}

.debug-run-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid var(--border-readable);
  border-radius: 10px;
  background: transparent;
  color: var(--text-primary);
  text-align: left;
  cursor: pointer;

  &.active {
    border-color: var(--brand-primary);
  }

  .debug-run-main {
    min-width: 0;
    flex: 1;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    font-size: 12px;
  }
}

.debug-run-status {
  flex: none;
  padding: 1px 6px;
  border-radius: 6px;
  font-size: 11px;

  &.is-success { background: rgba(34, 197, 94, 0.14); color: var(--status-success); }
  &.is-error { background: rgba(239, 68, 68, 0.14); color: var(--status-danger, #dc2626); }
  &.is-waiting { background: rgba(234, 179, 8, 0.16); color: var(--status-warning, #b45309); }
}

.debug-run-summary-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: 10px;
  background: var(--surface-solid-control);
  font-size: 12px;

  .summary-pill {
    padding: 2px 8px;
    border-radius: 999px;
    font-size: 11px;
    font-weight: 700;
  }

  &.is-success .summary-pill {
    background: color-mix(in srgb, var(--status-success) 14%, transparent);
    color: var(--status-success);
  }

  &.is-error .summary-pill {
    background: color-mix(in srgb, var(--status-danger) 14%, transparent);
    color: var(--status-danger);
  }

  &.is-waiting .summary-pill {
    background: color-mix(in srgb, var(--status-warning) 16%, transparent);
    color: var(--status-warning);
  }

  .summary-stat {
    color: var(--text-secondary);
  }

  .summary-waterfall-toggle {
    padding: 2px 7px;
    border: 1px solid var(--border-subtle);
    border-radius: 6px;
    background: transparent;
    color: var(--text-secondary);
    font-size: 11px;
    cursor: pointer;

    &:hover {
      border-color: var(--border-focus);
      color: var(--brand-on-surface);
    }
  }

  .summary-trace-copy {
    margin-left: auto;
    padding: 2px 7px;
    border: 1px solid var(--border-subtle);
    border-radius: 6px;
    background: transparent;
    color: var(--text-muted);
    font: 11px/1.4 Consolas, monospace;
    cursor: pointer;

    &:hover {
      border-color: var(--border-focus);
      color: var(--brand-on-surface);
    }
  }
}

.debug-payload-wrap {
  position: relative;

  .debug-copy-btn {
    position: absolute;
    top: 4px;
    right: 4px;
    z-index: 1;
    padding: 2px 6px;
    font-size: 11px;
  }
}

.debug-error-pre {
  border: 1px solid color-mix(in srgb, var(--status-danger) 28%, transparent);
  color: var(--status-danger) !important;
}

.debug-console-logs {
  margin-top: 8px;
  display: grid;
  gap: 4px;

  strong {
    color: var(--text-secondary);
    font-size: 11px;
  }

  pre {
    background: var(--code-surface);
    color: var(--code-text);
  }
}

.debug-variable-row-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.step-json-badge {
  display: inline-block;
  margin-left: 6px;
  padding: 0 5px;
  border-radius: 4px;
  background: color-mix(in srgb, var(--brand-primary) 14%, transparent);
  color: var(--brand-on-surface);
  font-size: 10px;
  font-weight: 700;
  vertical-align: middle;
}

.step-pin-badge {
  display: inline-block;
  margin-left: 6px;
  padding: 0 5px;
  border-radius: 4px;
  background: color-mix(in srgb, var(--status-warning) 16%, transparent);
  color: var(--status-warning);
  font-size: 10px;
  font-weight: 800;
  vertical-align: middle;
}

.step-tokens {
  display: block;
  margin-top: 2px;
  color: var(--text-muted);
  font-size: 10px;
  font-weight: 600;
}

.debug-structured-block {
  margin-bottom: 10px;
  padding: 8px 10px;
  border: 1px solid color-mix(in srgb, var(--brand-primary) 24%, var(--border-subtle));
  border-radius: 8px;
  background: color-mix(in srgb, var(--brand-primary) 5%, var(--surface-solid-control));
}

.debug-structured-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 4px;

  strong {
    color: var(--brand-on-surface);
    font-size: 11px;
  }
}

.debug-step-metrics-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  padding: 8px 0 4px;
}

.step-metric-chip {
  padding: 2px 7px;
  border-radius: 6px;
  border: 1px solid var(--border-subtle);
  background: var(--surface-solid-control);
  color: var(--text-secondary);
  font-size: 11px;
  font-variant-numeric: tabular-nums;

  &.is-prompt {
    color: var(--brand-on-surface);
    border-color: color-mix(in srgb, var(--brand-primary) 28%, var(--border-subtle));
  }

  &.is-completion {
    color: var(--status-success);
    border-color: color-mix(in srgb, var(--status-success) 28%, var(--border-subtle));
  }
}
</style>
