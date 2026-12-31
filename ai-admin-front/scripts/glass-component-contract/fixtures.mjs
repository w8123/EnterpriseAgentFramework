export const syntheticGlassWorkbench = `export type WorkbenchDensity = 'compact' | 'comfortable' | 'spacious'
export type StatusTone = 'success' | 'warning' | 'danger' | 'info' | 'neutral'
export type MetricTone = StatusTone | 'brand'
export interface MetricStripItem {
  key: string
  label: string
  value: string | number
  hint?: string
  tone?: MetricTone
  iconKey?: string
}
export function densityClass(density: WorkbenchDensity): \`density-\${WorkbenchDensity}\` {
  return \`density-\${density}\`
}
`

export const syntheticMetricStrip = `<script setup lang="ts">
import MetricIconBg from './MetricIconBg.vue'
import { densityClass, type MetricStripItem, type WorkbenchDensity } from './glassWorkbench'

const props = withDefaults(defineProps<{
  items: MetricStripItem[]
  density?: WorkbenchDensity
  presentation?: 'panel' | 'inline'
  source?: 'backdrop' | 'wallpaper'
  ariaLabel?: string
}>(), {
  density: 'comfortable',
  presentation: 'panel',
  source: 'backdrop',
  ariaLabel: '指标概览',
})
</script>

<template>
  <section
    :class="['metric-strip', 'glass-surface-frost', densityClass(props.density), { 'samples-wallpaper': props.source === 'wallpaper' }]"
    :data-presentation="props.presentation"
    role="list"
    :aria-label="props.ariaLabel"
  >
    <article
      v-for="item in props.items"
      :key="item.key"
      class="metric-strip__item"
      role="listitem"
    >
      <MetricIconBg :icon-key="item.iconKey" :tone="item.tone ?? 'brand'" />
      <div class="metric-strip__content">
        <span class="metric-strip__label">{{ item.label }}</span>
        <strong class="metric-strip__value">{{ item.value }}</strong>
        <small v-if="item.hint" class="metric-strip__hint">{{ item.hint }}</small>
      </div>
    </article>
  </section>
</template>

<style scoped lang="scss">
.metric-strip {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(12rem, 1fr));
  gap: var(--section-gap);
  padding: var(--panel-padding);
  border-radius: var(--radius-lg);
}

.metric-strip__item + .metric-strip__item {
  border-inline-start: 1px solid var(--border-divider);
}

.metric-strip[data-presentation='inline'] {
  padding: 0;
  border: 0;
  border-radius: 0;
  background: transparent;
  box-shadow: none;
  backdrop-filter: none;
}
</style>
`

export const syntheticStatusTag = `<script setup lang="ts">
import { computed } from 'vue'
import type { StatusTone } from './glassWorkbench'

const props = withDefaults(defineProps<{
  label: string
  tone?: StatusTone
  size?: 'small' | 'default' | 'large'
  pulse?: boolean
}>(), {
  tone: 'neutral',
  size: 'small',
  pulse: false,
})
const tagType = computed(() => props.tone === 'neutral' ? 'info' : props.tone)
</script>

<template>
  <el-tag
    class="status-tag"
    :class="\`status-tag--\${props.tone}\`"
    :type="tagType"
    :size="props.size"
  >
    <span v-if="props.pulse" class="status-tag__pulse" aria-hidden="true" />
    {{ props.label }}
  </el-tag>
</template>

<style scoped lang="scss">
.status-tag--success {
  color: var(--status-success);
  background: var(--status-success-soft);
}
.status-tag--warning {
  color: var(--status-warning);
  background: var(--status-warning-soft);
}
.status-tag--danger {
  color: var(--status-danger);
  background: var(--status-danger-soft);
}
.status-tag--info {
  color: var(--status-info);
  background: var(--status-info-soft);
}
.status-tag--neutral {
  color: var(--status-neutral);
  background: var(--status-neutral-soft);
}
</style>
`

