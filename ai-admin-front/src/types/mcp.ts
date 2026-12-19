/** MCP 开放领域类型，与 Control 服务 /api/mcp 契约一一对应。 */

export type McpPublicationState = 'DRAFT' | 'VALIDATING' | 'READY' | 'PUBLISHED' | 'SUSPENDED' | 'ARCHIVED'
export type McpItemKind = 'CAPABILITY' | 'WORKFLOW'
export type McpClientState = 'ACTIVE' | 'ROTATED' | 'REVOKED' | 'EXPIRED'
export type McpCallDirection = 'OUTBOUND' | 'INBOUND'
export type McpRiskLevel = 'READ' | 'WRITE' | 'PAGE_ACTION' | 'IRREVERSIBLE' | 'UNKNOWN'

/** 对外发布聚合根。 */
export interface McpPublication {
  id: number
  name: string
  description: string | null
  state: McpPublicationState
  currentRevisionId: number | null
  createdAt: string | null
  updatedAt: string | null
}

/** 发布条目：草稿态组成单元，引用 Capability 或已发布 Workflow。 */
export interface McpPublicationItem {
  id: number
  publicationId: number
  sourceKind: McpItemKind
  sourceRef: string
  alias: string | null
  descriptionOverride: string | null
  riskLevelOverride: McpRiskLevel | null
  enabled: boolean
  createdAt: string | null
  updatedAt: string | null
}

/** 发布修订的风险摘要计数。 */
export interface McpRiskSummary {
  read: number
  write: number
  page_action: number
  irreversible: number
  unknown: number
}

/** 发布修订视图（riskSummaryJson 为 JSON 字符串，前端解析展示）。 */
export interface McpPublicationRevisionView {
  id: number
  publicationId: number
  revisionNo: number
  toolCount: number
  riskSummaryJson: string
  publishedAt: string | null
}

/** 挂接在发布下的客户端凭证视图。 */
export interface McpClientView {
  id: number
  publicationId: number
  name: string
  projectId: number | null
  projectCode: string
  environment: string
  tenantId: string
  apiKeyPrefix: string
  roles: string[]
  toolScope: string[]
  state: McpClientState
  enabled: boolean
  expiresAt: string | null
  lastUsedAt: string | null
  createdAt: string | null
}

/** 发布详情聚合视图。 */
export interface McpPublicationDetail {
  publication: McpPublication
  items: McpPublicationItem[]
  revisions: McpPublicationRevisionView[]
  clients: McpClientView[]
  availableToolNames: string[]
}

/** MCP 工具投影（tools/list 预览用，inputSchema 已是解析后的 JSON 对象）。 */
export interface McpToolProjectionView {
  name: string
  description: string | null
  inputSchema: unknown
  sourceKind: McpItemKind
  sourceRef: string
  workflowVersionId?: number
  riskLevel: McpRiskLevel | string | null
}

/** 解析预览行：条目能否解析为工具投影，失败时带 problem。 */
export interface McpResolvePreviewRow {
  itemId: number
  sourceKind: McpItemKind
  sourceRef: string
  enabled: boolean
  resolvable: boolean
  tool?: McpToolProjectionView
  problem?: string
}

/** 发布前检查报告。 */
export interface McpPrecheckReport {
  ok: boolean
  toolCount: number
  irreversibleToolCount: number
  riskSummary: McpRiskSummary
  tools: McpToolProjectionView[]
}

/** 双向调用流水条目（列表返回已脱敏，正文仅详情接口返回）。 */
export interface McpCallLogEntry {
  id: number | null
  direction: McpCallDirection
  publicationId: number | null
  clientId: number | null
  clientName: string | null
  method: string | null
  toolName: string | null
  projectId: number | null
  projectCode: string | null
  environment: string | null
  tenantId: string | null
  success: boolean | null
  latencyMs: number | null
  errorCategory: string | null
  requestBody: string | null
  responseBody: string | null
  errorMessage: string | null
  traceId: string | null
  runId: string | null
  remoteIp: string | null
  createdAt: string | null
  /** 员工从自己的 AI 工具发起的调用才有；此时 clientName 是员工姓名。 */
  connectionId?: number | null
  externalUserId?: string | null
  toolClientName?: string | null
}

/** 简单分页结构（publications 列表）。 */
export interface McpItemPageView<T> {
  items: T[]
  total: number
}

/** 调用流水分页结构。 */
export interface McpCallLogPageView {
  items: McpCallLogEntry[]
  total: number
  limit: number
  offset: number
}

/** 凭证创建 / 轮换结果：明文 API Key 仅此一次返回。 */
export interface McpClientCredentialIssue {
  client: McpClientView
  plaintextApiKey: string
  note: string
}

/** 创建 / 更新发布请求体。 */
export interface McpPublicationUpsertRequest {
  name: string
  description?: string | null
}

/** 添加发布条目请求体。 */
export interface McpPublicationItemAddRequest {
  sourceKind: McpItemKind
  sourceRef: string
  alias?: string | null
  descriptionOverride?: string | null
  riskLevelOverride?: Exclude<McpRiskLevel, 'UNKNOWN'> | null
}

