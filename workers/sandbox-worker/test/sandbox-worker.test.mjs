import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { sha256Hex, signSandboxRequest } from '../src/auth.mjs';
import { sanitizePortableRelativePath } from '../src/path-safety.mjs';
import { makeFileEntry, treeDigest } from './skill-package-fixture.mjs';
import { SkillPackageCache } from '../src/package-cache.mjs';
import { SandboxProcessRunner } from '../src/process-runner.mjs';
import { prepareWorkspace } from '../src/workspace.mjs';
import { createSandboxServer } from '../src/server.mjs';

const SECRET = 'test-sandbox-shared-secret-32-bytes-key!!';

async function withServer(options, fn) {
  const tempBase = await fs.mkdtemp(path.join(os.tmpdir(), 'reachai-sbx-test-'));
  const instance = createSandboxServer({
    sharedSecret: SECRET,
    cacheRoot: path.join(tempBase, 'cache'),
    workRoot: path.join(tempBase, 'runs'),
    ...options,
  });
  await new Promise((resolve) => instance.server.listen(0, '127.0.0.1', resolve));
  const addr = instance.server.address();
  const baseUrl = `http://127.0.0.1:${addr.port}`;
  try {
    await fn({ baseUrl, ...instance, tempBase });
  } finally {
    await new Promise((resolve) => instance.server.close(resolve));
    await fs.rm(tempBase, { recursive: true, force: true }).catch(() => undefined);
  }
}

async function signedPost(baseUrl, pathname, payload, secret = SECRET, customHeaders = {}) {
  const body = Buffer.from(JSON.stringify(payload), 'utf8');
  const headers = secret
    ? signSandboxRequest({
        secret,
        method: 'POST',
        path: pathname,
        timestamp: Date.now(),
        nonce: crypto.randomUUID(),
        body,
      })
    : {};
  const response = await fetch(`${baseUrl}${pathname}`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      ...headers,
      ...customHeaders,
    },
    body,
  });
  const json = await response.json();
  return { status: response.status, json };
}

test('dynamic programs require a signed request and isolated execution even in local development', async () => {
  await withServer({ allowUnauthenticated: true }, async ({ baseUrl, runner }) => {
    const target = '/v1/code/execute';
    const payload = { runtime: 'python', code: 'print(42)' };
    const unsigned = await signedPost(baseUrl, target, payload, '');
    assert.notEqual(unsigned.status, 200);
    const disabled = await signedPost(baseUrl, target, payload);
    assert.equal(disabled.status, 503);
    assert.equal(disabled.json.code, 'SANDBOX_DYNAMIC_DISABLED');
    const inspection = await signedPost(baseUrl, '/v1/admin/inspect', {});
    assert.equal(inspection.json.dynamicCode, false);
    assert.equal(runner.activeExecutions, 0);
  });
});

test('isolated Python and Node consume stdin and release job directories', async (t) => {
  await withServer({ dynamicCode: true }, async ({ baseUrl, runner, tempBase }) => {
    if (!runner.dynamicCode) return t.skip('Requires Linux unprivileged user namespaces and bubblewrap');
    for (const [runtime, code] of [
      ['python', 'print(int(input()) * 2)'],
      ['node', 'console.log(Number(require("fs").readFileSync(0,"utf8")) * 2)'],
    ]) {
      const response = await signedPost(baseUrl, '/v1/code/execute', { runtime, code, stdin: '21' });
      assert.equal(response.json.ok, true, JSON.stringify(response.json));
      assert.equal(response.json.stdout.trim(), '42');
      assert.deepEqual(await fs.readdir(path.join(tempBase, 'runs')), []);
    }
  });
});

test('path-safety rejects traversal, backslashes, absolute paths, and Windows device names', () => {
  assert.equal(sanitizePortableRelativePath('scripts/analyze.py'), 'scripts/analyze.py');
  for (const invalid of [
    '',
    '/etc/passwd',
    '../secret.txt',
    'scripts/../../escape.py',
    'scripts\\win.py',
    'C:/temp/a.py',
    'CON.py',
    'scripts/NUL.txt',
  ]) {
    assert.throws(() => sanitizePortableRelativePath(invalid));
  }
});

