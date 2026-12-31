import { computed, onScopeDispose, ref, watch, type Ref } from 'vue'
import { getWorkflowWorkingCopy } from '@/api/workflow'
import type { WorkflowWorkingCopyState } from '@/types/workflow'

export interface UseWorkflowStudioExternalSyncDeps {
  workflowId: Readonly<Ref<string>>
  studio: Readonly<Ref<WorkflowWorkingCopyState | null>>
  loading: Readonly<Ref<boolean>>
  saving: Readonly<Ref<boolean>>
  enabled?: Readonly<Ref<boolean>>
  minCheckIntervalMs?: number
}

export function workingCopyRevision(state: WorkflowWorkingCopyState | null | undefined): string {
  return state?.revision?.trim() || ''
}

/**
 * Detects out-of-band working-copy updates (for example, edits made by an external
 * AI agent via Platform MCP) when the user returns to the Studio tab, without ever
 * silently overwriting local edits.
 */
export function useWorkflowStudioExternalSync(deps: UseWorkflowStudioExternalSyncDeps) {
  const externalRevision = ref<string | null>(null)
  const dismissedRevision = ref<string | null>(null)
  const checkingExternalSync = ref(false)
  let checkSequence = 0
  let lastCheckedAt = 0
  const minIntervalMs = deps.minCheckIntervalMs ?? 2000

  const hasExternalUpdate = computed(() =>
    Boolean(externalRevision.value && externalRevision.value !== dismissedRevision.value),
  )

  function resetExternalSync() {
    checkSequence += 1
    externalRevision.value = null
    dismissedRevision.value = null
    checkingExternalSync.value = false
    lastCheckedAt = 0
  }

  function dismissExternalUpdate() {
    if (externalRevision.value) {
      dismissedRevision.value = externalRevision.value
    }
  }

  async function checkExternalRevision(options: { force?: boolean } = {}): Promise<boolean> {
    if (deps.enabled && !deps.enabled.value) return false
    const requestedWorkflowId = deps.workflowId.value
    const currentStudio = deps.studio.value
    const loadedRevision = workingCopyRevision(currentStudio)
    if (!requestedWorkflowId || currentStudio?.workflowId !== requestedWorkflowId || !loadedRevision) return false
    if (deps.loading.value || deps.saving.value || checkingExternalSync.value) return false
    const now = Date.now()
    if (!options.force && lastCheckedAt > 0 && now - lastCheckedAt < minIntervalMs) return false
    lastCheckedAt = now
    const sequence = ++checkSequence
    checkingExternalSync.value = true
    try {
      const { data } = await getWorkflowWorkingCopy(requestedWorkflowId, { errorFeedback: 'local' })
      if (
        sequence !== checkSequence
        || deps.workflowId.value !== requestedWorkflowId
        || data?.workflowId !== requestedWorkflowId
        || deps.studio.value?.workflowId !== requestedWorkflowId
        || workingCopyRevision(deps.studio.value) !== loadedRevision
      ) {
        return false
      }
      const remoteRevision = workingCopyRevision(data)
      if (remoteRevision && remoteRevision !== loadedRevision) {
        externalRevision.value = remoteRevision
        return dismissedRevision.value !== remoteRevision
      }
      externalRevision.value = null
      dismissedRevision.value = null
      return false
    } catch {
      return false
    } finally {
      if (sequence === checkSequence) {
        checkingExternalSync.value = false
      }
    }
  }

  watch(
    () => `${deps.workflowId.value}\u0000${workingCopyRevision(deps.studio.value)}`,
    () => {
      resetExternalSync()
    },
  )

  function handleWindowFocus() {
    void checkExternalRevision()
  }

  function handleVisibilityChange() {
    if (typeof document !== 'undefined' && document.visibilityState === 'visible') {
      void checkExternalRevision()
    }
  }

  function startExternalSyncListeners() {
    if (typeof window === 'undefined' || typeof document === 'undefined') {
      return () => undefined
    }
    window.addEventListener('focus', handleWindowFocus)
    document.addEventListener('visibilitychange', handleVisibilityChange)
    return () => {
      window.removeEventListener('focus', handleWindowFocus)
      document.removeEventListener('visibilitychange', handleVisibilityChange)
    }
  }

  onScopeDispose(() => {
    checkSequence += 1
  })

  return {
    externalRevision,
    hasExternalUpdate,
    checkingExternalSync,
    checkExternalRevision,
    dismissExternalUpdate,
    resetExternalSync,
    startExternalSyncListeners,
  }
}
