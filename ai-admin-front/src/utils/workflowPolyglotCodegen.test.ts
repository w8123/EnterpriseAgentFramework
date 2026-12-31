import { describe, expect, it } from 'vitest'
import {
  generatePythonReachGraphCode,
  generateTypeScriptReachGraphCode,
} from './workflowPolyglotCodegen'

const SAMPLE_GRAPH = {
  schemaVersion: 2,
  entryNodeId: 'doc_1',
  exitNodeIds: ['reply'],
  inputSchema: { type: 'object', properties: { invoiceHtml: { type: 'string' } }, required: ['invoiceHtml'] },
  nodes: [
    {
      id: 'doc_1',
      type: 'DOCUMENT_EXTRACT',
      config: {
        sourceExpression: 'params.invoiceHtml',
        format: 'markdown',
        fields: [{ name: 'invoiceNo', type: 'string', source: 'INV-(\\d+)' }],
      },
    },
    {
      id: 'llm_1',
      type: 'LLM',
      config: {
        modelInstanceId: 'vlm-1',
        messages: [{ role: 'user', content: 'Audit {{ nodeOutput.doc_1.invoiceNo }}' }],
        visionEnabled: true,
        visionInputs: ['params.photoUrl'],
      },
    },
    {
      id: 'approve_1',
      type: 'HUMAN_APPROVAL',
      config: { title: '财务审批', prompt: '是否放行？', approverMode: 'ASSIGNED', approverRoles: ['finance'] },
    },
    {
      id: 'reply',
      type: 'ANSWER',
      config: { template: 'Done: {{ nodeOutput.llm_1 }}' },
    },
  ],
  edges: [
    { from: 'doc_1', to: 'llm_1', condition: 'always' },
    { from: 'llm_1', to: 'approve_1', condition: 'always' },
    { from: 'approve_1', to: 'reply', condition: 'route:approved' },
  ],
}

