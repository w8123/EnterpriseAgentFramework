import { spawn, type ChildProcess } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { isAbsolute } from 'node:path';
import { buildWorkerEnvironment } from './process-policy.js';
import type { ManagedEventSink, ManagedExecutorRunResult } from './runner.js';
import { ManagedEventSanitizer } from './sanitizer.js';

type Provider = 'DEEPSEEK_HARNESS' | 'ANTIGRAVITY';
type StopReason = 'cancelled' | 'timeout' | 'overflow';
type ProcessResult = {
  code: number | null;
  signal: NodeJS.Signals | null;
  stdout: string;
  stderrBytes: number;
};
export interface HeadlessHarnessRunOptions {
  provider: Provider;
  binary: string;
  workspaceRoot: string;
  executionId: string;
  objective: string;
  model?: string | undefined;
  maxWallTimeMs: number;
  signal?: AbortSignal | undefined;
}

const MAX_OUTPUT_BYTES = 1024 * 1024;
const KILL_GRACE_MS = 500;
const isAbortError = (err: unknown): err is Error => err instanceof Error && err.name === 'AbortError';
function createAbortError(signal?: AbortSignal): Error {
  const reason: unknown = signal?.reason;
  return isAbortError(reason)
    ? reason
    : Object.assign(new Error('Headless execution cancelled'), { name: 'AbortError' });
}
function buildArgs(o: HeadlessHarnessRunOptions): string[] {
  if (o.provider === 'DEEPSEEK_HARNESS') return ['--profile', 'headless'];
  const args = ['--mode', 'plan', '--output-format', 'json'];
  const model = o.model?.trim();
  if (model) {
    if (model.startsWith('-') || /[\0\r\n]/.test(model)) throw new Error('Invalid headless model');
    args.push('--model', model);
  }
  return [...args, `--print=${o.objective}`];
}
function buildEnv(provider: Provider): NodeJS.ProcessEnv {
  const env: NodeJS.ProcessEnv = { ...buildWorkerEnvironment() };
  delete env['DEEPSEEK_API_KEY'];
  delete env['REACHAI_DSH_API_KEY'];
  delete env['REACHAI_HARNESS_HOME'];
  const home = process.env['REACHAI_HARNESS_HOME']?.trim();
  delete env.CODEX_HOME;
  if (home) {
    if (!isAbsolute(home)) throw new Error('Headless home must be an absolute path');
    env.HOME = home;
    if (process.platform === 'win32') {
      env.USERPROFILE = home;
      env.LOCALAPPDATA = home + '\\AppData\\Local';
      env.APPDATA = home + '\\AppData\\Roaming';
    }
  }
  const apiKey = provider === 'DEEPSEEK_HARNESS' ? process.env['REACHAI_DSH_API_KEY']?.trim() : undefined;
  if (apiKey) env['DEEPSEEK_API_KEY'] = apiKey;
  return env;
}
function killGroup(child: ChildProcess, useGroup: boolean, sig: NodeJS.Signals): void {
  if (!child.pid) return;
  if (useGroup)
    try {
      process.kill(-child.pid, sig);
      return;
    } catch (e) {
      if ((e as NodeJS.ErrnoException).code === 'ESRCH') return;
    }
  try {
    child.kill(sig);
  } catch {}
}
function parseAgyOutput(stdout: string): string {
  let parsed: unknown;
  try {
    parsed = JSON.parse(stdout.trim());
  } catch {
    throw new Error('ANTIGRAVITY headless returned invalid JSON');
  }
  if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed))
    throw new Error('ANTIGRAVITY headless returned invalid JSON');
  const rec = parsed as Record<string, unknown>;
  if (rec['status'] !== 'SUCCESS' || typeof rec['response'] !== 'string' || !rec['response'].trim())
    throw new Error('ANTIGRAVITY headless did not succeed');
  return rec['response'];
}