test('fails closed with 503 when sharedSecret is blank and rejects invalid/replayed HMAC signatures', async () => {
  await withServer({ sharedSecret: '', allowUnauthenticated: false }, async ({ baseUrl }) => {
    const healthRes = await fetch(`${baseUrl}/healthz`);
    assert.equal(healthRes.status, 200);
    const unconfigured = await signedPost(baseUrl, '/v1/code/python', { code: 'def main(): return 1' }, '');
    assert.equal(unconfigured.status, 503);
    assert.equal(unconfigured.json.code, 'SANDBOX_SECRET_NOT_CONFIGURED');
  });

  await withServer({}, async ({ baseUrl }) => {
    const badSig = await signedPost(baseUrl, '/v1/code/python', { code: 'def main(): return 1' }, 'wrong-secret');
    assert.equal(badSig.status, 401);
    assert.equal(badSig.json.code, 'SANDBOX_AUTH_SIGNATURE_INVALID');

    const body = Buffer.from(JSON.stringify({ code: 'def main(): return 42' }), 'utf8');
    const fixedHeaders = signSandboxRequest({
      secret: SECRET,
      method: 'POST',
      path: '/v1/code/python',
      timestamp: Date.now(),
      nonce: 'replay-nonce-123456',
      body,
    });
    const first = await fetch(`${baseUrl}/v1/code/python`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', ...fixedHeaders },
      body,
    });
    assert.equal(first.status, 200);

    const replay = await fetch(`${baseUrl}/v1/code/python`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', ...fixedHeaders },
      body,
    });
    assert.equal(replay.status, 409);
    const replayJson = await replay.json();
    assert.equal(replayJson.code, 'SANDBOX_AUTH_NONCE_REPLAYED');
  });
});

test('Skill cache requires verified file and tree digests and isolates selected roots of one archive', async () => {
  const cacheRoot = await fs.mkdtemp(path.join(os.tmpdir(), 'reachai-package-cache-'));
  try {
    const cache = new SkillPackageCache({ cacheRoot });
    const packageSha256 = sha256Hex('multi-root');
    const files = [makeFileEntry('scripts/main.js', 'console.log(1)'), makeFileEntry('SKILL.md', '中文')];
    const contentTreeSha256 = treeDigest(files);
    const target = { packageSha256, contentTreeSha256 };
    await assert.rejects(cache.ensureCached({ packageSha256, files }), { code: 'SANDBOX_PACKAGE_DIGEST_INVALID' });
    await assert.rejects(cache.ensureCached(target), { code: 'SANDBOX_PACKAGE_CACHE_MISS', status: 428 });
    const missing = { path: files[0].path, contentBase64: files[0].contentBase64 };
    for (const entry of [missing, { ...missing, sha256: null }]) {
      await assert.rejects(cache.ensureCached({ ...target, files: [entry] }), { code: 'SANDBOX_PACKAGE_DIGEST_INVALID' });
    }
    await assert.rejects(cache.ensureCached({ ...target, files: [{ ...missing, sha256: '0'.repeat(64) }] }),
      { code: 'SANDBOX_FILE_DIGEST_MISMATCH' });
    const otherFiles = [makeFileEntry('SKILL.md', 'other root')];
    const otherTarget = { packageSha256, contentTreeSha256: treeDigest(otherFiles) };
    await assert.rejects(cache.ensureCached({ ...target, files: otherFiles }), { code: 'SANDBOX_PACKAGE_TREE_MISMATCH' });
    const [first, second, repeat] = await Promise.all([
      cache.ensureCached({ ...target, files }),
      cache.ensureCached({ ...otherTarget, files: otherFiles }),
      cache.ensureCached({ ...target, files: [...files].reverse() }),
    ]);
    assert.notEqual(first, second);
    assert.equal(first, repeat);
    assert.equal(await cache.ensureCached(target), first);
    assert.equal(await cache.ensureCached(otherTarget), second);
    assert.equal(await fs.readFile(path.join(first, 'SKILL.md'), 'utf8'), '中文');
    assert.equal(await fs.readFile(path.join(second, 'SKILL.md'), 'utf8'), 'other root');
    await assert.rejects(cache.ensureCached({ ...target, files: [missing] }), { code: 'SANDBOX_PACKAGE_DIGEST_INVALID' });
    await assert.rejects(cache.ensureCached({ ...target, contentTreeSha256: 'f'.repeat(64) }),
      { code: 'SANDBOX_PACKAGE_CACHE_MISS', status: 428 });
  } finally {
    await fs.rm(cacheRoot, { recursive: true, force: true });
  }
});

test('Skill runner rejects runtime aliases and untyped arguments before fetching a package', async () => {
  const runner = Object.assign(Object.create(SandboxProcessRunner.prototype), {
    packageCache: { ensureCached() { assert.fail('invalid request reached package cache'); } },
    allowedRuntimes: new Set(['node']), nodeExecutable: process.execPath, pythonExecutable: 'disabled',
  });
  const scriptPath = 'scripts/job.mjs';
  assert.equal(runner.resolveRuntime(scriptPath), 'node');
  assert.equal(runner.resolveRuntime(scriptPath, 'node'), 'node');
  for (const runtime of ['auto', 'js', '', false, null]) {
    await assert.rejects(runner.executeSkillScript({ scriptPath, runtime }), { code: 'SANDBOX_RUNTIME_UNSUPPORTED' });
  }
  await assert.rejects(runner.executeSkillScript({ scriptPath, runtime: 'python' }), { code: 'SANDBOX_RUNTIME_MISMATCH' });
  for (const value of [0, false, null, {}, ['text']]) {
    await assert.rejects(runner.executeSkillScript({ scriptPath, args: [value] }), { code: 'SANDBOX_ARGS_INVALID' });
    await assert.rejects(runner.executeSkillScript({ scriptPath, env: { CUSTOM: value } }), { code: 'SANDBOX_ENV_INVALID' });
  }
  await assert.rejects(runner.executeSkillScript({ scriptPath, env: { NODE_OPTIONS: 'x' } }), { code: 'SANDBOX_ENV_FORBIDDEN' });
  assert.equal((await runner.executeWorkflowPython({ code: 'pass' })).code, 'RUNTIME_GRAPH_CODE_PYTHON_UNAVAILABLE');
});

