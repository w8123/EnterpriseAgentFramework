const test = require('node:test');
const assert = require('node:assert/strict');
const { createHash } = require('node:crypto');
const {
  ReachAiClient,
  ChatMessages,
  parseToolCallArguments,
  ReachAgent,
  ReachGraph,
  LocalGraphRunner,
  LocalLlmTurns,
  bodySignature,
} = require('../dist/index.js');

test('workflow registration matches the shared Studio and Runtime contract', () => {
  const expected = require('../../../scripts/fixtures/workflow-contract.json');
  const definition = ReachGraph.workflow('policy').revision(3)
    .retrieve('kb', 'faq', 'params.query')
    .llm('llm', 'question', { systemPrompt: 'one', modelParams: { temperature: 0.2, topP: 0.8, maxTokens: 128 } })
    .humanApproval('review', 'Review', 'Accept?', { timeoutSeconds: 125, onTimeout: 'route_timeout' })
    .tool('lookup', 'demo:lookup', { id: 42, active: false, info: { flag: true }, values: [1, 2] })
    .answer('stop', 'stop')
    .edge('kb', 'llm', 'route:evidence').edge('kb', 'stop', 'route:no_evidence')
    .edge('llm', 'review', 'always')
    .edge('review', 'lookup', 'route:approved').edge('review', 'stop', 'route:rejected')
    .edge('review', 'stop', 'route:timeout').exits('lookup', 'stop').toDefinition();
  assert.deepEqual(definition, expected);
});

test('graph registration and evidence branches are explicit', async () => {
  const builder = ReachGraph.workflow('faq').revision(3).retrieve('kb', 'faq', 'params.query');
  const runner = new LocalGraphRunner({ knowledgeBridge: (kb, query) => query === 'known' ? ['hit'] : [] });
  assert.equal((await runner.run(builder, { query: 'known' })).code, 'LOCAL_GRAPH_INVALID');
  const graph = builder.answer('yes', 'found').answer('no', 'missing')
    .edge('kb', 'yes', 'route:evidence').edge('kb', 'no', 'route:no_evidence').exits('yes', 'no');
  assert.equal(graph.toDefinition().sourceRevision, 3);
  assert.throws(() => graph.revision(0));
  assert.equal((await runner.run(graph, { query: 'known' })).answer, 'found');
  assert.equal((await runner.run(graph, { query: 'unknown' })).answer, 'missing');
  const llm = ReachGraph.workflow('chat').llm('text', 'old', { messages: [{role: 'user', content: 'new'}] });
  assert.equal(llm.toDefinition().sourceRevision, 1);
  const cfg = llm.toJSON().nodes[0].config;
  assert.deepEqual(cfg.messages, [{role: 'user', content: 'new'}]);
  assert.equal('userPrompt' in cfg || 'systemPrompt' in cfg, false);
});

test('LocalGraphRunner rejects retired config before execution and keeps market HTTP on platform', async () => {
  let calls = 0;
  const runner = new LocalGraphRunner({ mockHttp: () => ++calls });
  const first = { id: 'first', type: 'HTTP_REQUEST', config: { url: 'https://example.invalid' } };
  const last = { id: 'last', type: 'ANSWER', config: { template: 'current', answerConfig: { template: 'old' } } };
  const invalid = await runner.run({ entryNodeId: 'first', nodes: [first, last] });
  assert.equal(invalid.code, 'LOCAL_GRAPH_INVALID');
  assert.deepEqual(invalid.visitedNodeIds, []);
  assert.match(invalid.errorMessage, /answerConfig/);

  first.config = { httpConfig: { url: 'https://example.invalid' } };
  assert.equal((await runner.run({ entryNodeId: 'first', nodes: [first] })).code, 'LOCAL_GRAPH_INVALID');
  const marketBinding = { connectionId: 1, connectionRevision: 2, operationId: 3, sourceRevision: 'a'.repeat(64) };
  first.config = { httpConfig: { marketBinding } };
  assert.equal((await runner.run({ entryNodeId: 'first', nodes: [first] })).code, 'LOCAL_GRAPH_PLATFORM_GOVERNANCE_REQUIRED');
  assert.equal(calls, 0);
});

