<template>
  <AppDialog v-model="visible" title="将运行反馈沉淀到评测集" width="600px">
    <div v-loading="loading" class="fb-eval-dialog">
      <el-form label-position="top" size="small">
        <el-form-item label="目标工作流评测集">
          <el-select v-model="form.datasetId" class="full-width">
            <el-option
              v-for="ds in datasets"
              :key="ds.id"
              :label="`${ds.name}（${ds.versionCount} 个版本）`"
              :value="ds.id"
            />
            <el-option label="＋ 新建工作流评测集" :value="NEW_DATASET" />
          </el-select>
        </el-form-item>

        <el-form-item v-if="creatingDataset" label="新评测集名称">
          <el-input v-model="form.newDatasetName" maxlength="128" placeholder="例如：售后退款工作流 Badcase 回归集" />
        </el-form-item>

        <el-form-item label="用例摘要 / 触发问题（可选）">
          <el-input
            v-model="form.message"
            type="textarea"
            :rows="2"
            placeholder="留空时使用输入中的 query、message 或反馈备注"
          />
        </el-form-item>

        <el-form-item :label="creatingDataset ? '工作流输入参数 JSON（预填首步参数，无入参时填写 {}）' : '工作流输入参数 JSON（留空由运行服务从首步恢复）'">
          <el-input
            v-model="form.inputJson"
            type="textarea"
            :rows="4"
            class="mono"
            placeholder='例如 {"orderId": "ORD-1024", "query": "冷链破损退款"}'
          />
        </el-form-item>

        <el-form-item label="期望断言与纠偏结果 JSON">
          <el-input
            v-model="form.expectedJson"
            type="textarea"
            :rows="5"
            class="mono"
          />
          <p class="hint">
            留空时按反馈中的修正内容生成断言。填写 JSON 对象将使用指定断言。
          </p>
        </el-form-item>
      </el-form>
    </div>

    <template #footer>
      <LiquidGlassButton @click="visible = false">取消</LiquidGlassButton>
      <LiquidGlassButton
        type="primary"
        :loading="saving"
        data-testid="fb-eval-confirm-btn"
        @click="save"
      >
        {{ creatingDataset ? '新建并沉淀' : '沉淀生成新版本' }}
      </LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import {
  createEvalOpsDataset,
  createEvalOpsDatasetVersionFromFeedback,
  listEvalOpsDatasets,
} from '@/api/agentEval'
import type { EvalOpsDatasetSummary } from '@/types/agentEval'
import type { WorkflowExecutionFeedbackItem } from '@/types/workflowExecutionGovernance'

const props = defineProps<{
  modelValue: boolean
  projectCode: string
  executionId: string
  workflowTargetId: string
  traceId?: string | null
  initialInput?: Record<string, unknown> | null
  feedback?: WorkflowExecutionFeedbackItem | null
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  saved: []
}>()

const NEW_DATASET = -1
const loading = ref(false)
const saving = ref(false)
const datasets = ref<EvalOpsDatasetSummary[]>([])

const form = reactive({
  datasetId: undefined as number | undefined,
  newDatasetName: '',
  message: '',
  inputJson: '',
  expectedJson: '',
})

const visible = computed({
  get: () => props.modelValue,
  set: (v) => emit('update:modelValue', v),
})

const creatingDataset = computed(() => form.datasetId === NEW_DATASET)

function newDatasetExpected(fb?: WorkflowExecutionFeedbackItem | null): Record<string, unknown> {
  const expected: Record<string, unknown> = { success: true }
  if (fb?.correction && typeof fb.correction === 'object') {
    const { expectedAnswer, answer, ...assertions } = fb.correction
    Object.assign(expected, assertions)
    const corrected = [expectedAnswer, answer].find((value): value is string => typeof value === 'string' && !!value.trim())
    if (corrected && expected.answerEquals === undefined && expected.answerContains === undefined) {
      expected.answerEquals = corrected.trim()
    }
  }
  return expected
}

