'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const {
  ReachGraph,
  ReachAgent,
  ReachAiClient,
  LocalGraphRunner,
  ReachEvalRunner,
  ReachTracer,
} = require('../dist/index.js');

test('ReachGraph and ReachAgent emit P1 contract fields', () => {
  const graph = ReachGraph.workflow('p1-node-flow')
    .stateReducer('tags', 'append')
    .stateReducer('scoreSum', 'sum')
    .dynamicParallel('fan', 'params.scores', {
      itemAlias: 'item',
      indexAlias: 'idx',
      maxItems: 16,
      maxConcurrency: 4,
      joinNodeId: 'join',
    })
    .variableAssign('worker', undefined, [
      { target: 'var.scoreSum', operator: 'set', value: 'var.item' },
      { target: 'var.tags', operator: 'append', value: 'i{{ var.idx }}={{ var.item }}' },
    ])
    .subWorkflow('child', 'wf_child', {}, { versionId: 2, allowPause: true })
    .answer('join', 'done')
    .edge('fan', 'worker')
    .edge('worker', 'join')
    .cyclicEdge('join', 'worker', 'route:retry', 4)
    .edge('join', 'child')
    .exits('child');

  const spec = graph.toJSON();
  assert.deepEqual(spec.stateSchema, { reducers: { tags: 'append', scoreSum: 'sum' } });
  const fan = spec.nodes.find((n) => n.id === 'fan');
  assert.equal(fan.config.mode, 'DYNAMIC_MAP');
  assert.equal(fan.config.maxItems, 16);
  const child = spec.nodes.find((n) => n.id === 'child');
  assert.equal(child.config.allowPause, true);
  const loopEdge = spec.edges.find((e) => e.allowLoop === true);
  assert.equal(loopEdge.maxTraversals, 4);

  const specialist = ReachAgent.define('refund_specialist')
    .instructions('Handle refunds')
    .model('primary_llm')
    .build();
  const triage = ReachAgent.define('triage_agent')
    .instructions('Route tickets')
    .model('primary_llm')
    .handoff(specialist)
    .contextPromptTemplate('User={{ userId }}')
    .allowToolsForRole('support', 'order_query')
    .denyTools('wipe_db')
    .redactPii('PHONE', 'EMAIL')
    .outputBlockedKeywords('INTERNAL_SECRET')
    .beforeModelCapability('orders.guard.before')
    .afterModelCapability('orders.guard.after')
    .build();

  const json = triage.toJSON();
  assert.deepEqual(json.handoffAgents, ['refund_specialist']);
  assert.deepEqual(json.middleware.redactPii, ['PHONE', 'EMAIL']);
  assert.equal(json.middleware.beforeModelCapability, 'orders.guard.before');
});

test('VARIABLE_ASSIGN separates snapshot, ordered, and invalid inputs', async () => {
  const runner = new LocalGraphRunner();
  const increment = { target: 'var.n', operator: 'increment', value: 2 };
  const graph = ReachGraph.workflow('node-assignment')
    .variableAssign('seed', { 'var.n': 10 })
    .variableAssign('step', undefined, [increment])
    .answer('done', '{{ var.n }}|{{ var.previous }}')
    .edge('seed', 'step').edge('step', 'done').exits('done').toJSON();
  const step = graph.nodes[1];
  assert.deepEqual(step.config, { operations: [increment] });
  assert.equal((await runner.run(graph)).answer, '12|');

  step.config = { assignments: { 'var.n': 2, 'var.previous': 'var.n' }, operations: [] };
  assert.equal((await runner.run(graph)).answer, '2|10');

  step.config = { assignments: {}, operations: [
    increment,
    { target: 'conversation.profile.count', operator: 'set', value: 'var.n' },
    { target: 'var.previous', operator: 'set', value: 'conversation.profile.count' },
    { target: 'var.tags', operator: 'append', value: 'old' },
    { target: 'var.tags', operator: 'clear' },
    { target: 'var.tags', operator: 'append', value: 'new' },
  ] };
  const ordered = await runner.run(graph);
  assert.equal(ordered.answer, '12|12');
  assert.deepEqual(ordered.nodeOutputs.step.tags, ['new']);

  assert.throws(() => ReachGraph.workflow('bad').variableAssign('bad', { n: 2 }, [increment]), /assignments.*operations/);
  assert.throws(() => ReachGraph.workflow('bad').variableAssign('bad', { n: 2 })
    .config('operations', [increment]).toJSON(), /assignments.*operations/);
  for (const invalid of [
    { assignments: { 'var.n': 2 }, operations: [increment] },
    { assignments: { other: 2 }, operations: [increment] },
    { assignments: [], operations: [increment] },
    { operations: [increment, {}] },
    ...['overwrite', 'add', 'subtract'].map(operator => ({ operations: [{ ...increment, operator }] })),
    { operations: [{ target: 'n', operator: 'typo' }] },
    { assignments: { n: 1, 'var.n': 2 } }, {},
  ]) {
    step.config = invalid;
    const failure = await runner.run(graph);
    assert.equal(failure.success, false);
    assert.equal(failure.code, 'LOCAL_GRAPH_INVALID');
    assert.deepEqual(failure.visitedNodeIds, []);
  }
  step.config = { operations: [increment, { target: 'var.n', operator: 'divide', value: 0 }] };
  const failed = await runner.run(graph);
  assert.equal(failed.success, false);
  assert.match(failed.errorMessage, /Division by zero/);
});

