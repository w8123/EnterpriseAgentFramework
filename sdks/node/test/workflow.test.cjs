const test = require('node:test');
const assert = require('node:assert/strict');
const { createHash, createHmac } = require('node:crypto');
const {
  ReachWorkflowClient,
  ReachGraph,
  verifyWebhookSignature,
  bodySignature,
} = require('../dist/index.js');

test('stream decoder handles split UTF-8, comments, multiline data and an unterminated final event', async () => {
  const bytes = Buffer.from(': heartbeat\r\nevent: message.delta\r\ndata: {\r\ndata: "text":"你好"}\r\n\r\ndata: {"n":2}');
  const client = new ReachWorkflowClient({
    registryUrl: 'https://control.example.com', projectCode: 'erp', appKey: 'example', appSecret: 'fixture',
    fetch: async () => new Response(new ReadableStream({
      start(controller) {
        for (const byte of bytes) controller.enqueue(Uint8Array.of(byte));
        controller.close();
      },
    })),
  });
  const events = [];
  for await (const event of client.stream('order-flow', {})) events.push(event);
  assert.equal(events.length, 2);
  assert.equal(events[0].text, '你好');
  assert.equal(events[1].event, 'message');
  assert.deepEqual(events[1].data, { n: 2 });
});

test('leaving a stream releases the reader and cancels the pending response', async () => {
  let cancelled = false;
  const body = new ReadableStream({
    start(controller) {
      controller.enqueue(Buffer.from('event:\rdata: {"n":1}\r\r: heartbeat'));
    },
    cancel() { cancelled = true; },
  });
  const client = new ReachWorkflowClient({
    registryUrl: 'https://control.example.com', projectCode: 'erp', appKey: 'example', appSecret: 'fixture',
    fetch: async () => new Response(body),
  });
  for await (const event of client.stream('order-flow', {})) {
    assert.equal(event.event, 'message');
    break;
  }
  assert.equal(cancelled, true);
  assert.equal(body.locked, false);
});

test('a repeated stream exposes a snapshot and cancellation waits for worker acknowledgement', async () => {
  let polls = 0;
  const client = new ReachWorkflowClient({
    registryUrl: 'https://control.example.com', projectCode: 'erp', appKey: 'example', appSecret: 'fixture',
    fetch: async url => {
      if (url.endsWith('/stream')) {
        return new Response('event: execution.snapshot\ndata: {"executionId":"wfe_retry","status":"CANCELLING"}\n\n',
          { headers: { 'content-type': 'text/event-stream' } });
      }
      assert.ok(url.endsWith('/executions/wfe_retry'));
      return Response.json({ code: 200, data: { executionId: 'wfe_retry', status: ++polls === 1 ? 'CANCELLING' : 'CANCELLED' } });
    },
  });
  const events = [];
  for await (const ev of client.stream('order-flow', {}, { idempotencyKey: 'same-key' })) events.push(ev);
  assert.equal(events.length, 1);
  assert.equal(events[0].event, 'execution.snapshot');
  assert.equal(events[0].result, undefined);
  assert.equal((await client.awaitCompletion(events[0].data.executionId, 20, 3000)).status, 'CANCELLED');
  assert.equal(polls, 2);
});

