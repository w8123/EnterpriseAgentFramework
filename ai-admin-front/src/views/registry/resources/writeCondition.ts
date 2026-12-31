import type { ConditionRead, WriteCondition } from '@/api/projectBusinessResources'

export const newCondition = () => ({
  mode: 'none' as 'none' | 'single' | 'difference',
  writePath: '',
  reads: [0, 1].map(() => ({
    projectCode: '', sourceKind: 'CAPABILITY' as ConditionRead['sourceKind'],
    sourceRef: '', resultPath: '', bindings: '', unchanged: '',
  })),
})
const field = /^[A-Za-z][A-Za-z0-9_]{0,63}(\.[A-Za-z][A-Za-z0-9_]{0,63}){0,4}$/
const split = (text: string) => text.trim() ? text.split(/[,，]/).map(s => s.trim()) : []

export function readCondition(form: ReturnType<typeof newCondition>): WriteCondition | undefined {
  if (form.mode === 'none' || !field.test(form.writePath)) return
  const rows: ConditionRead[] = []
  for (const row of form.reads.slice(0, form.mode === 'single' ? 1 : 2)) {
    const { projectCode, sourceKind, sourceRef, resultPath } = row
    if (sourceKind === 'MARKET_API') {
      if (!/^[1-9][0-9]{0,18}$/.test(sourceRef) || !field.test(resultPath)) return
      rows.push({ projectCode: '', sourceKind, sourceRef, resultPath, bindings: {}, unchangedPaths: [] })
      continue
    }
    const unchangedPaths = split(row.unchanged)
    const pairs = split(row.bindings).map(rule => rule.split('=').map(k => k.trim()))
    if (!projectCode || !sourceRef || !field.test(resultPath) || pairs.length > 8 || unchangedPaths.length > 8
      || !unchangedPaths.every(k => field.test(k))
      || pairs.some(pair => pair.length !== 2 || pair.some(k => !field.test(k)))
      || new Set(pairs.map(([name]) => name)).size !== pairs.length) return
    rows.push({ projectCode, sourceKind, sourceRef, resultPath, bindings: Object.fromEntries(pairs), unchangedPaths })
  }
  return { writePath: form.writePath, primary: rows[0], subtract: rows[1] }
}

export function conditionKey(rule?: WriteCondition | null, versions = true) {
  const item = (r?: ConditionRead | null) => r && [r.projectCode, r.sourceKind, r.sourceRef, r.resultPath,
    Object.entries(r.bindings).sort(), r.unchangedPaths, versions ? r.version : '']
  return rule ? JSON.stringify([rule.writePath, item(rule.primary), item(rule.subtract)]) : ''
}

export function describeCondition(rule: WriteCondition) {
  const source = (row: ConditionRead) => {
    if (row.sourceKind === 'MARKET_API')
      return ['API 市场固定连接 ' + row.sourceRef, row.resultPath, row.version].join(' · ')
    const mapping = Object.entries(row.bindings).map(([to, from]) => from + ' → ' + to).join('、')
    return [row.projectCode, row.sourceKind, row.sourceRef, row.resultPath, mapping,
      row.unchangedPaths.length && '固定 ' + row.unchangedPaths.join('、'), row.version].filter(Boolean).join(' · ')
  }
  return rule.writePath + ' 须为正且等于（' + source(rule.primary) + '）'
    + (rule.subtract ? '减去（' + source(rule.subtract) + '）' : '')
}
