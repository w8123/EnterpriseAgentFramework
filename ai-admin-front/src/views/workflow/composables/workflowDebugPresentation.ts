import type { ConversationMessage } from '@/conversation'
import type {
  WorkflowDebugRunResult,
  WorkflowDebugSessionView,
  WorkflowDebugStepResult,
} from '@/types/workflow'
import {
  extractStepTokenBreakdown,
  formatTokenPair,
  type StepTokenBreakdown,
} from '@/views/workflow/studio-canvas/workflowTraceMetrics'
import { debugStepStatus } from '@/views/workflow/composables/workflowStudioTrace'

export type DebugPanelTab = 'steps' | 'variables' | 'runs'

export const PANEL_TABS: { label: string; value: DebugPanelTab }[] = [
  { label: '节点轨迹', value: 'steps' },
  { label: '变量', value: 'variables' },
  { label: '最近运行', value: 'runs' },
]

export const DEBUG_NODE_TYPE_LABELS: Record<string, string> = {
  USER_INPUT: '用户输入',
  INTERACTION: '交互',
  PAGE_ACTION: '页面动作',
  LLM: '大模型',
  TOOL: '业务方法 / API',
  KNOWLEDGE_RETRIEVAL: '知识检索',
  KNOWLEDGE_WRITE: '知识写入',
  IF_ELSE: '条件分支',
  INTENT_CLASSIFIER: '意图分类',
  VARIABLE_ASSIGN: '变量赋值',
  VARIABLE_AGGREGATOR: '变量聚合',
  TEMPLATE: '文本模板',
  PARAMETER_EXTRACT: '参数提取',
  HTTP_REQUEST: 'HTTP 请求',
  ANSWER: '回复',
  CODE: '代码执行',
  LIST_OPERATOR: '列表处理',
  LOOP: '循环控制',
  PARALLEL: '并行分支',
  SUB_WORKFLOW: '子流程',
  HUMAN_APPROVAL: '人工确认',
  DOCUMENT_EXTRACT: '文档抽取',
  FILE_INPUT: '文件输入',
  FILE_OUTPUT: '文件输出',
  MCP_CALL: 'MCP 调用',
  SKILL: 'Skill 节点',
}

export interface VariableGroup {
  key: string
  label: string
  hint: string
  items: { name: string; path: string; value: unknown }[]
}

export const VARIABLE_GROUPS: { key: string; label: string; hint: string }[] = [
  { key: 'params', label: '开始输入', hint: 'params.字段名' },
  { key: 'conversation', label: '会话变量 (conversation)', hint: 'conversation.名称' },
  { key: 'var', label: '业务变量', hint: 'var.名称（节点设置的输出别名）' },
  { key: 'nodeOutput', label: '节点输出', hint: 'nodeOutput.节点ID' },
  { key: 'sys', label: '系统变量', hint: 'sys.名称' },
  { key: 'env', label: '环境变量', hint: 'env.名称' },
]

export interface RunSummaryMeta {
  statusClass: string
  statusText: string
  stepCount: number
  totalElapsedMs: number
  promptTokens: number
  completionTokens: number
  totalTokens: number
  traceId: string
}

export interface StepMetricsInfo {
  model?: string
  tokens: StepTokenBreakdown
  sharePct: number
}

export function formatDebugNodeType(type?: string) {
  if (!type) return ''
  return DEBUG_NODE_TYPE_LABELS[type.toUpperCase()] || type
}

export function isStructuredPayload(value: unknown): boolean {
  return value !== null && typeof value === 'object'
}

export function hasContent(value: unknown): boolean {
  if (value == null) return false
  if (typeof value === 'object') return Object.keys(value as object).length > 0
  return String(value).trim() !== ''
}

export function runStatusClass(status?: string) {
  const normalized = (status || '').toUpperCase()
  if (['SUCCESS', 'COMPLETED', 'OK'].includes(normalized)) return 'is-success'
  if (['FAILED', 'ERROR', 'TIMED_OUT', 'CANCELLED'].includes(normalized)) return 'is-error'
  return 'is-waiting'
}

export function runStatusText(status?: string) {
  const cls = runStatusClass(status)
  if (cls === 'is-success') return '成功'
  if (cls === 'is-error') return '失败'
  return status || '进行中'
}

export function debugStepStatusClass(status?: string) {
  return `is-${debugStepStatus(status)}`
}

export function debugSessionVisualClass(status?: string) {
  const normalized = (status || '').trim().toUpperCase()
  if (normalized === 'RUNNING') return 'is-running'
  if (!normalized) return 'is-idle'
  return debugStepStatusClass(status)
}

