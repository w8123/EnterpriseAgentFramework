import type { WorkflowDebugStepResult } from '@/types/workflow'
import { debugStepStatus } from '@/views/workflow/composables/workflowStudioTrace'

export interface StepTokenBreakdown {
  prompt: number
  completion: number
  total: number
  model?: string
  provider?: string
}

export interface TraceWaterfallRow {
  index: number
  nodeId: string
  label: string
  nodeType: string
  status: 'success' | 'error' | 'waiting' | 'running' | 'pending'
  elapsedMs: number
  offsetMs: number
  offsetPct: number
  widthPct: number
  sharePct: number
  tokens: StepTokenBreakdown
  isSlowest: boolean
  errorMessage?: string
}

export interface TraceWaterfallSummary {
  totalElapsedMs: number
  promptTokens: number
  completionTokens: number
  totalTokens: number
  promptRatioPct: number
  slowestIndex: number | null
  rows: TraceWaterfallRow[]
}

function nonNegativeInt(obj: Record<string, unknown>, ...keys: string[]): number {
  for (const key of keys) {
    const val = obj[key]
    if (typeof val === 'number' && Number.isFinite(val) && val >= 0) return Math.round(val)
    if (typeof val === 'string' && val.trim() !== '') {
      const parsed = Number(val)
      if (Number.isFinite(parsed) && parsed >= 0) return Math.round(parsed)
    }
  }
  return 0
}

function nonEmptyString(obj: Record<string, unknown>, ...keys: string[]): string | undefined {
  for (const key of keys) {
    const val = obj[key]
    if (typeof val === 'string' && val.trim()) return val.trim()
  }
  return undefined
}

export function extractStepTokenBreakdown(step: WorkflowDebugStepResult): StepTokenBreakdown {
  const candidates = [step.rawOutput, step.output, step.artifact]
  let model: string | undefined
  let provider: string | undefined
  for (const candidate of candidates) {
    if (!candidate || typeof candidate !== 'object' || Array.isArray(candidate)) continue
    const record = candidate as Record<string, unknown>
    model ||= nonEmptyString(record, 'model', 'modelName')
    provider ||= nonEmptyString(record, 'provider')
    const usage = (record.usage && typeof record.usage === 'object' && !Array.isArray(record.usage)
      ? record.usage
      : record.tokenUsage && typeof record.tokenUsage === 'object' && !Array.isArray(record.tokenUsage)
        ? record.tokenUsage
        : null) as Record<string, unknown> | null
    if (!usage) continue
    const prompt = nonNegativeInt(usage, 'promptTokens', 'prompt_tokens', 'inputTokens', 'input_tokens')
    const completion = nonNegativeInt(usage, 'completionTokens', 'completion_tokens', 'outputTokens', 'output_tokens')
    const total = nonNegativeInt(usage, 'totalTokens', 'total_tokens') || (prompt + completion)
    if (total > 0) {
      return { prompt, completion, total, model, provider }
    }
  }
  return { prompt: 0, completion: 0, total: 0, model, provider }
}

function normalizeStatus(raw?: string): TraceWaterfallRow['status'] {
  const s = debugStepStatus(raw)
  if (s === 'success' || s === 'error' || s === 'waiting' || s === 'running') return s
  return 'pending'
}

export function buildTraceWaterfall(steps: WorkflowDebugStepResult[]): TraceWaterfallSummary {
  if (!steps || !steps.length) {
    return {
      totalElapsedMs: 0,
      promptTokens: 0,
      completionTokens: 0,
      totalTokens: 0,
      promptRatioPct: 0,
      slowestIndex: null,
      rows: [],
    }
  }

  let cursorMs = 0
  let slowestIndex: number | null = null
  let slowestMs = -1
  let promptTokens = 0
  let completionTokens = 0
  let totalTokens = 0

  const rawRows = steps.map((step, index) => {
    const elapsedMs = typeof step.elapsedMs === 'number' && Number.isFinite(step.elapsedMs) && step.elapsedMs >= 0
      ? Math.round(step.elapsedMs)
      : 0
    const offsetMs = cursorMs
    cursorMs += elapsedMs
    if (elapsedMs > slowestMs && elapsedMs > 0) {
      slowestMs = elapsedMs
      slowestIndex = index
    }
    const tokens = extractStepTokenBreakdown(step)
    promptTokens += tokens.prompt
    completionTokens += tokens.completion
    totalTokens += tokens.total
    return {
      index,
      nodeId: step.nodeId || `step_${index + 1}`,
      label: step.nodeName || step.nodeId || `步骤 ${index + 1}`,
      nodeType: step.nodeType || step.eventType || '',
      status: normalizeStatus(step.status),
      elapsedMs,
      offsetMs,
      tokens,
      errorMessage: step.errorMessage,
    }
  })

  const totalElapsedMs = cursorMs
  const denom = Math.max(1, totalElapsedMs)
  const rows: TraceWaterfallRow[] = rawRows.map((row) => {
    const offsetPct = totalElapsedMs > 0 ? Math.min(98, (row.offsetMs / denom) * 100) : 0
    const rawWidthPct = totalElapsedMs > 0 ? (row.elapsedMs / denom) * 100 : (100 / rawRows.length)
    const widthPct = Math.max(row.elapsedMs > 0 ? 2.5 : 1.5, Math.min(100 - offsetPct, rawWidthPct))
    const sharePct = totalElapsedMs > 0 ? Math.round((row.elapsedMs / denom) * 100) : 0
    return {
      ...row,
      offsetPct: Number(offsetPct.toFixed(2)),
      widthPct: Number(widthPct.toFixed(2)),
      sharePct,
      isSlowest: slowestIndex === row.index && rawRows.length > 1,
    }
  })

  const tokenSumForRatio = promptTokens + completionTokens
  const promptRatioPct = tokenSumForRatio > 0
    ? Math.round((promptTokens / tokenSumForRatio) * 100)
    : 0

  return {
    totalElapsedMs,
    promptTokens,
    completionTokens,
    totalTokens,
    promptRatioPct,
    slowestIndex,
    rows,
  }
}

export function formatTokenPair(tokens: StepTokenBreakdown): string {
  if (tokens.total <= 0) return ''
  if (tokens.prompt > 0 || tokens.completion > 0) {
    return `入 ${tokens.prompt} / 出 ${tokens.completion}`
  }
  return `${tokens.total} tok`
}
