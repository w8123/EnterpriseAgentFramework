import type { Component } from 'vue'
import {
  hasAllPlatformPermissions,
  hasPlatformPermission,
  PLATFORM_PERMISSION_ADMIN,
  PLATFORM_PERMISSION_AGENT_READ,
  PLATFORM_PERMISSION_AGENT_WRITE,
  PLATFORM_PERMISSION_WORKFLOW_WRITE,
  PLATFORM_PERMISSION_AUTOMATION_READ,
  PLATFORM_PERMISSION_A2A_HUB_READ,
  PLATFORM_PERMISSION_BUSINESS_USER_READ,
  PLATFORM_PERMISSION_KNOWLEDGE_READ,
  PLATFORM_PERMISSION_MCP_HUB_READ,
  PLATFORM_PERMISSION_MODEL_MANAGE,
  PLATFORM_PERMISSION_MODEL_READ,
  AI_USAGE_PERMISSIONS,
  PLATFORM_PERMISSION_SKILL_READ,
  PLATFORM_PERMISSION_TOOL_ACL_READ,
  PLATFORM_PERMISSION_MEMORY_ERASURE_MANAGE,
  PLATFORM_PERMISSION_READ,
  PLATFORM_PERMISSION_WORKFLOW_READ,
} from '@/auth/platformAccess'
import {
  Box,
  Coin,
  Collection,
  Connection,
  Shop,
  Cpu,
  DataAnalysis,
  Document,
  Flag,
  MagicStick,
  PieChart,
  Share,
  Clock,
  Timer,
  User,
} from '@element-plus/icons-vue'
import { RUN_CENTER_PERMISSIONS } from '@/views/runops/runCenterTabs'

export interface SidebarLeaf {
  index: string
  label: string
  requiredPermissions?: string[]
  anyPermissions?: string[]
}

export type SidebarEntry =
  | {
      kind: 'item'
      index: string
      label: string
      icon: Component
      children?: SidebarLeaf[]
      requiredPermissions?: string[]
      /** 只要具备其中一个权限就显示；用于内含多个按权限显示页签的入口。 */
      anyPermissions?: string[]
    }
  /** 面向用户任务的信息架构分组标题。 */
  | { kind: 'group'; label: string }

export const API_MARKET_PERMISSIONS = [
  PLATFORM_PERMISSION_READ, PLATFORM_PERMISSION_AGENT_READ, PLATFORM_PERMISSION_AGENT_WRITE,
  PLATFORM_PERMISSION_WORKFLOW_READ, PLATFORM_PERMISSION_WORKFLOW_WRITE,
]

export const PROMPT_REGISTRY_PERMISSIONS = [
  PLATFORM_PERMISSION_WORKFLOW_READ,
  PLATFORM_PERMISSION_AGENT_READ,
  PLATFORM_PERMISSION_READ,
]

/**
 * 全局主菜单结构。视觉由 AppSidebar 统一控制，这里只描述导航语义。
 */
