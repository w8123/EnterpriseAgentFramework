<template>
  <AppDrawer
    v-model="open"
    title="工作流调试台（当前工作副本）"
    class="studio-debug-drawer"
    modal-class="studio-debug-drawer-overlay"
    size="min(960px, 58vw)"
    direction="rtl"
    :modal="false"
    :modal-penetrable="true"
    :lock-scroll="false"
  >
    <template #header>
      <div class="debug-drawer-head">
        <strong>工作流调试台（当前工作副本）</strong>
        <div class="debug-drawer-head-actions">
          <el-button
            size="small"
            plain
            data-testid="studio-open-time-travel-btn"
            @click="timeTravelOpen = true"
          >
            时间旅行检查点
          </el-button>
          <el-button
            v-if="canReadOnlyTrial"
            size="small"
            plain
            :disabled="debugLoading || conversationBusy"
            @click="$emit('switch-trial')"
          >
            切换只读试运行
          </el-button>
          <el-popover
            placement="bottom-end"
            trigger="click"
            width="560"
            popper-class="debug-advanced-popover app-frosted-overlay"
          >
            <template #reference>
              <el-button class="debug-advanced-trigger" plain :icon="Operation">
                高级调试{{ activeMockCount ? ` · ${activeMockCount}` : '' }}
              </el-button>
            </template>
            <WorkflowDebugAdvancedCollapse
              v-model:replay-trace-input="replayTraceInput"
              v-model:selected-recent-trace-id="selectedRecentTraceId"
              v-model:pin-node-id-input="pinNodeIdInput"
              v-model:pin-output-input="pinOutputInput"
              v-model:variable-overrides-input="variableOverridesInput"
              v-model:batch-dataset-text="batchDatasetText"
              :variable-preview="variablePreview"
              :run-result="runResult"
              :current-trace-id="currentTraceId"
              :trace-nodes="traceNodes"
              :recent-runs="recentRuns"
              :recent-runs-placeholder="recentRunsPlaceholder"
              :replay-summary="replaySummary"
              :node-trace-list="nodeTraceList"
              :debug-loading="debugLoading"
              :trace-replay-loading="traceReplayLoading"
              :recent-runs-loading="recentRunsLoading"
              :recent-run-label="recentRunLabel"
              :pinned-outputs="pinnedOutputs"
              :pinnable-nodes="pinnableNodes"
              :pinned-node-count="pinnedNodeCount"
              :variable-override-count="variableOverrideCount"
              :active-mock-count="activeMockCount"
              :batch-running="batchRunning"
              :batch-progress="batchProgress"
              :batch-results="batchResults"
              @run-published="$emit('run-published')"
              @load-trace-replay="$emit('load-trace-replay')"
              @clear-trace-replay="$emit('clear-trace-replay')"
              @recent-trace-change="$emit('recent-trace-change', $event)"
              @load-recent-runs="$emit('load-recent-runs')"
              @open-runops="$emit('open-runops', $event)"
              @open-node-trace="$emit('open-node-trace', $event)"
              @add-pin="handleAddPin"
              @clear-pinned-outputs="$emit('clear-pinned-outputs')"
              @unpin-node-output="unpinStepOutput"
              @apply-variable-overrides="handleApplyVariableOverrides"
              @clear-variable-overrides-input="handleClearVariableOverrides"
              @run-batch="handleRunBatch"
              @download-batch-csv="downloadBatchCsv"
            />
          </el-popover>
        </div>
      </div>
    </template>
    <div class="debug-body" :class="debugSessionVisualClass(session?.status)">
      <div class="debug-session-grid">
        <section class="debug-chat-panel" :class="debugSessionVisualClass(session?.status)">
          <ConversationView
            class="debug-chat-conversation"
            chrome="inline"
            density="comfortable"
            surface="admin"
            atmosphere
            :snapshot="conversationSnapshot"
            :resolve-status-hint="resolveStatusHint"
            :resolve-thinking-presentation="resolveThinkingPresentation"
            hide-composer
            @stop="$emit('cancel-session')"
            @retry="$emit('restore-session')"
            @interaction-submit="handleInteractionSubmit"
            @interaction-cancel="$emit('interaction-cancel', $event)"
          >
            <template #empty>
              <el-empty description="输入问题后开始一次可恢复调试会话" />
            </template>
            <template #composer>
              <section class="debug-chat-composer">
                <template v-if="initialChatField">
                  <el-input
                    v-model="debugInputParams[initialChatField.name]"
                    type="textarea"
                    :rows="3"
                    resize="none"
                    :placeholder="`${initialChatField.description || '输入测试消息...'}（Ctrl+Enter 运行）`"
                    :disabled="conversationBusy"
                    @keydown.ctrl.enter.prevent="triggerRunFromShortcut"
                    @keydown.meta.enter.prevent="triggerRunFromShortcut"
                  />
                  <div class="debug-actions">
                    <el-tooltip content="运行当前工作副本" placement="top" :trigger-keys="[]">
                      <el-button
                        type="primary"
                        circle
                        :icon="SendIcon"
                        :loading="conversationBusy"
                        aria-label="运行当前工作副本"
                        @click="$emit('run-working-copy')"
                      />
                    </el-tooltip>
                  </div>
                </template>
                <UnifiedInteractionRenderer
                  v-else-if="initialUiRequest"
                  :request="initialUiRequest"
                  @submit="handleInitialInteractionSubmit"
                  @cancel="$emit('interaction-cancel', WORKFLOW_INITIAL_INPUT_ID)"
                />
                <template v-else-if="conversationSnapshot.turnStatus !== 'waiting'">
                  <el-input
                    v-model="debugMessage"
                    type="textarea"
                    :rows="3"
                    resize="none"
                    placeholder="输入测试消息...（Ctrl+Enter 运行）"
                    :disabled="conversationBusy"
                    @keydown.ctrl.enter.prevent="triggerRunFromShortcut"
                    @keydown.meta.enter.prevent="triggerRunFromShortcut"
                  />
                  <div class="debug-actions">
                    <el-tooltip content="运行当前工作副本" placement="top" :trigger-keys="[]">
                      <el-button
                        type="primary"
                        circle
                        :icon="SendIcon"
                        :loading="conversationBusy"
                        aria-label="运行当前工作副本"
                        @click="$emit('run-working-copy')"
                      />
                    </el-tooltip>
                  </div>
                </template>
              </section>
            </template>
          </ConversationView>
        </section>

        <WorkflowDebugInspectorPanel
          :run-result="runResult"
          :session="session"
          :steps="steps"
          :selected-step-index="selectedStepIndex"
          :current-trace-id="currentTraceId"
          :recent-runs="recentRuns"
          :node-trace-list="nodeTraceList"
          :recent-runs-loading="recentRunsLoading"
          :conversation-busy="conversationBusy"
          :recent-run-label="recentRunLabel"
          :is-step-running="isStepRunning"
          :waiting-output="waitingOutput"
          :is-step-pinned="isStepPinned"
          @clear-session-view="$emit('clear-session-view')"
          @load-recent-runs="$emit('load-recent-runs')"
          @select-step="$emit('select-step', $event)"
          @rerun-from="$emit('rerun-from', $event)"
          @pin-step-output="pinStepOutput"
          @unpin-step-output="unpinStepOutput"
          @recent-trace-change="$emit('recent-trace-change', $event)"
          @open-node-trace="$emit('open-node-trace', $event)"
          @open-runops="$emit('open-runops', $event)"
        />
      </div>

      <div v-if="result" class="debug-result">
        <div class="result-section">
          <strong>发布版本回答：</strong>
          <div>{{ result.answer }}</div>
        </div>
        <div v-if="opsItems.length" class="result-section">
          <strong>生产运行信息：</strong>
          <div class="runtime-insights">
            <div v-for="item in opsItems" :key="item.label" class="runtime-insight">
              <span>{{ item.label }}</span>
              <strong>{{ item.value }}</strong>
            </div>
          </div>
        </div>
      </div>
    </div>
    <WorkflowTimeTravelDrawer
      v-if="timeTravelOpen"
      v-model="timeTravelOpen"
      :project-code="projectCode || null"
      :initial-execution-id="resolvedRecentExecutionId"
    />
  </AppDrawer>
