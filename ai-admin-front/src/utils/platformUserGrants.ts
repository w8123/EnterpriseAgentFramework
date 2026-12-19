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
  scopeType: 'GLOBAL' | 'PROJECT'
  projectIds: number[]
  /** 用户显式选择了「全部项目」，或由服务端非全局专属角色的既有 GLOBAL 授权载入 */
  explicitGlobal?: boolean
  /** 未在当前项目目录中匹配到的原项目 scopeValue（键为负整数占位 ID，同时保留在 projectIds 中以通过非空校验） */
  unknownProjectScopes?: Record<number, string>
  /** 已匹配项目的规范 scopeValue 快照，防止保存时项目目录刷新或缺失导致静默丢失 */
  resolvedProjectScopes?: Record<number, string>
  /** 切到全局范围时暂存的项目选择草稿，切回指定项目或从平台管理员切回其他角色时恢复 */
  stashedProjectSelection?: PlatformGrantProjectStash
  /** 同角色下的附加或扩展作用域原始授权，未改动该行角色/范围时原样保留 */
  preservedGrants?: PlatformGrantPreservedCommand[]
  /** 仅含扩展作用域授权（无 GLOBAL 原始记录）时标记，避免保存时凭空提升为 GLOBAL:* */
  omitPrimaryGlobal?: boolean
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
  const byCode = projects.find((p) => p.projectCode === normalized)
  if (byCode) return byCode.id
  const id = Number(normalized)
  if (Number.isFinite(id) && projects.some((p) => p.id === id)) {
    return id
  }
  return null
}

export function projectScopeValue(project: ScanProject): string {
  return project.projectCode?.trim() || String(project.id)
}

export function formatProjectScopeLabel(
  scopeValue: string | undefined | null,
  projects: ScanProject[],
): string {
  const normalized = scopeValue?.trim()
  if (!normalized || normalized === '*') return '全部'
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
    const project = projects.find((item) => item.id === id)
    if (project) {
      nextResolved[id] = projectScopeValue(project)
    } else if (row.resolvedProjectScopes?.[id]) {
      nextResolved[id] = row.resolvedProjectScopes[id]
    }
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
  const sameRole = row.roleId === role.id
  const policy = resolveRoleScopePolicy(role.roleCode)
  const basePatch = {
    roleId: role.id,
    roleCode: role.roleCode ?? undefined,
    roleName: role.roleName ?? undefined,
    preservedGrants: sameRole ? row.preservedGrants : undefined,
    omitPrimaryGlobal: sameRole ? row.omitPrimaryGlobal : false,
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
      omitPrimaryGlobal: false,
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
      omitPrimaryGlobal: false,
      stashedProjectSelection: undefined,
    }
  }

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
    omitPrimaryGlobal: false,
    stashedProjectSelection: undefined,
  }
}

/**
 * 显式切换作用范围：校验角色范围约束，并在切换时暂存或恢复项目选择。
 */
