<template>
  <div
    class="studio-node glass-surface-node"
    :class="[
      model.kindClass,
      runClass,
      {
        collapsed,
        'needs-config': model.needsConfig,
        'is-selected': selected,
        'is-pinned': isPinned,
        'has-error-edge': hasErrorEdge,
        'is-rel-highlighted': relHighlightActive,
      },
    ]"
  >
    <div
      v-if="!model.isBoundary"
      class="node-quick-actions"
      role="toolbar"
      aria-label="节点快捷操作"
      @mousedown.stop
    >
      <div class="node-quick-actions-pill">
        <button
          type="button"
          class="node-qa-btn"
          title="单步试跑此节点"
          aria-label="单步试跑"
          @click.stop="emit('quick-test')"
        >
          <el-icon><VideoPlay /></el-icon>
        </button>
        <button
          v-if="!readOnly"
          type="button"
          class="node-qa-btn"
          title="复制节点"
          aria-label="复制节点"
          @click.stop="emit('quick-copy')"
        >
          <el-icon><CopyDocument /></el-icon>
        </button>
        <button
          type="button"
          class="node-qa-btn"
          :class="{ 'is-active': isPinned }"
          :title="isPinned ? '已 Pin Mock 输出（点击管理）' : 'Pin 输出作为 Mock'"
          :aria-label="isPinned ? '管理 Pin 输出' : 'Pin 输出'"
          @click.stop="emit('quick-pin')"
        >
          <el-icon><Lock /></el-icon>
        </button>
        <button
          type="button"
          class="node-qa-btn"
          :class="{ 'is-active': relHighlightActive }"
          :title="relHighlightActive ? '取消上下游链路高亮' : '高亮上下游依赖链路'"
          :aria-label="relHighlightActive ? '取消链路高亮' : '高亮上下游链路'"
          @click.stop="emit('toggle-rel-highlight')"
        >
          <el-icon><Connection /></el-icon>
        </button>
        <button
          v-if="!readOnly"
          type="button"
          class="node-qa-btn is-danger"
          title="删除节点"
          aria-label="删除节点"
          @click.stop="emit('quick-delete')"
        >
          <el-icon><Delete /></el-icon>
        </button>
      </div>
    </div>

    <span
      v-if="diagnosticLevel && (diagnosticCount || 0) > 0"
      class="node-diagnostic-badge"
      :class="`is-${diagnosticLevel}`"
      :title="diagnosticTooltip || (diagnosticLevel === 'error' ? '存在校验阻断项' : '存在配置警告')"
      :aria-label="diagnosticTooltip || `${diagnosticCount} 条诊断`"
    >
      {{ diagnosticCount }}
    </span>

    <Handle v-if="model.hasTarget" type="target" :position="Position.Left" />
    <Handle v-if="model.hasSource" type="source" :position="Position.Right" />
    <button
      v-if="model.hasSource && !readOnly && !collapsed"
      type="button"
      class="handle-quick-add handle-quick-add--main"
      title="添加下一个节点"
      aria-label="添加下一个节点"
      @mousedown.stop
      @click.stop="emit('quick-add')"
    >
      +
    </button>

    <div class="node-icon">
      <ModelProviderIcon v-if="model.modelProvider" class="node-model-provider" :provider="model.modelProvider" :size="20" />
      <el-icon v-else><component :is="iconComponent" /></el-icon>
    </div>
    <div v-if="model.kicker" class="node-kicker">{{ model.kicker }}</div>
    <div v-else class="node-head">
      <span class="node-kind">{{ model.kind }}</span>
      <span class="node-state">{{ model.state }}</span>
    </div>
    <div class="node-label">{{ model.label }}</div>
    <div v-if="model.description" class="node-desc"><span class="node-desc-text">{{ model.description }}</span></div>
    <div v-if="model.routes.length" class="classifier-routes">
      <div
        v-for="route in model.routes"
        :key="route.id"
        class="classifier-route-row"
        :class="{ 'is-default': route.isDefault }"
      >
        <div class="classifier-route-copy">
          <strong>{{ route.label }}</strong>
          <span>{{ route.meta }}</span>
        </div>
        <button
          v-if="!readOnly"
          type="button"
          class="handle-quick-add handle-quick-add--route"
          :title="`在「${route.label}」后添加节点`"
          :aria-label="`在「${route.label}」后添加节点`"
          @mousedown.stop
          @click.stop="emit('quick-add', route.handleId)"
        >
          +
        </button>
        <Handle
          :id="route.handleId"
          type="source"
          :position="Position.Right"
          class="classifier-route-handle"
        />
      </div>
    </div>
    <div v-if="model.showAlias && outputAlias" class="node-alias">输出别名：{{ outputAlias }}</div>
    <div v-if="model.groupBadge || isPinned" class="node-badge-row">
      <div v-if="model.groupBadge" class="node-group-badge">{{ model.groupBadge }}</div>
      <span v-if="isPinned" class="node-pin-badge" title="已固定输出（调试时跳过执行）">Mock</span>
    </div>
    <button v-if="runLabel" class="node-runtime" type="button" @click.stop="emit('open-trace')">
      <span class="runtime-dot"></span>
      <span>{{ runLabel }}</span>
      <span v-if="tokenCost && tokenCost > 0" class="runtime-tokens">{{ formatTokenCost(tokenCost) }}</span>
    </button>
    <div class="node-port-row">
      <span class="node-port-summary">{{ model.ports }}</span>
      <span
        v-if="model.hasErrorHandle || hasErrorEdge"
        class="node-error-branch"
        :class="{ 'is-connected': hasErrorEdge }"
        title="拖出或点击 + 连接失败分支（异常时走此分支）"
      >
        <span class="error-branch-label">失败</span>
        <button
          v-if="!readOnly"
          type="button"
          class="handle-quick-add handle-quick-add--error"
          title="添加失败分支节点"
          aria-label="添加失败分支节点"
          @mousedown.stop
          @click.stop="emit('quick-add', ERROR_BRANCH_HANDLE_ID)"
        >
          +
        </button>
        <Handle
          :id="ERROR_BRANCH_HANDLE_ID"
          type="source"
          :position="Position.Right"
          class="error-route-handle"
        />
      </span>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, type Component } from 'vue'
