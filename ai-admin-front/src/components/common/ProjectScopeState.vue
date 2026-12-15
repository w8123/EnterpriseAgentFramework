<template>
  <LiquidGlassEmptyState
    class="project-scope-state"
    :class="`is-${status}`"
    :title="title"
    :description="message"
    :icon="Cpu"
    :source="source"
    :role="status === 'blocked' ? 'alert' : 'status'"
    aria-live="polite"
  >
    <div v-if="showQuickPick" class="project-scope-state__quick-list" role="group" aria-label="快速选择项目">
      <button
        v-for="project in selectableProjects"
        :key="project.id"
        type="button"
        class="project-scope-state__quick-item"
        @click="selectProject(project.id)"
      >
        <span class="project-scope-state__quick-copy">
          <strong>{{ project.name }}</strong>
          <small v-if="project.projectCode?.trim()">{{ project.projectCode.trim() }}</small>
        </span>
        <el-icon class="project-scope-state__quick-arrow" aria-hidden="true"><ArrowRight /></el-icon>
      </button>
    </div>
    <div v-else-if="canInlineSelectProject" class="project-scope-state__picker">
      <PageProjectScopeSelect
        :allow-all="canInlineSelectAll"
        :source="source"
        placeholder="选择项目以继续"
      />
    </div>
    <LiquidGlassButton v-else-if="showSelectProject" type="primary" @click="emit('select-project')">
      {{ selectLabel }}
    </LiquidGlassButton>
    <LiquidGlassButton v-if="canRetry" type="primary" :loading="retrying" @click="emit('retry')">
      {{ retryLabel }}
    </LiquidGlassButton>
  </LiquidGlassEmptyState>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { ArrowRight, Cpu } from '@element-plus/icons-vue'
import LiquidGlassEmptyState from './LiquidGlassEmptyState.vue'
import LiquidGlassButton from './LiquidGlassButton.vue'
import PageProjectScopeSelect from './PageProjectScopeSelect.vue'
import type { LiquidGlassSource } from './liquidGlassContext'
import { usePageProjectScope } from '@/composables/usePageProjectScope'

export type ProjectScopeStateStatus = 'inactive' | 'pending' | 'resolved' | 'blocked'

const props = withDefaults(defineProps<{
  title: string
  message: string
  status: ProjectScopeStateStatus
  source?: LiquidGlassSource
  allowAll?: boolean
  quickPick?: boolean
  quickPickLimit?: number
  showSelectProject?: boolean
  canRetry?: boolean
  retrying?: boolean
  selectLabel?: string
  retryLabel?: string
}>(), {
  allowAll: true,
  quickPick: false,
  quickPickLimit: 6,
  showSelectProject: false,
  canRetry: false,
  retrying: false,
  selectLabel: '选择项目',
  retryLabel: '重试',
})

const emit = defineEmits<{
  (event: 'select-project'): void
  (event: 'retry'): void
}>()

const scope = usePageProjectScope()

const canInlineSelectAll = computed(() => Boolean(
  props.allowAll && scope?.canSelectAll?.value,
))

const selectableProjects = computed(() => (
  (scope?.readableProjects?.value ?? []).filter((project) => (
    !scope?.requiresProjectCode?.value || Boolean(project.projectCode?.trim())
  ))
))

const hasSelectableProject = computed(() => selectableProjects.value.length > 0)

const canInlineSelectProject = computed(() => Boolean(
  scope?.isActive?.value
    && !scope.isCatalogLoading?.value
    && scope.status?.value !== 'pending'
    && scope.recoveryAction?.value !== 'retry-catalog'
    && scope.recoveryAction?.value !== 'retry-normalization'
    && (canInlineSelectAll.value || hasSelectableProject.value),
))

const showQuickPick = computed(() => Boolean(
  props.quickPick
    && canInlineSelectProject.value
    && !canInlineSelectAll.value
    && selectableProjects.value.length > 0
    && selectableProjects.value.length <= props.quickPickLimit,
))

function selectProject(projectId: number) {
  if (!scope?.isActive?.value) return
  void scope.selectScope(projectId)
}
</script>

<style scoped lang="scss">
.project-scope-state__picker {
  width: min(260px, 100%);
}

.project-scope-state__quick-list {
  display: grid;
  width: min(520px, 100%);
  grid-template-columns: repeat(auto-fit, minmax(min(210px, 100%), 1fr));
  gap: var(--layout-control-gap);
  margin-top: 4px;
}

.project-scope-state__quick-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  min-width: 0;
  min-height: 48px;
  padding: 10px 14px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-control);
  box-shadow: var(--inner-highlight);
  color: var(--text-primary);
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition:
    border-color var(--motion-duration-fast) ease,
    background-color var(--motion-duration-fast) ease,
    transform var(--motion-duration-fast) ease;

  &:hover {
    border-color: var(--brand-primary);
    background: var(--brand-soft-bg);
    transform: translateY(-1px);

    .project-scope-state__quick-arrow {
      color: var(--brand-on-surface);
      transform: translateX(2px);
    }
  }

  &:focus-visible {
    outline: 2px solid var(--border-focus);
    outline-offset: 2px;
  }
}

.project-scope-state__quick-copy {
  display: grid;
  min-width: 0;
  gap: 2px;

  strong {
    overflow: hidden;
    color: var(--text-primary);
    font-size: 13px;
    font-weight: 600;
    line-height: 1.4;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  small {
    overflow: hidden;
    color: var(--text-muted);
    font-family: var(--font-family-mono);
    font-size: 11px;
    line-height: 1.3;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
}

.project-scope-state__quick-arrow {
  flex-shrink: 0;
  color: var(--text-muted);
  font-size: 14px;
  transition:
    color var(--motion-duration-fast) ease,
    transform var(--motion-duration-fast) ease;
}

@media (prefers-reduced-motion: reduce) {
  .project-scope-state__quick-item,
  .project-scope-state__quick-arrow {
    transition: none;
  }

  .project-scope-state__quick-item:hover,
  .project-scope-state__quick-item:hover .project-scope-state__quick-arrow {
    transform: none;
  }
}
</style>
