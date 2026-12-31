import { ref } from 'vue'
import { describe, expect, it, vi } from 'vitest'
import type { HttpApiContract } from '@/types/httpApi'
import type { CanvasEdge, CanvasNode } from '@/types/studio'
import { httpApiOutputPorts } from '../httpApiWorkflow'
import { useWorkflowStudioGraphAnalysis } from './useWorkflowStudioGraphAnalysis'

function apiVariables(properties: Record<string, unknown>) {
  const contract: HttpApiContract = {
    identity: { method: 'GET', routeTemplate: '/orders/{orderId}' },
    parameters: [], requestBody: null,
    responses: [{ status: '200', contentTypes: ['application/json'], schema: {
      type: 'object', properties, example: { fake: 'not a declaration' },
    } }],
    authentication: { state: 'NONE', schemes: [], requiredHeaderNames: [] },
    sideEffect: 'READ_ONLY',
  }
  const outputs = httpApiOutputPorts('tool_output', contract)
  const nodes = ref<CanvasNode[]>([{
    id: 'query', type: 'tool', position: { x: 0, y: 0 },
    data: { label: 'GET /orders/{orderId}', kind: 'tool', configVersion: 2,
      outputAlias: 'tool_output', outputs },
  }])
  const analysis = useWorkflowStudioGraphAnalysis({
    nodes, edges: ref<CanvasEdge[]>([]), decorateWorkflowNode: (node) => node,
    markCanvasDirty: vi.fn(), syncJsonFromCanvas: vi.fn(),
    waitForNodeMeasurements: vi.fn(async () => undefined), getNodeMeasurement: () => undefined,
  })
  return analysis.graphVariables.value
}

