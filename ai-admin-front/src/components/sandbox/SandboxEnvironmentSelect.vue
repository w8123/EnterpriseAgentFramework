<script setup lang="ts">
import { computed, watch } from 'vue'
import LiquidGlassButton from '@/components/common/LiquidGlassButton.vue'
import LiquidGlassSelect from '@/components/common/LiquidGlassSelect.vue'
import type { SandboxOptions } from '@/types/sandbox'
import {
  diagnoseSandboxEnvironment,
  evaluateSandboxSelection,
  formatSandboxRuntimeLabel,
  type SandboxSelectionEvaluation,
} from '@/utils/sandboxConsumer'

const props = withDefaults(defineProps<{
  modelValue?: string | null
  options: SandboxOptions | null
  loading?: boolean
  loadError?: string | null
  disabled?: boolean
  executionEnabled?: boolean
  requiredLanguages?: string[]
  requiredComponents?: string[]
  skillIdentities?: string[]
  requiresDynamicCode?: boolean
  canSelect?: boolean
  compact?: boolean
}>(), {
  modelValue: '',
  loading: false,
  loadError: '',
  disabled: false,
  executionEnabled: true,
  requiredLanguages: () => [],
  requiredComponents: () => [],
  skillIdentities: () => [],
  requiresDynamicCode: false,
  canSelect: undefined,
  compact: false,
})

const emit = defineEmits<{
  'update:modelValue': [value: string]
  'compatibility-change': [evaluation: SandboxSelectionEvaluation]
  retry: []
}>()

const normalizedValue = computed(() => String(props.modelValue ?? '').trim())

const effectiveCanSelect = computed(() => {
  if (typeof props.canSelect === 'boolean') return props.canSelect
  return Boolean(props.options?.canSelect)
})

const selectDisabled = computed(() => Boolean(props.disabled || !effectiveCanSelect.value))

const environmentOptionItems = computed(() => {
  const list = props.options?.environments ?? []
  return list.map((env) => {
    const diagnosis = diagnoseSandboxEnvironment(env, {
      requiredLanguages: props.requiredLanguages,
      requiredComponents: props.requiredComponents,
      requiresDynamicCode: props.requiresDynamicCode,
    })
    const statusLabel = diagnosis.compatible
      ? '可用'
      : (diagnosis.notReady ? '未就绪' : '缺依赖')
    return {
      env,
      diagnosis,
      statusLabel,
      selectLabel: `指定 · ${env.name} v${env.version}`,
    }
  })
})

const autoMatchLabel = computed(() => {
  if (evaluation.value.isAuto && evaluation.value.matchedEnv && evaluation.value.compatible) {
    return `自动匹配（${evaluation.value.matchedEnv.name} v${evaluation.value.matchedEnv.version}）`
  }
  return '自动匹配（按平台环境与运行要求）'
})

const evaluation = computed(() => evaluateSandboxSelection({
  options: props.options,
  loading: props.loading,
  loadError: props.loadError,
  environmentId: normalizedValue.value,
  executionEnabled: props.executionEnabled,
  requiredLanguages: props.requiredLanguages,
  requiredComponents: props.requiredComponents,
  skillIdentities: props.skillIdentities,
  requiresDynamicCode: props.requiresDynamicCode,
}))

const requirementTags = computed(() => {
  const tags: string[] = []
  for (const lang of props.requiredLanguages ?? []) {
    const label = formatSandboxRuntimeLabel(lang)
    if (label && !tags.includes(label)) tags.push(label)
  }
  for (const comp of props.requiredComponents ?? []) {
    const clean = String(comp || '').trim()
    if (clean && !tags.includes(clean)) tags.push(clean)
  }
  return tags
})

const toneClass = computed(() => {
  if (!props.executionEnabled || evaluation.value.reason === 'DISABLED') return 'is-muted'
  if (evaluation.value.reason === 'LOADING') return 'is-info'
  if (evaluation.value.compatible) return 'is-ready'
  return 'is-blocked'
})

watch(
  evaluation,
  (next) => {
    emit('compatibility-change', next)
  },
  { immediate: true },
)

function handleSelectChange(val: string | number | null | undefined) {
  emit('update:modelValue', String(val ?? '').trim())
}
</script>

