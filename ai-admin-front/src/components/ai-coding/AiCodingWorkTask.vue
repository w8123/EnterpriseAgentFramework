<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton, LiquidGlassNotice } from '@/components/common/liquid-glass'
import AiCodingTaskDetailPanel from './AiCodingTaskDetailPanel.vue'
import { useAiCodingTask } from '@/composables/useAiCodingTask'
import { platformSessionUser, platformSessionId } from '@/auth/platformSession'
import { hasPlatformResourcePermission, PLATFORM_PERMISSION_WORKFLOW_WRITE, PLATFORM_PERMISSION_WRITE } from '@/auth/platformAccess'

const props = defineProps<{ taskId: string; projectCode: string }>()
const emit = defineEmits<{ changed: [] }>()
const router = useRouter(), route = useRoute()
const tasks = useAiCodingTask()
const busy = ref(false)
const failure = ref('')
const detail = computed(() => {
  const value = tasks.selectedTaskDetail.value
  return value?.task.taskId === props.taskId && value.task.projectCode === props.projectCode ? value : null
})
const canWrite = computed(() => [PLATFORM_PERMISSION_WRITE, PLATFORM_PERMISSION_WORKFLOW_WRITE].some(p =>
  hasPlatformResourcePermission(platformSessionUser.value?.permissionGrants, p, 'PROJECT', null, props.projectCode)))
let generation = 0
function reset() {
  generation++
  tasks.reset()
  failure.value = ''
  busy.value = false
}
function close() {
  reset()
  void router.replace({ query: { ...route.query, workTask: undefined } })
}
async function run(id: string, command?: () => Promise<unknown>) {
  if (busy.value || !id || id !== props.taskId || (command && (!canWrite.value || !detail.value))) return
  const current = ++generation
  busy.value = true
  failure.value = ''
  try {
    if (command) await command()
    else await tasks.refreshTask(id)
    if (generation !== current) return
    if (!detail.value) failure.value = '任务与当前项目不一致，请回到消息与待办重新打开。'
    else if (command) emit('changed')
  } catch {
    if (generation === current) {
      tasks.reset()
      failure.value = command ? '尚未核实处理结果，请先刷新任务。' : '暂时无法查看此任务，请检查当前权限或刷新。'
    }
  } finally {
    if (generation === current) busy.value = false
  }
}
watch([() => props.taskId, () => props.projectCode, platformSessionId, () => platformSessionUser.value?.userId],
  () => {
    reset()
    if (props.taskId && props.projectCode && platformSessionUser.value) void run(props.taskId)
  }, { immediate: true, flush: 'sync' })
onBeforeUnmount(reset)
</script>

<template>
  <AppDrawer :model-value="true" title="AI 编程任务详情" size="720px" @update:model-value="!$event && close()">
    <LiquidGlassNotice v-if="failure" type="warning" :title="failure">
      <template #actions><LiquidGlassButton link :loading="busy" @click="run(taskId)">刷新任务</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <AiCodingTaskDetailPanel v-else :key="taskId" :detail="detail" :busy="busy" :loading="busy && !detail"
      :read-only="!canWrite" :handoff-enabled="false"
      @refresh="id => run(id)"
      @answer="(id, question, answer) => run(id, () => tasks.answerQuestion(id, question, answer))"
      @verify="id => run(id, () => tasks.verifyAcceptanceReadiness(id))"
      @acceptance="(id, passed, message) => run(id, () => tasks.finishAcceptance(id, passed, message))"
      @cancel="id => run(id, () => tasks.cancelTask(id))" />
  </AppDrawer>
</template>
