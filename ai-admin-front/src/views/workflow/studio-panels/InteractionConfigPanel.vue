<template>
  <div class="node-specific-panel interaction-panel">
    <section class="interaction-section interaction-binding">
      <div class="interaction-section-head">
        <div>
          <strong>绑定来源</strong>
          <span>{{ bindingSummary }}</span>
        </div>
        <el-button
          v-if="binding.sourceKind === 'TOOL'"
          size="small"
          text
          :disabled="!selectedBindingAsset"
          @click="generateFieldsFromBinding"
        >
          从来源生成字段
        </el-button>
      </div>

      <div class="interaction-form-grid binding-grid">
        <el-form-item label="来源类型">
          <div class="interaction-segmented" role="group" aria-label="来源类型">
            <button
              v-for="option in bindingSourceOptions"
              :key="option.value"
              type="button"
              class="interaction-segmented-item"
              :class="{ active: binding.sourceKind === option.value }"
              :disabled="formDisabled"
              @click="selectBindingKind(option.value)"
            >
              {{ option.label }}
            </button>
          </div>
        </el-form-item>
        <el-form-item v-if="binding.sourceKind === 'TOOL'" label="选择业务方法">
          <el-select
            :model-value="binding.assetId"
            filterable
            clearable
            :teleported="false"
            placeholder="选择本项目已接纳的业务方法"
            :loading="toolOptionsLoading"
            :disabled="toolOptionsLoadError"
            @change="handleBindingRefChange"
          >
            <el-option
              v-for="item in toolOptions"
              :key="item.assetId"
              :label="assetLabel(item)"
              :value="item.assetId"
            />
          </el-select>
        </el-form-item>
      </div>

      <LiquidGlassNotice
        v-if="toolOptionsLoadError"
        title="业务方法加载失败。请重新加载后选择。"
        type="error"
        source="backdrop"
      >
        <template #actions><el-button size="small" @click="$emit('retryMethods')">重新加载业务方法</el-button></template>
      </LiquidGlassNotice>
      <div v-if="binding.sourceKind === 'TOOL'" class="interaction-inline-option">
        <div>
          <strong>调用节点</strong>
          <span>{{ binding.autoCreateCallNode ? '生成字段时新建调用节点' : '未自动创建调用节点' }}</span>
        </div>
        <el-switch
          v-model="binding.autoCreateCallNode"
          active-text="自动创建调用节点"
          @change="handleAutoCreateCallNodeChange"
        />
      </div>
    </section>

    <section class="interaction-section">
      <div class="interaction-section-head">
        <div>
          <strong>交互表现</strong>
          <span>{{ config.title || '未命名交互' }}</span>
        </div>
      </div>
      <div class="interaction-form-grid">
        <el-form-item label="交互类型">
          <div class="interaction-segmented interaction-type-segmented" role="group" aria-label="交互类型">
            <button
              v-for="option in interactionTypeOptions"
              :key="option.value"
              type="button"
              class="interaction-segmented-item"
              :class="{ active: config.interactionType === option.value }"
              :disabled="formDisabled || !isInteractionTypeEnabled(option.value)"
              @click="selectInteractionType(option.value)"
            >
              {{ option.label }}{{ isInteractionTypeEnabled(option.value) ? '' : '（未开放）' }}
            </button>
          </div>
        </el-form-item>
        <LiquidGlassNotice
          v-if="!isInteractionTypeEnabled(config.interactionType)"
          title="这个交互类型还没开放；可以查看，但要改成已开放的类型后才能发布。"
          type="warning"
          source="backdrop"
        />
        <el-form-item label="渲染组件">
          <el-select v-model="config.component" :teleported="false" @change="clearResultView">
            <el-option
              v-for="item in availableComponentOptions"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item v-if="config.interactionType === 'PRESENT_OUTPUT'" label="回复展示">
          <el-select v-model="presentationMode" :teleported="false">
            <el-option label="仅卡片" value="card_only" />
            <el-option label="文字和卡片" value="text_and_card" />
            <el-option label="仅文字" value="text_only" />
          </el-select>
        </el-form-item>
        <template v-if="config.interactionType === 'PRESENT_OUTPUT' && config.component === 'TABLE' && presentationMode !== 'text_only'">
          <el-form-item label="默认视图">
            <el-select v-model="viewType" :teleported="false" :disabled="!!jsonErrors.renderSchema">
              <el-option label="表格" value="table" />
              <el-option label="柱状图" value="bar" />
              <el-option label="折线图" value="line" />
              <el-option label="单据" value="document" />
              <el-option label="宿主业务组件" value="component" />
            </el-select>
          </el-form-item>
          <template v-if="viewType === 'bar' || viewType === 'line'">
            <el-form-item v-for="item in axisFields" :key="item.key" :label="item.label">
              <el-select
                :model-value="viewConfig[item.key]"
                :teleported="false"
                :disabled="!!jsonErrors.renderSchema"
                @change="setViewField(item.key, $event)"
              >
                <el-option v-for="(name, index) in columnNames" :key="index" :label="name" :value="index" />
              </el-select>
            </el-form-item>
            <p class="interaction-span-2 interaction-view-hint">按展示列的顺序选择。数值列应使用同一单位，折线图按原始顺序连接。数据不适合绘图时显示表格。</p>
          </template>
          <template v-if="viewType === 'component'">
            <el-form-item label="组件标识">
              <el-input :model-value="String(viewConfig.key || '')" :disabled="!!jsonErrors.renderSchema"
                placeholder="如 team.capacity" maxlength="80" @input="setViewField('key', $event.trim())" />
            </el-form-item>
            <p class="interaction-span-2 interaction-view-hint">仅使用当前宿主注册的只读组件。未注册时显示表格。</p>
          </template>
          <p v-if="viewType !== 'table' && !validView" role="alert" class="interaction-span-2 interaction-json-error">
            {{ viewType === 'component' ? '请填写以点分隔的组件标识，例如 team.capacity' : '请选择两个不同的有效展示列' }}
          </p>
        </template>
        <el-form-item v-if="config.component === 'CUSTOM'" label="Renderer Key">
          <el-input v-model="customRendererKey" placeholder="enterprise.team.detail" />
        </el-form-item>
        <el-form-item label="标题">
          <el-input v-model="config.title" placeholder="智能输入采集" />
        </el-form-item>
        <el-form-item label="输出别名">
          <el-input v-model="config.outputAlias" placeholder="interaction_output" />
        </el-form-item>
        <el-form-item
          v-if="['CONFIRM_ACTION', 'USER_CHOICE', 'COLLECT_INPUT', 'REVIEW_EDIT'].includes(config.interactionType)"
          class="interaction-span-2"
          label="提示文案"
        >
          <el-input
            v-model="config.message"
            type="textarea"
            :rows="2"
            placeholder="向用户展示的提示说明（支持 {{ 变量 }} 模板）"
          />
        </el-form-item>
        <el-form-item v-if="config.interactionType === 'CONFIRM_ACTION'" label="受保护动作标识">
          <el-input v-model="config.protectedAction" placeholder="可选，如 order.cancel" />
        </el-form-item>
        <el-form-item label="数据表达式">
          <el-select
            v-model="config.dataExpression"
            filterable
            allow-create
            default-first-option
            :teleported="false"
            placeholder="lastOutput"
          >
            <el-option
              v-for="item in normalizedVariableOptions"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="交互资产">
          <el-input v-model="config.qualifiedName" placeholder="可选，如 system.profile_collect" />
        </el-form-item>
      </div>
    </section>

    <section v-if="config.interactionType === 'USER_CHOICE'" class="interaction-section options-section">
      <div class="interaction-section-head">
        <div>
          <strong>候选项配置</strong>
          <span>{{ (config.options || []).length }} 个选项，单选时每个选项生成独立分支句柄</span>
        </div>
        <el-button size="small" type="primary" plain @click="addChoiceOption">添加选项</el-button>
      </div>
      <el-empty v-if="!(config.options || []).length" description="暂无候选项" :image-size="72" />
      <div v-else class="interaction-field-list">
        <article
          v-for="(option, optIndex) in config.options || []"
          :key="optIndex"
          class="interaction-field-card choice-option-card"
        >
          <header class="interaction-field-card-head">
            <div class="field-title">
              <span>{{ optIndex + 1 }}</span>
              <strong>{{ option.label || option.value || '未命名选项' }}</strong>
              <em>route:{{ option.route || option.value || '-' }}</em>
            </div>
            <div class="field-actions">
              <el-button text type="danger" @click="removeChoiceOption(optIndex)">删除</el-button>
            </div>
          </header>
          <div class="choice-option-grid">
            <el-form-item label="选项值 (value)">
              <el-input v-model="option.value" placeholder="option_1" />
            </el-form-item>
            <el-form-item label="展示文案 (label)">
              <el-input v-model="option.label" placeholder="选项 1" />
            </el-form-item>
            <el-form-item label="路由标识 (可选)">
              <el-input v-model="option.route" placeholder="默认使用 value" />
            </el-form-item>
            <el-form-item label="说明 (可选)">
              <el-input v-model="option.description" placeholder="选项补充说明" />
            </el-form-item>
          </div>
        </article>
      </div>
    </section>

    <section v-if="needsFields" class="interaction-section fields-section">
      <div class="interaction-section-head">
        <div>
          <strong>字段与采集</strong>
          <span>{{ config.fields.length }} 个字段，{{ slotEnabledCount }} 个启用智能采集</span>
        </div>
        <el-button size="small" type="primary" plain @click="addField">添加字段</el-button>
      </div>
      <el-empty v-if="!config.fields.length" description="暂无字段" :image-size="72" />
      <div v-else class="interaction-field-list">
        <article v-for="(field, index) in config.fields" :key="index" class="interaction-field-card">
          <header class="interaction-field-card-head">
            <div class="field-title">
              <span>{{ index + 1 }}</span>
              <strong>{{ field.description || field.name || '未命名字段' }}</strong>
              <em>{{ field.targetPath || field.name }}</em>
            </div>
            <div class="field-actions">
              <el-tag :type="field.required ? 'danger' : 'info'" effect="light" round>
                {{ field.required ? '必填' : '可选' }}
              </el-tag>
              <el-tag :type="field.slotFilling?.enabled ? 'success' : 'info'" effect="light" round>
                {{ field.slotFilling?.enabled ? fieldSlotStrategiesLabel(field) : '手动输入' }}
              </el-tag>
              <el-button text type="danger" @click="removeField(index)">删除</el-button>
            </div>
          </header>

          <div class="field-basic-grid">
            <el-form-item label="字段 key">
              <el-input v-model="field.name" placeholder="teamName" @change="ensureTargetPath(field)" />
            </el-form-item>
            <el-form-item label="展示名">
              <el-input v-model="field.description" placeholder="班组名称" />
            </el-form-item>
            <el-form-item label="类型">
              <el-select v-model="field.type" :teleported="false" @change="handleFieldTypeChange(field)">
                <el-option label="string" value="string" />
                <el-option label="number" value="number" />
                <el-option label="integer" value="integer" />
                <el-option label="boolean" value="boolean" />
                <el-option label="select" value="select" />
                <el-option label="enum" value="enum" />
                <el-option label="multi_select" value="multi_select" />
                <el-option label="object" value="object" />
                <el-option label="array" value="array" />
                <el-option label="file" value="file" />
              </el-select>
            </el-form-item>
            <el-form-item label="组件">
              <el-select v-model="field.component" :teleported="false">
                <el-option label="输入框" value="input" />
                <el-option label="下拉框" value="select" />
                <el-option label="单选" value="radio" />
                <el-option label="复选" value="checkbox" />
                <el-option label="日期" value="date" />
                <el-option label="上传" value="upload" />
              </el-select>
            </el-form-item>
            <el-form-item label="目标入参">
              <el-input v-model="field.targetPath" placeholder="body_json.teamName" />
            </el-form-item>
            <el-form-item label="数据源">
              <el-input v-model="field.datasource" placeholder="数据源 key / URL" />
            </el-form-item>
          </div>

          <div v-if="isChoiceField(field)" class="field-options-box">
            <div class="field-options-head">
              <strong>枚举候选项（options）</strong>
              <el-button size="small" text type="primary" @click="addFieldOption(field)">添加候选项</el-button>
            </div>
            <div v-if="(field.options || []).length" class="field-options-list">
              <div
                v-for="(opt, optIdx) in field.options || []"
                :key="optIdx"
                class="field-option-row"
              >
                <el-input
                  :model-value="String(opt.value ?? '')"
                  placeholder="选项值 (value)"
                  @update:model-value="(val: string) => { opt.value = val }"
                />
                <el-input v-model="opt.label" placeholder="展示文案 (label)" />
                <el-button text type="danger" @click="removeFieldOption(field, optIdx)">删除</el-button>
              </div>
            </div>
            <p v-else class="field-options-empty">尚未配置候选项，点击右上角「添加候选项」补充</p>
          </div>

          <div class="field-collect-row" :class="{ 'is-slot-enabled': field.slotFilling?.enabled }">
            <el-switch v-model="field.required" inline-prompt active-text="必填" inactive-text="可选" />
            <template v-if="field.slotFilling">
              <el-switch
                v-model="field.slotFilling.enabled"
                active-text="智能采集"
              />
              <el-select
                v-if="field.slotFilling.enabled"
                v-model="field.slotFilling.strategies"
                multiple
                collapse-tags
                collapse-tags-tooltip
                :teleported="false"
                placeholder="采集策略"
              >
                <el-option label="规则抽取" value="RULE" />
                <el-option label="LLM 抽取" value="LLM" />
                <el-option label="字典匹配" value="DICTIONARY" />
              </el-select>
              <el-select
                v-if="field.slotFilling.enabled"
                v-model="field.slotFilling.confirmPolicy"
                :teleported="false"
                placeholder="确认策略"
              >
                <el-option label="低置信度确认" value="LOW_CONFIDENCE" />
                <el-option label="总是确认" value="ALWAYS" />
                <el-option label="不确认" value="NEVER" />
              </el-select>
              <el-input-number
                v-if="field.slotFilling.enabled"
                v-model="field.slotFilling.confidenceThreshold"
                :min="0"
                :max="1"
                :step="0.05"
                controls-position="right"
              />
            </template>
          </div>

          <div v-if="field.slotFilling?.enabled" class="field-slot-grid">
            <el-form-item label="LLM 提示">
              <el-input v-model="field.slotFilling.llmPrompt" placeholder="可选" />
            </el-form-item>
            <el-form-item label="规则正则">
              <el-select
                v-model="field.slotFilling.patterns"
                multiple
                filterable
                allow-create
                default-first-option
                :teleported="false"
                placeholder="第一捕获组为值"
              />
            </el-form-item>
            <el-form-item label="字典值">
              <el-select
                v-model="field.slotFilling.dictionaryValues"
                multiple
                filterable
                allow-create
                default-first-option
                :teleported="false"
                placeholder="命中即采集"
              />
            </el-form-item>
          </div>
        </article>
      </div>
    </section>

    <el-collapse class="interaction-advanced">
      <el-collapse-item title="数据源协议" name="dataSources">
        <el-input v-model="dataSourcesText" type="textarea" :rows="4" @change="syncJson('dataSources')" />
        <p v-if="jsonErrors.dataSources" class="interaction-json-error" role="alert">{{ jsonErrors.dataSources }}</p>
      </el-collapse-item>
      <el-collapse-item title="多轮追问策略" name="behavior">
        <el-input v-model="behaviorText" type="textarea" :rows="4" @change="syncJson('behavior')" />
        <p v-if="jsonErrors.behavior" class="interaction-json-error" role="alert">{{ jsonErrors.behavior }}</p>
      </el-collapse-item>
      <el-collapse-item title="渲染协议" name="renderSchema">
        <el-input v-model="renderSchemaText" type="textarea" :rows="4" @change="syncJson('renderSchema')" />
        <p v-if="jsonErrors.renderSchema" class="interaction-json-error" role="alert">{{ jsonErrors.renderSchema }}</p>
      </el-collapse-item>
    </el-collapse>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, useFormDisabled } from 'element-plus'
