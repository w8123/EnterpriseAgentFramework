<template>
  <el-button
    v-if="appearance === 'toolbar'"
    v-bind="$attrs"
    :size="size"
    :type="type"
    :icon="MagicStick"
    :disabled="disabled"
    aria-haspopup="dialog"
    :data-testid="`ai-handoff-button-${scenario}`"
    @click="open"
  >{{ label }}</el-button>
  <LiquidGlassButton
    v-else
    v-bind="$attrs"
    :source="source"
    :size="size"
    :type="type"
    :icon="MagicStick"
    :disabled="disabled"
    aria-haspopup="dialog"
    :data-testid="`ai-handoff-button-${scenario}`"
    @click="open"
  >{{ label }}</LiquidGlassButton>
  <AiHandoffDialog v-model="visible" :scenario="scenario" :context="context" :missing-hint="missingHint">
    <template v-if="$slots.notice" #notice><slot name="notice" /></template>
    <template v-if="$slots.fallback" #fallback><slot name="fallback" /></template>
    <template v-if="$slots.footer" #footer><slot name="footer" /></template>
  </AiHandoffDialog>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue'
import { MagicStick } from '@element-plus/icons-vue'
import { LiquidGlassButton, type LiquidGlassSource } from '@/components/common/liquid-glass'
import AiHandoffDialog from './AiHandoffDialog.vue'
import type { AiPromptContext } from './aiPromptScenarios'

defineOptions({ inheritAttrs: false })

const props = withDefaults(defineProps<{
  scenario: string
  context?: AiPromptContext
  label?: string
  missingHint?: string
  source?: LiquidGlassSource
  appearance?: 'glass' | 'toolbar'
  size?: 'small' | 'default' | 'large'
  type?: 'primary' | 'default'
  disabled?: boolean
  /** 打开前准备上下文（例如先创建任务、签发领取码）；返回 false 则不打开。 */
  beforeOpen?: () => Promise<boolean | void> | boolean | void
}>(), {
  context: () => ({}),
  label: '交给我的 AI',
  missingHint: '',
  source: 'wallpaper',
  appearance: 'glass',
  size: 'default',
  type: 'default',
  disabled: false,
  beforeOpen: undefined,
})

const emit = defineEmits<{
  close: []
}>()

const visible = ref(false)

watch(visible, (next, prev) => {
  if (prev && !next) emit('close')
})

async function open() {
  if (props.beforeOpen) {
    const result = await props.beforeOpen()
    if (result === false) return
  }
  visible.value = true
}

defineExpose({ open })
</script>
