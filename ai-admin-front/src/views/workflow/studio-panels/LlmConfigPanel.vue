<template>
  <div class="node-specific-panel llm-panel">
    <ConfigSection title="模型">
      <el-form-item label="调用方式">
        <el-select :model-value="config.modelOperation || ''" @change="setOperation">
          <el-option value="" label="对话与图片理解"/>
          <el-option value="OCR" label="文字识别 OCR"/>
          <el-option value="TTS" label="语音合成 TTS"/>
          <el-option value="ASR" label="语音识别 ASR"/>
        </el-select>
      </el-form-item>
      <template v-if="config.modelOperation">
        <el-form-item label="模型实例">
          <el-select v-model="config.modelInstanceId" filterable placeholder="选择对应类型的模型">
            <el-option v-for="item in mediaOptions" :key="item.id" :value="item.id" :label="item.name" />
          </el-select>
        </el-form-item>
        <el-form-item :label="config.modelOperation==='TTS' ? '文本变量' : '工作流文件引用变量'">
          <el-input v-model="config.mediaInput" placeholder="例如 params.file" />
        </el-form-item>
        <el-form-item v-if="config.modelOperation==='TTS'" label="音色 ID"><el-input v-model="config.voice" placeholder="使用模型默认音色" /></el-form-item>
        <p class="panel-hint">{{ config.modelOperation==='TTS' ? '输出包含 data 和 mimeType。' : '请使用本工作流上传的文件，输出包含 text。' }}</p>
      </template>
      <el-form-item v-else label="模型实例">
        <el-select
          v-model="config.modelInstanceId"
          filterable
          clearable
          placeholder="使用 Workflow 默认模型"
          :loading="modelOptionsLoading"
          @visible-change="handleModelSelectVisible"
        >
          <el-option
            v-for="item in modelOptions"
            :key="item.id"
            :label="`${item.name} / ${item.modelName}`"
            :value="item.id"
          />
          <template #empty>
            <ModelSelectEmptyState
              model-type="LLM"
              :option-count="modelOptions.length"
              :loading="modelOptionsLoading"
              :load-error="modelOptionsLoadError"
              @retry="emit('reloadModelOptions')"
            />
          </template>
        </el-select>
      </el-form-item>
    </ConfigSection>

    <template v-if="!config.modelOperation">
    <ConfigSection title="提示词" description="按消息顺序发送给模型">
      <div class="prompt-toolbar">
        <el-segmented
          v-model="config.promptTemplateMode"
          :options="promptModeOptions"
          aria-label="提示词编辑模式"
          @change="handlePromptModeChange"
        />
        <div class="prompt-actions">
          <el-button
            text
            :icon="Reading"
            :disabled="formDisabled"
            @click="openPromptPicker"
          >
            引用提示词
          </el-button>
          <el-popover trigger="click" placement="bottom-end" :width="300" :disabled="formDisabled">
            <template #reference><el-button text :icon="Coin" :disabled="formDisabled">插入变量</el-button></template>
            <div class="prompt-variable-picker">
              <el-input
                v-model="variableKeyword"
                placeholder="搜索变量名称或路径"
                aria-label="搜索提示词变量"
                clearable
              />
              <div class="prompt-variable-list">
                <div v-for="group in groupedVariableOptions" :key="group.group" class="prompt-variable-group">
                  <span>{{ group.group }}</span>
                  <el-button
                    v-for="item in group.options"
                    :key="item.value"
                    text
                    :disabled="formDisabled"
                    @click="insertVariable(item.value)"
                  >
                    <span>{{ item.label }}</span
                    ><code>{{ item.value }}</code>
                  </el-button>
                </div>
                <p v-if="!groupedVariableOptions.length">没有匹配的变量</p>
              </div>
            </div>
          </el-popover>
          <el-popover trigger="click" placement="left-start" :width="360">
            <template #reference><el-button text :icon="View">预览</el-button></template>
            <div class="prompt-preview">
              <p class="preview-hint">变量与提示词引用在运行时解析替换。</p>
              <div v-for="message in renderedPreview" :key="message.id" class="preview-message">
                <strong>{{ message.role.toUpperCase() }}</strong>
                <pre>{{ message.content || '（空消息）' }}</pre>
              </div>
            </div>
          </el-popover>
        </div>
      </div>
      <template v-if="config.promptTemplateMode === 'simple'">
        <el-form-item label="系统提示词">
          <StudioVariableEditor allow-prompt-references
            v-model="config.systemPrompt"
            :variable-options="variableOptions"
            :rows="4"
            placeholder="定义角色、任务和回答约束"
            fullscreen-title="编辑系统提示词"
            @focus="rememberPromptTarget('simple-system', $event)"
            @input="syncSimpleMessages"
            @variable-inserted="appendContextVariable"
          />
        </el-form-item>
        <el-form-item label="用户提示词">
          <StudioVariableEditor allow-prompt-references
            v-model="config.userPrompt"
            :variable-options="variableOptions"
            :rows="3"
            placeholder="输入任务，可通过「插入变量」引用上游结果"
            fullscreen-title="编辑用户提示词"
            @focus="rememberPromptTarget('simple-user', $event)"
            @input="syncSimpleMessages"
            @variable-inserted="appendContextVariable"
          />
        </el-form-item>
      </template>
      <template v-else>
        <div class="message-list">
          <div
            v-for="(message, index) in activeMessages"
            :key="message.id"
            class="message-card"
            :class="{ 'is-disabled': message.enabled === false }"
          >
            <div class="message-head">
              <span class="message-index">{{ index + 1 }}</span>
              <el-select
                v-model="message.role"
                size="small"
                class="role-select"
                aria-label="消息角色"
                @change="syncPromptShortcuts"
              >
                <el-option label="系统 · System" value="system" /><el-option
                  label="用户 · User"
                  value="user"
                /><el-option label="助手 · Assistant" value="assistant" />
              </el-select>
              <div class="message-actions">
                <el-switch
                  v-model="message.enabled"
                  size="small"
                  aria-label="启用消息"
                  title="启用消息"
                  @change="syncPromptShortcuts"
                />
                <el-button
                  :icon="Top"
                  text
                  :disabled="index === 0"
                  aria-label="上移消息"
                  title="上移"
                  @click="moveMessage(index, -1)"
                />
                <el-button
                  :icon="Bottom"
                  text
                  :disabled="index === activeMessages.length - 1"
                  aria-label="下移消息"
                  title="下移"
                  @click="moveMessage(index, 1)"
                />
                <el-button
                  :icon="Delete"
                  text
                  :disabled="activeMessages.length <= 1"
                  aria-label="删除消息"
                  title="删除"
                  @click="removeMessage(index)"
                />
              </div>
            </div>
            <StudioVariableEditor allow-prompt-references
              v-model="message.content"
              :variable-options="variableOptions"
              :rows="message.role === 'system' ? 4 : 3"
              :aria-label="`第 ${index + 1} 条消息内容`"
              :fullscreen-title="`编辑第 ${index + 1} 条消息（${message.role.toUpperCase()}）`"
              placeholder="输入提示词，输入 / 或 {{ 快速引用上下文变量"
              @focus="rememberPromptTarget(message.id, $event)"
              @input="syncPromptShortcuts"
              @variable-inserted="appendContextVariable"
            />
          </div>
        </div>
        <el-dropdown trigger="click" :disabled="formDisabled" @command="addMessage">
          <el-button class="add-message-button" plain :icon="Plus" :disabled="formDisabled">添加消息</el-button>
          <template #dropdown
            ><el-dropdown-menu
              ><el-dropdown-item command="system">系统消息</el-dropdown-item
              ><el-dropdown-item command="user">用户消息</el-dropdown-item
              ><el-dropdown-item command="assistant">助手消息</el-dropdown-item></el-dropdown-menu
            ></template
          >
        </el-dropdown>
        <p v-if="!simpleModeAvailable" class="panel-hint">包含多条、助手或停用的消息，请使用消息编排保留完整上下文。</p>
      </template>
      <ConfigSection
        title="附加上下文"
        description="运行时一并提供给模型的变量"
        :count="config.contextVariables?.length || 0"
        collapsible
      >
        <el-select
          v-model="config.contextVariables"
          multiple
          filterable
          allow-create
          default-first-option
          :filter-method="filterVariableOptions"
          placeholder="选择附加变量"
          popper-class="studio-variable-select"
          @visible-change="handleVariableVisibleChange"
        >
          <el-option-group v-for="group in groupedVariableOptions" :key="group.group" :label="group.group"
            ><el-option v-for="item in group.options" :key="item.value" :label="item.label" :value="item.value"
          /></el-option-group>
        </el-select>
      </ConfigSection>
    </ConfigSection>

    <ConfigSection title="输出" description="选择回答格式，按需声明结构化字段">
      <el-form-item label="输出格式"
        ><el-segmented
          v-model="config.outputFormat"
          :options="[
            { label: '文本', value: 'text' },
            { label: 'JSON', value: 'json' },
          ]"
          @change="handleOutputFormatChange"
      /></el-form-item>
      <el-form-item label="结构化输出"
        ><el-switch v-model="config.structuredOutput" active-text="按字段约束输出" @change="handleStructuredChange"
      /></el-form-item>
      <template v-if="config.structuredOutput">
        <el-form-item label="字段校验"
          ><el-switch v-model="config.strictJsonSchema" active-text="严格校验"
        /></el-form-item>
        <el-form-item label="格式修复重试">
          <el-input-number
            :model-value="config.schemaRepairRetries ?? 0"
            :min="0"
            :max="2"
            :step="1"
            size="small"
            aria-label="结构化输出修复重试次数"
            @update:model-value="config.schemaRepairRetries = Math.max(0, Math.min(2, Math.round(Number($event ?? 0))))"
          />
        </el-form-item>
        <div class="field-table-head">
          <strong>输出字段</strong>
          <div class="schema-head-actions">
            <el-popover
              v-model:visible="sampleJsonPopoverOpen"
              trigger="click"
              placement="bottom-end"
              :width="360"
              :disabled="formDisabled"
            >
              <template #reference>
                <el-button size="small" text :disabled="formDisabled">从 JSON 导入</el-button>
              </template>
              <div class="schema-import-popover">
                <p class="preview-hint">粘贴示例 JSON 对象，自动推断嵌套对象与数组元素字段。</p>
                <el-input
                  v-model="sampleJsonText"
                  type="textarea"
                  :rows="5"
                  placeholder='{"summary":"摘要","items":[{"sku":"A1","qty":2}]}'
                  aria-label="示例 JSON 输入"
                />
                <p v-if="sampleJsonError" class="schema-import-error">{{ sampleJsonError }}</p>
                <div class="schema-import-actions">
                  <el-button size="small" @click="applySampleJson('append')">追加字段</el-button>
                  <el-button size="small" type="primary" @click="applySampleJson('replace')">覆盖生成</el-button>
                </div>
              </div>
            </el-popover>
            <el-popover trigger="click" placement="left-start" :width="360">
              <template #reference>
                <el-button size="small" text>预览 Schema</el-button>
              </template>
              <div class="prompt-preview">
                <p class="preview-hint">将随请求发送给模型的 OpenAI 兼容 JSON Schema：</p>
                <pre class="schema-preview-pre">{{ jsonSchemaPreviewText }}</pre>
              </div>
            </el-popover>
            <el-button
              size="small"
              text
              :icon="Plus"
              :disabled="formDisabled"
              @click="addField(config.outputSchema || (config.outputSchema = []))"
            >
              添加字段
            </el-button>
          </div>
        </div>
        <LlmSchemaFieldTree
          :fields="config.outputSchema || (config.outputSchema = [])"
          :disabled="formDisabled"
        />
      </template>
    </ConfigSection>

    <ConfigSection
      title="视觉输入"
      :description="config.visionEnabled ? '已启用多模态图片透传（支持 http(s) URL 与 data:image/*;base64）' : '向支持视觉的大模型附加图片或文件变量（最多 8 张）'"
      collapsible
      :default-open="config.visionEnabled"
    >
      <p class="panel-hint">支持引用图片 URL、Base64 数据 URI 或包含 url/base64 字段的文件对象/列表，运行时按 OpenAI 多模态协议发送给视觉模型。</p>
      <el-form-item label="图片输入">
        <el-switch
          v-model="config.visionEnabled"
          active-text="启用多模态视觉"
        />
      </el-form-item>
      <el-form-item v-if="config.visionEnabled" label="图片变量">
        <el-select
          v-model="config.visionInputs"
          multiple
          filterable
          allow-create
          default-first-option
          :filter-method="filterVariableOptions"
          placeholder="选择图片或文件变量"
          popper-class="studio-variable-select"
          @visible-change="handleVariableVisibleChange"
          ><el-option-group v-for="group in groupedVariableOptions" :key="group.group" :label="group.group"
            ><el-option
              v-for="item in group.options"
              :key="item.value"
              :label="item.label"
              :value="item.value" /></el-option-group
        ></el-select>
      </el-form-item>
    </ConfigSection>
    <ConfigSection
      title="多轮对话记忆"
      :description="config.memoryEnabled ? `已开启，自动携带最近 ${config.memoryWindowSize || 6} 轮对话历史` : '在多轮工作流（传入 conversationId）中自动注入历史对话上下文'"
      collapsible
      :default-open="config.memoryEnabled"
    >
      <p class="panel-hint">开启后，当外部 API、员工应用或调试传入 conversationId 时，会自动把最近 N 轮用户与助手消息插入到当前提示词之前。跨轮次变量可在「环境变量 / 对话变量」中声明并用 conversation.名称 引用。</p>
      <el-form-item label="对话记忆">
        <el-switch
          v-model="config.memoryEnabled"
          active-text="开启多轮记忆"
          data-testid="llm-memory-switch"
        />
      </el-form-item>
      <el-form-item v-if="config.memoryEnabled" label="记忆窗口（轮）">
        <el-slider
          :model-value="config.memoryWindowSize ?? 6"
          :min="1"
          :max="20"
          :step="1"
          show-input
          size="small"
          aria-label="记忆窗口轮次"
          @update:model-value="config.memoryWindowSize = Math.max(1, Math.min(20, Number($event || 6)))"
        />
      </el-form-item>
    </ConfigSection>
    <ConfigSection
      title="自主工具循环（ReAct）"
      :description="(config.agentTools?.length || 0) > 0 ? `已授权 ${config.agentTools?.length} 个只读能力，最多 ${config.maxToolIterations || 4} 轮工具调用` : '允许模型在节点内按白名单自主多轮调用只读业务能力'"
      collapsible
      :default-open="(config.agentTools?.length || 0) > 0"
    >
      <p class="panel-hint">仅能调用此处显式列出的业务能力（每行或逗号分隔，格式如 projectCode:methodCode），运行时自动强制只读策略。</p>
      <el-form-item label="只读工具白名单">
        <el-input
          v-model="agentToolsText"
          type="textarea"
          :rows="2"
          aria-label="只读工具白名单"
          placeholder="erp:order.query&#10;crm:customer.get"
          @blur="commitAgentTools"
          @change="commitAgentTools"
        />
      </el-form-item>
      <el-form-item v-if="(config.agentTools?.length || 0) > 0" label="最大工具轮次">
        <el-input
          v-model.number="config.maxToolIterations"
          type="number"
          :min="1"
          :max="6"
          aria-label="最大工具轮次"
        />
      </el-form-item>
    </ConfigSection>
    <ConfigSection
      title="模型参数"
      :description="modelParamsSummary"
      :count="Object.keys(config.modelParams || {}).length"
      collapsible
      :default-open="Object.keys(config.modelParams || {}).length > 0"
    >
      <div class="llm-preset-bar">
        <span class="llm-preset-label">风格预设</span>
        <div class="llm-preset-pills">
          <el-button
            v-for="preset in LLM_PARAM_PRESETS"
            :key="preset.id"
            size="small"
            :type="activePresetId === preset.id ? 'primary' : undefined"
            plain
            :title="preset.hint"
            :disabled="formDisabled"
            @click="applyParamPreset(preset)"
          >
            {{ preset.label }}
          </el-button>
          <el-button
            size="small"
            text
            :disabled="formDisabled || !Object.keys(config.modelParams || {}).length"
            @click="resetModelParams"
          >
            重置
          </el-button>
        </div>
      </div>

      <div class="llm-slider-list">
        <div v-for="spec in MODEL_PARAM_SPECS" :key="spec.key" class="llm-slider-row">
          <div class="llm-slider-head">
            <el-checkbox
              :model-value="isParamEnabled(spec.key)"
              size="small"
              :disabled="formDisabled"
              @change="toggleModelParam(spec, Boolean($event))"
            >
              <span class="llm-slider-name">{{ spec.label }}</span>
              <code class="llm-slider-key">{{ spec.key }}</code>
            </el-checkbox>
            <el-input-number
              v-if="isParamEnabled(spec.key)"
              :model-value="getNumericParam(spec.key, spec.defaultValue)"
              size="small"
              :min="spec.min"
              :max="spec.max"
              :step="spec.step"
              :precision="spec.precision"
              :controls="false"
              :disabled="formDisabled"
              :aria-label="`${spec.label}数值`"
              class="llm-slider-num"
              @update:model-value="setNumericParam(spec.key, $event ?? spec.defaultValue)"
            />
            <span v-else class="llm-slider-unset">模型默认</span>
          </div>
          <el-slider
            v-if="isParamEnabled(spec.key)"
            :model-value="getNumericParam(spec.key, spec.defaultValue)"
            :min="spec.min"
            :max="spec.max"
            :step="spec.step"
            :disabled="formDisabled"
            :show-tooltip="false"
            class="llm-slider-bar"
            @update:model-value="setNumericParam(spec.key, Array.isArray($event) ? $event[0] : $event)"
          />
        </div>
      </div>

      <ConfigSection
        title="附加自定义参数"
        description="其它厂商专有参数（每行 key = value，如 seed = 42）"
        :count="extraCustomParamCount"
        collapsible
        :default-open="extraCustomParamCount > 0"
      >
        <el-input
          v-model="extraParamsText"
          type="textarea"
          :rows="3"
          aria-label="模型参数"
          placeholder="seed = 42&#10;stop = END"
          @blur="commitExtraParams"
          @change="commitExtraParams"
        />
      </ConfigSection>
    </ConfigSection>

    </template>
    <PromptReferencePicker
      v-model="promptPickerVisible"
      :project-code="props.projectCode"
      :target-hint="promptInsertTargetHint"
      missing-project-message="当前 Workflow 未绑定归属项目，无法引用项目提示词。提示词引用不支持跨项目。"
      @select="insertPromptReference"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, ref, shallowRef, watch } from 'vue'