export const syntheticMetricIconBg = `<script setup lang="ts">
import { computed } from 'vue'
import type { MetricTone } from './glassWorkbench'

const props = withDefaults(defineProps<{
  iconKey?: string
  tone?: string
}>(), {
  iconKey: 'scan',
  tone: 'brand',
})
const toneAliases = {
  brand: 'brand',
  success: 'success',
  warning: 'warning',
  danger: 'danger',
  info: 'info',
  neutral: 'neutral',
} satisfies Record<string, MetricTone>
const semanticTone = computed<MetricTone>(() => toneAliases[props.tone] ?? 'brand')
</script>

<template>
  <span class="metric-icon-bg" :class="\`metric-icon-bg--\${semanticTone}\`" aria-hidden="true">
    <slot v-if="$slots.default" />
    <svg v-else class="metric-icon-bg__svg" viewBox="0 0 24 24" focusable="false" />
  </span>
</template>

<style scoped lang="scss">
.metric-icon-bg {
  width: var(--metric-icon-bg-size, 48px);
  height: var(--metric-icon-bg-size, 48px);
  border-radius: var(--metric-icon-bg-radius, 14px);
  background: var(--surface-glass-control);
  box-shadow: var(--inner-highlight);
}
.metric-icon-bg__svg {
  width: var(--metric-icon-glyph-size, 24px);
  stroke-width: var(--metric-icon-stroke-width, 1.55);
}
.metric-icon-bg--brand {
  color: var(--brand-active);
  background: var(--surface-glass-selected);
}
.metric-icon-bg--success {
  color: var(--status-success);
  background: var(--status-success-soft);
}
.metric-icon-bg--warning {
  color: var(--status-warning);
  background: var(--status-warning-soft);
}
.metric-icon-bg--danger {
  color: var(--status-danger);
  background: var(--status-danger-soft);
}
.metric-icon-bg--info {
  color: var(--status-info);
  background: var(--status-info-soft);
}
.metric-icon-bg--neutral {
  color: var(--status-neutral);
  background: var(--status-neutral-soft);
}
</style>
`

export const syntheticCommonStatusTag = `<script setup lang="ts">
import { computed } from 'vue'
import StatusTag from './common/StatusTag.vue'
import type { StatusTone } from './common/glassWorkbench'
import { commonStatusTagType, formatCommonStatusLabel } from '@/utils/uiLabels'

const props = defineProps<{
  status?: string | null
}>()
const label = computed(() => formatCommonStatusLabel(props.status))
const tone = computed<StatusTone>(() => commonStatusTagType(props.status))
</script>

<template>
  <StatusTag :label="label" :tone="tone" />
</template>
`

export const syntheticPageHeader = `<script setup lang="ts">
import { densityClass, type WorkbenchDensity } from './glassWorkbench'

const props = withDefaults(defineProps<{
  title: string
  eyebrow?: string
  description?: string
  density?: WorkbenchDensity
  presentation?: 'panel' | 'plain'
  backLabel?: string
  showBack?: boolean
}>(), {
  density: 'comfortable',
  presentation: 'panel',
  backLabel: '返回',
  showBack: false,
})
const emit = defineEmits<{ back: [] }>()
</script>

<template>
  <header :class="['app-page-header', 'glass-surface-panel', densityClass(props.density)]" :data-presentation="props.presentation">
    <button
      v-if="props.showBack"
      class="app-page-header__back"
      :aria-label="props.backLabel"
      @click="emit('back')"
    >
      Back
    </button>
    <slot name="leading" />
    <slot name="tags" />
    <slot name="meta" />
    <slot name="actions" />
  </header>
</template>

<style scoped lang="scss">
.app-page-header {
  padding: var(--layout-page-header-padding-block) var(--layout-page-header-padding-inline);
  gap: var(--section-gap);
}

.app-page-header__back:focus-visible {
  outline: 2px solid var(--border-focus);
}
</style>
`

