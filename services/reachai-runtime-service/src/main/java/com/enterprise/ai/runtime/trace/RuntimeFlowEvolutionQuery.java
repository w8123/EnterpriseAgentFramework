package com.enterprise.ai.runtime.trace;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** Trace-owned read model. Never expose raw requests, answers or workflow metadata in a review. */
public interface RuntimeFlowEvolutionQuery {
    List<Map<String, Object>> findEvolutionEmbedRuns(List<String> projectCodes, LocalDateTime since, int limit);

    /** Indexed batch lookup. The Agent owner resolves each workflow version from the run's configuration ID. */
    List<Map<String, Object>> findEvolutionSpansByTraceIds(Collection<String> traceIds);

    /** Confirm that a durable interaction belongs to a real approval node in this exact Workflow invocation. */
    record ApprovalNode(String interactionId, String traceId, String projectCode, String tenantId, String agentId,
                        String workflowId, Long workflowVersionId, String nodeId) {}

    java.util.Set<String> verifiedApprovalIds(Collection<ApprovalNode> nodes);
}