import { Handle, Position } from '@vue-flow/core'
import {
  Briefcase,
  Coin,
  Collection,
  Connection,
  CopyDocument,
  Delete,
  Document,
  Files,
  Filter,
  Finished,
  Guide,
  Link,
  Lock,
  MagicStick,
  Operation,
  RefreshRight,
  SetUp,
  Share,
  Switch,
  VideoPlay,
} from '@element-plus/icons-vue'
import LlmModelIcon from '@/components/icons/LlmModelIcon.vue'
import ModelProviderIcon from '@/views/model/components/ModelProviderIcon.vue'
import { ERROR_BRANCH_HANDLE_ID } from '@/utils/studio'
import type { StudioNodeCardModel } from './studioNodeCardModel'

const props = defineProps<{
  model: StudioNodeCardModel
  collapsed?: boolean
  outputAlias?: string
  runClass?: string | string[]
  /** Debug/trace state label; the badge shows only while the node has one. */
  runLabel?: string
  readOnly?: boolean
  selected?: boolean
  isPinned?: boolean
  tokenCost?: number | null
  diagnosticLevel?: 'error' | 'warning' | null
  diagnosticCount?: number
  diagnosticTooltip?: string
  hasErrorEdge?: boolean
  relHighlightActive?: boolean
}>()

const emit = defineEmits<{
  'open-trace': []
  'quick-add': [sourceHandle?: string]
  'quick-test': []
  'quick-copy': []
  'quick-pin': []
  'quick-delete': []
  'toggle-rel-highlight': []
}>()

const icons: Record<string, Component> = {
  Briefcase,
  Coin,
  Collection,
  Connection,
  Document,
  Files,
  Filter,
  Finished,
  Guide,
  Link,
  LlmModel: LlmModelIcon,
  MagicStick,
  Operation,
  RefreshRight,
  SetUp,
  Share,
  Switch,
  VideoPlay,
}

const iconComponent = computed(() => icons[props.model.icon] || SetUp)

