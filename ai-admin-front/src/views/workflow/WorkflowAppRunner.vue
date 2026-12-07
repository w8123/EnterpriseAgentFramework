<template>
  <div class="wf-app-page">
    <header class="wf-app-header">
      <div class="wf-app-header-left">
        <el-button text :icon="ArrowLeft" @click="goBack">返回列表</el-button>
        <div class="wf-app-title-block">
          <div class="wf-app-title-row">
            <h1>{{ displayName }}</h1>
            <el-tag size="small" :type="activeVersion ? 'success' : 'warning'" effect="plain">
              {{ activeVersion ? `已发布 ${activeVersion.version}` : '草稿（未发布）' }}
            </el-tag>
            <el-tag v-if="workingCopy?.projectCode" size="small" type="info" effect="plain">
              {{ workingCopy.projectCode }}
            </el-tag>
          </div>
          <p v-if="workingCopy?.description" class="wf-app-desc">{{ workingCopy.description }}</p>
        </div>
      </div>

      <div class="wf-app-header-actions">
        <el-segmented
          v-if="activeVersion"
          v-model="targetSource"
          size="small"
          :options="targetSourceOptions"
        />
        <el-button :icon="Edit" @click="openStudio">打开编排 Studio</el-button>
        <el-tooltip
          content="复制员工个人页直达链接（需已发布且在对外 API 中开启开关；员工无需管理员账号，通过业务系统会话直接打开运行）"
          placement="bottom"
        >
          <el-button :icon="Link" @click="copyEmployeePortalLink">复制员工直达链接</el-button>
        </el-tooltip>
        <el-button :icon="Connection" @click="externalApiDrawerOpen = true">对外 API</el-button>
      </div>
    </header>

    <div v-if="loading" class="wf-app-loading">
      <el-skeleton :rows="6" animated />
    </div>

    <div v-else-if="loadError" class="wf-app-error">
      <LiquidGlassNotice type="error" :title="loadError" source="backdrop" />
      <div class="wf-app-error-actions">
        <LiquidGlassButton size="small" @click="loadWorkflow">重新加载</LiquidGlassButton>
      </div>
    </div>

    <template v-else-if="workingCopy">
      <LiquidGlassNotice
        v-if="!activeVersion"
        type="warning"
        source="backdrop"
        title="该工作流尚未发布正式版本，当前将基于工作副本草稿在沙箱中试运行；发布后可在此直接运行已发布版本。"
      />

      <LiquidGlassTabs v-model="activeTab" class="wf-app-tabs">
        <!-- Tab 1: 单次表单运行 -->
        <el-tab-pane label="单次表单运行" name="single">
          <div class="wf-app-single-grid">
            <LiquidGlassCard class="wf-app-panel">
              <div class="wf-app-panel-head">
                <div>
                  <h2>输入参数</h2>
                  <p>{{ inputFields.length ? `共 ${inputFields.length} 个输入字段` : '当前流程未声明结构化字段，可直接输入消息运行' }}</p>
                </div>
                <el-button text size="small" :disabled="running" @click="resetFormValues">重置</el-button>
              </div>

              <el-form label-position="top" class="wf-app-form" @submit.prevent="handleSingleRun">
                <template v-if="inputFields.length">
                  <el-form-item
                    v-for="field in inputFields"
                    :key="field.name"
                    :required="field.required"
                  >
                    <template #label>
                      <span class="wf-app-field-label">
                        <strong>{{ field.name }}</strong>
                        <span v-if="field.description" class="wf-app-field-desc">{{ field.description }}</span>
                      </span>
                    </template>

                    <WorkflowFileFieldInput
                      v-if="field.type === 'file'"
                      :model-value="String(formValues[field.name] ?? '')"
                      :disabled="running"
                      :placeholder="field.description || `上传文件或粘贴链接（${field.name}）`"
                      @update:model-value="formValues[field.name] = $event"
                    />

                    <el-switch
                      v-else-if="field.type === 'boolean'"
                      :model-value="Boolean(formValues[field.name])"
                      :disabled="running"
                      @update:model-value="formValues[field.name] = Boolean($event)"
                    />

                    <el-select
                      v-else-if="field.options && field.options.length"
                      v-model="formValues[field.name]"
                      :disabled="running"
                      clearable
                      style="width: 100%"
                      :placeholder="`请选择 ${field.name}`"
                    >
                      <el-option
                        v-for="opt in field.options"
                        :key="String(opt.value)"
                        :label="opt.label"
                        :value="opt.value"
                      />
                    </el-select>

                    <el-input-number
                      v-else-if="field.type === 'number' || field.type === 'integer'"
                      :model-value="toNumericModel(formValues[field.name])"
                      :step="field.type === 'integer' ? 1 : 0.1"
                      :precision="field.type === 'integer' ? 0 : undefined"
                      :disabled="running"
                      style="width: 100%"
                      @update:model-value="formValues[field.name] = $event ?? ''"
                    />

                    <el-input
                      v-else-if="field.type === 'object' || field.type === 'array'"
                      v-model="formValues[field.name]"
                      type="textarea"
                      :rows="3"
                      :disabled="running"
                      :placeholder="field.type === 'array' ? '输入合法 JSON 数组，如 [1, 2]' : '输入合法 JSON 对象，如 {&quot;key&quot;:&quot;value&quot;}'"
                    />

                    <el-input
                      v-else
                      v-model="formValues[field.name]"
                      type="textarea"
                      :autosize="{ minRows: 2, maxRows: 6 }"
                      :disabled="running"
                      :placeholder="field.description || `请输入 ${field.name}`"
                    />
                  </el-form-item>
                </template>

                <el-form-item v-else label="输入消息">
                  <el-input
                    v-model="freeMessage"
                    type="textarea"
                    :rows="4"
                    :disabled="running"
                    placeholder="输入要执行的任务或问题…"
                  />
                </el-form-item>

                <div class="wf-app-submit-row">
                  <el-button
                    type="primary"
                    :icon="VideoPlay"
                    :loading="running"
                    native-type="submit"
                  >
                    {{ running ? '正在运行…' : '运行工作流' }}
                  </el-button>
                </div>
              </el-form>
            </LiquidGlassCard>

            <LiquidGlassCard class="wf-app-panel wf-app-result-panel">
              <div class="wf-app-panel-head">
                <div>
                  <h2>运行结果</h2>
                  <p v-if="lastRunMeta">
                    耗时 {{ lastRunMeta.elapsedMs }} ms · {{ lastRunResult?.steps?.length || 0 }} 个步骤
                    <template v-if="lastRunResult?.traceId"> · Trace {{ lastRunResult.traceId.slice(0, 14) }}…</template>
                  </p>
                  <p v-else>填写左侧输入并点击运行，结果与节点链路会显示在这里</p>
                </div>
                <div v-if="lastRunResult" class="wf-app-result-actions">
                  <el-tag
                    size="small"
                    :type="lastRunResult.success ? 'success' : 'danger'"
                    effect="plain"
                  >
                    {{ lastRunResult.status || (lastRunResult.success ? 'COMPLETED' : 'FAILED') }}
                  </el-tag>
                  <el-button
                    v-if="lastRunResult.answer"
                    size="small"
                    text
                    @click="copyText(lastRunResult.answer, '运行回答')"
                  >
                    复制回答
                  </el-button>
                  <el-button
                    v-if="lastRunResult.traceId"
                    size="small"
                    text
                    @click="copyText(lastRunResult.traceId, 'Trace ID')"
                  >
                    复制 Trace
                  </el-button>
                </div>
              </div>

              <el-empty
                v-if="!lastRunResult && !running"
                :image-size="72"
                description="等待首次运行"
              />

              <el-skeleton v-else-if="running" :rows="5" animated />

              <div v-else-if="lastRunResult" class="wf-app-result-body">
                <LiquidGlassNotice
                  v-if="!lastRunResult.success"
                  type="error"
                  source="backdrop"
                  :title="lastRunResult.errorMessage || lastRunResult.errorCode || '工作流执行失败'"
                />

                <div v-if="lastRunResult.answer" class="wf-app-answer-box">
                  <pre class="wf-app-answer-pre">{{ lastRunResult.answer }}</pre>
                </div>

                <el-collapse v-model="resultSections" class="wf-app-collapse">
                  <el-collapse-item
                    v-if="lastRunResult.steps?.length"
                    name="steps"
                    :title="`节点执行步骤（${lastRunResult.steps.length}）`"
                  >
                    <WorkflowTraceWaterfall :steps="lastRunResult.steps" compact />
                    <div
                      v-if="lastRunResult.steps.some((step) => step.errorMessage)"
                      class="wf-app-step-errors"
                    >
                      <p
                        v-for="(step, idx) in lastRunResult.steps.filter((s) => s.errorMessage)"
                        :key="`err-${step.nodeId}-${idx}`"
                        class="wf-app-step-err"
                      >
                        <strong>{{ step.nodeName || step.nodeId }}：</strong>{{ step.errorMessage }}
                      </p>
                    </div>
                  </el-collapse-item>

                  <el-collapse-item
                    v-if="lastRunResult.stateSnapshot"
                    name="state"
                    title="结构化状态快照（JSON）"
                  >
                    <StudioJsonTree :value="lastRunResult.stateSnapshot" :initial-expand-depth="1" />
                  </el-collapse-item>
                </el-collapse>
              </div>
            </LiquidGlassCard>
          </div>
        </el-tab-pane>

        <!-- Tab 2: 批量运行 (CSV / JSON) -->
        <el-tab-pane label="批量运行（CSV / JSON）" name="batch">
          <LiquidGlassCard class="wf-app-panel">
            <div class="wf-app-panel-head">
              <div>
                <h2>数据集批量执行</h2>
                <p>上传本地 CSV / JSON 文件或直接粘贴数据，按行并发执行并导出结果 CSV</p>
              </div>
              <div class="wf-app-batch-toolbar">
                <label class="wf-app-upload-btn" :class="{ 'is-disabled': batchRunning }">
                  <span>上传 CSV / JSON 文件</span>
                  <input
                    type="file"
                    accept=".csv,.json,.txt,text/csv,application/json"
                    class="wf-app-native-file"
                    :disabled="batchRunning"
                    @change="handleBatchFileUpload"
                  />
                </label>
                <el-button size="small" :disabled="batchRunning" @click="fillBatchTemplate">
                  生成示例模板
                </el-button>
                <div class="wf-app-concurrency">
                  <span>并发数</span>
                  <el-input-number
                    v-model="batchConcurrency"
                    :min="1"
                    :max="5"
                    size="small"
                    :disabled="batchRunning"
                  />
                </div>
              </div>
            </div>

            <el-input
              v-model="batchDatasetText"
              type="textarea"
              :rows="6"
              :disabled="batchRunning"
              placeholder='粘贴 CSV（含表头）或 JSON 数组，例如 [{"question":"退货政策是什么？"},{"question":"保修多久？"}]'
            />

            <div class="wf-app-batch-actions">
              <el-button
                type="primary"
                :icon="VideoPlay"
                :loading="batchRunning"
                :disabled="!batchDatasetText.trim()"
                @click="handleStartBatch"
              >
                {{ batchRunning ? `执行中 (${batchProgress.done}/${batchProgress.total})` : '开始批量运行' }}
              </el-button>
              <el-button
                v-if="batchRunning"
                type="danger"
                plain
                @click="handleStopBatch"
              >
                中止运行
              </el-button>
              <el-button
                :icon="Download"
                :disabled="!batchResults.length"
                @click="handleExportBatchCsv"
              >
                导出结果 CSV
              </el-button>
              <el-button
                v-if="batchResults.length && !batchRunning"
                text
                @click="batchResults = []"
              >
                清空结果
              </el-button>
            </div>

            <div v-if="batchRunning || batchResults.length" class="wf-app-batch-progress">
              <div class="wf-app-batch-stats">
                <span>进度：{{ batchProgress.done }} / {{ batchProgress.total }}</span>
                <span class="is-ok">成功：{{ batchSuccessCount }}</span>
                <span class="is-fail">失败：{{ batchFailCount }}</span>
                <span v-if="batchAborted" class="is-warn">已中止</span>
              </div>
              <el-progress
                :percentage="batchPercent"
                :status="batchFailCount > 0 && !batchRunning ? 'warning' : (batchPercent === 100 ? 'success' : undefined)"
              />
            </div>

            <el-table
              v-if="batchResults.length"
              :data="batchResults"
              size="small"
              stripe
              class="wf-app-batch-table"
            >
              <el-table-column type="expand">
                <template #default="{ row }">
                  <div class="wf-app-batch-expand">
                    <div>
                      <strong>输入参数：</strong>
                      <StudioJsonTree :value="row.input" compact :initial-expand-depth="1" />
                    </div>
                    <div>
                      <strong>输出回答 / 错误：</strong>
                      <pre class="wf-app-answer-pre">{{ row.success ? row.answer : (row.error || row.status) }}</pre>
                    </div>
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="#" width="60">
                <template #default="{ row }">{{ row.index + 1 }}</template>
              </el-table-column>
              <el-table-column label="状态" width="110">
                <template #default="{ row }">
                  <el-tag size="small" :type="row.success ? 'success' : 'danger'" effect="plain">
                    {{ row.success ? '成功' : '失败' }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="耗时" width="90">
                <template #default="{ row }">{{ row.elapsedMs }} ms</template>
              </el-table-column>
              <el-table-column label="输入摘要" min-width="180" show-overflow-tooltip>
                <template #default="{ row }">{{ JSON.stringify(row.input) }}</template>
              </el-table-column>
              <el-table-column label="结果摘要" min-width="240" show-overflow-tooltip>
                <template #default="{ row }">{{ row.success ? row.answer : (row.error || row.status) }}</template>
              </el-table-column>
            </el-table>
          </LiquidGlassCard>
        </el-tab-pane>
      </LiquidGlassTabs>

      <WorkflowStudioExternalApiDrawer
        v-model:open="externalApiDrawerOpen"
        :workflow-id="workflowId"
        :workflow-name="displayName"
        :can-manage="canPublish"
        :sample-inputs="sampleInputsMap"
      />
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ArrowLeft, Connection, Download, Edit, Link, VideoPlay } from '@element-plus/icons-vue'
import {
  LiquidGlassButton,
  LiquidGlassCard,
  LiquidGlassNotice,
  LiquidGlassTabs,
} from '@/components/common/liquid-glass'
import StudioJsonTree from './studio-canvas/StudioJsonTree.vue'
import WorkflowTraceWaterfall from './studio-canvas/WorkflowTraceWaterfall.vue'
import WorkflowFileFieldInput from './components/WorkflowFileFieldInput.vue'
import WorkflowStudioExternalApiDrawer from './studio-overlays/WorkflowStudioExternalApiDrawer.vue'
import {
  debugWorkflowRun,
  getWorkflowWorkingCopy,
  listWorkflowVersions,
} from '@/api/workflow'
import type {
  WorkflowDebugRunResult,
  WorkflowVersion,
  WorkflowWorkingCopyState,
} from '@/types/workflow'
import {
  exportBatchResultsCsv,
  parseBatchDataset,
  runBatchRows,
  type BatchRunRowResult,
} from '@/utils/workflowBatchRunner'
import {
  PLATFORM_PERMISSION_WORKFLOW_PUBLISH,
  hasPlatformPermission,
  hasPlatformResourcePermission,
} from '@/auth/platformAccess'
import { platformSessionUser } from '@/auth/platformSession'

