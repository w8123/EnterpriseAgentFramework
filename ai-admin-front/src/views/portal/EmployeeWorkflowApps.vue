<template>
  <section class="emp-wf" data-testid="employee-workflow-apps">
    <div v-if="loading" class="emp-wf__state">
      <p class="emp-wf__muted">正在加载可用工作流应用…</p>
    </div>

    <div v-else-if="loadError" class="emp-wf__state">
      <p class="emp-wf__error" role="alert">{{ loadError }}</p>
      <LiquidGlassButton size="small" @click="loadApps">重试</LiquidGlassButton>
    </div>

    <LiquidGlassEmptyState
      v-else-if="!apps.length"
      title="暂时没有可用的工作流应用"
      description="管理员将业务系统的工作流发布并开启对外应用后，你会在这里看到并直接填写表单运行。"
    />

    <div v-else class="emp-wf__layout">
      <aside class="emp-wf__sidebar" aria-label="工作流应用列表">
        <div class="emp-wf__sidebar-head">
          <strong>可用应用（{{ apps.length }}）</strong>
          <button type="button" class="emp-wf__refresh" :disabled="hasPendingWork" @click="loadApps">刷新</button>
        </div>
        <button
          v-for="app in apps"
          :key="app.workflowId"
          type="button"
          class="emp-wf__app-item"
          :class="{ 'is-active': selectedId === app.workflowId }"
          :data-workflow-id="app.workflowId"
          @click="selectApp(app.workflowId)"
        >
          <span class="emp-wf__app-name">{{ app.name }}</span>
          <span v-if="isBusy(drafts.get(app.workflowId))" class="emp-wf__muted">处理中，切换应用不会中止</span>
          <span class="emp-wf__app-meta">
            {{ app.systemName }}<template v-if="app.version"> · {{ app.version }}</template>
          </span>
          <span v-if="app.description" class="emp-wf__app-desc">{{ app.description }}</span>
        </button>
      </aside>

      <div v-if="selectedApp" class="emp-wf__workspace">
        <header class="emp-wf__head">
          <div>
            <h2>{{ selectedApp.name }}</h2>
            <p class="emp-wf__muted">
              {{ selectedApp.systemName }}
              <template v-if="selectedApp.version"> · 版本 {{ selectedApp.version }}</template>
              <template v-if="selectedApp.description"> · {{ selectedApp.description }}</template>
            </p>
          </div>
          <div class="emp-wf__mode-switch" role="tablist">
            <button
              type="button"
              role="tab"
              :aria-selected="mode === 'single'"
              :class="{ 'is-active': mode === 'single' }"
              @click="mode = 'single'"
            >
              单次运行
            </button>
            <button
              type="button"
              role="tab"
              :aria-selected="mode === 'batch'"
              :class="{ 'is-active': mode === 'batch' }"
              @click="mode = 'batch'"
            >
              批量运行
            </button>
          </div>
        </header>

        <!-- Single Run -->
        <div v-if="mode === 'single'" class="emp-wf__single">
          <form class="emp-wf__form" @submit.prevent="handleRun">
            <template v-if="selectedApp.fields.length">
              <div v-for="(field, index) in selectedApp.fields" :key="field.name" class="emp-wf__field">
                <label class="emp-wf__label" :for="fieldPrefix + index">
                  <span>{{ field.description?.trim() || field.name }}</span>
                  <em v-if="field.required" class="emp-wf__req">必填</em>
                  <small v-if="field.description?.trim() && field.name !== field.description" aria-hidden="true">{{ field.name }}</small>
                </label>

                <div v-if="field.type === 'file'" class="emp-wf__file-row">
                  <input
                    v-model="draft.formValues[field.name]"
                    type="text"
                    v-bind="fieldAttributes(field, index)"
                    class="emp-wf__input"
                    :disabled="draft.running"
                    placeholder="上传文件或粘贴链接"
                  />
                  <label class="emp-wf__upload-btn" :class="{ 'is-disabled': draft.running || !!draft.uploadingField }">
                    <span>{{ draft.uploadingField === field.name ? '上传中…' : '上传文件' }}</span>
                    <input
                      type="file"
                      class="emp-wf__native-file"
                      :aria-label="'上传文件 · ' + (field.description?.trim() || field.name)"
                      :disabled="draft.running || !!draft.uploadingField"
                      @change="handleFileSelect(field.name, $event)"
                    />
                  </label>
                </div>

                <label v-else-if="field.type === 'boolean'" class="emp-wf__checkbox-row">
                  <input
                    v-bind="fieldAttributes(field, index)"
                    type="checkbox"
                    :checked="Boolean(draft.formValues[field.name])"
                    :disabled="draft.running"
                    @change="draft.formValues[field.name] = ($event.target as HTMLInputElement).checked"
                  />
                  <span>{{ draft.formValues[field.name] ? '是' : '否' }}</span>
                </label>

                <select
                  v-else-if="field.options && field.options.length"
                  v-model="draft.formValues[field.name]"
                  v-bind="fieldAttributes(field, index)"
                  class="emp-wf__input"
                  :disabled="draft.running"
                >
                  <option value="">请选择…</option>
                  <option
                    v-for="opt in field.options"
                    :key="String(opt.value)"
                    :value="opt.value"
                  >
                    {{ opt.label }}
                  </option>
                </select>

                <input
                  v-else-if="field.type === 'number' || field.type === 'integer'"
                  v-model="draft.formValues[field.name]"
                  type="number"
                  :step="field.type === 'integer' ? 1 : 'any'"
                  v-bind="fieldAttributes(field, index)"
                  class="emp-wf__input"
                  :disabled="draft.running"
                />

                <textarea
                  v-else-if="field.type === 'object' || field.type === 'array'"
                  :value="formText(field.name)"
                  rows="3"
                  v-bind="fieldAttributes(field, index)"
                  class="emp-wf__textarea"
                  :disabled="draft.running"
                  :placeholder="field.type === 'array' ? '输入合法 JSON 数组' : '输入合法 JSON 对象'"
                  @input="draft.formValues[field.name] = ($event.target as HTMLTextAreaElement).value"
                />

                <textarea
                  v-else
                  :value="formText(field.name)"
                  rows="2"
                  v-bind="fieldAttributes(field, index)"
                  class="emp-wf__textarea"
                  :disabled="draft.running"
                  :placeholder="field.description || `请输入 ${field.name}`"
                  @input="draft.formValues[field.name] = ($event.target as HTMLTextAreaElement).value"
                />
              </div>
            </template>

            <div v-else class="emp-wf__field">
              <label class="emp-wf__label" :for="fieldPrefix + 'message'"><span>输入内容</span></label>
              <textarea
                :id="fieldPrefix + 'message'"
                v-model="draft.freeMessage"
                rows="3"
                class="emp-wf__textarea"
                :disabled="draft.running"
                placeholder="输入要处理的任务或问题…"
              />
            </div>

            <p v-if="draft.formError" :id="fieldPrefix + 'error'" class="emp-wf__error" role="alert">{{ draft.formError }}</p>

            <div class="emp-wf__actions">
              <LiquidGlassButton type="primary" native-type="submit" :loading="draft.running" :disabled="!!draft.uploadingField">
                {{ draft.running ? '运行中…' : '运行工作流' }}
              </LiquidGlassButton>
              <LiquidGlassButton size="small" :disabled="draft.running || !!draft.uploadingField" @click="resetForm">重置</LiquidGlassButton>
              <label class="emp-wf__checkbox-row" style="margin-left: auto">
                <input
                  v-model="draft.multiTurnEnabled"
                  type="checkbox"
                  :disabled="draft.running"
                  data-testid="emp-wf-multiturn"
                />
                <span>多轮连续对话</span>
              </label>
              <LiquidGlassButton
                v-if="draft.multiTurnEnabled && draft.activeConversationId"
                size="small"
                :disabled="draft.running"
                @click="startNewConversation"
              >
                新对话
              </LiquidGlassButton>
            </div>
            <p v-if="draft.multiTurnEnabled && draft.activeConversationId" class="emp-wf__muted">
              当前对话 ID：<code>{{ draft.activeConversationId }}</code>
            </p>
          </form>

          <div v-if="draft.lastResult" class="emp-wf__result" data-testid="emp-wf-result">
            <div class="emp-wf__result-head">
              <span class="emp-wf__status" :class="draft.lastResult.success ? 'is-ok' : 'is-fail'">
                {{ draft.lastResult.success ? '执行完成' : '执行失败' }}
              </span>
              <span v-if="draft.lastElapsedMs != null" class="emp-wf__muted">{{ draft.lastElapsedMs }} ms</span>
              <span v-if="draft.lastResult.traceId" class="emp-wf__muted">Trace {{ draft.lastResult.traceId.slice(0, 12) }}…</span>
            </div>
            <p v-if="!draft.lastResult.success && draft.lastResult.errorMessage" class="emp-wf__error">
              {{ draft.lastResult.errorMessage }}
            </p>
            <pre v-if="draft.lastResult.answer" class="emp-wf__answer">{{ draft.lastResult.answer }}</pre>
            <details v-if="draft.lastResult.structuredOutput" class="emp-wf__structured">
              <summary>结构化结果（JSON）</summary>
              <pre>{{ JSON.stringify(draft.lastResult.structuredOutput, null, 2) }}</pre>
            </details>
            <details v-if="draft.lastResult.conversationVariables && Object.keys(draft.lastResult.conversationVariables).length" class="emp-wf__structured">
              <summary>对话状态变量 (conversation.*)</summary>
              <pre>{{ JSON.stringify(draft.lastResult.conversationVariables, null, 2) }}</pre>
            </details>
          </div>
        </div>

        <!-- Batch Run -->
        <div v-else class="emp-wf__batch">
          <div class="emp-wf__batch-toolbar">
            <LiquidGlassButton size="small" :disabled="draft.batchRunning" @click="fillBatchTemplate">
              生成示例模板
            </LiquidGlassButton>
            <LiquidGlassButton
              type="primary"
              size="small"
              :loading="draft.batchRunning"
              :disabled="!draft.batchText.trim()"
              @click="handleRunBatch"
            >
              {{ draft.batchRunning ? `执行中 (${draft.batchProgress.done}/${draft.batchProgress.total})` : '开始批量运行' }}
            </LiquidGlassButton>
            <LiquidGlassButton size="small" :disabled="!draft.batchResults.length" @click="downloadBatchCsv">
              导出结果 CSV
            </LiquidGlassButton>
          </div>
          <textarea
            v-model="draft.batchText"
            rows="5"
            class="emp-wf__textarea"
            :disabled="draft.batchRunning"
            placeholder="粘贴 CSV（含表头）或 JSON 数组，按行批量执行并可导出结果"
          />
          <p v-if="draft.batchError" class="emp-wf__error" role="alert">{{ draft.batchError }}</p>
          <div v-if="draft.batchResults.length" class="emp-wf__batch-results">
            <p class="emp-wf__muted">
              共 {{ draft.batchResults.length }} 条 · 成功 {{ draft.batchResults.filter((r) => r.success).length }} · 失败 {{ draft.batchResults.filter((r) => !r.success).length }}
            </p>
            <div v-for="row in draft.batchResults" :key="row.index" class="emp-wf__batch-row">
              <span class="emp-wf__status" :class="row.success ? 'is-ok' : 'is-fail'">
                #{{ row.index + 1 }} {{ row.success ? '成功' : '失败' }}
              </span>
              <span class="emp-wf__batch-preview">{{ row.success ? row.answer : row.error }}</span>
              <span class="emp-wf__muted">{{ row.elapsedMs }} ms</span>
            </div>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
