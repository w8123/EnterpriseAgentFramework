import { describe, expect, it } from 'vitest'
import { parsePersonalSearch, searchExamples } from './personalSearch'

const now = new Date(2026, 11, 27, 15, 17) // Sunday in the browser's local calendar.
const day = (dayOfMonth: number) => new Date(2026, 11, dayOfMonth).getTime()

describe('personal directory intent parser', () => {
  it('uses the queue receipt for work explicitly delegated yesterday', () => {
    const search = parsePersonalSearch(searchExamples[0], now)
    expect(search).toMatchObject({
      scope: 'work', keyword: '', kind: 'delegation', searchMode: 'open',
      delegatedFrom: day(26), delegatedUntil: day(27),
    })
    expect(search.updatedFrom).toBeUndefined()
    expect(search.updatedUntil).toBeUndefined()
    expect(search.dateLabel).toContain('委托于 2026/12/26')
    expect(search.dateLabel).toContain('浏览器时区')
  })
  it('requires both conversation terms and orders by recent activity without inventing a date', () => {
    const search = parsePersonalSearch(searchExamples[1], now)
    expect(search).toMatchObject({ scope: 'chat', keyword: '华东 销售', matchAll: true })
    expect(search.labels).toContain('最近更新优先')
    expect(search.updatedFrom).toBeUndefined()
    expect(search.updatedUntil).toBeUndefined()
  })
  it('narrows recent unhandled approvals to my approval queue, not every unfinished task', () => {
    expect(parsePersonalSearch(searchExamples[2], now)).toMatchObject({
      scope: 'work', tab: 'todo', searchMode: 'approvals', keyword: '',
      updatedFrom: day(21), updatedUntil: day(28),
    })
  })
  it('finds outcomes and reports once per item from Monday through today', () => {
    expect(parsePersonalSearch(searchExamples[3], now)).toMatchObject({
      scope: 'work', searchMode: 'results', keyword: '',
      updatedFrom: day(21), updatedUntil: day(28),
    })
    expect(parsePersonalSearch('本周的工作成果', new Date(2027, 0, 1))).toMatchObject({
      updatedFrom: day(28), updatedUntil: new Date(2027, 0, 2).getTime(),
    })
  })
  it.each([
    ['近 3 天未读汇报', { tab: 'report', searchMode: 'unreadReports', updatedFrom: day(25), keyword: '' }],
    ['昨天委托的任务', { kind: 'delegation', delegatedFrom: day(26), delegatedUntil: day(27), keyword: '' }],
    ['我交给 AI 的任务昨天有哪些更新', { kind: 'delegation', updatedFrom: day(26), updatedUntil: day(27), keyword: '' }],
    ['昨天更新过的 AI 委托任务', { kind: 'delegation', updatedFrom: day(26), updatedUntil: day(27), keyword: '' }],
    ['上周的工作', { scope: 'work', updatedFrom: day(14), updatedUntil: day(21), keyword: '' }],
    ['上月的对话', { scope: 'chat', updatedFrom: new Date(2026, 10, 1).getTime(), updatedUntil: day(1) }],
    ['最近一次关于合同审批的对话', { scope: 'chat', keyword: '合同审批' }],
    ['帮我找上次分析华东区销售总额的对话', { scope: 'chat', keyword: '华东 销售总额' }],
    ['我上次分析华南区销售的对话', { scope: 'chat', keyword: '华南 销售' }],
    ['帮我找包含客户调查整理的对话', { scope: 'chat', keyword: '客户调查整理' }],
    ['帮我找一下本周含 100% 的对话', { scope: 'chat', keyword: '含 100%', matchAll: true }],
    ['昨天的合同审批', { scope: 'work', keyword: '合同', searchMode: 'approvals' }],
    ['本周已完成的任务', { scope: 'work', tab: 'done', keyword: '' }],
    ['帮我查一下本周有哪些待办', { scope: 'work', tab: 'todo', keyword: '' }],
  ])('recognizes %s', (text, expected) => {
    expect(parsePersonalSearch(text, now)).toMatchObject(expected)
  })
  it.each(['华东区销售', '上海审批单', '100% _!', 'ERP 2026', '昨天报价', '明天的工作', '最近三个月的对话',
    '昨天和今天的汇报', '帮我写一封邮件', '季度工作报告'])('preserves literal terms in %s', text => {
    expect(parsePersonalSearch(text, now)).toEqual({ interpreted: false, scope: 'both', keyword: text, labels: [] })
  })
})
