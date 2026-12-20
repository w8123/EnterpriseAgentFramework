package com.enterprise.ai.runtime.execution.kernel;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Isolated Python sandbox for Workflow {@code CODE} nodes ({@code language: "python"}).
 *
 * <p>Supports two deployment modes configured via {@code reachai.workflow.python-sandbox.*}:
 * <ul>
 *   <li>{@code subprocess} (default): launches Python in isolated mode ({@code -I -S}) with a cleared
 *   environment, static AST import/dunder allowlist verification, stripped builtins, POSIX rlimits,
 *   bounded JSON stdin/stdout, and hard wall-clock process termination.</li>
 *   <li>{@code http}: delegates execution to an external hardened sandbox container/sidecar URL.</li>
 *   <li>{@code disabled}: fails closed.</li>
 * </ul>
 * </p>
 */
public final class RuntimePythonCodeSandbox {

    static final long DEFAULT_TIMEOUT_MS = RuntimeCodeSandbox.DEFAULT_TIMEOUT_MS;
    static final long MAX_TIMEOUT_MS = RuntimeCodeSandbox.MAX_TIMEOUT_MS;
    static final int MAX_CODE_LENGTH = RuntimeCodeSandbox.MAX_CODE_LENGTH;
    static final int MAX_INPUT_JSON_LENGTH = RuntimeCodeSandbox.MAX_INPUT_JSON_LENGTH;
    static final int MAX_OUTPUT_JSON_LENGTH = RuntimeCodeSandbox.MAX_OUTPUT_JSON_LENGTH;
    static final int DEFAULT_MAX_CONCURRENCY = 8;

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient SHARED_HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(2_000L))
            .build();
    private static final AtomicReference<Config> CONFIG = new AtomicReference<>(Config.fromEnvironment());
    private static final AtomicReference<Semaphore> SUBPROCESS_SEMAPHORE =
            new AtomicReference<>(new Semaphore(CONFIG.get().maxConcurrency(), true));
    private static final AtomicReference<String> DETECTED_PYTHON = new AtomicReference<>();

    private static final String RUNNER_SCRIPT = String.join("\n",
            "import ast, json, sys",
            "SAFE_MODULES = {",
            "  'json','math','re','datetime','collections','itertools','functools','statistics',",
            "  'decimal','fractions','random','hashlib','hmac','base64','string','textwrap',",
            "  'uuid','copy','heapq','bisect','typing','urllib.parse'",
            "}",
            "FORBIDDEN_NAMES = {",
            "  '__builtins__','__import__','__loader__','__spec__','eval','exec','compile',",
            "  'open','input','breakpoint','globals','locals','vars','getattr','setattr','delattr',",
            "  'memoryview','type','object'",
            "}",
            "FORBIDDEN_ATTRS = {",
            "  'gi_frame','gi_code','gi_yieldfrom','cr_frame','cr_code','cr_await',",
            "  'ag_frame','ag_code','ag_await','f_back','f_builtins','f_code',",
            "  'f_globals','f_locals','f_trace','tb_frame','tb_next','co_consts',",
            "  'co_code','co_names','co_varnames','func_globals','func_code',",
            "  'func_closure','im_func','im_self','im_class','mro','subclasses'",
            "}",
            "def emit(obj):",
            "  sys.stdout.buffer.write(json.dumps(obj, ensure_ascii=False).encode('utf-8'))",
            "  sys.stdout.buffer.flush()",
            "def validate_ast(code):",
            "  tree = ast.parse(code, mode='exec')",
            "  for node in ast.walk(tree):",
            "    if isinstance(node, ast.Import):",
            "      for alias in node.names:",
            "        if alias.name not in SAFE_MODULES:",
            "          raise PermissionError('Disallowed import: ' + alias.name)",
            "    elif isinstance(node, ast.ImportFrom):",
            "      mod = node.module or ''",
            "      if node.level or mod not in SAFE_MODULES:",
            "        raise PermissionError('Disallowed import: ' + mod)",
            "    elif isinstance(node, ast.Attribute):",
            "      if node.attr.startswith('_') or node.attr in FORBIDDEN_ATTRS:",
            "        raise PermissionError('Disallowed attribute access: ' + node.attr)",
            "    elif isinstance(node, ast.Name):",
            "      if node.id in FORBIDDEN_NAMES:",
            "        raise PermissionError('Disallowed identifier: ' + node.id)",
            "  return tree",
            "def apply_rlimits(timeout_sec):",
            "  try:",
            "    import resource",
            "    cpu = max(1, int(timeout_sec) + 1)",
            "    resource.setrlimit(resource.RLIMIT_CPU, (cpu, cpu))",
            "    mem = 256 * 1024 * 1024",
            "    resource.setrlimit(resource.RLIMIT_AS, (mem, mem))",
            "  except Exception:",
            "    pass",
            "def main_runner():",
            "  try:",
            "    payload = json.loads(sys.stdin.buffer.read().decode('utf-8'))",
            "    code = payload.get('code', '')",
            "    inputs = payload.get('inputs', {})",
            "    timeout_ms = int(payload.get('timeoutMs', 3000))",
            "    apply_rlimits(timeout_ms / 1000.0)",
            "    tree = validate_ast(code)",
            "    logs = []",
            "    log_chars = [0]",
            "    def safe_print(*args, **kwargs):",
            "      if len(logs) >= 50 or log_chars[0] >= 10000:",
            "        return",
            "      line = ' '.join(a if isinstance(a, str) else json.dumps(a, ensure_ascii=False, default=str) for a in args)",
            "      if len(line) > 500:",
            "        line = line[:500] + '...'",
            "      log_chars[0] += len(line)",
            "      logs.append(line)",
            "    def safe_import(name, globals=None, locals=None, fromlist=(), level=0):",
            "      if level != 0 or name not in SAFE_MODULES:",
            "        raise PermissionError('Disallowed import: ' + str(name))",
            "      return __import__(name, globals, locals, fromlist, 0)",
            "    safe_builtins = {",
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
            "    }",
            "    ns = {'__builtins__': safe_builtins}",
            "    exec(compile(tree, '<workflow-python>', 'exec'), ns, ns)",
            "    fn = ns.get('main')",
            "    if not callable(fn):",
            "      emit({'ok': False, 'code': 'RUNTIME_GRAPH_CODE_MAIN_MISSING', 'message': 'Python 代码里需要定义 def main(inputs): ...'})",
            "      return",
            "    co = fn.__code__",
            "    arg_names = list(co.co_varnames[:co.co_argcount])",
            "    if len(arg_names) == 0:",
            "      res = fn()",
            "    elif len(arg_names) == 1 and (arg_names[0] == 'inputs' or (isinstance(inputs, dict) and arg_names[0] not in inputs)):",
            "      res = fn(inputs)",
            "    elif isinstance(inputs, dict):",
            "      kwargs = {k: inputs.get(k) for k in arg_names}",
            "      res = fn(**kwargs)",
            "    else:",
            "      res = fn(inputs)",
            "    emit({'ok': True, 'result': res, 'logs': logs})",
            "  except PermissionError as e:",
            "    emit({'ok': False, 'code': 'RUNTIME_GRAPH_CODE_SANDBOX_DENIED', 'message': 'Python 沙箱拒绝受限操作：' + str(e)})",
            "  except SyntaxError as e:",
            "    emit({'ok': False, 'code': 'RUNTIME_GRAPH_CODE_SYNTAX_ERROR', 'message': 'Python 语法错误：' + str(e)})",
            "  except Exception as e:",
            "    emit({'ok': False, 'code': 'RUNTIME_GRAPH_CODE_RUNTIME_ERROR', 'message': 'Python 执行出错：' + type(e).__name__ + ': ' + str(e)})",
            "main_runner()"
    );

    public record Config(String mode, String executable, String httpUrl, int maxConcurrency, String secret) {
        public Config {
            maxConcurrency = maxConcurrency <= 0 ? DEFAULT_MAX_CONCURRENCY : maxConcurrency;
            secret = secret == null ? "" : secret.trim();
        }

        public Config(String mode, String executable, String httpUrl, int maxConcurrency) {
            this(mode, executable, httpUrl, maxConcurrency, "");
        }

        public Config(String mode, String executable, String httpUrl) {
            this(mode, executable, httpUrl, DEFAULT_MAX_CONCURRENCY, "");
        }

        static Config fromEnvironment() {
            String mode = firstNonBlank(
                    System.getProperty("reachai.workflow.python-sandbox.mode"),
                    System.getenv("REACHAI_WORKFLOW_PYTHON_SANDBOX_MODE"),
                    "subprocess").toLowerCase(Locale.ROOT);
            String exec = firstNonBlank(
                    System.getProperty("reachai.workflow.python-sandbox.executable"),
                    System.getenv("REACHAI_WORKFLOW_PYTHON_SANDBOX_EXECUTABLE"),
                    "");
            String url = firstNonBlank(
                    System.getProperty("reachai.workflow.python-sandbox.url"),
                    System.getenv("REACHAI_WORKFLOW_PYTHON_SANDBOX_URL"),
                    "");
            String rawConcurrency = firstNonBlank(
                    System.getProperty("reachai.workflow.python-sandbox.max-concurrency"),
                    System.getenv("REACHAI_WORKFLOW_PYTHON_SANDBOX_MAX_CONCURRENCY"),
                    String.valueOf(DEFAULT_MAX_CONCURRENCY));
            String secret = firstNonBlank(
                    System.getProperty("reachai.workflow.python-sandbox.secret"),
                    System.getenv("REACHAI_WORKFLOW_PYTHON_SANDBOX_SECRET"),
                    System.getenv("REACHAI_SKILL_SANDBOX_SECRET"),
                    System.getenv("REACHAI_SANDBOX_SECRET"),
                    "");
            int maxConcurrency = DEFAULT_MAX_CONCURRENCY;
            try {
                maxConcurrency = Integer.parseInt(rawConcurrency);
            } catch (NumberFormatException ignored) {
                // Keep default max concurrency.
            }
            return new Config(mode, exec, url, maxConcurrency, secret);
        }
    }

    private RuntimePythonCodeSandbox() {
    }

    public static void configure(Config config) {
        Config effective = config == null ? Config.fromEnvironment() : config;
        CONFIG.set(effective);
        SUBPROCESS_SEMAPHORE.set(new Semaphore(effective.maxConcurrency(), true));
        DETECTED_PYTHON.set(null);
    }

    static Config currentConfig() {
        return CONFIG.get();
    }

    static HttpClient sharedHttpClient() {
        return SHARED_HTTP_CLIENT;
    }

    static String runEnvelope(String code, String inputJson, long timeoutMs) {
        if (code == null || code.isBlank()) {
            throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_REQUIRED", "代码为空");
        }
        if (code.length() > MAX_CODE_LENGTH) {
            throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_TOO_LONG",
                    "代码超过 " + MAX_CODE_LENGTH + " 个字符");
        }
        if (inputJson != null && inputJson.length() > MAX_INPUT_JSON_LENGTH) {
            throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_INPUT_TOO_LARGE",
                    "代码节点的输入超过 1MB");
        }
        long clampedTimeout = Math.max(100L, Math.min(MAX_TIMEOUT_MS, timeoutMs <= 0 ? DEFAULT_TIMEOUT_MS : timeoutMs));
        Config cfg = CONFIG.get();
        if ("disabled".equalsIgnoreCase(cfg.mode())) {
            throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_PYTHON_DISABLED",
                    "当前环境已禁用 Python 代码沙箱");
        }
        if ("http".equalsIgnoreCase(cfg.mode()) && StringUtils.hasText(cfg.httpUrl())) {
            return runViaHttpSidecar(cfg.httpUrl().trim(), cfg.secret(), code, inputJson, clampedTimeout);
        }
        return runViaSubprocess(cfg.executable(), code, inputJson, clampedTimeout);
    }

    private static String runViaHttpSidecar(String url, String secret, String code, String inputJson, long timeoutMs) {
        try {
            Object parsedInputs = StringUtils.hasText(inputJson)
                    ? JSON.readValue(inputJson, Object.class)
                    : Map.of();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("code", code);
            body.put("inputs", parsedInputs);
            body.put("timeoutMs", timeoutMs);
            byte[] payloadBytes = JSON.writeValueAsBytes(body);
            URI targetUri = URI.create(url);
            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                    .uri(targetUri)
                    .timeout(Duration.ofMillis(timeoutMs + 1_500L))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(payloadBytes));
            if (StringUtils.hasText(secret)) {
                com.enterprise.ai.runtime.sandbox.SandboxHmacSigner
                        .sign(secret, "POST", targetUri.getRawPath(), payloadBytes)
                        .forEach(requestBuilder::header);
            }
            HttpResponse<String> response = SHARED_HTTP_CLIENT.send(
                    requestBuilder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_PYTHON_UNAVAILABLE",
                        "Python 沙箱服务返回异常状态：" + response.statusCode());
            }
            return unwrapRunnerOutput(response.body());
        } catch (RuntimeCodeSandbox.CodeFailure ex) {
            throw ex;
        } catch (Exception ex) {
            throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_PYTHON_UNAVAILABLE",
                    "调用 Python 沙箱服务失败：" + ex.getMessage());
        }
    }

    private static String runViaSubprocess(String configuredExecutable, String code, String inputJson, long timeoutMs) {
        Semaphore semaphore = SUBPROCESS_SEMAPHORE.get();
        boolean acquired;
        try {
            acquired = semaphore.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_INTERRUPTED", "Python 代码运行被中断");
        }
        if (!acquired) {
            throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_BUSY",
                    "Python 代码沙箱并发繁忙，已达并发上限（" + CONFIG.get().maxConcurrency() + "）");
        }
        try {
            return runViaSubprocessWithPermit(configuredExecutable, code, inputJson, timeoutMs);
        } finally {
            semaphore.release();
        }
    }

    private static String runViaSubprocessWithPermit(String configuredExecutable, String code, String inputJson, long timeoutMs) {
        String pythonExec = resolvePythonExecutable(configuredExecutable);
        if (!StringUtils.hasText(pythonExec)) {
            throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_PYTHON_UNAVAILABLE",
                    "当前节点未检测到可用的 Python 3 运行时（可安装 python3 或配置 reachai.workflow.python-sandbox.url）");
        }
        String stdinPayload;
        try {
            Object parsedInputs = StringUtils.hasText(inputJson)
                    ? JSON.readValue(inputJson, Object.class)
                    : Map.of();
            Map<String, Object> req = new LinkedHashMap<>();
            req.put("code", code);
            req.put("inputs", parsedInputs);
            req.put("timeoutMs", timeoutMs);
            stdinPayload = JSON.writeValueAsString(req);
        } catch (Exception ex) {
            throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_FAILED", "无法序列化 Python 输入参数");
        }

        List<String> cmd = new ArrayList<>();
        cmd.add(pythonExec);
        cmd.add("-I");
        cmd.add("-S");
        cmd.add("-X");
        cmd.add("utf8");
        cmd.add("-c");
        cmd.add(RUNNER_SCRIPT);

        ProcessBuilder pb = new ProcessBuilder(cmd);
        Map<String, String> env = pb.environment();
        String systemRoot = env.get("SYSTEMROOT");
        if (systemRoot == null) systemRoot = env.get("SystemRoot");
        env.clear();
        if (StringUtils.hasText(systemRoot)) {
            env.put("SYSTEMROOT", systemRoot);
        }
        env.put("PYTHONUTF8", "1");
        env.put("PYTHONIOENCODING", "utf-8");

        Process process = null;
        try {
            process = pb.start();
            try (OutputStream stdin = process.getOutputStream()) {
                stdin.write(stdinPayload.getBytes(StandardCharsets.UTF_8));
                stdin.flush();
            }
            BoundedReader stdoutReader = new BoundedReader(process.getInputStream(), MAX_OUTPUT_JSON_LENGTH + 65_536);
            BoundedReader stderrReader = new BoundedReader(process.getErrorStream(), 32_768);
            Thread outThread = new Thread(stdoutReader, "reachai-py-stdout");
            Thread errThread = new Thread(stderrReader, "reachai-py-stderr");
            outThread.setDaemon(true);
            errThread.setDaemon(true);
            outThread.start();
            errThread.start();

            boolean finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) {
                process.destroyForcibly();
                process.waitFor(500, TimeUnit.MILLISECONDS);
                throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_TIMEOUT",
                        "Python 代码运行超过时限（" + timeoutMs + "ms）");
            }
            outThread.join(1_000L);
            errThread.join(1_000L);

            if (stdoutReader.exceededLimit) {
                throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_OUTPUT_TOO_LARGE",
                        "Python 代码输出结果超过 1MB 上限");
            }
            String stdout = stdoutReader.asUtf8();
            if (!StringUtils.hasText(stdout)) {
                String stderr = stderrReader.asUtf8().trim();
                throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_RUNTIME_ERROR",
                        StringUtils.hasText(stderr) ? ("Python 执行异常：" + stderr) : "Python 沙箱未返回输出");
            }
            return unwrapRunnerOutput(stdout);
        } catch (RuntimeCodeSandbox.CodeFailure ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            if (process != null) process.destroyForcibly();
            throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_INTERRUPTED", "Python 代码运行被中断");
        } catch (IOException ex) {
            throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_PYTHON_UNAVAILABLE",
                    "启动 Python 沙箱进程失败：" + ex.getMessage());
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private static String unwrapRunnerOutput(String rawOutput) {
        if (rawOutput == null || rawOutput.length() > MAX_OUTPUT_JSON_LENGTH + 65_536) {
            throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_OUTPUT_TOO_LARGE",
                    "Python 代码输出结果超过 1MB 上限");
        }
        Map<String, Object> parsed;
        try {
            parsed = JSON.readValue(rawOutput.trim(), new TypeReference<Map<String, Object>>() { });
        } catch (Exception ex) {
            throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_FAILED",
                    "Python 沙箱输出无法解析为 JSON");
        }
        if (parsed == null) {
            throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_FAILED", "Python 沙箱输出为空");
        }
        if (Boolean.FALSE.equals(parsed.get("ok"))) {
            String code = parsed.get("code") == null ? "RUNTIME_GRAPH_CODE_RUNTIME_ERROR" : String.valueOf(parsed.get("code"));
            String message = parsed.get("message") == null ? "Python 执行失败" : String.valueOf(parsed.get("message"));
            throw new RuntimeCodeSandbox.CodeFailure(code, message);
        }
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("result", parsed.get("result"));
        envelope.put("logs", parsed.get("logs") instanceof List<?> list ? list : List.of());
        try {
            String serialized = JSON.writeValueAsString(envelope);
            if (serialized.length() > MAX_OUTPUT_JSON_LENGTH) {
                throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_OUTPUT_TOO_LARGE",
                        "Python 代码输出结果超过 1MB 上限");
            }
            return serialized;
        } catch (RuntimeCodeSandbox.CodeFailure ex) {
            throw ex;
        } catch (Exception ex) {
            throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_FAILED",
                    "Python 返回值无法序列化为 JSON");
        }
    }

    private static String resolvePythonExecutable(String configured) {
        if (StringUtils.hasText(configured)) {
            return configured.trim();
        }
        String cached = DETECTED_PYTHON.get();
        if (cached != null) {
            return cached;
        }
        for (String candidate : List.of("python3", "python")) {
            if (isPython3Available(candidate)) {
                DETECTED_PYTHON.set(candidate);
                return candidate;
            }
        }
        return null;
    }

    private static boolean isPython3Available(String executable) {
        try {
            Process p = new ProcessBuilder(executable, "-I", "-S", "-c", "import sys; assert sys.version_info[0] >= 3")
                    .redirectErrorStream(true)
                    .start();
            boolean done = p.waitFor(2_000L, TimeUnit.MILLISECONDS);
            if (!done) {
                p.destroyForcibly();
                return false;
            }
            return p.exitValue() == 0;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (StringUtils.hasText(v)) return v.trim();
        }
        return "";
    }

    private static final class BoundedReader implements Runnable {
        private final InputStream in;
        private final int maxBytes;
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private volatile boolean exceededLimit;

        BoundedReader(InputStream in, int maxBytes) {
            this.in = in;
            this.maxBytes = maxBytes;
        }

        @Override
        public void run() {
            byte[] buf = new byte[4096];
            try (InputStream stream = in) {
                int read;
                while ((read = stream.read(buf)) != -1) {
                    if (out.size() + read > maxBytes) {
                        exceededLimit = true;
                        int allow = Math.max(0, maxBytes - out.size());
                        if (allow > 0) out.write(buf, 0, allow);
                        continue;
                    }
                    out.write(buf, 0, read);
                }
            } catch (IOException ignored) {
                // Stream closed on process exit/kill.
            }
        }

        String asUtf8() {
            return out.toString(StandardCharsets.UTF_8);
        }
    }
}
