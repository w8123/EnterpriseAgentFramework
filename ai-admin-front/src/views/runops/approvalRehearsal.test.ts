import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import type { WorkflowWorkingCopyState } from '@/types/workflow'
import type { EvalOpsDatasetItem, EvalOpsExperimentDetail, RehearsalScenario } from '@/types/agentEval'
import { casePayload, draftCase, rehearsalGuide, rehearsalIssues, scenarioRows } from './approvalRehearsal'
import RehearsalCases from './components/RehearsalCases.vue'

const copy = {
  graphSpecJson: JSON.stringify({
    entryNodeId: 'check', exitNodeIds: ['answer', 'cancel'],
    inputSchema: { properties: { question: { type: 'string' }, qty: { type: 'integer' } }, required: ['question', 'qty'] },
    nodes: [
      { id: 'check', type: 'TOOL', name: '查库存', config: { inputMapping: { count: 'params.qty' } } },
      { id: 'submit', type: 'TOOL', name: '提交' },
      { id: 'decision', type: 'HUMAN_APPROVAL', name: '审批' },
      { id: 'cancel', type: 'ANSWER', config: { template: '已取消' } },
      { id: 'answer', type: 'ANSWER', config: { template: '提交回执 {{ nodeOutput.submit }}' } },
    ],
    edges: [
      { from: 'check', to: 'decision', condition: 'always' },
      { from: 'decision', to: 'cancel', condition: 'route:rejected' },
      { from: 'decision', to: 'submit', condition: 'route:approved' },
      { from: 'submit', to: 'answer', condition: 'always' },
    ],
  }),
  improvementReview: { rehearsal: { approvalIds: ['decision'], tools: [
    { nodeId: 'check', qualifiedName: 'stock', inputFields: ['count'] },
    { nodeId: 'submit', qualifiedName: 'write', inputFields: [] },
  ] } },
} as unknown as WorkflowWorkingCopyState
const guide = rehearsalGuide(copy)!
function sample() {
  const draft = draftCase(guide, 'sample')
  draft.question = '调拨 2 件'
  draft.input = '{"qty":2}'
  draft.tools[0].input = '{"count":2}'
  draft.tools[0].output = '{"available":4}'
  draft.tools[0].json = true
  draft.tools[1].output = 'SIM-001'
  draft.answer = '提交回执 SIM-001'
  return draft
}
describe('审批演练', () => {
  it('沿批准主路径和每个拒绝分支找到回复，忽略节点名、排列顺序及中间模板', () => {
    const graph = {
      entryNodeId: 'first', exitNodeIds: ['answer', 'cancelLater', 'receipt'],
      nodes: [
        { id: 'answer', type: 'ANSWER', config: { template: '首步取消' } },
        { id: 'format', type: 'TEMPLATE', config: { template: '内部变量，不能当回复' } },
        { id: 'receipt', type: 'ANSWER', config: { template: '已提交' } },
        { id: 'cancelLater', type: 'ANSWER', config: { template: '已停止 {{ previousOutput }}' } },
        { id: 'first', type: 'HUMAN_APPROVAL' }, { id: 'last', type: 'HUMAN_APPROVAL' },
        { id: 'merge', type: 'VARIABLE_ASSIGN' },
      ],
      edges: [
        { from: 'last', condition: 'route:rejected', to: 'merge' },
        { from: 'merge', condition: 'always', to: 'cancelLater' },
        { from: 'first', condition: 'route:approved', to: 'last' },
        { from: 'first', condition: 'route:rejected', to: 'format' },
        { from: 'format', condition: 'always', to: 'answer' },
        { from: 'last', condition: 'route:approved', to: 'receipt' },
      ],
    }
    const original = rehearsalGuide({ ...copy, graphSpecJson: JSON.stringify(graph), improvementReview: {
      ...copy.improvementReview!, rehearsal: { approvalIds: ['last', 'first'], tools: [] } } })!
    expect(original.answer).toBe('已提交')
    expect(original.approvals.map(a => a.template)).toEqual(['已停止 {{ previousOutput }}', '首步取消'])
    expect(draftCase(original, 'test').approvals.map(a => a.answer)).toEqual(['', '首步取消'])
  })

  it.each(['missing', 'fork', 'cycle', 'reject-loop', 'rejoin', 'unknown-entry'])('异常拓扑 %s 不猜回复，保留演练字段', mode => {
    const graph = JSON.parse(copy.graphSpecJson)
    if (mode === 'missing') graph.edges[1].to = 'absent'
    if (mode === 'fork') graph.edges.push({ from: 'decision', to: 'answer', condition: 'route:rejected' })
    if (mode === 'cycle') graph.edges[3].to = 'check'
    if (mode === 'reject-loop') {
      graph.nodes.push({ id: 'format', type: 'TEMPLATE', config: { template: '内部取消参数' } })
      graph.edges[1].to = 'format'
      graph.edges.push({ from: 'format', condition: 'always', to: 'format' })
    }
    if (mode === 'rejoin') graph.edges[1].to = 'answer'
    if (mode === 'unknown-entry') graph.entryNodeId = 'missing'
    const invalid = rehearsalGuide({ ...copy, graphSpecJson: JSON.stringify(graph) })!
    expect(invalid.approvals[0].template).toBe('')
    expect(invalid.answer).toBe('')
    expect(invalid.tools[0].mapping).toEqual({ count: 'params.qty' })
  })

  it('只用服务端描述决定评测模式，取真实图的字段、审批和模板引导填写', () => {
    expect(rehearsalGuide({ ...copy, improvementReview: null })).toBeUndefined()
    expect(guide.tools[0].mapping).toEqual({ count: 'params.qty' })
    expect(guide.answer).toBe('提交回执 {{ nodeOutput.submit }}')
    expect(guide.approvals[0].template).toBe('已取消')
    const blank = casePayload(draftCase(guide, 'new'))
    expect(rehearsalIssues([blank], guide).join()).toContain('请填写流程输入 qty')
    expect(rehearsalIssues([blank], guide).join()).toContain('非空模拟回执')
  })

  it('分别传递用户参数、独立的预期映射、无参工具、文本与 JSON 模拟回执', () => {
    const item = casePayload(sample())
    expect(item.input).toEqual({ params: { question: '调拨 2 件', qty: 2 } })
    expect(item.expected).toEqual({ success: true, answerEquals: '提交回执 SIM-001',
      rehearsal: { toolInputs: { check: { count: 2 }, submit: {} }, rejectAnswers: { decision: '已取消' } } })
    expect(item.metadata).toEqual({ rehearsal: { toolOutputs: { check: { available: 4 }, submit: 'SIM-001' } } })
    expect(rehearsalIssues([item], guide)).toEqual([])
    expect(casePayload(draftCase(guide, 'copy', item))).toEqual(item)
    expect(rehearsalIssues([{ ...item, enabled: false }], guide)[0]).toContain('至少启用')
  })

  it('保留审批且没有工具时使用三个显式对象', () => {
    const approvalOnly = { ...guide, tools: [] }
    const draft = draftCase(approvalOnly, 'approval')
    draft.input = '{"qty":1}'
    draft.question = '审批'
    draft.answer = '已确认'
    const item = casePayload(draft)
    expect(item.metadata?.rehearsal).toEqual({ toolOutputs: {} })
    expect(item.expected?.rehearsal).toEqual({ toolInputs: {}, rejectAnswers: { decision: '已取消' } })
    expect(rehearsalIssues([item], approvalOnly)).toEqual([])
  })

  it('HTTP API 的扁平字段保留零值、null 和省略值，业务方法仍拒绝缺失的映射', () => {
    const tool = { nodeId: 'step', qualifiedName: 'http-api:1', inputFields: ['body.amount', 'queryParams.of', 'pathParams.id'] }
    const http = rehearsalGuide({ ...copy, improvementReview: { ...copy.improvementReview!,
      rehearsal: { approvalIds: ['decision'], tools: [tool] } } })!
    const row = draftCase(http, 'request')
    row.input = '{"qty":1}'
    row.question = '请求'
    row.answer = '成功'
    row.tools[0].input = '{"body.amount":0,"queryParams.of":null}'
    row.tools[0].output = '模拟回执'
    const payload = casePayload(row)
    expect(payload.expected?.rehearsal).toMatchObject({ toolInputs: { step: { 'body.amount': 0, 'queryParams.of': null } } })
    expect(rehearsalIssues([payload], http)).toEqual([])
    http.tools[0].http = false
    expect(rehearsalIssues([payload], http).join()).toContain('预期入参')
  })

  it('区分格式错误、参数类型、缺失预期和重复回复，拒绝拿普通用例冒充演练', () => {
    const draft = sample()
    draft.input = '{"qty":"2"}'
    draft.tools[0].input = '{}'
    draft.approvals[0].answer = draft.answer
    const problems = rehearsalIssues([casePayload(draft)], guide).join()
    expect(problems).toContain('应为 integer')
    expect(problems).toContain('预期入参')
    expect(problems).toContain('拒绝回复不能与批准回复相同')
    draft.tools[0].output = 'not-json'
    expect(() => casePayload(draft)).toThrow('模拟回执')
    expect(rehearsalIssues([{ expected: { success: true } }], guide).length).toBeGreaterThan(0)
  })

  it('显示实际演练回复、失败或缺失分支，不能把完成标成通过', () => {
    const datasetItem = { id: 8, ...casePayload(sample()) } as EvalOpsDatasetItem
    const scenarios: RehearsalScenario[] = [
      { kind: 'APPROVED', passed: true, message: '映射已核对', calls: ['check', 'submit'], approvals: { decision: 'APPROVED' } },
      { kind: 'REJECTED', nodeId: 'decision', passed: false, message: '拒绝后仍有调用', calls: ['check', 'submit'], approvals: { decision: 'REJECTED' } },
      { kind: 'TOOL_FAILURE', nodeId: 'check', passed: true, message: '按预期中止', calls: ['check'], approvals: {} },
    ]
    expect(scenarioRows(guide.contract, scenarios).filter(s => !s.result).map(s => s.nodeId)).toEqual(['submit'])
    const experiment = { variants: [], items: [{
      datasetItemId: 8, status: 'COMPLETED', assertionPassed: true, answer: '模拟返回 SIM-001',
      executionMetadata: { rehearsal: { passed: true, scenarios } },
    }] } as unknown as EvalOpsExperimentDetail
    const wrapper = mount(RehearsalCases, { props: { items: [datasetItem], guide, experiment } })
    expect(wrapper.text()).toContain('模拟返回 SIM-001')
    expect(wrapper.text()).toContain('拒绝后仍有调用')
    expect(wrapper.text()).toContain('缺少场景结果')
    expect(wrapper.text()).not.toContain('演练通过')
    wrapper.unmount()
  })
})
