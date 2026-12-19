import type { AxiosRequestConfig } from 'axios'
import { controlRequest } from '@/api/request'

export const PROJECT_ADMIN_ROLE_CODE = 'PROJECT_ADMIN'
export const DIRECT_GRANT_SOURCE = 'DIRECT'

export interface ProjectMemberProject {
  code: string
  name: string
}

export interface PersonAppointment {
  orgId: number
  positionId: number | null
}

export interface ProjectDirectoryPerson {
  id: number
  name: string
  username: string
  status: string
  appointments: PersonAppointment[]
  teamIds: number[]
}

export type ProjectUnitKind = 'ORG' | 'POSITION' | 'TEAM'

export interface ProjectDirectoryUnit {
  id: number
  name: string
  kind: ProjectUnitKind
  parentId: number | null
}

export interface ProjectGrantableRole {
  code: string
  name: string
}

export interface ProjectAutoGrantRule {
  id: number
  name: string
  orgId: number | null
  positionId: number | null
  teamId: number | null
  includeChildren: boolean
  roleCode: string
  expiresAt: string | null
  enabled: boolean
  matchedIds: number[]
}

export interface ProjectMemberGrant {
  roleCode: string
  roleName: string
  source: string
  editable: boolean
  expiresAt: string | null
}

export interface ProjectMemberRecord {
  userId: number
  grants: ProjectMemberGrant[]
  suspended: boolean
}

export interface ProjectMembersDetail {
  platformAdmin: boolean
  revision: string
  people: ProjectDirectoryPerson[]
  units: ProjectDirectoryUnit[]
  roles: ProjectGrantableRole[]
  rules: ProjectAutoGrantRule[]
  members: ProjectMemberRecord[]
}

export function protectedProjectAdmins(detail: ProjectMembersDetail | null): Set<number> {
  if (!detail || detail.platformAdmin) return new Set()
  return new Set(detail.members
    .filter(member => member.grants.some(grant => grant.roleCode === PROJECT_ADMIN_ROLE_CODE && !isDateTimeExpired(grant.expiresAt)))
    .map(member => member.userId))
}

export interface ProjectRuleDraft {
  name: string
  orgId: number | null
  positionId: number | null
  teamId: number | null
  includeChildren: boolean
  roleCode: string
  expiresAt: string | null
  enabled: boolean
}

export interface ProjectRulePayload extends ProjectRuleDraft {
  id?: number
  matchedIds?: number[]
}

export type ProjectMemberChangeAction = 'ADD' | 'REMOVE' | 'SUSPEND' | 'RESUME' | 'RULE'

export interface ProjectMemberChangeCommand {
  projectCode: string
  revision: string
  reason: string
  action: ProjectMemberChangeAction
  userId?: number
  roleCode?: string
  expiresAt?: string | null
  rule?: ProjectRulePayload
}

export interface OrgTreeOption {
  id: number
  name: string
  depth: number
  pathLabel: string
  indentLabel: string
}

export type MemberAccessStatusCode = 'ACTIVE' | 'SUSPENDED' | 'EXPIRED' | 'INACTIVE'

export interface MemberAccessState {
  code: MemberAccessStatusCode
  label: string
  tagType: 'success' | 'warning' | 'info' | 'danger'
}

export type RuleLifecycleStatusCode = 'ACTIVE' | 'DISABLED' | 'EXPIRED'

export interface RuleLifecycleState {
  code: RuleLifecycleStatusCode
  label: string
  tagType: 'success' | 'info' | 'warning'
}

export interface ProjectMemberViewRow {
  userId: number
  person?: ProjectDirectoryPerson
  displayName: string
  username: string
  personActive: boolean
  personStatusLabel: string
  appointmentsText: string[]
  teamsText: string[]
  grants: ProjectMemberGrant[]
  suspended: boolean
  accessState: MemberAccessState
}

const ACTIVE_PERSON_STATUSES = new Set([
  'ACTIVE',
  'ENABLED',
  'NORMAL',
  'ON_JOB',
  '在职',
  '启用',
  '正常',
])