export function applyScopeSelectionToGrantRow(
  row: PlatformGrantEditorRow,
  nextScope: 'GLOBAL' | 'PROJECT',
  roleCode?: string | null,
): PlatformGrantEditorRow {
  const policy = resolveRoleScopePolicy(roleCode ?? row.roleCode)
  if (policy === 'GLOBAL_ONLY' && nextScope !== 'GLOBAL') return row
  if (policy === 'PROJECT_ONLY' && nextScope !== 'PROJECT') return row

  if (nextScope === 'GLOBAL') {
    return {
      ...row,
      scopeType: 'GLOBAL',
      projectIds: [],
      unknownProjectScopes: undefined,
      resolvedProjectScopes: undefined,
      explicitGlobal: true,
      preservedGrants: undefined,
      omitPrimaryGlobal: false,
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
    preservedGrants: undefined,
    omitPrimaryGlobal: false,
    stashedProjectSelection: undefined,
  }
}

/** 将 API 返回的多条授权按角色合并为编辑行，未知项目与附加授权全部保留 */
export function grantsToEditorRows(
  grants: PlatformUserRoleGrant[],
  projects: ScanProject[],
): PlatformGrantEditorRow[] {
  interface RoleBucket {
    roleId: number
    roleCode?: string
    roleName?: string
    hasStandardGlobal: boolean
    projectIds: number[]
    unknownProjectScopes: Record<number, string>
    resolvedProjectScopes: Record<number, string>
    extraProjectGrants: PlatformGrantPreservedCommand[]
    otherGrants: PlatformGrantPreservedCommand[]
  }

  const buckets = new Map<number, RoleBucket>()
  let nextPlaceholderId = -1
  const unknownPlaceholderByRoleAndScope = new Map<string, number>()

  for (const grant of grants) {
    const bucket: RoleBucket = buckets.get(grant.roleId) ?? {
      roleId: grant.roleId,
      roleCode: grant.roleCode,
      roleName: grant.roleName,
      hasStandardGlobal: false,
      projectIds: [],
      unknownProjectScopes: {},
      resolvedProjectScopes: {},
      extraProjectGrants: [],
      otherGrants: [],
    }
    if (!bucket.roleCode && grant.roleCode) bucket.roleCode = grant.roleCode
    if (!bucket.roleName && grant.roleName) bucket.roleName = grant.roleName

    const rawScopeType = (grant.scopeType || 'GLOBAL').trim().toUpperCase()
    const rawScopeValue = (grant.scopeValue ?? '').trim()

    if (rawScopeType === 'PROJECT') {
      const normalizedProjectScope = rawScopeValue || '*'
      if (normalizedProjectScope === '*') {
        if (!bucket.otherGrants.some((g) => g.scopeType === 'PROJECT' && g.scopeValue === '*')) {
          bucket.otherGrants.push({ scopeType: 'PROJECT', scopeValue: '*' })
        }
      } else {
        if (!bucket.extraProjectGrants.some((g) => g.scopeValue === normalizedProjectScope)) {
          bucket.extraProjectGrants.push({ scopeType: 'PROJECT', scopeValue: normalizedProjectScope })
        }
        const projectId = resolveScopeValueToProjectId(normalizedProjectScope, projects)
        if (projectId != null) {
          if (!bucket.projectIds.includes(projectId)) {
            bucket.projectIds.push(projectId)
          }
          const matchedProject = projects.find((item) => item.id === projectId)
          bucket.resolvedProjectScopes[projectId] = matchedProject
            ? projectScopeValue(matchedProject)
            : normalizedProjectScope
        } else {
          const dedupKey = `${grant.roleId}|${normalizedProjectScope}`
          let placeholderId = unknownPlaceholderByRoleAndScope.get(dedupKey)
          if (placeholderId === undefined) {
            placeholderId = nextPlaceholderId
            nextPlaceholderId -= 1
            unknownPlaceholderByRoleAndScope.set(dedupKey, placeholderId)
          }
          if (!bucket.projectIds.includes(placeholderId)) {
            bucket.projectIds.push(placeholderId)
          }
          bucket.unknownProjectScopes[placeholderId] = normalizedProjectScope
        }
      }
    } else if (rawScopeType === 'GLOBAL') {
      const effectiveGlobalValue = rawScopeValue || '*'
      if (effectiveGlobalValue === '*') {
        bucket.hasStandardGlobal = true
      } else if (!bucket.otherGrants.some((g) => g.scopeType === 'GLOBAL' && g.scopeValue === effectiveGlobalValue)) {
        bucket.otherGrants.push({ scopeType: 'GLOBAL', scopeValue: effectiveGlobalValue })
      }
    } else {
      const effectiveOtherValue = rawScopeValue || '*'
      if (!bucket.otherGrants.some((g) => g.scopeType === rawScopeType && g.scopeValue === effectiveOtherValue)) {
        bucket.otherGrants.push({ scopeType: rawScopeType, scopeValue: effectiveOtherValue })
      }
    }

    buckets.set(grant.roleId, bucket)
  }

  const rows: PlatformGrantEditorRow[] = []
  for (const bucket of buckets.values()) {
    const policy = resolveRoleScopePolicy(bucket.roleCode)
    const hasUnknown = Object.keys(bucket.unknownProjectScopes).length > 0
    const hasResolved = Object.keys(bucket.resolvedProjectScopes).length > 0

    if (bucket.hasStandardGlobal) {
      const preserved = [...bucket.extraProjectGrants, ...bucket.otherGrants]
      rows.push({
        roleId: bucket.roleId,
        roleCode: bucket.roleCode,
        roleName: bucket.roleName,
        scopeType: 'GLOBAL',
        projectIds: [],
        explicitGlobal: policy !== 'GLOBAL_ONLY',
        preservedGrants: preserved.length ? preserved : undefined,
      })
      continue
    }

    if (bucket.projectIds.length > 0) {
      rows.push({
        roleId: bucket.roleId,
        roleCode: bucket.roleCode,
        roleName: bucket.roleName,
        scopeType: 'PROJECT',
        projectIds: bucket.projectIds,
        explicitGlobal: false,
        unknownProjectScopes: hasUnknown ? bucket.unknownProjectScopes : undefined,
        resolvedProjectScopes: hasResolved ? bucket.resolvedProjectScopes : undefined,
        preservedGrants: bucket.otherGrants.length ? bucket.otherGrants : undefined,
      })
      continue
    }

    if (bucket.otherGrants.length > 0) {
      rows.push({
        roleId: bucket.roleId,
        roleCode: bucket.roleCode,
        roleName: bucket.roleName,
        scopeType: 'GLOBAL',
        projectIds: [],
        explicitGlobal: false,
        preservedGrants: bucket.otherGrants,
        omitPrimaryGlobal: true,
      })
    }
  }

  return rows
}

/** 编辑行展开为保存请求体，保证未知项目及原有附加授权不静默丢失 */
export function editorRowsToCommands(
  rows: PlatformGrantEditorRow[],
  projects: ScanProject[],
): PlatformUserRoleGrantCommand[] {
  const commands: PlatformUserRoleGrantCommand[] = []
  const seen = new Set<string>()

  const pushUnique = (roleId: number, scopeType: string, scopeValue: string) => {
    const normalizedType = scopeType.trim().toUpperCase()
    const normalizedValue = scopeValue.trim()
    if (!normalizedType || !normalizedValue) return
    const key = `${roleId}|${normalizedType}|${normalizedValue}`
    if (seen.has(key)) return
    seen.add(key)
    commands.push({
      roleId,
      scopeType: normalizedType,
      scopeValue: normalizedValue,
    })
  }

  for (const row of rows) {
    if (!row.roleId) continue
    const scopeType = row.scopeType.toUpperCase()
    if (scopeType === 'PROJECT') {
      for (const projectId of row.projectIds) {
        const unknownScope = row.unknownProjectScopes?.[projectId]
        if (unknownScope) {
          pushUnique(row.roleId, 'PROJECT', unknownScope)
          continue
        }
        const project = projects.find((p) => p.id === projectId)
        if (project) {
          pushUnique(row.roleId, 'PROJECT', projectScopeValue(project))
          continue
        }
        const cachedScope = row.resolvedProjectScopes?.[projectId]
        if (cachedScope) {
          pushUnique(row.roleId, 'PROJECT', cachedScope)
          continue
        }
        if (Number.isInteger(projectId) && projectId > 0) {
          pushUnique(row.roleId, 'PROJECT', String(projectId))
        }
      }
    } else if (!row.omitPrimaryGlobal) {
      pushUnique(row.roleId, 'GLOBAL', '*')
    }

    if (row.preservedGrants?.length) {
      for (const preserved of row.preservedGrants) {
        pushUnique(row.roleId, preserved.scopeType, preserved.scopeValue)
      }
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
    const scopeType = (grant.scopeType || 'GLOBAL').toUpperCase()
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
      const label = grant.scopeValue?.trim() || '*'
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
        : entry.scopeType === 'GLOBAL'
          ? '全部'
          : entry.projectLabels.join('、') || '自定义范围',
  }))
}