import { useId, computed, onMounted, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { LiquidGlassButton, LiquidGlassEmptyState } from '@/components/common/liquid-glass'
import {
  EmployeePortalError,
  listEmployeeWorkflowApps,
  runEmployeeWorkflowApp,
  uploadEmployeeWorkflowFile,
  type EmployeeWorkflowApp,
  type EmployeeWorkflowRunResult,
} from '@/api/employeePortal'
import {
  exportBatchResultsCsv,
  parseBatchDataset,
  runBatchRows,
  type BatchRunRowResult,
} from '@/utils/workflowBatchRunner'

const fieldPrefix = useId() + '-wf-field-'
const props = defineProps<{
  getToken: () => Promise<string>
  initialWorkflowId?: string
}>()

const emit = defineEmits<{ expired: [reason: string] }>()

const loading = ref(false)
const loadError = ref('')
const apps = ref<EmployeeWorkflowApp[]>([])
const selectedId = ref('')
const mode = ref<'single' | 'batch'>('single')

function createDraft(app: EmployeeWorkflowApp) {
  const formValues: Record<string, unknown> = Object.create(null)
  for (const field of app.fields || []) {
    formValues[field.name] = field.defaultValue ?? (field.type === 'boolean' ? false : '')
  }
  return {
    workflowId: app.workflowId, version: app.versionId ?? app.version, formValues,
    freeMessage: '', multiTurnEnabled: false, activeConversationId: '', formError: '', errorField: '',
    running: false, uploadingField: '', lastResult: null as EmployeeWorkflowRunResult | null,
    lastElapsedMs: null as number | null, batchText: '', batchError: '', batchRunning: false,
    batchProgress: { done: 0, total: 0 }, batchResults: [] as BatchRunRowResult[],
  }
}

// Each operation keeps its own workflow's state even while its workspace is hidden.
type Draft = ReturnType<typeof createDraft>
const drafts = reactive(new Map<string, Draft>())
const draft = computed(() => drafts.get(selectedId.value)!)
const isBusy = (entry?: Draft) => Boolean(entry?.running || entry?.uploadingField || entry?.batchRunning)
const hasPendingWork = computed(() => Array.from(drafts.values()).some(isBusy))
const lifetime = new AbortController()
onBeforeUnmount(() => lifetime.abort())

const selectedApp = computed(() => apps.value.find((item) => item.workflowId === selectedId.value) || null)

function handleAuthFailure(err: unknown, fallback: string): string {
  if (err instanceof EmployeePortalError && err.status === 401) {
    emit('expired', err.message)
  }
  return err instanceof Error ? err.message : fallback
}

async function loadApps() {
  if (loading.value || hasPendingWork.value) return
  loading.value = true
  loadError.value = ''
  try {
    const token = await props.getToken()
    const list = await listEmployeeWorkflowApps(token)
    apps.value = Array.isArray(list) ? list : []
    for (const [id, entry] of drafts) {
      const app = apps.value.find((item) => item.workflowId === id)
      if (!app || (app.versionId ?? app.version) !== entry.version) drafts.delete(id)
    }
    if (props.initialWorkflowId && apps.value.some((a) => a.workflowId === props.initialWorkflowId)) {
      selectedId.value = props.initialWorkflowId
    } else if (!apps.value.some((a) => a.workflowId === selectedId.value)) {
      selectedId.value = apps.value[0]?.workflowId || ''
    }
    selectApp(selectedId.value)
  } catch (err) {
    loadError.value = handleAuthFailure(err, '加载工作流应用失败')
  } finally {
    loading.value = false
  }
}

function formText(fieldName: string): string {
  const val = draft.value.formValues[fieldName]
  if (val === undefined || val === null) return ''
  return typeof val === 'string' ? val : String(val)
}

function startNewConversation() {
  draft.value.activeConversationId = ''
  draft.value.lastResult = null
}

function selectApp(workflowId: string) {
  selectedId.value = workflowId
  if (selectedApp.value && !drafts.has(workflowId)) {
    drafts.set(workflowId, createDraft(selectedApp.value))
  }
}

function resetForm() {
  if (!selectedApp.value || draft.value.uploadingField || draft.value.running) return
  draft.value.formValues = createDraft(selectedApp.value).formValues
  draft.value.formError = ''
  draft.value.freeMessage = ''
}

watch(() => props.initialWorkflowId, (wfId) => {
  if (wfId && apps.value.some((a) => a.workflowId === wfId)) {
    selectApp(wfId)
  }
})

class FieldInputError extends Error {
  constructor(readonly fieldName: string, message: string) { super(message) }
}

function fieldAttributes(field: EmployeeWorkflowApp['fields'][number], index: number) {
  const invalid = !!draft.value.formError && draft.value.errorField === field.name
  return {
    id: fieldPrefix + index,
    'aria-required': field.required || undefined,
    'aria-invalid': invalid || undefined,
    'aria-describedby': invalid ? fieldPrefix + 'error' : undefined,
  }
}

function coerceInputs(app: EmployeeWorkflowApp, raw: Record<string, unknown>): Record<string, unknown> {
  const out: Record<string, unknown> = Object.create(null)
  for (const field of app.fields || []) {
    const label = field.description?.trim() || field.name
    const val = Object.prototype.hasOwnProperty.call(raw, field.name) ? raw[field.name] : undefined
    const empty = val == null || (typeof val === 'string' && !val.trim())
    if (field.required && empty) {
      throw new FieldInputError(field.name, `请填写必填项：${label}`)
    }
    if (empty) continue
    if (field.type === 'object' || field.type === 'array') {
      if (typeof val === 'string') {
        try {
          out[field.name] = JSON.parse(val)
        } catch {
          throw new FieldInputError(field.name, `字段「${label}」不是合法的 JSON`)
        }
      } else {
        out[field.name] = val
      }
      const parsed = out[field.name]
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed) !== (field.type === 'array')) {
        throw new FieldInputError(field.name, `字段「${label}」必须是${field.type === 'array' ? '数组' : '对象'}`)
      }
    } else if (field.type === 'number' || field.type === 'integer') {
      const literal = typeof val === 'string' ? val.trim() : ''
      if (typeof val !== 'number' && !/^[+-]?(?:\d+\.?\d*|\.\d+)(?:e[+-]?\d+)?$/i.test(literal)) {
        throw new FieldInputError(field.name, `字段「${label}」必须是数字`)
      }
      const n = Number(val)
      if (!Number.isFinite(n)) throw new FieldInputError(field.name, `字段「${label}」超出数值范围`)
      if (field.type === 'integer' && !Number.isSafeInteger(n)) {
        throw new FieldInputError(field.name, `字段「${label}」必须是安全范围内的整数`)
      }
      out[field.name] = n
    } else if (field.type === 'boolean') {
      const literal = typeof val === 'string' ? val.trim().toLowerCase() : val
      if (literal === true || literal === 'true' || literal === 1 || literal === '1') out[field.name] = true
      else if (literal === false || literal === 'false' || literal === 0 || literal === '0') out[field.name] = false
      else throw new FieldInputError(field.name, `字段「${label}」必须为 true、false、1 或 0`)
    } else {
      out[field.name] = val
    }
  }
  return out
}

