type TagType = 'success' | 'info' | 'warning' | 'danger'

/** 平台通用启用/停用类状态（展示文案；value 仍为后端枚举） */
const COMMON_STATUS_LABELS: Record<string, string> = {
  ACTIVE: '已启用',
  INACTIVE: '未启用',
  DISABLED: '已停用',
  DELETED: '已删除',
}

/** 认证源类型（编码保留英文，附带中文说明） */
const AUTH_PROVIDER_TYPE_LABELS: Record<string, string> = {
  LOCAL: '本地登录',
  HEADER: '网关请求头',
  OIDC: 'OIDC 单点登录',
  SAML: 'SAML 单点登录',
}

/** 平台内置角色（按 role_code；与种子数据一致） */
const PLATFORM_ROLE_LABELS: Record<string, string> = {
  PLATFORM_ADMIN: '平台管理员',
  DEVELOPER: '开发人员',
  MANAGER: '管理人员',
}

export function formatCommonStatusLabel(status?: string | null): string {
  if (status == null || status === '') return '-'
  return COMMON_STATUS_LABELS[status] ?? status
}

export function commonStatusTagType(status?: string | null): TagType {
  if (status === 'ACTIVE') return 'success'
  if (status === 'DISABLED') return 'warning'
  if (status === 'DELETED') return 'danger'
  if (status === 'INACTIVE') return 'info'
  return 'info'
}

export const BUSINESS_USER_STATUS_SELECT_OPTIONS = [
  { value: 'ACTIVE', label: '已启用' },
  { value: 'DISABLED', label: '已停用' },
  { value: 'DELETED', label: '已删除' },
] as const

export function formatAuthProviderTypeLabel(type?: string | null): string {
  if (type == null || type === '') return '-'
  return AUTH_PROVIDER_TYPE_LABELS[type] ?? type
}

/** 平台角色展示名（内置编码优先中文） */
export function formatPlatformRoleLabel(roleCode?: string | null, roleName?: string | null): string {
  if (roleCode && PLATFORM_ROLE_LABELS[roleCode]) {
    return PLATFORM_ROLE_LABELS[roleCode]
  }
  return roleName?.trim() || roleCode || '-'
}
