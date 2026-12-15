import { describe, expect, it } from 'vitest'
import type { AgentForm, WorkflowGraphSpec } from '@/types/agent'
import { canvasToDefinition, definitionToCanvas } from './studio'
import { generateJavaReachGraphCode } from './workflowJavaCodegen'
import {
  generatePythonReachGraphCode,
  generateTypeScriptReachGraphCode,
} from './workflowPolyglotCodegen'

describe('S4 Three-SDK ReachGraph Codegen & Studio Serialization Parity', () => {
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
            userPrompt: '提取订单 {{ input }}',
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
            userPrompt: '宽松 JSON',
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
    expect(javaRes.warnings).toHaveLength(1)
    expect(javaRes.warnings[0]).toContain('REACHAI_APPROVAL_WEBHOOK_SECRET')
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
    expect(pyRes.warnings).toHaveLength(1)
    expect(pyRes.warnings[0]).toContain('REACHAI_APPROVAL_WEBHOOK_SECRET')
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
    expect(tsRes.warnings).toHaveLength(1)
    expect(tsRes.warnings[0]).toContain('REACHAI_APPROVAL_WEBHOOK_SECRET')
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
    const baseForm = {
      name: 'S4 全链路校验',
      keySlug: 's4-parity',
      modelInstanceId: '',
      systemPrompt: '',
      graphSpec: s4FullParitySpec,
    } as AgentForm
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