watch(
  () => props.modelValue,
  async (open) => {
    if (!open) return
    form.datasetId = undefined
    form.newDatasetName = '工作流反馈回归集'
    form.message = props.feedback?.comment || ''
    form.inputJson =
      props.initialInput && Object.keys(props.initialInput).length
        ? JSON.stringify(props.initialInput, null, 2)
        : ''
    form.expectedJson = ''

    if (!props.workflowTargetId) {
      datasets.value = []
      form.datasetId = NEW_DATASET
      return
    }
    loading.value = true
    try {
      const { data } = await listEvalOpsDatasets({
        targetId: props.workflowTargetId,
        targetType: 'WORKFLOW',
      })
      datasets.value = Array.isArray(data)
        ? data.filter((d) => d.status !== 'ARCHIVED' && d.targetType === 'WORKFLOW' && d.targetId === props.workflowTargetId)
        : []
      form.datasetId = datasets.value[0]?.id ?? NEW_DATASET
    } catch {
      datasets.value = []
      form.datasetId = NEW_DATASET
    } finally {
      loading.value = false
    }
  },
)

function parseOptionalObject(raw: string, label: string): Record<string, unknown> | undefined {
  const trimmed = raw.trim()
  if (!trimmed) return undefined
  let parsed: unknown
  try {
    parsed = JSON.parse(trimmed)
  } catch {
    throw new Error(`${label} 不是有效的 JSON`)
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    throw new Error(`${label} 必须是 JSON 对象`)
  }
  return parsed as Record<string, unknown>
}

async function save() {
  if (!props.workflowTargetId || !form.datasetId || (!creatingDataset.value && !datasets.value.some(row => row.id === form.datasetId && row.targetId === props.workflowTargetId))) {
    ElMessage.warning('请选择评测集')
    return
  }
  if (creatingDataset.value && !form.newDatasetName.trim()) {
    ElMessage.warning('请填写新评测集名称')
    return
  }
  let inputObj: Record<string, unknown> | undefined
  let expectedObj: Record<string, unknown> | undefined
  try {
    inputObj = parseOptionalObject(form.inputJson, '工作流输入参数')
    expectedObj = parseOptionalObject(form.expectedJson, '期望断言结果')
  } catch (err) {
    ElMessage.warning((err as Error).message)
    return
  }

  saving.value = true
  try {
    const fb = props.feedback
    if (creatingDataset.value) {
      const input = inputObj ?? props.initialInput
      if (!input) {
        ElMessage.warning('未取得首步输入，请提供参数，无入参时请填写 {}。')
        return
      }
      const message = [form.message, input.query, input.message, fb?.comment]
        .find((value): value is string => typeof value === 'string' && !!value.trim())?.trim()
      const baseKey = (fb?.feedbackId || props.executionId).replace(/[^A-Za-z0-9_-]/g, '').slice(-48)
      await createEvalOpsDataset({
        targetType: 'WORKFLOW',
        targetId: props.workflowTargetId,
        projectCode: props.projectCode,
        name: form.newDatasetName.trim(),
        source: 'FEEDBACK',
        items: [
          {
            itemKey: `fb-${baseKey}`,
            message,
            input,
            expected: expectedObj ?? newDatasetExpected(fb),
            metadata: {
              source: 'FEEDBACK',
              sourceExecutionId: props.executionId,
              ...(fb?.feedbackId ? { feedbackId: fb.feedbackId, feedbackKey: fb.key, feedbackScore: fb.score } : {}),
            },
            tags: fb?.key ? ['feedback', 'regression', fb.key] : ['feedback', 'regression'],
            sourceTraceId: fb?.traceId || props.traceId || undefined,
          },
        ],
      })
      ElMessage.success('已新建工作流评测集并沉淀首条反例用例')
    } else {
      await createEvalOpsDatasetVersionFromFeedback(form.datasetId, {
        projectCode: props.projectCode,
        executionId: props.executionId,
        ...(fb?.feedbackId ? { feedbackId: fb.feedbackId } : {}),
        ...(form.message.trim() ? { message: form.message.trim() } : {}),
        ...(inputObj && Object.keys(inputObj).length ? { input: inputObj } : {}),
        ...(expectedObj ? { expected: expectedObj } : {}),
        changeNote: `从运行反馈 ${fb?.feedbackId || props.executionId} 沉淀`,
      })
      ElMessage.success('已沉淀至工作流评测集并发布新版本')
    }
    emit('saved')
    visible.value = false
  } catch (err) {
    const message =
      (err as { response?: { data?: { message?: string } }; message?: string })?.response?.data?.message
      || (err as Error)?.message
      || '沉淀评测集失败'
    ElMessage.error(message)
  } finally {
    saving.value = false
  }
}
</script>

<style scoped lang="scss">
.full-width {
  width: 100%;
}

.mono :deep(textarea) {
  font-family: var(--font-mono, monospace);
}

.hint {
  margin: 4px 0 0;
  color: var(--text-secondary);
  font-size: 12px;
}
</style>
