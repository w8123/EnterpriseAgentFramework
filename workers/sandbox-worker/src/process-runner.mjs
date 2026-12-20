import { isolatedProgram, supportsDynamicCode } from './dynamic-code.mjs';
import { prepareWorkspace } from './workspace.mjs';
import { spawn, spawnSync } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { PathValidationError, resolveInsideRoot, sanitizePortableRelativePath } from './path-safety.mjs';

const FORBIDDEN_ENV_KEYS = new Set([
  'PATH',
  'HOME',
  'USER',
  'LOGNAME',
  'SHELL',
  'TMPDIR',
  'TEMP',
  'TMP',
  'IFS',
  'ENV',
  'BASH_ENV',
  'CDPATH',
  'PYTHONPATH',
  'PYTHONHOME',
  'PYTHONSTARTUP',
  'PYTHONINSPECT',
  'NODE_OPTIONS',
  'NODE_PATH',
  'NODE_EXTRA_CA_CERTS',
]);

const ENV_KEY_PATTERN = /^[A-Z][A-Z0-9_]{0,63}$/;

const SKILL_PYTHON_BOOTSTRAP = [
  'import os, runpy, sys',
  'script_path = os.path.abspath(sys.argv[1])',
  'sys.argv = sys.argv[1:]',
  'sys.path.insert(0, os.path.dirname(script_path))',
  'runpy.run_path(script_path, run_name="__main__")',
].join('\n');

/**
 * Exact AST-validated Python runner compatible with RuntimePythonCodeSandbox.java (/v1/code/python).
 */