interface RunnerInputField {
  name: string
  type: string
  required: boolean
  description?: string
  defaultValue?: unknown
  options?: Array<{ label: string; value: string | number | boolean }>
}

const route = useRoute()
const router = useRouter()

const workflowId = computed(() => String(route.params.workflowId || ''))
const loading = ref(false)
const loadError = ref('')
const workingCopy = ref<WorkflowWorkingCopyState | null>(null)
const versions = ref<WorkflowVersion[]>([])
const targetSource = ref<'published' | 'draft'>('published')
const activeTab = ref<'single' | 'batch'>('single')
const externalApiDrawerOpen = ref(false)

const formValues = reactive<Record<string, unknown>>({})
const freeMessage = ref('')
const running = ref(false)
const lastRunResult = ref<WorkflowDebugRunResult | null>(null)
const lastRunMeta = ref<{ elapsedMs: number } | null>(null)
const resultSections = ref<string[]>(['steps'])

const batchDatasetText = ref('')
const batchConcurrency = ref(3)
const batchRunning = ref(false)
const batchAborted = ref(false)
const batchProgress = reactive({ done: 0, total: 0 })
const batchResults = ref<BatchRunRowResult[]>([])
let batchAbortController: AbortController | null = null

const targetSourceOptions = [
  { label: '已发布版本', value: 'published' },
  { label: '当前草稿', value: 'draft' },
]

