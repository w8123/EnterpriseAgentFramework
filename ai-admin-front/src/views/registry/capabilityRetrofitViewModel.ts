import type {
  RetrofitCapabilityItem,
  RetrofitDeliveryStatus,
  RetrofitRecordStats,
} from '@/api/projectRetrofitRecords'
import type { ToolInfo } from '@/types/tool'

export type ElementTagType = 'success' | 'warning' | 'danger' | 'info' | 'primary'

const TOOL_LABELS: Record<string, string> = {
  WORKBUDDY: 'WorkBuddy',
  CODEX: 'Codex',
  CLAUDE_CODE: 'Claude Code',
  CURSOR: 'Cursor',
  TRAE: 'TRAE',
  GEMINI_CLI: 'Gemini CLI',
  OPENCLAW: 'OpenClaw',
  HERMES_AGENT: 'Hermes Agent',
  DOUBAO: '豆包',
  ANTIGRAVITY: 'Antigravity',
  MCP_CLIENT: 'AI 编程工具',
  OTHER: 'AI 编程工具',
}

export function toolDisplayName(toolKind?: string | null, toolLabel?: string | null): string {
  const key = (toolKind || '').trim().toUpperCase()
  if (key && TOOL_LABELS[key] && key !== 'MCP_CLIENT' && key !== 'OTHER') {
    return TOOL_LABELS[key]
  }
  if (toolLabel && toolLabel.trim()) {
    return toolLabel.trim()
  }
  return TOOL_LABELS[key] || (toolKind && toolKind.trim()) || 'AI 编程工具'
}

export function deliveryStatusLabel(status?: RetrofitDeliveryStatus | string | null): string {
  switch (status) {
    case 'PLAN_ONLY': return '方案评估'
    case 'WAITING_SYNC': return '待同步'
    case 'PENDING_REVIEW': return '待核对'
    case 'READY_TO_OPEN': return '待开放'
    case 'LIVE': return '已上线'
    case 'DISABLED': return '已停用'
    default: return status || '未知'
  }
}

export function deliveryStatusTagType(status?: RetrofitDeliveryStatus | string | null): 'success' | 'warning' | 'danger' | 'info' {
  switch (status) {
    case 'LIVE': return 'success'
    case 'WAITING_SYNC':
    case 'PENDING_REVIEW': return 'warning'
    case 'DISABLED': return 'danger'
    default: return 'info'
  }
}

export function stageLabel(stage?: string | null): string {
  if (stage === 'PLANNED') return '方案评估'
  if (stage === 'IMPLEMENTED') return '已实施'
  return stage || '已实施'
}

export function modeLabel(mode?: string | null): string {
  switch (mode) {
    case 'SDK_DECLARATION': return 'SDK 代码声明'
    case 'OPENAPI_IMPORT': return 'OpenAPI 接口导入'
    case 'HYBRID': return '混合改造'
    default: return mode || 'SDK 代码声明'
  }
}

export function sideEffectLabel(value?: string | null): string {
  if (value === 'READ' || value === 'READ_ONLY') return '只读'
  if (value === 'WRITE') return '写操作'
  if (value === 'IRREVERSIBLE') return '不可逆'
  return value || '未知'
}

export function sideEffectTagType(value?: string | null): 'success' | 'warning' | 'danger' | 'info' {
  if (value === 'READ' || value === 'READ_ONLY') return 'success'
  if (value === 'WRITE') return 'warning'
  if (value === 'IRREVERSIBLE') return 'danger'
  return 'info'
}

export function platformStateLabel(state?: string | null): string {
  switch (state) {
    case 'ACCEPTED': return '已接纳'
    case 'PENDING_REVIEW': return '待核对'
    case 'NOT_SYNCED': return '未同步'
    case 'DISABLED': return '已停用'
    default: return '暂不可读'
  }
}

export function platformStateTagType(state?: string | null): 'success' | 'warning' | 'danger' | 'info' {
  if (state === 'ACCEPTED') return 'success'
  if (state === 'PENDING_REVIEW') return 'warning'
  if (state === 'DISABLED') return 'danger'
  return 'info'
}

export function relatedAssetKindLabel(kind?: string | null): string {
  switch (kind) {
    case 'PAGE_ACTION': return '页面动作'
    case 'WORKFLOW': return 'Workflow'
    case 'AGENT': return 'Agent'
    case 'IDENTITY_BRIDGE': return '业务身份桥'
    case 'EMBED_PAGE': return '嵌入页面'
    default: return '关联项'
  }
}

export function capabilitySummaryText(stats?: Partial<RetrofitRecordStats> | null, stage?: string | null): string {
  const total = stats?.totalCapabilities ?? 0
  if (total <= 0) {
    return stage === 'PLANNED' ? '仅评估方案' : '无业务能力声明'
  }
  const parts: string[] = []
  if ((stats?.readCount ?? 0) > 0) parts.push(`${stats?.readCount} 读`)
  if ((stats?.writeCount ?? 0) > 0) parts.push(`${stats?.writeCount} 写`)
  if ((stats?.irreversibleCount ?? 0) > 0) parts.push(`${stats?.irreversibleCount} 不可逆`)
  return parts.length ? `${total} 项能力 · ${parts.join(' ')}` : `${total} 项能力`
}

export function formatRecordTime(value?: string | null): string {
  if (!value) return '—'
  return value.replace('T', ' ').slice(0, 16)
}

function tail(value?: string | null): string {
  if (!value) return ''
  const colon = value.lastIndexOf(':')
  return colon >= 0 ? value.slice(colon + 1) : value
}

/**
 * Matches a capability declared in an AI retrofit record (SDK business method or HTTP API)
 * to its active Tool projection in the catalog so it can be added to an Employee MCP publication.
 */
export function matchCatalogToolForCapability(
  capability: Pick<RetrofitCapabilityItem, 'name' | 'kind' | 'qualifiedName' | 'catalogToolName'>,
  tools: ToolInfo[],
  projectCode: string,
): ToolInfo | undefined {
  const expectedAssetType = capability.kind === 'HTTP_API' ? 'HTTP_API' : 'BUSINESS_METHOD'
  const candidates = new Set(
    [
      capability.catalogToolName,
      capability.name,
      capability.qualifiedName,
      tail(capability.qualifiedName),
    ].filter((value): value is string => Boolean(value)),
  )
  return tools.find((tool) =>
    (!tool.assetType || tool.assetType === expectedAssetType)
    && (!tool.projectCode || tool.projectCode === projectCode)
    && (
      candidates.has(tool.name)
      || (tool.qualifiedName ? candidates.has(tool.qualifiedName) || candidates.has(tail(tool.qualifiedName)) : false)
    ))
}
