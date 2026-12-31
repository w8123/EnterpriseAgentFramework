import { spawn } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { COMPONENT_CATALOG, OFFICE_COMPONENT_IDS } from './catalog.mjs';

const PROBE_MARKER = '__REACHAI_PROBE_JSON__:';
const DEFAULT_CACHE_TTL_MS = 15_000;
const DEFAULT_PROBE_TIMEOUT_MS = 8_000;
const DEFAULT_PROBE_MAX_OUTPUT_BYTES = 32 * 1024;

const DEFAULT_SYSTEM_BINARIES = Object.freeze({
  libreoffice: Object.freeze(['soffice', 'libreoffice']),
  ffmpeg: Object.freeze(['ffmpeg']),
  chromium: Object.freeze(['chromium', 'chromium-browser', 'google-chrome-stable', 'google-chrome']),
  tesseract: Object.freeze(['tesseract']),
  dpkgQuery: Object.freeze(['dpkg-query']),
  fcList: Object.freeze(['fc-list']),
});

const DEFAULT_FONT_DIRS = Object.freeze([
  '/usr/share/fonts/opentype/noto',
  '/usr/share/fonts/truetype/noto',
  '/usr/share/fonts/noto-cjk',
  '/usr/share/fonts',
]);

const pythonProbes = COMPONENT_CATALOG.filter((item) => item.kind === 'python')
  .map((item) => [item.id, item.pythonImports, item.pythonDistNames, Boolean(item.anyImportMode)]);
const nodeProbes = COMPONENT_CATALOG.filter((item) => item.kind === 'node')
  .map((item) => [item.id, item.nodeModule]);

const PYTHON_BATCH_PROBE_SCRIPT = [
  'import importlib, importlib.metadata as md, json, os, platform, sys',
  'tmp = os.environ.get("TMPDIR") or os.environ.get("TEMP") or "."',
  'os.environ.setdefault("MPLCONFIGDIR", tmp)',
  'os.environ.setdefault("OPENBLAS_NUM_THREADS", "1")',
  'os.environ.setdefault("OMP_NUM_THREADS", "1")',
  'SPECS = json.loads(' + JSON.stringify(JSON.stringify(pythonProbes)) + ')',
  'results = {}',
  'for comp_id, mod_names, dist_names, any_mode in SPECS:',
  '  loaded = None',
  '  if any_mode:',
  '    for m in mod_names:',
  '      try:',
  '        loaded = importlib.import_module(m)',
  '        break',
  '      except Exception:',
  '        pass',
  '  else:',
  '    try:',
  '      for m in mod_names:',
  '        mod = importlib.import_module(m)',
  '        if loaded is None:',
  '          loaded = mod',
  '    except Exception:',
  '      loaded = None',
  '  if loaded is None:',
  '    results[comp_id] = {"available": False, "version": ""}',
  '    continue',
  '  ver = ""',
  '  for dist in dist_names:',
  '    try:',
  '      ver = md.version(dist)',
  '      if ver:',
  '        break',
  '    except Exception:',
  '      pass',
  '  if not ver:',
  '    ver = str(getattr(loaded, "__version__", "") or getattr(loaded, "VersionBind", "") or "installed")',
  '  results[comp_id] = {"available": True, "version": ver.strip()}',
  'payload = {"pythonVersion": platform.python_version(), "packages": results}',
  `sys.stdout.write("\\n${PROBE_MARKER}" + json.dumps(payload, ensure_ascii=False) + "\\n")`,
  'sys.stdout.flush()',
].join('\n');

