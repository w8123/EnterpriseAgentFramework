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
  it('seeds three platform roles and three project roles', () => {
    expect(Object.keys(roles).sort()).toEqual(['DEVELOPER', 'MANAGER', 'PLATFORM_ADMIN', 'PROJECT_ADMIN', 'PROJECT_EDITOR', 'PROJECT_VIEWER'])
  })

  it('lets developers build agents end to end but not govern employees or the platform', () => {
    const labels = visibleLabels(filterSidebarMenu(sidebarMenu, roles.DEVELOPER))
    expect(labels).toEqual(expect.arrayContaining([
      '项目管理', '业务能力', 'API 市场', 'Workflow', 'Agent', 'Skill', '知识库', 'MCP 开放', 'A2A 互联中心',
    ]))
    for (const hidden of ['组织与人员', '调用权限', '业务身份关联']) {
      expect(labels).not.toContain(hidden)
    }
    for (const code of ['agent:write', 'agent:publish', 'workflow:write', 'workflow:publish', 'skill:import', 'skill:review', 'skill:publish', 'knowledge:write', 'mcp-hub:publication:manage', 'a2a-hub:publication:manage']) {
      expect(roles.DEVELOPER).toContain(code)
    }
    expect(roles.DEVELOPER).not.toContain('mcp-hub:write-approval:manage')
    expect(roles.DEVELOPER).not.toContain('tool-acl:manage')
    // 沙箱脚本放行影响服务器安全，只留给平台管理员。
    expect(roles.DEVELOPER).not.toContain('skill:script:approve')
    expect(roles.MANAGER).not.toContain('skill:script:approve')
  })

  it('gives managers the former operator and manager work but no platform accounts', () => {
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

  it('leaves accounts without roles only the overview entry', () => {
    expect(visibleLabels(filterSidebarMenu(sidebarMenu, []))).toEqual(['概览'])
  })
})

