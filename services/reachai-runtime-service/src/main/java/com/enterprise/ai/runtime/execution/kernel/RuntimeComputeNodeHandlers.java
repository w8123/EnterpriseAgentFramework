package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeManagedAnalysisPort;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.sandbox.SandboxAdminException;
import com.enterprise.ai.runtime.sandbox.SandboxConsumerService;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Computation nodes: CODE (LIGHT in-process/isolated-subprocess sandbox or governed SANDBOX container,
 * plus safe expressions), LIST_OPERATOR, FILE_INPUT and DOCUMENT_EXTRACT.
 */
final class RuntimeComputeNodeHandlers {

    static final int LIST_MAX_ITEMS = 10_000;
    static final Set<String> LIST_OPERATIONS = Set.of("filter", "sort", "unique", "limit", "offset", "pluck");

    private final ObjectMapper objectMapper;
    private final RuntimeNodeValueResolver valueResolver;
    private final RuntimeDeterministicNodeHandlers conditions;
    private final RuntimeDocumentExtractSupport documentExtract;
    private volatile SandboxConsumerService sandboxConsumerService;
    private volatile RuntimeManagedAnalysisPort managedAnalysisPort;

    void setManagedAnalysisPort(RuntimeManagedAnalysisPort port) {
        managedAnalysisPort = port;
    }

    RuntimeComputeNodeHandlers(ObjectMapper objectMapper,
                               RuntimeNodeValueResolver valueResolver,
                               RuntimeDeterministicNodeHandlers conditions) {
        this.objectMapper = objectMapper;
        this.valueResolver = valueResolver;
        this.conditions = conditions;
        this.documentExtract = new RuntimeDocumentExtractSupport(objectMapper);
    }

    void setBinaryDocumentParser(RuntimeDocumentExtractSupport.BinaryDocumentParser parser) {
        this.documentExtract.setBinaryDocumentParser(parser);
    }

    void setWorkflowFileResolver(RuntimeWorkflowFileResolver resolver) {
        this.documentExtract.setWorkflowFileResolver(resolver);
    }

    void setSandboxConsumerService(SandboxConsumerService sandboxConsumerService) {
        this.sandboxConsumerService = sandboxConsumerService;
    }

