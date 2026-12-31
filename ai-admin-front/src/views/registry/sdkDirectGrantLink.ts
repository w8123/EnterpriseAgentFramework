import { hasPlatformResourcePermission, PLATFORM_PERMISSION_READ, PLATFORM_PERMISSION_WRITE } from '@/auth/platformAccess'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import type { ScanProject } from '@/types/scanProject'
import { isSdkBackedProjectKind } from './registryProjectDetailViewModel'

/** Use a project resolved from the authorized catalog. The workbench resolves its ID again on arrival. */
export function sdkDirectGrantLink(project?: ScanProject) {
  const code = project?.projectCode
  if (!platformSessionId.value || !project || !code || !Number.isSafeInteger(project.id) || project.id <= 0
    || !isSdkBackedProjectKind(project.projectKind || '')) return null
  const allowed = (permission: string) => hasPlatformResourcePermission(
    platformSessionUser.value?.permissionGrants, permission, 'PROJECT', null, code,
  )
  if (!allowed(PLATFORM_PERMISSION_READ)) return null
  const canWrite = allowed(PLATFORM_PERMISSION_WRITE)
  return {
    canWrite,
    label: canWrite ? '配置 SDK 资源授权' : '查看 SDK 资源授权',
    to: { name: 'SdkAccessWizard', params: { projectCode: code }, query: { sdkResourceGrants: 'direct' } },
  }
}
