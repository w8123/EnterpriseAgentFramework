package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.execution.AgentInputSessionService;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.interaction.a2ui.AgentUiTurn;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Rebuild just the verified input context shared by all planners. Never overlay the form on a run. */
record SupervisorInputContinuation(AgentInputSessionService sessions, AgentInputSessionService.Owner owner,
                                   AgentInputSessionService.Reply reply, String interactionId) {
    Map<String, Object> restore(String agentLookup, Map<String, Object> request) {
        var identity = owner.identity();
        var saved = reply.continuation();
        var next = new LinkedHashMap<String, Object>();
        next.put("agentId", agentLookup);
        next.put("sessionId", owner.sessionId());
        next.put("tenantId", identity.tenantId());
        next.put("userId", identity.userId());
        if (owner.projectCode() != null) next.put("projectCode", owner.projectCode());
        if (request.get("entryType") != null) next.put("entryType", request.get("entryType"));
        next.put("roles", identity.source() == WorkflowExecutionIdentity.Source.EMBED_SESSION
                ? identity.roles() : request.getOrDefault("roles", List.of()));
        next.put("message", saved.get("question"));
        if (saved.get("modelInstanceId") instanceof String model) next.put("modelInstanceId", model);
        next.put("traceId", reply.traceId());
        next.put("__memoryTurnId", request.get("__memoryTurnId"));
        next.put("__resumeExistingTrace", true);
        next.put(AgentUiTurn.KEY, new AgentUiTurn(sessions, owner,
                AgentUiTurn.restore(saved, reply.values()), saved.get("components"), interactionId,
                Boolean.TRUE.equals(saved.get("typedInput")))
                .savePlanner((String) saved.get("plannerBinding"),
                        saved.get("plannerUsage") instanceof Map<?,?> usage ? usage : Map.of()));
        return next;
    }
}
