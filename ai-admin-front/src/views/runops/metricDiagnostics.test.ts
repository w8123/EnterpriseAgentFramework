import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { metricDiagnostics } from './metricDiagnostics'
import RunMetricDiagnostics from './components/RunMetricDiagnostics.vue'

describe('run metric diagnostics', () => {
  const search = { id: 1, spanType: 'PROJECT_CAPABILITY', toolName: 'find_business_capabilities',
    outputSummary: '{"outcomeCode":"DENIED"}', metadata: { outcomeCode: 'NO_MATCH', discovery: { semanticRevision: 7,
      candidates: [{ name: 'search', reason: 'SCOPE_MISMATCH', path: 'data.amount', termKey: 'total', displayKey: 'total-list' }] } } }
  it('uses only captured business spans and does not infer denial from search failure or invalid historical summaries', () => {
    const rows = metricDiagnostics([search, { id: 2, spanType: 'TOOL', outputSummary: search.outputSummary },
      { id: 3, spanType: 'PROJECT_CAPABILITY', outputSummary: '{"outcomeCode":"DENI...' },
      { id: 4, spanType: 'PROJECT_CAPABILITY', outputSummary: search.outputSummary }])
    expect(rows.map(row => row.outcome)).toEqual(['检索未命中', '未知', '访问被明确拒绝'])
    expect(rows[0].candidates[0].reason).toBe('口径不符')
    expect(rows[0].revision).toBe('7')
    expect(rows[1].revision).toBe('未知')
  })
  it('preserves successfully verified fields and distinguishes empty queries from zero values', async () => {
    const verifiedFields = [{ path: 'data.amount', termKey: 'total', unit: '件', extra: 'private' }]
    const spans = ['SUCCESS', 'EMPTY', 'SCHEMA_MISMATCH'].map((outcomeCode, id) => ({
      id, toolName: 'demo:query', metadata: { sourceType: 'PROJECT_CAPABILITY', outcomeCode, verifiedFields },
    }))
    const wrapper = mount(RunMetricDiagnostics, { props: { spans }, global: { plugins: [ElementPlus] } })
    expect(wrapper.text()).toContain('有效查询未返回记录')
    expect(wrapper.text()).not.toContain('private')
    expect(wrapper.text().match(/data.amount/g)).toHaveLength(1)
    await wrapper.get('button').trigger('click')
    expect(wrapper.emitted('select')).toEqual([[spans[0]]])
    wrapper.unmount()
  })
})
