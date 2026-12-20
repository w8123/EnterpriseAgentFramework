import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { SandboxRequestVerifier } from './auth.mjs';
import { SandboxInspector } from './inspector.mjs';
import { SandboxPackageError, SkillPackageCache } from './package-cache.mjs';
import { SandboxExecutionError, SandboxProcessRunner } from './process-runner.mjs';

const DEFAULT_MAX_REQUEST_BYTES = 28 * 1024 * 1024;
const DEFAULT_MAX_ADMIN_REQUEST_BYTES = 16 * 1024;

export function createSandboxServer(options = {}) {
  const maxRequestBytes = Number.isInteger(options.maxRequestBytes) && options.maxRequestBytes > 0
    ? options.maxRequestBytes
    : DEFAULT_MAX_REQUEST_BYTES;

  const verifier = options.verifier || new SandboxRequestVerifier({
    sharedSecret: options.sharedSecret ?? '',
    allowUnauthenticated: Boolean(options.allowUnauthenticated),
  });

  const packageCache = options.packageCache || new SkillPackageCache({
    cacheRoot: options.cacheRoot || path.join(os.tmpdir(), 'reachai-sandbox-package-cache'),
    maxPackageCount: options.maxCachedPackages,
    maxExpandedBytes: options.maxExpandedBytes,
    maxSingleFileBytes: options.maxSingleFileBytes,
    maxFiles: options.maxFiles,
  });

  const runner = options.runner || new SandboxProcessRunner({
    packageCache,
    workRoot: options.workRoot || path.join(os.tmpdir(), 'reachai-sandbox-runs'),
    maxConcurrency: options.maxConcurrency,
    dynamicCode: options.dynamicCode === true,
    defaultTimeoutMs: options.defaultTimeoutMs,
    maxTimeoutMs: options.maxTimeoutMs,
    maxOutputBytes: options.maxOutputBytes,
    memoryLimitMb: options.memoryLimitMb,
    allowedRuntimes: options.allowedRuntimes,
    pythonExecutable: options.pythonExecutable,
    shellExecutable: options.shellExecutable,
    profile: options.profile,
    nodeModulesDir: options.nodeModulesDir,
  });

  const inspector = options.inspector || new SandboxInspector({
    runner,
    packageCache,
    verifier,
    cacheTtlMs: options.inspectCacheTtlMs,
    probeTimeoutMs: options.inspectProbeTimeoutMs,
    maxOutputBytes: options.inspectMaxOutputBytes,
    clock: options.inspectClock,
    systemBinaries: options.inspectSystemBinaries,
    fontDirs: options.inspectFontDirs,
  });

  const server = http.createServer(async (req, res) => {
    try {
      const method = (req.method || 'GET').toUpperCase();
      const url = new URL(req.url || '/', 'http://sandbox.local');
      const pathname = url.pathname;

      if (method === 'GET' && pathname === '/healthz') {
        writeJson(res, 200, runner.health());
        return;
      }

      const isDynamic = pathname === '/v1/code/execute';
      const isAdminInspect = pathname === '/v1/admin/inspect';
      if (
        method !== 'POST'
        || (!isAdminInspect && !isDynamic && pathname !== '/v1/skills/execute' && pathname !== '/v1/code/python')
      ) {
        writeJson(res, 404, { ok: false, code: 'SANDBOX_NOT_FOUND', message: 'Unknown sandbox endpoint' });
        return;
      }

      const bodyLimit = isAdminInspect
        ? Math.min(maxRequestBytes, DEFAULT_MAX_ADMIN_REQUEST_BYTES)
        : maxRequestBytes;
      const rawBody = await readBoundedBody(req, bodyLimit);
      const auth = verifier.verify({
        method,
        path: pathname,
        headers: req.headers,
        rawBody,
        requireSecret: isAdminInspect || isDynamic,
      });
      if (!auth.ok) {
        writeJson(res, auth.status, { ok: false, code: auth.code, message: auth.message });
        return;
      }

      let payload;
      const bodyText = rawBody.toString('utf8');
      if (isAdminInspect && !bodyText.trim()) {
        payload = {};
      } else {
        try {
          payload = JSON.parse(bodyText);
        } catch {
          writeJson(res, 400, { ok: false, code: 'SANDBOX_JSON_INVALID', message: 'Request body is not valid JSON' });
          return;
        }
      }

      if (isAdminInspect) {
        if (!isPlainObject(payload)) {
          writeJson(res, 400, {
            ok: false,
            code: 'SANDBOX_REQUEST_INVALID',
            message: 'Inspect request body must be a JSON object',
          });
          return;
        }
        for (const key of Object.keys(payload)) {
          if (key !== 'check') {
            writeJson(res, 400, {
              ok: false,
              code: 'SANDBOX_REQUEST_INVALID',
              message: `Unsupported inspect request field: ${key}`,
            });
            return;
          }
        }
        if (payload.check !== undefined && payload.check !== null && typeof payload.check !== 'boolean') {
          writeJson(res, 400, {
            ok: false,
            code: 'SANDBOX_REQUEST_INVALID',
            message: 'Field check must be a boolean',
          });
          return;
        }
        const report = await inspector.inspect({ check: payload.check === true });
        writeJson(res, 200, report);
        return;
      }

      if (isDynamic) {
        const result = await runner.executeDynamicCode(payload);
        writeJson(res, 200, result);
        return;
      }
      if (pathname === '/v1/code/python') {
        const result = await runner.executeWorkflowPython(payload);
        writeJson(res, 200, result);
        return;
      }

      const result = await runner.executeSkillScript(payload);
      writeJson(res, 200, result);
    } catch (err) {
      if (err instanceof BodyTooLargeError) {
        writeJson(res, 413, { ok: false, code: 'SANDBOX_PAYLOAD_TOO_LARGE', message: err.message });
        return;
      }
      if (err instanceof SandboxPackageError || err instanceof SandboxExecutionError) {
        writeJson(res, err.status || 400, { ok: false, code: err.code, message: err.message });
        return;
      }
      writeJson(res, 500, {
        ok: false,
        code: 'SANDBOX_INTERNAL_ERROR',
        message: 'Unexpected sandbox execution error',
      });
    }
  });

  return { server, runner, packageCache, verifier, inspector };
}

function isPlainObject(value) {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return false;
  const proto = Object.getPrototypeOf(value);
  return proto === Object.prototype || proto === null;
}

class BodyTooLargeError extends Error {}

function readBoundedBody(req, maxBytes) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    let failed = false;

    req.on('data', (chunk) => {
      if (failed) return;
      total += chunk.length;
      if (total > maxBytes) {
        failed = true;
        reject(new BodyTooLargeError(`Request body exceeds ${maxBytes} bytes`));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });

    req.on('end', () => {
      if (!failed) {
        resolve(Buffer.concat(chunks));
      }
    });

    req.on('error', (err) => {
      if (!failed) {
        failed = true;
        reject(err);
      }
    });
  });
}

function writeJson(res, status, body) {
  if (res.headersSent) return;
  const payload = Buffer.from(JSON.stringify(body), 'utf8');
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': String(payload.length),
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
  });
  res.end(payload);
}