/** 创建凭证请求体。 */
export interface McpClientCreateRequest {
  name: string
  projectId?: number | null
  projectCode: string
  environment: string
  tenantId: string
  roles: string[]
  toolScope: string[]
  expiresAt?: string | null
}

/** 更新凭证请求体。 */
export interface McpClientUpdateRequest {
  roles: string[]
  toolScope: string[]
  enabled: boolean
  expiresAt: string | null
}

/** 员工可用：某个业务系统的员工可以在自己的 AI 工具里使用本发布。 */
export interface McpEmployeeAccessView {
  publicationId: number
  projectId: number | null
  projectCode: string | null
  displayName: string | null
  enabled: boolean
  /** 写操作（非只读能力）先审批，通过后才以员工身份执行。 */
  writeApprovalRequired: boolean
  /** 当前发布版本里的能力数，以及其中对员工和助手不可见的数量（旧版本发布缺少风险标记）。 */
  toolCount?: number
  hiddenToolCount?: number
}

export interface McpProjectEmployeeAccessView {
  found: boolean
  publicationId: number | null
  publicationName: string | null
  publicationState: string | null
  projectId: number | null
  projectCode: string | null
  displayName: string | null
  enabled: boolean
  writeApprovalRequired: boolean
  toolCount: number
  hiddenToolCount: number
}

export interface McpEmployeeConnectionSystem {
  projectCode: string
  name: string
}

export interface McpEmployeeConnection {
  id: number
  tenantId: string
  userName: string | null
  appId: string
  externalUserId: string
  toolKind: 'CLAUDE_CODE' | 'CODEX' | 'OTHER' | string
  keyPrefix: string
  state: 'ACTIVE' | 'REVOKED' | 'EXPIRED' | string
  systems: McpEmployeeConnectionSystem[]
  createdAt: string | null
  lastUsedAt: string | null
  expiresAt: string | null
}

export interface McpEmployeeConnectionPage {
  items: McpEmployeeConnection[]
  total: number
  limit: number
  offset: number
}

export type McpWriteApprovalState = 'PENDING' | 'EXECUTING' | 'SUCCEEDED' | 'FAILED' | 'REJECTED' | 'EXPIRED'

/** 员工 AI 工具发起的一次写操作，等待或已经过审批。 */
export interface McpWriteApproval {
  id: number
  state: McpWriteApprovalState | string
  tenantId: string
  connectionId: number
  userName: string | null
  externalUserId: string
  toolKind: string | null
  projectCode: string
  systemName: string | null
  publicationId: number
  revisionNo: number
  toolName: string
  toolDescription: string | null
  sourceKind: string
  sourceRef: string
  riskLevel: string | null
  /** 只有审批人或有载荷查看权限的人能看到。 */
  arguments: unknown
  decidedBy: string | null
  decidedAt: string | null
  decisionComment: string | null
  executedAt: string | null
  result: unknown
  errorCode: string | null
  runId: string | null
  traceId: string | null
  expiresAt: string | null
  createdAt: string | null
}

export interface McpWriteApprovalPage {
  items: McpWriteApproval[]
  total: number
  pendingCount: number
  limit: number
  offset: number
}

// ===== AI 使用情况（管理人员：谁、用什么 AI 工具、办了哪些事） =====

/** EMBED 为业务系统里的 AI 对话，其余为员工自己的 AI 工具。 */
export type AiUsageChannel = 'EMBED' | 'CLAUDE_CODE' | 'CODEX' | 'OTHER'

export interface AiUsageApprovalCounts {
  submitted: number
  succeeded: number
  failed: number
  rejected: number
  /** 含正在执行的审批。 */
  pending: number
  expired: number
}

export interface AiUsageOutcomes {
  completed: number
  failed: number
  timedOut: number
  cancelled: number
  suspended: number
  running: number
}

export interface AiUsageDay {
  day: string
  people: number
  runs: number
  calls: number
  chatFailures: number
  callFailures: number
}

export interface AiUsageSystem extends Omit<AiUsageDay, 'day'> {
  projectCode: string | null
  name: string
  assistantCalls: number
  assistantFailed: number
  approvals: AiUsageApprovalCounts
}

export type EvidenceKind = 'CHAT' | 'CALL' | 'ASSISTANT' | 'APPROVAL'
export interface EvidenceSelection {
  kind: EvidenceKind
  title: string
  failures?: boolean
  tool?: string
  projectCode?: string
  unassigned?: boolean
  connectionId?: number
  businessUserId?: number
  tenantId?: string
  appId?: string
  userId?: string
  globalId?: string
}

export interface UsageEvidencePage {
  rows: {
    id?: number
    at: string
    projectCode?: string
    account?: string
    label?: string
    status: string
    errorCode?: string
    traceId?: string
  }[]
  hasMore: boolean
  offset: number
}

export interface AiUsageOperation {
  assistantCalls: number
  assistantFailed: number
  approvals: AiUsageApprovalCounts
  projectCode: string
  systemName: string
  toolName: string
  /** 这件事用中文怎么说（工具说明），没有时为工具名。 */
  label: string
  calls: number
  failed: number
  writes: number
  people: number
}