const NODE_BATCH_PROBE_SCRIPT = [
  "import fs from 'node:fs';",
  "import path from 'node:path';",
  "import { fileURLToPath } from 'node:url';",
  "import { createRequire } from 'node:module';",
  'const req = createRequire(import.meta.url);',
  'const PACKAGES = ' + JSON.stringify(nodeProbes) + ';',
  'function findVersionFromResolvedFile(entryPath, pkgName) {',
  '  let dir = path.dirname(entryPath);',
  '  for (let i = 0; i < 8; i += 1) {',
  "    const candidate = path.join(dir, 'package.json');",
  '    if (fs.existsSync(candidate)) {',
  "      const parsed = JSON.parse(fs.readFileSync(candidate, 'utf8'));",
  '      if (parsed && (!parsed.name || parsed.name === pkgName) && parsed.version) {',
  '        return String(parsed.version).trim();',
  '      }',
  '    }',
  '    const parent = path.dirname(dir);',
  '    if (parent === dir) break;',
  '    dir = parent;',
  '  }',
  "  return '';",
  '}',
  'function readPackageVersion(pkgName) {',
  '  try {',
  '    if (typeof import.meta.resolve === "function") {',
  '      const resolvedUrl = import.meta.resolve(pkgName);',
  '      if (resolvedUrl && resolvedUrl.startsWith("file:")) {',
  '        const ver = findVersionFromResolvedFile(fileURLToPath(resolvedUrl), pkgName);',
  '        if (ver) return ver;',
  '      }',
  '    }',
  '  } catch {}',
  '  try {',
  '    const ver = findVersionFromResolvedFile(req.resolve(pkgName), pkgName);',
  '    if (ver) return ver;',
  '  } catch {}',
  "  return 'installed';",
  '}',
  'const results = {};',
  'for (const [id, pkg] of PACKAGES) {',
  '  try {',
  '    await import(pkg);',
  '    results[id] = { available: true, version: readPackageVersion(pkg) };',
  '  } catch {',
  "    results[id] = { available: false, version: '' };",
  '  }',
  '}',
  'const payload = { nodeVersion: process.versions.node, packages: results };',
  `process.stdout.write('\\n${PROBE_MARKER}' + JSON.stringify(payload) + '\\n');`,
].join('\n');

export class SandboxInspector {
  /**
   * @param {object} options
   * @param {import('./process-runner.mjs').SandboxProcessRunner} options.runner
   * @param {import('./package-cache.mjs').SkillPackageCache} options.packageCache
   * @param {import('./auth.mjs').SandboxRequestVerifier} options.verifier
   * @param {number} [options.cacheTtlMs=15000]
   * @param {number} [options.probeTimeoutMs=8000]
   * @param {number} [options.maxOutputBytes=32768]
   * @param {() => number} [options.clock]
   * @param {Record<string, string[]>} [options.systemBinaries]
   * @param {string[]} [options.fontDirs]
   */
  constructor(options) {
    this.runner = options.runner;
    this.packageCache = options.packageCache;
    this.verifier = options.verifier;
    this.cacheTtlMs = Number.isInteger(options.cacheTtlMs) && options.cacheTtlMs >= 0
      ? options.cacheTtlMs
      : DEFAULT_CACHE_TTL_MS;
    this.probeTimeoutMs = Number.isInteger(options.probeTimeoutMs) && options.probeTimeoutMs > 0
      ? options.probeTimeoutMs
      : DEFAULT_PROBE_TIMEOUT_MS;
    this.maxOutputBytes = Number.isInteger(options.maxOutputBytes) && options.maxOutputBytes >= 256
      ? options.maxOutputBytes
      : DEFAULT_PROBE_MAX_OUTPUT_BYTES;
    this.clock = typeof options.clock === 'function' ? options.clock : () => Date.now();
    this.systemBinaries = {
      ...DEFAULT_SYSTEM_BINARIES,
      ...(options.systemBinaries || {}),
    };
    this.fontDirs = Array.isArray(options.fontDirs) ? [...options.fontDirs] : [...DEFAULT_FONT_DIRS];

    this.probeSeq = 0;
    this.probeCount = 0;
    /** @type {null | { seq: number, probedAt: number, components: object[], baseChecks: object[] }} */
    this.cachedSnapshot = null;
    /** @type {null | Promise<{ seq: number, probedAt: number, components: object[], baseChecks: object[] }>} */
    this.inflightProbe = null;
  }

