import { describe, expect, it } from 'vitest'
import {
  generatePythonReachGraphCode,
  generateTypeScriptReachGraphCode,
} from './workflowPolyglotCodegen'

const SAMPLE_GRAPH = {
  schemaVersion: 2,
  entryNodeId: 'doc_1',
  exitNodeIds: ['reply'],
  inputSchema: [{ name: 'invoiceHtml', type: 'string', required: true }],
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
        userPrompt: 'Audit {{ nodeOutput.doc_1.invoiceNo }}',
        visionEnabled: true,
        visionInputs: ['params.photoUrl'],
      },
    },
    {
      id: 'approve_1',
      type: 'HUMAN_APPROVAL',
      config: { title: '财务审批', prompt: '是否放行？', assignees: ['finance'] },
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

  it('handles JSON Schema object inputSchema, conversationVariables, and all 23 node types without unsupported fallbacks', () => {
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
        { id: 'n_llm', type: 'LLM', config: { userPrompt: '{{ params.orderId }}', systemPrompt: 'Sys' } },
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
          config: { knowledgeBaseCode: 'kb_audit', titleExpression: 'Audit', contentExpression: 'lastOutput', tags: ['v1'], writeMode: 'publish' },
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
        { id: 'n_answer', type: 'ANSWER', config: { template: '完成' } },
      ],
      edges: [{ from: 'n_input', to: 'n_answer', condition: 'always' }],
    }

    expect(fullGraph.nodes).toHaveLength(23)

    const py = generatePythonReachGraphCode({ code: 'all-nodes', name: '全节点工作流', graphSpec: fullGraph })
    expect(py.definitionSource).toContain('.input_field("orderId", "string", required=True, description="订单号")')
    expect(py.definitionSource).toContain('.input_field("amount", "number", required=False, description="金额")')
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
    expect(py.definitionSource).not.toContain('._add_node(')

    const ts = generateTypeScriptReachGraphCode({ code: 'all-nodes', name: '全节点工作流', graphSpec: fullGraph })
    expect(ts.definitionSource).toContain('.inputField("orderId", "string", true, "订单号")')
    expect(ts.definitionSource).toContain('.inputField("amount", "number", false, "金额")')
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
    expect(ts.definitionSource).not.toContain('Unsupported node type')
  })
})
