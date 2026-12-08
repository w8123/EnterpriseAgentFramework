<template>
  <p v-if="failed" role="alert">暂时无法读取 Agent 登记记录，请刷新重试。</p>
  <section v-else-if="rows.length" aria-label="待完成的 Agent 登记">
    <h3>待完成的 Agent 登记</h3>
    <ul>
      <li v-for="row in rows" :key="row.code">
        <strong>{{ row.code }}</strong> · 修订 {{ row.revision }}
        <span v-if="row.modelAlias && row.diagnostic.startsWith('SDK_AGENT_MODEL_')"> · 模型 {{ row.modelAlias }}</span>
        <small v-if="row.attemptedAt"> · 最近登记于 <time :datetime="row.attemptedAt">{{ formatDateTime(row.attemptedAt) }}</time></small>
        <p class="attempt-guidance">
          <span>{{ guidance(row) }}</span>
          <LiquidGlassButton
            v-if="canManageGrants && row.currentModelStatus === 'NOT_GRANTED' && row.modelAlias"
            size="small"
            @click="emit('open-resource-grants', { modelAlias: row.modelAlias })"
          >
            立即授权此模型别名
          </LiquidGlassButton>
          <LiquidGlassButton
            v-else-if="canManageGrants && row.diagnostic === 'SDK_AGENT_EXECUTOR_GRANT_REQUIRED'"
            size="small"
            @click="emit('open-resource-grants', {})"
          >
            配置执行器授权
          </LiquidGlassButton>
        </p>
      </li>
    </ul>
  </section>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { formatDateTime } from '@/utils/dateTime'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { getPendingAgentRegistrations, type SdkAgentRegistrationAttempt } from '@/api/sdkAgentRegistration'

const props = defineProps<{
  projectId: number
  projectCode: string
  refresh: number
  canManageGrants?: boolean
  externalItems?: SdkAgentRegistrationAttempt[]
  externalFailed?: boolean
}>()

const emit = defineEmits<{
  'open-resource-grants': [payload: { modelAlias?: string; executorAlias?: string }]
}>()

const fetchedRows = ref<SdkAgentRegistrationAttempt[]>([])
const fetchedFailed = ref(false)
const rows = computed(() => props.externalItems ?? fetchedRows.value)
const failed = computed(() => props.externalItems !== undefined ? Boolean(props.externalFailed) : fetchedFailed.value)

watch(() => [props.projectId, props.projectCode, props.refresh, props.externalItems === undefined] as const, async ([projectId, projectCode, , shouldFetch], _, onCleanup) => {
  if (!shouldFetch) return
  let current = true
  onCleanup(() => { current = false })
  fetchedRows.value = []
  fetchedFailed.value = false
  try {
    const { data } = await getPendingAgentRegistrations(projectId, projectCode)
    if (!current) return
    if (data.projectId !== projectId || data.projectCode !== projectCode || !Array.isArray(data.items)) throw new Error()
    fetchedRows.value = data.items
  } catch {
    if (current) fetchedFailed.value = true
  }
}, { immediate: true })

function guidance(row: SdkAgentRegistrationAttempt) {
  switch (row.currentModelStatus) {
    case 'AVAILABLE': return '模型授权和实例已就绪，等待业务服务在成功心跳后重新登记。'
    case 'NOT_GRANTED': return '请平台管理员为本项目授权此模型别名。授权生效后，业务服务会自动重试。'
    case 'UNAVAILABLE': return '模型实例不可用。请核对实例状态及项目归属，业务服务会自动重试。'
    case 'UNKNOWN': return '暂时无法核对模型实例。业务服务会在成功心跳后重试。'
  }
  const labels: Record<string, string> = {
    IN_PROGRESS: '已收到声明，等待读取登记结果。',
    SDK_AGENT_REVISION_CONFLICT: '编码或修订冲突。请开发者核对声明，修改后提高修订号并重新部署。',
    SDK_AGENT_DECLARATION_REJECTED: '请开发者检查声明并重新部署业务服务。',
    SDK_AGENT_EXECUTOR_GRANT_REQUIRED: '请平台管理员核对本项目的只读执行器授权，业务服务会自动重试。',
    SDK_AGENT_SERVICE_UNAVAILABLE: '登记服务暂时不可用，业务服务会自动重试。',
    SDK_AGENT_SKILL_REJECTED: '请检查固定的 Skill 版本及其项目可见性，再重新登记。',
  }
  return labels[row.diagnostic] || '请检查业务服务的登记诊断，再刷新状态。'
}
</script>

<style scoped>
h3 { font-size: 1rem; }
ul { margin: 0; padding-inline-start: 1.25rem; }
li + li { margin-top: .6rem; }
p { margin: .25rem 0; }
.attempt-guidance { display: flex; align-items: center; gap: 8px 12px; flex-wrap: wrap; }
</style>
