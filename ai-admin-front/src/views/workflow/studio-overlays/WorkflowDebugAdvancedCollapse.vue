<template>
  <el-collapse class="debug-advanced-collapse debug-advanced-popover-collapse">
    <el-collapse-item name="variables">
      <template #title>
        <span class="debug-collapse-title">高级调试：变量与状态快照</span>
      </template>
      <div class="result-section">
        <strong>变量映射合同：</strong>
        <pre>{{ JSON.stringify(variablePreview, null, 2) }}</pre>
      </div>
      <div v-if="runResult" class="result-section">
        <strong>最终状态快照：</strong>
        <pre>{{ stringifyDebugPayload(runResult.stateSnapshot) }}</pre>
      </div>
    </el-collapse-item>

    <el-collapse-item name="trace">
      <template #title>
        <span class="debug-collapse-title">高级调试：Trace 回放与生产运行</span>
      </template>
      <div class="trace-replay-panel">
        <div class="trace-replay-row debug-production-row">
          <div>
            <strong>发布版本验证</strong>
            <span>使用已发布 ACTIVE 版本图规范运行，用于和当前工作副本调试结果对照。</span>
          </div>
          <el-button :loading="debugLoading" @click="$emit('run-published')">
            发布版本验证
          </el-button>
        </div>
        <div class="trace-replay-row">
          <el-input
            v-model="replayTraceInput"
            clearable
            placeholder="输入 traceId 回放到画布"
            @keyup.enter="$emit('load-trace-replay')"
          />
          <el-button type="primary" plain :loading="traceReplayLoading" @click="$emit('load-trace-replay')">
            回放
          </el-button>
          <el-button :disabled="!currentTraceId" @click="$emit('clear-trace-replay')">
            清除
          </el-button>
        </div>
        <div class="trace-replay-row">
          <el-select
            v-model="selectedRecentTraceId"
            filterable
            clearable
            :placeholder="recentRunsPlaceholder"
            style="width: 100%"
            @change="$emit('recent-trace-change', $event)"
          >
            <el-option
              v-for="run in recentRuns"
              :key="run.traceId"
              :label="recentRunLabel(run)"
              :value="run.traceId"
            />
          </el-select>
          <el-button :loading="recentRunsLoading" @click="$emit('load-recent-runs')">
            刷新
          </el-button>
        </div>
      </div>
      <div v-if="currentTraceId" class="result-section trace-detail-section">
        <div class="debug-section-head">
          <div>
            <strong>链路详情</strong>
            <span>{{ currentTraceId }}</span>
          </div>
          <el-button
            type="primary"
            size="small"
            @click="$emit('open-runops', currentTraceId)"
          >查看运行详情</el-button>
        </div>
        <div v-if="replaySummary.length" class="runtime-insights workflow-replay-summary">
          <div v-for="item in replaySummary" :key="item.label" class="runtime-insight">
            <span>{{ item.label }}</span>
            <strong>{{ item.value }}</strong>
          </div>
        </div>
        <div v-if="nodeTraceList.length" class="node-run-summary">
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
        <TraceTimeline :nodes="traceNodes" />
      </div>
      <el-empty v-else description="需要排查生产调用时，再输入 traceId 回放" />
    </el-collapse-item>

    <el-collapse-item name="pinning">
      <template #title>
        <span class="debug-collapse-title">
          节点输出 Pin / Mock 与变量覆盖{{ activeMockCount ? `（已启用 ${activeMockCount}）` : '' }}
        </span>
      </template>
      <div class="debug-pin-panel">
        <p class="debug-pin-hint">在沙箱调试运行中跳过指定节点并返回固定 Mock 输出，或注入变量覆盖（不影响生产/只读试运行）。</p>
        <div class="debug-pin-form">
          <el-select
            v-if="pinnableNodes?.length"
            v-model="pinNodeIdInput"
            size="small"
            filterable
            allow-create
            default-first-option
            clearable
            placeholder="选择或输入节点 ID（如 llm_1）"
            style="width: 100%"
          >
            <el-option
              v-for="node in pinnableNodes"
              :key="node.id"
              :label="node.label ? `${node.label} (${node.id})` : node.id"
              :value="node.id"
            />
          </el-select>
          <el-input v-else v-model="pinNodeIdInput" size="small" placeholder="节点 ID（如 llm_1）" />
          <el-input
            v-model="pinOutputInput"
            size="small"
            type="textarea"
            :rows="2"
            placeholder='固定输出（纯文本或 JSON，如 {"priority":1}）'
          />
          <div class="debug-pin-actions">
            <el-button size="small" type="primary" plain @click="$emit('add-pin')">固定输出</el-button>
            <el-button size="small" :disabled="!pinnedNodeCount" @click="$emit('clear-pinned-outputs')">清空全部</el-button>
          </div>
        </div>
        <div v-if="pinnedNodeCount" class="debug-pin-list">
          <div v-for="(val, key) in pinnedOutputs || {}" :key="key" class="debug-pin-item">
            <code>{{ key }}</code>
            <span class="debug-pin-preview">{{ stringifyDebugPayload(val) }}</span>
            <el-button link type="danger" size="small" @click="$emit('unpin-node-output', String(key))">移除</el-button>
          </div>
        </div>
        <div class="debug-override-section">
          <div class="debug-override-head">
            <strong>变量覆盖（JSON）</strong>
            <span v-if="variableOverrideCount" class="debug-override-count">已生效 {{ variableOverrideCount }} 项</span>
          </div>
          <el-input
            v-model="variableOverridesInput"
            size="small"
            type="textarea"
            :rows="2"
            placeholder='例如 {"params.user":"alice","var.flag":true}'
          />
          <div class="debug-pin-actions">
            <el-button size="small" type="primary" plain @click="$emit('apply-variable-overrides')">应用变量覆盖</el-button>
            <el-button size="small" :disabled="!variableOverrideCount" @click="$emit('clear-variable-overrides-input')">清空覆盖</el-button>
          </div>
        </div>
      </div>
    </el-collapse-item>

    <el-collapse-item name="batch">
      <template #title>
        <span class="debug-collapse-title">批量试跑（CSV / JSON 数据集）</span>
      </template>
      <div class="debug-batch-panel">
        <el-input
          v-model="batchDatasetText"
          type="textarea"
          :rows="4"
          placeholder='粘贴 CSV（含表头）或 JSON 数组，如 [{"orderId":"ORD-1"},{"orderId":"ORD-2"}]'
        />
        <div class="debug-pin-actions">
          <el-button size="small" type="primary" :loading="batchRunning" @click="$emit('run-batch')">
            {{ batchRunning ? `运行中 (${batchProgress.done}/${batchProgress.total})` : '批量试跑' }}
          </el-button>
          <el-button size="small" :disabled="!batchResults.length" @click="$emit('download-batch-csv')">
            导出 CSV
          </el-button>
        </div>
        <div v-if="batchResults.length" class="debug-batch-results">
          <div class="debug-batch-summary">
            通过 {{ batchResults.filter((r) => r.success).length }} / {{ batchResults.length }}
          </div>
          <div v-for="row in batchResults" :key="row.index" class="debug-pin-item">
            <span>#{{ row.index + 1 }} {{ row.success ? '✓' : '✗' }} ({{ row.elapsedMs }}ms)</span>
            <span class="debug-pin-preview">{{ row.success ? row.answer : row.error }}</span>
          </div>
        </div>
      </div>
    </el-collapse-item>
  </el-collapse>
