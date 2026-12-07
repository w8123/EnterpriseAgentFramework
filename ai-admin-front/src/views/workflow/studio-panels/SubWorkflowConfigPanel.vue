<template>
  <div class="node-specific-panel">
    <ConfigSection title="调用的工作流" description="只能选同一项目里已发布的工作流，并固定一个版本">
      <el-form-item label="工作流">
        <el-select
          :model-value="config.workflowId || undefined"
          filterable
          clearable
          :loading="loadingWorkflows"
          placeholder="选择要调用的工作流"
          style="width: 100%"
          @update:model-value="selectWorkflow"
        >
          <el-option
            v-for="item in workflowOptions"
            :key="item.id"
            :label="item.name || item.keySlug"
            :value="item.id"
          >
            <div class="subflow-option">
              <strong>{{ item.name || item.keySlug }}</strong>
              <span v-if="item.keySlug">{{ item.keySlug }}</span>
            </div>
          </el-option>
        </el-select>
        <div v-if="loadError" class="hint is-error">{{ loadError }}</div>
      </el-form-item>
      <el-form-item label="版本">
        <el-select
          :model-value="config.versionId || undefined"
          :disabled="!config.workflowId"
          :loading="loadingVersions"
          placeholder="选择发布版本"
          style="width: 100%"
          @update:model-value="selectVersion"
        >
          <el-option
            v-for="item in versionOptions"
            :key="item.id"
            :label="`${item.version}${item.status === 'ACTIVE' ? '（当前生效）' : ''}`"
            :value="item.id"
          />
        </el-select>
        <div v-if="config.workflowId && !loadingVersions && !versionOptions.length" class="hint">
          这个工作流还没有发布版本，先去发布它。
        </div>
      </el-form-item>
      <div class="field-table-head">
        <strong>传入参数</strong>
        <div class="subflow-input-actions">
          <el-button
            v-if="missingSchemaFields.length"
            size="small"
            text
            type="primary"
            @click="fillSchemaFields"
          >
            补齐子流程入参（{{ missingSchemaFields.length }}）
          </el-button>
          <el-button size="small" type="primary" plain @click="addInputRow">添加参数</el-button>
        </div>
      </div>
      <div v-for="(row, index) in inputRows" :key="index" class="subflow-input-row">
        <el-input
          :model-value="row.key"
          placeholder="子流程参数名，如 customerName"
          @update:model-value="updateInputRow(index, { key: String($event || '') })"
        />
        <StudioVariableSelect
          :model-value="row.value"
          :variable-options="variableOptions"
          placeholder="选择上游变量或输入常量"
          @update:model-value="updateInputRow(index, { value: $event })"
        />
        <el-button text type="danger" @click="removeInputRow(index)">删除</el-button>
      </div>
      <div v-if="!inputRows.length" class="panel-empty-row">
        暂未配置传入参数；如子流程需要入参，请点「添加参数」。
      </div>
      <div class="hint">
        子流程里用 <code>params.参数名</code> 读取传入参数；其回复在
        <code>nodeOutput.{{ nodeId || '节点ID' }}.answer</code>，结构化输出在 <code>.output</code>。
        子流程不能暂停等人确认，也不能再嵌套调用子流程。
      </div>
    </ConfigSection>
  </div>
</template>

<script setup lang="ts">
import ConfigSection from './ConfigSection.vue'
import StudioVariableSelect from './StudioVariableSelect.vue'
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import type { CanvasNodeData, StudioVariableOption, SubWorkflowNodeConfig } from '@/types/studio'
import type { WorkflowVersion, WorkflowWorkingCopy } from '@/types/workflow'
import { listWorkflowVersions, listWorkflows } from '@/api/workflow'

const props = defineProps<{
  data: CanvasNodeData
  nodeId?: string
  projectId?: number | null
  projectCode?: string | null
  variableOptions?: Array<string | StudioVariableOption>
}>()

const route = useRoute()
const currentWorkflowId = computed(() => String(route?.params?.workflowId || route?.params?.id || ''))

const config = computed<SubWorkflowNodeConfig>(() => props.data.subWorkflowConfig || { workflowId: '', inputs: {} })

function write(patch: Partial<SubWorkflowNodeConfig>) {
  props.data.subWorkflowConfig = { ...config.value, ...patch }
}

function unwrapArray<T>(response: unknown): T[] {
  if (Array.isArray(response)) return response as T[]
  const data = (response as { data?: unknown } | null)?.data
  return Array.isArray(data) ? (data as T[]) : []
}

const workflows = ref<WorkflowWorkingCopy[]>([])
const versions = ref<WorkflowVersion[]>([])
const loadingWorkflows = ref(false)
const loadingVersions = ref(false)
const loadError = ref('')

const workflowOptions = computed(() => workflows.value.filter((item) => item.id !== currentWorkflowId.value))
const versionOptions = computed(() => versions.value.filter((item) => item.status === 'ACTIVE' || item.status === 'RETIRED'))