import type {
  CanvasNodeData,
  InteractionCallNodeRequest,
  InteractionBindingConfig,
  InteractionBindingSourceKind,
  InteractionComponentType,
  InteractionNodeConfig,
  InteractionNodeType,
  InteractionPresentationMode,
  StudioFieldSchema,
  StudioPort,
  StudioVariableOption,
} from '@/types/studio'
import type { BusinessMethodInfo } from '@/types/businessMethod'
import { isAssetInputParameter, type AssetParameter } from '@/types/assetParameter'
import { resultView } from '@/conversation/renderers/resultView'
import { interactionOutputPorts } from '@/utils/studio'
import type { WorkflowGraphNodeTypeDescriptor } from '@/types/agent'
import { isSelectableBusinessMethod } from '@/views/workflow/businessMethodWorkflow'
import { LiquidGlassNotice } from '@/components/common/liquid-glass'

const formDisabled = useFormDisabled()

const props = defineProps<{
  data: CanvasNodeData
  nodeId?: string
  variableOptions?: Array<string | StudioVariableOption>
  toolOptions?: BusinessMethodInfo[]
  toolOptionsLoading?: boolean
  toolOptionsLoadError?: boolean
  projectId?: number | null
  projectCode?: string | null
  nodeTypeOptions?: WorkflowGraphNodeTypeDescriptor[]
}>()

