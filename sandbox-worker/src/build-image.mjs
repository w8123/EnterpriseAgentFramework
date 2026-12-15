#!/usr/bin/env node
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import {
  COMPONENT_BY_ID,
  COMPONENT_CATALOG,
  SANDBOX_MANIFEST_SCHEMA,
} from './catalog.mjs';
import { sanitizePortableRelativePath } from './path-safety.mjs';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const DEFAULT_BASE_DOCKERFILE_PATH = path.resolve(__dirname, '..', 'Dockerfile');

const TARGET_NAME_PATTERN = /^[a-z][a-z0-9_-]{0,47}$/;
const RESERVED_STAGE_NAMES = new Set([
  'node-runtime',
  'sandbox-node',
  'sandbox',
  'sandbox-office',
  'sandbox-full',
  'sandbox-full-node-deps',
  'sandbox-default',
  'sandbox-node-deps',
]);

export class SandboxImageManifestError extends Error {
  constructor(code, message) {
    super(message);
    this.name = 'SandboxImageManifestError';
    this.code = code;
  }
}

/**
 * Parses and validates a sandbox image manifest `{ schema: 'reachai.sandbox.v1', components: [...] }`
 * strictly against the fixed 20-component lowercase whitelist.
 *
 * @param {string | object} rawInput
 */
export function parseSandboxImageManifest(rawInput) {
  let parsed = rawInput;
  if (typeof rawInput === 'string') {
    try {
      parsed = JSON.parse(rawInput);
    } catch (err) {
      throw new SandboxImageManifestError(
        'SANDBOX_MANIFEST_JSON_INVALID',
        `清单不是合法的 JSON：${err.message}`,
      );
    }
  }

  if (!isPlainObject(parsed)) {
    throw new SandboxImageManifestError(
      'SANDBOX_MANIFEST_INVALID',
      '构建清单必须是 JSON 对象',
    );
  }

  if (parsed.schema !== SANDBOX_MANIFEST_SCHEMA) {
    throw new SandboxImageManifestError(
      'SANDBOX_MANIFEST_SCHEMA_INVALID',
      `不支持的 schema "${String(parsed.schema ?? '')}"，必须为 "${SANDBOX_MANIFEST_SCHEMA}"`,
    );
  }

  if (!Array.isArray(parsed.components)) {
    throw new SandboxImageManifestError(
      'SANDBOX_MANIFEST_COMPONENTS_INVALID',
      'components 必须是小写组件 ID 数组',
    );
  }

  const selectedSet = new Set();
  for (let i = 0; i < parsed.components.length; i += 1) {
    const rawId = parsed.components[i];
    if (typeof rawId !== 'string' || !rawId || rawId !== rawId.trim() || rawId !== rawId.toLowerCase()) {
      throw new SandboxImageManifestError(
        'SANDBOX_COMPONENT_NOT_ALLOWED',
        `components[${i}] 必须是非空小写组件 ID：${JSON.stringify(rawId)}`,
      );
    }
    if (!COMPONENT_BY_ID.has(rawId)) {
      throw new SandboxImageManifestError(
        'SANDBOX_COMPONENT_NOT_ALLOWED',
        `组件 "${rawId}" 不在允许的白名单目录中`,
      );
    }
    selectedSet.add(rawId);
  }

  // Deterministic ordering matching COMPONENT_CATALOG
  const orderedSpecs = COMPONENT_CATALOG.filter((item) => selectedSet.has(item.id));
  return {
    schema: SANDBOX_MANIFEST_SCHEMA,
    components: orderedSpecs.map((item) => item.id),
    languageSpecs: orderedSpecs.filter((item) => item.kind === 'language'),
    pythonSpecs: orderedSpecs.filter((item) => item.kind === 'python'),
    nodeSpecs: orderedSpecs.filter((item) => item.kind === 'node'),
    systemSpecs: orderedSpecs.filter((item) => item.kind === 'system'),
  };
}

/**
 * Generates a buildable multi-stage Dockerfile derived from the existing sandbox-worker Dockerfile.
 * Preserves Office capabilities and ensures Node packages are importable inside isolated scripts.
 *
 * @param {string | object} manifestInput
 * @param {object} [options]
 * @param {string} [options.baseDockerfileContent]
 * @param {string} [options.baseDockerfilePath]
 * @param {string} [options.target='sandbox-custom']
 * @param {boolean} [options.preserveOffice=true]
 * @param {string} [options.offlineWheelsDir]
 * @param {string} [options.offlineNpmCacheDir]
 */
