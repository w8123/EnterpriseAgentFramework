package com.enterprise.ai.common.page;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;

/** Internal Runtime/Control contract. Only trusted Runtime supplies caller and policy. */
public final class AssistantPageContract {
    private AssistantPageContract() {}

    public record Caller(String tenantId, String projectCode, String externalUserId, String agentId,
                         String sessionId, List<String> roles, Map<String, List<String>> permissionRoles) {}

    public record Search(Caller caller, String query, String pageKey, boolean pagesOnly, int limit,
                         boolean hybrid, String embeddingModelInstanceId, String rerankModelInstanceId) {}

    public record Pin(String pageKey, String actionKey, Long approvalId, long revision, String catalogHash) {}

    public record Candidate(Pin pin, String pageName, String title, String targetAlias, String effect,
                            Map<String, String> fieldLabels, JsonNode inputSchema) {}

    public record Call(Caller caller, Pin pin, boolean navigationOnly, Map<String, Object> arguments,
                       String traceId) {}

    public record Result(boolean success, String code, Object data) {}
}