function pickMessage(inputs: Record<string, unknown>): string | undefined {
  for (const key of ['question', 'query', 'message', 'input', 'prompt']) {
    if (typeof inputs[key] === 'string' && String(inputs[key]).trim()) {
      return String(inputs[key]).trim()
    }
  }
  return undefined
}

async function handleFileSelect(fieldName: string, event: Event) {
  const input = event.target as HTMLInputElement | null
  const file = input?.files?.[0]
  if (input) input.value = ''
  const state = draft.value
  if (!file || !state || state.uploadingField || state.running) return
  state.uploadingField = fieldName
  state.formError = ''
  try {
    const token = await props.getToken()
    if (lifetime.signal.aborted) return
    const uploaded = await uploadEmployeeWorkflowFile(token, state.workflowId, file)
    state.formValues[fieldName] = uploaded.fileRef
  } catch (err) {
    state.errorField = fieldName
    state.formError = handleAuthFailure(err, '文件上传失败')
  } finally {
    state.uploadingField = ''
  }
}

async function handleRun() {
  const app = selectedApp.value
  const state = draft.value
  if (!app || state.running || state.uploadingField) return
  state.formError = ''
  let inputs: Record<string, unknown> = {}
  try {
    inputs = app.fields?.length ? coerceInputs(app, state.formValues) : {}
  } catch (err) {
    state.errorField = err instanceof FieldInputError ? err.fieldName : ''
    state.formError = err instanceof Error ? err.message : '输入校验失败'
    const index = app.fields.findIndex(field => field.name === state.errorField)
    if (index >= 0) document.getElementById(fieldPrefix + index)?.focus()
    return
  }
  const message = app.fields?.length ? pickMessage(inputs) : state.freeMessage.trim() || undefined
  state.running = true
  state.lastResult = null
  const started = Date.now()
  try {
    const token = await props.getToken()
    if (lifetime.signal.aborted) return
    let conversationId: string | undefined
    if (state.multiTurnEnabled) {
      if (!state.activeConversationId) {
        state.activeConversationId = `conv_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 10)}`
      }
      conversationId = state.activeConversationId
    }
    const result = await runEmployeeWorkflowApp(token, state.workflowId, { inputs, message, conversationId })
    if (result.conversationId) {
      state.activeConversationId = result.conversationId
    }
    state.lastResult = result
    state.lastElapsedMs = Math.max(0, Date.now() - started)
  } catch (err) {
    const msg = handleAuthFailure(err, '运行失败')
    state.lastResult = { success: false, status: 'FAILED', errorMessage: msg }
    state.lastElapsedMs = Math.max(0, Date.now() - started)
  } finally {
    state.running = false
  }
}

