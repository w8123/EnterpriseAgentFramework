import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'
import { filterSidebarMenu, sidebarMenu, type SidebarEntry } from '@/components/common/sidebarMenu'
import {
  availableSidebarWorkspaces,
  defaultSidebarWorkspace,
  findSidebarWorkspace,
  mySidebarWorkspace,
  resolveWorkspaceForMenu,
  sidebarWorkspaces,
} from '@/components/common/sidebarWorkspaces'

/** 从初始化 SQL 读取内置角色的权限，保证种子与侧栏一致。 */
function seededRolePermissions(): Record<string, string[]> {
  const sql = readFileSync(resolve(__dirname, '../../../sql/initV2.sql'), 'utf-8')
  const result: Record<string, string[]> = {}
  const pattern = /WHERE r\.role_code = '([A-Z_]+)'\s+AND p\.permission_code IN \(([^)]*)\);/g
  for (const match of sql.matchAll(pattern)) {
    result[match[1]] = [...match[2].matchAll(/'([^']+)'/g)].map((code) => code[1])
  }
  const codes = (part: string) => [...part.matchAll(/'([^']+)'/g)].map(match => match[1])
  const projectGrants = sql.slice(sql.indexOf("WHERE r.role_kind='SYSTEM' AND ("))
  const clauses = /r\.role_code\s*(?:IN\s*\(([^)]*)\)|=\s*('[A-Z_]+'))\s*AND p\.permission_code\s*(?:IN\s*\(([^)]*)\)|=\s*('[a-z:]+'))/g
  for (const match of projectGrants.matchAll(clauses)) {
    for (const role of codes(match[1] || match[2])) {
      result[role] = [...new Set([...(result[role] ?? []), ...codes(match[3] || match[4])])]
    }
  }
  result.PLATFORM_ADMIN = ['*']
  return result
}

function visibleLabels(entries: SidebarEntry[]): string[] {
  return entries.flatMap((entry) => {
    if (entry.kind === 'group') return []
    return entry.children ? entry.children.map((child) => child.label) : [entry.label]
  })
}

const roles = seededRolePermissions()

describe('built-in role navigation', () => {
  it('keeps model catalog access separate from employee usage and audit records', () => {
    expect(visibleLabels(filterSidebarMenu(sidebarMenu, ['model:read']))).not.toContain('AI 使用情况')
    expect(visibleLabels(filterSidebarMenu(sidebarMenu, ['runops:read']))).toContain('AI 使用情况')
  })

  it('seeds three platform roles and three project roles', () => {
    expect(Object.keys(roles).sort()).toEqual(['DEVELOPER', 'MANAGER', 'PLATFORM_ADMIN', 'PROJECT_ADMIN', 'PROJECT_EDITOR', 'PROJECT_VIEWER'])
  })

  it('lets developers build agents end to end with embed access but not govern employees or the platform', () => {
    const labels = visibleLabels(filterSidebarMenu(sidebarMenu, roles.DEVELOPER))
    expect(labels).toEqual(expect.arrayContaining([
      '项目管理', 'Workflow', 'Agent', 'Skill', '提示词库', 'API 市场', '插件中心', '知识库', 'MCP 开放', 'A2A 互联中心', 'AI 使用情况',
    ]))
    for (const hidden of ['组织与人员', '调用权限', '业务身份关联', '运行时用户映射']) {
      expect(labels).not.toContain(hidden)
    }
    for (const code of ['embed:read', 'embed:manage', 'agent:write', 'agent:publish', 'workflow:write', 'workflow:publish', 'skill:import', 'skill:review', 'skill:publish', 'knowledge:write', 'mcp-hub:publication:manage', 'a2a-hub:publication:manage']) {
      expect(roles.DEVELOPER).toContain(code)
    }
    expect(roles.DEVELOPER).not.toContain('mcp-hub:write-approval:manage')
    expect(roles.DEVELOPER).not.toContain('tool-acl:manage')
    expect(roles.DEVELOPER).not.toContain('skill:script:approve')
    expect(roles.MANAGER).not.toContain('skill:script:approve')
  })

  it('gives managers operations and governance work without platform account administration', () => {
    const labels = visibleLabels(filterSidebarMenu(sidebarMenu, roles.MANAGER))
    expect(labels).toEqual(expect.arrayContaining([
      'AI 使用情况', '运行中心', '自动化中心', 'MCP 开放', 'Workflow', 'Agent', 'Skill', '知识库', '业务身份关联', '调用权限',
    ]))
    for (const hidden of ['组织与人员', '身份接入', '跨域数据擦除']) {
      expect(labels).not.toContain(hidden)
    }
    for (const code of ['mcp-hub:employee-connection:manage', 'mcp-hub:write-approval:manage', 'agent:publish', 'skill:review', 'skill:publish', 'tool-acl:manage', 'identity:business-user:manage']) {
      expect(roles.MANAGER).toContain(code)
    }
  })

  it('leaves accounts without roles only the overview entry in the raw menu', () => {
    expect(visibleLabels(filterSidebarMenu(sidebarMenu, []))).toEqual(['概览'])
  })
})

