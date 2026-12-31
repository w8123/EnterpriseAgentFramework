<template>
  <AppDrawer
    :model-value="modelValue"
    title="检查点、时间旅行与运行评估"
    description="步级检查点回溯、中间变量修补与分叉重跑、断点续跑及结构化评估反馈。"
    size="min(980px, 88vw)"
    append-to-body
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div class="tt-shell">
      <div class="tt-target-bar">
        <div class="tt-target-inputs">
          <el-tag v-if="effectiveProjectCode" size="small" effect="plain">
            项目：{{ effectiveProjectCode }}
          </el-tag>
          <el-input
            v-else
            v-model="manualProjectCode"
            size="small"
            class="tt-project-input"
            placeholder="输入项目编码 projectCode"
          />
          <el-input
            v-model="executionIdInput"
            size="small"
            clearable
            class="tt-exec-input"
            data-testid="tt-execution-id-input"
            placeholder="输入工作流运行 executionId（如 wfexec_...）"
            @keyup.enter="loadAll"
          />
          <el-button
            size="small"
            type="primary"
            :loading="loading"
            :disabled="!canQuery"
            data-testid="tt-load-btn"
            @click="loadAll"
          >
            加载检查点
          </el-button>
        </div>
        <div v-if="execution" class="tt-exec-summary">
          <el-tag size="small" :type="statusTagType(execution.status)">
            {{ execution.status === 'CANCELLING' ? '取消中' : execution.status === 'CANCELLED' ? '已取消' : execution.status }}
          </el-tag>
          <span v-if="execution.workflowCode || execution.workflowId">
            Workflow：<code>{{ execution.workflowCode || execution.workflowId }}</code>
          </span>
          <span v-if="execution.versionId">版本 #{{ execution.versionId }}</span>
          <el-button
            v-if="execution.traceId"
            link
            size="small"
            type="primary"
            @click="openTrace(execution.traceId)"
          >
            查看运行追踪 ({{ shortId(execution.traceId) }})
          </el-button>
        </div>
      </div>

      <LiquidGlassNotice
        v-if="forkedExecution"
        type="success"
        :title="`已生成分叉运行 ${forkedExecution.executionId}（状态：${forkedExecution.status}）`"
        :description="forkedExecution.answer || forkedExecution.errorMessage || '分叉执行已完成或停在目标断点，可切换查看新运行的检查点时间线。'"
      >
        <template #actions>
          <LiquidGlassButton size="small" @click="switchToForkedExecution">
            切换到分叉运行
          </LiquidGlassButton>
          <LiquidGlassButton
            v-if="forkedExecution.traceId"
            size="small"
            type="primary"
            @click="openTrace(forkedExecution.traceId)"
          >
            打开新运行详情
          </LiquidGlassButton>
        </template>
      </LiquidGlassNotice>

      <LiquidGlassNotice
        v-if="loadError"
        type="warning"
        :title="loadError"
        description="仅通过已发布项目工作流接口或 SDK 触发的受控执行持久化步级检查点（executionId）；请确认项目编码与 executionId 匹配。"
      />

      <LiquidGlassTabs v-model="activeTab" class="tt-tabs">
        <el-tab-pane :label="`步级检查点 (${checkpoints.length})`" name="checkpoints">
          <div v-if="!checkpoints.length && !loading" class="tt-empty">
            输入有效的 <code>executionId</code> 并点击「加载检查点」，即可查看每一步的变量快照、设置节点断点或分叉重跑。
          </div>

          <div v-else class="tt-checkpoint-grid">
            <section class="tt-timeline-pane">
              <div class="tt-pane-head">
                <strong>步骤时间线</strong>
                <el-button
                  v-if="canOperate && checkpoints.length"
                  size="small"
                  plain
                  :loading="recovering"
                  :disabled="!!recoveryBlock"
                  data-testid="tt-recover-btn"
                  @click="handleRecover"
                >
                  {{ recoveryBlock || '从所选检查点续跑' }}
                </el-button>
              </div>
              <div class="tt-step-list">
                <button
                  v-for="item in checkpoints"
                  :key="item.checkpointId"
                  type="button"
                  :class="['tt-step-card', { 'is-active': selectedCheckpointId === item.checkpointId }]"
                  @click="selectCheckpoint(item)"
                >
                  <div class="tt-step-top">
                    <span class="tt-step-index">#{{ item.stepIndex }}</span>
                    <strong>{{ item.nodeId || '-' }}</strong>
                    <el-tag size="small" effect="plain" :type="statusTagType(item.status)">
                      {{ phaseLabel(item.phase) }} · {{ item.status }}
                    </el-tag>
                  </div>
                  <div class="tt-step-meta">
                    <span v-if="item.nodeType">{{ item.nodeType }}</span>
                    <span v-if="item.nextNodeId">下一步 → {{ item.nextNodeId }}</span>
                    <span v-if="item.sideEffectCommitted" class="tt-side-effect-flag">含已提交写操作</span>
                  </div>
                </button>
              </div>
            </section>

            <section class="tt-inspector-pane">
              <template v-if="activeCheckpoint">
                <div class="tt-pane-head">
                  <div>
                    <strong>检查点详情</strong>
                    <code class="tt-cp-code">{{ activeCheckpoint.checkpointId }}</code>
                  </div>
                  <el-button
                    v-if="canOperate"
                    size="small"
                    link
                    type="primary"
                    @click="prefillPatchFromCheckpoint"
                  >
                    带入当前变量到修补框
                  </el-button>
                </div>

                <div class="tt-state-preview-grid">
                  <div class="tt-json-box">
                    <span>业务变量 (var)</span>
                    <pre>{{ formatJson(activeCheckpoint.variables || {}) }}</pre>
                  </div>
                  <div class="tt-json-box">
                    <span>当前节点输出 (nodeOutput)</span>
                    <pre>{{ formatJson(activeCheckpoint.nodeOutput ?? null) }}</pre>
                  </div>
                </div>
                <details v-if="hasEntries(activeCheckpoint.conversationVariables)" class="tt-details-box">
                  <summary>对话变量快照 (conversation)</summary>
                  <pre>{{ formatJson(activeCheckpoint.conversationVariables) }}</pre>
                </details>

                <div v-if="canOperate" class="tt-patch-panel">
                  <div class="tt-pane-head">
                    <strong>时间旅行：状态修补与断点分叉</strong>
                  </div>
                  <el-form label-position="top" size="small">
                    <div class="tt-two-col">
                      <el-form-item label="修补业务变量 JSON（写入 var.*）">
                        <el-input
                          v-model="patchForm.valuesText"
                          type="textarea"
                          :rows="4"
                          data-testid="tt-values-patch-input"
                          placeholder='例如 {"approvedAmount": 88, "reviewerNote": "人工修正"}'
                        />
                      </el-form-item>
                      <el-form-item label="修补对话变量 JSON（可选）">
                        <el-input
                          v-model="patchForm.conversationText"
                          type="textarea"
                          :rows="4"
                          placeholder='例如 {"turnCount": 1}'
                        />
                      </el-form-item>
                    </div>
                    <div class="tt-three-col">
                      <el-form-item label="指定续跑节点（可选）">
                        <el-select
                          v-model="patchForm.resumeNodeId"
                          clearable
                          filterable
                          allow-create
                          default-first-option
                          :placeholder="activeCheckpoint.nextNodeId ? `默认：${activeCheckpoint.nextNodeId}` : '留空按检查点下一步'"
                          style="width: 100%"
                        >
                          <el-option v-for="nid in knownNodeIds" :key="nid" :label="nid" :value="nid" />
                        </el-select>
                      </el-form-item>
                      <el-form-item label="执行前断点 (interruptBefore)">
                        <el-select
                          v-model="patchForm.interruptBefore"
                          multiple
                          clearable
                          filterable
                          allow-create
                          default-first-option
                          placeholder="在节点执行前暂停"
                          style="width: 100%"
                        >
                          <el-option v-for="nid in knownNodeIds" :key="nid" :label="nid" :value="nid" />
                        </el-select>
                      </el-form-item>
                      <el-form-item label="执行后断点 (interruptAfter)">
                        <el-select
                          v-model="patchForm.interruptAfter"
                          multiple
                          clearable
                          filterable
                          allow-create
                          default-first-option
                          placeholder="在节点执行后暂停"
                          style="width: 100%"
                        >
                          <el-option v-for="nid in knownNodeIds" :key="nid" :label="nid" :value="nid" />
                        </el-select>
                      </el-form-item>
                    </div>
                    <el-checkbox
                      v-if="activeCheckpoint.sideEffectCommitted"
                      v-model="patchForm.allowSideEffectReplay"
                    >
                      该检查点已提交外部写操作；我已核对上游状态，确认允许分叉重跑或故障续跑
                    </el-checkbox>
                    <div class="tt-patch-actions">
                      <el-button
                        :loading="patchingState"
                        data-testid="tt-patch-only-btn"
                        @click="submitStateUpdate(false)"
                      >
                        仅保存修补检查点
                      </el-button>
                      <el-button
                        type="primary"
                        :loading="forkingState"
                        data-testid="tt-fork-run-btn"
                        @click="submitStateUpdate(true)"
                      >
                        从该检查点分叉重跑
                      </el-button>
                    </div>
                  </el-form>
                </div>
              </template>
              <div v-else class="tt-empty">在左侧选择任意步骤检查点以查看完整状态快照。</div>
            </section>
          </div>
        </el-tab-pane>

        <el-tab-pane :label="`人工评估反馈 (${feedbackItems.length})`" name="feedback">
          <div class="tt-feedback-layout">
            <section class="tt-feedback-form-card">
              <strong>提交运行评估反馈</strong>
              <el-form label-position="top" size="small" style="margin-top: 10px">
                <div class="tt-three-col">
                  <el-form-item label="评估维度 (key)">
                    <el-select
                      v-model="feedbackForm.key"
                      filterable
                      allow-create
                      default-first-option
                      style="width: 100%"
                    >
                      <el-option label="准确性 (correctness)" value="correctness" />
                      <el-option label="有用性 (helpfulness)" value="helpfulness" />
                      <el-option label="合规安全 (safety)" value="safety" />
                      <el-option label="响应时效 (latency)" value="latency" />
                    </el-select>
                  </el-form-item>
                  <el-form-item label="评分 (score，可选)">
                    <el-input-number
                      v-model="feedbackForm.score"
                      :step="0.1"
                      :min="-100"
                      :max="100"
                      style="width: 100%"
                    />
                  </el-form-item>
                  <el-form-item label="标签结论 (value，可选)">
                    <el-input v-model="feedbackForm.value" placeholder="如 approved / thumbs_up" />
                  </el-form-item>
                </div>
                <el-form-item label="评估备注 (comment)">
                  <el-input
                    v-model="feedbackForm.comment"
                    type="textarea"
                    :rows="2"
                    data-testid="tt-feedback-comment"
                    placeholder="记录本次输出质量判断、Badcase 根因或改进建议"
                  />
                </el-form-item>
                <el-form-item label="期望修正答案 JSON（correction，可选）">
                  <el-input
                    v-model="feedbackForm.correctionText"
                    type="textarea"
                    :rows="2"
                    placeholder='例如 {"expectedAnswer": "标准回复文本"}'
                  />
                </el-form-item>
                <el-button
                  type="primary"
                  size="small"
                  :loading="submittingFeedback"
                  :disabled="!canQuery"
                  data-testid="tt-submit-feedback-btn"
                  @click="handleSubmitFeedback"
                >
                  提交评估反馈
                </el-button>
              </el-form>
            </section>

            <section class="tt-feedback-list-card">
              <div class="tt-pane-head">
                <strong>历史评估记录</strong>
                <div v-if="Object.keys(averageScores).length" class="tt-score-chips">
                  <el-tag v-for="(avg, key) in averageScores" :key="key" size="small" type="success" effect="plain">
                    {{ key }} 均分：{{ Number(avg).toFixed(2) }}
                  </el-tag>
                </div>
              </div>
              <div v-if="!feedbackItems.length" class="tt-empty">暂无评估反馈记录。</div>
              <div v-else class="tt-feedback-items">
                <div v-for="fb in feedbackItems" :key="fb.feedbackId" class="tt-feedback-item">
                  <div class="tt-feedback-item-head">
                    <strong>{{ fb.key }}</strong>
                    <el-tag v-if="fb.score != null" size="small" type="primary" effect="plain">
                      评分：{{ fb.score }}
                    </el-tag>
                    <el-tag v-if="fb.value" size="small" effect="plain">{{ fb.value }}</el-tag>
                    <span class="tt-muted">{{ fb.source }} · {{ fb.actorId || '-' }} · {{ fb.createdAt || '' }}</span>
                    <el-button
                      v-if="canOperate && workflowTargetId"
                      link
                      size="small"
                      type="primary"
                      data-testid="tt-import-feedback-eval-btn"
                      @click="openFeedbackToEval(fb)"
                    >
                      沉淀到评测集
                    </el-button>
                  </div>
                  <p v-if="fb.comment" class="tt-feedback-comment">{{ fb.comment }}</p>
                  <pre v-if="hasEntries(fb.correction)" class="tt-inline-pre">{{ formatJson(fb.correction) }}</pre>
                </div>
              </div>
            </section>
          </div>
        </el-tab-pane>

        <el-tab-pane label="OTLP 链路 Span" name="trace">
          <div class="tt-trace-pane">
            <div class="tt-pane-head">
              <strong>OpenTelemetry (OTLP) 轨迹快照</strong>
              <el-button v-if="otlpTrace" size="small" plain @click="copyOtlpJson">复制 OTLP JSON</el-button>
            </div>
            <div v-if="clientSpans.length" class="tt-client-spans">
              <span>业务应用通过 SDK 追加的关联子 Span（{{ clientSpans.length }}）</span>
              <div class="tt-client-span-list">
                <div v-for="(sp, idx) in clientSpans" :key="idx" class="tt-client-span-chip">
                  <strong>{{ String(sp.name || sp.spanId || '-') }}</strong>
                  <code>{{ String(sp.status || 'OK') }}</code>
                </div>
              </div>
            </div>
            <pre v-if="otlpTrace" class="tt-otlp-pre">{{ formatJson(otlpTrace) }}</pre>
            <div v-else class="tt-empty">加载有效 executionId 后在此展示标准 OTLP Span 结构。</div>
          </div>
        </el-tab-pane>
      </LiquidGlassTabs>
    </div>

    <WorkflowFeedbackToEvalDialog
      v-model="evalDialogVisible"
      :project-code="resolvedProjectCode"
      :execution-id="execution?.executionId || ''"
      :workflow-target-id="workflowTargetId"
      :trace-id="execution?.traceId || null"
      :initial-input="earliestCheckpointParams"
      :feedback="evalTargetFeedback"
    />
  </AppDrawer>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton, LiquidGlassNotice, LiquidGlassTabs } from '@/components/common/liquid-glass'