function runProcess(
  o: HeadlessHarnessRunOptions,
  args: string[],
  env: NodeJS.ProcessEnv,
): Promise<ProcessResult> {
  return new Promise((resolve, reject) => {
    const useGroup = process.platform !== 'win32';
    const stdio: ['pipe' | 'ignore', 'pipe', 'pipe'] = [
      o.provider === 'DEEPSEEK_HARNESS' ? 'pipe' : 'ignore',
      'pipe',
      'pipe',
    ];
    const child = spawn(o.binary, args, {
      cwd: o.workspaceRoot,
      env,
      shell: false,
      detached: useGroup,
      stdio,
      windowsHide: true,
    });
    const chunks: Buffer[] = [];
    let totalBytes = 0,
      stderrBytes = 0,
      settled = false,
      killing = false;
    let stopReason: StopReason | null = null,
      killTimer: NodeJS.Timeout | undefined,
      forceTimer: NodeJS.Timeout | undefined;
    const cleanup = (): void => {
      clearTimeout(wallTimer);
      if (killTimer) clearTimeout(killTimer);
      if (forceTimer) clearTimeout(forceTimer);
      o.signal?.removeEventListener('abort', onAbort);
    };
    const rejectStop = (): void => {
      if (settled) return;
      settled = true;
      cleanup();
      if (o.signal?.aborted || stopReason === 'cancelled') reject(createAbortError(o.signal));
      else if (stopReason === 'timeout')
        reject(new Error(`${o.provider} headless timed out after ${o.maxWallTimeMs}ms`));
      else reject(new Error(`${o.provider} headless exceeded output limit`));
    };
    const terminate = (reason: StopReason): void => {
      if (reason === 'cancelled' || stopReason === null) stopReason = reason;
      if (killing) return;
      killing = true;
      chunks.length = 0;
      killGroup(child, useGroup, 'SIGTERM');
      killTimer = setTimeout(() => {
        killGroup(child, useGroup, 'SIGKILL');
        child.stdin?.destroy();
        child.stdout?.destroy();
        child.stderr?.destroy();
        forceTimer = setTimeout(rejectStop, 250);
        forceTimer.unref();
      }, KILL_GRACE_MS);
      killTimer.unref();
    };
    const onAbort = (): void => terminate('cancelled');
    const wallTimer = setTimeout(() => terminate('timeout'), Math.min(o.maxWallTimeMs, 2_147_483_647));
    o.signal?.addEventListener('abort', onAbort, { once: true });
    if (o.signal?.aborted) onAbort();
    const onData =
      (isErr: boolean) =>
      (chunk: Buffer | string): void => {
        if (stopReason !== null) return;
        const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
        if ((totalBytes += buf.length) > MAX_OUTPUT_BYTES) {
          terminate('overflow');
          return;
        }
        if (isErr) stderrBytes += buf.length;
        else chunks.push(buf);
      };
    child.stdout?.on('data', onData(false));
    child.stderr?.on('data', onData(true));
    child.once('error', (err: NodeJS.ErrnoException) => {
      if (settled) return;
      settled = true;
      cleanup();
      reject(
        o.signal?.aborted || stopReason === 'cancelled'
          ? createAbortError(o.signal)
          : new Error(`${o.provider} headless spawn failed (${err.code ?? 'UNKNOWN'})`),
      );
    });
    child.once('close', (code, signal) => {
      if (settled) return;
      if (o.signal?.aborted || stopReason !== null) {
        rejectStop();
        return;
      }
      settled = true;
      cleanup();
      resolve({ code, signal, stdout: Buffer.concat(chunks).toString('utf8'), stderrBytes });
    });
    if (o.provider === 'DEEPSEEK_HARNESS') {
      child.stdin?.on('error', () => {});
      child.stdin?.end(o.objective, 'utf8');
    }
  });
}

export class HeadlessHarness {
  constructor(private readonly sink: ManagedEventSink) {}

  async run(o: HeadlessHarnessRunOptions): Promise<ManagedExecutorRunResult> {
    if (!o.binary || !isAbsolute(o.binary) || o.binary.includes('\0'))
      throw new Error('Headless binary must be an absolute path');
    if (!Number.isFinite(o.maxWallTimeMs) || o.maxWallTimeMs <= 0)
      throw new Error('Headless maxWallTimeMs must be positive');
    if (o.objective.includes('\0')) throw new Error('Headless objective contains null byte');
    const args = buildArgs(o),
      env = buildEnv(o.provider);
    const sanitizer = new ManagedEventSanitizer({ workspaceRoot: o.workspaceRoot });
    const threadId = randomUUID(),
      turnId = randomUUID();
    let sequence = 0,
      terminalEmitted = false;
    const base = () => ({
      schema: 'reachai.managed-execution.event.v1' as const,
      executionId: o.executionId,
      sequence: ++sequence,
      eventId: randomUUID(),
      occurredAt: new Date().toISOString(),
      persistence: 'DURABLE' as const,
      data: { provider: o.provider, threadId, turnId },
    });
    try {
      await this.sink.emit({
        ...base(),
        type: 'THREAD_STARTED',
        phase: 'RUNNING',
        visibility: 'OPERATOR',
        message: `${o.provider} headless thread started`,
      });
      await this.sink.emit({
        ...base(),
        type: 'TURN_STARTED',
        phase: 'RUNNING',
        visibility: 'OPERATOR',
        message: `${o.provider} headless turn started`,
      });
      if (o.signal?.aborted) throw createAbortError(o.signal);
      const res = await runProcess(o, args, env);
      if (o.signal?.aborted) throw createAbortError(o.signal);
      if (res.code !== 0 || res.signal !== null)
        throw new Error(`${o.provider} headless failed (${res.signal ?? `exit ${res.code ?? 'unknown'}`})`);
      const rawFinal = o.provider === 'ANTIGRAVITY' ? parseAgyOutput(res.stdout) : res.stdout;
      const finalMsg = rawFinal.trim() ? (sanitizer.text(rawFinal) ?? '').trim() : '';
      if (!finalMsg) throw new Error(`${o.provider} headless produced empty output`);
      await this.sink.emit({
        ...base(),
        type: 'FINAL_MESSAGE',
        phase: 'RUNNING',
        visibility: 'PUBLIC',
        message: finalMsg,
      });
      if (o.signal?.aborted) throw createAbortError(o.signal);
      terminalEmitted = true;
      await this.sink.emit({
        ...base(),
        type: 'TURN_COMPLETED',
        phase: 'SUCCEEDED',
        visibility: 'OPERATOR',
        message: `${o.provider} headless turn completed`,
      });
      return { threadId, turnId, status: 'completed' };
    } catch (err) {
      const cancelled = Boolean(o.signal?.aborted) || isAbortError(err);
      const finalErr = cancelled
        ? o.signal?.aborted
          ? createAbortError(o.signal)
          : (err as Error)
        : err instanceof Error
          ? err
          : new Error(`${o.provider} headless execution failed`);
      if (!terminalEmitted) {
        terminalEmitted = true;
        try {
          await this.sink.emit({
            ...base(),
            type: 'TURN_COMPLETED',
            phase: cancelled ? 'CANCELLED' : 'FAILED',
            visibility: 'OPERATOR',
            message: cancelled
              ? 'Headless execution cancelled'
              : (sanitizer.text(finalErr.message) ?? 'Headless execution failed'),
          });
        } catch {}
      }
      throw finalErr;
    }
  }
}