import { useFormDisabled } from 'element-plus'
import ConfigSection from './ConfigSection.vue'
import StudioVariableEditor from './StudioVariableEditor.vue'
import LlmSchemaFieldTree from './LlmSchemaFieldTree.vue'
import { Bottom, Coin, Delete, Plus, Reading, Top, View } from '@element-plus/icons-vue'
import type { CanvasNodeData, LlmNodeConfig, LlmPromptMessage, StudioVariableOption } from '@/types/studio'
import { getModelInstances } from '@/api/model'
import { normalizeActiveModelInstances } from '@/utils/modelSelection'
import type { ModelInstance } from '@/types/model'
import ModelSelectEmptyState from '@/components/model/ModelSelectEmptyState.vue'
import PromptReferencePicker, { type PromptReferenceSelection } from '@/components/prompt/PromptReferencePicker.vue'
import { insertSnippetAtSelection, parsePromptReferenceExpr } from '@/utils/promptReference'
import { addField, formatMap, parseMap } from './panelUtils'
import { groupStudioVariableOptions } from './variableOptions'
import {
  buildJsonSchemaPreview,
  inferSchemaFromSampleJson,
  LLM_PARAM_PRESETS,
  STRUCTURED_PARAM_KEYS,
  type LlmParamPreset,
} from './llmSchemaUtils'