export const syntheticWorkbenchPanel = `<script setup lang="ts">
import { densityClass, type WorkbenchDensity } from './glassWorkbench'

const props = withDefaults(defineProps<{
  title?: string
  description?: string
  density?: WorkbenchDensity
}>(), {
  density: 'comfortable',
})
</script>

<template>
  <section :class="['workbench-panel', 'glass-surface-panel', densityClass(props.density)]">
    <header class="workbench-panel__header">
      <slot name="header" />
      <div class="workbench-panel__actions"><slot name="actions" /></div>
    </header>
    <div class="workbench-panel__body"><slot /></div>
    <footer class="workbench-panel__footer"><slot name="footer" /></footer>
  </section>
</template>

<style scoped lang="scss">
.workbench-panel {
  padding: var(--panel-padding);
  gap: var(--section-gap);
}
</style>
`

export const syntheticFilterBar = `<script setup lang="ts">
import { densityClass, type WorkbenchDensity } from './glassWorkbench'

const props = withDefaults(defineProps<{
  density?: WorkbenchDensity
}>(), {
  density: 'comfortable',
})
const emit = defineEmits<{ query: [] }>()
</script>

<template>
  <form
    :class="['filter-bar', 'glass-surface-control', densityClass(props.density)]"
    data-presentation="inline"
    @submit.prevent="emit('query')"
  >
    <div class="filter-bar__fields"><slot /></div>
    <div class="filter-bar__actions">
      <slot name="actions" />
    </div>
  </form>
</template>

<style scoped lang="scss">
.filter-bar {
  display: flex;
  gap: var(--section-gap);
}

.filter-bar[data-presentation='inline'] {
  padding: 0;
  border: 0;
  border-radius: 0;
  background: transparent;
  box-shadow: none;
}
</style>
`

export const syntheticDataTableShell = `<script setup lang="ts">
import { densityClass, type WorkbenchDensity } from './glassWorkbench'

const props = withDefaults(defineProps<{
  density?: WorkbenchDensity
  surface?: 'panel' | 'none'
  loading?: boolean
  loadingText?: string
  empty?: boolean
  preserveEmptyBody?: boolean
  emptyDescription?: string
}>(), {
  density: 'comfortable',
  surface: 'panel',
  loading: false,
  loadingText: '正在加载',
  empty: false,
  preserveEmptyBody: false,
  emptyDescription: '暂无数据',
})
</script>

<template>
  <section
    v-loading="props.loading"
    :element-loading-text="props.loadingText"
    :class="['data-table-shell', 'glass-loading-surface', { 'glass-surface-panel': props.surface === 'panel' }, densityClass(props.density), { 'is-empty': props.empty && !props.loading }, { 'data-table-shell--loading-empty': props.empty && props.loading }, { 'data-table-shell--preserve-empty-body': props.preserveEmptyBody }]"
  >
    <div v-if="$slots.toolbar" class="data-table-shell__toolbar">
      <slot name="toolbar" />
    </div>
    <div class="data-table-shell__body"><slot /></div>
    <div v-if="props.empty && !props.loading" class="data-table-shell__empty">
      <slot name="empty"><el-empty :description="props.emptyDescription" /></slot>
    </div>
    <div
      v-if="$slots.pagination"
      class="data-table-shell__pagination"
    >
      <slot name="pagination" />
    </div>
  </section>
</template>

<style scoped lang="scss">
.data-table-shell {
  display: flex;
  gap: var(--section-gap);
  padding: var(--panel-padding);
}
</style>
`

export const syntheticAppDialog = `<script setup lang="ts">
import LiquidGlassLayer from './LiquidGlassLayer.vue'

defineOptions({ inheritAttrs: false })

const props = defineProps<{
  modelValue: boolean
  title: string
  description?: string
  width?: string | number
}>()
const emit = defineEmits<{
  'update:modelValue': [value: boolean]
}>()
</script>

<template>
  <el-dialog
    v-bind="$attrs"
    append-to-body
    class="app-dialog glass-surface-overlay liquid-glass-host"
    :model-value="props.modelValue"
    :title="props.title"
    :width="props.width"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <LiquidGlassLayer host-selector=".app-dialog" />
    <template v-if="$slots.header" #header="headerProps">
      <slot name="header" v-bind="headerProps" />
    </template>
    <p v-if="props.description" class="app-dialog__description">
      {{ props.description }}
    </p>
    <hr v-if="props.description" class="app-dialog__divider" />
    <slot />
    <template v-if="$slots.footer" #footer>
      <slot name="footer" />
    </template>
  </el-dialog>
</template>

<style scoped lang="scss">
.app-dialog__description {
  margin: 0;
  color: var(--text-secondary);
  line-height: 1.6;
}

.app-dialog__divider {
  margin: var(--section-gap) 0;
  border: 0;
  border-block-start: 1px solid var(--border-divider);
}
</style>
`

