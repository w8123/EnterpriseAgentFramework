import { onBeforeUnmount, onMounted, ref } from 'vue'
import type { A2aCredential } from '@/types/a2aHub'

export function credentialBlocker(credential: A2aCredential, now = Date.now()): string {
  if (credential.status !== 'ACTIVE') return credential.status === 'REVOKED' ? '已吊销' : '不可用'
  const start = credential.notBefore == null ? -Infinity : Date.parse(credential.notBefore)
  const end = credential.expiresAt == null ? Infinity : Date.parse(credential.expiresAt)
  if (!(start < end)) return '有效期异常'
  if (now < start) return '未生效'
  return now >= end ? '已过期' : ''
}

export function useCredentialClock() {
  const now = ref(Date.now())
  let timer: ReturnType<typeof setInterval>
  onMounted(() => { timer = setInterval(() => { now.value = Date.now() }, 1000) })
  onBeforeUnmount(() => clearInterval(timer))
  return now
}
