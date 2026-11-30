<script setup lang="ts">
import { computed } from 'vue'
import { Aim, Cpu, EditPen, Link, Lock, Warning } from '@element-plus/icons-vue'
import { ElIcon } from 'element-plus'
import type { AiCodingTask } from '@/types/aiCodingTask'
import { aiCodingConnectionStatusDescription, aiCodingProviderLabel } from '@/utils/aiCodingPresentation'

const props = withDefaults(defineProps<{
  task: AiCodingTask
  handoffEnabled?: boolean
  compact?: boolean
}>(), { handoffEnabled: true })

const primaryTarget = computed(() => props.task.targets.find(target => target.targetRole === 'PRIMARY'))
const managed = computed(() => props.task.executionMode === 'MANAGED_SANDBOX')
const readOnly = computed(() => props.task.accessMode === 'READ_ONLY')
const connectionTimedOut = computed(() => !managed.value && props.task.connection?.status === 'TIMED_OUT')
const connectionDescription = computed(() => {
  const description = aiCodingConnectionStatusDescription(props.task.connection)
  return props.handoffEnabled ? description : description.replace('交接码已过期', '连接已过期')
})
</script>

<template>
  <dl class="ai-task-summary" :class="{ 'is-compact': compact }">
    <div v-if="!compact">
      <dt>工具</dt>
      <dd>{{ aiCodingProviderLabel(task.executorProvider) }}</dd>
    </div>
    <div>
      <dt>
        <ElIcon v-if="compact" aria-hidden="true"><component :is="readOnly ? Lock : EditPen" /></ElIcon>
        访问范围
      </dt>
      <dd>{{ readOnly ? '只读' : '可写' }}</dd>
    </div>
    <div>
      <dt><ElIcon v-if="compact" aria-hidden="true"><Aim /></ElIcon>目标</dt>
      <dd>{{ primaryTarget?.targetKey || task.projectCode }}</dd>
    </div>
    <div class="ai-task-summary__connection" :data-warning="compact && connectionTimedOut">
      <dt>
        <ElIcon v-if="compact" aria-hidden="true"><component :is="managed ? Cpu : connectionTimedOut ? Warning : Link" /></ElIcon>
        {{ managed ? '执行方式' : '连接状态' }}
      </dt>
      <dd>{{ managed ? 'ReachAI 隔离执行' : connectionDescription }}</dd>
    </div>
  </dl>
</template>

<style scoped>
.ai-task-summary {
  display: grid;
  margin: 0;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
}

.ai-task-summary > div {
  position: relative;
  min-width: 0;
}

.ai-task-summary:not(.is-compact) > div {
  padding: 14px 14px 13px;
  overflow: hidden;
  border: 1px solid var(--border-subtle);
  border-radius: 12px;
  background:
    linear-gradient(
      180deg,
      color-mix(in srgb, var(--brand-primary) 5%, var(--surface-solid-panel)),
      var(--surface-solid-panel)
    );
  box-shadow: 0 8px 18px rgb(var(--brand-primary-rgb) / 0.03);
}

.ai-task-summary:not(.is-compact) > div::before {
  position: absolute;
  top: 0;
  right: 14px;
  left: 14px;
  height: 2px;
  border-radius: 999px;
  background: linear-gradient(90deg, var(--brand-primary), var(--brand-hover));
  content: "";
  opacity: 0.7;
}

.ai-task-summary dt {
  color: var(--text-muted);
  font-size: 0.66rem;
  font-weight: 700;
}

.ai-task-summary dd {
  margin: 7px 0 0;
  overflow: hidden;
  color: var(--text-primary);
  font-size: 0.84rem;
  font-weight: 760;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ai-task-summary.is-compact {
  container: ai-task-metadata / inline-size;
  grid-template-columns: repeat(12, minmax(0, 1fr));
  column-gap: 0;
}

.ai-task-summary.is-compact > div {
  --task-fact-icon-size: 16px;
  display: grid;
  grid-column: span 6;
  align-content: center;
  row-gap: 2px;
  padding: 6px var(--layout-control-gap);
  padding-inline-start: calc(var(--task-fact-icon-size) + 2 * var(--layout-control-gap));
}

.ai-task-summary.is-compact .el-icon {
  position: absolute;
  inset-block-start: 50%;
  inset-inline-start: var(--layout-control-gap);
  color: var(--text-secondary);
  font-size: var(--task-fact-icon-size);
  transform: translateY(-50%);
}

.ai-task-summary.is-compact dt {
  font-size: 0.72rem;
}

.ai-task-summary.is-compact dd {
  margin: 0;
  font-size: 0.8rem;
  font-weight: 650;
  overflow-wrap: anywhere;
  white-space: normal;
}

.ai-task-summary.is-compact .ai-task-summary__connection {
  grid-column: 1 / -1;
  border-radius: var(--radius-md);
  background: var(--status-neutral-soft);
}

.ai-task-summary.is-compact [data-warning='true'] {
  background: var(--status-warning-soft);
}

.ai-task-summary.is-compact [data-warning='true'] :is(.el-icon, dd) {
  color: var(--status-warning);
}

@container ai-task-metadata (min-width: 29rem) {
  .ai-task-summary.is-compact > div {
    grid-column: span 4;
  }

  .ai-task-summary.is-compact > div:first-of-type {
    grid-column: span 3;
  }

  .ai-task-summary.is-compact .ai-task-summary__connection {
    grid-column: span 5;
  }
}

@media (max-width: 720px) {
  .ai-task-summary:not(.is-compact) {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
