import type { EvolutionHotspot, EvolutionOverview, EvolutionSopSuggestion, SopExperience } from '@/api/flowEvolution'
import { sopAction } from '@/utils/sopPresentation'
import { runErrorHint } from '@/views/runops/conversationView'

export const experienceStatus = { PENDING: '待审核', ACTIVE: '已启用', REVOKED: '已撤销' }

function isErrorHotspot(item: EvolutionHotspot) {
  return item.category === 'ERROR_HOT' || item.routeStatus === 'ERROR'
}

// Only approved error codes are suitable for a project-wide summary.
function hotspotPreview(item: EvolutionHotspot) {
  if (!isErrorHotspot(item)) return item
  const code = item.errorSummary && /^[A-Z][A-Z0-9_]+$/.test(item.errorSummary) ? item.errorSummary : ''
  const hint = runErrorHint(code) || '错误详情已脱敏，请查看失败轨迹。'
  return {
    ...item,
    title: item.agentName + ' · 运行异常',
    errorSummary: hint,
    nodes: item.nodes.map(node => ({ ...node, title: '运行异常', subtitle: code || '错误详情已脱敏' })),
  }
}

export const EVOLUTION_PERIOD_OPTIONS = [
  { value: 7, label: '近 7 天' },
  { value: 30, label: '近 30 天' },
  { value: 90, label: '近 90 天' },
] as const

export function formatLatencySec(ms?: number | null): string {
  const safe = Math.max(0, Number(ms) || 0)
  if (safe === 0) return '—'
  if (safe < 1000) return `${Math.round(safe)}ms`
  return `${(safe / 1000).toFixed(safe >= 10000 ? 1 : 2).replace(/\.00$/, '.0')}s`
}

export function formatCompactTokens(tokens?: number | null): string {
  if (tokens == null) return '—'
  const safe = Math.max(0, Number(tokens) || 0)
  if (safe >= 10000) return `${(safe / 10000).toFixed(1)}万`
  return safe.toLocaleString('zh-CN')
}

export const groups = {
  all: '全部事项',
  improve: '改进已有流程',
  create: '提炼新流程',
  inspect: '问题排查',
  observe: '上线观察',
  experience: '执行经验',
} as const
export type Group = keyof typeof groups
export type WorkItem = {
  id: string
  category: Exclude<Group, 'all'>
  title: string
  projectCode: string
  agentId: string
  agentName: string
  state: string
  caption: string
  tone: 'normal' | 'warn' | 'done'
} & (
  | { kind: 'hotspot'; value: EvolutionHotspot }
  | { kind: 'suggestion'; value: EvolutionSopSuggestion }
  | { kind: 'experience'; value: SopExperience }
)

export function reviewCategory(value: EvolutionHotspot) {
  if (isErrorHotspot(value)) return 'inspect'
  if (value.category === 'DIRECT_COOL' || value.category === 'WRITE_BOUND' || value.attached ||
      value.routeStatus !== 'CANDIDATE') return 'observe'
  return 'create'
}

