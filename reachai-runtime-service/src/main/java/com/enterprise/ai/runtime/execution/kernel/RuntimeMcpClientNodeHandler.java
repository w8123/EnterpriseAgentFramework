package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient.HttpExecutionRequest;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient.HttpExecutionResult;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Executes external {@code MCP_CALL} nodes over Streamable HTTP (JSON-RPC 2.0 {@code tools/call}),
 * delegating transport to {@link WorkflowHttpClient} so SSRF egress policy, DNS pinning,
 * credential injection, header redaction and response size limits are uniformly enforced.
 */
final class RuntimeMcpClientNodeHandler {

    private final ObjectMapper objectMapper;
    private final WorkflowHttpClient httpClient;
    private final RuntimeNodeValueResolver valueResolver;

    RuntimeMcpClientNodeHandler(ObjectMapper objectMapper,
                                WorkflowHttpClient httpClient,
                                RuntimeNodeValueResolver valueResolver) {
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.valueResolver = valueResolver;
    }

    RuntimeGraphSpecExecutionResult executeMcpCall(GraphSpec.Node node,
                                                   RuntimeNodeExecutionContext execution) {
        Map<String, Object> context = execution.variables();
        RuntimeGraphSpecExecutionCancellation cancel = execution.cancellation();
        RuntimeEvalExecutionContext evaluation = RuntimeTrustedExecutionContexts.evaluation(context);
        if (evaluation.blocksRawExternalCalls()) {
            return evalSideEffectBlocked(node, evaluation);
        }
        if (httpClient == null) {
            return failure("RUNTIME_MCP_CLIENT_UNAVAILABLE",
                    "MCP HTTP client is unavailable", node.getId(), false);
        }

        Map<String, Object> config = mcpConfig(node);
        String rawServerUrl = resolveServerUrl(config);
        if (!StringUtils.hasText(rawServerUrl)) {
            return failure("RUNTIME_MCP_SERVER_URL_REQUIRED",
                    "MCP_CALL requires serverUrl (http:// or https://)", node.getId(), false);
        }
        String serverUrl = firstText(valueResolver.renderTemplate(rawServerUrl, context), rawServerUrl);
        if (!isHttpUrl(serverUrl)) {
            return failure("RUNTIME_MCP_SERVER_URL_INVALID",
                    "MCP_CALL serverUrl must use http:// or https://", node.getId(), false);
        }

        String rawToolName = text(config.get("toolName"));
        if (!StringUtils.hasText(rawToolName)) {
            return failure("RUNTIME_MCP_TOOL_NAME_REQUIRED",
                    "MCP_CALL requires toolName", node.getId(), false);
        }
        String toolName = firstText(valueResolver.renderTemplate(rawToolName, context), rawToolName);

        Map<String, Object> arguments = renderArguments(config, context);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json, text/event-stream");
        headers.putAll(renderStringMap(mapValue(config.get("headers")), context));

        String requestId = "wf-mcp-" + UUID.randomUUID();
        Map<String, Object> rpcBody = new LinkedHashMap<>();
        rpcBody.put("jsonrpc", "2.0");
        rpcBody.put("id", requestId);
        rpcBody.put("method", "tools/call");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("name", toolName);
        params.put("arguments", arguments);
        rpcBody.put("params", params);

        String serializedBody;
        try {
            serializedBody = objectMapper.writeValueAsString(rpcBody);
        } catch (Exception ex) {
            return failure("RUNTIME_MCP_REQUEST_SERIALIZE_FAILED",
                    "MCP_CALL failed to serialize JSON-RPC request: " + ex.getMessage(),
                    node.getId(), false);
        }

        if (cancel.isCancelled()) {
            return cancelled(node.getId());
        }

        int timeoutMs = intValue(config.get("timeoutMs"), WorkflowHttpClient.DEFAULT_TIMEOUT_MS);
        HttpExecutionResult httpResult = httpClient.execute(new HttpExecutionRequest(
                "POST",
                serverUrl,
                Map.of(),
                headers,
                "json",
                serializedBody,
                timeoutMs,
                text(config.get("credentialRef")),
                RuntimeTrustedExecutionContexts.identity(context),
                null,
                false));

        if (cancel.isCancelled()) {
            return cancelled(node.getId());
        }

        Map<String, Object> metadata = nodeMetadata(node);
        Map<String, Object> traceSummary = new LinkedHashMap<>(httpResult.traceSummary());
        traceSummary.put("toolName", toolName);
        metadata.put("traceSummary", traceSummary);
        boolean retryableTransportFailure = !httpResult.success()
                && (httpResult.retryableFailure()
                || httpClient.isRetryableStatus(httpResult.statusCode())
                || "RUNTIME_HTTP_TIMEOUT".equals(httpResult.code())
                || "RUNTIME_HTTP_CONNECT_FAILED".equals(httpResult.code()));
        metadata.put("retryableFailure", retryableTransportFailure);

        if (!httpResult.success()) {
            metadata.put("structuredOutput", httpResult.structuredOutput());
            return new RuntimeGraphSpecExecutionResult(
                    false, httpResult.code(), httpResult.body(), node.getId(), "MCP_CALL",
                    List.of(step("execute-node", node.getId())), metadata);
        }

        Map<String, Object> envelope = parseJsonRpcEnvelope(httpResult, requestId);
        if (envelope == null) {
            metadata.put("retryableFailure", false);
            return new RuntimeGraphSpecExecutionResult(
                    false, "RUNTIME_MCP_INVALID_RESPONSE",
                    "MCP server returned an invalid JSON-RPC response",
                    node.getId(), "MCP_CALL",
                    List.of(step("execute-node", node.getId())), metadata);
        }

        Object rpcError = envelope.get("error");
        if (rpcError != null) {
            metadata.put("retryableFailure", false);
            metadata.put("rpcError", rpcError);
            String errMsg = formatRpcError(rpcError);
            traceSummary.put("isError", true);
            return new RuntimeGraphSpecExecutionResult(
                    false, "RUNTIME_MCP_RPC_ERROR", errMsg,
                    node.getId(), "MCP_CALL",
                    List.of(step("execute-node", node.getId())), metadata);
        }

        Map<String, Object> resultObj = mapValue(envelope.get("result"));
        if (resultObj == null) {
            resultObj = Map.of();
        }
        boolean isError = Boolean.TRUE.equals(resultObj.get("isError"));
        Object rawContent = resultObj.get("content");
        Object structuredContent = resultObj.get("structuredContent");
        String extractedText = extractContentText(rawContent);
        String answer;
        if (StringUtils.hasText(extractedText)) {
            answer = extractedText;
        } else if (structuredContent != null) {
            answer = serializeSafely(structuredContent);
        } else {
            answer = serializeSafely(resultObj);
        }

        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("toolName", toolName);
        structured.put("serverUrl", httpResult.urlSummary());
        structured.put("content", rawContent == null ? List.of() : rawContent);
        structured.put("text", extractedText);
        if (structuredContent != null) {
            structured.put("structuredContent", structuredContent);
        }
        structured.put("isError", isError);
        structured.put("durationMs", httpResult.durationMs());

        metadata.put("structuredOutput", structured);
        metadata.put("retryableFailure", false);
        traceSummary.put("isError", isError);

        if (isError) {
            String message = StringUtils.hasText(answer)
                    ? answer
                    : ("MCP tool returned error: " + toolName);
            return new RuntimeGraphSpecExecutionResult(
                    false, "RUNTIME_MCP_TOOL_ERROR", message,
                    node.getId(), "MCP_CALL",
                    List.of(step("execute-node", node.getId())), metadata);
        }

        return new RuntimeGraphSpecExecutionResult(
                true, "RUNTIME_GRAPH_EXECUTED", answer,
                node.getId(), "MCP_CALL",
                List.of(step("execute-node", node.getId())), metadata);
    }

