import type { PlatformPermissionView } from '@/api/platformAuth'
import { groupPlatformPermissions } from '@/auth/platformAccountManagement'

export type PermissionCategoryKey =
  | 'PROJECT_CAPABILITY'
  | 'AI_ASSETS'
  | 'INTEGRATION_OPEN'
  | 'RUN_GOVERNANCE'
  | 'PLATFORM_SECURITY'
  | 'EXTENSION'

export type MatrixColumnKey = 'READ' | 'WRITE' | 'DEBUG' | 'EVALUATE' | 'PUBLISH' | 'MANAGE'

export interface PermissionCategoryMeta {
  key: PermissionCategoryKey
  label: string
  description: string
  order: number
}

export interface MatrixColumnMeta {
  key: MatrixColumnKey
  label: string
  risky: boolean
}

export interface ClassifiedPermissionItem {
  permission: PlatformPermissionView
  categoryKey: PermissionCategoryKey
  categoryLabel: string
  moduleKey: string
  moduleLabel: string
  rawResourceType: string
  rawResourceLabel: string
  matrixColumn: MatrixColumnKey | null
  isHighRisk: boolean
}

export interface MatrixCellItem {
  permission: PlatformPermissionView
  isHighRisk: boolean
}

export interface MatrixModuleRow {
  moduleKey: string
  moduleLabel: string
  categoryKey: PermissionCategoryKey
  cells: Partial<Record<MatrixColumnKey, MatrixCellItem>>
  permissions: PlatformPermissionView[]
}

export interface MatrixCategorySection {
  category: PermissionCategoryMeta
  modules: MatrixModuleRow[]
  specialItems: ClassifiedPermissionItem[]
  allPermissions: PlatformPermissionView[]
}

export interface ListPermissionGroup {
  resourceType: string
  label: string
  categoryKey: PermissionCategoryKey
  categoryLabel: string
  permissions: PlatformPermissionView[]
}

export const PERMISSION_CATEGORIES: readonly PermissionCategoryMeta[] = [
  {
    key: 'PROJECT_CAPABILITY',
    label: '项目与业务能力',
    description: '业务系统项目、项目成员与团队授权规则、业务方法与 API 调试',
    order: 1,
  },
  {
    key: 'AI_ASSETS',
    label: 'AI 资产与编排',
    description: 'Agent、Workflow、Agent Skill 包与知识库的设计、评测和发布',
    order: 2,
  },
  {
    key: 'INTEGRATION_OPEN',
    label: '开放协议与业务接入',
    description: '嵌入式对话、MCP 对外服务、员工连接审批与 A2A 互联治理',
    order: 3,
  },
  {
    key: 'RUN_GOVERNANCE',
    label: '运行、评测与业务治理',
    description: '运行中心、自动化调度、业务用户目录与调用权限控制',
    order: 4,
  },
  {
    key: 'PLATFORM_SECURITY',
    label: '平台资源与安全合规',
    description: '平台全局治理、模型网关、身份映射、会话保留与数据擦除',
    order: 5,
  },
  {
    key: 'EXTENSION',
    label: '扩展与其他权限',
    description: '自定义或第三方扩展模块权限',
    order: 6,
  },
]

export const MATRIX_COLUMNS: readonly MatrixColumnMeta[] = [
  { key: 'READ', label: '查看', risky: false },
  { key: 'WRITE', label: '编辑 / 导入', risky: false },
  { key: 'DEBUG', label: '调试 / 调用', risky: false },
  { key: 'EVALUATE', label: '评测 / 审核', risky: false },
  { key: 'PUBLISH', label: '发布', risky: true },
  { key: 'MANAGE', label: '运行 / 管理', risky: true },
]

const CATEGORY_MAP = new Map<PermissionCategoryKey, PermissionCategoryMeta>(
  PERMISSION_CATEGORIES.map((item) => [item.key, item]),
)