describe('role workspaces', () => {
  function workspaceLabels(key: string, permissions: string[]): string[] {
    return visibleLabels(filterSidebarMenu(findSidebarWorkspace(key)!.menu, permissions))
  }

  it('gives each built-in role its own workspace and platform admins all of them', () => {
    expect(availableSidebarWorkspaces(['DEVELOPER'], roles.DEVELOPER).map(w => w.key)).toEqual(['developer', 'my'])
    expect(availableSidebarWorkspaces(['DEVELOPER', 'MANAGER'], roles.MANAGER).map(w => w.key)).toEqual(['developer', 'manager', 'my'])
    expect(availableSidebarWorkspaces(['PLATFORM_ADMIN'], ['*']).map(w => w.key)).toEqual(['developer', 'manager', 'project', 'admin', 'my'])
    expect(availableSidebarWorkspaces(['CUSTOM_ROLE'], ['knowledge:read']).map(w => w.key)).toEqual(['all', 'my'])
    expect(availableSidebarWorkspaces([], []).map(w => w.key)).toEqual(['my'])
    expect(defaultSidebarWorkspace(['PLATFORM_ADMIN'], ['*']).key).toBe('admin')
    expect(defaultSidebarWorkspace(['MANAGER', 'DEVELOPER'], roles.MANAGER).key).toBe('developer')
    expect(defaultSidebarWorkspace([], []).key).toBe('my')
  })

  it('opens the project workspace and reserves project membership management for admins', () => {
    for (const code of ['PROJECT_ADMIN', 'PROJECT_EDITOR', 'PROJECT_VIEWER']) {
      expect(defaultSidebarWorkspace([code], roles[code]).key).toBe('project')
      const labels = workspaceLabels('project', roles[code])
      expect(labels).toEqual(expect.arrayContaining(['项目管理', 'Agent', 'Workflow']))
      expect(labels.includes('项目成员')).toBe(code === 'PROJECT_ADMIN')
      expect(labels).not.toContain('组织与人员')
    }
    expect(availableSidebarWorkspaces(['PROJECT_EDITOR', 'PROJECT_ADMIN'], roles.PROJECT_ADMIN).map(w => w.key)).toEqual(['project', 'my'])
    expect(availableSidebarWorkspaces(['PROJECT_VIEWER', 'CUSTOM'], ['knowledge:read']).map(w => w.key)).toEqual(['project', 'all', 'my'])
  })

  it('shows each role only its own work and platform admins the full menu', () => {
    expect(workspaceLabels('developer', roles.DEVELOPER)).toEqual([
      '概览', 'AI 工具接入', '待办与审核', '项目管理', '业务能力', 'Agent', 'Workflow', '提示词库', 'Skill', '知识库', 'API 市场', '插件中心', 'MCP 开放', 'A2A 互联中心', '模型中心',
    ])
    expect(workspaceLabels('manager', roles.MANAGER)).toEqual([
      '概览', 'AI 工具接入', '待办与审核', '流程进化', 'AI 使用情况', '员工连接与审批', '运行中心', '自动化中心', 'Agent', 'Workflow', '提示词库', 'Skill', '知识库', '业务身份关联', '调用权限',
    ])
    const fullLabels = visibleLabels(filterSidebarMenu(sidebarMenu, ['*'])).filter(label => !['业务身份关联','运行时用户映射'].includes(label))
    fullLabels.splice(fullLabels.indexOf('概览') + 1, 0, 'AI 工具接入')
    expect(workspaceLabels('admin', roles.PLATFORM_ADMIN)).toEqual([
      ...fullLabels,
      '我的首页', '文档工作台', '待办与审核', '我的记忆',
    ])
  })

  it('keeps personal MCP approvals in the workspace where the connection was created', () => {
    for (const role of ['DEVELOPER', 'PROJECT_EDITOR', 'CUSTOM']) {
      const permissions = ['agent:read']
      const available = availableSidebarWorkspaces([role], permissions)
      const current = available[0]
      const indexes = filterSidebarMenu(current.menu, permissions).flatMap(e => e.kind === 'item' ? [e.index] : [])
      expect(indexes.filter(path => path === '/me/ai-approvals')).toHaveLength(1)
      expect(resolveWorkspaceForMenu('/me/ai-approvals', current, available, permissions)).toBe(current)
    }
  })

  it('keeps every workspace entry reachable from the full menu', () => {
    const fullMenu = new Set(findSidebarWorkspace('admin')!.menu.flatMap(entry => (
      entry.kind === 'item' ? [entry.index, ...(entry.children ?? []).map(child => child.index)] : []
    )))
    // 管理员从人员详情进入业务身份与映射，业务运营角色仍有只读目录入口。
    expect(fullMenu.has('/settings/platform-users')).toBe(true)
    expect(fullMenu.has('/settings/project-members')).toBe(true)
    expect(fullMenu.has('/settings/business-users')).toBe(false)
    for (const workspace of [...sidebarWorkspaces, mySidebarWorkspace]) {

      for (const entry of workspace.menu) {
        if (entry.kind === 'item' && entry.index !== '/settings/business-users') expect(fullMenu.has(entry.index)).toBe(true)
      }
    }
  })

  it('moves the sidebar to the workspace that owns a page opened from a link', () => {
    const all = availableSidebarWorkspaces(['PLATFORM_ADMIN'])
    const admin = findSidebarWorkspace('admin')
    const developer = findSidebarWorkspace('developer')
    expect(resolveWorkspaceForMenu('/agent', admin, all, ['*'])?.key).toBe('admin')
    expect(resolveWorkspaceForMenu('/me', admin, all, ['*'])?.key).toBe('admin')
    expect(resolveWorkspaceForMenu('/me/documents', admin, all, ['*'])?.key).toBe('admin')
    expect(resolveWorkspaceForMenu('/me/ai-approvals', admin, all, ['*'])?.key).toBe('admin')
    expect(resolveWorkspaceForMenu('/me/memories', admin, all, ['*'])?.key).toBe('admin')
    expect(resolveWorkspaceForMenu('/usage', developer, all, ['*'])?.key).toBe('manager')
    expect(resolveWorkspaceForMenu('/settings/platform-users', developer, all, ['*'])?.key).toBe('admin')
    expect(resolveWorkspaceForMenu('/model/instances', developer, all, ['*'])?.key).toBe('developer')
    expect(resolveWorkspaceForMenu('/me/memories', developer, all, ['*'])?.key).toBe('my')
    expect(resolveWorkspaceForMenu('/me/documents', developer, all, ['*'])?.key).toBe('my')
    expect(resolveWorkspaceForMenu('/dashboard', findSidebarWorkspace('my'), all, ['*'])?.key).toBe('developer')
    const both = availableSidebarWorkspaces(['DEVELOPER', 'MANAGER'])
    expect(resolveWorkspaceForMenu('/usage', both[0], both, [...roles.DEVELOPER, ...roles.MANAGER])?.key).toBe('manager')
  })
})