test('LocalGraphRunner rejects unsupported node fields on run, resume and replay', async () => {
  const runner = new LocalGraphRunner();
  const graph = { entryNodeId: 'one', nodes: [{ id: 'one', type: 'ANSWER', config: { template: 'current' } }] };
  const paused = await runner.run(graph, {}, { interruptBefore: ['one'] });
  const spec = paused.checkpoint.spec;
  for (const [type, fields] of Object.entries({
    LOOP: ['itemExpression', 'loopKey', 'errorMode'],
    KNOWLEDGE_RETRIEVAL: ['knowledgeBaseId', 'knowledgeBaseGroupId', 'knowledgeBaseCodes', 'knowledgeBaseCode', 'minScore'],
    CODE: ['language'], DOCUMENT_EXTRACT: ['source'], IF_ELSE: ['conditions', 'groups', 'cases'],
    TEMPLATE: ['content'], VARIABLE_AGGREGATOR: ['mode'], INTENT_CLASSIFIER: ['categories', 'input'],
    PARAMETER_EXTRACT: ['parameters', 'mode', 'input', 'extractMode'],
    MCP_CALL: ['arguments', 'args'], SUB_WORKFLOW: ['workflowCode', 'inputMapping'],
    INTERACTION: ['type', 'mode', 'renderer', 'actionKey'],
    TOOL: ['qualifiedName', 'ref', 'toolName', 'arguments'],
    PAGE_ACTION: ['route', 'confirmRequired', 'confirm', 'inputMapping', 'args'],
    KNOWLEDGE_WRITE: ['mode', 'tags'],
    HUMAN_APPROVAL: ['assigneeMode', 'approvers', 'approverUserIds', 'approverRoleCodes', 'timeoutAction'],
  })) {
    for (const field of fields) {
      const current = {
        TEMPLATE: { template: 'current' }, VARIABLE_AGGREGATOR: { aggregateMode: 'object' },
        IF_ELSE: { conditionGroups: [] }, INTENT_CLASSIFIER: { classes: [], inputExpression: 'params.question' },
        PARAMETER_EXTRACT: { extractMode: 'expression', fields: [], inputExpression: 'input' },
        KNOWLEDGE_RETRIEVAL: { knowledgeBaseCodes: ['faq'], similarityThreshold: 0.4 },
        KNOWLEDGE_WRITE: { knowledgeBaseCode: 'faq', contentExpression: 'input' },
        HUMAN_APPROVAL: { approverUsers: ['alice'], approverRoles: ['OWNER'] },
      };
      spec.nodes[0] = { id: 'one', type, config: { ...current[type], [field]: 'old' } };
      for (const result of [await runner.run(spec), await runner.resume(paused),
        await runner.forkAndReplay(spec, paused.stepCheckpoints[0])]) {
        assert.equal(result.code, 'LOCAL_GRAPH_INVALID', field);
        assert.ok(result.errorMessage.includes('config.' + field));
        assert.deepEqual(result.visitedNodeIds, []);
      }
    }
  }
});

test('TOOL only uses its declared ref and a single argument source', async () => {
  const calls = [];
  const runner = new LocalGraphRunner({ readOnlyTools: { query: args => calls.push(args) } });
  const ref = { qualifiedName: 'erp:query', name: 'query' };
  const config = { inputMapping: { n: 'params.n' }, args: { extra: true } };
  const graph = { entryNodeId: 'one', nodes: [{ id: 'one', type: 'TOOL', ref, config }] };
  assert.equal((await runner.run(graph)).success, false);
  assert.deepEqual(calls, []);
  delete ref.qualifiedName;
  assert.equal((await runner.run(graph, { n: 0 })).success, true);
  config.inputMapping = {};
  assert.equal((await runner.run(graph)).success, true);
  assert.deepEqual(calls, [{ n: 0 }, { extra: true }]);
});

