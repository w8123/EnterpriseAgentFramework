import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { Readable } from 'node:stream';
import { SandboxInspector } from '../src/inspector.mjs';
import { fileURLToPath } from 'node:url';
import { sha256Hex, signSandboxRequest } from '../src/auth.mjs';
import {
  SandboxImageManifestError,
  generateSandboxDockerfile,
  parseSandboxImageManifest,
  runCli,
} from '../src/build-image.mjs';
import { COMPONENT_BY_ID, COMPONENT_CATALOG, SANDBOX_MANIFEST_SCHEMA } from '../src/catalog.mjs';
import { makeFileEntry, treeDigest } from './skill-package-fixture.mjs';
import { createSandboxServer } from '../src/server.mjs';

const SECRET = 'test-inspect-hmac-shared-secret-32-bytes!!';
const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const BUILD_IMAGE_CLI = path.resolve(__dirname, '..', 'src', 'build-image.mjs');

const EXPECTED_CATALOG_IDS = [
  'python',
  'node',
  'shell',
  'openpyxl',
  'pandas',
  'python-docx',
  'python-pptx',
  'matplotlib',
  'pillow',
  'pymupdf',
  'numpy',
  'dayjs',
  'exceljs',
  'sharp',
  'lodash',
  'libreoffice',
  'ffmpeg',
  'chromium',
  'tesseract',
  'noto-cjk',
];

