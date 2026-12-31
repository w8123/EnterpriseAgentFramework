import { describe, expect, it } from 'vitest'
import type { ScanProject } from '@/types/scanProject'
import {
  applyRoleSelectionToGrantRow,
  applyScopeSelectionToGrantRow,
  createEmptyGrantEditorRow,
  editorRowsToCommands,
  grantsToEditorRows,
  groupGrantsForDisplay,
  isBuiltInSystemRole,
  isReservedSystemRoleCode,
  knownProjectIdsOfRow,
  removeRowUnknownProject,
  resolveRoleScopePolicy,
  resolveScopeValueToProjectId,
  roleScopePolicyLabel,
  unknownProjectEntriesOfRow,
  updateRowKnownProjects,
} from './platformUserGrants'

const projects: ScanProject[] = [
  {
    id: 10,
    name: '集团 ERP',
    projectCode: 'erp',
    baseUrl: 'http://erp.local',
    contextPath: '/',
    apiCount: 4,
    status: 'scanned',
  },
  {
    id: 20,
    name: '合同管理系统',
    projectCode: 'contract',
    baseUrl: 'http://contract.local',
    contextPath: '/',
    apiCount: 6,
    status: 'scanned',
  },
]

describe('platformUserGrants role scope rules and grant preservation', () => {
  it('enforces built-in role scope policies including reserved PROJECT_ADMIN and PLATFORM_ADMIN', () => {
    expect(resolveRoleScopePolicy('PLATFORM_ADMIN')).toBe('GLOBAL_ONLY')
    expect(roleScopePolicyLabel('PLATFORM_ADMIN')).toBe('仅平台全局')
    expect(isBuiltInSystemRole({ roleCode: 'PLATFORM_ADMIN', roleKind: 'SYSTEM' })).toBe(true)

    expect(resolveRoleScopePolicy('PROJECT_ADMIN')).toBe('PROJECT_ONLY')
    expect(resolveRoleScopePolicy('project_admin')).toBe('PROJECT_ONLY')
    expect(resolveRoleScopePolicy('PROJECT_EDITOR')).toBe('PROJECT_ONLY')
    expect(resolveRoleScopePolicy('PROJECT_VIEWER')).toBe('PROJECT_ONLY')
    expect(roleScopePolicyLabel('PROJECT_ADMIN')).toBe('仅项目范围')
    expect(isReservedSystemRoleCode('PROJECT_ADMIN')).toBe(true)
    expect(isBuiltInSystemRole({ roleCode: 'PROJECT_ADMIN', roleKind: 'CUSTOM' })).toBe(true)

    expect(resolveRoleScopePolicy('DEVELOPER')).toBe('FLEXIBLE')
    expect(resolveRoleScopePolicy('MANAGER')).toBe('FLEXIBLE')
    expect(resolveRoleScopePolicy('DATA_ANALYST')).toBe('FLEXIBLE')
    expect(isBuiltInSystemRole({ roleCode: 'DATA_ANALYST', roleKind: 'CUSTOM' })).toBe(false)
  })

  it('defaults new grants to PROJECT and preserves projects across custom, manager and project_admin switches', () => {
    let row = createEmptyGrantEditorRow()
    expect(row.scopeType).toBe('PROJECT')

    row = updateRowKnownProjects(row, [10, 20], projects)
    row = applyRoleSelectionToGrantRow(row, { id: 2, roleCode: 'DEVELOPER', roleName: '开发人员' })
    expect(row.scopeType).toBe('PROJECT')
    expect(row.projectIds).toEqual([10, 20])

    // Switching to MANAGER or CUSTOM must NOT promote to GLOBAL or drop selected projects
    row = applyRoleSelectionToGrantRow(row, { id: 3, roleCode: 'MANAGER', roleName: '管理人员' })
    expect(row.scopeType).toBe('PROJECT')
    expect(row.projectIds).toEqual([10, 20])

    row = applyRoleSelectionToGrantRow(row, { id: 8, roleCode: 'DATA_ANALYST', roleName: '数据分析师' })
    expect(row.scopeType).toBe('PROJECT')
    expect(row.projectIds).toEqual([10, 20])

    row = applyRoleSelectionToGrantRow(row, { id: 4, roleCode: 'PROJECT_ADMIN', roleName: '项目管理员' })
    expect(row.scopeType).toBe('PROJECT')
    expect(row.projectIds).toEqual([10, 20])

    // PROJECT_ADMIN rejects GLOBAL scope switch
    const blockedGlobal = applyScopeSelectionToGrantRow(row, 'GLOBAL', 'PROJECT_ADMIN')
    expect(blockedGlobal.scopeType).toBe('PROJECT')
    expect(blockedGlobal.projectIds).toEqual([10, 20])
  })

  it('forces GLOBAL only for PLATFORM_ADMIN and restores PROJECT selection if switched back unless GLOBAL was explicit', () => {
    let row = updateRowKnownProjects(createEmptyGrantEditorRow(), [10], projects)
    row = applyRoleSelectionToGrantRow(row, { id: 2, roleCode: 'DEVELOPER', roleName: '开发人员' })

    // Selecting PLATFORM_ADMIN forces GLOBAL without marking explicitGlobal
    row = applyRoleSelectionToGrantRow(row, { id: 1, roleCode: 'PLATFORM_ADMIN', roleName: '平台管理员' })
    expect(row.scopeType).toBe('GLOBAL')
    expect(row.explicitGlobal).toBe(false)
    expect(applyScopeSelectionToGrantRow(row, 'PROJECT', 'PLATFORM_ADMIN').scopeType).toBe('GLOBAL')

    // Changing from PLATFORM_ADMIN to MANAGER returns to PROJECT and restores project [10]
    row = applyRoleSelectionToGrantRow(row, { id: 3, roleCode: 'MANAGER', roleName: '管理人员' })
    expect(row.scopeType).toBe('PROJECT')
    expect(row.projectIds).toEqual([10])

    // Explicit GLOBAL selection is kept across FLEXIBLE roles, but cleared when switching to PROJECT_ADMIN
    row = applyScopeSelectionToGrantRow(row, 'GLOBAL', 'MANAGER')
    expect(row.scopeType).toBe('GLOBAL')
    expect(row.explicitGlobal).toBe(true)

    row = applyRoleSelectionToGrantRow(row, { id: 8, roleCode: 'CUSTOM_OPS', roleName: '运营专员' })
    expect(row.scopeType).toBe('GLOBAL')
    expect(row.explicitGlobal).toBe(true)

    row = applyRoleSelectionToGrantRow(row, { id: 4, roleCode: 'PROJECT_ADMIN', roleName: '项目管理员' })
    expect(row.scopeType).toBe('PROJECT')
    expect(row.explicitGlobal).toBe(false)
    expect(row.projectIds).toEqual([10])
  })

  it('keeps multiple distinct projects editable and retains unknown codes only on the same role', () => {
    const grants = ['erp', 'legacy_oa', '9999'].map(scopeValue => ({ roleId: 3, scopeType: 'PROJECT', scopeValue }))
    const rows = grantsToEditorRows(grants, projects)
    expect(rows).toHaveLength(1)
    const [row] = rows
    expect(row.preservedGrants).toBeUndefined()
    expect(knownProjectIdsOfRow(row)).toEqual([10])
    expect(unknownProjectEntriesOfRow(row).map(entry => entry.scopeValue)).toEqual(['legacy_oa', '9999'])
    expect(editorRowsToCommands(rows, [])).toEqual(grants)
    const updated = updateRowKnownProjects(row, [10, 20], projects)
    expect(editorRowsToCommands([updated], [])).toEqual([
      grants[0], { ...grants[0], scopeValue: 'contract' }, grants[1], grants[2],
    ])
    let changed = applyRoleSelectionToGrantRow(updated, { id: 8, roleCode: 'CUSTOM_MANAGER' })
    expect(() => editorRowsToCommands([changed], projects)).toThrow('移除')
    for (const entry of unknownProjectEntriesOfRow(changed)) changed = removeRowUnknownProject(changed, entry.placeholderId)
    expect(editorRowsToCommands([changed], projects)).toEqual([
      { roleId: 8, scopeType: 'PROJECT', scopeValue: 'erp' },
      { roleId: 8, scopeType: 'PROJECT', scopeValue: 'contract' },
    ])
  })

  it.each([
    [['WORKSPACE', 'ws_finance']],
    [['GLOBAL', '*'], ['PROJECT', 'erp']],
    [['PROJECT', 'erp'], ['PROJECT', 'erp']],
    [['PROJECT', 'erp'], ['INDEPENDENT', '*']],
    [['GLOBAL', '']],
    [['PROJECT', '*']],
    [['', '']],
  ].map(scopes => ({ scopes })))('keeps all raw scopes and blocks saving conflicts $scopes', ({ scopes }) => {
    const original = scopes.map(([scopeType, scopeValue]) => ({ scopeType, scopeValue }))
    const rows = grantsToEditorRows(original.map(grant => ({ roleId: 9, ...grant })), projects)
    expect(rows).toHaveLength(1)
    expect(rows[0].preservedGrants).toEqual(original)
    expect(applyScopeSelectionToGrantRow(rows[0], 'GLOBAL')).toBe(rows[0])
    expect(applyRoleSelectionToGrantRow(rows[0], { id: 8 })).toBe(rows[0])
    expect(() => editorRowsToCommands(rows, projects)).toThrow('冲突')
    expect(editorRowsToCommands([], projects)).toEqual([])
  })

  it('does not promote missing scopes or accept duplicate commands from separate rows', () => {
    const missing = [{ roleId: 3, scopeType: '', scopeValue: '*' }]
    expect(groupGrantsForDisplay(missing, projects)[0].scopeType).not.toBe('GLOBAL')
    expect(() => editorRowsToCommands(grantsToEditorRows(missing, projects), projects)).toThrow()
    const row = { ...createEmptyGrantEditorRow(), roleId: 3, projectIds: [10] }
    expect(() => editorRowsToCommands([row, row], projects)).toThrow('重复')
    expect(() => editorRowsToCommands([row, applyScopeSelectionToGrantRow(row, 'GLOBAL')], projects)).toThrow('一种')
  })

  it('never matches a numeric project code by id and round-trips unresolved grants unchanged', () => {
    const grant = { roleId: 3, scopeType: 'PROJECT', scopeValue: '10' }
    const rows = grantsToEditorRows([grant], projects)
    expect(knownProjectIdsOfRow(rows[0])).toEqual([])
    expect(unknownProjectEntriesOfRow(rows[0])).toEqual([{ placeholderId: -1, scopeValue: '10' }])
    expect(groupGrantsForDisplay([grant], projects)[0].scopeSummary).toBe('10')
    expect(editorRowsToCommands(rows, projects)).toEqual([grant])
    const exact = { ...projects[1], projectCode: '10' }
    expect(resolveScopeValueToProjectId('10', [projects[0], exact])).toBe(exact.id)
    expect(resolveScopeValueToProjectId('010', [exact, projects[0]])).toBeNull()
    const resolved = grantsToEditorRows([grant], [exact])
    expect(editorRowsToCommands(resolved, projects)).toEqual([grant])
    const edited = updateRowKnownProjects(resolved[0], [exact.id, 10], projects)
    expect(editorRowsToCommands([edited], projects)).toEqual([grant, { ...grant, scopeValue: 'erp' }])
  })

  it('never fabricates a scope from a selected id when the directory lacks its code', () => {
    const row = { ...createEmptyGrantEditorRow(), roleId: 3, projectIds: [10] }
    expect(() => editorRowsToCommands([row], [])).toThrow()
    expect(() => editorRowsToCommands([row], [{ ...projects[0], projectCode: null }])).toThrow()
  })

  it('formats display summaries including unknown project codes', () => {
    const summary = groupGrantsForDisplay(
      [
        { roleId: 4, roleCode: 'PROJECT_ADMIN', roleName: '项目管理员', scopeType: 'PROJECT', scopeValue: 'erp' },
        { roleId: 4, roleCode: 'PROJECT_ADMIN', roleName: '项目管理员', scopeType: 'PROJECT', scopeValue: 'unlisted_proj' },
      ],
      projects,
    )
    expect(summary).toEqual([
      {
        roleId: 4,
        roleCode: 'PROJECT_ADMIN',
        roleName: '项目管理员',
        scopeType: 'PROJECT',
        scopeSummary: '集团 ERP、unlisted_proj',
      },
    ])
  })
})