const props = defineProps<{
  data: CanvasNodeData
  modelOptions: ModelInstance[]
  modelOptionsLoading: boolean
  modelOptionsLoadError: boolean
  variableOptions: Array<string | StudioVariableOption>
  projectCode?: string | null
}>()

const emit = defineEmits<{
  reloadModelOptions: []
}>()

const formDisabled = useFormDisabled()
const simpleModeAvailable = computed(() => activeMessages.value.length <= 2
  && activeMessages.value.every((message) => ['system', 'user'].includes(message.role) && message.enabled !== false)
  && new Set(activeMessages.value.map((message) => message.role)).size === activeMessages.value.length)
const promptModeOptions = computed(() => [
  { label: '消息编排', value: 'messages' },
  { label: '简洁', value: 'simple', disabled: !simpleModeAvailable.value },
])
interface PendingPromptInsertTarget {
  targetId: string
  textarea: HTMLTextAreaElement | null
  selectionStart: number | null
  selectionEnd: number | null
}

const focusedMessageId = ref('')
const focusedTextarea = shallowRef<HTMLTextAreaElement | null>(null)
const promptPickerVisible = ref(false)
const pendingPromptTarget = shallowRef<PendingPromptInsertTarget | null>(null)
function rememberPromptTarget(id: string, event: FocusEvent) {
  focusedMessageId.value = id
  focusedTextarea.value = event.target as HTMLTextAreaElement
}
function handlePromptModeChange() {
  focusedMessageId.value = ''
  focusedTextarea.value = null
  pendingPromptTarget.value = null
  promptPickerVisible.value = false
  if (config.value.promptTemplateMode === 'simple') syncPromptShortcuts()
}
const variableKeyword = ref('')