export function computeRunSummaryMeta(
  steps: WorkflowDebugStepResult[],
  runResult: WorkflowDebugRunResult | null,
  session: WorkflowDebugSessionView | null,
  currentTraceId: string,
): RunSummaryMeta | null {
  if (!steps.length && !runResult && !session) return null
  const rawStatus =
    session?.status ||
    runResult?.status ||
    (steps.some((s) => debugStepStatus(s.status) === 'error') ? 'FAILED' : 'COMPLETED')
  const totalElapsedMs = steps.reduce(
    (acc, s) => acc + (typeof s.elapsedMs === 'number' && Number.isFinite(s.elapsedMs) ? s.elapsedMs : 0),
    0,
  )
  let promptTokens = 0
  let completionTokens = 0
  let totalTokens = 0
  for (const s of steps) {
    const usage = extractStepTokenBreakdown(s)
    promptTokens += usage.prompt
    completionTokens += usage.completion
    totalTokens += usage.total
  }
  return {
    statusClass: runStatusClass(rawStatus),
    statusText: runStatusText(rawStatus),
    stepCount: steps.length,
    totalElapsedMs,
    promptTokens,
    completionTokens,
    totalTokens,
    traceId: currentTraceId || runResult?.traceId || session?.traceId || '',
  }
}

export function formatStepTokens(step: WorkflowDebugStepResult): string {
  return formatTokenPair(extractStepTokenBreakdown(step))
}

export function stepMetricsInfo(step: WorkflowDebugStepResult, totalElapsed: number): StepMetricsInfo | null {
  const tokens = extractStepTokenBreakdown(step)
  const elapsedMs =
    typeof step.elapsedMs === 'number' && Number.isFinite(step.elapsedMs) && step.elapsedMs > 0
      ? step.elapsedMs
      : 0
  const sharePct = totalElapsed > 0 && elapsedMs > 0 ? Math.round((elapsedMs / totalElapsed) * 100) : 0
  if (!tokens.model && tokens.total <= 0 && sharePct <= 0) return null
  return { model: tokens.model, tokens, sharePct }
}

export function extractStructuredOutput(step: WorkflowDebugStepResult): Record<string, unknown> | null {
  const candidates = [step.rawOutput, step.artifact, step.output]
  for (const candidate of candidates) {
    if (!candidate || typeof candidate !== 'object' || Array.isArray(candidate)) continue
    const record = candidate as Record<string, unknown>
    if (
      record.structuredOutput &&
      typeof record.structuredOutput === 'object' &&
      !Array.isArray(record.structuredOutput)
    ) {
      return record.structuredOutput as Record<string, unknown>
    }
  }
  return null
}

export function extractStepLogs(step: WorkflowDebugStepResult): string[] {
  const candidates = [step.output, step.rawOutput, step.artifact]
  for (const candidate of candidates) {
    if (!candidate || typeof candidate !== 'object' || Array.isArray(candidate)) continue
    const record = candidate as Record<string, unknown>
    if (Array.isArray(record.logs) && record.logs.length > 0) {
      return record.logs.map((line) => String(line))
    }
  }
  return []
}

export function extractStepTraceSummary(step: WorkflowDebugStepResult): Record<string, unknown> | null {
  const candidates = [step.rawOutput, step.artifact, step.output]
  for (const candidate of candidates) {
    if (!candidate || typeof candidate !== 'object' || Array.isArray(candidate)) continue
    const record = candidate as Record<string, unknown>
    if (
      record.traceSummary
      && typeof record.traceSummary === 'object'
      && !Array.isArray(record.traceSummary)
    ) {
      return record.traceSummary as Record<string, unknown>
    }
  }
  return null
}