test('ReachAiClient supports signed project resources (chat, tools, structured schema, stream, embed, rerank, knowledge) and definition sync', async () => {
  const receivedAgents = [];
  let invalidReceipt;
  const mockFetch = async (url, init) => {
    const parsed = new URL(url);
    const method = (init.method || 'GET').toUpperCase();
    const body = init.body ? Buffer.from(init.body) : Buffer.alloc(0);
    const headers = init.headers;
    const expected = bodySignature(
      method,
      parsed.pathname,
      'erp',
      'app_n1',
      headers['X-ReachAI-Timestamp'],
      headers['X-ReachAI-Nonce'],
      body,
      'sec_n1',
    );
    assert.equal(headers['X-ReachAI-Signature'], expected);
    assert.equal(headers['X-ReachAI-Body-SHA256'], createHash('sha256').update(body).digest('hex'));
    const payload = body.length ? JSON.parse(body.toString('utf8')) : {};

    if (parsed.pathname === '/api/project-resources/erp/model/generate') {
      if (payload.format === 'json') {
        return new Response(JSON.stringify({ code: 200, data: { summary: 'Node JSON摘要', refundAmount: 19.5 } }), { status: 200 });
      }
      return new Response(JSON.stringify({ code: 200, data: 'Node 文本摘要' }), { status: 200 });
    }

    if (parsed.pathname === '/api/project-resources/erp/model/chat') {
      if (payload.responseFormat === 'json_schema') {
        assert.equal(payload.schemaRepairRetries, 1);
        assert.ok(payload.jsonSchema.properties.summary);
        return new Response(
          JSON.stringify({
            code: 200,
            data: {
              content: '{"summary":"退款核准","refundAmount":64.5}',
              structuredOutput: { summary: '退款核准', refundAmount: 64.5 },
              schemaRepairAttempts: 1,
              finishReason: 'stop',
            },
          }),
          { status: 200 },
        );
      }
      assert.equal(payload.tools[0].function.name, 'lookup_order');
      assert.deepEqual(payload.messages[1].imageUrls, ['https://img.internal/node.png']);
      return new Response(
        JSON.stringify({
          code: 200,
          data: {
            content: '',
            finishReason: 'tool_calls',
            toolCalls: [
              {
                id: 'tc_n1',
                type: 'function',
                function: { name: 'lookup_order', arguments: '{"orderId":"ORD-N8"}' },
              },
            ],
            usage: { promptTokens: 12, completionTokens: 6, totalTokens: 18 },
          },
        }),
        { status: 200 },
      );
    }

    if (parsed.pathname === '/api/project-resources/erp/model/chat/stream') {
      const sse =
        'data: {"type":"reasoning.delta","text":"核对订单..."}\n\n' +
        'data: {"type":"content.delta","text":"已完成"}\n\n' +
        'data: {"type":"usage","usage":{"promptTokens":9,"completionTokens":4,"totalTokens":13}}\n\n' +
        'data: {"type":"completed","finishReason":"stop"}\n\n';
      return new Response(sse, { status: 200, headers: { 'Content-Type': 'text/event-stream' } });
    }

    if (parsed.pathname === '/api/project-resources/erp/model/embed') {
      return new Response(
        JSON.stringify({
          code: 200,
          data: { model: 'bge-m3', provider: 'local', dimension: 3, embeddings: [[0.1, 0.2, -0.3]] },
        }),
        { status: 200 },
      );
    }

    if (parsed.pathname === '/api/project-resources/erp/model/rerank') {
      return new Response(
        JSON.stringify({
          code: 200,
          data: {
            model: 'bge-reranker',
            results: [
              { index: 1, score: 0.94, document: '七天无理由新规' },
              { index: 0, score: 0.18, document: '旧版说明' },
            ],
          },
        }),
        { status: 200 },
      );
    }

    if (parsed.pathname === '/api/project-resources/erp/knowledge/search') {
      return new Response(
        JSON.stringify({
          code: 200,
          data: [{ chunkId: 'c1', fileId: 'f1', title: '售后政策', score: 0.89, content: '极速退款说明' }],
        }),
        { status: 200 },
      );
    }

    if (parsed.pathname === '/api/project-workflows/erp/stream') {
      assert.equal(payload.conversationId, 'conv_node_77');
      const sse =
        'event: node.reasoning.delta\ndata: {"nodeId":"llm_1","nodeType":"LLM","text":"思考路径"}\n\n' +
        'event: node.progress\ndata: {"nodeId":"llm_1","nodeType":"LLM","phase":"tool_call.started","tool":"orders.query"}\n\n' +
        'event: message.delta\ndata: {"text":"工作流完成"}\n\n' +
        'event: execution.completed\ndata: {"executionId":"wfe_n9","status":"COMPLETED","success":true,"waiting":false,"answer":"工作流完成","conversationId":"conv_node_77"}\n\n';
      return new Response(sse, { status: 200, headers: { 'Content-Type': 'text/event-stream' } });
    }

    if (
      parsed.pathname === '/api/registry/projects/erp/agent-graphs/sync' ||
      parsed.pathname === '/api/registry/projects/erp/agents/sync'
    ) {
      assert.equal('apply' in payload, Boolean(payload.graphs));
      if (invalidReceipt) return Response.json(invalidReceipt);
      if (payload.graphs) return Response.json({ received: 1, items: [{ graphCode: 'refund-flow' }] });
      receivedAgents.push(...payload.agents);
      return Response.json({ items: payload.agents.map(({ code, revision }) =>
        ({ code, revision, status: revision === 1 ? 'CREATED' : 'UPDATED' })) });
    }

    throw new Error(`Unexpected pathname: ${parsed.pathname}`);
  };

  const client = new ReachAiClient({
    registryUrl: 'https://reachai.internal',
    projectCode: 'erp',
    appKey: 'app_n1',
    appSecret: 'sec_n1',
    fetch: mockFetch,
  });

  assert.equal(await client.generate('default', 'hi'), 'Node 文本摘要');
  const genJson = await client.generateJson('default', 'json');
  assert.equal(genJson.summary, 'Node JSON摘要');

  const chatRes = await client.chat(
    'assistant',
    [ChatMessages.system('你是助手'), ChatMessages.user('查 ORD-N8', ['https://img.internal/node.png'])],
    {
      temperature: 0.2,
      tools: [
        {
          name: 'lookup_order',
          description: '查询订单',
          parameters: { type: 'object', properties: { orderId: { type: 'string' } }, required: ['orderId'] },
        },
      ],
    },
  );
  assert.equal(chatRes.toolCalls.length, 1);
  assert.deepEqual(parseToolCallArguments(chatRes.toolCalls[0]), { orderId: 'ORD-N8' });

  const structured = await client.chatStructured(
    'assistant',
    [ChatMessages.user('输出结构化退款')],
    {
      type: 'object',
      properties: { summary: { type: 'string' }, refundAmount: { type: 'number' } },
      required: ['summary', 'refundAmount'],
    },
  );
  assert.equal(structured.summary, '退款核准');
  assert.equal(structured.refundAmount, 64.5);

  const chatEvents = [];
  for await (const ev of client.streamChat('assistant', [ChatMessages.user('流式')])) {
    chatEvents.push(ev);
  }
  assert.deepEqual(
    chatEvents.map((e) => e.type),
    ['reasoning.delta', 'content.delta', 'usage', 'completed'],
  );
  assert.equal(chatEvents[0].text, '核对订单...');
  assert.equal(chatEvents[1].text, '已完成');
  assert.equal(chatEvents[2].usage.totalTokens, 13);

  assert.deepEqual(await client.embedOne('embedder', '退货'), [0.1, 0.2, -0.3]);
  const reranked = await client.rerank('reranker', '退货政策', ['旧版说明', '七天无理由新规'], 2);
  assert.equal(reranked[0].index, 1);
  assert.equal(reranked[0].document, '七天无理由新规');

  const hits = await client.searchKnowledge('policy_kb', '极速退款', 2);
  assert.equal(hits.length, 1);
  assert.equal(hits[0].content, '极速退款说明');

  const wfEvents = [];
  for await (const ev of client.streamWorkflow('refund-flow', { id: 1 }, { conversationId: 'conv_node_77' })) {
    wfEvents.push(ev);
  }
  assert.equal(wfEvents[0].reasoning, '思考路径');
  assert.equal(wfEvents[1].progress.phase, 'tool_call.started');
  assert.equal(wfEvents[2].text, '工作流完成');
  assert.equal(wfEvents[3].result.conversationId, 'conv_node_77');

  const wf = ReachGraph.workflow('refund-flow', '退款流').answer('done', 'ok');
  const agent = ReachAgent.define('refund-agent')
    .name('售后智能体')
    .instructions('处理售后退款')
    .model('assistant')
    .workflow(wf)
    .skill('reachai/order-policy', '1.0.0')
    .build();
  assert.deepEqual(agent.toJSON().workflows, ['refund-flow']);
  assert.equal((await client.syncWorkflows([wf])).received, 1);
  for (const [type, config] of [
    ['KNOWLEDGE_WRITE', { mode: 'draft' }], ['KNOWLEDGE_WRITE', { tags: [] }],
    ['HUMAN_APPROVAL', { approverUsers: ['alice'], approvers: [] }],
  ]) {
    const definition = wf.toDefinition();
    definition.graphSpec.nodes[0] = { id: 'one', type, config };
    await assert.rejects(client.syncWorkflows([definition]), /invalid config/);
  }
  await assert.rejects(client.syncAgents([agent], false), /does not support preview/);
  assert.equal((await client.syncAgents([agent])).items[0].status, 'CREATED');
  const dependencies = {
    businessDiscovery: {
      sourceVersion: 2, ownerEnabled: false,
      systems: [{ projectId: 8, projectCode: 'orders', scope: { projectCode: 'orders', mode: 'ALL', follow: 'READ' } }],
      writeRequests: [{ projectId: 8, projectCode: 'orders', sourceKind: 'CAPABILITY', sourceRef: 'orders.refund' }],
    },
    marketTools: [{ connectionId: 11, connectionRevision: 2, operationId: 13, sourceRevision: 'a'.repeat(64) }],
  };
  const nextRevision = { ...agent.toJSON(), revision: 2, skills: {}, ...dependencies };
  assert.equal((await client.syncAgents([nextRevision])).items[0].revision, 2);
  const builder = ReachAgent.define('refund-agent').name('售后智能体').instructions('处理售后退款')
    .model('assistant').workflow(wf).revision(2).businessDiscovery(dependencies.businessDiscovery)
    .marketTools(dependencies.marketTools);
  const built = builder.build();
  assert.deepEqual(built.toJSON(), nextRevision);
  await client.syncAgents([built]);
  assert.deepEqual(receivedAgents, [agent.toJSON(), nextRevision, nextRevision]);
  assert.throws(() => builder.marketTools([...dependencies.marketTools, ...dependencies.marketTools]).build(), /Duplicate/);
  invalidReceipt = { code: 200, data: { received: 1, items: [] } };
  await assert.rejects(client.syncWorkflows([wf]), /sync response/);
  await assert.rejects(client.syncAgents([agent]), /sync response/);
  invalidReceipt = { items: [{ code: agent.code, revision: 1, status: 'UPDATED' }] };
  await assert.rejects(client.syncAgents([built]), /Agent receipt/);
  invalidReceipt = { items: [{ code: agent.code, revision: 3, status: 'SUPERSEDED' }] };
  assert.equal((await client.syncAgents([built])).items[0].revision, 3);
});

