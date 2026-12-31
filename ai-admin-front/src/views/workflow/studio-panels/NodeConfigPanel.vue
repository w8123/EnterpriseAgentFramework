<template>
  <div class="node-config-workspace">
    <div class="node-primary-config">
      <component
        :is="panel"
        v-if="panel"
        :data="data"
        :node-id="nodeId"
        :canvas-nodes="canvasNodes"
        :canvas-edges="canvasEdges"
        :model-options="modelOptions"
        :model-options-loading="modelOptionsLoading"
        :model-options-load-error="modelOptionsLoadError"
        :knowledge-options="knowledgeOptions"
        :knowledge-options-loading="knowledgeOptionsLoading"
        :knowledge-options-load-error="knowledgeOptionsLoadError"
        @reload-knowledge-options="$emit('reloadKnowledgeOptions')"
        :variable-options="variableOptions"
        :credential-options="credentialOptions"
        :project-id="projectId"
        :project-code="projectCode"
        :workflow-id="workflowId"
        :request-scope-key="requestScopeKey"
        :options="toolLikeOptions"
        :tool-options="toolOptions"
        :tool-options-loading="toolOptionsLoading"
        :tool-options-load-error="toolOptionsLoadError"
        @retry-methods="$emit('retryMethods')"
        :node-type-options="nodeTypeOptions"
        @credential-created="$emit('credentialCreated', $event)"
        @create-call-node="$emit('createCallNode', $event)"
        @validation-change="reportValidation('panel', $event)"
        @reload-model-options="$emit('reloadModelOptions')"
      />
      <div v-else class="node-specific-panel">
        <LiquidGlassNotice
          :title="data.kind === 'start' ? '流程从这里开始，后续节点可引用本次输入。' : data.kind === 'end' ? '流程在这里结束，返回当前已生成的回答。' : '该节点没有专属配置项'"
          type="info"
          source="backdrop"
        />
      </div>
    </div>
    <div class="node-contract-sections">
      <SopRequirementSection
        v-if="data.kind !== 'start' && data.kind !== 'end'"
        :data="data"
        :tools="toolOptions"
        :loading="toolOptionsLoading"
      />
      <ConfigSection title="输入变量" description="声明字段与变量来源" :count="editableInputs.length" collapsible>
        <div class="node-specific-panel contract-panel">
          <LiquidGlassNotice
            title="为输入字段选择变量来源，必填字段需要绑定有效的值。"
            type="info"
            source="backdrop"
          />
          <div class="field-table-head">
            <strong>输入字段</strong>
            <el-button size="small" type="primary" plain @click="addInputPort">添加输入</el-button>
          </div>
          <div v-for="(port, index) in editableInputs" :key="`in-${index}`" class="contract-row input-contract-row">
            <el-input v-model="port.id" placeholder="目标字段，如 query" @change="renameInputPort(index)" />
            <el-select v-model="port.type" placeholder="类型" @change="syncInputs">
              <el-option label="string" value="string" />
              <el-option label="number" value="number" />
              <el-option label="boolean" value="boolean" />
              <el-option label="object" value="object" />
              <el-option label="array" value="array" />
              <el-option label="any" value="any" />
            </el-select>
            <el-switch
              v-model="port.required"
              inline-prompt
              active-text="必填"
              inactive-text="可选"
              @change="syncInputs"
            />
            <el-select
              class="contract-source"
              :model-value="mappingDisplay(port)"
              filterable
              allow-create
              default-first-option
              :filter-method="filterVariableOptions"
              placeholder="选择变量来源"
              popper-class="studio-variable-select"
              @visible-change="handleVariableVisibleChange"
              @change="(value: string) => bindInput(port.id || port.name || '', value)"
            >
              <el-option-group v-for="group in groupedVariableOptions" :key="group.group" :label="group.group">
                <el-option v-for="item in group.options" :key="item.value" :label="item.label" :value="item.value">
                  <div class="variable-option">
                    <strong>{{ item.label }}</strong>
                    <span>{{ item.value }}</span>
                    <em v-if="item.description">{{ item.description }}</em>
                  </div>
                </el-option>
              </el-option-group>
            </el-select>
            <el-button text type="danger" @click="removeInputPort(index)">删除</el-button>
          </div>
          <div v-if="!editableInputs.length" class="panel-empty-row">
            当前节点没有声明输入。可以添加输入字段，也可以在专属配置中继续使用表达式。
          </div>
        </div>
      </ConfigSection>
      <ConfigSection
        title="输出变量"
        :description="effectiveOutputAlias ? `下游引用 · ${effectiveOutputAlias}` : '设置下游可引用的名称与字段'"
        :count="editableOutputs.length"
        collapsible
      >
        <div class="node-specific-panel contract-panel">
          <el-form-item v-if="!hasDedicatedOutputAlias" label="输出别名">
            <el-input
              v-model="data.outputAlias"
              placeholder="如 intent_result / business_result"
            />
          </el-form-item>
          <div class="field-table-head">
            <strong>输出变量</strong>
            <el-button size="small" type="primary" plain @click="addOutputPort">添加输出</el-button>
          </div>
          <div v-for="(port, index) in editableOutputs" :key="`out-${index}`" class="contract-row output-row">
            <el-input v-model="port.id" placeholder="输出字段，如 answer" @change="syncOutputs" />
            <el-select v-model="port.type" placeholder="类型" @change="syncOutputs">
              <el-option label="string" value="string" />
              <el-option label="number" value="number" />
              <el-option label="boolean" value="boolean" />
              <el-option label="object" value="object" />
              <el-option label="array" value="array" />
              <el-option label="any" value="any" />
            </el-select>
            <el-input v-model="port.source" placeholder="来源说明，可选" @change="syncOutputs" />
            <el-button text type="danger" @click="removeOutputPort(index)">删除</el-button>
          </div>
          <div v-if="!editableOutputs.length" class="panel-empty-row">
            当前节点没有声明输出。建议至少保留一个业务别名，方便下游节点引用。
          </div>
        </div>
      </ConfigSection>
      <ErrorHandlingSection
        v-if="data.kind !== 'start' && data.kind !== 'end'"
        :data="data"
        :node-id="nodeId"
        :canvas-nodes="canvasNodes"
        @validation-change="reportValidation('errorHandling', $event)"
      />
      <ConfigSection title="高级" description="查看变量契约 JSON" collapsible>
        <pre class="contract-json">{{ contractJson }}</pre>
      </ConfigSection>
    </div>
  </div>
