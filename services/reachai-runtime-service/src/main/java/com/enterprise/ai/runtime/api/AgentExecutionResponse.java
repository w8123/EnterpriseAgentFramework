package com.enterprise.ai.runtime.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/** HTTP and SSE interpretation shared by the public and authenticated Agent entry points. */
public final class AgentExecutionResponse {
    private AgentExecutionResponse() { }

    public static void emitTerminal(Map<String, Object> result, Map<String, Object> request,
                                    boolean diagnostics, BiConsumer<String, Object> send) {
        if (isSupervisorCancelled(result)) return;
        if (isExecutionFailure(result)) {
            Map<String, Object> error = toExecutionErrorPayload(result, request);
            if (!diagnostics) {
                error.remove("metadata");
                error.remove("traceId");
                error.put("success", false);
                error.put("answer", error.get("message"));
                if (request != null) putIfPresentStatic(error, "agentId", request.get("agentId"));
            }
            send.accept("execution.error", error);
            return;
        }
        boolean waiting = isInteractionWaiting(result);
        Object answer = result.get("answer");
        if (!waiting && !isContentStreamed(result) && answer != null && !String.valueOf(answer).isEmpty()) {
            send.accept("message.delta", Map.of("text", String.valueOf(answer)));
        }
        if (result.get("uiRequest") != null) send.accept("ui.requested", result.get("uiRequest"));
        if (waiting) {
            Map<String, Object> pending = new LinkedHashMap<>();
            pending.put("status", "WAITING_USER");
            if (result.get("metadata") instanceof Map<?, ?> metadata) {
                putIfPresentStatic(pending, "interactionId", metadata.get("interactionId"));
            }
            putIfPresentStatic(pending, "uiRequest", result.get("uiRequest"));
            send.accept("turn.waiting", pending);
        }
        send.accept("execution.completed", result);
    }