export async function generateSandboxDockerfile(manifestInput, options = {}) {
  const manifest = parseSandboxImageManifest(manifestInput);
  const target = options.target === undefined ? 'sandbox-custom' : String(options.target).trim();
  if (!TARGET_NAME_PATTERN.test(target) || RESERVED_STAGE_NAMES.has(target)) {
    throw new SandboxImageManifestError(
      'SANDBOX_BUILD_TARGET_INVALID',
      `非法的构建目标阶段名：${target}`,
    );
  }

  const preserveOffice = options.preserveOffice !== false;
  const offlineWheelsDir = options.offlineWheelsDir
    ? sanitizeRelativeBuildContextDir(options.offlineWheelsDir, 'offlineWheelsDir')
    : '';
  const offlineNpmCacheDir = options.offlineNpmCacheDir
    ? sanitizeRelativeBuildContextDir(options.offlineNpmCacheDir, 'offlineNpmCacheDir')
    : '';

  const baseContent = typeof options.baseDockerfileContent === 'string'
    ? options.baseDockerfileContent
    : await fs.readFile(options.baseDockerfilePath || DEFAULT_BASE_DOCKERFILE_PATH, 'utf8');

  const rawNormalizedBase = baseContent.replace(/\r\n/g, '\n').trimEnd();
  const fullMarkerIndex = rawNormalizedBase.indexOf('\n# --- Built-in Full Sandbox Target ---\n');
  const strippedFull = fullMarkerIndex >= 0
    ? rawNormalizedBase.slice(0, fullMarkerIndex).trimEnd()
    : rawNormalizedBase;
  const normalizedBase = strippedFull.replace(/\nFROM\s+\S+\s+AS\s+sandbox-default\s*$/m, '').trimEnd();
  const nodeStageMatch = /^FROM\s+\S+\s+AS\s+(node-runtime|sandbox-node)\b/m.exec(normalizedBase);
  if (!nodeStageMatch || !/^FROM\s+\S+\s+AS\s+sandbox\b/m.test(normalizedBase) || !/\bAS\s+sandbox-office\b/m.test(normalizedBase)) {
    throw new SandboxImageManifestError(
      'SANDBOX_BASE_DOCKERFILE_INVALID',
      '基础 Dockerfile 缺少必需的多阶段目标（node-runtime / sandbox / sandbox-office）',
    );
  }
  const nodeBuilderBaseStage = nodeStageMatch[1];

  const lines = [
    normalizedBase,
    '',
    `# --- ReachAI Offline Sandbox Build Target (${manifest.schema}) ---`,
    `# Selected components: ${manifest.components.length > 0 ? manifest.components.join(', ') : '(baseline)'}`,
  ];

  if (manifest.nodeSpecs.length > 0) {
    const npmSpecs = manifest.nodeSpecs.map((spec) => spec.npmSpec);
    lines.push(`FROM ${nodeBuilderBaseStage} AS sandbox-node-deps`);
    lines.push('WORKDIR /opt/reachai-node');
    if (offlineNpmCacheDir) {
      lines.push(`COPY ${offlineNpmCacheDir} /tmp/reachai-offline-npm-cache`);
      lines.push(
        'RUN printf \'{"name":"reachai-sandbox-node-deps","private":true}\\n\' > package.json \\',
        ` && npm install --offline --cache /tmp/reachai-offline-npm-cache --omit=dev --no-audit --no-fund --no-package-lock ${npmSpecs.join(' ')} \\`,
        ' && rm -rf /tmp/reachai-offline-npm-cache',
      );
    } else {
      lines.push(
        'RUN printf \'{"name":"reachai-sandbox-node-deps","private":true}\\n\' > package.json \\',
        ` && npm install --omit=dev --no-audit --no-fund --no-package-lock ${npmSpecs.join(' ')} \\`,
        ' && npm cache clean --force',
      );
    }
    lines.push('');
  }

  const parentStage = preserveOffice ? 'sandbox-office' : 'sandbox';
  lines.push(`FROM ${parentStage} AS ${target}`);

  const aptSpecsToInstall = manifest.systemSpecs.filter((spec) => !(preserveOffice && spec.inOfficeBaseline));
  const pythonSpecsToInstall = manifest.pythonSpecs.filter((spec) => !(preserveOffice && spec.inOfficeBaseline));
  const needsRootMutations = aptSpecsToInstall.length > 0
    || pythonSpecsToInstall.length > 0
    || manifest.nodeSpecs.length > 0;

  if (needsRootMutations) {
    lines.push('USER root');
  }

  if (aptSpecsToInstall.length > 0) {
    const aptPackages = [...new Set(aptSpecsToInstall.flatMap((spec) => spec.aptPackages))];
    const verifyCmds = aptSpecsToInstall.map((spec) => `${spec.verifyCommand} >/dev/null`);
    lines.push(
      `RUN apt-get update && apt-get install -y --no-install-recommends ${aptPackages.join(' ')} \\`,
      ' && rm -rf /var/lib/apt/lists/* \\',
      ` && ${verifyCmds.join(' && ')}`,
    );
  }

  if (pythonSpecsToInstall.length > 0) {
    const pipReqs = pythonSpecsToInstall.map((spec) => `'${spec.pipRequirement}'`);
    if (offlineWheelsDir) {
      lines.push(`COPY ${offlineWheelsDir} /tmp/reachai-offline-wheels`);
      lines.push(
        `RUN python3 -m pip install --no-cache-dir --no-index --find-links=/tmp/reachai-offline-wheels --only-binary=:all: ${pipReqs.join(' ')} \\`,
        ' && rm -rf /tmp/reachai-offline-wheels',
      );
    } else {
      lines.push(
        `RUN python3 -m pip install --no-cache-dir --only-binary=:all: ${pipReqs.join(' ')}`,
      );
    }
  }

  if (manifest.nodeSpecs.length > 0) {
    lines.push(
      'COPY --from=sandbox-node-deps /opt/reachai-node/node_modules /opt/reachai-node/node_modules',
      'RUN chmod -R a+rX /opt/reachai-node \\',
      ' && ln -sfn /opt/reachai-node/node_modules /node_modules',
      'ENV REACHAI_SANDBOX_NODE_MODULES=/opt/reachai-node/node_modules \\',
      '    NODE_PATH=/opt/reachai-node/node_modules',
    );
  }

  const profileValue = preserveOffice
    ? 'office'
    : (manifest.components.length > 0 ? 'custom' : 'base');
  lines.push(`ENV REACHAI_SANDBOX_PROFILE=${profileValue}`);
  lines.push('USER 65532:65532');

  // Build-time isolated loadability verification running as unprivileged user 65532:65532
  const pythonModulesToVerify = buildPythonVerificationImports(manifest.pythonSpecs, preserveOffice);
  if (pythonModulesToVerify.length > 0) {
    lines.push(
      `RUN MPLCONFIGDIR=/tmp OPENBLAS_NUM_THREADS=1 python3 -I -c "${pythonModulesToVerify.join('; ')}"`,
    );
  }

  if (manifest.nodeSpecs.length > 0) {
    const nodeModulesJson = JSON.stringify(manifest.nodeSpecs.map((spec) => spec.nodeModule));
    lines.push(
      `RUN cd /tmp && node --disable-proto=delete --input-type=module -e 'import { createRequire } from "node:module"; const req = createRequire(import.meta.url); for (const m of ${nodeModulesJson}) { await import(m); req(m); }'`,
    );
  }

  lines.push('');
  return {
    dockerfile: lines.join('\n'),
    manifest,
    target,
    baseStage: parentStage,
    profile: profileValue,
  };
}

