<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import type { WriteOption, WritePlan } from '../api/businessWrites'
import { policyLabel, writeConfirmation } from '../utils/businessWritePolicy'
import { businessInput, readFields } from '../views/me/businessWriteFields'
import { suggestedInput, type WriteSuggestion } from '../views/me/businessWriteSuggestion'
import EmbedWriteField from './EmbedWriteField.vue'
import ApprovalComparison from '../conversation/components/ApprovalComparison.vue'

// The parent keys this component by the verified embed session. No plan or token in local storage.
const props = defineProps<{ apiBase: string; sessionId: string; getToken: () => Promise<string>; disabled: boolean; locale: string; suggestion?: WriteSuggestion }>()
const en = computed(() => props.locale === 'en-US')
const text = (zh: string, english: string) => en.value ? english : zh
const busy = ref(false)
const open = ref(false)
const error = ref('')
const plan = ref<WritePlan>()
const previousId = ref('')
const options = ref<WriteOption[]>([])
const fields = computed(() => options.value.map(o => readFields(o.inputSchema)))
const step = () => ({ index: -1, input: {} as unknown, raw: '{}' })
const steps = ref([step()])
const proposed = computed(() => suggestedInput(props.suggestion, options.value))
function applySuggestion() {
  if (proposed.value && steps.value.length === 1 && steps.value[0].index < 0)
    steps.value = [{ index: proposed.value.choice, input: proposed.value.input, raw:'{}' }]
}
const abort = new AbortController()
let requestId = ''
let agentId = ''
let version = ''
const next = computed(() => plan.value?.nextAction)
const canReview = computed(() => plan.value?.steps.every(item => item.status === 'SUCCEEDED' || item.arguments != null))
const closed = computed(() => ['COMPLETED','DENIED','CANCELLED'].includes(plan.value?.state || ''))
const uncertain = computed(() => ['UNKNOWN','SENDING'].includes(plan.value?.state || ''))
const states: Record<string, string> = { DRAFT: '已预检', REVIEW: '审批中', READY: '待执行', COMPLETED: '已完成',
  EXPIRED: '已过期，需重新预检', CANCELLED: '已取消', DENIED: '已驳回', BLOCKED: '已暂停', UNKNOWN: '待核对', SENDING: '派发中', PENDING: '待处理',
  SUCCEEDED: '已成功', FAILED: '未受理', APPROVED: '已批准，尚未执行', AUTHORIZED: '无需审批' }