test('ReachWorkflowClient supports signed run, stream, await/signal, query, trace, and batch', async () => {
  let polls = 0;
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

    if (parsed.pathname.endsWith('/run')) {
      const req = JSON.parse(body.toString('utf8'));
      if (req.inputs && req.inputs.fail) {
        return new Response(JSON.stringify({ code: 500, message: 'failed' }), { status: 200 });
      }
      return new Response(
        JSON.stringify({
          code: 200,
          data: {
            executionId: 'wfe_node_1',
            traceId: 'trace_node_1',
            status: 'COMPLETED',
            success: true,
            waiting: false,
            answer: `NODE:${req.inputs?.id ?? ''}`,
            businessKey: req.businessKey,
            idempotencyKey: req.idempotencyKey,
          },
        }),
        { status: 200 },
      );
    }
    if (parsed.pathname.endsWith('/stream')) {
      const sse =
        'event: message.delta\ndata: {"text":"Hi "}\n\n' +
        'event: message.delta\ndata: {"text":"Node"}\n\n' +
        'event: execution.completed\ndata: {"executionId":"wfe_ns1","status":"COMPLETED","success":true,"waiting":false,"answer":"Hi Node"}\n\n';
      return new Response(sse, { status: 200, headers: { 'Content-Type': 'text/event-stream' } });
    }
    if (parsed.pathname.endsWith('/start')) {
      return new Response(
        JSON.stringify({ code: 200, data: { executionId: 'wfe_na1', status: 'RUNNING', success: true, waiting: false } }),
        { status: 200 },
      );
    }
    if (parsed.pathname.endsWith('/executions/wfe_na1')) {
      polls++;
      return new Response(
        JSON.stringify({
          code: 200,
          data:
            polls === 1
              ? { executionId: 'wfe_na1', status: 'RUNNING', success: true, waiting: false }
              : { executionId: 'wfe_na1', status: 'WAITING_INPUT', success: true, waiting: true, interactionId: 'ix_n1' },
        }),
        { status: 200 },
      );
    }
    if (parsed.pathname.endsWith('/executions/wfe_na1/signal')) {
      return new Response(
        JSON.stringify({
          code: 200,
          data: { executionId: 'wfe_na1', status: 'COMPLETED', success: true, waiting: false, answer: 'approved' },
        }),
        { status: 200 },
      );
    }
    if (parsed.pathname.endsWith('/executions/query')) {
      return new Response(
        JSON.stringify({
          code: 200,
          data: { items: [{ executionId: 'wfe_node_1', status: 'COMPLETED', success: true, waiting: false, businessKey: 'SO-7' }] },
        }),
        { status: 200 },
      );
    }
    if (parsed.pathname.endsWith('/executions/wfe_node_1/trace')) {
      return new Response(
        JSON.stringify({ code: 200, data: { resourceSpans: [{ scopeSpans: [{ spans: [{ traceId: 'b'.repeat(32) }] }] }] } }),
        { status: 200 },
      );
    }
    throw new Error(`Unexpected path: ${parsed.pathname}`);
  };

  const client = new ReachWorkflowClient({
    registryUrl: 'https://control.example.com',
    projectCode: 'erp',
    appKey: 'app_n1',
    appSecret: 'sec_n1',
    fetch: mockFetch,
  });

  const runRes = await client.run(
    'order-flow',
    { id: '42' },
    {
      idempotencyKey: 'idem-n1',
      businessKey: 'SO-7',
      callbackUrl: 'https://erp.example.com/hook',
      callbackSecret: 'whsec_n1',
      webhookFormat: 'dingtalk',
    },
  );
  assert.equal(runRes.answer, 'NODE:42');
  assert.equal(runRes.businessKey, 'SO-7');

  const deltas = [];
  let terminal = null;
  for await (const ev of client.stream('order-flow', { id: '42' })) {
    if (ev.text) deltas.push(ev.text);
    if (ev.result) terminal = ev.result;
  }
  assert.equal(deltas.join(''), 'Hi Node');
  assert.equal(terminal.executionId, 'wfe_ns1');

  const started = await client.start('order-flow', { id: '99' });
  const waited = await client.awaitCompletion(started.executionId, 20, 3000);
  assert.equal(waited.waiting, true);
  const resumed = await client.approve(waited.executionId, { message: 'ok', actorId: 'lead-1' });
  assert.equal(resumed.status, 'COMPLETED');

  const list = await client.listByBusinessKey('SO-7');
  assert.equal(list.length, 1);
  assert.equal(list[0].executionId, 'wfe_node_1');

  const trace = await client.getTrace('wfe_node_1');
  assert.ok(Array.isArray(trace.resourceSpans));

  const batch = await client.runBatch(
    'order-flow',
    [{ id: '1' }, { id: '2', fail: true }, { id: '3' }],
    2,
    { idempotencyKey: 'b', businessKey: 'BK' },
  );
  assert.deepEqual(
    batch.map((item) => item.success),
    [true, false, true],
  );
  assert.equal(batch[2].result.businessKey, 'BK#2');
});

