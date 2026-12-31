<template>
  <div
    v-if="inputReceipt"
    class="reachai-interaction__receipt"
    data-reachai-part="interaction-receipt"
    :class="{ 'is-submitted': inputReceipt.detail }"
    :role="state === 'failed' ? 'alert' : 'status'"
  >
    <span>{{ inputReceipt.label }}</span><strong v-if="inputReceipt.detail"> · {{ inputReceipt.detail }}</strong>
  </div>
  <div
    v-else
    ref="rootEl"
    class="reachai-interaction"
    :data-reachai-part="kind === 'confirm' ? 'confirm-card' : 'a2ui-card'"
    :class="[
      `reachai-interaction--${kind}`,
      `reachai-interaction--${state}`,
      { 'is-disabled': isDisabled },
    ]"
    role="region"
    :aria-label="surfaceBusy ? stateLabel : request.title || request.component || 'interaction'"
  >
    <header v-if="!surfaceBusy && (request.title || request.missing?.length)" class="reachai-interaction__header">
      <strong v-if="request.title">{{ request.title }}</strong>
      <span v-if="request.missing?.length" class="reachai-interaction__badge">待补充 {{ request.missing.length }} 项</span>
    </header>

    <div
      v-if="request.message && kind === 'approval_pending'"
      class="reachai-interaction__message reachai-interaction__markdown"
      data-testid="approval-pending-markdown-body"
      v-html="renderedMessageMarkdown"
    />
    <p
      v-else-if="!surfaceBusy && request.message && (kind !== 'form' || workflowInput) && kind !== 'confirm' && ((kind !== 'a2ui' && !workflow) || request.title !== request.message)"
      class="reachai-interaction__message"
    >{{ request.message }}</p>

    <div v-if="stateLabel" class="reachai-interaction__state" aria-live="polite">{{ stateLabel }}</div>

    <template v-if="kind === 'a2ui'">
      <A2uiSurface
        :request="request"
        :disabled="isDisabled"
        :busy="surfaceBusy"
        :retry-result="state === 'failed' ? result : undefined"
        @submit="submit"
        @cancel="emitCancel"
      />
      <div v-if="canPickAttachment" class="reachai-interaction__actions">
        <button type="button" class="is-primary" data-reachai-part="attachment-picker"
          @click="picker?.open(request.interactionId)">选择或上传办公文件</button>
      </div>
    </template>
    <!-- host-registered custom renderer -->
    <component
      v-else-if="customComponent"
      :is="customComponent"
      class="reachai-interaction__custom-host"
    />
    <A2uiSurface v-else-if="workflow?.kind === 'display'" :request="request" disabled />
    <form
      v-else-if="workflowInput"
      class="reachai-interaction__form reachai-surface"
      :data-surface-id="surfaceBusy ? undefined : workflowInput.surface.id"
      novalidate
      @submit.prevent="workflowInput?.kind === 'form' && submitForm('submit')"
    >
      <A2uiSurfaceNode
        v-if="!surfaceBusy"
        :node="workflowInput.surface.content"
        :values="workflowValues"
        :disabled="isDisabled"
        :missing="invalidFieldKey || undefined"
        :workflow="{ fields: request.fields, selectedId: selectedWorkflowChoice, errorId: validationErrorId }"
        @activate="activateWorkflowButton"
        @edit="editWorkflowField"
      />
    </form>

    <!-- form / text_question -->
    <form
      v-else-if="kind === 'form'"
      class="reachai-interaction__form"
      novalidate
      @submit.prevent="submitForm('submit')"
    >
      <A2uiBoundField
        v-for="(field, fieldIndex) in request.fields || []"
        :key="field.key" v-model="formValues[field.key]" :field="field" :index="fieldIndex"
        :projection="localForm"
        :disabled="isDisabled" :invalid="fieldInvalid(field)" :error-id="validationErrorId"
      >
        <label class="reachai-interaction__field">
          <span>{{ field.label }}<em v-if="field.required">*</em></span>
          <div v-if="field.type === 'file' || field.type === 'upload'" class="reachai-interaction__file-field">
            <div class="reachai-interaction__file-row">
              <label
                class="reachai-interaction__file-trigger"
                :class="{ 'is-disabled': isDisabled }"
              >
                <span>{{ uploadedFileLabels[field.key] ? '更换本地文件' : '选择本地文件' }}</span>
                <input
                  type="file"
                  class="reachai-interaction__file-native"
                  :disabled="isDisabled"
                  @change="onFileFieldChange(field, $event)"
                />
              </label>
              <span v-if="uploadedFileLabels[field.key]" class="reachai-interaction__file-chip">
                {{ uploadedFileLabels[field.key] }}
              </span>
              <span v-else-if="isInlineDataUri(formValues[field.key])" class="reachai-interaction__file-chip">
                {{ describeInlineDataUri(formValues[field.key]) }}
              </span>
              <button
                v-if="uploadedFileLabels[field.key] || formValues[field.key]"
                type="button"
                class="reachai-interaction__file-clear"
                :disabled="isDisabled"
                @click="clearFileField(field.key)"
              >
                清除
              </button>
            </div>
            <input
              v-if="!isInlineDataUri(formValues[field.key])"
              :value="String(formValues[field.key] ?? '')"
              type="text"
              :disabled="isDisabled"
              :placeholder="field.placeholder || '或粘贴文件/图片链接（支持 PDF / Word / Excel / 图片 / 文本）'"
              :aria-required="field.required || undefined"
              :aria-invalid="fieldInvalid(field) || undefined"
              :aria-describedby="fieldInvalid(field) ? validationErrorId : undefined"
              :data-interaction-field-index="fieldIndex"
              @input="formValues[field.key] = ($event.target as HTMLInputElement).value"
            />
          </div>
        </label>
      </A2uiBoundField>
      <div v-if="showActionButtons" class="reachai-interaction__actions">
        <A2uiBoundButton :index="0" label="取消" :disabled="isDisabled" @activate="emitCancel" />
        <A2uiBoundButton :index="1" label="提交" submit primary :disabled="isDisabled" />
      </div>
    </form>

    <!-- confirm -->
    <div v-else-if="kind === 'confirm'" class="reachai-interaction__confirm">
      <div v-if="supervisorReview" class="reachai-interaction__scope">
        <strong>本人确认</strong>
        <span v-if="riskLabel">{{ riskLabel }}</span>
      </div>
      <div
        class="reachai-interaction__confirm-message reachai-interaction__markdown"
        data-testid="confirm-markdown-body"
        v-html="renderedConfirmMessage"
      />
      <ApprovalComparison v-if="supervisorReview && !approvalBlocked" flattened
        :args="supervisorReview.arguments" :comparison-keys="supervisorReview.comparisonKeys" />
      <p v-if="request.extension?.approvalBlocked === true" role="status">操作内容未能完整展示，不能确认执行。请缩小操作范围，或在业务页面核对并操作。</p>
      <div v-if="showActionButtons" class="reachai-interaction__actions">
        <A2uiBoundButton :index="0" label="取消" :disabled="isDisabled" @activate="emitCancel" />
        <A2uiBoundButton :index="2" label="拒绝" :disabled="isDisabled" @activate="submit('reject', { confirm: false })" />
        <A2uiBoundButton :index="3" label="确认" primary :disabled="isDisabled || approvalBlocked" @activate="submit('confirm', { confirm: true })" />
      </div>
    </div>

    <!-- 指定审批人的人工确认：发起人这边只等待、可撤回；审批人决定后自动继续 -->
    <div v-else-if="kind === 'approval_pending'" class="reachai-interaction__approval" data-testid="approval-pending">
      <p class="reachai-interaction__approval-status" aria-live="polite">{{ approvalText }}</p>
      <p v-if="approvalComment" class="reachai-interaction__approval-comment">意见：{{ approvalComment }}</p>
      <div v-if="state === 'waiting' && !approvalSettled" class="reachai-interaction__actions">
        <A2uiBoundButton :index="4" label="刷新进度" v-if="!approvalFetcher" :disabled="isDisabled" @activate="submit('continue', {})" />
        <A2uiBoundButton :index="5" label="撤回" :disabled="isDisabled || approvalContinuing" @activate="emitCancel" />
      </div>
    </div>

    <!-- select / choice / multi_select -->
    <div v-else-if="kind === 'select'" class="reachai-interaction__choice" :data-catalog-component="choicePicker?.component">
      <label
        v-for="(opt, i) in choiceOptions"
        :key="choicePicker?.options[i].value"
        class="reachai-interaction__option"
        :class="{ 'is-selected': isChoiceOptionSelected(opt.value) }"
      >
        <input
          v-if="choicePicker?.variant === 'multipleSelection'"
          v-model="multiChoice"
          type="checkbox"
          :value="opt.value"
          :disabled="isDisabled"
        />
        <input
          v-else
          v-model="choiceValue"
          type="radio"
          :name="choiceRadioName"
          :value="opt.value"
          :disabled="isDisabled"
        />
        <span class="reachai-interaction__option-copy">
          <span>{{ choicePicker?.options[i].label }}</span>
          <small v-if="opt.description" class="reachai-interaction__option-desc">{{ opt.description }}</small>
        </span>
      </label>
      <div v-if="showActionButtons" class="reachai-interaction__actions">
        <A2uiBoundButton :index="0" label="取消" :disabled="isDisabled" @activate="emitCancel" />
        <A2uiBoundButton :index="6" label="选择" primary :disabled="isDisabled" @activate="submitChoice" />
      </div>
    </div>

    <!-- markdown -->
    <div
      v-else-if="kind === 'markdown'"
      class="reachai-interaction__markdown"
      data-testid="interaction-markdown-body"
      v-html="renderedDisplayMarkdown"
    />

    <!-- table -->
    <div v-else-if="kind === 'table'" class="reachai-interaction__table-wrap">
      <table class="reachai-interaction__table">
        <thead>
          <tr>
            <th v-for="col in tableColumns" :key="col.key">{{ col.label }}</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(row, idx) in tableRows" :key="idx">
            <td v-for="col in tableColumns" :key="col.key">{{ stringify(row[col.key]) }}</td>
          </tr>
        </tbody>
      </table>
    </div>

    <!-- detail / summary / output / card / report -->
    <div v-else-if="kind === 'detail' || kind === 'summary_card' || kind === 'output_card'" class="reachai-interaction__detail">
      <dl>
        <div v-for="item in detailItems" :key="item.key">
          <dt>{{ item.label }}</dt>
          <dd>{{ stringify(item.value) }}</dd>
        </div>
      </dl>
      <div v-if="showActionButtons && actionButtons.length" class="reachai-interaction__actions">
        <button
          v-for="action in actionButtons"
          :key="actionKey(action)"
          type="button"
          :class="{ 'is-primary': actionButtonPrimary(action) }"
          :disabled="isDisabled"
          @click="submit(actionKey(action), actionValues(action))"
        >
          {{ actionLabel(action) }}
        </button>
      </div>
    </div>

    <!-- list_card -->
    <div v-else-if="kind === 'list_card'" class="reachai-interaction__list">
      <div v-if="listPresentation.showCount" class="reachai-interaction__list-summary">
        共 {{ listPresentation.total }} 条
      </div>
      <p v-if="!listPresentation.items.length" class="reachai-interaction__empty">
        {{ listPresentation.emptyText }}
      </p>
      <article
        v-for="item in visibleListItems"
        :key="item.key"
        class="reachai-interaction__list-item"
      >
        <header class="reachai-interaction__list-item-header">
          <div class="reachai-interaction__list-title">
            <strong>{{ item.title }}</strong>
            <span v-if="item.subtitle">{{ item.subtitle }}</span>
          </div>
          <span
            v-if="item.status"
            class="reachai-interaction__status-chip"
            :class="`is-${item.status.tone}`"
          >
            {{ item.status.label }}
          </span>
        </header>
        <dl v-if="item.fields.length" class="reachai-interaction__list-fields">
          <div v-for="field in item.fields" :key="field.key">
            <dt>{{ field.label }}</dt>
            <dd>{{ field.value }}</dd>
          </div>
        </dl>
      </article>
      <button
        v-if="listPresentation.items.length > listPresentation.initialVisibleCount"
        type="button"
        class="reachai-interaction__list-toggle"
        :aria-expanded="listExpanded"
        @click="listExpanded = !listExpanded"
      >
        {{ listExpanded
          ? '收起'
          : `展开剩余 ${listPresentation.items.length - listPresentation.initialVisibleCount} 条` }}
      </button>
    </div>

    <!-- custom safe fallback -->
    <div v-else class="reachai-interaction__custom">
      <p class="reachai-interaction__warn">
        {{ customRendererKey ? `自定义渲染器未在宿主注册：${customRendererKey}` : `未注册的交互组件：${request.component || 'unknown'}` }}
      </p>
      <pre>{{ stringify(request.data ?? request.summary ?? {}) }}</pre>
      <div class="reachai-interaction__actions">
        <button type="button" :disabled="isDisabled" @click="emitCancel">取消</button>
        <button type="button" class="is-primary" :disabled="isDisabled" @click="submit('submit', {})">按原始值提交</button>
      </div>
    </div>

    <p
      v-if="!surfaceBusy && (validationError || errorMessage)"
      :id="validationErrorId"
      class="reachai-interaction__error"
      role="alert"
    >
      {{ validationError || errorMessage }}
    </p>
    <div v-if="kind !== 'a2ui' && !workflowInput && state === 'failed' && retryable !== false" class="reachai-interaction__actions">
      <button type="button" class="is-primary" @click="retryLast">重试</button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, defineComponent, h, inject, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch, type Component } from 'vue'
