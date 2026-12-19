import { describe, expect, it } from 'vitest'
import type { PlatformUserRoleGrant } from '@/api/platformAuth'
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
    toolCount: 4,
    status: 'scanned',
  },
  {
    id: 20,
    name: '合同管理系统',
    projectCode: 'contract',
    baseUrl: 'http://contract.local',
    contextPath: '/',
    toolCount: 6,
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

  it('never silently drops unknown projects and preserves all existing grants during round-trip', () => {
    const grants: PlatformUserRoleGrant[] = [
      { roleId: 3, roleCode: 'MANAGER', roleName: '管理人员', scopeType: 'PROJECT', scopeValue: 'erp' },
      { roleId: 3, roleCode: 'MANAGER', roleName: '管理人员', scopeType: 'PROJECT', scopeValue: 'legacy_oa' },
      { roleId: 3, roleCode: 'MANAGER', roleName: '管理人员', scopeType: 'PROJECT', scopeValue: '9999' },
      { roleId: 9, roleCode: 'CUSTOM_AUDIT', roleName: '审计角色', scopeType: 'WORKSPACE', scopeValue: 'ws_finance' },
      { roleId: 5, roleCode: 'DEVELOPER', roleName: '开发人员', scopeType: 'GLOBAL', scopeValue: '*' },
      { roleId: 5, roleCode: 'DEVELOPER', roleName: '开发人员', scopeType: 'PROJECT', scopeValue: 'contract' },
    ]

    const rows = grantsToEditorRows(grants, projects)
    expect(rows).toHaveLength(3)

    const managerRow = rows.find((item) => item.roleId === 3)!
    expect(managerRow.scopeType).toBe('PROJECT')
    // Non-empty projectIds passes parent non-empty validation even if only unknown projects exist
    expect(managerRow.projectIds).toHaveLength(3)
    expect(knownProjectIdsOfRow(managerRow)).toEqual([10])
    expect(unknownProjectEntriesOfRow(managerRow).map((u) => u.scopeValue)).toEqual(['legacy_oa', '9999'])

    // Switching role or updating known projects keeps unknown projects intact
    let updatedManager = applyRoleSelectionToGrantRow(managerRow, {
      id: 8,
      roleCode: 'CUSTOM_MANAGER',
      roleName: '自定义主管',
    })
    updatedManager = updateRowKnownProjects(updatedManager, [10, 20], projects)

    const commands = editorRowsToCommands(
      rows.map((item) => (item.roleId === 3 ? updatedManager : item)),
      projects,
    )

    expect(commands).toEqual([
      { roleId: 8, scopeType: 'PROJECT', scopeValue: 'erp' },
      { roleId: 8, scopeType: 'PROJECT', scopeValue: 'contract' },
      { roleId: 8, scopeType: 'PROJECT', scopeValue: 'legacy_oa' },
      { roleId: 8, scopeType: 'PROJECT', scopeValue: '9999' },
      { roleId: 9, scopeType: 'WORKSPACE', scopeValue: 'ws_finance' },
      { roleId: 5, scopeType: 'GLOBAL', scopeValue: '*' },
      { roleId: 5, scopeType: 'PROJECT', scopeValue: 'contract' },
    ])

    // Even if project catalog is empty at save time, cached known + unknown project scopes remain intact
    expect(editorRowsToCommands([updatedManager], [])).toEqual([
      { roleId: 8, scopeType: 'PROJECT', scopeValue: 'erp' },
      { roleId: 8, scopeType: 'PROJECT', scopeValue: 'contract' },
      { roleId: 8, scopeType: 'PROJECT', scopeValue: 'legacy_oa' },
      { roleId: 8, scopeType: 'PROJECT', scopeValue: '9999' },
    ])

    // Explicit removal of an unknown project works cleanly
    const unknownEntry = unknownProjectEntriesOfRow(updatedManager)[0]
    const afterRemove = removeRowUnknownProject(updatedManager, unknownEntry.placeholderId)
    expect(unknownProjectEntriesOfRow(afterRemove).map((u) => u.scopeValue)).toEqual(['9999'])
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
