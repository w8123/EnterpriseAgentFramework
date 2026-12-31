import { computed } from 'vue'
import { useRoute } from 'vue-router'
import {
  hasPlatformGlobalPermissionGrant, hasPlatformResourcePermission, platformProjectPermissionScopes,
  PLATFORM_PERMISSION_KNOWLEDGE_READ, PLATFORM_PERMISSION_KNOWLEDGE_WRITE,
} from '@/auth/platformAccess'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import type { BizIndex } from '@/types/bizIndex'

const grants = () => platformSessionUser.value?.permissionGrants

export function indexAccess(code: string | null | undefined, write = false) {
  const permission = write ? PLATFORM_PERMISSION_KNOWLEDGE_WRITE : PLATFORM_PERMISSION_KNOWLEDGE_READ
  return code
    ? hasPlatformResourcePermission(grants(), permission, 'PROJECT', null, code)
    : hasPlatformGlobalPermissionGrant(grants(), permission)
}

export function indexProjects(write = false) {
  return platformProjectPermissionScopes(grants(), write ? PLATFORM_PERMISSION_KNOWLEDGE_WRITE : PLATFORM_PERMISSION_KNOWLEDGE_READ)
}

export function useIndexScope() {
  const route = useRoute()
  const project = computed(() => typeof route.query.projectCode === 'string' ? route.query.projectCode.trim() : '')
  const tenant = computed(() => typeof route.query.tenantId === 'string' ? route.query.tenantId.trim() : '')
  const scope = computed(() => JSON.stringify([platformSessionId.value, grants(), project.value, tenant.value, route.params.code]))
  const valid = computed(() => [route.query.projectCode, route.query.tenantId].every(item =>
    item === undefined || (typeof item === 'string' && Boolean(item.trim()))))
  const canRead = computed(() => valid.value && (indexAccess(project.value) || (!project.value && indexProjects().length > 0)))
  function inScope(row: BizIndex) {
    return canRead.value && indexAccess(row.projectCode)
      && (!project.value || project.value === row.projectCode)
      && (!tenant.value || tenant.value === row.tenantId)
  }
  return { project, tenant, scope, canRead, inScope }
}

export function errorText(error: unknown): string {
  const e = error as { response?: { status?: number; data?: { message?: string } }; message?: string }
  if (e?.response?.status === 403) return '当前账号没有操作权限，请核对项目授权后刷新。'
  return e?.response?.data?.message || e?.message || '服务未返回结果，请稍后重试。'
}
