<template>
  <span class="metric-icon-bg" :class="`metric-icon-bg--${semanticTone}`" aria-hidden="true">
    <slot v-if="$slots.default" />

    <svg
      v-else-if="iconKey === 'workflow-total'"
      class="metric-icon-bg__svg"
      viewBox="0 0 24 24"
      focusable="false"
    >
      <path d="M8.4 6.2h7.2" />
      <path d="M7.5 8.1 10.4 15" />
      <path d="M16.5 8.1 13.6 15" />
      <circle cx="6.2" cy="6.2" r="2.3" />
      <circle cx="17.8" cy="6.2" r="2.3" />
      <rect x="9.4" y="14.4" width="5.2" height="5.2" rx="1.5" />
    </svg>

    <svg
      v-else-if="iconKey === 'workflow-published'"
      class="metric-icon-bg__svg"
      viewBox="0 0 24 24"
      focusable="false"
    >
      <rect x="4.8" y="5.1" width="5.4" height="4.8" rx="1.4" />
      <rect x="13.8" y="5.1" width="5.4" height="4.8" rx="1.4" />
      <path d="M10.2 7.5h3.6" />
      <path d="M7.5 9.9v3.2a2 2 0 0 0 2 2h2.8" />
      <circle cx="16.6" cy="16.4" r="3.3" />
      <path d="m15.1 16.4 1 1 2-2.2" />
    </svg>

    <svg
      v-else-if="iconKey === 'workflow-sources'"
      class="metric-icon-bg__svg"
      viewBox="0 0 24 24"
      focusable="false"
    >
      <rect x="4.7" y="4.6" width="5.4" height="6.4" rx="1.3" />
      <path d="M6.6 6.8h1.7" />
      <path d="M6.6 8.9h1.2" />
      <path d="M16.9 4.5 20.2 6.4v3.9l-3.3 2-3.3-2V6.4l3.3-1.9Z" />
      <path d="M10.1 8h3.5" />
      <path d="M7.4 11v2.4a2 2 0 0 0 2 2h.7" />
      <path d="M16.9 12.3v1.1a2 2 0 0 1-2 2h-.9" />
      <rect x="9.6" y="15.1" width="4.8" height="4.4" rx="1.3" />
    </svg>

    <svg
      v-else-if="iconKey === 'workflow-manual'"
      class="metric-icon-bg__svg"
      viewBox="0 0 24 24"
      focusable="false"
    >
      <rect x="5" y="4.7" width="13.1" height="14.6" rx="2.2" />
      <path d="M8.2 8.2h4.2" />
      <path d="M8.2 11.3h2.7" />
      <circle cx="14.8" cy="9.6" r="1.2" />
      <path d="m12.4 16 4.1-4.1 2 2-4.1 4.1-2.4.5.4-2.5Z" />
    </svg>

    <svg
      v-else-if="iconKey === 'api-discovery'"
      class="metric-icon-bg__svg"
      viewBox="0 0 24 24"
      focusable="false"
    >
      <path d="M6.2 5.4h8.7a1.8 1.8 0 0 1 1.8 1.8v5.2" />
      <path d="M6.2 5.4v13.2h5.1" />
      <path d="M9 8.8h4.9" />
      <path d="M9 12h3.6" />
      <circle cx="16" cy="16" r="3.2" />
      <path d="m18.3 18.3 2.2 2.2" />
    </svg>

    <svg
      v-else-if="iconKey === 'agent-total'"
      class="metric-icon-bg__svg"
      viewBox="0 0 24 24"
      focusable="false"
    >
      <rect x="5.2" y="7.4" width="13.6" height="10.8" rx="3" />
      <path d="M12 4.2v3.2" />
      <circle cx="12" cy="3.5" r="0.8" />
      <path d="M8.5 11.9h.1" />
      <path d="M15.4 11.9h.1" />
      <path d="M9.5 15.1h5" />
    </svg>

    <svg
      v-else-if="iconKey === 'agent-enabled'"
      class="metric-icon-bg__svg"
      viewBox="0 0 24 24"
      focusable="false"
    >
      <rect x="4.8" y="6.5" width="11.8" height="10.8" rx="2.8" />
      <path d="M10.7 3.8v2.7" />
      <path d="M8 11h.1M13.3 11h.1" />
      <path d="M8.6 14h3.9" />
      <circle cx="17.4" cy="16.4" r="3.2" />
      <path d="m15.9 16.3 1 1 2-2.2" />
    </svg>

    <svg
      v-else-if="iconKey === 'agent-page'"
      class="metric-icon-bg__svg"
      viewBox="0 0 24 24"
      focusable="false"
    >
      <rect x="4.5" y="4.7" width="15" height="13.2" rx="2.3" />
      <path d="M4.5 8.4h15" />
      <path d="M8.1 6.6h.1M10.4 6.6h.1" />
      <path d="M9 12.7h6" />
      <path d="M12 10.2v5" />
      <path d="M9.3 20h5.4" />
    </svg>

    <svg
      v-else-if="iconKey === 'agent-workflow-tools'"
      class="metric-icon-bg__svg"
      viewBox="0 0 24 24"
      focusable="false"
    >
      <path d="M9.7 7.5 11.2 6a4 4 0 0 1 5.7 5.7l-2.1 2.1a4 4 0 0 1-5.7 0" />
      <path d="m14.3 16.5-1.5 1.5a4 4 0 0 1-5.7-5.7l2.1-2.1a4 4 0 0 1 5.7 0" />
    </svg>

    <svg
      v-else-if="iconKey === 'model-ready'"
      class="metric-icon-bg__svg"
      viewBox="0 0 24 24"
      focusable="false"
    >
      <rect x="4.8" y="5.2" width="14.4" height="13.6" rx="3" />
      <path d="M8.2 10.2h7.6M8.2 13.8h4.2" />
      <circle cx="17.5" cy="16.7" r="3.1" />
      <path d="m16 16.7 1 1 2-2.2" />
    </svg>

    <svg
      v-else-if="iconKey === 'project'"
      class="metric-icon-bg__svg"
      viewBox="0 0 24 24"
      focusable="false"
    >
      <path d="M4.5 11.4 12 5.2l7.5 6.2" />
      <path d="M6.6 10.4v8.1h10.8v-8.1" />
      <path d="M10 18.5v-4.8h4v4.8" />
    </svg>

    <svg
      v-else-if="iconKey === 'api'"
      class="metric-icon-bg__svg"
      viewBox="0 0 24 24"
      focusable="false"
    >
      <rect x="6" y="4.5" width="12" height="15" rx="2.2" />
      <path d="M9 8.5h6" />
      <path d="M9 12h6" />
      <path d="M9 15.5h3.8" />
    </svg>

    <svg
      v-else-if="iconKey === 'sdk'"
      class="metric-icon-bg__svg"
      viewBox="0 0 24 24"
      focusable="false"
    >
      <path d="M12 3.8 19 7.7v8.1l-7 4.4-7-4.4V7.7L12 3.8Z" />
      <path d="M5 7.8 12 12l7-4.2" />
      <path d="M12 12v8.2" />
      <text x="12" y="14.4" text-anchor="middle">SDK</text>
    </svg>

    <svg v-else class="metric-icon-bg__svg" viewBox="0 0 24 24" focusable="false">
      <path d="M8.5 5.5H6.8a1.3 1.3 0 0 0-1.3 1.3v1.7" />
      <path d="M15.5 5.5h1.7a1.3 1.3 0 0 1 1.3 1.3v1.7" />
      <path d="M18.5 15.5v1.7a1.3 1.3 0 0 1-1.3 1.3h-1.7" />
      <path d="M5.5 15.5v1.7a1.3 1.3 0 0 0 1.3 1.3h1.7" />
      <path d="M9 12h6" />
      <path d="M12 9v6" />
    </svg>
  </span>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { MetricTone } from './glassWorkbench'