const emit = defineEmits<{
  createCallNode: [request: InteractionCallNodeRequest]
  retryMethods: []
  'validation-change': [payload: { nodeId?: string; valid: boolean; message?: string }]
}>()

const bindingSourceOptions: Array<{ label: string; value: InteractionBindingSourceKind }> = [
  { label: '不绑定', value: 'NONE' },
  { label: '业务方法', value: 'TOOL' },
]

const interactionTypeOptions: Array<{ label: string; value: InteractionNodeType }> = [
  { label: '采集输入', value: 'COLLECT_INPUT' },
  { label: '展示输出', value: 'PRESENT_OUTPUT' },
  { label: '用户选择', value: 'USER_CHOICE' },
  { label: '确认动作', value: 'CONFIRM_ACTION' },
  { label: '审阅编辑', value: 'REVIEW_EDIT' },
]

const enabledInteractionTypes = computed(() => {
  const descriptor = (props.nodeTypeOptions || []).find(item => item.type === 'INTERACTION')
  const variants = (descriptor?.enabledVariants || ['PRESENT_OUTPUT'])
    .map(item => String(item || '').trim().replace(/[-\s]+/g, '_').toUpperCase())
  return new Set<InteractionNodeType>(variants as InteractionNodeType[])
})

const toolOptions = computed(() => (props.toolOptions || []).filter(item => isSelectableBusinessMethod(item, props.projectId)))