const INACTIVE_PERSON_STATUSES = new Set([
  'INACTIVE',
  'DISABLED',
  'SUSPENDED',
  'RESIGNED',
  'LEFT',
  'OFFBOARDED',
  'LOCKED',
  'DELETED',
  '已停用',
  '已离职',
  '停用',
  '离职',
])

const PERSON_STATUS_LABELS: Record<string, string> = {
  ACTIVE: '在职',
  ENABLED: '在职',
  NORMAL: '在职',
  ON_JOB: '在职',
  INACTIVE: '已停用',
  DISABLED: '已停用',
  SUSPENDED: '已暂停',
  RESIGNED: '已离职',
  LEFT: '已离职',
  OFFBOARDED: '已离职',
  LOCKED: '已锁定',
}

export function listManagedProjects(config?: AxiosRequestConfig) {
  return controlRequest.get<ProjectMemberProject[]>('/api/platform/project-members', config)
}

export function getProjectMembersDetail(projectCode: string, config?: AxiosRequestConfig) {
  return controlRequest.get<ProjectMembersDetail>('/api/platform/project-members/detail', {
    ...config,
    params: {
      ...config?.params,
      projectCode,
    },
  })
}

export function submitProjectMemberChange(
  command: ProjectMemberChangeCommand,
  config?: AxiosRequestConfig,
) {
  return controlRequest.post<void>('/api/platform/project-members/change', command, config)
}

export function canGrantProjectRole(roleCode: string, platformAdmin: boolean): boolean {
  if (!roleCode) return false
  if (roleCode === PROJECT_ADMIN_ROLE_CODE) return Boolean(platformAdmin)
  return true
}

export function filterGrantableRoles(
  roles: ProjectGrantableRole[],
  platformAdmin: boolean,
): ProjectGrantableRole[] {
  return roles.filter((role) => canGrantProjectRole(role.code, platformAdmin))
}

function pad2(value: number): string {
  return String(value).padStart(2, '0')
}

export function formatDateToLocalIso(date: Date): string {
  return (
    `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())}`
    + `T${pad2(date.getHours())}:${pad2(date.getMinutes())}:${pad2(date.getSeconds())}`
  )
}

/**
 * 统一将时间输入规范化为本地 yyyy-MM-ddTHH:mm:ss（无时区后缀、无毫秒）。
 */
export function normalizeLocalDateTime(
  value: string | Date | null | undefined,
): string | null {
  if (value == null) return null
  if (value instanceof Date) {
    return Number.isNaN(value.getTime()) ? null : formatDateToLocalIso(value)
  }
  const raw = value.trim()
  if (!raw) return null

  const dateOnly = /^(\d{4}-\d{2}-\d{2})$/.exec(raw)
  if (dateOnly) {
    return `${dateOnly[1]}T23:59:59`
  }

  const localMinute = /^(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2})$/.exec(raw)
  if (localMinute) {
    return `${localMinute[1]}T${localMinute[2]}:00`
  }

  const localSecond = /^(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2}:\d{2})(?:\.\d+)?$/.exec(raw)
  if (localSecond) {
    return `${localSecond[1]}T${localSecond[2]}`
  }

  const parsed = new Date(raw)
  if (!Number.isNaN(parsed.getTime())) {
    return formatDateToLocalIso(parsed)
  }
  return raw
}

export function parseLocalDateTime(value: string | null | undefined): Date | null {
  const normalized = normalizeLocalDateTime(value)
  if (!normalized) return null
  const match = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})$/.exec(normalized)
  if (match) {
    const [, y, m, d, hh, mm, ss] = match
    const date = new Date(
      Number(y),
      Number(m) - 1,
      Number(d),
      Number(hh),
      Number(mm),
      Number(ss),
    )
    return Number.isNaN(date.getTime()) ? null : date
  }
  const fallback = new Date(normalized)
  return Number.isNaN(fallback.getTime()) ? null : fallback
}

export function isDateTimeExpired(
  expiresAt: string | null | undefined,
  now: Date = new Date(),
): boolean {
  if (!expiresAt) return false
  const parsed = parseLocalDateTime(expiresAt)
  if (!parsed) return false
  return parsed.getTime() <= now.getTime()
}

