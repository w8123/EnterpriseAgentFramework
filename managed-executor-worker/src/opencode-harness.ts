import { spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import readline from 'node:readline';
import { randomUUID } from 'node:crypto';
import type { ManagedExecutionEventType, ManagedExecutionEventV1, ManagedExecutionPhase } from './managed-events.js';
import { buildWorkerEnvironment } from './process-policy.js';
import { isRecord } from './protocol.js';
import type { ManagedEventSink, ManagedExecutorRunResult, ManagedSandboxProfile } from './runner.js';
import { ManagedEventSanitizer } from './sanitizer.js';

export interface OpenCodeRunOptions {
  executionId: string;
  workspaceRoot: string;
  objective: string;
  sandboxProfile: ManagedSandboxProfile;
  model?: string;
  openCodeBinary?: string;
  modelRelayBaseUrl?: string;
  maxWallTimeMs: number;
  signal?: AbortSignal;
}

export interface OpenCodeInvocation {
  command: string;
  args: string[];
}

export function resolveOpenCodeInvocation(
  openCodeBinary: string | undefined,
  args: string[],
  env: NodeJS.ProcessEnv = process.env,
): OpenCodeInvocation {
  const requested = openCodeBinary || 'opencode';
  if (/\.(?:c|m)?js$/i.test(requested)) {
    return { command: process.execPath, args: [requested, ...args] };
  }
  if (process.platform !== 'win32') return { command: requested, args };
  if (requested.toLowerCase().endsWith('.exe')) return { command: requested, args };

  const candidates: string[] = [];
  if (path.isAbsolute(requested)) {
    candidates.push(path.join(path.dirname(requested), 'node_modules', 'opencode-ai', 'bin', 'opencode'));
  } else {
    const pathValue = env.PATH || env.Path || '';
    for (const entry of pathValue.split(path.delimiter).filter(Boolean)) {
      candidates.push(path.join(entry, 'opencode.exe'));
      candidates.push(path.join(entry, 'node_modules', 'opencode-ai', 'bin', 'opencode.js'));
    }
  }
  const found = candidates.find((candidate) => existsSync(candidate));
  if (found) {
    return /\.(?:c|m)?js$/i.test(found)
      ? { command: process.execPath, args: [found, ...args] }
      : { command: found, args };
  }
  if (requested.includes('/') || requested.includes('\\')) {
    throw new Error('Windows openCodeBinary must resolve to a .js entrypoint or native .exe');
  }
  return { command: requested, args };
}

/**
 * Generates an isolated, non-interactive OpenCode configuration outside the workspace
 * enforcing sandbox permissions (ANALYZE_READONLY vs WORKSPACE_PATCH) and Model Relay routing.
 */
export function buildManagedOpenCodeConfig(options: {
  sandboxProfile: ManagedSandboxProfile;
  model?: string;
  modelRelayBaseUrl?: string;
}): Record<string, unknown> {
  const readOnly = options.sandboxProfile === 'ANALYZE_READONLY';
  const permission = readOnly
    ? {
        edit: 'deny',
        write: 'deny',
        webfetch: 'deny',
        bash: 'allow',
      }
    : {
        edit: 'allow',
        write: 'allow',
        webfetch: 'deny',
        bash: 'allow',
      };

  const config: Record<string, unknown> = {
    $schema: 'https://opencode.ai/config.json',
    autoupdate: false,
    share: 'disabled',
    permission,
  };

  const selectedModel = options.model || 'reachai-default';
  if (options.modelRelayBaseUrl) {
    config.model = `reachai-relay/${selectedModel}`;
    config.provider = {
      'reachai-relay': {
        npm: '@ai-sdk/openai-compatible',
        name: 'ReachAI Model Relay',
        options: {
          baseURL: options.modelRelayBaseUrl,
          apiKey: 'reachai-managed-relay',
        },
        models: {
          [selectedModel]: {
            name: selectedModel,
          },
        },
      },
    };
  } else if (options.model) {
    config.model = options.model;
  }

  return config;
}

export class OpenCodeExecutorHarness {
  constructor(private readonly sink: ManagedEventSink) {}

  async run(options: OpenCodeRunOptions): Promise<ManagedExecutorRunResult> {
    if (!options.executionId.trim()) throw new Error('executionId is required');
    if (!options.objective.trim()) throw new Error('objective is required');

    const sanitizer = new ManagedEventSanitizer({ workspaceRoot: options.workspaceRoot });
    let sequence = 0;
    const emitEvent = async (
      type: ManagedExecutionEventType,
      phase: ManagedExecutionPhase,
      visibility: 'OPERATOR' | 'PUBLIC',
      message: string,
      data: Record<string, unknown> = {},
    ): Promise<void> => {
      sequence += 1;
      const event: ManagedExecutionEventV1 = {
        schema: 'reachai.managed-execution.event.v1',
        executionId: options.executionId,
        sequence,
        eventId: `${options.executionId}-oc-${sequence}`,
        occurredAt: new Date().toISOString(),
        type,
        phase,
        visibility,
        persistence: 'DURABLE',
        message,
        data,
      };
      await this.sink.emit(event);
    };

    const isolatedRuntimeDir = await mkdtemp(path.join(os.tmpdir(), 'reachai-opencode-home-'));
    const xdgConfigDir = path.join(isolatedRuntimeDir, 'config');
    const xdgDataDir = path.join(isolatedRuntimeDir, 'data');
    const xdgStateDir = path.join(isolatedRuntimeDir, 'state');
    await Promise.all([
      mkdir(path.join(xdgConfigDir, 'opencode'), { recursive: true, mode: 0o700 }),
      mkdir(xdgDataDir, { recursive: true, mode: 0o700 }),
      mkdir(xdgStateDir, { recursive: true, mode: 0o700 }),
    ]);

    const openCodeConfig = buildManagedOpenCodeConfig({
      sandboxProfile: options.sandboxProfile,
      ...(options.model ? { model: options.model } : {}),
      ...(options.modelRelayBaseUrl ? { modelRelayBaseUrl: options.modelRelayBaseUrl } : {}),
    });
    const configJson = JSON.stringify(openCodeConfig, null, 2);
    await writeFile(path.join(xdgConfigDir, 'opencode', 'opencode.json'), configJson, {
      encoding: 'utf8',
      mode: 0o600,
    });

    const promptPrefix = options.sandboxProfile === 'ANALYZE_READONLY'
      ? '[ReachAI Sandbox Policy: ANALYZE_READONLY. Do NOT modify, create, or delete any tracked or untracked workspace files.]\n\n'
      : '[ReachAI Sandbox Policy: WORKSPACE_PATCH. Keep changes minimal, deterministic, and within the workspace.]\n\n';
    const cliArgs = ['run', '--format', 'json'];
    if (options.model && !options.modelRelayBaseUrl) {
      cliArgs.push('--model', options.model);
    }
    cliArgs.push(`${promptPrefix}${options.objective}`);

    const env = buildWorkerEnvironment();
    env.HOME = isolatedRuntimeDir;
    env.XDG_CONFIG_HOME = xdgConfigDir;
    env.XDG_DATA_HOME = xdgDataDir;
    env.XDG_STATE_HOME = xdgStateDir;
    env.OPENCODE_CONFIG_CONTENT = configJson;
    env.OPENCODE_DISABLE_AUTOUPDATE = '1';

    const invocation = resolveOpenCodeInvocation(options.openCodeBinary, cliArgs, env);
    const threadId = `oc-session-${randomUUID().slice(0, 12)}`;
    const turnId = `oc-turn-1`;

    let sessionId = threadId;
    const session = new OpenCodeSessionValidator();
    let sawErrorEvent = false;
    let timedOut = false;
    let cancelled = false;

    try {
      await emitEvent('THREAD_STARTED', 'RUNNING', 'OPERATOR', 'OpenCode session started', {
        provider: 'OPENCODE',
        threadId: sessionId,
      });
      await emitEvent('TURN_STARTED', 'RUNNING', 'OPERATOR', 'OpenCode turn started', {
        provider: 'OPENCODE',
        threadId: sessionId,
        turnId,
      });

      const child = spawn(invocation.command, invocation.args, {
        cwd: options.workspaceRoot,
        env,
        shell: false,
        stdio: ['ignore', 'pipe', 'pipe'],
        windowsHide: true,
      });

      const onAbort = () => {
        cancelled = true;
        child.kill('SIGKILL');
      };
      if (options.signal?.aborted) {
        onAbort();
      } else {
        options.signal?.addEventListener('abort', onAbort, { once: true });
      }

      const maxWallTimeMs = Math.max(1_000, Math.min(4 * 60 * 60_000, Math.trunc(options.maxWallTimeMs)));
      const wallTimer = setTimeout(() => {
        timedOut = true;
        child.kill('SIGKILL');
      }, maxWallTimeMs);
      wallTimer.unref?.();

      const stderrChunks: Buffer[] = [];
      let stderrBytes = 0;
      child.stderr.on('data', (chunk: Buffer) => {
        if (stderrBytes < 65_536) {
          const slice = chunk.subarray(0, 65_536 - stderrBytes);
          stderrChunks.push(slice);
          stderrBytes += slice.length;
        }
      });

      let lineQueue = Promise.resolve();
      const rl = readline.createInterface({ input: child.stdout, crlfDelay: Infinity });
      rl.on('line', (rawLine) => {
        const trimmed = rawLine.trim();
        if (!trimmed) return;
        lineQueue = lineQueue.then(async () => {
          let parsed: unknown;
          try {
            parsed = JSON.parse(trimmed);
          } catch {
            session.invalid = true;
            return;
          }
          if (!session.accept(parsed)) return;
          sessionId = session.id;
          const projected = projectOpenCodeEvent(parsed, sanitizer);
          if (!projected) return;
          if (projected.type === 'APP_SERVER_ERROR') {
            sawErrorEvent = true;
          }
          await emitEvent(projected.type, projected.phase, projected.visibility, projected.message, {
            provider: 'OPENCODE',
            threadId: sessionId,
            turnId,
            ...projected.data,
          });
        });
      });

      const exitCode = await new Promise<number | null>((resolve, reject) => {
        child.once('error', reject);
        child.once('close', (code) => resolve(code));
      }).finally(() => {
        clearTimeout(wallTimer);
        options.signal?.removeEventListener('abort', onAbort);
        rl.close();
      });

      await lineQueue;

      if (timedOut) {
        await emitEvent('TURN_COMPLETED', 'FAILED', 'OPERATOR', 'OpenCode execution timed out', {
          provider: 'OPENCODE',
          threadId: sessionId,
          turnId,
          status: 'failed',
        });
        throw new Error('Managed Executor wall-time limit exceeded');
      }

      if (cancelled || options.signal?.aborted) {
        await emitEvent('TURN_COMPLETED', 'CANCELLED', 'OPERATOR', 'OpenCode execution cancelled', {
          provider: 'OPENCODE',
          threadId: sessionId,
          turnId,
          status: 'cancelled',
        });
        throw new Error('Managed Executor operation cancelled');
      }

      const protocolError = session.failure();
      if (exitCode !== 0 || sawErrorEvent || protocolError) {
        const errDetail = sanitizer.text(Buffer.concat(stderrChunks).toString('utf8').trim());
        await emitEvent('APP_SERVER_ERROR', 'FAILED', 'OPERATOR', 'OpenCode process failed', {
          provider: 'OPENCODE',
          exitCode,
          ...(protocolError ? { errorCode: protocolError } : {}),
          ...(errDetail ? { detail: errDetail } : {}),
        });
        await emitEvent('TURN_COMPLETED', 'FAILED', 'OPERATOR', 'OpenCode turn failed', {
          provider: 'OPENCODE',
          threadId: sessionId,
          turnId,
          status: 'failed',
        });
        if (exitCode === 0 && !sawErrorEvent && protocolError) throw new Error(protocolError);
        throw new Error('OpenCode execution failed');
      }

      await emitEvent('TURN_COMPLETED', 'SUCCEEDED', 'OPERATOR', 'OpenCode turn completed', {
        provider: 'OPENCODE',
        threadId: sessionId,
        turnId,
        status: 'completed',
      });

      return {
        threadId: sessionId,
        turnId,
        status: 'completed',
      };
    } finally {
      await rm(isolatedRuntimeDir, { recursive: true, force: true }).catch(() => undefined);
    }
  }
}

class OpenCodeSessionValidator {
  id = '';
  invalid = false;
  private stopped = false;
  private hasText = false;

  accept(event: unknown): event is Record<string, unknown> {
    if (this.invalid || this.stopped || !isRecord(event) || typeof event.type !== 'string'
      || typeof event.sessionID !== 'string' || !event.sessionID.trim()) {
      this.invalid = true;
      return false;
    }
    const sessionId = event.sessionID.trim();
    this.id ||= sessionId;
    const part = isRecord(event.part) ? event.part : {};
    if (this.id !== sessionId || (part.sessionID !== undefined && part.sessionID !== sessionId)) {
      this.invalid = true;
    } else if (event.type === 'text') {
      if (typeof part.text !== 'string') this.invalid = true;
      else if (part.text.trim()) this.hasText = true;
    } else if (event.type === 'step_finish') {
      if (part.reason === 'stop') this.stopped = true;
      else if (part.reason === 'tool-calls') this.hasText = false;
      else this.invalid = true;
    } else if (!['step_start', 'tool_use', 'reasoning', 'error', 'session.error'].includes(event.type)) {
      this.invalid = true;
    }
    return !this.invalid;
  }

  failure(): string | null {
    if (this.invalid) return 'OPENCODE_PROTOCOL_MISMATCH';
    if (!this.id) return 'OPENCODE_NO_VALID_EVENTS';
    if (!this.stopped || !this.hasText) return 'OPENCODE_INCOMPLETE_RESULT';
    return null;
  }
}

interface ProjectedEvent {
  type: ManagedExecutionEventType;
  phase: ManagedExecutionPhase;
  visibility: 'OPERATOR' | 'PUBLIC';
  message: string;
  data: Record<string, unknown>;
}

function projectOpenCodeEvent(
  event: Record<string, unknown>,
  sanitizer: ManagedEventSanitizer,
): ProjectedEvent | null {
  const eventType = typeof event.type === 'string' ? event.type.toLowerCase() : '';
  const part = isRecord(event.part) ? event.part : event;

  if (eventType === 'error' || eventType === 'session.error') {
    const errObj = isRecord(event.error) ? event.error : {};
    return {
      type: 'APP_SERVER_ERROR',
      phase: 'FAILED',
      visibility: 'OPERATOR',
      message: 'OpenCode reported an execution error',
      data: {
        message: sanitizer.text(errObj.message ?? event.message ?? 'OpenCode error'),
      },
    };
  }

  if (eventType === 'tool_use' || eventType === 'tool' || part.type === 'tool') {
    const toolName = typeof part.tool === 'string'
      ? part.tool
      : typeof event.tool === 'string' ? event.tool : 'tool';
    const stateObj = isRecord(part.state) ? part.state : {};
    const status = typeof stateObj.status === 'string' ? stateObj.status.toLowerCase() : 'completed';
    const isStarted = status === 'pending' || status === 'running';

    if (toolName === 'bash' || toolName === 'shell') {
      return {
        type: isStarted ? 'COMMAND_STARTED' : 'COMMAND_COMPLETED',
        phase: 'RUNNING',
        visibility: 'OPERATOR',
        message: isStarted ? 'OpenCode command started' : 'OpenCode command completed',
        data: { tool: toolName, status },
      };
    }
    if (toolName === 'edit' || toolName === 'write' || toolName === 'patch') {
      return {
        type: isStarted ? 'FILE_CHANGE_STARTED' : 'FILE_CHANGE_COMPLETED',
        phase: 'RUNNING',
        visibility: 'OPERATOR',
        message: isStarted ? 'OpenCode file edit started' : 'OpenCode file edit completed',
        data: { tool: toolName, status },
      };
    }
    return {
      type: isStarted ? 'TOOL_STARTED' : 'TOOL_COMPLETED',
      phase: 'RUNNING',
      visibility: 'OPERATOR',
      message: isStarted ? `OpenCode tool ${toolName} started` : `OpenCode tool ${toolName} completed`,
      data: { tool: toolName, status },
    };
  }

  if (eventType === 'text' || part.type === 'text') {
    const textValue = typeof part.text === 'string'
      ? part.text
      : typeof event.text === 'string' ? event.text : '';
    if (!textValue.trim()) return null;
    return {
      type: 'FINAL_MESSAGE',
      phase: 'RUNNING',
      visibility: 'PUBLIC',
      message: sanitizer.text(textValue) || '',
      data: {},
    };
  }

  return null;
}