const selectedWorkflow = computed(() => workflows.value.find((item) => item.id === config.value.workflowId) || null)

const targetInputSchemaFields = computed<string[]>(() => {
  const raw = selectedWorkflow.value?.inputSchemaJson
  if (!raw) return []
  try {
    const parsed = JSON.parse(raw) as {
      properties?: Record<string, unknown>
      fields?: Array<{ name?: string; id?: string }>
    }
    const names: string[] = []
    if (parsed?.properties && typeof parsed.properties === 'object') {
      names.push(...Object.keys(parsed.properties).filter(Boolean))
    }
    if (Array.isArray(parsed?.fields)) {
      for (const field of parsed.fields) {
        const key = String(field?.name || field?.id || '').trim()
        if (key && !names.includes(key)) names.push(key)
      }
    }
    return names
  } catch {
    return []
  }
})

interface KeyValueRow {
  key: string
  value: string
}

const inputRows = ref<KeyValueRow[]>([])

watch(
  () => [props.data, config.value.inputs] as const,
  () => {
    const entries = Object.entries(config.value.inputs || {}).map(([key, value]) => ({
      key,
      value: value == null ? '' : String(value),
    }))
    const currentMap = Object.fromEntries(inputRows.value.filter((r) => r.key.trim()).map((r) => [r.key.trim(), r.value]))
    const nextMap = Object.fromEntries(entries.map((r) => [r.key, r.value]))
    if (JSON.stringify(currentMap) !== JSON.stringify(nextMap)) {
      inputRows.value = entries
    }
  },
  { immediate: true, deep: true },
)

const missingSchemaFields = computed(() => {
  const existing = new Set(inputRows.value.map((r) => r.key.trim()).filter(Boolean))
  return targetInputSchemaFields.value.filter((name) => !existing.has(name))
})

function syncInputs() {
  const next: Record<string, string> = {}
  for (const row of inputRows.value) {
    const key = row.key.trim()
    if (key) next[key] = row.value
  }
  write({ inputs: next })
}

function addInputRow() {
  inputRows.value = [...inputRows.value, { key: '', value: '' }]
}

function fillSchemaFields() {
  const appended = missingSchemaFields.value.map((name) => ({ key: name, value: `params.${name}` }))
  inputRows.value = [...inputRows.value, ...appended]
  syncInputs()
}

function updateInputRow(index: number, patch: Partial<KeyValueRow>) {
  inputRows.value = inputRows.value.map((row, i) => (i === index ? { ...row, ...patch } : row))
  syncInputs()
}

function removeInputRow(index: number) {
  inputRows.value = inputRows.value.filter((_, i) => i !== index)
  syncInputs()
}

async function loadWorkflows() {
  loadingWorkflows.value = true
  loadError.value = ''
  try {
    const params = props.projectId ? { projectId: props.projectId } : props.projectCode ? { projectCode: props.projectCode } : {}
    const result = await listWorkflows(params)
    workflows.value = unwrapArray<WorkflowWorkingCopy>(result)
  } catch {
    loadError.value = '工作流列表加载失败'
  } finally {
    loadingWorkflows.value = false
  }
}

async function loadVersions(workflowId: string) {
  versions.value = []
  if (!workflowId) return
  loadingVersions.value = true
  try {
    const result = await listWorkflowVersions(workflowId)
    versions.value = unwrapArray<WorkflowVersion>(result)
  } catch {
    versions.value = []
  } finally {
    loadingVersions.value = false
  }
}

async function selectWorkflow(value?: string) {
  const workflowId = value || ''
  const name = workflows.value.find((item) => item.id === workflowId)?.name
  write({ workflowId, workflowName: name || undefined, versionId: undefined, versionLabel: undefined })
  await loadVersions(workflowId)
  const active = versionOptions.value.find((item) => item.status === 'ACTIVE')
  if (active) selectVersion(active.id)
}

function selectVersion(value?: number) {
  const version = versions.value.find((item) => item.id === value)
  write({ versionId: value || undefined, versionLabel: version?.version || undefined })
}

onMounted(() => {
  void loadWorkflows()
  if (config.value.workflowId) void loadVersions(config.value.workflowId)
})

watch(() => [props.projectId, props.projectCode], () => {
  void loadWorkflows()
})
</script>

<style scoped lang="scss">
.subflow-option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;

  strong {
    font-weight: 600;
  }

  span {
    color: var(--text-muted);
    font-family: Consolas, Monaco, monospace;
    font-size: 11px;
  }
}

.subflow-input-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.subflow-input-row {
  display: grid;
  grid-template-columns: minmax(100px, 0.9fr) minmax(140px, 1.3fr) auto;
  gap: 8px;
  align-items: center;
  padding: 10px;
  border: 1px solid var(--border-subtle);
  border-radius: 8px;
  background: var(--surface-solid-control);
}

.hint.is-error {
  color: var(--status-danger);
}
</style>