test('Node ReachGraph builder and webhook signature verification', () => {
  const spec = ReachGraph.workflow('ticket-triage', '工单分派')
    .inputField('html', 'string', true)
    .documentExtract('doc', 'params.html', 'markdown', [{ name: 'ticketNo', type: 'string', source: 'TK-(\\d+)' }])
    .llm('analyze', '分析 {{ nodeOutput.doc.ticketNo }}', {
      modelInstanceId: 'm-1',
      visionInputs: ['params.screenshot'],
    })
    .answer('reply', '{{ nodeOutput.analyze }}')
    .edge('doc', 'analyze')
    .edge('analyze', 'reply')
    .exits('reply')
    .toJSON();

  assert.equal(spec.schemaVersion, 2);
  assert.equal(spec.entryNodeId, 'doc');
  assert.deepEqual(spec.exitNodeIds, ['reply']);
  assert.deepEqual(spec.inputSchema, {
    type: 'object',
    properties: { html: { type: 'string' } },
    required: ['html'],
  });
  assert.equal(spec.nodes[1].config.visionEnabled, true);

  const ts = '1733456789';
  const raw = '{"event":"workflow.waiting_approval"}';
  const sig = 'sha256=' + createHmac('sha256', 'whsec_node').update(`${ts}\n${raw}`, 'utf8').digest('hex');
  assert.equal(verifyWebhookSignature('whsec_node', ts, raw, sig), true);
  assert.equal(verifyWebhookSignature('wrong', ts, raw, sig), false);
});

