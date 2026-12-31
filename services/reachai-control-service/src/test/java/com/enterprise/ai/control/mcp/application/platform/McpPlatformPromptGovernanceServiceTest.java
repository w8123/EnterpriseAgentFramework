package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.identity.PlatformAiApprovalService;
import com.enterprise.ai.control.identity.PlatformAiConnectionService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.mcp.application.port.McpPlatformProjectStorePort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformPromptRegistryPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class McpPlatformPromptGovernanceServiceTest {

    private final McpPlatformPromptRegistryPort prompts = mock(McpPlatformPromptRegistryPort.class);
    private final McpPlatformProjectStorePort stores = mock(McpPlatformProjectStorePort.class);
    private final PlatformAiApprovalService approvals = mock(PlatformAiApprovalService.class);
    private final McpPlatformPromptGovernanceService service =
            new McpPlatformPromptGovernanceService(prompts, stores, approvals, new ObjectMapper());

    private final PlatformAiConnectionService.ConnectionIdentity actor =
            new PlatformAiConnectionService.ConnectionIdentity(
                    31L,
                    "CODEX",
                    new PlatformAuthenticatedSession(
                            new PlatformPrincipal(42L, "dev", "开发者"),
                            "session",
                            null,
                            List.of(),
                            List.of("workflow:read", "workflow:write", "runops:read"),
                            List.of()));

    @Test
    void publishAndLabelChangesFreezeTemplateVersionAndRejectConcurrentDrift() {
        stubPromptList(2, Map.of("production", 1, "staging", 2));

        Map<String, Object> fields = Map.of(
                "name", "售后回复模板",
                "systemTemplate", "你是售后专家",
                "userTemplate", "订单 {{orderId}} 诉求：{{issue}}");
        service.requestPromptChange(actor, "PUBLISH_VERSION", "crm-service", "refund_reply", null, null, fields, "inv-1");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> frozen = ArgumentCaptor.forClass(Map.class);
        verify(approvals).prepare(eq(actor), eq("PROMPT_REGISTRY_CHANGE"),
                eq("PROMPT:crm-service:refund_reply"), frozen.capture());
        when(approvals.claim(actor, "apr-1", "PROMPT_REGISTRY_CHANGE"))
                .thenReturn(new PlatformAiApprovalService.Claim(
                        "apr-1", "PROMPT_REGISTRY_CHANGE", "PROMPT:crm-service:refund_reply", frozen.getValue()));

        // Concurrent version drift (v2 -> v3) during approval -> 409 conflict
        stubPromptList(3, Map.of("production", 1, "staging", 2));
        assertEquals(409, service.executeApprovedPromptChange(actor, "apr-1").getStatusCode().value());
        verify(prompts, never()).call(any(), eq(McpPlatformPromptRegistryPort.Operation.PUBLISH_VERSION), any(), any(), any());

        // Unchanged version -> executes once and marks SUCCEEDED
        stubPromptList(2, Map.of("production", 1, "staging", 2));
        doReturn(ResponseEntity.ok(ApiResult.ok(Map.of("version", 3))))
                .when(prompts).call(actor.session(), McpPlatformPromptRegistryPort.Operation.PUBLISH_VERSION,
                        "crm-service", "refund_reply", fields);
        assertEquals(200, service.executeApprovedPromptChange(actor, "apr-1").getStatusCode().value());
        verify(approvals).finish(actor, "apr-1", "SUCCEEDED", null);
    }

    @Test
    void gatewayAndPermissionPolicyClassifyPromptCheckpointAndStoreTools() {
        Map<String, McpPlatformToolSupport.Tool> byName = new LinkedHashMap<>();
        for (McpPlatformToolSupport.Tool t : McpPlatformPromptCheckpointStoreTools.TOOLS) {
            byName.put(t.name(), t);
            assertTrue(McpPlatformPermissionPolicy.allowed(actor, t)
                            || "reachai_eval_dataset_version_from_feedback".equals(t.name()),
                    "Expected tool allowed for workflow+runops actor: " + t.name());
        }
        assertEquals("reachai_prompt_execute_approved_change",
                McpPlatformGatewayTools.pairedApprovalTool("reachai_prompt_request_change", byName));
        assertTrue(McpPlatformGatewayTools.modulesOf("reachai_prompts_list").contains("workflow"));
        assertTrue(McpPlatformGatewayTools.modulesOf("reachai_workflow_execution_checkpoints").contains("run_eval_automation"));
        assertTrue(McpPlatformGatewayTools.modulesOf("reachai_project_store_search").contains("project_onboarding"));
    }

    @Test
    void onlyAnEmptySuccessfulListCanEstablishANewPrompt() {
        for (Object invalid : List.of(List.of(), ApiResult.ok(Map.of()), ApiResult.ok(List.of(Map.of("promptKey", "refund_reply"))),
                ApiResult.ok(List.of(Map.of("promptKey", "refund_reply", "labels", Map.of(), "latestVersion", 1.5))))) {
            doReturn(ResponseEntity.ok(invalid)).when(prompts).call(actor.session(), McpPlatformPromptRegistryPort.Operation.LIST,
                    "crm-service", null, Map.of());
            assertEquals(502, service.requestPromptChange(actor, "PUBLISH_VERSION", "crm-service", "refund_reply",
                    null, null, Map.of("name", "退款"), "inv").getStatusCode().value());
        }
        org.mockito.Mockito.verifyNoInteractions(approvals);
        doReturn(ResponseEntity.ok(ApiResult.ok(List.of()))).when(prompts)
                .call(actor.session(), McpPlatformPromptRegistryPort.Operation.LIST, "crm-service", null, Map.of());
        assertEquals(200, service.requestPromptChange(actor, "PUBLISH_VERSION", "crm-service", "refund_reply",
                null, null, Map.of("name", "退款"), "inv").getStatusCode().value());
    }

    private void stubPromptList(int latestVersion, Map<String, Integer> labels) {
        doReturn(ResponseEntity.ok(ApiResult.ok(List.of(Map.of(
                "projectCode", "crm-service",
                "promptKey", "refund_reply",
                "latestVersion", latestVersion,
                "labels", labels)))))
                .when(prompts).call(actor.session(), McpPlatformPromptRegistryPort.Operation.LIST,
                        "crm-service", null, Map.of());
    }
}