export const RESOURCE_LABELS: Record<string, string> = {
  A2A: 'A2A 互联',
  MCP: 'MCP 开放',
  A2A_CONFORMANCE: 'A2A 诊断与一致性',
  A2A_CREDENTIAL: 'A2A 凭证',
  A2A_HUB: 'A2A 互联',
  A2A_PAYLOAD: 'A2A 留存载荷',
  A2A_PUBLICATION: 'A2A 本地发布',
  A2A_REMOTE_AGENT: 'A2A 远程 Agent',
  A2A_TASK: 'A2A 任务',
  A2A_TRUST: 'A2A 主体与信任',
  AGENT_SKILL: 'Agent Skill 包',
  AUTOMATION: '自动化',
  BUSINESS_USER: '业务用户',
  MCP_CREDENTIAL: 'MCP 凭证',
  MCP_CREDENTIAL_ROLE: 'MCP 凭证角色',
  MCP_EMPLOYEE_CONNECTION: 'MCP 员工连接',
  MCP_WRITE_APPROVAL: 'MCP 写操作审批',
  MCP_HUB: 'MCP 开放',
  MCP_PAYLOAD: 'MCP 留存载荷',
  MCP_PUBLICATION: 'MCP 服务发布',
  MEMORY_ERASURE: '跨域数据擦除',
  RUNTIME_SESSION: '会话保留',
  RUNTIME_USER_MAPPING: '运行时用户映射',
  TOOL_ACL: '调用权限',
  WORKFLOW_CREDENTIAL: 'Workflow 执行凭证',
  OTHER: '其他权限',
  PLATFORM: '平台治理与底座',
  PROJECT: '项目与成员',
  AGENT: 'Agent 智能体',
  WORKFLOW: 'Workflow 工作流',
  CAPABILITY: '业务能力资产',
  KNOWLEDGE: '知识库与文档',
  MODEL: '模型网关与模板',
  RUNOPS: '运行监控与审计',
  EMBED: '嵌入与第三方接入',
}

const MODULE_ORDER: Record<string, number> = {
  PROJECT: 10,
  CAPABILITY: 20,
  AGENT: 30,
  WORKFLOW: 40,
  WORKFLOW_CREDENTIAL: 45,
  AGENT_SKILL: 50,
  KNOWLEDGE: 60,
  EMBED: 70,
  MCP: 80,
  A2A: 90,
  RUNOPS: 100,
  AUTOMATION: 110,
  BUSINESS_USER: 120,
  TOOL_ACL: 130,
  PLATFORM: 140,
  MODEL: 150,
  RUNTIME_USER_MAPPING: 160,
  MEMORY_ERASURE: 170,
  RUNTIME_SESSION: 180,
}

const SPECIAL_PERMISSION_CODES = new Set([
  '*',
  'platform:admin',
  'skill:script:approve',
  'mcp-hub:publication:irreversible',
  'mcp-hub:credential:manage',
  'mcp-hub:credential-role:manage',
  'mcp-hub:write-approval:manage',
  'mcp-hub:payload:read',
  'a2a-hub:remote-agent:manage',
  'a2a-hub:trust:manage',
  'a2a-hub:credential:manage',
  'a2a-hub:payload:read',
  'context:runtime-user:mapping:manage',
  'context:memory:erasure:manage',
  'runtime:session:retention:manage',
])

const HIGH_RISK_CODE_PATTERN =
  /(^|:)(\*|admin|publish|irreversible|approve|credential|credential-role|trust|erasure|retention|mapping|payload|write-approval|employee-connection|remote-agent)(:|$)/i

const HIGH_RISK_EXACT_CODES = new Set([
  'project:member:manage',
  'tool-acl:manage',
  'identity:business-user:manage',
  'model:manage',
  'embed:manage',
  'runops:operate',
  'automation:operate',
])

export function resourceLabel(resourceType: string): string {
  return RESOURCE_LABELS[resourceType] || resourceType || '其他权限'
}