const config = computed<InteractionNodeConfig>(() => {
  props.data.interactionConfig ||= {
    interactionType: 'PRESENT_OUTPUT',
    binding: { sourceKind: 'NONE' },
    title: props.data.label || '展示结构化结果',
    component: 'DETAIL',
    outputAlias: props.data.outputAlias || 'interaction_output',
    fields: [],
    dataExpression: 'lastOutput',
    dataSources: {},
    behavior: { blocking: false, readonly: true },
    presentation: { mode: 'card_only' },
    renderSchema: {},
  }
  props.data.interactionConfig.binding ||= { sourceKind: 'NONE' }
  props.data.interactionConfig.outputAlias ||= 'interaction_output'
  props.data.interactionConfig.title ||= props.data.label || '智能交互'
  props.data.interactionConfig.fields ||= []
  return props.data.interactionConfig
})

const binding = computed<InteractionBindingConfig>(() => {
  config.value.binding ||= { sourceKind: 'NONE' }
  config.value.binding.sourceKind ||= 'NONE'
  return config.value.binding
})

const selectedBindingAsset = computed<BusinessMethodInfo | undefined>(() => {
  if (binding.value.sourceKind !== 'TOOL') return undefined
  return toolOptions.value.find(item => item.assetId === binding.value.assetId)
})

const dataSourcesText = ref('')
const behaviorText = ref('')
const renderSchemaText = ref('')
const jsonErrors = reactive<Record<'dataSources' | 'behavior' | 'renderSchema', string>>({
  dataSources: '',
  behavior: '',
  renderSchema: '',
})

const PRESENT_OUTPUT_COMPONENTS: Array<{ label: string; value: InteractionComponentType }> = [
  { label: '详情', value: 'DETAIL' },
  { label: '卡片', value: 'CARD' },
  { label: '列表', value: 'TABLE' },
  { label: '列表卡片', value: 'LIST_CARD' },
  { label: 'Markdown 文本', value: 'MARKDOWN' },
]

const availableComponentOptions = computed<Array<{ label: string; value: InteractionComponentType }>>(() => {
  if (config.value.interactionType === 'PRESENT_OUTPUT') {
    return PRESENT_OUTPUT_COMPONENTS
  }
  if (config.value.interactionType === 'USER_CHOICE') {
    return [
      { label: '单选列表', value: 'CHOICE' },
      { label: '多选列表', value: 'MULTI_SELECT' },
      { label: '自定义', value: 'CUSTOM' },
    ]
  }
  if (config.value.interactionType === 'CONFIRM_ACTION') {
    return [
      { label: '确认卡片', value: 'CONFIRM' },
      { label: '自定义', value: 'CUSTOM' },
    ]
  }
  return [
    { label: '表单', value: 'FORM' },
    { label: '自定义', value: 'CUSTOM' },
  ]
})

const needsFields = computed(() =>
  ['COLLECT_INPUT', 'REVIEW_EDIT'].includes(config.value.interactionType)
  || (config.value.fields?.length || 0) > 0,
)

const slotEnabledCount = computed(() => (config.value.fields || []).filter((field) => field.slotFilling?.enabled).length)

const axisFields = [{ key: 'labelIndex', label: '类别或时间列' }, { key: 'valueIndex', label: '数值列' }] as const
const columnNames = computed(() => {
  const schema = config.value.renderSchema
  const nested = schema?.schema as Record<string, unknown> | undefined
  const declared = nested?.columns ?? schema?.columns
  return Array.isArray(declared) && declared.length ? declared.slice(0, 6).map((col, index) => {
    const name = typeof col === 'string' ? col : col?.label ?? col?.title ?? col?.key ?? col?.field ?? col?.name
    return name ? `${index + 1} · ${name}` : `第 ${index + 1} 列`
  }) : Array.from({ length: 6 }, (_, index) => `第 ${index + 1} 列`)
})
const viewConfig = computed(() => (config.value.renderSchema?.resultView || {}) as Record<string, unknown>)
const validView = computed(() => resultView(viewConfig.value, columnNames.value.length))
const viewType = computed({
  get: () => String(viewConfig.value.type || 'table'),
  set(type: string) {
    if (type === 'table') return clearResultView()
    const previous = validView.value
    const next = type === 'document' ? { type } : type === 'component' ? { type, key: '' }
      : previous && (previous.type === 'line' || previous.type === 'bar') ? { ...previous, type }
        : { type, labelIndex: 0, valueIndex: 1 }
    config.value.renderSchema = { ...config.value.renderSchema, resultView: next }
  },
})
function clearResultView() {
  if (config.value.renderSchema) delete config.value.renderSchema.resultView
}
function setViewField(key: string, value: string | number) {
  config.value.renderSchema = { ...config.value.renderSchema, resultView: { ...viewConfig.value, [key]: value } }
}

const customRendererKey = computed({
  get: () => String(config.value.renderSchema?.rendererKey || ''),
  set: (value: string) => {
    const schema = { ...(config.value.renderSchema || {}) }
    const normalized = value.trim()
    if (normalized) {
      schema.rendererKey = normalized
    } else {
      delete schema.rendererKey
    }
    config.value.renderSchema = schema
  },
})

const bindingSummary = computed(() => {
  if (binding.value.sourceKind === 'NONE') {
    return '未绑定来源'
  }
  if (!selectedBindingAsset.value) {
    return '来源不可选；请重新选择业务方法'
  }
  return assetLabel(selectedBindingAsset.value)
})

const presentationMode = computed<InteractionPresentationMode>({
  get: () => config.value.presentation?.mode
    || (config.value.interactionType === 'PRESENT_OUTPUT' ? 'card_only' : 'text_and_card'),
  set: (mode) => {
    if (mode === 'text_only') clearResultView()
    config.value.presentation = { ...(config.value.presentation || {}), mode }
  },
})