import WorkflowFeedbackToEvalDialog from './WorkflowFeedbackToEvalDialog.vue'
import {
  getConsoleWorkflowCheckpoint,
  getConsoleWorkflowExecution,
  getConsoleWorkflowExecutionTrace,
  listConsoleWorkflowCheckpoints,
  listConsoleWorkflowFeedback,
  recoverConsoleWorkflowExecution,
  submitConsoleWorkflowFeedback,
  updateConsoleWorkflowExecutionState,
} from '@/api/workflowExecutionGovernance'
import type {
  WorkflowCheckpointDetail,
  WorkflowCheckpointSummary,
  WorkflowExecutionFeedbackItem,
  WorkflowExecutionGovernanceView,
} from '@/types/workflowExecutionGovernance'

const props = withDefaults(defineProps<{
  modelValue: boolean
  projectCode?: string | null
  initialExecutionId?: string | null
  canOperate?: boolean
}>(), {
  projectCode: null,
  initialExecutionId: null,
  canOperate: true,
})

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
}>()

const router = useRouter()
const activeTab = ref<'checkpoints' | 'feedback' | 'trace'>('checkpoints')
const manualProjectCode = ref('')
const executionIdInput = ref('')
const loading = ref(false)
const loadError = ref('')

const execution = ref<WorkflowExecutionGovernanceView | null>(null)
const forkedExecution = ref<WorkflowExecutionGovernanceView | null>(null)
const checkpoints = ref<WorkflowCheckpointSummary[]>([])
const selectedCheckpointId = ref('')
const checkpointDetailMap = ref<Record<string, WorkflowCheckpointDetail>>({})