function buildPythonVerificationImports(selectedPythonSpecs, preserveOffice) {
  const statements = [];
  const seen = new Set();
  const addImport = (stmt) => {
    if (!seen.has(stmt)) {
      seen.add(stmt);
      statements.push(stmt);
    }
  };

  if (preserveOffice) {
    for (const mod of ['openpyxl', 'docx', 'pptx', 'matplotlib', 'pandas']) {
      addImport(`import ${mod}`);
    }
  }

  for (const spec of selectedPythonSpecs) {
    if (spec.anyImportMode) {
      const [primary, fallback] = spec.pythonImports;
      addImport(
        `import importlib.util; importlib.util.find_spec('${primary}') and importlib.import_module('${primary}') or importlib.import_module('${fallback}')`,
      );
    } else {
      for (const mod of spec.pythonImports) {
        addImport(`import ${mod}`);
      }
    }
  }
  return statements;
}

function sanitizeRelativeBuildContextDir(rawDir, label) {
  try {
    return sanitizePortableRelativePath(rawDir);
  } catch (err) {
    throw new SandboxImageManifestError(
      'SANDBOX_BUILD_OPTION_INVALID',
      `非法的构建上下文相对目录 (${label})：${err.message}`,
    );
  }
}

function isPlainObject(value) {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return false;
  const proto = Object.getPrototypeOf(value);
  return proto === Object.prototype || proto === null;
}