/** 清单视图的领域聚合：保持与现有分组约定一致 */
export function permissionListDomain(resourceType: string): string {
  const normalized = resourceType.trim().toUpperCase()
  if (!normalized) return 'OTHER'
  if (normalized.startsWith('A2A_')) return 'A2A'
  if (normalized.startsWith('MCP_')) return 'MCP'
  return normalized
}

/** 矩阵视图的模块行聚合：将 Workflow 执行凭证并入 Workflow 行以便同排展示 */
export function permissionMatrixModule(permission: PlatformPermissionView): string {
  const rawType = (permission.resourceType || '').trim().toUpperCase()
  if (rawType === 'WORKFLOW_CREDENTIAL') return 'WORKFLOW'
  if (rawType) return permissionListDomain(rawType)

  const code = permission.permissionCode.trim().toLowerCase()
  if (code === '*' || code.startsWith('platform:')) return 'PLATFORM'
  if (code.startsWith('project:')) return 'PROJECT'
  if (code.startsWith('capability:')) return 'CAPABILITY'
  if (code.startsWith('agent:')) return 'AGENT'
  if (code.startsWith('workflow:')) return 'WORKFLOW'
  if (code.startsWith('skill:')) return 'AGENT_SKILL'
  if (code.startsWith('knowledge:')) return 'KNOWLEDGE'
  if (code.startsWith('embed:')) return 'EMBED'
  if (code.startsWith('mcp-hub:')) return 'MCP'
  if (code.startsWith('a2a-hub:')) return 'A2A'
  if (code.startsWith('runops:')) return 'RUNOPS'
  if (code.startsWith('automation:')) return 'AUTOMATION'
  if (code.startsWith('identity:business-user:')) return 'BUSINESS_USER'
  if (code.startsWith('tool-acl:')) return 'TOOL_ACL'
  if (code.startsWith('model:')) return 'MODEL'
  if (code.startsWith('context:runtime-user:')) return 'RUNTIME_USER_MAPPING'
  if (code.startsWith('context:memory:erasure:')) return 'MEMORY_ERASURE'
  if (code.startsWith('runtime:session:')) return 'RUNTIME_SESSION'
  return 'OTHER'
}

export function resolveCategoryForDomain(domain: string): PermissionCategoryKey {
  switch (domain) {
    case 'PROJECT':
    case 'CAPABILITY':
      return 'PROJECT_CAPABILITY'
    case 'AGENT':
    case 'WORKFLOW':
    case 'WORKFLOW_CREDENTIAL':
    case 'AGENT_SKILL':
    case 'KNOWLEDGE':
      return 'AI_ASSETS'
    case 'EMBED':
    case 'MCP':
    case 'A2A':
      return 'INTEGRATION_OPEN'
    case 'RUNOPS':
    case 'AUTOMATION':
    case 'BUSINESS_USER':
    case 'TOOL_ACL':
      return 'RUN_GOVERNANCE'
    case 'PLATFORM':
    case 'MODEL':
    case 'RUNTIME_USER_MAPPING':
    case 'MEMORY_ERASURE':
    case 'RUNTIME_SESSION':
      return 'PLATFORM_SECURITY'
    default:
      return 'EXTENSION'
  }
}

export function categoryMeta(key: PermissionCategoryKey): PermissionCategoryMeta {
  return CATEGORY_MAP.get(key) ?? PERMISSION_CATEGORIES[PERMISSION_CATEGORIES.length - 1]
}

export function isHighRiskPermission(permission: PlatformPermissionView): boolean {
  if (permission.reservedForSystemRole) return true
  const code = permission.permissionCode.trim().toLowerCase()
  if (code === '*' || HIGH_RISK_EXACT_CODES.has(code) || HIGH_RISK_CODE_PATTERN.test(code)) {
    return true
  }
  const action = (permission.action || '').trim().toUpperCase()
  return ['*', 'ADMIN', 'DELETE', 'ROLLBACK', 'PUBLISH', 'PUBLISH_IRREVERSIBLE', 'APPROVE_SCRIPT', 'MANAGE_RETENTION', 'MANAGE_MEMBERS'].includes(action)
}