async function withServer(options, fn) {
  const tempBase = await fs.mkdtemp(path.join(os.tmpdir(), 'reachai-sbx-inspect-'));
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

async function signedPostRaw(baseUrl, pathname, rawBodyText, secret = SECRET, customHeaders = {}) {
  const body = Buffer.from(rawBodyText, 'utf8');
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

async function signedPost(baseUrl, pathname, payload, secret = SECRET, customHeaders = {}) {
  return signedPostRaw(baseUrl, pathname, JSON.stringify(payload), secret, customHeaders);
}

function makeWorkspaceFile(fileName, utf8Content) {
  const buf = Buffer.from(utf8Content, 'utf8');
  return {
    name: fileName,
    contentBase64: buf.toString('base64'),
    sha256: sha256Hex(buf),
  };
}

test('fixed component catalog contains all 20 required lowercase IDs with valid metadata', () => {
  assert.deepEqual(
    COMPONENT_CATALOG.map((item) => item.id),
    EXPECTED_CATALOG_IDS,
  );
  assert.equal(COMPONENT_BY_ID.size, 20);
  for (const item of COMPONENT_CATALOG) {
    assert.equal(COMPONENT_BY_ID.get(item.id), item);
    assert.match(item.id, /^[a-z0-9-]+$/);
    assert.ok(['language', 'python', 'node', 'system'].includes(item.kind));
    assert.ok(item.name.length > 0);
    assert.ok(item.description.length > 0);
    assert.equal(item.description.includes('??'), false);
  }
});

test('catalog probes use the same modules, alternate imports and distributions as the image builder', async () => {
  const root = await fs.mkdtemp(path.join(os.tmpdir(), 'reachai-inspect-specs-'));
  try {
    const inspector = new SandboxInspector({
      runner: {
        pythonExecutable: 'python', nodeExecutable: 'node',
        buildNodeImportLoaderArgs: () => [], createIsolatedEnv: () => ({}),
      },
    });
    assert.equal(inspector.probeTimeoutMs, 8000);
    const scripts = {};
    inspector.runBoundedCommand = async ({ command, argv }) => {
      scripts[command] = command === 'python' ? argv.at(-1) : await fs.readFile(argv.at(-1), 'utf8');
      return { ok: false };
    };
    await inspector.probePythonRuntimeAndPackages(root);
    await inspector.probeNodeRuntimeAndPackages(root, null);
    const python = JSON.parse(JSON.parse(scripts.python.match(/^SPECS = json\.loads\((.*)\)$/m)[1]));
    const node = JSON.parse(scripts.node.match(/^const PACKAGES = (.*);$/m)[1]);
    assert.deepEqual(python, COMPONENT_CATALOG.filter(item => item.kind === 'python')
      .map(item => [item.id, item.pythonImports, item.pythonDistNames, Boolean(item.anyImportMode)]));
    assert.deepEqual(node, COMPONENT_CATALOG.filter(item => item.kind === 'node').map(item => [item.id, item.nodeModule]));
    assert.deepEqual(python.find(([id]) => id === 'pymupdf'), ['pymupdf', ['pymupdf', 'fitz'], ['PyMuPDF', 'pymupdf'], true]);
  } finally {
    await fs.rm(root, { recursive: true, force: true });
  }
});

test('signed inspection requires a JSON object and rejects an explicitly null check before probing', async () => {
  const calls = [];
  const { server } = createSandboxServer({
    sharedSecret: SECRET, runner: {}, inspector: { async inspect(options) { calls.push(options); return { ok: true }; } },
  });
  for (const [text, expected] of [['', 400], ['  ', 400], ['{"check":null}', 400], ['{}', 200], ['{"check":true}', 200]]) {
    const body = Buffer.from(text);
    const url = '/v1/admin/inspect';
    const headers = signSandboxRequest({ secret: SECRET, method: 'POST', path: url, timestamp: Date.now(), nonce: crypto.randomUUID(), body });
    const req = Object.assign(Readable.from([body]), { method: 'POST', url, headers });
    const status = await new Promise(resolve => {
      server.emit('request', req, { writeHead(code) { this.status = code; }, end() { resolve(this.status); } });
    });
    assert.equal(status, expected);
  }
  assert.deepEqual(calls, [{ check: false }, { check: true }]);
});

test('POST /v1/admin/inspect refuses when secret is unconfigured even if allowUnauthenticated is true, and enforces HMAC + strict schema', async () => {
  // Even with allowUnauthenticated: true, management endpoint MUST fail closed without sharedSecret
  await withServer({ sharedSecret: '', allowUnauthenticated: true }, async ({ baseUrl }) => {
    const res = await signedPost(baseUrl, '/v1/admin/inspect', {}, '');
    assert.equal(res.status, 503);
    assert.equal(res.json.code, 'SANDBOX_SECRET_NOT_CONFIGURED');
  });

  await withServer({}, async ({ baseUrl }) => {
    const getRes = await fetch(`${baseUrl}/v1/admin/inspect`);
    assert.equal(getRes.status, 404);

    const noHeaders = await signedPost(baseUrl, '/v1/admin/inspect', {}, '');
    assert.equal(noHeaders.status, 401);
    assert.equal(noHeaders.json.code, 'SANDBOX_AUTH_HEADERS_REQUIRED');

    const badSecret = await signedPost(baseUrl, '/v1/admin/inspect', {}, 'wrong-secret');
    assert.equal(badSecret.status, 401);
    assert.equal(badSecret.json.code, 'SANDBOX_AUTH_SIGNATURE_INVALID');

    // Replay rejection
    const body = Buffer.from('{}', 'utf8');
    const replayHeaders = signSandboxRequest({
      secret: SECRET,
      method: 'POST',
      path: '/v1/admin/inspect',
      timestamp: Date.now(),
      nonce: 'inspect-nonce-replay-001',
      body,
    });
    const first = await fetch(`${baseUrl}/v1/admin/inspect`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', ...replayHeaders },
      body,
    });
    assert.equal(first.status, 200);
    const second = await fetch(`${baseUrl}/v1/admin/inspect`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', ...replayHeaders },
      body,
    });
    assert.equal(second.status, 409);
    assert.equal((await second.json()).code, 'SANDBOX_AUTH_NONCE_REPLAYED');

    // Malformed JSON and disallowed fields (no arbitrary commands or runtime package installs)
    for (const malformed of ['{invalid', '', '  ']) {
      const badJson = await signedPostRaw(baseUrl, '/v1/admin/inspect', malformed);
      assert.equal(badJson.status, 400);
      assert.equal(badJson.json.code, 'SANDBOX_JSON_INVALID');
    }

    for (const invalidPayload of [
      [],
      'check',
      { check: 'true' },
      { check: 1 },
      { check: null },
      { command: 'uname -a' },
      { check: true, install: ['dayjs'] },
    ]) {
      const rejected = await signedPost(baseUrl, '/v1/admin/inspect', invalidPayload);
      assert.equal(rejected.status, 400);
      assert.equal(rejected.json.code, 'SANDBOX_REQUEST_INVALID');
    }
  });
});

