<template>
  <el-select
    :model-value="modelValue"
    filterable
    allow-create
    default-first-option
    :clearable="clearable"
    :disabled="disabled"
    :filter-method="onFilter"
    :placeholder="placeholder"
    popper-class="studio-variable-select"
    style="width: 100%"
    @visible-change="onVisibleChange"
    @update:model-value="onUpdate"
  >
    <el-option-group v-for="group in grouped" :key="group.group" :label="group.group">
      <el-option
        v-for="item in group.options"
        :key="item.value"
        :label="item.value"
        :value="item.value"
      >
        <div class="variable-option">
          <div class="variable-option-head">
            <strong>{{ item.label }}</strong>
            <span class="variable-type-badge" :class="`is-${item.valueType || 'any'}`">
              {{ formatVariableTypeBadge(item.valueType) }}
            </span>
          </div>
          <span>{{ item.value }}</span>
          <em v-if="item.description && item.description !== item.value">{{ item.description }}</em>
        </div>
      </el-option>
    </el-option-group>
  </el-select>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import type { FieldType, StudioVariableOption } from '@/types/studio'
import { formatVariableTypeBadge, groupStudioVariableOptions } from './variableOptions'

const props = withDefaults(defineProps<{
  modelValue?: string
  variableOptions?: Array<string | StudioVariableOption>
  extraOptions?: StudioVariableOption[]
  preferredTypes?: Array<FieldType | 'any'>
  placeholder?: string
  disabled?: boolean
  clearable?: boolean
}>(), {
  modelValue: '',
  placeholder: '选择变量或输入表达式',
  disabled: false,
  clearable: true,
})

const emit = defineEmits<{
  'update:modelValue': [value: string]
}>()

const keyword = ref('')

const grouped = computed(() => groupStudioVariableOptions(
  props.variableOptions,
  keyword.value,
  props.extraOptions || [],
  true,
  props.preferredTypes || [],
))

function onFilter(val: string) {
  keyword.value = val || ''
}

function onVisibleChange(visible: boolean) {
  if (!visible) keyword.value = ''
}

function onUpdate(val: unknown) {
  emit('update:modelValue', val == null ? '' : String(val))
}
</script>

<style scoped lang="scss">
.variable-option-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.variable-type-badge {
  flex-shrink: 0;
  padding: 0 5px;
  border-radius: 4px;
  background: var(--surface-glass-inset);
  color: var(--text-muted);
  font-family: Consolas, Monaco, monospace;
  font-size: 10px;
  font-weight: 700;
  line-height: 16px;
}

.variable-type-badge.is-string {
  color: var(--brand-primary);
  background: color-mix(in srgb, var(--brand-primary) 12%, transparent);
}

.variable-type-badge.is-number,
.variable-type-badge.is-integer {
  color: var(--status-info);
  background: color-mix(in srgb, var(--status-info) 12%, transparent);
}

.variable-type-badge.is-array {
  color: var(--status-warning);
  background: color-mix(in srgb, var(--status-warning) 14%, transparent);
}

.variable-type-badge.is-object,
.variable-type-badge.is-file {
  color: var(--status-success);
  background: color-mix(in srgb, var(--status-success) 12%, transparent);
}
</style>
