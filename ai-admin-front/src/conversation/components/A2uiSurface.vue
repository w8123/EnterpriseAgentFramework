<template>
  <div v-if="!busy && surface && surface !== 'deleted'" ref="root" class="reachai-surface" :data-surface-id="surface.id">
    <A2uiResultView v-if="table" :table="table" :request="request" />
    <A2uiSurfaceNode
      v-else
      :node="surface.content"
      :hints="surface.hints"
      :values="values"
      :disabled="disabled"
      :missing="missing"
      @activate="activate"
      @edit="edit"
    />
  </div>
  <div v-else-if="!busy && (surface !== 'deleted' || request.behavior?.blocking === true)" role="status" :data-a2ui-issue="inspection.issue">
    <p>暂时无法显示这部分内容。</p>
    <button
      v-if="request.type === 'AGENT_INPUT' && request.behavior?.blocking === true"
      type="button"
      :disabled="disabled"
      @click="emit('cancel')"
    >取消</button>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { displayTable, inspectSurface, surfaceAction, surfaceSubmission, type SurfaceButton } from '../renderers/a2ui'
import { clearHiddenInputs, invalidInput } from '../renderers/typedInput'
import type { ConversationInteractionBlock, UiRequestV1 } from '../core/conversationTypes'
import A2uiResultView from './A2uiResultView.vue'
import A2uiSurfaceNode from './A2uiSurfaceNode.vue'

const props = defineProps<{
  request: UiRequestV1
  disabled: boolean
  busy?: boolean
  retryResult?: ConversationInteractionBlock['result']
}>()
const emit = defineEmits<{
  submit: [action: string, values: Record<string, unknown>]
  cancel: []
}>()
const root = ref<HTMLElement>()
const inspection = computed(() => inspectSurface(props.request))
const surface = computed(() => inspection.value.surface)
const table = computed(() => {
  const current = surface.value
  if ((props.request.type === 'AGENT_DISPLAY' || props.request.type === 'PRESENT_OUTPUT') && current && current !== 'deleted') return displayTable(current.content)
})
const values = ref<Record<string, string>>({})
const missing = ref<string>()

watch(surface, (next, previous) => {
  const sameInput = next && next !== 'deleted' && previous && previous !== 'deleted' && previous.id === next.id
    && JSON.stringify(previous.hints) === JSON.stringify(next.hints)
  const draft = sameInput ? values.value : surfaceSubmission(next, props.retryResult)?.fields
  values.value = next && next !== 'deleted'
    ? Object.fromEntries(Object.entries(next.fields).map(([key, initial]) => [key, draft?.[key] ?? initial]))
    : {}
  if (next && next !== 'deleted') clearHiddenInputs(next.hints, values.value)
  missing.value = undefined
}, { immediate: true })

function edit(key: string, value: string) {
  const current = surface.value
  if (props.disabled || !current || current === 'deleted' || !(key in current.fields)) return
  values.value[key] = value
  clearHiddenInputs(current.hints, values.value)
  if (missing.value === key) missing.value = undefined
}

function activate(button: SurfaceButton) {
  const current = surface.value
  if (props.disabled || !current || current === 'deleted') return
  missing.value = invalidInput(button.fields, values.value, current.hints)
  if (missing.value) {
    void nextTick(() => root.value?.querySelector<HTMLElement>('[aria-invalid=true]')?.focus())
    return
  }
  emit('submit', button.name, surfaceAction(current, button, values.value))
}
</script>

<style scoped>
.reachai-surface { min-width: 0; margin-block-start: 8px; }
</style>