describe('role workspaces', () => {
  function workspaceLabels(key: string, permissions: string[]): string[] {
    return visibleLabels(filterSidebarMenu(findSidebarWorkspace(key)!.menu, permissions))
  }

  it('gives each built-in role its own workspace, preserves custom-role access, and gives platform admins all workspaces', () => {
    expect(availableSidebarWorkspaces(['DEVELOPER'], roles.DEVELOPER).map(w => w.key)).toEqual(['developer', 'my'])
    expect(availableSidebarWorkspaces(['DEVELOPER', 'MANAGER'], roles.MANAGER).map(w => w.key)).toEqual(['developer', 'manager', 'my'])
    expect(availableSidebarWorkspaces(['DEVELOPER', 'COMPLIANCE_OFFICER'], [...roles.DEVELOPER, 'context:memory:erasure:manage']).map(w => w.key)).toEqual(['developer', 'all', 'my'])
    expect(availableSidebarWorkspaces(['PLATFORM_ADMIN'], ['*']).map(w => w.key)).toEqual(['developer', 'manager', 'project', 'admin', 'my'])
    expect(availableSidebarWorkspaces(['CUSTOM_ROLE'], ['knowledge:read']).map(w => w.key)).toEqual(['all', 'my'])
    expect(availableSidebarWorkspaces([], []).map(w => w.key)).toEqual(['my'])
    expect(defaultSidebarWorkspace(['PLATFORM_ADMIN'], ['*']).key).toBe('admin')
    expect(defaultSidebarWorkspace(['MANAGER', 'DEVELOPER'], roles.MANAGER).key).toBe('developer')
    expect(defaultSidebarWorkspace([], []).key).toBe('my')
  })

  it('opens the project workspace with full project AI assets and reserves membership management for project admins', () => {
    for (const code of ['PROJECT_ADMIN', 'PROJECT_EDITOR', 'PROJECT_VIEWER']) {
      expect(defaultSidebarWorkspace([code], roles[code]).key).toBe('project')
      const labels = workspaceLabels('project', roles[code])
      expect(labels).toEqual(expect.arrayContaining(['项目管理', 'Agent', 'Workflow', '流程改进', '提示词库', 'Skill', '知识库']))
      expect(labels.includes('项目成员')).toBe(code === 'PROJECT_ADMIN')
      expect(labels).not.toContain('组织与人员')
    }
    expect(availableSidebarWorkspaces(['PROJECT_EDITOR', 'PROJECT_ADMIN'], roles.PROJECT_ADMIN).map(w => w.key)).toEqual(['project', 'my'])
    expect(availableSidebarWorkspaces(['PROJECT_VIEWER', 'CUSTOM'], ['knowledge:read']).map(w => w.key)).toEqual(['project', 'all', 'my'])
  })

  it('shows each role its coherent menu without misleading renames or hijacking admin workspace', () => {
    expect(workspaceLabels('developer', roles.DEVELOPER)).toEqual([
      '概览', '平台 AI 接入', '项目管理', 'Agent', 'Workflow', '流程改进', '提示词库', 'Skill', 'API 市场', '知识库', '插件中心', 'MCP 开放', 'A2A 互联中心', '模型中心',
    ])
    expect(workspaceLabels('manager', roles.MANAGER)).toEqual([
      '概览', '平台 AI 接入', '流程改进', 'AI 使用情况', 'MCP 开放', '运行中心', '自动化中心', 'Agent', 'Workflow', '提示词库', 'Skill', 'API 市场', '知识库', '业务身份关联', '调用权限',
    ])
    const fullLabels = visibleLabels(filterSidebarMenu(sidebarMenu, ['*']))
    fullLabels.splice(fullLabels.indexOf('概览') + 1, 0, '平台 AI 接入')
    expect(workspaceLabels('admin', roles.PLATFORM_ADMIN)).toEqual([
      ...fullLabels,
      '我的工作台', '我的对话', '文档工作台', '我的记忆',
    ])
  })

  it('keeps every workspace entry reachable from the admin full menu without forcing workspace switches', () => {
    const fullMenu = new Set(findSidebarWorkspace('admin')!.menu.flatMap(entry => (
      entry.kind === 'item' ? [entry.index, ...(entry.children ?? []).map(child => child.index)] : []
    )))
    expect(fullMenu.has('/settings/platform-users')).toBe(true)
    expect(fullMenu.has('/settings/project-members')).toBe(true)
    expect(fullMenu.has('/settings/business-users')).toBe(true)
    for (const workspace of [...sidebarWorkspaces, mySidebarWorkspace]) {
      for (const entry of workspace.menu) {
        if (entry.kind === 'item') expect(fullMenu.has(entry.index)).toBe(true)
      }
    }
  })

  it('keeps admin in admin workspace when opening business users while routing other roles to owning workspace', () => {
    const all = availableSidebarWorkspaces(['PLATFORM_ADMIN'])
    const admin = findSidebarWorkspace('admin')
    const developer = findSidebarWorkspace('developer')
    expect(resolveWorkspaceForMenu('/settings/business-users', admin, all, ['*'])?.key).toBe('admin')
    expect(resolveWorkspaceForMenu('/settings/business-users', developer, all, ['*'])?.key).toBe('manager')
    expect(resolveWorkspaceForMenu('/agent', admin, all, ['*'])?.key).toBe('admin')
    expect(resolveWorkspaceForMenu('/me', admin, all, ['*'])?.key).toBe('admin')
    expect(resolveWorkspaceForMenu('/usage', developer, all, ['*'])?.key).toBe('manager')
    expect(resolveWorkspaceForMenu('/settings/platform-users', developer, all, ['*'])?.key).toBe('admin')
    expect(resolveWorkspaceForMenu('/model/instances', developer, all, ['*'])?.key).toBe('developer')
    expect(resolveWorkspaceForMenu('/dashboard', findSidebarWorkspace('my'), all, ['*'])?.key).toBe('developer')
  })
})
