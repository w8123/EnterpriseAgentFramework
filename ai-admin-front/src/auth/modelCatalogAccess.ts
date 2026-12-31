import { platformSessionUser } from '@/auth/platformSession'
import { hasPlatformPermission, PLATFORM_PERMISSION_MODEL_READ } from '@/auth/platformAccess'

/**
 * 只读角色（如管理人员、开发人员）查看 Agent、Workflow、知识库时，跳过它们没有权限的
 * 下拉数据请求（模型、业务方法、凭证），界面回落为显示 id，而不是报 403。
 */
export function sessionAllows(permission: string): boolean {
  return hasPlatformPermission(platformSessionUser.value?.permissions, permission)
}

export function canLoadModelCatalog(): boolean {
  return sessionAllows(PLATFORM_PERMISSION_MODEL_READ)
}