</template>

<script setup lang="ts">
import { computed, ref, toRef } from 'vue'
import { Operation } from '@element-plus/icons-vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import WorkflowTimeTravelDrawer from '@/views/runops/components/WorkflowTimeTravelDrawer.vue'
import SendIcon from '@/components/icons/SendIcon.vue'
import {
  ConversationView,
  UnifiedInteractionRenderer,
  WORKFLOW_INITIAL_INPUT_ID,
  type ConversationMessage,
  type ConversationSnapshot,
  type UiRequestV1,
} from '@/conversation'
import type { ChatResponse } from '@/types/chat'
import type { RunSummary } from '@/types/runops'
import type { StudioFieldSchema } from '@/types/studio'
import type { TraceNode } from '@/types/trace'
import type {
  WorkflowDebugRunResult,
  WorkflowDebugSessionView,
  WorkflowDebugStepResult,
} from '@/types/workflow'
import type { WorkflowNodeTraceState } from '@/views/workflow/composables/workflowStudioTrace'
import { useWorkflowDebugMocking } from '@/views/workflow/composables/useWorkflowDebugMocking'
import {
  useWorkflowDebugBatchRun,
  type DebugBatchRowRunner,
} from '@/views/workflow/composables/useWorkflowDebugBatchRun'
import {
  debugSessionVisualClass,
  resolveWorkflowStatusHint,
  resolveWorkflowThinkingPresentation,
} from '@/views/workflow/composables/workflowDebugPresentation'
import WorkflowDebugAdvancedCollapse from './WorkflowDebugAdvancedCollapse.vue'
import WorkflowDebugInspectorPanel from './WorkflowDebugInspectorPanel.vue'