const normalizedVariableOptions = computed<StudioVariableOption[]>(() => {
  return (props.variableOptions || []).map((item) => {
    if (typeof item === 'string') {
      return { value: item, label: item, group: '变量' }
    }
    return item
  })
})

function selectBindingKind(value: InteractionBindingSourceKind) {
  if (binding.value.sourceKind === value) return
  binding.value.sourceKind = value
  handleBindingKindChange()
}

function selectInteractionType(value: InteractionNodeType) {
  if (!isInteractionTypeEnabled(value)) {
    ElMessage.warning('这个交互类型还没开放')
    return
  }
  if (config.value.interactionType !== value) clearResultView()
  config.value.interactionType = value
  const prevBehavior = { ...(config.value.behavior || {}) }
  if (value === 'PRESENT_OUTPUT') {
    const allowed = new Set<InteractionComponentType>(['DETAIL', 'CARD', 'TABLE', 'LIST_CARD', 'MARKDOWN'])
    if (!config.value.component || !allowed.has(config.value.component)) {
      config.value.component = 'DETAIL'
    }
    config.value.behavior = {
      ...prevBehavior,
      blocking: false,
      readonly: true,
      skippable: false,
    }
    if (!config.value.presentation?.mode) {
      config.value.presentation = { mode: 'card_only' }
    }
    return
  }

  if (config.value.presentation?.mode === 'text_only') {
    config.value.presentation = { ...config.value.presentation, mode: 'text_and_card' }
  }

  if (value === 'COLLECT_INPUT' || value === 'REVIEW_EDIT') {
    config.value.component = 'FORM'
    config.value.behavior = {
      ...prevBehavior,
      blocking: true,
      readonly: false,
    }
    if (value === 'REVIEW_EDIT' && !config.value.dataExpression) {
      config.value.dataExpression = 'lastOutput'
    }
    return
  }

  if (value === 'USER_CHOICE') {
    if (config.value.component !== 'CHOICE' && config.value.component !== 'MULTI_SELECT') {
      config.value.component = 'CHOICE'
    }
    config.value.behavior = {
      ...prevBehavior,
      blocking: true,
      readonly: false,
    }
    if (!(config.value.options || []).length) {
      config.value.options = [
        { value: 'option_1', label: '选项 1' },
        { value: 'option_2', label: '选项 2' },
      ]
    }
    return
  }

  if (value === 'CONFIRM_ACTION') {
    config.value.component = 'CONFIRM'
    config.value.behavior = {
      ...prevBehavior,
      blocking: true,
      readonly: false,
    }
    return
  }

  if (!config.value.component) {
    config.value.component = 'FORM'
  }
}

watch(
  () => props.nodeId,
  () => {
    jsonErrors.dataSources = ''
    jsonErrors.behavior = ''
    jsonErrors.renderSchema = ''
  },
)

watch(
  config,
  (value) => {
    normalizeSlotFillingFields(value.fields || [])
    props.data.outputAlias = value.outputAlias || 'interaction_output'
    const outputs = interactionOutputPorts(value, props.data.outputAlias)
    if (!samePorts(props.data.outputs, outputs)) {
      props.data.outputs = outputs
    }
    if (!jsonErrors.dataSources) {
      dataSourcesText.value = JSON.stringify(value.dataSources || {}, null, 2)
    }
    if (!jsonErrors.behavior) {
      behaviorText.value = JSON.stringify(value.behavior || {}, null, 2)
    }
    if (!jsonErrors.renderSchema) {
      renderSchemaText.value = JSON.stringify(value.renderSchema || {}, null, 2)
    }
  },
  { deep: true, immediate: true },
)

let bindingRevision = 0
watch([() => props.data, () => props.nodeId, () => props.projectId, selectedBindingAsset], () => {
  bindingRevision++
}, { flush: 'sync' })
onBeforeUnmount(() => { bindingRevision++ })

function handleBindingKindChange() {
  binding.value.assetType = undefined
  binding.value.assetId = undefined
  binding.value.ref = ''
  binding.value.qualifiedName = null
  binding.value.projectCode = null
  binding.value.projectId = null
  binding.value.apiMethod = null
  binding.value.apiPath = null
  binding.value.generatedFrom = ''
  binding.value.callNodeId = ''
  delete config.value.qualifiedName
  if (config.value.dataSources) delete config.value.dataSources.binding
  if (binding.value.sourceKind === 'NONE') binding.value.autoCreateCallNode = false
}


function isInteractionTypeEnabled(value: InteractionNodeType) {
  return enabledInteractionTypes.value.has(value)
}


async function handleBindingRefChange(assetId?: number) {
  const asset = toolOptions.value.find(item => item.assetId === assetId)
  handleBindingKindChange()
  if (!asset) return
  binding.value.ref = asset.qualifiedName!
  binding.value.assetType = asset.assetType
  binding.value.assetId = asset.assetId
  binding.value.qualifiedName = asset.qualifiedName || null
  binding.value.projectCode = asset.projectCode || null
  binding.value.projectId = asset.projectId || null
  binding.value.apiMethod = asset.httpMethod || null
  binding.value.apiPath = asset.endpointPath || null
  config.value.qualifiedName = asset.qualifiedName || undefined
  if (asset.description && !config.value.title) config.value.title = asset.description
  await maybeGenerateFieldsFromBinding(asset)
}

function generateFieldsFromBinding() {
  if (formDisabled.value) return
  bindingRevision++
  const asset = selectedBindingAsset.value
  if (!asset) return
  applyFieldsFromBinding(asset, true)
  if (binding.value.autoCreateCallNode) {
    emitCallNodeRequest(asset)
  }
}