function formatTokenCost(tokens: number) {
  if (tokens >= 1000) return `${(tokens / 1000).toFixed(1)}k tok`
  return `${tokens} tok`
}
</script>

<style scoped lang="scss">
.studio-node {
  --node-color: var(--brand-on-surface);
  --node-soft: rgba(37, 99, 235, 0.1);
  --node-line: rgba(37, 99, 235, 0.2);
  position: relative;
  box-sizing: border-box;
  width: 240px;
  min-width: 240px;
  max-width: 240px;
  min-height: 118px;
  padding: 20px 14px 0;
  overflow: visible;
  border: 1px solid color-mix(in srgb, var(--node-color) 16%, var(--border-glass-edge));
  border-radius: 16px;
  color: var(--text-primary);
  font-size: 13px;
  transition:
    border-color 0.16s ease,
    box-shadow 0.16s ease,
    transform 0.16s ease;
}

.studio-node::before {
  position: absolute;
  top: 0;
  left: 0;
  right: 0;
  height: 4px;
  border-radius: 15px 15px 0 0;
  background: linear-gradient(90deg, var(--node-color), color-mix(in srgb, var(--node-color) 56%, var(--surface-solid-panel)));
  box-shadow: var(--inner-highlight);
  content: '';
}

.studio-node:hover {
  transform: translateY(-1px);
  border-color: color-mix(in srgb, var(--node-color) 52%, var(--border-readable));
  box-shadow: var(--shadow-glass-node), var(--glass-node-rim), 0 0 0 1px var(--node-line);
}

.studio-node .node-icon {
  position: absolute;
  top: 20px;
  left: 14px;
  display: grid;
  width: 30px;
  height: 30px;
  place-items: center;
  border: 1px solid var(--node-line);
  border-radius: 9px;
  background: var(--node-soft);
  box-shadow: var(--inner-highlight);
  color: var(--node-color);
  font-size: 17px;
  line-height: 1;
}

.studio-node .node-icon .el-icon {
  font-size: 17px;
}

.node-icon .node-model-provider {
  border: 0;
  border-radius: 0;
  background: transparent;
  box-shadow: none;
}

.node-model-provider :deep(.model-provider-icon__img) {
  width: 100%;
  height: 100%;
}

.studio-node .node-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
  min-height: 30px;
  margin: 0 0 8px 42px;
}

.studio-node .node-kind {
  display: inline-flex;
  align-items: center;
  max-width: 104px;
  min-height: 22px;
  padding: 0 8px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.045);
  color: var(--text-secondary);
  font-size: 11px;
  font-weight: 800;
  line-height: 22px;
  white-space: nowrap;
}

.studio-node .node-state,
.studio-node .node-kicker {
  display: inline-flex;
  align-items: center;
  min-height: 22px;
  padding: 0 8px;
  border: 1px solid var(--node-line);
  border-radius: 999px;
  background: var(--node-soft);
  color: var(--node-color);
  font-size: 11px;
  font-weight: 800;
  line-height: 22px;
  white-space: nowrap;
}

.studio-node .node-kicker {
  margin-left: 42px;
  margin-bottom: 8px;
}

.studio-node .node-label {
  overflow: visible;
  color: var(--text-primary);
  font-size: 15px;
  font-weight: 800;
  line-height: 1.35;
  text-overflow: clip;
  white-space: normal;
  word-break: break-all;
}

.studio-node .node-kicker + .node-label,
.studio-node .node-head + .node-label {
  margin-left: 42px;
}

.studio-node .node-desc {
  min-height: 34px;
  margin-top: 9px;
  padding: 7px 10px;
  border-radius: 8px;
  background: var(--surface-glass-inset);
  box-shadow: var(--inner-highlight);
  color: var(--text-secondary);
  font-size: 11px;
  line-height: 1.45;
}

.studio-node .node-desc-text {
  display: -webkit-box;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: normal;
  word-break: break-word;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 3;
}

