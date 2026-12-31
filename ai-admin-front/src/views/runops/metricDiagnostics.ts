import type { RunSpan } from '@/types/runops'

const outcomes: Record<string, string> = {
  MATCHED: '找到候选', NO_MATCH: '检索未命中', UNAVAILABLE: '查询入口暂不可用', DENIED: '访问被明确拒绝',
  EMPTY: '有效查询未返回记录', SUCCESS: '调用成功', INCOMPLETE: '结果不完整或范围待核',
  SCHEMA_MISMATCH: '字段、时间或单位未核实', SCOPE_MISMATCH: '统计口径不符', AMBIGUOUS: '口径有歧义',
  SOURCE_CHANGED: '来源或版本有变化', FAILED: '调用失败', PENDING: '待审批', MISSING_ARGUMENT: '缺少必要条件',
}
const reasons: Record<string, string> = {
  DISPLAY_MATCH: '页面数据项匹配', FIELD_MATCH: '返回字段匹配', HYBRID: '混合检索', SCOPE_MISMATCH: '口径不符',
  AMBIGUOUS: '口径有歧义', PREREQUISITE: '前置查询', MISSING_ARGUMENT: '缺少必要条件',
}
const text = (value: unknown) => typeof value === 'string' && value.length <= 600 ? value.trim() : ''
const label = (labels: Record<string, string>, code: unknown) =>
  Object.prototype.hasOwnProperty.call(labels, text(code)) ? labels[text(code)] : '未知'
const object = (value: unknown): Record<string, unknown> =>
  value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {}
const list = (value: unknown) => Array.isArray(value) ? value.slice(0, 128).map(object) : []
function summary(span: RunSpan) {
  try { return object(JSON.parse(span.outputSummary || '{}')) }
  catch { return {} }
}

export function metricDiagnostics(spans: RunSpan[]) {
  return spans.filter(s => s.spanType === 'PROJECT_CAPABILITY' || s.metadata?.sourceType === 'PROJECT_CAPABILITY')
    .map(span => {
      const payload: Record<string, unknown> = { ...summary(span), ...span.metadata }
      const discovery = object(payload.discovery)
      const revision = discovery.semanticRevision ?? payload.semanticRevision
      const search = span.toolName === 'find_business_capabilities'
      const candidates = list(discovery.candidates).map(c => ({
        name: text(c.name), reason: label(reasons, c.reason), path: text(c.path),
        term: text(c.termKey), display: text(c.displayKey),
      })).filter(row => row.name)
      const matched = Array.isArray(payload.matchedNames) ? payload.matchedNames.slice(0, 128).map(text) : []
      for (const name of matched) {
        if (name && !candidates.some(c => c.name === name)) candidates.push({ name, reason: '未知', path: '', term: '', display: '' })
      }
      const fields = payload.outcomeCode === 'SUCCESS' ? list(payload.verifiedFields).map(field => ({
        path: text(field.path), term: text(field.termKey), display: text(field.displayKey), unit: text(field.unit),
      })).filter(field => field.path) : []
      return { span, search, candidates, fields, outcome: label(outcomes, payload.outcomeCode),
        revision: Number.isSafeInteger(revision) ? String(revision) : '未知', source: text(payload.sourceRevision) || '未知' }
    })
}