import { APPROVAL_STATUS_FETCHER } from '../core/approvalStatusContext'
import { ATTACHMENT_PICKER } from '../core/attachmentPicker'
import type { ApprovalStatusView } from '../transports/transportTypes'
import type { ConversationInteractionBlock, InteractionRenderState, UiFieldPayload, UiRequestV1, UiActionPayload } from '../core/conversationTypes'
import {
  getCustomInteractionRenderer,
  resolveRendererKind,
} from '../renderers/interactionRegistry'
import { buildListCardPresentation } from '../renderers/listCardPresentation'
import { renderSafeMarkdown } from '@/utils/safeMarkdown'
import A2uiBoundButton from './A2uiBoundButton.vue'
import ApprovalComparison from './ApprovalComparison.vue'
import A2uiBoundField from './A2uiBoundField.vue'
import { boundForm, catalogInput } from '../renderers/boundCatalog'
import A2uiSurface from './A2uiSurface.vue'
import A2uiSurfaceNode from './A2uiSurfaceNode.vue'
import { parseSurface, surfaceSubmission, type SurfaceButton } from '../renderers/a2ui'
import { selectionSummary } from '../renderers/typedInput'
import { workflowProjection } from '../renderers/workflowA2ui'

const props = defineProps<{
  request: UiRequestV1
  state?: InteractionRenderState
  result?: ConversationInteractionBlock['result']
  errorMessage?: string
  retryable?: boolean
  disabled?: boolean
}>()

