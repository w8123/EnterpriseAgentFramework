import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { once } from 'node:events';
import { mkdir, mkdtemp, readFile, realpath, rm, symlink, writeFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import path from 'node:path';
import test, { type TestContext } from 'node:test';
import { fileURLToPath } from 'node:url';
import { buildWorkerEnvironment } from './process-policy.js';

const executable = fileURLToPath(new URL('./desktop-worker.js', import.meta.url));
const objective = 'Read the isolated sample';
const executionId = 'mex_desktop_test';
const workerToken = 'fixture_'.repeat(6);
const sha = (body: string | Buffer) => createHash('sha256').update(body).digest('hex');

async function fixture(t: TestContext) {
  const root = await realpath(await mkdtemp(path.join(tmpdir(), 'reachai-desktop-test-')));
  t.after(() => rm(root, { recursive: true, force: true }));
  const cwd = path.join(root, 'task');
  const workspaceRoot = path.join(cwd, 'workspace');
  const codexBinary = path.join(root, 'fixture.cjs');
  const codexHome = path.join(root, 'home');
  await mkdir(workspaceRoot, { recursive: true });
  await mkdir(codexHome);
  await writeFile(codexBinary, `
    const send = msg => console.log(JSON.stringify(msg));
    require('node:readline').createInterface({input: process.stdin}).on('line', line => {
      const { method, id, params } = JSON.parse(line);
      if (process.env.CODEX_HOME !== ${JSON.stringify(codexHome)}
          || process.env.REACHAI_INTERNAL_SERVICE_SECRET || process.env.REACHAI_EXECUTOR_BINARY) process.exit(3);
      if (method === 'initialize') send({ id, result: {} });
      if (method === 'thread/start' && params.sandbox === 'read-only') send({ id, result: { thread: { id: 't' } } });
      if (method === 'turn/start' && params.sandboxPolicy.type === 'readOnly') {
        const turn = { id: 'turn1' };
        send({ id, result: { turn } });
        send({ method: 'turn/started', params: { threadId: 't', turn } });
        send({ method: 'turn/completed', params: { threadId: 't', turn: { ...turn, status: 'completed' } } });
      }
    });
  `);
  const git = (...args: string[]) => execFileSync('git', args, {
    cwd: workspaceRoot, env: buildWorkerEnvironment(), encoding: 'utf8', windowsHide: true,
  }).trim();
  git('init', '-q');
  await writeFile(path.join(workspaceRoot, 'sample.txt'), 'sample');
  git('add', 'sample.txt');
  git('-c', 'user.name=Fixture', '-c', 'user.email=worker@example.invalid', 'commit', '-qm', 'Test input');
  const sourceRevision = git('rev-parse', 'HEAD');
  const calls: string[] = [];
  const claim: Record<string, unknown> = {
    schema: 'reachai.managed-executor.claim.v1', executionId, objective, objectiveSha256: sha(objective),
    workspaceProfile: 'ANALYZE_READONLY', executorProvider: 'CODEX', acceptanceProfile: 'PROJECT_DEFAULT',
    modelRef: null, maxWallTimeMs: 60_000, approvalTimeoutMs: 1_800_000, approvalWaitBudgetMs: 7_200_000,
  };
  const server = createServer(async (request, response) => {
    const route = (request.url ?? '').split(executionId)[1] ?? '';
    calls.push(route);
    const data: Buffer[] = [];
    for await (const chunk of request) data.push(chunk);
    const bytes = Buffer.concat(data);
    if (request.headers.authorization !== 'Bearer ' + workerToken
        || request.headers['x-reachai-worker-id'] !== 'desktop-' + executionId) {
      response.writeHead(401).end();
      return;
    }
    const send = (value: unknown) => response.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify(value));
    if (route === ':claim') return send(claim);
    if (route.startsWith('/commands')) return send({ commands: [], cursor: 0 });
    if (route.startsWith('/artifacts/')) return send({
      executionId, artifactId: request.headers['x-reachai-artifact-id'], artifactType: route.split('/')[2],
      sha256: sha(bytes), sizeBytes: bytes.length, mediaType: request.headers['content-type'],
      validationStatus: 'VERIFIED', scanStatus: 'CLEAN', objectKey: 'fixture',
    });
    return send({
      executionId, status: route === ':complete' ? JSON.parse(bytes.toString()).outcome : 'RUNNING',
      leaseExpiresAt: '2099-01-01T00:00:00', cancelRequested: false,
    });
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  t.after(() => { server.close(); });
  const address = server.address();
  assert.ok(address && typeof address === 'object');
  const runtimeBaseUrl = 'http://127.0.0.1:' + address.port;
  async function invoke(patch: Record<string, unknown> = {}) {
    const child = spawn(process.execPath, [executable], {
      cwd, windowsHide: true, timeout: 25_000,
      env: { ...buildWorkerEnvironment(), CODEX_HOME: 'untrusted', REACHAI_INTERNAL_SERVICE_SECRET: 'test',
        REACHAI_EXECUTOR_BINARY: 'must-not-run' },
    });
    let output = '';
    child.stdout.on('data', chunk => { output += chunk; });
    child.stderr.on('data', chunk => { output += chunk; });
    child.stdin.end(JSON.stringify({
      executionId, workerToken, runtimeBaseUrl,
      workspaceRoot, sourceRevision, objectiveSha256: sha(objective), codexBinary, codexHome, ...patch,
    }));
    const [code] = await once(child, 'close');
    assert.ok(!output.includes(workerToken));
    return { code, output };
  }
  return { cwd, workspaceRoot, codexHome, invoke, claim, calls };
}

test('desktop execution binds the input revision and claim, verifies Git and sends evidence with its scoped token', async t => {
  const { cwd, invoke, calls } = await fixture(t);
  const { code, output } = await invoke();
  assert.equal(code, 0, output);
  assert.deepEqual(JSON.parse(output), { executionId, status: 'SUCCEEDED' });
  assert.equal(calls.filter(url => url.startsWith('/artifacts/')).length, 5);
  assert.equal(calls.at(-1), ':complete');
  const raw = await readFile(path.join(cwd, 'state', 'job.json'), 'utf8');
  assert.ok(!raw.includes(workerToken));
  assert.deepEqual(JSON.parse(raw).acceptanceCommands.map((item: { argv: string[] }) => item.argv),
    [['git', 'diff', '--exit-code', 'HEAD']]);
});

test('desktop bootstrap rejects untrusted inputs and revisions before contacting Runtime', async t => {
  const { invoke, calls, workspaceRoot } = await fixture(t);
  for (const patch of [
    { runtimeBaseUrl: 'http://localhost:18604' }, { runtimeBaseUrl: 'http://127.0.0.1:18604/extra' },
    { runtimeBaseUrl: 'http://127.0.0.1:18604@localhost' }, { sourceRevision: 'a'.repeat(40) },
    { codexBinary: './codex' }, { codexHome: workspaceRoot }, { workspaceRoot: path.dirname(workspaceRoot) },
    { acceptanceCommands: [] },
  ]) assert.equal((await invoke(patch)).code, 1);
  await writeFile(path.join(workspaceRoot, 'sample.txt'), 'unreviewed content');
  assert.equal((await invoke()).code, 1);
  assert.deepEqual(calls, []);
});

test('desktop worker rejects a linked directory inside the workspace', async t => {
  const { invoke, calls, workspaceRoot, codexHome } = await fixture(t);
  await symlink(codexHome, path.join(workspaceRoot, 'linked'), process.platform === 'win32' ? 'junction' : 'dir');
  assert.equal((await invoke()).code, 1);
  assert.deepEqual(calls, []);
});

for (const [key, value] of Object.entries({
  objective: 'different', objectiveSha256: 'a'.repeat(64), workspaceProfile: 'WORKSPACE_PATCH',
  modelRef: 'other', executorProvider: 'OPENCODE', acceptanceProfile: 'other',
})) {
  test('desktop worker cannot run a claim that changes ' + key, async t => {
    const { invoke, claim, calls } = await fixture(t);
    claim[key] = value;
    assert.equal((await invoke()).code, 1);
    assert.deepEqual(calls, [':claim', ':complete']);
  });
}
