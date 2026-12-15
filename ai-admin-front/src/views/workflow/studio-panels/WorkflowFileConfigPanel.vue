<template>
  <div class="node-specific-panel">
    <ConfigSection :title="sectionTitle" :description="sectionDescription">
      <el-form-item label="来源表达式">
        <StudioVariableSelect
          v-model="config.sourceExpression"
          :variable-options="variableOptions"
          :preferred-types="preferredTypes"
          :placeholder="sourcePlaceholder"
        />
      </el-form-item>
      <el-form-item v-if="isFileOutput" label="报告文件名">
        <el-input v-model="config.fileName" placeholder="report.txt" />
      </el-form-item>
    </ConfigSection>
  </div>
</template>

<script setup lang="ts">
import ConfigSection from './ConfigSection.vue'
import StudioVariableSelect from './StudioVariableSelect.vue'
import { computed } from 'vue'
import type { CanvasNodeData, StudioVariableOption, WorkflowFileConfig } from '@/types/studio'


const props = defineProps<{
  data: CanvasNodeData
  variableOptions?: Array<string | StudioVariableOption>
}>()

const isFileOutput = computed(() => props.data.kind === 'fileOutput')
const sectionTitle = computed(() => (isFileOutput.value ? '文件输出' : '文件输入'))
const sectionDescription = computed(() =>
  isFileOutput.value
    ? '默认读取 lastOutput，将结果存入员工的定时报表箱。支持 txt、json、csv、xlsx、docx，最多 4 MiB。表格需要对象数组。可用下游知识写入节点归档 text 字段。'
    : '读取当前工作流作用域内的 reachai-file:// 文件引用（默认 params.file），将文件解析为文本。',
)
const preferredTypes = computed<Array<'string' | 'object' | 'array' | 'file'>>(() =>
  isFileOutput.value ? ['string', 'object', 'array'] : ['file', 'string'],
)
const sourcePlaceholder = computed(() =>
  isFileOutput.value ? 'lastOutput / nodeOutput.table.rows' : 'params.file',
)

const config = computed<WorkflowFileConfig>(() => {
  props.data.fileConfig ||= isFileOutput.value
    ? { sourceExpression: 'lastOutput', fileName: 'report.txt' }
    : { sourceExpression: 'params.file' }
  if (isFileOutput.value) {
    props.data.fileConfig.fileName ??= 'report.txt'
  }
  return props.data.fileConfig
})
</script>