const activeVersion = computed<WorkflowVersion | null>(() => {
  const active = versions.value.find((v) => String(v.status || '').toUpperCase() === 'ACTIVE')
  return active || null
})

const displayName = computed(
  () => workingCopy.value?.name || workingCopy.value?.keySlug || workflowId.value || 'Workflow 运行页',
)

const canPublish = computed(() => {
  const user = platformSessionUser.value
  const projectCode = workingCopy.value?.projectCode
  if (projectCode) {
    return hasPlatformResourcePermission(
      user?.permissionGrants,
      PLATFORM_PERMISSION_WORKFLOW_PUBLISH,
      'PROJECT',
      undefined,
      projectCode,
    )
  }
  return hasPlatformPermission(user?.permissions, PLATFORM_PERMISSION_WORKFLOW_PUBLISH)
})

const effectiveGraphSpecJson = computed(() => {
  if (targetSource.value === 'published' && activeVersion.value?.graphSpecSnapshotJson) {
    return activeVersion.value.graphSpecSnapshotJson
  }
  return workingCopy.value?.graphSpecJson || ''
})

const inputFields = computed<RunnerInputField[]>(() => extractInputFields(effectiveGraphSpecJson.value))

const sampleInputsMap = computed<Record<string, unknown>>(() => {
  const sample: Record<string, unknown> = {}
  for (const field of inputFields.value) {
    if (field.defaultValue !== undefined && field.defaultValue !== '') {
      sample[field.name] = field.defaultValue
    } else if (field.type === 'number' || field.type === 'integer') {
      sample[field.name] = 1
    } else if (field.type === 'boolean') {
      sample[field.name] = true
    } else if (field.type === 'file') {
      sample[field.name] = 'https://example.com/sample.pdf'
    } else {
      sample[field.name] = ''
    }
  }
  return sample
})