    RuntimeGraphSpecExecutionResult executeCode(GraphSpec.Node node, RuntimeNodeExecutionContext execution) {
        Map<String, Object> config = merged(node, "codeConfig");
        Map<String, Object> context = execution.variables();
        String executionMode = WorkflowSandboxNodeContract.normalizeCodeExecutionMode(config.get("executionMode"));
        if (config.containsKey("pluginProcess") && (!Boolean.TRUE.equals(config.get("pluginProcess"))
                || !"LIGHT".equals(executionMode) || !"javascript".equals(text(config.get("language"))))) {
            return failure("GRAPH_PLUGIN_PROCESS_INVALID", "插件进程仅支持轻量 JavaScript 计算", node.getId(), "CODE");
        }
        if (!WorkflowSandboxNodeContract.CODE_EXECUTION_MODES.contains(executionMode)) {
            return failure("RUNTIME_GRAPH_CODE_EXECUTION_MODE_INVALID",
                    "代码节点 executionMode 仅支持 LIGHT、SANDBOX 或 MANAGED，不支持：" + executionMode,
                    node.getId(), "CODE");
        }
        if (WorkflowSandboxNodeContract.CODE_EXECUTION_MANAGED.equals(executionMode)) {
            return delegateAnalysis(node, execution, config);
        }
        boolean sandboxMode = WorkflowSandboxNodeContract.CODE_EXECUTION_SANDBOX.equals(executionMode);
        String language = text(config.get("language"));
        if (!StringUtils.hasText(language) || "expression".equalsIgnoreCase(language)) {
            if (sandboxMode) {
                return failure("RUNTIME_GRAPH_CODE_SANDBOX_LANGUAGE_UNSUPPORTED",
                        "独立沙箱模式仅支持 Python 或 JavaScript 代码", node.getId(), "CODE");
            }
            return executeExpressionCode(node, config, context);
        }
        boolean isJavascript = "javascript".equalsIgnoreCase(language) || "js".equalsIgnoreCase(language);
        boolean isPython = "python".equalsIgnoreCase(language)
                || "python3".equalsIgnoreCase(language)
                || "py".equalsIgnoreCase(language);
        if (!isJavascript && !isPython) {
            return failure("RUNTIME_GRAPH_CODE_LANGUAGE_INVALID",
                    "代码节点只支持 javascript、python 或 expression，不支持：" + language, node.getId(), "CODE");
        }
        Map<String, Object> inputs = new LinkedHashMap<>();
        Object rawInputs = config.get("inputs");
        if (rawInputs instanceof Map<?, ?> map) {
            map.forEach((key, value) -> inputs.put(String.valueOf(key), valueResolver.renderInputValue(value, context)));
        }
        Object output;
        List<String> logs = List.of();
        String sandboxBackend = null;
        String environmentId = WorkflowSandboxNodeContract.normalizeEnvironmentId(config.get("environmentId"));
        if (sandboxMode) {
            if (execution.cancellation().isCancelled()) {
                return failure("RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled", node.getId(), "CODE");
            }
            String userCode = text(config.get("code"));
            if (!StringUtils.hasText(userCode)) {
                return failure("RUNTIME_GRAPH_CODE_REQUIRED", "代码为空", node.getId(), "CODE");
            }
            SandboxConsumerService consumer = this.sandboxConsumerService;
            if (consumer == null) {
                return failure("RUNTIME_GRAPH_CODE_SANDBOX_UNAVAILABLE",
                        "独立代码沙箱服务未启用，拒绝在宿主机或轻量沙箱直接运行", node.getId(), "CODE");
            }
            try {
                String inputJson = objectMapper.writeValueAsString(inputs);
                String runtime = isPython ? "python" : "node";
                String wrappedCode = isPython
                        ? buildPythonSandboxWrapper(userCode)
                        : buildNodeSandboxWrapper(userCode);
                String source = workflowSandboxSource(text(context.get("workflowId")));
                SkillSandboxExecutor.ExecutionResult execResult = consumer.executeCode(
                        RuntimeTrustedExecutionContexts.identity(context),
                        source,
                        environmentId,
                        runtime,
                        wrappedCode,
                        inputJson,
                        null,
                        () -> {
                            if (execution.cancellation().isCancelled()) {
                                throw new SandboxCancelledException();
                            }
                        });
                if (execution.cancellation().isCancelled()) {
                    return failure("RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled", node.getId(), "CODE");
                }
                sandboxBackend = execResult.backend();
                if (!execResult.ok()) {
                    if (execResult.timedOut() || "SANDBOX_EXECUTION_TIMEOUT".equals(execResult.errorCode())) {
                        return failure("RUNTIME_GRAPH_CODE_TIMEOUT",
                                firstText(execResult.errorMessage(), "独立沙箱代码运行超时"), node.getId(), "CODE");
                    }
                    String errCode = firstText(execResult.errorCode(), "RUNTIME_GRAPH_CODE_FAILED");
                    String errMsg = firstText(execResult.errorMessage(), trimStderr(execResult.stderr()), "独立沙箱代码执行失败");
                    return failure(errCode, errMsg, node.getId(), "CODE");
                }
                Map<String, Object> envelope = parseSandboxEnvelope(execResult.stdout(), execResult.stderr());
                if (Boolean.FALSE.equals(envelope.get("ok"))) {
                    String errCode = firstText(text(envelope.get("code")), "RUNTIME_GRAPH_CODE_FAILED");
                    String errMsg = firstText(text(envelope.get("message")), "独立沙箱代码执行失败");
                    return failure(errCode, errMsg, node.getId(), "CODE");
                }
                output = envelope.get("result");
                if (envelope.get("logs") instanceof List<?> rawLogs && !rawLogs.isEmpty()) {
                    logs = rawLogs.stream().map(String::valueOf).toList();
                }
            } catch (SandboxCancelledException cancelled) {
                return failure("RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled", node.getId(), "CODE");
            } catch (SandboxAdminException ex) {
                return failure(ex.code(), ex.getMessage(), node.getId(), "CODE");
            } catch (RuntimeCodeSandbox.CodeFailure ex) {
                return failure(ex.code(), ex.getMessage(), node.getId(), "CODE");
            } catch (Exception ex) {
                if (execution.cancellation().isCancelled()) {
                    return failure("RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled", node.getId(), "CODE");
                }
                return failure("RUNTIME_GRAPH_CODE_FAILED", "独立沙箱代码输入或输出无法解析为 JSON", node.getId(), "CODE");
            }
        } else {
            long timeoutMs = longValue(config.get("timeoutMs"), RuntimeCodeSandbox.DEFAULT_TIMEOUT_MS);
            try {
                String inputJson = objectMapper.writeValueAsString(inputs);
                String envelopeJson = isPython
                        ? RuntimePythonCodeSandbox.runEnvelope(text(config.get("code")), inputJson, timeoutMs)
                        : Boolean.TRUE.equals(config.get("pluginProcess"))
                        ? PluginWorkerProcess.run(text(config.get("code")), inputJson, timeoutMs)
                        : RuntimeCodeSandbox.runEnvelope(text(config.get("code")), inputJson, timeoutMs);
                Map<String, Object> envelope = objectMapper.readValue(envelopeJson, new TypeReference<Map<String, Object>>() { });
                output = envelope == null ? null : envelope.get("result");
                if (envelope != null && envelope.get("logs") instanceof List<?> rawLogs && !rawLogs.isEmpty()) {
                    logs = rawLogs.stream().map(String::valueOf).toList();
                }
            } catch (RuntimeCodeSandbox.CodeFailure ex) {
                return failure(ex.code(), ex.getMessage(), node.getId(), "CODE");
            } catch (Exception ex) {
                return failure("RUNTIME_GRAPH_CODE_FAILED", "代码节点输入或输出无法转成 JSON", node.getId(), "CODE");
            }
        }
        if (!(output instanceof Map<?, ?>)) {
            return failure("RUNTIME_GRAPH_CODE_OUTPUT_INVALID",
                    isPython ? "main(inputs) 需要返回一个字典对象，例如 return {'result': 1}"
                            : "main(inputs) 需要返回一个对象，例如 return { result: 1 }",
                    node.getId(), "CODE");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> structured = new LinkedHashMap<>((Map<String, Object>) output);
        Object rawProgress = structured.get("__progress");
        boolean progressDeclared = config.get("outputs") instanceof Map<?, ?> dec && dec.containsKey("__progress");
        if (rawProgress instanceof List<?> progressItems) {
            if (!progressDeclared) {
                structured.remove("__progress");
            }
            int idx = 0;
            for (Object p : progressItems) {
                if (idx >= 32 || p == null) break;
                Map<String, Object> progressPayload = new LinkedHashMap<>();
                progressPayload.put("phase", "code.custom");
                progressPayload.put("index", idx++);
                if (p instanceof Map<?, ?> pm) {
                    pm.forEach((k, v) -> {
                        if (k != null) progressPayload.putIfAbsent(String.valueOf(k), v);
                    });
                } else {
                    progressPayload.put("message", String.valueOf(p));
                }
                execution.eventSink().onNodeProgress(node.getId(), "CODE", progressPayload);
            }
        }
        List<String> missing = new ArrayList<>();
        if (config.get("outputs") instanceof Map<?, ?> declared) {
            for (Object key : declared.keySet()) {
                if (!structured.containsKey(String.valueOf(key))) missing.add(String.valueOf(key));
            }
        }
        if (!missing.isEmpty()) {
            return failure("RUNTIME_GRAPH_CODE_OUTPUT_MISSING",
                    "代码返回的对象缺少声明的输出字段：" + String.join("、", missing), node.getId(), "CODE");
        }
        Map<String, Object> metadata = metadata(node, "CODE");
        metadata.put("structuredOutput", structured);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("language", isPython ? "python" : "javascript");
        summary.put("inputCount", inputs.size());
        summary.put("outputKeys", List.copyOf(structured.keySet()));
        if (sandboxMode) {
            summary.put("executionMode", WorkflowSandboxNodeContract.CODE_EXECUTION_SANDBOX);
            if (StringUtils.hasText(sandboxBackend)) {
                summary.put("sandboxBackend", sandboxBackend);
            }
            if (StringUtils.hasText(environmentId)) {
                summary.put("environmentId", environmentId);
            }
        }
        if (!logs.isEmpty()) {
            metadata.put("logs", logs);
            summary.put("logCount", logs.size());
        }
        metadata.put("traceSummary", summary);
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("name", "execute-node");
        step.put("detail", node.getId());
        if (!logs.isEmpty()) {
            step.put("logs", logs);
        }
        return new RuntimeGraphSpecExecutionResult(true, "RUNTIME_GRAPH_EXECUTED", serialize(structured), node.getId(),
                "CODE", List.of(step), metadata);
    }

    private RuntimeGraphSpecExecutionResult delegateAnalysis(GraphSpec.Node node, RuntimeNodeExecutionContext execution,
                                                               Map<String, Object> config) {
        var identity = RuntimeTrustedExecutionContexts.identity(execution.variables());
        if (!identity.projectTrusted() || !identity.userTrusted()
                || identity.source() == WorkflowExecutionIdentity.Source.STUDIO_PROJECT_TEST
                || identity.source() == WorkflowExecutionIdentity.Source.DEBUG_UNTRUSTED
                || RuntimeTrustedExecutionContexts.evaluation(execution.variables()).isEvaluation()) {
            return failure("GRAPH_MANAGED_FORBIDDEN", "委派需要正式运行中的可信项目和用户身份", node.getId(), "CODE");
        }
        if (managedAnalysisPort == null || !WorkflowSandboxNodeContract.validManagedTask(config)) {
            return failure("GRAPH_MANAGED_TASK_INVALID", "请检查托管执行器和任务目标", node.getId(), "CODE");
        }
        if (execution.cancellation().isCancelled()) {
            return failure("RUNTIME_GRAPH_CANCELLED", "工作流已取消", node.getId(), "CODE");
        }
        String provider = (String) config.get("executorProvider");
        // Never forward the whole Workflow input, credentials or runtime configuration to the CLI.
        String sourceRef = "wf_" + java.util.UUID.randomUUID().toString().replace("-", "");
        try {
            var job = managedAnalysisPort.submitReadOnlyAnalysis(
                    identity.tenantId(), identity.userId(), identity.projectCode(),
                    sourceRef, provider, (String) config.get("objective"));
            Map<String, Object> result = Map.of("executionId", job.executionId(), "status", job.status(),
                    "executorProvider", provider);
            var meta = metadata(node, "CODE");
            meta.put("structuredOutput", result);
            meta.put("sideEffectCommitted", true);
            meta.put("traceSummary", Map.of("executionMode", "MANAGED", "executionId", job.executionId(),
                    "executorProvider", provider, "status", job.status()));
            return new RuntimeGraphSpecExecutionResult(true, "RUNTIME_GRAPH_EXECUTED", serialize(result),
                    node.getId(), "CODE", List.of(Map.of("name", "submit-analysis", "detail", job.executionId())), meta);
        } catch (RuntimeManagedAnalysisPort.ManagedSubmissionException error) {
            return failure(error.code(), error.getMessage(), node.getId(), "CODE");
        }
    }

    static String workflowSandboxSource(String workflowId) {
        if (!StringUtils.hasText(workflowId)) {
            return "workflow/code";
        }
        String sanitized = workflowId.trim().replaceAll("[^a-zA-Z0-9._-]", "_");
        if (sanitized.isEmpty()) {
            return "workflow/code";
        }
        if (sanitized.length() > 64) {
            sanitized = sanitized.substring(0, 64);
        }
        return "workflow/" + sanitized;
    }

    static String buildPythonSandboxWrapper(String userCode) {
        String encoded = Base64.getEncoder().encodeToString(userCode.getBytes(StandardCharsets.UTF_8));
        return String.join("\n",
                "import base64, inspect, io, json, sys",
                "def __reachai_entry():",
                "  __real_out = sys.stdout.buffer",
                "  __logs = []",
                "  __log_chars = [0]",
                "  class __LogCapture(io.TextIOBase):",
                "    def __init__(self):",
                "      self._buf = ''",
                "    def write(self, s):",
                "      if not s:",
                "        return 0",
                "      text = str(s)",
                "      self._buf += text",
                "      while '\\n' in self._buf:",
                "        line, self._buf = self._buf.split('\\n', 1)",
                "        self._push(line)",
                "      return len(text)",
                "    def flush(self):",
                "      if self._buf:",
                "        self._push(self._buf)",
                "        self._buf = ''",
                "    def _push(self, line):",
                "      if len(__logs) >= 50 or __log_chars[0] >= 10000:",
                "        return",
                "      if len(line) > 500:",
                "        line = line[:500] + '...'",
                "      __log_chars[0] += len(line)",
                "      __logs.append(line)",
                "  def __emit(payload):",
                "    __real_out.write(json.dumps(payload, ensure_ascii=False).encode('utf-8'))",
                "    __real_out.flush()",
                "  __capture = __LogCapture()",
                "  try:",
                "    __raw = sys.stdin.buffer.read().decode('utf-8')",
                "    __inputs = json.loads(__raw) if __raw and __raw.strip() else {}",
                "    __src = base64.b64decode('" + encoded + "').decode('utf-8')",
                "    sys.stdout = __capture",
                "    __ns = {'__name__': '__reachai_user__'}",
                "    exec(compile(__src, 'user_code.py', 'exec'), __ns, __ns)",
                "    __fn = __ns.get('main')",
                "    if not callable(__fn):",
                "      __capture.flush()",
                "      __emit({'ok': False, 'code': 'RUNTIME_GRAPH_CODE_MAIN_MISSING', 'message': 'Python 代码里需要定义 def main(inputs): ...', 'logs': __logs})",
                "      return",
                "    __sig = inspect.signature(__fn)",
                "    __params = [p for p in __sig.parameters.values() if p.kind in (inspect.Parameter.POSITIONAL_ONLY, inspect.Parameter.POSITIONAL_OR_KEYWORD)]",
                "    __has_varkw = any(p.kind == inspect.Parameter.VAR_KEYWORD for p in __sig.parameters.values())",
                "    if len(__params) == 0 and not __has_varkw:",
                "      __res = __fn()",
                "    elif len(__params) == 1 and (__params[0].name == 'inputs' or (isinstance(__inputs, dict) and __params[0].name not in __inputs)):",
                "      __res = __fn(__inputs)",
                "    elif isinstance(__inputs, dict):",
                "      if __has_varkw:",
                "        __res = __fn(**__inputs)",
                "      else:",
                "        __kwargs = {p.name: __inputs.get(p.name) for p in __params}",
                "        __res = __fn(**__kwargs)",
                "    else:",
                "      __res = __fn(__inputs)",
                "    __capture.flush()",
                "    __emit({'ok': True, 'result': __res, 'logs': __logs})",
                "  except SyntaxError as e:",
                "    __capture.flush()",
                "    __emit({'ok': False, 'code': 'RUNTIME_GRAPH_CODE_SYNTAX_ERROR', 'message': 'Python 语法错误：' + str(e), 'logs': __logs})",
                "  except Exception as e:",
                "    __capture.flush()",
                "    __emit({'ok': False, 'code': 'RUNTIME_GRAPH_CODE_RUNTIME_ERROR', 'message': 'Python 执行出错：' + type(e).__name__ + ': ' + str(e), 'logs': __logs})",
                "__reachai_entry()");
    }

    static String buildNodeSandboxWrapper(String userCode) {
        String encoded = Base64.getEncoder().encodeToString(userCode.getBytes(StandardCharsets.UTF_8));
        return String.join("\n",
                "const fs = require('fs');",
                "(async function __reachaiEntry() {",
                "  const __realWrite = process.stdout.write.bind(process.stdout);",
                "  const __logs = [];",
                "  let __logChars = 0;",
                "  function __pushLog(level, args) {",
                "    if (__logs.length >= 50 || __logChars >= 10000) return;",
                "    const parts = [];",
                "    for (let i = 0; i < args.length; i++) {",
                "      const v = args[i];",
                "      if (typeof v === 'string') parts.push(v);",
                "      else { try { parts.push(JSON.stringify(v)); } catch (_) { parts.push(String(v)); } }",
                "    }",
                "    let line = (level === 'log' ? '' : '[' + level + '] ') + parts.join(' ');",
                "    if (line.length > 500) line = line.slice(0, 500) + '...';",
                "    __logChars += line.length;",
                "    __logs.push(line);",
                "  }",
                "  function __emit(obj) {",
                "    __realWrite(Buffer.from(JSON.stringify(obj), 'utf8'));",
                "  }",
                "  try {",
                "    const __raw = fs.readFileSync(0, 'utf8');",
                "    const __inputs = __raw && __raw.trim() ? JSON.parse(__raw) : {};",
                "    const __code = Buffer.from('" + encoded + "', 'base64').toString('utf8');",
                "    const __console = {",
                "      log: (...a) => __pushLog('log', a),",
                "      info: (...a) => __pushLog('info', a),",
                "      warn: (...a) => __pushLog('warn', a),",
                "      error: (...a) => __pushLog('error', a)",
                "    };",
                "    process.stdout.write = (chunk) => { __pushLog('log', [String(chunk).replace(/\\n$/, '')]); return true; };",
                "    let __factory;",
                "    try {",
                "      __factory = new Function('console', __code + '\\n;return typeof main === \"function\" ? main : null;');",
                "    } catch (syntaxErr) {",
                "      __emit({ ok: false, code: 'RUNTIME_GRAPH_CODE_SYNTAX', message: '代码语法错误：' + (syntaxErr && syntaxErr.message ? syntaxErr.message : String(syntaxErr)), logs: __logs });",
                "      return;",
                "    }",
                "    const __main = __factory(__console);",
                "    if (typeof __main !== 'function') {",
                "      __emit({ ok: false, code: 'RUNTIME_GRAPH_CODE_MAIN_MISSING', message: '代码里需要定义 function main(inputs) { ... }', logs: __logs });",
                "      return;",
                "    }",
                "    let __res = await Promise.resolve(__main(__inputs));",
                "    if (__res === undefined) __res = null;",
                "    __emit({ ok: true, result: __res, logs: __logs });",
                "  } catch (err) {",
                "    __emit({ ok: false, code: 'RUNTIME_GRAPH_CODE_FAILED', message: '代码运行失败：' + (err && err.message ? err.message : String(err)), logs: __logs });",
                "  }",
                "})();");
    }

    private Map<String, Object> parseSandboxEnvelope(String stdout, String stderr) {
        String trimmed = stdout == null ? "" : stdout.trim();
        if (trimmed.isEmpty()) {
            throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_FAILED",
                    StringUtils.hasText(stderr) ? ("独立沙箱执行异常：" + trimStderr(stderr)) : "独立沙箱未返回 JSON 输出");
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(trimmed, new TypeReference<Map<String, Object>>() { });
            if (parsed != null) {
                return parsed;
            }
        } catch (Exception firstFailure) {
            int lastNewline = trimmed.lastIndexOf('\n');
            if (lastNewline >= 0) {
                String lastLine = trimmed.substring(lastNewline + 1).trim();
                if (lastLine.startsWith("{")) {
                    try {
                        Map<String, Object> fallback = objectMapper.readValue(lastLine, new TypeReference<Map<String, Object>>() { });
                        if (fallback != null) {
                            return fallback;
                        }
                    } catch (Exception ignored) {
                        // Fall through to CodeFailure below.
                    }
                }
            }
        }
        throw new RuntimeCodeSandbox.CodeFailure("RUNTIME_GRAPH_CODE_FAILED", "独立沙箱输出无法解析为 JSON");
    }

