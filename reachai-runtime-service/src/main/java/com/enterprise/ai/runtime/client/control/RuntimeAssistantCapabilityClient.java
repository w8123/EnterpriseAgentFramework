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
                         Boolean readOnly, Options options, AgentCapabilityScope scope, boolean catalog) {
        public SearchRequest(String tenantId, String projectCode, String externalUserId, String query, Integer limit,
                             Boolean readOnly, Options options) {
            this(tenantId, projectCode, externalUserId, query, limit, readOnly, options, null, false);
        }
        public SearchRequest(String tenantId, String projectCode, String externalUserId, String query, Integer limit, Boolean readOnly) {
            this(tenantId, projectCode, externalUserId, query, limit, readOnly, null);
        }
        public SearchRequest(String tenantId, String projectCode, String externalUserId, String query, Integer limit) {
            this(tenantId, projectCode, externalUserId, query, limit, null);
        }
    }

    record CallRequest(String tenantId, String projectCode, String externalUserId, String toolName,
                       Map<String, Object> arguments, Boolean readOnly, AgentCapabilityScope scope, String revision) {
        public CallRequest(String tenantId, String projectCode, String externalUserId, String toolName,
                           Map<String, Object> arguments, Boolean readOnly) {
            this(tenantId, projectCode, externalUserId, toolName, arguments, readOnly, null, null);
        }
        public CallRequest(String tenantId, String projectCode, String externalUserId, String toolName,
                           Map<String, Object> arguments) {
            this(tenantId, projectCode, externalUserId, toolName, arguments, null);
        }
    }

    record SearchResult(boolean available, String message, int total, List<Map<String, Object>> tools) {
    }

    record CallResult(boolean success, boolean approvalPending, Map<String, Object> output,
                      String errorCode, String message, String runId, String traceId,
                      String riskLevel, String sourceKind, String sourceRef) {
        public CallResult(boolean success, boolean approvalPending, Map<String, Object> output,
                          String errorCode, String message, String runId, String traceId) {
            this(success, approvalPending, output, errorCode, message, runId, traceId, null, null, null);
        }
    }
}
