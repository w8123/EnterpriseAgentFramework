const test = require('node:test');
const assert = require('node:assert/strict');
const { ReachGraph } = require('../dist/index.js');

test('Node ReachGraph S4 supports fileInput, fileOutput, fluent resilience modifiers, LLM nested schema/memory/messages, MCP_CALL, INTERACTION, and HUMAN_APPROVAL', () => {
  const spec = ReachGraph.workflow('s4-ts-flow', 'S4 TS 闭环测试')
    .fileInput('file_in', 'params.uploadFile', { outputAlias: 'raw_file' })
    .nodeName('读取上传文件')
    .nodeDescription('解析员工上传附件')
    .llm('analyze_llm', '分析 {{ nodeOutput.file_in }}', {
      systemPrompt: '输出嵌套 JSON',
      modelInstanceId: 'qwen-max',
      outputSchema: [
        {
          name: 'summary',
          type: 'object',
          required: true,
          properties: [{ name: 'title', type: 'string', required: true }],
        },
        {
          name: 'rows',
          type: 'array',
          required: true,
          itemType: 'object',
          itemProperties: [{ name: 'sku', type: 'string', required: true }],
        },
      ],
      strictJsonSchema: true,
      schemaRepairRetries: 9,
      memoryEnabled: true,
      memoryWindowSize: 12,
      promptTemplateMode: 'messages',
      messages: [
        { id: 'm1', role: 'system', content: '输出嵌套 JSON', enabled: true },
        { id: 'm2', role: 'user', content: '分析 {{ nodeOutput.file_in }}', enabled: true },
      ],
      modelParams: { temperature: 0.2 },
    })
    .nodeName('结构化提取')
    .retry(3, 800)
    .timeoutMs(20000)
    .errorContinue({ summary: { title: 'fallback' }, rows: [] })
    .mcpCall(
      'mcp_lookup',
      'https://mcp.example.com/rpc',
      'inventory.batchCheck',
      { rows: 'nodeOutput.analyze_llm.rows' },
      {
        serverRef: 'erp-mcp',
        retryAllowNonIdempotent: true,
        description: '通过选项传入描述',
        retry: { enabled: true, maxAttempts: 2, backoffMs: 600 },
        errorPolicy: { strategy: 'FALLBACK', fallbackNodeId: 'file_out', timeoutMs: 10000 },
      },
    )
    .parameterExtract(
      'param_llm',
      [{ name: 'warehouse', type: 'string', required: true }],
      {
        extractMode: 'llm',
        inputExpression: 'nodeOutput.mcp_lookup',
        modelInstanceId: 'qwen-plus',
        modelParams: { temperature: 0.1 },
      },
    )
    .interaction('review_card', 'REVIEW_EDIT', '人工复核', {
      actions: [{ id: 'confirm', label: '确认' }],
      protectedAction: 'orders.commit',
      binding: { sourceKind: 'TOOL', qualifiedName: 'erp:order.commit' },
      dataSources: { warehouses: 'nodeOutput.mcp_lookup' },
      blocking: true,
      presentationMode: 'text_and_card',
    })
    .humanApproval('final_approval', '财务放行', '是否确认导出？', {
      approverMode: 'RUNNER',
      defaultRoute: 'rejected',
      notifyWebhookFormat: 'feishu',
      notifyWebhookUrl: 'https://open.feishu.cn/hook/s4',
      notifyWebhookSecret: 'env_secret_val',
    })
    .fileOutput('file_out', 'inventory-report.xlsx', 'nodeOutput.analyze_llm.rows', { outputAlias: 'report_ref' })
    .nodeName('生成报表文件')
    .edge('file_in', 'analyze_llm')
    .edge('analyze_llm', 'mcp_lookup')
    .edge('mcp_lookup', 'param_llm')
    .edge('param_llm', 'review_card')
    .edge('review_card', 'final_approval')
    .onRoute('final_approval', 'approved', 'file_out')
    .entry('file_in')
    .exits('file_out')
    .toJSON();

  assert.equal(spec.entryNodeId, 'file_in');
  assert.deepEqual(spec.exitNodeIds, ['file_out']);

  const byId = Object.fromEntries(spec.nodes.map((n) => [n.id, n]));

  assert.equal(byId.file_in.type, 'FILE_INPUT');
  assert.equal(byId.file_in.name, '读取上传文件');
  assert.equal(byId.file_in.description, '解析员工上传附件');
  assert.equal(byId.file_in.config.sourceExpression, 'params.uploadFile');
  assert.equal(byId.file_in.config.outputAlias, 'raw_file');

  const llm = byId.analyze_llm;
  assert.equal(llm.name, '结构化提取');
  assert.deepEqual(llm.retry, { enabled: true, maxAttempts: 3, backoffMs: 800 });
  assert.deepEqual(llm.errorPolicy, {
    timeoutMs: 20000,
    strategy: 'CONTINUE',
    defaultOutput: { summary: { title: 'fallback' }, rows: [] },
  });
  assert.equal(llm.config.strictJsonSchema, true);
  assert.equal(llm.config.schemaRepairRetries, 2);
  assert.equal(llm.config.memoryEnabled, true);
  assert.equal(llm.config.memoryWindowSize, 12);
  assert.equal(llm.config.promptTemplateMode, 'messages');
  assert.equal(llm.config.messages.length, 2);
  assert.equal(llm.config.outputSchema[1].itemType, 'object');
  assert.equal(llm.config.outputSchema[1].itemProperties[0].name, 'sku');

  const mcp = byId.mcp_lookup;
  assert.equal(mcp.description, '通过选项传入描述');
  assert.equal(mcp.config.serverRef, 'erp-mcp');
  assert.equal(mcp.config.retryAllowNonIdempotent, true);
  assert.deepEqual(mcp.retry, { enabled: true, maxAttempts: 2, backoffMs: 600 });
  assert.deepEqual(mcp.errorPolicy, {
    strategy: 'FALLBACK',
    fallbackNodeId: 'file_out',
    timeoutMs: 10000,
  });

  assert.equal(byId.param_llm.config.modelInstanceId, 'qwen-plus');
  assert.deepEqual(byId.param_llm.config.modelParams, { temperature: 0.1 });

  assert.deepEqual(byId.review_card.config.behavior, { blocking: true });
  assert.deepEqual(byId.review_card.config.presentation, { mode: 'text_and_card' });
  assert.equal(byId.review_card.config.binding.sourceKind, 'TOOL');
  assert.deepEqual(byId.review_card.config.dataSources, { warehouses: 'nodeOutput.mcp_lookup' });

  assert.equal(byId.final_approval.config.defaultRoute, 'rejected');
  assert.equal(byId.final_approval.config.notifyWebhookSecret, 'env_secret_val');

  assert.equal(byId.file_out.type, 'FILE_OUTPUT');
  assert.equal(byId.file_out.name, '生成报表文件');
  assert.equal(byId.file_out.config.fileName, 'inventory-report.xlsx');
  assert.equal(byId.file_out.config.sourceExpression, 'nodeOutput.analyze_llm.rows');
  assert.equal(byId.file_out.config.outputAlias, 'report_ref');

  assert.throws(() => ReachGraph.workflow('empty').nodeName('bad'), /No current node/);
});