const WORKFLOW_PYTHON_RUNNER_SCRIPT = [
  'import ast, json, sys',
  'SAFE_MODULES = {',
  "  'json','math','re','datetime','collections','itertools','functools','statistics',",
  "  'decimal','fractions','random','hashlib','hmac','base64','string','textwrap',",
  "  'uuid','copy','heapq','bisect','typing','urllib.parse'",
  '}',
  'FORBIDDEN_NAMES = {',
  "  '__builtins__','__import__','__loader__','__spec__','eval','exec','compile',",
  "  'open','input','breakpoint','globals','locals','vars','getattr','setattr','delattr',",
  "  'memoryview','type','object'",
  '}',
  'FORBIDDEN_ATTRS = {',
  "  'gi_frame','gi_code','gi_yieldfrom','cr_frame','cr_code','cr_await',",
  "  'ag_frame','ag_code','ag_await','f_back','f_builtins','f_code',",
  "  'f_globals','f_locals','f_trace','tb_frame','tb_next','co_consts',",
  "  'co_code','co_names','co_varnames','func_globals','func_code',",
  "  'func_closure','im_func','im_self','im_class','mro','subclasses'",
  '}',
  'def emit(obj):',
  "  sys.stdout.buffer.write(json.dumps(obj, ensure_ascii=False).encode('utf-8'))",
  '  sys.stdout.buffer.flush()',
  'def validate_ast(code):',
  "  tree = ast.parse(code, mode='exec')",
  '  for node in ast.walk(tree):',
  '    if isinstance(node, ast.Import):',
  '      for alias in node.names:',
  '        if alias.name not in SAFE_MODULES:',
  "          raise PermissionError('Disallowed import: ' + alias.name)",
  '    elif isinstance(node, ast.ImportFrom):',
  "      mod = node.module or ''",
  '      if node.level or mod not in SAFE_MODULES:',
  "        raise PermissionError('Disallowed import: ' + mod)",
  '    elif isinstance(node, ast.Attribute):',
  "      if node.attr.startswith('_') or node.attr in FORBIDDEN_ATTRS:",
  "        raise PermissionError('Disallowed attribute access: ' + node.attr)",
  '    elif isinstance(node, ast.Name):',
  '      if node.id in FORBIDDEN_NAMES:',
  "        raise PermissionError('Disallowed identifier: ' + node.id)",
  '  return tree',
  'def apply_rlimits(timeout_sec, memory_mb):',
  '  try:',
  '    import resource',
  '    cpu = max(1, int(timeout_sec) + 1)',
  '    resource.setrlimit(resource.RLIMIT_CPU, (cpu, cpu))',
  '    mem = max(64, int(memory_mb)) * 1024 * 1024',
  '    resource.setrlimit(resource.RLIMIT_AS, (mem, mem))',
  '  except Exception:',
  '    pass',
  'def main_runner():',
  '  try:',
  "    payload = json.loads(sys.stdin.buffer.read().decode('utf-8'))",
  "    code = payload.get('code', '')",
  "    inputs = payload.get('inputs', {})",
  "    timeout_ms = int(payload.get('timeoutMs', 3000))",
  "    memory_mb = int(payload.get('memoryMb', 256))",
  '    apply_rlimits(timeout_ms / 1000.0, memory_mb)',
  '    tree = validate_ast(code)',
  '    logs = []',
  '    log_chars = [0]',
  '    def safe_print(*args, **kwargs):',
  '      if len(logs) >= 50 or log_chars[0] >= 10000:',
  '        return',
  "      line = ' '.join(a if isinstance(a, str) else json.dumps(a, ensure_ascii=False, default=str) for a in args)",
  '      if len(line) > 500:',
  "        line = line[:500] + '...'",
  '      log_chars[0] += len(line)',
  '      logs.append(line)',
  '    def safe_import(name, globals=None, locals=None, fromlist=(), level=0):',
  '      if level != 0 or name not in SAFE_MODULES:',
  "        raise PermissionError('Disallowed import: ' + str(name))",
  '      return __import__(name, globals, locals, fromlist, 0)',
  '    safe_builtins = {',
  "      'abs': abs, 'all': all, 'any': any, 'bool': bool, 'bytes': bytes, 'chr': chr,",
  "      'dict': dict, 'divmod': divmod, 'enumerate': enumerate, 'filter': filter, 'float': float,",
  "      'frozenset': frozenset, 'int': int, 'isinstance': isinstance, 'len': len, 'list': list,",
  "      'map': map, 'max': max, 'min': min, 'ord': ord, 'pow': pow, 'range': range,",
  "      'repr': repr, 'reversed': reversed, 'round': round, 'set': set, 'slice': slice,",
  "      'sorted': sorted, 'str': str, 'sum': sum, 'tuple': tuple, 'zip': zip,",
  "      'print': safe_print, '__import__': safe_import,",
  "      'Exception': Exception, 'ValueError': ValueError, 'TypeError': TypeError,",
  "      'KeyError': KeyError, 'IndexError': IndexError, 'ZeroDivisionError': ZeroDivisionError,",
  "      'RuntimeError': RuntimeError",
  '    }',
  "    ns = {'__builtins__': safe_builtins}",
  "    exec(compile(tree, '<workflow-python>', 'exec'), ns, ns)",
  "    fn = ns.get('main')",
  '    if not callable(fn):',
  "      emit({'ok': False, 'code': 'RUNTIME_GRAPH_CODE_MAIN_MISSING', 'message': 'Python 代码里需要定义 def main(inputs): ...'})",
  '      return',
  '    co = fn.__code__',
  '    arg_names = list(co.co_varnames[:co.co_argcount])',
  '    if len(arg_names) == 0:',
  '      res = fn()',
  "    elif len(arg_names) == 1 and (arg_names[0] == 'inputs' or (isinstance(inputs, dict) and arg_names[0] not in inputs)):",
  '      res = fn(inputs)',
  '    elif isinstance(inputs, dict):',
  '      kwargs = {k: inputs.get(k) for k in arg_names}',
  '      res = fn(**kwargs)',
  '    else:',
  '      res = fn(inputs)',
  "    emit({'ok': True, 'result': res, 'logs': logs})",
  '  except PermissionError as e:',
  "    emit({'ok': False, 'code': 'RUNTIME_GRAPH_CODE_SANDBOX_DENIED', 'message': 'Python 沙箱拒绝受限操作：' + str(e)})",
  '  except SyntaxError as e:',
  "    emit({'ok': False, 'code': 'RUNTIME_GRAPH_CODE_SYNTAX_ERROR', 'message': 'Python 语法错误：' + str(e)})",
  '  except Exception as e:',
  "    emit({'ok': False, 'code': 'RUNTIME_GRAPH_CODE_RUNTIME_ERROR', 'message': 'Python 执行出错：' + type(e).__name__ + ': ' + str(e)})",
  'main_runner()',
].join('\n');

export class SandboxExecutionError extends Error {
  constructor(code, message, status = 400) {
    super(message);
    this.name = 'SandboxExecutionError';
    this.code = code;
    this.status = status;
  }
}

