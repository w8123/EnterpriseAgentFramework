<template>
  <LiquidGlassSelect
    v-if="scope?.isActive?.value"
    class="page-project-scope-select"
    :source="source"
    :model-value="selectedValue"
    :loading="Boolean(scope.isCatalogLoading?.value)"
    filterable
    :placeholder="resolvedPlaceholder"
    :dropdown-title="dropdownTitle"
    :aria-label="ariaLabel"
    @update:model-value="handleScopeChange"
    @change="handleScopeChange"
    @visible-change="handleVisibleChange"
  >
    <el-option
      v-if="allowAll"
      :value="ALL_SCOPE_VALUE"
      :label="allLabel"
      :disabled="!scope.canSelectAll?.value"
    />
    <el-option
      v-for="project in scope.readableProjects?.value || []"
      :key="project.id"
      :label="optionLabel(project)"
      :value="project.id"
      :disabled="optionDisabled(project)"
    >
      <div class="page-project-scope-option">
        <span>{{ project.name }}</span>
        <small>{{ optionHint(project) }}</small>
      </div>
    </el-option>
  </LiquidGlassSelect>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import LiquidGlassSelect from './LiquidGlassSelect.vue'
import type { LiquidGlassSource } from './liquidGlassContext'
import { usePageProjectScope, type PageProjectScopeSelection } from '@/composables/usePageProjectScope'

const ALL_SCOPE_VALUE: PageProjectScopeSelection = 'all'

const props = withDefaults(defineProps<{
  allowAll?: boolean
  allLabel?: string
  placeholder?: string
  ariaLabel?: string
  dropdownTitle?: string
  source?: LiquidGlassSource
}>(), {
  allowAll: true,
  allLabel: '全部项目',
  placeholder: '',
  ariaLabel: '项目范围',
  dropdownTitle: '项目范围',
})

const scope = usePageProjectScope()

const selectedValue = computed<PageProjectScopeSelection | undefined>(() => {
  const current = scope?.selection?.value ?? null
  if (current === null) return undefined
  if (current === ALL_SCOPE_VALUE && !props.allowAll) return undefined
  return current
})

const resolvedPlaceholder = computed(() => {
  if (props.placeholder) return props.placeholder
  return props.allowAll && scope?.canSelectAll?.value ? props.allLabel : '选择项目'
})

function optionDisabled(project: { projectCode?: string | null }) {
  return Boolean(scope?.requiresProjectCode?.value && !project.projectCode?.trim())
}

function optionLabel(project: { name: string; projectCode?: string | null }) {
  return optionDisabled(project) ? `${project.name}（未配置项目编码）` : project.name
}

function optionHint(project: { id: number; projectCode?: string | null }) {
  return project.projectCode?.trim() || (
    scope?.requiresProjectCode?.value ? '未配置项目编码' : `ID ${project.id}`
  )
}

function handleScopeChange(value: unknown) {
  if (!scope?.isActive?.value) return
  if (value === ALL_SCOPE_VALUE && props.allowAll) {
    void scope.selectScope(ALL_SCOPE_VALUE)
  } else if (typeof value === 'number') {
    void scope.selectScope(value)
  }
}

function handleVisibleChange(visible: boolean) {
  if (visible && scope?.isActive?.value) {
    void scope.refreshCatalog?.()
  }
}
</script>

<style scoped lang="scss">
.page-project-scope-select {
  min-width: 176px;
}

.page-project-scope-option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;

  small {
    color: var(--text-muted);
    font-size: 12px;
  }
}
</style>
