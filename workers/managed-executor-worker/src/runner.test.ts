import assert from 'node:assert/strict';
import test from 'node:test';
import type { ApprovalBroker, ManagedApprovalDecision } from './approval.js';
import { RuntimeApprovalBroker } from './approval.js';
import type { ExecutionClock } from './execution-budget.js';
import type { ManagedExecutionEventV1 } from './managed-events.js';
import type { JsonRpcId, JsonRpcNotification, JsonRpcRequest } from './protocol.js';
import {
  ManagedExecutorRunner,
  type AppServerPort,
  type ManagedEventSink,
  type ManagedExecutorRunOptions,
} from './runner.js';

test('runs one ephemeral workspace-write Codex turn through the documented lifecycle', async () => {
  const port = new FakeAppServerPort();
  const events: ManagedExecutionEventV1[] = [];
  const runner = new ManagedExecutorRunner(port, sink(events));

  const result = await runner.run({
    executionId: 'mex-runner',
    workspaceRoot: absoluteWorkspace(),
    objective: 'Inspect the repository and produce a tested patch.',
    sandboxProfile: 'WORKSPACE_PATCH',
    maxWallTimeMs: 5_000,
  });

  assert.deepEqual(result, { threadId: 'thr-1', turnId: 'turn-1', status: 'completed' });
  assert.deepEqual(port.notifications, [{ method: 'initialized', params: undefined }]);
  const threadStart = port.requests.find((request) => request.method === 'thread/start');
  assert.equal((threadStart?.params as Record<string, unknown>).ephemeral, true);
  assert.equal((threadStart?.params as Record<string, unknown>).sandbox, 'workspace-write');
  const turnStart = port.requests.find((request) => request.method === 'turn/start');
  const sandboxPolicy = ((turnStart?.params as Record<string, unknown>).sandboxPolicy) as Record<string, unknown>;
  assert.equal(sandboxPolicy.type, 'workspaceWrite');
  assert.equal(sandboxPolicy.networkAccess, false);
  assert.ok(events.some((event) => event.type === 'TURN_STARTED'));
  assert.ok(events.some((event) => event.type === 'TURN_COMPLETED' && event.phase === 'SUCCEEDED'));
});

test('fails closed on app-server approval requests by default', async () => {
  const port = new FakeAppServerPort({ requestApproval: true });
  const events: ManagedExecutionEventV1[] = [];
  const runner = new ManagedExecutorRunner(port, sink(events));

  await runner.run({
    executionId: 'mex-approval',
    workspaceRoot: absoluteWorkspace(),
    objective: 'Run a command that requires approval.',
    sandboxProfile: 'ANALYZE_READONLY',
    maxWallTimeMs: 5_000,
  });

  assert.deepEqual(port.responses, [{ id: 'approval-1', result: { decision: 'cancel' } }]);
  assert.ok(events.some((event) => event.type === 'APPROVAL_REQUESTED'));
  assert.ok(events.some((event) => event.type === 'APPROVAL_RESOLVED'
    && event.data.decision === 'cancel'));
});

test('passes only one-shot approval decisions from an explicit broker', async () => {
  const port = new FakeAppServerPort({ requestApproval: true });
  const broker: ApprovalBroker = {
    async decide(_request, _signal): Promise<ManagedApprovalDecision> {
      return 'accept';
    },
  };
  const runner = new ManagedExecutorRunner(port, sink([]), broker);
  await runner.run({
    executionId: 'mex-approval-explicit',
    workspaceRoot: absoluteWorkspace(),
    objective: 'Apply a safe workspace-only patch.',
    sandboxProfile: 'WORKSPACE_PATCH',
    maxWallTimeMs: 5_000,
  });
  assert.deepEqual(port.responses, [{ id: 'approval-1', result: { decision: 'accept' } }]);
});