test('workspace preparation requires an explicit object and validates file contents with the caller error type', async () => {
  const work = await fs.mkdtemp(path.join(os.tmpdir(), 'reachai-workspace-check-'));
  const fail = (code, message) => Object.assign(new Error(message), { code });
  try {
    await assert.rejects(prepareWorkspace(work, null, fail), { code: 'SANDBOX_WORKSPACE_INVALID' });
    const input = makeWorkspaceFile('input.csv', Buffer.from('ok'));
    const forged = { ...input, sha256: 'f'.repeat(64) };
    await assert.rejects(prepareWorkspace(work, { inputs: [forged], work: [] }, fail), { code: 'SANDBOX_WORKSPACE_INVALID' });
    const prepared = await prepareWorkspace(work, { inputs: [input], work: [] }, fail);
    assert.equal(await fs.readFile(path.join(prepared.env.REACHAI_INPUTS_DIR, input.name), 'utf8'), 'ok');
    assert.deepEqual(await prepared.collect(), { outputs: [], work: [] });
  } finally {
    await fs.rm(work, { recursive: true, force: true });
  }
});

test('executes Node.js Skill script with package cache miss recovery and isolated workspace cleanup', async () => {
  await withServer({}, async ({ baseUrl, tempBase }) => {
    const packageSha256 = sha256Hex(Buffer.from('pkg-node-v1'));

    const files = [
      makeFileEntry('SKILL.md', '---\nname: order-calc\ndescription: demo\n---\n'),
      makeFileEntry('references/rate.json', JSON.stringify({ taxRate: 0.13, label: '增值税' })),
      makeFileEntry(
        'scripts/calc.mjs',
        [
          "import fs from 'node:fs';",
          "const rate = JSON.parse(fs.readFileSync('references/rate.json', 'utf8'));",
          "const stdin = fs.readFileSync(0, 'utf8');",
          "fs.writeFileSync('references/rate.json', 'MUTATED');",
          "console.log(JSON.stringify({ order: process.argv[2], rate: rate.taxRate, label: rate.label, stdin, hasSecret: Boolean(process.env.REACHAI_SANDBOX_SECRET) }));",
        ].join('\n'),
      ),
    ];

    const contentTreeSha256 = treeDigest(files);
    // 1. First attempt without files returns 428 SANDBOX_PACKAGE_CACHE_MISS
    const miss = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256,
      contentTreeSha256,
      scriptPath: 'scripts/calc.mjs',
      args: ['order-1001'],
    });
    assert.equal(miss.status, 428);
    assert.equal(miss.json.code, 'SANDBOX_PACKAGE_CACHE_MISS');

    // 2. Upload files and execute Node script that reads reference file & writes local scratch file
    const firstExec = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256,
      contentTreeSha256,
      scriptPath: 'scripts/calc.mjs',
      args: ['order-1001'],
      stdin: 'hello-中文',
      files,
    });
    assert.equal(firstExec.status, 200);
    assert.equal(firstExec.json.ok, true);
    assert.equal(firstExec.json.runtime, 'node');
    const parsedOut = JSON.parse(firstExec.json.stdout.trim());
    assert.deepEqual(parsedOut, {
      order: 'order-1001',
      rate: 0.13,
      label: '增值税',
      stdin: 'hello-中文',
      hasSecret: false,
    });

    // 3. Subsequent execution WITHOUT files hits content-addressed cache and sees unmutated reference file!
    const cachedExec = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256,
      contentTreeSha256,
      scriptPath: 'scripts/calc.mjs',
      args: ['order-1002'],
      stdin: 'cached',
    });
    assert.equal(cachedExec.status, 200);
    assert.equal(cachedExec.json.ok, true);
    const cachedOut = JSON.parse(cachedExec.json.stdout.trim());
    assert.equal(cachedOut.order, 'order-1002');
    assert.equal(cachedOut.rate, 0.13);

    // 4. Ephemeral run directories were wiped
    const remainingRuns = await fs.readdir(path.join(tempBase, 'runs')).catch(() => []);
    assert.equal(remainingRuns.length, 0);
  });
});

