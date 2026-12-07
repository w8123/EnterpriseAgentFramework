<template>
  <div class="node-specific-panel">
    <ConfigSection title="回复内容" description="把模板内容写入最终回答">
      <div class="field-table-head">
        <strong>回复模板</strong>
        <StudioVariableInsertButton :variable-options="variableOptions" @insert="insertVariable" />
      </div>
      <el-form-item>
        <StudioVariableEditor
          ref="textareaRef"
          :model-value="templateValue"
          :variable-options="variableOptions"
          :rows="7"
          fullscreen-title="编辑回复模板"
          placeholder="例如：已查询到 {{ lastOutput }}，也可以引用 outputAlias 字段。"
          @update:model-value="updateTemplate(String($event || ''))"
        />
      </el-form-item>
      <el-form-item label="直达回答">
        <el-switch
          :model-value="Boolean(config.directAnswer)"
          @update:model-value="updateDirectAnswer(Boolean($event))"
        />
        <div class="answer-direct-hint">
          开启后，只读流程命中时助手会把这段内容原样作为最终回答，不再多轮推理和改写，更快也更省 token。请确认模板内容可以直接给员工看。
        </div>
      </el-form-item>
      <el-form-item label="继续执行下游">
        <el-switch
          :model-value="Boolean(config.continueAfterAnswer)"
          @update:model-value="updateContinueAfterAnswer(Boolean($event))"
        />
        <div class="answer-direct-hint">
          开启后，输出该回复后不会立即结束流程，而是继续沿下游连线执行（适用于分阶段进度播报或回复后的记录节点）。
        </div>
      </el-form-item>
    </ConfigSection>
  </div>
</template>

<script setup lang="ts">
import ConfigSection from './ConfigSection.vue'
import StudioVariableEditor from './StudioVariableEditor.vue'
import StudioVariableInsertButton from './StudioVariableInsertButton.vue'
import { computed, nextTick, ref } from 'vue'
import type { AnswerNodeConfig, CanvasNodeData, StudioVariableOption } from '@/types/studio'

const props = defineProps<{
  data: CanvasNodeData
  variableOptions?: Array<string | StudioVariableOption>
}>()

const textareaRef = ref<{ textarea?: HTMLTextAreaElement } | null>(null)

const config = computed<AnswerNodeConfig>(() => props.data.answerConfig || {
  template: props.data.template || '{{ lastOutput }}',
})

const templateValue = computed(() => config.value.template ?? props.data.template ?? '')

function ensureConfig(): AnswerNodeConfig {
  if (!props.data.answerConfig) {
    props.data.answerConfig = { template: props.data.template || '{{ lastOutput }}' }
  }
  return props.data.answerConfig
}

function updateTemplate(value: string) {
  ensureConfig().template = value
  props.data.template = value
  props.data.writeToAnswer = true
}

function updateDirectAnswer(value: boolean) {
  ensureConfig().directAnswer = value
  props.data.writeToAnswer = true
}

function updateContinueAfterAnswer(value: boolean) {
  ensureConfig().continueAfterAnswer = value
  props.data.writeToAnswer = true
}

async function insertVariable(token: string) {
  const current = templateValue.value
  const el = textareaRef.value?.textarea
  const start = el?.selectionStart ?? current.length
  const end = el?.selectionEnd ?? current.length
  updateTemplate(current.slice(0, start) + token + current.slice(end))
  await nextTick()
  el?.focus()
  el?.setSelectionRange(start + token.length, start + token.length)
}
</script>

<style scoped lang="scss">
.answer-direct-hint {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--text-secondary);
}
</style>
