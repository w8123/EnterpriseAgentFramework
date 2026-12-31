import type { BusinessObject, FieldSemantics, GlossaryEntry, ProjectSemantics } from '@/api/projectSemantics'

const kind = { FLOW: '期间发生量', STOCK: '时点存量', RATIO: '比率' }
const change = { PERCENTAGE_POINT: '百分点差', RELATIVE_PERCENT: '相对变化率', ABSOLUTE: '绝对变化量' }
const polarity = { HIGHER_BETTER: '越高越好', LOWER_BETTER: '越低越好', NEUTRAL: '无优劣方向' }
const grain = { DAY: '按日', MONTH: '按月', QUARTER: '按季', YEAR: '按年' }
const scope = { PERIOD: '当期', CUMULATIVE: '累计', END: '期末', ROLLING: '滚动' }

export function metricSummary(term: GlossaryEntry, objects: ReadonlyMap<string, BusinessObject>, terms: ReadonlyMap<string, GlossaryEntry>) {
  if (term.category !== 'METRIC') return ''
  const target = term.targetTermKey && terms.get(term.targetTermKey)
  return [
    term.unit && '单位 ' + term.unit,
    term.measureKind && kind[term.measureKind],
    term.changeMode && change[term.changeMode],
    term.polarity && polarity[term.polarity],
    term.objectKeys?.length && '适用于' + term.objectKeys.map(key => objects.get(key)?.name || key).join('、'),
    term.targetTermKey && (target && target.category === 'METRIC' ? '目标指标 ' + target.term : '未登记目标 ' + term.targetTermKey),
  ].filter(Boolean).join(' · ')
}

export function metricSummaries(overview?: ProjectSemantics) {
  const objects = new Map(overview?.objects?.map(item => [item.key, item]))
  const terms = new Map(overview?.glossary.map(item => [item.key, item]))
  return new Map(overview?.glossary.map(term => [term.key, metricSummary(term, objects, terms)]))
}

export function fieldSummary(field: FieldSemantics, terms: ReadonlyMap<string, GlossaryEntry>) {
  const term = field.termKey && terms.get(field.termKey)
  return [
    field.termKey && (term && term.category === 'METRIC' ? '指标 ' + term.term : '未登记指标 ' + field.termKey),
    field.timeGrain && grain[field.timeGrain],
    field.timeScope && scope[field.timeScope],
    field.timeArg && '时间入参 ' + field.timeArg,
    field.timePath && '同行时间 ' + field.timePath,
    field.scopePath && '同行标识 ' + field.scopePath,
    field.labelPath && '同行名称 ' + field.labelPath,
    field.reasonPath && '同行原因 ' + field.reasonPath,
  ].filter(Boolean).join(' · ')
}