const feedbackItems = ref<WorkflowExecutionFeedbackItem[]>([])
const averageScores = ref<Record<string, number>>({})
const otlpTrace = ref<Record<string, unknown> | null>(null)

const patchingState = ref(false)
const forkingState = ref(false)
const recovering = ref(false)
const submittingFeedback = ref(false)
const evalDialogVisible = ref(false)
const evalTargetFeedback = ref<WorkflowExecutionFeedbackItem | null>(null)

const workflowTargetId = computed(() =>
  String(execution.value?.workflowId || '').trim(),
)

let executionSequence = 0
const earliestCheckpointParams = computed(() => {
  const first = checkpoints.value[0]
  return first ? checkpointDetailMap.value[first.checkpointId]?.params ?? null : null
})

async function openFeedbackToEval(fb: WorkflowExecutionFeedbackItem) {
  if (!props.canOperate || !workflowTargetId.value || loading.value) return
  const sequence = executionSequence
  const first = checkpoints.value[0]
  if (first) await loadCheckpointDetail(first)
  if (sequence !== executionSequence || !props.canOperate) return
  evalTargetFeedback.value = fb
  evalDialogVisible.value = true
}

const patchForm = reactive({
  valuesText: '{}',
  conversationText: '',
  resumeNodeId: '',
  interruptBefore: [] as string[],
  interruptAfter: [] as string[],
  allowSideEffectReplay: false,
})