test('executes Python Skill script, blocks forbidden env overrides, enforces timeout, and supports /v1/code/python', async (context) => {
  await withServer({}, async ({ baseUrl, runner }) => {
    const health = runner.health();
    if (!health.runtimes.python) return context.skip('Python is unavailable');

    // 1. Workflow /v1/code/python
    const wfOk = await signedPost(baseUrl, '/v1/code/python', {
      code: 'import math\ndef main(x, y):\n  print("计算完成")\n  return {"hyp": round(math.hypot(x, y), 2)}',
      inputs: { x: 3, y: 4 },
      timeoutMs: 3000,
    });
    assert.equal(wfOk.status, 200);
    assert.equal(wfOk.json.ok, true);
    assert.deepEqual(wfOk.json.result, { hyp: 5 });
    assert.deepEqual(wfOk.json.logs, ['计算完成']);

    const wfDenied = await signedPost(baseUrl, '/v1/code/python', {
      code: 'import os\ndef main():\n  return os.getcwd()',
      inputs: {},
    });
    assert.equal(wfDenied.status, 200);
    assert.equal(wfDenied.json.ok, false);
    assert.equal(wfDenied.json.code, 'RUNTIME_GRAPH_CODE_SANDBOX_DENIED');

    // Escape PoC 1: operator.attrgetter bypass must be deterministically rejected
    const operatorDenied = await signedPost(baseUrl, '/v1/code/python', {
      code: "import operator\ndef main(inputs):\n  return operator.attrgetter('__class__.__base__.__subclasses__')('')()",
      inputs: {},
    });
    assert.equal(operatorDenied.status, 200);
    assert.equal(operatorDenied.json.ok, false);
    assert.equal(operatorDenied.json.code, 'RUNTIME_GRAPH_CODE_SANDBOX_DENIED');

    // Escape PoC 2: generator frame introspection gi_frame.f_back.f_globals & leading underscore attr must be rejected
    const giFrameDenied = await signedPost(baseUrl, '/v1/code/python', {
      code: 'def main(inputs):\n  def gen():\n    yield g.gi_frame.f_back.f_globals\n  g = gen()\n  return list(g)[0]',
      inputs: {},
    });
    assert.equal(giFrameDenied.status, 200);
    assert.equal(giFrameDenied.json.ok, false);
    assert.equal(giFrameDenied.json.code, 'RUNTIME_GRAPH_CODE_SANDBOX_DENIED');

    const privateAttrDenied = await signedPost(baseUrl, '/v1/code/python', {
      code: 'import uuid\ndef main(inputs):\n  return str(uuid._os)',
      inputs: {},
    });
    assert.equal(privateAttrDenied.status, 200);
    assert.equal(privateAttrDenied.json.ok, false);
    assert.equal(privateAttrDenied.json.code, 'RUNTIME_GRAPH_CODE_SANDBOX_DENIED');

    // 2. Python Skill script execution + timeout enforcement
    const pkgSha = sha256Hex(Buffer.from('pkg-py-v1'));
    const files = [
      makeFileEntry('SKILL.md', '---\nname: py-demo\ndescription: demo\n---\n'),
      makeFileEntry('scripts/hello.py', 'import sys, os\nprint(sys.argv[1], os.environ.get("CUSTOM_TAG", ""))'),
      makeFileEntry('scripts/sleep.py', 'import time\ntime.sleep(10)'),
    ];

    const pyRes = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256: pkgSha,
      contentTreeSha256: treeDigest(files),
      scriptPath: 'scripts/hello.py',
      args: ['订单核对'],
      env: { CUSTOM_TAG: 'OK' },
      files,
    });
    assert.equal(pyRes.status, 200);
    assert.equal(pyRes.json.ok, true);
    assert.equal(pyRes.json.stdout.trim(), '订单核对 OK');

    // Forbidden env injection (LD_PRELOAD / PYTHONPATH / NODE_OPTIONS) must be rejected
    const envBlocked = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256: pkgSha,
      contentTreeSha256: treeDigest(files),
      scriptPath: 'scripts/hello.py',
      env: { LD_PRELOAD: '/tmp/evil.so' },
    });
    assert.equal(envBlocked.status, 400);
    assert.equal(envBlocked.json.code, 'SANDBOX_ENV_FORBIDDEN');

    // Timeout enforcement kills hung script
    const timeoutRes = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256: pkgSha,
      contentTreeSha256: treeDigest(files),
      scriptPath: 'scripts/sleep.py',
      timeoutMs: 250,
    });
    assert.equal(timeoutRes.status, 200);
    assert.equal(timeoutRes.json.ok, false);
    assert.equal(timeoutRes.json.timedOut, true);
  });
});

