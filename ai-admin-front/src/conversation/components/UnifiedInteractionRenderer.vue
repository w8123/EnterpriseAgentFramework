<template>
  <div
    ref="rootEl"
    class="reachai-interaction"
    :class="[
      `reachai-interaction--${kind}`,
      `reachai-interaction--${state}`,
      { 'is-disabled': isDisabled },
    ]"
    role="region"
    :aria-label="request.title || request.component || 'interaction'"
  >
    <header v-if="request.title || request.missing?.length" class="reachai-interaction__header">
      <strong v-if="request.title">{{ request.title }}</strong>
      <span v-if="request.missing?.length" class="reachai-interaction__badge">待补充 {{ request.missing.length }} 项</span>
    </header>

    <div
      v-if="request.message && kind === 'approval_pending'"
      class="reachai-interaction__message reachai-interaction__markdown"
      data-testid="approval-pending-markdown-body"
      v-html="renderedMessageMarkdown"
    />
    <p v-else-if="request.message && kind !== 'form' && kind !== 'confirm'" class="reachai-interaction__message">{{ request.message }}</p>

    <div v-if="stateLabel" class="reachai-interaction__state" aria-live="polite">{{ stateLabel }}</div>

    <!-- host-registered custom renderer -->
    <component
      v-if="customComponent"
      :is="customComponent"
      class="reachai-interaction__custom-host"
    />

    <!-- form / text_question -->
    <form
      v-else-if="kind === 'form'"
      class="reachai-interaction__form"
      novalidate
      @submit.prevent="submitForm('submit')"
    >
      <label v-for="(field, fieldIndex) in request.fields || []" :key="field.key" class="reachai-interaction__field">
        <span>{{ field.label }}<em v-if="field.required">*</em></span>
        <input
          v-if="field.type === 'boolean'"
          v-model="formValues[field.key]"
          type="checkbox"
          :disabled="isDisabled"
          :aria-required="field.required || undefined"
          :aria-invalid="fieldInvalid(field) || undefined"
          :aria-describedby="fieldInvalid(field) ? validationErrorId : undefined"
          :data-interaction-field-index="fieldIndex"
        />
        <input
          v-else-if="field.type === 'number' || field.type === 'integer'"
          v-model.number="formValues[field.key]"
          type="number"
          :step="field.type === 'integer' ? '1' : 'any'"
          :disabled="isDisabled"
          :placeholder="field.placeholder"
          :aria-required="field.required || undefined"
          :aria-invalid="fieldInvalid(field) || undefined"
          :aria-describedby="fieldInvalid(field) ? validationErrorId : undefined"
          :data-interaction-field-index="fieldIndex"
        />
        <!-- Embed SDK intentionally accepts browser/OS-owned popup geometry for this native variant. -->
        <select
          v-else-if="isSelectField(field)"
          :value="selectDisplayValue(field)"
          :multiple="field.type === 'multi_select'"
          :disabled="isDisabled"
          :aria-required="field.required || undefined"
          :aria-invalid="fieldInvalid(field) || undefined"
          :aria-describedby="fieldInvalid(field) ? validationErrorId : undefined"
          :data-interaction-field-index="fieldIndex"
          @change="onSelectChange(field, $event)"
        >
          <option v-for="opt in field.options || []" :key="String(opt.value)" :value="opt.value">
            {{ opt.label }}
          </option>
        </select>
        <input
          v-else-if="field.type === 'date'"
          v-model="formValues[field.key]"
          type="date"
          :disabled="isDisabled"
          :aria-required="field.required || undefined"
          :aria-invalid="fieldInvalid(field) || undefined"
          :aria-describedby="fieldInvalid(field) ? validationErrorId : undefined"
          :data-interaction-field-index="fieldIndex"
        />
        <div v-else-if="field.type === 'file' || field.type === 'upload'" class="reachai-interaction__file-field">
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
        <textarea
          v-else-if="field.type === 'textarea' || field.type === 'object' || field.type === 'array'"
          class="resize-none"
          :value="String(formValues[field.key] ?? '')"
          rows="3"
          :disabled="isDisabled"
          :placeholder="field.placeholder"
          :aria-required="field.required || undefined"
          :aria-invalid="fieldInvalid(field) || undefined"
          :aria-describedby="fieldInvalid(field) ? validationErrorId : undefined"
          :data-interaction-field-index="fieldIndex"
          @input="formValues[field.key] = ($event.target as HTMLTextAreaElement).value"
        />
        <input
          v-else
          :value="String(formValues[field.key] ?? '')"
          type="text"
          :disabled="isDisabled"
          :placeholder="field.placeholder"
          :aria-required="field.required || undefined"
          :aria-invalid="fieldInvalid(field) || undefined"
          :aria-describedby="fieldInvalid(field) ? validationErrorId : undefined"
          :data-interaction-field-index="fieldIndex"
          @input="formValues[field.key] = ($event.target as HTMLInputElement).value"
        />
      </label>
      <div v-if="showActionButtons" class="reachai-interaction__actions">
        <button type="button" :disabled="isDisabled" @click="emitCancel">取消</button>
        <button type="submit" class="is-primary" :disabled="isDisabled">提交</button>
      </div>
    </form>

    <!-- confirm -->
    <div v-else-if="kind === 'confirm'" class="reachai-interaction__confirm">
      <div
        class="reachai-interaction__confirm-message reachai-interaction__markdown"
        data-testid="confirm-markdown-body"
        v-html="renderedConfirmMessage"
      />
      <p v-if="request.extension?.approvalBlocked === true" role="status">操作内容未能完整展示，不能确认执行。请缩小操作范围，或在业务页面核对并操作。</p>
      <div v-if="showActionButtons" class="reachai-interaction__actions">
        <button type="button" :disabled="isDisabled" @click="emitCancel">取消</button>
        <button type="button" :disabled="isDisabled" @click="submit('reject', { confirm: false })">拒绝</button>
        <button type="button" class="is-primary" :disabled="isDisabled || request.extension?.approvalBlocked === true" @click="submit('confirm', { confirm: true })">确认</button>
      </div>
    </div>

    <!-- 指定审批人的人工确认：发起人这边只等待、可撤回；审批人决定后自动继续 -->
    <div v-else-if="kind === 'approval_pending'" class="reachai-interaction__approval" data-testid="approval-pending">
      <p class="reachai-interaction__approval-status" aria-live="polite">{{ approvalText }}</p>
      <p v-if="approvalComment" class="reachai-interaction__approval-comment">意见：{{ approvalComment }}</p>
      <div v-if="state === 'waiting' && !approvalSettled" class="reachai-interaction__actions">
        <button v-if="!approvalFetcher" type="button" :disabled="isDisabled" @click="submit('continue', {})">刷新进度</button>
        <button type="button" :disabled="isDisabled || approvalContinuing" @click="emitCancel">撤回</button>
      </div>
    </div>

    <!-- select / choice / multi_select -->
    <div v-else-if="kind === 'select'" class="reachai-interaction__choice">
      <label v-for="opt in choiceOptions" :key="String(opt.value)" class="reachai-interaction__option">
        <input
          v-if="request.component === 'multi_select'"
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
          <span>{{ opt.label }}</span>
          <small v-if="opt.description" class="reachai-interaction__option-desc">{{ opt.description }}</small>
        </span>
      </label>
      <div v-if="showActionButtons" class="reachai-interaction__actions">
        <button type="button" :disabled="isDisabled" @click="emitCancel">取消</button>
        <button type="button" class="is-primary" :disabled="isDisabled" @click="submitChoice">选择</button>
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

    <!-- page_action -->
    <div v-else-if="kind === 'page_action'" class="reachai-interaction__page-action">
      <p>{{ pageActionTitle }}</p>
      <dl>
        <div><dt>actionKey</dt><dd>{{ pageActionRequest.actionKey || '-' }}</dd></div>
        <div><dt>requestId</dt><dd>{{ pageActionRequest.requestId || request.interactionId || '-' }}</dd></div>
        <div><dt>args</dt><dd>{{ stringify(pageActionRequest.args || {}) }}</dd></div>
      </dl>
      <div class="reachai-interaction__actions">
        <button v-if="pageActionRequest.confirm" type="button" :disabled="isDisabled" @click="emitCancel">取消</button>
        <button
          type="button"
          class="is-primary"
          :disabled="isDisabled"
          @click="submit('page_action_ack', { requestId: pageActionRequest.requestId, actionKey: pageActionRequest.actionKey })"
        >
          已收到
        </button>
      </div>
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
      v-if="validationError || errorMessage"
      :id="validationErrorId"
      class="reachai-interaction__error"
      role="alert"
    >
      {{ validationError || errorMessage }}
    </p>
    <div v-if="state === 'failed' && retryable !== false" class="reachai-interaction__actions">
      <button type="button" class="is-primary" @click="retryLast">重试</button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, defineComponent, h, inject, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch, type Component } from 'vue'
