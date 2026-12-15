import assert from 'node:assert/strict';
import { chmodSync, mkdtempSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { describe, it } from 'node:test';
import { HeadlessHarness, type HeadlessHarnessRunOptions } from './headless-harness.js';
import type { ManagedEventSink } from './runner.js';

type ManagedEvent = Parameters<ManagedEventSink['emit']>[0];
type Provider = HeadlessHarnessRunOptions['provider'];

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const SKIP_POSIX_ONLY = process.platform === 'win32' ? 'Requires POSIX executable scripts' : false;

function mustAt<T>(items: readonly T[], index: number): T {
  const item = items[index];
  if (item === undefined) {
    assert.fail(`Expected element at index ${index}, got length ${items.length}`);
  }
  return item;
}

function mustBeString(value: unknown): string {
  if (typeof value !== 'string') {
    assert.fail(`Expected string, got ${typeof value}`);
  }
  return value;
}

function mustBeRecord(value: unknown): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) {
    assert.fail('Expected plain object');
  }
  return value as Record<string, unknown>;
}

function mustBeNumber(value: unknown): number {
  if (typeof value !== 'number' || !Number.isFinite(value)) {
    assert.fail(`Expected finite number, got ${typeof value}`);
  }
  return value;
}

function createSink(onEmit?: (event: ManagedEvent, index: number) => Promise<void> | void): {
  sink: ManagedEventSink;
  events: ManagedEvent[];
} {
  const events: ManagedEvent[] = [];
  const sink: ManagedEventSink = {
    async emit(event: ManagedEvent): Promise<void> {
      const index = events.length;
      events.push(event);
      if (onEmit) {
        await onEmit(event, index);
      }
    },
  };
  return { sink, events };
}

function makeOptions(
  workspaceRoot: string,
  binary: string,
  overrides: Partial<HeadlessHarnessRunOptions> = {},
): HeadlessHarnessRunOptions {
  const options: HeadlessHarnessRunOptions = {
    provider: overrides.provider ?? 'DEEPSEEK_HARNESS',
    binary: overrides.binary ?? binary,
    workspaceRoot: overrides.workspaceRoot ?? workspaceRoot,
    executionId: overrides.executionId ?? 'exec-headless-test',
    objective: overrides.objective ?? 'Inspect repository state and summarize',
    maxWallTimeMs: overrides.maxWallTimeMs ?? 5_000,
  };
  if (overrides.model !== undefined) {
    options.model = overrides.model;
  }
  if (overrides.signal !== undefined) {
    options.signal = overrides.signal;
  }
  return options;
}

async function withTempDir<T>(fn: (dir: string) => Promise<T>): Promise<T> {
  const rawDir = mkdtempSync(path.join(tmpdir(), 'reachai-headless-harness-'));
  const dir = realpathSync(rawDir);
  try {
    return await fn(dir);
  } finally {
    rmSync(dir, { recursive: true, force: true, maxRetries: 5, retryDelay: 50 });
  }
}

function assertEventEnvelope(
  events: readonly ManagedEvent[],
  expected: { executionId: string; provider: Provider },
): { threadId: string; turnId: string } {
  assert.ok(events.length > 0, 'Expected at least one emitted event');
  const seenEventIds = new Set<string>();
  let sharedThreadId: string | undefined;
  let sharedTurnId: string | undefined;

  for (let i = 0; i < events.length; i += 1) {
    const event = mustAt(events, i);
    assert.equal(event.schema, 'reachai.managed-execution.event.v1');
    assert.equal(event.executionId, expected.executionId);
    assert.equal(event.sequence, i + 1);
    assert.equal(event.persistence, 'DURABLE');

    const eventId = mustBeString(event.eventId);
    assert.match(eventId, UUID_RE);
    assert.ok(!seenEventIds.has(eventId), `Duplicate eventId: ${eventId}`);
    seenEventIds.add(eventId);

    const occurredAt = mustBeString(event.occurredAt);
    assert.ok(!Number.isNaN(Date.parse(occurredAt)), `Invalid occurredAt: ${occurredAt}`);

    const data = mustBeRecord(event.data);
    assert.equal(data['provider'], expected.provider);
    const threadId = mustBeString(data['threadId']);
    const turnId = mustBeString(data['turnId']);
    assert.match(threadId, UUID_RE);
    assert.match(turnId, UUID_RE);

    if (sharedThreadId === undefined) {
      sharedThreadId = threadId;
    } else {
      assert.equal(threadId, sharedThreadId);
    }

    if (sharedTurnId === undefined) {
      sharedTurnId = turnId;
    } else {
      assert.equal(turnId, sharedTurnId);
    }
  }

  return {
    threadId: mustBeString(sharedThreadId),
    turnId: mustBeString(sharedTurnId),
  };
}

