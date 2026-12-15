import { describe, expect, it } from 'vitest'
import { generateJavaReachGraphCode } from './workflowJavaCodegen'

describe('workflowJavaCodegen', () => {
  it('generates Java 8 ReachGraph DSL and ReachWorkflowClient snippet for full-featured workflows', () => {
    const graphSpec = {
      schemaVersion: 2,
      entryNodeId: 'start_input',
      exitNodeIds: ['approved_reply', 'rejected_reply'],
      env: { refundLimit: 500, region: 'cn-east' },
      nodes: [
        {
          id: 'start_input',
          type: 'USER_INPUT',
          name: '订单输入',
          config: {
            outputAlias: 'params',
            fields: [
              { name: 'orderId', type: 'string', required: true, description: '订单号' },
              { name: 'amount', type: 'number', required: true, description: '金额', defaultValue: 0 },
            ],
          },
        },
        {
          id: 'assess',
          type: 'LLM',
          name: '风控评估',
          retry: { enabled: true, maxAttempts: 2, backoffMs: 500 },
          errorPolicy: { timeoutMs: 15000 },
          config: {
            modelInstanceId: 'qwen-max',
            systemPrompt: '输出风控 JSON',
            userPrompt: '订单 {{ params.orderId }}',
            outputFormat: 'json',
            structuredOutput: true,
            strictJsonSchema: true,
            contextVariables: ['params.orderId'],
            outputSchema: [
              { name: 'riskLevel', type: 'string', required: true, description: '风险等级' },
              { name: 'score', type: 'number', required: false, description: '风险分' },
            ],
            modelParams: { temperature: 0.1 },
          },
        },
        {
          id: 'track',
          type: 'VARIABLE_ASSIGN',
          name: '更新变量',
          config: {
            operations: [
              { target: 'tags', operator: 'append', value: 'refund' },
              { target: 'attempts', operator: 'increment', value: 1 },
              { target: 'tmp', operator: 'clear' },
            ],
          },
        },
        {
          id: 'risk_gate',
          type: 'IF_ELSE',
          name: '风险分流',
          config: {
            conditionGroups: [
              {
                id: 'high_risk',
                label: 'high_risk',
                logic: 'AND',
                conditions: [{ left: 'nodeOutput.assess.riskLevel', operator: 'equals', right: 'HIGH' }],
              },
            ],
            defaultRoute: 'else',
          },
        },
        {
          id: 'progress_reply',
          type: 'ANSWER',
          name: '中间回复',
          config: {
            template: '已转人工复核...',
            continueAfterAnswer: true,
          },
        },
        {
          id: 'manager_confirm',
          type: 'HUMAN_APPROVAL',
          name: '人工审批',
          config: {
            title: '高风险退款确认',
            prompt: '确认退款订单 {{ params.orderId }}？',
            timeoutSeconds: 7200,
            approverRoleCodes: ['FINANCE_LEAD'],
          },
        },
        {
          id: 'notify_erp',
          type: 'HTTP_REQUEST',
          name: '通知 ERP',
          errorPolicy: {
            strategy: 'CONTINUE',
            defaultOutput: { statusCode: 200, body: 'cached' },
          },
          config: {
            method: 'GET',
            url: 'https://erp.internal/orders/{{ params.orderId }}',
            headers: { Accept: 'application/json' },
            credentialRef: 'erp-prod',
          },
        },
        {
          id: 'approved_reply',
          type: 'ANSWER',
          name: '批准回复',
          config: { template: '退款已受理' },
        },
        {
          id: 'rejected_reply',
          type: 'ANSWER',
          name: '拒绝回复',
          config: { template: '退款已驳回' },
        },
      ],
      edges: [
        { from: 'start_input', to: 'assess', condition: 'always' },
        { from: 'assess', to: 'track', condition: 'always' },
        { from: 'track', to: 'risk_gate', condition: 'always' },
        { from: 'risk_gate', to: 'progress_reply', condition: 'route:high_risk' },
        { from: 'risk_gate', to: 'notify_erp', condition: 'route:else' },
        { from: 'progress_reply', to: 'manager_confirm', condition: 'always' },
        { from: 'manager_confirm', to: 'notify_erp', condition: 'route:approved' },
        { from: 'manager_confirm', to: 'rejected_reply', condition: 'route:rejected' },
        { from: 'notify_erp', to: 'approved_reply', condition: 'always' },
      ],
    }

    const result = generateJavaReachGraphCode({
      code: 'order-refund-flow',
      name: '订单退款审批流',
      description: '完整测试流',
      defaultModelInstanceId: 'qwen-max',
      graphSpec,
    })

    expect(result.className).toBe('OrderRefundFlowWorkflowConfiguration')
    expect(result.methodName).toBe('orderRefundFlowWorkflow')
    expect(result.warnings).toEqual([])
    expect(result.javaSource).toContain('ReachGraph.workflow("order-refund-flow")')
    expect(result.javaSource).toContain('.env("refundLimit", Integer.valueOf(500))')
    expect(result.javaSource).toContain('.inputField("orderId", "string", true, "订单号")')
    expect(result.javaSource).toContain('.outputSchemaField("riskLevel", "string", true, "风险等级")')
    expect(result.javaSource).toContain('.strictJsonSchema(true)')
    expect(result.javaSource).toContain('.contextVariable("params.orderId")')
    expect(result.javaSource).toContain('.retry(2, 500L)')
    expect(result.javaSource).toContain('.timeoutMs(15000L)')
    expect(result.javaSource).toContain('.assignOp("tags", "append", "refund")')
    expect(result.javaSource).toContain('.assignOp("tmp", "clear")')
    expect(result.javaSource).toContain('.when("high_risk", "nodeOutput.assess.riskLevel", "equals", "HIGH")')
    expect(result.javaSource).toContain('.continueAfterAnswer(true)')
    expect(result.javaSource).toContain('.approverMode("ASSIGNED")')
    expect(result.javaSource).toContain('.approverRoles("FINANCE_LEAD")')
    expect(result.javaSource).toContain('.errorContinue(mapOf("statusCode", Integer.valueOf(200), "body", "cached"))')
    expect(result.javaSource).toContain('.routeEdge("risk_gate", "high_risk", "progress_reply")')
    expect(result.javaSource).toContain('.elseEdge("risk_gate", "notify_erp")')
    expect(result.javaSource).toContain('.entry("start_input")')
    expect(result.javaSource).toContain('.exit("approved_reply", "rejected_reply")')
    expect(result.clientSnippet).toContain('reachWorkflowClient.run("order-refund-flow", inputs)')
    expect(result.clientSnippet).toContain('reachWorkflowClient.approve(')
    expect(result.clientSnippet).toContain('inputs.put("orderId"')
  })

  it('generates LOOP, PARALLEL, CODE, LIST_OPERATOR, SUB_WORKFLOW, and VARIABLE_AGGREGATOR cleanly', () => {
    const graphSpec = {
      schemaVersion: 2,
      entryNodeId: 'list_op',
      exitNodeIds: ['agg'],
      nodes: [
        {
          id: 'list_op',
          type: 'LIST_OPERATOR',
          config: {
            source: 'params.items',
            operations: [
              { type: 'filter', logic: 'AND', conditions: [{ left: 'item.active', operator: 'equals', right: true }] },
              { type: 'limit', count: 5 },
              { type: 'pluck', field: 'name' },
            ],
          },
        },
        {
          id: 'loop1',
          type: 'LOOP',
          config: {
            mode: 'FOREACH',
            collection: 'nodeOutput.list_op.items',
            parallelism: 2,
            errorMode: 'KEEP',
            bodyEntry: 'body_js',
            bodyExit: 'body_js',
            bodyNodeIds: ['body_js'],
          },
        },
        {
          id: 'body_js',
          type: 'CODE',
          config: {
            language: 'javascript',
            code: 'function main(inputs) { return { out: inputs.x }; }',
            inputs: { x: 'var.item' },
            outputs: { out: 'string' },
          },
        },
        { id: 'par', type: 'PARALLEL', config: { maxConcurrency: 3, failureMode: 'CONTINUE' } },
        { id: 'sub', type: 'SUB_WORKFLOW', config: { workflowId: 'wf_sub', versionId: 9, inputs: { q: 'params.q' } } },
        {
          id: 'agg',
          type: 'VARIABLE_AGGREGATOR',
          config: {
            aggregateMode: 'first_non_empty',
            items: [{ name: 'v0', source: 'nodeOutput.sub' }],
          },
        },
      ],
      edges: [
        { from: 'list_op', to: 'loop1', condition: 'always' },
        { from: 'loop1', to: 'par', condition: 'always' },
        { from: 'par', to: 'sub', condition: 'always' },
        { from: 'sub', to: 'agg', condition: 'always' },
      ],
    }

    const result = generateJavaReachGraphCode({ code: 'batch-flow', graphSpec })
    expect(result.javaSource).toContain('.listFilter("item.active", "equals", Boolean.TRUE)')
    expect(result.javaSource).toContain('.listLimit(5)')
    expect(result.javaSource).toContain('.listPluck("name")')
    expect(result.javaSource).toContain('.loopForEach("loop1", "nodeOutput.list_op.items", "body_js", "body_js", "body_js")')
    expect(result.javaSource).toContain('.parallelism(2)')
    expect(result.javaSource).toContain('.code("body_js", "function main(inputs) { return { out: inputs.x }; }")')
    expect(result.javaSource).toContain('.parallel("par", 3, "CONTINUE")')
    expect(result.javaSource).toContain('.subWorkflow("sub", "wf_sub", 9L)')
    expect(result.javaSource).toContain('.variableAggregator("agg", "first_non_empty")')
  })

  it('generates LLM vision and DOCUMENT_EXTRACT nodes cleanly', () => {
    const graphSpec = {
      schemaVersion: 2,
      entryNodeId: 'doc',
      exitNodeIds: ['vlm'],
      nodes: [
        {
          id: 'doc',
          type: 'DOCUMENT_EXTRACT',
          config: {
            sourceExpression: 'params.html',
            format: 'markdown',
            fields: [{ name: 'invoiceNo', type: 'string', source: 'INV-([0-9]+)' }],
          },
        },
        {
          id: 'vlm',
          type: 'LLM',
          config: {
            userPrompt: '核对票据',
            visionEnabled: true,
            visionInputs: ['params.photoUrl'],
          },
        },
      ],
      edges: [{ from: 'doc', to: 'vlm', condition: 'always' }],
    }
    const result = generateJavaReachGraphCode({ code: 'vision-audit', graphSpec })
    expect(result.javaSource).toContain('.documentExtract("doc", "params.html", "markdown")')
    expect(result.javaSource).toContain('.extractDocField("invoiceNo", "string", "INV-([0-9]+)")')
    expect(result.javaSource).toContain('.vision("params.photoUrl")')
  })

  it('emits conversationVariables, MCP_CALL, PAGE_ACTION, Python CODE, canonical HUMAN_APPROVAL, KNOWLEDGE, and INTERACTION fields without warnings', () => {
    const graphSpec = {
      schemaVersion: 2,
      entryNodeId: 'py_code',
      exitNodeIds: ['pa'],
      conversationVariables: [
        { name: 'turnCount', type: 'integer', defaultValue: 0, description: '轮次计数' },
      ],
      nodes: [
        {
          id: 'py_code',
          type: 'CODE',
          config: {
            language: 'python',
            code: 'def main(inputs):\n    return {"n": 1}',
            inputs: { q: 'input.message' },
            outputs: { n: 'integer' },
          },
        },
        {
          id: 'kb_ret',
          type: 'KNOWLEDGE_RETRIEVAL',
          config: {
            knowledgeBaseCodes: ['kb_faq'],
            query: 'input.message',
            rerankEnabled: true,
            metadataFilters: [{ field: 'fileType', operator: 'in', value: 'pdf,md' }],
            metadataFilterLogic: 'OR',
          },
        },
        {
          id: 'kb_write',
          type: 'KNOWLEDGE_WRITE',
          config: {
            knowledgeBaseCode: 'kb_faq',
            titleExpression: '新知识',
            contentExpression: 'lastOutput',
            tags: ['auto', 'verified'],
            writeMode: 'publish',
          },
        },
        {
          id: 'mcp_node',
          type: 'MCP_CALL',
          config: {
            serverUrl: 'https://mcp.example.com/rpc',
            serverRef: 'erp-mcp',
            toolName: 'inventory.lookup',
            credentialRef: 'mcp-cred',
            timeoutMs: 15000,
            headers: { 'X-Env': 'prod' },
            inputMapping: { sku: 'params.sku' },
          },
        },
        {
          id: 'approve_node',
          type: 'HUMAN_APPROVAL',
          config: {
            title: '放行审批',
            prompt: '确认放行？',
            approverMode: 'ASSIGNED',
            approverUsers: [{ username: 'alice', displayName: 'Alice' }],
            approverRoles: ['MANAGER'],
            allowRunnerApprove: true,
            onTimeout: 'route_timeout',
            notifyWebhookFormat: 'feishu',
            notifyWebhookUrl: 'https://open.feishu.cn/hook/123',
            notifyWebhookSecret: 'super-secret-do-not-leak',
          },
        },
        {
          id: 'ui_choice',
          type: 'INTERACTION',
          config: {
            interactionType: 'USER_CHOICE',
            title: '选择渠道',
            message: '请选择发货渠道',
            component: 'CARD',
            fields: [{ name: 'channel', type: 'string', required: true, description: '渠道' }],
            options: [{ value: 'air', label: '空运', route: 'air_route' }],
            renderSchema: { layout: 'compact' },
          },
        },
        {
          id: 'pa',
          type: 'PAGE_ACTION',
          config: {
            projectCode: 'erp',
            pageKey: 'orders.detail',
            routePattern: '/orders/:id',
            actionKey: 'orders.openDrawer',
            title: '打开抽屉',
            confirm: true,
            args: { orderId: 'params.orderId' },
          },
        },
      ],
      edges: [
        { from: 'py_code', to: 'kb_ret', condition: 'always' },
        { from: 'kb_ret', to: 'kb_write', condition: 'always' },
        { from: 'kb_write', to: 'mcp_node', condition: 'always' },
        { from: 'mcp_node', to: 'approve_node', condition: 'always' },
        { from: 'approve_node', to: 'ui_choice', condition: 'route:approved' },
        { from: 'ui_choice', to: 'pa', condition: 'always' },
      ],
    }

    const result = generateJavaReachGraphCode({ code: 'poly-parity', graphSpec })
    expect(result.warnings).toHaveLength(1)
    expect(result.warnings[0]).toContain('REACHAI_APPROVAL_WEBHOOK_SECRET')
    expect(result.javaSource).toContain('.conversationVar("turnCount", "integer", Integer.valueOf(0), "轮次计数")')
    expect(result.javaSource).toContain('.language("python")')
    expect(result.javaSource).toContain('.rerankEnabled(true)')
    expect(result.javaSource).toContain('.metadataFilters(')
    expect(result.javaSource).toContain('.metadataFilterLogic("OR")')
    expect(result.javaSource).toContain('.tags("auto", "verified")')
    expect(result.javaSource).toContain('.mode("publish")')
    expect(result.javaSource).toContain('.mcpCall("mcp_node", "https://mcp.example.com/rpc", "inventory.lookup")')
    expect(result.javaSource).toContain('.approverMode("ASSIGNED")')
    expect(result.javaSource).toContain('.approverUsers("alice")')
    expect(result.javaSource).toContain('.approverRoles("MANAGER")')
    expect(result.javaSource).toContain('.allowRunnerApprove(true)')
    expect(result.javaSource).toContain('.onTimeout("route_timeout")')
    expect(result.javaSource).toContain('.notifyWebhookFormat("feishu")')
    expect(result.javaSource).toContain('.notifyWebhookUrl("https://open.feishu.cn/hook/123")')
    expect(result.javaSource).toContain('.notifyWebhookSecret(System.getenv("REACHAI_APPROVAL_WEBHOOK_SECRET"))')
    expect(result.javaSource).not.toContain('super-secret-do-not-leak')
    expect(result.javaSource).toContain('.interactionMessage("请选择发货渠道")')
    expect(result.javaSource).toContain('.interactionField("channel", "string", true, "渠道")')
    expect(result.javaSource).toContain('.interactionOption("air", "空运", "air_route")')
    expect(result.javaSource).toContain('.renderSchema(mapOf("layout", "compact"))')
    expect(result.javaSource).toContain('.pageAction("pa", "orders.detail", "orders.openDrawer")')
  })

  it('emits FILE_INPUT, FILE_OUTPUT, nested LLM outputSchema, MCP retryAllowNonIdempotent, PARAMETER_EXTRACT nodeModel, DYNAMIC_MAP CONTINUE, and DOCUMENT_EXTRACT maxChars', () => {
    const graphSpec = {
      schemaVersion: 2,
      entryNodeId: 'f_in',
      exitNodeIds: ['f_out'],
      nodes: [
        { id: 'f_in', type: 'FILE_INPUT', name: '读取附件', config: { sourceExpression: 'params.file', outputAlias: 'raw_doc' } },
        { id: 'doc_ext', type: 'DOCUMENT_EXTRACT', config: { sourceExpression: 'nodeOutput.f_in', format: 'text', maxChars: 16000, fields: [] } },
        {
          id: 'param_ext',
          type: 'PARAMETER_EXTRACT',
          config: {
            extractMode: 'llm',
            inputExpression: 'nodeOutput.doc_ext',
            modelInstanceId: 'qwen-turbo',
            modelParams: { temperature: 0.1 },
            fields: [{ name: 'dept', type: 'string', required: true }],
          },
        },
        {
          id: 'llm_nested',
          type: 'LLM',
          config: {
            userPrompt: '{{ nodeOutput.doc_ext }}',
            structuredOutput: true,
            schemaRepairRetries: 2,
            memoryEnabled: true,
            memoryWindowSize: 6,
            promptTemplateMode: 'messages',
            messages: [{ id: 'u1', role: 'user', content: '{{ nodeOutput.doc_ext }}', enabled: true }],
            outputSchema: [
              {
                name: 'items',
                type: 'array',
                required: true,
                itemType: 'object',
                itemProperties: [{ name: 'sku', type: 'string', required: true }],
              },
            ],
          },
        },
        {
          id: 'mcp_ext',
          type: 'MCP_CALL',
          retry: { enabled: true, maxAttempts: 2, backoffMs: 500 },
          config: { serverRef: 'erp-mcp', toolName: 'stock.sync', retryAllowNonIdempotent: true, inputMapping: {} },
        },
        {
          id: 'dyn_par',
          type: 'PARALLEL',
          config: { mode: 'DYNAMIC_MAP', itemsExpression: 'nodeOutput.llm_nested.items', maxConcurrency: 4, failureMode: 'CONTINUE' },
        },
        { id: 'f_out', type: 'FILE_OUTPUT', name: '输出报表', config: { fileName: 'out.xlsx', sourceExpression: 'nodeOutput.llm_nested.items' } },
      ],
      edges: [
        { from: 'f_in', to: 'doc_ext', condition: 'always' },
        { from: 'doc_ext', to: 'param_ext', condition: 'always' },
        { from: 'param_ext', to: 'llm_nested', condition: 'always' },
        { from: 'llm_nested', to: 'mcp_ext', condition: 'always' },
        { from: 'mcp_ext', to: 'dyn_par', condition: 'always' },
        { from: 'dyn_par', to: 'f_out', condition: 'always' },
      ],
    }

    const res = generateJavaReachGraphCode({ code: 's4-java-suite', graphSpec })
    expect(res.warnings).toEqual([])
    expect(res.javaSource).toContain('.fileInput("f_in", "params.file")')
    expect(res.javaSource).toContain('.maxChars(16000)')
    expect(res.javaSource).toContain('.nodeModel("qwen-turbo")')
    expect(res.javaSource).toContain('.config("modelParams", mapOf("temperature", Double.valueOf(0.1)))')
    expect(res.javaSource).toContain('.outputSchema(Arrays.<Object>asList(')
    expect(res.javaSource).toContain('.schemaRepairRetries(2)')
    expect(res.javaSource).toContain('.memory(true, 6)')
    expect(res.javaSource).toContain('.serverRef("erp-mcp")')
    expect(res.javaSource).toContain('.retryAllowNonIdempotent(true)')
    expect(res.javaSource).toContain('.config("failureMode", "CONTINUE")')
    expect(res.javaSource).toContain('.fileOutput("f_out", "out.xlsx", "nodeOutput.llm_nested.items")')
  })
})