const config = computed<LlmNodeConfig>(() => {
  props.data.llmConfig ||= defaultConfig()
  const value = props.data.llmConfig
  value.messages ||= defaultMessages(value.systemPrompt || '', value.userPrompt || '{{ input }}')
  value.contextVariables ||= ['input', 'lastOutput']
  value.modelParams ||= {}
  value.outputFormat ||= 'text'
  value.structuredOutput ??= value.outputFormat === 'json'
  value.strictJsonSchema ??= true
  value.outputSchema ||= []
  value.visionEnabled ??= false
  value.visionInputs ||= []
  value.agentTools ||= []
  value.maxToolIterations ??= 4
  value.promptTemplateMode ||= 'messages'
  return value
})

const activeMessages = computed(() => config.value.messages || [])

function handleModelSelectVisible(visible: boolean) {
  if (visible) emit('reloadModelOptions')
}

const extraParamsText = ref('')
const agentToolsText = ref('')
const sampleJsonPopoverOpen = ref(false)
const sampleJsonText = ref('')
const sampleJsonError = ref('')

interface ModelParamSpec {
  key: 'temperature' | 'topP' | 'maxTokens' | 'presencePenalty' | 'frequencyPenalty'
  label: string
  min: number
  max: number
  step: number
  precision: number
  defaultValue: number
}

