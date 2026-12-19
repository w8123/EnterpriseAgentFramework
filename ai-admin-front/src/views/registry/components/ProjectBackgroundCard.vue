<template>
  <LiquidGlassCard
    as="section"
    source="wallpaper"
    class="project-background-card"
    :class="{ 'is-empty': !hasBackground }"
    aria-label="项目背景"
  >
    <div class="project-background-card__head">
      <div class="project-background-card__heading">
        <h2 class="project-background-card__title">项目背景</h2>
        <span class="project-background-card__badge">智能体共享业务背景</span>
      </div>
      <div v-if="showToggle || showEditAction" class="project-background-card__actions">
        <LiquidGlassButton
          v-if="showToggle"
          link
          type="primary"
          size="small"
          source="backdrop"
          :icon="expanded ? ArrowUp : ArrowDown"
          :aria-expanded="expanded ? 'true' : 'false'"
          :aria-controls="contentId"
          data-testid="project-background-toggle"
          @click="expanded = !expanded"
        >
          {{ expanded ? '收起' : '展开全文' }}
        </LiquidGlassButton>
        <LiquidGlassButton
          v-if="showEditAction"
          size="small"
          source="backdrop"
          :icon="EditPen"
          data-testid="project-background-edit"
          @click="emit('edit')"
        >
          {{ hasBackground ? '编辑' : '填写项目背景' }}
        </LiquidGlassButton>
      </div>
    </div>

    <div
      v-if="hasBackground"
      :id="contentId"
      class="project-background-card__content"
      :class="{ 'is-collapsed': isCollapsible && !expanded }"
      data-testid="project-background-content"
    >{{ displayedText }}</div>

    <p
      v-else
      class="project-background-card__empty"
      data-testid="project-background-empty"
    >{{ detailUnavailable ? PROJECT_BACKGROUND_UNAVAILABLE_HINT : PROJECT_BACKGROUND_EMPTY_HINT }}</p>
  </LiquidGlassCard>
</template>

<script setup lang="ts">
import { computed, ref, watch, useId } from 'vue'
import { ArrowDown, ArrowUp, EditPen } from '@element-plus/icons-vue'
import { LiquidGlassButton, LiquidGlassCard } from '@/components/common/liquid-glass'
import {
  PROJECT_BACKGROUND_EMPTY_HINT,
  PROJECT_BACKGROUND_UNAVAILABLE_HINT,
  buildProjectBackgroundPreview,
  isProjectBackgroundCollapsible,
  normalizeProjectBackgroundLineEndings,
} from '@/views/registry/projectBackground'

const props = withDefaults(defineProps<{
  projectBackground?: string | null
  canWrite?: boolean
  detailUnavailable?: boolean
  resetKey?: string | number
}>(), {
  projectBackground: undefined,
  canWrite: false,
  detailUnavailable: false,
  resetKey: '',
})

const emit = defineEmits<{
  edit: []
}>()

const contentId = `project-background-content-${useId()}`
const expanded = ref(false)

watch(
  () => props.resetKey,
  () => {
    expanded.value = false
  },
  { flush: 'sync' },
)

const normalizedText = computed(() =>
  normalizeProjectBackgroundLineEndings(props.projectBackground ?? '').trim(),
)
const hasBackground = computed(() => normalizedText.value.length > 0)
const isCollapsible = computed(() => isProjectBackgroundCollapsible(normalizedText.value))
const showToggle = computed(() => hasBackground.value && isCollapsible.value)
const showEditAction = computed(() =>
  Boolean(props.canWrite) && (hasBackground.value || !props.detailUnavailable),
)
const displayedText = computed(() => {
  if (!hasBackground.value) return ''
  if (isCollapsible.value && !expanded.value) {
    return buildProjectBackgroundPreview(normalizedText.value)
  }
  return normalizedText.value
})
</script>

<style scoped lang="scss">
.project-background-card {
  display: grid;
  gap: 10px;
  min-width: 0;
}

.project-background-card.is-empty {
  gap: 6px;
}

.project-background-card__head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px 12px;
  min-width: 0;
}

.project-background-card__heading {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.project-background-card__title {
  margin: 0;
  color: var(--text-primary);
  font-size: 16px;
  font-weight: 700;
  line-height: 24px;
}

.project-background-card__badge {
  display: inline-flex;
  align-items: center;
  padding: 1px 8px;
  border: 1px solid var(--border-glass-edge);
  border-radius: var(--radius-pill);
  background: var(--surface-glass-inset);
  box-shadow: var(--glass-rim-double);
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 18px;
}

.project-background-card__actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--layout-control-gap);
}

.project-background-card__content {
  min-width: 0;
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  color: var(--text-primary);
  font-family: var(--font-family-sans);
  font-size: 13px;
  line-height: 1.65;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  word-break: break-word;
}

.project-background-card__empty {
  margin: 0;
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.6;
}
</style>
