import { Document, ChatDotRound, House, Memo, Monitor } from '@element-plus/icons-vue'
import { filterSidebarMenu, sidebarMenu, type SidebarEntry } from './sidebarMenu'

export type SidebarWorkspaceKey = 'developer' | 'manager' | 'admin' | 'project' | 'all' | 'my'

export interface SidebarWorkspace {
  key: SidebarWorkspaceKey
  /** 拥有该内置角色即可进入此工作台；平台管理员可进入全部工作台。空表示不按角色给出。 */
  roleCode: string
  additionalRoles?: readonly string[]
  /** 切换到这个身份后打开的页面。 */
  home: string
  label: string
  description: string
  menu: SidebarEntry[]
  /** 跨工作台共享/借用的入口；已在当前工作台时保持不切，从其他工作台通过链接打开时优先切到把它当主业的工作台。 */
  referenceIndexes?: string[]
}

export const PLATFORM_ADMIN_ROLE = 'PLATFORM_ADMIN'
export const PLATFORM_AI_CONNECTIONS_PATH = '/me/ai-connections'
const myHomeEntry: SidebarEntry = { kind: 'item', index: '/me', label: '我的工作台', icon: House }
const myDocumentsEntry: SidebarEntry = { kind: 'item', index: '/me/documents', label: '文档工作台', icon: Document }
const aiConnectionsEntry: SidebarEntry = { kind: 'item', index: PLATFORM_AI_CONNECTIONS_PATH, label: '平台 AI 接入', icon: Monitor }
const myChatsEntry: SidebarEntry = { kind: 'item', index: '/me/conversations', label: '我的对话', icon: ChatDotRound }
const myMemoriesEntry: SidebarEntry = { kind: 'item', index: '/me/memories', label: '我的记忆', icon: Memo }

/** 完整菜单也提供个人平台 AI 接入入口，放在概览之后。 */
const fullWorkspaceMenu: SidebarEntry[] = sidebarMenu.flatMap(item =>
  item.kind === 'item' && item.index === '/dashboard' ? [item, aiConnectionsEntry] : [item],
)

/** 平台管理员额外展示个人体验入口，让新用户登录后无需切角色即可了解、体验和管理全部功能。 */
const adminPersonalMenuEntries: SidebarEntry[] = [
  myHomeEntry,
  myChatsEntry,
  myDocumentsEntry,
  myMemoriesEntry,
]

const adminWorkspaceMenu: SidebarEntry[] = [
  ...fullWorkspaceMenu,
  { kind: 'group', label: '个人空间' },
  ...adminPersonalMenuEntries,
]

/** 从完整菜单目录取入口；子菜单项提升为一级入口并沿用所属分组的图标。 */
function entry(index: string, label?: string): SidebarEntry {
  for (const candidate of sidebarMenu) {
    if (candidate.kind !== 'item') continue
    if (candidate.index === index) return label ? { ...candidate, label } : candidate
    const child = candidate.children?.find(leaf => leaf.index === index)
    if (child) {
      return {
        kind: 'item',
        index: child.index,
        label: label ?? child.label,
        icon: candidate.icon,
        requiredPermissions: [...(candidate.requiredPermissions ?? []), ...(child.requiredPermissions ?? [])],
        anyPermissions: child.anyPermissions ?? candidate.anyPermissions,
      }
    }
  }
  throw new Error(`sidebar entry ${index} is not in sidebarMenu`)
}

function group(label: string): SidebarEntry {
  return { kind: 'group', label }
}

/**
 * 按身份拆分的工作台菜单。切换工作台只改变菜单和概览视图，不改变权限：
 * 每个入口仍按当前账号的全部权限过滤，路由守卫和后端校验保持不变。
 */
export const sidebarWorkspaces: SidebarWorkspace[] = [
  {
    key: 'developer',
    home: '/dashboard',
    roleCode: 'DEVELOPER',
    label: '开发人员',
    description: '接入业务系统、开发 Agent 和 Workflow',
    menu: [
      entry('/dashboard'),
      aiConnectionsEntry,
      group('接入与能力'),
      entry('/registry/projects'),
      entry('/settings/project-members'),
      group('智能体开发'),
      entry('/agent'),
      entry('/workflows'),
      entry('/evolution'),
      entry('/prompts'),
      entry('/skills'),
      entry('/api-market'),
      entry('/knowledge'),
      group('集成与开放'),
      entry('/plugins'),
      entry('/mcp-hub'),
      entry('/a2a-hub'),
      group('平台资源'),
      entry('/model/instances'),
    ],
    referenceIndexes: ['/model/instances'],
  },
  {
    key: 'manager',
    home: '/dashboard',
    roleCode: 'MANAGER',
    label: '管理人员',
    description: '上线和运营智能体、查看员工 AI 使用情况、审批写操作',
    menu: [
      entry('/dashboard'),
      aiConnectionsEntry,
      group('使用与审批'),
      entry('/evolution'),
      entry('/usage'),
      entry('/mcp-hub'),
      entry('/run-center'),
      entry('/automations'),
      group('智能体'),
      entry('/agent'),
      entry('/workflows'),
      entry('/prompts'),
      entry('/skills'),
      entry('/api-market'),
      entry('/knowledge'),
      group('员工与权限'),
      entry('/settings/project-members'),
      entry('/settings/business-users'),
      entry('/settings/tool-acl'),
    ],
  },
  {
    key: 'project',
    home: '/registry/projects',
    roleCode: 'PROJECT_ADMIN',
    additionalRoles: ['PROJECT_EDITOR', 'PROJECT_VIEWER'],
    label: '项目工作台',
    description: '查看已授权的项目，按项目角色管理成员、开发和运行 AI 应用',
    menu: [
      group('我的项目'),
      entry('/registry/projects'),
      entry('/settings/project-members'),
      aiConnectionsEntry,
      group('项目资源'),
      entry('/agent'),
      entry('/workflows'),
      entry('/evolution'),
      entry('/prompts'),
      entry('/skills'),
      entry('/api-market'),
      entry('/knowledge'),
      entry('/run-center'),
    ],
  },
  {
    key: 'admin',
    home: '/dashboard',
    roleCode: PLATFORM_ADMIN_ROLE,
    label: '平台管理员',
    description: '全部功能：安装平台、管理账号、认证、模型与个人体验',
    menu: adminWorkspaceMenu,
    referenceIndexes: ['/me', '/me/documents', '/me/conversations', '/me/memories', '/settings/business-users'],
  },
]

