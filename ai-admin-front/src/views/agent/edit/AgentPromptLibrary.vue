<template>
  <el-button
    link
    :icon="Reading"
    :disabled="disabled"
    @click="openPicker"
  >
    引用提示词
  </el-button>
  <PromptReferencePicker
    v-model="visible"
    allow-copy
    @copy="emit('copy', $event)"
    :independent="independentAgent"
    :project-code="resolvedProjectCode"
    :project-label="resolvedProjectLabel"
    :target-hint="targetHint"
    missing-project-message="请先在「基本信息」中选择所属项目，再引用同项目提示词。提示词引用不支持跨项目。"
    @select="handleSelect"
  />
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { Reading } from '@element-plus/icons-vue'
import PromptReferencePicker, { type PromptReferenceSelection } from '@/components/prompt/PromptReferencePicker.vue'
import { useAgentEditorContext } from './useAgentEditor'

const props = withDefaults(defineProps<{
  disabled?: boolean
  targetHint?: string
}>(), {
  disabled: false,
  targetHint: '工作要求（当前光标位置）',
})

const emit = defineEmits<{
  copy: [text: string]
  beforeOpen: []
  insert: [selection: PromptReferenceSelection]
}>()

const { form, independentAgent, projectCodeById, projectSummaryLabel } = useAgentEditorContext()
const visible = ref(false)

const resolvedProjectCode = computed(() => (
  (form.projectCode || projectCodeById?.(form.projectId) || '').trim()
))

const resolvedProjectLabel = computed(() => {
  if (!resolvedProjectCode.value) return ''
  return projectSummaryLabel?.value || resolvedProjectCode.value
})

function openPicker() {
  if (props.disabled) return
  emit('beforeOpen')
  visible.value = true
}

function handleSelect(selection: PromptReferenceSelection) {
  emit('insert', selection)
}
</script>