const feedbackForm = reactive({
  key: 'correctness',
  score: 1 as number | undefined,
  value: '',
  comment: '',
  correctionText: '',
})

const effectiveProjectCode = computed(() => (props.projectCode || '').trim())
const resolvedProjectCode = computed(() => effectiveProjectCode.value || manualProjectCode.value.trim())
const canQuery = computed(() => Boolean(resolvedProjectCode.value && executionIdInput.value.trim()))

const activeCheckpoint = computed<WorkflowCheckpointDetail | WorkflowCheckpointSummary | null>(() => {
  const id = selectedCheckpointId.value
  if (!id) return null
  return checkpointDetailMap.value[id] || checkpoints.value.find((item) => item.checkpointId === id) || null
})

const knownNodeIds = computed<string[]>(() => {
  const ids = new Set<string>()
  for (const cp of checkpoints.value) {
    if (cp.nodeId?.trim()) ids.add(cp.nodeId.trim())
    if (cp.nextNodeId?.trim()) ids.add(cp.nextNodeId.trim())
  }
  return Array.from(ids)
})

const clientSpans = computed<Array<Record<string, unknown>>>(() => {
  const raw = otlpTrace.value?.clientSpans
  return Array.isArray(raw) ? (raw as Array<Record<string, unknown>>) : []
})

