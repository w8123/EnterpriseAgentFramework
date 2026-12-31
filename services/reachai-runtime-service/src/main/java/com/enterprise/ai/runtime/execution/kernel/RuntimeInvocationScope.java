package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.runtime.execution.checkpoint.WorkflowCheckpointException;

import java.util.Map;
import java.util.UUID;

/** Server-owned identity of a workflow invocation and its nested execution position. */
record RuntimeInvocationScope(String runId, String path) {
    static final String KEY = "__workflowInvocationScope";

    static RuntimeInvocationScope from(Map<String, Object> context) {
        Object value = context.get(KEY);
        return value instanceof RuntimeInvocationScope scope ? scope : new RuntimeInvocationScope(UUID.randomUUID().toString(), "");
    }

    RuntimeInvocationScope child(String segment) {
        return new RuntimeInvocationScope(runId, path + "/" + segment);
    }

    Map<String, String> snapshot() {
        return Map.of("runId", runId, "path", path);
    }

    static RuntimeInvocationScope restore(Object value) {
        // A fresh UUID here would change write idempotency keys on replay.
        if (value instanceof Map<?, ?> map && map.get("runId") instanceof String runId
                && runId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                && map.get("path") instanceof String path && path.length() <= 4096
                && (path.isEmpty() || path.startsWith("/"))) {
            return new RuntimeInvocationScope(runId, path);
        }
        throw new WorkflowCheckpointException("RUNTIME_CHECKPOINT_SCOPE_INVALID",
                "Workflow checkpoint invocation scope is missing or invalid");
    }
}