test('cancels an approval when a broker ignores its abort signal', async () => {
  const port = new FakeAppServerPort({ requestApproval: true });
  const broker: ApprovalBroker = {
    decide(): Promise<ManagedApprovalDecision> {
      return new Promise(() => undefined);
    },
  };
  const runner = new ManagedExecutorRunner(port, sink([]), broker);
  const started = Date.now();
  await runner.run({
    executionId: 'mex-approval-timeout',
    workspaceRoot: absoluteWorkspace(),
    objective: 'Request an approval that will time out.',
    sandboxProfile: 'WORKSPACE_PATCH',
    maxWallTimeMs: 5_000,
    approvalTimeoutMs: 1_000,
  });
  assert.ok(Date.now() - started < 3_000);
  assert.deepEqual(port.responses, [{ id: 'approval-1', result: { decision: 'cancel' } }]);
});

function sink(events: ManagedExecutionEventV1[]): ManagedEventSink {
  return {
    async emit(event) {
      events.push(event);
    },
  };
}

interface FakePortOptions {
  requestApproval?: boolean;
  manual?: boolean;
}

class FakeAppServerPort implements AppServerPort {
  readonly requests: Array<{ method: string; params: unknown }> = [];
  readonly notifications: Array<{ method: string; params: unknown }> = [];
  readonly responses: Array<{ id: JsonRpcId; result: unknown }> = [];
  private readonly notificationListeners = new Set<(notification: JsonRpcNotification) => void>();
  private readonly requestListeners = new Set<(request: JsonRpcRequest) => void>();
  private readonly protocolErrorListeners = new Set<(error: Error) => void>();
  private readonly closeListeners = new Set<(error: Error) => void>();

  constructor(private readonly options: FakePortOptions = {}) {
  }

  async request<T>(method: string, params?: unknown): Promise<T> {
    this.requests.push({ method, params });
    if (method === 'initialize') return {} as T;
    if (method === 'thread/start') return { thread: { id: 'thr-1' } } as T;
    if (method === 'turn/start') {
      queueMicrotask(() => {
        this.emitNotification({
          method: 'turn/started',
          params: { threadId: 'thr-1', turn: { id: 'turn-1' } },
        });
        if (this.options.manual) return;
        if (this.options.requestApproval) {
          this.emitRequest({
            id: 'approval-1',
            method: 'item/commandExecution/requestApproval',
            params: {
              threadId: 'thr-1',
              turnId: 'turn-1',
              itemId: 'command-1',
              command: ['git', 'status'],
            },
          });
        } else {
          this.complete();
        }
      });
      return { turn: { id: 'turn-1', status: 'inProgress' } } as T;
    }
    if (method === 'turn/interrupt') return {} as T;
    throw new Error(`Unexpected request: ${method}`);
  }

  notify(method: string, params?: unknown): void {
    this.notifications.push({ method, params });
  }

  respond(id: JsonRpcId, result: unknown): void {
    this.responses.push({ id, result });
    if (!this.options.manual && id === 'approval-1') queueMicrotask(() => this.complete());
  }

  onNotification(listener: (notification: JsonRpcNotification) => void): () => void {
    this.notificationListeners.add(listener);
    return () => this.notificationListeners.delete(listener);
  }

  onServerRequest(listener: (request: JsonRpcRequest) => void): () => void {
    this.requestListeners.add(listener);
    return () => this.requestListeners.delete(listener);
  }

  onProtocolError(listener: (error: Error) => void): () => void {
    this.protocolErrorListeners.add(listener);
    return () => this.protocolErrorListeners.delete(listener);
  }

  onClose(listener: (error: Error) => void): () => void {
    this.closeListeners.add(listener);
    return () => this.closeListeners.delete(listener);
  }

  emitNotification(notification: JsonRpcNotification): void {
    for (const listener of this.notificationListeners) listener(notification);
  }

  emitRequest(request: JsonRpcRequest): void {
    for (const listener of this.requestListeners) listener(request);
  }