export async function runCli(argv = process.argv.slice(2), io = {}) {
  const stdout = io.stdout || process.stdout;
  const stderr = io.stderr || process.stderr;
  const stdin = io.stdin || process.stdin;

  let inputPath = '';
  let outputPath = '';
  let baseDockerfilePath = DEFAULT_BASE_DOCKERFILE_PATH;
  let target = 'sandbox-custom';
  let preserveOffice = true;
  let offlineWheelsDir = '';
  let offlineNpmCacheDir = '';

  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === '--help' || arg === '-h') {
      stdout.write(
        [
          'Usage: node src/build-image.mjs <manifest.json> [options]',
          '',
          'Options:',
          '  -i, --input <file>          Input JSON manifest ({ schema: "reachai.sandbox.v1", components: [...] }) or "-" for stdin',
          '  -o, --output <file>         Write generated Dockerfile to file (defaults to stdout)',
          '      --dockerfile <file>     Base sandbox-worker Dockerfile path',
          '      --target <stage>        Generated multi-stage target name (default: sandbox-custom)',
          '      --no-office             Build from minimal sandbox stage instead of preserving sandbox-office baseline',
          '      --offline-wheels <dir>  Relative directory in build context containing pre-downloaded Python wheels',
          '      --offline-npm <dir>     Relative directory in build context containing offline npm cache',
          '  -h, --help                  Show this help message',
          '',
        ].join('\n'),
      );
      return 0;
    }
    if (arg === '-i' || arg === '--input' || arg === '--manifest' || arg === '--spec') {
      inputPath = requireNextArg(argv, ++i, arg);
    } else if (arg === '-o' || arg === '--output') {
      outputPath = requireNextArg(argv, ++i, arg);
    } else if (arg === '--dockerfile') {
      baseDockerfilePath = path.resolve(requireNextArg(argv, ++i, arg));
    } else if (arg === '--target') {
      target = requireNextArg(argv, ++i, arg);
    } else if (arg === '--no-office') {
      preserveOffice = false;
    } else if (arg === '--offline-wheels') {
      offlineWheelsDir = requireNextArg(argv, ++i, arg);
    } else if (arg === '--offline-npm') {
      offlineNpmCacheDir = requireNextArg(argv, ++i, arg);
    } else if (!arg.startsWith('-') || arg === '-') {
      if (inputPath) {
        throw new SandboxImageManifestError('SANDBOX_CLI_ARGS_INVALID', `重复指定输入清单参数：${arg}`);
      }
      inputPath = arg;
    } else {
      throw new SandboxImageManifestError('SANDBOX_CLI_ARGS_INVALID', `未知命令行参数：${arg}`);
    }
  }

  let rawManifestText;
  if (!inputPath || inputPath === '-') {
    if (!inputPath && stdin.isTTY) {
      throw new SandboxImageManifestError(
        'SANDBOX_CLI_ARGS_INVALID',
        '请提供构建清单 JSON 文件路径或通过标准输入传入 JSON',
      );
    }
    rawManifestText = await readStreamUtf8(stdin);
  } else {
    rawManifestText = await fs.readFile(path.resolve(inputPath), 'utf8');
  }

  const generated = await generateSandboxDockerfile(rawManifestText, {
    baseDockerfilePath,
    target,
    preserveOffice,
    offlineWheelsDir,
    offlineNpmCacheDir,
  });

  if (outputPath) {
    const resolvedOut = path.resolve(outputPath);
    await fs.mkdir(path.dirname(resolvedOut), { recursive: true });
    await fs.writeFile(resolvedOut, generated.dockerfile, 'utf8');
  } else {
    stdout.write(generated.dockerfile);
  }
  return 0;
}

function requireNextArg(argv, index, flag) {
  if (index >= argv.length || argv[index] === undefined) {
    throw new SandboxImageManifestError('SANDBOX_CLI_ARGS_INVALID', `参数 ${flag} 缺少取值`);
  }
  return argv[index];
}

function readStreamUtf8(stream) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    stream.on('data', (chunk) => chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(String(chunk), 'utf8')));
    stream.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    stream.on('error', reject);
  });
}

const isDirectExecution = process.argv[1]
  && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href;

if (isDirectExecution) {
  runCli().then(
    (code) => {
      process.exitCode = code;
    },
    (err) => {
      const code = err instanceof SandboxImageManifestError ? err.code : 'SANDBOX_BUILD_FAILED';
      process.stderr.write(`[reachai-sandbox-build] ${code}: ${err?.message || String(err)}\n`);
      process.exitCode = 1;
    },
  );
}