const batchSuccessCount = computed(() => batchResults.value.filter((r) => r.success).length)
const batchFailCount = computed(() => batchResults.value.filter((r) => !r.success).length)
const batchPercent = computed(() => (
  batchProgress.total > 0 ? Math.min(100, Math.round((batchProgress.done / batchProgress.total) * 100)) : 0
))

watch(workflowId, () => {
  void loadWorkflow()
}, { immediate: true })

watch(inputFields, () => {
  resetFormValues()
}, { immediate: true })

onBeforeUnmount(() => {
  batchAbortController?.abort()
})

function extractInputFields(graphSpecJson: string): RunnerInputField[] {
  if (!graphSpecJson) return []
  try {
    const parsed = JSON.parse(graphSpecJson) as { nodes?: Array<Record<string, unknown>> }
    const nodes = Array.isArray(parsed?.nodes) ? parsed.nodes : []
    const fields: RunnerInputField[] = []
    for (const node of nodes) {
      if (String(node?.type || '').toUpperCase() !== 'USER_INPUT') continue
      const cfg = (node.config && typeof node.config === 'object' ? node.config : {}) as Record<string, unknown>
      const nested = (cfg.userInputConfig && typeof cfg.userInputConfig === 'object'
        ? cfg.userInputConfig : {}) as Record<string, unknown>
      const rawFields = Array.isArray(nested.fields)
        ? nested.fields
        : (Array.isArray(cfg.fields) ? cfg.fields : [])
      for (const item of rawFields) {
        if (!item || typeof item !== 'object') continue
        const rec = item as Record<string, unknown>
        const name = String(rec.name || rec.key || '').trim()
        if (!name) continue
        const options = Array.isArray(rec.options)
          ? rec.options
            .filter((o) => o && typeof o === 'object')
            .map((o) => {
              const opt = o as Record<string, unknown>
              return {
                label: String(opt.label ?? opt.value ?? ''),
                value: (opt.value ?? opt.label ?? '') as string | number | boolean,
              }
            })
          : undefined
        fields.push({
          name,
          type: String(rec.type || 'string').toLowerCase(),
          required: Boolean(rec.required),
          description: rec.description ? String(rec.description) : undefined,
          defaultValue: rec.defaultValue,
          options: options && options.length ? options : undefined,
        })
      }
    }
    return fields
  } catch {
    return []
  }
}

