import type { PlatformUserRoleGrant, PlatformUserRoleGrantCommand } from '@/api/platformAuth'
import type { ScanProject } from '@/types/scanProject'

export const PLATFORM_ADMIN_ROLE_CODE = 'PLATFORM_ADMIN'
export const PROJECT_ADMIN_ROLE_CODE = 'PROJECT_ADMIN'

/** 平台内置系统角色编码集合（含预留的 PROJECT_ADMIN 及项目级派生内置角色，系统只读） */
export const BUILTIN_SYSTEM_ROLE_CODES = new Set([
  PLATFORM_ADMIN_ROLE_CODE,
  'DEVELOPER',
  'MANAGER',
  PROJECT_ADMIN_ROLE_CODE,
  'PROJECT_EDITOR',
  'PROJECT_VIEWER',
])

/** 仅允许平台全局范围的角色：仅平台管理员 */
export const GLOBAL_ONLY_ROLE_CODES = new Set([PLATFORM_ADMIN_ROLE_CODE])

/** 仅允许指定项目范围的内置角色：PROJECT_ADMIN 及项目级内置角色 */
export const PROJECT_ONLY_ROLE_CODES = new Set([
  PROJECT_ADMIN_ROLE_CODE,
  'PROJECT_EDITOR',
  'PROJECT_VIEWER',
])

export type RoleScopePolicy = 'GLOBAL_ONLY' | 'PROJECT_ONLY' | 'FLEXIBLE'

export interface PlatformGrantPreservedCommand {
  scopeType: string
  scopeValue: string
}

export interface PlatformGrantProjectStash {
  projectIds: number[]
  unknownProjectScopes?: Record<number, string>
  resolvedProjectScopes?: Record<number, string>
}

/** 弹窗内编辑行：项目作用域用 projectIds 多选，保存时展开为多条 API 记录 */
export interface PlatformGrantEditorRow {
  roleId: number
  roleCode?: string
  roleName?: string
  scopeType: 'GLOBAL' | 'PROJECT' | 'INDEPENDENT'
  projectIds: number[]
  /** 用户显式选择了「全部项目」，或由服务端非全局专属角色的既有 GLOBAL 授权载入 */
  explicitGlobal?: boolean
  /** 未在当前项目目录中匹配到的原项目 scopeValue（键为负整数占位 ID，同时保留在 projectIds 中以通过非空校验） */
  unknownProjectScopes?: Record<number, string>
  /** 已匹配项目的规范 scopeValue 快照，防止保存时项目目录刷新或缺失导致静默丢失 */
  resolvedProjectScopes?: Record<number, string>
  /** 切到全局范围时暂存的项目选择草稿，切回指定项目或从平台管理员切回其他角色时恢复 */
  stashedProjectSelection?: PlatformGrantProjectStash
  /** 冲突行只展示所有原值，只能整行删除后重新授权。 */
  preservedGrants?: PlatformGrantPreservedCommand[]
  /** 未解析项目只能原角色原编码保留。 */
  originalRoleId?: number
}

const independentPermissions = new Set([
  'agent:read', 'agent:write', 'agent:debug', 'agent:evaluate', 'agent:publish', 'agent:delete',
  'workflow:read', 'workflow:write', 'workflow:debug', 'workflow:publish', 'workflow:delete', 'workflow:rollback',
  'knowledge:read', 'knowledge:write', 'model:read', 'model:manage',
  'skill:read', 'skill:import', 'skill:review', 'skill:publish', 'skill:bind', 'skill:script:approve',
])

export function supportsIndependentScope(role?: { roleCode: string; roleKind: string; permissionCodes: string[] }) {
  return role?.roleKind === 'CUSTOM' && !isBuiltInSystemRole(role) && !!role.permissionCodes?.length
    && role.permissionCodes.every(permission => independentPermissions.has(permission))
}

export function normalizeRoleCode(roleCode?: string | null): string {
  return roleCode?.trim().toUpperCase() ?? ''
}

export function isReservedSystemRoleCode(roleCode?: string | null): boolean {
  return BUILTIN_SYSTEM_ROLE_CODES.has(normalizeRoleCode(roleCode))
}

