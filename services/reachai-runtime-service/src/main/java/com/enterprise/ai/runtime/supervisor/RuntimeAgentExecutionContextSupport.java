package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.execution.TrustedControlTiming;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Separates untrusted turn input, stored continuations and timing supplied by Control. */
final class RuntimeAgentExecutionContextSupport {
    private RuntimeAgentExecutionContextSupport() {
    }

    static Map<String, Object> normalizeInitialContext(Map<String, Object> request) {
        Map<String, Object> body = normalizeContext(request);
        body.remove("__supervisorContinuation");
        body.remove("__blockedWorkflowTools");
        body.remove("__resumeExistingTrace");
        body.remove(RuntimeAgentExecutionService.DEBUG_CONFIG_VERSION_KEY);
        return body;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> normalizeContext(Map<String, Object> request) {
        Map<String, Object> body = request == null ? new LinkedHashMap<>() : new LinkedHashMap<>(request);
        Map<String, Object> metadata = body.get("metadata") instanceof Map<?, ?> raw
                ? new LinkedHashMap<>((Map<String, Object>) raw)
                : new LinkedHashMap<>();
        // Clients must not forge Control-owned timing fields via body or metadata.
        body.remove("controlTiming");
        body.remove("workspaceResult");
        stripForgedControlKeys(body);
        stripForgedControlKeys(metadata);
        metadata.remove("workspaceResult");
        for (String key : List.of("tenantId", "appId", "externalUserId", "globalUserId",
                "projectCode", "roles", "pageInstanceId", "origin", "entryType", "replayOfTraceId")) {
            if (!body.containsKey(key) && metadata.containsKey(key)) body.put(key, metadata.get(key));
            if (!metadata.containsKey(key) && body.containsKey(key)) metadata.put(key, body.get(key));
        }
        // Always replace metadata so stripped forged control.* keys cannot linger on the original map.
        if (metadata.isEmpty()) {
            body.remove("metadata");
        } else {
            body.put("metadata", metadata);
        }
        return body;
    }

    @SuppressWarnings("unchecked")
    static void mergeControlTiming(Map<String, Object> response, TrustedControlTiming controlTiming) {
        if (response == null || controlTiming == null || controlTiming.isEmpty()) {
            return;
        }
        Object rawMeta = response.get("metadata");
        Map<String, Object> metadata = rawMeta instanceof Map<?, ?> map
                ? new LinkedHashMap<>((Map<String, Object>) map)
                : new LinkedHashMap<>();
        metadata.putAll(controlTiming.toMetadataEntries());
        response.put("metadata", metadata);
    }

    private static void stripForgedControlKeys(Map<String, Object> map) {
        if (map == null || map.isEmpty()) {
            return;
        }
        map.keySet().removeIf(key -> key != null && (key.startsWith("control.") || "controlTiming".equals(key)));
    }
}
