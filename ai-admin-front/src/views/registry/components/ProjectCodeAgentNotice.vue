<template>
  <LiquidGlassNotice
    v-if="noticeState && !hideHealthyNotice"
    :type="noticeState.type"
    source="wallpaper"
    :title="noticeState.title"
    :description="noticeState.description"
    class="project-code-agent-notice"
  >
    <template #actions>
      <LiquidGlassButton
        v-if="noticeState.grantAction"
        size="small"
        type="warning"
        @click="emit('open-resource-grants', noticeState.grantAction.payload)"
      >
        {{ noticeState.grantAction.label }}
      </LiquidGlassButton>
      <LiquidGlassButton
        v-if="noticeState.detailLabel"
        size="small"
        @click="emit('open-detail')"
      >
        {{ noticeState.detailLabel }}
      </LiquidGlassButton>
      <LiquidGlassButton
        v-if="noticeState.retryable"
        size="small"
        :loading="loading"
        @click="loadAll"
      >
        重试
      </LiquidGlassButton>
    </template>
  </LiquidGlassNotice>
</template>

<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from 'vue'
import { getPendingAgentRegistrations, type SdkAgentRegistrationAttempt } from '@/api/sdkAgentRegistration'
import { listAgents } from '@/api/workflow'
import {
  hasPlatformResourcePermission,
  PLATFORM_PERMISSION_AGENT_READ,
  PLATFORM_PERMISSION_READ,
  PLATFORM_PERMISSION_WORKFLOW_READ,
  PLATFORM_PERMISSION_WRITE,
} from '@/auth/platformAccess'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { LiquidGlassButton, LiquidGlassNotice } from '@/components/common/liquid-glass'
import type { Agent } from '@/types/agent'

const props = defineProps<{
  projectId: number
  projectCode: string
  refreshTrigger?: number
  compact?: boolean
}>()

const emit = defineEmits<{
  'open-detail': []
  'availability-change': [available: boolean]
  'agent-count': [count: number | undefined]
  'open-resource-grants': [payload: { modelAlias?: string }]
}>()

const permitted = (permission: string) => hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants,
  permission,
  'PROJECT',
  null,
  props.projectCode,
)
const canReadProject = computed(() => !!platformSessionId.value && permitted(PLATFORM_PERMISSION_READ))
const canReadAttempts = computed(() => canReadProject.value && permitted(PLATFORM_PERMISSION_AGENT_READ))
const canReadAgents = computed(() => canReadProject.value && [PLATFORM_PERMISSION_AGENT_READ, PLATFORM_PERMISSION_WORKFLOW_READ].every(permitted))
const canWriteProject = computed(() => permitted(PLATFORM_PERMISSION_WRITE))

const attempts = ref<SdkAgentRegistrationAttempt[]>([])
const sdkAgents = ref<Agent[]>([])
const attemptsFailed = ref(false)
const agentsFailed = ref(false)
const loading = ref(false)
let generation = 0

interface NoticeActionGrant {
  label: string
  payload: { modelAlias?: string }
}

interface NoticeViewModel {
  type: 'info' | 'warning'
  title: string
  description: string
  grantAction?: NoticeActionGrant
  detailLabel?: string
  retryable?: boolean
}

