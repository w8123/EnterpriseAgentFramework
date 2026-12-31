package com.enterprise.ai.control.mcp.application.port;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Shared navigation and continuation metadata. Only ordinary user choices may advertise a submit operation. */
public final class McpDecisionView {
    private McpDecisionView() {}

    public static Map<String, Object> pending(String kind, String path, String readTool, Map<String, Object> arguments) {
        return pending(kind, path, Map.of("executor", "reachai_read", "tool", readTool, "arguments", arguments));
    }

    /** A standalone read-only MCP App tool resumes directly, without an inner gateway operation. */
    public static Map<String, Object> pending(String kind, String path, Map<String, Object> resume) {
        var decision = new LinkedHashMap<String, Object>();
        decision.put("kind", kind);
        decision.put("reviewPath", path);
        decision.put("resume", resume);
        return decision;
    }

    public static Map<String, Object> input(String tool, Map<String, Object> arguments, String field) {
        return Map.of("executor", "reachai_write_draft", "tool", tool, "arguments", arguments, "requiredInput", List.of(field));
    }
}