  /**
   * Performs cached or forced non-blocking self-inspection.
   *
   * @param {{ check?: boolean }} [options]
   */
  async inspect(options = {}) {
    const forceCheck = options?.check === true;
    const now = this.clock();

    if (!forceCheck && this.cachedSnapshot && this.cacheTtlMs > 0) {
      const age = now - this.cachedSnapshot.probedAt;
      if (age >= 0 && age < this.cacheTtlMs) {
        return this.composeResponse(this.cachedSnapshot);
      }
    }

    if (!forceCheck && this.inflightProbe) {
      const snapshot = await this.inflightProbe;
      return this.composeResponse(snapshot);
    }

    const seq = ++this.probeSeq;
    const probePromise = this.executeFreshProbe(seq);
    if (!forceCheck) {
      this.inflightProbe = probePromise;
    }

    try {
      const snapshot = await probePromise;
      if (!this.cachedSnapshot || snapshot.seq >= this.cachedSnapshot.seq) {
        this.cachedSnapshot = snapshot;
      }
      return this.composeResponse(snapshot);
    } finally {
      if (this.inflightProbe === probePromise) {
        this.inflightProbe = null;
      }
    }
  }

  composeResponse(snapshot) {
    const profile = this.runner.getProfile();
    const activeExecutions = this.runner.activeExecutions;
    const maxConcurrency = this.runner.maxConcurrency;
    const allowedRuntimes = [...this.runner.allowedRuntimes];

    const checks = [
      ...snapshot.baseChecks,
      {
        name: '并发执行水位',
        ok: activeExecutions < maxConcurrency,
        message: activeExecutions < maxConcurrency
          ? `当前活跃执行 ${activeExecutions} / ${maxConcurrency}`
          : `并发槽位已满（${activeExecutions} / ${maxConcurrency}）`,
      },
    ];

    return {
      status: 'UP',
      profile,
      activeExecutions,
      maxConcurrency,
      dynamicCode: this.runner.dynamicCode === true,
      maxTimeoutMs: this.runner.maxTimeoutMs,
      maxOutputBytes: this.runner.maxOutputBytes,
      allowedRuntimes,
      components: snapshot.components.map((item) => ({ ...item })),
      checks,
    };
  }