    private static String trimStderr(String stderr) {
        if (!StringUtils.hasText(stderr)) {
            return null;
        }
        String clean = stderr.trim();
        return clean.length() > 300 ? clean.substring(0, 300) + "…" : clean;
    }

    private static final class SandboxCancelledException extends RuntimeException {
    }

    private RuntimeGraphSpecExecutionResult executeExpressionCode(GraphSpec.Node node,
                                                                  Map<String, Object> config,
                                                                  Map<String, Object> context) {
        Map<String, Object> structured = new LinkedHashMap<>();
        if (config.get("outputs") instanceof Map<?, ?> outputs) {
            outputs.forEach((key, value) -> structured.put(String.valueOf(key), valueResolver.renderInputValue(value, context)));
        }
        if (structured.isEmpty()) {
            return failure("RUNTIME_GRAPH_CODE_OUTPUTS_REQUIRED", "表达式模式至少需要一个输出字段", node.getId(), "CODE");
        }
        Map<String, Object> metadata = metadata(node, "CODE");
        metadata.put("structuredOutput", structured);
        metadata.put("traceSummary", Map.of("language", "expression", "outputKeys", List.copyOf(structured.keySet())));
        return success(node, "CODE", serialize(structured), metadata);
    }

    RuntimeGraphSpecExecutionResult executeListOperator(GraphSpec.Node node, RuntimeNodeExecutionContext execution) {
        Map<String, Object> config = merged(node, "listConfig");
        Map<String, Object> context = execution.variables();
        String source = text(config.get("source"));
        if (!StringUtils.hasText(source)) {
            return failure("RUNTIME_GRAPH_LIST_SOURCE_REQUIRED", "列表处理需要选择一个列表", node.getId(), "LIST_OPERATOR");
        }
        Object raw = valueResolver.renderInputValue(source, context);
        if (raw instanceof String text && text.trim().startsWith("[")) {
            try {
                raw = objectMapper.readValue(text, new TypeReference<List<Object>>() { });
            } catch (Exception ignored) {
                // Not JSON; fall through to the type check below.
            }
        }
        if (raw == null) raw = List.of();
        if (!(raw instanceof Collection<?> collection)) {
            return failure("RUNTIME_GRAPH_LIST_SOURCE_NOT_LIST", "「" + source + "」不是列表", node.getId(), "LIST_OPERATOR");
        }
        if (collection.size() > LIST_MAX_ITEMS) {
            return failure("RUNTIME_GRAPH_LIST_TOO_LARGE", "列表超过 " + LIST_MAX_ITEMS + " 项", node.getId(), "LIST_OPERATOR");
        }
        List<Object> items = new ArrayList<>(collection);
        int inputCount = items.size();
        List<String> applied = new ArrayList<>();
        Object rawOperations = config.get("operations");
        if (rawOperations instanceof List<?> operations) {
            for (Object rawOperation : operations) {
                if (!(rawOperation instanceof Map<?, ?> operation)) continue;
                String type = lower(text(operation.get("type")));
                if (!LIST_OPERATIONS.contains(type)) {
                    return failure("RUNTIME_GRAPH_LIST_OPERATION_INVALID", "不支持的列表操作：" + type,
                            node.getId(), "LIST_OPERATOR");
                }
                items = apply(type, operation, items, context);
                applied.add(type);
            }
        }
        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("items", items);
        structured.put("count", items.size());
        structured.put("first", items.isEmpty() ? null : items.get(0));
        structured.put("last", items.isEmpty() ? null : items.get(items.size() - 1));
        Map<String, Object> metadata = metadata(node, "LIST_OPERATOR");
        metadata.put("structuredOutput", structured);
        metadata.put("traceSummary", Map.of("inputCount", inputCount, "outputCount", items.size(), "operations", applied));
        return success(node, "LIST_OPERATOR", serialize(structured), metadata);
    }