test('POST /v1/admin/inspect probes real versions, returns all 20 components including uninstalled ones, and respects allowedRuntimes & office profile checks', async () => {
  await withServer(
    {
      maxConcurrency: 6,
      allowedRuntimes: ['python', 'node'],
      profile: 'office',
    },
    async ({ baseUrl, runner }) => {
      const res = await signedPost(baseUrl, '/v1/admin/inspect', {});
      assert.equal(res.status, 200);
      const body = res.json;

      assert.equal(body.status, 'UP');
      assert.equal(body.profile, 'office');
      assert.equal(body.activeExecutions, 0);
      assert.equal(body.maxConcurrency, 6);
      assert.deepEqual(body.allowedRuntimes, ['python', 'node']);

      assert.ok(Array.isArray(body.components));
      assert.deepEqual(
        body.components.map((c) => c.id),
        EXPECTED_CATALOG_IDS,
      );

      const byId = new Map(body.components.map((c) => [c.id, c]));
      const nodeComp = byId.get('node');
      assert.equal(nodeComp.available, true);
      assert.equal(nodeComp.version, process.versions.node);
      assert.equal(nodeComp.kind, 'language');

      // shell was excluded from allowedRuntimes, so it must report available: false
      const shellComp = byId.get('shell');
      assert.equal(shellComp.available, false);
      assert.equal(shellComp.version, '');

      if (runner.health().runtimes.python) {
        const pyComp = byId.get('python');
        assert.equal(pyComp.available, true);
        assert.match(pyComp.version, /^3\.\d+\.\d+/);
      }

      for (const comp of body.components) {
        assert.equal(typeof comp.name, 'string');
        assert.equal(typeof comp.description, 'string');
        assert.equal(typeof comp.available, 'boolean');
        assert.equal(typeof comp.version, 'string');
        if (!comp.available) {
          assert.equal(comp.version, '');
        } else {
          assert.ok(comp.version.length > 0);
        }
      }

      assert.ok(Array.isArray(body.checks));
      assert.ok(body.checks.length >= 4);
      for (const item of body.checks) {
        assert.equal(typeof item.name, 'string');
        assert.equal(typeof item.ok, 'boolean');
        assert.equal(typeof item.message, 'string');
        assert.equal(item.message.includes('??'), false);
      }
      assert.ok(body.checks.some((c) => c.name === 'Office 组件套件'));
      assert.equal(body.checks.some((c) => c.name === '独立代码隔离 (bwrap)'), false);
    },
  );

  await withServer(
    {
      maxConcurrency: 2,
      allowedRuntimes: ['python', 'node'],
      dynamicCode: true,
    },
    async ({ baseUrl, runner }) => {
      const res = await signedPost(baseUrl, '/v1/admin/inspect', {});
      assert.equal(res.status, 200);
      const bwrapCheck = res.json.checks.find((c) => c.name === '独立代码隔离 (bwrap)');
      assert.ok(bwrapCheck);
      assert.equal(bwrapCheck.ok, runner.dynamicCode === true);
      assert.ok(bwrapCheck.message.length > 0);
    },
  );
});