  async executeFreshProbe(seq) {
    this.probeCount += 1;
    const workspaceCheckPromise = this.probeWorkspaceDirectories();
    const scratchBase = await this.createProbeScratchRoot();

    try {
      const nodeModulesDir = await this.runner.resolveNodeModulesDir();
      const [
        workspaceCheck,
        pythonResult,
        nodeResult,
        shellResult,
        libreofficeResult,
        ffmpegResult,
        chromiumResult,
        tesseractResult,
        notoCjkResult,
      ] = await Promise.all([
        workspaceCheckPromise,
        this.probePythonRuntimeAndPackages(scratchBase),
        this.probeNodeRuntimeAndPackages(scratchBase, nodeModulesDir),
        this.probeShellRuntime(scratchBase),
        this.probeVersionedBinary(
          this.systemBinaries.libreoffice,
          ['--headless', '--version'],
          scratchBase,
          extractLibreOfficeVersion,
        ),
        this.probeVersionedBinary(
          this.systemBinaries.ffmpeg,
          ['-version'],
          scratchBase,
          extractFfmpegVersion,
        ),
        this.probeVersionedBinary(
          this.systemBinaries.chromium,
          ['--version'],
          scratchBase,
          extractChromiumVersion,
        ),
        this.probeVersionedBinary(
          this.systemBinaries.tesseract,
          ['--version'],
          scratchBase,
          extractTesseractVersion,
        ),
        this.probeNotoCjk(scratchBase),
      ]);

      const allowed = this.runner.allowedRuntimes;
      const detectedMap = new Map();

      const pythonRuntimeOk = pythonResult.available && allowed.has('python');
      detectedMap.set('python', {
        available: pythonRuntimeOk,
        version: pythonRuntimeOk ? pythonResult.version : '',
      });

      const nodeRuntimeOk = nodeResult.available && allowed.has('node');
      detectedMap.set('node', {
        available: nodeRuntimeOk,
        version: nodeRuntimeOk ? nodeResult.version : '',
      });

      const shellRuntimeOk = shellResult.available && allowed.has('shell');
      detectedMap.set('shell', {
        available: shellRuntimeOk,
        version: shellRuntimeOk ? shellResult.version : '',
      });

      for (const [compId, info] of Object.entries(pythonResult.packages)) {
        const ok = pythonRuntimeOk && Boolean(info?.available);
        detectedMap.set(compId, {
          available: ok,
          version: ok ? String(info.version || 'installed') : '',
        });
      }

      for (const [compId, info] of Object.entries(nodeResult.packages)) {
        const ok = nodeRuntimeOk && Boolean(info?.available);
        detectedMap.set(compId, {
          available: ok,
          version: ok ? String(info.version || 'installed') : '',
        });
      }

      detectedMap.set('libreoffice', libreofficeResult);
      detectedMap.set('ffmpeg', ffmpegResult);
      detectedMap.set('chromium', chromiumResult);
      detectedMap.set('tesseract', tesseractResult);
      detectedMap.set('noto-cjk', notoCjkResult);

      const components = COMPONENT_CATALOG.map((spec) => {
        const detected = detectedMap.get(spec.id);
        const available = Boolean(detected?.available);
        return {
          id: spec.id,
          name: spec.name,
          kind: spec.kind,
          version: available ? String(detected?.version || 'installed') : '',
          available,
          description: spec.description,
        };
      });

      const baseChecks = this.buildBaseChecks({
        workspaceCheck,
        components,
        pythonResult,
        nodeResult,
        shellResult,
      });

      return {
        seq,
        probedAt: this.clock(),
        components,
        baseChecks,
      };
    } finally {
      if (scratchBase) {
        await fs.rm(scratchBase, { recursive: true, force: true }).catch(() => undefined);
      }
    }
  }

  buildBaseChecks({ workspaceCheck, components, pythonResult, nodeResult, shellResult }) {
    const checks = [];
    const hasSecret = Boolean(this.verifier?.sharedSecret);
    checks.push({
      name: 'HMAC 签名鉴权',
      ok: hasSecret,
      message: hasSecret
        ? '已启用 REACHAI_SANDBOX_V1 请求签名与防重放校验'
        : '未配置 REACHAI_SANDBOX_SECRET 共享密钥',
    });

    checks.push(workspaceCheck);

    const allowedList = [...this.runner.allowedRuntimes];
    const runtimeAvailability = {
      python: pythonResult.available,
      node: nodeResult.available,
      shell: shellResult.available,
    };
    const missingRuntimes = allowedList.filter((rt) => !runtimeAvailability[rt]);
    if (allowedList.length === 0) {
      checks.push({
        name: '语言运行时',
        ok: false,
        message: '未启用任何脚本语言运行时（allowedRuntimes 为空）',
      });
    } else if (missingRuntimes.length > 0) {
      checks.push({
        name: '语言运行时',
        ok: false,
        message: `已启用运行时不可用：${missingRuntimes.join(', ')}`,
      });
    } else {
      checks.push({
        name: '语言运行时',
        ok: true,
        message: `已启用运行时均可正常启动（${allowedList.join(', ')}）`,
      });
    }

    const profile = this.runner.getProfile();
    if (profile === 'office') {
      const byId = new Map(components.map((c) => [c.id, c]));
      const missingOffice = OFFICE_COMPONENT_IDS.filter((id) => !byId.get(id)?.available);
      checks.push({
        name: 'Office 组件套件',
        ok: missingOffice.length === 0,
        message: missingOffice.length === 0
          ? 'Office 文档读写与中文字体组件均已就绪'
          : `镜像标记为 office，但以下组件不可用：${missingOffice.join(', ')}`,
      });
    } else if (profile === 'full') {
      const byId = new Map(components.map((c) => [c.id, c]));
      const expectedFullIds = COMPONENT_CATALOG
        .filter((spec) => {
          if (spec.kind === 'language') return this.runner.allowedRuntimes.has(spec.id);
          if (spec.kind === 'python') return this.runner.allowedRuntimes.has('python');
          if (spec.kind === 'node') return this.runner.allowedRuntimes.has('node');
          return true;
        })
        .map((spec) => spec.id);
      const missingFull = expectedFullIds.filter((id) => !byId.get(id)?.available);
      checks.push({
        name: '全量组件套件',
        ok: missingFull.length === 0,
        message: missingFull.length === 0
          ? `全量预置组件（${expectedFullIds.length} 项）均已就绪`
          : `镜像标记为 full，但以下组件不可用：${missingFull.join(', ')}`,
      });
    }

    if (this.runner.dynamicCodeRequested === true) {
      checks.push({
        name: '独立代码隔离 (bwrap)',
        ok: this.runner.dynamicCode === true,
        message: this.runner.dynamicCode === true
          ? 'Linux 命名空间与 prlimit 进程隔离探测通过'
          : '已配置开启独立代码执行，但当前容器或宿主环境不支持非特权 Linux 用户命名空间 / bubblewrap，已安全降级为关闭',
      });
    }

    return checks;
  }