</template>

<script setup lang="ts">
import { defaultMcpConfig, defaultSkillConfig } from '@/utils/studio/defaults'
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import ConfigSection from './ConfigSection.vue'
import type { CanvasNodeData, InteractionCallNodeRequest, StudioPort, StudioVariableOption } from '@/types/studio'
import type { ModelInstance } from '@/types/model'
import type { KnowledgeBase } from '@/types/knowledge'
import type { BusinessMethodInfo } from '@/types/businessMethod'
import type { WorkflowCredential } from '@/types/workflowCredential'
import type { WorkflowGraphNodeTypeDescriptor } from '@/types/agent'
import LlmConfigPanel from './LlmConfigPanel.vue'
import UserInputConfigPanel from './UserInputConfigPanel.vue'
import InteractionConfigPanel from './InteractionConfigPanel.vue'
import PageActionConfigPanel from './PageActionConfigPanel.vue'
import KnowledgeConfigPanel from './KnowledgeConfigPanel.vue'
import HttpConfigPanel from './HttpConfigPanel.vue'
import ParameterConfigPanel from './ParameterConfigPanel.vue'
import ConditionConfigPanel from './ConditionConfigPanel.vue'
import ToolConfigPanel from './ToolConfigPanel.vue'
import AnswerConfigPanel from './AnswerConfigPanel.vue'
import CodeConfigPanel from './CodeConfigPanel.vue'
import IntentClassifierConfigPanel from './IntentClassifierConfigPanel.vue'
import VariableAggregateConfigPanel from './VariableAggregateConfigPanel.vue'
import VariableAssignConfigPanel from './VariableAssignConfigPanel.vue'
import TemplateConfigPanel from './TemplateConfigPanel.vue'
import ApprovalConfigPanel from './ApprovalConfigPanel.vue'
import LoopConfigPanel from './LoopConfigPanel.vue'
import ParallelConfigPanel from './ParallelConfigPanel.vue'
import ListOperatorConfigPanel from './ListOperatorConfigPanel.vue'
import SubWorkflowConfigPanel from './SubWorkflowConfigPanel.vue'
import ErrorHandlingSection from './ErrorHandlingSection.vue'
import SopRequirementSection from './SopRequirementSection.vue'
import KnowledgeWriteConfigPanel from './KnowledgeWriteConfigPanel.vue'
import WorkflowFileConfigPanel from './WorkflowFileConfigPanel.vue'
import DocumentExtractConfigPanel from './DocumentExtractConfigPanel.vue'
import McpConfigPanel from './McpConfigPanel.vue'
import SkillConfigPanel from './SkillConfigPanel.vue'
import { LiquidGlassNotice } from '@/components/common/liquid-glass'
import { groupStudioVariableOptions } from './variableOptions'