describe('workflowPolyglotCodegen', () => {
  it('calls each SDK with a single mode and preserves ordered operations, values and output aliases', () => {
    const graphSpec = { nodes: [
      { id: 'seed', type: 'VARIABLE_ASSIGN', config: { assignments: { n: 0, old: 'var.n' }, operations: [], outputAlias: 'snapshot' } },
      { id: 'steps', type: 'VARIABLE_ASSIGN', config: { assignments: {}, operations: [
        { target: 'n', operator: 'set', value: false },
        { target: 'copy', operator: 'set', value: 'var.n' },
        { target: 'n', operator: 'set', value: null },
      ], outputAlias: 'done' } },
    ] }
    const ts = generateTypeScriptReachGraphCode({ graphSpec }).definitionSource
    expect(ts).toContain('.variableAssign("seed", {"n":0,"old":"var.n"}, undefined, {"outputAlias":"snapshot"})')
    expect(ts).toContain('.variableAssign("steps", undefined, ' + JSON.stringify(graphSpec.nodes[1].config.operations) + ', {"outputAlias":"done"})')
    const py = generatePythonReachGraphCode({ graphSpec }).definitionSource
    expect(py).toContain('.variable_assign("seed", assignments={"n": 0, "old": "var.n"}, output_alias="snapshot")')
    expect(py).toContain('.variable_assign("steps", operations=[{"target": "n", "operator": "set", "value": False}, '
      + '{"target": "copy", "operator": "set", "value": "var.n"}, {"target": "n", "operator": "set", "value": None}], output_alias="done")')
  })

  it.each([
    {}, { assignments: { n: 1 }, operations: [{ target: 'other', operator: 'clear' }] },
    { assignments: { n: 1, 'var.n': 2 } }, { operations: [null] }, { operations: [{ target: 'sys.name' }] },
    { assignments: {}, operations: {} }, { assignments: null, operations: [{ target: 'n' }] },
    { operations: [{ target: 'n', operator: 'invalid' }] },
    ...['overwrite', 'add', 'subtract'].map(operator => ({ operations: [{ target: 'n', operator, value: 1 }] })),
  ])('rejects malformed VARIABLE_ASSIGN before emitting Python or TypeScript %#', config => {
    const graphSpec = { nodes: [{ id: 'bad', type: 'VARIABLE_ASSIGN', config }] }
    for (const generate of [generatePythonReachGraphCode, generateTypeScriptReachGraphCode]) {
      expect(() => generate({ graphSpec })).toThrow(/VARIABLE_ASSIGN/)
    }
  })

  for (const generate of [generatePythonReachGraphCode, generateTypeScriptReachGraphCode]) {
    it(generate.name + ' exports aliases for bound resources, including the inherited rewrite model', () => {
      const graphSpec = { nodes: [
        { id: 'classify', type: 'INTENT_CLASSIFIER', config: {
          strategy: 'LLM', modelInstanceId: 'physical-classifier',
          sdkResourceAccess: { bindings: [{ kind: 'MODEL', alias: 'route-orders', target: 'physical-classifier' }] },
        } },
        { id: 'audio', type: 'LLM', config: {
          modelOperation: 'TTS', modelInstanceId: 'physical-audio', voice: 'speaker',
          sdkResourceAccess: { bindings: [{ kind: 'MODEL_TTS', alias: 'reader', target: 'physical-audio' }] },
        } },
        { id: 'kb', type: 'KNOWLEDGE_RETRIEVAL', config: {
          queryRewriteEnabled: true, knowledgeBaseCodes: ['physical-kb'],
          sdkKnowledgeBindings: [{ code: 'physical-kb', baseId: 42, projectCode: 'orders' }],
          sdkResourceAccess: { projectCode: 'orders', bindings: [
            { kind: 'KNOWLEDGE', alias: 'policy', target: '42' },
            { kind: 'MODEL', alias: 'refine', target: 'physical-default' },
          ] },
        } },
      ] }
      const result = generate({ graphSpec: JSON.stringify(graphSpec), defaultModelInstanceId: 'physical-default' })
      expect(result.warnings).toEqual([])
      for (const value of ['route-orders', 'reader', 'policy', 'refine', 'modelOperation', 'TTS']) {
        expect(result.definitionSource).toContain('"' + value + '"')
      }
      expect(result.definitionSource).not.toMatch(/sdkKnowledgeBindings|sdkResourceAccess|physical-/)
    })

    it(generate.name + ' warns instead of guessing aliases for mismatched, ambiguous or unbound targets', () => {
      const graphSpec = { nodes: [
        { id: 'llm', type: 'LLM', config: {
          modelInstanceId: 'my-target',
          sdkResourceAccess: { bindings: [
            { kind: 'MODEL', target: 'my-target', alias: 'wrong-one' },
            { kind: 'MODEL', target: 'my-target', alias: 'wrong-two' },
          ] },
        } },
        { id: 'kb', type: 'KNOWLEDGE_RETRIEVAL', config: {
          knowledgeBaseCodes: ['policy-db'], queryRewriteEnabled: true, queryRewriteModelInstanceId: 'new-id',
          sdkKnowledgeBindings: [{ baseId: 17, code: 'policy-db', projectCode: 'orders', workspaceId: 'old-team' }],
          sdkResourceAccess: { projectCode: 'orders', bindings: [
            { kind: 'KNOWLEDGE', target: '17', workspaceId: 'new-team', alias: 'wrong-base' },
            { kind: 'MODEL', target: 'old-id', alias: 'wrong-model' },
            { kind: 'MODEL_TTS', target: 'new-id', alias: 'wrong-kind' },
          ] },
        } },
        { id: 'other', type: 'CUSTOM', config: {
          keep: 'visible', sdkResourceAccess: { projectCode: 'omitted' }, sdkKnowledgeBindings: [], expectedBaseId: 17,
        } },
      ] }
      const result = generate({ graphSpec })
      expect(result.definitionSource).toContain('登记前请将未匹配授权的模型实例 ID')
      expect(result.definitionSource).toContain('登记前请将未匹配授权的知识库编码')
      expect(result.definitionSource).toContain('查询改写模型')
      expect(result.definitionSource).toContain('visible')
      expect(result.definitionSource).not.toMatch(/wrong-|sdkKnowledgeBindings|sdkResourceAccess|expectedBaseId|omitted/)
    })
  }

  it('generates idiomatic Python ReachGraph definition and ReachWorkflowClient snippet', () => {
    const out = generatePythonReachGraphCode({
      code: 'invoice-audit',
      name: '发票审核',
      graphSpec: SAMPLE_GRAPH,
    })
    expect(out.fileName).toBe('invoice_audit_workflow.py')
    expect(out.definitionSource).toContain('from reachai_fastapi import ReachGraph')
    expect(out.definitionSource).toContain('.document_extract("doc_1", "params.invoiceHtml", format="markdown"')
    expect(out.definitionSource).toContain('vision_inputs=["params.photoUrl"]')
    expect(out.definitionSource).toContain('.on_route("approve_1", "approved", "reply")')
    expect(out.clientSnippet).toContain('ReachWorkflowClient')
    expect(out.clientSnippet).toContain('get_trace')
  })

  it('generates idiomatic TypeScript ReachGraph definition and ReachWorkflowClient snippet', () => {
    const out = generateTypeScriptReachGraphCode({
      code: 'invoice-audit',
      name: '发票审核',
      graphSpec: SAMPLE_GRAPH,
    })
    expect(out.fileName).toBe('invoice-audit.workflow.ts')
    expect(out.definitionSource).toContain("import { ReachGraph } from '@reachai/node-sdk';")
    expect(out.definitionSource).toContain('.documentExtract("doc_1", "params.invoiceHtml", "markdown"')
    expect(out.definitionSource).toContain('"visionInputs":["params.photoUrl"]')
    expect(out.definitionSource).toContain('.onRoute("approve_1", "approved", "reply")')
    expect(out.clientSnippet).toContain('new ReachWorkflowClient')
    expect(out.clientSnippet).toContain('getTrace')
  })

  it('handles JSON Schema object inputSchema, conversationVariables, and all 26 node types without unsupported fallbacks', () => {
    const fullGraph = {
      schemaVersion: 2,
      entryNodeId: 'n_input',
      exitNodeIds: ['n_answer'],
      inputSchema: {
        type: 'object',
        properties: {
          orderId: { type: 'string', description: '订单号' },
          amount: { type: 'number', description: '金额' },
        },
        required: ['orderId'],
      },
      env: { REGION: 'cn-east' },
      conversationVariables: [
        { name: 'turnCount', type: 'integer', defaultValue: 0, description: '对话轮次' },
      ],
      nodes: [
        { id: 'n_input', type: 'USER_INPUT', config: { fields: [{ name: 'orderId', type: 'string', required: true }] } },
        { id: 'n_llm', type: 'LLM', config: { messages: [{ role: 'system', content: 'Sys' }, { role: 'user', content: '{{ params.orderId }}' }] } },
        {
          id: 'n_kb',
          type: 'KNOWLEDGE_RETRIEVAL',
          config: {
            knowledgeBaseCodes: ['kb_orders', 'kb_policy'],
            query: '{{ params.orderId }}',
            evidencePolicy: 'REQUIRED',
            metadataFilters: [{ field: 'fileType', operator: 'equals', value: 'pdf' }],
            metadataFilterLogic: 'OR',
          },
        },
        {
          id: 'n_kbw',
          type: 'KNOWLEDGE_WRITE',
          config: { knowledgeBaseCode: 'kb_audit', titleExpression: 'Audit', contentExpression: 'lastOutput' },
        },
        { id: 'n_tool', type: 'TOOL', ref: { qualifiedName: 'orders.getOrder' }, config: { inputMapping: { id: 'params.orderId' } } },
        { id: 'n_http', type: 'HTTP_REQUEST', config: { method: 'POST', url: 'https://api.example.com/hook', bodyType: 'json', body: '{}' } },
        { id: 'n_mcp', type: 'MCP_CALL', config: { serverUrl: 'https://mcp.example.com/v1', toolName: 'stock.check', inputMapping: { id: 'params.orderId' } } },
        { id: 'n_doc', type: 'DOCUMENT_EXTRACT', config: { sourceExpression: 'params.file', format: 'json', fields: [{ name: 'total', type: 'number' }], maxChars: 50000 } },
        { id: 'n_param', type: 'PARAMETER_EXTRACT', config: { extractMode: 'llm', inputExpression: 'input', fields: [{ name: 'sku', type: 'string' }] } },
        { id: 'n_cls', type: 'INTENT_CLASSIFIER', config: { strategy: 'HYBRID', inputExpression: 'input', classes: [{ id: 'refund', label: '退款', keywords: ['退'] }] } },
        {
          id: 'n_if',
          type: 'IF_ELSE',
          config: {
            conditionGroups: [{ id: 'big', logic: 'AND', conditions: [{ left: 'params.amount', operator: 'gt', right: 100 }] }],
          },
        },
        { id: 'n_var', type: 'VARIABLE_ASSIGN', config: { operations: [{ target: 'conversation.turnCount', operator: 'increment', value: 1 }] } },
        { id: 'n_agg', type: 'VARIABLE_AGGREGATOR', config: { aggregateMode: 'first_non_empty', items: [{ name: 'a', source: 'lastOutput' }] } },
        { id: 'n_tpl', type: 'TEMPLATE', config: { template: 'Order {{ params.orderId }}' } },
        { id: 'n_code', type: 'CODE', config: { language: 'python', code: 'def main(inputs):\n    return {"ok": True}', inputs: { x: 'params.orderId' } } },
        { id: 'n_list', type: 'LIST_OPERATOR', config: { source: 'var.items', operations: [{ type: 'limit', count: 5 }] } },
        { id: 'n_loop', type: 'LOOP', config: { mode: 'FOREACH', collection: 'var.items', bodyEntry: 'n_tpl', bodyExit: 'n_tpl', bodyNodeIds: ['n_tpl'] } },
        { id: 'n_par', type: 'PARALLEL', config: { maxConcurrency: 3, failureMode: 'CONTINUE' } },
        { id: 'n_sub', type: 'SUB_WORKFLOW', config: { workflowId: 'wf-child', versionId: 42, inputs: { orderId: 'params.orderId' } } },
        {
          id: 'n_app',
          type: 'HUMAN_APPROVAL',
          config: {
            title: '主管审批',
            prompt: '请审批',
            approverMode: 'ASSIGNED',
            approverUsers: [{ username: 'alice' }],
            approverRoles: ['MANAGER'],
            onTimeout: 'route_timeout',
            timeoutSeconds: 1800,
          },
        },
        {
          id: 'n_int',
          type: 'INTERACTION',
          config: {
            interactionType: 'USER_CHOICE',
            title: '选择方案',
            message: '请选择处理方式',
            options: [{ value: 'fast', label: '加急', route: 'fast_track' }],
          },
        },
        { id: 'n_page', type: 'PAGE_ACTION', config: { pageKey: 'orders.detail', actionKey: 'orders.refresh', args: { id: 'params.orderId' } } },
        { id: 'n_file', type: 'FILE_INPUT', config: { sourceExpression: 'params.attachment' } },
        { id: 'n_report', type: 'FILE_OUTPUT', config: { fileName: 'report.txt', sourceExpression: 'lastOutput' } },
        { id: 'n_skill', type: 'SKILL', config: { skillId: 3, skillVersionId: 6, scriptPath: 'scripts/export.py', environmentId: 'sandbox' } },
        { id: 'n_answer', type: 'ANSWER', config: { template: '完成' } },
      ],
      edges: [{ from: 'n_input', to: 'n_answer', condition: 'always' }],
    }

    expect(fullGraph.nodes).toHaveLength(26)

    const py = generatePythonReachGraphCode({ code: 'all-nodes', name: '全节点工作流', graphSpec: fullGraph })
    expect(py.definitionSource).toContain('.input_schema({"type": "object", "properties": {"orderId": {"type": "string", "description": "订单号"}, "amount": {"type": "number", "description": "金额"}}, "required": ["orderId"]})')
    expect(py.definitionSource).toContain('.conversation_var("turnCount", "integer", default_value=0, description="对话轮次")')
    expect(py.definitionSource).toContain('knowledge_base_codes=["kb_orders", "kb_policy"]')
    expect(py.definitionSource).toContain('evidence_policy="REQUIRED"')
    expect(py.definitionSource).toContain('metadata_filters=')
    expect(py.definitionSource).toContain('input_mapping={"id": "params.orderId"}')
    expect(py.definitionSource).toContain('condition_groups=')
    expect(py.definitionSource).toContain('default_route="else"')
    expect(py.definitionSource).toContain('approver_mode="ASSIGNED"')
    expect(py.definitionSource).toContain('approver_roles=["MANAGER"]')
    expect(py.definitionSource).toContain('on_timeout="route_timeout"')
    expect(py.definitionSource).toContain('timeout_seconds=1800')
    expect(py.definitionSource).toContain('version_id=42')
    expect(py.definitionSource).toContain('max_chars=50000')
    expect(py.definitionSource).toContain('.mcp_call("n_mcp"')
    expect(py.definitionSource).toContain('.page_action("n_page"')
    expect(py.definitionSource).toContain('.file_input("n_file"')
    expect(py.definitionSource).toContain('.file_output("n_report"')
    expect(py.definitionSource).toContain('.node("n_skill", "SKILL"')
    expect(py.definitionSource).not.toContain('._add_node(')

    const ts = generateTypeScriptReachGraphCode({ code: 'all-nodes', name: '全节点工作流', graphSpec: fullGraph })
    expect(ts.definitionSource).toContain(`.setInputSchema(${JSON.stringify(fullGraph.inputSchema)})`)
    expect(ts.definitionSource).toContain('.conversationVar("turnCount", "integer", 0, "对话轮次")')
    expect(ts.definitionSource).toContain('"knowledgeBaseCodes":["kb_orders","kb_policy"]')
    expect(ts.definitionSource).toContain('"evidencePolicy":"REQUIRED"')
    expect(ts.definitionSource).toContain('"metadataFilters":')
    expect(ts.definitionSource).toContain('.tool("n_tool", "orders.getOrder", {"id":"params.orderId"})')
    expect(ts.definitionSource).toContain(', "else")')
    expect(ts.definitionSource).toContain('"approverMode":"ASSIGNED"')
    expect(ts.definitionSource).toContain('"onTimeout":"route_timeout"')
    expect(ts.definitionSource).toContain('"versionId":42')
    expect(ts.definitionSource).toContain('"maxChars":50000')
    expect(ts.definitionSource).toContain('.mcpCall("n_mcp"')
    expect(ts.definitionSource).toContain('.pageAction("n_page"')
    expect(ts.definitionSource).toContain('.fileInput("n_file"')
    expect(ts.definitionSource).toContain('.fileOutput("n_report"')
    expect(ts.definitionSource).toContain('.node("n_skill", "SKILL"')
    expect(ts.definitionSource).not.toContain('Unsupported node type')
  })
})