watch(
  () => [props.modelValue, props.initialExecutionId, props.projectCode] as const,
  ([open, nextExecId]) => {
    if (!open) return
    if (nextExecId && nextExecId.trim() && nextExecId.trim() !== executionIdInput.value.trim()) {
      executionIdInput.value = nextExecId.trim()
    }
    if (canQuery.value) {
      void loadAll()
    }
  },
  { immediate: true },
)

async function loadAll() {
  const execId = executionIdInput.value.trim()
  const proj = resolvedProjectCode.value
  if (!execId || !proj) return
  const sequence = ++executionSequence
  checkpointDetailMap.value = {}
  evalDialogVisible.value = false
  loading.value = true
  loadError.value = ''
  try {
    const [execRes, cpRes, fbRes, traceRes] = await Promise.all([
      getConsoleWorkflowExecution(execId, proj),
      listConsoleWorkflowCheckpoints(execId, proj),
      listConsoleWorkflowFeedback(execId, proj).catch(() => null),
      getConsoleWorkflowExecutionTrace(execId, proj).catch(() => null),
    ])
    if (sequence !== executionSequence) return
    execution.value = execRes.data || null
    checkpoints.value = Array.isArray(cpRes.data?.items) ? cpRes.data.items : []
    feedbackItems.value = Array.isArray(fbRes?.data?.items) ? fbRes!.data.items : []
    averageScores.value = fbRes?.data?.averageScores || {}
    otlpTrace.value = traceRes?.data || null
    if (checkpoints.value.length) {
      const latest = checkpoints.value[checkpoints.value.length - 1]
      await selectCheckpoint(latest)
    } else {
      selectedCheckpointId.value = ''
    }
  } catch (err) {
    if (sequence !== executionSequence) return
    const message = (err as { response?: { data?: { message?: string } }; message?: string })?.response?.data?.message
      || (err as Error)?.message
      || '无法加载工作流检查点信息'
    loadError.value = message
    execution.value = null
    checkpoints.value = []
    selectedCheckpointId.value = ''
  } finally {
    if (sequence === executionSequence) loading.value = false
  }
}

async function selectCheckpoint(item: WorkflowCheckpointSummary) {
  selectedCheckpointId.value = item.checkpointId
  patchForm.allowSideEffectReplay = false
  await loadCheckpointDetail(item)
}

async function loadCheckpointDetail(item: WorkflowCheckpointSummary) {
  if (checkpointDetailMap.value[item.checkpointId] || !resolvedProjectCode.value) return
  const sequence = executionSequence
  const executionId = execution.value?.executionId
  if (!executionId || item.executionId !== executionId) return
  try {
    const { data } = await getConsoleWorkflowCheckpoint(
      executionId,
      item.checkpointId,
      resolvedProjectCode.value,
    )
    if (data && sequence === executionSequence && data.executionId === executionId && data.checkpointId === item.checkpointId) {
      checkpointDetailMap.value = {
        ...checkpointDetailMap.value,
        [item.checkpointId]: data,
      }
    }
  } catch {
    // Summary already provides variables and nodeOutput fallback.
  }
}

