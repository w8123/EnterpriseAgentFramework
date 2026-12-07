<template>
  <div class="node-specific-panel">
    <ConfigSection title="文本模板" description="引用变量生成文本，供后续节点继续使用">
      <LiquidGlassNotice
        title="生成的文本供后续节点使用；最终回复请使用回复节点。缺失变量会替换为空字符串。"
        type="info"
        class="panel-alert"
        source="backdrop"
      />
      <div class="field-table-head">
        <strong>模板内容</strong>
        <StudioVariableInsertButton :variable-options="variableOptions" @insert="insertVariable" />
      </div>
      <el-form-item>
        <StudioVariableEditor
          ref="textareaRef"
          v-model="templateText"
          :variable-options="variableOptions"
          :rows="8"
          fullscreen-title="编辑文本模板"
          placeholder="例如：订单 {{ var.orderId }} 状态为 {{ lastOutput }}"
        />
      </el-form-item>
    </ConfigSection>
  </div>
</template>

<script setup lang="ts">
import ConfigSection from './ConfigSection.vue'
import StudioVariableEditor from './StudioVariableEditor.vue'
import StudioVariableInsertButton from './StudioVariableInsertButton.vue'
import { computed, nextTick, ref } from 'vue'
import type { CanvasNodeData, StudioVariableOption } from '@/types/studio'
import { LiquidGlassNotice } from '@/components/common/liquid-glass'

const props = defineProps<{
  data: CanvasNodeData
  variableOptions?: Array<string | StudioVariableOption>
}>()

const textareaRef = ref<{ textarea?: HTMLTextAreaElement } | null>(null)

const templateText = computed({
  get: () => props.data.template || '',
  set: (value: string) => {
    props.data.template = value
    props.data.writeToAnswer = false
  },
})

async function insertVariable(token: string) {
  const current = props.data.template || ''
  const el = textareaRef.value?.textarea
  const start = el?.selectionStart ?? current.length
  const end = el?.selectionEnd ?? current.length
  props.data.template = current.slice(0, start) + token + current.slice(end)
  props.data.writeToAnswer = false
  await nextTick()
  el?.focus()
  el?.setSelectionRange(start + token.length, start + token.length)
}
</script>

<style scoped>
.panel-alert {
  margin-bottom: 4px;
}
</style>