.studio-node .node-alias {
  display: inline-flex;
  max-width: 100%;
  margin-top: 8px;
  padding: 3px 7px;
  border: 1px solid color-mix(in srgb, var(--status-info) 18%, transparent);
  border-radius: 6px;
  background: color-mix(in srgb, var(--status-info) 8%, transparent);
  color: var(--brand-on-surface);
  font-family: 'Cascadia Code', 'Fira Code', monospace;
  font-size: 11px;
}

.studio-node .node-group-badge {
  display: inline-flex;
  max-width: 100%;
  margin-top: 8px;
  padding: 2px 8px;
  border: 1px dashed color-mix(in srgb, var(--brand-on-surface) 32%, transparent);
  border-radius: 999px;
  background: color-mix(in srgb, var(--brand-on-surface) 8%, transparent);
  color: var(--brand-on-surface);
  font-size: 11px;
  font-weight: 700;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.node-port-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin: 10px -14px 0;
  padding: 8px 14px;
  border-top: 1px solid var(--border-glass-edge);
  border-radius: 0 0 15px 15px;
  background: var(--surface-glass-inset);
  box-shadow: var(--inner-highlight);
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 600;
  line-height: 1.35;
}

.studio-node.collapsed {
  width: 190px;
  min-width: 190px;
  max-width: 190px;
  min-height: 64px;
  padding: 18px 14px 14px 58px;
}

.studio-node.collapsed .node-desc,
.studio-node.collapsed .node-port-row,
.studio-node.collapsed .node-alias,
.studio-node.collapsed .node-group-badge,
.studio-node.collapsed .classifier-routes {
  display: none;
}

.studio-node.collapsed .node-head,
.studio-node.collapsed .node-kicker,
.studio-node.collapsed .node-label {
  margin-left: 0;
}

.studio-node.collapsed .node-head {
  min-height: 0;
  margin-bottom: 4px;
}

.studio-node.collapsed .node-label {
  font-size: 14px;
}

.studio-node.collapsed .node-icon {
  top: 18px;
  left: 14px;
}

.node-runtime {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  width: auto;
  margin-top: 9px;
  padding: 3px 7px;
  border: 1px solid var(--border-readable);
  border-radius: 999px;
  background: var(--surface-glass-control);
  color: var(--text-secondary);
  cursor: pointer;
  font-size: 11px;
  font-weight: 700;
}

.runtime-dot {
  width: 7px;
  height: 7px;
  border-radius: 999px;
  background: var(--status-success);
}

.run-error .node-runtime .runtime-dot {
  background: var(--status-danger);
}

.run-waiting .node-runtime .runtime-dot {
  background: var(--status-warning);
}

.run-running .node-runtime .runtime-dot {
  background: var(--brand-primary);
}

.studio-node.run-success {
  border-color: color-mix(in srgb, var(--status-success) 58%, transparent);
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--status-success) 18%, transparent), var(--shadow-glass-node), var(--glass-node-rim);
}

.studio-node.run-running {
  --node-color: var(--brand-on-surface);
  --node-soft: rgba(99, 102, 241, 0.08);
  --node-line: rgba(99, 102, 241, 0.22);
  border-color: rgb(var(--brand-primary-rgb) / 0.62);
  box-shadow: 0 0 0 2px rgb(var(--brand-primary-rgb) / 0.2), var(--shadow-glass-node), var(--glass-node-rim);
}

.studio-node.run-error {
  --node-color: var(--status-danger);
  --node-soft: rgba(239, 68, 68, 0.08);
  --node-line: rgba(239, 68, 68, 0.24);
  border-color: color-mix(in srgb, var(--status-danger) 58%, transparent);
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--status-danger) 20%, transparent), var(--shadow-glass-node), var(--glass-node-rim);
}

.studio-node.run-waiting {
  --node-color: var(--status-warning);
  --node-soft: rgba(245, 158, 11, 0.1);
  --node-line: rgba(245, 158, 11, 0.26);
  border-color: color-mix(in srgb, var(--status-warning) 62%, transparent);
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--status-warning) 20%, transparent), var(--shadow-glass-node), var(--glass-node-rim);
}

.studio-node.run-current {
  border-color: rgb(var(--brand-primary-rgb) / 0.76);
  box-shadow:
    0 0 0 3px rgb(var(--brand-primary-rgb) / 0.22),
    var(--shadow-glass-node),
    var(--glass-node-rim);
  transform: translateY(-2px);
}

