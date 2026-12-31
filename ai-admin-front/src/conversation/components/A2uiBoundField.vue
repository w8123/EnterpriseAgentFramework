<template>
  <label v-if="node" class="reachai-interaction__field" :data-catalog-component="node.component">
    <span>{{ node.label }}<em v-if="field.required">*</em></span>
    <input v-if="node.component === 'CheckBox'" v-bind="attrs" type="checkbox" :checked="modelValue === true"
      @change="change(($event.target as HTMLInputElement).checked)">
    <select v-else-if="node.component === 'ChoicePicker'" v-bind="attrs"
      :multiple="node.variant === 'multipleSelection'" v-model="selected">
      <option v-for="(opt, i) in node.options" :key="opt.value" :value="field.options?.[i]?.value">{{ opt.label }}</option>
    </select>
    <input v-else-if="node.component === 'DateTimeInput'" v-bind="attrs" type="date" :value="modelValue"
      @input="change(($event.target as HTMLInputElement).value)">
    <textarea v-else-if="node.variant === 'longText'" v-bind="attrs" class="resize-none" rows="3"
      :value="String(modelValue ?? '')" @input="change(($event.target as HTMLTextAreaElement).value)" />
    <input v-else-if="node.variant === 'number'" v-bind="attrs" type="number" :value="modelValue"
      :step="field.type === 'number' ? 'any' : '1'" @input="numberInput">
    <input v-else v-bind="attrs" type="text" :maxlength="maxlength" :value="modelValue"
      @input="change(($event.target as HTMLInputElement).value)">
  </label>
  <slot v-else />
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { UiFieldPayload } from '../core/conversationTypes'
import { type boundForm, catalogInput } from '../renderers/boundCatalog'

type Value = string | number | boolean | string[]
const props = defineProps<{
  field: UiFieldPayload
  projection?: ReturnType<typeof boundForm>['createSurface']
  index: number
  modelValue?: Value
  disabled?: boolean
  invalid?: boolean
  errorId?: string
  maxlength?: number
}>()
const emit = defineEmits<{ 'update:modelValue': [value: Value] }>()
const node = computed(() => {
  if (!props.projection) return catalogInput(props.field, props.index)
  const item = props.projection.components.find(item => item.id === 'field' + props.index)
  if (item && item.component !== 'Column') return item
})
const attrs = computed(() => ({
  disabled: props.disabled, placeholder: props.field.placeholder,
  'aria-required': props.field.required || undefined, 'aria-invalid': props.invalid || undefined,
  'aria-describedby': props.invalid ? props.errorId : undefined, 'data-interaction-field-index': props.index,
}))
function change(value: Value) {
  if (!props.disabled) emit('update:modelValue', value)
}
function numberInput(event: Event) {
  const input = event.target as HTMLInputElement
  change(Number.isFinite(input.valueAsNumber) ? input.valueAsNumber : input.value)
}
const selected = computed({
  get: () => props.modelValue ?? (props.field.type === 'multi_select' ? [] : ''),
  set: (value: Value) => change(Array.isArray(value) ? value.map(String) : String(value)),
})
</script>
