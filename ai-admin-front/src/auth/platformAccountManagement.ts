import type { PlatformAuthAuditEventView, PlatformPermissionView } from '@/api/platformAuth'

export interface PlatformPermissionGroup {
  resourceType: string
  permissions: PlatformPermissionView[]
}

export function passwordPolicyIssues(password: string): string[] {
  const issues: string[] = []
  if (password.length < 12 || password.length > 128) issues.push('长度为 12–128 个字符')
  const classes = [/[a-z]/.test(password), /[A-Z]/.test(password), /\d/.test(password), /[^A-Za-z0-9]/.test(password)]
    .filter(Boolean).length
  if (classes < 3) issues.push('至少包含大写、小写、数字、符号中的三类')
  return issues
}

export function groupPlatformPermissions(
  permissions: readonly PlatformPermissionView[],
): PlatformPermissionGroup[] {
  const groups = new Map<string, PlatformPermissionView[]>()
  for (const permission of permissions) {
    const key = permission.resourceType?.trim() || 'OTHER'
    const bucket = groups.get(key) ?? []
    bucket.push(permission)
    groups.set(key, bucket)
  }
  return [...groups.entries()]
    .sort(([left], [right]) => left.localeCompare(right))
    .map(([resourceType, items]) => ({
      resourceType,
      permissions: [...items].sort((left, right) => (
        left.permissionCode.localeCompare(right.permissionCode)
      )),
    }))
}

const AUDIT_LABELS: Record<string, string> = {
  PERSONNEL_SIGN_IN_ENABLED: '开通人员登录',
  PERSONNEL_IDENTITY_LINKED: '关联业务身份',
  PERSONNEL_IAM_SYNC: 'IAM 同步',
  PERSONNEL_EXCEL_SYNC: 'Excel 导入',
  PERSONNEL_UNIT_SAVED: '维护组织、岗位或团队',
  PERSONNEL_UNIT_REMOVED: '移除组织、岗位或团队',
  PERSONNEL_ASSIGNED: '调整人员任职与团队',
  PROJECT_MEMBERS_ADD: '授予项目角色',
  PROJECT_MEMBERS_REMOVE: '移除项目角色',
  PROJECT_MEMBERS_SUSPEND: '暂停项目授权',
  PROJECT_MEMBERS_RESUME: '恢复项目授权',
  PROJECT_MEMBERS_RULE: '变更自动授权规则',
  PLATFORM_ACCOUNT_CREATED: '创建平台账号',
  PLATFORM_ACCOUNT_UPDATED: '更新平台账号',
  PLATFORM_ACCOUNT_PASSWORD_RESET: '重置账号密码',
  PLATFORM_ACCOUNT_SESSIONS_REVOKED: '撤销账号会话',
  PLATFORM_USER_ROLE_GRANTS_REPLACED: '调整角色授权',
  PLATFORM_CUSTOM_ROLE_CREATED: '创建自定义角色',
  PLATFORM_CUSTOM_ROLE_UPDATED: '更新自定义角色',
  PLATFORM_AUTH_PROVIDER_SAVED: '更新认证源',
}

export function platformAuditEventLabel(eventType?: string | null): string {
  if (!eventType) return '-'
  return AUDIT_LABELS[eventType] ?? eventType
}

const SENSITIVE_DETAIL_KEY = /(password|secret|token|credential|configjson)/i

export function safeAuditDetailEntries(
  event: Pick<PlatformAuthAuditEventView, 'detailsJson'>,
): Array<[string, string]> {
  if (!event.detailsJson) return []
  try {
    const parsed = JSON.parse(event.detailsJson) as Record<string, unknown>
    if (!parsed || Array.isArray(parsed) || typeof parsed !== 'object') return []
    return Object.entries(parsed)
      .filter(([key]) => !SENSITIVE_DETAIL_KEY.test(key))
      .map(([key, value]) => [key, value == null ? '-' : typeof value === 'object'
        ? JSON.stringify(value, (nestedKey, v) => SENSITIVE_DETAIL_KEY.test(nestedKey) ? undefined : v) : String(value)])
  } catch {
    return []
  }
}