const emit = defineEmits<{
  submit: [action: string, values: Record<string, unknown>]
  cancel: []
}>()

const kind = computed(() => resolveRendererKind(props.request.component))
const approvalBlocked = computed(() => props.request.extension?.approvalBlocked === true)
const supervisorReview = computed(() => {
  const { data, extension } = props.request
  if (kind.value === 'confirm' && extension?.kind === 'SUPERVISOR_POLICY_APPROVAL'
    && data && typeof data === 'object' && !Array.isArray(data)) return data as Record<string, unknown>
})
const riskLabel = computed(() => {
  const review = supervisorReview.value
  if (review?.pageEffect === 'PAGE_LOCAL_DRAFT') return '页面草稿'
  switch (review?.riskLevel) {
    case 'IRREVERSIBLE': return '不可逆操作'
    case 'WRITE': return '写入操作'
    case 'READ': return '读取操作'
    default: return ''
  }
})
const picker = inject(ATTACHMENT_PICKER, undefined)
const canPickAttachment = computed(() => {
  const r = props.request
  if (r.type !== 'AGENT_DISPLAY' || r.behavior?.blocking !== false || r.extension?.officeAttachment !== 'session-upload'
    || r.extension?.surfaceDelta || !picker?.current(r.interactionId)) return false
  const surface = parseSurface(r)
  return !!surface && surface !== 'deleted' && surface.id === r.interactionId
})
const workflow = computed(() => workflowProjection(props.request, props.request.type === 'PRESENT_OUTPUT'
  && props.request.extension?.a2ui && kind.value === 'table' ? tableColumns.value : []))
const workflowInput = computed(() => workflow.value?.kind === 'display' ? undefined : workflow.value)
const state = computed(() => props.state || 'waiting')
const isSurfaceInput = computed(() => !!workflowInput.value || (kind.value === 'a2ui' && props.request.type === 'AGENT_INPUT'
  && props.request.behavior?.blocking === true))
const surfaceBusy = computed(() => isSurfaceInput.value && state.value === 'submitting')
const inputReceipt = computed<{ label: string; detail?: string } | undefined>(() => {
  if (!isSurfaceInput.value) return
  if (state.value === 'cancelled') return { label: '已取消' }
  if (state.value === 'expired') return { label: '已过期' }
  if (state.value === 'failed' && props.retryable === false) {
    return { label: props.errorMessage || '提交失败' }
  }
  if (state.value !== 'resolved') return
  if (props.result?.action === 'cancel') return { label: '已取消' }
  const projection = workflowInput.value
  if (projection) {
    if (projection.kind === 'choice' && props.result?.action === 'choose') {
      const option = [...projection.choices.values()].find(item => item.value === props.result?.values?.value)
      if (option) return { label: '已选择', detail: option.label }
    }
    if (projection.kind === 'form' && props.result?.action === 'submit') {
      const count = Object.keys(projection.surface.fields).filter(key => String(props.result?.values?.[key] ?? '').trim()).length
      return { label: '已填写', detail: `${count} 项` }
    }
    return { label: '已提交' }
  }
  const surface = parseSurface(props.request)
  const submission = surfaceSubmission(surface, props.result)
  if (surface && surface !== 'deleted' && surface.hints && submission?.fields) {
    const detail = selectionSummary(surface.hints, submission.fields, submission.choiceLabel)
    if (detail) return { label: '已选择', detail }
  }
  if (submission?.choiceLabel) return { label: '已选择', detail: submission.choiceLabel }
  if (submission?.fields) return { label: '已填写', detail: `${Object.values(submission.fields).filter(value => value.trim()).length} 项` }
  // A historical entry may carry just the terminal state, without action data.
  return { label: '已提交' }
})
const isDisabled = computed(() =>
  props.disabled
  || state.value === 'submitting'
  || state.value === 'resolved'
  || state.value === 'expired'
  || state.value === 'cancelled'
  || (state.value === 'failed' && props.retryable === false),
)
const choiceRadioName = computed(() => `reachai-choice-${props.request.interactionId || 'default'}`)
const validationErrorId = computed(() => `reachai-interaction-error-${props.request.interactionId || 'default'}`)
const rootEl = ref<HTMLElement | null>(null)
const validationError = ref('')
const invalidFieldKey = ref<string | null>(null)
const listExpanded = ref(false)
const actionButtons = computed(() => (props.request.actions || []) as UiActionPayload[])

const isReadonlyDisplay = computed(() => {
  if (props.request.behavior?.readonly === true) return true
  const displayOnly = new Set(['table', 'detail', 'summary_card', 'list_card', 'output_card', 'card', 'report', 'markdown'])
  return displayOnly.has(kind.value) && !actionButtons.value.length
})

const showActionButtons = computed(() => !isReadonlyDisplay.value)

const stateLabel = computed(() => {
  if (kind.value === 'a2ui' && !isSurfaceInput.value) return ''
  if (kind.value === 'approval_pending' && state.value === 'resolved') return ''
  if (kind.value === 'confirm' && state.value === 'resolved') {
    if (props.result?.action === 'reject') return '已拒绝'
    if (props.result?.action === 'cancel') return '已取消'
    if (props.result?.action === 'confirm') return '已确认，执行结果请查看后续回执'
  }
  if (props.request.type === 'PRESENT_OUTPUT' && props.request.behavior?.blocking === false && state.value === 'resolved') return ''
  if (surfaceBusy.value && props.result?.action === 'cancel') return '正在取消…'
  switch (state.value) {
    case 'submitting': return '提交中…'
    case 'resolved': return '已提交'
    case 'failed': return '提交失败'
    case 'expired': return '已过期'
    case 'cancelled': return '已取消'
    default: return ''
  }
})

