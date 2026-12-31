import { actionInputs, firstNonEmptyText } from '@/utils/studio/values'
import type { EvalOpsDatasetItem, EvalOpsDatasetItemInput, RehearsalScenario } from '@/types/agentEval'
import type { WorkflowRehearsal, WorkflowWorkingCopyState } from '@/types/workflow'

type Json = Record<string, unknown>
const isObject = (v: unknown): v is Json => !!v && typeof v === 'object' && !Array.isArray(v)
function object(v: unknown): Json { return isObject(v) ? v : {} }
function text(v: unknown) { return typeof v === 'string' ? v : '' }
function missing(v: unknown) { return v == null || (typeof v === 'string' && !v.trim()) }
function parse(s: string): unknown {
  try { return JSON.parse(s) } catch { return undefined }
}
export function formatJson(value: unknown) { return JSON.stringify(value, null, 2) }
function skeleton(keys: string[]) { return Object.fromEntries(keys.map(k => [k, ''])) }

// Follow only the unambiguous paths accepted by RuntimeSimulationGraph. A malformed
// graph removes the hints, never the editor or the server's independent checks.
function replyHints(graph: Json, nodes: Json[], edges: Json[], approvals: string[]) {
  const byId = new Map(nodes.map(n => [text(n.id), n]))
  if (byId.has('') || byId.size !== nodes.length) return
  const gates = new Set(approvals)
  const exits = Array.isArray(graph.exitNodeIds) ? new Set(graph.exitNodeIds) : undefined
  const paths = new Map<string, Map<string, string>>()
  for (const edge of edges) {
    const from = text(edge.from)
    const to = text(edge.to)
    const condition = text(edge.condition)
    const route = gates.has(from) ? condition.replace(/^route:/, '') : condition
    const links = paths.get(from) ?? new Map<string, string>()
    if (edge.allowLoop || !byId.has(from) || !byId.has(to) || links.has(route)) return
    links.set(route, to)
    paths.set(from, links)
  }

  const main = new Set<string>()
  const visited = new Set<string>()
  const local = new Set(['TEMPLATE', 'VARIABLE_ASSIGN', 'VARIABLE_AGGREGATOR', 'LIST_OPERATOR'])
  function walk(start: string | undefined, rejecting = false): string | undefined {
    const seen = rejecting ? new Set<string>() : main
    let id = start
    while (id) {
      if (seen.has(id) || (rejecting && main.has(id))) return
      seen.add(id)
      visited.add(id)
      const n = byId.get(id)
      if (!n) return
      const links = paths.get(id)
      if (n.type === 'ANSWER') {
        const config = object(n.config)
        if (links || (exits && !exits.has(id)) || String(config.continueAfterAnswer).toLowerCase() === 'true') return
        return firstNonEmptyText(config.template, config.answer, config.content, config.message)
      }
      if (!links || exits?.has(id) || (rejecting && !local.has(text(n.type)))) return
      if (gates.has(id)) {
        if (n.type !== 'HUMAN_APPROVAL' || links.size !== 2 || !links.has('rejected')) return
        id = links.get('approved')
      } else {
        if (links.size !== 1 || n.type === 'HUMAN_APPROVAL') return
        id = links.get('always')
      }
    }
  }

  const approved = walk(text(graph.entryNodeId))
  if (approved === undefined) return
  const rejected = new Map<string, string>()
  for (const gate of gates) {
    if (!main.has(gate)) return
    const reply = walk(paths.get(gate)?.get('rejected'), true)
    if (reply === undefined) return
    rejected.set(gate, reply)
  }
  if (visited.size === byId.size) return { approved, rejected }
}