async function loadWorkflow() {
  if (!workflowId.value) return
  loading.value = true
  loadError.value = ''
  try {
    const [wcRes, verRes] = await Promise.all([
      getWorkflowWorkingCopy(workflowId.value),
      listWorkflowVersions(workflowId.value).catch(() => ({ data: [] as WorkflowVersion[] })),
    ])
    workingCopy.value = wcRes.data
    versions.value = Array.isArray(verRes.data) ? verRes.data : []
    targetSource.value = activeVersion.value ? 'published' : 'draft'
  } catch (err) {
    loadError.value = err instanceof Error ? err.message : '加载工作流失败'
  } finally {
    loading.value = false
  }
}

function resetFormValues() {
  Object.keys(formValues).forEach((k) => delete formValues[k])
  for (const field of inputFields.value) {
    if (field.defaultValue !== undefined && field.defaultValue !== null) {
      formValues[field.name] = field.defaultValue
    } else if (field.type === 'boolean') {
      formValues[field.name] = false
    } else {
      formValues[field.name] = ''
    }
  }
  freeMessage.value = ''
}

function toNumericModel(val: unknown): number | undefined {
  if (typeof val === 'number' && !Number.isNaN(val)) return val
  if (typeof val === 'string' && val.trim() !== '') {
    const n = Number(val)
    return Number.isNaN(n) ? undefined : n
  }
  return undefined
}

