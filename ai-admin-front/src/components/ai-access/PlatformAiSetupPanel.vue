<template>
  <AiAccessSetup
    v-model:tool-kind="toolKind"
    v-model:client-id="clientId"
    :card-source="cardSource"
    :tools="PLATFORM_AI_TOOL_OPTIONS"
    scope-title="凭据设置"
    :scope-summary="`有效期 ${access.form.ttlDays} 天`"
    scope-hint="按你当前的账号权限授权，权限减少时自动收紧。"
    :prompt="access.installPrompt.value"
    :creating="access.creating.value"
    :can-create="!!access.selectedClient.value && !!access.form.label.trim()"
    disabled-reason="请在「凭据设置」中填写凭据名称。"
    :error="access.createError.value"
    :try-phrases="access.tryPhrases.value"
    try-hint="新开对话直接说需求即可；若未明确提到 ReachAI，AI 会在首次对话时先向你确认是否使用 ReachAI 处理。"
    @create="access.createConnection"
    @done="access.clearCreated"
  >
    <template #scope>
      <div class="scope-form">
        <label>
          <span>凭据名称</span>
          <LiquidGlassInput
            v-model="label"
            class="credential-name-input"
            source="backdrop"
            maxlength="128"
            :placeholder="access.selectedClient.value ? `例如：我的 ${access.selectedClient.value.label}` : '例如：我的 AI 工具'"
            aria-label="凭据名称"
            :aria-invalid="!access.form.label.trim()"
            :disabled="access.creating.value"
          />
        </label>
        <label>
          <span>有效期</span>
          <LiquidGlassSelect
            v-model="ttlDays"
            aria-label="凭据有效期"
            dropdown-title="凭据有效期"
            :disabled="access.creating.value"
          >
            <el-option label="1 天" :value="1" />
            <el-option label="7 天" :value="7" />
            <el-option label="30 天" :value="30" />
            <el-option label="180 天" :value="180" />
          </LiquidGlassSelect>
        </label>
      </div>
    </template>
  </AiAccessSetup>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import {
  LiquidGlassInput,
  LiquidGlassSelect,
  type LiquidGlassSource,
} from '@/components/common/liquid-glass'
import AiAccessSetup from './AiAccessSetup.vue'
import { PLATFORM_AI_TOOL_OPTIONS } from './aiAccess'
import type { UsePlatformAiAccessReturn } from './usePlatformAiAccess'

const props = withDefaults(defineProps<{
  access: UsePlatformAiAccessReturn
  cardSource?: LiquidGlassSource
}>(), { cardSource: 'wallpaper' })

const toolKind = computed({
  get: () => props.access.toolKind.value,
  set: (value) => { props.access.toolKind.value = value },
})

const clientId = computed({
  get: () => props.access.clientId.value,
  set: (value) => { props.access.clientId.value = value },
})

const label = computed({
  get: () => props.access.form.label,
  set: (value) => { props.access.form.label = value },
})

const ttlDays = computed({
  get: () => props.access.form.ttlDays,
  set: (value) => { props.access.form.ttlDays = value },
})
</script>

<style scoped lang="scss">
.scope-form {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 12rem), 1fr));
  gap: 16px;

  label { display: flex; min-width: 0; flex-direction: column; gap: 8px; }
  span { color: var(--text-secondary); font-size: 12px; }
}

.scope-form :deep(.credential-name-input .liquid-glass-control__content) {
  --control-ink: var(--text-primary);
  --control-ink-muted: var(--text-muted);
  background: var(--surface-solid-opaque);
}
</style>