export class SandboxProcessRunner {
  /**
   * @param {object} options
   * @param {import('./package-cache.mjs').SkillPackageCache} options.packageCache
   * @param {string} [options.workRoot]
   * @param {number} [options.maxConcurrency=8]
   * @param {number} [options.defaultTimeoutMs=15000]
   * @param {number} [options.maxTimeoutMs=60000]
   * @param {number} [options.maxOutputBytes=262144]
   * @param {number} [options.memoryLimitMb=256]
   * @param {string[]} [options.allowedRuntimes]
   * @param {string} [options.pythonExecutable]
   * @param {string} [options.shellExecutable]
   */
  constructor(options) {
    this.packageCache = options.packageCache;
    this.workRoot = path.resolve(options.workRoot || path.join(os.tmpdir(), 'reachai-sandbox-runs'));
    this.maxConcurrency = positiveInt(options.maxConcurrency, 8);
    this.defaultTimeoutMs = positiveInt(options.defaultTimeoutMs, 15_000);
    this.maxTimeoutMs = positiveInt(options.maxTimeoutMs, 60_000);
    this.maxOutputBytes = positiveInt(options.maxOutputBytes, 256 * 1024);
    this.memoryLimitMb = positiveInt(options.memoryLimitMb, 256);
    this.allowedRuntimes = new Set(
      (options.allowedRuntimes || ['python', 'node', 'shell']).map((r) => String(r).trim().toLowerCase()),
    );
    this.explicitProfile = typeof options.profile === 'string' ? options.profile.trim().toLowerCase() : '';
    this.configuredNodeModulesDir = typeof options.nodeModulesDir === 'string' && options.nodeModulesDir.trim()
      ? path.resolve(options.nodeModulesDir.trim())
      : '';
    this.dynamicCode = supportsDynamicCode(options.dynamicCode === true);
    this.activeExecutions = 0;
    this.pythonExecutable = detectPython(options.pythonExecutable);
    this.nodeExecutable = process.execPath;
    this.shellExecutable = detectShell(options.shellExecutable);
  }

  getProfile() {
    const raw = this.explicitProfile || String(process.env.REACHAI_SANDBOX_PROFILE || '').trim().toLowerCase();
    if (!raw) return 'base';
    return /^[a-z0-9][a-z0-9_-]{0,31}$/.test(raw) ? raw : 'base';
  }

  async resolveNodeModulesDir() {
    const candidates = [];
    if (this.configuredNodeModulesDir) {
      candidates.push(this.configuredNodeModulesDir);
    }
    const envDir = String(process.env.REACHAI_SANDBOX_NODE_MODULES || '').trim();
    if (envDir) {
      candidates.push(path.resolve(envDir));
    }
    if (process.platform !== 'win32') {
      candidates.push('/opt/reachai-node/node_modules');
    }
    for (const candidate of candidates) {
      const stat = await fs.stat(candidate).catch(() => null);
      if (stat && stat.isDirectory()) {
        return candidate;
      }
    }
    return null;
  }

  createIsolatedEnv({ workspaceDir, homeDir, tmpDir, customEnv, extraSystemEnv }) {
    return buildIsolatedEnv({ workspaceDir, homeDir, tmpDir, customEnv, extraSystemEnv });
  }

  buildNodeImportLoaderArgs(nodeModulesDir) {
    if (!nodeModulesDir) return [];
    const baseDir = path.basename(nodeModulesDir).toLowerCase() === 'node_modules'
      ? path.dirname(nodeModulesDir)
      : nodeModulesDir;
    const syntheticEntry = path.join(baseDir, '__reachai_sandbox_resolver__.mjs');
    const baseUrl = pathToFileURL(syntheticEntry).href;
    const hookSource = [
      "import { createRequire } from 'node:module';",
      "import { pathToFileURL } from 'node:url';",
      'let baseUrl = "";',
      'let fallbackReq = null;',
      'export function initialize(data) {',
      '  baseUrl = data && data.baseUrl ? data.baseUrl : "";',
      '  if (baseUrl) fallbackReq = createRequire(baseUrl);',
      '}',
      'export async function resolve(specifier, context, nextResolve) {',
      '  try {',
      '    return await nextResolve(specifier, context);',
      '  } catch (origErr) {',
      '    if (baseUrl && !/^(\\.|\\/|node:|[a-zA-Z][a-zA-Z0-9+.-]*:)/.test(specifier)) {',
      '      try {',
      '        return await nextResolve(specifier, { ...context, parentURL: baseUrl });',
      '      } catch {',
      '        if (fallbackReq) {',
      '          try {',
      '            return { url: pathToFileURL(fallbackReq.resolve(specifier)).href, shortCircuit: true };',
      '          } catch {}',
      '        }',
      '      }',
      '    }',
      '    throw origErr;',
      '  }',
      '}',
    ].join('\n');
    const hookDataUrl = `data:text/javascript,${encodeURIComponent(hookSource)}`;
    const bootstrapSource = `import { register } from 'node:module'; register(${JSON.stringify(hookDataUrl)}, { data: { baseUrl: ${JSON.stringify(baseUrl)} } });`;
    return ['--import', `data:text/javascript,${encodeURIComponent(bootstrapSource)}`];
  }