</template>

<script setup lang="ts">
import TraceTimeline from '@/components/TraceTimeline.vue'
import type { RunSummary } from '@/types/runops'
import type { TraceNode } from '@/types/trace'
import type { WorkflowDebugRunResult } from '@/types/workflow'
import type { BatchRunRowResult } from '@/utils/workflowBatchRunner'
import {
  formatElapsed,
  stringifyDebugPayload,
  type WorkflowNodeTraceState,
} from '@/views/workflow/composables/workflowStudioTrace'

interface DebugMetricItem {
  label: string
  value: string
}

defineProps<{
  variablePreview: unknown
  runResult: WorkflowDebugRunResult | null
  currentTraceId: string
  traceNodes: TraceNode[]
  recentRuns: RunSummary[]
  recentRunsPlaceholder: string
  replaySummary: DebugMetricItem[]
  nodeTraceList: WorkflowNodeTraceState[]
  debugLoading: boolean
  traceReplayLoading: boolean
  recentRunsLoading: boolean
  recentRunLabel: (run: RunSummary) => string
  pinnedOutputs?: Record<string, unknown>
  pinnableNodes?: Array<{ id: string; label: string }>
  pinnedNodeCount: number
  variableOverrideCount: number
  activeMockCount: number
  batchRunning: boolean
  batchProgress: { done: number; total: number }
  batchResults: BatchRunRowResult[]
}>()