const props = defineProps<{
  data: CanvasNodeData
  nodeId?: string
  canvasNodes?: import('@/types/studio').CanvasNode[]
  canvasEdges?: import('@/types/studio').CanvasEdge[]
  modelOptions: ModelInstance[]
  modelOptionsLoading: boolean
  modelOptionsLoadError: boolean
  knowledgeOptions: KnowledgeBase[]
  knowledgeOptionsLoading?: boolean
  knowledgeOptionsLoadError?: boolean
  toolOptions: BusinessMethodInfo[]
  toolOptionsLoading?: boolean
  toolOptionsLoadError?: boolean
  variableOptions: Array<string | StudioVariableOption>
  credentialOptions: WorkflowCredential[]
  projectId?: number | null
  projectCode?: string | null
  workflowId?: string
  requestScopeKey?: string | null
  nodeTypeOptions?: WorkflowGraphNodeTypeDescriptor[]
}>()

type PanelValidation = { nodeId?: string; valid: boolean; message?: string }
const emit = defineEmits<{
  credentialCreated: [credential: WorkflowCredential]
  createCallNode: [request: InteractionCallNodeRequest]
  retryMethods: []
  validationChange: [payload: PanelValidation]
  reloadKnowledgeOptions: []
  reloadModelOptions: []
}>()

const invalidSections = new Map<string, PanelValidation>()
watch(() => [props.nodeId, props.data], () => invalidSections.clear(), { flush: 'sync' })

function reportValidation(section: string, result: PanelValidation) {
  if (result.nodeId && result.nodeId !== props.nodeId) return
  if (result.valid) invalidSections.delete(section)
  else invalidSections.set(section, result)
  emit('validationChange', invalidSections.values().next().value ?? result)
}

const registry = {
  userInput: UserInputConfigPanel,
  interaction: InteractionConfigPanel,
  pageAction: PageActionConfigPanel,
  llm: LlmConfigPanel,
  knowledge: KnowledgeConfigPanel,
  http: HttpConfigPanel,
  parameter: ParameterConfigPanel,
  condition: ConditionConfigPanel,
  answer: AnswerConfigPanel,
  code: CodeConfigPanel,
  classifier: IntentClassifierConfigPanel,
  aggregate: VariableAggregateConfigPanel,
  variable: VariableAssignConfigPanel,
  template: TemplateConfigPanel,
  approval: ApprovalConfigPanel,
  loop: LoopConfigPanel,
  parallel: ParallelConfigPanel,
  listOperator: ListOperatorConfigPanel,
  subWorkflow: SubWorkflowConfigPanel,
  knowledgeWrite: KnowledgeWriteConfigPanel,
  fileInput: WorkflowFileConfigPanel,
  fileOutput: WorkflowFileConfigPanel,
  documentExtract: DocumentExtractConfigPanel,
  mcp: McpConfigPanel,
  skill: SkillConfigPanel,
  tool: ToolConfigPanel,
}

const panel = computed(() => registry[props.data.kind as keyof typeof registry])
const hasDedicatedOutputAlias = computed(() => ['userInput', 'interaction', 'pageAction', 'loop'].includes(props.data.kind))
const effectiveOutputAlias = computed(() => props.data.kind === 'loop'
  ? props.data.loopConfig?.outputAlias || props.data.outputAlias || ''
  : props.data.outputAlias || '')
const toolLikeOptions = computed(() => props.toolOptions)
const editableInputs = ref<StudioPort[]>([])
const editableOutputs = ref<StudioPort[]>([])

const variableKeyword = ref('')

const groupedVariableOptions = computed(() =>
  groupStudioVariableOptions(props.variableOptions, variableKeyword.value),
)

function filterVariableOptions(keyword: string) {
  variableKeyword.value = keyword || ''
}

function handleVariableVisibleChange(visible: boolean) {
  if (!visible) variableKeyword.value = ''
}

const inputMapping = computed(() => {
  if (props.data.kind === 'pageAction') return props.data.pageActionConfig?.args || {}
  if (props.data.kind === 'tool') return props.data.toolConfig?.inputMapping ?? {}
  if (props.data.kind === 'mcp') return props.data.mcpConfig?.inputMapping ?? {}
  if (props.data.kind === 'skill') return props.data.skillConfig?.inputs ?? {}
  return props.data.inputMapping ?? {}
})

