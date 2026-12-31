package com.enterprise.ai.runtime.client.control;

import com.enterprise.ai.common.agent.AgentCapabilityScope;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;
import java.util.Map;

/**
 * Control owns what a business system publishes to employees, who may call it, write approval and
 * audit. Runtime only asks, naming the employee it verified for the chat session.
 */
@FeignClient(
        name = "reachai-control-assistant-capability",
        url = "${services.control-service.url:http://localhost:18603}",
        configuration = RuntimeAgentSkillInternalAuthFeignConfig.class)
public interface RuntimeAssistantCapabilityClient {

    @PostMapping("/internal/control/assistant-capabilities/scoped-search")
    SearchResult search(@RequestBody SearchRequest request);

    @PostMapping("/internal/control/assistant-capabilities/scoped-call")
    CallResult call(@RequestBody CallRequest request);

    /** Every read-only capability the account may call, for generating evaluation questions. */
    @PostMapping("/internal/control/assistant-capabilities/scoped-read-catalog")
    SearchResult readCatalog(@RequestBody SearchRequest request);

    /**
     * {@code readOnly=true} (automatic evaluation): Control shows and runs only READ capabilities,
     * whatever the account could otherwise do.
     */
    record Options(boolean hybrid, String embeddingModelInstanceId, String rerankModelInstanceId) {}

    record SearchRequest(String tenantId, String projectCode, String externalUserId, String query, Integer limit,
                         Boolean readOnly, Options options, AgentCapabilityScope scope, boolean catalog, List<String> queries) {
        public SearchRequest(String tenantId, String projectCode, String externalUserId, String query, Integer limit,
                             Boolean readOnly, Options options, AgentCapabilityScope scope, boolean catalog) {
            this(tenantId, projectCode, externalUserId, query, limit, readOnly, options, scope, catalog, null);
        }
    }

    record InputDefaults(int version, String identitySource, boolean memoryRead, String agentId, String sessionId,
                         String turnId) {}

    record CallRequest(String tenantId, String projectCode, String externalUserId, String toolName,
                       Map<String, Object> arguments, Boolean readOnly, AgentCapabilityScope scope, String revision,
                       @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                       InputDefaults inputDefaults) {
    }

    record SearchResult(boolean available, String message, int total, List<Map<String, Object>> tools,
                        Map<String, Object> projectSemantics, Map<String,Object> discovery) {
        public SearchResult(boolean available, String message, int total, List<Map<String, Object>> tools,
                            Map<String, Object> projectSemantics) {
            this(available, message, total, tools, projectSemantics, Map.of());
        }
        public SearchResult(boolean available, String message, int total, List<Map<String, Object>> tools) {
            this(available, message, total, tools, Map.of());
        }
    }

    record CallResult(boolean success, boolean approvalPending, Map<String, Object> output,
                      String errorCode, String message, String runId, String traceId,
                      String riskLevel, String sourceKind, String sourceRef,
                      @com.fasterxml.jackson.annotation.JsonProperty("_semanticContext") Map<String, Object> semanticContext,
                      List<String> appliedDefaults) {
        public CallResult(boolean success, boolean approvalPending, Map<String, Object> output,
                          String errorCode, String message, String runId, String traceId,
                          String riskLevel, String sourceKind, String sourceRef, Map<String, Object> semanticContext) {
            this(success, approvalPending, output, errorCode, message, runId, traceId, riskLevel, sourceKind, sourceRef,
                    semanticContext, List.of());
        }
        public CallResult(boolean success, boolean approvalPending, Map<String, Object> output,
                          String errorCode, String message, String runId, String traceId,
                          String riskLevel, String sourceKind, String sourceRef) {
            this(success, approvalPending, output, errorCode, message, runId, traceId, riskLevel, sourceKind, sourceRef, null);
        }
    }
}