test('Node ReachGraph builds all 23 node types, JSON Schema inputSchema, conversationVariables, and WHILE loops', () => {
  const spec = ReachGraph.workflow('all-nodes-ts', '全23节点TS工作流', 'Parity verification')
    .inputField('orderId', 'string', true, '订单号')
    .inputField('amount', 'number', false, '金额')
    .env('REGION', 'cn-east')
    .conversationVar('turnCount', 'integer', 0, '对话轮次')
    // 1. USER_INPUT
    .userInput('n_input', [{ name: 'orderId', type: 'string', required: true }])
    // 2. LLM
    .llm('n_llm', '{{ params.orderId }}', {
      systemPrompt: 'Sys',
      modelInstanceId: 'qwen-max',
      agentTools: ['orders.getOrder'],
      maxToolIterations: 4,
    })
    // 3. KNOWLEDGE_RETRIEVAL
    .retrieve('n_kb', ['kb_orders', 'kb_policy'], '{{ params.orderId }}', {
      topK: 5,
      similarityThreshold: 0.7,
      searchMode: 'hybrid',
      rerankEnabled: true,
      evidencePolicy: 'REQUIRED',
      metadataFilters: [{ field: 'fileType', operator: 'equals', value: 'pdf' }],
      metadataFilterLogic: 'OR',
    })
    // 4. KNOWLEDGE_WRITE
    .knowledgeWrite('n_kbw', 'kb_audit', 'Audit', 'lastOutput')
    // 5. TOOL
    .tool('n_tool', 'orders.getOrder', { id: 'params.orderId' }, { credentialRef: 'erp-cred' })
    // 6. HTTP_REQUEST
    .httpRequest('n_http', 'POST', 'https://api.example.com/hook', {
      queryParams: { v: '1' },
      headers: { 'X-Env': 'prod' },
      bodyType: 'json',
      body: '{}',
      timeoutMs: 5000,
      credentialRef: 'http-cred',
      retryAllowNonIdempotent: true,
    })
    // 7. MCP_CALL
    .mcpCall('n_mcp', 'https://mcp.example.com/v1', 'stock.check', { id: 'params.orderId' }, {
      headers: { 'X-Trace': '1' },
      timeoutMs: 8000,
      credentialRef: 'mcp-cred',
    })
    // 8. DOCUMENT_EXTRACT
    .documentExtract('n_doc', 'params.file', 'json', [{ name: 'total', type: 'number' }], { maxChars: 50000 })
    // 9. PARAMETER_EXTRACT
    .parameterExtract('n_param', [{ name: 'sku', type: 'string' }], {
      extractMode: 'llm',
      inputExpression: 'input',
      modelInstanceId: 'qwen-plus',
    })
    // 10. INTENT_CLASSIFIER
    .intentClassifier('n_cls', [{ id: 'refund', label: '退款', keywords: ['退'] }], {
      strategy: 'HYBRID',
      inputExpression: 'input',
      defaultRoute: 'else',
      confidenceThreshold: 0.6,
    })
    // 11. IF_ELSE
    .ifElse(
      'n_if',
      [{ id: 'big', logic: 'AND', conditions: [{ left: 'params.amount', operator: 'gt', right: 100 }] }],
      'else',
    )
    // 12. VARIABLE_ASSIGN
    .variableAssign('n_var', undefined, [{ target: 'conversation.turnCount', operator: 'increment', value: 1 }])
    // 13. VARIABLE_AGGREGATOR
    .variableAggregator('n_agg', [{ name: 'a', source: 'lastOutput' }], { aggregateMode: 'first_non_empty' })
    // 14. TEMPLATE
    .template('n_tpl', 'Order {{ params.orderId }}', { outputAlias: 'tpl_out' })
    // 15. CODE
    .code('n_code', 'def main(inputs):\n    return {"ok": True}', 'python', {
      inputs: { x: 'params.orderId' },
      outputs: { ok: 'boolean' },
      timeoutMs: 3000,
    })
    // 16. LIST_OPERATOR
    .listOperator('n_list', 'var.items', [{ type: 'limit', count: 5 }])
    // 17. LOOP
    .loopForeach('n_loop', 'var.items', 'n_tpl', 'n_tpl', ['n_tpl'], { parallelism: 2, errorMode: 'KEEP' })
    // 18. PARALLEL
    .parallel('n_par', { maxConcurrency: 3, failureMode: 'CONTINUE' })
    // 19. SUB_WORKFLOW
    .subWorkflow('n_sub', 'wf-child', { orderId: 'params.orderId' }, { versionId: 42 })
    // 20. HUMAN_APPROVAL
    .humanApproval('n_app', '主管审批', '请审批', {
      approverMode: 'ASSIGNED',
      approverUsers: [{ username: 'alice' }],
      approverRoles: ['MANAGER'],
      allowRunnerApprove: true,
      timeoutSeconds: 1800,
      onTimeout: 'route_timeout',
      notifyWebhookFormat: 'feishu',
      notifyWebhookUrl: 'https://open.feishu.cn/hook/1',
    })
    // 21. INTERACTION
    .interaction('n_int', 'USER_CHOICE', '选择方案', {
      message: '请选择处理方式',
      options: [{ value: 'fast', label: '加急', route: 'fast_track' }],
      renderSchema: { layout: 'compact' },
    })
    // 22. PAGE_ACTION
    .pageAction('n_page', 'orders.refresh', {
      pageKey: 'orders.detail',
      projectCode: 'erp',
      routePattern: '/orders/:id',
      title: '刷新订单',
      confirm: true,
      args: { id: 'params.orderId' },
    })
    // 23. ANSWER
    .answer('n_answer', '完成', { directAnswer: true })
    .edge('n_input', 'n_answer')
    .entry('n_input')
    .exits('n_answer')
    .toJSON();

  assert.deepEqual(spec.inputSchema, {
    type: 'object',
    properties: {
      orderId: { type: 'string', description: '订单号' },
      amount: { type: 'number', description: '金额' },
    },
    required: ['orderId'],
  });
  assert.deepEqual(spec.conversationVariables, [
    { name: 'turnCount', type: 'integer', defaultValue: 0, description: '对话轮次' },
  ]);
  assert.equal(spec.nodes.length, 23);
  const distinctTypes = new Set(spec.nodes.map((n) => n.type));
  assert.equal(distinctTypes.size, 23);

  const byId = Object.fromEntries(spec.nodes.map((n) => [n.id, n]));
  assert.deepEqual(byId.n_kb.config.knowledgeBaseCodes, ['kb_orders', 'kb_policy']);
  assert.equal(byId.n_kb.config.evidencePolicy, 'REQUIRED');
  assert.equal(byId.n_kb.config.metadataFilterLogic, 'OR');
  assert.deepEqual(byId.n_kbw.config, {
    knowledgeBaseCode: 'kb_audit', titleExpression: 'Audit', contentExpression: 'lastOutput',
  });
  assert.deepEqual(byId.n_tool.config.inputMapping, { id: 'params.orderId' });
  assert.equal(byId.n_tool.ref.name, 'orders.getOrder');
  assert.equal(byId.n_tool.ref.qualifiedName, 'orders.getOrder');
  assert.equal('qualifiedName' in byId.n_tool.config, false);
  assert.equal('arguments' in byId.n_tool.config, false);
  assert.equal(byId.n_code.config.language, 'python');
  assert.deepEqual(byId.n_code.config.inputs, { x: 'params.orderId' });
  assert.equal(byId.n_if.config.conditionGroups[0].id, 'big');
  assert.equal(byId.n_if.config.defaultRoute, 'else');
  assert.equal(byId.n_sub.config.versionId, 42);
  assert.equal(byId.n_doc.config.maxChars, 50000);
  assert.equal(byId.n_app.config.approverMode, 'ASSIGNED');
  assert.deepEqual(byId.n_app.config.approverRoles, ['MANAGER']);
  assert.equal(byId.n_app.config.onTimeout, 'route_timeout');
  assert.equal(byId.n_answer.config.directAnswer, true);

  const loop = ReachGraph.workflow('while-ts')
    .code('body', 'function main(inputs){return {};}').loopWhile('w_loop', 'body', 'body', ['body'], {
      breakConditions: [{ left: 'var.done', operator: 'equals', right: true }],
      loopVariables: [{ name: 'done', value: false }],
    }).toJSON();
  assert.equal(loop.nodes.find((n) => n.id === 'w_loop').config.mode, 'WHILE');
  assert.deepEqual(loop.exitNodeIds, ['w_loop']);
});