  health() {
    return {
      status: 'UP',
      profile: this.getProfile(),
      activeExecutions: this.activeExecutions,
      maxConcurrency: this.maxConcurrency,
      allowedRuntimes: [...this.allowedRuntimes],
      runtimes: {
        python: Boolean(this.pythonExecutable) && this.allowedRuntimes.has('python'),
        node: Boolean(this.nodeExecutable) && this.allowedRuntimes.has('node'),
        shell: Boolean(this.shellExecutable) && this.allowedRuntimes.has('shell'),
      },
    };
  }

  async executeSkillScript(request) {
    if (!request || typeof request !== 'object') {
      throw new SandboxExecutionError('SANDBOX_REQUEST_INVALID', 'Request body must be a JSON object');
    }
    let scriptPath;
    try {
      scriptPath = sanitizePortableRelativePath(request.scriptPath);
    } catch (err) {
      if (err instanceof PathValidationError) {
        throw new SandboxExecutionError('SANDBOX_SCRIPT_PATH_INVALID', err.message, 400);
      }
      throw err;
    }

    const runtime = this.resolveRuntime(scriptPath, request.runtime);
    const args = normalizeArgs(request.args);
    const stdinBuffer = normalizeStdin(request.stdin);
    const customEnv = normalizeEnv(request.env);
    const timeoutMs = clampTimeout(request.timeoutMs, this.defaultTimeoutMs, this.maxTimeoutMs);
    const maxOutputBytes = clampOutputBytes(request.maxOutputBytes, this.maxOutputBytes);

    const cachedFilesDir = await this.packageCache.ensureCached({
      packageSha256: request.packageSha256,
      contentTreeSha256: request.contentTreeSha256,
      files: request.files,
    });

    return this.withConcurrencyPermit(async () => {
      await fs.mkdir(this.workRoot, { recursive: true });
      const runDir = await fs.mkdtemp(path.join(this.workRoot, 'skill-run-'));
      const workspaceDir = path.join(runDir, 'workspace');
      const homeDir = path.join(runDir, 'home');
      const tmpDir = path.join(runDir, 'tmp');
      try {
        await Promise.all([
          this.packageCache.materializeToWorkspace(cachedFilesDir, workspaceDir),
          fs.mkdir(homeDir, { recursive: true, mode: 0o700 }),
          fs.mkdir(tmpDir, { recursive: true, mode: 0o700 }),
        ]);

        const resolvedScript = resolveInsideRoot(workspaceDir, scriptPath);
        const scriptStat = await fs.lstat(resolvedScript).catch(() => null);
        if (!scriptStat || !scriptStat.isFile() || scriptStat.isSymbolicLink()) {
          throw new SandboxExecutionError(
            'SANDBOX_SCRIPT_NOT_FOUND',
            `Script does not exist in verified Skill package: ${scriptPath}`,
            404,
          );
        }

        const nodeModulesDir = runtime === 'node' ? await this.resolveNodeModulesDir() : null;
        const { command, argv } = this.buildCommand(runtime, resolvedScript, args, nodeModulesDir);
        const env = buildIsolatedEnv({
          workspaceDir,
          homeDir,
          tmpDir,
          customEnv,
          extraSystemEnv: nodeModulesDir ? { NODE_PATH: nodeModulesDir } : undefined,
        });
        const workspace = request.workspace == null ? null : await prepareWorkspace(
          runDir, request.workspace, (code, message) => new SandboxExecutionError(code, message, 400),
        );
        if (workspace) Object.assign(env, workspace.env);
        const startedAt = Date.now();
        const outcome = await spawnIsolatedProcess({
          command,
          argv,
          cwd: workspaceDir,
          env,
          stdinBuffer,
          timeoutMs,
          maxOutputBytes,
        });

        const ok = !outcome.timedOut && outcome.exitCode === 0;
        return {
          ok,
          ...(ok && workspace ? { workspace: await workspace.collect() } : {}),
          runtime,
          scriptPath,
          exitCode: outcome.exitCode,
          signal: outcome.signal,
          timedOut: outcome.timedOut,
          durationMs: Math.max(0, Date.now() - startedAt),
          stdout: outcome.stdout,
          stderr: outcome.stderr,
          stdoutTruncated: outcome.stdoutTruncated,
          stderrTruncated: outcome.stderrTruncated,
        };
      } finally {
        await fs.rm(runDir, { recursive: true, force: true }).catch(() => undefined);
      }
    });
  }