test('LocalGraphRunner enforces fail-closed defaults and supports REVIEW_EDIT pause/resume, JS CODE, agentTools, and mocks', async () => {
  const defaultRunner = new LocalGraphRunner();
  const govGraph = ReachGraph.workflow('gov-only').humanApproval('ap', '审批', '请审批');
  assert.equal((await defaultRunner.run(govGraph)).code, 'LOCAL_GRAPH_PLATFORM_GOVERNANCE_REQUIRED');

  const jsGraph = ReachGraph.workflow('js-only').code('js', 'function main(inputs) { return { x: 1 }; }', 'javascript');
  assert.equal((await defaultRunner.run(jsGraph)).code, 'LOCAL_GRAPH_PLATFORM_SANDBOX_REQUIRED');

  // REVIEW_EDIT + HUMAN_APPROVAL pause/resume
  const reviewGraph = ReachGraph.workflow('review-flow')
    .reviewEdit('review_step', '审阅退款金额', 'params.draft', {
      fields: [
        { key: 'orderId', type: 'string', required: true },
        { key: 'amount', type: 'number', required: true },
      ],
      outputAlias: 'reviewed',
    })
    .humanApproval('mgr_gate', '主管审批', '审批 {{ var.reviewed.orderId }}={{ var.reviewed.amount }}')
    .answer('ok_ans', 'DONE={{ var.reviewed.orderId }}:{{ var.reviewed.amount }}')
    .answer('rej_review', 'REVIEW_REJECTED')
    .answer('rej_mgr', 'MGR_REJECTED')
    .edge('review_step', 'mgr_gate')
    .onRoute('review_step', 'reject', 'rej_review')
    .edge('mgr_gate', 'ok_ans')
    .onRoute('mgr_gate', 'rejected', 'rej_mgr')
    .exits('ok_ans', 'rej_review', 'rej_mgr');

  const ixRunner = new LocalGraphRunner({ enableInteractiveTesting: true });
  const paused1 = await ixRunner.run(reviewGraph, { draft: { orderId: 'ORD-801', amount: 120 } });
  assert.equal(paused1.waiting, true);
  assert.equal(paused1.waitingNodeId, 'review_step');
  assert.deepEqual(paused1.uiRequest.prefilled, { orderId: 'ORD-801', amount: 120 });

  const rejected1 = await ixRunner.resume(paused1, 'reject', {});
  assert.equal(rejected1.success, true);
  assert.equal(rejected1.answer, 'REVIEW_REJECTED');

  const paused2 = await ixRunner.resume(paused1, 'submit', { amount: 95.5 });
  assert.equal(paused2.waiting, true);
  assert.equal(paused2.waitingNodeId, 'mgr_gate');
  assert.equal(paused2.uiRequest.prompt, '审批 ORD-801=95.5');

  const done = await ixRunner.resume(paused2, 'approved', {});
  assert.equal(done.success, true);
  assert.equal(done.answer, 'DONE=ORD-801:95.5');

  // JS CODE + agentTools ReAct loop + structured schema repair + HTTP/MCP/SubWorkflow mocks
  const child = ReachGraph.workflow('tax-child')
    .code(
      'js_tax',
      'function main(inputs) { return { tax: inputs.amount * 0.1, __progress: ["tax_ok"] }; }',
      'javascript',
      { inputs: { amount: 'params.amount' } },
    )
    .answer('child_done', '{{ nodeOutput.js_tax.tax }}')
    .edge('js_tax', 'child_done');

  const parent = ReachGraph.workflow('full-suite')
    .httpRequest('fx', 'GET', 'https://fx.internal/rate', { queryParams: { ccy: '{{ params.ccy }}' } })
    .mcpCall('stock', 'https://mcp.internal/rpc', 'stock.check', { sku: 'params.sku' })
    .subWorkflow('sub_tax', 'tax-child', { amount: 'params.amount' }, { versionId: 1 })
    .llm('agent_llm', '核算 {{ params.orderId }}', {
      modelInstanceId: 'm-1',
      agentTools: ['erp:order.detail'],
      maxToolIterations: 3,
      outputSchema: [
        { name: 'summary', type: 'string', required: true },
        { name: 'total', type: 'number', required: true },
      ],
      schemaRepairRetries: 1,
      streamReasoning: true,
    })
    .answer(
      'ans',
      '{{ nodeOutput.agent_llm.summary }}|{{ nodeOutput.agent_llm.total }}|TAX={{ nodeOutput.sub_tax.answer }}|FX={{ nodeOutput.fx.rate }}|MCP={{ nodeOutput.stock.ok }}',
    )
    .edge('fx', 'stock')
    .edge('stock', 'sub_tax')
    .edge('sub_tax', 'agent_llm')
    .edge('agent_llm', 'ans');

  let turns = 0;
  const fullRunner = new LocalGraphRunner({
    allowJavaScriptCode: true,
    readOnlyTools: {
      'erp:order.detail': (args) => ({ orderId: args.orderId, amount: 200 }),
    },
    toolAwareLlmBridge: () => {
      turns += 1;
      if (turns === 1) {
        return LocalLlmTurns.callTools([{ id: 'tc_1', name: 'erp_order_detail', arguments: { orderId: 'ORD-950' } }]);
      }
      if (turns === 2) {
        return LocalLlmTurns.text('{"summary":"缺少total"}');
      }
      return LocalLlmTurns.text('{"summary":"ORD-950核算完成","total":220}');
    },
    mockHttp: (_m, _u, _h, q) => ({ rate: q.ccy === 'USD' ? 7.2 : 1.0 }),
    mockMcp: (_s, _t, a) => ({ ok: true, sku: a.sku }),
    subWorkflows: { 'tax-child': { ...child.toJSON(), versionId: 1 } },
  });

  const res = await fullRunner.run(parent, { orderId: 'ORD-950', ccy: 'USD', sku: 'SKU-2', amount: 200 });
  assert.equal(res.success, true, res.errorMessage);
  assert.equal(turns, 3);
  assert.equal(res.answer, 'ORD-950核算完成|220|TAX=20|FX=7.2|MCP=true');
  const phases = res.progressEvents.map((e) => e.phase).filter(Boolean);
  assert.ok(phases.includes('tool_call.started'));
  assert.ok(phases.includes('tool_call.completed'));
  assert.ok(phases.includes('schema_repair.retry'));
});