const MODEL_PARAM_SPECS: ModelParamSpec[] = [
  { key: 'temperature', label: '温度', min: 0, max: 2, step: 0.1, precision: 2, defaultValue: 0.7 },
  { key: 'topP', label: '核采样', min: 0, max: 1, step: 0.05, precision: 2, defaultValue: 0.9 },
  { key: 'maxTokens', label: '最大输出', min: 64, max: 16384, step: 64, precision: 0, defaultValue: 2048 },
  { key: 'presencePenalty', label: '话题新颖度', min: -2, max: 2, step: 0.1, precision: 2, defaultValue: 0 },
  { key: 'frequencyPenalty', label: '重复惩罚', min: -2, max: 2, step: 0.1, precision: 2, defaultValue: 0 },
]

watch(
  () => props.data,
  () => {
    promptPickerVisible.value = false
    focusedMessageId.value = ''
    focusedTextarea.value = null
    pendingPromptTarget.value = null
    const extra: Record<string, string> = {}
    Object.entries(props.data.llmConfig?.modelParams || {}).forEach(([key, value]) => {
      if (!STRUCTURED_PARAM_KEYS.has(key)) {
        extra[key] = String(value)
      }
    })
    extraParamsText.value = formatMap(extra)
    agentToolsText.value = (props.data.llmConfig?.agentTools || []).join('\n')
  },
  { immediate: true },
)

