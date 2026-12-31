#!/usr/bin/env node
import { createHash } from 'node:crypto';
import { lstat, mkdir, readdir, realpath } from 'node:fs/promises';
import path from 'node:path';
import { executeManagedJob } from './execute-job.js';
import { buildWorkerEnvironment, runBoundedProcess } from './process-policy.js';
import { isRecord } from './protocol.js';
import { runRemoteWorker } from './remote-worker.js';
import { ManagedRuntimeClient, type RuntimeWorkerClaimV1 } from './runtime-client.js';

// A single local operator provisions this directory and sends the bootstrap on a private pipe.
// Never consume an arbitrary job file, workspace path, command list, or inherited Runtime credential.
const keys = [
  'executionId', 'workerToken', 'runtimeBaseUrl', 'workspaceRoot',
  'objectiveSha256', 'sourceRevision', 'codexBinary', 'codexHome',
] as const;
type Bootstrap = Record<typeof keys[number], string>;

async function readBootstrap(): Promise<Bootstrap> {
  const chunks: Buffer[] = [];
  let length = 0;
  for await (const chunk of process.stdin) {
    length += chunk.length;
    if (length > 16_384) throw new Error('bootstrap size');
    chunks.push(chunk);
  }
  const input: unknown = JSON.parse(Buffer.concat(chunks).toString('utf8'));
  if (!isRecord(input) || Object.keys(input).length !== keys.length
      || keys.some(key => typeof input[key] !== 'string' || !input[key] || /[\x00-\x1f]/.test(input[key]))) {
    throw new Error('bootstrap shape');
  }
  const boot = input as Bootstrap;
  if (!/^http:\/\/127\.0\.0\.1:[1-9]\d{0,4}$/.test(boot.runtimeBaseUrl)
      || Number(boot.runtimeBaseUrl.split(':')[2]) > 65_535
      || !/^mex_[a-zA-Z0-9_-]{1,64}$/.test(boot.executionId)
      || !/^[a-zA-Z0-9_-]{32,256}$/.test(boot.workerToken)
      || !/^[a-f0-9]{64}$/.test(boot.objectiveSha256)
      || !/^(?:[a-f0-9]{40}|[a-f0-9]{64})$/.test(boot.sourceRevision)) {
    throw new Error('bootstrap policy');
  }
  return boot;
}

async function localPath(value: string, directory: boolean): Promise<string> {
  if (!path.isAbsolute(value) || /^[\\/]{2}/.test(value)
      || (process.platform === 'win32' && !/^[a-z]:[\\/]/i.test(value))) throw new Error('local path');
  const resolved = await realpath(value);
  const entry = await lstat(value);
  if (path.relative(resolved, value) || entry.isSymbolicLink() || !(directory ? entry.isDirectory() : entry.isFile())) {
    throw new Error('unexpected path');
  }
  return resolved;
}

function inside(parent: string, child: string): boolean {
  const rel = path.relative(parent, child);
  return !path.isAbsolute(rel) && rel !== '..' && !rel.startsWith('..' + path.sep);
}

async function checkWorkspace(workspace: string, revision: string): Promise<void> {
  await localPath(path.join(workspace, '.git'), true);
  const pending = [workspace];
  while (pending.length) {
    const dir = pending.pop()!;
    for (const item of await readdir(dir, { withFileTypes: true })) {
      if (item.isSymbolicLink() || (!item.isDirectory() && !item.isFile())
          || /^(?:\.codex|\.gitmodules)$/i.test(item.name)) throw new Error('workspace entry');
      if (item.isDirectory()) pending.push(path.join(dir, item.name));
    }
  }
  const git = async (...args: string[]) => {
    const result = await runBoundedProcess(['git', ...args], {
      cwd: workspace, env: buildWorkerEnvironment(), timeoutMs: 10_000,
    });
    if (result.exitCode !== 0 || result.outputLimitExceeded || result.timedOut) throw new Error('git check');
    return result.stdout.trim();
  };
  const settings = await git('config', '--local', '--no-includes', '--name-only', '--list');
  if (/^(?:include(?:if)?\.|filter\.|diff\.|core\.(?:worktree|fsmonitor|hookspath))/im.test(settings)
      || path.relative(workspace, await git('rev-parse', '--show-toplevel'))
      || await git('rev-parse', '--verify', 'HEAD') !== revision
      || /^(?:120000|160000) /m.test(await git('ls-files', '--stage'))
      || await git('status', '--porcelain=v1', '--ignored', '--untracked-files=all')) {
    throw new Error('source mismatch');
  }
}

