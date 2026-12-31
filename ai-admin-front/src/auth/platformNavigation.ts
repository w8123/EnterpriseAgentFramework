import { canDiscoverMarket } from '@/auth/independentResources'
import type { RouteLocationRaw } from 'vue-router'
import {
  bootstrapPlatformSession,
  platformSessionUser,
  type PlatformSessionState,
} from '@/auth/platformSession'
import {
  hasAllPlatformPermissions,
  hasPlatformPermission,
  normalizeRequiredPermissions,
} from '@/auth/platformAccess'

export interface PlatformNavigationTarget {
  fullPath: string
  meta: { public?: unknown; requiredPermissions?: unknown; anyPermissions?: unknown }
}

export const NO_ROLE_LANDING_PATH = '/me'

function isWorkspaceHome(fullPath: string): boolean {
  const path = fullPath.split(/[?#]/)[0]
  return path === '/' || path === '/dashboard'
}

export function platformSessionNavigation(
  target: PlatformNavigationTarget,
  state: PlatformSessionState,
  grantedPermissions: readonly string[] = [],
): true | RouteLocationRaw {
  if (target.meta.public) return true
  if (state === 'AUTHENTICATED') {
    // 没有任何平台权限的账号是业务人员：概览对他们是空的，改为进入「我的工作台」。
    if (grantedPermissions.length === 0 && isWorkspaceHome(target.fullPath)) {
      return { path: NO_ROLE_LANDING_PATH }
    }
    const requiredPermissions = normalizeRequiredPermissions(target.meta.requiredPermissions)
    const anyPermissions = normalizeRequiredPermissions(target.meta.anyPermissions)
    const passesAll = hasAllPlatformPermissions(grantedPermissions, requiredPermissions)
    const passesAny = anyPermissions.length === 0
      || anyPermissions.some(permission => hasPlatformPermission(grantedPermissions, permission))
    if (passesAll && passesAny) return true
    return {
      path: '/access-denied',
      query: { redirect: target.fullPath },
    }
  }

  const redirect = target.fullPath
  if (state === 'UNAVAILABLE') {
    return { path: '/auth-unavailable', query: { redirect } }
  }
  return { path: '/login', query: { redirect } }
}

export async function resolvePlatformNavigation(
  target: PlatformNavigationTarget,
): Promise<true | RouteLocationRaw> {
  if (target.meta.public) return true
  const state = await bootstrapPlatformSession()
  if (state === 'AUTHENTICATED' && target.fullPath.split(/[?#]/)[0] === '/api-market'
    && !canDiscoverMarket(platformSessionUser.value)) {
    return { path: '/access-denied', query: { redirect: target.fullPath } }
  }
  return platformSessionNavigation(
    target,
    state,
    platformSessionUser.value?.permissions ?? [],
  )
}