  complete(): void {
    this.emitNotification({
      method: 'turn/completed',
      params: { threadId: 'thr-1', turn: { id: 'turn-1', status: 'completed' } },
    });
  }
}

function absoluteWorkspace(): string {
  return process.platform === 'win32' ? 'C:\\sandbox\\workspace' : '/sandbox/workspace';
}

class ManualClock implements ExecutionClock {
  private elapsed = 0;
  private timers = new Map<() => void, number>();
  now() { return this.elapsed; }
  schedule(delay: number, action: () => void) {
    this.timers.set(action, this.elapsed + delay);
    return () => this.timers.delete(action);
  }
  advance(ms: number) {
    this.elapsed += ms;
    for (const [action, due] of this.timers) {
      if (due <= this.elapsed) {
        this.timers.delete(action);
        action();
      }
    }
  }
  get count() { return this.timers.size; }
}

const flush = () => new Promise<void>((done) => setImmediate(done));

async function manualTurn(options: Partial<ManagedExecutorRunOptions> = {}, remote?: ManagedEventSink, broker?: ApprovalBroker) {
  const clock = new ManualClock();
  const port = new FakeAppServerPort({ manual: true });
  const pending: Array<{ signal: AbortSignal; answer: (value: ManagedApprovalDecision) => void }> = [];
  const events: ManagedExecutionEventV1[] = [];
  const runner = new ManagedExecutorRunner(port, {
    async emit(event) {
      events.push(event);
      return remote?.emit(event);
    },
  }, broker ?? {
    decide: (_req, signal) => new Promise((answer) => pending.push({ signal, answer })),
  }, clock);
  const result = runner.run({
    executionId: 'mex-runner',
    workspaceRoot: absoluteWorkspace(),
    objective: 'Wait for a reviewer.',
    sandboxProfile: 'WORKSPACE_PATCH',
    maxWallTimeMs: 10_000,
    ...options,
  });
  const ask = async (id: string, kind = 'commandExecution') => {
    port.emitRequest({
      id, method: 'item/' + kind + '/requestApproval',
      params: { threadId: 'thr-1', turnId: 'turn-1', itemId: 'item-' + id },
    });
    await flush();
  };
  await flush();
  return { result, clock, pending, port, events, ask };
}

test('resumes the same turn with exactly its remaining machine time after each approval', async () => {
  const { clock, port, result, pending, ask } = await manualTurn();
  clock.advance(9_800);
  await ask('first');
  clock.advance(29 * 60_000);
  pending[0]!.answer('accept');
  await flush();
  clock.advance(100);
  await ask('second', 'fileChange');
  clock.advance(20 * 60_000);
  pending[1]!.answer('decline');
  await flush();
  assert.deepEqual(port.responses, [
    { id: 'first', result: { decision: 'accept' } },
    { id: 'second', result: { decision: 'decline' } },
  ]);
  assert.equal(port.requests.filter((request) => request.method === 'turn/start').length, 1);
  clock.advance(99);
  assert.equal(port.requests.some((request) => request.method === 'turn/interrupt'), false);
  clock.advance(1);
  await assert.rejects(result, /wall-time/);
  assert.deepEqual(port.requests.at(-1), {
    method: 'turn/interrupt', params: { threadId: 'thr-1', turnId: 'turn-1' },
  });
  assert.equal(clock.count, 0);
});

test('only pauses after the durable receipt and delivers accept after resolution acknowledgement', async () => {
  let open!: () => void;
  let close!: () => void;
  const { clock, result, pending, port, ask } = await manualTurn({}, {
    async emit(event) {
      if (event.type === 'APPROVAL_REQUESTED') await new Promise<void>((done) => { open = done; });
      if (event.type === 'APPROVAL_RESOLVED') await new Promise<void>((done) => { close = done; });
    },
  });
  await ask('request');
  clock.advance(5_000);
  assert.equal(pending.length, 0);
  open();
  await flush();
  clock.advance(900_000);
  pending[0]!.answer('accept');
  await flush();
  clock.advance(4_999);
  assert.equal(port.responses.length, 0);
  close();
  await flush();
  assert.deepEqual(port.responses, [{ id: 'request', result: { decision: 'accept' } }]);
  port.complete();
  assert.deepEqual(await result, { threadId: 'thr-1', turnId: 'turn-1', status: 'completed' });
  assert.equal(clock.count, 0);
});

