import { computed, type Ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { ScanProject } from '@/types/scanProject'

export interface UseRegistryProjectDetailNavigationDeps {
  project: Ref<ScanProject | null>
  projectCode?: Ref<string>
}

export function useRegistryProjectDetailNavigation(deps: UseRegistryProjectDetailNavigationDeps) {
  const route = useRoute()
  const router = useRouter()
  const projectCode = deps.projectCode ?? computed(() => String(route.params.projectCode || ''))

  function goCapability(path: string) {
    if (deps.project.value) {
      router.push({ path, query: { projectId: deps.project.value.id } })
    }
  }

  function goWorkflowList() {
    const code = deps.project.value?.projectCode || projectCode.value
    if (!code) return
    router.push({ name: 'WorkflowList', query: { projectCode: code } })
  }

  function goBusinessResources(tool?: 'changes') {
    const code = deps.project.value?.projectCode
    if (!code || code !== projectCode.value) return
    router.push({
      name: 'ProjectBusinessResources',
      params: { projectCode: code },
      query: tool === 'changes' ? { tab: 'capabilities', tool } : undefined,
    })
  }

  function goBizIndexes() {
    const code = deps.project.value?.projectCode
    if (!code || code !== projectCode.value) return
    router.push({ name: 'BizIndexList', query: { projectCode: code } })
  }

  function goSdkAccessWizard() {
    router.push({
      name: 'SdkAccessWizard',
      params: { projectCode: deps.project.value?.projectCode || projectCode.value },
    })
  }

  function goCapabilityRetrofit() {
    router.push({
      name: 'ProjectRetrofitRecords',
      params: { projectCode: deps.project.value?.projectCode || projectCode.value },
    })
  }

  function goProjectMembers() {
    const code = deps.project.value?.projectCode || projectCode.value
    if (!code) return
    router.push({
      path: '/settings/project-members',
      query: { projectCode: code },
    })
  }

  return {
    goCapability,
    goWorkflowList,
    goBusinessResources,
    goBizIndexes,
    goSdkAccessWizard,
    goCapabilityRetrofit,
    goProjectMembers,
  }
}