export function resolveMatrixColumn(permission: PlatformPermissionView): MatrixColumnKey | null {
  const code = permission.permissionCode.trim().toLowerCase()
  const action = (permission.action || '').trim().toUpperCase()
  const rawType = (permission.resourceType || '').trim().toUpperCase()

  if (
    permission.reservedForSystemRole ||
    SPECIAL_PERMISSION_CODES.has(code) ||
    rawType.endsWith('_PAYLOAD') ||
    action === '*' ||
    action === 'ADMIN' ||
    action === 'APPROVE_SCRIPT' ||
    action === 'PUBLISH_IRREVERSIBLE' ||
    action === 'MANAGE_RETENTION'
  ) {
    return null
  }

  if (code === 'mcp-hub:publication:manage' || code === 'a2a-hub:publication:manage') {
    return 'PUBLISH'
  }
  if (action === 'READ' || code.endsWith(':read')) return 'READ'
  if (action === 'WRITE' || action === 'IMPORT' || code.endsWith(':write') || code.endsWith(':import')) {
    return 'WRITE'
  }
  if (action === 'DEBUG' || action === 'INVOKE' || code.endsWith(':debug') || code.endsWith(':invoke')) {
    return 'DEBUG'
  }
  if (
    action === 'EVALUATE' ||
    action === 'REVIEW' ||
    action === 'RUN' ||
    code.endsWith(':evaluate') ||
    code.endsWith(':review') ||
    code.endsWith(':run')
  ) {
    return 'EVALUATE'
  }
  if (action === 'PUBLISH' || code.endsWith(':publish')) return 'PUBLISH'
  if (
    action === 'MANAGE' ||
    action === 'OPERATE' ||
    action === 'BIND' ||
    action === 'MANAGE_MEMBERS' ||
    code.endsWith(':manage') ||
    code.endsWith(':operate') ||
    code.endsWith(':bind')
  ) {
    return 'MANAGE'
  }
  return null
}

export function classifyPermission(permission: PlatformPermissionView): ClassifiedPermissionItem {
  const rawResourceType = permission.resourceType?.trim() || 'OTHER'
  const moduleKey = permissionMatrixModule(permission)
  const categoryKey = resolveCategoryForDomain(moduleKey)
  const category = categoryMeta(categoryKey)
  return {
    permission,
    categoryKey,
    categoryLabel: category.label,
    moduleKey,
    moduleLabel: resourceLabel(moduleKey),
    rawResourceType,
    rawResourceLabel: resourceLabel(rawResourceType),
    matrixColumn: resolveMatrixColumn(permission),
    isHighRisk: isHighRiskPermission(permission),
  }
}

export function matchesPermissionSearch(
  item: ClassifiedPermissionItem,
  normalizedKeyword: string,
): boolean {
  if (!normalizedKeyword) return true
  const columnLabel = item.matrixColumn
    ? MATRIX_COLUMNS.find((col) => col.key === item.matrixColumn)?.label
    : '专项 高风险'
  const riskTokens = item.isHighRisk ? '高风险' : ''
  const systemTokens = item.permission.reservedForSystemRole ? '仅限系统 系统保留' : ''
  const listDomain = permissionListDomain(item.rawResourceType)
  return [
    item.permission.permissionCode,
    item.permission.permissionName,
    item.permission.description,
    item.rawResourceType,
    item.rawResourceLabel,
    listDomain,
    resourceLabel(listDomain),
    item.moduleKey,
    item.moduleLabel,
    item.categoryLabel,
    columnLabel,
    riskTokens,
    systemTokens,
  ].some((value) => value?.toLowerCase().includes(normalizedKeyword))
}

/**
 * 构建按业务分类分区的「功能模块 × 标准动作」矩阵 + 「专项与高风险权限」清单。
 * 保证任意传入权限集合 1:1 完整映射，无覆盖丢失、无重复渲染。
 */