    private List<Object> apply(String type, Map<?, ?> operation, List<Object> items, Map<String, Object> context) {
        String field = text(operation.get("field"));
        switch (type) {
            case "filter" -> {
                Object rawConditions = operation.get("conditions");
                List<?> list = rawConditions instanceof List<?> l ? l : List.of();
                if (list.isEmpty()) return items;
                List<Object> normalizedConditions = new ArrayList<>(list.size());
                for (Object rawCond : list) {
                    if (rawCond instanceof Map<?, ?> condMap
                            && condMap.get("left") == null && condMap.get("variable") == null
                            && condMap.get("field") != null) {
                        Map<String, Object> copy = new LinkedHashMap<>();
                        condMap.forEach((k, v) -> copy.put(String.valueOf(k), v));
                        String fieldName = text(condMap.get("field"));
                        if (StringUtils.hasText(fieldName)) {
                            copy.put("left", fieldName.startsWith("item.") ? fieldName : "item." + fieldName);
                        }
                        normalizedConditions.add(copy);
                    } else {
                        normalizedConditions.add(rawCond);
                    }
                }
                String logic = firstText(text(operation.get("logic")), "AND");
                Map<String, Object> local = new HashMap<>(context);
                // Clear outer LOOP flattened item.* keys so LIST_OPERATOR always reads its own current element.
                local.keySet().removeIf(key -> key != null && ("item".equals(key) || key.startsWith("item.")));
                List<Object> kept = new ArrayList<>();
                for (Object item : items) {
                    local.put("item", item);
                    if (conditions.evaluateConditionGroup(normalizedConditions, logic, local)) kept.add(item);
                }
                return kept;
            }
            case "sort" -> {
                boolean desc = "desc".equalsIgnoreCase(text(operation.get("order")));
                Comparator<Object> comparator = (left, right) -> compareForSort(field(left, field), field(right, field), desc);
                List<Object> sorted = new ArrayList<>(items);
                sorted.sort(comparator);
                return sorted;
            }
            case "unique" -> {
                Set<String> seen = new LinkedHashSet<>();
                List<Object> unique = new ArrayList<>();
                for (Object item : items) {
                    if (seen.add(serialize(field(item, field)))) unique.add(item);
                }
                return unique;
            }
            case "limit" -> {
                int count = (int) Math.max(0, longValue(operation.get("count"), items.size()));
                return new ArrayList<>(items.subList(0, Math.min(count, items.size())));
            }
            case "offset" -> {
                int count = (int) Math.max(0, longValue(operation.get("count"), 0));
                return count >= items.size() ? new ArrayList<>() : new ArrayList<>(items.subList(count, items.size()));
            }
            case "pluck" -> {
                if (!StringUtils.hasText(field)) return items;
                List<Object> values = new ArrayList<>();
                for (Object item : items) values.add(field(item, field));
                return values;
            }
            default -> {
                return items;
            }
        }
    }

