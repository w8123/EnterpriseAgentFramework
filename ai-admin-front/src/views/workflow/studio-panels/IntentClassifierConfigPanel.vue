<template>
  <div class="node-specific-panel">
    <ConfigSection title="分类方式">
      <el-form-item label="分类策略">
        <el-segmented v-model="config.strategy" :options="strategyOptions" />
      </el-form-item>
      <el-form-item label="输入表达式">
        <StudioVariableSelect
          v-model="config.inputExpression"
          :variable-options="variableOptions"
          placeholder="input / lastOutput / params.question"
        />
      </el-form-item>
      <template v-if="showLlmSettings">
        <el-form-item label="模型实例">
          <el-select
            v-model="config.modelInstanceId"
            filterable
            placeholder="选择用于分类的模型"
            style="width: 100%"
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
        <el-form-item label="置信度阈值">
          <el-input-number v-model="config.confidenceThreshold" :min="0" :max="1" :step="0.05" style="width: 100%" />
        </el-form-item>
        <ConfigSection
          title="自定义提示词"
          description="留空使用内置分类规则"
          collapsible
          :default-open="!!config.llmPrompt"
        >
          <div class="field-table-head">
            <strong>LLM Prompt</strong>
            <StudioVariableInsertButton :variable-options="variableOptions" @insert="insertIntoPrompt" />
          </div>
          <el-form-item>
            <el-input
              v-model="config.llmPrompt"
              type="textarea"
              :rows="3"
              placeholder="留空则使用内置分类提示；可用 {{ input }} 等模板变量"
            />
          </el-form-item>
        </ConfigSection>
      </template>
    </ConfigSection>
    <ConfigSection title="分类分支" description="命中分类时走对应连线，否则走默认分支">
      <div class="field-table-head">
        <strong>分类分支</strong>
        <el-button size="small" type="primary" plain @click="addClass">添加分类</el-button>
      </div>
      <div v-for="(item, index) in config.classes" :key="index" class="classifier-row">
        <el-input v-model="item.id" placeholder="分支标识" />
        <el-input v-model="item.label" placeholder="显示名" />
        <el-input v-model="item.description" placeholder="语义描述（LLM/HYBRID 推荐填写）" />
        <el-input
          v-if="showKeywordSettings"
          v-model="keywordDrafts[index]"
          placeholder="关键词，支持中英文逗号分隔"
          @blur="commitKeywords(index)"
          @change="commitKeywords(index)"
        />
        <el-button text type="danger" @click="removeClass(index)">删除</el-button>
      </div>
      <el-form-item label="默认分支">
        <el-input v-model="config.defaultRoute" placeholder="else" />
      </el-form-item>
    </ConfigSection>
  </div>
</template>

<script setup lang="ts">
import ConfigSection from './ConfigSection.vue'
import StudioVariableSelect from './StudioVariableSelect.vue'
import StudioVariableInsertButton from './StudioVariableInsertButton.vue'
import { computed, ref, watch } from 'vue'
import type { CanvasNodeData, IntentClassifierNodeConfig, StudioVariableOption } from '@/types/studio'
import type { ModelInstance } from '@/types/model'
import ModelSelectEmptyState from '@/components/model/ModelSelectEmptyState.vue'
import { classifierOutputPorts } from '@/utils/studio'

const props = defineProps<{
  data: CanvasNodeData
  modelOptions: ModelInstance[]
  modelOptionsLoading: boolean
  modelOptionsLoadError: boolean
  variableOptions?: Array<string | StudioVariableOption>
}>()

const emit = defineEmits<{
  reloadModelOptions: []
}>()

const strategyOptions = [
  { label: '关键词', value: 'KEYWORD' },
  { label: '模型分类', value: 'LLM' },
  { label: '混合', value: 'HYBRID' },
]

const config = computed<IntentClassifierNodeConfig>(() => {
  props.data.classifierConfig ||= {
    inputExpression: 'input',
    strategy: 'KEYWORD',
    classes: [{ id: 'matched', label: 'Matched', keywords: [] }],
    defaultRoute: 'else',
    modelInstanceId: '',
    confidenceThreshold: 0.7,
    llmPrompt: '',
  }
  props.data.classifierConfig.strategy ||= 'KEYWORD'
  props.data.classifierConfig.confidenceThreshold ??= 0.7
  props.data.classifierConfig.modelInstanceId ||= ''
  props.data.classifierConfig.llmPrompt ||= ''
  return props.data.classifierConfig
})

const showKeywordSettings = computed(() => config.value.strategy !== 'LLM')
const showLlmSettings = computed(() => config.value.strategy === 'LLM' || config.value.strategy === 'HYBRID')
const keywordDrafts = ref<string[]>([])

function syncKeywordDrafts() {
  keywordDrafts.value = (config.value.classes || []).map((item) => (item.keywords || []).join(', '))
}

watch(
  () => [props.data, config.value.classes.length],
  () => syncKeywordDrafts(),
  { immediate: true },
)

function handleModelSelectVisible(visible: boolean) {
  if (visible) emit('reloadModelOptions')
}

function addClass() {
  const used = new Set(config.value.classes.map((c) => c.id))
  let idx = config.value.classes.length + 1
  while (used.has(`route_${idx}`)) idx += 1
  config.value.classes.push({
    id: `route_${idx}`,
    label: `分支 ${idx}`,
    description: '',
    keywords: [],
  })
  keywordDrafts.value.push('')
}

function removeClass(index: number) {
  config.value.classes.splice(index, 1)
  keywordDrafts.value.splice(index, 1)
}

function commitKeywords(index: number) {
  const item = config.value.classes[index]
  if (!item) return
  item.keywords = splitKeywords(keywordDrafts.value[index] || '')
  keywordDrafts.value[index] = item.keywords.join(', ')
}

function insertIntoPrompt(token: string) {
  config.value.llmPrompt = `${config.value.llmPrompt || ''}${token}`
}

watch(config, (value) => {
  props.data.outputs = classifierOutputPorts(value)
}, { deep: true, immediate: true })

function splitKeywords(value: string) {
  return (value || '')
    .split(/[,，]/)
    .map((item) => item.trim())
    .filter(Boolean)
}
</script>