function hotspotRow(raw: EvolutionHotspot): WorkItem {
  const value = hotspotPreview(raw)
  const category = reviewCategory(value)
  const { agentName, agentId, projectCode, routeStatus, workflowId } = value
  let state = '待核对'
  let title = value.title
  let tone: WorkItem['tone'] = 'normal'
  let caption = value.runCount + ' 次运行'
  if (value.uniqueUsers > 0) caption += ' · ' + value.uniqueUsers + ' 名员工'
  if (category === 'inspect') {
    state = '待排查'
    title = value.errorSummary || value.title
    tone = 'warn'
    if (value.nodes[0]?.subtitle) caption = value.runCount + ' 次异常 · ' + value.nodes[0].subtitle
  } else if (category === 'observe') {
    const statuses = {
      BOUND: '已绑定', POLICY: '策略限制', DELIVERED: '已交付', DISABLED: '已停用', HISTORICAL: '历史记录', APPROVAL: '审批流程',
    }
    state = routeStatus && routeStatus in statuses ? statuses[routeStatus as keyof typeof statuses]
      : value.attached ? '已绑定' : '历史记录'
    tone = routeStatus === 'DISABLED' || routeStatus === 'POLICY' ? 'warn' : 'done'
    const obs = value.approvalObservation
    caption = !value.readOnly || value.category === 'WRITE_BOUND'
      ? obs ? obs.runCount + ' 次运行 · ' + obs.confirmationCount + ' 次确认' : '暂无可核对的审批记录'
      : '直达交付 ' + (value.directRunCount) + ' 次'
    if (value.workflowVersionId) caption += ' · 流程版本 #' + value.workflowVersionId
  } else if (workflowId) {
    state = value.workflowStatus === 'ACTIVE' ? '待核对引用' : '已有草稿'
  } else if (!value.canDraft || value.blockedReason || !value.evidenceId) {
    state = '需人工核对'
  } else if (!value.readOnly) {
    state = '涉及写入'
    tone = 'warn'
  }
  return { kind: 'hotspot', id: value.id, value, category, projectCode, agentId, agentName, title, state, caption, tone }
}

export function buildWorkItems(data: EvolutionOverview, experiences: SopExperience[]): WorkItem[] {
  const rows = data.hotspots.map(hotspotRow)
  const agentNames = new Map(rows.map(row => [JSON.stringify([row.projectCode, row.agentId]), row.agentName]))
  const agent = (value: EvolutionSopSuggestion | SopExperience) => ({
    projectCode: value.projectCode,
    agentId: value.agentId,
    agentName: agentNames.get(JSON.stringify([value.projectCode, value.agentId])) || value.agentId,
  })
  const suggestions = data.sopSuggestions.map((value): WorkItem => ({
    ...agent(value), kind: 'suggestion', id: value.id, value, title: value.suggestion,
    category: value.action === 'FAILED' ? 'inspect' : 'improve', tone: value.action === 'FAILED' ? 'warn' : 'normal',
    state: sopAction(value.action), caption: value.count + ' 次运行 · ' + value.toolName + ' / ' + value.nodeId,
  }))
  const experienceRows = experiences.map((value): WorkItem => ({
    ...agent(value), kind: 'experience', id: 'experience-' + value.id, category: 'experience', value,
    state: experienceStatus[value.status],
    title: value.advice, caption: value.toolName + ' · ' + sopAction(value.action) + ' · 节点 ' + value.nodeId,
    tone: value.status === 'ACTIVE' ? 'done' : 'normal',
  }))
  // Interleave queues without comparing frequencies across different kinds of evidence.
  const buckets = [suggestions, rows.filter(row => row.category === 'create'), rows.filter(row => row.category === 'inspect'),
    rows.filter(row => row.category === 'observe'), experienceRows]
  const result: WorkItem[] = []
  for (let i = 0; i < Math.max(...buckets.map(bucket => bucket.length)); i++) {
    for (const bucket of buckets) if (bucket[i]) result.push(bucket[i])
  }
  return result
}

export interface ReviewTarget {
  workflowId: string
  suggestionId?: string
  baseline?: number
  agentId: string
  projectCode: string
  days: number
  nodeId?: string
  revision: string
  evidenceId: string
}

export function evaluationPath(target: ReviewTarget) {
  const params = new URLSearchParams({ evolutionRevision: target.revision, evolutionItem: target.evidenceId,
    evolutionAgent: target.agentId, evolutionSystem: target.projectCode, evolutionDays: String(target.days) })
  if (target.baseline) params.set('compareDraftTo', String(target.baseline))
  if (target.nodeId) params.set('evolutionNode', target.nodeId)
  if (target.suggestionId) params.set('evolutionSuggestion', target.suggestionId)
  return '/runops/evals/workflows/' + encodeURIComponent(target.workflowId) + '?' + params
}