export function isBuiltInSystemRole(
  role?: { roleCode?: string | null; roleKind?: string | null } | null,
): boolean {
  if (!role) return false
  return role.roleKind === 'SYSTEM' || isReservedSystemRoleCode(role.roleCode)
}

export function resolveRoleScopePolicy(roleCode?: string | null): RoleScopePolicy {
  const normalized = normalizeRoleCode(roleCode)
  if (GLOBAL_ONLY_ROLE_CODES.has(normalized)) return 'GLOBAL_ONLY'
  if (PROJECT_ONLY_ROLE_CODES.has(normalized)) return 'PROJECT_ONLY'
  return 'FLEXIBLE'
}

export function roleScopePolicyLabel(roleCode?: string | null): string {
  const policy = resolveRoleScopePolicy(roleCode)
  if (policy === 'GLOBAL_ONLY') return '仅平台全局'
  if (policy === 'PROJECT_ONLY') return '仅项目范围'
  return '项目 / 全局'
}

export function createEmptyGrantEditorRow(): PlatformGrantEditorRow {
  return {
    roleId: 0,
    scopeType: 'PROJECT',
    projectIds: [],
    explicitGlobal: false,
  }
}

export function resolveScopeValueToProjectId(
  scopeValue: string | undefined | null,
  projects: ScanProject[],
): number | null {
  const normalized = scopeValue?.trim()
  if (!normalized || normalized === '*') return null
  return projects.find((p) => p.projectCode === normalized)?.id ?? null
}

export function projectScopeValue(project?: ScanProject): string {
  return project?.projectCode?.trim() || ''
}

function rowProjectScopeValue(row: PlatformGrantEditorRow, id: number, projects: ScanProject[]) {
  // 授权按项目编码生效。目录刷新后同一个选项 ID 不能改写已经载入的编码。
  return row.unknownProjectScopes?.[id] ?? row.resolvedProjectScopes?.[id]
    ?? projectScopeValue(projects.find(item => item.id === id))
}

export function formatProjectScopeLabel(
  scopeValue: string | undefined | null,
  projects: ScanProject[],
): string {
  const normalized = scopeValue?.trim()
  if (!normalized || normalized === '*') return '无效项目范围'
  const projectId = resolveScopeValueToProjectId(normalized, projects)
  if (projectId != null) {
    const project = projects.find((p) => p.id === projectId)
    if (project) return project.name || project.projectCode || normalized
  }
  return normalized
}

export function knownProjectIdsOfRow(row: Pick<PlatformGrantEditorRow, 'projectIds'>): number[] {
  return row.projectIds.filter((id) => Number.isInteger(id) && id > 0)
}

export function unknownProjectEntriesOfRow(
  row: Pick<PlatformGrantEditorRow, 'projectIds' | 'unknownProjectScopes'>,
): Array<{ placeholderId: number; scopeValue: string }> {
  const map = row.unknownProjectScopes
  if (!map) return []
  const result: Array<{ placeholderId: number; scopeValue: string }> = []
  for (const id of row.projectIds) {
    if (id < 0 && map[id]) {
      result.push({ placeholderId: id, scopeValue: map[id] })
    }
  }
  return result
}

export function updateRowKnownProjects(
  row: PlatformGrantEditorRow,
  nextKnownIds: number[],
  projects: ScanProject[] = [],
): PlatformGrantEditorRow {
  if (row.preservedGrants?.length) return row
  const unknownIds = row.projectIds.filter((id) => id < 0 && Boolean(row.unknownProjectScopes?.[id]))
  const dedupKnown: number[] = []
  for (const rawId of nextKnownIds) {
    const id = Number(rawId)
    if (Number.isInteger(id) && id > 0 && !dedupKnown.includes(id)) {
      dedupKnown.push(id)
    }
  }
  const nextResolved: Record<number, string> = {}
  for (const id of dedupKnown) {
    const code = rowProjectScopeValue(row, id, projects)
    if (code) nextResolved[id] = code
  }
  return {
    ...row,
    projectIds: [...dedupKnown, ...unknownIds],
    resolvedProjectScopes: Object.keys(nextResolved).length ? nextResolved : undefined,
    stashedProjectSelection: undefined,
  }
}

