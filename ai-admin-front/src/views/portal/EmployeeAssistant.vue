<template>
  <div class="eaf-chat employee-assistant" :data-theme="theme" data-testid="employee-assistant">
    <label v-if="choices.length" class="assistant-choice">
      <span>选择助手</span>
      <select v-model="chosen" :disabled="host?.busy">
        <option value="">本系统助手</option>
        <option v-for="item in choices" :key="item.agentId" :value="item.agentId">
          {{ item.name }} · {{ item.systems.join('、') }}
        </option>
      </select>
      <small v-if="chosen">只读查询，每次独立提问</small>
    </label>
    <p v-if="attaching" role="status">正在恢复原对话…</p>
    <EmbedChatHost
      v-show="!attaching"
      :key="chosen"
      ref="host"
      api-base="/api/embed"
      :token-provider="entry.token"
      :strict-session="!chosen"
      :bridge="entry.bridge"
      :memory-panel="false"
      :ai-tool-panel="false"
      :on-event="handleEvent"
      :on-error="handleError"
      placeholder="说说要办的事，例如：帮我查一下最近的库存"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { EmployeePortalError, readEmployeePortalResult } from '@/api/employeePortal'
import { useTheme } from '@/composables/useTheme'
import EmbedChatHost from '@/sdk/EmbedChatHost.vue'
import { createEafPageBridge } from '@/sdk/eafPageBridge'
import type { EafChatError, EafChatTokenProviderContext, EafChatTokenResult } from '@/sdk/eafChat'
import '@/sdk/style.css'

/**
 * 员工个人页 · 我的助手：全屏和业务系统里的同一个 AI 助手对话。
 * 对话令牌由个人页登录换取，身份和 Agent 与业务系统里的对话面板相同；这里没有业务页面，所以不登记页面动作。
 */
const props = defineProps<{
  getToken: () => Promise<string>
  businessOnly?: boolean
  resume?: (token: string, signal: AbortSignal) => Promise<string>
}>()

const emit = defineEmits<{ busy: [value: boolean]; completed: [sessionId?: string]; expired: []; resumeFailed: []; cleared: [] }>()
const attaching = ref(Boolean(props.resume))
const host = ref<InstanceType<typeof EmbedChatHost> | null>(null)
const { theme } = useTheme()
watch(() => attaching.value || host.value?.busy, value => emit('busy', Boolean(value)), { immediate: true })
function handleEvent(event: { type: string; sessionId?: string }) {
  if (event.type === 'message.completed') emit('completed', event.sessionId)
  if (event.type === 'context.cleared') emit('cleared')
}
function handleError(error: EafChatError) {
  if (error.httpStatus === 401) emit('expired')
}
defineExpose({
  async sendMessage(text: string) {
    if (!host.value) throw new Error('AI 助手尚未准备好，请重试。')
    return host.value.sendMessage(text)
  },
})

const chosen = ref('')
const choices = ref<Array<{ agentId: string; name: string; systems: string[] }>>([])
const controller = new AbortController()
onBeforeUnmount(() => controller.abort())
onMounted(async () => {
  const resume = props.resume
  if (resume) {
    try {
      if (!host.value) throw new Error('Assistant unavailable')
      await host.value.attachPortalSession(token => resume(token, controller.signal))
      if (!controller.signal.aborted) attaching.value = false
    } catch {
      if (!controller.signal.aborted) {
        emit('busy', false)
        emit('resumeFailed')
      }
    }
    return
  }
  if (props.businessOnly) return
  try {
    const token = await props.getToken()
    if (!token || controller.signal.aborted) return
    const response = await fetch('/api/employee-portal/assistant/apps', {
      headers: { Authorization: 'Bearer ' + token }, signal: controller.signal, cache: 'no-store',
    })
    const apps = await readEmployeePortalResult<typeof choices.value>(response, '无法读取助手目录')
    if (!controller.signal.aborted && Array.isArray(apps)) choices.value = apps
  } catch { /* An unavailable independent directory never changes the original assistant. */ }
})

const entry = computed(() => {
  const agentId = chosen.value
  const bridge = createEafPageBridge({ route: '/my/ai-tools' })
  return { bridge, token: (context?: EafChatTokenProviderContext) => provideToken(agentId, bridge.pageInstanceId, context) }
})

interface AssistantToken { token: string; expiresIn: number; expiresAt: string; agentId: string }

function failure(message: string, httpStatus: number, retryable: boolean): Error & EafChatError {
  const error = new Error(message) as Error & EafChatError
  error.name = 'EafChatTokenError'
  error.code = 'PORTAL_ASSISTANT_TOKEN'
  error.phase = 'token'
  error.retryable = retryable
  error.httpStatus = httpStatus
  return error
}

async function provideToken(agentId: string, pageId: string, context?: EafChatTokenProviderContext): Promise<EafChatTokenResult> {
  const portalToken = await props.getToken()
  const response = await fetch('/api/employee-portal/assistant/token', {
    method: 'POST',
    signal: context?.signal,
    headers: {
      'Content-Type': 'application/json',
      ...(portalToken ? { Authorization: `Bearer ${portalToken}` } : {}),
    },
    body: JSON.stringify({ pageInstanceId: context?.pageInstanceId || pageId, ...(agentId ? { agentId } : {}) }),
  })
  let data: AssistantToken
  try {
    data = await readEmployeePortalResult<AssistantToken>(response, '暂时无法连接 AI 助手，请稍后重试')
  } catch (error) {
    if (!(error instanceof EmployeePortalError)) throw error
    const status = response.ok ? 500 : response.status
    throw failure(error.message, status, status >= 500)
  }
  if (!data.token?.trim() || !data.agentId?.trim() || !Number.isFinite(data.expiresIn)
    || data.expiresIn <= 0 || !data.expiresAt?.trim()) {
    throw failure('助手令牌信息不完整，请稍后重试', 500, true)
  }
  if (chosen.value !== agentId || agentId && data.agentId !== agentId) throw failure('助手已切换，请重新打开对话', 403, false)
  return { token: data.token, expiresIn: data.expiresIn }
}
</script>

<style scoped>
.employee-assistant {
  display: flex; flex-direction: column;
  height: min(72vh, 760px);
  min-height: 420px;
  border-radius: 16px;
  overflow: hidden;
}
.assistant-choice { display: flex; gap: 10px; align-items: center; padding: 10px 14px; flex-wrap: wrap; font-size: 13px; }
.assistant-choice select { max-width: 100%; padding: 5px; border-radius: 7px; color: inherit; background: transparent; }
.employee-assistant :deep(.eaf-chat-host) { flex: 1; min-height: 0; }
</style>