const formValues = reactive<Record<string, string | number | boolean | string[]>>({})
const localForm = computed(() => boundForm(props.request.interactionId, props.request.fields || [], formValues).createSurface)
const uploadedFileLabels = reactive<Record<string, string>>({})
const MAX_UPLOAD_BYTES = 8 * 1024 * 1024
const choiceValue = ref<string | number | boolean | null>(null)
const multiChoice = ref<unknown[]>([])
const lastSubmit = ref<{ action: string; values: Record<string, unknown> } | null>(null)
const workflowValues = computed(() => Object.fromEntries(
  Object.keys(workflowInput.value?.surface.fields || {}).map(key => [key, String(formValues[key] ?? '')]),
))
const selectedWorkflowChoice = computed(() => {
  if (workflowInput.value?.kind !== 'choice') return
  for (const [id, option] of workflowInput.value.choices) {
    if (option.value === choiceValue.value) return id
  }
})

function normalizeFormPrefill(pre: unknown, field: UiFieldPayload): string | number | boolean | string[] {
  if (pre === undefined || pre === null) {
    if (field.type === 'boolean') return false
    if (field.type === 'multi_select') return []
    return ''
  }
  if (typeof pre === 'string' || typeof pre === 'number' || typeof pre === 'boolean') return pre
  if (Array.isArray(pre)) return pre.map(String)
  return String(pre)
}

watch(
  () => props.request,
  (req, previous) => {
    if (req.interactionId !== previous?.interactionId) lastSubmit.value = null
    validationError.value = ''
    invalidFieldKey.value = null
    listExpanded.value = false
    const projection = req.type === 'COLLECT_INPUT' || req.type === 'USER_CHOICE' ? workflowInput.value : undefined
    const result = projection && state.value !== 'waiting' ? props.result : undefined
    const draft = projection?.kind === 'form' && previous?.interactionId === req.interactionId
      ? { ...formValues } : undefined
    Object.keys(formValues).forEach((k) => delete formValues[k])
    Object.keys(uploadedFileLabels).forEach((k) => delete uploadedFileLabels[k])
    for (const field of req.fields || []) {
      let pre = req.prefilled?.[field.key]
      if (projection?.kind === 'form') {
        const restored = result?.action === 'submit' ? result.values?.[field.key] : undefined
        if (draft && pre === previous?.prefilled?.[field.key] && field.key in draft) pre = draft[field.key]
        else if (typeof restored === 'string' || typeof restored === 'number' || restored === null) pre = restored
      }
      formValues[field.key] = normalizeFormPrefill(pre, field)
    }
    if (projection?.kind === 'choice') {
      const selected = result?.action === 'choose' ? result.values?.value
        : previous?.interactionId === req.interactionId ? choiceValue.value : null
      choiceValue.value = [...projection.choices.values()].find(option => option.value === selected)?.value ?? null
      return
    }
    const first = req.fields?.[0]
    const firstKey = first?.key
    const choicePrefill = firstKey && req.prefilled?.[firstKey] !== undefined
      ? req.prefilled[firstKey]
      : req.prefilled?.value
    if (req.component === 'multi_select') {
      if (Array.isArray(choicePrefill)) {
        multiChoice.value = [...choicePrefill]
      } else if (choicePrefill == null) {
        multiChoice.value = []
      } else {
        multiChoice.value = [choicePrefill]
      }
      choiceValue.value = null
      return
    }
    if (choicePrefill !== undefined) {
      if (typeof choicePrefill === 'string' || typeof choicePrefill === 'number' || typeof choicePrefill === 'boolean') {
        choiceValue.value = choicePrefill
      } else if (choicePrefill == null) {
        choiceValue.value = null
      } else {
        choiceValue.value = String(choicePrefill)
      }
    }
  },
  { immediate: true, deep: true },
)

function formValueMissing(field: UiFieldPayload): boolean {
  const value = formValues[field.key]
  return value === '' || value == null || (Array.isArray(value) && !value.length)
}

function fieldInvalid(field: UiFieldPayload): boolean {
  return invalidFieldKey.value === field.key
}

function focusInteractionField(index: number) {
  nextTick(() => {
    rootEl.value
      ?.querySelector<HTMLElement>(`[data-interaction-field-index="${index}"]`)
      ?.focus()
  })
}

function isInlineDataUri(value: unknown): boolean {
  return typeof value === 'string' && /^data:[^;,]+;base64,/i.test(value.trim())
}

function formatUploadBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`
}

function describeInlineDataUri(value: unknown): string {
  if (typeof value !== 'string') return ''
  const match = value.trim().match(/^data:([^;,]+);base64,(.*)$/i)
  if (!match) return ''
  const approxBytes = Math.floor((match[2].length * 3) / 4)
  return `已载入 ${match[1]} (${formatUploadBytes(approxBytes)})`
}

function clearFileField(fieldKey: string) {
  formValues[fieldKey] = ''
  delete uploadedFileLabels[fieldKey]
}

function onFileFieldChange(field: UiFieldPayload, event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  if (file.size > MAX_UPLOAD_BYTES) {
    invalidFieldKey.value = field.key
    validationError.value = `文件「${file.name}」超过 8MB 上限，请压缩后重试`
    return
  }
  const reader = new FileReader()
  reader.onload = () => {
    if (typeof reader.result === 'string') {
      formValues[field.key] = reader.result
      uploadedFileLabels[field.key] = `${file.name} (${formatUploadBytes(file.size)})`
      if (invalidFieldKey.value === field.key) {
        invalidFieldKey.value = null
        validationError.value = ''
      }
    }
  }
  reader.onerror = () => {
    invalidFieldKey.value = field.key
    validationError.value = `读取文件「${file.name}」失败`
  }
  reader.readAsDataURL(file)
}

const choicePicker = computed(() => {
  const node = catalogInput({ key: 'choice', label: props.request.title || '',
    type: props.request.component === 'multi_select' ? 'multi_select' : 'select', options: choiceOptions.value }, 0)
  return node?.component === 'ChoicePicker' ? node : undefined
})
const choiceOptions = computed(() => {
  if (props.request.options?.length) return props.request.options
  const field = props.request.fields?.[0]
  if (field?.options?.length) return field.options
  const data = props.request.data
  if (Array.isArray(data)) {
    return data.map((item, index) => {
      if (item && typeof item === 'object') {
        const rec = item as Record<string, unknown>
        return {
          value: (rec.value ?? rec.id ?? index) as string | number | boolean,
          label: String(rec.label ?? rec.name ?? rec.value ?? index),
          ...(typeof rec.description === 'string' && rec.description.trim() ? { description: rec.description.trim() } : {}),
        }
      }
      return { value: item as string | number | boolean, label: String(item) }
    })
  }
  return []
})

const tableRows = computed((): Record<string, unknown>[] => {
  const data = props.request.data
  if (Array.isArray(data)) {
    return data.map((row) => (row && typeof row === 'object' ? row as Record<string, unknown> : { value: row }))
  }
  if (data && typeof data === 'object') return [data as Record<string, unknown>]
  if (props.request.summary) return [props.request.summary]
  return []
})

const tableColumns = computed(() => {
  const declared = resolveDeclaredColumns(props.request)
  if (declared.length) return declared
  const first = tableRows.value[0]
  if (!first) return [] as Array<{ key: string; label: string }>
  return Object.keys(first).map((key) => ({ key, label: key }))
})

const listPresentation = computed(() => buildListCardPresentation(props.request))
const visibleListItems = computed(() => listExpanded.value
  ? listPresentation.value.items
  : listPresentation.value.items.slice(0, listPresentation.value.initialVisibleCount))

function resolveDeclaredColumns(request: UiRequestV1): Array<{ key: string; label: string }> {
  const candidates = [
    request.schema?.columns,
    request.extension?.columns,
    (request.data && typeof request.data === 'object' && !Array.isArray(request.data)
      ? (request.data as Record<string, unknown>).columns
      : undefined),
  ]
  for (const raw of candidates) {
    if (!Array.isArray(raw) || !raw.length) continue
    return raw.map((item, index) => {
      if (typeof item === 'string') return { key: item, label: item }
      if (item && typeof item === 'object') {
        const rec = item as Record<string, unknown>
        const key = String(rec.key ?? rec.field ?? rec.name ?? index)
        return { key, label: String(rec.label ?? rec.title ?? key) }
      }
      return { key: String(index), label: String(item) }
    })
  }
  return []
}

const detailItems = computed(() => {
  const source = (props.request.summary || props.request.data || {}) as Record<string, unknown>
  if (Array.isArray(source)) {
    return source.map((item, index) => ({
      key: String(index),
      label: `#${index + 1}`,
      value: item,
    }))
  }
  return Object.entries(source || {}).map(([key, value]) => ({ key, label: key, value }))
})

