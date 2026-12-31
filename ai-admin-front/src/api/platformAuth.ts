import { controlRequest } from '@/api/request'
import { type PlatformUserProfile } from '@/utils/platformAuth'
import {
  markPlatformSessionAnonymous,
  markPlatformSessionAuthenticated,
} from '@/auth/platformSession'
export interface PlatformLoginResult {
  expiresIn: number
  expiresAt: string
  sessionId: string
  principal: PlatformUserProfile
}

export interface PlatformAuthProviderView {
  id: number
  providerCode: string
  providerName: string
  providerType: string
  status: string
  configurationPresent: boolean
  createdAt?: string
  updatedAt?: string
}

export interface PlatformAuthProviderCommand {
  providerCode: string
  providerName: string
  providerType: string
  status: string
  configJson: string
}

export interface PlatformUserView {
  id: number
  username: string
  displayName: string
  status: string
  sourceProvider: string
  lastLoginAt?: string
}

export interface PlatformRoleView {
  id: number
  roleCode: string
  roleName: string
  status: string
}

export interface PlatformAccountUserView extends PlatformUserView {
  email?: string
  mobile?: string
  createdAt?: string
  updatedAt?: string
  activeSessionCount: number
  grants: PlatformUserRoleGrant[]
  /** The bound business-system account id for accounts that sign in with a business account. */
  loginSubject?: string | null
  wecomUserId?: string | null
  feishuUserId?: string | null
}

export interface PlatformPermissionView {
  id: number
  permissionCode: string
  permissionName: string
  resourceType?: string
  action?: string
  description?: string
  reservedForSystemRole: boolean
}

export interface PlatformRoleManagementView extends PlatformRoleView {
  description?: string
  roleKind: 'SYSTEM' | 'CUSTOM'
  permissionIds: number[]
  permissionCodes: string[]
  userCount: number
  grantCount: number
  createdAt?: string
  updatedAt?: string
}

export interface PlatformAuthAuditEventView {
  id: number
  eventType: string
  actorUserId?: number
  actorUsername?: string
  targetType: string
  targetId?: string
  detailsJson?: string
  createdAt?: string
}

export interface PlatformUserRoleGrant {
  id?: number
  roleId: number
  roleCode?: string
  roleName?: string
  scopeType: string
  scopeValue: string
}

export interface PlatformUserRoleGrantCommand {
  roleId: number
  scopeType: string
  scopeValue: string
}

export function loginPlatform(data: { username: string; password: string }) {
  return controlRequest.post<PlatformLoginResult>('/api/platform/auth/login', data, {
    platformAuthFailure: 'ignore',
  })
}

export function applyPlatformLogin(result: PlatformLoginResult) {
  markPlatformSessionAuthenticated({
    sessionId: result.sessionId,
    expiresAt: result.expiresAt,
    principal: result.principal,
  })
}

export async function logoutPlatform() {
  await controlRequest.post('/api/platform/auth/logout')
  markPlatformSessionAnonymous()
}

/** 「用业务系统账号登录」 buttons shown on the login page (public). */
export interface BusinessLoginButton {
  code: string
  label: string
  /** OAUTH: jump to the system's own login page. PASSWORD: type the system account here. */
  mode?: 'OAUTH' | 'PASSWORD'
}

export interface BusinessSsoProviderView {
  code: string
  label: string
  projectCode: string
  authorizeUrl: string
  tokenUrl: string
  userInfoUrl: string
  clientId: string
  clientSecretPresent: boolean
  scope?: string
  userIdPath: string
  userNamePath?: string
  extraHeaders: Record<string, string>
  active: boolean
  mode: 'OAUTH' | 'PASSWORD'
  loginContentType: 'JSON' | 'FORM'
  loginBody?: string
  tokenPath?: string
  tokenHeader?: string
  tokenPrefix?: string
  defaultRole?: string
  /** 「用员工自己的令牌调用」：OFF 不用，PREFERRED 优先用，REQUIRED 只用员工自己的 */
  employeeToken: 'OFF' | 'PREFERRED' | 'REQUIRED'
}

export interface BusinessSsoProviderList {
  callbackUrl: string
  encryptionAvailable: boolean
  providers: BusinessSsoProviderView[]
}

export interface BusinessSsoProviderCommand {
  label: string
  projectCode: string
  authorizeUrl?: string
  tokenUrl: string
  userInfoUrl?: string
  clientId?: string
  mode?: 'OAUTH' | 'PASSWORD'
  loginContentType?: 'JSON' | 'FORM'
  loginBody?: string
  tokenPath?: string
  tokenHeader?: string
  tokenPrefix?: string
  defaultRole?: string
  employeeToken?: 'OFF' | 'PREFERRED' | 'REQUIRED'
  /** Empty keeps the stored secret. */
  clientSecret?: string
  scope?: string
  userIdPath?: string
  userNamePath?: string
  extraHeaders: Record<string, string>
  active: boolean
}

/** 账号密码验证: ReachAI asks the business system's login API; answers where to go or why it was refused. */
export function businessPasswordLogin(code: string, username: string, password: string) {
  return controlRequest.post<{ location?: string; message?: string }>(
    `/api/platform/auth/sso/${encodeURIComponent(code)}/password`,
    { username, password },
    { platformAuthFailure: 'ignore', errorFeedback: 'local' },
  )
}

export function listBusinessLoginButtons() {
  return controlRequest.get<BusinessLoginButton[]>('/api/platform/auth/sso/providers', {
    platformAuthFailure: 'ignore',
  })
}

/** Full-page navigation: the server redirects to the business system's own login. */
export function businessLoginStartUrl(code: string) {
  return `/api/platform/auth/sso/${encodeURIComponent(code)}/start`
}

