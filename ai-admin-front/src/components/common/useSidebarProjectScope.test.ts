import { defineComponent, h, reactive, ref } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import { ALL_SCOPE_VALUE, NO_PROJECT_VALUE, useSidebarProjectScope } from './useSidebarProjectScope'

function createMockProjectStore(overrides: Record<string, unknown> = {}) {
  return reactive({
    projects: [
      { id: 1, name: '项目 A', projectCode: 'proj-a', baseUrl: '', contextPath: '', toolCount: 0, status: 'created' },
      { id: 2, name: '项目 B', projectCode: '', baseUrl: '', contextPath: '', toolCount: 0, status: 'created' },
    ],
    loading: false,
    status: 'ready',
    errorMessage: null,
    hasLoadedSuccessfully: true,
    currentProject: null as { id: number; name: string; projectCode?: string } | null,
    fetchProjects: vi.fn().mockResolvedValue([]),
    selectCurrentProject: vi.fn(),
    ...overrides,
  }) as any
}

function createMockPageScope(overrides: Record<string, unknown> = {}) {
  return {
    isRouteConnected: ref(true),
    isActive: ref(true),
    resourceLabel: ref('Agent'),
    requiresProjectCode: ref(true),
    status: ref('resolved'),
    feedbackMessage: ref(''),
    recoveryAction: ref('none'),
    recoveryLabel: ref(''),
    isCatalogLoading: ref(false),
    hasCatalogError: ref(false),
    readableProjects: ref([
      { id: 1, name: '项目 A', projectCode: 'proj-a' },
      { id: 2, name: '项目 B', projectCode: '' },
    ]),
    canSelectAll: ref(true),
    selection: ref<number | 'all' | null>('all'),
    currentScopeLabel: ref('全部项目'),
    selectScope: vi.fn().mockResolvedValue(true),
    refreshCatalog: vi.fn().mockResolvedValue([]),
    retryCatalog: vi.fn().mockResolvedValue([]),
    retryScope: vi.fn().mockResolvedValue(true),
    ...overrides,
  } as any
}

describe('useSidebarProjectScope', () => {
  it('loads store projects on mount when project panel is visible and store is idle', async () => {
    const projectStore = createMockProjectStore({ status: 'idle', projects: [], hasLoadedSuccessfully: false })
    const hideProjectPanel = ref(false)
    let api!: ReturnType<typeof useSidebarProjectScope>

    const Host = defineComponent({
      setup() {
        api = useSidebarProjectScope({ hideProjectPanel, projectStore, pageProjectScope: null })
        return () => h('div')
      },
    })
    mount(Host)
    await flushPromises()

    expect(projectStore.fetchProjects).toHaveBeenCalledTimes(1)
    expect(api.sidebarProjectSelection.value).toBe(NO_PROJECT_VALUE)
    expect(api.sidebarProjectPillLabel.value).toBe('平台级')
  })

  it('delegates selection, hints and recovery actions when pageProjectScope is active', async () => {
    const projectStore = createMockProjectStore()
    const pageProjectScope = createMockPageScope({
      selection: ref('all'),
      hasCatalogError: ref(true),
      recoveryAction: ref('retry-catalog'),
      recoveryLabel: ref('重试加载项目目录'),
    })
    const hideProjectPanel = ref(false)
    const api = useSidebarProjectScope({ hideProjectPanel, projectStore, pageProjectScope })

    expect(api.usesPageProjectScope.value).toBe(true)
    expect(api.sidebarProjectPillLabel.value).toBe('全部 Agent')
    expect(api.sidebarProjectOptionDisabled({ projectCode: '' })).toBe(true)
    expect(api.sidebarProjectOptionLabel({ name: '项目 B', projectCode: '' })).toBe('项目 B（未配置项目编码）')
    expect(api.sidebarProjectOptionHint({ id: 2, projectCode: '' })).toBe('未配置项目编码')
    expect(api.projectCatalogFeedbackRole.value).toBe('alert')
    expect(api.showProjectRetry.value).toBe(true)

    api.handleProjectChange(ALL_SCOPE_VALUE)
    api.handleProjectChange(1)
    expect(pageProjectScope.selectScope).toHaveBeenCalledWith(ALL_SCOPE_VALUE)
    expect(pageProjectScope.selectScope).toHaveBeenCalledWith(1)

    api.handleProjectVisibleChange(true)
    expect(pageProjectScope.refreshCatalog).toHaveBeenCalledTimes(1)

    await api.retryProjectOptions()
    expect(pageProjectScope.retryCatalog).toHaveBeenCalledTimes(1)
  })

  it('updates store project selection and retries store fetch in global mode', async () => {
    const projectStore = createMockProjectStore({ status: 'error', errorMessage: '失败', hasLoadedSuccessfully: false })
    const hideProjectPanel = ref(false)
    const api = useSidebarProjectScope({ hideProjectPanel, projectStore, pageProjectScope: null })

    expect(api.projectCatalogFeedback.value).toBe('失败')
    expect(api.projectCatalogFeedbackTone.value).toBe('is-error')
    expect(api.showProjectRetry.value).toBe(true)

    api.handleProjectChange(1)
    api.handleProjectChange(NO_PROJECT_VALUE)
    expect(projectStore.selectCurrentProject).toHaveBeenNthCalledWith(1, 1)
    expect(projectStore.selectCurrentProject).toHaveBeenNthCalledWith(2, null)

    await api.retryProjectOptions()
    expect(projectStore.fetchProjects).toHaveBeenCalledTimes(1)
  })
})