  async probeWorkspaceDirectories() {
    try {
      await fs.mkdir(this.runner.workRoot, { recursive: true });
      await fs.mkdir(this.packageCache.cacheRoot, { recursive: true });

      const workProbeFile = path.join(this.runner.workRoot, `.inspect-probe-${crypto.randomUUID()}`);
      const cacheProbeFile = path.join(this.packageCache.cacheRoot, `.inspect-probe-${crypto.randomUUID()}`);
      try {
        await Promise.all([
          fs.writeFile(workProbeFile, 'ok', 'utf8'),
          fs.writeFile(cacheProbeFile, 'ok', 'utf8'),
        ]);
        const [w, c] = await Promise.all([
          fs.readFile(workProbeFile, 'utf8'),
          fs.readFile(cacheProbeFile, 'utf8'),
        ]);
        if (w !== 'ok' || c !== 'ok') {
          return {
            name: '隔离工作目录',
            ok: false,
            message: '隔离运行目录或包缓存目录回读校验失败',
          };
        }
      } finally {
        await Promise.all([
          fs.rm(workProbeFile, { force: true }).catch(() => undefined),
          fs.rm(cacheProbeFile, { force: true }).catch(() => undefined),
        ]);
      }
      return {
        name: '隔离工作目录',
        ok: true,
        message: '临时运行目录与包缓存目录读写正常',
      };
    } catch (err) {
      return {
        name: '隔离工作目录',
        ok: false,
        message: `隔离目录读写异常：${err?.code || err?.message || 'unknown'}`,
      };
    }
  }

  async createProbeScratchRoot() {
    for (const candidateBase of [this.runner.workRoot, os.tmpdir()]) {
      try {
        await fs.mkdir(candidateBase, { recursive: true });
        return await fs.mkdtemp(path.join(candidateBase, 'inspect-probe-'));
      } catch {
        // Fallback to os.tmpdir() if workRoot is broken.
      }
    }
    return null;
  }

  buildProbeEnv(scratchDir, extraEnv = {}) {
    const dir = scratchDir || os.tmpdir();
    return this.runner.createIsolatedEnv({
      workspaceDir: dir,
      homeDir: dir,
      tmpDir: dir,
      customEnv: {},
      extraSystemEnv: {
        PIP_NO_INDEX: '1',
        PIP_DISABLE_PIP_VERSION_CHECK: '1',
        NPM_CONFIG_OFFLINE: 'true',
        NO_PROXY: '*',
        HTTP_PROXY: '',
        HTTPS_PROXY: '',
        ...extraEnv,
      },
    });
  }

