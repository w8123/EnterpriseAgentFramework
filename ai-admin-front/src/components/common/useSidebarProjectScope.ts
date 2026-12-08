import { computed, getCurrentInstance, onMounted, ref, watch, type Ref } from 'vue'
import type { PageProjectScopeController } from '@/composables/usePageProjectScope'
import type { useProjectStore } from '@/store/project'

export const NO_PROJECT_VALUE = '__reachai_no_project__'
export const ALL_SCOPE_VALUE = 'all'

export interface UseSidebarProjectScopeOptions {
  hideProjectPanel: Ref<boolean>
  projectStore: ReturnType<typeof useProjectStore>
  pageProjectScope: PageProjectScopeController | null
}

export function useSidebarProjectScope({
  hideProjectPanel,
  projectStore,
  pageProjectScope,
}: UseSidebarProjectScopeOptions) {
  const retryingProjectOptions = ref(false)

  const usesPageProjectScope = computed(() => Boolean(
    pageProjectScope?.isRouteConnected.value && pageProjectScope.isActive.value,
  ))

  const sidebarProjectOptions = computed(() => (
    usesPageProjectScope.value && pageProjectScope
      ? pageProjectScope.readableProjects.value
      : projectStore.projects
  ))

  const sidebarCanSelectAll = computed(() => (
    usesPageProjectScope.value && pageProjectScope
      ? pageProjectScope.canSelectAll.value
      : false
  ))

  const sidebarProjectSelection = computed(() => (
    usesPageProjectScope.value && pageProjectScope
      ? pageProjectScope.selection.value
      : projectStore.currentProject?.id ?? NO_PROJECT_VALUE
  ))

  const sidebarProjectLoading = computed(() => (
    usesPageProjectScope.value && pageProjectScope
      ? pageProjectScope.isCatalogLoading.value
      : projectStore.loading
  ))

  const sidebarProjectPlaceholder = computed(() => (
    usesPageProjectScope.value && pageProjectScope
      ? pageProjectScope.currentScopeLabel.value
      : '平台范围'
  ))

  const sidebarHasResolvedScope = computed(() => (
    usesPageProjectScope.value && pageProjectScope
      ? pageProjectScope.selection.value !== null
      : projectStore.currentProject !== null
  ))

  const sidebarProjectPillLabel = computed(() => {
    if (usesPageProjectScope.value && pageProjectScope) {
      if (pageProjectScope.selection.value === ALL_SCOPE_VALUE) {
        return `全部 ${pageProjectScope.resourceLabel.value}`
      }
      if (pageProjectScope.selection.value !== null) return '项目级'
      return '范围未确认'
    }
    return projectStore.currentProject ? '项目级' : '平台级'
  })

  function sidebarProjectOptionDisabled(project: { projectCode?: string | null }) {
    return Boolean(
      usesPageProjectScope.value
        && pageProjectScope?.requiresProjectCode.value
        && !project.projectCode?.trim(),
    )
  }

  function sidebarProjectOptionLabel(project: { name: string; projectCode?: string | null }) {
    return sidebarProjectOptionDisabled(project)
      ? `${project.name}（未配置项目编码）`
      : project.name
  }

  function sidebarProjectOptionHint(project: { id: number; projectCode?: string | null }) {
    return project.projectCode?.trim() || (
      usesPageProjectScope.value && pageProjectScope?.requiresProjectCode.value
        ? '未配置项目编码'
        : `ID ${project.id}`
    )
  }

  const projectCatalogFeedback = computed(() => {
    if (usesPageProjectScope.value && pageProjectScope) {
      if (pageProjectScope.feedbackMessage.value) return pageProjectScope.feedbackMessage.value
      if (pageProjectScope.hasCatalogError.value) return '项目列表暂时无法刷新'
      if (projectStore.status === 'loading') {
        return projectStore.hasLoadedSuccessfully ? '正在刷新项目列表…' : '正在加载项目列表…'
      }
      return ''
    }
    if (retryingProjectOptions.value) return '正在重试项目列表…'
    if (projectStore.status === 'error') {
      return projectStore.hasLoadedSuccessfully
        ? '项目列表暂时无法刷新'
        : (projectStore.errorMessage || '项目列表加载失败')
    }
    if (projectStore.status === 'ready' && !projectStore.projects.length) {
      return '暂无可用项目，当前为平台范围'
    }
    if (projectStore.status === 'loading') {
      return projectStore.hasLoadedSuccessfully ? '正在刷新项目列表…' : '正在加载项目列表…'
    }
    if (projectStore.status === 'idle') return '正在加载项目列表…'
    return ''
  })

  const projectCatalogFeedbackTone = computed(() => {
    if (usesPageProjectScope.value && pageProjectScope) {
      if (pageProjectScope.hasCatalogError.value || pageProjectScope.status.value === 'blocked') return 'is-error'
      return 'is-loading'
    }
    if (projectStore.status === 'error') return 'is-error'
    if (projectStore.status === 'ready' && !projectStore.projects.length) return 'is-empty'
    return 'is-loading'
  })

  const projectCatalogFeedbackRole = computed(() => (
    (usesPageProjectScope.value && pageProjectScope
      ? pageProjectScope.hasCatalogError.value || pageProjectScope.status.value === 'blocked'
      : projectStore.status === 'error') ? 'alert' : 'status'
  ))

  const projectRetryLabel = computed(() => (
    usesPageProjectScope.value && pageProjectScope
      ? (pageProjectScope.recoveryLabel.value || '重试加载项目列表')
      : '重试加载项目列表'
  ))

  const showProjectRetry = computed(() => (
    usesPageProjectScope.value && pageProjectScope
      ? pageProjectScope.recoveryAction.value === 'retry-catalog'
        || pageProjectScope.recoveryAction.value === 'retry-normalization'
      : projectStore.status === 'error'
  ))

  const projectRetryButtonLabel = computed(() => {
    if (sidebarProjectLoading.value || retryingProjectOptions.value) return '正在重试…'
    return projectRetryLabel.value === '重试加载项目列表'
      ? '重试'
      : projectRetryLabel.value
  })

  function ensureProjectOptionsLoaded() {
    if (!hideProjectPanel.value && !usesPageProjectScope.value && projectStore.status === 'idle') {
      void projectStore.fetchProjects()
    }
  }

  if (getCurrentInstance()) {
    onMounted(() => {
      ensureProjectOptionsLoaded()
    })
  }

  watch(hideProjectPanel, () => {
    ensureProjectOptionsLoaded()
  })

  function handleProjectChange(value: number | string | null | undefined) {
    if (usesPageProjectScope.value && pageProjectScope) {
      if (value === ALL_SCOPE_VALUE) {
        void pageProjectScope.selectScope(ALL_SCOPE_VALUE)
      } else if (typeof value === 'number') {
        void pageProjectScope.selectScope(value)
      }
      return
    }
    projectStore.selectCurrentProject(
      typeof value === 'number' ? value : null,
    )
  }

  function handleProjectVisibleChange(visible: boolean) {
    if (visible) {
      if (usesPageProjectScope.value && pageProjectScope) {
        void pageProjectScope.refreshCatalog()
      } else {
        void projectStore.fetchProjects()
      }
    }
  }

  async function retryProjectOptions() {
    if (projectStore.loading || retryingProjectOptions.value) return
    retryingProjectOptions.value = true
    try {
      if (usesPageProjectScope.value && pageProjectScope) {
        if (pageProjectScope.recoveryAction.value === 'retry-normalization') {
          await pageProjectScope.retryScope()
        } else if (pageProjectScope.recoveryAction.value === 'retry-catalog') {
          await pageProjectScope.retryCatalog()
        }
      } else {
        await projectStore.fetchProjects()
      }
    } finally {
      retryingProjectOptions.value = false
    }
  }

  return {
    NO_PROJECT_VALUE,
    ALL_SCOPE_VALUE,
    usesPageProjectScope,
    sidebarProjectOptions,
    sidebarCanSelectAll,
    sidebarProjectSelection,
    sidebarProjectLoading,
    sidebarProjectPlaceholder,
    sidebarHasResolvedScope,
    sidebarProjectPillLabel,
    sidebarProjectOptionDisabled,
    sidebarProjectOptionLabel,
    sidebarProjectOptionHint,
    projectCatalogFeedback,
    projectCatalogFeedbackTone,
    projectCatalogFeedbackRole,
    projectRetryLabel,
    showProjectRetry,
    projectRetryButtonLabel,
    retryingProjectOptions,
    ensureProjectOptionsLoaded,
    handleProjectChange,
    handleProjectVisibleChange,
    retryProjectOptions,
  }
}
