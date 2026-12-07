<template>
  <div class="node-specific-panel">
    <ConfigSection title="聚合规则" description="把多个分支或上游变量整理成下游需要的结果">
      <el-form-item label="聚合模式">
        <el-segmented
          :model-value="config.mode"
          :options="modeOptions"
          @update:model-value="write({ mode: $event as VariableAggregateNodeConfig['mode'] })"
        />
      </el-form-item>
      <div v-if="config.mode === 'first_non_empty'" class="hint">
        按顺序返回第一个非空变量的值，适合汇合多条条件分支或分类分支的结果（对标 Dify 变量聚合器）。
      </div>
      <el-form-item v-if="config.mode === 'text'" label="文本模板">
        <div class="panel-field-toolbar">
          <span class="hint">支持 <code v-pre>{{ 名称 }}</code> 或上下文变量</span>
          <StudioVariableInsertButton :variable-options="variableOptions" @insert="insertIntoTemplate" />
        </div>
        <el-input
          ref="templateInputRef"
          :model-value="config.template || ''"
          type="textarea"
          :rows="4"
          placeholder="{{ itemA }} - {{ itemB }}"
          @update:model-value="write({ template: String($event || '') })"
        />
      </el-form-item>
      <div class="field-table-head">
        <strong>聚合项</strong>
        <el-button size="small" type="primary" plain @click="addItem">添加项</el-button>
      </div>
      <div v-for="(item, index) in config.items" :key="index" class="aggregate-row">
        <el-input
          :model-value="item.name"
          :placeholder="config.mode === 'object' || config.mode === 'text' ? '字段名称' : '标签（可选）'"
          @update:model-value="updateItem(index, { name: String($event || '') })"
        />
        <StudioVariableSelect
          :model-value="item.source"
          :variable-options="variableOptions"
          placeholder="来源，如 var.result / nodeOutput.n1 / input"
          @update:model-value="updateItem(index, { source: $event })"
        />
        <el-button text type="danger" @click="removeItem(index)">删除</el-button>
      </div>
      <div v-if="!config.items.length" class="panel-empty-row">请至少添加一个聚合来源项。</div>
    </ConfigSection>
  </div>
</template>

<script setup lang="ts">
import ConfigSection from './ConfigSection.vue'
import StudioVariableSelect from './StudioVariableSelect.vue'
import StudioVariableInsertButton from './StudioVariableInsertButton.vue'
import { computed, ref } from 'vue'
import type { CanvasNodeData, StudioVariableOption, VariableAggregateNodeConfig } from '@/types/studio'

const props = defineProps<{
  data: CanvasNodeData
  variableOptions?: Array<string | StudioVariableOption>
}>()

const modeOptions = [
  { label: '对象', value: 'object' },
  { label: '数组', value: 'array' },
  { label: '文本', value: 'text' },
  { label: '取首个非空', value: 'first_non_empty' },
]

const DEFAULT_CONFIG: VariableAggregateNodeConfig = {
  mode: 'object',
  items: [{ name: 'value', source: 'lastOutput' }],
  template: '',
}

const config = computed<VariableAggregateNodeConfig>(() => props.data.aggregateConfig || DEFAULT_CONFIG)
const templateInputRef = ref<{ textarea?: HTMLTextAreaElement } | null>(null)

function ensureConfig(): VariableAggregateNodeConfig {
  if (!props.data.aggregateConfig) {
    props.data.aggregateConfig = {
      mode: DEFAULT_CONFIG.mode,
      items: DEFAULT_CONFIG.items.map((item) => ({ ...item })),
      template: '',
    }
  }
  return props.data.aggregateConfig
}

function write(patch: Partial<VariableAggregateNodeConfig>) {
  Object.assign(ensureConfig(), patch)
}

function addItem() {
  const cfg = ensureConfig()
  cfg.items.push({
    name: `item_${cfg.items.length + 1}`,
    source: 'lastOutput',
  })
}

function updateItem(index: number, patch: Partial<{ name: string; source: string }>) {
  const item = ensureConfig().items[index]
  if (item) Object.assign(item, patch)
}

function removeItem(index: number) {
  ensureConfig().items.splice(index, 1)
}

function insertIntoTemplate(token: string) {
  const current = config.value.template || ''
  const el = templateInputRef.value?.textarea
  const start = el?.selectionStart ?? current.length
  const end = el?.selectionEnd ?? current.length
  write({ template: current.slice(0, start) + token + current.slice(end) })
}
</script>

<style scoped>
.panel-field-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
  margin-bottom: 6px;
}
</style>