const renderedMessageMarkdown = computed(() => renderSafeMarkdown(props.request.message || ''))
const renderedConfirmMessage = computed(() => renderSafeMarkdown(props.request.message || '请确认是否继续。'))
const renderedDisplayMarkdown = computed(() => {
  const data = props.request.data
  if (typeof data === 'string' && data.trim()) return renderSafeMarkdown(data)
  if (props.request.message?.trim()) return renderSafeMarkdown(props.request.message)
  return renderSafeMarkdown(data == null ? '' : stringify(data))
})

const customRendererKey = computed(() =>
  props.request.extension?.rendererKey ? String(props.request.extension.rendererKey) : '',
)

const customComponent = computed((): Component | null => {
  const key = customRendererKey.value
  if (!key) return null
  const factory = getCustomInteractionRenderer(key)
  if (!factory) return null
  const rendered = factory({
    request: props.request,
    state: state.value,
    disabled: isDisabled.value,
    onSubmit: (action, values) => submit(action, values),
    onCancel: () => emitCancel(),
  })
  if (!rendered) return null
  return defineComponent({
    name: `ReachAiCustomInteraction_${key}`,
    setup() {
      return () => h(rendered as Component)
    },
  })
})

function stringify(value: unknown): string {
  if (value == null) return '-'
  if (typeof value === 'string') return value
  try {
    return JSON.stringify(value)
  } catch {
    return String(value)
  }
}

function actionKey(action: UiActionPayload): string {
  return String(action.key || action.action || 'submit')
}

function actionLabel(action: UiActionPayload): string {
  return String(action.label || action.key || action.action || '提交')
}

function actionValues(action: UiActionPayload): Record<string, unknown> {
  return (action.values && typeof action.values === 'object' ? action.values : { ...(action as object) }) as Record<string, unknown>
}

function actionButtonPrimary(action: UiActionPayload): boolean {
  return action.type === 'primary' || actionKey(action) === 'confirm' || actionKey(action) === 'submit'
}

function submit(action: string, values: Record<string, unknown>) {
  if (isDisabled.value || (action === 'confirm' && approvalBlocked.value)) return
  lastSubmit.value = { action, values }
  emit('submit', action, values)
}

function activateWorkflowButton(button: SurfaceButton) {
  const projection = workflowInput.value
  if (!projection || isDisabled.value) return
  if (button.name === 'cancel') return emitCancel()
  const option = projection.choices.get(button.id)
  if (!option) return
  choiceValue.value = option.value
  submitChoice()
}

function editWorkflowField(key: string, value: string) {
  const projection = workflowInput.value
  if (isDisabled.value || projection?.kind !== 'form' || !(key in projection.surface.fields)) return
  formValues[key] = value
  if (invalidFieldKey.value === key) {
    invalidFieldKey.value = null
    validationError.value = ''
  }
}

function submitForm(action: string) {
  if (isDisabled.value) return
  const fields = props.request.fields || []
  const values: Record<string, unknown> = { ...formValues }
  const projected = workflowInput.value?.kind === 'form'
  for (let index = 0; index < fields.length; index += 1) {
    const field = fields[index]
    const missing = formValueMissing(field) || (projected && !String(values[field.key]).trim())
    if (field.required && missing) {
      invalidFieldKey.value = field.key
      validationError.value = `请填写必填项：${field.label || field.key}`
      focusInteractionField(index)
      return
    }
    if (projected && ['number', 'integer', 'int'].includes(field.type)) {
      const value = missing ? null : Number(values[field.key])
      const integer = field.type !== 'number'
      if (value !== null && !(integer ? Number.isSafeInteger(value) : Number.isFinite(value))) {
        invalidFieldKey.value = field.key
        validationError.value = `${field.label}请填写有效${integer ? '整数' : '数字'}`
        focusInteractionField(index)
        return
      }
      values[field.key] = value
    }
  }
  invalidFieldKey.value = null
  validationError.value = ''
  submit(action, values)
}

function isChoiceOptionSelected(value: unknown): boolean {
  if (choicePicker.value?.variant === 'multipleSelection') {
    return multiChoice.value.includes(value)
  }
  return choiceValue.value !== null && choiceValue.value !== '' && choiceValue.value === value
}

function submitChoice() {
  const mustChoose = Boolean(props.request.options?.length) || Boolean(props.request.fields?.some((f) => f.required))
  if (props.request.component === 'multi_select') {
    if (!multiChoice.value.length && mustChoose) {
      invalidFieldKey.value = null
      validationError.value = '请至少选择一项'
      return
    }
    validationError.value = ''
    invalidFieldKey.value = null
    submit('choose', { value: [...multiChoice.value] })
  } else {
    if ((choiceValue.value === null || choiceValue.value === '') && mustChoose) {
      invalidFieldKey.value = null
      validationError.value = '请选择一项'
      return
    }
    validationError.value = ''
    invalidFieldKey.value = null
    submit('choose', { value: choiceValue.value })
  }
}