    private Map<String, Object> parseJsonRpcEnvelope(HttpExecutionResult httpResult, String expectedId) {
        if (httpResult.parsedBody() instanceof Map<?, ?> parsedMap) {
            return copyMap(parsedMap);
        }
        String body = httpResult.body();
        if (!StringUtils.hasText(body)) {
            return null;
        }
        String contentType = httpResult.contentType() == null
                ? ""
                : httpResult.contentType().toLowerCase(Locale.ROOT);
        if (contentType.contains("text/event-stream") || body.contains("\ndata:") || body.startsWith("data:")) {
            Map<String, Object> matchedById = null;
            Map<String, Object> lastCandidate = null;
            StringBuilder dataBuf = new StringBuilder();
            String[] lines = body.replace("\r\n", "\n").replace("\r", "\n").split("\n", -1);
            for (String line : lines) {
                if (line.startsWith("data:")) {
                    if (!dataBuf.isEmpty()) {
                        dataBuf.append('\n');
                    }
                    dataBuf.append(line.substring(5).trim());
                } else if (line.trim().isEmpty() && !dataBuf.isEmpty()) {
                    Map<String, Object> candidate = tryParseObject(dataBuf.toString());
                    dataBuf.setLength(0);
                    if (candidate != null && (candidate.containsKey("result") || candidate.containsKey("error"))) {
                        lastCandidate = candidate;
                        if (expectedId != null && expectedId.equals(String.valueOf(candidate.get("id")))) {
                            matchedById = candidate;
                        }
                    }
                }
            }
            if (!dataBuf.isEmpty()) {
                Map<String, Object> candidate = tryParseObject(dataBuf.toString());
                if (candidate != null && (candidate.containsKey("result") || candidate.containsKey("error"))) {
                    lastCandidate = candidate;
                    if (expectedId != null && expectedId.equals(String.valueOf(candidate.get("id")))) {
                        matchedById = candidate;
                    }
                }
            }
            if (matchedById != null) return matchedById;
            if (lastCandidate != null) return lastCandidate;
        }
        return tryParseObject(body);
    }