const contractJson = computed(() => JSON.stringify({
  inputSchema: props.data.inputSchema || {},
  outputSchema: props.data.outputSchema || {},
  inputMapping: inputMapping.value,
  outputAlias: effectiveOutputAlias.value,
  inputs: props.data.inputs || [],
  outputs: props.data.outputs || [],
}, null, 2))

watch(
  [() => props.data, () => props.data.toolConfig?.businessBinding],
  () => {
    editableInputs.value = (props.data.inputs || []).map((item) => ({ ...item }))
    editableOutputs.value = (props.data.outputs || []).map((item) => ({ ...item }))
  },
  { immediate: true, deep: false },
)

function addInputPort() {
  let index = editableInputs.value.length + 1
  while (inputTaken(`input${index}`)) index++
  editableInputs.value.push({ id: `input${index}`, name: '', type: 'string', required: true })
  syncInputs()
}

function inputTaken(id: string, except = -1) {
  return editableInputs.value.some((port, index) => index !== except && (port.id || port.name) === id)
    || Object.prototype.hasOwnProperty.call(inputMapping.value, id)
}

function renameInputPort(index: number) {
  const port = editableInputs.value[index]
  // The editable copy changes while typing. The committed port still identifies the binding to move.
  const committed = props.data.inputs?.[index]
  const previous = committed?.id || committed?.name || ''
  const next = port.id.trim()
  if (!next || (previous !== next && inputTaken(next, index))) {
    port.id = previous
    ElMessage.warning(next ? '目标字段已存在，请使用不同的名称。' : '目标字段不能为空。')
    return
  }
  port.id = next
  if (previous !== next) {
    if (port.name === previous) port.name = next
    if (previous && Object.prototype.hasOwnProperty.call(inputMapping.value, previous)) {
      const mapping = { ...inputMapping.value, [next]: inputMapping.value[previous] }
      delete mapping[previous]
      setInputMapping(mapping)
    }
  }
  syncInputs()
}

function removeInputPort(index: number) {
  const [removed] = editableInputs.value.splice(index, 1)
  const key = removed?.id || removed?.name || ''
  if (key) {
    const mapping = { ...inputMapping.value }
    delete mapping[key]
    setInputMapping(mapping)
  }
  syncInputs()
}

function syncInputs() {
  props.data.inputs = editableInputs.value.map((item) => ({ ...item, name: item.name || item.id }))
  props.data.inputSchema = { fields: props.data.inputs }
}

function mappingDisplay(port: StudioPort) {
  const value = inputMapping.value[port.id || port.name || '']
  if (value === undefined) return port.source || ''
  return typeof value === 'string' ? value : JSON.stringify(value)
}

function bindInput(target: string, source: string) {
  if (!target) return
  setInputMapping({ ...inputMapping.value, [target]: source })
}

function setInputMapping(mapping: Record<string, unknown>) {
  if (props.data.kind === 'pageAction' && props.data.pageActionConfig) {
    props.data.pageActionConfig.args = mapping
    return
  }
  if (props.data.kind === 'tool') {
    props.data.toolConfig ||= { inputMapping: {} }
    props.data.toolConfig.inputMapping = mapping
    return
  }
  if (props.data.kind === 'mcp') {
    props.data.mcpConfig ||= defaultMcpConfig()
    props.data.mcpConfig.inputMapping = mapping
    return
  }
  const stringMapping = Object.fromEntries(
    Object.entries(mapping).map(([key, value]) => [
      key,
      typeof value === 'string' ? value : JSON.stringify(value),
    ]),
  )
  if (props.data.kind === 'skill') {
    props.data.skillConfig ||= defaultSkillConfig()
    props.data.skillConfig.inputs = stringMapping
  } else {
    props.data.inputMapping = stringMapping
  }
}

function addOutputPort() {
  const alias = effectiveOutputAlias.value || 'output'
  editableOutputs.value.push({ id: alias, name: alias, type: 'any', required: false })
  syncOutputs()
}

function removeOutputPort(index: number) {
  editableOutputs.value.splice(index, 1)
  syncOutputs()
}

function syncOutputs() {
  props.data.outputs = editableOutputs.value.map((item) => ({ ...item, name: item.name || item.id }))
  props.data.outputSchema = { fields: props.data.outputs }
}
</script>

<style lang="scss" src="./studio-panels.scss"></style>