.start-node {
  --node-color: var(--status-success);
  --node-soft: rgba(34, 197, 94, 0.1);
  --node-line: rgba(34, 197, 94, 0.24);
}

.condition-routes {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 9px;
}

.condition-route {
  display: inline-flex;
  min-height: 22px;
  align-items: center;
  padding: 0 8px;
  border: 1px solid color-mix(in srgb, var(--status-warning) 26%, transparent);
  border-radius: 999px;
  background: color-mix(in srgb, var(--status-warning) 12%, var(--surface-solid-opaque-raised));
  color: var(--status-warning);
  font-size: 11px;
  font-weight: 750;
  line-height: 22px;
}

.classifier-routes {
  display: grid;
  gap: 8px;
  margin-top: 12px;
}

.classifier-route-row {
  position: relative;
  display: flex;
  min-height: 42px;
  align-items: center;
  padding: 8px 28px 8px 10px;
  border: 1px solid color-mix(in srgb, var(--status-warning) 26%, transparent);
  border-radius: 10px;
  background: color-mix(in srgb, var(--status-warning) 10%, var(--surface-solid-opaque-raised));
}

.classifier-route-row.is-default {
  border-style: dashed;
  background: var(--surface-solid-opaque-raised);
}

.knowledge-node .classifier-route-row {
  border-color: color-mix(in srgb, var(--status-info) 24%, transparent);
  background: var(--surface-solid-opaque-raised);
}

.knowledge-node .classifier-route-row.is-default {
  background: var(--surface-solid-opaque-raised);
}

.knowledge-node .classifier-route-copy strong {
  color: var(--status-info);
}

.classifier-route-copy {
  display: grid;
  min-width: 0;
  gap: 2px;
}