import { APPROVAL_STATUS_FETCHER } from '../core/approvalStatusContext'
import type { ApprovalStatusView } from '../transports/transportTypes'
import type { InteractionRenderState, UiFieldPayload, UiRequestV1, UiActionPayload } from '../core/conversationTypes'
import {
  getCustomInteractionRenderer,
  resolveRendererKind,
} from '../renderers/interactionRegistry'
import { buildListCardPresentation } from '../renderers/listCardPresentation'
import { renderSafeMarkdown } from '@/utils/safeMarkdown'

const props = defineProps<{
  request: UiRequestV1
  state?: InteractionRenderState
  errorMessage?: string
  retryable?: boolean
  disabled?: boolean
}>()

const emit = defineEmits<{
  submit: [action: string, values: Record<string, unknown>]
  cancel: []
  action: [action: string, values: Record<string, unknown>]
}>()

const kind = computed(() => resolveRendererKind(props.request.component))
const state = computed(() => props.state || 'waiting')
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
const uploadedFileLabels = reactive<Record<string, string>>({})
const MAX_UPLOAD_BYTES = 8 * 1024 * 1024
const choiceValue = ref<string | number | boolean | null>(null)
const multiChoice = ref<unknown[]>([])
const lastSubmit = ref<{ action: string; values: Record<string, unknown> } | null>(null)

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
  (req) => {
    validationError.value = ''
    invalidFieldKey.value = null
    listExpanded.value = false
    Object.keys(formValues).forEach((k) => delete formValues[k])
    Object.keys(uploadedFileLabels).forEach((k) => delete uploadedFileLabels[k])
    for (const field of req.fields || []) {
      const pre = req.prefilled?.[field.key]
      formValues[field.key] = normalizeFormPrefill(pre, field)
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

function isSelectField(field: UiFieldPayload) {
  return field.type === 'select' || field.type === 'multi_select' || !!field.options?.length
}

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

function selectDisplayValue(field: UiFieldPayload): string | number | readonly string[] | undefined {
  const value = formValues[field.key]
  if (field.type === 'multi_select') {
    return Array.isArray(value) ? value.map(String) : []
  }
  if (typeof value === 'string' || typeof value === 'number') return value
  return value == null ? undefined : String(value)
}

function onSelectChange(field: UiFieldPayload, event: Event) {
  const target = event.target as HTMLSelectElement
  if (field.type === 'multi_select') {
    formValues[field.key] = Array.from(target.selectedOptions).map((opt) => opt.value)
  } else {
    formValues[field.key] = target.value
  }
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

const pageActionRequest = computed(() => {
  const ext = props.request.extension?.pageActionRequest
  if (ext && typeof ext === 'object') return ext as Record<string, unknown>
  if (props.request.data && typeof props.request.data === 'object') return props.request.data as Record<string, unknown>
  return {}
})

const pageActionTitle = computed(() =>
  String(pageActionRequest.value.title || props.request.title || '页面动作'),
)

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
  if (isDisabled.value) return
  lastSubmit.value = { action, values }
  emit('submit', action, values)
  emit('action', action, values)
}

function submitForm(action: string) {
  const fields = props.request.fields || []
  for (let index = 0; index < fields.length; index += 1) {
    const field = fields[index]
    if (field?.required && formValueMissing(field)) {
      invalidFieldKey.value = field.key
      validationError.value = `请填写必填项：${field.label || field.key}`
      focusInteractionField(index)
      return
    }
  }
  invalidFieldKey.value = null
  validationError.value = ''
  submit(action, { ...formValues })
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
    default:
      if (state.value === 'cancelled') return '已撤回'
      if (state.value === 'resolved') return '已处理'
      return `已提交给 ${approvalAssignees.value} 审批，处理后会在这里自动继续。`
  }
})