export const sidebarMenu: SidebarEntry[] = [
  { kind: 'group', label: '智能化改造' },
  { kind: 'item', index: '/dashboard', label: '概览', icon: DataAnalysis },
  {
    kind: 'item',
    index: '/getting-started',
    label: '开始使用',
    icon: Flag,
    requiredPermissions: [PLATFORM_PERMISSION_ADMIN],
  },
  {
    kind: 'item',
    index: '/registry/projects',
    label: '项目管理',
    icon: Connection,
    requiredPermissions: [PLATFORM_PERMISSION_READ],
  },
  { kind: 'group', label: 'AI 资产' },
  {
    kind: 'item',
    index: '/workflows',
    label: 'Workflow',
    icon: Share,
    requiredPermissions: [PLATFORM_PERMISSION_WORKFLOW_READ],
  },
  {
    kind: 'item',
    index: '/agent',
    label: 'Agent',
    icon: Cpu,
    requiredPermissions: [PLATFORM_PERMISSION_AGENT_READ],
  },
  {
    kind: 'item',
    index: '/api-market',
    label: 'API 市场',
    icon: Shop,
    anyPermissions: API_MARKET_PERMISSIONS,
  },
  {
    kind: 'item',
    index: '/skills',
    label: 'Skill',
    icon: Collection,
    requiredPermissions: [PLATFORM_PERMISSION_SKILL_READ],
  },
  {
    kind: 'item',
    index: '/prompts',
    label: '提示词库',
    icon: Document,
    anyPermissions: PROMPT_REGISTRY_PERMISSIONS,
  },
  {
    kind: 'item',
    index: '/integration-group',
    label: '集成与开放',
    icon: Share,
    children: [
      { index: '/plugins', label: '插件中心', requiredPermissions: [PLATFORM_PERMISSION_READ] },
      { index: '/mcp-hub', label: 'MCP 开放', requiredPermissions: [PLATFORM_PERMISSION_MCP_HUB_READ] },
      { index: '/a2a-hub', label: 'A2A 互联中心', requiredPermissions: [PLATFORM_PERMISSION_A2A_HUB_READ] },
    ],
  },
  {
    kind: 'item',
    index: '/knowledge',
    label: '知识库',
    icon: Collection,
    requiredPermissions: [PLATFORM_PERMISSION_KNOWLEDGE_READ],
  },
  { kind: 'group', label: '运行与治理' },
  {
    kind: 'item',
    index: '/automations',
    label: '自动化中心',
    icon: Clock,
    requiredPermissions: [PLATFORM_PERMISSION_AUTOMATION_READ],
  },
  {
    kind: 'item',
    index: '/run-center',
    label: '运行中心',
    icon: Timer,
    anyPermissions: RUN_CENTER_PERMISSIONS,
  },
  {
    kind: 'item',
    index: '/evolution',
    label: '流程改进',
    icon: MagicStick,
    requiredPermissions: [PLATFORM_PERMISSION_AGENT_READ],
  },
  {
    kind: 'item',
    index: '/usage',
    label: 'AI 使用情况',
    icon: PieChart,
    anyPermissions: AI_USAGE_PERMISSIONS,
  },
  {
    kind: 'item',
    index: '/identity-group',
    label: '身份与权限',
    icon: User,
    children: [
      {
        index: '/settings/platform-users',
        label: '组织与人员',
        requiredPermissions: [PLATFORM_PERMISSION_ADMIN],
      },
      {
        index: '/settings/access-roles',
        label: '角色与授权',
        requiredPermissions: [PLATFORM_PERMISSION_ADMIN],
      },
      {
        index: '/settings/project-members',
        label: '项目成员',
        requiredPermissions: ['project:member:manage'],
      },
      {
        index: '/settings/access-audit',
        label: '安全审计',
        requiredPermissions: [PLATFORM_PERMISSION_ADMIN],
      },
      {
        index: '/settings/business-users',
        label: '业务身份关联',
        requiredPermissions: [PLATFORM_PERMISSION_BUSINESS_USER_READ],
      },
      {
        index: '/settings/auth-providers',
        label: '身份接入',
        requiredPermissions: [PLATFORM_PERMISSION_ADMIN],
      },
      {
        index: '/settings/tool-acl',
        label: '调用权限',
        requiredPermissions: [PLATFORM_PERMISSION_TOOL_ACL_READ],
      },
      {
        index: '/compliance/erasure',
        label: '跨域数据擦除',
        requiredPermissions: [PLATFORM_PERMISSION_MEMORY_ERASURE_MANAGE],
      },
    ],
  },
  { kind: 'group', label: '平台资源' },
  {
    kind: 'item',
    index: '/model-group',
    label: '模型服务',
    icon: Coin,
    children: [
      { index: '/model/instances', label: '模型中心', requiredPermissions: [PLATFORM_PERMISSION_MODEL_READ] },
      { index: '/model/accounts', label: '厂商账号', requiredPermissions: [PLATFORM_PERMISSION_MODEL_MANAGE] },
      { index: '/model/operations', label: '用量与限额', requiredPermissions: [PLATFORM_PERMISSION_MODEL_MANAGE] },
      { index: '/model/playground', label: '模型调试台', requiredPermissions: [PLATFORM_PERMISSION_MODEL_READ] },
    ],
  },
  {
    kind: 'item',
    index: '/sandbox',
    label: '沙箱管理',
    icon: Box,
    requiredPermissions: [PLATFORM_PERMISSION_ADMIN],
  },
]