test('cumulative wait budget shortens a later approval and cannot be renewed by extra requests', async () => {
  const { clock, port, result, pending, ask, events } = await manualTurn({
    approvalTimeoutMs: 2_000, approvalWaitBudgetMs: 2_500,
  });
  await ask('first');
  clock.advance(1_600);
  pending[0]!.answer('accept');
  await flush();
  await ask('second');
  clock.advance(899);
  assert.equal(pending[1]!.signal.aborted, false);
  clock.advance(1);
  await flush();
  assert.equal(pending[1]!.signal.aborted, true);
  pending[1]!.answer('accept');
  await ask('third');
  assert.equal(pending.length, 2);
  assert.equal(events.filter((event) => event.type === 'APPROVAL_REQUESTED').length, 2);
  assert.deepEqual(port.responses.slice(1), [
    { id: 'second', result: { decision: 'cancel' } },
    { id: 'third', result: { decision: 'cancel' } },
  ]);
  port.complete();
  await result;
});

test('an explicit zero wait budget keeps the wall deadline and discards answers after abort', async () => {
  const { clock, port, result, pending, ask } = await manualTurn({ approvalWaitBudgetMs: 0 });
  clock.advance(9_999);
  await ask('first');
  clock.advance(1);
  await assert.rejects(result, /wall-time/);
  pending[0]!.answer('accept');
  await flush();
  assert.equal(pending[0]!.signal.aborted, true);
  assert.equal(port.responses.length, 0);
  assert.equal(clock.count, 0);
});

test('unsolicited, overlapping, and replayed requests do not affect the actual pending approval', async () => {
  const { clock, port, result, pending, ask, events } = await manualTurn();
  await ask('third', 'permissions');
  await ask('fourth', 'unsupported');
  assert.equal(events.some((event) => event.type === 'APPROVAL_REQUESTED'), false);
  await ask('first');
  await ask('second');
  clock.advance(12_000);
  pending[0]!.answer('accept');
  await flush();
  await ask('first');
  assert.deepEqual(port.responses, [
    { id: 'third', result: { decision: 'cancel' } },
    { id: 'fourth', result: { decision: 'cancel' } },
    { id: 'second', result: { decision: 'cancel' } },
    { id: 'first', result: { decision: 'accept' } },
    { id: 'first', result: { decision: 'cancel' } },
  ]);
  assert.equal(events.filter((event) => event.type === 'APPROVAL_RESOLVED').length, 1);
  port.complete();
  await result;
});

test('cancellation while paused interrupts the turn and cannot be reversed by a late decision', async () => {
  const cancellation = new AbortController();
  const { clock, port, result, pending, ask } = await manualTurn({ signal: cancellation.signal });
  await ask('first');
  clock.advance(12_000);
  cancellation.abort(new Error('lease lost'));
  pending[0]!.answer('accept');
  await assert.rejects(result, /lease lost/);
  assert.equal(port.responses.length, 0);
  assert.equal(clock.count, 0);
});

test('honors shortened Runtime deadlines including a zero remainder', async () => {
  let remaining = 230;
  const { clock, port, pending, result, ask } = await manualTurn({}, {
    async emit(event) {
      if (event.type === 'APPROVAL_REQUESTED') return { approvalRemainingMs: remaining };
    },
  });
  await ask('first');
  clock.advance(230);
  await flush();
  remaining = 0;
  await ask('second');
  assert.equal(pending.length, 1);
  assert.deepEqual(port.responses, [
    { id: 'first', result: { decision: 'cancel' } },
    { id: 'second', result: { decision: 'cancel' } },
  ]);
  port.complete();
  await result;
});