function stopApprovalPolling() {
  approvalStopped = true
  if (approvalTimer) clearTimeout(approvalTimer)
  approvalTimer = null
}

async function pollApproval() {
  approvalTimer = null
  const fetcher = approvalFetcher.value
  if (approvalStopped || !fetcher || kind.value !== 'approval_pending' || state.value !== 'waiting') return
  const view = await fetcher(props.request.interactionId).catch(() => null)
  if (approvalStopped) return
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
  if (kind.value === 'approval_pending' && state.value === 'waiting') void pollApproval()
})
watch(state, (next) => {
  if (kind.value !== 'approval_pending') return
  if (next === 'waiting' && !approvalTimer && !approvalContinuing.value) {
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
  emit('action', 'cancel', {})
}

function retryLast() {
  if (isDisabled.value) return
  if (lastSubmit.value) {
    emit('submit', lastSubmit.value.action, lastSubmit.value.values)
    emit('action', lastSubmit.value.action, lastSubmit.value.values)
  }
}
</script>

<style scoped>
.reachai-interaction__approval p {
  margin: 0 0 6px;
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
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
}
.reachai-interaction__badge,
.reachai-interaction__state {
  font-size: 12px;
  color: var(--reachai-chat-text-muted, #5b6b69);
}
.reachai-interaction__field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin-bottom: 10px;
  font-size: 13px;
}
.reachai-interaction__field em {
  color: var(--reachai-chat-danger, #b42318);
  margin-left: 2px;
}
.reachai-interaction__field input,
.reachai-interaction__field select,
.reachai-interaction__field textarea,
.reachai-interaction__actions button {
  font: inherit;
  border: 1px solid var(--reachai-chat-glass-border-soft, var(--reachai-chat-border, #d7e0de));
  border-radius: 8px;
  padding: 8px 10px;
  background: var(--reachai-chat-glass-control, var(--reachai-chat-surface-muted, #f5f7f7));
  color: inherit;
  max-width: 100%;
  box-sizing: border-box;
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
  gap: 8px;
  margin-top: 10px;
}
.reachai-interaction__actions button.is-primary {
  background: var(--reachai-chat-primary, #0f766e);
  color: var(--reachai-chat-primary-contrast, #fff);
  border-color: transparent;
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
.reachai-interaction__detail dl,
.reachai-interaction__page-action dl {
  margin: 0;
}
.reachai-interaction__detail dt,
.reachai-interaction__page-action dt {
  font-size: 12px;
  color: var(--reachai-chat-text-muted, #5b6b69);
}
.reachai-interaction__detail dd,
.reachai-interaction__page-action dd {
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
