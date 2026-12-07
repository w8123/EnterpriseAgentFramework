package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Sandboxed Studio debug node output pinning/mocking and variable overrides.
 *
 * <p>Strictly restricted to {@link WorkflowExecutionIdentity.Source#DEBUG_UNTRUSTED} runs:
 * any non-debug execution unconditionally discards pinned outputs before node dispatch, and
 * checkpoints never serialize pinned entries.</p>
 */
public final class RuntimeDebugPinSupport {

    public static final String CONTEXT_KEY = "__reachaiRuntimeDebugPinnedOutputs";
    private static final int MAX_PINNED_NODES = 32;
    private static final Set<String> FORBIDDEN_OVERRIDE_KEYS = Set.of(
            "traceId", "supervisorTraceId", "runId", "sys", "env",
            RuntimeTrustedExecutionContexts.IDENTITY_CONTEXT_KEY,
            RuntimeTrustedExecutionContexts.EVAL_CONTEXT_KEY,
            CONTEXT_KEY);

    private RuntimeDebugPinSupport() {
    }

    /** Wraps pinned outputs in a non-JSON server-only holder so raw JSON inputs cannot forge it. */
    public static final class PinnedOutputs {
        private final Map<String, Object> outputs;

        private PinnedOutputs(Map<String, Object> outputs) {
            this.outputs = outputs;
        }

        public boolean has(String nodeId) {
            return StringUtils.hasText(nodeId) && outputs.containsKey(nodeId.trim());
        }

        public Object get(String nodeId) {
            return StringUtils.hasText(nodeId) ? outputs.get(nodeId.trim()) : null;
        }

        public int size() {
            return outputs.size();
        }
    }

    public static void bindPinnedOutputs(Map<String, Object> context, Object rawPinnedOutputs) {
        if (context == null) return;
        context.remove(CONTEXT_KEY);
        if (!(rawPinnedOutputs instanceof Map<?, ?> raw) || raw.isEmpty()) {
            return;
        }
        Map<String, Object> safe = new LinkedHashMap<>();
        int count = 0;
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (count >= MAX_PINNED_NODES) break;
            if (entry.getKey() == null) continue;
            String nodeId = String.valueOf(entry.getKey()).trim();
            if (!StringUtils.hasText(nodeId)) continue;
            safe.put(nodeId, entry.getValue());
            count++;
        }
        if (!safe.isEmpty()) {
            context.put(CONTEXT_KEY, new PinnedOutputs(safe));
        }
    }

    public static void sanitizeContextForIdentity(Map<String, Object> context, WorkflowExecutionIdentity identity) {
        if (context == null) return;
        boolean debugAllowed = identity != null && identity.source() == WorkflowExecutionIdentity.Source.DEBUG_UNTRUSTED;
        Object raw = context.get(CONTEXT_KEY);
        if (!debugAllowed || !(raw instanceof PinnedOutputs)) {
            context.remove(CONTEXT_KEY);
        }
    }

    @SuppressWarnings("unchecked")
    public static void applySafeVariableOverrides(Map<String, Object> context, Object rawOverrides) {
        if (context == null || !(rawOverrides instanceof Map<?, ?> overrides) || overrides.isEmpty()) {
            return;
        }
        for (Map.Entry<?, ?> entry : overrides.entrySet()) {
            if (entry.getKey() == null) continue;
            String key = String.valueOf(entry.getKey()).trim();
            if (!StringUtils.hasText(key) || key.startsWith("__") || FORBIDDEN_OVERRIDE_KEYS.contains(key)) {
                continue;
            }
            Object value = entry.getValue();
            if (("params".equals(key) || "var".equals(key) || "nodeOutput".equals(key))
                    && value instanceof Map<?, ?> nestedOverride) {
                Map<String, Object> target = context.get(key) instanceof Map<?, ?> existing
                        ? new LinkedHashMap<>((Map<String, Object>) existing)
                        : new LinkedHashMap<>();
                nestedOverride.forEach((nk, nv) -> {
                    if (nk != null) target.put(String.valueOf(nk), nv);
                });
                context.put(key, target);
                continue;
            }
            if (key.startsWith("params.") || key.startsWith("var.")) {
                String ns = key.startsWith("params.") ? "params" : "var";
                String child = key.substring(ns.length() + 1);
                if (StringUtils.hasText(child)) {
                    Map<String, Object> target = context.get(ns) instanceof Map<?, ?> existing
                            ? new LinkedHashMap<>((Map<String, Object>) existing)
                            : new LinkedHashMap<>();
                    target.put(child, value);
                    context.put(ns, target);
                    context.put(key, value);
                }
                continue;
            }
            context.put(key, value);
        }
    }

    static RuntimeGraphSpecExecutionResult resolvePinnedResult(GraphSpec.Node node,
                                                               Map<String, Object> context,
                                                               ObjectMapper objectMapper) {
        if (node == null || context == null) return null;
        Object raw = context.get(CONTEXT_KEY);
        if (!(raw instanceof PinnedOutputs pinned) || !pinned.has(node.getId())) {
            return null;
        }
        Object mocked = pinned.get(node.getId());
        String answer;
        if (mocked == null) {
            answer = "";
        } else if (mocked instanceof CharSequence cs) {
            answer = cs.toString();
        } else {
            try {
                answer = objectMapper.writeValueAsString(mocked);
            } catch (Exception ignored) {
                answer = String.valueOf(mocked);
            }
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("nodeId", node.getId());
        metadata.put("nodeType", node.getType());
        metadata.put("pinned", true);
        metadata.put("structuredOutput", mocked);
        metadata.put("traceSummary", Map.of("pinned", true, "source", "studio-debug-pin"));
        if (mocked instanceof Map<?, ?> map && map.get("route") != null) {
            metadata.put("route", String.valueOf(map.get("route")));
        }
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("name", "execute-node");
        step.put("detail", node.getId());
        step.put("pinned", true);
        return new RuntimeGraphSpecExecutionResult(
                true, "RUNTIME_GRAPH_NODE_PINNED", answer, node.getId(), node.getType(), List.of(step), metadata);
    }
}