describe('Workflow graph output candidate labels', () => {
  it('recognizes native zero and false values in action bindings', () => {
    const mapping = { quantity: 0, notify: false }
    const inputs = Object.keys(mapping).map(id => ({ id, name: id, type: 'any' as const, required: true }))
    const nodes = ref<CanvasNode[]>([
      { id: 'read', type: 'tool', position: { x: 0, y: 0 },
        data: { label: '查询', kind: 'tool', configVersion: 2, inputs, toolConfig: { inputMapping: mapping } } },
      { id: 'open', type: 'pageAction', position: { x: 100, y: 0 },
        data: { label: '展示', kind: 'pageAction', configVersion: 2, inputs,
          pageActionConfig: { actionKey: 'open', title: '展示', args: { ...mapping }, outputAlias: 'out', confirm: true } } },
    ])
    const analysis = useWorkflowStudioGraphAnalysis({
      nodes, edges: ref<CanvasEdge[]>([]), decorateWorkflowNode: (node) => node,
      markCanvasDirty: vi.fn(), syncJsonFromCanvas: vi.fn(),
      waitForNodeMeasurements: vi.fn(async () => undefined), getNodeMeasurement: () => undefined,
    })
    const missing = () => analysis.graphLintErrors.value.filter(item => item.message.includes('必填输入未绑定'))
    expect(missing()).toHaveLength(0)
    delete nodes.value[1].data.pageActionConfig!.args.quantity
    expect(missing()).toHaveLength(1)
  })

  it('allows an input node with no fields for parameterless business methods', () => {
    const nodes = ref<CanvasNode[]>([{
      id: 'input', type: 'userInput', position: { x: 0, y: 0 },
      data: { label: '用户输入', kind: 'userInput', configVersion: 2,
        userInputConfig: { outputAlias: 'params', fields: [] } },
    }])
    const analysis = useWorkflowStudioGraphAnalysis({
      nodes, edges: ref<CanvasEdge[]>([]), decorateWorkflowNode: (node) => node,
      markCanvasDirty: vi.fn(), syncJsonFromCanvas: vi.fn(),
      waitForNodeMeasurements: vi.fn(async () => undefined), getNodeMeasurement: () => undefined,
    })
    expect(analysis.graphLintErrors.value.some((item) => item.message.includes('没有输入字段'))).toBe(false)
  })
  it('keeps each declared API field and its alias/node category distinguishable', () => {
    const variables = apiVariables({ apiKey: { type: 'string' }, detailLevel: { type: 'string' },
      orderId: { type: 'string' }, state: { type: 'string' } })
    expect(variables.find((item) => item.name === 'nodeOutput.query.state')?.label)
      .toBe('GET /orders/{orderId} · 节点输出 · state（API 响应 schema 声明字段）')
    expect(variables.find((item) => item.name === 'var.tool_output.state')?.label)
      .toBe('GET /orders/{orderId} · 输出变量 · state（API 响应 schema 声明字段）')
    const declared = variables.filter((item) => item.name.startsWith('nodeOutput.query.')
      || item.name.startsWith('var.tool_output.'))
    expect(declared).toHaveLength(8)
    expect(new Set(declared.map((item) => item.label)).size).toBe(declared.length)
  })

  it('retains nested declaration paths without deriving fields from examples', () => {
    const variables = apiVariables({ customer: {
      type: 'object', properties: { name: { type: 'string' } },
    } })
    expect(variables.find((item) => item.name === 'nodeOutput.query.customer.name')?.label)
      .toBe('GET /orders/{orderId} · 节点输出 · customer.name（API 响应 schema 声明字段）')
    expect(variables.find((item) => item.name === 'var.tool_output.customer.name')?.label)
      .toBe('GET /orders/{orderId} · 输出变量 · customer.name（API 响应 schema 声明字段）')
    expect(variables.some((item) => item.name.includes('fake'))).toBe(false)
  })

  it('supports conversation.* references, preserves conversation.<name> on VARIABLE_ASSIGN, and lints undeclared conversation variables', () => {
    const nodes = ref<CanvasNode[]>([
      { id: 'start', type: 'start', position: { x: 0, y: 0 }, data: { label: '开始', kind: 'start', configVersion: 2 } },
      {
        id: 'assign_ok',
        type: 'variable',
        position: { x: 100, y: 0 },
        data: {
          label: '更新轮次',
          kind: 'variable',
          configVersion: 2,
          variableOperations: [
            { target: 'conversation.turnCount', operator: 'increment', value: 1 },
            { target: 'localFlag', operator: 'set', value: true },
          ],
        },
      },
      {
        id: 'consumer',
        type: 'template',
        position: { x: 200, y: 0 },
        data: {
          label: '读取对话变量',
          kind: 'template',
          configVersion: 2,
          template: '{{ conversation.turnCount }}',
          inputs: [{ id: 'turn', name: 'turn', type: 'integer', required: true }],
          inputMapping: { turn: 'conversation.turnCount' },
        },
      },
      { id: 'end', type: 'end', position: { x: 300, y: 0 }, data: { label: '结束', kind: 'end', configVersion: 2 } },
    ])
    const edges = ref<CanvasEdge[]>([
      { id: 'e1', source: 'start', target: 'assign_ok', condition: 'always' },
      { id: 'e2', source: 'assign_ok', target: 'consumer', condition: 'always' },
      { id: 'e3', source: 'consumer', target: 'end', condition: 'always' },
    ])
    const conversationVariables = ref([{ name: 'turnCount', type: 'integer' as const, defaultValue: 0, description: '轮次' }])
    const analysis = useWorkflowStudioGraphAnalysis({
      nodes,
      edges,
      conversationVariables,
      decorateWorkflowNode: (node) => node,
      markCanvasDirty: vi.fn(),
      syncJsonFromCanvas: vi.fn(),
      waitForNodeMeasurements: vi.fn(async () => undefined),
      getNodeMeasurement: () => undefined,
    })

    const names = analysis.graphVariables.value.map((v) => v.name)
    expect(names).toContain('conversation.turnCount')
    expect(names).not.toContain('var.conversation.turnCount')
    expect(names).toContain('var.localFlag')
    expect(analysis.graphLintErrors.value).toEqual([])

    nodes.value[1]!.data.variableOperations!.push({ target: 'conversation.undeclaredVar', operator: 'set', value: 'x' })
    expect(analysis.graphLintErrors.value.some((item) => item.level === 'error' && item.message.includes('conversation.undeclaredVar'))).toBe(true)
    expect(analysis.graphVariables.value.map(v => v.name)).not.toContain('conversation.undeclaredVar')
  })

  it('exposes downstream output fields for documentExtract, mcp, approval, and knowledge and enforces lint parity rules', () => {
    const nodes = ref<CanvasNode[]>([
      { id: 'start', type: 'start', position: { x: 0, y: 0 }, data: { label: '开始', kind: 'start', configVersion: 2 } },
      {
        id: 'doc',
        type: 'documentExtract',
        position: { x: 100, y: 0 },
        data: {
          label: '文档抽取',
          kind: 'documentExtract',
          configVersion: 2,
          outputAlias: 'doc_out',
          documentExtractConfig: {
            sourceExpression: 'params.file',
            format: 'json',
            fields: [
              { name: 'invoiceNo', type: 'string' },
              { name: 'invoiceNo', type: 'string' },
              { name: '', type: 'string' },
            ],
          },
        },
      },
      {
        id: 'mcp_1',
        type: 'mcp',
        position: { x: 200, y: 0 },
        data: {
          label: 'MCP',
          kind: 'mcp',
          configVersion: 2,
          outputAlias: 'mcp_out',
          mcpConfig: { serverUrl: 'ftp://invalid.host', toolName: 'query', inputMapping: {} },
        },
      },
      {
        id: 'app_1',
        type: 'approval',
        position: { x: 300, y: 0 },
        data: {
          label: '审批',
          kind: 'approval',
          configVersion: 2,
          approvalConfig: {
            title: '确认',
            prompt: '确认执行？',

            timeoutSeconds: 30,
            onTimeout: 'route_timeout',
          },
        },
      },
      {
        id: 'kb_1',
        type: 'knowledge',
        position: { x: 400, y: 0 },
        data: {
          label: '检索',
          kind: 'knowledge',
          configVersion: 2,
          knowledgeConfig: { knowledgeBaseCodes: [], query: 'input', evidencePolicy: 'OPTIONAL' },
        },
      },
      {
        id: 'kbw_1',
        type: 'knowledgeWrite',
        position: { x: 500, y: 0 },
        data: {
          label: '写入知识库',
          kind: 'knowledgeWrite',
          configVersion: 2,
          knowledgeWriteConfig: { knowledgeBaseCode: '', titleExpression: 't', contentExpression: 'c' },
        },
      },
      {
        id: 'pa_1',
        type: 'pageAction',
        position: { x: 600, y: 0 },
        data: {
          label: '页面动作',
          kind: 'pageAction',
          configVersion: 2,
          pageActionConfig: { actionKey: 'openDetail', title: '打开', confirm: false, args: {}, outputAlias: 'pa_out' },
        },
      },
      {
        id: 'code_1',
        type: 'code',
        position: { x: 700, y: 0 },
        data: {
          label: '代码',
          kind: 'code',
          configVersion: 2,
          codeConfig: {
            language: 'javascript',
            code: `function main(inputs) { return {}; } // ${'x'.repeat(20005)}`,
            inputs: { '123-bad': 'lastOutput' },
            outputs: { result: 'string' },
          },
        },
      },
      { id: 'end', type: 'end', position: { x: 800, y: 0 }, data: { label: '结束', kind: 'end', configVersion: 2 } },
    ])
    const edges = ref<CanvasEdge[]>([
      { id: 'e1', source: 'start', target: 'doc', condition: 'always' },
      { id: 'e2', source: 'doc', target: 'mcp_1', condition: 'always' },
      { id: 'e3', source: 'mcp_1', target: 'app_1', condition: 'always' },
      { id: 'e4', source: 'app_1', target: 'kb_1', condition: 'route:approved' },
      { id: 'e5', source: 'kb_1', target: 'kbw_1', condition: 'always' },
      { id: 'e6', source: 'kbw_1', target: 'pa_1', condition: 'always' },
      { id: 'e7', source: 'pa_1', target: 'code_1', condition: 'always' },
      { id: 'e8', source: 'code_1', target: 'end', condition: 'always' },
    ])

    const analysis = useWorkflowStudioGraphAnalysis({
      nodes,
      edges,
      decorateWorkflowNode: (node) => node,
      markCanvasDirty: vi.fn(),
      syncJsonFromCanvas: vi.fn(),
      waitForNodeMeasurements: vi.fn(async () => undefined),
      getNodeMeasurement: () => undefined,
    })

    const varNames = analysis.graphVariables.value.map((v) => v.name)
    expect(varNames).toEqual(expect.arrayContaining([
      'nodeOutput.doc.text',
      'nodeOutput.doc.format',
      'nodeOutput.doc.charCount',
      'nodeOutput.doc.data',
      'nodeOutput.doc.fields',
      'nodeOutput.doc.invoiceNo',
      'nodeOutput.mcp_1.text',
      'nodeOutput.mcp_1.content',
      'nodeOutput.mcp_1.structuredContent',
      'nodeOutput.mcp_1.toolName',
      'nodeOutput.mcp_1.serverUrl',
      'nodeOutput.mcp_1.isError',
      'nodeOutput.mcp_1.durationMs',
      'nodeOutput.app_1.approved',
      'nodeOutput.app_1.timedOut',
      'nodeOutput.app_1.approverUsername',
      'nodeOutput.app_1.approverName',
      'nodeOutput.app_1.decidedAt',
      'var.approval_result.approved',
      'var.approval_result.timedOut',
      'nodeOutput.kb_1.context',
      'nodeOutput.kb_1.total',
      'nodeOutput.kb_1.outcome',
      'nodeOutput.kb_1.empty',
    ]))

    const errorMessages = analysis.graphLintErrors.value.map((e) => e.message)
    expect(errorMessages.some((m) => m.includes('未配置知识库'))).toBe(true)
    expect(errorMessages.some((m) => m.includes('未选择写入知识库'))).toBe(true)
    expect(errorMessages.some((m) => m.includes('缺少 route:timeout 出边'))).toBe(true)
    expect(errorMessages.some((m) => m.includes('60–2592000'))).toBe(true)
    expect(errorMessages.some((m) => m.includes('未命名的文档抽取字段'))).toBe(true)
    expect(errorMessages.some((m) => m.includes('重复的文档抽取字段：invoiceNo'))).toBe(true)
    expect(errorMessages.some((m) => m.includes('必须以 http:// 或 https:// 开头'))).toBe(true)
    expect(errorMessages.some((m) => m.includes('未配置 pageKey'))).toBe(true)
    expect(errorMessages.some((m) => m.includes('输入变量名不合法：123-bad'))).toBe(true)
    expect(errorMessages.some((m) => m.includes('超过 20000 个字符'))).toBe(true)
  })

  it('enforces CONFIRM_ACTION and USER_CHOICE branch route lint rules', () => {
    const nodes = ref<CanvasNode[]>([
      { id: 'start', type: 'start', position: { x: 0, y: 0 }, data: { label: '开始', kind: 'start', configVersion: 2 } },
      {
        id: 'confirm_1',
        type: 'interaction',
        position: { x: 100, y: 0 },
        data: {
          label: '高危确认',
          kind: 'interaction',
          configVersion: 2,
          interactionConfig: {
            interactionType: 'CONFIRM_ACTION',
            title: '高危确认',
            component: 'CONFIRM',
            outputAlias: 'confirm_out',
            fields: [],
          },
        },
      },
      {
        id: 'choice_1',
        type: 'interaction',
        position: { x: 200, y: 0 },
        data: {
          label: '路径选择',
          kind: 'interaction',
          configVersion: 2,
          interactionConfig: {
            interactionType: 'USER_CHOICE',
            title: '路径选择',
            component: 'CHOICE',
            outputAlias: 'choice_out',
            fields: [],
            options: [
              { value: 'opt_a', label: '方案A' },
              { value: 'opt_b', label: '方案B', route: 'custom_b' },
            ],
          },
        },
      },
      { id: 'end', type: 'end', position: { x: 300, y: 0 }, data: { label: '结束', kind: 'end', configVersion: 2 } },
    ])
    const edges = ref<CanvasEdge[]>([
      { id: 'e1', source: 'start', target: 'confirm_1', condition: 'always' },
      { id: 'e2', source: 'confirm_1', target: 'choice_1', condition: 'always' },
      { id: 'e3', source: 'choice_1', target: 'end', condition: 'route:opt_a' },
    ])
    const analysis = useWorkflowStudioGraphAnalysis({
      nodes,
      edges,
      decorateWorkflowNode: (node) => node,
      markCanvasDirty: vi.fn(),
      syncJsonFromCanvas: vi.fn(),
      waitForNodeMeasurements: vi.fn(async () => undefined),
      getNodeMeasurement: () => undefined,
    })

    const initialErrors = analysis.graphLintErrors.value.map((e) => e.message)
    expect(initialErrors.some((m) => m.includes('缺少确认分支'))).toBe(true)
    expect(initialErrors.some((m) => m.includes('必须显式声明拒绝/取消分支'))).toBe(true)
    expect(initialErrors.some((m) => m.includes('route:custom_b'))).toBe(true)

    edges.value = [
      { id: 'e1', source: 'start', target: 'confirm_1', condition: 'always' },
      { id: 'e2', source: 'confirm_1', target: 'choice_1', condition: 'route:confirm', sourceHandle: 'confirm' },
      { id: 'e3', source: 'confirm_1', target: 'end', condition: 'route:reject', sourceHandle: 'reject' },
      { id: 'e4', source: 'choice_1', target: 'end', condition: 'route:opt_a', sourceHandle: 'opt_a' },
      { id: 'e5', source: 'choice_1', target: 'end', condition: 'route:custom_b', sourceHandle: 'custom_b' },
    ]
    expect(analysis.graphLintErrors.value).toEqual([])
  })
})
