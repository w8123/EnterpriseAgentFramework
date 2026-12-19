import { ref, shallowRef, watch } from 'vue'

export interface UsageScope {
  days: number
  projectCode?: string
  refreshVersion?: number
  enabled?: boolean
  requestKey?: string
  viewer?: string
  view?: string
  asOf?: number
}

export function usageError(error: unknown): string {
  const failure = error as { response?: { data?: { message?: string; detail?: string } }; message?: string }
  return (
    failure?.response?.data?.message || failure?.response?.data?.detail || failure?.message || '请检查网络后重试'
  )
}

/** 只接受当前统计范围的读请求。切换范围立即清空旧数据，同一范围刷新时保留内容。 */
export function useUsageReport<T>(
  scope: UsageScope,
  request: (params: { days: number; projectCode?: string }, signal: AbortSignal) => Promise<{ data: T }>,
) {
  const report = shallowRef<T | null>(null)
  const loading = ref(false)
  const loadError = ref('')
  const retry = ref(0)

  watch(
    () => ({
      days: scope.days,
      projectCode: scope.projectCode,
      enabled: scope.enabled !== false,
      refresh: scope.refreshVersion,
      retry: retry.value,
      requestKey: scope.requestKey,
      viewer: scope.viewer,
      view: scope.view,
    }),
    async ({ days, projectCode, enabled, viewer, view }, previous, onCleanup) => {
      if (!enabled || days !== previous?.days || projectCode !== previous?.projectCode ||
          viewer !== previous?.viewer || view !== previous?.view) {
        report.value = null
      }
      loadError.value = ''
      loading.value = enabled
      if (!loading.value) return
      const controller = new AbortController()
      onCleanup(() => controller.abort())
      const { signal } = controller
      try {
        const { data } = await request({ days, projectCode: projectCode || undefined }, signal)
        if (!signal.aborted) report.value = data
      } catch (error) {
        if (signal.aborted) return
        report.value = null
        loadError.value = usageError(error)
      } finally {
        if (!signal.aborted) loading.value = false
      }
    },
    { immediate: true },
  )
  return {
    report,
    loading,
    loadError,
    load: () => {
      retry.value++
    },
  }
}