export function buildCategorizedPermissionMatrix(
  classifiedItems: readonly ClassifiedPermissionItem[],
): {
  activeColumns: MatrixColumnMeta[]
  sections: MatrixCategorySection[]
} {
  const usedColumns = new Set<MatrixColumnKey>()
  const sectionMap = new Map<
    PermissionCategoryKey,
    {
      category: PermissionCategoryMeta
      moduleMap: Map<string, MatrixModuleRow>
      specialItems: ClassifiedPermissionItem[]
      allPermissions: PlatformPermissionView[]
    }
  >()

  for (const item of classifiedItems) {
    let bucket = sectionMap.get(item.categoryKey)
    if (!bucket) {
      bucket = {
        category: categoryMeta(item.categoryKey),
        moduleMap: new Map(),
        specialItems: [],
        allPermissions: [],
      }
      sectionMap.set(item.categoryKey, bucket)
    }
    bucket.allPermissions.push(item.permission)

    if (item.matrixColumn) {
      let moduleRow = bucket.moduleMap.get(item.moduleKey)
      if (!moduleRow) {
        moduleRow = {
          moduleKey: item.moduleKey,
          moduleLabel: item.moduleLabel,
          categoryKey: item.categoryKey,
          cells: {},
          permissions: [],
        }
        bucket.moduleMap.set(item.moduleKey, moduleRow)
      }
      if (!moduleRow.cells[item.matrixColumn]) {
        moduleRow.cells[item.matrixColumn] = {
          permission: item.permission,
          isHighRisk: item.isHighRisk,
        }
        moduleRow.permissions.push(item.permission)
        usedColumns.add(item.matrixColumn)
        continue
      }
    }

    bucket.specialItems.push(item)
  }

  const activeColumns = MATRIX_COLUMNS.filter((col) => usedColumns.has(col.key))
  const sections: MatrixCategorySection[] = [...sectionMap.values()]
    .sort((left, right) => left.category.order - right.category.order)
    .map((bucket) => ({
      category: bucket.category,
      modules: [...bucket.moduleMap.values()].sort((left, right) => {
        const orderDiff = (MODULE_ORDER[left.moduleKey] ?? 999) - (MODULE_ORDER[right.moduleKey] ?? 999)
        return orderDiff !== 0 ? orderDiff : left.moduleKey.localeCompare(right.moduleKey)
      }),
      specialItems: [...bucket.specialItems].sort((left, right) =>
        left.permission.permissionCode.localeCompare(right.permission.permissionCode),
      ),
      allPermissions: bucket.allPermissions,
    }))

  return {
    activeColumns: activeColumns.length ? activeColumns : [...MATRIX_COLUMNS],
    sections,
  }
}

/** 构建带明确业务分类标记的分组明细列表 */
export function buildCategorizedPermissionGroups(
  permissions: readonly PlatformPermissionView[],
): ListPermissionGroup[] {
  const groups = new Map<string, ListPermissionGroup>()
  for (const rawGroup of groupPlatformPermissions(permissions)) {
    const domain = permissionListDomain(rawGroup.resourceType)
    const categoryKey = resolveCategoryForDomain(domain)
    const category = categoryMeta(categoryKey)
    const existing = groups.get(domain)
    if (existing) {
      existing.permissions.push(...rawGroup.permissions)
    } else {
      groups.set(domain, {
        resourceType: domain,
        label: resourceLabel(domain),
        categoryKey,
        categoryLabel: category.label,
        permissions: [...rawGroup.permissions],
      })
    }
  }

  return [...groups.values()].sort((left, right) => {
    const catDiff = categoryMeta(left.categoryKey).order - categoryMeta(right.categoryKey).order
    if (catDiff !== 0) return catDiff
    const modDiff = (MODULE_ORDER[left.resourceType] ?? 999) - (MODULE_ORDER[right.resourceType] ?? 999)
    return modDiff !== 0 ? modDiff : left.resourceType.localeCompare(right.resourceType)
  })
}