function coerceInputParams(rawValues: Record<string, unknown>): Record<string, unknown> {
  const out: Record<string, unknown> = {}
  for (const field of inputFields.value) {
    const raw = rawValues[field.name]
    if (field.required && (raw === undefined || raw === null || raw === '')) {
      throw new Error(`请填写必填字段：${field.name}`)
    }
    if (raw === undefined || raw === null || raw === '') continue
    if (field.type === 'object' || field.type === 'array') {
      if (typeof raw === 'string') {
        try {
          out[field.name] = JSON.parse(raw)
        } catch {
          throw new Error(`字段「${field.name}」不是合法的 JSON`)
        }
      } else {
        out[field.name] = raw
      }
    } else if (field.type === 'number' || field.type === 'integer') {
      const n = Number(raw)
      if (Number.isNaN(n)) {
        throw new Error(`字段「${field.name}」必须是数字`)
      }
      out[field.name] = field.type === 'integer' ? Math.trunc(n) : n
    } else if (field.type === 'boolean') {
      out[field.name] = raw === true || raw === 'true' || raw === '1'
    } else {
      out[field.name] = raw
    }
  }
  return out
}

function resolvePrimaryMessage(params: Record<string, unknown>): string {
  if (!inputFields.value.length) return freeMessage.value.trim()
  for (const key of ['question', 'query', 'message', 'input', 'prompt']) {
    const val = params[key]
    if (typeof val === 'string' && val.trim()) return val.trim()
  }
  const firstTextField = inputFields.value.find((f) => f.type === 'string' && typeof params[f.name] === 'string')
  if (firstTextField) return String(params[firstTextField.name] || '')
  return ''
}

async function executeOnce(params: Record<string, unknown>, message: string): Promise<WorkflowDebugRunResult> {
  if (!workingCopy.value) throw new Error('工作流未加载')
  const { data } = await debugWorkflowRun({
    workflowId: workflowId.value,
    workflowKeySlug: workingCopy.value.keySlug || undefined,
    workflowName: workingCopy.value.name || undefined,
    workflowKind: workingCopy.value.workflowKind || undefined,
    projectCode: workingCopy.value.projectCode || undefined,
    executionEngine: workingCopy.value.executionEngine || undefined,
    modelInstanceId: workingCopy.value.defaultModelInstanceId || undefined,
    graphSpecJson: effectiveGraphSpecJson.value,
    inputParams: params,
    message,
  })
  return data
}