// Eligibility and the required nodes come only from the server. Graph values are hints, never executed.
export function rehearsalGuide(copy: WorkflowWorkingCopyState) {
  const contract = copy.improvementReview?.rehearsal
  if (!contract) return
  const graph = object(parse(copy.graphSpecJson))
  const nodes = Array.isArray(graph.nodes) ? graph.nodes.filter(isObject) : []
  const edges = Array.isArray(graph.edges) ? graph.edges.filter(isObject) : []
  const node = (id: unknown) => nodes.find(n => n.id === id)
  const replies = replyHints(graph, nodes, edges, contract.approvalIds)
  const schema = object(graph.inputSchema ?? parse(copy.inputSchemaJson || ''))
  const props = object(schema.properties)
  const required = Array.isArray(schema.required) ? schema.required.filter(k => typeof k === 'string') : []
  const configured = nodes.filter(n => n.type === 'USER_INPUT').flatMap(n => {
    const fields = object(n.config).fields
    return Array.isArray(fields) ? fields.filter(isObject).map(f => {
      const type = text(f.type).toLowerCase()
      return { name: text(f.name) || text(f.key), required: f.required === true,
        type: type === 'bool' ? 'boolean' : type === 'file' || type === 'text' || !type ? 'string' : type }
    }).filter(f => f.name) : []
  })
  const approvals = contract.approvalIds.map(id => ({
    id, name: text(object(node(id)?.config).title) || text(node(id)?.name), template: replies?.rejected.get(id) ?? '',
  }))
  const tools = contract.tools.map(tool => {
    const config = object(node(tool.nodeId)?.config)
    return { ...tool, name: text(node(tool.nodeId)?.name), http: tool.qualifiedName?.startsWith('http-api:') === true,
      mapping: actionInputs(config) }
  })
  return { contract, approvals, tools, answer: replies?.approved ?? '',
    fields: configured.length ? configured : Object.entries(props).map(([name, value]) => ({ name, type: text(object(value).type), required: required.includes(name) })),
  }
}
export type RehearsalGuide = NonNullable<ReturnType<typeof rehearsalGuide>>

export function rehearsalValues(item: EvalOpsDatasetItem | EvalOpsDatasetItemInput) {
  const expected = object(item.expected?.rehearsal)
  return { inputs: object(expected.toolInputs), rejects: object(expected.rejectAnswers),
    outputs: object(object(item.metadata?.rehearsal).toolOutputs) }
}

export function draftCase(guide: RehearsalGuide, key: string, item?: EvalOpsDatasetItemInput) {
  const { inputs, outputs, rejects } = rehearsalValues(item || {})
  const params = object(item?.input?.params)
  const fields = guide.fields.map(f => f.name)
  return {
    original: item, key: item?.itemKey || key, enabled: item?.enabled !== false,
    question: text(params.question) || text(item?.message),
    input: formatJson(item?.input?.params
      ? Object.fromEntries(Object.entries(params).filter(([k]) => k !== 'question'))
      : skeleton(fields.filter(k => k !== 'question'))),
    answer: text(item?.expected?.answerEquals),
    tools: guide.tools.map(({ nodeId, inputFields }) => ({
      id: nodeId,
      input: formatJson(inputs[nodeId] ?? skeleton(inputFields)),
      output: outputs[nodeId] == null ? '' : typeof outputs[nodeId] === 'string' ? text(outputs[nodeId]) : formatJson(outputs[nodeId]),
      json: outputs[nodeId] != null && typeof outputs[nodeId] !== 'string',
    })),
    approvals: guide.approvals.map(({ id, template }) => ({
      id, answer: text(rejects[id]) || (template.includes('{{') ? '' : template),
    })),
  }
}
export type DraftCase = ReturnType<typeof draftCase>