// ---- 指定审批人：轮询审批进度，有了决定就带着它继续（服务端只认审批人的决定）----
const APPROVAL_POLL_MS = 10_000
const approvalFetcherGetter = inject(APPROVAL_STATUS_FETCHER, () => undefined)
const approvalFetcher = computed(() => approvalFetcherGetter())
const approvalView = ref<ApprovalStatusView | null>(null)
const approvalContinuing = ref(false)
let approvalTimer: ReturnType<typeof setTimeout> | null = null
let approvalStopped = false
let approvalGeneration = 0

const approvalExtension = computed(() => {
  const ext = props.request.extension as Record<string, unknown> | undefined
  const approval = ext?.assignedApproval
  return approval && typeof approval === 'object' ? approval as Record<string, unknown> : {}
})
const approvalAssignees = computed(() => String(approvalView.value?.assignees || approvalExtension.value.assignees || '指定审批人'))
const approvalStatus = computed(() => String(approvalView.value?.status || approvalExtension.value.status || 'PENDING').toUpperCase())
const approvalSettled = computed(() =>
  [
    'WITHDRAWN',
    'EXPIRED',
    'CONTINUED_APPROVED',
    'CONTINUED_REJECTED',
    'CONTINUED_TIMEOUT',
    'COMPLETED',
    'FAILED',
  ].includes(approvalStatus.value)
  || (approvalStatus.value === 'TIMED_OUT' && (state.value !== 'waiting' || approvalContinuing.value || !approvalFetcher.value)),
)
const approvalComment = computed(() => String(approvalView.value?.comment || approvalExtension.value.comment || ''))
const approvalText = computed(() => {
  const who = String(approvalView.value?.approverName || approvalExtension.value.approverName || '审批人')
  let status = approvalStatus.value
  if (state.value === 'resolved' && (status === 'APPROVED' || status === 'REJECTED')) status = `CONTINUED_${status}`
  if (state.value === 'resolved' && status === 'TIMED_OUT') status = 'CONTINUED_TIMEOUT'
  switch (status) {
    case 'APPROVED': return `${who} 已批准，正在继续执行…`
    case 'REJECTED': return `${who} 已拒绝，正在继续处理…`
    case 'TIMED_OUT': return '审批已超时，正在按超时分支继续执行…'
    case 'CONTINUED_APPROVED': return `${who} 已批准`
    case 'CONTINUED_REJECTED': return `${who} 已拒绝`
    case 'CONTINUED_TIMEOUT': return '审批已超时，已按超时分支继续执行'
    case 'WITHDRAWN': return '已撤回'
    case 'EXPIRED': return '审批已超时，这次运行已结束'
    case 'COMPLETED': return '审批处理已结束，请核对后续执行回执'
    case 'FAILED': return '审批处理失败，请核对进度'
    default:
      if (state.value === 'cancelled') return '已撤回'
      if (state.value === 'resolved') return '已处理'
      return `已提交给 ${approvalAssignees.value} 审批，处理后会在这里自动继续。`
  }
})

function stopApprovalPolling() {
  approvalGeneration++
  approvalStopped = true
  if (approvalTimer) clearTimeout(approvalTimer)
  approvalTimer = null
}

async function pollApproval() {
  approvalTimer = null
  const fetcher = approvalFetcher.value
  if (approvalStopped || !fetcher || kind.value !== 'approval_pending' || state.value !== 'waiting') return
  const id = props.request.interactionId
  const generation = approvalGeneration
  const response = await fetcher(id).catch(() => null)
  if (approvalStopped || generation !== approvalGeneration || id !== props.request.interactionId) return
  const view = response?.interactionId === id ? response : null
  if (view) approvalView.value = view
  const status = String(view?.status || '').toUpperCase()
  if (
    (status === 'APPROVED' || status === 'REJECTED' || status === 'TIMED_OUT')
    && view?.sessionStatus !== 'RESUMING'
    && !approvalContinuing.value
  ) {
    approvalContinuing.value = true
    stopApprovalPolling()
    // 动作内容由服务端按审批人或超时策略决定替换，这里只是请求「继续」。
    submit('continue', {})
    return
  }
  if (approvalSettled.value) {
    stopApprovalPolling()
    return
  }
  approvalTimer = setTimeout(() => { void pollApproval() }, APPROVAL_POLL_MS)
}

onMounted(() => {
  if (kind.value === 'approval_pending' && state.value === 'waiting' && !approvalSettled.value) void pollApproval()
})
watch([kind, () => props.request.interactionId, state], ([nextKind, id, next], [previousKind, previousId]) => {
  if (id !== previousId || nextKind !== previousKind) {
    stopApprovalPolling()
    approvalView.value = null
    approvalContinuing.value = false
  }
  if (nextKind !== 'approval_pending') return
  if (next === 'waiting' && !approvalTimer && !approvalContinuing.value && !approvalSettled.value) {
    approvalStopped = false
    void pollApproval()
  } else if (next !== 'waiting') {
    stopApprovalPolling()
  }
})
onBeforeUnmount(stopApprovalPolling)

function emitCancel() {
  if (isDisabled.value) return
  emit('cancel')
}

function retryLast() {
  if (lastSubmit.value) submit(lastSubmit.value.action, lastSubmit.value.values)
}
</script>