  async probePythonRuntimeAndPackages(scratchBase) {
    if (!this.runner.pythonExecutable) {
      return { available: false, version: '', packages: {} };
    }
    const probeDir = scratchBase ? path.join(scratchBase, 'py') : os.tmpdir();
    if (scratchBase) {
      await fs.mkdir(probeDir, { recursive: true }).catch(() => undefined);
    }
    const res = await this.runBoundedCommand({
      command: this.runner.pythonExecutable,
      argv: ['-I', '-X', 'utf8', '-c', PYTHON_BATCH_PROBE_SCRIPT],
      cwd: probeDir,
      env: this.buildProbeEnv(probeDir),
    });
    if (!res.ok) {
      return { available: false, version: '', packages: {} };
    }
    const parsed = parseProbeMarkerJson(res.stdout);
    if (!parsed || typeof parsed.pythonVersion !== 'string' || !parsed.pythonVersion.trim()) {
      return { available: false, version: '', packages: {} };
    }
    return {
      available: true,
      version: parsed.pythonVersion.trim(),
      packages: parsed.packages && typeof parsed.packages === 'object' ? parsed.packages : {},
    };
  }

  async probeNodeRuntimeAndPackages(scratchBase, nodeModulesDir) {
    if (!this.runner.nodeExecutable) {
      return { available: false, version: '', packages: {} };
    }
    if (!scratchBase) {
      const res = await this.runBoundedCommand({
        command: this.runner.nodeExecutable,
        argv: ['--disable-proto=delete', '-e', 'process.stdout.write(process.versions.node)'],
        cwd: os.tmpdir(),
        env: this.buildProbeEnv(os.tmpdir(), nodeModulesDir ? { NODE_PATH: nodeModulesDir } : {}),
      });
      return {
        available: res.ok && Boolean(res.stdout.trim()),
        version: res.ok ? res.stdout.trim() : '',
        packages: {},
      };
    }

    const nodeProbeRoot = path.join(scratchBase, 'node');
    const workspaceDir = path.join(nodeProbeRoot, 'workspace');
    await fs.mkdir(workspaceDir, { recursive: true });
    const scriptFile = path.join(workspaceDir, 'probe.mjs');
    await fs.writeFile(scriptFile, NODE_BATCH_PROBE_SCRIPT, 'utf8');

    const loaderArgs = this.runner.buildNodeImportLoaderArgs(nodeModulesDir);
    const res = await this.runBoundedCommand({
      command: this.runner.nodeExecutable,
      argv: ['--disable-proto=delete', ...loaderArgs, scriptFile],
      cwd: workspaceDir,
      env: this.buildProbeEnv(nodeProbeRoot, nodeModulesDir ? { NODE_PATH: nodeModulesDir } : {}),
    });
    if (!res.ok) {
      return { available: false, version: '', packages: {} };
    }
    const parsed = parseProbeMarkerJson(res.stdout);
    if (!parsed || typeof parsed.nodeVersion !== 'string' || !parsed.nodeVersion.trim()) {
      return { available: false, version: '', packages: {} };
    }
    return {
      available: true,
      version: parsed.nodeVersion.trim(),
      packages: parsed.packages && typeof parsed.packages === 'object' ? parsed.packages : {},
    };
  }

  async probeShellRuntime(scratchBase) {
    if (!this.runner.shellExecutable) {
      return { available: false, version: '' };
    }
    const cwd = scratchBase || os.tmpdir();
    const res = await this.runBoundedCommand({
      command: this.runner.shellExecutable,
      argv: ['-c', 'printf "%s" "${BASH_VERSION:-posix}"'],
      cwd,
      env: this.buildProbeEnv(cwd),
    });
    if (!res.ok) {
      return { available: false, version: '' };
    }
    const raw = res.stdout.trim();
    const bashMatch = /^([0-9]+\.[0-9]+(?:\.[0-9]+)?)/.exec(raw);
    return {
      available: true,
      version: bashMatch ? bashMatch[1] : (raw || 'posix'),
    };
  }