export function listBusinessSsoProviders() {
  return controlRequest.get<BusinessSsoProviderList>('/api/platform/sso-providers')
}

export function saveBusinessSsoProvider(code: string, body: BusinessSsoProviderCommand) {
  return controlRequest.put<BusinessSsoProviderView>(`/api/platform/sso-providers/${encodeURIComponent(code)}`, body)
}

export type ImSsoProviderCode = 'wecom' | 'feishu'

export interface ImLoginButton {
  code: ImSsoProviderCode
  label: string
}

export interface PublicImLoginStatus {
  providers: ImLoginButton[]
  pendingBindProvider?: ImSsoProviderCode | null
}

export interface ImSsoProviderView {
  code: ImSsoProviderCode
  label: string
  active: boolean
  corpId?: string | null
  agentId?: string | null
  appId?: string | null
  secretPresent: boolean
  authorizeUrl: string
  apiBaseUrl: string
  verifyFileName?: string | null
  verifyFileContent?: string | null
}

export interface ImSsoProviderList {
  publicOrigin: string
  callbackUrl: string
  cipherAvailable: boolean
  providers: ImSsoProviderView[]
}

export interface ImSsoProviderCommand {
  label?: string
  active: boolean
  corpId?: string
  agentId?: string
  appId?: string
  /** Empty keeps the stored secret. */
  secret?: string
  authorizeUrl?: string
  apiBaseUrl?: string
  verifyFileName?: string
  verifyFileContent?: string
}

export function getPublicImLoginStatus() {
  return controlRequest.get<PublicImLoginStatus>('/api/platform/auth/im-sso/providers', {
    platformAuthFailure: 'ignore',
  })
}

export function imLoginStartUrl(provider: ImSsoProviderCode, redirect?: string) {
  const base = `/api/platform/auth/im-sso/${encodeURIComponent(provider)}/start`
  if (!redirect || redirect === '/') return base
  return `${base}?redirect=${encodeURIComponent(redirect)}`
}

export function listImSsoProviders() {
  return controlRequest.get<ImSsoProviderList>('/api/platform/im-sso-providers')
}

export function saveImSsoProvider(code: ImSsoProviderCode, body: ImSsoProviderCommand) {
  return controlRequest.put<ImSsoProviderView>(`/api/platform/im-sso-providers/${encodeURIComponent(code)}`, body)
}

export function listPlatformAuthProviders() {
  return controlRequest.get<PlatformAuthProviderView[]>('/api/platform/auth-providers')
}

export function savePlatformAuthProvider(body: PlatformAuthProviderCommand) {
  return controlRequest.post<PlatformAuthProviderView>('/api/platform/auth-providers', body)
}

export function savePlatformUserRoleGrants(userId: number, body: PlatformUserRoleGrantCommand[], revision: string) {
  if (!revision?.trim()) throw new Error('请刷新人员目录后再保存授权')
  return controlRequest.put<PlatformUserRoleGrant[]>(
    `/api/platform/account-management/users/${userId}/grants`,
    body,
    { headers: { 'X-ReachAI-Directory-Revision': revision } },
  )
}

export function listPlatformAccounts() {
  return controlRequest.get<PlatformAccountUserView[]>('/api/platform/account-management/users')
}

export function createPlatformAccount(body: {
  username: string
  displayName: string
  email?: string
  mobile?: string
  password?: string
  status: string
  grants: PlatformUserRoleGrantCommand[]
  /** Business-system login entry code; the account then signs in only with that business account. */
  loginProvider?: string
  loginSubject?: string
  wecomUserId?: string
  feishuUserId?: string
}) {
  return controlRequest.post<PlatformAccountUserView>('/api/platform/account-management/users', body)
}

export function updatePlatformAccount(userId: number, body: {
  displayName: string
  email?: string
  mobile?: string
  status: string
  wecomUserId?: string
  feishuUserId?: string
}) {
  return controlRequest.put<PlatformAccountUserView>(
    `/api/platform/account-management/users/${userId}`,
    body,
  )
}

export function resetPlatformAccountPassword(userId: number, password: string) {
  return controlRequest.post<{ revokedSessions: number }>(
    `/api/platform/account-management/users/${userId}/password-reset`,
    { password },
  )
}

export function revokePlatformAccountSessions(userId: number) {
  return controlRequest.post<{ revokedSessions: number }>(
    `/api/platform/account-management/users/${userId}/sessions/revoke`,
  )
}

export function listPlatformPermissions() {
  return controlRequest.get<PlatformPermissionView[]>('/api/platform/account-management/permissions')
}

export function listPlatformManagedRoles() {
  return controlRequest.get<PlatformRoleManagementView[]>('/api/platform/account-management/roles')
}

export function createPlatformRole(body: {
  roleCode: string
  roleName: string
  description?: string
  status: string
  permissionIds: number[]
}) {
  return controlRequest.post<PlatformRoleManagementView>('/api/platform/account-management/roles', body)
}

export function updatePlatformRole(roleId: number, body: {
  roleName: string
  description?: string
  status: string
  permissionIds: number[]
  acknowledgeAssignedUsers?: boolean
}) {
  return controlRequest.put<PlatformRoleManagementView>(
    `/api/platform/account-management/roles/${roleId}`,
    body,
  )
}

export function listPlatformAuthAuditEvents(params?: {
  eventType?: string
  targetType?: string
  limit?: number
}) {
  return controlRequest.get<PlatformAuthAuditEventView[]>(
    '/api/platform/account-management/audit-events',
    { params },
  )
}