export function formatStepSandboxBadges(step: WorkflowDebugStepResult): string[] {
  const summary = extractStepTraceSummary(step)
  if (!summary) return []
  const badges: string[] = []
  const nodeType = String(step.nodeType || '').toUpperCase()
  if (nodeType === 'SKILL') {
    if (typeof summary.skill === 'string' && summary.skill) {
      const ver = typeof summary.version === 'string' && summary.version ? `@v${summary.version}` : ''
      badges.push(`Skill ${summary.skill}${ver}`)
    }
    if (typeof summary.mode === 'string' && summary.mode) {
      badges.push(summary.mode === 'AI' ? 'AI 驱动' : '脚本模式')
    }
    if (typeof summary.scriptPath === 'string' && summary.scriptPath) {
      badges.push(`脚本 ${summary.scriptPath}`)
    }
    if (typeof summary.rounds === 'number') {
      badges.push(`推理 ${summary.rounds} 轮`)
    }
    if (typeof summary.scriptCallCount === 'number' && summary.scriptCallCount > 0) {
      badges.push(`脚本调用 ${summary.scriptCallCount} 次`)
    }
    if (typeof summary.outputFileCount === 'number' && summary.outputFileCount > 0) {
      badges.push(`产物 ${summary.outputFileCount} 个`)
    }
  } else if (nodeType === 'CODE' && summary.executionMode === 'SANDBOX') {
    badges.push('独立沙箱')
  }
  if (typeof summary.environmentId === 'string' && summary.environmentId) {
    badges.push(`环境 ${summary.environmentId}`)
  }
  if (typeof summary.sandboxBackend === 'string' && summary.sandboxBackend) {
    badges.push(`后端 ${summary.sandboxBackend}`)
  }
  return badges
}

/** Loop bodies run the same node several times; number each repeat. */
export function computeStepOccurrence(steps: WorkflowDebugStepResult[]): number[] {
  const seen = new Map<string, number>()
  return steps.map((step) => {
    const count = (seen.get(step.nodeId) || 0) + 1
    seen.set(step.nodeId, count)
    return count
  })
}

export function buildVariableGroups(snapshot: unknown): VariableGroup[] {
  if (!snapshot || typeof snapshot !== 'object') return []
  const groups: VariableGroup[] = []
  for (const group of VARIABLE_GROUPS) {
    const value = (snapshot as Record<string, unknown>)[group.key]
    if (!value || typeof value !== 'object' || Array.isArray(value)) continue
    const items = Object.entries(value as Record<string, unknown>)
      .filter(([name]) => !name.startsWith('__'))
      .map(([name, item]) => ({ name, path: `${group.key}.${name}`, value: item }))
    if (items.length) groups.push({ ...group, items })
  }
  const lastOutput = (snapshot as Record<string, unknown>).lastOutput
  if (lastOutput !== undefined) {
    groups.push({
      key: 'last',
      label: '最近一次输出',
      hint: 'lastOutput',
      items: [{ name: 'lastOutput', path: 'lastOutput', value: lastOutput }],
    })
  }
  return groups
}

export function resolveWorkflowStatusHint(message: ConversationMessage, steps: WorkflowDebugStepResult[]) {
  if (message.role !== 'assistant') return undefined
  if (message.status !== 'pending' && message.status !== 'streaming') return undefined
  if (steps.length) {
    const current = steps[steps.length - 1]
    const nodeLabel = current.nodeName || current.nodeType || current.nodeId
    if (nodeLabel) return `当前节点：${nodeLabel}`
  }
  return 'Workflow 运行中'
}

export function workflowThinkingStepState(status?: string): 'complete' | 'active' | 'pending' | 'error' {
  const normalized = (status || '').trim().toUpperCase()
  if (normalized === 'RUNNING' || normalized === 'EXECUTING' || normalized === 'WAITING') return 'active'
  if (normalized === 'ERROR' || normalized === 'FAILED' || normalized === 'FAILURE' || normalized === 'FAIL') {
    return 'error'
  }
  if (['SUCCESS', 'OK', 'COMPLETED'].includes(normalized)) return 'complete'
  return 'pending'
}

/** 仅展示安全节点结构信息；input/output/statePatch 留在右侧轨迹面板 */
export function resolveWorkflowThinkingPresentation(
  message: ConversationMessage,
  steps: WorkflowDebugStepResult[],
) {
  if (message.role !== 'assistant') return undefined
  if (message.status !== 'pending' && message.status !== 'streaming') return undefined
  if (!steps.length) return undefined
  return {
    label: `节点执行 ${steps.length} 步`,
    count: steps.length,
    steps: steps.map((step, index) => {
      const title = step.nodeName || step.nodeType || step.nodeId || `节点 ${index + 1}`
      const parts = [
        step.nodeType ? `类型 ${step.nodeType}` : '',
        step.status ? `状态 ${step.status}` : '',
        step.route ? `路由 ${step.route}` : '',
        step.nextNodeId ? `下一节点 ${step.nextNodeId}` : '',
      ].filter(Boolean)
      return {
        id: `wf-step-${step.index ?? index}-${step.nodeId || 'node'}`,
        title,
        detail: parts.length ? parts.join(' · ') : undefined,
        state: workflowThinkingStepState(step.status),
      }
    }),
  }
}