test('isolated Node Skill scripts (.mjs & .cjs) import pre-installed Node packages, inspect verifies loadability, and cleanup preserves shared node_modules', async () => {
  const sharedRoot = await fs.mkdtemp(path.join(os.tmpdir(), 'reachai-node-deps-'));
  try {
    const nodeModulesDir = path.join(sharedRoot, 'node_modules');

    // 1. Install a dual-compatible package (dayjs)
    const dayjsDir = path.join(nodeModulesDir, 'dayjs');
    await fs.mkdir(dayjsDir, { recursive: true });
    await fs.writeFile(
      path.join(dayjsDir, 'package.json'),
      JSON.stringify({
        name: 'dayjs',
        version: '1.11.13',
        main: './index.cjs',
        exports: {
          '.': {
            import: './index.mjs',
            require: './index.cjs',
          },
          './package.json': './package.json',
        },
      }),
      'utf8',
    );
    await fs.writeFile(
      path.join(dayjsDir, 'index.mjs'),
      'export default function dayjs(v) { return { format: () => `ESM:${v}` }; }\n',
      'utf8',
    );
    await fs.writeFile(
      path.join(dayjsDir, 'index.cjs'),
      'module.exports = function dayjs(v) { return { format: () => `CJS:${v}` }; };\n',
      'utf8',
    );

    // 2. Install lodash with strict exports NOT exposing ./package.json (tests parent-dir package.json lookup)
    const lodashDir = path.join(nodeModulesDir, 'lodash');
    await fs.mkdir(lodashDir, { recursive: true });
    await fs.writeFile(
      path.join(lodashDir, 'package.json'),
      JSON.stringify({
        name: 'lodash',
        version: '4.17.21',
        type: 'module',
        exports: {
          '.': './index.js',
        },
      }),
      'utf8',
    );
    await fs.writeFile(
      path.join(lodashDir, 'index.js'),
      'export function sum(arr) { return arr.reduce((a, b) => a + b, 0); }\nexport default { sum };\n',
      'utf8',
    );

    // 3. Install a broken sharp fixture that exists on disk but fails loadability at import time
    const sharpDir = path.join(nodeModulesDir, 'sharp');
    await fs.mkdir(sharpDir, { recursive: true });
    await fs.writeFile(
      path.join(sharpDir, 'package.json'),
      JSON.stringify({ name: 'sharp', version: '0.33.5', main: 'index.js' }),
      'utf8',
    );
    await fs.writeFile(
      path.join(sharpDir, 'index.js'),
      "throw new Error('Simulated missing native libvips shared library');\n",
      'utf8',
    );

    await withServer({ nodeModulesDir }, async ({ baseUrl, tempBase }) => {
      // Inspect should report dayjs and lodash available with exact versions, and broken sharp unavailable
      const inspectRes = await signedPost(baseUrl, '/v1/admin/inspect', { check: true });
      assert.equal(inspectRes.status, 200);
      const byId = new Map(inspectRes.json.components.map((c) => [c.id, c]));

      assert.deepEqual(
        { available: byId.get('dayjs').available, version: byId.get('dayjs').version },
        { available: true, version: '1.11.13' },
      );
      assert.deepEqual(
        { available: byId.get('lodash').available, version: byId.get('lodash').version },
        { available: true, version: '4.17.21' },
      );
      assert.deepEqual(
        { available: byId.get('sharp').available, version: byId.get('sharp').version },
        { available: false, version: '' },
      );
      assert.deepEqual(
        { available: byId.get('exceljs').available, version: byId.get('exceljs').version },
        { available: false, version: '' },
      );

      // Formal isolated Skill execution: both ESM (.mjs) and CommonJS (.cjs) + workspace outputs
      const pkgSha = sha256Hex(Buffer.from('pkg-isolated-node-deps'));
      const files = [
        makeFileEntry('SKILL.md', '---\nname: node-deps-skill\ndescription: demo\n---\n'),
        makeFileEntry(
          'scripts/run-esm.mjs',
          [
            "import fs from 'node:fs';",
            "import path from 'node:path';",
            "import dayjs from 'dayjs';",
            "import _ from 'lodash';",
            'const out = { tag: dayjs("2026-12-13").format(), total: _.sum([10, 20, 30]), cwdFiles: fs.readdirSync(".") };',
            "fs.writeFileSync(path.join(process.env.REACHAI_OUTPUTS_DIR, 'summary.json'), JSON.stringify(out), 'utf8');",
            'console.log(JSON.stringify(out));',
          ].join('\n'),
        ),
        makeFileEntry(
          'scripts/run-cjs.cjs',
          [
            "const dayjs = require('dayjs');",
            'console.log(JSON.stringify({ tag: dayjs("2026-12-13").format() }));',
          ].join('\n'),
        ),
      ];

      const esmExec = await signedPost(baseUrl, '/v1/skills/execute', {
        packageSha256: pkgSha,
        contentTreeSha256: treeDigest(files),
        scriptPath: 'scripts/run-esm.mjs',
        files,
        workspace: {
          inputs: [makeWorkspaceFile('seed.txt', 'ok')],
          work: [],
        },
      });
      assert.equal(esmExec.status, 200);
      assert.equal(esmExec.json.ok, true, esmExec.json.stderr);
      const esmOut = JSON.parse(esmExec.json.stdout.trim());
      assert.equal(esmOut.tag, 'ESM:2026-12-13');
      assert.equal(esmOut.total, 60);
      // node_modules must not pollute workspace cwd
      assert.equal(esmOut.cwdFiles.includes('node_modules'), false);
      assert.equal(esmExec.json.workspace.outputs.length, 1);
      assert.equal(esmExec.json.workspace.outputs[0].name, 'summary.json');

      const cjsExec = await signedPost(baseUrl, '/v1/skills/execute', {
        packageSha256: pkgSha,
        contentTreeSha256: treeDigest(files),
        scriptPath: 'scripts/run-cjs.cjs',
      });
      assert.equal(cjsExec.status, 200);
      assert.equal(cjsExec.json.ok, true, cjsExec.json.stderr);
      assert.deepEqual(JSON.parse(cjsExec.json.stdout.trim()), { tag: 'CJS:2026-12-13' });

      // Ephemeral run dirs cleaned up AND shared node_modules remains intact
      const remainingRuns = await fs.readdir(path.join(tempBase, 'runs')).catch(() => []);
      assert.equal(remainingRuns.length, 0);
      const survivingPkg = JSON.parse(await fs.readFile(path.join(dayjsDir, 'package.json'), 'utf8'));
      assert.equal(survivingPkg.version, '1.11.13');
    });
  } finally {
    await fs.rm(sharedRoot, { recursive: true, force: true }).catch(() => undefined);
  }
});