    public static ResponseEntity<Map<String, Object>> responseForAgentResult(Map<String, Object> result) {
        if (result == null) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of(
                    "success", false,
                    "code", "AGENT_EXECUTION_FAILED"));
        }
        String code = agentResultCode(result);
        if ("RUNTIME_INTERACTION_FORBIDDEN".equals(code)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(result);
        }
        if ("RUNTIME_INTERACTION_CONFLICT".equals(code)
                || "RUNTIME_SESSION_OWNERSHIP_CONFLICT".equals(code)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(result);
        }
        if ("RUNTIME_INTERACTION_EXPIRED".equals(code)) {
            return ResponseEntity.status(HttpStatus.GONE).body(result);
        }
        if ("RUNTIME_INTERACTION_NOT_FOUND".equals(code)
                || "RUNTIME_INTERACTION_SESSION_REQUIRED".equals(code)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(result);
        }
        if ("RUNTIME_INTERACTION_CANCELLED".equals(code)
                || "RUNTIME_INTERACTION_NOT_WAITING".equals(code)
                || "RUNTIME_INTERACTION_GRAPH_MISSING".equals(code)
                || "RUNTIME_INTERACTION_TRACE_MISSING".equals(code)
                || "RUNTIME_INTERACTION_CONTINUATION_INVALID".equals(code)) {
            return ResponseEntity.badRequest().body(result);
        }
        return ResponseEntity.ok(result);
    }

    static String agentResultCode(Map<String, Object> result) {
        if (result == null) {
            return null;
        }
        Object direct = result.get("code");
        if ("SUPERVISOR_CANCELLED".equals(direct) || "RUNTIME_SESSION_OWNERSHIP_CONFLICT".equals(direct)
                || direct != null && String.valueOf(direct).startsWith("RUNTIME_INTERACTION_")) {
            return String.valueOf(direct);
        }
        Object metadata = result.get("metadata");
        if (metadata instanceof Map<?, ?> map && map.get("code") != null) {
            return String.valueOf(map.get("code"));
        }
        return direct == null ? null : String.valueOf(direct);
    }

    static boolean isExecutionFailure(Map<String, Object> result) {
        if (result == null) {
            return true;
        }
        if (isInteractionWaiting(result)) {
            return false;
        }
        Object success = result.get("success");
        return Boolean.FALSE.equals(success) || "false".equalsIgnoreCase(String.valueOf(success));
    }

    static boolean isInteractionWaiting(Map<String, Object> result) {
        if (result == null) return false;
        if (result.get("waiting") instanceof Boolean waiting) return waiting;
        if (result.get("metadata") instanceof Map<?, ?> meta
                && (Boolean.TRUE.equals(meta.get("waiting")) || Boolean.TRUE.equals(meta.get("interactionPending")))) {
            return true;
        }
        String code = agentResultCode(result);
        return "AGENT_INPUT_REQUIRED".equals(code) || "RUNTIME_GRAPH_INTERACTION_WAITING".equals(code)
                || "SUPERVISOR_CONFIRMATION_REQUIRED".equals(code);
    }

    static boolean isSupervisorCancelled(Map<String, Object> result) {
        return "SUPERVISOR_CANCELLED".equals(agentResultCode(result));
    }

    /**
     * 将 Agent 执行失败结果收口为 execution.error 载荷（不含 reasoning/prompt/凭证）。
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> toExecutionErrorPayload(Map<String, Object> result, Map<String, Object> request) {
        if (result == null) result = Map.of();
        Map<String, Object> payload = new LinkedHashMap<>();
        Map<String, Object> metadata = result.get("metadata") instanceof Map<?, ?> raw
                ? new LinkedHashMap<>((Map<String, Object>) raw)
                : new LinkedHashMap<>();
        String code = firstNonBlank(agentResultCode(result), "AGENT_EXECUTION_FAILED");
        String message = firstNonBlank(
                text(result.get("answer")),
                text(result.get("message")),
                text(metadata.get("message")),
                "Agent 执行失败");
        String traceId = firstNonBlank(text(metadata.get("traceId")), text(result.get("traceId")));
        String sessionId = firstNonBlank(
                text(result.get("sessionId")),
                text(metadata.get("sessionId")),
                request == null ? null : text(request.get("sessionId")));

        payload.put("code", code);
        payload.put("message", message);
        putIfPresentStatic(payload, "traceId", traceId);
        putIfPresentStatic(payload, "sessionId", sessionId);

        Map<String, Object> modelMeta = metadata.get("model") instanceof Map<?, ?> rawModel
                ? new LinkedHashMap<>((Map<String, Object>) rawModel)
                : new LinkedHashMap<>();
        Map<String, Object> safeMeta = sanitizeErrorMetadata(metadata);
        Object finishReason = firstNonNull(metadata.get("finishReason"), modelMeta.get("finishReason"));
        Object modelInstanceId = firstNonNull(metadata.get("modelInstanceId"), modelMeta.get("modelInstanceId"));
        putIfPresentStatic(safeMeta, "finishReason", finishReason);
        putIfPresentStatic(safeMeta, "modelInstanceId", modelInstanceId);
        Object usage = firstNonNull(metadata.get("usage"), modelMeta.get("usage"));
        if (usage instanceof Map<?, ?> usageMap) {
            safeMeta.put("usage", new LinkedHashMap<>((Map<String, Object>) usageMap));
        }
        Object counts = firstNonNull(metadata.get("eventCounts"), modelMeta.get("eventCounts"));
        if (counts instanceof Map<?, ?> countMap) {
            safeMeta.put("eventCounts", new LinkedHashMap<>((Map<String, Object>) countMap));
        }
        // 提升诊断计数到 metadata，便于前端/Trace 直接读取
        for (String key : List.of(
                "contentDeltaCount", "reasoningDeltaCount", "reasoningLength",
                "toolCallDeltaCount", "assembledToolCallCount", "consumedAnyEvent",
                "completedReceived", "emittedPublicContent", "contentLength")) {
            Object value = firstNonNull(metadata.get(key), modelMeta.get(key));
            putIfPresentStatic(safeMeta, key, value);
        }
        if (!safeMeta.isEmpty()) {
            payload.put("metadata", safeMeta);
        }
        return payload;
    }

    private static Object firstNonNull(Object... values) {
        if (values == null) {
            return null;
        }
        for (Object value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    static Map<String, Object> sanitizeErrorMetadata(Map<String, Object> source) {
        Map<String, Object> safe = new LinkedHashMap<>();
        if (source == null) {
            return safe;
        }
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            String key = entry.getKey();
            if (key == null) {
                continue;
            }
            String lower = key.toLowerCase();
            if (lower.contains("reasoningcontent")
                    || lower.contains("reasoning_content")
                    || lower.contains("prompt")
                    || lower.contains("apikey")
                    || lower.contains("authorization")
                    || lower.contains("credential")
                    || "exception".equals(lower)
                    || "model".equals(lower)
                    || "answer".equals(lower)) {
                // model 诊断由调用方提升安全字段；不整包拷贝以免夹带 reasoning 正文
                continue;
            }
            Object value = entry.getValue();
            if (value instanceof String text && text.length() > 500) {
                continue;
            }
            if (value instanceof Map<?, ?> nested) {
                @SuppressWarnings("unchecked")
                Map<String, Object> nestedSafe = sanitizeErrorMetadata(new LinkedHashMap<>((Map<String, Object>) nested));
                if (!nestedSafe.isEmpty()) {
                    safe.put(key, nestedSafe);
                }
                continue;
            }
            safe.put(key, value);
        }
        return safe;
    }

    private static void putIfPresentStatic(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.isBlank() || "null".equals(text) ? null : text;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static boolean isContentStreamed(Map<String, Object> result) {
        Object metadata = result.get("metadata");
        if (!(metadata instanceof Map<?, ?> meta)) {
            return false;
        }
        Object model = meta.get("model");
        if (model instanceof Map<?, ?> modelMeta) {
            Object flagged = modelMeta.get("contentStreamed");
            if (Boolean.TRUE.equals(flagged) || "true".equalsIgnoreCase(String.valueOf(flagged))) {
                return true;
            }
        }
        Object flagged = meta.get("contentStreamed");
        return Boolean.TRUE.equals(flagged) || "true".equalsIgnoreCase(String.valueOf(flagged));
    }

}