export function removeRowUnknownProject(
  row: PlatformGrantEditorRow,
  placeholderId: number,
): PlatformGrantEditorRow {
  if (row.preservedGrants?.length) return row
  const nextUnknown = { ...(row.unknownProjectScopes ?? {}) }
  delete nextUnknown[placeholderId]
  return {
    ...row,
    projectIds: row.projectIds.filter((id) => id !== placeholderId),
    unknownProjectScopes: Object.keys(nextUnknown).length ? nextUnknown : undefined,
  }
}

function captureProjectStash(row: PlatformGrantEditorRow): PlatformGrantProjectStash | undefined {
  if (!row.projectIds.length) return row.stashedProjectSelection
  return {
    projectIds: [...row.projectIds],
    unknownProjectScopes: row.unknownProjectScopes ? { ...row.unknownProjectScopes } : undefined,
    resolvedProjectScopes: row.resolvedProjectScopes ? { ...row.resolvedProjectScopes } : undefined,
  }
}

function restoreProjectStash(row: PlatformGrantEditorRow): PlatformGrantProjectStash {
  if (row.projectIds.length) {
    return {
      projectIds: [...row.projectIds],
      unknownProjectScopes: row.unknownProjectScopes ? { ...row.unknownProjectScopes } : undefined,
      resolvedProjectScopes: row.resolvedProjectScopes ? { ...row.resolvedProjectScopes } : undefined,
    }
  }
  if (row.stashedProjectSelection) {
    return {
      projectIds: [...row.stashedProjectSelection.projectIds],
      unknownProjectScopes: row.stashedProjectSelection.unknownProjectScopes
        ? { ...row.stashedProjectSelection.unknownProjectScopes }
        : undefined,
      resolvedProjectScopes: row.stashedProjectSelection.resolvedProjectScopes
        ? { ...row.stashedProjectSelection.resolvedProjectScopes }
        : undefined,
    }
  }
  return { projectIds: [] }
}

/**
 * 切换角色时保持项目范围与已选项目，不将自定义角色或管理角色静默提升为全局。
 * - PLATFORM_ADMIN：仅允许全局；暂存已选项目草稿，若随后改选其他角色可自动恢复为指定项目。
 * - PROJECT_ADMIN / PROJECT_EDITOR / PROJECT_VIEWER：仅允许项目范围。
 * - DEVELOPER / MANAGER / 自定义角色：默认保持项目范围与已选项目；仅在用户显式选过「全部项目」时保留全局。
 */
export function applyRoleSelectionToGrantRow(
  row: PlatformGrantEditorRow,
  role: { id: number; roleCode?: string | null; roleName?: string | null },
): PlatformGrantEditorRow {
  if (row.preservedGrants?.length) return row
  const sameRole = row.roleId === role.id
  const policy = resolveRoleScopePolicy(role.roleCode)
  const basePatch = {
    roleId: role.id,
    roleCode: role.roleCode ?? undefined,
    roleName: role.roleName ?? undefined,
  }

  if (policy === 'GLOBAL_ONLY') {
    return {
      ...row,
      ...basePatch,
      scopeType: 'GLOBAL',
      projectIds: [],
      unknownProjectScopes: undefined,
      resolvedProjectScopes: undefined,
      explicitGlobal: false,
      stashedProjectSelection: captureProjectStash(row),
    }
  }

  if (policy === 'PROJECT_ONLY') {
    const restored = restoreProjectStash(row)
    return {
      ...row,
      ...basePatch,
      scopeType: 'PROJECT',
      projectIds: restored.projectIds,
      unknownProjectScopes: restored.unknownProjectScopes,
      resolvedProjectScopes: restored.resolvedProjectScopes,
      explicitGlobal: false,
      stashedProjectSelection: undefined,
    }
  }

  if (sameRole && row.scopeType === 'INDEPENDENT') return { ...row, ...basePatch }
  if (row.scopeType === 'GLOBAL' && row.explicitGlobal) {
    return {
      ...row,
      ...basePatch,
      scopeType: 'GLOBAL',
      explicitGlobal: true,
    }
  }

  const restored = restoreProjectStash(row)
  return {
    ...row,
    ...basePatch,
    scopeType: 'PROJECT',
    projectIds: restored.projectIds,
    unknownProjectScopes: restored.unknownProjectScopes,
    resolvedProjectScopes: restored.resolvedProjectScopes,
    explicitGlobal: false,
    stashedProjectSelection: undefined,
  }
}