interface DebugMetricItem {
  label: string
  value: string
}

const props = defineProps<{
  variablePreview: unknown
  runResult: WorkflowDebugRunResult | null
  result: ChatResponse | null
  session: WorkflowDebugSessionView | null
  conversationSnapshot: ConversationSnapshot
  initialChatField: StudioFieldSchema | null
  initialUiRequest: UiRequestV1 | null
  debugInputParams: Record<string, unknown>
  steps: WorkflowDebugStepResult[]
  selectedStepIndex: number | null
  currentTraceId: string
  traceNodes: TraceNode[]
  recentRuns: RunSummary[]
  recentRunsPlaceholder: string
  replaySummary: DebugMetricItem[]
  nodeTraceList: WorkflowNodeTraceState[]
  opsItems: DebugMetricItem[]
  debugLoading: boolean
  traceReplayLoading: boolean
  recentRunsLoading: boolean
  conversationBusy: boolean
  recentRunLabel: (run: RunSummary) => string
  isStepRunning: (step: WorkflowDebugStepResult) => boolean
  waitingOutput: (step: WorkflowDebugStepResult) => Record<string, unknown> | null
  pinnedOutputs?: Record<string, unknown>
  variableOverrides?: Record<string, unknown>
  pinnableNodes?: Array<{ id: string; label: string }>
  canReadOnlyTrial?: boolean
  projectCode?: string | null
  runBatchRow?: DebugBatchRowRunner
}>()

const emit = defineEmits<{
  (event: 'run-published'): void
  (event: 'load-trace-replay'): void
  (event: 'clear-trace-replay'): void
  (event: 'recent-trace-change', value: string | number | boolean | undefined): void
  (event: 'load-recent-runs'): void
  (event: 'open-runops', traceId: string): void
  (event: 'open-node-trace', nodeId: string): void
  (event: 'cancel-session'): void
  (event: 'restore-session'): void
  (event: 'interaction-submit', interactionId: string, action: string, values: Record<string, unknown>): void
  (event: 'interaction-cancel', interactionId: string): void
  (event: 'run-working-copy'): void
  (event: 'clear-session-view'): void
  (event: 'select-step', index: number): void
  (event: 'rerun-from', nodeId: string): void
  (event: 'pin-node-output', nodeId: string, output: unknown): void
  (event: 'unpin-node-output', nodeId: string): void
  (event: 'clear-pinned-outputs'): void
  (event: 'update-variable-overrides', overrides: Record<string, unknown>): void
  (event: 'clear-variable-overrides'): void
  (event: 'switch-trial'): void
}>()

const open = defineModel<boolean>('open', { required: true })
const replayTraceInput = defineModel<string>('replayTraceInput', { required: true })
const selectedRecentTraceId = defineModel<string>('selectedRecentTraceId', { required: true })
const debugMessage = defineModel<string>('debugMessage', { required: true })
const timeTravelOpen = ref(false)
const resolvedRecentExecutionId = computed(() => {
  const activeRun = props.recentRuns.find((r) => r.traceId === selectedRecentTraceId.value)
    || props.recentRuns.find((r) => r.traceId === props.currentTraceId)
    || props.recentRuns[0]
  const raw = activeRun?.metadata?.executionId
  return typeof raw === 'string' ? raw.trim() : ''
})

const {
  pinNodeIdInput,
  pinOutputInput,
  pinnedNodeCount,
  variableOverridesInput,
  variableOverrideCount,
  activeMockCount,
  handleApplyVariableOverrides,
  handleClearVariableOverrides,
  handleAddPin,
  isStepPinned,
  pinStepOutput,
  unpinStepOutput,
} = useWorkflowDebugMocking({
  pinnedOutputs: toRef(props, 'pinnedOutputs'),
  variableOverrides: toRef(props, 'variableOverrides'),
  onPinNodeOutput: (nodeId, output) => emit('pin-node-output', nodeId, output),
  onUnpinNodeOutput: (nodeId) => emit('unpin-node-output', nodeId),
  onUpdateVariableOverrides: (overrides) => emit('update-variable-overrides', overrides),
  onClearVariableOverrides: () => emit('clear-variable-overrides'),
})

