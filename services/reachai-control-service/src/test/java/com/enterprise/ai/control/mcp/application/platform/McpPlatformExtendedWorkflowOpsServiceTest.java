package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiApprovalService;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.mcp.application.port.McpPlatformExtendedWorkflowOpsPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformExtendedWorkflowOpsPort.Operation;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class McpPlatformExtendedWorkflowOpsServiceTest {

    private static final String INV_1 = "11111111-2222-4333-8444-555555555555";

    private final McpPlatformExtendedWorkflowOpsPort port = mock(McpPlatformExtendedWorkflowOpsPort.class);
    private final PlatformAiApprovalService approvals = mock(PlatformAiApprovalService.class);
    private final McpPlatformExtendedWorkflowOpsService service =
            new McpPlatformExtendedWorkflowOpsService(port, approvals, new ObjectMapper());

    private final ConnectionIdentity actor = new ConnectionIdentity(
            77L,
            "CODEX",
            new PlatformAuthenticatedSession(
                    new PlatformPrincipal(88L, "ops-dev", "平台研发"),
                    "sess-77",
                    null,
                    List.of("DEVELOPER"),
                    List.of(
                            PlatformPermissions.PLATFORM_READ,
                            PlatformPermissions.PLATFORM_WRITE,
                            PlatformPermissions.AGENT_READ,
                            PlatformPermissions.AGENT_WRITE,
                            PlatformPermissions.AGENT_PUBLISH,
                            PlatformPermissions.AGENT_EVALUATE,
                            PlatformPermissions.WORKFLOW_READ,
                            PlatformPermissions.WORKFLOW_WRITE,
                            PlatformPermissions.WORKFLOW_PUBLISH,
                            PlatformPermissions.MCP_HUB_READ,
                            PlatformPermissions.MCP_WRITE_APPROVAL_MANAGE,
                            PlatformPermissions.BUSINESS_USER_READ,
                            PlatformPermissions.BUSINESS_USER_MANAGE),
                    List.of(new PlatformPermissionGrant("*", "GLOBAL", "*"))));

    @Test
    void toolsCatalogExposesReadOnlyEvolutionAndPairsApprovedWrites() {
        assertEquals(15, McpPlatformExtendedWorkflowOpsTools.TOOLS.size());
        Set<String> names = new java.util.LinkedHashSet<>();
        for (McpPlatformToolSupport.Tool tool : McpPlatformExtendedWorkflowOpsTools.TOOLS) {
            names.add(tool.name());
            assertTrue(McpPlatformExtendedWorkflowOpsTools.supports(tool.name()));
            if (tool.name().startsWith("reachai_flow_evolution_")) {
                assertTrue(tool.readOnly());
                assertEquals(PlatformPermissions.AGENT_READ, tool.permission());
            } else {
                assertFalse(tool.readOnly(), "Mutating tool must set readOnly=false: " + tool.name());
            }
        }
        assertFalse(McpPlatformExtendedWorkflowOpsTools.supports("reachai_unknown_tool"));
        assertThrows(McpDomainException.class, () ->
                McpPlatformExtendedWorkflowOpsTools.dispatch(service, actor, "reachai_unknown_tool", Map.of()));

        // Verify every _request_ tool has its matching _execute_approved_ counterpart
        for (String name : names) {
            if (name.contains("_request_")) {
                String paired = name.replace("_request_", "_execute_approved_");
                assertTrue(names.contains(paired), "Missing paired execute tool for " + name + " -> " + paired);
            }
        }
    }

    @Test
    void sopReadsAreHiddenWithoutWorkflowReadWhileExperienceRemainsVisible() {
        var agentReader = new ConnectionIdentity(77L, "CODEX", new PlatformAuthenticatedSession(
                actor.session().user(), "session", null, List.of(), List.of(PlatformPermissions.AGENT_READ),
                List.of(new PlatformPermissionGrant(PlatformPermissions.AGENT_READ, "PROJECT", "erp"))));
        for (var tool : McpPlatformExtendedWorkflowOpsTools.TOOLS) {
            if (!tool.name().startsWith("reachai_flow_evolution_")) continue;
            assertTrue(McpPlatformPermissionPolicy.allowed(actor, tool), tool.name());
            assertEquals(!tool.name().contains("_sop_"), McpPlatformPermissionPolicy.allowed(agentReader, tool), tool.name());
        }
    }

    @Test
    void flowEvolutionRequiresProjectAndExactSuggestionWindow() {
        String list = "reachai_flow_evolution_experience_list";
        assertThrows(McpDomainException.class, () -> McpPlatformExtendedWorkflowOpsTools.dispatch(service, actor, list, Map.of()));
        McpPlatformExtendedWorkflowOpsTools.dispatch(service, actor, list, Map.of("projectCode", "erp"));
        verify(port).call(actor.session(), Operation.FLOW_EVOLUTION_EXPERIENCE_LIST, "erp", null, Map.of());
        var selection = Map.<String,Object>of("agentId", "bot", "workflowId", "wf", "workflowVersionId", 8L,
                "toolName", "find", "nodeId", "branch", "action", "SKIP", "days", 30);
        var args = new LinkedHashMap<>(selection);
        args.put("projectCode", "erp");
        String preview = "reachai_flow_evolution_sop_preview";
        McpPlatformExtendedWorkflowOpsTools.dispatch(service, actor, preview, args);
        McpPlatformExtendedWorkflowOpsTools.dispatch(service, actor, "reachai_flow_evolution_sop_effects", args);
        verify(port).call(actor.session(), Operation.FLOW_EVOLUTION_SOP_PREVIEW, "erp", null, selection);
        verify(port).call(actor.session(), Operation.FLOW_EVOLUTION_SOP_EFFECTS, "erp", null, selection);
        args.put("days", 14);
        assertThrows(McpDomainException.class, () -> McpPlatformExtendedWorkflowOpsTools.dispatch(service, actor, preview, args));
        args.put("days", 30);
        args.remove("workflowVersionId");
        assertThrows(McpDomainException.class, () -> McpPlatformExtendedWorkflowOpsTools.dispatch(service, actor, preview, args));
        org.mockito.Mockito.verifyNoMoreInteractions(port, approvals);
    }

    @Test
    void pageCopilotProvisionFreezesProjectStateRejectsDriftAndHandles4xxAndUnknown() {
        stubPageCopilotInspect(101L, "erp-core", null, null);

        McpPlatformExtendedWorkflowOpsTools.dispatch(service, actor, "reachai_page_copilot_request_provision",
                Map.of("projectId", 101L, "modelInstanceId", "llm-qwen-max", "invocationId", INV_1));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> frozen = ArgumentCaptor.forClass(Map.class);
        verify(approvals).prepare(eq(actor), eq(PlatformAiApprovalService.PAGE_COPILOT_PROVISION),
                eq("PAGE_COPILOT:101"), frozen.capture());
        when(approvals.claim(actor, "apr-copilot-1", PlatformAiApprovalService.PAGE_COPILOT_PROVISION))
                .thenReturn(new PlatformAiApprovalService.Claim(
                        "apr-copilot-1", PlatformAiApprovalService.PAGE_COPILOT_PROVISION,
                        "PAGE_COPILOT:101", frozen.getValue()));

        // Concurrent provisioning created the page copilot during review -> 409 conflict
        stubPageCopilotInspect(101L, "erp-core", "ag-existing", 3L);
        ResponseEntity<?> drifted = McpPlatformExtendedWorkflowOpsTools.dispatch(
                service, actor, "reachai_page_copilot_execute_approved_provision",
                Map.of("approvalId", "apr-copilot-1"));
        assertEquals(409, drifted.getStatusCode().value());
        assertEquals(Map.of("code", McpPlatformExtendedWorkflowOpsService.PAGE_COPILOT_STATE_CHANGED), drifted.getBody());
        verify(port, never()).call(any(), eq(Operation.PAGE_COPILOT_PROVISION), any(), any(), any());
        verify(approvals).finish(actor, "apr-copilot-1", "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");

        // Unchanged state -> executes once and succeeds
        stubPageCopilotInspect(101L, "erp-core", null, null);
        doReturn(ResponseEntity.ok(Map.of("schema", "agent-provisioning.v2", "createdAgent", true)))
                .when(port).call(actor.session(), Operation.PAGE_COPILOT_PROVISION, "101", null,
                        Map.of("modelInstanceId", "llm-qwen-max"));
        ResponseEntity<?> ok = service.executeApprovedPageCopilotProvision(actor, "apr-copilot-1");
        assertEquals(200, ok.getStatusCode().value());
        verify(approvals).finish(actor, "apr-copilot-1", "SUCCEEDED", null);

        // 4xx rejection from controller -> marks FAILED
        doReturn(ResponseEntity.status(409).body(Map.of("code", "SUPERVISOR_PROVISIONING_NOT_READY")))
                .when(port).call(actor.session(), Operation.PAGE_COPILOT_PROVISION, "101", null,
                        Map.of("modelInstanceId", "llm-qwen-max"));
        ResponseEntity<?> rejected = service.executeApprovedPageCopilotProvision(actor, "apr-copilot-1");
        assertEquals(409, rejected.getStatusCode().value());
        verify(approvals).finish(actor, "apr-copilot-1", "FAILED", "PLATFORM_APPROVAL_PAGE_COPILOT_REJECTED");

        // 5xx / timeout -> marks UNKNOWN and returns 202
        doThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "upstream timeout"))
                .when(port).call(actor.session(), Operation.PAGE_COPILOT_PROVISION, "101", null,
                        Map.of("modelInstanceId", "llm-qwen-max"));
        ResponseEntity<?> unknown = service.executeApprovedPageCopilotProvision(actor, "apr-copilot-1");
        assertEquals(202, unknown.getStatusCode().value());
        assertEquals("UNKNOWN", ((Map<?, ?>) unknown.getBody()).get("status"));
        verify(approvals).finish(actor, "apr-copilot-1", "UNKNOWN", "PLATFORM_APPROVAL_EXECUTION_UNKNOWN");
    }

    @Test
    void pageCopilotRequestPropagatesPermissionDenialAndValidatesInput() {
        assertEquals(400, service.requestPageCopilotProvision(actor, 0L, null, INV_1).getStatusCode().value());

        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "missing project permission"))
                .when(port).call(eq(actor.session()), eq(Operation.PAGE_COPILOT_INSPECT), eq("102"), any(), any());
        assertEquals(403, service.requestPageCopilotProvision(actor, 102L, null, INV_1).getStatusCode().value());
    }

    @Test
    void activityInsightGenerateFreezesStateRejectsDriftAndDoesNotResendOnUnknown() {
        assertEquals(400, service.requestActivityInsightGenerate(actor, "crm-service", 120, null, INV_1)
                .getStatusCode().value());

        stubActivityInspect("crm-service", true, "PENDING");
        McpPlatformExtendedWorkflowOpsTools.dispatch(service, actor, "reachai_mcp_usage_activity_request_generate",
                Map.of("projectCode", "crm-service", "days", 14, "modelInstanceId", "llm-1", "invocationId", INV_1));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> frozen = ArgumentCaptor.forClass(Map.class);
        verify(approvals).prepare(eq(actor), eq(PlatformAiApprovalService.ACTIVITY_INSIGHT_GENERATE),
                eq("ACTIVITY_INSIGHT:crm-service"), frozen.capture());
        when(approvals.claim(actor, "apr-act-1", PlatformAiApprovalService.ACTIVITY_INSIGHT_GENERATE))
                .thenReturn(new PlatformAiApprovalService.Claim(
                        "apr-act-1", PlatformAiApprovalService.ACTIVITY_INSIGHT_GENERATE,
                        "ACTIVITY_INSIGHT:crm-service", frozen.getValue()));

        // Concurrent insight status change during review -> 409 conflict
        stubActivityInspect("crm-service", true, "RECOMMENDED");
        ResponseEntity<?> drifted = McpPlatformExtendedWorkflowOpsTools.dispatch(
                service, actor, "reachai_mcp_usage_activity_execute_approved_generate",
                Map.of("approvalId", "apr-act-1"));
        assertEquals(409, drifted.getStatusCode().value());
        assertEquals(Map.of("code", McpPlatformExtendedWorkflowOpsService.ACTIVITY_INSIGHT_STATE_CHANGED), drifted.getBody());
        verify(port, never()).call(any(), eq(Operation.ACTIVITY_INSIGHTS_GENERATE), any(), any(), any());

        // Unchanged -> executes once
        stubActivityInspect("crm-service", true, "PENDING");
        Map<String, Object> expectedCmd = new LinkedHashMap<>();
        expectedCmd.put("days", 14);
        expectedCmd.put("modelInstanceId", "llm-1");
        doReturn(ResponseEntity.ok(Map.of("days", 14, "flows", 3, "ai", true)))
                .when(port).call(actor.session(), Operation.ACTIVITY_INSIGHTS_GENERATE, "crm-service", null, expectedCmd);
        assertEquals(200, service.executeApprovedActivityInsightGenerate(actor, "apr-act-1").getStatusCode().value());
        verify(approvals).finish(actor, "apr-act-1", "SUCCEEDED", null);

        // Runtime exception during model mining -> marks UNKNOWN (202), never resends
        doThrow(new RuntimeException("connection reset"))
                .when(port).call(actor.session(), Operation.ACTIVITY_INSIGHTS_GENERATE, "crm-service", null, expectedCmd);
        ResponseEntity<?> unknown = service.executeApprovedActivityInsightGenerate(actor, "apr-act-1");
        assertEquals(202, unknown.getStatusCode().value());
        assertEquals("UNKNOWN", ((Map<?, ?>) unknown.getBody()).get("status"));
    }

    @Test
    void businessUserUpdateIgnoresPassiveLastSeenAtButRejectsConcurrentProfileDrift() {
        assertEquals(400, service.requestBusinessUserUpdate(actor, 9L, "default", Map.of("unknownField", "x"), INV_1)
                .getStatusCode().value());
        assertEquals(400, service.requestBusinessUserUpdate(actor, 9L, "default", Map.of("displayName", "   "), INV_1)
                .getStatusCode().value());

        stubBusinessUserInspect(9L, "张三", "2026-12-01T10:00:00Z", "2026-12-10T08:00:00Z");
        Map<String, Object> changes = Map.of("displayName", "张三（销售总监）", "wecomUserId", "zhangsan01");
        McpPlatformExtendedWorkflowOpsTools.dispatch(service, actor, "reachai_business_user_request_update",
                Map.of("businessUserId", 9L, "changes", changes, "invocationId", INV_1));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> frozen = ArgumentCaptor.forClass(Map.class);
        verify(approvals).prepare(eq(actor), eq(PlatformAiApprovalService.BUSINESS_USER_CHANGE),
                eq("BUSINESS_USER:9"), frozen.capture());
        when(approvals.claim(actor, "apr-bu-1", PlatformAiApprovalService.BUSINESS_USER_CHANGE))
                .thenReturn(new PlatformAiApprovalService.Claim(
                        "apr-bu-1", PlatformAiApprovalService.BUSINESS_USER_CHANGE,
                        "BUSINESS_USER:9", frozen.getValue()));

        // Profile mutated concurrently -> 409 conflict
        stubBusinessUserInspect(9L, "张三（已改名）", "2026-12-01T10:05:00Z", "2026-12-10T08:01:00Z");
        ResponseEntity<?> drifted = McpPlatformExtendedWorkflowOpsTools.dispatch(
                service, actor, "reachai_business_user_execute_approved_update",
                Map.of("approvalId", "apr-bu-1"));
        assertEquals(409, drifted.getStatusCode().value());
        assertEquals(Map.of("code", McpPlatformExtendedWorkflowOpsService.BUSINESS_USER_STATE_CHANGED), drifted.getBody());
        verify(port, never()).call(any(), eq(Operation.BUSINESS_USER_UPDATE), any(), any(), any());

        // Passive lastSeenAt change without profile edit -> executes cleanly
        stubBusinessUserInspect(9L, "张三", "2026-12-01T10:00:00Z", "2026-12-13T11:30:00Z");
        doReturn(ResponseEntity.ok(Map.of("id", 9L, "displayName", "张三（销售总监）")))
                .when(port).call(eq(actor.session()), eq(Operation.BUSINESS_USER_UPDATE),
                        eq("9"), eq("default"), any());
        assertEquals(200, service.executeApprovedBusinessUserUpdate(actor, "apr-bu-1").getStatusCode().value());
        verify(approvals).finish(actor, "apr-bu-1", "SUCCEEDED", null);
    }

    @Test
    void dayWindowCannotWrapToAnAllowedValue() {
        for (String tool : List.of("reachai_mcp_usage_activity_request_generate", "reachai_flow_evolution_overview")) {
            assertThrows(McpDomainException.class, () -> McpPlatformExtendedWorkflowOpsTools.dispatch(service, actor,
                    tool, Map.of("days", 4_294_967_303L, "projectCode", "erp-core", "invocationId", INV_1)));
        }
        org.mockito.Mockito.verifyNoInteractions(port, approvals);
    }

    @Test
    void sdkApprovalRefusesConflictingIdentityMissingRevisionAndCorruptExtra() {
        for (String field : List.of("workflowId", "id", "revision", "extraJson")) {
            var state = new LinkedHashMap<String, Object>(Map.of("workflowId", "wf", "id", "wf",
                    "definitionAuthority", "SDK", "revision", "rev", "graphSpecJson", "{}", "extraJson", "{}"));
            state.put(field, switch (field) {
                case "revision" -> null;
                case "extraJson" -> "{\"sdkParamOverrides\":[]}";
                default -> "other";
            });
            doReturn(ResponseEntity.ok(state)).when(port).call(eq(actor.session()),
                    eq(Operation.WORKFLOW_SDK_PARAM_INSPECT), eq("wf"), any(), any());
            assertEquals(409, service.requestWorkflowSdkParamUpdate(actor, "wf", "rev", Map.of(), INV_1)
                    .getStatusCode().value());
        }
        org.mockito.Mockito.verifyNoInteractions(approvals);
    }

    @Test
    void workflowSdkParamOverridesRejectNonSdkWorkflowAndDetectRevisionOrOverrideDrift() {
        // Non-SDK workflow rejected with 400
        stubWorkflowWorkingCopy("wf-studio", "PLATFORM", "rev-1", "{\"nodes\":[]}", null);
        assertEquals(400, service.requestWorkflowSdkParamUpdate(
                actor, "wf-studio", "rev-1", Map.of(), INV_1).getStatusCode().value());

        // SDK workflow freezes revision, graphDigest and existing overrides under WORKFLOW_PUBLISH
        stubWorkflowWorkingCopy("wf-sdk-1", "SDK", "2026-12-13T10:00:00",
                "{\"nodes\":[{\"id\":\"llm_1\",\"type\":\"LLM\"}]}",
                "{\"sdkParamOverrides\":{\"llm_1\":{\"temperature\":0.7}}}");
        Map<String, Object> overrides = Map.of("llm_1", Map.of("temperature", 0.2));

        McpPlatformExtendedWorkflowOpsTools.dispatch(service, actor, "reachai_workflow_sdk_param_request_update",
                Map.of("workflowId", "wf-sdk-1", "baseRevision", "2026-12-13T10:00:00",
                        "overrides", overrides, "invocationId", INV_1));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> frozen = ArgumentCaptor.forClass(Map.class);
        verify(approvals).prepare(eq(actor), eq(PlatformAiApprovalService.WORKFLOW_PUBLISH),
                eq("WORKFLOW_SDK_PARAM:wf-sdk-1"), frozen.capture());
        when(approvals.claim(actor, "apr-sdk-1", PlatformAiApprovalService.WORKFLOW_PUBLISH))
                .thenReturn(new PlatformAiApprovalService.Claim(
                        "apr-sdk-1", PlatformAiApprovalService.WORKFLOW_PUBLISH,
                        "WORKFLOW_SDK_PARAM:wf-sdk-1", frozen.getValue()));

        // Concurrent revision change -> 409 conflict
        stubWorkflowWorkingCopy("wf-sdk-1", "SDK", "2026-12-13T10:05:00",
                "{\"nodes\":[{\"id\":\"llm_1\",\"type\":\"LLM\"}]}",
                "{\"sdkParamOverrides\":{\"llm_1\":{\"temperature\":0.7}}}");
        ResponseEntity<?> drifted = McpPlatformExtendedWorkflowOpsTools.dispatch(
                service, actor, "reachai_workflow_sdk_param_execute_approved_update",
                Map.of("approvalId", "apr-sdk-1"));
        assertEquals(409, drifted.getStatusCode().value());
        assertEquals(Map.of("code", McpPlatformExtendedWorkflowOpsService.WORKFLOW_SDK_PARAM_STATE_CHANGED), drifted.getBody());
        verify(port, never()).call(any(), eq(Operation.WORKFLOW_SDK_PARAM_UPDATE), any(), any(), any());

        // Matching snapshot -> executes once
        stubWorkflowWorkingCopy("wf-sdk-1", "SDK", "2026-12-13T10:00:00",
                "{\"nodes\":[{\"id\":\"llm_1\",\"type\":\"LLM\"}]}",
                "{\"sdkParamOverrides\":{\"llm_1\":{\"temperature\":0.7}}}");
        Map<String, Object> expectedPayload = new LinkedHashMap<>();
        expectedPayload.put("baseRevision", "2026-12-13T10:00:00");
        expectedPayload.put("overrides", overrides);
        doReturn(ResponseEntity.ok(Map.of("id", "wf-sdk-1", "revision", "2026-12-13T10:06:00")))
                .when(port).call(actor.session(), Operation.WORKFLOW_SDK_PARAM_UPDATE, "wf-sdk-1", null, expectedPayload);
        assertEquals(200, service.executeApprovedWorkflowSdkParamUpdate(actor, "apr-sdk-1").getStatusCode().value());
        verify(approvals).finish(actor, "apr-sdk-1", "SUCCEEDED", null);
    }

    @Test
    void workflowExternalApiKeyRevokeChecksKeyExistsUnrevokedAndIgnoresLastUsedAtTraffic() {
        // Missing key -> 404
        stubExternalApiKeys("wf-ext-1", "wfk_other", null, "2026-12-13T09:00:00");
        assertEquals(404, service.requestWorkflowExternalApiKeyRevoke(
                actor, "wf-ext-1", "wfk_missing", INV_1).getStatusCode().value());

        // Already revoked key -> 409
        stubExternalApiKeys("wf-ext-1", "wfk_revoked", "2026-12-12T00:00:00", "2026-12-11T00:00:00");
        assertEquals(409, service.requestWorkflowExternalApiKeyRevoke(
                actor, "wf-ext-1", "wfk_revoked", INV_1).getStatusCode().value());

        // Active key -> prepares approval
        stubExternalApiKeys("wf-ext-1", "wfk_live", null, "2026-12-13T09:00:00");
        McpPlatformExtendedWorkflowOpsTools.dispatch(service, actor, "reachai_workflow_external_api_key_request_revoke",
                Map.of("workflowId", "wf-ext-1", "keyId", "wfk_live", "invocationId", INV_1));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> frozen = ArgumentCaptor.forClass(Map.class);
        verify(approvals).prepare(eq(actor), eq(PlatformAiApprovalService.WORKFLOW_EXTERNAL_API_KEY_REVOKE),
                eq("WORKFLOW_API_KEY:wf-ext-1:wfk_live"), frozen.capture());
        when(approvals.claim(actor, "apr-key-1", PlatformAiApprovalService.WORKFLOW_EXTERNAL_API_KEY_REVOKE))
                .thenReturn(new PlatformAiApprovalService.Claim(
                        "apr-key-1", PlatformAiApprovalService.WORKFLOW_EXTERNAL_API_KEY_REVOKE,
                        "WORKFLOW_API_KEY:wf-ext-1:wfk_live", frozen.getValue()));

        // Concurrent revocation during review -> 409 conflict
        stubExternalApiKeys("wf-ext-1", "wfk_live", "2026-12-13T10:30:00", "2026-12-13T09:30:00");
        ResponseEntity<?> drifted = McpPlatformExtendedWorkflowOpsTools.dispatch(
                service, actor, "reachai_workflow_external_api_key_execute_approved_revoke",
                Map.of("approvalId", "apr-key-1"));
        assertEquals(409, drifted.getStatusCode().value());
        verify(port, never()).call(any(), eq(Operation.WORKFLOW_EXTERNAL_API_KEY_REVOKE), any(), any(), any());

        // Still active with updated lastUsedAt -> revokes once
        stubExternalApiKeys("wf-ext-1", "wfk_live", null, "2026-12-13T11:20:00");
        doReturn(ResponseEntity.ok(Map.of("keyId", "wfk_live", "active", false)))
                .when(port).call(actor.session(), Operation.WORKFLOW_EXTERNAL_API_KEY_REVOKE, "wf-ext-1", "wfk_live", Map.of());
        assertEquals(200, service.executeApprovedWorkflowExternalApiKeyRevoke(actor, "apr-key-1").getStatusCode().value());
        verify(approvals).finish(actor, "apr-key-1", "SUCCEEDED", null);
    }

    @Test
    void flowEvolutionOverviewAndEvaluatorSuiteCreateCoverNormalAndUnknownPaths() {
        // 6. reachai_flow_evolution_overview
        Map<String, Object> expectedQuery = new LinkedHashMap<>();
        expectedQuery.put("projectCode", "erp-core");
        expectedQuery.put("days", 30);
        expectedQuery.put("refresh", true);
        doReturn(ResponseEntity.ok(Map.of("activeDirectFlowCount", 4, "pendingHotspotCount", 2)))
                .when(port).call(actor.session(), Operation.FLOW_EVOLUTION_OVERVIEW, "erp-core", null, expectedQuery);
        ResponseEntity<?> overview = McpPlatformExtendedWorkflowOpsTools.dispatch(
                service, actor, "reachai_flow_evolution_overview",
                Map.of("projectCode", "erp-core", "days", 30, "refresh", true));
        assertEquals(200, overview.getStatusCode().value());
        assertThrows(IllegalArgumentException.class, () ->
                service.flowEvolutionOverview(actor, "erp-core", 120, false));

        // 7. reachai_eval_evaluator_suite_create
        Map<String, Object> suiteConfig = Map.of(
                "passThreshold", 0.85,
                "evaluators", List.of(Map.of("key", "runtime_success", "type", "RUNTIME_SUCCESS", "weight", 1.0)));
        assertThrows(IllegalArgumentException.class, () ->
                service.createEvalEvaluatorSuite(actor, "bad-suite", Map.of("passThreshold", 1.5, "evaluators", List.of())));

        Map<String, Object> suitePayload = new LinkedHashMap<>();
        suitePayload.put("name", "客服核心裁判套件");
        suitePayload.put("config", suiteConfig);
        doReturn(ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", 12L, "versionNo", 1)))
                .when(port).call(actor.session(), Operation.EVAL_EVALUATOR_SUITE_CREATE, null, null, suitePayload);
        ResponseEntity<?> createdSuite = McpPlatformExtendedWorkflowOpsTools.dispatch(
                service, actor, "reachai_eval_evaluator_suite_create",
                Map.of("name", "客服核心裁判套件", "config", suiteConfig));
        assertEquals(201, createdSuite.getStatusCode().value());
        assertNotNull(createdSuite.getBody());

        // 5xx / timeout on suite creation -> 202 UNKNOWN
        doThrow(new RuntimeException("gateway timeout"))
                .when(port).call(actor.session(), Operation.EVAL_EVALUATOR_SUITE_CREATE, null, null, suitePayload);
        ResponseEntity<?> unknownSuite = service.createEvalEvaluatorSuite(actor, "客服核心裁判套件", suiteConfig);
        assertEquals(202, unknownSuite.getStatusCode().value());
        assertEquals("UNKNOWN", ((Map<?, ?>) unknownSuite.getBody()).get("status"));
    }

    private void stubPageCopilotInspect(long projectId,
                                        String projectCode,
                                        String existingAgentId,
                                        Long activeConfigVersionId) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("projectId", projectId);
        summary.put("projectCode", projectCode);
        summary.put("name", "ERP 核心系统");
        summary.put("projectKind", "JAVA_SDK");
        summary.put("environment", "PROD");
        summary.put("sdkRegistrationStatus", "ACTIVE");
        summary.put("keySlug", projectCode + "-page-copilot");
        summary.put("existingAgentId", existingAgentId);
        summary.put("existingActiveConfigVersionId", activeConfigVersionId);
        summary.put("existingEnabled", existingAgentId != null ? Boolean.TRUE : null);
        doReturn(ResponseEntity.ok(summary))
                .when(port).call(eq(actor.session()), eq(Operation.PAGE_COPILOT_INSPECT),
                        eq(String.valueOf(projectId)), any(), any());
    }

    private void stubActivityInspect(String projectCode, boolean enabled, String insightStatus) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("projectCode", projectCode);
        state.put("setting", Map.of("enabled", enabled, "captureSearch", false, "hideUserNames", true, "retentionDays", 30));
        state.put("insights", List.of(Map.of("id", 501L, "kind", "FREQUENT_FLOW",
                "status", insightStatus, "updatedAt", "2026-12-13T08:00:00")));
        doReturn(ResponseEntity.ok(state))
                .when(port).call(eq(actor.session()), eq(Operation.ACTIVITY_INSIGHTS_INSPECT),
                        eq(projectCode), any(), any());
    }

    private void stubBusinessUserInspect(long id, String displayName, String updatedAt, String lastSeenAt) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", id);
        view.put("tenantId", "default");
        view.put("globalUserId", "emp_009");
        view.put("displayName", displayName);
        view.put("email", "zhangsan@example.com");
        view.put("mobile", "13800000000");
        view.put("status", "ACTIVE");
        view.put("source", "SSO");
        view.put("lastSeenAt", lastSeenAt);
        view.put("createdAt", "2026-11-01T00:00:00Z");
        view.put("updatedAt", updatedAt);
        view.put("bindingCount", 1);
        view.put("externalIdentities", List.of("erp:zhangsan"));
        view.put("roleCodes", List.of("SALES"));
        view.put("wecomUserId", null);
        view.put("feishuUserId", null);
        doReturn(ResponseEntity.ok(view))
                .when(port).call(eq(actor.session()), eq(Operation.BUSINESS_USER_INSPECT),
                        eq(String.valueOf(id)), eq("default"), any());
    }

    private void stubWorkflowWorkingCopy(String workflowId,
                                         String definitionAuthority,
                                         String revision,
                                         String graphSpecJson,
                                         String extraJson) {
        Map<String, Object> wc = new LinkedHashMap<>();
        wc.put("id", workflowId);
        wc.put("workflowId", workflowId);
        wc.put("projectId", 101L);
        wc.put("projectCode", "erp-core");
        wc.put("status", "PUBLISHED");
        wc.put("definitionAuthority", definitionAuthority);
        wc.put("revision", revision);
        wc.put("graphSpecJson", graphSpecJson);
        wc.put("extraJson", extraJson);
        doReturn(ResponseEntity.ok(wc))
                .when(port).call(eq(actor.session()), eq(Operation.WORKFLOW_SDK_PARAM_INSPECT),
                        eq(workflowId), any(), any());
    }

    private void stubExternalApiKeys(String workflowId, String keyId, String revokedAt, String lastUsedAt) {
        Map<String, Object> key = new LinkedHashMap<>();
        key.put("keyId", keyId);
        key.put("workflowId", workflowId);
        key.put("name", "ERP Webhook Key");
        key.put("secretHint", "rwk_12345678...abcd");
        key.put("rateLimitPerMinute", 60);
        key.put("expiresAt", null);
        key.put("revokedAt", revokedAt);
        key.put("lastUsedAt", lastUsedAt);
        key.put("active", revokedAt == null);
        doReturn(ResponseEntity.ok(List.of(key)))
                .when(port).call(eq(actor.session()), eq(Operation.WORKFLOW_EXTERNAL_API_KEYS_INSPECT),
                        eq(workflowId), any(), any());
    }
}
