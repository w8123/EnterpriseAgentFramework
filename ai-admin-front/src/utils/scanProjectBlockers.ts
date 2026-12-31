import type { ScanProjectBlockers } from '@/types/scanProject'

const reasons = new Map(Object.entries({
  AGENT_DRAFT: '智能体草稿', AGENT_PUBLISHED: '已发布智能体', AGENT_HISTORY: '智能体历史版本', AGENT_OWNED: '本系统智能体',
  WORKFLOW_DRAFT: '工作流草稿', WORKFLOW_PUBLISHED: '已发布工作流', WORKFLOW_HISTORY: '工作流历史版本', WORKFLOW_OWNED: '本系统工作流',
  AUTOMATION_ACTIVE: '已启用自动化', AUTOMATION_DISABLED: '已停用自动化', INTERNAL_TOOLS: '内部应用工具',
  AUTOMATION_HISTORY: '历史自动化', PAGE: '业务页面', TOOL_REFERENCE: '工具引用', PROJECT_PROMPT: '项目提示词',
  HOST_GRANT: '宿主授权', BUSINESS_WRITE: '业务写入', MCP: 'MCP', A2A: 'A2A', IDENTITY: '业务身份', AUTHORIZATION: '权限关联',
}))

export function formatScanProjectBlockersMessage(b: ScanProjectBlockers): string {
  const lines: string[] = []
  const counts = Object.entries(b.counts ?? {}).filter(([, count]) => count > 0)
  if (counts.length) {
    lines.push('业务系统仍有关联，无法删除。请分别核对授权、应用引用和未完成的操作。')
    for (const [reason, count] of counts) lines.push('· ' + (reasons.get(reason) || '其他受保护的关联') + ' ' + count + ' 项')
    if (b.counts?.PROJECT_PROMPT) lines.push('请在提示词库核对项目模板。保留原系统记录，停用不再使用的入口。')
    lines.push('其他系统、独立资源和历史记录会保留。', '')
  }
  if (b.assets?.length) {
    lines.push('项目仍有业务方法或 API 资产，无法删除。项目承载来源、接纳修订和发布引用；请保留项目，并在资产详情处理停用或来源变化。', '')
    for (const asset of b.assets) {
      const label = asset.assetType === 'BUSINESS_METHOD' ? '业务方法' : 'API'
      lines.push(`· ${label}：${asset.title || asset.qualifiedName}（${asset.qualifiedName}）`)
    }
  }
  if (b.tools?.length || b.agents?.length) {
    lines.push('项目的调用定义仍被已发布的 Agent 配置引用。请核对使用位置，显式更新并发布相关引用后再操作。')
  }
  if (b.tools?.length) {
    lines.push(`· 调用引用：${b.tools.join('、')}`)
  }
  if (b.agents?.length) {
    lines.push(`· 涉及 Agent：${b.agents.map((a) => a.agentName).join('、')}`)
  }
  return lines.length ? lines.join('\n') : '当前项目操作被阻止，请重新读取项目状态后再试。'
}

/** 直接调删除/重扫返回 409 时，从 axios 错误中解析 body */
export function parseScanProjectBlockersFromError(err: unknown): ScanProjectBlockers | null {
  if (typeof err !== 'object' || err === null || !('response' in err)) {
    return null
  }
  const r = (err as { response?: { status?: number; data?: unknown } }).response
  if (r?.status !== 409 || r.data == null || typeof r.data !== 'object') {
    return null
  }
  return parseScanProjectBlockers(r.data)
}

export function parseScanProjectBlockers(value: unknown, deletion = false): ScanProjectBlockers | null {
  if (!value || typeof value !== 'object') return null
  const d = value as Record<string, unknown>
  const record = (value: unknown): value is Record<string, unknown> =>
    value !== null && typeof value === 'object' && !Array.isArray(value)
  if ((deletion || d.counts !== undefined) && (!record(d.counts)
    || !Object.values(d.counts).every(count => typeof count === 'number' && Number.isSafeInteger(count) && count >= 0))) return null
  if (typeof d.blocked !== 'boolean'
      || !Array.isArray(d.tools) || !d.tools.every(value => typeof value === 'string')
      || !Array.isArray(d.agents) || !d.agents.every(value => record(value)
        && typeof value.agentId === 'string' && typeof value.agentName === 'string')
      || !Array.isArray(d.assets) || !d.assets.every(value => record(value)
        && (value.assetType === 'BUSINESS_METHOD' || value.assetType === 'HTTP_API')
        && typeof value.assetId === 'number' && Number.isSafeInteger(value.assetId) && value.assetId > 0
        && typeof value.qualifiedName === 'string' && Boolean(value.qualifiedName.trim())
        && (value.title === null || typeof value.title === 'string'))) {
    return null
  }
  const result = d as unknown as ScanProjectBlockers
  const protectedItems = result.assets.length || result.tools.length || result.agents.length
    || Object.values(result.counts ?? {}).some(count => count > 0)
  return protectedItems && !result.blocked ? { ...result, blocked: true } : result
}