test('POST /v1/admin/inspect enforces short TTL cache, supports forced check:true, reflects live activeExecutions while busy, and bounds hung/noisy probes', async () => {
  const fixtureDir = await fs.mkdtemp(path.join(os.tmpdir(), 'reachai-probe-fixtures-'));
  try {
    const ffmpegScript = path.join(fixtureDir, 'fake-ffmpeg.mjs');
    const hungChromiumScript = path.join(fixtureDir, 'fake-chromium-hang.mjs');
    const noisyTesseractScript = path.join(fixtureDir, 'fake-tesseract-noisy.mjs');
    const libreOfficeScript = path.join(fixtureDir, 'fake-soffice.mjs');
    const fontDir = path.join(fixtureDir, 'fonts');
    await fs.mkdir(fontDir, { recursive: true });

    let ffmpegVersionText = '7.0.2';
    const writeFfmpegScript = async (ver) => {
      await fs.writeFile(
        ffmpegScript,
        `process.stdout.write('ffmpeg version ${ver} Copyright (c) FFmpeg developers\\n');\n`,
        'utf8',
      );
    };
    await writeFfmpegScript(ffmpegVersionText);
    await fs.writeFile(
      libreOfficeScript,
      "process.stdout.write('LibreOffice 24.2.5.2 420(Build:2)\\n');\n",
      'utf8',
    );
    await fs.writeFile(
      hungChromiumScript,
      'setTimeout(() => {}, 15_000);\n',
      'utf8',
    );
    await fs.writeFile(
      noisyTesseractScript,
      "process.stdout.write('tesseract 5.3.4\\n' + 'X'.repeat(120_000));\n",
      'utf8',
    );
    await fs.writeFile(path.join(fontDir, 'NotoSansCJK-Regular.ttc'), 'FAKE_FONT_DATA', 'utf8');

    let nowMs = 1_700_000_000_000;

    await withServer(
      {
        maxConcurrency: 1,
        inspectCacheTtlMs: 20_000,
        inspectProbeTimeoutMs: 250,
        inspectMaxOutputBytes: 2048,
        inspectClock: () => nowMs,
        inspectFontDirs: [fontDir],
        inspectSystemBinaries: {
          libreoffice: [[process.execPath, libreOfficeScript]],
          ffmpeg: [[process.execPath, ffmpegScript]],
          chromium: [[process.execPath, hungChromiumScript]],
          tesseract: [[process.execPath, noisyTesseractScript]],
        },
      },
      async ({ baseUrl, inspector }) => {
        // Concurrent /healthz stays responsive while initial uncached inspect handles hung chromium probe
        const startedAt = Date.now();
        const [firstInspect, healthDuringProbe] = await Promise.all([
          signedPost(baseUrl, '/v1/admin/inspect', {}),
          fetch(`${baseUrl}/healthz`).then((r) => r.json()),
        ]);
        const elapsed = Date.now() - startedAt;
        assert.equal(healthDuringProbe.status, 'UP');
        assert.equal(firstInspect.status, 200);
        assert.ok(elapsed < 4_500, `Expected bounded probe duration, got ${elapsed}ms`);
        assert.equal(inspector.probeCount, 1);

        const byId1 = new Map(firstInspect.json.components.map((c) => [c.id, c]));
        assert.deepEqual(
          { available: byId1.get('libreoffice').available, version: byId1.get('libreoffice').version },
          { available: true, version: '24.2.5.2' },
        );
        assert.deepEqual(
          { available: byId1.get('ffmpeg').available, version: byId1.get('ffmpeg').version },
          { available: true, version: '7.0.2' },
        );
        // Hung binary timed out cleanly -> available: false
        assert.deepEqual(
          { available: byId1.get('chromium').available, version: byId1.get('chromium').version },
          { available: false, version: '' },
        );
        // Noisy binary output capped cleanly while capturing first-line version
        assert.deepEqual(
          { available: byId1.get('tesseract').available, version: byId1.get('tesseract').version },
          { available: true, version: '5.3.4' },
        );
        assert.equal(byId1.get('noto-cjk').available, true);

        // Update underlying ffmpeg script version, advance clock by 5s (< 20s TTL): cached call keeps 7.0.2
        ffmpegVersionText = '7.1.0';
        await writeFfmpegScript(ffmpegVersionText);
        nowMs += 5_000;

        // Also occupy the single execution slot to verify inspect works when busy and reports activeExecutions=1
        const pkgSha = sha256Hex(Buffer.from('pkg-busy-slot'));
        const files = [
          makeFileEntry('scripts/slow.mjs', 'await new Promise((r) => setTimeout(r, 350)); console.log("done");'),
        ];
        const slowExecPromise = signedPost(baseUrl, '/v1/skills/execute', {
          packageSha256: pkgSha,
          scriptPath: 'scripts/slow.mjs',
          files,
          contentTreeSha256: treeDigest(files),
        });

        await new Promise((r) => setTimeout(r, 80));
        const cachedWhileBusy = await signedPost(baseUrl, '/v1/admin/inspect', {});
        assert.equal(cachedWhileBusy.status, 200);
        assert.equal(inspector.probeCount, 1);
        assert.equal(cachedWhileBusy.json.activeExecutions, 1);
        assert.equal(cachedWhileBusy.json.maxConcurrency, 1);
        const concurrencyCheck = cachedWhileBusy.json.checks.find((c) => c.name === '并发执行水位');
        assert.equal(concurrencyCheck?.ok, false);
        const cachedFfmpeg = cachedWhileBusy.json.components.find((c) => c.id === 'ffmpeg');
        assert.equal(cachedFfmpeg.version, '7.0.2');

        const slowDone = await slowExecPromise;
        assert.equal(slowDone.status, 200);

        // Forced check ({ check: true }) bypasses short cache immediately and sees 7.1.0
        const forced = await signedPost(baseUrl, '/v1/admin/inspect', { check: true });
        assert.equal(forced.status, 200);
        assert.equal(inspector.probeCount, 2);
        assert.equal(forced.json.activeExecutions, 0);
        const refreshedFfmpeg = forced.json.components.find((c) => c.id === 'ffmpeg');
        assert.equal(refreshedFfmpeg.version, '7.1.0');

        // Advance clock past TTL (> 20s) -> unforced call triggers fresh probe
        nowMs += 25_000;
        const afterExpiry = await signedPost(baseUrl, '/v1/admin/inspect', {});
        assert.equal(afterExpiry.status, 200);
        assert.equal(inspector.probeCount, 3);
      },
    );
  } finally {
    await fs.rm(fixtureDir, { recursive: true, force: true }).catch(() => undefined);
  }
});

