import { computed, onScopeDispose, ref, watch, type Ref } from 'vue'
import { getBusinessResources } from '@/api/projectBusinessResources'
import { listCapabilityChanges } from '@/api/registry'
import { getAgentStatistics, searchWorkflows } from '@/api/workflow'
import {
  hasPlatformResourcePermission,
  PLATFORM_PERMISSION_AGENT_READ,
  PLATFORM_PERMISSION_READ,
  PLATFORM_PERMISSION_WORKFLOW_READ,
} from '@/auth/platformAccess'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import type { ScanProject } from '@/types/scanProject'
import { isCurrentResource, workspaceMatches } from '../resources/resourceModel'

type SummaryProject = Pick<ScanProject, 'id' | 'projectCode'>
const local = { errorFeedback: 'local' } as const

function validCount(value?: number | null) {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 ? value : undefined
}

export function useProjectDetailSummary(
  project: Readonly<Ref<SummaryProject | null | undefined>>,
  refreshTrigger?: Readonly<Ref<number>>,
  // null 表示未挂载代码 Agent 提示，undefined 表示提示尚未取得有效数据。
  noticeAgentCount?: Readonly<Ref<number | undefined | null>>,
) {
  const projectId = computed(() => project.value?.id)
  const projectCode = computed(() => project.value?.projectCode?.trim())
  const permitted = (permission: string) => hasPlatformResourcePermission(
    platformSessionUser.value?.permissionGrants, permission, 'PROJECT', null, projectCode.value,
  )
  const canReadProject = computed(() => !!platformSessionId.value && !!projectCode.value
    && !!projectId.value && Number.isSafeInteger(projectId.value) && projectId.value > 0
    && permitted(PLATFORM_PERMISSION_READ))
  const canReadAgents = computed(() => canReadProject.value && permitted(PLATFORM_PERMISSION_AGENT_READ))
  const canReadWorkflows = computed(() => canReadProject.value && permitted(PLATFORM_PERMISSION_WORKFLOW_READ))
  const reuseAgents = computed(() => canReadAgents.value && canReadWorkflows.value
    && !!noticeAgentCount && noticeAgentCount.value !== null)

  const moduleCount = ref<number>()
  const capabilityCount = ref<number>()
  const pendingChanges = ref<number>()
  const statisticsCount = ref<number>()
  const agentCount = computed(() => reuseAgents.value ? validCount(noticeAgentCount?.value) : statisticsCount.value)
  const workflowCount = ref<number>()
  const loading = ref(false)
  let generation = 0

  async function refresh() {
    const request = ++generation
    const id = projectId.value
    const code = projectCode.value
    moduleCount.value = capabilityCount.value = pendingChanges.value = statisticsCount.value = workflowCount.value = undefined
    loading.value = canReadProject.value
    if (!canReadProject.value || !id || !code) return

    const scope = { projectId: id, projectCode: code }
    const tasks = [
      getBusinessResources(code).then(({ data }) => {
        if (request !== generation || !workspaceMatches(data, code, id)) return
        // 与业务资源管理的“全部模块”一致，跨模块引用不重复计数，页面和动作不计入能力。
        moduleCount.value = data.modules.filter(module => module.status !== 'ARCHIVED').length
        capabilityCount.value = data.resources.filter(row => row.subjectType !== 'PAGE' && isCurrentResource(row)).length
      }),
      listCapabilityChanges(code, { state: 'PENDING', current: 1, size: 0 }).then(({ data }) => {
        if (request !== generation || !Array.isArray(data?.records)) return
        const count = validCount(data.pending)
        if (count === undefined || count !== data.total) return
        if (data.records.some(item => item.projectCode !== code)) return
        pendingChanges.value = count
      }),
    ]
    if (canReadAgents.value && !reuseAgents.value) {
      tasks.push(getAgentStatistics(scope, local).then(({ data }) => {
        if (request === generation) statisticsCount.value = validCount(data?.totalAgents)
      }))
    }
    if (canReadWorkflows.value) {
      tasks.push(searchWorkflows({ ...scope, current: 1, size: 1 }, local).then(({ data }) => {
        if (request !== generation || !Array.isArray(data?.records)) return
        const total = validCount(data.total)
        if (total === undefined || data.records.length !== Math.min(1, total)) return
        if (data.records.some(item => item.projectId !== id || item.projectCode !== code)) return
        workflowCount.value = total
      }))
    }
    // 摘要按项展示，单个请求失败时只隐藏对应数字。
    await Promise.allSettled(tasks)
    if (request === generation) loading.value = false
  }

  watch([
    projectId, projectCode, platformSessionId, () => platformSessionUser.value?.userId,
    canReadProject, canReadAgents, canReadWorkflows, reuseAgents, () => refreshTrigger?.value,
  ], refresh, { immediate: true })
  onScopeDispose(() => { generation++ })

  return { moduleCount, capabilityCount, pendingChanges, agentCount, workflowCount, canReadAgents, canReadWorkflows, loading, refresh }
}