async function handleSingleRun() {
  if (running.value) return
  let params: Record<string, unknown> = {}
  try {
    params = inputFields.value.length ? coerceInputParams(formValues) : {}
  } catch (err) {
    ElMessage.warning(err instanceof Error ? err.message : '输入校验失败')
    return
  }
  const message = resolvePrimaryMessage(params)
  running.value = true
  lastRunResult.value = null
  const started = Date.now()
  try {
    const res = await executeOnce(params, message)
    lastRunResult.value = res
    lastRunMeta.value = { elapsedMs: Math.max(0, Date.now() - started) }
    if (!res.success) {
      ElMessage.error(res.errorMessage || '工作流运行失败')
    }
  } catch (err) {
    const msg = err instanceof Error ? err.message : '运行请求失败'
    lastRunResult.value = {
      runId: '',
      success: false,
      status: 'FAILED',
      steps: [],
      errorMessage: msg,
    }
    lastRunMeta.value = { elapsedMs: Math.max(0, Date.now() - started) }
    ElMessage.error(msg)
  } finally {
    running.value = false
  }
}

function fillBatchTemplate() {
  if (!inputFields.value.length) {
    batchDatasetText.value = 'message\n"示例问题 1"\n"示例问题 2"'
    return
  }
  const headers = inputFields.value.map((f) => f.name)
  const row1 = inputFields.value.map((f) => {
    if (f.type === 'number' || f.type === 'integer') return '1'
    if (f.type === 'boolean') return 'true'
    if (f.type === 'file') return 'https://example.com/doc1.pdf'
    return `示例_${f.name}_1`
  })
  const row2 = inputFields.value.map((f) => {
    if (f.type === 'number' || f.type === 'integer') return '2'
    if (f.type === 'boolean') return 'false'
    if (f.type === 'file') return 'https://example.com/doc2.pdf'
    return `示例_${f.name}_2`
  })
  batchDatasetText.value = [headers.join(','), row1.join(','), row2.join(',')].join('\n')
}

function handleBatchFileUpload(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  if (file.size > 4 * 1024 * 1024) {
    ElMessage.warning('批量数据文件不能超过 4MB')
    return
  }
  const reader = new FileReader()
  reader.onload = () => {
    if (typeof reader.result === 'string') {
      batchDatasetText.value = reader.result
      ElMessage.success(`已载入数据文件：${file.name}`)
    }
  }
  reader.onerror = () => ElMessage.error(`读取文件「${file.name}」失败`)
  reader.readAsText(file, 'utf-8')
}

async function handleStartBatch() {
  if (batchRunning.value) return
  let parsed
  try {
    parsed = parseBatchDataset(batchDatasetText.value)
  } catch (err) {
    ElMessage.warning(err instanceof Error ? err.message : '数据集格式不正确')
    return
  }

  batchRunning.value = true
  batchAborted.value = false
  batchResults.value = []
  batchProgress.done = 0
  batchProgress.total = parsed.rows.length
  batchAbortController = new AbortController()

  try {
    const finalResults = await runBatchRows(
      parsed.rows,
      async (row) => {
        const msg = typeof row.message === 'string' && row.message.trim()
          ? row.message.trim()
          : resolvePrimaryMessage(row)
        const res = await executeOnce(row, msg)
        return {
          success: res.success,
          status: res.status,
          answer: res.answer || '',
          error: res.errorMessage || res.errorCode,
        }
      },
      {
        maxConcurrency: batchConcurrency.value,
        signal: batchAbortController.signal,
        onProgress: (done, total, latest) => {
          batchProgress.done = done
          batchProgress.total = total
          batchResults.value = [...batchResults.value, latest].sort((a, b) => a.index - b.index)
        },
      },
    )
    batchResults.value = finalResults
    if (batchAbortController.signal.aborted) {
      ElMessage.info(`已中止批量运行，已完成 ${finalResults.length}/${parsed.rows.length} 条`)
    } else {
      ElMessage.success(`批量运行完成：成功 ${batchSuccessCount.value}/${finalResults.length}`)
    }
  } finally {
    batchRunning.value = false
    batchAbortController = null
  }
}

function handleStopBatch() {
  if (!batchAbortController) return
  batchAborted.value = true
  batchAbortController.abort()
}