test('image builder CLI rejects undocumented and duplicate manifest flags', async () => {
  for (const argv of [['--manifest', 'x'], ['--spec', 'x'], ['-i', 'x', '--input', 'y'], ['x', '-i', 'y']]) {
    await assert.rejects(runCli(argv), { code: 'SANDBOX_CLI_ARGS_INVALID' });
  }
});

test('offline image builder validates reachai.sandbox.v1 whitelist and generates deterministic multi-stage Dockerfile preserving Office and Node isolated imports', async () => {
  const manifestInput = {
    schema: SANDBOX_MANIFEST_SCHEMA,
    components: [
      'sharp',
      'dayjs',
      'openpyxl',
      'pymupdf',
      'pillow',
      'numpy',
      'libreoffice',
      'tesseract',
      'noto-cjk',
      'python',
      'node',
      'dayjs',
    ],
  };

  const parsed = parseSandboxImageManifest(manifestInput);
  assert.deepEqual(parsed.components, [
    'python',
    'node',
    'openpyxl',
    'pillow',
    'pymupdf',
    'numpy',
    'dayjs',
    'sharp',
    'libreoffice',
    'tesseract',
    'noto-cjk',
  ]);

  const builtA = await generateSandboxDockerfile(manifestInput);
  const builtB = await generateSandboxDockerfile({
    schema: 'reachai.sandbox.v1',
    components: [...manifestInput.components].reverse(),
  });
  // Permutation-invariant deterministic output
  assert.equal(builtA.dockerfile, builtB.dockerfile);
  assert.equal(builtA.baseStage, 'sandbox-office');
  assert.equal(builtA.profile, 'office');

  const df = builtA.dockerfile;
  // 1. Preserves existing Dockerfile stages & Office capability
  assert.match(df, /FROM\s+node:22-bookworm-slim@\S+\s+AS\s+node-runtime/);
  assert.match(df, /FROM\s+python:3\.12-slim@\S+\s+AS\s+sandbox/);
  assert.match(df, /FROM\s+sandbox\s+AS\s+sandbox-office/);
  assert.match(df, /COPY\s+office-requirements\.txt\s+\/tmp\/office-requirements\.txt/);
  assert.match(df, /FROM\s+sandbox-office\s+AS\s+sandbox-custom/);
  assert.match(df, /ENV\s+REACHAI_SANDBOX_PROFILE=office/);

  // 2. Multi-stage Node package install & isolated import wiring (/node_modules + NODE_PATH + /tmp verification)
  assert.match(df, /FROM\s+node-runtime\s+AS\s+sandbox-node-deps/);
  assert.match(df, /dayjs@\^1\.11\.13/);
  assert.match(df, /sharp@\^0\.35\.5/);
  assert.equal(df.includes('exceljs@'), false);
  assert.equal(df.includes('lodash@'), false);
  assert.match(df, /COPY\s+--from=sandbox-node-deps\s+\/opt\/reachai-node\/node_modules\s+\/opt\/reachai-node\/node_modules/);
  assert.match(df, /ln\s+-sfn\s+\/opt\/reachai-node\/node_modules\s+\/node_modules/);
  assert.match(df, /NODE_PATH=\/opt\/reachai-node\/node_modules/);
  assert.match(df, /RUN\s+cd\s+\/tmp\s+&&\s+node\s+--disable-proto=delete\s+--input-type=module/);

  // 3. Python & system packages only install requested non-baseline additions and end as non-root 65532:65532
  const lock = await fs.readFile(path.resolve(__dirname, '..', 'office-requirements.txt'), 'utf8');
  assert.match(lock, /^pillow==13\./m);
  assert.match(lock, /^numpy==2\./m);
  assert.doesNotMatch(df, /'pillow>=13,<14'|'numpy>=2\.0\.0,<3'/);
  assert.match(df, /import PIL\.Image/);
  const withoutOffice = await generateSandboxDockerfile(
    { schema: SANDBOX_MANIFEST_SCHEMA, components: ['pillow', 'numpy'] }, { preserveOffice: false },
  );
  assert.match(withoutOffice.dockerfile, /'pillow>=13,<14'/);
  assert.match(withoutOffice.dockerfile, /'numpy>=2\.0\.0,<3'/);
  assert.match(df, /'pymupdf>=1\.24\.0,<2'/);
  assert.match(df, /libreoffice-writer-nogui/);
  assert.match(df, /tesseract-ocr-chi-sim/);
  assert.equal(df.includes('ffmpeg'), false);
  assert.equal(df.includes('chromium'), false);
  assert.match(df, /USER\s+65532:65532[\s\S]*RUN\s+MPLCONFIGDIR=\/tmp/);

  // 4. Offline wheelhouse + npm cache options
  const airgapped = await generateSandboxDockerfile(
    { schema: 'reachai.sandbox.v1', components: ['pymupdf', 'dayjs'] },
    {
      target: 'sandbox-airgap',
      offlineWheelsDir: 'offline/wheels',
      offlineNpmCacheDir: 'offline/npm-cache',
    },
  );
  assert.match(airgapped.dockerfile, /FROM\s+sandbox-office\s+AS\s+sandbox-airgap/);
  assert.match(airgapped.dockerfile, /--no-index\s+--find-links=\/tmp\/reachai-offline-wheels/);
  assert.match(airgapped.dockerfile, /npm\s+install\s+--offline\s+--cache\s+\/tmp\/reachai-offline-npm-cache/);

  // 5. Rejects invalid schemas, uppercase IDs, unknown packages, path traversals, and command injections
  for (const badManifest of [
    null,
    [],
    '{bad-json',
    { schema: 'reachai.sandbox.v2', components: ['python'] },
    { schema: 'reachai.sandbox.v1', components: 'python' },
    { schema: 'reachai.sandbox.v1', components: ['PYTHON'] },
    { schema: 'reachai.sandbox.v1', components: ['Pandas'] },
    { schema: 'reachai.sandbox.v1', components: ['requests'] },
    { schema: 'reachai.sandbox.v1', components: ['axios'] },
    { schema: 'reachai.sandbox.v1', components: ['dayjs; rm -rf /'] },
    { schema: 'reachai.sandbox.v1', components: [' dayjs '] },
  ]) {
    assert.throws(
      () => parseSandboxImageManifest(badManifest),
      (err) => err instanceof SandboxImageManifestError,
    );
  }

  await assert.rejects(
    () => generateSandboxDockerfile({ schema: 'reachai.sandbox.v1', components: [] }, { target: 'sandbox-office' }),
    (err) => err instanceof SandboxImageManifestError && err.code === 'SANDBOX_BUILD_TARGET_INVALID',
  );
  await assert.rejects(
    () => generateSandboxDockerfile({ schema: 'reachai.sandbox.v1', components: [] }, { target: 'sandbox-full' }),
    (err) => err instanceof SandboxImageManifestError && err.code === 'SANDBOX_BUILD_TARGET_INVALID',
  );
  await assert.rejects(
    () => generateSandboxDockerfile(
      { schema: 'reachai.sandbox.v1', components: ['pymupdf'] },
      { offlineWheelsDir: '../escape' },
    ),
    (err) => err instanceof SandboxImageManifestError && err.code === 'SANDBOX_BUILD_OPTION_INVALID',
  );

  // 6. Built-in Dockerfile defines sandbox-full with all 20 components as default target
  const rawBaseDockerfile = await fs.readFile(path.resolve(__dirname, '..', 'Dockerfile'), 'utf8');
  assert.match(rawBaseDockerfile, /FROM\s+sandbox-office\s+AS\s+sandbox-full/);
  assert.match(rawBaseDockerfile, /ENV[\s\S]*REACHAI_SANDBOX_PROFILE=full/);
  assert.match(rawBaseDockerfile, /FROM\s+sandbox-full\s+AS\s+sandbox-default/);
});