test('Python Skill imports a sibling module and preserves script arguments, stdin and working directory', async (context) => {
  await withServer({}, async ({ baseUrl, runner }) => {
    if (!runner.health().runtimes.python) return context.skip('Python is unavailable');
    assert.ok(path.isAbsolute(runner.pythonExecutable), 'pin the probed interpreter before isolating PATH');
    const script = [
      'import os, sys',
      'from helper import value',
      'assert sys.flags.isolated and __name__ == "__main__"',
      'assert os.path.samefile(sys.argv[0], __file__)',
      'assert os.path.isfile("SKILL.md")',
      'print(sys.executable)',
      'print(value, sys.argv[1], input())',
    ].join('\n');
    const files = [
      makeFileEntry('SKILL.md', 'demo'),
      makeFileEntry('scripts/main.py', script),
      makeFileEntry('scripts/helper.py', 'value = 42'),
    ];
    const response = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256: sha256Hex(Buffer.from('python-multifile')),
      scriptPath: 'scripts/main.py',
      args: ['订单 1'],
      stdin: '完成\n',
      files,
      contentTreeSha256: treeDigest(files),
    });
    assert.equal(response.json.ok, true, response.json.stderr);
    assert.deepEqual(response.json.stdout.trim().split(/\r?\n/), [runner.pythonExecutable, '42 订单 1 完成']);
  });
});

test('executes POSIX shell Skill script when shell runtime is available and respects runtime policy disablement', async () => {
  await withServer({}, async ({ baseUrl, runner }) => {
    if (runner.health().runtimes.shell) {
      const pkgSha = sha256Hex(Buffer.from('pkg-sh-v1'));
      const files = [
        makeFileEntry('SKILL.md', '---\nname: sh-demo\ndescription: demo\n---\n'),
        makeFileEntry('scripts/check.sh', '#!/usr/bin/env sh\necho "hi-$1"\n'),
      ];
      const shRes = await signedPost(baseUrl, '/v1/skills/execute', {
        packageSha256: pkgSha,
        scriptPath: 'scripts/check.sh',
        args: ['reachai'],
        files,
        contentTreeSha256: treeDigest(files),
      });
      assert.equal(shRes.status, 200);
      assert.equal(shRes.json.ok, true);
      assert.equal(shRes.json.runtime, 'shell');
      assert.equal(shRes.json.stdout.trim(), 'hi-reachai');
    }
  });

  await withServer({ allowedRuntimes: ['python', 'node'] }, async ({ baseUrl }) => {
    const pkgSha = sha256Hex(Buffer.from('pkg-sh-disabled'));
    const files = [makeFileEntry('scripts/check.sh', 'echo blocked\n')];
    const denied = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256: pkgSha,
      scriptPath: 'scripts/check.sh',
      files,
      contentTreeSha256: treeDigest(files),
    });
    assert.equal(denied.status, 403);
    assert.equal(denied.json.code, 'SANDBOX_RUNTIME_DISABLED');
  });
});

function makeWorkspaceFile(fileName, content) {
  const rawBytes = Buffer.isBuffer(content) ? content : Buffer.from(content, 'utf8');
  return {
    name: fileName,
    contentBase64: rawBytes.toString('base64'),
    sha256: sha256Hex(rawBytes),
  };
}

function readVerifiedWorkspaceFile(entries, expectedName) {
  assert.ok(Array.isArray(entries));
  const matched = entries.find((entry) => entry.name === expectedName);
  assert.ok(matched, `Missing workspace file: ${expectedName}`);
  assert.match(matched.sha256, /^[0-9a-f]{64}$/);
  const decoded = Buffer.from(matched.contentBase64, 'base64');
  assert.equal(sha256Hex(decoded), matched.sha256);
  return decoded;
}

test('sales-growth example reads the selected file and delivers an independently verified report', async (t) => {
  await withServer({}, async ({ baseUrl, runner, tempBase }) => {
    if (!runner.health().runtimes.python) return t.skip('Python is unavailable');
    const root = new URL('../../../examples/skills/sales-growth/', import.meta.url);
    const files = await Promise.all(['SKILL.md', 'reachai-sandbox.json', 'scripts/report.py'].map(
      async name => makeFileEntry(name, await fs.readFile(new URL(name, root), 'utf8')),
    ));
    const input = await fs.readFile(new URL('../sales-growth-input.csv', root));
    const result = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256: sha256Hex(Buffer.from(JSON.stringify(files))), files, contentTreeSha256: treeDigest(files),
      scriptPath: 'scripts/report.py',
      workspace: { inputs: [makeWorkspaceFile('销售明细.csv', input)], work: [] },
    });
    assert.equal(result.json.ok, true, JSON.stringify(result.json));
    const { summary } = JSON.parse(result.json.stdout);
    assert.equal(summary.total, 490);
    assert.deepEqual(summary.departments.filter(row => row.growth > 30).map(row => row.name), ['华东', '西南']);
    const report = readVerifiedWorkspaceFile(result.json.workspace.outputs, '经营月报.csv');
    assert.match(report.toString('utf8'), /西南,112,80,40.00%/);
    assert.deepEqual(await fs.readdir(path.join(tempBase, 'runs')), []);
    assert.equal(runner.activeExecutions, 0);
  });
});