test('builders reject ambiguous positional inputs and retired CODE languages', () => {
  const g = ReachGraph.workflow('invalid');
  assert.throws(() => g.retrieve('r', 'kb', 'q', 3), /options/);
  assert.throws(() => g.retrieve('r', []), /knowledgeBaseCodes/);
  for (const field of ['knowledgeBaseCode', 'minScore']) {
    assert.throws(() => g.retrieve('r', ['kb'], 'q', { [field]: 'old' }), /options/);
    assert.throws(() => ReachGraph.workflow('bad').retrieve('r', ['kb']).config(field, 'old'), /similarityThreshold/);
  }
  assert.throws(() => g.httpRequest('h', 'GET', 'https://example.invalid', { Authorization: 'x' }), /headers/);
  assert.throws(() => g.httpRequest('h', 'POST', 'https://example.invalid', { name: 'x' }, {}), /headers/);
  assert.throws(() => g.ifElse('i', [{ left: 'params.x', operator: 'eq', right: 1 }]), /conditionGroups/);
  assert.throws(() => g.code('c', 'x', 'javascript', ['a']), /inputs/);
  assert.throws(() => g.humanApproval('a', 't', 'p', ['finance']), /approverUsers/);
  assert.throws(() => g.humanApproval('a', 't', 'p', { assignees: [] }), /approverUsers/);
  assert.throws(() => g.answer('a', 'x', false, true), /options/);
  for (const lang of ['python3', 'py', 'js']) assert.throws(() => g.code('c', 'x', lang), /language/);
  assert.throws(() => g.documentExtract('d', ''), /sourceExpression/);
  const graph = () => ReachGraph.workflow('options');
  for (const [field, value] of [['mode', 'draft'], ['tags', []]]) {
    assert.throws(() => graph().knowledgeWrite('w', 'kb', 'title', 'input', { [field]: value }), /config/);
    assert.throws(() => graph().knowledgeWrite('w', 'kb').config(field, value), /config/);
  }
  for (const field of ['approvers', 'approverRoleCodes']) {
    assert.throws(() => graph().humanApproval('h', 't', 'p', { approverUsers: ['alice'], [field]: [] }), /config/);
    assert.throws(() => graph().humanApproval('h', 't', 'p', { approverRoles: ['OWNER'] }).config(field, []), /config/);
  }
  assert.equal(graph().parameterExtract('p', [], { modelInstanceId: 'm' }).toJSON().nodes[0].config.extractMode, 'expression');
  assert.throws(() => graph().node('p', 'PARAMETER_EXTRACT', { instruction: 'extract' }), /extractMode/);
  assert.throws(() => graph().parameterExtract('p', [], { extractMode: 'other' }), /extractMode/);
  for (const field of ['parameters', 'mode', 'input']) {
    assert.throws(() => graph().parameterExtract('p', [], { [field]: 'old' }), /config/);
    assert.throws(() => graph().parameterExtract('p', []).config(field, 'old'), /config/);
  }
  assert.throws(() => graph().intentClassifier('i', [], { categories: [] }), /categories/);
  const classifier = graph().intentClassifier('i', [], { inputExpression: 'params.question' });
  assert.equal(classifier.toJSON().nodes[0].config.inputExpression, 'params.question');
  assert.throws(() => classifier.config('input', 'old'), /config\.input\b/);
  assert.throws(() => graph().intentClassifier('i', [], { input: null }), /config\.input\b/);
  assert.throws(() => graph().node('i', 'INTENT_CLASSIFIER', { input: 'old' }), /config\.input\b/);
  assert.throws(() => graph().template('t', 'ok', { content: 'old' }), /content/);
  assert.throws(() => graph().ifElse('i', [], 'else', { cases: [] }), /cases/);
  assert.throws(() => graph().variableAggregator('v', []).config('mode', 'text'), /mode/);
  assert.throws(() => graph().code('c', 'x').config('language', 'py'), /language/);
  assert.throws(() => graph().documentExtract('d', 'input').config('source', 'other'), /source/);
  assert.throws(() => graph().retrieve('r', ['faq']).config('knowledgeBaseCodes', 'faq'), /knowledgeBaseCodes/);
  assert.throws(() => graph().retrieve('r', ['faq'], 'q', { similarityThreshold: NaN }), /similarityThreshold/);
});

