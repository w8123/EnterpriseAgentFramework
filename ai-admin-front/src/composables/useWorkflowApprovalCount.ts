import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { countWorkflowApprovals } from '@/api/workflowApprovals'
import { platformSessionUser } from '@/auth/platformSession'

/** 侧边栏「待办与审核」角标：指派给我、还没处理的工作流审批数。 */
const pendingApprovalCount = ref(0)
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
      const { data } = await countWorkflowApprovals()
      if (myEpoch !== epoch) return
      const activeUser = platformSessionUser.value
      const activeUserId = activeUser ? (activeUser.userId ?? activeUser.username ?? null) : null
      if (!activeUser || activeUserId !== currentUserId) return
      pendingApprovalCount.value = Math.max(0, Number(data?.count ?? 0) || 0)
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
  return { count: pendingApprovalCount }
}