const extraCustomParamCount = computed(() => (
  Object.keys(config.value.modelParams || {}).filter((key) => !STRUCTURED_PARAM_KEYS.has(key)).length
))

const modelParamsSummary = computed(() => {
  const params = config.value.modelParams || {}
  const parts: string[] = []
  if (params.temperature !== undefined) parts.push(`T=${params.temperature}`)
  if (params.topP !== undefined) parts.push(`TopP=${params.topP}`)
  if (params.maxTokens !== undefined) parts.push(`Max=${params.maxTokens}`)
  return parts.length ? parts.join(' · ') : '温度、最大输出长度等调用参数'
})

const activePresetId = computed(() => {
  const params = config.value.modelParams || {}
  const match = LLM_PARAM_PRESETS.find((preset) => (
    Number(params.temperature) === preset.params.temperature
    && Number(params.topP) === preset.params.topP
  ))
  return match?.id || null
})

const jsonSchemaPreviewText = computed(() => JSON.stringify(
  buildJsonSchemaPreview(config.value.outputSchema || [], config.value.strictJsonSchema !== false),
  null,
  2,
))

function isParamEnabled(key: ModelParamSpec['key']) {
  const params = config.value.modelParams || {}
  return Object.prototype.hasOwnProperty.call(params, key) && params[key] !== undefined && params[key] !== null
}

function getNumericParam(key: ModelParamSpec['key'], fallback: number) {
  const raw = config.value.modelParams?.[key]
  const parsed = Number(raw)
  return Number.isFinite(parsed) ? parsed : fallback
}

function setNumericParam(key: ModelParamSpec['key'], value: number) {
  config.value.modelParams = {
    ...(config.value.modelParams || {}),
    [key]: value,
  }
}

function toggleModelParam(spec: ModelParamSpec, enabled: boolean) {
  const next = { ...(config.value.modelParams || {}) }
  if (enabled) {
    next[spec.key] = spec.defaultValue
  } else {
    delete next[spec.key]
  }
  config.value.modelParams = next
}

function applyParamPreset(preset: LlmParamPreset) {
  config.value.modelParams = {
    ...(config.value.modelParams || {}),
    temperature: preset.params.temperature,
    topP: preset.params.topP,
  }
}

function resetModelParams() {
  config.value.modelParams = {}
  extraParamsText.value = ''
}

function applySampleJson(mode: 'replace' | 'append') {
  sampleJsonError.value = ''
  try {
    const inferred = inferSchemaFromSampleJson(sampleJsonText.value)
    if (mode === 'replace') {
      config.value.outputSchema = inferred
    } else {
      const existing = config.value.outputSchema || []
      const existingNames = new Set(existing.map((f) => f.name))
      config.value.outputSchema = [
        ...existing,
        ...inferred.filter((f) => !existingNames.has(f.name)),
      ]
    }
    sampleJsonPopoverOpen.value = false
    sampleJsonText.value = ''
  } catch (err) {
    sampleJsonError.value = err instanceof Error ? err.message : 'JSON 解析失败'
  }
}

function commitAgentTools() {
  const list = agentToolsText.value
    .split(/[\r\n,]+/)
    .map((item) => item.trim())
    .filter(Boolean)
  config.value.agentTools = [...new Set(list)]
}

const renderedPreview = computed(() => activeMessages.value
  .filter((message) => message.enabled !== false)
  .map((message) => ({
    ...message,
    content: renderPreview(message.content),
  })))

const groupedVariableOptions = computed(() =>
  groupStudioVariableOptions(props.variableOptions, variableKeyword.value),
)

function filterVariableOptions(keyword: string) {
  variableKeyword.value = keyword || ''
}

function handleVariableVisibleChange(visible: boolean) {
  if (!visible) variableKeyword.value = ''
}

function defaultConfig(): LlmNodeConfig {
  return {
    modelInstanceId: '',
    systemPrompt: '',
    userPrompt: '{{ input }}',
    messages: defaultMessages('', '{{ input }}'),
    contextVariables: ['input', 'lastOutput'],
    modelParams: {},
    outputFormat: 'text',
    structuredOutput: false,
    strictJsonSchema: true,
    outputSchema: [],
    visionEnabled: false,
    visionInputs: [],
    agentTools: [],
    maxToolIterations: 4,
    promptTemplateMode: 'messages',
  }
}

function defaultMessages(systemPrompt: string, userPrompt: string): LlmPromptMessage[] {
  return [
    { id: 'system', role: 'system', content: systemPrompt, templateEngine: 'mustache', enabled: true },
    { id: 'user', role: 'user', content: userPrompt, templateEngine: 'mustache', enabled: true },
  ]
}

function addMessage(role: LlmPromptMessage['role']) {
  const message: LlmPromptMessage = {
    id: `msg-${Date.now()}-${Math.random().toString(16).slice(2)}`,
    role,
    content: role === 'user' ? '{{ input }}' : '',
    templateEngine: 'mustache',
    enabled: true,
  }
  config.value.messages = [...activeMessages.value, message]
  focusedMessageId.value = message.id
  focusedTextarea.value = null
  syncPromptShortcuts()
}