function fillBatchTemplate() {
  const state = draft.value
  const app = selectedApp.value
  if (!app || !app.fields?.length) {
    state.batchText = 'message\n"示例问题 1"\n"示例问题 2"'
    return
  }
  const headers = app.fields.map((f) => f.name)
  const row1 = app.fields.map((f) => {
    if (f.type === 'number' || f.type === 'integer') return '1'
    if (f.type === 'boolean') return 'true'
    if (f.type === 'array') return '[]'
    if (f.type === 'object') return '{}'
    return `示例_${f.name}_1`
  })
  state.batchText = `${headers.join(',')}\n${row1.join(',')}`
}

async function handleRunBatch() {
  const app = selectedApp.value
  const state = draft.value
  if (!app || state.batchRunning) return
  state.batchError = ''
  let parsed
  let prepared: Record<string, unknown>[]
  state.batchResults = []
  try {
    parsed = parseBatchDataset(state.batchText)
    prepared = parsed.rows.map((row, index) => {
      try {
        return app.fields?.length ? coerceInputs(app, row) : row
      } catch (err) {
        throw new Error(`第 ${index + 1} 条数据有误，${err instanceof Error ? err.message : '请核对输入'}`)
      }
    })
  } catch (err) {
    state.batchError = err instanceof Error ? err.message : '数据格式无效'
    return
  }
  state.batchRunning = true
  state.batchProgress.done = 0
  state.batchProgress.total = parsed.rows.length
  try {
    const token = await props.getToken()
    state.batchResults = await runBatchRows(
      parsed.rows,
      async (row, index) => {
        const inputs = prepared[index]
        const msg = pickMessage(inputs) || (typeof row.message === 'string' ? row.message : undefined)
        const res = await runEmployeeWorkflowApp(token, app.workflowId, { inputs, message: msg })
        return {
          success: Boolean(res.success),
          status: res.status,
          answer: res.answer || '',
          error: res.errorMessage || undefined,
        }
      },
      {
        maxConcurrency: 2,
        signal: lifetime.signal,
        onProgress: (done, total) => {
          state.batchProgress.done = done
          state.batchProgress.total = total
        },
      },
    )
  } catch (err) {
    state.batchError = handleAuthFailure(err, '批量运行失败')
  } finally {
    state.batchRunning = false
  }
}

