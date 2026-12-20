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

test('ReachAiClient supports signed project resources (chat, tools, structured schema, stream, embed, rerank, knowledge) and definition sync', async () => {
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
      return new Response(JSON.stringify({ code: 200, data: { received: 1, status: 'OK' } }), { status: 200 });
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
    [ChatMessages.system('你是助手'), ChatMessages.userWithImages('查 ORD-N8', ['https://img.internal/node.png'])],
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
  assert.equal((await client.syncAgents([agent])).received, 1);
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
    subWorkflows: { 'tax-child': child },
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
