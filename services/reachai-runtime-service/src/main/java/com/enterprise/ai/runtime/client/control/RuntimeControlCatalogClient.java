package com.enterprise.ai.runtime.client.control;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.cloud.openfeign.FeignClient;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.Map;

@FeignClient(name = "reachai-control-service", url = "${services.control-service.url:http://localhost:18603}",
        configuration = RuntimeAgentSkillInternalAuthFeignConfig.class)
public interface RuntimeControlCatalogClient {

    @PostMapping("/internal/control/agent-plugins/resolve")
    List<AgentPlugin> resolveAgentPlugins(@RequestBody JsonNode references);

    record AgentPlugin(String pluginId, String version, String sha256, String extensionId,
                       String kind, JsonNode definition, JsonNode tool) {}

    @PostMapping("/internal/control/prompts/resolve")
    List<PromptFragment> resolvePrompts(@RequestBody PromptRequest request);

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record PromptRequest(Long projectId, List<PromptReference> references, String appKind, String appId) {
        public PromptRequest(Long projectId, List<PromptReference> references) {
            this(projectId, references, null, null);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record PromptReference(String key, Integer version, Long templateId, String label) {
        public PromptReference(String key, Integer version) {
            this(key, version, null, null);
        }
    }
    record PromptFragment(String key, int version, String content) { }

    @GetMapping("/internal/control/page-actions/lookup")
    PageActionCatalogEntry getPageAction(@RequestParam("projectCode") String projectCode,
                                         @RequestParam("pageKey") String pageKey,
                                         @RequestParam("actionKey") String actionKey);

    @PostMapping("/internal/control/page-action-effects/resolve")
    TrustedPageEffectApproval resolvePageEffect(@RequestBody TrustedPageEffectRequest request);

    record TrustedPageEffectRequest(String projectCode, String pageKey, String actionKey) { }

    record TrustedPageEffectApproval(Long approvalId, long revision, Long pageId, Long actionId,
                                     String projectCode, String pageKey, String actionKey,
                                     String effect, String catalogHash, String implementationVersion,
                                     String targetAlias, String actionTitle, String actionDescription,
                                     String routePattern, Object inputSchema, Map<String, String> fieldLabels, boolean active) { }

    @GetMapping("/internal/control/page-actions")
    List<PageActionCatalogEntry> listPageActions(
            @RequestParam("projectCode") String projectCode,
            @RequestParam("pageKey") String pageKey,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam("limit") int limit);

    @PostMapping("/internal/control/page-bridge/execute")
    PageBridgeExecutionResponse executePageBridge(@RequestBody PageBridgeExecutionRequest request);

    @PostMapping("/internal/control/page-bridge/resolve-context")
    PageBridgeContextResolution resolvePageBridgeContext(@RequestBody PageBridgeContextResolutionRequest request);

    /** Whose business identity a scheduled Automation acts as; re-asked before every run. */
    @PostMapping("/internal/control/automation-run-as/resolve")
    AutomationRunAsResolution resolveAutomationRunAs(@RequestBody AutomationRunAsRequest request);

    /** 「用员工自己的令牌调用」: what to call a business system with for this employee. Never log the answer. */
    @PostMapping("/internal/control/employee-business-tokens/resolve")
    EmployeeBusinessTokenResolution resolveEmployeeBusinessToken(
            @RequestBody EmployeeBusinessTokenSubject subject);

    @PostMapping("/internal/control/employee-business-tokens/expired")
    Map<String, Object> employeeBusinessTokenExpired(@RequestBody EmployeeBusinessTokenSubject subject);

    record EmployeeBusinessTokenSubject(String tenantId, String projectCode, String externalUserId) {
    }

    record EmployeeBusinessTokenResolution(String mode, List<String> origins, String token) {
        @Override
        public String toString() {
            return "EmployeeBusinessTokenResolution[mode=" + mode + ", origins=" + origins
                    + ", token=" + (token == null ? "none" : "***") + "]";
        }
    }

    record AutomationRunAsRequest(String tenantId, String actorId, Long projectId, String projectCode,
                                  String targetType, String mode) {
    }

    record AutomationRunAsResolution(String code, String tenantId, String externalUserId, List<String> roles) {
        public boolean resolved() {
            return "RESOLVED".equals(code);
        }
    }

    record PageActionCatalogEntry(
            Long id,
            String projectCode,
            String pageKey,
            String actionKey,
            String title,
            String description,
            String riskLevel,
            boolean confirmRequired,
            String permissionKey,
            Object inputSchema,
            Object outputSchema,
            Object sampleArgs,
            List<String> allowedAgentIds,
            String implementationRef,
            Object metadata,
            String status
    ) {
    }

    record PageBridgeExecutionRequest(String sessionId,
                                      String projectCode,
                                      String agentId,
                                      String currentPageKey,
                                      String targetPageKey,
                                      String targetRoute,
                                      String actionKey,
                                      Map<String, Object> args,
                                      boolean confirmRequired,
                                      int confirmationTimeoutMs,
                                      int executionTimeoutMs,
                                      String identitySource,
                                      String identityTenantId,
                                      String identityUserId,
                                      String supervisorTraceId,
                                      String resumeNavigationRequestId,
                                      String navigationInteractionId,
                                      Long effectApprovalId,
                                      Long effectApprovalRevision,
                                      String effectCatalogHash) {
    }

    record PageBridgeExecutionResponse(boolean success,
                                       String code,
                                       String status,
                                       Object data,
                                       List<Map<String, Object>> phases) {
    }

    record PageBridgeContextResolutionRequest(String sessionId, String projectCode) {
    }

    record PageBridgeContextResolution(boolean resolved,
                                       String code,
                                       String message,
                                       String sessionId,
                                       String projectCode,
                                       String agentId,
                                       String currentPageKey,
                                       String pageInstanceId,
                                       String route) {
    }
}