/**
 * 显式切换作用范围：校验角色范围约束，并在切换时暂存或恢复项目选择。
 */
export function applyScopeSelectionToGrantRow(
  row: PlatformGrantEditorRow,
  nextScope: PlatformGrantEditorRow['scopeType'],
  roleCode?: string | null,
): PlatformGrantEditorRow {
  if (row.preservedGrants?.length) return row
  const policy = resolveRoleScopePolicy(roleCode ?? row.roleCode)
  if (policy === 'GLOBAL_ONLY' && nextScope !== 'GLOBAL') return row
  if (policy === 'PROJECT_ONLY' && nextScope !== 'PROJECT') return row

  if (nextScope === 'GLOBAL' || nextScope === 'INDEPENDENT') {
    if (nextScope === 'INDEPENDENT' && isReservedSystemRoleCode(roleCode ?? row.roleCode)) return row
    return {
      ...row,
      scopeType: nextScope,
      projectIds: [],
      unknownProjectScopes: undefined,
      resolvedProjectScopes: undefined,
      explicitGlobal: nextScope === 'GLOBAL',
      stashedProjectSelection: captureProjectStash(row),
    }
  }

  const restored = restoreProjectStash(row)
  return {
    ...row,
    scopeType: 'PROJECT',
    projectIds: restored.projectIds,
    unknownProjectScopes: restored.unknownProjectScopes,
    resolvedProjectScopes: restored.resolvedProjectScopes,
    explicitGlobal: false,
    stashedProjectSelection: undefined,
  }
}

function supportedScope(roleCode: string | undefined, scopeType: string, scopeValue: string) {
  const policy = resolveRoleScopePolicy(roleCode)
  if (scopeType === 'PROJECT') return policy !== 'GLOBAL_ONLY' && !!scopeValue && scopeValue !== '*'
  if (scopeValue !== '*' || policy === 'PROJECT_ONLY') return false
  return scopeType === 'GLOBAL' || (scopeType === 'INDEPENDENT' && !isReservedSystemRoleCode(roleCode))
}

/** 同角色的多个项目可编辑。混合、重复或不支持的范围保留全部原值，等待整行重配。 */
export function grantsToEditorRows(
  grants: PlatformUserRoleGrant[],
  projects: ScanProject[],
): PlatformGrantEditorRow[] {
  const groups = new Map<number, PlatformUserRoleGrant[]>()
  for (const grant of grants) {
    const group = groups.get(grant.roleId) ?? []
    group.push(grant)
    groups.set(grant.roleId, group)
  }

  let nextPlaceholderId = -1
  return Array.from(groups, ([roleId, group]): PlatformGrantEditorRow => {
    const roleCode = group.find(grant => grant.roleCode)?.roleCode
    const roleName = group.find(grant => grant.roleName)?.roleName
    const original = group.map(({ scopeType, scopeValue }) => ({
      scopeType: scopeType ?? '', scopeValue: scopeValue ?? '',
    }))
    const scopeType = original[0].scopeType.trim().toUpperCase()
    const values = original.map(item => item.scopeValue.trim())
    const row: PlatformGrantEditorRow = {
      roleId, roleCode, roleName, originalRoleId: roleId, projectIds: [],
      scopeType: scopeType === 'GLOBAL' || scopeType === 'INDEPENDENT' ? scopeType : 'PROJECT',
      explicitGlobal: scopeType === 'GLOBAL' && resolveRoleScopePolicy(roleCode) !== 'GLOBAL_ONLY',
    }
    if (new Set(values).size !== values.length || original.some((item, index) =>
      item.scopeType.trim().toUpperCase() !== scopeType || !supportedScope(roleCode, scopeType, values[index]))) {
      return { ...row, preservedGrants: original }
    }
    if (scopeType !== 'PROJECT') return row
    for (const value of values) {
      const projectId = resolveScopeValueToProjectId(value, projects)
      if (projectId == null) {
        const id = nextPlaceholderId--
        row.projectIds.push(id)
        row.unknownProjectScopes ??= {}
        row.unknownProjectScopes[id] = value
      } else {
        row.projectIds.push(projectId)
        row.resolvedProjectScopes ??= {}
        row.resolvedProjectScopes[projectId] = value
      }
    }
    return row
  })
}