const {
  batchDatasetText,
  batchRunning,
  batchProgress,
  batchResults,
  handleRunBatch,
  downloadBatchCsv,
} = useWorkflowDebugBatchRun({
  runBatchRow: toRef(props, 'runBatchRow'),
})

function handleInteractionSubmit(
  interactionId: string,
  action: string,
  values: Record<string, unknown>,
) {
  emit('interaction-submit', interactionId, action, values)
}

function handleInitialInteractionSubmit(action: string, values: Record<string, unknown>) {
  emit('interaction-submit', WORKFLOW_INITIAL_INPUT_ID, action, values)
}

function triggerRunFromShortcut() {
  if (!props.conversationBusy) emit('run-working-copy')
}

const resolveStatusHint = (message: ConversationMessage) =>
  resolveWorkflowStatusHint(message, props.steps)

const resolveThinkingPresentation = (message: ConversationMessage) =>
  resolveWorkflowThinkingPresentation(message, props.steps)
</script>

<style scoped lang="scss">
:global(.studio-debug-drawer-overlay) {
  pointer-events: none;
}

:global(.studio-debug-drawer-overlay .studio-debug-drawer),
:global(.studio-debug-drawer-overlay .studio-debug-drawer.app-drawer.el-drawer) {
  pointer-events: auto;
  min-width: min(760px, 100vw);
  --glass-tint: var(--surface-glass-overlay);
  background: var(--surface-glass-overlay);
}

:global(.studio-debug-drawer-overlay .studio-debug-drawer.rtl.open),
:global(.studio-debug-drawer.rtl.open) {
  transform: translateX(0) !important;
}

:global(.studio-debug-drawer-overlay .studio-debug-drawer .el-drawer__header) {
  display: flex;
  align-items: center;
  margin-bottom: 0;
  padding: 22px 28px 18px;
  border-bottom: 1px solid var(--border-glass-edge);
}

:global(.studio-debug-drawer-overlay .studio-debug-drawer .el-drawer__close-btn) {
  color: var(--text-secondary);
}

:global(.studio-debug-drawer-overlay .studio-debug-drawer .el-drawer__title) {
  color: var(--text-primary);
  font-weight: 800;
  letter-spacing: 0;
}

:global(.studio-debug-drawer-overlay .studio-debug-drawer .el-drawer__body) {
  padding: 18px 0 0;
  overflow: hidden;
  background: transparent;
}

.debug-body {
  display: flex;
  flex-direction: column;
  height: calc(100vh - 82px);
  min-height: 0;
  padding: 0 20px 22px;
  position: relative;
  overflow: hidden;
  color: var(--text-primary);
}

.debug-session-grid {
  display: grid;
  grid-template-columns: minmax(360px, 1fr) minmax(300px, 0.92fr);
  align-items: stretch;
  gap: 14px;
  flex: 1;
  min-height: 0;
}

.debug-chat-panel {
  min-width: 0;
  min-height: 0;
  height: 100%;
  padding: 14px;
  border: 1px solid transparent;
  border-radius: 16px;
  background: var(--surface-glass-inset);
  box-shadow: 0 22px 56px rgba(15, 23, 42, 0.1);
  display: flex;
  flex-direction: column;
  position: relative;
  isolation: isolate;
  overflow: hidden;

  .debug-chat-conversation {
    flex: 1;
    min-height: 0;
    border: none;
    background: transparent;
    border-radius: inherit;
  }

  &::before,
  &::after {
    content: '';
    position: absolute;
    pointer-events: none;
  }

  &::before {
    inset: -2px;
    z-index: 0;
    border-radius: inherit;
    background: conic-gradient(from 140deg, var(--brand-primary), var(--status-info), var(--status-success), var(--brand-primary), var(--brand-primary));
    opacity: 0;
    filter: blur(1px);
  }

  &::after {
    inset: 1px;
    z-index: 1;
    border-radius: 15px;
    background:
      radial-gradient(circle at 14% 0%, rgb(var(--brand-primary-rgb) / 0.08), transparent 34%),
      radial-gradient(circle at 92% 12%, color-mix(in srgb, var(--status-info) 8%, transparent), transparent 28%),
      var(--surface-solid-panel);
  }

  > * {
    position: relative;
    z-index: 2;
  }

  &.is-running::before {
    opacity: 0.78;
    animation: debugAuraSpin 5.8s linear infinite, debugPulseGlow 2.6s ease-in-out infinite;
  }

  &.is-waiting::before {
    background: conic-gradient(from 120deg, var(--status-warning), var(--brand-primary), var(--status-info), var(--status-danger), var(--status-warning));
    opacity: 0.72;
    animation: debugAuraSpin 7.2s linear infinite;
  }

  &.is-success {
    background:
      linear-gradient(var(--surface-glass-control), var(--surface-glass-control)) padding-box,
      linear-gradient(135deg, color-mix(in srgb, var(--status-success) 56%, transparent), color-mix(in srgb, var(--status-info) 24%, transparent)) border-box;
  }

  &.is-error {
    background:
      linear-gradient(var(--surface-glass-control), var(--surface-glass-control)) padding-box,
      linear-gradient(135deg, color-mix(in srgb, var(--status-danger) 62%, transparent), rgb(var(--brand-primary-rgb) / 0.28)) border-box;
  }
}

