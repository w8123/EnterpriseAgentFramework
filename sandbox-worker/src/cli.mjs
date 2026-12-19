#!/usr/bin/env node
import { createSandboxServer } from './server.mjs';

const host = process.env.REACHAI_SANDBOX_HOST || '0.0.0.0';
const port = parsePort(process.env.REACHAI_SANDBOX_PORT, 18608);
const sharedSecret = (process.env.REACHAI_SANDBOX_SECRET || '').trim();
const allowUnauthenticated = String(process.env.REACHAI_SANDBOX_ALLOW_UNAUTHENTICATED || 'false').toLowerCase() === 'true';

if (!sharedSecret && !allowUnauthenticated) {
  console.error(
    '[reachai-sandbox] REACHAI_SANDBOX_SECRET is empty and REACHAI_SANDBOX_ALLOW_UNAUTHENTICATED is not true; '
    + 'requests will fail closed with HTTP 503 until configured.',
  );
}

const allowedRuntimes = (process.env.REACHAI_SANDBOX_ALLOWED_RUNTIMES || 'python,node,shell')
  .split(',')
  .map((item) => item.trim().toLowerCase())
  .filter(Boolean);

const { server, runner } = createSandboxServer({
  sharedSecret,
  allowUnauthenticated,
  cacheRoot: process.env.REACHAI_SANDBOX_CACHE_DIR || '/tmp/reachai-sandbox-cache',
  workRoot: process.env.REACHAI_SANDBOX_WORK_DIR || '/tmp/reachai-sandbox-runs',
  maxConcurrency: parsePositiveInt(process.env.REACHAI_SANDBOX_MAX_CONCURRENCY, 8),
  defaultTimeoutMs: parsePositiveInt(process.env.REACHAI_SANDBOX_DEFAULT_TIMEOUT_MS, 15_000),
  maxTimeoutMs: parsePositiveInt(process.env.REACHAI_SANDBOX_MAX_TIMEOUT_MS, 60_000),
  maxOutputBytes: parsePositiveInt(process.env.REACHAI_SANDBOX_MAX_OUTPUT_BYTES, 262_144),
  memoryLimitMb: parsePositiveInt(process.env.REACHAI_SANDBOX_MEMORY_LIMIT_MB, 256),
  allowedRuntimes,
  pythonExecutable: process.env.REACHAI_SANDBOX_PYTHON_BIN?.trim(),
  dynamicCode: process.env.REACHAI_SANDBOX_DYNAMIC_CODE === 'true',
  nodeModulesDir: process.env.REACHAI_SANDBOX_NODE_MODULES || '',
  inspectCacheTtlMs: parsePositiveInt(process.env.REACHAI_SANDBOX_INSPECT_CACHE_TTL_MS, 15_000),
  inspectProbeTimeoutMs: parsePositiveInt(process.env.REACHAI_SANDBOX_INSPECT_TIMEOUT_MS, 8_000),
});

server.listen(port, host, () => {
  const health = runner.health();
  console.log(
    `[reachai-sandbox] listening on http://${host}:${port} `
    + `(runtimes=${JSON.stringify(health.runtimes)}, maxConcurrency=${health.maxConcurrency})`,
  );
});

for (const sig of ['SIGINT', 'SIGTERM']) {
  process.on(sig, () => {
    server.close(() => process.exit(0));
    setTimeout(() => process.exit(0), 3_000).unref();
  });
}

function parsePort(raw, fallback) {
  const parsed = Number.parseInt(String(raw ?? ''), 10);
  return Number.isInteger(parsed) && parsed > 0 && parsed <= 65535 ? parsed : fallback;
}

function parsePositiveInt(raw, fallback) {
  const parsed = Number.parseInt(String(raw ?? ''), 10);
  return Number.isInteger(parsed) && parsed > 0 ? parsed : fallback;
}