function shQuote(value: string): string {
  return `'${value.replaceAll("'", "'\\''")}'`;
}

function createPosixFakeBinary(dir: string, name: string, scriptSource: string): string {
  const jsPath = path.join(dir, `${name}.mjs`);
  const binPath = path.join(dir, name);
  writeFileSync(jsPath, scriptSource, 'utf8');
  const launcher = `#!/bin/sh\nexec ${shQuote(process.execPath)} ${shQuote(jsPath)} "$@"\n`;
  writeFileSync(binPath, launcher, { encoding: 'utf8', mode: 0o755 });
  chmodSync(binPath, 0o755);
  return binPath;
}
describe('HeadlessHarness (cross-platform)', () => {
  it('rejects empty, relative, and NUL-containing binary paths without emitting events', async () => {
    await withTempDir(async (workspaceRoot) => {
      const invalidPaths = [
        '',
        'headless',
        './bin/headless',
        path.join('relative', 'headless'),
        path.join(workspaceRoot, 'bad\0binary'),
      ];

      for (const binary of invalidPaths) {
        const { sink, events } = createSink();
        const harness = new HeadlessHarness(sink);
        await assert.rejects(() => harness.run(makeOptions(workspaceRoot, binary)), {
          message: 'Headless binary must be an absolute path',
        });
        assert.equal(events.length, 0);
      }
    });
  });

  it('reports ENOENT spawn failure and emits terminal FAILED event for missing executables', async () => {
    await withTempDir(async (workspaceRoot) => {
      const missingBin = path.join(workspaceRoot, 'definitely-missing-headless-exe');
      const providers: readonly Provider[] = ['DEEPSEEK_HARNESS', 'ANTIGRAVITY'];

      for (const provider of providers) {
        const { sink, events } = createSink();
        const harness = new HeadlessHarness(sink);
        const executionId = `exec-missing-${provider.toLowerCase()}`;
        const expectedMessage = `${provider} headless spawn failed (ENOENT)`;

        await assert.rejects(
          () =>
            harness.run(
              makeOptions(workspaceRoot, missingBin, {
                provider,
                executionId,
              }),
            ),
          { message: expectedMessage },
        );

        assertEventEnvelope(events, { executionId, provider });
        assert.deepEqual(
          events.map((e) => [e.type, e.phase, e.visibility, e.message]),
          [
            ['THREAD_STARTED', 'RUNNING', 'OPERATOR', `${provider} headless thread started`],
            ['TURN_STARTED', 'RUNNING', 'OPERATOR', `${provider} headless turn started`],
            ['TURN_COMPLETED', 'FAILED', 'OPERATOR', expectedMessage],
          ],
        );
      }
    });
  });

  it('fails with non-zero exit and keeps stderr out of events when spawning a real executable with invalid flags', async () => {
    await withTempDir(async (workspaceRoot) => {
      const { sink, events } = createSink();
      const harness = new HeadlessHarness(sink);

      await assert.rejects(
        () =>
          harness.run(
            makeOptions(workspaceRoot, process.execPath, {
              provider: 'DEEPSEEK_HARNESS',
              executionId: 'exec-real-exit',
              objective: 'trigger rejected flag',
              maxWallTimeMs: 5_000,
            }),
          ),
        (err: unknown) => {
          assert.ok(err instanceof Error);
          assert.match(err.message, /^DEEPSEEK_HARNESS headless failed \(exit -?\d+\)$/);
          return true;
        },
      );

      assertEventEnvelope(events, {
        executionId: 'exec-real-exit',
        provider: 'DEEPSEEK_HARNESS',
      });
      assert.deepEqual(
        events.map((e) => [e.type, e.phase, e.visibility]),
        [
          ['THREAD_STARTED', 'RUNNING', 'OPERATOR'],
          ['TURN_STARTED', 'RUNNING', 'OPERATOR'],
          ['TURN_COMPLETED', 'FAILED', 'OPERATOR'],
        ],
      );
      const terminalMessage = mustBeString(mustAt(events, 2).message);
      assert.match(terminalMessage, /^DEEPSEEK_HARNESS headless failed \(exit -?\d+\)$/);
      assert.ok(!terminalMessage.includes('bad option'));
    });
  });

  it('cancels before spawning when AbortSignal is already aborted with default, custom, or non-AbortError reasons', async () => {
    await withTempDir(async (workspaceRoot) => {
      const missingBin = path.join(workspaceRoot, 'never-spawned-bin');

      // 1. Default controller.abort() reason
      {
        const controller = new AbortController();
        controller.abort();
        const { sink, events } = createSink();
        const harness = new HeadlessHarness(sink);

        await assert.rejects(
          () =>
            harness.run(
              makeOptions(workspaceRoot, missingBin, {
                executionId: 'exec-abort-default',
                signal: controller.signal,
              }),
            ),
          (err: unknown) => {
            assert.ok(err instanceof Error);
            assert.equal(err.name, 'AbortError');
            return true;
          },
        );

        assertEventEnvelope(events, {
          executionId: 'exec-abort-default',
          provider: 'DEEPSEEK_HARNESS',
        });
        assert.deepEqual(
          events.map((e) => [e.type, e.phase, e.visibility, e.message]),
          [
            ['THREAD_STARTED', 'RUNNING', 'OPERATOR', 'DEEPSEEK_HARNESS headless thread started'],
            ['TURN_STARTED', 'RUNNING', 'OPERATOR', 'DEEPSEEK_HARNESS headless turn started'],
            ['TURN_COMPLETED', 'CANCELLED', 'OPERATOR', 'Headless execution cancelled'],
          ],
        );
      }

      // 2. Custom AbortError reason is preserved on rejection
      {
        const controller = new AbortController();
        const customAbort = Object.assign(new Error('Operator cancelled run'), {
          name: 'AbortError',
        });
        controller.abort(customAbort);
        const { sink, events } = createSink();
        const harness = new HeadlessHarness(sink);

        await assert.rejects(
          () =>
            harness.run(
              makeOptions(workspaceRoot, missingBin, {
                provider: 'ANTIGRAVITY',
                executionId: 'exec-abort-custom',
                signal: controller.signal,
              }),
            ),
          (err: unknown) => {
            assert.equal(err, customAbort);
            return true;
          },
        );

        assertEventEnvelope(events, {
          executionId: 'exec-abort-custom',
          provider: 'ANTIGRAVITY',
        });
        assert.equal(mustAt(events, 2).phase, 'CANCELLED');
        assert.equal(mustAt(events, 2).message, 'Headless execution cancelled');
      }

      // 3. Non-AbortError abort reasons are normalized and not leaked
      {
        const nonAbortReasons: readonly unknown[] = [
          'secret sk-1234567890abcdef1234',
          new Error('plain error Bearer superSecretToken12345'),
        ];

        for (const reason of nonAbortReasons) {
          const controller = new AbortController();
          controller.abort(reason);
          const { sink, events } = createSink();
          const harness = new HeadlessHarness(sink);

          await assert.rejects(
            () =>
              harness.run(
                makeOptions(workspaceRoot, missingBin, {
                  executionId: 'exec-abort-normalized',
                  signal: controller.signal,
                }),
              ),
            (err: unknown) => {
              assert.ok(err instanceof Error);
              assert.equal(err.name, 'AbortError');
              assert.equal(err.message, 'Headless execution cancelled');
              return true;
            },
          );

          assert.equal(mustAt(events, 2).phase, 'CANCELLED');
          assert.equal(mustAt(events, 2).message, 'Headless execution cancelled');
        }
      }
    });
  });
});