test('POST /v1/admin/inspect reports 全量组件套件 check when profile is full', async () => {
  await withServer({ profile: 'full', allowedRuntimes: ['python', 'node'] }, async ({ baseUrl }) => {
    const res = await signedPost(baseUrl, '/v1/admin/inspect', { check: true });
    assert.equal(res.status, 200);
    assert.equal(res.json.profile, 'full');
    const fullCheck = res.json.checks.find((c) => c.name === '全量组件套件');
    assert.ok(fullCheck, 'Expected 全量组件套件 check item for full profile');
    assert.equal(typeof fullCheck.ok, 'boolean');
  });
});

test('build-image.mjs CLI reads manifest file / stdin, writes UTF-8 Dockerfile, and exits non-zero on whitelist violation', async () => {
  const tempDir = await fs.mkdtemp(path.join(os.tmpdir(), 'reachai-build-cli-'));
  try {
    const manifestPath = path.join(tempDir, 'manifest.json');
    const outputPath = path.join(tempDir, 'Dockerfile.generated');
    await fs.writeFile(
      manifestPath,
      JSON.stringify({
        schema: 'reachai.sandbox.v1',
        components: ['openpyxl', 'exceljs', 'lodash', 'ffmpeg'],
      }),
      'utf8',
    );

    const okRun = await runCliSubprocess([manifestPath, '-o', outputPath, '--target', 'sandbox-enterprise']);
    assert.equal(okRun.exitCode, 0, okRun.stderr);
    const written = await fs.readFile(outputPath, 'utf8');
    assert.match(written, /FROM\s+sandbox-office\s+AS\s+sandbox-enterprise/);
    assert.match(written, /exceljs@\^4\.4\.0/);
    assert.match(written, /lodash@\^4\.17\.21/);
    assert.match(written, /apt-get install -y --no-install-recommends ffmpeg/);

    const badRun = await runCliSubprocess(
      ['-'],
      JSON.stringify({ schema: 'reachai.sandbox.v1', components: ['curl'] }),
    );
    assert.notEqual(badRun.exitCode, 0);
    assert.match(badRun.stderr, /SANDBOX_COMPONENT_NOT_ALLOWED/);
  } finally {
    await fs.rm(tempDir, { recursive: true, force: true }).catch(() => undefined);
  }
});

function runCliSubprocess(args, stdinText = '') {
  return new Promise((resolve, reject) => {
    const child = spawn(process.execPath, [BUILD_IMAGE_CLI, ...args], {
      stdio: ['pipe', 'pipe', 'pipe'],
      windowsHide: true,
    });
    const out = [];
    const err = [];
    child.stdout.on('data', (chunk) => out.push(chunk));
    child.stderr.on('data', (chunk) => err.push(chunk));
    child.on('error', reject);
    child.on('close', (exitCode) => {
      resolve({
        exitCode,
        stdout: Buffer.concat(out).toString('utf8'),
        stderr: Buffer.concat(err).toString('utf8'),
      });
    });
    if (stdinText) {
      child.stdin.end(Buffer.from(stdinText, 'utf8'));
    } else {
      child.stdin.end();
    }
  });
}