async function maybeGenerateFieldsFromBinding(asset: BusinessMethodInfo) {
  const revision = ++bindingRevision
  const generatedKey = bindingGeneratedKey(asset)
  const fields = config.value.fields || []
  const canOverwrite =
    fields.length === 0
    || binding.value.generatedFrom === generatedKey
    || isDefaultInteractionFields(fields)
  if (!canOverwrite) {
    try {
      await ElMessageBox.confirm(
        '当前交互节点已有手动字段，是否用所选工具的入参重新生成？',
        '更新交互字段',
        { confirmButtonText: '重新生成', cancelButtonText: '保留现有', type: 'warning' },
      )
    } catch {
      if (revision !== bindingRevision) return
      binding.value.autoCreateCallNode = false
      ElMessage.info('已保留现有交互字段，可稍后点击“从来源生成字段”手动更新。')
      return
    }
  }
  if (revision !== bindingRevision || selectedBindingAsset.value !== asset || formDisabled.value) return
  applyFieldsFromBinding(asset, !canOverwrite)
  if (binding.value.autoCreateCallNode) emitCallNodeRequest(asset)
}

function applyFieldsFromBinding(asset: BusinessMethodInfo, notify: boolean) {
  const parameters = (asset.parameters || []).filter(isAssetInputParameter)
  const fields = parameters.flatMap((parameter) => mapParameterToFields(parameter))
  config.value.fields = fields.length ? fields : [{
    name: 'input',
    type: 'string',
    required: true,
    description: '输入',
    component: 'input',
    source: 'input.message',
    targetPath: 'input',
    slotFilling: defaultSlotFilling(),
  }]
  binding.value.generatedFrom = bindingGeneratedKey(asset)
  config.value.title = config.value.title || asset.description || asset.name
  config.value.dataSources = {
    ...(config.value.dataSources || {}),
    binding: {
      sourceKind: binding.value.sourceKind,
      assetType: asset.assetType,
      assetId: asset.assetId,
      ref: asset.qualifiedName!,
      qualifiedName: asset.qualifiedName || null,
      projectCode: asset.projectCode || null,
      apiMethod: asset.httpMethod || null,
      apiPath: asset.endpointPath || null,
    },
  }
  if (notify) {
    ElMessage.success(`已生成 ${config.value.fields.length} 个交互字段`)
  }
}

async function handleAutoCreateCallNodeChange(value: string | number | boolean) {
  if (value !== true) {
    bindingRevision++
    return
  }
  const asset = selectedBindingAsset.value
  if (!asset) {
    binding.value.autoCreateCallNode = false
    ElMessage.warning('请先选择本项目已接纳的业务方法。')
    return
  }
  await maybeGenerateFieldsFromBinding(asset)
}

function emitCallNodeRequest(asset: BusinessMethodInfo) {
  if (selectedBindingAsset.value !== asset || formDisabled.value || !isSelectableBusinessMethod(asset, props.projectId)) return
  emit('createCallNode', {
    sourceKind: 'TOOL',
    assetType: asset.assetType,
    assetId: asset.assetId,
    ref: asset.name,
    qualifiedName: asset.qualifiedName || null,
    projectCode: asset.projectCode || null,
    projectId: asset.projectId || null,
    apiMethod: asset.httpMethod || null,
    apiPath: asset.endpointPath || null,
    responseType: asset.responseType || null,
    label: `调用 ${asset.name}`,
    description: asset.description || '',
    outputAlias: `${normalizeFieldName(asset.name)}_result`,
    inputMapping: buildInputMapping(asset),
  })
}

function buildInputMapping(asset: BusinessMethodInfo) {
  const alias = config.value.outputAlias || 'interaction_output'
  const mapping: Record<string, string> = {}
  for (const parameter of asset.parameters || []) {
    collectInputMapping(parameter, alias, mapping)
  }
  return mapping
}

function collectInputMapping(parameter: AssetParameter, alias: string, mapping: Record<string, string>, targetPrefix = '', fieldPrefix = '') {
  if (!isAssetInputParameter(parameter)) return
  const rawName = parameter.name || parameter.location?.toLowerCase() || 'param'
  const targetName = targetPrefix ? `${targetPrefix}.${rawName}` : rawName
  const fieldName = normalizeFieldName(fieldPrefix ? `${fieldPrefix}_${rawName}` : rawName)
  const inputChildren = (parameter.children || []).filter(isAssetInputParameter)
  if (inputChildren.length) {
    for (const child of inputChildren) {
      collectInputMapping(child, alias, mapping, targetName, fieldName)
    }
    return
  }
  mapping[targetName] = `${alias}.targetArgs.${targetName}`
}

function bindingGeneratedKey(asset: BusinessMethodInfo) {
  return [binding.value.sourceKind, asset.projectId, asset.assetId].join(':')
}

function isDefaultInteractionFields(fields: StudioFieldSchema[]) {
  if (fields.length !== 1) return false
  const field = fields[0]
  const name = field.name
  return (name === 'query' || name === 'input')
    && field.type === 'string'
    && field.required === true
    && (!field.source || field.source === 'input.message')
}

function addField() {
  const index = config.value.fields.length + 1
  config.value.fields.push({
    name: `field_${index}`,
    type: 'string',
    required: false,
    description: '',
    component: 'input',
    targetPath: `field_${index}`,
    slotFilling: defaultSlotFilling(),
  })
}

function removeField(index: number) {
  config.value.fields.splice(index, 1)
}

function addChoiceOption() {
  config.value.options ||= []
  const idx = config.value.options.length + 1
  config.value.options.push({
    value: `option_${idx}`,
    label: `选项 ${idx}`,
  })
}

function removeChoiceOption(index: number) {
  config.value.options?.splice(index, 1)
}

function isChoiceField(field: StudioFieldSchema) {
  return ['select', 'enum', 'multi_select'].includes((field.type || '').toLowerCase())
    || ['select', 'radio', 'checkbox'].includes((field.component || '').toLowerCase())
}

function handleFieldTypeChange(field: StudioFieldSchema) {
  if (['select', 'enum', 'multi_select'].includes(field.type)) {
    if (!field.component || field.component === 'input') {
      field.component = 'select'
    }
    if (!(field.options || []).length) {
      field.options = [{ value: 'option_1', label: '选项 1' }]
    }
  }
}

function addFieldOption(field: StudioFieldSchema) {
  field.options ||= []
  const idx = field.options.length + 1
  field.options.push({
    value: `option_${idx}`,
    label: `选项 ${idx}`,
  })
}

