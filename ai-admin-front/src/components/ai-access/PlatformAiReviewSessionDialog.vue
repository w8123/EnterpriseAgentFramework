<template>
  <AppDialog
    :model-value="true"
    title="对话审批"
    width="min(520px, 94vw)"
    align-center
    :close-on-click-modal="false"
    :show-close="!submitting"
    :close-on-press-escape="!submitting"
    @close="close"
  >
    <div class="review-pairing">
      <strong>连接 #{{ row.id }} · {{ row.name }}（{{ aiToolLabel(row.toolKind) }}）</strong>
      <p>在你信任的 AI Coding 客户端，核对审批卡片上的连接编号。配对码最长有效 {{ pairingMinutes }} 分钟。配对成功后另计 30 分钟，可逐次批准或拒绝申请。退出登录或连接失效时，配对码和配对同时失效。</p>
      <p class="review-pairing__warning">仅由你本人将一次性配对码粘贴到卡片的配对框。不要发到聊天消息中，也不要让 AI 代为操作。</p>
      <p>生成新码会立即断开这条连接原有的对话审批。断开审批不影响 AI 连接和已有决定。</p>
      <div v-if="hasCode" class="review-pairing__code">
        <p>请在本机时间 {{ expiresLabel }} 前完成配对。关闭后无法再查看本次配对码。</p>
        <code dir="ltr">{{ revealed ? code : '••••••••••••••••' }}</code>
        <div class="review-pairing__buttons">
          <LiquidGlassButton link source="backdrop" :disabled="!!busy" @click="toggleReveal">
            {{ revealed ? '隐藏配对码' : '显示配对码' }}
          </LiquidGlassButton>
          <LiquidGlassButton type="primary" source="backdrop" :disabled="!!busy" @click="copy">
            复制配对码
          </LiquidGlassButton>
        </div>
      </div>
      <p v-if="notice" role="status">{{ notice }}</p>
      <p v-if="error" role="alert">{{ error }}</p>
    </div>
    <template #footer>
      <div class="review-pairing__buttons">
        <LiquidGlassButton
          link type="danger" source="backdrop"
          :disabled="!!busy" :loading="busy === 'revoke'" @click="change('revoke')"
        >断开对话审批</LiquidGlassButton>
        <LiquidGlassButton source="backdrop" :disabled="submitting" @click="close">关闭</LiquidGlassButton>
        <LiquidGlassButton
          v-if="!hasCode" type="primary" source="backdrop"
          :disabled="!!busy" :loading="busy === 'issue'" @click="change('issue')"
        >生成配对码</LiquidGlassButton>
      </div>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { platformSessionId } from '@/auth/platformSession'
import { issuePlatformAiReviewSession, revokePlatformAiReviewSession } from '@/api/platformAiConnections'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { aiToolLabel, type AiCredentialRow } from './aiAccess'

const props = defineProps<{ row: AiCredentialRow }>()
const emit = defineEmits<{ close: [] }>()
const pairingMinutes = 30
const expiresLabel = ref('')
const busy = ref<'issue' | 'revoke' | 'copy' | null>(null)
const submitting = computed(() => busy.value === 'issue' || busy.value === 'revoke')
const hasCode = ref(false)
const revealed = ref(false)
const notice = ref('')
const error = ref('')
// Keep the single-use code inside this dialog, outside shared connection state and the DOM until revealed.
let code = ''
let deadline = 0
let timeout: number | undefined
let closed = false

function clearCode() {
  window.clearTimeout(timeout)
  code = ''
  expiresLabel.value = ''
  hasCode.value = false
  revealed.value = false
}

function close() {
  if (closed) return
  closed = true
  clearCode()
  emit('close')
}

function expire() {
  clearCode()
  notice.value = '本次配对码已过期。若尚未配对，请重新生成。'
  error.value = ''
}

function valid() {
  if (closed || !code) return false
  if (Date.now() < deadline) return true
  expire()
  return false
}

function toggleReveal() {
  if (!busy.value && valid()) revealed.value = !revealed.value
}

async function copy() {
  if (busy.value || !valid()) return
  busy.value = 'copy'
  error.value = notice.value = ''
  try {
    await navigator.clipboard.writeText(code)
    if (valid()) notice.value = '已复制。请粘贴到配对框，使用后清除剪贴板中的配对码。'
  } catch {
    if (valid()) error.value = '无法访问剪贴板。请显示配对码并手动复制。'
  } finally {
    busy.value = null
  }
}

async function change(action: 'issue' | 'revoke') {
  if (closed || busy.value || props.row.status !== 'ACTIVE' || !platformSessionId.value) return
  const id = props.row.id
  busy.value = action
  error.value = notice.value = ''
  clearCode()
  try {
    if (action === 'revoke') {
      await revokePlatformAiReviewSession(id)
      if (!closed) notice.value = '已断开对话审批，未使用的配对码也已失效。'
      return
    }
    // The server also bounds the TTL by login and connection lifetime. Include network latency in our budget.
    const started = Date.now()
    const { data } = await issuePlatformAiReviewSession(id)
    if (closed) return
    const ttl = data.ttlSeconds
    if (!Number.isInteger(ttl) || ttl < 1 || ttl > pairingMinutes * 60 || !/^rpc_[A-Za-z0-9_-]{32}$/.test(data.code)) {
      error.value = '未取得有效配对码，请检查连接和登录状态。'
      return
    }
    deadline = started + ttl * 1000
    if (deadline <= Date.now()) return expire()
    expiresLabel.value = new Date(deadline).toLocaleString('zh-CN', {
      month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false,
    })
    code = data.code
    hasCode.value = true
    timeout = window.setTimeout(expire, deadline - Date.now())
  } catch (failure) {
    if (closed) return
    if (action === 'issue' && (failure as { response?: { status?: number } } | null)?.response?.status === 409) {
      error.value = '当前工作台尚未启用对话审批。你仍可在「消息与待办」中审核申请。'
      return
    }
    error.value = action === 'issue'
      ? '生成结果未确认。请检查对话审批是否开启及当前登录、连接状态，必要时先断开对话审批。'
      : '断开结果未确认。请检查登录状态和网络后再试。'
  } finally {
    busy.value = null
  }
}

function checkOnReturn() {
  if (document.hidden) revealed.value = false
  else if (hasCode.value) valid()
}

watch([platformSessionId, () => props.row.id, () => props.row.status], close, { flush: 'sync' })
onMounted(() => {
  window.addEventListener('pagehide', close)
  document.addEventListener('visibilitychange', checkOnReturn)
})
onBeforeUnmount(() => {
  window.removeEventListener('pagehide', close)
  document.removeEventListener('visibilitychange', checkOnReturn)
  closed = true
  clearCode()
})
</script>

<style scoped lang="scss">
.review-pairing {
  display: grid;
  gap: 12px;
  line-height: 1.6;
  overflow-wrap: anywhere;
  p { margin: 0; }
  [role="alert"] { color: var(--status-danger); }
  [role="status"] { color: var(--text-secondary); }
}
.review-pairing__warning { color: var(--status-warning); }
.review-pairing__code {
  display: grid;
  gap: 8px;
  padding: 12px 14px;
  background: var(--surface-glass-inset);
  border-radius: var(--radius-md);
  code { user-select: all; color: var(--text-primary); }
}
.review-pairing__buttons {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  justify-content: flex-end;
  align-items: center;
  > :first-child { margin-inline-end: auto; }
}
</style>