  async probeVersionedBinary(candidates, argv, scratchBase, parser) {
    const cwd = scratchBase || os.tmpdir();
    const env = this.buildProbeEnv(cwd, {
      XDG_CONFIG_HOME: cwd,
      XDG_CACHE_HOME: cwd,
    });
    for (const candidate of candidates || []) {
      if (!candidate) continue;
      const command = Array.isArray(candidate) ? candidate[0] : candidate;
      const prefixArgs = Array.isArray(candidate) ? candidate.slice(1) : [];
      if (!command) continue;
      const res = await this.runBoundedCommand({
        command,
        argv: [...prefixArgs, ...argv],
        cwd,
        env,
      });
      if (res.ok) {
        const combined = `${res.stdout}\n${res.stderr}`.trim();
        const version = parser(combined);
        if (version) {
          return { available: true, version };
        }
      }
    }
    return { available: false, version: '' };
  }

  async probeNotoCjk(scratchBase) {
    const hasFontFile = await hasNotoCjkFontFile(this.fontDirs);
    if (hasFontFile) {
      const dpkgVer = await this.queryDpkgVersion('fonts-noto-cjk', scratchBase);
      return {
        available: true,
        version: dpkgVer || 'installed',
      };
    }

    const cwd = scratchBase || os.tmpdir();
    for (const fcCmd of this.systemBinaries.fcList || []) {
      const res = await this.runBoundedCommand({
        command: fcCmd,
        argv: [':family'],
        cwd,
        env: this.buildProbeEnv(cwd),
      });
      if (res.ok && /Noto\s+(?:Sans|Serif)\s+CJK/i.test(res.stdout)) {
        const dpkgVer = await this.queryDpkgVersion('fonts-noto-cjk', cwd);
        return {
          available: true,
          version: dpkgVer || 'installed',
        };
      }
    }
    return { available: false, version: '' };
  }

  async queryDpkgVersion(pkgName, scratchBase) {
    if (process.platform === 'win32') return '';
    const cwd = scratchBase || os.tmpdir();
    for (const dpkgCmd of this.systemBinaries.dpkgQuery || []) {
      const res = await this.runBoundedCommand({
        command: dpkgCmd,
        argv: ['-W', '-f=${Version}|${db:Status-Abbrev}', pkgName],
        cwd,
        env: this.buildProbeEnv(cwd),
      });
      if (res.ok) {
        const [ver, status] = res.stdout.trim().split('|');
        if (ver && status && status.trim().startsWith('ii')) {
          return ver.trim();
        }
      }
    }
    return '';
  }

  runBoundedCommand({ command, argv, cwd, env }) {
    const timeoutMs = this.probeTimeoutMs;
    const maxBytes = this.maxOutputBytes;

    return new Promise((resolve) => {
      const isPosix = process.platform !== 'win32';
      let child;
      try {
        child = spawn(command, argv, {
          cwd,
          env,
          detached: isPosix,
          stdio: ['ignore', 'pipe', 'pipe'],
          windowsHide: true,
        });
      } catch {
        resolve({ ok: false, exitCode: null, timedOut: false, stdout: '', stderr: '' });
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
        killChildAsync(child, isPosix);
      }, timeoutMs);

      child.stdout.on('data', (chunk) => {
        if (stdoutBytes < maxBytes) {
          const remaining = maxBytes - stdoutBytes;
          if (chunk.length <= remaining) {
            stdoutChunks.push(chunk);
            stdoutBytes += chunk.length;
          } else {
            stdoutChunks.push(chunk.subarray(0, remaining));
            stdoutBytes = maxBytes;
            stdoutTruncated = true;
          }
        } else {
          stdoutTruncated = true;
        }
      });

      child.stderr.on('data', (chunk) => {
        if (stderrBytes < maxBytes) {
          const remaining = maxBytes - stderrBytes;
          if (chunk.length <= remaining) {
            stderrChunks.push(chunk);
            stderrBytes += chunk.length;
          } else {
            stderrChunks.push(chunk.subarray(0, remaining));
            stderrBytes = maxBytes;
            stderrTruncated = true;
          }
        } else {
          stderrTruncated = true;
        }
      });

      child.on('error', () => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        resolve({
          ok: false,
          exitCode: null,
          timedOut,
          stdout: '',
          stderr: '',
          stdoutTruncated,
          stderrTruncated,
        });
      });

      child.on('close', (exitCode) => {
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
          ok: !timedOut && exitCode === 0,
          exitCode: timedOut ? null : exitCode,
          timedOut,
          stdout: Buffer.concat(stdoutChunks).toString('utf8'),
          stderr: Buffer.concat(stderrChunks).toString('utf8'),
          stdoutTruncated,
          stderrTruncated,
        });
      });
    });
  }
}

