<template>
  <div
    class="canvas-statusbar glass-surface-shell liquid-glass-host"
    role="toolbar"
    aria-label="草稿检查与变量"
    @mousedown.stop
    @click.stop
  >
    <LiquidGlassLayer :bezel="14" :depth="24" />
    <div class="status-left">
      <button
        class="status-pill"
        :class="{
          active: inspectorPanel === 'validation',
          danger: validationTagType === 'danger',
          warning: validationTagType === 'warning',
          success: validationTagType === 'success',
        }"
        type="button"
        :aria-expanded="inspectorPanel === 'validation'"
        @click="emit('toggle-inspector', 'validation')"
      >
        <span class="status-dot"></span>
        <strong>{{ validationLabel }}</strong>
        <em>草稿检查</em>
      </button>
      <span class="dock-divider" aria-hidden="true"></span>
      <button
        class="status-pill"
        :class="{ active: inspectorPanel === 'variables', warning: (activeMockCount || 0) > 0 }"
        type="button"
        :aria-expanded="inspectorPanel === 'variables'"
        @click="emit('toggle-inspector', 'variables')"
      >
        <span v-if="(activeMockCount || 0) > 0" class="status-dot"></span>
        <strong>变量</strong>
        <em>{{ variableCount }}</em>
        <span v-if="(activeMockCount || 0) > 0" class="mock-pill">Mock {{ activeMockCount }}</span>
      </button>
    </div>
  </div>
</template>

<script setup lang="ts">
import LiquidGlassLayer from '@/components/common/LiquidGlassLayer.vue'

/** Bottom-center floating dock: toggles for draft checks and variables. */
defineProps<{
  inspectorPanel: 'validation' | 'variables' | null
  validationLabel: string
  validationTagType: 'danger' | 'warning' | 'success' | 'info'
  variableCount: number
  activeMockCount?: number
}>()

const emit = defineEmits<{
  'toggle-inspector': [panel: 'validation' | 'variables']
}>()
</script>

<style scoped lang="scss">
.canvas-statusbar {
  position: absolute;
  left: 50%;
  bottom: 16px;
  transform: translateX(-50%);
  z-index: 8;
  display: inline-flex;
  align-items: center;
  height: 40px;
  padding: 0 6px;
  border-radius: 12px;
  max-width: calc(100% - 32px);
}

.status-left {
  position: relative;
  z-index: 1;
  display: inline-flex;
  align-items: center;
  gap: 2px;
  min-width: 0;
}

.dock-divider {
  width: 1px;
  height: 14px;
  margin: 0 3px;
  flex-shrink: 0;
  background: var(--border-divider);
}

.status-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 28px;
  padding: 0 10px;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  color: var(--text-secondary);
  cursor: pointer;
  font-size: 12px;
  font-family: inherit;
  white-space: nowrap;
  transition: border-color var(--transition-fast), background var(--transition-fast), color var(--transition-fast);
}

.status-pill:hover {
  background: var(--el-fill-color-light);
  color: var(--text-primary);
}

.status-pill:focus-visible {
  outline: 2px solid var(--border-focus);
  outline-offset: 2px;
}

.status-pill strong,
.status-pill em {
  font-style: normal;
  line-height: 1;
}

.status-pill strong {
  font-weight: 600;
}

.status-pill em {
  color: var(--text-muted);
  font-size: 11.5px;
}

.status-pill.active {
  border-color: color-mix(in srgb, var(--brand-primary) 26%, transparent);
  background: var(--el-color-primary-light-9);
  color: var(--brand-primary);
}

.status-dot {
  width: 6px;
  height: 6px;
  border-radius: 999px;
  background: var(--status-neutral);
}

.status-pill.danger {
  color: var(--status-danger);
}

.status-pill.warning {
  color: var(--status-warning);
}

.status-pill.danger.active {
  border-color: var(--el-color-danger-light-5);
  background: var(--el-color-danger-light-9);
}

.status-pill.warning.active {
  border-color: var(--el-color-warning-light-5);
  background: var(--el-color-warning-light-9);
}

.status-pill.danger .status-dot {
  background: var(--status-danger);
}

.status-pill.warning .status-dot {
  background: var(--status-warning);
}

.status-pill.success .status-dot {
  background: var(--status-success);
}

.mock-pill {
  padding: 1px 6px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--status-warning) 16%, transparent);
  color: var(--status-warning);
  font-size: 10px;
  font-weight: 700;
  line-height: 1.3;
}

@media (max-width: 760px) {
  .canvas-statusbar {
    left: 16px;
    right: 16px;
    transform: none;
    overflow-x: auto;
    overscroll-behavior-x: contain;
    scrollbar-width: none;
  }

  .status-pill {
    flex-shrink: 0;
  }
}

@media (prefers-reduced-motion: reduce) {
  .status-pill {
    transition: none;
  }
}
</style>