defineEmits<{
  (event: 'run-published'): void
  (event: 'load-trace-replay'): void
  (event: 'clear-trace-replay'): void
  (event: 'recent-trace-change', value: string | number | boolean | undefined): void
  (event: 'load-recent-runs'): void
  (event: 'open-runops', traceId: string): void
  (event: 'open-node-trace', nodeId: string): void
  (event: 'add-pin'): void
  (event: 'clear-pinned-outputs'): void
  (event: 'unpin-node-output', nodeId: string): void
  (event: 'apply-variable-overrides'): void
  (event: 'clear-variable-overrides-input'): void
  (event: 'run-batch'): void
  (event: 'download-batch-csv'): void
}>()

const replayTraceInput = defineModel<string>('replayTraceInput', { required: true })
const selectedRecentTraceId = defineModel<string>('selectedRecentTraceId', { required: true })
const pinNodeIdInput = defineModel<string>('pinNodeIdInput', { required: true })
const pinOutputInput = defineModel<string>('pinOutputInput', { required: true })
const variableOverridesInput = defineModel<string>('variableOverridesInput', { required: true })
const batchDatasetText = defineModel<string>('batchDatasetText', { required: true })
</script>

<style scoped lang="scss">
.debug-section-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;

  strong,
  span {
    display: block;
  }

  strong {
    color: var(--text-primary);
    font-weight: 800;
  }

  span {
    margin-top: 3px;
    color: var(--text-muted);
    font-size: 12px;
  }
}

.debug-advanced-collapse {
  margin-top: 14px;
  border: 1px solid var(--border-readable);
  border-radius: 14px;
  background: var(--surface-glass-control);
  overflow: hidden;
  backdrop-filter: blur(12px);
}

.debug-advanced-popover-collapse {
  max-height: calc(100vh - 150px);
  margin-top: 0;
  border: 0;
  background: transparent;
  overflow: auto;
  backdrop-filter: none;
}

.debug-collapse-title {
  color: var(--el-text-color-secondary);
  font-size: 13px;
  font-weight: 600;
}

.trace-replay-panel {
  display: grid;
  gap: 10px;
  margin-top: 12px;
  padding: 12px;
  border: 1px solid var(--border-glass-edge);
  border-radius: 8px;
  background: var(--surface-glass-inset);
}

.debug-advanced-collapse .trace-replay-panel {
  margin-top: 0;
  margin-bottom: 12px;
}

.trace-replay-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto auto;
  gap: 8px;
  align-items: center;
}

.debug-production-row {
  padding: 10px;
  border: 1px solid var(--border-glass-edge);
  border-radius: 8px;
  background: var(--surface-glass-inset);

  strong,
  span {
    display: block;
  }

  span {
    margin-top: 4px;
    color: var(--el-text-color-secondary);
    font-size: 12px;
    line-height: 1.5;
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

.workflow-replay-summary {
  margin-bottom: 12px;
}

.trace-detail-section {
  margin-top: 12px;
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

.debug-pin-panel,
.debug-batch-panel {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.debug-override-section {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-top: 6px;
  padding-top: 8px;
  border-top: 1px dashed var(--border-subtle);
}

.debug-override-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  color: var(--text-secondary);
}

.debug-override-count {
  color: var(--brand-primary);
  font-weight: 600;
}

.debug-pin-hint,
.debug-batch-summary {
  margin: 0;
  color: var(--text-muted);
  font-size: 12px;
}

.debug-pin-form {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.debug-pin-actions {
  display: flex;
  gap: 8px;
}

.debug-pin-list,
.debug-batch-results {
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 180px;
  overflow-y: auto;
}

.debug-pin-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 6px 8px;
  border-radius: 6px;
  background: var(--surface-solid-control);
  font-size: 12px;
}

.debug-pin-preview {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--text-muted);
}
</style>
