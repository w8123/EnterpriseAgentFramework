package com.enterprise.ai.runtime.interaction.a2ui;

import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionEventSink;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionUiRequest;

import java.util.LinkedHashMap;
import java.util.Map;

/** Gate the optional projection once at the Agent boundary. The stored Workflow request,
 * its actions and the original receipt must remain intact for other clients. */
public record WorkflowPresentation(boolean negotiated) {
    public static WorkflowPresentation forClient(Object capability, String pilots, String resolvedProject) {
        return new WorkflowPresentation(capability == AgentUiTurn.Capability.BASIC_V1
                && AgentUiTurn.projectEnabled(pilots, resolvedProject));
    }

    /** Consume all display markers before a Workflow can interpret the payload as user values. */
    public static WorkflowPresentation takeForResume(Map<String,Object> body, String pilots,
                                                      WorkflowExecutionIdentity identity) {
        body.remove(AgentUiTurn.CATALOG_KEY);
        return forClient(body.remove(AgentUiTurn.KEY), pilots, identity == null ? null : identity.projectCode());
    }

    public RuntimeAgentExecutionEventSink events(RuntimeAgentExecutionEventSink sink) {
        if (negotiated || sink == null || sink == RuntimeAgentExecutionEventSink.NOOP) return sink;
        return (event, data) -> {
            if ("ui.requested".equals(event)) sink.emit(event, withoutProjection(data));
            else if (data instanceof Map<?,?> frame && frame.containsKey("uiRequest"))
                sink.emit(event, response(copy(frame)));
            else sink.emit(event, data);
        };
    }

    public Map<String,Object> response(Map<String,Object> response) {
        if (negotiated || response == null || !response.containsKey("uiRequest")) return response;
        var original = response.get("uiRequest");
        var unprojected = withoutProjection(original);
        if (unprojected == original) return response;
        var result = new LinkedHashMap<>(response);
        result.put("uiRequest", unprojected);
        return result;
    }

    private static Object withoutProjection(Object original) {
        Object value = original instanceof WorkflowInteractionUiRequest request ? request.toMap() : original;
        if (!(value instanceof Map<?,?> card) || !(card.get("extension") instanceof Map<?,?> ext)
                || !ext.containsKey("interactionType") || !ext.containsKey("a2ui")) return original;
        var extension = copy(ext);
        extension.remove("a2ui");
        extension.remove("chartDisabled");
        var result = copy(card);
        result.put("extension", extension);
        return result;
    }

    private static Map<String,Object> copy(Map<?,?> source) {
        var result = new LinkedHashMap<String,Object>();
        source.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }
}