  async executeDynamicCode(request) {
    if (!this.dynamicCode) {
      throw new SandboxExecutionError('SANDBOX_DYNAMIC_DISABLED', 'Isolated program execution is unavailable', 503);
    }
    const fields = new Set(['runtime', 'code', 'stdin', 'timeoutMs', 'maxOutputBytes', 'workspace']);
    if (!request || typeof request !== 'object' || Object.keys(request).some(key => !fields.has(key))
        || typeof request.code !== 'string' || !request.code.trim() || Buffer.byteLength(request.code) > 65536) {
      throw new SandboxExecutionError('SANDBOX_CODE_INVALID', 'Expected a program up to 64 KiB', 400);
    }
    const runtime = request.runtime;
    if (!['python', 'node'].includes(runtime) || !this.allowedRuntimes.has(runtime)) {
      throw new SandboxExecutionError('SANDBOX_RUNTIME_DISABLED', 'Language not enabled for code execution', 403);
    }
    const scriptPath = runtime === 'python' ? 'main.py' : 'main.js';
    const stdinBuffer = normalizeStdin(request.stdin);
    if (stdinBuffer.length > 262144) throw new SandboxExecutionError('SANDBOX_STDIN_TOO_LARGE', 'Input exceeds 256 KiB', 400);
    const timeoutMs = clampTimeout(request.timeoutMs, this.defaultTimeoutMs, this.maxTimeoutMs);
    const maxOutputBytes = clampOutputBytes(request.maxOutputBytes, this.maxOutputBytes);
    return this.withConcurrencyPermit(async () => {
      await fs.mkdir(this.workRoot, { recursive: true });
      const dir = await fs.mkdtemp(path.join(this.workRoot, 'program-'));
      try {
        const program = path.join(dir, scriptPath);
        await fs.writeFile(program, request.code, { flag: 'wx', mode: 0o400 });
        const workspace = request.workspace == null ? null : await prepareWorkspace(
          dir, request.workspace, (code, message) => new SandboxExecutionError(code, message, 400),
        );
        const start = Date.now();
        const result = await spawnIsolatedProcess({
          ...isolatedProgram({ runtime, program, workspace, memoryMb: this.memoryLimitMb, timeoutMs }),
          stdinBuffer, timeoutMs, maxOutputBytes,
        });
        const ok = result.exitCode === 0 && !result.timedOut;
        return {
          ...result, ok, runtime, scriptPath, durationMs: Date.now() - start,
          ...(ok && workspace ? { workspace: await workspace.collect() } : {}),
        };
      } finally {
        await fs.rm(dir, { recursive: true, force: true });
      }
    });
  }

  async executeWorkflowPython(request) {
    if (!this.pythonExecutable) {
      return {
        ok: false,
        code: 'RUNTIME_GRAPH_CODE_PYTHON_UNAVAILABLE',
        message: 'Python 3 runtime is not installed in this sandbox worker',
      };
    }
    if (!request || typeof request !== 'object' || typeof request.code !== 'string' || !request.code.trim()) {
      return {
        ok: false,
        code: 'RUNTIME_GRAPH_CODE_REQUIRED',
        message: '代码为空',
      };
    }
    const timeoutMs = clampTimeout(request.timeoutMs, 3_000, 30_000);
    const stdinPayload = Buffer.from(
      JSON.stringify({
        code: request.code,
        inputs: request.inputs ?? {},
        timeoutMs,
        memoryMb: this.memoryLimitMb,
      }),
      'utf8',
    );

    return this.withConcurrencyPermit(async () => {
      await fs.mkdir(this.workRoot, { recursive: true });
      const runDir = await fs.mkdtemp(path.join(this.workRoot, 'py-code-'));
      try {
        const outcome = await spawnIsolatedProcess({
          command: this.pythonExecutable,
          argv: ['-I', '-S', '-X', 'utf8', '-c', WORKFLOW_PYTHON_RUNNER_SCRIPT],
          cwd: runDir,
          env: buildIsolatedEnv({ workspaceDir: runDir, homeDir: runDir, tmpDir: runDir, customEnv: {} }),
          stdinBuffer: stdinPayload,
          timeoutMs,
          maxOutputBytes: 1024 * 1024 + 65_536,
        });

        if (outcome.timedOut) {
          return {
            ok: false,
            code: 'RUNTIME_GRAPH_CODE_TIMEOUT',
            message: `Python 代码运行超过时限（${timeoutMs}ms）`,
          };
        }
        if (outcome.stdoutTruncated) {
          return {
            ok: false,
            code: 'RUNTIME_GRAPH_CODE_OUTPUT_TOO_LARGE',
            message: 'Python 代码输出结果超过 1MB 上限',
          };
        }
        const trimmed = outcome.stdout.trim();
        if (!trimmed) {
          const errText = outcome.stderr.trim();
          return {
            ok: false,
            code: 'RUNTIME_GRAPH_CODE_RUNTIME_ERROR',
            message: errText ? `Python 执行异常：${errText}` : 'Python 沙箱未返回输出',
          };
        }
        try {
          return JSON.parse(trimmed);
        } catch {
          return {
            ok: false,
            code: 'RUNTIME_GRAPH_CODE_FAILED',
            message: 'Python 沙箱输出无法解析为 JSON',
          };
        }
      } finally {
        await fs.rm(runDir, { recursive: true, force: true }).catch(() => undefined);
      }
    });
  }

