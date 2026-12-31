import { computed, onBeforeUnmount, onMounted, ref, type Ref } from 'vue'
import { isAxiosError } from 'axios'
import { useRoute } from 'vue-router'
import {
  listPageActionCatalog,
  listPageRegistry,
  type PageActionRegistryView,
  type PageRegistryView,
} from '@/api/embedOps'
import { listRegistryProjectInstances } from '@/api/registry'
import { getScanProjectDetail } from '@/api/scanProject'
import type { ProjectInstance } from '@/types/registry'
import type { ScanProject } from '@/types/scanProject'
import { useProjectStore } from '@/store/project'
import {
  countOfflineInstances,
  isSdkBackedProjectKind,
} from '@/views/registry/registryProjectDetailViewModel'

export interface UseRegistryProjectDetailDataDeps {
  projectCode?: Ref<string>
}

export function useRegistryProjectDetailData(deps: UseRegistryProjectDetailDataDeps = {}) {
  const route = useRoute()
  const projectStore = useProjectStore()
  const projectCode = deps.projectCode ?? computed(() => String(route.params.projectCode || ''))

  const project = ref<ScanProject | null>(null)
  const instances = ref<ProjectInstance[]>([])
  const instancesObservedAt = ref<number | null>(null)
  const pageRegistry = ref<PageRegistryView[]>([])
  const pageActions = ref<PageActionRegistryView[]>([])
  const loading = ref(false)
  const loadingInstances = ref(false)
  const projectMissing = ref(false)
  const loadError = ref('')
  const projectDetailLoadError = ref('')
  const instancesLoadError = ref('')
  let loadedProjectCode = ''
  let refreshSequence = 0
  let instanceLoadSequence = 0
  let pageCatalogLoadSequence = 0
  let instanceRequestPending = false
  let instancePollingTimer: ReturnType<typeof setInterval> | undefined

  const offlineInstanceCount = computed(() => countOfflineInstances(instances.value))

  const isSdkBackedProject = computed(() =>
    isSdkBackedProjectKind(project.value?.projectKind || ''),
  )

  async function loadInstances() {
    return fetchInstances(true)
  }

  async function fetchInstances(showLoading: boolean) {
    const requestedProjectCode = project.value?.projectCode || projectCode.value
    if (!requestedProjectCode) return
    const currentLoadSequence = ++instanceLoadSequence
    instanceRequestPending = true
    if (showLoading) loadingInstances.value = true
    try {
      const { data } = await listRegistryProjectInstances(requestedProjectCode)
      if (
        currentLoadSequence !== instanceLoadSequence
        || requestedProjectCode !== (project.value?.projectCode || projectCode.value)
      ) return
      if (!Array.isArray(data) || data.some(row => row.projectId !== project.value?.id || row.projectCode !== requestedProjectCode)) {
        throw new Error('实例心跳与当前项目不匹配')
      }
      instances.value = data
      instancesObservedAt.value = Date.now()
      instancesLoadError.value = ''
    } catch (error) {
      if (currentLoadSequence === instanceLoadSequence) {
        const message = (error as Error).message
        instancesLoadError.value = message
          ? `无法读取实例心跳：${message}`
          : '无法读取实例心跳，请重新加载。'
      }
    } finally {
      if (currentLoadSequence === instanceLoadSequence) {
        instanceRequestPending = false
        loadingInstances.value = false
      }
    }
  }

  function refreshVisibleInstances() {
    if (
      project.value
      && !loading.value
      && !instanceRequestPending
      && document.visibilityState !== 'hidden'
    ) void fetchInstances(false)
  }

  onMounted(() => {
    instancePollingTimer = setInterval(refreshVisibleInstances, 30_000)
    document.addEventListener('visibilitychange', refreshVisibleInstances)
  })

  onBeforeUnmount(() => {
    clearInterval(instancePollingTimer)
    document.removeEventListener('visibilitychange', refreshVisibleInstances)
    refreshSequence++
    instanceLoadSequence++
    pageCatalogLoadSequence++
  })

  async function loadPageCatalog() {
    const requestedProjectCode = project.value?.projectCode || projectCode.value
    if (!requestedProjectCode) return
    const currentLoadSequence = ++pageCatalogLoadSequence
    try {
      const [pages, actions] = await Promise.all([
        listPageRegistry({ projectCode: requestedProjectCode, limit: 200 }),
        listPageActionCatalog({ projectCode: requestedProjectCode, limit: 500 }),
      ])
      if (
        currentLoadSequence !== pageCatalogLoadSequence
        || requestedProjectCode !== (project.value?.projectCode || projectCode.value)
      ) return
      pageRegistry.value = pages.data
      pageActions.value = actions.data
    } catch (error) {
      if (currentLoadSequence === pageCatalogLoadSequence && isAxiosError(error) && error.response?.status === 403) {
        pageRegistry.value = []
        pageActions.value = []
      }
    }
  }

  function resetProject() {
    refreshSequence++
    loadedProjectCode = ''
    loading.value = false
    loadError.value = ''
    projectMissing.value = false
    clearProjectData()
  }

  function clearProjectData() {
    instanceLoadSequence += 1
    pageCatalogLoadSequence += 1
    project.value = null
    instances.value = []
    instancesObservedAt.value = null
    pageRegistry.value = []
    pageActions.value = []
    projectDetailLoadError.value = ''
    instancesLoadError.value = ''
    loadingInstances.value = false
    instanceRequestPending = false
  }

  async function refresh() {
    const requestedProjectCode = projectCode.value
    if (!requestedProjectCode) return
    const currentRefreshSequence = ++refreshSequence
    if (loadedProjectCode !== requestedProjectCode) {
      loadedProjectCode = requestedProjectCode
      clearProjectData()
    }
    loading.value = true
    projectMissing.value = false
    loadError.value = ''
    try {
      const catalog = await projectStore.fetchProjects()
      if (currentRefreshSequence !== refreshSequence) return
      if (catalog === null) {
        clearProjectData()
        loadError.value = projectStore.errorMessage
          ? `无法读取当前项目：${projectStore.errorMessage}`
          : '无法读取当前项目，请检查服务状态后重新加载。'
        return
      }
      const found = catalog.find(item => item.projectCode === requestedProjectCode)
      if (!found?.id) {
        clearProjectData()
        projectMissing.value = true
        return
      }
      try {
        const { data: detail } = await getScanProjectDetail(found.id)
        if (currentRefreshSequence !== refreshSequence) return
        if (detail?.id !== found.id || (found.projectCode && found.projectCode !== detail.projectCode)) {
          throw new Error('项目详情与目录不匹配')
        }
        project.value = detail
        projectDetailLoadError.value = ''
      } catch (error) {
        if (currentRefreshSequence !== refreshSequence) return
        project.value = found
        const message = (error as Error).message
        projectDetailLoadError.value = message
          ? `项目扩展信息暂不可用：${message}`
          : '项目扩展信息暂不可用，当前展示项目目录中的基础信息。'
      }
      await loadInstances()
    } catch (error) {
      if (currentRefreshSequence !== refreshSequence) return
      clearProjectData()
      const message = (error as Error).message
      loadError.value = message
        ? `无法读取当前项目：${message}`
        : '无法读取当前项目，请检查服务状态后重新加载。'
    } finally {
      if (currentRefreshSequence === refreshSequence) {
        loading.value = false
      }
    }
  }

  return {
    projectCode,
    project,
    instances,
    instancesObservedAt,
    pageRegistry,
    pageActions,
    loading,
    loadingInstances,
    projectMissing,
    loadError,
    projectDetailLoadError,
    instancesLoadError,
    offlineInstanceCount,
    isSdkBackedProject,
    resetProject,
    refresh,
    loadInstances,
    loadPageCatalog,
  }
}