.debug-chat-composer {
  margin-top: 0;
  padding: var(--reachai-chat-composer-padding, 12px 16px 14px);
  border: 0;
  border-radius: 0;

  :deep(.el-textarea__inner),
  :deep(.el-input__wrapper) {
    border-radius: 0;
    color: var(--reachai-chat-text, var(--text-primary));
    background: transparent;
    box-shadow: none;
  }

  :deep(.el-textarea__inner) {
    min-height: 64px !important;
    padding: 10px 4px;
    line-height: 1.6;
  }

  :deep(.el-textarea__inner::placeholder) {
    color: var(--reachai-chat-text-muted, var(--text-muted));
    opacity: 1;
  }

  .debug-actions .el-button--primary {
    width: 42px;
    height: 42px;
    border: 0;
    background: linear-gradient(
      135deg,
      var(--reachai-chat-primary-soft, var(--brand-primary)),
      var(--reachai-chat-primary, var(--brand-primary))
    );
    box-shadow: 0 12px 26px rgb(var(--reachai-chat-primary-rgb, 99 102 241) / 0.28);
  }
}

.debug-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 10px;
}

.debug-drawer-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
  padding-right: 34px;

  strong {
    color: var(--text-primary);
    font-size: 16px;
    font-weight: 850;
  }
}

.debug-drawer-head-actions {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.debug-result {
  display: grid;
  gap: 6px;
  min-width: 0;
  min-height: 180px;

  strong {
    font-size: 12px;
  }

  pre {
    overflow: auto;
    max-height: 180px;
    margin: 0;
    padding: 10px;
    border: 1px solid var(--border-glass-edge);
    border-radius: 6px;
    background: var(--surface-glass-inset);
    color: var(--el-text-color-primary);
    font-family: Consolas, Monaco, 'Courier New', monospace;
    font-size: 11px;
    line-height: 1.5;
  }
}

.result-section {
  margin-bottom: 12px;

  pre {
    padding: 8px;
    border-radius: 4px;
    background: var(--surface-glass-selected);
    font-size: 12px;
    white-space: pre-wrap;
    word-break: break-all;
  }
}

.runtime-insights {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
  margin-top: 8px;
}

.runtime-insight {
  padding: 10px;
  border: 1px solid var(--border-glass-edge);
  border-radius: 8px;
  background: var(--surface-glass-inset);

  span {
    display: block;
    margin-bottom: 4px;
    color: var(--el-text-color-secondary);
    font-size: 12px;
  }

  strong {
    color: var(--el-text-color-primary);
    word-break: break-word;
  }
}

.debug-advanced-trigger {
  border-color: rgb(var(--brand-primary-rgb) / 0.22);
  color: var(--brand-on-surface);
  background: var(--surface-glass-control);
  box-shadow: 0 10px 24px rgb(var(--brand-primary-rgb) / 0.08);
  backdrop-filter: blur(12px) saturate(1.12);
}

:global(.debug-advanced-popover) {
  max-width: min(560px, calc(100vw - 40px));
}

@media (prefers-reduced-motion: reduce) {
  .debug-chat-panel.is-running::before,
  .debug-chat-panel.is-waiting::before {
    animation: none;
  }
}

@keyframes debugAuraSpin {
  to {
    transform: rotate(360deg);
  }
}

@keyframes debugPulseGlow {
  0%,
  100% {
    opacity: 0.58;
  }

  50% {
    opacity: 0.9;
  }
}
</style>