function downloadBatchCsv() {
  const state = draft.value
  if (!state.batchResults.length) return
  const blob = new Blob([exportBatchResultsCsv(state.batchResults)], { type: 'text/csv;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `${state.workflowId}-batch-results.csv`
  document.body.appendChild(link)
  link.click()
  link.remove()
  URL.revokeObjectURL(url)
}

onMounted(() => {
  void loadApps()
})
</script>

<style scoped lang="scss">
.emp-wf__state {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 8px;
}

.emp-wf__muted {
  margin: 0;
  color: var(--text-secondary);
  font-size: 13px;
}

.emp-wf__error {
  margin: 0;
  color: var(--status-danger);
  font-size: 13px;
}

.emp-wf__layout {
  display: grid;
  grid-template-columns: minmax(210px, 260px) minmax(0, 1fr);
  gap: 16px;
}

.emp-wf__sidebar {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding-right: 14px;
  border-right: 1px solid var(--border-subtle);
}

.emp-wf__sidebar-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  color: var(--text-primary);
}

.emp-wf__refresh {
  padding: 2px 8px;
  border: 1px solid var(--border-subtle);
  border-radius: 6px;
  background: transparent;
  color: var(--text-secondary);
  font-size: 12px;
  cursor: pointer;
}

.emp-wf__app-item {
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: 10px;
  background: var(--surface-solid-control);
  color: var(--text-primary);
  text-align: left;
  cursor: pointer;
  transition: border-color 140ms ease, background-color 140ms ease;

  &:hover {
    border-color: var(--border-focus);
  }

  &.is-active {
    border-color: var(--brand-primary);
    background: color-mix(in srgb, var(--brand-primary) 9%, var(--surface-solid-control));
  }
}

.emp-wf__app-name {
  font-size: 13px;
  font-weight: 700;
}

.emp-wf__app-meta {
  font-size: 11px;
  color: var(--text-secondary);
}

.emp-wf__app-desc {
  font-size: 12px;
  color: var(--text-muted);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.emp-wf__workspace {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
}

.emp-wf__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;

  h2 {
    margin: 0 0 4px;
    font-size: 16px;
    color: var(--text-primary);
  }
}

.emp-wf__mode-switch {
  display: inline-flex;
  gap: 4px;
  padding: 3px;
  border-radius: 8px;
  background: var(--surface-glass-inset);

  button {
    padding: 4px 10px;
    border: none;
    border-radius: 6px;
    background: transparent;
    color: var(--text-secondary);
    font-size: 12px;
    cursor: pointer;

    &.is-active {
      background: var(--surface-solid-panel);
      color: var(--text-primary);
      font-weight: 700;
    }
  }
}

.emp-wf__form,
.emp-wf__batch {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.emp-wf__field {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.emp-wf__label {
  display: flex;
  align-items: baseline;
  gap: 6px;
  font-size: 13px;
  font-weight: 600;
  color: var(--text-primary);

  small {
    font-weight: 400;
    color: var(--text-muted);
  }
}

.emp-wf__req {
  color: var(--status-danger);
  font-style: normal;
}

.emp-wf__input,
.emp-wf__textarea {
  width: 100%;
  box-sizing: border-box;
  padding: 8px 10px;
  border: 1px solid var(--border-readable);
  border-radius: 8px;
  background: var(--surface-solid-control);
  color: var(--text-primary);
  font-size: 13px;
  font-family: inherit;
}

.emp-wf__file-row {
  display: flex;
  gap: 8px;
  align-items: center;
}

.emp-wf__upload-btn {
  position: relative;
  flex: none;
  padding: 7px 12px;
  border: 1px solid var(--border-readable);
  border-radius: 8px;
  background: var(--surface-solid-control);
  color: var(--brand-on-surface);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;

  &.is-disabled {
    opacity: 0.55;
    pointer-events: none;
  }
}

.emp-wf__upload-btn:focus-within {
  outline: 2px solid var(--brand-on-surface);
  outline-offset: 3px;
}

.emp-wf__native-file {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  opacity: 0;
  cursor: pointer;
}

.emp-wf__file-row .emp-wf__input { min-width: 0; }
.emp-wf__label, .emp-wf__error { overflow-wrap: anywhere; }

.emp-wf__checkbox-row {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: var(--text-primary);
}

.emp-wf__actions,
.emp-wf__batch-toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}

.emp-wf__result {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px;
  border: 1px solid var(--border-subtle);
  border-radius: 10px;
  background: var(--surface-solid-control);
}

.emp-wf__result-head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.emp-wf__status {
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 700;

  &.is-ok {
    background: color-mix(in srgb, var(--status-success) 15%, transparent);
    color: var(--status-success);
  }

  &.is-fail {
    background: color-mix(in srgb, var(--status-danger) 15%, transparent);
    color: var(--status-danger);
  }
}

.emp-wf__answer,
.emp-wf__structured pre {
  margin: 0;
  padding: 10px;
  border-radius: 8px;
  background: var(--surface-glass-inset);
  color: var(--text-primary);
  font-size: 13px;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-word;
}

.emp-wf__structured summary {
  cursor: pointer;
  font-size: 12px;
  color: var(--text-secondary);
}

.emp-wf__batch-results {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.emp-wf__batch-row {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto;
  gap: 8px;
  align-items: center;
  padding: 6px 8px;
  border-radius: 8px;
  background: var(--surface-solid-control);
  font-size: 12px;
}

.emp-wf__batch-preview {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--text-primary);
}

@media (max-width: 720px) {
  .emp-wf__layout {
    grid-template-columns: 1fr;
  }

  .emp-wf__sidebar {
    padding-right: 0;
    padding-bottom: 12px;
    border-right: none;
    border-bottom: 1px solid var(--border-subtle);
  }
}
</style>
