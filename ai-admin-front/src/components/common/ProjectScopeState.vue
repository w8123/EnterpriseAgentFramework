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
    <div v-if="canInlineSelectProject" class="project-scope-state__picker">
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
import { Cpu } from '@element-plus/icons-vue'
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
  showSelectProject?: boolean
  canRetry?: boolean
  retrying?: boolean
  selectLabel?: string
  retryLabel?: string
}>(), {
  allowAll: true,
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

const hasSelectableProject = computed(() => Boolean(
  scope?.readableProjects?.value?.some((project) => (
    !scope.requiresProjectCode?.value || Boolean(project.projectCode?.trim())
  )),
))

const canInlineSelectProject = computed(() => Boolean(
  scope?.isActive?.value
    && !scope.isCatalogLoading?.value
    && scope.status?.value !== 'pending'
    && scope.recoveryAction?.value !== 'retry-catalog'
    && scope.recoveryAction?.value !== 'retry-normalization'
    && (canInlineSelectAll.value || hasSelectableProject.value),
))
</script>

<style scoped lang="scss">
.project-scope-state__picker {
  width: min(260px, 100%);
}
</style>