<template>
  <div class="sandbox-env-selector" :class="{ 'is-compact': compact }" data-testid="sandbox-env-select">
    <div class="sandbox-env-control-row">
      <LiquidGlassSelect
        :model-value="normalizedValue"
        class="sandbox-env-dropdown"
        dropdown-title="运行沙箱环境"
        placeholder="自动匹配（按平台环境与运行要求）"
        :disabled="selectDisabled"
        :loading="loading"
        @update:model-value="handleSelectChange"
      >
        <el-option value="" :label="autoMatchLabel">
          <div class="sandbox-env-option">
            <span class="sandbox-env-option__title">自动匹配</span>
            <span class="sandbox-env-option__meta">优先匹配已绑定且依赖齐全的就绪环境</span>
          </div>
        </el-option>
        <el-option
          v-for="item in environmentOptionItems"
          :key="item.env.id"
          :value="item.env.id"
          :label="item.selectLabel"
        >
          <div class="sandbox-env-option">
            <div class="sandbox-env-option__head">
              <span class="sandbox-env-option__title">{{ item.selectLabel }}</span>
              <span
                class="sandbox-env-option__badge"
                :class="item.diagnosis.compatible ? 'is-ok' : 'is-warn'"
              >
                {{ item.statusLabel }}
              </span>
            </div>
            <span class="sandbox-env-option__meta">{{ item.diagnosis.summaryText }}</span>
          </div>
        </el-option>
      </LiquidGlassSelect>
    </div>

    <div v-if="!effectiveCanSelect" class="sandbox-env-permission-hint" data-testid="sandbox-env-readonly-hint">
      当前账号无指定沙箱环境权限，将保持自动匹配并校验运行依赖。
    </div>

    <div class="sandbox-env-status" :class="toneClass" data-testid="sandbox-env-status">
      <div class="sandbox-env-status__main">
        <div class="sandbox-env-status__head">
          <span class="sandbox-env-status__dot" aria-hidden="true" />
          <strong class="sandbox-env-status__title">{{ evaluation.title }}</strong>
        </div>
        <p class="sandbox-env-status__detail">{{ evaluation.detail }}</p>
        <div v-if="requirementTags.length > 0" class="sandbox-env-reqs">
          <span class="sandbox-env-reqs__caption">运行要求：</span>
          <span v-for="tag in requirementTags" :key="tag" class="sandbox-env-req-chip">{{ tag }}</span>
        </div>
      </div>

      <div class="sandbox-env-status__actions">
        <LiquidGlassButton
          v-if="evaluation.reason === 'LOAD_ERROR'"
          size="small"
          data-testid="sandbox-env-retry"
          @click="emit('retry')"
        >
          重试加载
        </LiquidGlassButton>
        <LiquidGlassButton
          v-if="!evaluation.isAuto && !evaluation.compatible && effectiveCanSelect && !disabled"
          size="small"
          data-testid="sandbox-env-reset-auto"
          @click="handleSelectChange('')"
        >
          切换为自动匹配
        </LiquidGlassButton>
      </div>
    </div>
  </div>
</template>

<style scoped lang="scss">
.sandbox-env-selector {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
}

.sandbox-env-control-row {
  width: 100%;
}

.sandbox-env-dropdown {
  width: 100%;
}

.sandbox-env-permission-hint {
  font-size: 12px;
  line-height: 1.5;
  color: var(--text-muted);
}

.sandbox-env-option {
  display: flex;
  flex-direction: column;
  gap: 2px;
  width: 100%;
  padding: 2px 0;
}

.sandbox-env-option__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.sandbox-env-option__title {
  font-size: 13px;
  font-weight: 600;
  color: var(--text-primary);
}

.sandbox-env-option__meta {
  font-size: 11px;
  line-height: 1.4;
  color: var(--text-secondary);
  white-space: normal;
}

.sandbox-env-option__badge {
  flex-shrink: 0;
  padding: 1px 7px;
  border-radius: var(--radius-pill, 999px);
  font-size: 11px;
  font-weight: 600;
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);
  color: var(--text-secondary);

  &.is-ok {
    color: var(--status-success);
    border-color: var(--status-success);
  }

  &.is-warn {
    color: var(--status-warning);
    border-color: var(--status-warning);
  }
}

.sandbox-env-status {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  padding: 10px 12px;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);
}

.sandbox-env-selector.is-compact .sandbox-env-status {
  flex-direction: column;
  padding: 8px 10px;
}

.sandbox-env-status__main {
  min-width: 0;
  flex: 1;
}

.sandbox-env-status__head {
  display: flex;
  align-items: center;
  gap: 7px;
}

.sandbox-env-status__dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex-shrink: 0;
  background: var(--text-muted);
}

.sandbox-env-status.is-ready .sandbox-env-status__dot {
  background: var(--status-success);
}

.sandbox-env-status.is-info .sandbox-env-status__dot {
  background: var(--status-info);
}

.sandbox-env-status.is-blocked {
  border-color: var(--status-danger);
}

.sandbox-env-status.is-blocked .sandbox-env-status__dot {
  background: var(--status-danger);
}

.sandbox-env-status__title {
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--text-primary);
}

.sandbox-env-status.is-blocked .sandbox-env-status__title {
  color: var(--status-danger);
}

.sandbox-env-status__detail {
  margin: 3px 0 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--text-secondary);
}

.sandbox-env-reqs {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px;
  margin-top: 6px;
}

.sandbox-env-reqs__caption {
  font-size: 11px;
  color: var(--text-muted);
}

.sandbox-env-req-chip {
  display: inline-flex;
  align-items: center;
  padding: 1px 7px;
  border-radius: var(--radius-sm, 6px);
  border: 1px solid var(--border-subtle);
  background: var(--surface-solid-control);
  font-family: var(--font-mono, monospace);
  font-size: 11px;
  color: var(--text-secondary);
}

.sandbox-env-status__actions {
  display: flex;
  flex-shrink: 0;
  gap: 6px;
}
</style>