const props = withDefaults(
  defineProps<{
    iconKey?: string
    tone?: string
  }>(),
  {
    iconKey: 'scan',
    tone: 'brand'
  }
)

const toneAliases: Record<string, MetricTone> = {
  brand: 'brand',
  success: 'success',
  warning: 'warning',
  danger: 'danger',
  info: 'info',
  neutral: 'neutral',
}

const semanticTone = computed<MetricTone>(() => toneAliases[props.tone] ?? 'brand')
</script>

<style scoped lang="scss">
.metric-icon-bg {
  position: relative;
  display: inline-grid;
  place-items: center;
  flex: 0 0 var(--metric-icon-bg-size, 48px);
  width: var(--metric-icon-bg-size, 48px);
  height: var(--metric-icon-bg-size, 48px);
  border: 1px solid var(--border-subtle);
  border-radius: var(--metric-icon-bg-radius, 14px);
  background: var(--surface-glass-control);
  box-shadow: var(--inner-highlight);
}

.metric-icon-bg__svg {
  width: var(--metric-icon-glyph-size, 24px);
  height: var(--metric-icon-glyph-size, 24px);
  fill: none;
  overflow: visible;
  stroke: currentColor;
  stroke-width: var(--metric-icon-stroke-width, 1.55);
  stroke-linecap: round;
  stroke-linejoin: round;
}

.metric-icon-bg__svg--agent-ready {
  transform: translateY(1.2px) scale(1.08);
  transform-origin: center;
}

.metric-icon-bg--brand {
  color: var(--brand-on-surface);
  border-color: var(--brand-primary);
  background: var(--surface-glass-selected);
}

.metric-icon-bg--success {
  color: var(--status-success);
  border-color: var(--status-success);
  background: var(--status-success-soft);
}

.metric-icon-bg--warning {
  color: var(--status-warning);
  border-color: var(--status-warning);
  background: var(--status-warning-soft);
}

.metric-icon-bg--danger {
  color: var(--status-danger);
  border-color: var(--status-danger);
  background: var(--status-danger-soft);
}

.metric-icon-bg--info {
  color: var(--status-info);
  border-color: var(--status-info);
  background: var(--status-info-soft);
}

.metric-icon-bg--neutral {
  color: var(--status-neutral);
  border-color: var(--status-neutral);
  background: var(--status-neutral-soft);
}

.metric-icon-bg__svg text {
  fill: currentColor;
  font-size: 3.5px;
  font-weight: 800;
  letter-spacing: 0;
  stroke: none;
}

.metric-icon-bg :deep(.el-icon) {
  color: inherit;
  font-size: var(--metric-icon-glyph-size, 24px);
  line-height: 1;
}

.metric-icon-bg :deep(.el-icon svg) {
  width: 1em;
  height: 1em;
}
</style>
