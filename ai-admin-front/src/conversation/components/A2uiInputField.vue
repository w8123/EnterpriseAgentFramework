<template>
  <div
    class="agent-field" role="group" :aria-label="label" :data-input-kind="hint.kind"
    :aria-invalid="invalid || undefined" :aria-describedby="invalid ? errorId : undefined"
    :tabindex="invalid ? -1 : undefined"
  >
    <div v-if="hint.kind === 'date' || (!hint.rangeEndKey && !hint.rangeStartKey)" class="field-head">
      <strong>{{ label }}<small v-if="hint.required === false">（选填）</small></strong>
      <button v-if="value && !disabled" type="button" class="clear" :aria-label="'清除' + label" @click="emit('edit', '')">清除</button>
    </div>
    <input
      v-if="hint.kind === 'text'" v-model="entry" type="text" :maxlength="MAX_FIELD_LENGTH"
      :disabled="disabled" :aria-label="label" :aria-required="hint.required !== false" autocomplete="off"
      @keydown.enter="(!$event.isComposing && $event.keyCode !== 229) && $event.preventDefault()"
    >
    <A2uiOptionPicker
      v-else-if="hint.kind === 'select' || hint.kind === 'multiSelect' || hint.kind === 'boolean'"
      :hint="hint" :label="label" :value="value" :disabled="disabled" @edit="emit('edit', $event)"
    />
    <A2uiPeriodPicker
      v-else :hint="hint" :label="label" :value="value" :start="start" :disabled="disabled"
      @edit="emit('edit', $event)"
    />
    <span v-if="invalid" :id="errorId" role="alert">{{ error }}</span>
  </div>
</template>

<script setup lang="ts">
import { computed, useId } from 'vue'
import { MAX_FIELD_LENGTH } from '../renderers/a2ui'
import type { InputHint } from '../renderers/typedInput'
import A2uiPeriodPicker from './A2uiPeriodPicker.vue'
import A2uiOptionPicker from './A2uiOptionPicker.vue'

const props = defineProps<{
  label: string
  hint: InputHint
  value: string
  start?: string
  disabled: boolean
  invalid: boolean
}>()
const emit = defineEmits<{ edit: [value: string] }>()
const errorId = useId()
const entry = computed({
  get: () => props.value,
  set: (value: string) => { if (!props.disabled) emit('edit', value) },
})
const error = computed(() => {
  if (props.hint.kind === 'multiSelect') return '请至少选择 ' + (props.hint.minItems ?? 1) + ' 项'
  if (props.start && props.value) return props.start.length !== props.value.length
    ? '起止时间请使用相同的时间单位' : '结束时间不能早于开始时间'
  return (props.hint.kind === 'text' ? '请填写' : '请选择') + props.label
})
</script>

<style scoped>
.agent-field {
  display: grid;
  min-width: 0;
  flex: 1 1 15rem;
  gap: 7px;
  font-size: 13px;
  line-height: 1.5;
  color: var(--reachai-chat-text);
  overflow-wrap: anywhere;
  border-radius: 8px;
}
.surface-column > .agent-field { flex: none; }
.field-head { display: flex; gap: 8px; align-items: center; justify-content: space-between; }
.field-head strong { font-weight: 600; }
.field-head small { font-weight: 400; color: var(--reachai-chat-text-secondary); }
.agent-field [role=alert] { color: var(--reachai-chat-danger); }
.agent-field :deep(button), .agent-field :deep(input) {
  box-sizing: border-box;
  min-width: 0;
  max-width: 100%;
  min-height: 34px;
  margin: 0;
  padding: 5px 8px;
  font: inherit;
  color: inherit;
  background: var(--reachai-chat-glass-control);
  border: 1px solid var(--reachai-chat-border);
  border-radius: 8px;
}
.agent-field :deep(input) { width: 100%; }
.agent-field :deep(button) { white-space: normal; overflow-wrap: anywhere; cursor: pointer; }
.agent-field :deep(button:disabled), .agent-field :deep(input:disabled) {
  cursor: default;
  color: var(--reachai-chat-text-muted);
  background: var(--reachai-chat-surface-muted);
}
.agent-field :deep(button[aria-pressed=true]) {
  background: color-mix(in srgb, var(--reachai-chat-primary) 12%, var(--reachai-chat-surface));
  border-color: var(--reachai-chat-primary);
  color: var(--reachai-chat-primary-deep);
  font-weight: 600;
}
.agent-field :deep(button[aria-pressed=true]::before) { content: '✓ '; }
.agent-field :deep(button:hover:enabled) { border-color: var(--reachai-chat-primary); }
.agent-field :deep(button:focus-visible), .agent-field :deep(input:focus-visible) {
  outline: 2px solid var(--reachai-chat-primary);
  outline-offset: 1px;
}
.agent-field[aria-invalid=true]:focus { outline: 1px solid var(--reachai-chat-danger); outline-offset: 3px; }
.agent-field button.clear {
  flex: none; padding: 0 4px; min-height: 24px; color: var(--reachai-chat-text-secondary);
  background: transparent; border-color: transparent; font-size: 12px;
}
</style>