  resolveRuntime(scriptPath, requestedRuntime) {
    const ext = path.posix.extname(scriptPath).toLowerCase();
    const inferred = inferRuntimeFromExtension(ext);
    const runtime = requestedRuntime && String(requestedRuntime).trim().toLowerCase() !== 'auto'
      ? String(requestedRuntime).trim().toLowerCase()
      : inferred;

    if (!runtime) {
      throw new SandboxExecutionError(
        'SANDBOX_RUNTIME_UNSUPPORTED',
        `Unsupported script extension for sandbox execution: ${scriptPath}`,
        400,
      );
    }
    if (inferred && inferred !== runtime) {
      throw new SandboxExecutionError(
        'SANDBOX_RUNTIME_MISMATCH',
        `Requested runtime '${runtime}' does not match script extension '${ext}'`,
        400,
      );
    }
    if (!this.allowedRuntimes.has(runtime)) {
      throw new SandboxExecutionError(
        'SANDBOX_RUNTIME_DISABLED',
        `Script runtime '${runtime}' is disabled by sandbox policy`,
        403,
      );
    }
    if (runtime === 'python' && !this.pythonExecutable) {
      throw new SandboxExecutionError('SANDBOX_RUNTIME_UNAVAILABLE', 'Python 3 runtime is unavailable', 503);
    }
    if (runtime === 'node' && !this.nodeExecutable) {
      throw new SandboxExecutionError('SANDBOX_RUNTIME_UNAVAILABLE', 'Node.js runtime is unavailable', 503);
    }
    if (runtime === 'shell' && !this.shellExecutable) {
      throw new SandboxExecutionError('SANDBOX_RUNTIME_UNAVAILABLE', 'POSIX shell runtime is unavailable', 503);
    }
    return runtime;
  }

  buildCommand(runtime, resolvedScript, args, nodeModulesDir = null) {
    switch (runtime) {
      case 'python':
        return {
          command: this.pythonExecutable,
          argv: ['-I', '-X', 'utf8', '-c', SKILL_PYTHON_BOOTSTRAP, resolvedScript, ...args],
        };
      case 'node':
        return {
          command: this.nodeExecutable,
          argv: [
            `--max-old-space-size=${this.memoryLimitMb}`,
            '--disable-proto=delete',
            ...this.buildNodeImportLoaderArgs(nodeModulesDir),
            resolvedScript,
            ...args,
          ],
        };
      case 'shell':
        return {
          command: this.shellExecutable,
          argv: [resolvedScript, ...args],
        };
      default:
        throw new SandboxExecutionError('SANDBOX_RUNTIME_UNSUPPORTED', `Unsupported runtime: ${runtime}`, 400);
    }
  }

  async withConcurrencyPermit(task) {
    if (this.activeExecutions >= this.maxConcurrency) {
      throw new SandboxExecutionError(
        'SANDBOX_BUSY',
        `Sandbox worker reached max concurrency (${this.maxConcurrency})`,
        429,
      );
    }
    this.activeExecutions += 1;
    try {
      return await task();
    } finally {
      this.activeExecutions -= 1;
    }
  }
}

function inferRuntimeFromExtension(ext) {
  switch (ext) {
    case '.py':
      return 'python';
    case '.js':
    case '.mjs':
    case '.cjs':
      return 'node';
    case '.sh':
    case '.bash':
      return 'shell';
    default:
      return null;
  }
}

function normalizeArgs(rawArgs) {
  if (rawArgs === undefined || rawArgs === null) return [];
  if (!Array.isArray(rawArgs) || rawArgs.length > 64) {
    throw new SandboxExecutionError('SANDBOX_ARGS_INVALID', 'args must be an array of at most 64 items');
  }
  return rawArgs.map((item, idx) => {
    if (typeof item !== 'string' && typeof item !== 'number' && typeof item !== 'boolean') {
      throw new SandboxExecutionError('SANDBOX_ARGS_INVALID', `args[${idx}] must be a string, number, or boolean`);
    }
    const str = String(item);
    if (str.length > 8192 || str.includes('\x00')) {
      throw new SandboxExecutionError('SANDBOX_ARGS_INVALID', `args[${idx}] exceeds length limit or contains NUL`);
    }
    return str;
  });
}

function normalizeStdin(rawStdin) {
  if (rawStdin === undefined || rawStdin === null || rawStdin === '') {
    return Buffer.alloc(0);
  }
  if (typeof rawStdin !== 'string') {
    throw new SandboxExecutionError('SANDBOX_STDIN_INVALID', 'stdin must be a UTF-8 string');
  }
  const buf = Buffer.from(rawStdin, 'utf8');
  if (buf.length > 1024 * 1024) {
    throw new SandboxExecutionError('SANDBOX_STDIN_TOO_LARGE', 'stdin exceeds 1 MiB limit');
  }
  return buf;
}