test('required evidence is decided per knowledge base', async () => {
  for (const sample of require('../../../scripts/fixtures/workflow-evidence.json')) {
    const results = new Map(sample.results.map((value, i) => ['kb' + i, value]));
    const runner = new LocalGraphRunner({ knowledgeBridge: (kb, query, topK, threshold) => {
      assert.equal(threshold, 0.75);
      return results.get(kb);
    } });
    const graph = ReachGraph.workflow('faq').retrieve('kb', [...results.keys()], 'params.query', { similarityThreshold: 0.75 })
      .answer('yes', 'HIT').answer('no', 'MISS')
      .edge('kb', 'yes', 'route:evidence').edge('kb', 'no', 'route:no_evidence').exits('yes', 'no');
    const result = await runner.run(graph, { query: 'test' });
    assert.equal(result.success, true, sample.name);
    assert.equal(result.answer, sample.expected, sample.name);
  }
});

test('invalid resources and scoped tools fail before a local handler can run', async () => {
  const calls = [];
  const runner = new LocalGraphRunner({
    knowledgeBridge: (...args) => calls.push(args), codeRunner: (...args) => calls.push(args),
    readOnlyTools: { lookup: (...args) => calls.push(args) },
    toolAwareLlmBridge: () => LocalLlmTurns.callTools([{ id: '1', name: 'erp_lookup', arguments: {} }]),
    subWorkflows: { child: { versionId: 2, ...ReachGraph.workflow('child').answer('done', 'ok').toJSON() } },
  });
  const run = (type, config) => runner.run({ entryNodeId: 'one', nodes: [{ id: 'one', type, config }] });
  for (const language of ['js', 'python3', 'py']) assert.equal((await run('CODE', { language })).code, 'LOCAL_GRAPH_INVALID');
  for (const cfg of [undefined, {}, { instruction: 'extract', modelInstanceId: 'model' }, { extractMode: 'auto' }]) {
    assert.equal((await run('PARAMETER_EXTRACT', cfg)).code, 'LOCAL_GRAPH_INVALID');
  }
  for (const cfg of [undefined, { evidencePolicy: 'OPTIONAL' }, { knowledgeBaseCodes: 'faq' },
    { knowledgeBaseCodes: ['faq'], similarityThreshold: 1.1 }, { knowledgeBaseCodes: ['faq'], minScore: 0 }]) {
    assert.equal((await run('KNOWLEDGE_RETRIEVAL', cfg)).code, 'LOCAL_GRAPH_INVALID');
  }
  assert.equal((await run('SUB_WORKFLOW', { workflowId: 'child', versionId: 1 })).success, false);
  assert.equal((await run('LLM', { agentTools: ['erp:lookup'] })).success, false);
  assert.deepEqual(calls, []);
});