export function editorRowsToCommands(
  rows: PlatformGrantEditorRow[],
  projects: ScanProject[],
): PlatformUserRoleGrantCommand[] {
  const commands: PlatformUserRoleGrantCommand[] = []
  const byRole = new Map<number, string>()
  const seen = new Set<string>()
  for (const row of rows) {
    if (row.preservedGrants?.length) throw new Error('角色授权范围冲突，请删除整行后重新授权。')
    const { roleId, scopeType } = row
    if (!roleId) throw new Error('请选择授权角色。')
    if (byRole.has(roleId) && byRole.get(roleId) !== scopeType) throw new Error('同一角色只能使用一种授权范围。')
    byRole.set(roleId, scopeType)
    const values = scopeType === 'PROJECT' ? row.projectIds.map(id => {
      const code = rowProjectScopeValue(row, id, projects)
      if (!code || code === '*') throw new Error('无法核对授权项目编码，请刷新项目列表后重试。')
      if (row.originalRoleId !== roleId && !projects.some(project => project.id === id && project.projectCode === code)) {
        throw new Error('更换角色前请移除无法核对的项目。')
      }
      return code
    }) : ['*']
    if (!values.length) throw new Error('请选择授权项目。')
    for (const scopeValue of values) {
      if (!supportedScope(row.roleCode, scopeType, scopeValue)) throw new Error('角色不支持该授权范围。')
      const key = roleId + '|' + scopeType + '|' + scopeValue
      if (seen.has(key)) throw new Error('重复授权。')
      seen.add(key)
      commands.push({ roleId, scopeType, scopeValue })
    }
  }
  return commands
}

/** 表格标签：同一角色 + 作用域合并展示 */
export function groupGrantsForDisplay(
  grants: PlatformUserRoleGrant[],
  projects: ScanProject[],
): Array<{
  roleId: number
  roleCode?: string
  roleName?: string
  scopeType: string
  scopeSummary: string
}> {
  const grouped = new Map<string, {
    roleId: number
    roleCode?: string
    roleName?: string
    scopeType: string
    projectLabels: string[]
  }>()

  for (const grant of grants) {
    const scopeType = grant.scopeType?.trim().toUpperCase() || 'UNKNOWN'
    const key = `${grant.roleId}|${scopeType}`
    const entry = grouped.get(key) ?? {
      roleId: grant.roleId,
      roleCode: grant.roleCode,
      roleName: grant.roleName,
      scopeType,
      projectLabels: [],
    }
    if (!entry.roleCode && grant.roleCode) entry.roleCode = grant.roleCode
    if (!entry.roleName && grant.roleName) entry.roleName = grant.roleName
    if (scopeType === 'PROJECT') {
      const label = formatProjectScopeLabel(grant.scopeValue, projects)
      if (!entry.projectLabels.includes(label)) {
        entry.projectLabels.push(label)
      }
    } else if (scopeType !== 'GLOBAL') {
      const label = grant.scopeValue?.trim() || '未指定'
      if (!entry.projectLabels.includes(label)) {
        entry.projectLabels.push(label)
      }
    }
    grouped.set(key, entry)
  }

  return Array.from(grouped.values()).map((entry) => ({
    roleId: entry.roleId,
    roleCode: entry.roleCode,
    roleName: entry.roleName,
    scopeType: entry.scopeType,
    scopeSummary:
      entry.scopeType === 'PROJECT'
        ? entry.projectLabels.join('、') || '未选项目'
        : entry.scopeType === 'INDEPENDENT' ? '独立资源'
        : entry.scopeType === 'GLOBAL'
          ? '全部'
          : entry.projectLabels.join('、') || '自定义范围',
  }))
}
