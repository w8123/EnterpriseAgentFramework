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
          <button type="button" class="emp-wf__refresh" @click="loadApps">刷新</button>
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
              批量跑批
            </button>
          </div>
        </header>

        <!-- Single Run -->
        <div v-if="mode === 'single'" class="emp-wf__single">
          <form class="emp-wf__form" @submit.prevent="handleRun">
            <template v-if="selectedApp.fields.length">
              <div v-for="field in selectedApp.fields" :key="field.name" class="emp-wf__field">
                <label class="emp-wf__label">
                  <span>{{ field.name }}</span>
                  <em v-if="field.required" class="emp-wf__req">*</em>
                  <small v-if="field.description">{{ field.description }}</small>
                </label>

                <div v-if="field.type === 'file'" class="emp-wf__file-row">
                  <input
                    v-model="formValues[field.name]"
                    type="text"
                    class="emp-wf__input"
                    :disabled="running"
                    placeholder="上传文件或粘贴链接"
                  />
                  <label class="emp-wf__upload-btn" :class="{ 'is-disabled': running || uploadingField === field.name }">
                    <span>{{ uploadingField === field.name ? '上传中…' : '上传文件' }}</span>
                    <input
                      type="file"
                      class="emp-wf__native-file"
                      :disabled="running || uploadingField === field.name"
                      @change="handleFileSelect(field.name, $event)"
                    />
                  </label>
                </div>

                <label v-else-if="field.type === 'boolean'" class="emp-wf__checkbox-row">
                  <input
                    type="checkbox"
                    :checked="Boolean(formValues[field.name])"
                    :disabled="running"
                    @change="formValues[field.name] = ($event.target as HTMLInputElement).checked"
                  />
                  <span>{{ formValues[field.name] ? '是' : '否' }}</span>
                </label>

                <select
                  v-else-if="field.options && field.options.length"
                  v-model="formValues[field.name]"
                  class="emp-wf__input"
                  :disabled="running"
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
                  v-model="formValues[field.name]"
                  type="number"
                  :step="field.type === 'integer' ? 1 : 'any'"
                  class="emp-wf__input"
                  :disabled="running"
                />

                <textarea
                  v-else-if="field.type === 'object' || field.type === 'array'"
                  :value="formText(field.name)"
                  rows="3"
                  class="emp-wf__textarea"
                  :disabled="running"
                  :placeholder="field.type === 'array' ? '输入合法 JSON 数组' : '输入合法 JSON 对象'"
                  @input="formValues[field.name] = ($event.target as HTMLTextAreaElement).value"
                />

                <textarea
                  v-else
                  :value="formText(field.name)"
                  rows="2"
                  class="emp-wf__textarea"
                  :disabled="running"
                  :placeholder="field.description || `请输入 ${field.name}`"
                  @input="formValues[field.name] = ($event.target as HTMLTextAreaElement).value"
                />
              </div>
            </template>

            <div v-else class="emp-wf__field">
              <label class="emp-wf__label"><span>输入内容</span></label>
              <textarea
                v-model="freeMessage"
                rows="3"
                class="emp-wf__textarea"
                :disabled="running"
                placeholder="输入要处理的任务或问题…"
              />
            </div>

            <p v-if="formError" class="emp-wf__error" role="alert">{{ formError }}</p>

            <div class="emp-wf__actions">
              <LiquidGlassButton type="primary" native-type="submit" :loading="running">
                {{ running ? '运行中…' : '运行工作流' }}
              </LiquidGlassButton>
              <LiquidGlassButton size="small" :disabled="running" @click="resetForm">重置</LiquidGlassButton>
              <label class="emp-wf__checkbox-row" style="margin-left: auto">
                <input
                  v-model="multiTurnEnabled"
                  type="checkbox"
                  :disabled="running"
                  data-testid="emp-wf-multiturn"
                />
                <span>多轮连续对话</span>
              </label>
              <LiquidGlassButton
                v-if="multiTurnEnabled && activeConversationId"
                size="small"
                :disabled="running"
                @click="startNewConversation"
              >
                新对话
              </LiquidGlassButton>
            </div>
            <p v-if="multiTurnEnabled && activeConversationId" class="emp-wf__muted">
              当前对话 ID：<code>{{ activeConversationId }}</code>
            </p>
          </form>

          <div v-if="lastResult" class="emp-wf__result" data-testid="emp-wf-result">
            <div class="emp-wf__result-head">
              <span class="emp-wf__status" :class="lastResult.success ? 'is-ok' : 'is-fail'">
                {{ lastResult.success ? '执行完成' : '执行失败' }}
              </span>
              <span v-if="lastElapsedMs != null" class="emp-wf__muted">{{ lastElapsedMs }} ms</span>
              <span v-if="lastResult.traceId" class="emp-wf__muted">Trace {{ lastResult.traceId.slice(0, 12) }}…</span>
            </div>
            <p v-if="!lastResult.success && lastResult.errorMessage" class="emp-wf__error">
              {{ lastResult.errorMessage }}
            </p>
            <pre v-if="lastResult.answer" class="emp-wf__answer">{{ lastResult.answer }}</pre>
            <details v-if="lastResult.structuredOutput" class="emp-wf__structured">
              <summary>结构化结果（JSON）</summary>
              <pre>{{ JSON.stringify(lastResult.structuredOutput, null, 2) }}</pre>
            </details>
            <details v-if="lastResult.conversationVariables && Object.keys(lastResult.conversationVariables).length" class="emp-wf__structured">
              <summary>对话状态变量 (conversation.*)</summary>
              <pre>{{ JSON.stringify(lastResult.conversationVariables, null, 2) }}</pre>
            </details>
          </div>
        </div>

        <!-- Batch Run -->
        <div v-else class="emp-wf__batch">
          <div class="emp-wf__batch-toolbar">
            <LiquidGlassButton size="small" :disabled="batchRunning" @click="fillBatchTemplate">
              生成示例模板
            </LiquidGlassButton>
            <LiquidGlassButton
              type="primary"
              size="small"
              :loading="batchRunning"
              :disabled="!batchText.trim()"
              @click="handleRunBatch"
            >
              {{ batchRunning ? `执行中 (${batchProgress.done}/${batchProgress.total})` : '开始批量运行' }}
            </LiquidGlassButton>
            <LiquidGlassButton size="small" :disabled="!batchResults.length" @click="downloadBatchCsv">
              导出结果 CSV
            </LiquidGlassButton>
          </div>
          <textarea
            v-model="batchText"
            rows="5"
            class="emp-wf__textarea"
            :disabled="batchRunning"
            placeholder="粘贴 CSV（含表头）或 JSON 数组，按行批量执行并可导出结果"
          />
          <p v-if="batchError" class="emp-wf__error" role="alert">{{ batchError }}</p>
          <div v-if="batchResults.length" class="emp-wf__batch-results">
            <p class="emp-wf__muted">
              共 {{ batchResults.length }} 条 · 成功 {{ batchResults.filter((r) => r.success).length }} · 失败 {{ batchResults.filter((r) => !r.success).length }}
            </p>
            <div v-for="row in batchResults" :key="row.index" class="emp-wf__batch-row">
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
import { computed, onMounted, reactive, ref, watch } from 'vue'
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