class DesktopClient extends ManagedRuntimeClient {
  constructor(private readonly boot: Bootstrap, workerId: string) {
    super({
      baseUrl: boot.runtimeBaseUrl, executionId: boot.executionId, workerId,
      workerToken: boot.workerToken, allowPlaintextLoopback: true,
    });
  }

  override async claim(): Promise<RuntimeWorkerClaimV1> {
    const claim = await super.claim();
    if (claim?.schema !== 'reachai.managed-executor.claim.v1' || claim.executionId !== this.boot.executionId
        || claim.executorProvider !== 'CODEX' || claim.workspaceProfile !== 'ANALYZE_READONLY'
        || claim.acceptanceProfile !== 'PROJECT_DEFAULT' || claim.modelRef != null
        || claim.objectiveSha256 !== this.boot.objectiveSha256 || typeof claim.objective !== 'string'
        || createHash('sha256').update(claim.objective).digest('hex') !== this.boot.objectiveSha256) {
      await this.complete('FAILED', { errorCode: 'MANAGED_DESKTOP_CLAIM_MISMATCH' });
      throw new Error('unapproved task');
    }
    return claim;
  }
}

async function main(): Promise<void> {
  if (process.argv.length !== 2) throw new Error('unexpected arguments');
  const env = buildWorkerEnvironment();
  delete env.CODEX_HOME;
  process.env = env;
  const boot = await readBootstrap();
  const root = await localPath(process.cwd(), true);
  const workspaceRoot = await localPath(boot.workspaceRoot, true);
  const codexHome = await localPath(boot.codexHome, true);
  const codexBinary = await localPath(boot.codexBinary, false);
  if (path.relative(path.join(root, 'workspace'), workspaceRoot)
      || inside(root, codexHome) || inside(codexHome, root) || inside(root, codexBinary)
      || (process.platform === 'win32' && !/\.(?:exe|[cm]?js)$/i.test(codexBinary))) {
    throw new Error('unsafe desktop paths');
  }
  await checkWorkspace(workspaceRoot, boot.sourceRevision);
  const stateDirectory = path.join(root, 'state');
  const outputDirectory = path.join(root, 'output');
  await mkdir(stateDirectory, { mode: 0o700 });
  await mkdir(outputDirectory, { mode: 0o700 });
  const workerId = 'desktop-' + boot.executionId;
  const result = await runRemoteWorker({
    executionId: boot.executionId, runtimeBaseUrl: boot.runtimeBaseUrl, workerId,
    workspaceRoot, stateDirectory, outputDirectory, expectedProvider: 'CODEX',
    acceptanceCommands: [{ name: 'verify-read-only', argv: ['git', 'diff', '--exit-code', 'HEAD'], timeoutMs: 10_000 }],
  }, {
    createRuntimeClient: () => new DesktopClient(boot, workerId),
    executeJob: (job, options) => executeManagedJob({ ...job, codexBinary }, { ...options, codexHome }),
  });
  process.stdout.write(JSON.stringify({ executionId: boot.executionId, status: result.status }) + '\n');
  if (result.status !== 'SUCCEEDED') process.exitCode = 1;
}

main().catch(() => {
  // Never include parser errors, request bodies, local paths or the bootstrap in launcher logs.
  process.stderr.write('Managed Executor desktop Worker failed\n');
  process.exitCode = 1;
});