export function casePayload(row: DraftCase): EvalOpsDatasetItemInput {
  const input = parse(row.input)
  if (!isObject(input)) throw new Error('流程输入应为 JSON 对象')
  const toolInputs = Object.fromEntries(row.tools.map(t => {
    const value = parse(t.input)
    if (!isObject(value)) throw new Error(t.id + ' 的预期入参应为 JSON 对象')
    return [t.id, value]
  }))
  const toolOutputs = Object.fromEntries(row.tools.map(t => {
    const output = t.json ? parse(t.output) : t.output
    if (output === undefined) throw new Error(t.id + ' 的模拟回执不是有效 JSON')
    return [t.id, output]
  }))
  const rejectAnswers = Object.fromEntries(row.approvals.map(a => [a.id, a.answer]))
  return {
    ...row.original, itemKey: row.key.trim(), message: row.question.trim(), enabled: row.enabled,
    input: { ...row.original?.input, params: { ...input, question: row.question.trim() } },
    metadata: { ...row.original?.metadata, rehearsal: { toolOutputs } },
    expected: { ...row.original?.expected, success: true, answerEquals: row.answer, rehearsal: { toolInputs, rejectAnswers } },
  }
}

export function rehearsalIssues(items: (EvalOpsDatasetItem | EvalOpsDatasetItemInput)[], guide: RehearsalGuide) {
  const enabled = items.filter(item => item.enabled !== false)
  if (!enabled.length) return ['至少启用一条完整的演练用例']
  const errors: string[] = []
  for (const item of enabled) {
    const { inputs, outputs, rejects } = rehearsalValues(item)
    const add = (s: string) => errors.push((item.itemKey || '未命名用例') + ' · ' + s)
    if (!item.itemKey?.trim()) add('请填写用例名称')
    const params = object(item.input?.params)
    if (!text(params.question).trim()) add('请填写员工问题')
    for (const { name, required, type } of guide.fields) {
      const value = params[name]
      if (required && missing(value)) add('请填写流程输入 ' + name)
      else if (value !== undefined && (type === 'integer' ? !Number.isInteger(value)
        : type === 'array' ? !Array.isArray(value) : type === 'object' ? !isObject(value)
          : ['string', 'boolean', 'number'].includes(type) && typeof value !== type)) add(name + ' 应为 ' + type)
    }
    const sameNodes = (data: Json, count: number) => Object.keys(data).length === count
    if (!sameNodes(inputs, guide.tools.length) || !sameNodes(outputs, guide.tools.length) ||
        !sameNodes(rejects, guide.approvals.length)) add('请按当前草稿逐一填写工具和审批节点')
    if (item.expected?.success !== true || !text(item.expected?.answerEquals).trim()) add('请填写全部批准后的准确回复')
    for (const { nodeId, inputFields, http } of guide.tools) {
      const value = inputs[nodeId]
      if (!isObject(value) || (!http && (inputFields.some(name => !Object.prototype.hasOwnProperty.call(value, name)) ||
          Object.values(value).some(v => v == null)))) {
        add(nodeId + ' 的预期入参应包含 ' + (inputFields.join('、') || '空对象 {}'))
      }
      const output = outputs[nodeId]
      if (missing(output) || (typeof output === 'object' && output && !Object.keys(output).length)) {
        add('请填写 ' + nodeId + ' 的非空模拟回执')
      }
    }
    for (const { id } of guide.approvals) {
      if (!text(rejects[id]).trim()) add('请填写 ' + id + ' 拒绝后的准确回复')
      else if (text(rejects[id]).trim() === text(item.expected?.answerEquals).trim()) add('拒绝回复不能与批准回复相同')
    }
  }
  return errors
}

export function scenarioRows(contract: WorkflowRehearsal, scenarios: RehearsalScenario[] = []) {
  const planned = [
    { kind: 'APPROVED', label: '全部批准', nodeId: '' },
    ...contract.approvalIds.map(nodeId => ({ kind: 'REJECTED', label: '审批拒绝', nodeId })),
    ...contract.tools.map(({ nodeId }) => ({ kind: 'TOOL_FAILURE', label: '工具失败', nodeId })),
  ]
  return planned.map(row => ({
    ...row, result: scenarios.find(s => s.kind === row.kind && (row.kind === 'APPROVED' || s.nodeId === row.nodeId)),
  }))
}