test('checkpoint and feedback lists require items even when empty', async () => {
  let data = { items: [] };
  const client = new ReachWorkflowClient({
    registryUrl: 'https://control.example.com', projectCode: 'erp', appKey: 'example', appSecret: 'fixture',
    fetch: async () => Response.json({ code: 200, data }),
  });
  assert.deepEqual(await client.listCheckpoints('exec_1'), []);
  assert.deepEqual(await client.listFeedback('exec_1'), []);
  for (data of [[], {}, { items: [null] }]) {
    await assert.rejects(client.listCheckpoints('exec_1'), /workflow items/);
    await assert.rejects(client.listFeedback('exec_1'), /workflow items/);
  }
});

test('interaction default and PAGE_ACTION mapping stay independent of literal args', () => {
  assert.throws(() => ReachGraph.workflow('page').pageAction('page', 'fill', { confirmRequired: true }), /confirm/);
  assert.throws(() => ReachGraph.workflow('mcp').mcpCall('id', 'https://example.invalid', 'x', {}, { arguments: {} }), /inputMapping/);
  assert.throws(() => ReachGraph.workflow('tool').tool('q', 'query', {}, { arguments: {} }), /inputMapping/);
  const { nodes } = ReachGraph.workflow('page').interaction('input')
    .pageAction('page', 'fill', { routePattern: '/new', inputMapping: { id: 'params.id' }, confirm: true })
    .toJSON();
  assert.equal(nodes[0].config.interactionType, 'COLLECT_INPUT');
  assert.deepEqual(nodes[1].config, {
    actionKey: 'fill', routePattern: '/new', inputMapping: { id: 'params.id' }, confirm: true,
  });
});