<style scoped>
.reachai-interaction__receipt {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  padding: 5px 10px;
  border: 1px solid color-mix(in srgb, var(--reachai-chat-primary, #6366f1) 22%, var(--reachai-chat-border, #e2e8f0));
  border-radius: 8px;
  background: color-mix(in srgb, var(--reachai-chat-primary, #6366f1) 8%, var(--reachai-chat-surface, #ffffff));
  color: var(--reachai-chat-text-secondary);
  font-family: var(--reachai-chat-font-family, inherit);
  font-size: 12.5px;
  line-height: 1.5;
  overflow-wrap: anywhere;
}
.reachai-interaction__receipt.is-submitted span {
  color: color-mix(in srgb, var(--reachai-chat-primary) 55%, var(--reachai-chat-text));
}
.reachai-interaction__receipt strong {
  color: var(--reachai-chat-text);
  font-weight: 600;
}
.reachai-interaction__receipt[role="alert"] {
  border-color: color-mix(in srgb, var(--reachai-chat-danger, #b42318) 32%, transparent);
  background: color-mix(in srgb, var(--reachai-chat-danger, #b42318) 6%, var(--reachai-chat-surface, #ffffff));
  color: var(--reachai-chat-danger);
}
.reachai-interaction__approval p {
  margin: 0 0 6px;
}
.reachai-interaction__scope {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 8px;
  margin-block: 4px 8px;
  font-size: 13px;
}

.reachai-interaction__approval-status {
  color: var(--reachai-chat-text, #1e293b);
  font-weight: 600;
}

.reachai-interaction__approval-comment {
  color: var(--reachai-chat-muted, #64748b);
  font-size: 13px;
}

.reachai-interaction {
  border: 1px solid var(--reachai-chat-glass-border-soft, var(--reachai-chat-border, #d7e0de));
  border-radius: var(--reachai-chat-radius, 12px);
  background: var(--reachai-chat-glass-interaction, var(--reachai-chat-surface, #fff));
  box-shadow: var(--reachai-chat-glass-highlight, none);
  /* 嵌套层不重复 blur；依赖外层智能体卡片 backdrop-filter */
  -webkit-backdrop-filter: none;
  backdrop-filter: none;
  padding: 12px;
  margin-top: 8px;
  font-family: var(--reachai-chat-font-family, inherit);
  color: var(--reachai-chat-text, #1e293b);
}
.reachai-interaction__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 9px;
  font-size: 13px;
}
.reachai-interaction__badge,
.reachai-interaction__state {
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: 999px;
  background: color-mix(in srgb, currentColor 8%, transparent);
  color: var(--reachai-chat-text-muted, #5b6b69);
}
.reachai-interaction--confirm {
  border-color: color-mix(in srgb, var(--reachai-chat-warning, #d97706) 42%, var(--reachai-chat-border, #e2e8f0));
  background: color-mix(in srgb, var(--reachai-chat-warning, #f59e0b) 6%, var(--reachai-chat-surface, #ffffff));
}
.reachai-interaction--confirm p[role="status"] {
  margin: 8px 0 0;
  padding: 7px 10px;
  border-radius: 8px;
  border: 1px solid color-mix(in srgb, var(--reachai-chat-danger, #b42318) 28%, transparent);
  background: color-mix(in srgb, var(--reachai-chat-danger, #b42318) 6%, var(--reachai-chat-surface, #ffffff));
  color: var(--reachai-chat-danger, #b42318);
  font-size: 12px;
  line-height: 1.5;
}
.reachai-interaction__choice {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.reachai-interaction__option {
  display: flex;
  align-items: flex-start;
  gap: 9px;
  padding: 9px 11px;
  border: 1px solid var(--reachai-chat-border, #e2e8f0);
  border-radius: 8px;
  background: var(--reachai-chat-surface, #ffffff);
  cursor: pointer;
  transition: border-color 130ms ease, background 130ms ease;
}
.reachai-interaction__option:hover {
  border-color: var(--reachai-chat-primary, #6366f1);
}
.reachai-interaction__option.is-selected {
  border-color: var(--reachai-chat-primary, #6366f1);
  background: color-mix(in srgb, var(--reachai-chat-primary, #6366f1) 8%, var(--reachai-chat-surface, #ffffff));
}
.reachai-interaction__option input {
  margin: 2px 0 0;
  accent-color: var(--reachai-chat-primary, #6366f1);
}
.reachai-interaction__option-copy {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
  font-size: 12.5px;
  font-weight: 500;
}
.reachai-interaction__option-desc {
  color: var(--reachai-chat-text-muted, #64748b);
  font-size: 11.5px;
  font-weight: 400;
}
.reachai-interaction__field {
  display: flex;
  flex-direction: column;
  gap: 5px;
  margin-bottom: 10px;
  font-size: 12.5px;
  font-weight: 550;
}
.reachai-interaction__field em {
  color: var(--reachai-chat-danger, #b42318);
  margin-left: 2px;
  font-style: normal;
}
.reachai-interaction__field input,
.reachai-interaction__field select,
.reachai-interaction__field textarea,
.reachai-interaction__actions button {
  font: inherit;
  font-weight: 450;
  border: 1px solid var(--reachai-chat-border-strong, var(--reachai-chat-glass-border-soft, var(--reachai-chat-border, #d7e0de)));
  border-radius: 8px;
  padding: 7px 10px;
  background: var(--reachai-chat-glass-control, var(--reachai-chat-surface, #ffffff));
  color: inherit;
  max-width: 100%;
  box-sizing: border-box;
  transition: border-color 130ms ease, box-shadow 130ms ease, background 130ms ease;
}
.reachai-interaction__field input:focus,
.reachai-interaction__field select:focus,
.reachai-interaction__field textarea:focus {
  outline: none;
  border-color: var(--reachai-chat-primary, #6366f1);
  box-shadow: 0 0 0 3px rgb(var(--reachai-chat-primary-rgb, 99 102 241) / 0.12);
}
.reachai-interaction__field [aria-invalid="true"] {
  border-color: var(--reachai-chat-danger, #b42318);
  background: color-mix(in srgb, var(--reachai-chat-danger, #b42318) 4%, var(--reachai-chat-surface, #ffffff));
}
.reachai-interaction__field textarea {
  resize: none;
}
.reachai-interaction__file-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.reachai-interaction__file-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.reachai-interaction__file-trigger {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 6px 10px;
  border: 1px dashed var(--reachai-chat-primary, #0f766e);
  border-radius: 8px;
  background: color-mix(in srgb, var(--reachai-chat-primary, #0f766e) 8%, transparent);
  color: var(--reachai-chat-primary, #0f766e);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
}
.reachai-interaction__file-trigger.is-disabled {
  opacity: 0.55;
  cursor: not-allowed;
}
.reachai-interaction__file-native {
  position: absolute;
  width: 1px;
  height: 1px;
  opacity: 0;
  pointer-events: none;
}
.reachai-interaction__file-chip {
  font-size: 12px;
  padding: 3px 8px;
  border-radius: 999px;
  border: 1px solid var(--reachai-chat-glass-border-soft, var(--reachai-chat-border, #d7e0de));
  background: var(--reachai-chat-glass-control, var(--reachai-chat-surface-muted, #f5f7f7));
  color: var(--reachai-chat-text, #1e293b);
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.reachai-interaction__file-clear {
  border: 0;
  background: transparent;
  color: var(--reachai-chat-danger, #b42318);
  font-size: 12px;
  cursor: pointer;
  padding: 2px 4px;
}
.reachai-interaction__actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 10px;
}
.reachai-interaction__actions button {
  cursor: pointer;
  padding: 6px 12px;
  font-size: 12.5px;
  font-weight: 550;
}
.reachai-interaction__actions button:hover:not(:disabled) {
  border-color: var(--reachai-chat-primary, #0f766e);
}
.reachai-interaction__actions button.is-primary {
  background: var(--reachai-chat-primary, #0f766e);
  color: var(--reachai-chat-primary-contrast, #fff);
  border-color: var(--reachai-chat-primary, #0f766e);
  font-weight: 600;
}
.reachai-interaction__actions button.is-primary:hover:not(:disabled) {
  background: var(--reachai-chat-primary-deep, var(--reachai-chat-primary, #0f766e));
  border-color: var(--reachai-chat-primary-deep, var(--reachai-chat-primary, #0f766e));
}
.reachai-interaction__actions button:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}
.reachai-interaction__table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
}
.reachai-interaction__table th,
.reachai-interaction__table td {
  border: 1px solid var(--reachai-chat-glass-border-soft, var(--reachai-chat-border, #d7e0de));
  padding: 6px 8px;
  text-align: left;
  background: var(--reachai-chat-glass-control, transparent);
}
.reachai-interaction__detail dl {
  margin: 0;
}
.reachai-interaction__detail dt {
  font-size: 12px;
  color: var(--reachai-chat-text-muted, #5b6b69);
}
.reachai-interaction__detail dd {
  margin: 0 0 8px;
  font-size: 13px;
}
.reachai-interaction--list_card {
  padding: 0;
  border-color: transparent;
  background: transparent;
  box-shadow: none;
}
.reachai-interaction--list_card > .reachai-interaction__header,
.reachai-interaction--list_card > .reachai-interaction__message,
.reachai-interaction--list_card > .reachai-interaction__state {
  padding-inline: 2px;
}
.reachai-interaction__list {
  display: grid;
  gap: 8px;
}
.reachai-interaction__list-summary {
  color: var(--reachai-chat-text-muted, #5b6b69);
  font-size: 12px;
}
.reachai-interaction__confirm-message {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.reachai-interaction__list-item {
  min-width: 0;
  padding: 11px 12px;
  border: 1px solid var(--reachai-chat-glass-border-soft, var(--reachai-chat-border, #d7e0de));
  border-radius: 10px;
  background: var(--reachai-chat-glass-interaction, var(--reachai-chat-surface, #fff));
  box-shadow: var(--reachai-chat-glass-highlight, none);
}
.reachai-interaction__list-item-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}
.reachai-interaction__list-title {
  display: grid;
  min-width: 0;
  gap: 2px;
}
.reachai-interaction__list-title strong,
.reachai-interaction__list-title span {
  overflow: hidden;
  text-overflow: ellipsis;
  word-break: break-word;
}
.reachai-interaction__list-title strong {
  font-size: 14px;
  line-height: 1.45;
}
.reachai-interaction__list-title span {
  color: var(--reachai-chat-text-muted, #5b6b69);
  font-size: 12px;
}
.reachai-interaction__status-chip {
  flex: 0 0 auto;
  padding: 2px 7px;
  border: 1px solid var(--reachai-chat-glass-border-soft, var(--reachai-chat-border, #d7e0de));
  border-radius: 999px;
  background: var(--reachai-chat-glass-control, var(--reachai-chat-surface-muted, #f5f7f7));
  color: var(--reachai-chat-text-muted, #5b6b69);
  font-size: 11px;
  line-height: 1.5;
  white-space: nowrap;
}
.reachai-interaction__status-chip.is-success {
  border-color: color-mix(in srgb, var(--reachai-chat-success, #16856b) 32%, transparent);
  background: color-mix(in srgb, var(--reachai-chat-success, #16856b) 10%, transparent);
  color: var(--reachai-chat-success, #16856b);
}
.reachai-interaction__status-chip.is-warning {
  border-color: color-mix(in srgb, var(--reachai-chat-warning, #b54708) 32%, transparent);
  background: color-mix(in srgb, var(--reachai-chat-warning, #b54708) 10%, transparent);
  color: var(--reachai-chat-warning, #b54708);
}
.reachai-interaction__status-chip.is-danger {
  border-color: color-mix(in srgb, var(--reachai-chat-danger, #b42318) 32%, transparent);
  background: color-mix(in srgb, var(--reachai-chat-danger, #b42318) 10%, transparent);
  color: var(--reachai-chat-danger, #b42318);
}
.reachai-interaction__status-chip.is-info {
  border-color: color-mix(in srgb, var(--reachai-chat-primary, #0f766e) 28%, transparent);
  background: color-mix(in srgb, var(--reachai-chat-primary, #0f766e) 8%, transparent);
  color: var(--reachai-chat-primary, #0f766e);
}
.reachai-interaction__list-fields {
  display: grid;
  gap: 6px;
  margin: 9px 0 0;
}
.reachai-interaction__list-fields > div {
  display: grid;
  grid-template-columns: minmax(56px, max-content) minmax(0, 1fr);
  gap: 8px;
  font-size: 12px;
  line-height: 1.55;
}
.reachai-interaction__list-fields dt {
  color: var(--reachai-chat-text-muted, #5b6b69);
}
.reachai-interaction__list-fields dd {
  min-width: 0;
  margin: 0;
  overflow: hidden;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  word-break: break-word;
}
.reachai-interaction__list-toggle {
  justify-self: center;
  border: 0;
  padding: 5px 10px;
  background: transparent;
  color: var(--reachai-chat-primary, #0f766e);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}
.reachai-interaction__list-toggle:hover {
  text-decoration: underline;
}
.reachai-interaction__empty {
  margin: 6px 0;
  padding: 16px 10px;
  color: var(--reachai-chat-text-muted, #5b6b69);
  font-size: 13px;
  text-align: center;
}
.reachai-interaction__warn {
  color: #9a6700;
  font-size: 13px;
}
.reachai-interaction__error {
  color: var(--reachai-chat-danger, #b42318);
  font-size: 13px;
  margin-top: 8px;
}
.reachai-interaction--resolved {
  /* 不用整卡 opacity，避免套娃透明 */
  box-shadow: var(--reachai-chat-glass-inset-edge, none);
}
.reachai-interaction--expired,
.reachai-interaction--cancelled {
  border-color: color-mix(in srgb, var(--reachai-chat-warning, #b54708) 28%, transparent);
  background: color-mix(in srgb, var(--reachai-chat-warning, #b54708) 6%, var(--reachai-chat-glass-interaction, transparent));
}
.reachai-interaction pre {
  white-space: pre-wrap;
  word-break: break-word;
  font-size: 12px;
  background: var(--reachai-chat-glass-control, var(--reachai-chat-surface-muted, #f5f7f7));
  padding: 8px;
  border-radius: 8px;
}
.reachai-interaction__markdown :deep(p) {
  margin: 0 0 6px;
}
.reachai-interaction__markdown :deep(p:last-child) {
  margin-bottom: 0;
}
.reachai-interaction__markdown :deep(ul),
.reachai-interaction__markdown :deep(ol) {
  margin: 4px 0 6px;
  padding-left: 18px;
}
.reachai-interaction__markdown :deep(code) {
  padding: 1px 5px;
  border-radius: 4px;
  font-size: 12px;
  background: var(--reachai-chat-glass-control, var(--reachai-chat-surface-muted, #f5f7f7));
}
.reachai-interaction__markdown :deep(table) {
  width: 100%;
  border-collapse: collapse;
  margin: 6px 0;
  font-size: 12px;
}
.reachai-interaction__markdown :deep(th),
.reachai-interaction__markdown :deep(td) {
  border: 1px solid var(--reachai-chat-border, rgba(15, 23, 42, 0.12));
  padding: 4px 8px;
  text-align: left;
}
@media (prefers-reduced-motion: reduce) {
  .reachai-interaction * {
    transition: none !important;
  }
}
</style>
