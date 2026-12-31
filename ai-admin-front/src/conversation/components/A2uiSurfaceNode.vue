<template>
  <div
    v-if="node.component === 'Column' || node.component === 'Row'"
    :class="node.component === 'Row' ? 'surface-row' : 'surface-column'"
  >
    <A2uiSurfaceNode
      v-for="child in node.children"
      :key="child.id"
      :node="child"
      :hints="hints"
      :values="values"
      :disabled="disabled"
      :missing="missing"
      :workflow="workflow"
      @activate="emit('activate', $event)"
      @edit="(key, value) => emit('edit', key, value)"
    />
  </div>
  <span
    v-else-if="node.component === 'Text'"
    class="surface-text"
    :class="{ 'is-caption': node.caption }"
  >{{ node.text }}</span>
  <hr v-else-if="node.component === 'Divider'" class="surface-divider">
  <template v-else-if="node.component === 'TextField' && hint">
    <A2uiInputField
      v-if="visibleInput(hint, values)"
      :label="node.label"
      :hint="hint"
      :value="fieldValue"
      :start="hint.rangeStartKey ? values[hint.rangeStartKey] : undefined"
      :disabled="disabled"
      :invalid="missing === node.key"
      @edit="fieldValue = $event"
    />
  </template>
  <label v-else-if="node.component === 'TextField'" class="surface-field">
    <span>{{ node.label }}<em v-if="workflowField?.required">*</em></span>
    <input
      v-model="fieldValue"
      :type="numeric ? 'number' : 'text'"
      :step="numeric ? (workflowField?.type === 'number' ? 'any' : '1') : undefined"
      :placeholder="workflowField?.placeholder"
      :disabled="disabled"
      :maxlength="workflowField ? undefined : MAX_FIELD_LENGTH"
      :data-interaction-field-index="fieldIndex"
      :aria-required="workflowField?.required || undefined"
      :aria-invalid="missing === node.key || undefined"
      :aria-describedby="missing === node.key ? workflow?.errorId : undefined"
      autocomplete="off"
      :required="!workflowField || workflowField.required"
      @keydown.enter="(!$event.isComposing && $event.keyCode !== 229 && !workflowField) && $event.preventDefault()"
    >
    <span v-if="!workflowField && missing === node.key" role="alert">请填写{{ node.label }}</span>
  </label>
  <button
    v-else-if="node.component === 'Button'"
    :type="formSubmit ? 'submit' : 'button'"
    class="surface-button"
    :class="'is-' + node.variant"
    :disabled="disabled"
    :aria-pressed="workflow && node.choiceRef ? workflow.selectedId === node.id : undefined"
    @click="!formSubmit && emit('activate', node)"
  >{{ node.label }}</button>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { UiFieldPayload } from '../core/conversationTypes'
import { MAX_FIELD_LENGTH, type SurfaceButton, type SurfaceNode } from '../renderers/a2ui'
import { visibleInput, type InputHints } from '../renderers/typedInput'
import A2uiInputField from './A2uiInputField.vue'

const props = defineProps<{
  node: SurfaceNode
  hints?: InputHints
  values: Record<string, string>
  disabled: boolean
  missing?: string
  workflow?: { fields?: UiFieldPayload[]; errorId: string; selectedId?: string }
}>()
const emit = defineEmits<{
  activate: [button: SurfaceButton]
  edit: [key: string, value: string]
}>()
const fieldIndex = computed(() => {
  const { node, workflow } = props
  if (workflow && node.component === 'TextField') return workflow.fields?.findIndex(field => field.key === node.key)
})
const workflowField = computed(() => fieldIndex.value === undefined ? undefined : props.workflow?.fields?.[fieldIndex.value])
const hint = computed(() => props.node.component === 'TextField' ? props.hints?.[props.node.key] : undefined)
const numeric = computed(() => ['number', 'integer', 'int'].includes(workflowField.value?.type ?? ''))
const formSubmit = computed(() => props.workflow && props.node.component === 'Button'
  && props.node.name === 'submit' && !props.node.choiceRef)
