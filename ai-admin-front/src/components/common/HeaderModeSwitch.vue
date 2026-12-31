<script setup lang="ts">
import type { Component } from 'vue'

export interface HeaderModeOption {
  value: string
  label: string
  icon?: Component
}

const props = withDefaults(
  defineProps<{
    modelValue: string
    options: HeaderModeOption[]
    ariaLabel?: string
  }>(),
  {
    ariaLabel: '页面模式',
  },
)

const emit = defineEmits<{
  'update:modelValue': [value: string]
}>()
</script>

<template>
  <div class="header-mode-switch" role="tablist" :aria-label="props.ariaLabel">
    <button
      v-for="option in props.options"
      :key="option.value"
      class="header-mode-switch__item"
      :class="{ 'is-active': option.value === props.modelValue }"
      type="button"
      role="tab"
      :aria-selected="option.value === props.modelValue"
      @click="emit('update:modelValue', option.value)"
    >
      <el-icon v-if="option.icon" aria-hidden="true"><component :is="option.icon" /></el-icon>
      <span>{{ option.label }}</span>
    </button>
  </div>
</template>

<style scoped lang="scss">
.header-mode-switch {
  display: inline-flex;
  max-width: 100%;
  align-items: center;
  gap: 4px;
  padding: 4px;
  border: 1px solid var(--border-glass-edge);
  border-radius: var(--radius-pill);
  background: var(--surface-glass-inset);
  box-shadow: var(--shadow-glass-inset);
}

.header-mode-switch__item {
  display: inline-flex;
  min-height: 32px;
  align-items: center;
  justify-content: center;
  gap: 7px;
  padding: 0 16px;
  border: 1px solid transparent;
  border-radius: var(--radius-pill);
  background: transparent;
  color: var(--text-secondary);
  cursor: pointer;
  font: inherit;
  font-size: 13px;
  font-weight: 600;
  letter-spacing: 0.01em;
  transition:
    color var(--motion-duration-fast) ease,
    background var(--motion-duration-fast) ease;
}

.header-mode-switch__item:not(.is-active):hover {
  background: var(--surface-hover);
  color: var(--text-primary);
}

.header-mode-switch__item.is-active {
  border-color: var(--border-glass-edge);
  background: var(--surface-solid-control);
  color: var(--brand-on-surface);
  font-weight: 700;
  box-shadow: var(--shadow-panel), var(--inner-highlight);
}

.header-mode-switch__item:focus-visible {
  outline: 2px solid var(--border-focus);
  outline-offset: 2px;
}

@media (max-width: 760px) {
  .header-mode-switch,
  .header-mode-switch__item {
    flex: 1 1 auto;
  }
}
</style>