function removeFieldOption(field: StudioFieldSchema, optIndex: number) {
  field.options?.splice(optIndex, 1)
}

function ensureTargetPath(field: StudioFieldSchema) {
  if (!field.targetPath) {
    field.targetPath = field.name
  }
}

function syncJson(field: 'dataSources' | 'behavior' | 'renderSchema') {
  const text = field === 'dataSources' ? dataSourcesText.value : field === 'behavior' ? behaviorText.value : renderSchemaText.value
  const labelMap: Record<'dataSources' | 'behavior' | 'renderSchema', string> = {
    dataSources: '数据源协议',
    behavior: '多轮追问策略',
    renderSchema: '渲染协议',
  }
  try {
    const parsed = JSON.parse(text || '{}')
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
      const msg = `${labelMap[field]}必须是 JSON 对象`
      jsonErrors[field] = msg
      emit('validation-change', { nodeId: props.nodeId, valid: false, message: msg })
      ElMessage.error(msg)
      return
    }
    jsonErrors[field] = ''
    config.value[field] = parsed as Record<string, unknown>
    const remainingError = jsonErrors.renderSchema || jsonErrors.behavior || jsonErrors.dataSources
    if (remainingError) {
      emit('validation-change', { nodeId: props.nodeId, valid: false, message: remainingError })
    } else {
      emit('validation-change', { nodeId: props.nodeId, valid: true })
    }
  } catch {
    const msg = `${labelMap[field]} JSON 格式不正确`
    jsonErrors[field] = msg
    emit('validation-change', { nodeId: props.nodeId, valid: false, message: msg })
    ElMessage.error('JSON 格式不正确')
  }
}

function mapParameterToFields(parameter: AssetParameter, prefix = '', targetPrefix = ''): StudioFieldSchema[] {
  const rawName = parameter.name || parameter.location?.toLowerCase() || 'param'
  const targetName = targetPrefix ? `${targetPrefix}.${rawName}` : rawName
  const baseName = normalizeFieldName(prefix ? `${prefix}_${rawName}` : rawName)
  const inputChildren = (parameter.children || []).filter(isAssetInputParameter)
  if (inputChildren.length) {
    return inputChildren.flatMap((child) => mapParameterToFields(child, baseName, targetName))
  }
  return [{
    name: baseName,
    type: fieldType(parameter.type),
    required: parameter.required === true,
    description: parameter.description || rawName,
    source: targetName,
    targetPath: targetName,
    component: fieldComponent(parameter.type),
    slotFilling: defaultSlotFilling(),
  }]
}

function defaultSlotFilling(): NonNullable<StudioFieldSchema['slotFilling']> {
  return {
    enabled: false,
    strategies: ['LLM'],
    confirmPolicy: 'LOW_CONFIDENCE',
    confidenceThreshold: 0.85,
    llmPrompt: '',
    modelInstanceId: '',
    patterns: [],
    dictionaryValues: [],
  }
}

function normalizeSlotFillingFields(fields: StudioFieldSchema[]) {
  for (const field of fields) {
    if (!field.slotFilling) {
      field.slotFilling = defaultSlotFilling()
    }
    if (!field.slotFilling.confirmPolicy) {
      field.slotFilling.confirmPolicy = 'LOW_CONFIDENCE'
    }
    const confidenceThreshold = Number.isFinite(Number(field.slotFilling.confidenceThreshold))
      ? Number(field.slotFilling.confidenceThreshold)
      : 0.85
    if (field.slotFilling.confidenceThreshold !== confidenceThreshold) {
      field.slotFilling.confidenceThreshold = confidenceThreshold
    }
  }
}

function samePorts(left: StudioPort[] | undefined, right: StudioPort[]) {
  if (!left || left.length !== right.length) return false
  return left.every((item, index) => {
    const next = right[index]
    return item.id === next.id
      && item.name === next.name
      && item.type === next.type
      && item.required === next.required
      && item.source === next.source
  })
}

function normalizeFieldName(value: string) {
  const normalized = value.replace(/[^A-Za-z0-9_]/g, '_').replace(/^([^A-Za-z_])/, '_$1')
  return normalized || 'field'
}

function fieldType(value: string): StudioFieldSchema['type'] {
  const raw = (value || '').toLowerCase()
  if (['number', 'double', 'float', 'decimal'].includes(raw)) return 'number'
  if (['integer', 'int', 'long', 'short'].includes(raw)) return 'integer'
  if (['boolean', 'bool'].includes(raw)) return 'boolean'
  if (['array', 'list', 'set'].includes(raw)) return 'array'
  if (['object', 'json', 'map'].includes(raw)) return 'object'
  if (['file', 'multipartfile'].includes(raw)) return 'file'
  return 'string'
}

function fieldComponent(value: string) {
  const type = fieldType(value)
  if (type === 'boolean') return 'radio'
  if (type === 'file') return 'upload'
  return 'input'
}

function fieldSlotStrategiesLabel(field: StudioFieldSchema) {
  const labels: Record<string, string> = {
    RULE: '规则抽取',
    LLM: 'LLM 抽取',
    DICTIONARY: '字典匹配',
  }
  return (field.slotFilling?.strategies || [])
    .map((strategy) => labels[strategy] || strategy)
    .join(' / ')
}

function assetLabel(item: BusinessMethodInfo) {
  const project = item.projectCode ? ` / ${item.projectCode}` : ''
  const label = 'title' in item && item.title ? `${item.title} (${item.name})` : item.name
  return `${label}${project}`
}

</script>

<style scoped lang="scss">
.interaction-panel {
  gap: 16px;
}

.interaction-section {
  display: grid;
  gap: 14px;
  padding: 0 0 20px;
  border: 0;
  border-bottom: 1px solid var(--border-divider);
  background: transparent;
}

.interaction-section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;

  > div {
    display: grid;
    gap: 4px;
    min-width: 0;
  }

  strong {
    color: var(--text-primary);
    font-size: 13px;
    font-weight: 650;
  }

  span {
    overflow: hidden;
    color: var(--text-muted);
    font-size: 12px;
    font-weight: 650;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
}

.interaction-view-hint {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.6;
}