export function formatDisplayDateTime(
  value: string | null | undefined,
  fallback = '长期有效',
): string {
  const normalized = normalizeLocalDateTime(value)
  if (!normalized) return fallback
  return normalized.replace('T', ' ').slice(0, 19)
}

export function isPersonActive(person: ProjectDirectoryPerson | null | undefined): boolean {
  if (!person) return false
  const raw = (person.status ?? '').trim()
  if (!raw) return true
  const upper = raw.toUpperCase()
  if (ACTIVE_PERSON_STATUSES.has(raw) || ACTIVE_PERSON_STATUSES.has(upper)) return true
  if (INACTIVE_PERSON_STATUSES.has(raw) || INACTIVE_PERSON_STATUSES.has(upper)) return false
  return false
}

export function formatPersonStatusLabel(status: string | null | undefined): string {
  const raw = (status ?? '').trim()
  if (!raw) return '在职'
  const upper = raw.toUpperCase()
  return PERSON_STATUS_LABELS[upper] ?? raw
}

export function buildUnitMap(
  units: ProjectDirectoryUnit[],
): Map<number, ProjectDirectoryUnit> {
  const map = new Map<number, ProjectDirectoryUnit>()
  for (const unit of units) {
    map.set(unit.id, unit)
  }
  return map
}

export function buildOrgTreeOptions(units: ProjectDirectoryUnit[]): OrgTreeOption[] {
  const orgUnits = units.filter((unit) => unit.kind === 'ORG')
  const orgMap = new Map<number, ProjectDirectoryUnit>()
  for (const org of orgUnits) {
    orgMap.set(org.id, org)
  }

  const childrenMap = new Map<number | null, ProjectDirectoryUnit[]>()
  for (const org of orgUnits) {
    const parentKey = org.parentId != null && orgMap.has(org.parentId) ? org.parentId : null
    const list = childrenMap.get(parentKey) ?? []
    list.push(org)
    childrenMap.set(parentKey, list)
  }

  const result: OrgTreeOption[] = []
  const visited = new Set<number>()

  function walk(parentId: number | null, depth: number, ancestors: string[]) {
    const children = childrenMap.get(parentId) ?? []
    for (const child of children) {
      if (visited.has(child.id)) continue
      visited.add(child.id)
      const pathParts = [...ancestors, child.name]
      const prefix = depth > 0 ? `${'　'.repeat(depth)}└ ` : ''
      result.push({
        id: child.id,
        name: child.name,
        depth,
        pathLabel: pathParts.join(' / '),
        indentLabel: `${prefix}${child.name}`,
      })
      walk(child.id, depth + 1, pathParts)
    }
  }

  walk(null, 0, [])

  for (const org of orgUnits) {
    if (!visited.has(org.id)) {
      result.push({
        id: org.id,
        name: org.name,
        depth: 0,
        pathLabel: org.name,
        indentLabel: org.name,
      })
    }
  }

  return result
}

export function isOrgInSubtree(
  candidateOrgId: number | null | undefined,
  targetOrgId: number,
  unitMap: Map<number, ProjectDirectoryUnit>,
): boolean {
  if (candidateOrgId == null) return false
  if (candidateOrgId === targetOrgId) return true

  const visited = new Set<number>()
  let currentId: number | null | undefined = candidateOrgId
  while (currentId != null && !visited.has(currentId)) {
    if (currentId === targetOrgId) return true
    visited.add(currentId)
    const unit = unitMap.get(currentId)
    if (!unit || unit.kind !== 'ORG') break
    currentId = unit.parentId
  }
  return false
}

export function hasRuleCondition(
  rule: Pick<ProjectRuleDraft, 'orgId' | 'positionId' | 'teamId'>,
): boolean {
  return rule.orgId != null || rule.positionId != null || rule.teamId != null
}

/**
 * 判断单个人员是否命中自动授权规则：
 * - 仅匹配在职/启用状态人员
 * - 组织、岗位、团队条件需同时满足
 * - 同时指定组织与岗位时，必须在同一条任职记录（appointment）上同时满足
 */