const formValues = reactive<Record<string, unknown>>({})
const freeMessage = ref('')
const multiTurnEnabled = ref(false)
const activeConversationId = ref('')
const formError = ref('')
const running = ref(false)
const uploadingField = ref('')
const lastResult = ref<EmployeeWorkflowRunResult | null>(null)
const lastElapsedMs = ref<number | null>(null)

const batchText = ref('')
const batchError = ref('')
const batchRunning = ref(false)
const batchProgress = reactive({ done: 0, total: 0 })
const batchResults = ref<BatchRunRowResult[]>([])

const selectedApp = computed(() => apps.value.find((item) => item.workflowId === selectedId.value) || null)

function handleAuthFailure(err: unknown, fallback: string): string {
  if (err instanceof EmployeePortalError && err.status === 401) {
    emit('expired', err.message)
  }
  return err instanceof Error ? err.message : fallback
}

async function loadApps() {
  loading.value = true
  loadError.value = ''
  try {
    const token = await props.getToken()
    const list = await listEmployeeWorkflowApps(token)
    apps.value = Array.isArray(list) ? list : []
    if (props.initialWorkflowId && apps.value.some((a) => a.workflowId === props.initialWorkflowId)) {
      selectedId.value = props.initialWorkflowId
    } else if (!apps.value.some((a) => a.workflowId === selectedId.value)) {
      selectedId.value = apps.value[0]?.workflowId || ''
    }
    resetForm()
  } catch (err) {
    loadError.value = handleAuthFailure(err, '加载工作流应用失败')
  } finally {
    loading.value = false
  }
}

function formText(fieldName: string): string {
  const val = formValues[fieldName]
  if (val === undefined || val === null) return ''
  return typeof val === 'string' ? val : String(val)
}

function startNewConversation() {
  activeConversationId.value = ''
  lastResult.value = null
}

function selectApp(workflowId: string) {
  selectedId.value = workflowId
  activeConversationId.value = ''
  lastResult.value = null
  lastElapsedMs.value = null
  batchResults.value = []
  batchError.value = ''
  resetForm()
}

function resetForm() {
  Object.keys(formValues).forEach((k) => delete formValues[k])
  formError.value = ''
  freeMessage.value = ''
  const app = selectedApp.value
  if (!app) return
  for (const field of app.fields || []) {
    if (field.defaultValue !== undefined && field.defaultValue !== null) {
      formValues[field.name] = field.defaultValue
    } else if (field.type === 'boolean') {
      formValues[field.name] = false
    } else {
      formValues[field.name] = ''
    }
  }
}

watch(() => props.initialWorkflowId, (wfId) => {
  if (wfId && apps.value.some((a) => a.workflowId === wfId)) {
    selectApp(wfId)
  }
})