/** 人人都有的「个人空间」：普通用户的个人落脚点，支持查看待办审批、文档工作台和个人记忆。 */
export const mySidebarWorkspace: SidebarWorkspace = {
  key: 'my',
  roleCode: '',
  home: '/me',
  label: '个人空间',
  description: '个人工作台：处理待办审批、使用文档工作台和管理个人记忆',
  menu: [
    myHomeEntry,
    myChatsEntry,
    myDocumentsEntry,
    aiConnectionsEntry,
    myMemoriesEntry,
  ],
}

/** 含有自定义角色的账号：按权限看完整菜单。 */
const customRoleWorkspace: SidebarWorkspace = {
  key: 'all',
  roleCode: '',
  home: '/dashboard',
  label: '全部功能',
  description: '按你的权限显示全部菜单',
  menu: fullWorkspaceMenu,
}

export function findSidebarWorkspace(key: unknown): SidebarWorkspace | undefined {
  return [...sidebarWorkspaces, customRoleWorkspace, mySidebarWorkspace].find(workspace => workspace.key === key)
}

/**
 * 账号能进入的工作台：按内置角色给出，平台管理员可进入全部；
 * 只有自定义角色，或内置非超管角色叠加了额外自定义角色时，同时给「全部功能」以防自定义权限菜单被吞没。
 */
export function availableSidebarWorkspaces(
  roles: readonly string[] = [],
  permissions: readonly string[] = [],
): SidebarWorkspace[] {
  const isAdmin = roles.includes(PLATFORM_ADMIN_ROLE)
  const builtIn = isAdmin
    ? sidebarWorkspaces
    : sidebarWorkspaces.filter(workspace =>
        roles.includes(workspace.roleCode) || workspace.additionalRoles?.some(role => roles.includes(role)),
      )
  const coveredRoles = new Set(builtIn.flatMap(workspace => [workspace.roleCode, ...(workspace.additionalRoles ?? [])]))
  const hasUncoveredCustomRole = !isAdmin && roles.some(role => Boolean(role) && !coveredRoles.has(role))
  const other = permissions.length && (!builtIn.length || hasUncoveredCustomRole) ? [customRoleWorkspace] : []
  return [...builtIn, ...other, mySidebarWorkspace]
}

/** 默认工作台：平台管理员进入完整菜单，其余按开发、管理的顺序取第一个；没有任何权限的账号进入「个人空间」。 */
export function defaultSidebarWorkspace(
  roles: readonly string[] = [],
  permissions: readonly string[] = [],
): SidebarWorkspace {
  if (roles.includes(PLATFORM_ADMIN_ROLE)) return findSidebarWorkspace('admin')!
  return availableSidebarWorkspaces(roles, permissions)[0]
}

export function workspaceMenuIndexes(entries: readonly SidebarEntry[]): Set<string> {
  const indexes = new Set<string>()
  for (const candidate of entries) {
    if (candidate.kind !== 'item') continue
    indexes.add(candidate.index)
    for (const child of candidate.children ?? []) indexes.add(child.index)
  }
  return indexes
}

/**
 * 页面不在当前工作台时，找到第一个能看到它的工作台。
 */
export function resolveWorkspaceForMenu(
  activeMenu: string,
  current: SidebarWorkspace | undefined,
  available: readonly SidebarWorkspace[],
  permissions: readonly string[],
): SidebarWorkspace | undefined {
  const contains = (workspace: SidebarWorkspace) => (
    workspaceMenuIndexes(filterSidebarMenu(workspace.menu, permissions)).has(activeMenu)
  )
  if (current && contains(current)) return current
  const candidates = available.filter(contains)
  return candidates.find(workspace => !workspace.referenceIndexes?.includes(activeMenu)) ?? candidates[0]
}

export function workspaceMenuGroup(menu: readonly SidebarEntry[], index: string): string | undefined {
  let group: string | undefined
  for (const entry of menu) {
    if (entry.kind === 'group') group = entry.label
    else if (entry.index === index || entry.children?.some(child => child.index === index)) return group
  }
}