async function listRecursiveFiles(rootDir) {
  const entries = await fs.readdir(rootDir, { withFileTypes: true }).catch(() => []);
  const discovered = [];
  for (const entry of entries) {
    const fullPath = path.join(rootDir, entry.name);
    if (entry.isDirectory()) {
      const nested = await listRecursiveFiles(fullPath);
      for (const child of nested) {
        discovered.push(child);
      }
    } else if (entry.isFile()) {
      discovered.push({ name: entry.name, fullPath });
    }
  }
  return discovered;
}

test('executes multi-step Node.js Skill workspace flow with work snapshot handoff, outputs, omitted workspace, and untouched cache', async () => {
  await withServer({}, async ({ baseUrl, tempBase }) => {
    const packageSha256 = sha256Hex(Buffer.from('pkg-node-workspace-v1'));
    const originalTemplate = JSON.stringify({ currency: 'CNY', title: '月度结算' });
    const pngSignatureBytes = Buffer.from([
      0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a,
      0x00, 0xff, 0x80, 0x7f, 0x10, 0x20, 0x30, 0x40,
    ]);
    const expectedBadgeBytes = Buffer.from([
      0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a,
      0xfe, 0xed, 0xfa, 0xce,
    ]);

    const files = [
      makeFileEntry('SKILL.md', '---\nname: billing-flow\ndescription: workspace test\n---\n'),
      makeFileEntry('references/template.json', originalTemplate),
      makeFileEntry(
        'scripts/prepare.mjs',
        [
          "import fs from 'node:fs';",
          "import path from 'node:path';",
          "const inputsDir = process.env.REACHAI_INPUTS_DIR;",
          "const workDir = process.env.REACHAI_WORK_DIR;",
          "const outputsDir = process.env.REACHAI_OUTPUTS_DIR;",
          "const template = JSON.parse(fs.readFileSync('references/template.json', 'utf8'));",
          "fs.writeFileSync('references/template.json', 'MUTATED');",
          "fs.writeFileSync('references/stray.txt', 'STRAY');",
          "const csvText = fs.readFileSync(path.join(inputsDir, 'orders.csv'), 'utf8').trim();",
          "const logoBytes = fs.readFileSync(path.join(inputsDir, 'logo.png'));",
          "const rows = csvText.split('\\n').slice(1);",
          "let totalAmount = 0;",
          "for (const row of rows) {",
          "  const columns = row.split(',');",
          "  totalAmount += Number(columns[1]);",
          "}",
          "const workPayload = JSON.stringify({ totalAmount, logoLength: logoBytes.length, title: template.title });",
          "fs.writeFileSync(path.join(workDir, 'checkpoint.state'), workPayload, 'utf8');",
          "const stageSummary = JSON.stringify({ totalAmount, currency: template.currency });",
          "fs.writeFileSync(path.join(outputsDir, 'stage-one.json'), stageSummary, 'utf8');",
          "console.log(JSON.stringify({ step: 'prepare', totalAmount }));",
        ].join('\n'),
      ),
      makeFileEntry(
        'scripts/finalize.mjs',
        [
          "import fs from 'node:fs';",
          "import path from 'node:path';",
          "const inputsDir = process.env.REACHAI_INPUTS_DIR;",
          "const workDir = process.env.REACHAI_WORK_DIR;",
          "const outputsDir = process.env.REACHAI_OUTPUTS_DIR;",
          "const template = JSON.parse(fs.readFileSync('references/template.json', 'utf8'));",
          "const hasStray = fs.existsSync('references/stray.txt');",
          "const stageOne = JSON.parse(fs.readFileSync(path.join(inputsDir, 'stage-one.json'), 'utf8'));",
          "const checkpoint = JSON.parse(fs.readFileSync(path.join(workDir, 'checkpoint.state'), 'utf8'));",
          "fs.unlinkSync(path.join(workDir, 'checkpoint.state'));",
          "fs.writeFileSync(path.join(workDir, 'completed.marker'), `done:${checkpoint.totalAmount}`, 'utf8');",
          "const reportText = `${checkpoint.title}:${stageOne.currency}:${stageOne.totalAmount}:${checkpoint.logoLength}`;",
          "fs.writeFileSync(path.join(outputsDir, 'final-report.txt'), reportText, 'utf8');",
          "const badgeBytes = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0xfe, 0xed, 0xfa, 0xce]);",
          "fs.writeFileSync(path.join(outputsDir, 'badge.png'), badgeBytes);",
          "console.log(JSON.stringify({ step: 'finalize', hasStray, currency: template.currency }));",
        ].join('\n'),
      ),
      makeFileEntry(
        'scripts/without-workspace.mjs',
        [
          "import fs from 'node:fs';",
          "const template = JSON.parse(fs.readFileSync('references/template.json', 'utf8'));",
          "console.log(JSON.stringify({ tag: process.argv[2] || 'none', title: template.title }));",
        ].join('\n'),
      ),
    ];

    const contentTreeSha256 = treeDigest(files);
    const firstExec = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256,
      contentTreeSha256,
      scriptPath: 'scripts/prepare.mjs',
      files,
      workspace: {
        inputs: [
          makeWorkspaceFile('orders.csv', 'region,amount\n华东,120\n华西,230\n'),
          makeWorkspaceFile('logo.png', pngSignatureBytes),
        ],
        work: [],
      },
    });
    assert.equal(firstExec.status, 200);
    assert.equal(firstExec.json.ok, true);
    assert.ok(firstExec.json.workspace);
    assert.equal(firstExec.json.workspace.outputs.length, 1);
    assert.equal(firstExec.json.workspace.work.length, 1);

    const stageOneBytes = readVerifiedWorkspaceFile(firstExec.json.workspace.outputs, 'stage-one.json');
    assert.deepEqual(JSON.parse(stageOneBytes.toString('utf8')), {
      totalAmount: 350,
      currency: 'CNY',
    });
    const checkpointBytes = readVerifiedWorkspaceFile(firstExec.json.workspace.work, 'checkpoint.state');
    assert.deepEqual(JSON.parse(checkpointBytes.toString('utf8')), {
      totalAmount: 350,
      logoLength: pngSignatureBytes.length,
      title: '月度结算',
    });

    const secondExec = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256,
      contentTreeSha256,
      scriptPath: 'scripts/finalize.mjs',
      workspace: {
        inputs: firstExec.json.workspace.outputs,
        work: firstExec.json.workspace.work,
      },
    });
    assert.equal(secondExec.status, 200);
    assert.equal(secondExec.json.ok, true);
    assert.deepEqual(JSON.parse(secondExec.json.stdout.trim()), {
      step: 'finalize',
      hasStray: false,
      currency: 'CNY',
    });
    assert.ok(secondExec.json.workspace);
    assert.equal(secondExec.json.workspace.outputs.length, 2);
    assert.equal(secondExec.json.workspace.work.length, 1);

    const reportBytes = readVerifiedWorkspaceFile(secondExec.json.workspace.outputs, 'final-report.txt');
    assert.equal(reportBytes.toString('utf8'), `月度结算:CNY:350:${pngSignatureBytes.length}`);
    const badgeBytes = readVerifiedWorkspaceFile(secondExec.json.workspace.outputs, 'badge.png');
    assert.deepEqual(badgeBytes, expectedBadgeBytes);
    const markerBytes = readVerifiedWorkspaceFile(secondExec.json.workspace.work, 'completed.marker');
    assert.equal(markerBytes.toString('utf8'), 'done:350');

    const statelessExec = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256,
      contentTreeSha256,
      scriptPath: 'scripts/without-workspace.mjs',
      args: ['clean'],
      workspace: { inputs: [], work: [] },
    });
    assert.equal(statelessExec.status, 200);
    assert.equal(statelessExec.json.ok, true);
    assert.deepEqual(statelessExec.json.workspace, { outputs: [], work: [] });

    const withoutWorkspace = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256,
      contentTreeSha256,
      scriptPath: 'scripts/without-workspace.mjs',
      args: ['without-workspace'],
    });
    assert.equal(withoutWorkspace.status, 200);
    assert.equal(withoutWorkspace.json.ok, true);
    assert.equal(withoutWorkspace.json.workspace, undefined);
    assert.deepEqual(JSON.parse(withoutWorkspace.json.stdout.trim()), {
      tag: 'without-workspace',
      title: '月度结算',
    });

    const remainingRuns = await fs.readdir(path.join(tempBase, 'runs')).catch(() => []);
    assert.equal(remainingRuns.length, 0);

    const cachedFiles = await listRecursiveFiles(path.join(tempBase, 'cache'));
    assert.ok(cachedFiles.length > 0);
    const cachedNames = new Set(cachedFiles.map((item) => item.name));
    for (const forbiddenName of [
      'orders.csv',
      'logo.png',
      'checkpoint.state',
      'stage-one.json',
      'completed.marker',
      'final-report.txt',
      'badge.png',
      'stray.txt',
    ]) {
      assert.equal(cachedNames.has(forbiddenName), false);
    }
    const cachedTemplates = cachedFiles.filter((item) => item.name === 'template.json');
    for (const templateFile of cachedTemplates) {
      assert.equal(await fs.readFile(templateFile.fullPath, 'utf8'), originalTemplate);
    }
  });
});

