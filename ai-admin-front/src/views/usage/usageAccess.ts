import { hasPlatformResourcePermission } from '@/auth/platformAccess'
import { platformSessionUser } from '@/auth/platformSession'

export function canUseProjectPermission(permission: string, projectCode?: string | null): boolean {
  const user = platformSessionUser.value
  if (!user) return false
  return (
    !!user.permissions?.includes('*') ||
    hasPlatformResourcePermission(user.permissionGrants, permission, 'PROJECT', null, projectCode)
  )
}
