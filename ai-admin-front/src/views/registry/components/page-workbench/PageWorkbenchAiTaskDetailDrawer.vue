<script setup lang="ts">
import { Refresh } from '@element-plus/icons-vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import AiCodingTaskDetailPanel from '@/components/ai-coding/AiCodingTaskDetailPanel.vue'
import PageWorkbenchWorkflowDeliveryCard from '@/views/registry/components/page-workbench/PageWorkbenchWorkflowDeliveryCard.vue'
import type { AiCodingTaskDetail } from '@/types/aiCodingTask'
import type { WorkflowEngineeringDraftResult } from '@/types/pageWorkbench'

defineProps<{
  modelValue: boolean
  detail: AiCodingTaskDetail | null
  loading: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  'open-studio': [result: WorkflowEngineeringDraftResult]
  deliver: [result: WorkflowEngineeringDraftResult]
  refresh: [taskId: string]
  answer: [taskId: string, questionId: string, answer: string]
  reissue: [taskId: string]
  verify: [taskId: string]
  acceptance: [taskId: string, passed: boolean, message: string]
  cancel: [taskId: string]
}>()
</script>

<template>
  <AppDrawer
    :model-value="modelValue"
    title="AI 任务详情"
    size="720px"
    class="page-workbench-drawer"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <template #header="{ titleId, titleClass }">
      <div class="ai-task-drawer-header">
        <h4 :id="titleId" :class="titleClass">AI 任务详情</h4>
        <el-button
          :icon="Refresh"
          :loading="loading"
          :disabled="!detail?.task?.taskId"
          @click="detail?.task && emit('refresh', detail.task.taskId)"
        >
          刷新
        </el-button>
      </div>
    </template>
    <PageWorkbenchWorkflowDeliveryCard
      :detail="detail"
      :busy="loading"
      @open-studio="emit('open-studio', $event)"
      @deliver="emit('deliver', $event)"
    />
    <AiCodingTaskDetailPanel
      :detail="detail"
      :loading="loading"
      :busy="loading"
      @refresh="emit('refresh', $event)"
      @answer="(taskId, questionId, answer) => emit('answer', taskId, questionId, answer)"
      @reissue="emit('reissue', $event)"
      @verify="emit('verify', $event)"
      @acceptance="(taskId, passed, message) => emit('acceptance', taskId, passed, message)"
      @cancel="emit('cancel', $event)"
    />
  </AppDrawer>
</template>