test('omits response workspace on script failure and rejects bad digests, duplicate names, and unsupported formats', async () => {
  await withServer({}, async ({ baseUrl, tempBase }) => {
    const packageSha256 = sha256Hex(Buffer.from('pkg-node-workspace-errors-v1'));

    const files = [
      makeFileEntry('SKILL.md', '---\nname: workspace-validation\ndescription: validation test\n---\n'),
      makeFileEntry(
        'scripts/noop.mjs',
        [
          "import fs from 'node:fs';",
          "import path from 'node:path';",
          "fs.writeFileSync(path.join(process.env.REACHAI_OUTPUTS_DIR, 'ok.txt'), 'ready', 'utf8');",
        ].join('\n'),
      ),
      makeFileEntry(
        'scripts/fail.mjs',
        [
          "import fs from 'node:fs';",
          "import path from 'node:path';",
          "fs.writeFileSync(path.join(process.env.REACHAI_OUTPUTS_DIR, 'leaked.txt'), 'should-not-return', 'utf8');",
          "fs.writeFileSync(path.join(process.env.REACHAI_WORK_DIR, 'leaked.state'), 'dirty', 'utf8');",
          "process.stderr.write('script-failure');",
          "process.exit(2);",
        ].join('\n'),
      ),
      makeFileEntry(
        'scripts/bad-output.mjs',
        [
          "import fs from 'node:fs';",
          "import path from 'node:path';",
          "fs.writeFileSync(path.join(process.env.REACHAI_OUTPUTS_DIR, 'payload.exe'), 'binary');",
        ].join('\n'),
      ),
    ];

    const contentTreeSha256 = treeDigest(files);
    const seedExec = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256,
      contentTreeSha256,
      scriptPath: 'scripts/noop.mjs',
      files,
      workspace: { inputs: [], work: [] },
    });
    assert.equal(seedExec.status, 200);
    assert.equal(seedExec.json.ok, true);
    assert.equal(
      readVerifiedWorkspaceFile(seedExec.json.workspace.outputs, 'ok.txt').toString('utf8'),
      'ready',
    );

    const failedExec = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256,
      contentTreeSha256,
      scriptPath: 'scripts/fail.mjs',
      workspace: {
        inputs: [makeWorkspaceFile('seed.txt', 'hello')],
        work: [makeWorkspaceFile('init.state', 'step-zero')],
      },
    });
    assert.equal(failedExec.status, 200);
    assert.equal(failedExec.json.ok, false);
    assert.equal(failedExec.json.workspace, undefined);

    const tamperedInput = {
      ...makeWorkspaceFile('orders.csv', 'item,qty\nbook,2\n'),
      sha256: sha256Hex(Buffer.from('tampered-bytes', 'utf8')),
    };
    const badInputDigest = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256,
      contentTreeSha256,
      scriptPath: 'scripts/noop.mjs',
      workspace: { inputs: [tamperedInput], work: [] },
    });
    assert.ok(badInputDigest.status >= 400 && badInputDigest.status < 500 && badInputDigest.status !== 428);
    assert.equal(badInputDigest.json.workspace, undefined);

    const tamperedWork = {
      ...makeWorkspaceFile('draft.state', 'original-work'),
      sha256: sha256Hex(Buffer.from('forged-work', 'utf8')),
    };
    const badWorkDigest = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256,
      contentTreeSha256,
      scriptPath: 'scripts/noop.mjs',
      workspace: { inputs: [], work: [tamperedWork] },
    });
    assert.ok(badWorkDigest.status >= 400 && badWorkDigest.status < 500 && badWorkDigest.status !== 428);
    assert.equal(badWorkDigest.json.workspace, undefined);

    const duplicateInputs = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256,
      contentTreeSha256,
      scriptPath: 'scripts/noop.mjs',
      workspace: {
        inputs: [
          makeWorkspaceFile('Report.csv', 'first'),
          makeWorkspaceFile('report.CSV', 'second'),
        ],
        work: [],
      },
    });
    assert.ok(duplicateInputs.status >= 400 && duplicateInputs.status < 500 && duplicateInputs.status !== 428);
    assert.equal(duplicateInputs.json.workspace, undefined);

    const duplicateWork = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256,
      contentTreeSha256,
      scriptPath: 'scripts/noop.mjs',
      workspace: {
        inputs: [],
        work: [
          makeWorkspaceFile('State.dat', 'alpha'),
          makeWorkspaceFile('state.DAT', 'beta'),
        ],
      },
    });
    assert.ok(duplicateWork.status >= 400 && duplicateWork.status < 500 && duplicateWork.status !== 428);
    assert.equal(duplicateWork.json.workspace, undefined);

    const unsupportedInput = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256,
      contentTreeSha256,
      scriptPath: 'scripts/noop.mjs',
      workspace: {
        inputs: [makeWorkspaceFile('payload.exe', 'not-allowed')],
        work: [],
      },
    });
    assert.ok(unsupportedInput.status >= 400 && unsupportedInput.status < 500 && unsupportedInput.status !== 428);
    assert.equal(unsupportedInput.json.workspace, undefined);

    const unsupportedOutput = await signedPost(baseUrl, '/v1/skills/execute', {
      packageSha256,
      contentTreeSha256,
      scriptPath: 'scripts/bad-output.mjs',
      workspace: { inputs: [], work: [] },
    });
    assert.ok(unsupportedOutput.status >= 400 || unsupportedOutput.json.ok === false);
    assert.equal(unsupportedOutput.json.workspace, undefined);

    const remainingRuns = await fs.readdir(path.join(tempBase, 'runs')).catch(() => []);
    assert.equal(remainingRuns.length, 0);
  });
});