function normalizeEnv(rawEnv) {
  if (rawEnv === undefined || rawEnv === null) return {};
  if (typeof rawEnv !== 'object' || Array.isArray(rawEnv)) {
    throw new SandboxExecutionError('SANDBOX_ENV_INVALID', 'env must be a key-value object');
  }
  const entries = Object.entries(rawEnv);
  if (entries.length > 32) {
    throw new SandboxExecutionError('SANDBOX_ENV_INVALID', 'env supports at most 32 variables');
  }
  const clean = {};
  for (const [key, value] of entries) {
    if (!ENV_KEY_PATTERN.test(key)) {
      throw new SandboxExecutionError('SANDBOX_ENV_INVALID', `Invalid environment variable name: ${key}`);
    }
    if (FORBIDDEN_ENV_KEYS.has(key) || key.startsWith('LD_') || key.startsWith('DYLD_') || key.startsWith('REACHAI_')) {
      throw new SandboxExecutionError('SANDBOX_ENV_FORBIDDEN', `Protected environment variable cannot be overridden: ${key}`);
    }
    const text = String(value ?? '');
    if (text.length > 8192 || text.includes('\x00')) {
      throw new SandboxExecutionError('SANDBOX_ENV_INVALID', `Environment variable ${key} value is invalid`);
    }
    clean[key] = text;
  }
  return clean;
}

function buildIsolatedEnv({ workspaceDir, homeDir, tmpDir, customEnv, extraSystemEnv }) {
  const safePath = process.platform === 'win32'
    ? buildWindowsMinimalPath()
    : '/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin';
  const env = {
    ...customEnv,
    ...(extraSystemEnv || {}),
    PATH: safePath,
    HOME: homeDir,
    TMPDIR: tmpDir,
    TEMP: tmpDir,
    TMP: tmpDir,
    LANG: 'C.UTF-8',
    LC_ALL: 'C.UTF-8',
    NO_COLOR: '1',
    PYTHONUTF8: '1',
    PYTHONIOENCODING: 'utf-8',
    PYTHONDONTWRITEBYTECODE: '1',
    REACHAI_SANDBOX: '1',
    REACHAI_SKILL_WORKSPACE: workspaceDir,
  };
  if (process.platform === 'win32') {
    const sysRoot = process.env.SystemRoot || process.env.SYSTEMROOT;
    if (sysRoot) env.SYSTEMROOT = sysRoot;
  }
  return env;
}

function buildWindowsMinimalPath() {
  const dirs = new Set([path.dirname(process.execPath)]);
  const raw = process.env.PATH || process.env.Path || '';
  for (const segment of raw.split(path.delimiter)) {
    const trimmed = segment.trim();
    if (!trimmed) continue;
    if (/python|git|system32|windows/i.test(trimmed)) {
      dirs.add(trimmed);
    }
  }
  return [...dirs].join(path.delimiter);
}

function spawnIsolatedProcess({ command, argv, cwd, env, stdinBuffer, timeoutMs, maxOutputBytes }) {
  return new Promise((resolve, reject) => {
    const isPosix = process.platform !== 'win32';
    let child;
    try {
      if (!path.isAbsolute(command)) throw new Error('Sandbox runtime must have an absolute path');
      child = spawn(command, argv, {
        shell: false,
        cwd,
        env,
        detached: isPosix,
        stdio: ['pipe', 'pipe', 'pipe'],
        windowsHide: true,
      });
    } catch (err) {
      reject(new SandboxExecutionError('SANDBOX_SPAWN_FAILED', `Failed to spawn sandbox runtime: ${err.message}`, 503));
      return;
    }

    const stdoutChunks = [];
    const stderrChunks = [];
    let stdoutBytes = 0;
    let stderrBytes = 0;
    let stdoutTruncated = false;
    let stderrTruncated = false;
    let timedOut = false;
    let settled = false;

    const timer = setTimeout(() => {
      timedOut = true;
      terminateProcessTree(child.pid, isPosix);
    }, timeoutMs);

    child.stdout.on('data', (chunk) => {
      if (stdoutBytes < maxOutputBytes) {
        const remaining = maxOutputBytes - stdoutBytes;
        if (chunk.length <= remaining) {
          stdoutChunks.push(chunk);
          stdoutBytes += chunk.length;
        } else {
          stdoutChunks.push(chunk.subarray(0, remaining));
          stdoutBytes = maxOutputBytes;
          stdoutTruncated = true;
        }
      } else {
        stdoutTruncated = true;
      }
    });

    child.stderr.on('data', (chunk) => {
      if (stderrBytes < maxOutputBytes) {
        const remaining = maxOutputBytes - stderrBytes;
        if (chunk.length <= remaining) {
          stderrChunks.push(chunk);
          stderrBytes += chunk.length;
        } else {
          stderrChunks.push(chunk.subarray(0, remaining));
          stderrBytes = maxOutputBytes;
          stderrTruncated = true;
        }
      } else {
        stderrTruncated = true;
      }
    });

    child.on('error', (err) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      reject(new SandboxExecutionError('SANDBOX_SPAWN_FAILED', `Sandbox process error: ${err.message}`, 503));
    });

    child.on('close', (exitCode, signal) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      if (isPosix && child.pid) {
        try {
          process.kill(-child.pid, 'SIGKILL');
        } catch {
          // Process group already exited.
        }
      }
      resolve({
        exitCode: timedOut ? null : exitCode,
        signal: signal || null,
        timedOut,
        stdout: Buffer.concat(stdoutChunks).toString('utf8'),
        stderr: Buffer.concat(stderrChunks).toString('utf8'),
        stdoutTruncated,
        stderrTruncated,
      });
    });

    child.stdin.on('error', () => {
      // Child may exit before consuming stdin.
    });
    if (stdinBuffer && stdinBuffer.length > 0) {
      child.stdin.end(stdinBuffer);
    } else {
      child.stdin.end();
    }
  });
}

