package com.enterprise.ai.runtime.execution;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Status-only read model for project Workflow confirmations. No user identity, input or result data. */
@Service
@RequiredArgsConstructor
public class RuntimeFlowConfirmationQuery {
    private final RuntimeInteractionSessionMapper sessions;

    public record Confirmation(String id, String traceId, String projectCode, String tenantId, String agentId,
                               String workflowId, Long workflowVersionId, String nodeId, String status,
                               String decision, String completion) {}

    public List<Confirmation> byTraces(Collection<String> traceIds) {
        var ids = List.copyOf(traceIds);
        var result = new ArrayList<Confirmation>();
        for (int i = 0; i < ids.size(); i += 400) {
            result.addAll(sessions.selectFlowConfirmations(ids.subList(i, Math.min(i + 400, ids.size()))));
        }
        return List.copyOf(result);
    }
}