function handleExportBatchCsv() {
  if (!batchResults.value.length) return
  const csv = '\uFEFF' + exportBatchResultsCsv(batchResults.value)
  const blob = new Blob([csv], { type: 'text/csv;charset=utf-8;' })
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = `${workingCopy.value?.keySlug || workflowId.value}-batch-results.csv`
  anchor.click()
  URL.revokeObjectURL(url)
}

async function copyText(text: string, label: string) {
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success(`已复制${label}`)
  } catch {
    ElMessage.warning('浏览器未授权剪贴板写入')
  }
}

function copyEmployeePortalLink() {
  const origin = typeof window !== 'undefined' && window.location?.origin ? window.location.origin : ''
  const url = `${origin}/my/ai-tools?tab=workflows&workflowId=${encodeURIComponent(workflowId.value)}`
  void copyText(url, '员工直达链接')
}

function goBack() {
  void router.push('/workflows')
}

function openStudio() {
  void router.push(`/workflows/${encodeURIComponent(workflowId.value)}/studio`)
}
</script>

<style scoped lang="scss">
.wf-app-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 20px 24px 28px;
  min-height: 100%;
  color: var(--el-text-color-primary);
}

.wf-app-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 14px;
}

.wf-app-header-left {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  min-width: 0;
}

.wf-app-title-block {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.wf-app-title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.wf-app-title-row h1 {
  margin: 0;
  font-size: 20px;
  font-weight: 600;
  line-height: 1.3;
}

.wf-app-desc {
  margin: 0;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.wf-app-header-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.wf-app-single-grid {
  display: grid;
  grid-template-columns: minmax(320px, 440px) minmax(0, 1fr);
  gap: 16px;
  align-items: start;
}

@media (max-width: 960px) {
  .wf-app-single-grid {
    grid-template-columns: 1fr;
  }
}

.wf-app-panel {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 18px 20px;
}

.wf-app-panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
}

.wf-app-panel-head h2 {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
}

.wf-app-panel-head p {
  margin: 3px 0 0;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.wf-app-field-label {
  display: inline-flex;
  align-items: baseline;
  gap: 8px;
}

.wf-app-field-desc {
  font-size: 12px;
  font-weight: 400;
  color: var(--el-text-color-secondary);
}

.wf-app-submit-row {
  margin-top: 8px;
}

.wf-app-result-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.wf-app-result-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.wf-app-answer-box {
  padding: 14px 16px;
  border-radius: 10px;
  border: 1px solid var(--el-border-color-lighter);
  background: var(--el-fill-color-lighter);
}

.wf-app-answer-pre {
  margin: 0;
  white-space: pre-wrap;
  word-break: break-word;
  font-family: inherit;
  font-size: 13px;
  line-height: 1.65;
  color: var(--el-text-color-primary);
}

.wf-app-step-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.wf-app-step-item {
  padding: 8px 10px;
  border-radius: 8px;
  border: 1px solid var(--el-border-color-lighter);
  background: var(--el-fill-color-blank);
}

.wf-app-step-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 12px;
}

.wf-app-step-idx,
.wf-app-step-ms {
  color: var(--el-text-color-secondary);
}

.wf-app-step-ms {
  margin-left: auto;
}

.wf-app-step-err {
  margin: 6px 0 0;
  font-size: 12px;
  color: var(--el-color-danger);
}

.wf-app-batch-toolbar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.wf-app-upload-btn {
  position: relative;
  display: inline-flex;
  align-items: center;
  padding: 5px 12px;
  border-radius: 8px;
  border: 1px solid var(--el-color-primary-light-5);
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
}

.wf-app-upload-btn.is-disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.wf-app-native-file {
  position: absolute;
  width: 1px;
  height: 1px;
  opacity: 0;
  pointer-events: none;
}

.wf-app-concurrency {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.wf-app-batch-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.wf-app-batch-progress {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.wf-app-batch-stats {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 14px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.wf-app-batch-stats .is-ok {
  color: var(--el-color-success);
}

.wf-app-batch-stats .is-fail {
  color: var(--el-color-danger);
}

.wf-app-batch-stats .is-warn {
  color: var(--el-color-warning);
}

.wf-app-batch-expand {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(260px, 1fr));
  gap: 12px;
  padding: 10px 14px;
}

.wf-app-error-actions {
  margin-top: 10px;
}
</style>
