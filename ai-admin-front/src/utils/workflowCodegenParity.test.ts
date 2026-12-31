import { describe, expect, it } from 'vitest'
import type { WorkflowCanvasSource, WorkflowGraphSpec } from '@/types/agent'
import { canvasToDefinition, definitionToCanvas } from './studio'
import { generateJavaReachGraphCode } from './workflowJavaCodegen'
import {
  generatePythonReachGraphCode,
  generateTypeScriptReachGraphCode,
} from './workflowPolyglotCodegen'

describe('S4 Three-SDK ReachGraph Codegen & Studio Serialization Parity', () => {
  it('does not silently drop independent grants, accept retired MCP fields or invent a sub-workflow pin', () => {
    for (const generate of [generateJavaReachGraphCode, generatePythonReachGraphCode, generateTypeScriptReachGraphCode]) {
      const render = (type: string, config: Record<string, unknown>) =>
        generate({ graphSpec: { nodes: [{ id: 'a', type, config }] } })
      expect(() => render('TOOL', { businessBinding: { projectId: 1 } })).toThrow('业务只读授权')
      for (const versionId of [undefined, 0, -1, 1.5]) {
        expect(() => render('SUB_WORKFLOW', { workflowId: 'child', versionId })).toThrow('versionId')
      }
      for (const key of ['arguments', 'args']) {
        expect(() => render('MCP_CALL', { inputMapping: {}, [key]: {} })).toThrow('inputMapping')
      }
    }
  })

  it('exports pinned child workflows with native inputs only', () => {
    const inputs = { flag: false, n: 2, ids: [1, 2], data: { x: 1 }, nothing: null, expr: 'params.sku' }
    const input = { graphSpec: { nodes: [{ id: 'child', type: 'SUB_WORKFLOW',
      config: { workflowId: 'review', versionId: 7, allowPause: true, inputs } }] } }
    const java = generateJavaReachGraphCode(input).javaSource
    const python = generatePythonReachGraphCode(input).definitionSource
    const ts = generateTypeScriptReachGraphCode(input).definitionSource
    for (const source of [java, python, ts]) {
      expect(source).not.toMatch(/inputMapping|input_mapping|subWorkflowConfig|workflowCode|\[object Object\]/)
      expect(source).toContain('params.sku')
    }
    expect(java).toContain('.subWorkflow("child", "review", 7L)')
    expect(java).toContain('.config("inputs", mapOf("flag", Boolean.FALSE, "n", Integer.valueOf(2)')
    expect(java).toContain('"nothing", null')
    expect(python).toContain('version_id=7')
    expect(python).toContain('"flag": False, "n": 2, "ids": [1, 2], "data": {"x": 1}, "nothing": None')
    expect(ts).toContain(JSON.stringify(inputs))
    expect(ts).toContain('"versionId":7')
  })

  it('preserves exact workflow codes, execution modes, nested arguments and skill pins, excluding approval state', () => {
    const input = { code: 'Order.Audit_42', graphSpec: { nodes: [
      { id: 'managed', type: 'CODE', config: { executionMode: 'MANAGED', executorProvider: 'worker', objective: 'review' } },
      { id: 'sandbox', type: 'CODE', config: { executionMode: 'SANDBOX', language: 'python', environmentId: 'sandbox-A',
        code: 'def main(inputs): return {}', sandboxApproved: true } },
      { id: 'skill', type: 'SKILL', config: { skillId: 3, skillVersionId: 6, modelInstanceId: 'custom-ID', skillSnapshot: 'forbidden' } },
      { id: 'mcp', type: 'MCP_CALL', config: { toolName: 'lookup', serverUrl: 'https://example.test',
        inputMapping: { data: { flags: [false, 0] } } } },
    ] } }
    const java = generateJavaReachGraphCode(input)
    const python = generatePythonReachGraphCode(input)
    const ts = generateTypeScriptReachGraphCode(input)
    for (const source of [java.javaSource, python.definitionSource, ts.definitionSource]) {
      for (const expected of [input.code, 'MANAGED', 'executorProvider', 'review', 'SANDBOX', 'sandbox-A', 'skillVersionId', 'custom-ID', 'flags']) {
        expect(source).toContain(expected)
      }
      expect(source).not.toMatch(/sandboxApproved|skillSnapshot|forbidden|\[object Object\]/)
    }
    expect(java.javaSource).toContain('.mcpInput("data", mapOf("flags", Arrays.<Object>asList(Boolean.FALSE, Integer.valueOf(0))))')
    expect(python.definitionSource).toContain('[False, 0]')
    expect(ts.definitionSource).toContain('[false,0]')
    for (const snippet of [java.clientSnippet, python.clientSnippet, ts.clientSnippet]) expect(snippet).toContain(input.code)
  })

  it('exports FILE_INPUT as first/entry node and FILE_OUTPUT as last/exit node across Java, Python, and TypeScript without TODO or private _add_node', () => {
    const fileFirstAndLastSpec = {
      schemaVersion: 2,
      entryNodeId: 'file_entry',
      exitNodeIds: ['file_exit'],
      nodes: [
        {
          id: 'file_entry',
          type: 'FILE_INPUT',
          name: '首节点文件读取',
          description: '读取上传报表源文件',
          config: {
            sourceExpression: 'params.sourceDoc',
            outputAlias: 'uploaded_doc',
          },
        },
        {
          id: 'doc_parse',
          type: 'DOCUMENT_EXTRACT',
          name: '正文抽取',
          config: {
            sourceExpression: 'nodeOutput.file_entry',
            format: 'markdown',
            maxChars: 32000,
            fields: [{ name: 'orderNo', type: 'string', source: 'ORD-([0-9]+)' }],
          },
        },
        {
          id: 'file_exit',
          type: 'FILE_OUTPUT',
          name: '末节点文件输出',
          config: {
            fileName: 'parsed-orders.xlsx',
            sourceExpression: 'nodeOutput.doc_parse',
            outputAlias: 'exported_report',
          },
        },
      ],
      edges: [
        { from: 'file_entry', to: 'doc_parse', condition: 'always' },
        { from: 'doc_parse', to: 'file_exit', condition: 'always' },
      ],
    }

    const javaOut = generateJavaReachGraphCode({
      code: 'file-pipeline',
      name: '文件进出流水线',
      graphSpec: fileFirstAndLastSpec,
    })
    expect(javaOut.warnings).toEqual([])
    expect(javaOut.javaSource).not.toContain('TODO')
    expect(javaOut.javaSource).toContain('.fileInput("file_entry", "params.sourceDoc")')
    expect(javaOut.javaSource).toContain('.nodeName("首节点文件读取")')
    expect(javaOut.javaSource).toContain('.nodeDescription("读取上传报表源文件")')
    expect(javaOut.javaSource).toContain('.outputAlias("uploaded_doc")')
    expect(javaOut.javaSource).toContain('.maxChars(32000)')
    expect(javaOut.javaSource).toContain('.fileOutput("file_exit", "parsed-orders.xlsx", "nodeOutput.doc_parse")')
    expect(javaOut.javaSource).toContain('.outputAlias("exported_report")')
    expect(javaOut.javaSource).toContain('.entry("file_entry")')
    expect(javaOut.javaSource).toContain('.exit("file_exit")')

    // Also verify FILE_INPUT when placed as the final/exit node
    const fileInputAsLastSpec = {
      schemaVersion: 2,
      entryNodeId: 'u_in',
      exitNodeIds: ['file_tail'],
      nodes: [
        { id: 'u_in', type: 'USER_INPUT', config: { fields: [{ name: 'file', type: 'file', required: true }] } },
        { id: 'file_tail', type: 'FILE_INPUT', name: '尾节点读取', config: { sourceExpression: 'params.file', outputAlias: 'tail_doc' } },
      ],
      edges: [{ from: 'u_in', to: 'file_tail', condition: 'always' }],
    }
    const javaTail = generateJavaReachGraphCode({ code: 'file-tail', graphSpec: fileInputAsLastSpec })
    expect(javaTail.warnings).toEqual([])
    expect(javaTail.javaSource).toContain('.fileInput("file_tail", "params.file")')
    expect(javaTail.javaSource).toContain('.exit("file_tail")')

    const pyOut = generatePythonReachGraphCode({
      code: 'file-pipeline',
      name: '文件进出流水线',
      graphSpec: fileFirstAndLastSpec,
    })
    expect(pyOut.warnings).toEqual([])
    expect(pyOut.definitionSource).not.toContain('._add_node(')
    expect(pyOut.definitionSource).toContain('.file_input("file_entry", "params.sourceDoc", output_alias="uploaded_doc")')
    expect(pyOut.definitionSource).toContain('.node_name("首节点文件读取")')
    expect(pyOut.definitionSource).toContain('.node_description("读取上传报表源文件")')
    expect(pyOut.definitionSource).toContain('.file_output("file_exit", "parsed-orders.xlsx", "nodeOutput.doc_parse", output_alias="exported_report")')

    const tsOut = generateTypeScriptReachGraphCode({
      code: 'file-pipeline',
      name: '文件进出流水线',
      graphSpec: fileFirstAndLastSpec,
    })
    expect(tsOut.warnings).toEqual([])
    expect(tsOut.definitionSource).toContain('.fileInput("file_entry", "params.sourceDoc", {"outputAlias":"uploaded_doc"})')
    expect(tsOut.definitionSource).toContain('.nodeName("首节点文件读取")')
    expect(tsOut.definitionSource).toContain('.nodeDescription("读取上传报表源文件")')
    expect(tsOut.definitionSource).toContain('.fileOutput("file_exit", "parsed-orders.xlsx", "nodeOutput.doc_parse", {"outputAlias":"exported_report"})')
  })

  it('exports MCP_CALL (retryAllowNonIdempotent + serverRef), HTTP_REQUEST (retryAllowNonIdempotent), LLM (schemaRepairRetries + nested outputSchema + strictJsonSchema default true + memory + messages), PARAMETER_EXTRACT (modelInstanceId + modelParams), PARALLEL(DYNAMIC_MAP, CONTINUE), INTERACTION, HUMAN_APPROVAL (secret redaction + defaultRoute), and common retry/errorPolicy across all 3 SDKs', () => {
    const s4FullParitySpec: WorkflowGraphSpec = {
      schemaVersion: 2,
      entryNodeId: 'llm_default_strict',
      exitNodeIds: ['ans_end'],
      nodes: [
        {
          id: 'llm_default_strict',
          type: 'LLM',
          name: '结构化抽取模型',
          description: '未显式写 strictJsonSchema 时应默认导出 true',
          retry: { enabled: true, maxAttempts: 3, backoffMs: 900 },
          errorPolicy: {
            strategy: 'CONTINUE',
            timeoutMs: 30000,
            defaultOutput: { order: { id: 'N/A' }, lineItems: [] },
          },
          config: {
            modelInstanceId: 'deepseek-v3',
            promptTemplateMode: 'messages',
            messages: [
              { id: 'sys', role: 'system', content: '按 Schema 输出 JSON', enabled: true },
              { id: 'usr', role: 'user', content: '提取订单 {{ input }}', enabled: true },
            ],
            structuredOutput: true,
            outputFormat: 'json',
            // Intentionally omit strictJsonSchema to verify default true in Python/TS/Java!
            schemaRepairRetries: 2,
            memoryEnabled: true,
            memoryWindowSize: 8,
            outputSchema: [
              {
                name: 'order',
                type: 'object',
                required: true,
                properties: [
                  { name: 'id', type: 'string', required: true },
                  { name: 'amount', type: 'number', required: true },
                ],
              },
              {
                name: 'lineItems',
                type: 'array',
                required: true,
                itemType: 'object',
                itemProperties: [
                  { name: 'sku', type: 'string', required: true },
                ],
              },
            ],
          },
        },
        {
          id: 'llm_loose_strict',
          type: 'LLM',
          config: {
            messages: [{ role: 'user', content: '宽松 JSON' }],
            structuredOutput: true,
            strictJsonSchema: false,
            schemaRepairRetries: 0,
          },
        },
        {
          id: 'param_extract',
          type: 'PARAMETER_EXTRACT',
          config: {
            extractMode: 'llm',
            inputExpression: 'input',
            modelInstanceId: 'qwen-turbo',
            modelParams: { temperature: 0.1 },
            fields: [{ name: 'region', type: 'string', required: true }],
          },
        },
        {
          id: 'http_post',
          type: 'HTTP_REQUEST',
          retry: { enabled: true, maxAttempts: 2, backoffMs: 400 },
          errorPolicy: {
            strategy: 'FALLBACK',
            fallbackNodeId: 'ans_end',
            timeoutMs: 8000,
          },
          config: {
            method: 'POST',
            url: 'https://erp.example.com/api/lock',
            bodyType: 'json',
            body: '{"id":"1"}',
            retryAllowNonIdempotent: true,
          },
        },
        {
          id: 'mcp_write',
          type: 'MCP_CALL',
          retry: { enabled: true, maxAttempts: 3, backoffMs: 1000 },
          config: {
            serverUrl: 'https://mcp.example.com/rpc',
            serverRef: 'warehouse-mcp',
            toolName: 'stock.reserve',
            retryAllowNonIdempotent: true,
            inputMapping: { orderId: 'nodeOutput.llm_default_strict.order.id' },
          },
        },
        {
          id: 'dyn_map_continue',
          type: 'PARALLEL',
          config: {
            mode: 'DYNAMIC_MAP',
            itemsExpression: 'nodeOutput.llm_default_strict.lineItems',
            itemAlias: 'line',
            indexAlias: 'lineIdx',
            maxItems: 16,
            maxConcurrency: 4,
            failureMode: 'CONTINUE',
            joinNodeId: 'ui_review',
          },
        },
        {
          id: 'ui_review',
          type: 'INTERACTION',
          config: {
            interactionType: 'REVIEW_EDIT',
            title: '复核库存锁定',
            actions: [{ id: 'confirm', label: '确认提交' }],
            protectedAction: 'warehouse.commitReserve',
            binding: {
              sourceKind: 'TOOL',
              qualifiedName: 'erp:warehouse.commitReserve',
            },
            dataSources: { depots: 'nodeOutput.mcp_write' },
            behavior: { blocking: true },
            presentation: { mode: 'text_and_card' },
          },
        },
        {
          id: 'approval_gate',
          type: 'HUMAN_APPROVAL',
          config: {
            title: '总监审批',
            prompt: '是否确认放行？',
            approverMode: 'RUNNER',
            defaultRoute: 'rejected',
            notifyWebhookFormat: 'dingtalk',
            notifyWebhookUrl: 'https://oapi.dingtalk.com/robot/send?access_token=demo',
            notifyWebhookSecret: 'RAW_SECRET_MUST_NEVER_LEAK_9988',
          },
        },
        {
          id: 'ans_end',
          type: 'ANSWER',
          config: { template: '流程结束' },
        },
      ],
      edges: [
        { from: 'llm_default_strict', to: 'llm_loose_strict', condition: 'always' },
        { from: 'llm_loose_strict', to: 'param_extract', condition: 'always' },
        { from: 'param_extract', to: 'http_post', condition: 'always' },
        { from: 'http_post', to: 'mcp_write', condition: 'always' },
        { from: 'mcp_write', to: 'dyn_map_continue', condition: 'always' },
        { from: 'dyn_map_continue', to: 'ui_review', condition: 'always' },
        { from: 'ui_review', to: 'approval_gate', condition: 'always' },
        { from: 'approval_gate', to: 'ans_end', condition: 'route:approved' },
      ],
    }

    // 1. Java assertions
    const javaRes = generateJavaReachGraphCode({
      code: 's4-parity',
      name: 'S4 全链路校验',
      graphSpec: s4FullParitySpec as unknown as Record<string, unknown>,
    })
    expect(javaRes.warnings).toEqual([
      expect.stringContaining('模型实例 ID'),
      expect.stringContaining('需要模型的节点'),
      expect.stringContaining('REACHAI_APPROVAL_WEBHOOK_SECRET'),
    ])
    expect(javaRes.javaSource).not.toContain('RAW_SECRET_MUST_NEVER_LEAK_9988')
    expect(javaRes.javaSource).toContain('.notifyWebhookSecret(System.getenv("REACHAI_APPROVAL_WEBHOOK_SECRET"))')
    expect(javaRes.javaSource).toContain('.defaultRoute("rejected")')
    // Nested outputSchema preserved via .outputSchema(...) rather than flattened .outputSchemaField
    expect(javaRes.javaSource).toContain('.outputSchema(Arrays.<Object>asList(')
    expect(javaRes.javaSource).toContain('"itemProperties"')
    expect(javaRes.javaSource).toContain('"properties"')
    expect(javaRes.javaSource).toContain('.strictJsonSchema(true)')
    expect(javaRes.javaSource).toContain('.strictJsonSchema(false)')
    expect(javaRes.javaSource).toContain('.schemaRepairRetries(2)')
    expect(javaRes.javaSource).toContain('.schemaRepairRetries(0)')
    expect(javaRes.javaSource).toContain('.memory(true, 8)')
    expect(javaRes.javaSource).toContain('.promptTemplateMode("messages")')
    expect(javaRes.javaSource).toContain('.messages(Arrays.<Object>asList(')
    // PARAMETER_EXTRACT modelInstanceId & modelParams
    expect(javaRes.javaSource).toContain('.parameterExtract("param_extract", "llm", "input")')
    expect(javaRes.javaSource).toContain('.nodeModel("qwen-turbo")')
    expect(javaRes.javaSource).toContain('.config("modelParams", mapOf("temperature", Double.valueOf(0.1)))')
    // MCP_CALL serverRef & retryAllowNonIdempotent
    expect(javaRes.javaSource).toContain('.serverRef("warehouse-mcp")')
    expect(javaRes.javaSource).toContain('.retryAllowNonIdempotent(true)')
    // DYNAMIC_MAP CONTINUE
    expect(javaRes.javaSource).toContain('.dynamicParallel("dyn_map_continue", "nodeOutput.llm_default_strict.lineItems", "line", "lineIdx", 16, 4, "ui_review")')
    expect(javaRes.javaSource).toContain('.config("failureMode", "CONTINUE")')
    // INTERACTION extras
    expect(javaRes.javaSource).toContain('.interactionActions(')
    expect(javaRes.javaSource).toContain('.interactionProtectedAction("warehouse.commitReserve")')
    expect(javaRes.javaSource).toContain('.interactionBinding(')
    expect(javaRes.javaSource).toContain('.interactionDataSources(')

    // 2. Python assertions
    const pyRes = generatePythonReachGraphCode({
      code: 's4-parity',
      name: 'S4 全链路校验',
      graphSpec: s4FullParitySpec as unknown as Record<string, unknown>,
    })
    expect(pyRes.warnings).toEqual([
      expect.stringContaining('模型实例 ID'),
      expect.stringContaining('需要模型的节点'),
      expect.stringContaining('REACHAI_APPROVAL_WEBHOOK_SECRET'),
    ])
    expect(pyRes.definitionSource).not.toContain('RAW_SECRET_MUST_NEVER_LEAK_9988')
    expect(pyRes.definitionSource).toContain('import os')
    expect(pyRes.definitionSource).toContain('notify_webhook_secret=os.environ.get("REACHAI_APPROVAL_WEBHOOK_SECRET", "")')
    expect(pyRes.definitionSource).toContain('default_route="rejected"')
    expect(pyRes.definitionSource).toContain('strict_json_schema=True')
    expect(pyRes.definitionSource).toContain('strict_json_schema=False')
    expect(pyRes.definitionSource).toContain('schema_repair_retries=2')
    expect(pyRes.definitionSource).toContain('memory_enabled=True')
    expect(pyRes.definitionSource).toContain('memory_window_size=8')
    expect(pyRes.definitionSource).toContain('prompt_template_mode="messages"')
    expect(pyRes.definitionSource).toContain('messages=[')
    expect(pyRes.definitionSource).toContain('server_ref="warehouse-mcp"')
    expect(pyRes.definitionSource).toContain('retry_allow_non_idempotent=True')
    expect(pyRes.definitionSource).toContain('blocking=True')
    expect(pyRes.definitionSource).toContain('presentation_mode="text_and_card"')
    expect(pyRes.definitionSource).toContain('binding={')
    expect(pyRes.definitionSource).toContain('data_sources={"depots": "nodeOutput.mcp_write"}')
    // Common node resilience modifiers in Python
    expect(pyRes.definitionSource).toContain('.node_name("结构化抽取模型")')
    expect(pyRes.definitionSource).toContain('.node_description("未显式写 strictJsonSchema 时应默认导出 true")')
    expect(pyRes.definitionSource).toContain('.retry(3, 900)')
    expect(pyRes.definitionSource).toContain('.timeout_ms(30000)')
    expect(pyRes.definitionSource).toContain('.error_continue({"order": {"id": "N/A"}, "lineItems": []})')
    expect(pyRes.definitionSource).toContain('.error_fallback("ans_end")')

    // 3. TypeScript assertions
    const tsRes = generateTypeScriptReachGraphCode({
      code: 's4-parity',
      name: 'S4 全链路校验',
      graphSpec: s4FullParitySpec as unknown as Record<string, unknown>,
    })
    expect(tsRes.warnings).toEqual([
      expect.stringContaining('模型实例 ID'),
      expect.stringContaining('需要模型的节点'),
      expect.stringContaining('REACHAI_APPROVAL_WEBHOOK_SECRET'),
    ])
    expect(tsRes.definitionSource).not.toContain('RAW_SECRET_MUST_NEVER_LEAK_9988')
    expect(tsRes.definitionSource).toContain('"notifyWebhookSecret":process.env.REACHAI_APPROVAL_WEBHOOK_SECRET ?? \'\'')
    expect(tsRes.definitionSource).toContain('"defaultRoute":"rejected"')
    expect(tsRes.definitionSource).toContain('"strictJsonSchema":true')
    expect(tsRes.definitionSource).toContain('"strictJsonSchema":false')
    expect(tsRes.definitionSource).toContain('"schemaRepairRetries":2')
    expect(tsRes.definitionSource).toContain('"memoryEnabled":true')
    expect(tsRes.definitionSource).toContain('"memoryWindowSize":8')
    expect(tsRes.definitionSource).toContain('"promptTemplateMode":"messages"')
    expect(tsRes.definitionSource).toContain('"messages":[')
    expect(tsRes.definitionSource).toContain('"serverRef":"warehouse-mcp"')
    expect(tsRes.definitionSource).toContain('"retryAllowNonIdempotent":true')
    expect(tsRes.definitionSource).toContain('"blocking":true')
    expect(tsRes.definitionSource).toContain('"presentationMode":"text_and_card"')
    expect(tsRes.definitionSource).toContain('"binding":{')
    expect(tsRes.definitionSource).toContain('"dataSources":{"depots":"nodeOutput.mcp_write"}')
    // Common node resilience modifiers in TypeScript
    expect(tsRes.definitionSource).toContain('.nodeName("结构化抽取模型")')
    expect(tsRes.definitionSource).toContain('.nodeDescription("未显式写 strictJsonSchema 时应默认导出 true")')
    expect(tsRes.definitionSource).toContain('.retry(3, 900)')
    expect(tsRes.definitionSource).toContain('.timeoutMs(30000)')
    expect(tsRes.definitionSource).toContain('.errorContinue({"order":{"id":"N/A"},"lineItems":[]})')
    expect(tsRes.definitionSource).toContain('.errorFallback("ans_end")')

    // 4. Studio Round-Trip -> Codegen end-to-end check
    const baseForm: WorkflowCanvasSource = {
      keySlug: 's4-parity',
      modelInstanceId: '',
      systemPrompt: '',
      graphSpec: s4FullParitySpec,
    }
    const canvas = definitionToCanvas(baseForm)
    const afterSave = canvasToDefinition(baseForm, canvas)
    const javaAfterSave = generateJavaReachGraphCode({
      code: 's4-parity',
      graphSpec: afterSave.graphSpec as unknown as Record<string, unknown>,
    })
    expect(javaAfterSave.javaSource).toContain('.retryAllowNonIdempotent(true)')
    expect(javaAfterSave.javaSource).toContain('.schemaRepairRetries(2)')
    expect(javaAfterSave.javaSource).toContain('.defaultRoute("rejected")')
    expect(javaAfterSave.javaSource).not.toContain('RAW_SECRET_MUST_NEVER_LEAK_9988')
  })
})