export interface AiUsagePerson {
  assistantCalls: number
  assistantFailed: number
  activeDays: number
  outcomes: AiUsageOutcomes
  chatAccounts: { tenantId: string; appId: string; externalUserId: string; globalUserId?: string; projectCode: string }[]
  key: string
  name: string
  businessUserId: number | null
  accounts: string[]
  channels: AiUsageChannel[]
  systems: string[]
  connectionIds: number[]
  embedRuns: number
  embedSessions: number
  embedFailed: number
  toolCalls: number
  toolFailed: number
  approvals: AiUsageApprovalCounts
  lastActiveAt: string | null
  topOperations: AiUsageOperation[]
}

export interface AiUsageChannelRow {
  channel: AiUsageChannel
  people: number
  uses: number
  failed: number
  approvals: AiUsageApprovalCounts
}

export interface AiUsageSkill {
  skillId: number
  name: string
  displayName: string | null
  version: string
  status: string
  projectCode: string | null
  systemName: string
  createdBy: string | null
  createdAt: string | null
}

/** 费用里的一行：一个人 / 系统 / 入口 / 模型 / 一天的合计。cost 为空表示用到的模型都还没填价格。 */
export interface AiCostLine {
  amounts?: Record<string, number>
  key: string
  name: string
  calls: number
  runs: number
  inputTokens: number
  outputTokens: number
  cost: number | null
  /** 有一部分调用用的模型没填价格，金额偏低。 */
  partialCost: boolean
}

export interface AiCostReport {
  unpricedTokens: number
  systemCodes: string[]
  days: number
  projectCode: string | null
  currency: 'CNY' | 'USD' | 'MIXED'
  total: AiCostLine
  byDay: AiCostLine[]
  people: AiCostLine[]
  systems: AiCostLine[]
  channels: AiCostLine[]
  models: AiCostLine[]
  unpricedModels: { modelInstanceId: string; name: string }[]
  notice: string | null
  available: boolean
}

export interface AiUsageReport {
  asOf: number
  peopleTotal: number
  operationsTotal: number
  trend: AiUsageDay[]
  systemUsage: AiUsageSystem[]
  outcomes: AiUsageOutcomes
  unlinkedAccounts: number
  unattributedCalls: number
  assistantCalls: number
  assistantFailed: number
  days: number
  since: string
  projectCode: string | null
  summary: {
    activePeople: number
    embedRuns: number
    embedSessions: number
    toolCalls: number
    toolFailedCalls: number
    activeConnections: number
    approvals: AiUsageApprovalCounts
    capturedSkills: number
  }
  channels: AiUsageChannelRow[]
  people: AiUsagePerson[]
  operations: AiUsageOperation[]
  skills: AiUsageSkill[]
  systems: { projectCode: string; name: string }[]
  embedIncluded: boolean
  embedNotice: string | null
}

/** 主动感知：员工在已接入业务系统里的操作和搜索。 */
export interface ActivitySetting {
  projectCode: string
  enabled: boolean
  captureSearch: boolean
  hideUserNames: boolean
  retentionDays: number
  updatedBy: string | null
  updatedAt: string | null
  saved: boolean
}

export interface ActivityOperationRow {
  projectCode: string
  operationKey: string
  operationName: string | null
  total: number
  people: number
  failures: number
  avgDurationMs: number | null
  lastAt: string | null
}

export interface ActivityKeywordRow {
  projectCode: string
  keyword: string
  total: number
  people: number
  operationName: string | null
  failures: number
  lastAt: string | null
}

export interface ActivityProblemRow {
  projectCode: string
  operationKey: string
  operationName: string | null
  errorMessage: string | null
  total: number
  people: number
  pagePath: string | null
  lastAt: string | null
}

export interface ActivityPersonRow {
  projectCode: string
  userId: string
  userName: string | null
  total: number
  operations: number
  failures: number
  searches: number
  lastAt: string | null
}

export interface ActivityReport {
  days: number
  projectCode: string | null
  summary: { total?: number; people?: number; operations?: number; failures?: number; searches?: number; lastAt?: string | null }
  operations: ActivityOperationRow[]
  keywords: ActivityKeywordRow[]
  problems: ActivityProblemRow[]
  people: ActivityPersonRow[]
  byDay: { day: string; total: number; failures: number }[]
  setting: ActivitySetting | null
}

export type ActivityInsightStatus = 'SUGGESTED' | 'RECOMMENDED' | 'DISMISSED'

export interface ActivityInsight {
  id: number
  kind: 'FLOW' | 'PITFALL'
  title: string
  summary: string | null
  advice: string | null
  shortcutPrompt: string | null
  steps: { operationKey: string; name: string | null }[]
  pagePaths: string[]
  evidence: Record<string, unknown>
  status: ActivityInsightStatus
  usedCount: number
  generatedBy: 'AI' | 'RULE' | null
  updatedBy: string | null
  updatedAt: string | null
}

export interface ActivityInsightGeneration {
  days: number
  events: number
  truncated: boolean
  sessions: number
  flows: number
  pitfalls: number
  ai: boolean
  notice: string | null
  insights: ActivityInsight[]
}