export const syntheticAppDrawer = `<script setup lang="ts">
import LiquidGlassLayer from './LiquidGlassLayer.vue'

defineOptions({ inheritAttrs: false })

const props = defineProps<{
  modelValue: boolean
  title: string
  description?: string
  size?: string | number
}>()
const emit = defineEmits<{
  'update:modelValue': [value: boolean]
}>()
</script>

<template>
  <el-drawer
    v-bind="$attrs"
    :append-to-body="$attrs.modal !== false"
    class="app-drawer glass-surface-overlay liquid-glass-host"
    :model-value="props.modelValue"
    :title="props.title"
    :size="props.size"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <LiquidGlassLayer host-selector=".app-drawer" />
    <template v-if="$slots.header" #header="headerProps">
      <slot name="header" v-bind="headerProps" />
    </template>
    <p v-if="props.description" class="app-drawer__description">
      {{ props.description }}
    </p>
    <hr v-if="props.description" class="app-drawer__divider" />
    <slot />
    <template v-if="$slots.footer" #footer>
      <slot name="footer" />
    </template>
  </el-drawer>
</template>

<style scoped lang="scss">
.app-drawer__description {
  margin: 0;
  color: var(--text-secondary);
  line-height: 1.6;
}

.app-drawer__divider {
  margin: var(--section-gap) 0;
  border: 0;
  border-block-start: 1px solid var(--border-divider);
}
</style>
`

export const syntheticElementPlusMappings = `.el-table {
  --el-table-header-bg-color: var(--surface-reading-header);
  --el-table-header-text-color: var(--text-muted);
  --el-table-text-color: var(--text-secondary);
  --el-table-border-color: var(--border-divider);
}

.el-pagination {
  --el-fill-color-blank: var(--surface-solid-control);
  --el-pagination-button-color: var(--text-secondary);
  --el-pagination-button-disabled-color: var(--text-disabled);
  --el-pagination-button-disabled-bg-color: var(--surface-solid-disabled);
  --el-color-primary: var(--brand-primary);
  --el-border-color: var(--border-readable);
}

.el-tabs {
  --el-text-color-primary: var(--text-primary);
  --el-text-color-regular: var(--text-secondary);
  --el-border-color-light: var(--border-subtle);
  --el-color-primary: var(--brand-primary);
}

.el-dialog {
  --el-dialog-bg-color: var(--surface-solid-overlay);
  --el-text-color-primary: var(--text-primary);
  --el-border-color: var(--border-readable);
}

.el-drawer {
  --el-drawer-bg-color: var(--surface-solid-overlay);
  --el-text-color-primary: var(--text-primary);
  --el-border-color: var(--border-readable);
}

.el-pagination .btn-prev:focus-visible,
.el-pagination .btn-next:focus-visible,
.el-pagination .el-pager li:focus-visible,
.el-tabs__item:focus-visible {
  outline: 2px solid var(--border-focus);
  outline-offset: 2px;
}
`

export const syntheticComponent = `<template>
  <section class="synthetic-panel glass-surface-panel density-comfortable">
    Contract baseline
  </section>
</template>

<style scoped lang="scss">
.synthetic-panel {
  color: var(--text-primary);
  background: rgb(var(--brand-primary-rgb) / 0.12);
  box-shadow: var(--shadow-panel);
}
</style>
`

export const syntheticConsumer = `<script setup lang="ts">
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
</script>

<template>
  <WorkbenchPanel>Representative content</WorkbenchPanel>
</template>
`