function prefillPatchFromCheckpoint() {
  if (!activeCheckpoint.value) return
  patchForm.valuesText = formatJson(activeCheckpoint.value.variables || {})
  patchForm.conversationText = hasEntries(activeCheckpoint.value.conversationVariables)
    ? formatJson(activeCheckpoint.value.conversationVariables)
    : ''
}

function parseJsonObjectField(raw: string, label: string): Record<string, unknown> | undefined {
  const trimmed = raw.trim()
  if (!trimmed) return undefined
  let parsed: unknown
  try {
    parsed = JSON.parse(trimmed)
  } catch {
    throw new Error(`${label} 不是合法的 JSON 格式`)
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    throw new Error(`${label} 必须是 JSON 对象`)
  }
  return parsed as Record<string, unknown>
}

async function submitStateUpdate(forkAndRun: boolean) {
  if (!canQuery.value || !activeCheckpoint.value) return
  let values: Record<string, unknown> | undefined
  let conversationVariables: Record<string, unknown> | undefined
  try {
    values = parseJsonObjectField(patchForm.valuesText, '业务变量修补 JSON')
    conversationVariables = parseJsonObjectField(patchForm.conversationText, '对话变量修补 JSON')
  } catch (err) {
    ElMessage.warning((err as Error).message)
    return
  }
  if (forkAndRun) forkingState.value = true
  else patchingState.value = true
  try {
    const { data } = await updateConsoleWorkflowExecutionState(executionIdInput.value.trim(), {
      projectCode: resolvedProjectCode.value,
      checkpointId: activeCheckpoint.value.checkpointId,
      ...(values && Object.keys(values).length ? { values } : {}),
      ...(conversationVariables && Object.keys(conversationVariables).length ? { conversationVariables } : {}),
      ...(patchForm.resumeNodeId.trim() ? { resumeNodeId: patchForm.resumeNodeId.trim() } : {}),
      forkAndRun,
      ...(patchForm.allowSideEffectReplay ? { allowSideEffectReplay: true } : {}),
      ...(patchForm.interruptBefore.length ? { interruptBefore: patchForm.interruptBefore } : {}),
      ...(patchForm.interruptAfter.length ? { interruptAfter: patchForm.interruptAfter } : {}),
    })
    if (data?.checkpoint) {
      checkpointDetailMap.value = {
        ...checkpointDetailMap.value,
        [data.checkpoint.checkpointId]: data.checkpoint,
      }
    }
    if (forkAndRun && data?.forkedExecution) {
      forkedExecution.value = data.forkedExecution
      ElMessage.success(`已从检查点分叉运行：${data.forkedExecution.executionId}`)
    } else {
      ElMessage.success('已写入状态修补检查点')
    }
    await loadAll()
  } catch (err) {
    const message = (err as { response?: { data?: { message?: string } }; message?: string })?.response?.data?.message
      || (err as Error)?.message
      || '状态修补操作失败'
    ElMessage.error(message)
  } finally {
    patchingState.value = false
    forkingState.value = false
  }
}

const recoveryBlock = computed(() => {
  if (execution.value?.status === 'COMPLETED') return '执行已完成'
  if (['CANCELLING', 'CANCELLED'].includes(execution.value?.status || '')) return '取消后不能续跑'
  if (execution.value?.status === 'WAITING_INPUT' && execution.value.code !== 'WORKFLOW_BREAKPOINT_PAUSED') {
    return '请先处理原交互'
  }
  const cp = activeCheckpoint.value
  if (cp && ['AFTER_NODE', 'STATE_PATCH'].includes(cp.phase || '') && !cp.nextNodeId) return '已到终点'
  return ''
})

async function handleRecover() {
  if (!canQuery.value || recoveryBlock.value || recovering.value) return
  recovering.value = true
  try {
    const { data } = await recoverConsoleWorkflowExecution(executionIdInput.value.trim(), {
      projectCode: resolvedProjectCode.value,
      ...(selectedCheckpointId.value ? { checkpointId: selectedCheckpointId.value } : {}),
      ...(patchForm.allowSideEffectReplay ? { allowSideEffectReplay: true } : {}),
      ...(patchForm.interruptBefore.length ? { interruptBefore: patchForm.interruptBefore } : {}),
      ...(patchForm.interruptAfter.length ? { interruptAfter: patchForm.interruptAfter } : {}),
    })
    execution.value = data
    ElMessage.success(`续跑完成，当前状态：${data.status}`)
    await loadAll()
  } catch (err) {
    const message = (err as { response?: { data?: { message?: string } }; message?: string })?.response?.data?.message
      || (err as Error)?.message
      || '断点续跑失败'
    ElMessage.error(message)
  } finally {
    recovering.value = false
  }
}