export function matchesAutoGrantRule(
  person: ProjectDirectoryPerson,
  rule: Pick<ProjectRuleDraft, 'orgId' | 'positionId' | 'teamId' | 'includeChildren'>,
  unitsOrMap: ProjectDirectoryUnit[] | Map<number, ProjectDirectoryUnit>,
): boolean {
  if (!isPersonActive(person)) return false
  if (!hasRuleCondition(rule)) return false

  if (rule.teamId != null) {
    const teamIds = Array.isArray(person.teamIds) ? person.teamIds : []
    if (!teamIds.includes(rule.teamId)) return false
  }

  if (rule.orgId == null && rule.positionId == null) {
    return true
  }

  const unitMap = unitsOrMap instanceof Map ? unitsOrMap : buildUnitMap(unitsOrMap)
  const appointments = Array.isArray(person.appointments) ? person.appointments : []

  return appointments.some((appointment) => {
    const orgMatched = rule.orgId == null
      ? true
      : rule.includeChildren
        ? isOrgInSubtree(appointment.orgId, rule.orgId, unitMap)
        : appointment.orgId === rule.orgId
    const positionMatched = rule.positionId == null
      ? true
      : appointment.positionId === rule.positionId
    return orgMatched && positionMatched
  })
}

export function computeRuleMatchedPeople(
  people: ProjectDirectoryPerson[],
  units: ProjectDirectoryUnit[],
  rule: Pick<ProjectRuleDraft, 'orgId' | 'positionId' | 'teamId' | 'includeChildren'>,
): ProjectDirectoryPerson[] {
  if (!hasRuleCondition(rule)) return []
  const unitMap = buildUnitMap(units)
  return people.filter((person) => matchesAutoGrantRule(person, rule, unitMap))
}

export function resolveRuleMatchedPeople(
  rule: ProjectAutoGrantRule,
  people: ProjectDirectoryPerson[],
  units: ProjectDirectoryUnit[],
): ProjectDirectoryPerson[] {
  if (Array.isArray(rule.matchedIds)) {
    const peopleMap = new Map(people.map((person) => [person.id, person]))
    return rule.matchedIds
      .map((id) => peopleMap.get(id))
      .filter((person): person is ProjectDirectoryPerson => Boolean(person))
  }
  return computeRuleMatchedPeople(people, units, rule)
}

export function formatRuleCondition(
  rule: Pick<ProjectRuleDraft, 'orgId' | 'positionId' | 'teamId' | 'includeChildren'>,
  unitsOrMap: ProjectDirectoryUnit[] | Map<number, ProjectDirectoryUnit>,
): string {
  const unitMap = unitsOrMap instanceof Map ? unitsOrMap : buildUnitMap(unitsOrMap)
  const segments: string[] = []

  if (rule.orgId != null) {
    const orgName = unitMap.get(rule.orgId)?.name ?? `组织 #${rule.orgId}`
    segments.push(`${orgName}${rule.includeChildren ? '（含下级）' : '（仅本级）'}`)
  }
  if (rule.positionId != null) {
    const positionName = unitMap.get(rule.positionId)?.name ?? `岗位 #${rule.positionId}`
    segments.push(positionName)
  }
  if (rule.teamId != null) {
    const teamName = unitMap.get(rule.teamId)?.name ?? `团队 #${rule.teamId}`
    segments.push(`团队：${teamName}`)
  }

  return segments.join(' ＋ ') || '未设置条件'
}

export function resolveRuleState(
  rule: Pick<ProjectAutoGrantRule, 'enabled' | 'expiresAt'>,
  now: Date = new Date(),
): RuleLifecycleState {
  if (!rule.enabled) {
    return { code: 'DISABLED', label: '已停用', tagType: 'info' }
  }
  if (isDateTimeExpired(rule.expiresAt, now)) {
    return { code: 'EXPIRED', label: '已过期', tagType: 'warning' }
  }
  return { code: 'ACTIVE', label: '生效中', tagType: 'success' }
}

