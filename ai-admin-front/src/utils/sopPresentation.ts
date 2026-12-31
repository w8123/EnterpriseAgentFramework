export const modeNames = { STRICT: '严格执行', SUPERVISED: '监督执行', SMART: '智能执行' }
export const routingNames = { AUTO: '自主选择', PREFER: '优先使用', REQUIRED: '必须使用' }

const actions = {
  FOLLOW: '按图执行', SKIP: '跳过步骤', ADJUST: '调整输入', ADVANCE: '提前执行', RETRY: '重试步骤',
  READ: '补充查询', SEARCH: '查找只读能力', INVALID: '无效决策', PARTIAL: '部分完成', FALLBACK: '回退',
  CONTINUE: '继续执行', FAILED: '执行失败',
}
const reasons = {
  OBSERVED: '流程实际发生', READ_COMPLETED: '查询已完成', READ_UNAVAILABLE: '查询未完成',
  FOLLOW: '沿用原流程', APPLIED: '已采纳', DENIED: '超出允许范围', INVALID_ARGUMENTS: '输入参数不符合约束',
  POLICY_UNAVAILABLE: '决策服务不可用', BUDGET_EXHAUSTED: '达到调用或决策上限',
}

function label(dictionary: Record<string, string>, value: unknown) {
  return typeof value === 'string' && Object.prototype.hasOwnProperty.call(dictionary, value) ? dictionary[value] : ''
}
export function sopAction(value: unknown) {
  return label(actions, value) || '其他决策'
}

function record(value: unknown): value is Record<string, unknown> {
  return !!value && typeof value === 'object' && !Array.isArray(value)
}
function text(value: unknown) { return typeof value === 'string' ? value.trim() : '' }
function lines(value: unknown) { return Array.isArray(value) ? value.map(text).filter(Boolean) : [] }

function usage(value: unknown) {
  if (!record(value)) return []
  const labels = { requests: '请求次数', inputTokens: '输入 Token', outputTokens: '输出 Token', latencyMs: '耗时（毫秒）' }
  return Object.entries(labels).flatMap(([key, title]) => {
    const n = value[key]
    return typeof n === 'number' && Number.isSafeInteger(n) && n >= 0 ? [title + ' ' + n.toLocaleString('zh-CN')] : []
  })
}

function readRun(raw: unknown) {
  if (!record(raw) || !label(modeNames, raw.mode)) return []
  const decisions = Array.isArray(raw.decisions) ? raw.decisions.filter(record).map(item => ({
    node: text(item.nodeId),
    target: text(item.targetNodeId),
    action: sopAction(item.action),
    accepted: item.accepted === true,
    reason: label(reasons, item.reason),
  })) : []
  return [{
    mode: label(modeNames, raw.mode),
    routing: label(routingNames, raw.routing),
    workflow: text(raw.toolName) || text(raw.workflowId),
    version: typeof raw.workflowVersionId === 'number' ? raw.workflowVersionId : text(raw.workflowVersionId),
    extraCalls: typeof raw.extraCalls === 'number' ? raw.extraCalls : undefined,
    usage: usage(raw.usage),
    issues: lines(raw.issues), suggestions: lines(raw.suggestions), decisions,
  }]
}

export function sopRuns(metadata?: Record<string, unknown> | null, spans?: { spanType?: string; metadata?: Record<string, unknown> }[]) {
  const runs = Array.isArray(metadata?.sopRuns) ? metadata.sopRuns.flatMap(readRun) : []
  if (runs.length) return runs
  return spans?.filter(span => span.spanType === 'SOP_REVIEW').flatMap(span => readRun(span.metadata)) ?? []
}