.classifier-route-copy strong {
  overflow: hidden;
  color: var(--text-primary);
  font-size: 12px;
  font-weight: 750;
  line-height: 1.2;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.classifier-route-copy span {
  overflow: hidden;
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 700;
  line-height: 1.25;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.end-node,
.answer-node {
  --node-color: var(--status-success);
  --node-soft: rgba(22, 163, 74, 0.1);
  --node-line: rgba(22, 163, 74, 0.24);
}

.llm-node {
  --node-color: var(--brand-on-surface);
  --node-soft: rgba(99, 91, 255, 0.1);
  --node-line: rgba(99, 91, 255, 0.24);
}

.tool-node {
  --node-color: var(--status-warning);
  --node-soft: rgba(217, 119, 6, 0.1);
  --node-line: rgba(217, 119, 6, 0.24);
}

.knowledge-node {
  --node-color: var(--status-info);
  --node-soft: rgba(13, 148, 136, 0.1);
  --node-line: rgba(13, 148, 136, 0.24);
}

.user-input-node {
  --node-color: var(--status-success);
  --node-soft: rgba(16, 185, 129, 0.1);
  --node-line: rgba(16, 185, 129, 0.24);
}

.interaction-node {
  --node-color: var(--status-info);
  --node-soft: rgba(20, 184, 166, 0.1);
  --node-line: rgba(20, 184, 166, 0.24);
}

.page-action-node {
  --node-color: var(--brand-on-surface);
  --node-soft: rgba(139, 92, 246, 0.1);
  --node-line: rgba(139, 92, 246, 0.24);
}

.condition-node {
  --node-color: var(--status-warning);
  --node-soft: rgba(249, 115, 22, 0.11);
  --node-line: rgba(249, 115, 22, 0.26);
}

.variable-node {
  --node-color: var(--text-muted);
  --node-soft: rgba(100, 116, 139, 0.1);
  --node-line: rgba(100, 116, 139, 0.24);
}

.template-node {
  --node-color: var(--brand-on-surface);
  --node-soft: rgba(162, 28, 175, 0.1);
  --node-line: rgba(162, 28, 175, 0.24);
}

.parameter-node {
  --node-color: var(--status-danger);
  --node-soft: rgba(219, 39, 119, 0.09);
  --node-line: rgba(219, 39, 119, 0.22);
}

.http-node,
.mcp-node {
  --node-color: var(--brand-on-surface);
  --node-soft: rgba(79, 70, 229, 0.1);
  --node-line: rgba(79, 70, 229, 0.24);
}

.skill-node {
  --node-color: var(--status-success);
  --node-soft: rgba(5, 150, 105, 0.1);
  --node-line: rgba(5, 150, 105, 0.24);
}

.code-node,
.document-extract-node {
  --node-color: var(--text-secondary);
  --node-soft: rgba(71, 85, 105, 0.1);
  --node-line: rgba(71, 85, 105, 0.24);
}

.classifier-node {
  --node-color: var(--status-warning);
  --node-soft: rgba(234, 88, 12, 0.1);
  --node-line: rgba(234, 88, 12, 0.24);
  width: 300px;
  min-width: 300px;
  max-width: 300px;
}

.aggregate-node {
  --node-color: var(--status-info);
  --node-soft: rgba(8, 145, 178, 0.1);
  --node-line: rgba(8, 145, 178, 0.24);
}

.approval-node {
  --node-color: var(--status-warning);
  --node-soft: rgba(202, 138, 4, 0.1);
  --node-line: rgba(202, 138, 4, 0.24);
}

.loop-node {
  --node-color: var(--brand-on-surface);
  --node-soft: rgba(2, 132, 199, 0.1);
  --node-line: rgba(2, 132, 199, 0.24);
}

.parallel-node {
  --node-color: var(--status-info);
  --node-soft: rgba(14, 165, 233, 0.1);
  --node-line: rgba(14, 165, 233, 0.25);
}

.list-operator-node {
  --node-color: var(--status-success);
  --node-soft: rgba(16, 185, 129, 0.1);
  --node-line: rgba(16, 185, 129, 0.24);
}

.sub-workflow-node {
  --node-color: var(--brand-on-surface);
  --node-soft: rgba(124, 58, 237, 0.1);
  --node-line: rgba(124, 58, 237, 0.24);
}

.knowledge-write-node {
  --node-color: var(--status-danger);
  --node-soft: rgba(225, 29, 72, 0.09);
  --node-line: rgba(225, 29, 72, 0.22);
}

.studio-node.needs-config {
  border-style: dashed;
  border-color: color-mix(in srgb, var(--status-warning) 40%, transparent);
}

.studio-node.is-pinned {
  border-color: color-mix(in srgb, var(--status-warning) 58%, var(--border-glass-edge));
}

.node-quick-actions {
  position: absolute;
  top: -36px;
  right: 0;
  z-index: 6;
  padding-bottom: 8px;
  opacity: 0;
  pointer-events: none;
  transform: translateY(3px);
  transition: opacity 0.14s ease, transform 0.14s ease;
}

.studio-node:hover .node-quick-actions,
.studio-node.is-selected .node-quick-actions,
.studio-node:focus-within .node-quick-actions {
  opacity: 1;
  pointer-events: auto;
  transform: translateY(0);
}

.node-quick-actions-pill {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 3px;
  border: 1px solid var(--border-glass-edge);
  border-radius: 10px;
  background: var(--surface-solid-panel);
  box-shadow: var(--shadow-glass-frost);
}

.node-qa-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  padding: 0;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: var(--text-secondary);
  cursor: pointer;
  font-size: 13px;
  transition: background-color 0.12s ease, color 0.12s ease;
}

.node-qa-btn:hover {
  background: color-mix(in srgb, var(--brand-primary) 12%, transparent);
  color: var(--brand-on-surface);
}

.node-qa-btn.is-active {
  background: color-mix(in srgb, var(--brand-primary) 16%, transparent);
  color: var(--brand-on-surface);
}

.node-qa-btn.is-danger:hover {
  background: color-mix(in srgb, var(--status-danger) 14%, transparent);
  color: var(--status-danger);
}

.node-diagnostic-badge {
  position: absolute;
  top: -8px;
  right: -8px;
  z-index: 4;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 19px;
  height: 19px;
  padding: 0 5px;
  border: 2px solid var(--surface-solid-panel);
  border-radius: 999px;
  color: var(--surface-solid-panel);
  font-size: 10px;
  font-weight: 800;
  line-height: 1;
  box-shadow: var(--shadow-glass-node);
}

.node-diagnostic-badge.is-error {
  background: var(--status-danger);
}

.node-diagnostic-badge.is-warning {
  background: var(--status-warning);
}

.node-badge-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-top: 8px;
}