const noticeState = computed<NoticeViewModel | null>(() => {
  if (!canReadProject.value) return null

  if (attempts.value.length > 0) {
    const firstMissingModel = attempts.value.find(
      item => item.currentModelStatus === 'NOT_GRANTED' && Boolean(item.modelAlias),
    )
    const hasExecutorGrantIssue = attempts.value.some(
      item => item.diagnostic === 'SDK_AGENT_EXECUTOR_GRANT_REQUIRED',
    )
    const grantAction: NoticeActionGrant | undefined = !canWriteProject.value
      ? undefined
      : firstMissingModel?.modelAlias
        ? { label: '立即授权模型别名', payload: { modelAlias: firstMissingModel.modelAlias } }
        : hasExecutorGrantIssue
          ? { label: '配置执行器授权', payload: {} }
          : undefined

    if (attempts.value.length === 1) {
      const only = attempts.value[0]
      if (only.currentModelStatus === 'NOT_GRANTED' && only.modelAlias) {
        return {
          type: 'warning',
          title: `代码 Agent「${only.code}」登记受阻：缺少模型别名 ${only.modelAlias} 授权`,
          description: '为该别名启用「代码定义的 Agent / Workflow」后，业务服务会在下一次成功心跳时自动重试登记。',
          grantAction,
          detailLabel: '查看接入详情',
        }
      }
      if (only.diagnostic === 'SDK_AGENT_EXECUTOR_GRANT_REQUIRED') {
        return {
          type: 'warning',
          title: `代码 Agent「${only.code}」登记受阻：缺少只读执行器授权`,
          description: '核对本项目的只读执行器授权后，业务服务会自动重试登记。',
          grantAction,
          detailLabel: '查看接入详情',
        }
      }
      if (only.currentModelStatus === 'AVAILABLE') {
        return {
          type: 'info',
          title: `代码 Agent「${only.code}」等待业务服务完成重新登记`,
          description: '模型授权与实例已就绪，业务服务会在下一次成功心跳后自动完成登记。',
          detailLabel: '查看接入详情',
        }
      }
    }

    return {
      type: 'warning',
      title: `有 ${attempts.value.length} 个代码 Agent 登记待处理`,
      description: firstMissingModel?.modelAlias
        ? `包含缺少模型别名 ${firstMissingModel.modelAlias} 授权的修订，补齐授权后业务服务会自动重试。`
        : '查看登记诊断并按提示处理；修订冲突需开发者提高代码修订号并重新部署。',
      grantAction,
      detailLabel: '查看接入详情',
    }
  }

  if (sdkAgents.value.length > 0) {
    const total = sdkAgents.value.length
    const draftCount = sdkAgents.value.filter(
      agent => agent.configStatus === 'DRAFT' || agent.configStatus === 'NONE',
    ).length
    const staleCount = sdkAgents.value.filter(
      agent => (agent.staleWorkflowToolCount || 0) > 0,
    ).length

    if (draftCount > 0 || staleCount > 0) {
      const parts: string[] = []
      if (draftCount > 0) parts.push(`${draftCount} 个待发布`)
      if (staleCount > 0) parts.push(`${staleCount} 个仍绑定旧版 Workflow`)
      return {
        type: 'warning',
        title: `本项目已通过代码声明 ${total} 个 Agent（${parts.join('，')}）`,
        description: '可核对模型授权、Workflow 线上版本与业务方法契约，或在对应 Agent 详情页直接发布。',
        detailLabel: '查看依赖与发布状态',
      }
    }

    return {
      type: attemptsFailed.value ? 'warning' : 'info',
      retryable: attemptsFailed.value,
      title: attemptsFailed.value ? '暂时无法核对代码 Agent 登记记录' : `本项目已通过代码声明 ${total} 个 Agent`,
      description: '可在详情抽屉或对应 Agent 编辑页核对模型授权、Workflow 版本和在线实例修订覆盖率。',
      detailLabel: '查看依赖状态',
    }
  }

  if (attemptsFailed.value || agentsFailed.value) {
    return {
      type: 'warning',
      title: '暂时无法核对本项目的代码 Agent 接入状态',
      description: '请重试读取代码 Agent 与登记记录，避免遗漏待处理的登记或契约变化。',
      retryable: true,
    }
  }

  return null
})

const hideHealthyNotice = computed(() =>
  props.compact && noticeState.value?.type === 'info' && attempts.value.length === 0,
)

watch(() => Boolean(noticeState.value?.detailLabel), available => {
  emit('availability-change', available)
}, { immediate: true })

async function loadAll() {
  emit('agent-count', undefined)
  const request = ++generation
  attempts.value = []
  sdkAgents.value = []
  attemptsFailed.value = false
  agentsFailed.value = false

  if (!props.projectId || !props.projectCode || (!canReadAttempts.value && !canReadAgents.value)) {
    loading.value = false
    return
  }

  loading.value = true
  const tasks: Promise<void>[] = []

  if (canReadAttempts.value) {
    tasks.push((async () => {
      try {
        const { data } = await getPendingAgentRegistrations(props.projectId, props.projectCode)
        if (request !== generation) return
        if (data.projectId !== props.projectId || data.projectCode !== props.projectCode || !Array.isArray(data.items)) {
          throw new Error('项目不匹配')
        }
        attempts.value = data.items
      } catch {
        if (request === generation) attemptsFailed.value = true
      }
    })())
  }

  if (canReadAgents.value) {
    tasks.push((async () => {
      try {
        const { data } = await listAgents(
          { projectId: props.projectId, projectCode: props.projectCode },
          { errorFeedback: 'local' },
        )
        if (request !== generation) return
        if (!Array.isArray(data) || data.some(item => item.projectId !== props.projectId || item.projectCode !== props.projectCode)) {
          throw new Error('项目不匹配')
        }
        emit('agent-count', data.length)
        sdkAgents.value = data.filter(agent => agent.definitionAuthority === 'SDK')
      } catch {
        if (request === generation) agentsFailed.value = true
      }
    })())
  }

  await Promise.all(tasks)
  if (request === generation) loading.value = false
}

watch(() => props.refreshTrigger, (next, prev) => {
  if (next !== undefined && next !== prev) void loadAll()
})

watch(
  () => [props.projectId, props.projectCode, canReadAttempts.value, canReadAgents.value, platformSessionId.value],
  () => {
    void loadAll()
  },
  { immediate: true },
)

onScopeDispose(() => {
  generation++
})
</script>