test('performs one final Runtime read for a decision submitted between polls before expiry', async () => {
  let queries = 0;
  const broker = new RuntimeApprovalBroker({
    async commands() {
      if (++queries === 1) return new Promise(() => undefined);
      return { cursor: 1, commands: [{
        type: 'APPROVAL_DECISION', sequence: 1, data: { approvalRequestId: 'request', decision: 'accept' },
      }] };
    },
  });
  const { clock, port, result, ask } = await manualTurn({ approvalTimeoutMs: 1_000 }, undefined, broker);
  await ask('request');
  clock.advance(1_000);
  await flush();
  assert.equal(queries, 2);
  assert.deepEqual(port.responses, [{ id: 'request', result: { decision: 'accept' } }]);
  port.complete();
  await result;
});

test('never grants a decision if Runtime rejects the acknowledgement', async () => {
  const { result, port, pending, ask } = await manualTurn({}, {
    async emit(event) {
      if (event.type === 'APPROVAL_RESOLVED') throw new Error('lease revoked');
    },
  });
  await ask('request');
  pending[0]!.answer('accept');
  await assert.rejects(result, /lease revoked/);
  assert.equal(port.responses.length, 0);
});

test('a stalled receipt cannot prolong machine execution or deliver a stale approval', async () => {
  for (const stage of ['APPROVAL_REQUESTED', 'APPROVAL_RESOLVED']) {
    let release!: () => void;
    const { result, port, clock, pending, ask } = await manualTurn({}, {
      async emit(event) {
        if (event.type === stage) await new Promise<void>((done) => { release = done; });
      },
    });
    await ask('request');
    if (stage === 'APPROVAL_RESOLVED') {
      pending[0]!.answer('accept');
      await flush();
    }
    clock.advance(10_000);
    await assert.rejects(result, /wall-time/);
    release();
    await flush();
    assert.equal(port.responses.length, 0);
    assert.equal(clock.count, 0);
  }
});

test('duplicate active ids, replaced turns and premature completion abort the original wait', async () => {
  for (const reason of ['duplicate', 'replaced', 'completed']) {
    const { result, port, pending, ask } = await manualTurn();
    await ask('request');
    const rejection = assert.rejects(result, /approval|unexpected turn/i);
    if (reason === 'completed') port.complete();
    else if (reason === 'duplicate') await ask('request');
    else port.emitNotification({
      method: 'turn/started',
      params: { threadId: 'thr-1', turn: { id: 'different-turn' } },
    });
    await rejection;
    pending[0]!.answer('accept');
    await flush();
    assert.equal(pending[0]!.signal.aborted, true);
    assert.equal(port.responses.length, 0);
  }
});

test('a late request cannot reopen the turn while the completion receipt is pending', async () => {
  const { port, result, ask, pending, events } = await manualTurn();
  port.complete();
  await ask('late');
  assert.equal((await result).status, 'completed');
  assert.equal(pending.length, 0);
  assert.equal(events.some((event) => event.type === 'APPROVAL_REQUESTED'), false);
  assert.deepEqual(port.responses, [{ id: 'late', result: { decision: 'cancel' } }]);
});

test('a delayed turn-start receipt cannot open a queued approval after cancellation', async () => {
  const cancellation = new AbortController();
  let release!: () => void;
  const { result, events, pending, ask } = await manualTurn({ signal: cancellation.signal }, {
    async emit(event) {
      if (event.type === 'TURN_STARTED') await new Promise<void>((done) => { release = done; });
    },
  });
  await ask('request');
  cancellation.abort(new Error('cancelled'));
  await assert.rejects(result, /cancelled/);
  release();
  await flush();
  assert.equal(events.some((event) => event.type === 'APPROVAL_REQUESTED'), false);
  assert.equal(pending.length, 0);
});
