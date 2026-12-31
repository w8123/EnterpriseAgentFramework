<script setup lang="ts">
import type { AiCodingTaskEvent } from '@/types/aiCodingTask'
import { aiCodingExecutionStatusLabel } from '@/utils/aiCodingPresentation'

const props = withDefaults(defineProps<{
  events: readonly AiCodingTaskEvent[]
  handoffEnabled?: boolean
}>(), { handoffEnabled: true })

const eventLabels: Record<string, string> = {
  CREATED: '任务已创建',
  HANDOFF_ISSUED: '任务领取码已生成',
  CONNECTION_ACTIVATED: '客户端已对接',
  STARTED: '开始执行',
  PROGRESS: '执行进度',
  QUESTION: 'AI 编程工具提问',
  QUESTION_ANSWERED: '用户已回答',
  RESUMED: '继续执行',
  DISCONNECTED: 'AI 连接已断开',
  RESULT_SUBMITTED: 'AI 编程工具已提交',
  ARTIFACT_REJECTED: '结果校验未通过',
  RESULT_APPLIED: '结果已应用',
  ACCEPTANCE_BLOCKED: '平台验证未通过',
  ACCEPTANCE_READY: '平台验证通过，待人工验收',
  ACCEPTANCE_PASSED: '验收通过',
  ACCEPTANCE_FAILED: '验收未通过',
  COMPLETED: '任务完成',
  FAILED: '任务失败',
  CANCELLED: '任务已取消',
  MANAGED_EXECUTION_STARTED: '隔离执行已启动',
  MANAGED_EXECUTION_SNAPSHOT: '隔离执行状态已同步',
  MANAGED_EXECUTION_STATUS_CHANGED: '隔离执行状态已变更',
  MANAGED_EXECUTION_APPROVAL_REQUESTED: '隔离执行请求审批',
  MANAGED_EXECUTION_APPROVAL_DECIDED: '审批决定已写入',
  MANAGED_EXECUTION_APPROVAL_RESOLVED: 'Worker 已执行审批决定',
  MANAGED_EXECUTION_SUCCEEDED: '隔离执行与证据校验成功',
  MANAGED_EXECUTION_FAILED: '隔离执行失败',
  MANAGED_EXECUTION_TIMED_OUT: '隔离执行超时',
}

const dateOptions = {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
} as const
const fullDateTime = new Intl.DateTimeFormat('zh-CN', { ...dateOptions, year: 'numeric', second: '2-digit' })

function formatEventTime(value?: string) {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  return fullDateTime.format(date)
}

function eventMessage(event: AiCodingTaskEvent) {
  if (!props.handoffEnabled && event.eventType === 'HANDOFF_ISSUED') return '任务连接已准备'
  return event.message || aiCodingExecutionStatusLabel(event.executionStatusAfter)
}
</script>

<template>
  <section class="ai-task-events">
    <header class="ai-task-panel__heading">
      <h3 tabindex="-1">任务动态</h3>
      <small v-if="events.length">{{ events.length }} 条</small>
    </header>
    <el-timeline v-if="events.length">
      <el-timeline-item
        v-for="event in events"
        :key="event.id"
        :timestamp="formatEventTime(event.createdAt)"
        placement="top"
      >
        <strong>{{ eventLabels[event.eventType] || event.eventType }}</strong>
        <p>{{ eventMessage(event) }}</p>
      </el-timeline-item>
    </el-timeline>
    <p v-else class="ai-task-empty">还没有任务动态</p>
  </section>
</template>

<style scoped>
.ai-task-events :deep(.el-timeline) {
  padding-left: 2px;
}

.ai-task-events :deep(.el-timeline-item__timestamp) {
  color: var(--text-muted);
  font-size: 0.68rem;
}

.ai-task-events :deep(.el-timeline-item__content) strong {
  color: var(--text-primary);
  font-size: 0.8rem;
}

.ai-task-events :deep(.el-timeline-item__node) {
  background: var(--brand-primary);
}

.ai-task-events h3:focus-visible {
  outline: 2px solid var(--brand-primary);
  outline-offset: 3px;
}

</style>