function coerceInputs(app: EmployeeWorkflowApp, raw: Record<string, unknown>): Record<string, unknown> {
  const out: Record<string, unknown> = {}
  for (const field of app.fields || []) {
    const val = raw[field.name]
    if (field.required && (val === undefined || val === null || val === '')) {
      throw new Error(`请填写必填项：${field.name}`)
    }
    if (val === undefined || val === null || val === '') continue
    if (field.type === 'object' || field.type === 'array') {
      if (typeof val === 'string') {
        try {
          out[field.name] = JSON.parse(val)
        } catch {
          throw new Error(`字段「${field.name}」不是合法的 JSON`)
        }
      } else {
        out[field.name] = val
      }
    } else if (field.type === 'number' || field.type === 'integer') {
      const n = Number(val)
      if (Number.isNaN(n)) throw new Error(`字段「${field.name}」必须是数字`)
      out[field.name] = field.type === 'integer' ? Math.trunc(n) : n
    } else if (field.type === 'boolean') {
      out[field.name] = val === true || val === 'true' || val === '1'
    } else {
      out[field.name] = val
    }
  }
  return out
}

function pickMessage(app: EmployeeWorkflowApp, inputs: Record<string, unknown>): string | undefined {
  if (!app.fields?.length) {
    return freeMessage.value.trim() || undefined
  }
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
  if (!file || !selectedApp.value) return
  uploadingField.value = fieldName
  formError.value = ''
  try {
    const token = await props.getToken()
    const uploaded = await uploadEmployeeWorkflowFile(token, selectedApp.value.workflowId, file)
    formValues[fieldName] = uploaded.fileRef
  } catch (err) {
    formError.value = handleAuthFailure(err, '文件上传失败')
  } finally {
    uploadingField.value = ''
  }
}

async function handleRun() {
  if (running.value || !selectedApp.value) return
  formError.value = ''
  let inputs: Record<string, unknown> = {}
  try {
    inputs = selectedApp.value.fields?.length ? coerceInputs(selectedApp.value, formValues) : {}
  } catch (err) {
    formError.value = err instanceof Error ? err.message : '输入校验失败'
    return
  }
  const message = pickMessage(selectedApp.value, inputs)
  running.value = true
  lastResult.value = null
  const started = Date.now()
  try {
    const token = await props.getToken()
    let conversationId: string | undefined
    if (multiTurnEnabled.value) {
      if (!activeConversationId.value) {
        activeConversationId.value = `conv_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 10)}`
      }
      conversationId = activeConversationId.value
    }
    const result = await runEmployeeWorkflowApp(token, selectedApp.value.workflowId, { inputs, message, conversationId })
    if (result.conversationId) {
      activeConversationId.value = result.conversationId
    }
    lastResult.value = result
    lastElapsedMs.value = Math.max(0, Date.now() - started)
  } catch (err) {
    const msg = handleAuthFailure(err, '运行失败')
    lastResult.value = { success: false, status: 'FAILED', errorMessage: msg }
    lastElapsedMs.value = Math.max(0, Date.now() - started)
  } finally {
    running.value = false
  }
}

function fillBatchTemplate() {
  const app = selectedApp.value
  if (!app || !app.fields?.length) {
    batchText.value = 'message\n"示例问题 1"\n"示例问题 2"'
    return
  }
  const headers = app.fields.map((f) => f.name)
  const row1 = app.fields.map((f) => (f.type === 'number' || f.type === 'integer' ? '1' : `示例_${f.name}_1`))
  batchText.value = `${headers.join(',')}\n${row1.join(',')}`
}

async function handleRunBatch() {
  const app = selectedApp.value
  if (!app || batchRunning.value) return
  batchError.value = ''
  let parsed
  try {
    parsed = parseBatchDataset(batchText.value)
  } catch (err) {
    batchError.value = err instanceof Error ? err.message : '数据格式无效'
    return
  }
  batchRunning.value = true
  batchProgress.done = 0
  batchProgress.total = parsed.rows.length
  batchResults.value = []
  try {
    const token = await props.getToken()
    batchResults.value = await runBatchRows(
      parsed.rows,
      async (row) => {
        const inputs = app.fields?.length ? coerceInputs(app, row) : row
        const msg = pickMessage(app, inputs) || (typeof row.message === 'string' ? row.message : undefined)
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
        onProgress: (done, total) => {
          batchProgress.done = done
          batchProgress.total = total
        },
      },
    )
  } catch (err) {
    batchError.value = handleAuthFailure(err, '批量运行失败')
  } finally {
    batchRunning.value = false
  }
}

function downloadBatchCsv() {
  if (!batchResults.value.length) return
  const blob = new Blob([exportBatchResultsCsv(batchResults.value)], { type: 'text/csv;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `${selectedApp.value?.workflowId || 'workflow'}-batch-results.csv`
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

.emp-wf__native-file {
  display: none;
}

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