function removeMessage(index: number) {
  config.value.messages = activeMessages.value.filter((_, idx) => idx !== index)
  syncPromptShortcuts()
}

function moveMessage(index: number, delta: number) {
  const next = [...activeMessages.value]
  const target = index + delta
  if (target < 0 || target >= next.length) return
  const [item] = next.splice(index, 1)
  next.splice(target, 0, item)
  config.value.messages = next
  syncPromptShortcuts()
}

function appendContextVariable(name: string) {
  if (name && !config.value.contextVariables?.includes(name)) {
    config.value.contextVariables = [...(config.value.contextVariables || []), name]
  }
}

function resolvePromptMessageTarget(targetId: string): LlmPromptMessage | undefined {
  return activeMessages.value.find((message) => message.id === targetId)
    || activeMessages.value.find((message) => message.role === 'system' && message.enabled !== false)
    || [...activeMessages.value].reverse().find((message) => message.role === 'user' && message.enabled !== false)
    || activeMessages.value[activeMessages.value.length - 1]
}

const promptInsertTargetHint = computed(() => {
  const targetId = pendingPromptTarget.value?.targetId || focusedMessageId.value
  if (config.value.promptTemplateMode === 'simple') {
    return targetId === 'simple-user' ? '用户提示词' : '系统提示词'
  }
  const target = resolvePromptMessageTarget(targetId)
  if (!target) return '当前消息'
  const index = activeMessages.value.findIndex((message) => message.id === target.id)
  return index >= 0 ? `第 ${index + 1} 条消息（${target.role.toUpperCase()}）` : `${target.role.toUpperCase()} 消息`
})

function openPromptPicker() {
  if (formDisabled.value) return
  const textarea = focusedTextarea.value?.isConnected ? focusedTextarea.value : null
  pendingPromptTarget.value = {
    targetId: focusedMessageId.value,
    textarea,
    selectionStart: textarea ? textarea.selectionStart : null,
    selectionEnd: textarea ? textarea.selectionEnd : null,
  }
  promptPickerVisible.value = true
}

async function insertPromptReference(selection: PromptReferenceSelection) {
  if (formDisabled.value) return
  const token = selection.token
  const snapshot = pendingPromptTarget.value
  const targetId = snapshot?.targetId || focusedMessageId.value
  const textarea = snapshot?.textarea?.isConnected
    ? snapshot.textarea
    : (focusedTextarea.value?.isConnected ? focusedTextarea.value : null)
  const simple = config.value.promptTemplateMode === 'simple'
  const start = snapshot?.selectionStart ?? (textarea ? textarea.selectionStart : null)
  const end = snapshot?.selectionEnd ?? (textarea ? textarea.selectionEnd : null)

  let caret = 0
  let restoreTextarea: HTMLTextAreaElement | null = null
  if (simple) {
    const isUserTarget = targetId === 'simple-user'
    const matchesSnapshot = targetId === 'simple-user' || targetId === 'simple-system'
    const current = isUserTarget ? (config.value.userPrompt || '') : (config.value.systemPrompt || '')
    const inserted = insertSnippetAtSelection(
      current,
      token,
      matchesSnapshot ? start : current.length,
      matchesSnapshot ? end : current.length,
    )
    caret = inserted.caret
    restoreTextarea = matchesSnapshot ? textarea : null
    if (isUserTarget) config.value.userPrompt = inserted.text
    else config.value.systemPrompt = inserted.text
    syncSimpleMessages()
  } else {
    const target = resolvePromptMessageTarget(targetId)
    if (!target) return
    const matchesSnapshot = target.id === targetId
    const current = target.content || ''
    const inserted = insertSnippetAtSelection(
      current,
      token,
      matchesSnapshot ? start : current.length,
      matchesSnapshot ? end : current.length,
    )
    caret = inserted.caret
    restoreTextarea = matchesSnapshot ? textarea : null
    target.content = inserted.text
    syncPromptShortcuts()
  }
  pendingPromptTarget.value = null
  await nextTick()
  if (restoreTextarea?.isConnected) {
    restoreTextarea.focus()
    restoreTextarea.setSelectionRange(caret, caret)
  }
}

async function insertVariable(name: string) {
  if (formDisabled.value) return
  const token = `{{ ${name} }}`
  const simple = config.value.promptTemplateMode === 'simple'
  const target = activeMessages.value.find((message) => message.id === focusedMessageId.value)
    || [...activeMessages.value].reverse().find((message) => message.role === 'user')
    || activeMessages.value[activeMessages.value.length - 1]
  const system = simple && focusedMessageId.value === 'simple-system'
  const content = simple ? (system ? config.value.systemPrompt || '' : config.value.userPrompt || '') : target?.content || ''
  const textarea = focusedTextarea.value?.isConnected ? focusedTextarea.value : null
  const start = textarea?.selectionStart ?? content.length
  const end = textarea?.selectionEnd ?? content.length
  const next = content.slice(0, start) + token + content.slice(end)
  if (simple) {
    if (system) config.value.systemPrompt = next
    else config.value.userPrompt = next
    syncSimpleMessages()
  } else if (target) {
    target.content = next
    syncPromptShortcuts()
  }
  if (!config.value.contextVariables?.includes(name)) {
    config.value.contextVariables = [...(config.value.contextVariables || []), name]
  }
  await nextTick()
  textarea?.focus()
  textarea?.setSelectionRange(start + token.length, start + token.length)
}