async function handleSubmitFeedback() {
  if (!canQuery.value) return
  const key = feedbackForm.key.trim()
  if (!key) {
    ElMessage.warning('请填写评估维度 key')
    return
  }
  let correction: Record<string, unknown> | undefined
  try {
    correction = parseJsonObjectField(feedbackForm.correctionText, '期望修正答案 JSON')
  } catch (err) {
    ElMessage.warning((err as Error).message)
    return
  }
  if (
    feedbackForm.score == null
    && !feedbackForm.value.trim()
    && !feedbackForm.comment.trim()
    && (!correction || !Object.keys(correction).length)
  ) {
    ElMessage.warning('评分、标签结论、评估备注和期望修正至少填写一项')
    return
  }
  submittingFeedback.value = true
  try {
    await submitConsoleWorkflowFeedback(executionIdInput.value.trim(), {
      projectCode: resolvedProjectCode.value,
      key,
      ...(feedbackForm.score != null ? { score: feedbackForm.score } : {}),
      ...(feedbackForm.value.trim() ? { value: feedbackForm.value.trim() } : {}),
      ...(feedbackForm.comment.trim() ? { comment: feedbackForm.comment.trim() } : {}),
      ...(correction && Object.keys(correction).length ? { correction } : {}),
    })
    feedbackForm.comment = ''
    feedbackForm.value = ''
    feedbackForm.correctionText = ''
    ElMessage.success('评估反馈已记录')
    const fbRes = await listConsoleWorkflowFeedback(executionIdInput.value.trim(), resolvedProjectCode.value)
    feedbackItems.value = Array.isArray(fbRes.data?.items) ? fbRes.data.items : []
    averageScores.value = fbRes.data?.averageScores || {}
  } catch (err) {
    const message = (err as { response?: { data?: { message?: string } }; message?: string })?.response?.data?.message
      || (err as Error)?.message
      || '提交评估反馈失败'
    ElMessage.error(message)
  } finally {
    submittingFeedback.value = false
  }
}

function switchToForkedExecution() {
  if (!forkedExecution.value) return
  executionIdInput.value = forkedExecution.value.executionId
  forkedExecution.value = null
  void loadAll()
}

function openTrace(targetTraceId: string) {
  emit('update:modelValue', false)
  void router.push(`/runops/${encodeURIComponent(targetTraceId)}`)
}

async function copyOtlpJson() {
  if (!otlpTrace.value) return
  try {
    await navigator.clipboard.writeText(formatJson(otlpTrace.value))
    ElMessage.success('已复制 OTLP JSON')
  } catch {
    ElMessage.warning('当前浏览器环境不支持自动复制')
  }
}

function phaseLabel(phase?: string) {
  if (phase === 'BEFORE_NODE') return '执行前'
  if (phase === 'AFTER_NODE') return '执行后'
  if (phase === 'STATE_PATCH') return '状态修补'
  return phase || '步骤'
}

function statusTagType(status?: string): 'success' | 'warning' | 'danger' | 'info' | 'primary' {
  const upper = (status || '').toUpperCase()
  if (upper === 'COMPLETED' || upper === 'SUCCESS') return 'success'
  if (upper === 'CANCELLING') return 'warning'
  if (upper === 'FAILED' || upper === 'ERROR') return 'danger'
  if (upper.includes('WAIT') || upper.includes('PAUSE') || upper === 'SUSPENDED' || upper === 'PATCHED') return 'warning'
  if (upper === 'RUNNING') return 'primary'
  return 'info'
}

function hasEntries(record?: Record<string, unknown> | null) {
  return Boolean(record && Object.keys(record).length > 0)
}

function shortId(id: string) {
  return id.length > 14 ? `${id.slice(0, 12)}…` : id
}

function formatJson(val: unknown) {
  return JSON.stringify(val ?? null, null, 2)
}
</script>

<style scoped lang="scss">
.tt-shell {
  display: grid;
  gap: 14px;
}

.tt-target-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px 14px;
  padding: 12px 14px;
  border: 1px solid var(--border-subtle);
  border-radius: 12px;
  background: var(--surface-glass-inset);
}

.tt-target-inputs {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  flex: 1;
  min-width: 280px;
}

.tt-project-input {
  width: 170px;
}

.tt-exec-input {
  flex: 1;
  min-width: 220px;
  max-width: 360px;
}

.tt-exec-summary {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  color: var(--text-secondary);
  font-size: 12px;
}