function matchesChildPermissions(child: SidebarLeaf, grantedPermissions: readonly string[]): boolean {
  if (!hasAllPlatformPermissions(grantedPermissions, child.requiredPermissions ?? [])) {
    return false
  }
  if (child.anyPermissions && !child.anyPermissions.some((permission) => (
    hasPlatformPermission(grantedPermissions, permission)
  ))) {
    return false
  }
  return true
}

/**
 * Removes unauthorized entries before rendering the navigation. This is a UX
 * projection only; the matching route guard and Control endpoint checks remain
 * the security boundary.
 */
export function filterSidebarMenu(
  entries: SidebarEntry[],
  grantedPermissions: readonly string[],
): SidebarEntry[] {
  const visibleEntries = entries.map((entry): SidebarEntry | null => {
    if (entry.kind === 'group') return entry
    if (!hasAllPlatformPermissions(grantedPermissions, entry.requiredPermissions ?? [])) {
      return null
    }
    if (entry.anyPermissions && !entry.anyPermissions.some((permission) => (
      hasPlatformPermission(grantedPermissions, permission)
    ))) {
      return null
    }
    if (!entry.children) return entry
    const children = entry.children.filter((child) => matchesChildPermissions(child, grantedPermissions))
    return children.length > 0 ? { ...entry, children } : null
  })

  const result: SidebarEntry[] = []
  visibleEntries.forEach((entry, index) => {
    if (!entry) return
    if (entry.kind !== 'group') {
      result.push(entry)
      return
    }
    const nextGroupIndex = visibleEntries.findIndex((candidate, candidateIndex) => (
      candidateIndex > index && candidate?.kind === 'group'
    ))
    const sectionEnd = nextGroupIndex < 0 ? visibleEntries.length : nextGroupIndex
    const sectionHasVisibleItem = visibleEntries
      .slice(index + 1, sectionEnd)
      .some((candidate) => candidate?.kind === 'item')
    if (sectionHasVisibleItem) result.push(entry)
  })
  return result
}

/**
 * 由当前路由解析菜单选中项。
 */
export function resolveActiveMenu(path: string, metaActiveMenu?: unknown): string {
  if (typeof metaActiveMenu === 'string' && metaActiveMenu) return metaActiveMenu
  if (path.startsWith('/knowledge')) return '/knowledge'
  if (path.startsWith('/biz-index')) return '/registry/projects'
  if (path.startsWith('/plugins')) return '/plugins'
  if (path.startsWith('/skills')) return '/skills'
  if (path.startsWith('/workflows')) return '/workflows'
  if (path === '/agent' || path.startsWith('/agent/')) return '/agent'
  if (path.startsWith('/model/accounts')) return '/model/accounts'
  if (path.startsWith('/model/operations')) return '/model/operations'
  if (path.startsWith('/model/playground')) return '/model/playground'
  if (path.startsWith('/model/instances')) return '/model/instances'
  if (path.startsWith('/sandbox')) return '/sandbox'
  if (path.startsWith('/settings/platform-users')) return '/settings/platform-users'
  if (path.startsWith('/me/memories')) return '/me/memories'
  if (path.startsWith('/me/documents')) return '/me/documents'
  if (path.startsWith('/compliance/erasure')) return '/compliance/erasure'
  if (path.startsWith('/settings/business-users')) return '/settings/business-users'
  if (path.startsWith('/settings/auth-providers')) return '/settings/auth-providers'
  if (path.startsWith('/settings/tool-acl')) return '/settings/tool-acl'
  if (path.startsWith('/registry/projects')) return '/registry/projects'
  if (path.startsWith('/evolution')) return '/evolution'
  if (path.startsWith('/automations')) return '/automations'
  if (path.startsWith('/runops') || path.startsWith('/run-center')) return '/run-center'
  if (path.startsWith('/mcp-hub')) return '/mcp-hub'
  if (path.startsWith('/a2a-hub')) return '/a2a-hub'
  return path
}

/** 进入子路由时需要自动展开的菜单分组。 */
export function resolveOpenGroups(path: string): string[] {
  const active = resolveActiveMenu(path)
  for (const entry of sidebarMenu) {
    if (entry.kind === 'item' && entry.children?.some(child => child.index === active)) {
      return [entry.index]
    }
  }
  return []
}