.interaction-form-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;

  .interaction-span-2 {
    grid-column: 1 / -1;
  }

  :deep(.el-form-item) {
    display: grid;
    gap: 8px;
    margin: 0;
  }

  :deep(.el-form-item__label) {
    justify-content: flex-start;
    height: auto;
    line-height: 1;
  }

  :deep(.el-form-item__content) {
    min-width: 0;
  }
}

.binding-grid {
  grid-template-columns: minmax(220px, 0.72fr) minmax(0, 1.28fr);
}

.api-binding-row {
  display: flex;
  width: 100%;
  gap: 8px;
}

.api-binding-row .el-button {
  flex: 0 0 auto;
}

.project-api-picker-toolbar {
  display: grid;
  grid-template-columns: minmax(240px, 1fr) 160px auto auto;
  gap: 8px;
  margin-bottom: 12px;
}

.project-api-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.project-api-cell span {
  overflow: hidden;
  color: var(--text-muted);
  font-size: 12px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.project-api-picker-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 12px;
  color: var(--text-muted);
  font-size: 12px;
}

.interaction-segmented {
  display: inline-flex;
  width: fit-content;
  max-width: 100%;
  overflow: hidden;
  border-radius: 10px;
  background: var(--accent-light);
  padding: 3px;
}

.interaction-type-segmented {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 4px;
  width: 100%;
}

.interaction-segmented-item {
  position: relative;
  z-index: 1;
  min-height: 34px;
  padding: 0 15px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--text-secondary);
  cursor: pointer;
  font: inherit;
  font-size: 13px;
  font-weight: 650;
  white-space: nowrap;
  transition:
    background 0.16s ease,
    color 0.16s ease,
    box-shadow 0.16s ease;

  &:hover {
    color: var(--brand-primary);
  }

  &.active {
    background: var(--brand-primary);
    color: var(--el-color-white);
  }

  &:disabled {
    opacity: 0.5;
    cursor: not-allowed;
  }

  &:focus-visible {
    outline: 2px solid var(--border-focus);
    outline-offset: -2px;
  }
}

.interaction-inline-option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 14px;
  border: 1px solid var(--border-subtle);
  border-radius: 12px;
  background: var(--surface-solid-disabled);

  > div {
    display: grid;
    gap: 4px;
  }

  strong {
    color: var(--text-primary);
    font-size: 13px;
    font-weight: 650;
  }

  span {
    color: var(--text-muted);
    font-size: 12px;
    font-weight: 650;
  }
}

.fields-section {
  padding-bottom: 12px;
}

.interaction-field-list {
  display: grid;
  gap: 12px;
}

.interaction-field-card {
  display: grid;
  gap: 14px;
  padding: 14px;
  border: 1px solid var(--border-subtle);
  border-radius: 13px;
  background: var(--surface-solid-control);
  box-shadow: none;
}

.interaction-field-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.field-title {
  display: grid;
  grid-template-columns: 26px minmax(0, auto);
  gap: 2px 10px;
  min-width: 0;

  span {
    display: inline-flex;
    grid-row: span 2;
    align-items: center;
    justify-content: center;
    width: 26px;
    height: 26px;
    border-radius: 8px;
    background: var(--accent-light);
    color: var(--brand-primary);
    font-size: 12px;
    font-weight: 650;
  }

  strong,
  em {
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  strong {
    color: var(--text-primary);
    font-size: 14px;
    font-weight: 650;
  }

  em {
    color: var(--text-muted);
    font-size: 12px;
    font-style: normal;
    font-weight: 650;
  }
}

.field-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
}

.field-basic-grid,
.field-slot-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;

  :deep(.el-form-item) {
    display: grid;
    gap: 8px;
    margin: 0;
  }

  :deep(.el-form-item__label) {
    justify-content: flex-start;
    height: auto;
    color: var(--text-muted);
    font-size: 12px;
    line-height: 1;
  }
}

.field-collect-row {
  display: grid;
  grid-template-columns: auto auto;
  gap: 10px;
  align-items: center;
  justify-content: flex-start;
  padding: 12px;
  border-radius: 12px;
  background: var(--surface-solid-disabled);

  &.is-slot-enabled {
    grid-template-columns: auto auto minmax(190px, 1fr) minmax(150px, 0.7fr) 132px;
  }

  :deep(.el-select) {
    width: 100%;
  }

  :deep(.el-input-number) {
    width: 132px;
  }
}

.field-slot-grid {
  padding-top: 2px;
}

.choice-option-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;

  :deep(.el-form-item) {
    display: grid;
    gap: 8px;
    margin: 0;
  }

  :deep(.el-form-item__label) {
    justify-content: flex-start;
    height: auto;
    color: var(--text-muted);
    font-size: 12px;
    line-height: 1;
  }
}

.field-options-box {
  display: grid;
  gap: 10px;
  padding: 12px;
  border: 1px dashed var(--border-subtle);
  border-radius: 12px;
  background: var(--surface-solid-disabled);
}

.field-options-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;

  strong {
    color: var(--text-secondary);
    font-size: 12px;
    font-weight: 650;
  }
}

.field-options-list {
  display: grid;
  gap: 8px;
}

.field-option-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) auto;
  gap: 8px;
  align-items: center;
}

.field-options-empty {
  margin: 0;
  color: var(--text-muted);
  font-size: 12px;
}

.interaction-json-error {
  margin: 8px 0 0;
  color: var(--status-danger);
  font-size: 12px;
  line-height: 1.4;
}

.interaction-advanced {
  border: 1px solid var(--border-subtle);
  border-radius: 14px;
  overflow: hidden;
  background: var(--surface-solid-control);

  :deep(.el-collapse-item__header) {
    padding: 0 16px;
    color: var(--text-secondary);
    font-weight: 650;
  }

  :deep(.el-collapse-item__content) {
    padding: 0 16px 16px;
  }
}

@container studio-config (max-width: 760px) {
  .interaction-form-grid,
  .binding-grid,
  .field-basic-grid,
  .field-slot-grid,
  .field-collect-row {
    grid-template-columns: 1fr;
  }

  .interaction-section-head,
  .interaction-field-card-head,
  .interaction-inline-option {
    align-items: stretch;
    flex-direction: column;
  }

  .field-actions {
    justify-content: flex-start;
  }
}
</style>
