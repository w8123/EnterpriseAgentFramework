<template>
  <div class="project-background-field">
    <div class="project-background-field__toolbar">
      <label v-if="showLabel" :for="inputId" class="project-background-field__label">
        <span>{{ label }}</span>
        <small class="project-background-field__optional">选填</small>
      </label>
      <span v-else class="project-background-field__subhead">共享业务背景说明（选填）</span>

      <div class="project-background-field__tools">
        <LiquidGlassButton
          link
          type="primary"
          size="small"
          source="backdrop"
          :icon="DocumentAdd"
          :disabled="disabled || hasAllTemplateSections"
          data-testid="project-background-template-btn"
          @click="handleApplyTemplate"
        >
          {{ templateButtonLabel }}
        </LiquidGlassButton>
        <span
          class="project-background-field__count"
          :class="{ 'is-over': charCount > PROJECT_BACKGROUND_MAX_LENGTH }"
          data-testid="project-background-count"
        >
          {{ charCount }} / {{ PROJECT_BACKGROUND_MAX_LENGTH }}
        </span>
      </div>
    </div>

    <el-input
      :id="inputId"
      :model-value="displayValue"
      type="textarea"
      :autosize="{ minRows, maxRows }"
      :maxlength="PROJECT_BACKGROUND_MAX_LENGTH"
      :disabled="disabled"
      :aria-label="label"
      placeholder="例如，本系统用于采购申请和合同审批。业务人员说的“待办”指等待本人审批的单据。"
      class="project-background-field__textarea"
      data-testid="project-background-input"
      @update:model-value="handleInput"
    />

    <p class="project-background-field__hint" data-testid="project-background-guidance">
      {{ PROJECT_BACKGROUND_GUIDANCE }}
    </p>
    <p
      v-if="unloadedHint && modelValue === undefined"
      class="project-background-field__hint is-preserve-note"
      role="status"
      data-testid="project-background-unloaded-hint"
    >
      {{ unloadedHint }}
    </p>
  </div>
</template>

<script setup lang="ts">
import { computed, useId } from 'vue'
import { ElMessage } from 'element-plus'
import { DocumentAdd } from '@element-plus/icons-vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import {
  PROJECT_BACKGROUND_GUIDANCE,
  PROJECT_BACKGROUND_MAX_LENGTH,
  PROJECT_BACKGROUND_TEMPLATE_SECTIONS,
  applyProjectBackgroundTemplate,
  normalizeProjectBackgroundLineEndings,
  projectBackgroundUtf16Length,
} from '@/views/registry/projectBackground'

const props = withDefaults(defineProps<{
  modelValue?: string | null
  disabled?: boolean
  minRows?: number
  maxRows?: number
  label?: string
  showLabel?: boolean
  unloadedHint?: string
}>(), {
  modelValue: undefined,
  disabled: false,
  minRows: 4,
  maxRows: 10,
  label: '项目背景',
  showLabel: true,
  unloadedHint: '',
})

const emit = defineEmits<{
  'update:modelValue': [value: string]
}>()

const inputId = `project-background-input-${useId()}`

const displayValue = computed(() =>
  props.modelValue ? normalizeProjectBackgroundLineEndings(props.modelValue) : '',
)
const charCount = computed(() => projectBackgroundUtf16Length(props.modelValue))
const hasContent = computed(() => Boolean(displayValue.value.trim()))

const hasAllTemplateSections = computed(() => {
  const text = displayValue.value
  return Boolean(text.trim())
    && PROJECT_BACKGROUND_TEMPLATE_SECTIONS.every(section => text.includes(section.heading))
})

const templateButtonLabel = computed(() => {
  if (!hasContent.value) return '填入模板'
  if (hasAllTemplateSections.value) return '已含模板'
  return '补充模板'
})

function handleInput(nextValue: string) {
  emit('update:modelValue', normalizeProjectBackgroundLineEndings(nextValue))
}

function handleApplyTemplate() {
  if (props.disabled) return
  const result = applyProjectBackgroundTemplate(props.modelValue)
  if (!result.applied) {
    if (result.reason === 'exceeds_max_length') {
      ElMessage.warning(`剩余字数不足以补充模板（上限 ${PROJECT_BACKGROUND_MAX_LENGTH} 字符），已有内容已保留`)
    }
    return
  }
  emit('update:modelValue', result.value)
}
</script>

<style scoped lang="scss">
.project-background-field {
  display: grid;
  gap: 6px;
  min-width: 0;
}

.project-background-field__toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 6px 12px;
  min-width: 0;
}

.project-background-field__label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--text-secondary);
  font-size: 13px;
  font-weight: 600;
  line-height: 1.5;
}

.project-background-field__optional,
.project-background-field__subhead {
  color: var(--text-muted);
  font-size: 12px;
  font-weight: 400;
  line-height: 1.5;
}

.project-background-field__tools {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  margin-left: auto;
}

.project-background-field__count {
  color: var(--text-muted);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  line-height: 18px;

  &.is-over {
    color: var(--status-danger);
    font-weight: 600;
  }
}

.project-background-field__textarea :deep(.el-textarea__inner) {
  padding: 10px 12px;
  font-family: var(--font-family-sans);
  font-size: 13px;
  line-height: 1.6;
}

.project-background-field__hint {
  margin: 0;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.55;

  &.is-preserve-note {
    color: var(--status-warning);
  }
}
</style>