function terminateProcessTree(pid, isPosix) {
  if (!pid) return;
  if (isPosix) {
    try {
      process.kill(-pid, 'SIGKILL');
      return;
    } catch {
      // Fall back to direct kill.
    }
    try {
      process.kill(pid, 'SIGKILL');
    } catch {
      // Already exited.
    }
    return;
  }
  try {
    spawnSync('taskkill', ['/PID', String(pid), '/T', '/F'], { stdio: 'ignore', windowsHide: true, timeout: 2_000 });
  } catch {
    try {
      process.kill(pid, 'SIGKILL');
    } catch {
      // Already exited.
    }
  }
}

function detectPython(configured) {
  const candidates = configured ? [configured] : ['python3', 'python'];
  for (const candidate of candidates) {
    try {
      // The isolated child has a different PATH. Preserve the interpreter and its virtual environment.
      const res = spawnSync(candidate, ['-I', '-S', '-X', 'utf8', '-c',
        'import sys; assert sys.version_info[0] >= 3; print(sys.executable)'], {
        timeout: 2_000,
        windowsHide: true,
        stdio: ['ignore', 'pipe', 'ignore'],
        encoding: 'utf8',
      });
      const executable = res.stdout?.trim();
      if (res.status === 0 && executable && path.isAbsolute(executable)) return executable;
    } catch {
      // Try next candidate.
    }
  }
  return null;
}

function detectShell(configured) {
  const candidates = configured
    ? [configured]
    : process.platform === 'win32'
      ? ['C:\\Program Files\\Git\\bin\\bash.exe', 'bash']
      : ['/bin/bash', '/bin/sh'];
  // Resolve names once in the worker's startup environment. Never look up a shell in a job's cwd.
  const searchDirs = (process.env.PATH || process.env.Path || '').split(path.delimiter).filter(path.isAbsolute);
  const executables = candidates.flatMap((candidate) => {
    if (path.isAbsolute(candidate)) return [candidate];
    if (path.basename(candidate) !== candidate) return [];
    const name = process.platform === 'win32' && !path.extname(candidate) ? candidate + '.exe' : candidate;
    return searchDirs.map((dir) => path.join(dir, name));
  });
  for (const candidate of executables) {
    try {
      const res = spawnSync(candidate, ['-c', 'exit 0'], {
        timeout: 2_000,
        windowsHide: true,
        stdio: 'ignore',
      });
      if (res.status === 0) {
        return candidate;
      }
    } catch {
      // Try next candidate.
    }
  }
  return null;
}

function clampTimeout(requested, defaultTimeoutMs, maxTimeoutMs) {
  const numeric = Number(requested);
  if (!Number.isFinite(numeric) || numeric <= 0) {
    return defaultTimeoutMs;
  }
  return Math.max(100, Math.min(maxTimeoutMs, Math.trunc(numeric)));
}

function clampOutputBytes(requested, maxConfigured) {
  const numeric = Number(requested);
  if (!Number.isFinite(numeric) || numeric <= 0) {
    return maxConfigured;
  }
  return Math.max(1024, Math.min(maxConfigured, Math.trunc(numeric)));
}

function positiveInt(value, fallback) {
  return Number.isInteger(value) && value > 0 ? value : fallback;
}