const state = (key: string) => en.value ? key : states[key] || key
const confirmation = computed(() => writeConfirmation(plan.value, en.value))
const confirmed = ref(false)
watch([plan, open, () => props.disabled], () => { confirmed.value = false }, { flush: 'sync' })
function reset() {
  requestId = Array.from(crypto.getRandomValues(new Uint8Array(16)), byte => byte.toString(16).padStart(2,'0')).join('')
  steps.value = [step()]
  plan.value = undefined
  error.value = ''
}
async function request<T>(path: string, body?: unknown): Promise<T> {
  const token = await props.getToken()
  if (!token || abort.signal.aborted) throw new Error()
  const base = props.apiBase + '/chat/sessions/' + encodeURIComponent(props.sessionId) + '/business-writes'
  const reply = await fetch(base + path, { method: body ? 'POST' : 'GET', signal: abort.signal, redirect: 'error',
    credentials: 'omit', cache: 'no-store', headers: { Authorization: 'Bearer ' + token, ...(body ? { 'Content-Type': 'application/json' } : {}) },
    body: body ? JSON.stringify(body) : undefined })
  if (reply.status === 401 || reply.status === 403) plan.value = undefined
  if (!reply.ok) throw new Error()
  return reply.json()
}
onBeforeUnmount(() => abort.abort())
onMounted(async () => {
  try {
    const data = await request<{ agentId: string; version: string; options: WriteOption[] }>('/options')
    if (abort.signal.aborted || !data.agentId || !data.version || !Array.isArray(data.options)) return
    agentId = data.agentId
    version = data.version
    reset()
    options.value = data.options
  } catch { /* A host without an approved write entry remains read-only. */ }
})
const refreshRequired = ref(false)
async function restore() {
  const id = previousId.value.trim()
  if (busy.value || props.disabled || plan.value || !/^[0-9a-f]{32}$/.test(id)) return
  busy.value = true
  error.value = ''
  try {
    const loaded = await request<WritePlan>('/' + id)
    if (loaded.id !== id || loaded.agentId !== agentId || loaded.version !== version) throw new Error()
    plan.value = loaded
    previousId.value = ''
    refreshRequired.value = false
  } catch {
    error.value = text('当前会话无法查看此申请，请核对编号和登录身份。','This request is unavailable in the current session.')
  } finally { busy.value = false }
}
async function update(action?: string) {
  if (busy.value || props.disabled || abort.signal.aborted || (action && refreshRequired.value)) return
  const active = plan.value
  if (action && action === next.value && (!active || !canReview.value || !confirmation.value.label
    || Date.now() >= active.expiresAt || (confirmation.value.needsCheck && !confirmed.value))) return
  confirmed.value = false
  busy.value = true
  error.value = ''
  try {
    if (active) {
      const path = '/' + encodeURIComponent(active.id)
      plan.value = await request<WritePlan>(path + (action ? '/actions' : ''), action ? { revision: active.revision, action } : undefined)
      refreshRequired.value = false
    } else {
      const inputs = steps.value.map(s => {
        const { projectId, projectCode, sourceKind, sourceRef, version: operation } = options.value[s.index]
        const schema = fields.value[s.index]
        const args = schema ? businessInput(schema, s.input) : JSON.parse(s.raw)
        return { projectId, projectCode, sourceKind, sourceRef, version: operation, arguments: args }
      })
      plan.value = await request<WritePlan>('', { agentId, version, requestId, steps: inputs })
    }
  } catch {
    refreshRequired.value = !!plan.value
    error.value = active && !plan.value ? text('没有查看该申请的权限，请核对身份。', 'Check your account and permissions.')
      : active ? text('请刷新核对进度，不要重复派发。', 'Refresh the request before continuing.')
      : text('预检未完成，请核对参数、项目授权和登录状态。', 'Check the inputs, project grants and login.')
  } finally { busy.value = false }
}
</script>
<template>
  <section v-if="options.length" class="write-panel">
    <button type="button" :aria-expanded="open" :disabled="busy || disabled" @click="open = !open">
      {{ open ? text('收起办理', 'Close form') : text('办理业务', 'Business requests') }}
      {{ plan ? ' · ' + state(plan.state) : '' }}
    </button>
    <fieldset v-if="open" :disabled="busy || disabled">
      <legend>{{ agentId }} · {{ text('版本', 'Version') }} {{ version }}</legend>
      <p v-if="error" role="alert">{{ error }}</p>
      <template v-if="!plan">
        <details>
          <summary>{{ text('按申请编号续办', 'Resume a request') }}</summary>
          <input v-model="previousId" maxlength="32" :aria-label="text('本会话申请编号','Request ID in this session')" />
          <button type="button" :disabled="!/^[0-9a-f]{32}$/.test(previousId.trim())" @click="restore">{{ text('查看申请','Open request') }}</button>
        </details>
        <p>{{ text('预检只核对条件。提交前请核对目标、参数和审批要求。', 'Preview checks the conditions. Verify the target, inputs and policy before submitting.') }}</p>
        <button v-if="proposed && steps.length === 1 && steps[0].index < 0" type="button" @click="applySuggestion">
          {{ text('带入对话建议，待核对', 'Review suggested inputs') }} · {{ options[proposed.choice].projectCode }} · {{ options[proposed.choice].name }}
        </button>
        <article v-for="(row, i) in steps" :key="i">
          <select v-model="row.index" :aria-label="text('选择操作', 'Select action')" @change="row.input = {}; row.raw = '{}'">
            <option :value="-1" disabled>{{ text('选择操作', 'Select action') }}</option>
            <option v-for="(item,j) in options" :key="j" :value="j">{{ item.projectCode }} · {{ item.name }} · {{ item.sourceRef }}</option>
          </select>
          <template v-if="row.index >= 0">
            <p>{{ en ? options[row.index].policy : policyLabel(options[row.index].policy) }}</p>
            <p v-if="options[row.index].condition">{{ options[row.index].condition }}</p>
            <EmbedWriteField v-if="fields[row.index]" :field="fields[row.index]!" :value="row.input" :en="en" @change="row.input = $event" />
            <textarea v-else v-model="row.raw" aria-label="JSON" maxlength="16000" />
          </template>
          <button v-if="steps.length > 1" type="button" @click="steps.splice(i,1)">{{ text('移除步骤','Remove step') }}</button>
        </article>
        <button type="button" :disabled="steps.length >= 8" @click="steps.push(step())">{{ text('添加步骤','Add step') }}</button>
        <button class="primary" type="button" :disabled="steps.some(row => row.index < 0)" @click="update()">{{ text('预检','Preview') }}</button>
      </template>
      <template v-else>
        <p>{{ plan.id }} · {{ state(plan.state) }}</p>
        <article v-for="s in plan.steps" :key="s.index">
          <strong>{{ s.index + 1 }} · {{ s.projectCode }} · {{ s.name }} · {{ state(s.status) }}</strong>
          <p>{{ s.sourceRef }} · {{ en ? s.policy : policyLabel(s.policy) }}</p>
          <p v-if="s.condition">{{ s.condition }}</p>
          <ApprovalComparison v-if="s.arguments" :args="s.arguments" :english="en" />
          <pre v-if="s.arguments">{{ JSON.stringify(s.arguments, null, 2) }}</pre>
          <p v-if="s.executionId">{{ s.executionId }} · {{ s.receipt?.businessRef || s.receipt?.code }}</p>
        </article>
        <p v-if="next === 'DIRECT' || next === 'EXECUTE'" role="status">{{ text('继续将按上面的参数提交真实业务操作。','Continuing will execute the operations above.') }}</p>
        <p v-if="uncertain" role="status">{{ text('请先核对执行编号与回执，切勿重复提交。','Verify the receipt before any further action.') }}</p>
        <button type="button" @click="update()">{{ text('刷新进度', 'Refresh') }}</button>
        <button v-if="closed" type="button" @click="reset">{{ text('新办理', 'New request') }}</button>
        <template v-else-if="!uncertain && !refreshRequired">
          <button type="button" @click="update('CANCEL')">{{ text('取消后续步骤', 'Cancel remaining') }}</button>
          <button v-if="canReview && (plan.state === 'BLOCKED' || plan.state === 'EXPIRED' || Date.now() >= plan.expiresAt)" type="button" @click="update('RESUBMIT')">{{ text('重新预检', 'Check again') }}</button>
          <template v-else-if="canReview && next && confirmation.label">
            <label v-if="confirmation.needsCheck" class="confirmation">
              <input v-model="confirmed" type="checkbox" />{{ confirmation.check }}
            </label>
            <button type="button" class="primary" :disabled="confirmation.needsCheck && !confirmed" @click="update(next)">{{ confirmation.label }}</button>
          </template>
        </template>
      </template>
    </fieldset>
  </section>
</template>
<style scoped>
.write-panel{flex:0 1 auto;max-height:48%;overflow:auto;padding:5px 12px;font:inherit;font-size:13px;overflow-wrap:anywhere}
fieldset{border:0;padding:6px 0;min-width:0;margin:0}
article{border-top:1px solid color-mix(in srgb,currentColor 18%,transparent);padding:8px 0}
p,pre{margin:5px 0;white-space:pre-wrap}
.write-panel :deep(:is(button,input,textarea,select)){font:inherit;box-sizing:border-box;max-width:100%;border:1px solid color-mix(in srgb,currentColor 24%,transparent);border-radius:8px;padding:6px 9px;color:inherit;background:transparent}
.write-panel :deep(button){cursor:pointer;margin:2px 5px 2px 0}
.write-panel :deep(:disabled){cursor:default;opacity:.65}
.write-panel button.primary{background:var(--reachai-chat-primary);color:var(--reachai-chat-primary-contrast)}
.write-panel :deep(option){color:CanvasText;background:Canvas}
.confirmation{display:flex;align-items:flex-start;gap:6px;margin:8px 0}
.confirmation input{accent-color:var(--reachai-chat-primary);flex:none}
[role="alert"]{color:var(--reachai-chat-danger)}
</style>