const fieldValue = computed({
  get: () => props.node.component === 'TextField' ? props.values[props.node.key] : '',
  set: (value: string) => {
    if (!props.disabled && props.node.component === 'TextField') emit('edit', props.node.key, String(value))
  },
})
</script>

<style scoped>
.surface-row, .surface-column {
  display: flex;
  gap: 10px;
  min-width: 0;
}
.surface-column { flex-direction: column; }
.surface-row {
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
}
.surface-text, .surface-field, .surface-button {
  min-width: 0;
  overflow-wrap: anywhere;
  white-space: pre-wrap;
  font-size: 14px;
  line-height: 1.55;
}
.surface-text { font-variant-numeric: tabular-nums; }
.surface-text.is-caption {
  color: var(--reachai-chat-text-secondary);
  font-size: 12px;
}
.surface-divider {
  margin: 2px 0;
  border: 0;
  border-top: 1px solid var(--reachai-chat-border);
  width: 100%;
}
.surface-field {
  display: grid;
  flex: 1 1 10rem;
  gap: 5px;
  font-weight: 600;
  font-size: 13px;
}
.surface-column > .surface-field { flex: none; }
.surface-button, .surface-field input {
  box-sizing: border-box;
  min-height: 34px;
  max-width: 100%;
  padding: 6px 12px;
  border: 1px solid var(--reachai-chat-border-strong, var(--reachai-chat-border));
  border-radius: 8px;
  background: var(--reachai-chat-glass-control, var(--reachai-chat-surface, #ffffff));
  font-family: inherit;
  font-size: 13px;
  color: var(--reachai-chat-text);
  transition: border-color 130ms ease, background 130ms ease, box-shadow 130ms ease;
}
.surface-field input {
  min-width: 0;
  width: 100%;
  font-weight: 400;
  font-size: 13px;
}
.surface-field input:focus {
  outline: none;
  border-color: var(--reachai-chat-primary);
  box-shadow: 0 0 0 3px rgb(var(--reachai-chat-primary-rgb, 99 102 241) / 0.12);
}
.surface-field [aria-invalid] {
  border-color: var(--reachai-chat-danger);
  background: color-mix(in srgb, var(--reachai-chat-danger, #b42318) 4%, var(--reachai-chat-surface, #ffffff));
}
.surface-field em { margin-inline-start: 4px; color: var(--reachai-chat-danger); font-style: normal; }
.surface-field [role=alert] { color: var(--reachai-chat-danger); font-weight: 400; font-size: 12px; }
.surface-button {
  font-weight: 600;
  cursor: pointer;
  text-align: start;
}
.surface-row > .surface-button { text-align: center; flex: auto; }
.surface-button.is-borderless { background: transparent; border-color: transparent; color: var(--reachai-chat-text-secondary); }
.surface-button.is-primary {
  border-color: var(--reachai-chat-primary);
  background: var(--reachai-chat-primary);
  color: var(--reachai-chat-primary-contrast);
  text-align: center;
}
.surface-button.is-primary:hover:enabled {
  background: var(--reachai-chat-primary-deep);
  border-color: var(--reachai-chat-primary-deep);
}
.surface-button:hover:enabled { border-color: var(--reachai-chat-primary); }
.surface-button:focus-visible, .surface-field input:focus-visible {
  outline: 2px solid var(--reachai-chat-primary);
  outline-offset: 2px;
}
.surface-button:disabled, .surface-field input:disabled {
  background: var(--reachai-chat-surface-muted);
  color: var(--reachai-chat-text-muted);
  cursor: default;
}
.surface-button[aria-pressed=true] {
  border-color: var(--reachai-chat-primary);
  background: rgb(var(--reachai-chat-primary-rgb, 99 102 241) / 0.08);
  color: var(--reachai-chat-primary);
}
</style>