.tt-checkpoint-grid {
  display: grid;
  grid-template-columns: minmax(250px, 0.85fr) minmax(360px, 1.45fr);
  gap: 14px;
  align-items: start;
}

.tt-timeline-pane,
.tt-inspector-pane,
.tt-feedback-form-card,
.tt-feedback-list-card,
.tt-trace-pane {
  display: grid;
  gap: 12px;
  padding: 14px;
  border: 1px solid var(--border-subtle);
  border-radius: 12px;
  background: var(--surface-solid-control);
}

.tt-pane-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;

  strong {
    color: var(--text-primary);
    font-size: 13px;
  }
}

.tt-cp-code {
  margin-left: 8px;
  color: var(--text-muted);
  font-size: 11px;
}

.tt-step-list {
  display: grid;
  gap: 8px;
  max-height: 520px;
  overflow-y: auto;
}

.tt-step-card {
  display: grid;
  gap: 5px;
  width: 100%;
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: 10px;
  background: var(--surface-glass-inset);
  color: var(--text-primary);
  text-align: left;
  cursor: pointer;
  transition: border-color var(--transition-fast), background var(--transition-fast);

  &:hover {
    border-color: var(--border-focus);
  }

  &.is-active {
    border-color: var(--brand-primary);
    background: var(--surface-glass-selected);
  }
}

.tt-step-top {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
}

.tt-step-index {
  color: var(--brand-primary);
  font-family: Consolas, Monaco, monospace;
  font-size: 11.5px;
  font-weight: 700;
}

.tt-step-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  color: var(--text-muted);
  font-size: 11.5px;
}

.tt-side-effect-flag {
  color: var(--status-warning);
  font-weight: 600;
}

.tt-state-preview-grid,
.tt-two-col {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.tt-three-col {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}

.tt-json-box {
  display: grid;
  gap: 6px;

  > span {
    color: var(--text-secondary);
    font-size: 12px;
    font-weight: 600;
  }

  pre {
    max-height: 160px;
    margin: 0;
    padding: 10px;
    border: 1px solid var(--border-subtle);
    border-radius: 8px;
    background: var(--surface-glass-inset);
    color: var(--text-primary);
    font: 11.5px/1.55 Consolas, Monaco, monospace;
    overflow: auto;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
  }
}

.tt-details-box {
  summary {
    color: var(--text-secondary);
    font-size: 12px;
    font-weight: 600;
    cursor: pointer;
  }

  pre {
    max-height: 140px;
    margin: 6px 0 0;
    padding: 10px;
    border: 1px solid var(--border-subtle);
    border-radius: 8px;
    background: var(--surface-glass-inset);
    color: var(--text-primary);
    font: 11.5px/1.55 Consolas, Monaco, monospace;
    overflow: auto;
  }
}

.tt-patch-panel {
  display: grid;
  gap: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--border-divider);
}

.tt-patch-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 8px;
}

.tt-feedback-layout {
  display: grid;
  gap: 14px;
}

.tt-score-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.tt-feedback-items {
  display: grid;
  gap: 10px;
}

.tt-feedback-item {
  display: grid;
  gap: 6px;
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: 8px;
  background: var(--surface-glass-inset);
}

.tt-feedback-item-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
}

.tt-feedback-comment {
  margin: 0;
  color: var(--text-primary);
  font-size: 12.5px;
  line-height: 1.55;
}

.tt-muted {
  color: var(--text-muted);
  font-size: 11.5px;
}

.tt-inline-pre,
.tt-otlp-pre {
  max-height: 360px;
  margin: 0;
  padding: 10px;
  border: 1px solid var(--border-subtle);
  border-radius: 8px;
  background: var(--surface-glass-inset);
  color: var(--text-primary);
  font: 11.5px/1.55 Consolas, Monaco, monospace;
  overflow: auto;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.tt-client-spans {
  display: grid;
  gap: 8px;

  > span {
    color: var(--text-secondary);
    font-size: 12px;
    font-weight: 600;
  }
}

.tt-client-span-list {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.tt-client-span-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border: 1px solid var(--border-subtle);
  border-radius: 999px;
  background: var(--surface-glass-inset);
  font-size: 12px;
}

.tt-empty {
  padding: 24px 16px;
  border: 1px dashed var(--border-subtle);
  border-radius: 10px;
  color: var(--text-muted);
  font-size: 12.5px;
  text-align: center;
}

@media (max-width: 860px) {
  .tt-checkpoint-grid,
  .tt-state-preview-grid,
  .tt-two-col,
  .tt-three-col {
    grid-template-columns: 1fr;
  }
}
</style>