.node-badge-row .node-group-badge {
  margin-top: 0;
}

.node-pin-badge {
  display: inline-flex;
  align-items: center;
  padding: 2px 7px;
  border: 1px solid color-mix(in srgb, var(--status-warning) 36%, transparent);
  border-radius: 999px;
  background: color-mix(in srgb, var(--status-warning) 14%, transparent);
  color: var(--status-warning);
  font-size: 10px;
  font-weight: 800;
  letter-spacing: 0.02em;
}

.runtime-tokens {
  padding-left: 6px;
  border-left: 1px solid var(--border-readable);
  color: var(--text-muted);
  font-family: 'Cascadia Code', 'Fira Code', monospace;
  font-size: 10px;
  font-weight: 700;
}

.handle-quick-add {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  padding: 0;
  border: 1.5px solid var(--brand-primary);
  border-radius: 999px;
  background: var(--surface-solid-panel);
  color: var(--brand-primary);
  font-size: 13px;
  font-weight: 800;
  line-height: 1;
  cursor: pointer;
  opacity: 0;
  transition: opacity 0.14s ease, transform 0.14s ease, background-color 0.14s ease, color 0.14s ease;
}

.handle-quick-add:hover,
.handle-quick-add:focus-visible {
  background: var(--brand-primary);
  color: var(--surface-solid-panel);
  opacity: 1;
}

.handle-quick-add--main {
  position: absolute;
  top: 50%;
  right: -24px;
  z-index: 5;
  transform: translateY(-50%) scale(0.92);
}

.studio-node:hover .handle-quick-add--main,
.studio-node.is-selected .handle-quick-add--main,
.studio-node:focus-within .handle-quick-add--main {
  opacity: 1;
  transform: translateY(-50%) scale(1);
}

.handle-quick-add--route {
  position: absolute;
  top: 50%;
  right: -26px;
  z-index: 5;
  transform: translateY(-50%) scale(0.92);
}

.classifier-route-row:hover .handle-quick-add--route,
.studio-node.is-selected .handle-quick-add--route,
.studio-node:hover .handle-quick-add--route {
  opacity: 1;
  transform: translateY(-50%) scale(1);
}

.node-port-row {
  position: relative;
}

.node-port-summary {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.node-error-branch {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
  padding: 1px 6px;
  border: 1px dashed color-mix(in srgb, var(--status-danger) 36%, transparent);
  border-radius: 999px;
  background: color-mix(in srgb, var(--status-danger) 7%, transparent);
  color: var(--status-danger);
  font-size: 10px;
  font-weight: 700;
  opacity: 0.68;
  transition: opacity 0.14s ease, border-style 0.14s ease, background-color 0.14s ease;
}

.node-error-branch.is-connected,
.studio-node:hover .node-error-branch,
.studio-node.is-selected .node-error-branch {
  opacity: 1;
}

.node-error-branch.is-connected {
  border-style: solid;
  border-color: color-mix(in srgb, var(--status-danger) 55%, transparent);
  background: color-mix(in srgb, var(--status-danger) 14%, transparent);
}

.handle-quick-add--error {
  width: 15px;
  height: 15px;
  border-color: var(--status-danger);
  color: var(--status-danger);
  font-size: 11px;
  opacity: 0.9;
}

.handle-quick-add--error:hover,
.handle-quick-add--error:focus-visible {
  background: var(--status-danger);
  color: var(--surface-solid-panel);
}

.node-error-branch :deep(.error-route-handle) {
  right: -19px;
  border-color: var(--status-danger);
  background: color-mix(in srgb, var(--status-danger) 24%, var(--surface-solid-panel));
}

.studio-node.collapsed .node-badge-row {
  display: none;
}
</style>