export function formatPersonAppointments(
  person: ProjectDirectoryPerson | undefined,
  unitMap: Map<number, ProjectDirectoryUnit>,
): string[] {
  if (!person || !Array.isArray(person.appointments) || !person.appointments.length) {
    return []
  }
  return person.appointments.map((appointment) => {
    const orgName = unitMap.get(appointment.orgId)?.name ?? `组织 #${appointment.orgId}`
    if (appointment.positionId == null) return orgName
    const posName = unitMap.get(appointment.positionId)?.name ?? `岗位 #${appointment.positionId}`
    return `${orgName} · ${posName}`
  })
}

export function formatPersonTeams(
  person: ProjectDirectoryPerson | undefined,
  unitMap: Map<number, ProjectDirectoryUnit>,
): string[] {
  if (!person || !Array.isArray(person.teamIds) || !person.teamIds.length) {
    return []
  }
  return person.teamIds.map((teamId) => unitMap.get(teamId)?.name ?? `团队 #${teamId}`)
}

export function formatGrantSourceLabel(source: string): string {
  if (!source || source === DIRECT_GRANT_SOURCE) return '直接授权'
  return `规则：${source}`
}

export function resolveRoleName(
  roleCode: string,
  roles: ProjectGrantableRole[],
  fallbackName?: string,
): string {
  if (fallbackName) return fallbackName
  const matched = roles.find((role) => role.code === roleCode)
  if (matched) return matched.name
  if (roleCode === PROJECT_ADMIN_ROLE_CODE) return '项目管理员'
  return roleCode
}

export function resolveMemberAccessState(
  member: ProjectMemberRecord,
  person: ProjectDirectoryPerson | undefined,
  now: Date = new Date(),
): MemberAccessState {
  if (person && !isPersonActive(person)) {
    return {
      code: 'INACTIVE',
      label: formatPersonStatusLabel(person.status),
      tagType: 'danger',
    }
  }
  if (member.suspended) {
    return {
      code: 'SUSPENDED',
      label: '已暂停',
      tagType: 'warning',
    }
  }
  const hasValidGrant = member.grants.some((grant) => !isDateTimeExpired(grant.expiresAt, now))
  if (!hasValidGrant) {
    return {
      code: 'EXPIRED',
      label: member.grants.length > 0 ? '已过期' : '无有效角色',
      tagType: 'info',
    }
  }
  return {
    code: 'ACTIVE',
    label: '生效中',
    tagType: 'success',
  }
}

export function buildMemberViewRows(
  detail: ProjectMembersDetail,
  now: Date = new Date(),
): ProjectMemberViewRow[] {
  const peopleMap = new Map(detail.people.map((person) => [person.id, person]))
  const unitMap = buildUnitMap(detail.units)

  return detail.members.map((member) => {
    const person = peopleMap.get(member.userId)
    return {
      userId: member.userId,
      person,
      displayName: person?.name || `用户 #${member.userId}`,
      username: person?.username || String(member.userId),
      personActive: person ? isPersonActive(person) : true,
      personStatusLabel: person ? formatPersonStatusLabel(person.status) : '未知状态',
      appointmentsText: formatPersonAppointments(person, unitMap),
      teamsText: formatPersonTeams(person, unitMap),
      grants: member.grants ?? [],
      suspended: Boolean(member.suspended),
      accessState: resolveMemberAccessState(member, person, now),
    }
  })
}

/**
 * 构造 RULE 变更载荷：新建规则时严格省略 id，不携带 matchedIds，时间规范化为本地 yyyy-MM-ddTHH:mm:ss。
 */
export function buildRulePayload(
  draft: ProjectRuleDraft,
  editingId?: number | null,
): ProjectRulePayload {
  const payload: ProjectRulePayload = {
    name: draft.name.trim(),
    orgId: draft.orgId ?? null,
    positionId: draft.positionId ?? null,
    teamId: draft.teamId ?? null,
    includeChildren: draft.orgId != null ? Boolean(draft.includeChildren) : false,
    roleCode: draft.roleCode,
    expiresAt: normalizeLocalDateTime(draft.expiresAt),
    enabled: Boolean(draft.enabled),
  }
  if (editingId != null && editingId > 0) {
    payload.id = editingId
  }
  return payload
}