    private Map<String, Object> tryParseObject(String raw) {
        if (!StringUtils.hasText(raw)) return null;
        String trimmed = raw.trim();
        if (!trimmed.startsWith("{")) return null;
        try {
            return objectMapper.readValue(trimmed, new TypeReference<Map<String, Object>>() { });
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String extractContentText(Object rawContent) {
        if (rawContent instanceof CharSequence cs) {
            return cs.toString();
        }
        if (!(rawContent instanceof List<?> blocks)) {
            return "";
        }
        List<String> texts = new ArrayList<>();
        for (Object item : blocks) {
            if (item instanceof Map<?, ?> block) {
                Object textVal = block.get("text");
                if (textVal instanceof CharSequence cs && StringUtils.hasText(cs.toString())) {
                    texts.add(cs.toString());
                }
            } else if (item instanceof CharSequence cs && StringUtils.hasText(cs.toString())) {
                texts.add(cs.toString());
            }
        }
        return String.join("\n", texts);
    }

    private String formatRpcError(Object rpcError) {
        if (rpcError instanceof Map<?, ?> errMap) {
            Object code = errMap.get("code");
            String msg = text(errMap.get("message"));
            if (code != null && StringUtils.hasText(msg)) {
                return "MCP JSON-RPC error (" + code + "): " + msg;
            }
            if (StringUtils.hasText(msg)) {
                return "MCP JSON-RPC error: " + msg;
            }
        }
        return "MCP JSON-RPC error: " + serializeSafely(rpcError);
    }

    private Map<String, Object> renderArguments(Map<String, Object> config, Map<String, Object> context) {
        Map<String, Object> raw = mapValue(config.get("inputMapping"));
        if (raw == null || raw.isEmpty()) {
            raw = mapValue(config.get("arguments"));
        }
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> rendered = new LinkedHashMap<>();
        raw.forEach((key, value) -> {
            if (StringUtils.hasText(key)) {
                rendered.put(key.trim(), valueResolver.renderInputValue(value, context));
            }
        });
        return rendered;
    }

    private Map<String, String> renderStringMap(Map<String, Object> raw, Map<String, Object> context) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Map<String, String> rendered = new LinkedHashMap<>();
        raw.forEach((key, value) -> {
            if (!StringUtils.hasText(key) || value == null) return;
            String str = String.valueOf(value);
            rendered.put(key.trim(), valueResolver.renderTemplate(str, context));
        });
        return rendered;
    }

    static boolean allowsAutomaticMcpRetry(GraphSpec.Node node) {
        Map<String, Object> raw = node == null || node.getConfig() == null ? Map.of() : node.getConfig();
        if (Boolean.TRUE.equals(raw.get("retryAllowNonIdempotent"))
                || "true".equalsIgnoreCase(text(raw.get("retryAllowNonIdempotent")))) {
            return true;
        }
        Map<String, Object> nested = mapValue(raw.get("mcpConfig"));
        return nested != null && (Boolean.TRUE.equals(nested.get("retryAllowNonIdempotent"))
                || "true".equalsIgnoreCase(text(nested.get("retryAllowNonIdempotent"))));
    }

    private Map<String, Object> mcpConfig(GraphSpec.Node node) {
        Map<String, Object> raw = node.getConfig() == null ? Map.of() : node.getConfig();
        Map<String, Object> merged = new LinkedHashMap<>();
        Map<String, Object> nested = mapValue(raw.get("mcpConfig"));
        if (nested != null) {
            merged.putAll(nested);
        }
        raw.forEach((key, value) -> {
            if (!"mcpConfig".equals(key) && value != null) {
                merged.put(key, value);
            }
        });
        return merged;
    }

    private static String resolveServerUrl(Map<String, Object> config) {
        String serverUrl = text(config.get("serverUrl"));
        if (StringUtils.hasText(serverUrl)) {
            return serverUrl;
        }
        String serverRef = text(config.get("serverRef"));
        if (StringUtils.hasText(serverRef)
                && (isHttpUrl(serverRef) || serverRef.contains("{{"))) {
            return serverRef;
        }
        return null;
    }

    private static boolean isHttpUrl(String value) {
        if (!StringUtils.hasText(value)) return false;
        String lower = value.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private RuntimeGraphSpecExecutionResult evalSideEffectBlocked(GraphSpec.Node node,
                                                                  RuntimeEvalExecutionContext evaluation) {
        Map<String, Object> metadata = nodeMetadata(node);
        metadata.put("evalMode", evaluation.mode().name());
        if (evaluation.experimentId() != null) {
            metadata.put("experimentId", evaluation.experimentId());
        }
        if (evaluation.itemId() != null) {
            metadata.put("itemId", evaluation.itemId());
        }
        return new RuntimeGraphSpecExecutionResult(
                false,
                "EVAL_SIDE_EFFECT_BLOCKED",
                "Eval execution blocks external MCP_CALL nodes",
                node.getId(),
                "MCP_CALL",
                List.of(step("eval-side-effect-blocked", node.getId())),
                metadata);
    }

    private RuntimeGraphSpecExecutionResult cancelled(String nodeId) {
        return failure("RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled", nodeId, false);
    }

    private RuntimeGraphSpecExecutionResult failure(String code, String answer, String nodeId, boolean retryable) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("nodeId", nodeId);
        metadata.put("nodeType", "MCP_CALL");
        metadata.put("retryableFailure", retryable);
        return new RuntimeGraphSpecExecutionResult(false, code, answer, nodeId, "MCP_CALL", List.of(), metadata);
    }

    private static Map<String, Object> nodeMetadata(GraphSpec.Node node) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("nodeId", node.getId());
        metadata.put("nodeType", "MCP_CALL");
        return metadata;
    }

    private static Map<String, Object> step(String name, String detail) {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("name", name);
        step.put("detail", detail);
        return step;
    }

    private String serializeSafely(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return String.valueOf(value);
        }
    }

    private static Map<String, Object> copyMap(Map<?, ?> source) {
        Map<String, Object> map = new LinkedHashMap<>();
        source.forEach((k, v) -> {
            if (k != null) map.put(String.valueOf(k), v);
        });
        return map;
    }

    private static Map<String, Object> mapValue(Object raw) {
        if (!(raw instanceof Map<?, ?> source)) {
            return null;
        }
        return copyMap(source);
    }

    private static String text(Object value) {
        if (value == null) return null;
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }

    private static String firstText(String... values) {
        for (String v : values) {
            if (StringUtils.hasText(v)) return v.trim();
        }
        return null;
    }

    private static int intValue(Object raw, int fallback) {
        if (raw instanceof Number n) return n.intValue();
        if (raw != null) {
            try {
                return Integer.parseInt(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }
}
