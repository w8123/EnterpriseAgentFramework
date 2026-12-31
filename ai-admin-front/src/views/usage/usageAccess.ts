import { hasPlatformResourcePermission } from '@/auth/platformAccess'
import { platformSessionUser } from '@/auth/platformSession'

export function canUseProjectPermission(permission: string, projectCode?: string | null): boolean {
  return hasPlatformResourcePermission(platformSessionUser.value?.permissionGrants, permission, 'PROJECT', null, projectCode)
}
