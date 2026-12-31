import { computed, inject, provide, type ComputedRef, type InjectionKey, type Ref } from 'vue'
import {
  PLATFORM_PERMISSION_ADMIN,
  PLATFORM_PERMISSION_AGENT_EVALUATE,
  AI_USAGE_PERMISSIONS,
  hasPlatformPermission,
} from '@/auth/platformAccess'

export const MOBILE_SHELL_INJECTION_KEY: InjectionKey<ComputedRef<boolean> | Ref<boolean>> =
  Symbol('reachai.mobileShell')

export function provideMobileShell(isMobileShell: ComputedRef<boolean> | Ref<boolean>): void {
  provide(MOBILE_SHELL_INJECTION_KEY, isMobileShell)
}

export function useMobileShell(): ComputedRef<boolean> {
  const injected = inject(MOBILE_SHELL_INJECTION_KEY, null)
  return computed(() => Boolean(injected?.value))
}

export type ImClientKind = 'wecom' | 'feishu'

export interface MobileNavItem {
  key: 'chat' | 'approvals' | 'usage' | 'overview' | 'memories'
  path: string
  label: string
}

const MOBILE_OS_RE = /\b(?:Android|iPhone|iPad|iPod|HarmonyOS|OpenHarmony|Mobile)\b/i
const DESKTOP_OS_RE = /\b(?:Windows NT|Macintosh|X11;\s*Linux\s+x86_64)\b/i

export function detectImClient(userAgent?: string): ImClientKind | null {
  const ua = userAgent ?? (typeof navigator !== 'undefined' ? navigator.userAgent : '')
  if (!ua) return null
  if (/\bwxwork\b/i.test(ua)) return 'wecom'
  if (/\b(?:feishu|lark)\b/i.test(ua)) return 'feishu'
  return null
}

export function imClientLabel(client: ImClientKind | string | null | undefined): string {
  if (client === 'wecom') return '企业微信'
  if (client === 'feishu') return '飞书'
  return ''
}

export function isMobileUserAgent(userAgent?: string): boolean {
  const ua = userAgent ?? (typeof navigator !== 'undefined' ? navigator.userAgent : '')
  if (!ua) return false
  if (MOBILE_OS_RE.test(ua)) return true
  const im = detectImClient(ua)
  return im !== null && !DESKTOP_OS_RE.test(ua)
}

export function isMobileShellForced(search?: string): boolean {
  const raw = search ?? (typeof window !== 'undefined' ? window.location.search : '')
  if (!raw) return false
  return new URLSearchParams(raw).get('mobile') === '1'
}

export function isManagerOrAdminOnMobile(
  roles: readonly string[] = [],
  permissions: readonly string[] = [],
): boolean {
  if (roles.includes('PLATFORM_ADMIN') || roles.includes('MANAGER') || roles.includes('OPERATOR')) {
    return true
  }
  return (
    permissions.includes('*') ||
    permissions.includes(PLATFORM_PERMISSION_ADMIN) ||
    canReadUsage(permissions) ||
    permissions.includes(PLATFORM_PERMISSION_AGENT_EVALUATE)
  )
}

function canReadUsage(permissions: readonly string[]) {
  return AI_USAGE_PERMISSIONS.some(code => hasPlatformPermission(permissions, code))
}

export function resolveMobileNavItems(
  roles: readonly string[] = [],
  permissions: readonly string[] = [],
): MobileNavItem[] {
  if (isManagerOrAdminOnMobile(roles, permissions)) {
    return [
      { key: 'chat', path: '/me', label: '工作台' },
      { key: 'approvals', path: '/me/work', label: '消息与待办' },
      ...(canReadUsage(permissions) ? [{ key: 'usage' as const, path: '/usage', label: '用量' }] : []),
      { key: 'overview', path: '/dashboard', label: '概览' },
      { key: 'memories', path: '/me/memories', label: '记忆' },
    ]
  }
  return [
    { key: 'chat', path: '/me', label: '工作台' },
    { key: 'approvals', path: '/me/work', label: '消息与待办' },
    { key: 'memories', path: '/me/memories', label: '我的记忆' },
  ]
}