test('FOREACH preserves safe failure positions and propagates governance refusal', async () => {
  const runner = new LocalGraphRunner({ readOnlyTools: { next: ({ n }) => {
    if (n < 0) throw new Error('private data');
    return n;
  } } });
  const run = (errorMode, type = 'TOOL') => runner.run({ entryNodeId: 'loop', nodes: [
    { id: 'loop', type: 'LOOP', config: { collection: 'params.items', bodyEntry: 'step', errorMode } },
    { id: 'step', type, ref: { name: 'next' }, config: { inputMapping: { n: 'var.item' } } },
  ] }, { items: [-1, 1, -2, 2] });
  assert.equal((await run('CONTINUE')).code, 'LOCAL_GRAPH_INVALID');
  assert.equal((await run('TERMINATE')).success, false);
  assert.deepEqual((await run('SKIP')).nodeOutputs.loop, [1, 2]);
  const kept = (await run('KEEP')).nodeOutputs.loop;
  assert.deepEqual(kept.map((item) => item.index ?? item), [0, 1, 2, 2]);
  assert.equal(kept[0].error, 'LOCAL_GRAPH_NODE_FAILED');
  assert.equal(JSON.stringify(kept).includes('private data'), false);
  assert.equal((await run('KEEP', 'HUMAN_APPROVAL')).code, 'LOCAL_GRAPH_PLATFORM_GOVERNANCE_REQUIRED');
});
