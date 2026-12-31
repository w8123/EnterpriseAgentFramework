<script setup lang="ts">
import { computed } from 'vue'
import type { AiCodingTask } from '@/types/aiCodingTask'
import { aiCodingConnectionStatusDescription, aiCodingProviderLabel } from '@/utils/aiCodingPresentation'

const props = withDefaults(defineProps<{
  task: AiCodingTask
  handoffEnabled?: boolean
}>(), { handoffEnabled: true })

const primaryTarget = computed(() => props.task.targets.find(target => target.targetRole === 'PRIMARY'))
const managed = computed(() => props.task.executionMode === 'MANAGED_SANDBOX')
const readOnly = computed(() => props.task.accessMode === 'READ_ONLY')
const connectionDescription = computed(() => {
  const description = aiCodingConnectionStatusDescription(props.task.connection)
  return props.handoffEnabled ? description : description.replace('交接码已过期', '连接已过期')
})
</script>

<template>
  <dl class="ai-task-summary">
    <div>
      <dt>工具</dt>
      <dd>{{ aiCodingProviderLabel(task.executorProvider) }}</dd>
    </div>
    <div>
      <dt>
        访问范围
      </dt>
      <dd>{{ readOnly ? '只读' : '可写' }}</dd>
    </div>
    <div>
      <dt>目标</dt>
      <dd>{{ primaryTarget?.targetKey || task.projectCode }}</dd>
    </div>
    <div>
      <dt>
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

.ai-task-summary > div::before {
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

@media (max-width: 720px) {
  .ai-task-summary {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
