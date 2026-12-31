import { computed, onBeforeUnmount, onMounted, ref, watch, type Ref } from 'vue'
import { ElMessage } from 'element-plus'
import { getProjectOnboardingCheckpoint, type ProjectOnboardingCheckpointView } from '@/api/projectOnboardingCheckpoint'

type SnapshotAction = 'review' | 'checks' | 'recheck'
type CheckpointRead = 'workbench' | 'poll' | 'refresh' | SnapshotAction

export function useOnboardingCheckpoint(
  props: { projectCode: string; active: boolean; canWrite: boolean; workBatch?: string },
  checkpoint: Ref<ProjectOnboardingCheckpointView | null>,
  options: {
    paused: () => boolean
    syncDrafts: (view: ProjectOnboardingCheckpointView) => void
    onSnapshot: (action: SnapshotAction, view: ProjectOnboardingCheckpointView) => void
  },
) {
  const pendingRead = ref<CheckpointRead>()
  const loading = computed(() => Boolean(pendingRead.value && pendingRead.value !== 'poll'))
  const refreshFailed = ref(false)
  let sequence = 0
  function invalidateRead() {
    sequence++
    pendingRead.value = undefined
  }

  async function loadCheckpoint(mode: CheckpointRead) {
    const project = props.projectCode?.trim()
    if (!project || !props.active || loading.value) return
    const prior = checkpoint.value
    const requiresSnapshot = mode === 'review' || mode === 'checks' || mode === 'recheck'
    if (requiresSnapshot && (!prior || (props.workBatch && props.workBatch !== prior.batchId))) return
    const request = ++sequence
    const current = () => request === sequence && props.projectCode?.trim() === project && props.active
    pendingRead.value = mode
    try {
      const conditional = mode === 'poll' && prior?.hasCheckpoint && prior.stage !== 'NOT_STARTED'
      const data = !requiresSnapshot
        ? await getProjectOnboardingCheckpoint(project, {
          view: 'workbench', ...(conditional ? { knownRevision: prior.revision } : {}),
        })
        : await getProjectOnboardingCheckpoint(project)
      // A write can finish before an earlier read. Never replace its result with that response.
      if (!current() || checkpoint.value !== prior) return
      if ('unchanged' in data) {
        if (!conditional || !prior || prior.revision !== data.revision) throw new Error('无法核对批次进度')
        refreshFailed.value = false
        if (prior.disconnected !== data.disconnected || prior.lastHeartbeatAt !== data.lastHeartbeatAt) {
          checkpoint.value = { ...prior, disconnected: data.disconnected, lastHeartbeatAt: data.lastHeartbeatAt }
        }
        return
      }
      if (data.project.projectCode !== project || (prior && (prior.project.projectId !== data.project.projectId ||
          data.revision < prior.revision)) || (requiresSnapshot && data.reportSummary)) {
        throw new Error('接入进度与当前项目或版本不符')
      }
      refreshFailed.value = false
      checkpoint.value = data
      options.syncDrafts(data)
      if (!requiresSnapshot || !prior) return
      if (data.revision !== prior.revision || data.batchId !== prior.batchId || data.stage !== prior.stage) {
        ElMessage.warning('接入进度已变化，请核对最新报告后再操作。')
        return
      }
      options.onSnapshot(mode, checkpoint.value)
    } catch {
      if (current() && checkpoint.value === prior) refreshFailed.value = true
    } finally {
      if (request === sequence) pendingRead.value = undefined
    }
  }

  const liveProgress = computed(() => checkpoint.value?.stage !== 'READY_TO_OPEN' && checkpoint.value?.stage !== 'OPENED')
  let timer: ReturnType<typeof setInterval> | undefined
  function pollProgress() {
    if (!liveProgress.value || document.hidden || pendingRead.value || options.paused()) return
    void loadCheckpoint('poll')
  }
  function setupPolling() {
    clearInterval(timer)
    timer = undefined
    if (!props.active || !props.projectCode || !liveProgress.value || document.hidden) return
    timer = setInterval(pollProgress, 5000)
  }
  function resumeProgress() {
    setupPolling()
    if (timer) pollProgress()
  }
  function readScope() {
    invalidateRead()
    if (props.active && !document.hidden) void loadCheckpoint('workbench')
    setupPolling()
  }
  watch([() => props.canWrite, () => props.workBatch], () => {
    if (pendingRead.value === 'review' || pendingRead.value === 'checks') invalidateRead()
  }, { flush: 'sync' })
  watch(liveProgress, setupPolling)
  watch([() => props.projectCode, () => props.active], readScope)
  onMounted(() => {
    readScope()
    document.addEventListener('visibilitychange', resumeProgress)
    window.addEventListener('focus', resumeProgress)
  })
  onBeforeUnmount(() => {
    invalidateRead()
    clearInterval(timer)
    document.removeEventListener('visibilitychange', resumeProgress)
    window.removeEventListener('focus', resumeProgress)
  })
  return { pendingRead, loading, refreshFailed, loadCheckpoint }
}
