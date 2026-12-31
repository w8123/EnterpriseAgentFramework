import { onBeforeUnmount, watch } from 'vue'
import { ElNotification } from 'element-plus'
import { platformSessionUser } from '@/auth/platformSession'
import type { WorkSignals } from '@/api/personalWork'
import type { usePersonalWork } from '@/store/personalWork'

interface Receipt { day?: string; revisions: string[] }
export type Alert = { kind:'daily'; count:number } | { kind:'urgent'|'normal'; id:string; count:number }

export function nextAlert(signals:WorkSignals, receipt:Receipt, since:number, now:number):Alert | undefined {
  const unseen = signals.latest.filter(n => !receipt.revisions.includes(n.key)
    && n.time >= (n.urgent ? now - 86400000 : since))
  const urgent = unseen.some(n => n.urgent)
  if (!urgent && signals.dailyCount && receipt.day !== signals.day) {
    receipt.day = signals.day
    return { kind:'daily', count:signals.dailyCount }
  }
  const group = unseen.filter(n => n.urgent === urgent)
  if (!group.length) return
  receipt.revisions = [...group.map(n => n.key), ...receipt.revisions].slice(0, 96)
  return { kind:urgent ? 'urgent' : 'normal', id:group[0].id, count:group.length }
}

// Store only opaque revision hashes and the date. This receipt never acknowledges work on the server.
export function useWorkNotifications(work:ReturnType<typeof usePersonalWork>) {
  let since = Date.now()
  let local:Receipt = { revisions:[] }
  let toast:ReturnType<typeof ElNotification> | undefined
  function close() { toast?.close(); toast = undefined }
  onBeforeUnmount(close)
  watch(() => work.actor, () => {
    close()
    since = Date.now()
    local = { revisions:[] }
  }, { flush:'sync' })
  watch(() => work.summary?.signals, (signals, _, cleanup) => {
    if (!signals || !work.actor || document.hidden) { close(); return }
    const key = 'reachai:work:alerts:' + platformSessionUser.value?.userId
    const actor = work.actor
    let obsolete = false
    cleanup(() => { obsolete = true })
    const deliver = () => {
      if (obsolete || actor !== work.actor || document.hidden) return
      if (!signals.count && !signals.dailyCount) { close(); return }
      try {
        const saved = JSON.parse(localStorage.getItem(key) || 'null')
        if (Array.isArray(saved?.revisions)) local = saved
      } catch { /* private browsing uses an in-memory fallback */ }
      const alert = nextAlert(signals, local, since, Date.now())
      if (!alert) return
      try { localStorage.setItem(key, JSON.stringify(local)) } catch { /* keep local receipt */ }
      close()
      const daily = alert.kind === 'daily'
      const urgent = alert.kind === 'urgent'
      toast = ElNotification({
        type:urgent ? 'warning' : 'info',
        title:daily ? '昨日汇总' : urgent ? '工作出现异常' : '收到 AI 汇报',
        message:daily ? `昨日有 ${alert.count} 份未读汇报，点击查看简报。`
          : alert.count > 1 ? `有 ${alert.count} 项新进展，点击查看简报。` : '点击查看最新进展。',
        duration:urgent ? 10000 : 7000, position:'bottom-right',
        onClick() {
          close()
          if (actor !== work.actor) return
          work.closePanels()
          if (alert.kind === 'daily') work.showBrief('yesterday', true)
          else if (alert.count > 1) work.showBrief('today', true)
          else work.active = alert.id
        },
      })
    }
    if (navigator.locks) void navigator.locks.request(key, deliver).catch(() => deliver())
    else deliver()
  })
}