test('LocalGraphRunner executes cyclic edges, dynamic map with reducers, breakpoints, and time-travel fork', async () => {
  const runner = new LocalGraphRunner();

  const cyclic = ReachGraph.workflow('node-cyclic')
    .variableAssign('inc', undefined, [{ target: 'var.count', operator: 'increment', value: 1 }])
    .ifElse(
      'check',
      [{ id: 'done', logic: 'AND', conditions: [{ left: 'var.count', operator: 'gte', right: 3 }] }],
      'retry',
    )
    .answer('finish', 'COUNT={{ var.count }}')
    .edge('inc', 'check')
    .onRoute('check', 'done', 'finish')
    .cyclicEdge('check', 'inc', 'route:retry', 5)
    .exits('finish');

  const ok = await runner.run(cyclic, {});
  assert.equal(ok.success, true, ok.errorMessage);
  assert.equal(ok.answer, 'COUNT=3');
  assert.deepEqual(ok.visitedNodeIds, ['inc', 'check', 'inc', 'check', 'inc', 'check', 'finish']);

  const dyn = ReachGraph.workflow('node-dyn-map')
    .stateReducer('tags', 'append')
    .stateReducer('scoreSum', 'sum')
    .dynamicParallel('fan', 'params.scores', { itemAlias: 'item', indexAlias: 'idx', joinNodeId: 'join' })
    .variableAssign('worker', undefined, [
      { target: 'var.scoreSum', operator: 'set', value: 'var.item' },
      { target: 'var.tags', operator: 'append', value: 'i{{ var.idx }}={{ var.item }}' },
    ])
    .answer('join', 'SUM={{ var.scoreSum }};TAGS={{ var.tags }}')
    .edge('fan', 'worker')
    .edge('worker', 'join')
    .exits('join');

  const dynRes = await runner.run(dyn, { scores: [10, 20, 5] });
  assert.equal(dynRes.success, true, dynRes.errorMessage);
  assert.ok(dynRes.answer.includes('SUM=35'));
  assert.ok(dynRes.answer.includes('i2=5'));

  const ttGraph = ReachGraph.workflow('node-tt')
    .variableAssign('s1', { 'var.tier': 'STANDARD' })
    .variableAssign('s2', { 'var.note': 'tier={{ var.tier }}' })
    .answer('done', 'FINAL={{ var.note }}')
    .edge('s1', 's2')
    .edge('s2', 'done')
    .exits('done');

  const paused = await runner.run(ttGraph, {}, { interruptBefore: ['s2'] });
  assert.equal(paused.waiting, true);
  assert.equal(paused.code, 'LOCAL_GRAPH_INTERRUPTED_BEFORE');
  assert.equal(paused.waitingNodeId, 's2');

  const resumed = await runner.resume(paused, 'continue', { 'var.tier': 'VIP' });
  assert.equal(resumed.success, true);
  assert.equal(resumed.answer, 'FINAL=tier=VIP');

  const forked = await runner.forkAndReplay(ttGraph, resumed.stepCheckpoints[0], { 'var.tier': 'ENTERPRISE' });
  assert.equal(forked.success, true);
  assert.equal(forked.answer, 'FINAL=tier=ENTERPRISE');
});