    static Object field(Object item, String path) {
        if (!StringUtils.hasText(path)) return item;
        Object current = item;
        for (String part : path.trim().split("\\.")) {
            if (!(current instanceof Map<?, ?> map)) return null;
            current = map.get(part);
        }
        return current;
    }

    private static int compareForSort(Object left, Object right, boolean desc) {
        if (left == null && right == null) return 0;
        if (left == null) return 1;
        if (right == null) return -1;
        int cmp = compare(left, right);
        return desc ? -cmp : cmp;
    }

    private static int compare(Object left, Object right) {
        if (left == null || right == null) return left == right ? 0 : left == null ? 1 : -1;
        Double l = number(left);
        Double r = number(right);
        if (l != null && r != null) return Double.compare(l, r);
        return String.valueOf(left).compareTo(String.valueOf(right));
    }

    private static Double number(Object value) {
        if (value instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private Map<String, Object> merged(GraphSpec.Node node, String nestedKey) {
        Map<String, Object> config = node.getConfig() == null ? Map.of() : node.getConfig();
        Map<String, Object> merged = new LinkedHashMap<>();
        if (config.get(nestedKey) instanceof Map<?, ?> nested) {
            nested.forEach((key, value) -> merged.put(String.valueOf(key), value));
        }
        config.forEach((key, value) -> {
            if (!nestedKey.equals(key) && value != null) merged.put(key, value);
        });
        return merged;
    }

    private static long longValue(Object value, long fallback) {
        if (value instanceof Number number) return number.longValue();
        if (value != null) {
            try {
                return Long.parseLong(String.valueOf(value).trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private RuntimeGraphSpecExecutionResult success(GraphSpec.Node node, String type, String answer,
                                                    Map<String, Object> metadata) {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("name", "execute-node");
        step.put("detail", node.getId());
        return new RuntimeGraphSpecExecutionResult(true, "RUNTIME_GRAPH_EXECUTED", answer, node.getId(), type,
                List.of(step), metadata);
    }

    RuntimeGraphSpecExecutionResult executeFileInput(GraphSpec.Node node, RuntimeNodeExecutionContext execution) {
        Map<String, Object> config = merged(node, "fileConfig");
        var context = execution.variables();
        String expression = text(config.get("sourceExpression"));
        Object ref = StringUtils.hasText(expression) ? valueResolver.resolveContextValue(expression, context) : null;
        if (!(ref instanceof String fileRef) || !RuntimeWorkflowFileResolver.isFileRef(fileRef)) {
            return failure("RUNTIME_GRAPH_FILE_REFERENCE_REQUIRED", "文件输入需要本工作流的 reachai-file:// 引用",
                    node.getId(), "FILE_INPUT");
        }
        try {
            var document = documentExtract.extract(fileRef, "text", List.of(), text(context.get("workflowId")));
            var metadata = metadata(node, "FILE_INPUT");
            metadata.put("structuredOutput", Map.of("text", document.answer(), "charCount", document.charCount()));
            metadata.put("traceSummary", Map.of("charCount", document.charCount()));
            return success(node, "FILE_INPUT", document.answer(), metadata);
        } catch (RuntimeDocumentExtractSupport.DocumentExtractException failure) {
            return failure(failure.code(), "工作流文件解析失败", node.getId(), "FILE_INPUT", failure.retryable());
        } catch (IllegalArgumentException invalid) {
            return failure("RUNTIME_GRAPH_FILE_INPUT_INVALID", "无法读取当前工作流文件", node.getId(), "FILE_INPUT");
        }
    }

    RuntimeGraphSpecExecutionResult executeDocumentExtract(GraphSpec.Node node, RuntimeNodeExecutionContext execution) {
        Map<String, Object> config = merged(node, "documentExtractConfig");
        Map<String, Object> context = execution.variables();
        String sourceExpr = firstText(text(config.get("sourceExpression")), text(config.get("source")), "lastOutput");
        String format = firstText(text(config.get("format")), "text").toLowerCase(Locale.ROOT);
        Object resolved = valueResolver.resolveContextValue(sourceExpr, context);
        List<?> fields = config.get("fields") instanceof List<?> list ? list : List.of();
        try {
            String workflowId = text(context.get("workflowId"));
            RuntimeDocumentExtractSupport.ExtractedDocument extracted =
                    documentExtract.extract(resolved, format, fields, workflowId);
            Map<String, Object> metadata = metadata(node, "DOCUMENT_EXTRACT");
            metadata.put("format", format);
            metadata.put("structuredOutput", extracted.structuredOutput());
            metadata.put("traceSummary", Map.of(
                    "format", format,
                    "charCount", extracted.charCount(),
                    "fieldCount", extracted.fieldCount()));
            return success(node, "DOCUMENT_EXTRACT", extracted.answer(), metadata);
        } catch (RuntimeDocumentExtractSupport.DocumentExtractException extractFailure) {
            return failure(extractFailure.code(), extractFailure.getMessage(),
                    node.getId(), "DOCUMENT_EXTRACT", extractFailure.retryable());
        } catch (IllegalArgumentException invalid) {
            return failure("RUNTIME_GRAPH_DOCUMENT_EXTRACT_INVALID", invalid.getMessage(), node.getId(), "DOCUMENT_EXTRACT");
        }
    }

    private RuntimeGraphSpecExecutionResult failure(String code, String answer, String nodeId, String type) {
        return failure(code, answer, nodeId, type, false);
    }

    private RuntimeGraphSpecExecutionResult failure(String code, String answer, String nodeId, String type, boolean retryable) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("nodeId", nodeId);
        metadata.put("nodeType", type);
        if (retryable) metadata.put("retryableFailure", true);
        return new RuntimeGraphSpecExecutionResult(false, code, answer, nodeId, type, List.of(), metadata);
    }

    private static Map<String, Object> metadata(GraphSpec.Node node, String type) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("nodeId", node.getId());
        metadata.put("nodeType", type);
        return metadata;
    }

    private String serialize(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return String.valueOf(value);
        }
    }

    private static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private static String text(Object value) {
        if (value == null) return null;
        String text = String.valueOf(value);
        return StringUtils.hasText(text) ? text.trim() : null;
    }

    private static String firstText(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) return value.trim();
        }
        return null;
    }
}