function syncPromptShortcuts() {
  const system = activeMessages.value.find((message) => message.role === 'system' && message.enabled !== false)
  const user = [...activeMessages.value].reverse().find((message) => message.role === 'user' && message.enabled !== false)
  config.value.systemPrompt = system?.content || ''
  config.value.userPrompt = user?.content || '{{ input }}'
}

function syncSimpleMessages() {
  config.value.messages = defaultMessages(config.value.systemPrompt || '', config.value.userPrompt || '{{ input }}')
}

function handleOutputFormatChange() {
  config.value.structuredOutput = config.value.outputFormat === 'json'
}

function handleStructuredChange() {
  config.value.outputFormat = config.value.structuredOutput ? 'json' : 'text'
}

function renderPreview(text: string) {
  return (text || '').replace(/\{\{\s*([^}]+?)\s*}}/g, (_, key) => {
    const name = String(key).trim()
    const promptRef = parsePromptReferenceExpr(name)
    if (promptRef) {
      const target = promptRef.mode === 'version' ? `v${promptRef.version}` : 'production'
      return `[提示词引用:${promptRef.promptKey}@${target}]`
    }
    return `<${name}>`
  })
}

function commitExtraParams() {
  const parsed = parseMap(extraParamsText.value)
  const next: Record<string, unknown> = {}
  Object.entries(config.value.modelParams || {}).forEach(([key, value]) => {
    if (STRUCTURED_PARAM_KEYS.has(key)) next[key] = value
  })
  Object.entries(parsed).forEach(([key, value]) => {
    if (value === 'true' || value === 'false') next[key] = value === 'true'
    else if (value !== '' && Number.isFinite(Number(value))) next[key] = Number(value)
    else next[key] = value
  })
  config.value.modelParams = next
}
const mediaOptions=ref<ModelInstance[]>([])
function setOperation(value: LlmNodeConfig['modelOperation']) {
  config.value.modelOperation=value
  config.value.modelInstanceId=''
  config.value.mediaInput=value==='TTS'?'input':'params.file'
}
watch(() => config.value.modelOperation, async (type,_,cleanup) => {
  let active=true
  cleanup(()=>{active=false})
  mediaOptions.value=[]
  if (!type) return
  try {
    const {data}=await getModelInstances({modelType:type})
    if(active) mediaOptions.value=normalizeActiveModelInstances(data,type).filter(i=>!i.projectCode || i.projectCode===props.projectCode)
  } catch { if(active) mediaOptions.value=[] }
},{immediate:true})
</script>

<style scoped lang="scss" src="./llm-panel.scss"></style>
<style lang="scss">
.prompt-variable-picker { display: grid; gap: 10px; }
.prompt-variable-list { max-height: 300px; overflow-y: auto; }
.prompt-variable-group { display: grid; gap: 3px; margin-bottom: 10px; }
.prompt-variable-group > span { padding: 4px 6px; color: var(--text-muted); font-size: 11px; }
.prompt-variable-group .el-button { height: auto; padding: 7px 8px; margin: 0; justify-content: flex-start; }
.prompt-variable-group .el-button > span { display: grid; gap: 3px; min-width: 0; text-align: left; }
.prompt-variable-group .el-button span span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--text-primary); font-size: 12px; }
.prompt-variable-group code { color: var(--brand-primary); font: 11px/1.5 Consolas, monospace; }
.prompt-preview { max-height: 420px; overflow-y: auto; }
.preview-hint { margin: 0 0 12px; color: var(--text-muted); font-size: 12px; }
.preview-message { padding: 10px 0; border-top: 1px solid var(--border-divider); }
.preview-message strong { color: var(--brand-primary); font: 11px/1.5 Consolas, monospace; }
.preview-message pre { margin: 6px 0 0; color: var(--text-primary); font-size: 12px; line-height: 1.65; white-space: pre-wrap; overflow-wrap: anywhere; }
.schema-import-popover { display: grid; gap: 8px; }
.schema-import-error { margin: 0; color: var(--status-danger); font-size: 12px; }
.schema-import-actions { display: flex; justify-content: flex-end; gap: 8px; }
.schema-preview-pre { margin: 0; padding: 8px; border-radius: 6px; background: var(--surface-solid-control); color: var(--text-primary); font: 11px/1.55 Consolas, monospace; overflow-x: auto; }
</style>