describe('HeadlessHarness (POSIX subprocess execution)', { skip: SKIP_POSIX_ONLY }, () => {
  it('runs DEEPSEEK_HARNESS with headless args, stdin objective, workspace cwd, stderr isolation, and sanitized output', async () => {
    await withTempDir(async (workspaceRoot) => {
      const captureFile = path.join(workspaceRoot, 'capture.json');
      const workspaceFile = path.join(workspaceRoot, 'src', 'index.ts');
      const bin = createPosixFakeBinary(
        workspaceRoot,
        'fake-dsh',
        [
          "import { writeFileSync } from 'node:fs';",
          'const chunks = [];',
          'for await (const chunk of process.stdin) {',
          '  chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk));',
          '}',
          "const stdin = Buffer.concat(chunks).toString('utf8');",
          `writeFileSync(${JSON.stringify(captureFile)}, JSON.stringify({ argv: process.argv.slice(2), cwd: process.cwd(), stdin }), 'utf8');`,
          "process.stderr.write('debug stderr sk-stderrsecret12345678\\n');",
          `process.stdout.write(${JSON.stringify(`  Analysis complete in ${workspaceFile} with Bearer secretToken123456  \n`)});`,
        ].join('\n'),
      );

      const objective = 'Line 1: café summary\n--not-a-cli-flag';
      const { sink, events } = createSink();
      const harness = new HeadlessHarness(sink);
      const result = await harness.run(
        makeOptions(workspaceRoot, bin, {
          provider: 'DEEPSEEK_HARNESS',
          executionId: 'exec-dsh-ok',
          objective,
          model: 'ignored-model',
        }),
      );

      assert.equal(result.status, 'completed');
      const ids = assertEventEnvelope(events, {
        executionId: 'exec-dsh-ok',
        provider: 'DEEPSEEK_HARNESS',
      });
      assert.equal(result.threadId, ids.threadId);
      assert.equal(result.turnId, ids.turnId);

      assert.deepEqual(
        events.map((e) => [e.type, e.phase, e.visibility, e.message]),
        [
          ['THREAD_STARTED', 'RUNNING', 'OPERATOR', 'DEEPSEEK_HARNESS headless thread started'],
          ['TURN_STARTED', 'RUNNING', 'OPERATOR', 'DEEPSEEK_HARNESS headless turn started'],
          [
            'FINAL_MESSAGE',
            'RUNNING',
            'PUBLIC',
            'Analysis complete in $WORKSPACE/src/index.ts with Bearer <redacted>',
          ],
          ['TURN_COMPLETED', 'SUCCEEDED', 'OPERATOR', 'DEEPSEEK_HARNESS headless turn completed'],
        ],
      );

      const captured = mustBeRecord(JSON.parse(readFileSync(captureFile, 'utf8')));
      assert.deepEqual(captured['argv'], ['--profile', 'headless']);
      assert.equal(captured['cwd'], workspaceRoot);
      assert.equal(captured['stdin'], objective);
    });
  });

  it('runs ANTIGRAVITY with JSON parsing, trimmed model arg, ignored stdin, and optional model omission', async () => {
    await withTempDir(async (workspaceRoot) => {
      const captureFile = path.join(workspaceRoot, 'agy-capture.json');
      const bin = createPosixFakeBinary(
        workspaceRoot,
        'fake-agy',
        [
          "import { writeFileSync } from 'node:fs';",
          'const chunks = [];',
          'for await (const chunk of process.stdin) {',
          '  chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk));',
          '}',
          "const stdin = Buffer.concat(chunks).toString('utf8');",
          `writeFileSync(${JSON.stringify(captureFile)}, JSON.stringify({ argv: process.argv.slice(2), cwd: process.cwd(), stdin }), 'utf8');`,
          `process.stdout.write(${JSON.stringify(
            `  \n${JSON.stringify({
              status: 'SUCCESS',
              response:
                '  Done with Bearer tok_secret12345678 and /etc/ssl/cert.pem and sk-abcdef1234567890  ',
            })}\n  `,
          )});`,
        ].join('\n'),
      );

      const { sink, events } = createSink();
      const harness = new HeadlessHarness(sink);
      const result = await harness.run(
        makeOptions(workspaceRoot, bin, {
          provider: 'ANTIGRAVITY',
          executionId: 'exec-agy-model',
          model: '  gemini-2.5-pro  ',
          objective: '--leading-dash-objective',
        }),
      );

      assert.equal(result.status, 'completed');
      const ids = assertEventEnvelope(events, {
        executionId: 'exec-agy-model',
        provider: 'ANTIGRAVITY',
      });
      assert.equal(result.threadId, ids.threadId);
      assert.equal(result.turnId, ids.turnId);

      assert.deepEqual(
        events.map((e) => [e.type, e.phase, e.visibility, e.message]),
        [
          ['THREAD_STARTED', 'RUNNING', 'OPERATOR', 'ANTIGRAVITY headless thread started'],
          ['TURN_STARTED', 'RUNNING', 'OPERATOR', 'ANTIGRAVITY headless turn started'],
          [
            'FINAL_MESSAGE',
            'RUNNING',
            'PUBLIC',
            'Done with Bearer <redacted> and <external-path> and <redacted-openai-key>',
          ],
          ['TURN_COMPLETED', 'SUCCEEDED', 'OPERATOR', 'ANTIGRAVITY headless turn completed'],
        ],
      );

      const capturedWithModel = mustBeRecord(JSON.parse(readFileSync(captureFile, 'utf8')));
      assert.deepEqual(capturedWithModel['argv'], [
        '--mode',
        'plan',
        '--output-format',
        'json',
        '--model',
        'gemini-2.5-pro',
        '--print=--leading-dash-objective',
      ]);
      assert.equal(capturedWithModel['cwd'], workspaceRoot);
      assert.equal(capturedWithModel['stdin'], '');

      // Whitespace-only model omits --model flag
      const { sink: sink2 } = createSink();
      const harness2 = new HeadlessHarness(sink2);
      await harness2.run(
        makeOptions(workspaceRoot, bin, {
          provider: 'ANTIGRAVITY',
          executionId: 'exec-agy-blank-model',
          model: '   ',
          objective: 'plain objective',
        }),
      );
      const capturedWithoutModel = mustBeRecord(JSON.parse(readFileSync(captureFile, 'utf8')));
      assert.deepEqual(capturedWithoutModel['argv'], [
        '--mode',
        'plan',
        '--output-format',
        'json',
        '--print=plain objective',
      ]);
    });
  });
});
