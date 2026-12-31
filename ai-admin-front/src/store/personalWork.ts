import { computed, ref, shallowRef, watch } from 'vue'
import { defineStore } from 'pinia'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { getWorkSummary, readWork, type BriefPeriod, type PersonalWorkItem, type WorkSnapshot } from '@/api/personalWork'

export const usePersonalWork = defineStore('personalWork', () => {
  const summary = shallowRef<WorkSnapshot>()
  const systems = ref<{code: string; name: string}[]>([])
  const version = ref(0)
  const failed = ref(false)
  const loading = ref(false)
  const active = ref('')
  const searching = ref(false)
  const brief = ref<{period:BriefPeriod; focused:boolean}>()
  const settings = ref(false)
  function showBrief(period:BriefPeriod = 'today', focused = false) {
    settings.value = false
    brief.value = { period, focused }
  }
  function closePanels() {
    brief.value = undefined
    settings.value = searching.value = false
    active.value = ''
  }
  const actor = computed(() => platformSessionId.value && platformSessionUser.value?.userId
    ? `${platformSessionId.value}/${platformSessionUser.value.userId}` : '')
  let controller: AbortController | undefined
  let channel: BroadcastChannel | undefined
  let started = false
  const warning = computed(() => failed.value ? '工作暂时无法加载，请重试。'
    : summary.value?.unavailable.length ? '部分来源暂不可用，当前只显示已核对的工作。' : '')

  async function refresh(force = false, noticesOnly = false) {
    if (!actor.value || (loading.value && !force)) return
    controller?.abort()
    controller = new AbortController()
    const signal = controller.signal
    loading.value = true
    try {
      const { data } = await getWorkSummary(signal)
      if (signal.aborted) return
      // Frequent alert checks should not reset pagination on the full work list.
      const changed = !noticesOnly || !summary.value || JSON.stringify(summary.value) !== JSON.stringify(data)
      summary.value = data
      failed.value = false
      if (changed) version.value++
    } catch {
      if (signal.aborted) return
      summary.value = undefined
      failed.value = true
      version.value++
    } finally {
      if (!signal.aborted) loading.value = false
    }
  }
  function invalidate() {
    channel?.postMessage('refresh')
    return refresh(true)
  }
  async function markRead(items: PersonalWorkItem[], unreadVersion?: string) {
    const reports = items.filter(i => i.report && !i.read)
    if (!reports.length && !unreadVersion) return
    const before = actor.value
    if (unreadVersion) await readWork([], unreadVersion)
    else await readWork(reports)
    if (actor.value === before) await invalidate()
  }
  function reset() {
    controller?.abort()
    summary.value = undefined
    systems.value = []
    closePanels()
    loading.value = failed.value = false
    version.value++
  }
  watch(actor, () => {
    reset()
    if (started) void refresh()
  }, { flush: 'sync' })
  function start() {
    started = true
    const resume = () => { if (!document.hidden) void refresh() }
    const shortcut = (event: KeyboardEvent) => {
      if (event.defaultPrevented || event.isComposing || !(event.ctrlKey || event.metaKey)
          || event.key.toLowerCase() !== 'k' || event.shiftKey || event.altKey || active.value || brief.value || settings.value) return
      const overlays = document.querySelectorAll<HTMLElement>(
        'dialog[open], [aria-modal="true"], [role="dialog"], [role="alertdialog"]',
      )
      if (Array.from(overlays).some(panel => {
        for (let el: HTMLElement | null = panel; el; el = el.parentElement) {
          if (el.hidden || el.getAttribute('aria-hidden') === 'true' || el.inert) return false
          const style = getComputedStyle(el)
          if (style.display === 'none' || style.visibility === 'hidden') return false
        }
        return true
      })) return
      event.preventDefault()
      searching.value = true
    }
    if (typeof BroadcastChannel !== 'undefined') {
      channel = new BroadcastChannel('reachai-personal-work')
      channel.onmessage = () => { void refresh(true) }
    }
    let tick = 0
    const interval = window.setInterval(() => {
      if (++tick % 3 === 0) resume()
      else if (!document.hidden && summary.value?.signals?.watchExceptions) void refresh(false, true)
    }, 20000)
    window.addEventListener('keydown', shortcut)
    window.addEventListener('focus', resume)
    document.addEventListener('visibilitychange', resume)
    void refresh()
    return () => {
      started = false
      channel?.close()
      channel = undefined
      window.clearInterval(interval)
      window.removeEventListener('focus', resume)
      window.removeEventListener('keydown', shortcut)
      document.removeEventListener('visibilitychange', resume)
      reset()
    }
  }
  function open(item: PersonalWorkItem) {
    closePanels()
    active.value = item.id
  }
  function systemName(code?: string | null) {
    return systems.value.find(system => system.code === code)?.name || code || 'ReachAI'
  }
  return { actor, summary, systems, systemName, version, loading, failed, warning, active, searching,
    start, refresh, invalidate, markRead, open, brief, settings, showBrief, closePanels }
})