function killChildAsync(child, isPosix) {
  const pid = child?.pid;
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
    child.kill('SIGKILL');
  } catch {
    // Already exited or unsupported signal wrapper.
  }
  try {
    const killer = spawn('taskkill', ['/PID', String(pid), '/T', '/F'], {
      stdio: 'ignore',
      windowsHide: true,
    });
    killer.on('error', () => {});
    killer.unref();
  } catch {
    // Direct child.kill above already signaled termination.
  }
}

function parseProbeMarkerJson(stdout) {
  if (typeof stdout !== 'string' || !stdout) return null;
  const idx = stdout.lastIndexOf(PROBE_MARKER);
  if (idx < 0) return null;
  const after = stdout.slice(idx + PROBE_MARKER.length);
  const lineEnd = after.indexOf('\n');
  const jsonText = (lineEnd >= 0 ? after.slice(0, lineEnd) : after).trim();
  if (!jsonText) return null;
  try {
    return JSON.parse(jsonText);
  } catch {
    return null;
  }
}

function extractLibreOfficeVersion(output) {
  const match = /LibreOffice\s+([0-9][0-9A-Za-z._+-]*)/i.exec(output);
  if (match) return match[1];
  return firstCleanVersionToken(output);
}

function extractFfmpegVersion(output) {
  const match = /ffmpeg\s+version\s+([^\s,]+)/i.exec(output);
  if (match) return match[1];
  return firstCleanVersionToken(output);
}

function extractChromiumVersion(output) {
  const match = /(?:Chromium|Google\s+Chrome)\s+([0-9][0-9A-Za-z._+-]*)/i.exec(output);
  if (match) return match[1];
  return firstCleanVersionToken(output);
}

function extractTesseractVersion(output) {
  const match = /tesseract\s+v?([0-9][0-9A-Za-z._+-]*)/i.exec(output);
  if (match) return match[1];
  return firstCleanVersionToken(output);
}

function firstCleanVersionToken(output) {
  const firstLine = String(output || '').split(/\r?\n/).map((s) => s.trim()).find(Boolean) || '';
  const match = /\b([0-9]+\.[0-9]+(?:[0-9A-Za-z._+-]*)?)\b/.exec(firstLine);
  return match ? match[1] : '';
}

async function hasNotoCjkFontFile(roots) {
  for (const dir of roots) {
    if (!dir) continue;
    if (await scanDirForNotoCjk(dir, 0)) {
      return true;
    }
  }
  return false;
}

async function scanDirForNotoCjk(dirPath, depth) {
  if (depth > 3) return false;
  let entries;
  try {
    entries = await fs.readdir(dirPath, { withFileTypes: true });
  } catch {
    return false;
  }
  for (const entry of entries) {
    const fullPath = path.join(dirPath, entry.name);
    if (entry.isFile() && /Noto.*CJK.*\.(?:ttc|otf|ttf)$/i.test(entry.name)) {
      const stat = await fs.stat(fullPath).catch(() => null);
      if (stat && stat.isFile() && stat.size > 0) {
        return true;
      }
    } else if (entry.isDirectory() && depth < 3) {
      if (await scanDirForNotoCjk(fullPath, depth + 1)) {
        return true;
      }
    }
  }
  return false;
}
