package com.enterprise.ai.runtime.client.control;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;
import java.util.Map;

/**
 * Runtime-to-Control signed client for controlled Agentic personal-memory tools.
 * Identity and project scope are populated exclusively by Runtime from verified execution state.
 */
@FeignClient(
        name = "reachai-control-personal-memory",
        url = "${services.control-service.url:http://localhost:18603}",
        configuration = RuntimeAgentSkillInternalAuthFeignConfig.class)
public interface RuntimePersonalMemoryClient {

    @PostMapping("/internal/control/personal-memories/agent-tool")
    ToolResponse execute(@RequestBody ToolRequest request);

    record ToolRequest(
            String identitySource,
            String tenantId,
            String userId,
            String projectCode,
            String agentId,
            String agentKey,
            String sessionId,
            String traceId,
            boolean allowRead,
            boolean allowWrite,
            String operation,
            String query,
            Integer limit,
            Long memoryId,
            String title,
            String content,
            String kind,
            String scope,
            List<String> tags,
            String userMessage,
            String requestId,
            String expectedRevision,
            Boolean skipMemory) {
        public ToolRequest(String identitySource, String tenantId, String userId, String projectCode,
                           String agentId, String agentKey, String sessionId, String traceId, boolean allowRead,
                           boolean allowWrite, String operation, String query, Integer limit, Long memoryId,
                           String title, String content, String kind, String scope, List<String> tags) {
            this(identitySource, tenantId, userId, projectCode, agentId, agentKey, sessionId, traceId,
                    allowRead, allowWrite, operation, query, limit, memoryId, title, content, kind, scope, tags,
                    null, null, null, null);
        }
    }

    record ToolResponse(
            boolean success,
            String action,
            Long memoryId,
            String kind,
            String layer,
            String layerName,
            String groupName,
            String title,
            String message,
            List<Map<String, Object>> memories,
            boolean truncated,
            String errorCode,
            Map<String, Object> context,
            Boolean allowRead,
            Boolean allowWrite,
            String revision,
            String pendingId) {
    }
}
