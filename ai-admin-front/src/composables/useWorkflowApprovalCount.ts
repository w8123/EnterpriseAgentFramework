import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { countWorkflowApprovals } from '@/api/workflowApprovals'
import { countPlatformAiApprovals } from '@/api/platformAiApprovals'
import { platformSessionUser } from '@/auth/platformSession'

/** 工作流标签只统计指派给本人的审批，侧边栏还包括本人 AI 连接发起的待审核操作。 */
const pendingApprovalCount = ref(0)
const personalAiCount = ref(0)
const sidebarCount = computed(() => pendingApprovalCount.value + personalAiCount.value)
let timer: ReturnType<typeof setInterval> | null = null
let users = 0
let inflight: Promise<void> | null = null
let inflightUserId: number | string | null = null
let epoch = 0

const POLL_MS = 60_000

export function clearWorkflowApprovalCount(): void {
  epoch += 1
  inflight = null
  inflightUserId = null
  pendingApprovalCount.value = 0
  personalAiCount.value = 0
}

export async function refreshWorkflowApprovalCount(): Promise<void> {
  const currentUser = platformSessionUser.value
  if (!currentUser) {
    clearWorkflowApprovalCount()
    return
  }
  const currentUserId = currentUser.userId ?? currentUser.username ?? null
  if (inflight && inflightUserId === currentUserId) return inflight
  if (inflight && inflightUserId !== currentUserId) {
    epoch += 1
    inflight = null
    inflightUserId = null
  }
  const myEpoch = ++epoch
  inflightUserId = currentUserId
  let task: Promise<void> | null = null
  task = (async () => {
    try {
      const [workflow, mine] = await Promise.allSettled([
        countWorkflowApprovals(),
        currentUser.permissions?.length ? countPlatformAiApprovals() : Promise.resolve({ data: { count: 0 } }),
      ])
      if (myEpoch !== epoch) return
      const activeUser = platformSessionUser.value
      const activeUserId = activeUser ? (activeUser.userId ?? activeUser.username ?? null) : null
      if (!activeUser || activeUserId !== currentUserId) return
      if (workflow.status === 'fulfilled') pendingApprovalCount.value = Math.max(0, Number(workflow.value.data?.count ?? 0) || 0)
      if (mine.status === 'fulfilled') personalAiCount.value = Math.max(0, Number(mine.value.data?.count ?? 0) || 0)
    } catch {
      // 角标只是提示；接口暂时不可用时保持上一次的数字。
    } finally {
      if (inflight === task) {
        inflight = null
        inflightUserId = null
      }
    }
  })()
  inflight = task
  return task
}

export function useWorkflowApprovalCount() {
  onMounted(() => {
    users += 1
    if (users === 1) {
      void refreshWorkflowApprovalCount()
      timer = setInterval(() => {
        if (typeof document === 'undefined' || document.visibilityState !== 'hidden') {
          void refreshWorkflowApprovalCount()
        }
      }, POLL_MS)
    }
  })
  onBeforeUnmount(() => {
    users = Math.max(0, users - 1)
    if (users === 0 && timer) {
      clearInterval(timer)
      timer = null
    }
  })
  watch(() => platformSessionUser.value?.userId, (next, prev) => {
    if (next !== prev) {
      clearWorkflowApprovalCount()
    }
    void refreshWorkflowApprovalCount()
  })
  return { count: pendingApprovalCount, sidebarCount }
}
