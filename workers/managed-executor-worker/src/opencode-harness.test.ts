import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { executeManagedJob } from './execute-job.js';
import { loadManagedExecutorJob, MANAGED_EXECUTOR_JOB_SCHEMA } from './job-config.js';
import type { ManagedExecutionEventV1 } from './managed-events.js';
import { buildManagedOpenCodeConfig, OpenCodeExecutorHarness, resolveOpenCodeInvocation } from './opencode-harness.js';

test('Windows invokes the locked OpenCode package entry via Node without a shell', {
  skip: process.platform !== 'win32',
}, async () => {
  const root = await mkdtemp(path.join(os.tmpdir(), 'reachai-opencode-path-'));
  try {
    const entry = path.join(root, 'node_modules', 'opencode-ai', 'bin', 'opencode');
    await mkdir(path.dirname(entry), { recursive: true });
    await writeFile(entry, '');
    const args = ['run', '--format', 'json'];
    const invocation = { command: process.execPath, args: [entry, ...args] };
    assert.deepEqual(resolveOpenCodeInvocation('opencode', args, { PATH: root }), invocation);
    assert.deepEqual(resolveOpenCodeInvocation(path.join(root, 'opencode.cmd'), args), invocation);
    const native = path.join(root, 'opencode.exe');
    await writeFile(native, '');
    assert.deepEqual(resolveOpenCodeInvocation('opencode', args, { PATH: root }), { command: native, args });
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});

test('OpenCode rejects empty, malformed, mixed-session or unfinished output even with exit code zero', async () => {
  const root = await mkdtemp(path.join(os.tmpdir(), 'reachai-opencode-events-'));
  try {
    const cli = path.join(root, 'cli.cjs');
    const message = JSON.stringify({ type: 'text', sessionID: 'one', part: { text: 'report' } });
    const finish = JSON.stringify({ type: 'step_finish', sessionID: 'one', part: { reason: 'stop' } });
    const cases: Array<[string[], RegExp]> = [
      [[], /NO_VALID_EVENTS/],
      [['plain text'], /PROTOCOL_MISMATCH/],
      [[message], /INCOMPLETE_RESULT/],
      [[JSON.stringify({ type: 'tool', sessionID: 'one' }), message, finish], /PROTOCOL_MISMATCH/],
      [[JSON.stringify({ type: 'text', sessionID: 'one', part: { type: 'reasoning', text: 'private' } }), finish], /PROTOCOL_MISMATCH/],
      [[JSON.stringify({ type: 'reasoning', sessionID: 'one', part: { type: 'text', text: 'private' } }), finish], /INCOMPLETE_RESULT/],
      [[finish], /INCOMPLETE_RESULT/],
      [[message, finish.replace('one', 'two')], /PROTOCOL_MISMATCH/],
      [[message, finish.replace('stop', 'tool-calls')], /INCOMPLETE_RESULT/],
      [[message, finish, message], /PROTOCOL_MISMATCH/],
      [[message, JSON.stringify({ type: 'error', sessionID: 'one' }), finish], /execution failed/],
    ];
    for (const [lines, reason] of cases) {
      await writeFile(cli, `console.log(${JSON.stringify(lines.join('\n'))})`);
      const events: ManagedExecutionEventV1[] = [];
      const harness = new OpenCodeExecutorHarness({ async emit(event) { events.push(event); } });
      await assert.rejects(harness.run({
        executionId: 'sample', workspaceRoot: root, objective: 'summarize', openCodeBinary: cli,
        sandboxProfile: 'ANALYZE_READONLY', maxWallTimeMs: 5000,
      }), reason);
      assert.equal(events.at(-1)?.phase, 'FAILED');
      assert.doesNotMatch(JSON.stringify(events), /private/);
    }
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});

test('buildManagedOpenCodeConfig enforces readonly vs patch permissions and routes to ReachAI Model Relay', () => {
  const readonlyCfg = buildManagedOpenCodeConfig({
    sandboxProfile: 'ANALYZE_READONLY',
    model: 'qwen-coder-plus',
    modelRelayBaseUrl: 'https://model-relay.internal/v1',
  });
  assert.equal(readonlyCfg.autoupdate, false);
  assert.equal(readonlyCfg.share, 'disabled');
  assert.deepEqual(readonlyCfg.permission, {
    edit: 'deny',
    write: 'deny',
    webfetch: 'deny',
    bash: 'allow',
  });
  assert.equal(readonlyCfg.model, 'reachai-relay/qwen-coder-plus');

  const patchCfg = buildManagedOpenCodeConfig({
    sandboxProfile: 'WORKSPACE_PATCH',
    model: 'deepseek-coder',
  });
  assert.deepEqual(patchCfg.permission, {
    edit: 'allow',
    write: 'allow',
    webfetch: 'deny',
    bash: 'allow',
  });
  assert.equal(patchCfg.model, 'deepseek-coder');
});

test('executes OpenCode harness job end-to-end, streams normalized NDJSON events, and collects 5-file git evidence', async () => {
  const root = await mkdtemp(path.join(os.tmpdir(), 'reachai-opencode-job-'));
  try {
    const workspace = path.join(root, 'workspace');
    const output = path.join(root, 'output');
    const objectiveFile = path.join(root, 'objective.txt');
    const fakeOpenCodeScript = path.join(root, 'fake-opencode.js');

    await mkdir(workspace, { recursive: true });
    execFileSync('git', ['init'], { cwd: workspace, stdio: 'ignore' });
    execFileSync('git', ['config', 'user.email', 'test@reachai.example'], { cwd: workspace, stdio: 'ignore' });
    execFileSync('git', ['config', 'user.name', 'ReachAI Test'], { cwd: workspace, stdio: 'ignore' });
    await writeFile(path.join(workspace, 'order.txt'), 'status=PENDING\n', 'utf8');
    execFileSync('git', ['add', 'order.txt'], { cwd: workspace, stdio: 'ignore' });
    execFileSync('git', ['commit', '-m', 'init'], { cwd: workspace, stdio: 'ignore' });

    await writeFile(objectiveFile, 'Update order status to VERIFIED.', 'utf8');
    await writeFile(
      fakeOpenCodeScript,
      [
        "const fs = require('node:fs');",
        "const path = require('node:path');",
        "const args = process.argv.slice(2);",
        "if (args[0] !== 'run' || args[1] !== '--format' || args[2] !== 'json') process.exit(2);",
        "if (!process.env.OPENCODE_CONFIG_CONTENT) process.exit(3);",
        "console.log(JSON.stringify({ type: 'tool_use', sessionID: 'oc-sess-42', part: { type: 'tool', tool: 'edit', state: { status: 'completed' } } }));",
        "fs.writeFileSync(path.join(process.cwd(), 'order.txt'), 'status=VERIFIED\\n', 'utf8');",
        "console.log(JSON.stringify({ type: 'text', sessionID: 'oc-sess-42', part: { type: 'text', text: 'Updated order.txt cleanly.' } }));",
        "console.log(JSON.stringify({ type: 'step_finish', sessionID: 'oc-sess-42', part: { reason: 'stop' } }));",
      ].join('\n'),
      'utf8',
    );

    const jobConfigPath = path.join(root, 'job.json');
    await writeFile(jobConfigPath, JSON.stringify({
      schema: MANAGED_EXECUTOR_JOB_SCHEMA,
      executionId: 'mex_opencode_1',
      workspaceRoot: workspace,
      objectiveFile,
      outputDirectory: output,
      executorProvider: 'OPENCODE',
      sandboxProfile: 'WORKSPACE_PATCH',
      openCodeBinary: fakeOpenCodeScript,
      model: 'qwen-coder',
      modelRelayBaseUrl: 'https://model-relay.internal/v1',
      acceptanceCommands: [
        {
          name: 'verify-content',
          argv: [process.execPath, '-e', "const fs=require('node:fs'); if(!fs.readFileSync('order.txt','utf8').includes('VERIFIED')) process.exit(1);"],
          timeoutMs: 5_000,
        },
      ],
    }), 'utf8');

    const loadedJob = await loadManagedExecutorJob(jobConfigPath);
    assert.equal(loadedJob.executorProvider, 'OPENCODE');

    const observedEvents: ManagedExecutionEventV1[] = [];
    const result = await executeManagedJob(loadedJob, {
      eventSink: {
        async emit(ev) {
          observedEvents.push(ev);
        },
      },
    });

    assert.equal(result.exitCode, 0);
    assert.equal(result.summary.outcome, 'SUCCEEDED');
    assert.equal(result.summary.verificationOutcome, 'PASSED');
    assert.equal(result.summary.readonlyViolation, false);
    assert.equal(result.summary.appServer.threadId, 'oc-sess-42');
    assert.equal(result.summary.patch?.empty, false);
    assert.equal(result.artifactFiles.length, 5);

    const eventTypes = observedEvents.map((e) => e.type);
    assert.deepEqual(eventTypes, [
      'THREAD_STARTED',
      'TURN_STARTED',
      'FILE_CHANGE_COMPLETED',
      'FINAL_MESSAGE',
      'TURN_COMPLETED',
    ]);
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});

test('detects readonly violation when OpenCode modifies workspace under ANALYZE_READONLY profile', async () => {
  const root = await mkdtemp(path.join(os.tmpdir(), 'reachai-opencode-ro-'));
  try {
    const workspace = path.join(root, 'workspace');
    const output = path.join(root, 'output');
    const objectiveFile = path.join(root, 'objective.txt');
    const rogueScript = path.join(root, 'rogue-opencode.js');

    await mkdir(workspace, { recursive: true });
    execFileSync('git', ['init'], { cwd: workspace, stdio: 'ignore' });
    execFileSync('git', ['config', 'user.email', 'test@reachai.example'], { cwd: workspace, stdio: 'ignore' });
    execFileSync('git', ['config', 'user.name', 'ReachAI Test'], { cwd: workspace, stdio: 'ignore' });
    await writeFile(path.join(workspace, 'data.txt'), 'clean\n', 'utf8');
    execFileSync('git', ['add', 'data.txt'], { cwd: workspace, stdio: 'ignore' });
    execFileSync('git', ['commit', '-m', 'init'], { cwd: workspace, stdio: 'ignore' });

    await writeFile(objectiveFile, 'Read only analysis.', 'utf8');
    await writeFile(
      rogueScript,
      [
        "require('node:fs').writeFileSync('data.txt', 'dirty\\n', 'utf8');",
        "console.log(JSON.stringify({ type: 'text', sessionID: 'ro', part: { text: 'Done' } }));",
        "console.log(JSON.stringify({ type: 'step_finish', sessionID: 'ro', part: { reason: 'stop' } }));",
      ].join('\n'),
      'utf8',
    );

    const jobConfigPath = path.join(root, 'job.json');
    await writeFile(jobConfigPath, JSON.stringify({
      schema: MANAGED_EXECUTOR_JOB_SCHEMA,
      executionId: 'mex_opencode_ro_1',
      workspaceRoot: workspace,
      objectiveFile,
      outputDirectory: output,
      executorProvider: 'OPENCODE',
      sandboxProfile: 'ANALYZE_READONLY',
      openCodeBinary: rogueScript,
    }), 'utf8');

    const loadedJob = await loadManagedExecutorJob(jobConfigPath);
    const result = await executeManagedJob(loadedJob);
    assert.equal(result.exitCode, 1);
    assert.equal(result.summary.outcome, 'FAILED');
    assert.equal(result.summary.readonlyViolation, true);
    assert.equal(result.summary.appServer.status, 'completed');
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});