test('ReachAiClient checkpoints, prompts, fallback aliases, ReachEvalRunner, and ReachTracer', async () => {
  const seen = [];
  const mockFetch = async (url, init = {}) => {
    const path = new URL(url).pathname;
    const method = init.method || 'GET';
    const body = init.body ? JSON.parse(Buffer.from(init.body).toString('utf8')) : {};
    seen.push({ method, path, body });

    const jsonRes = (data) => ({
      ok: true,
      status: 200,
      async json() {
        return { code: 200, data };
      },
    });

    if (path.endsWith('/checkpoints')) return jsonRes({ items: [{ checkpointId: 'cp_1', stepIndex: 1, nodeId: 'n1' }] });
    if (path.endsWith('/checkpoints/cp_1')) return jsonRes({ checkpointId: 'cp_1', stepIndex: 1, variables: { x: 1 } });
    if (path.endsWith('/state')) {
      return jsonRes({
        checkpoint: { checkpointId: 'cp_2' },
        forkedExecution: { executionId: 'exec_fork', status: 'COMPLETED', success: true, answer: 'ok' },
      });
    }
    if (path.endsWith('/recover')) {
      return jsonRes({ executionId: 'exec_1', status: 'COMPLETED', success: true, answer: 'recovered' });
    }
    if (path.endsWith('/feedback') && method === 'POST') return jsonRes({ feedbackId: 'fb_1', key: body.key, score: body.score });
    if (path.endsWith('/feedback') && method === 'GET') return jsonRes({ items: [{ feedbackId: 'fb_1', key: 'ci_eval' }] });
    if (path.endsWith('/spans')) return jsonRes({ accepted: (body.spans || []).length });
    if (path.endsWith('/prompts/get')) {
      return jsonRes({
        promptKey: 'order_reply',
        version: 2,
        resolvedLabel: 'production',
        modelAlias: 'primary_llm',
        systemTemplate: 'Sys',
        userTemplate: 'Hi {{name}}',
        contentDigest: 'dig_1',
      });
    }
    if (path.endsWith('/prompts/render')) {
      if (body.variables?.mode === 'multi') {
        return jsonRes({
          promptKey: 'order_reply',
          version: 3,
          resolvedLabel: 'canary',
          contentDigest: 'dig_2',
          systemPrompt: 'Sys',
          userPrompt: 'Fallback',
          messages: [
            { role: 'system', content: 'Sys' },
            { role: 'user', content: 'Turn 1' },
            { role: 'assistant', content: 'Ack' },
            { role: 'user', content: 'Hi Multi' },
          ],
          resolvedVariables: { mode: 'multi' },
        });
      }
      return jsonRes({
        promptKey: 'order_reply',
        version: 2,
        resolvedLabel: 'production',
        modelAlias: 'primary_llm',
        systemPrompt: 'Sys',
        userPrompt: 'Hi Alice',
        messages: [{ role: 'system', content: 'Sys' }, { role: 'user', content: 'Hi Alice' }],
        contentDigest: 'dig_2',
      });
    }
    if (path.endsWith('/model/chat')) return jsonRes({ content: 'ok', model: 'backup' });
    if (path.endsWith('/model/embed')) return jsonRes({ model: 'e', provider: 'p', dimension: 2, embeddings: [[0.1, 0.2]] });
    if (path.endsWith('/model/rerank')) return jsonRes({ results: [{ index: 0, score: 0.9, document: 'd' }] });
    return jsonRes({ executionId: 'exec_1', status: 'WAITING_INPUT', waiting: true });
  };

  const client = new ReachAiClient({
    registryUrl: 'https://reach.example.com',
    projectCode: 'orders',
    appKey: 'ak_1',
    appSecret: 'sk_1',
    fetch: mockFetch,
  });

  const runRes = await client.runWorkflow('wf1', { k: 'v' }, { interruptBefore: ['n2'] });
  assert.equal(runRes.waiting, true);
  assert.deepEqual(seen[0].body.interruptBefore, ['n2']);

  const cps = await client.workflows.listCheckpoints('exec_1');
  assert.equal(cps.length, 1);
  assert.equal(cps[0].checkpointId, 'cp_1');
  assert.equal((await client.workflows.getCheckpoint('exec_1', 'cp_1')).checkpointId, 'cp_1');

  const patched = await client.workflows.updateState('exec_1', {
    checkpointId: 'cp_1',
    values: { x: 9 },
    forkAndRun: true,
  });
  assert.equal(patched.checkpoint.checkpointId, 'cp_2');
  assert.equal(patched.forkedExecution.executionId, 'exec_fork');
  assert.equal((await client.workflows.recover('exec_1', { checkpointId: 'cp_1' })).answer, 'recovered');

  const tpl = await client.getPrompt('order_reply', { label: 'production' });
  assert.equal(tpl.version, 2);
  assert.equal('versionNo' in tpl, false);
  assert.equal(tpl.resolvedLabel, 'production');
  assert.equal('label' in tpl, false);
  assert.equal(tpl.systemTemplate, 'Sys');
  assert.equal('systemPrompt' in tpl, false);
  assert.equal(tpl.userTemplate, 'Hi {{name}}');
  assert.equal('userPrompt' in tpl, false);
  assert.equal(tpl.contentDigest, 'dig_1');
  assert.equal('digest' in tpl, false);

  const rendered = await client.renderPrompt('order_reply', { name: 'Alice' }, { label: 'production' });
  assert.equal(rendered.version, 2);
  assert.equal(rendered.contentDigest, 'dig_2');
  const msgs = rendered.toChatMessages();
  assert.equal(msgs.length, 2);
  assert.equal(msgs[1].content, 'Hi Alice');

  const multiRendered = await client.renderPrompt('order_reply', { mode: 'multi' }, { label: 'canary' });
  const multiMsgs = multiRendered.toChatMessages();
  assert.equal(multiMsgs.length, 4);
  assert.equal(multiMsgs[2].role, 'assistant');
  assert.equal(multiMsgs[3].content, 'Hi Multi');
  assert.equal(multiRendered.resolvedLabel, 'canary');
  assert.equal('label' in multiRendered, false);

  await client.chat('primary_llm', msgs, { fallbackAliases: ['backup_llm'] });
  await client.embed('emb_1', ['hi'], ['emb_2']);
  await client.rerank('rr_1', 'q', ['d'], 1, ['rr_2']);
  assert.ok(seen.some((r) => r.path.endsWith('/model/chat') && r.body.fallbackAliases?.[0] === 'backup_llm'));

  const report = await ReachEvalRunner.evaluate(
    [{ id: 'c1', input: { q: 'hi' }, expectedOutput: 'hello world' }],
    () => ({ output: 'hello world', visitedNodes: ['n1', 'n2'], executionId: 'exec_1' }),
    [
      ReachEvalRunner.exactMatch(),
      ReachEvalRunner.visitedNodes('n1', 'n2'),
      ReachEvalRunner.didNotVisit('bad'),
      ReachEvalRunner.stepCountAtMost(4),
    ],
    { workflows: client.workflows },
  );
  report.assertPassRateAtLeast(1.0);
  const feedback = await client.workflows.listFeedback('exec_1');
  assert.equal(feedback.length, 1);
  assert.equal(feedback[0].feedbackId, 'fb_1');

  const tracer = new ReachTracer();
  const val = await tracer.trace('outer_op', () => tracer.trace('inner_op', async () => 42), { tenant: 't1' });
  assert.equal(val, 42);
  await assert.rejects(() =>
    tracer.trace('err_op', () => {
      throw new Error('node_boom');
    }),
  );
  const spans = tracer.snapshotSpans();
  assert.equal(spans.length, 3);
  assert.equal(spans[0].parentSpanId, spans[1].spanId);
  assert.equal(typeof spans[0].startTimeEpochMs, 'number');
  assert.equal(typeof spans[0].endTimeEpochMs, 'number');
  assert.equal(spans[2].attributes['exception.message'], 'node_boom');
  assert.equal(spans[2].error, 'node_boom');
  const flushed = await tracer.flushToExecution(client.workflows, 'exec_1');
  assert.equal(flushed, 3);
  assert.equal(tracer.snapshotSpans().length, 0);
});
