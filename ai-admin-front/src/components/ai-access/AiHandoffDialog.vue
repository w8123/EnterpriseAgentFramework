<template>
  <AppDialog
    :model-value="modelValue"
    title="交给我的 AI"
    width="680px"
    class="ai-handoff-dialog"
    align-center
    destroy-on-close
    @update:model-value="emit('update:modelValue', $event)"
  >
    <AiHandoffPanel
      :active="modelValue"
      :scenario="scenario"
      :context="context"
      :missing-hint="missingHint"
    >
      <template v-if="$slots.notice" #notice><slot name="notice" /></template>
      <template v-if="$slots.fallback" #fallback><slot name="fallback" /></template>
    </AiHandoffPanel>
    <template v-if="$slots.footer" #footer>
      <slot name="footer" />
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import AppDialog from '@/components/common/AppDialog.vue'
import AiHandoffPanel from './AiHandoffPanel.vue'
import type { AiPromptContext } from './aiPromptScenarios'

withDefaults(defineProps<{
  modelValue: boolean
  scenario: string
  context?: AiPromptContext
  missingHint?: string
}>(), { context: () => ({}), missingHint: '' })

const emit = defineEmits<{ 'update:modelValue': [value: boolean] }>()
</script>
