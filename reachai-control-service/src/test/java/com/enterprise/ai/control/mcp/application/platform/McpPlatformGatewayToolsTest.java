package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.governance.ControlToolAclPlatformOperations;
import com.enterprise.ai.control.identity.PlatformAiApprovalService;
import com.enterprise.ai.control.identity.PlatformAiCallRecords;
import com.enterprise.ai.control.identity.PlatformAiConnectionService;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.PlatformUserEntity;
import com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.Tool;
import com.enterprise.ai.control.mcp.application.port.*;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class McpPlatformGatewayToolsTest {

    @Test
    void protocolSurfaceAlwaysExposesTheExactEightPermanentToolsUnderTraeLimits() {
        McpPlatformProtocolService service = newService(mock(PlatformAuthAuditService.class),
                mock(McpPlatformWorkflowAuthoringPort.class), mock(McpPlatformWorkflowReleaseService.class),
                mock(PlatformAiApprovalService.class), new McpPlatformIntegrationService(
                        null, null, null, null, null, new ObjectMapper()));

        ConnectionIdentity readOnly = identity(false, "workflow:read");
        ConnectionIdentity superAdmin = identity(false, "*");

        List<Map<String, Object>> toolsForReadOnly = service.protocolTools(readOnly);
        List<Map<String, Object>> toolsForAdmin = service.protocolTools(superAdmin);

        List<String> expected = List.of(
                "reachai_context", "reachai_guide", "reachai_catalog", "reachai_tool_schema",
                "reachai_read", "reachai_trial", "reachai_write_draft", "reachai_approval");
        assertEquals(expected, toolsForReadOnly.stream().map(item -> String.valueOf(item.get("name"))).toList());
        assertEquals(expected, toolsForAdmin.stream().map(item -> String.valueOf(item.get("name"))).toList());

        int totalDescChars = toolsForAdmin.stream()
                .mapToInt(item -> String.valueOf(item.get("description")).length())
                .sum();
        assertTrue(totalDescChars < 1200, "Gateway descriptions must stay well below IDE description limits: " + totalDescChars);
    }

    @Test
    void everyRegisteredDomainToolHasValidModulesAndDeterministicExecutorAndApprovalStage() {
        List<Tool> allTools = McpPlatformProtocolService.registeredDomainTools();
        assertTrue(allTools.size() >= 325);
        assertTrue(allTools.stream().map(Tool::name).noneMatch(name -> name.startsWith("reachai_api_graph_")
                || name.startsWith("reachai_business_capability_semantic_")
                || Set.of("reachai_business_capability_subject", "reachai_business_system_tools",
                        "reachai_business_system_tool_get", "reachai_business_system_sources",
                        "reachai_business_system_sensitive_status", "reachai_business_system_sensitive_scan",
                        "reachai_business_system_reconcile_tools", "reachai_business_system_tool_rescan_from_source").contains(name)));
        Set<String> validModuleCodes = McpPlatformGatewayTools.MODULES.stream()
                .map(McpPlatformGatewayTools.ModuleDef::code)
                .collect(Collectors.toSet());
        Map<String, Tool> byName = allTools.stream().collect(Collectors.toMap(Tool::name, t -> t));

        for (Tool tool : allTools) {
            List<String> modules = McpPlatformGatewayTools.modulesOf(tool.name());
            assertFalse(modules.isEmpty(), "Missing module for " + tool.name());
            assertTrue(validModuleCodes.containsAll(modules), "Invalid module tag on " + tool.name() + ": " + modules);

            McpPlatformGatewayTools.GatewayMode mode = McpPlatformGatewayTools.modeOf(tool);
            assertNotNull(mode.executor());
            if (mode == McpPlatformGatewayTools.GatewayMode.APPROVAL) {
                boolean isReq = McpPlatformGatewayTools.isApprovalRequestTool(tool.name());
                boolean isExec = McpPlatformGatewayTools.isApprovalExecuteTool(tool.name());
                assertTrue(isReq ^ isExec, "Approval tool must be uniquely REQUEST or EXECUTE: " + tool.name());
                if (isReq) {
                    String paired = McpPlatformGatewayTools.pairedApprovalTool(tool.name(), byName);
                    assertNotNull(paired, "Approval request tool must declare paired execute tool: " + tool.name());
                    assertTrue(byName.containsKey(paired), "Paired execute tool must exist: " + paired);
                }
            }
        }
    }

    @Test
    void contextAndSchemaSurfacePermissionSnapshotOutdatedNoticeWithoutLeakingUnauthorizedSchemas() {
        McpPlatformProtocolService service = newService(mock(PlatformAuthAuditService.class),
                mock(McpPlatformWorkflowAuthoringPort.class), mock(McpPlatformWorkflowReleaseService.class),
                mock(PlatformAiApprovalService.class), new McpPlatformIntegrationService(
                        null, null, null, null, null, new ObjectMapper()));

        ConnectionIdentity outdatedReader = identity(true, "workflow:read");
        var context = service.callTool(outdatedReader, "reachai_context", Map.of("includeProjects", false));
        assertTrue(context.success());
        assertEquals(true, context.output().get("permissionsOutdated"));
        assertTrue(String.valueOf(context.output().get("permissionSyncNotice")).contains("同步最新权限"));
        assertTrue(String.valueOf(context.output().get("catalogRevision")).startsWith("cat-"));

        var schemaCheck = service.callTool(outdatedReader, "reachai_tool_schema",
                Map.of("names", List.of("reachai_workflow_get", "reachai_workflow_save_patch", "reachai_nonexistent")));
        assertTrue(schemaCheck.success());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> results = (List<Map<String, Object>>) schemaCheck.output().get("tools");
        assertEquals("AVAILABLE", results.get(0).get("status"));
        assertEquals("reachai_read", results.get(0).get("executor"));
        assertNotNull(results.get(0).get("inputSchema"));

        assertEquals("PERMISSION_DENIED", results.get(1).get("status"));
        assertFalse(results.get(1).containsKey("inputSchema"));
        assertTrue(String.valueOf(results.get(1).get("hint")).contains("同步最新权限"));

        assertEquals("NOT_FOUND", results.get(2).get("status"));
    }

    @Test
    void guideAndCatalogDeliverLiveModuleViewsAndRecommendedAuthorizedSchemas() {
        McpPlatformProtocolService service = newService(mock(PlatformAuthAuditService.class),
                mock(McpPlatformWorkflowAuthoringPort.class), mock(McpPlatformWorkflowReleaseService.class),
                mock(PlatformAiApprovalService.class), new McpPlatformIntegrationService(
                        null, null, null, null, null, new ObjectMapper()));

        ConnectionIdentity developer = identity(false, "platform:read", "workflow:read", "workflow:write",
                "workflow:debug", "capability:invoke", "workflow:publish");

        var overview = service.callTool(developer, "reachai_catalog", Map.of());
        assertTrue(overview.success());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> modules = (List<Map<String, Object>>) overview.output().get("modules");
        assertTrue(modules.stream().anyMatch(m -> "workflow".equals(m.get("module"))));

        var searched = service.callTool(developer, "reachai_catalog",
                Map.of("module", "workflow", "query", "save_patch"));
        assertTrue(searched.success());
        assertEquals(true, searched.output().get("schemasIncluded"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) searched.output().get("items");
        assertTrue(items.stream().anyMatch(i -> "reachai_workflow_save_patch".equals(i.get("name"))
                && "reachai_write_draft".equals(i.get("executor")) && i.containsKey("inputSchema")));

        var guide = service.callTool(developer, "reachai_guide",
                Map.of("topic", "workflow-draft", "projectCode", "orders"));
        assertTrue(guide.success());
        @SuppressWarnings("unchecked")
        Map<String, Object> guideData = (Map<String, Object>) guide.output().get("data");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> recommended = (List<Map<String, Object>>) guideData.get("recommendedTools");
        assertNotNull(recommended);
        assertTrue(recommended.stream().anyMatch(t -> "reachai_workflow_save_patch".equals(t.get("name"))));
    }

    @Test
    void executorsEnforceModeBoundariesSelfHealStaleArgumentsAndPenetrateAuditNames() {
        PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);
        McpPlatformWorkflowAuthoringPort authoring = mock(McpPlatformWorkflowAuthoringPort.class);
        McpPlatformWorkflowReleaseService workflowReleases = mock(McpPlatformWorkflowReleaseService.class);
        PlatformAiApprovalService approvals = mock(PlatformAiApprovalService.class);
        McpPlatformProtocolService service = newService(audit, authoring, workflowReleases, approvals,
                new McpPlatformIntegrationService(null, null, null, null, null, new ObjectMapper()));

        ConnectionIdentity writer = identity(false, "workflow:read", "workflow:write", "workflow:publish");

        // 1. Calling a write tool through reachai_read is blocked with expectedExecutor + latest inputSchema.
        var mismatch = service.callTool(writer, "reachai_read",
                Map.of("tool", "reachai_workflow_create_draft", "arguments", Map.of()));
        assertFalse(mismatch.success());
        assertEquals("MCP_GATEWAY_EXECUTOR_MISMATCH", mismatch.errorCode());
        assertEquals("reachai_write_draft", mismatch.output().get("expectedExecutor"));
        assertNotNull(mismatch.output().get("inputSchema"));

        // 2. Unauthorized inner tool never leaks schema via mismatch or invalid-params self-healing.
        ConnectionIdentity readerOnly = identity(false, "workflow:read");
        assertThrows(McpDomainException.class, () -> service.callTool(readerOnly, "reachai_write_draft",
                Map.of("tool", "reachai_workflow_create_draft", "arguments", Map.of())));

        // 3. Stale argument key on an authorized write tool returns MCP_GATEWAY_PARAMS_INVALID with live schema.
        var staleArgs = service.callTool(writer, "reachai_write_draft",
                Map.of("tool", "reachai_workflow_create_draft", "arguments", Map.of("obsoleteField", "legacy")));
        assertFalse(staleArgs.success());
        assertEquals("MCP_GATEWAY_PARAMS_INVALID", staleArgs.errorCode());
        assertEquals("reachai_workflow_create_draft", staleArgs.publishedName());
        assertNotNull(staleArgs.output().get("inputSchema"));

        // 4. Valid write_draft execution & penetrating audit name resolution.
        Map<String, Object> validCall = Map.of("tool", "reachai_workflow_create_draft",
                "arguments", Map.of("name", "订单流程", "keySlug", "order-flow"));
        assertEquals("reachai_workflow_create_draft", service.effectiveAuditToolName("reachai_write_draft", validCall));
        doReturn(ResponseEntity.ok(Map.of("id", "wf-1"))).when(authoring).createDraft(eq(writer.session()), any());
        var created = service.callTool(writer, "reachai_write_draft", validCall);
        assertTrue(created.success());
        assertEquals("reachai_workflow_create_draft", created.publishedName());

        // 5. Approval state machine: REQUEST -> STATUS -> EXECUTE (auto-pairing request tool name on EXECUTE).
        doReturn(ResponseEntity.ok(Map.of("id", "appr-1", "status", "PENDING")))
                .when(workflowReleases).request(eq(writer), eq("wf-1"), eq("r1"), eq("v1"), eq(null), any());
        var requested = service.callTool(writer, "reachai_approval", Map.of(
                "stage", "REQUEST",
                "tool", "reachai_workflow_request_publish",
                "arguments", Map.of("workflowId", "wf-1", "baseRevision", "r1", "version", "v1",
                        "invocationId", "00000000-0000-0000-0000-000000000099")));
        assertTrue(requested.success());
        assertEquals("reachai_workflow_request_publish", requested.publishedName());

        doReturn(ResponseEntity.ok(Map.of("id", "wf-1", "version", "v1")))
                .when(workflowReleases).execute(writer, "appr-1");
        assertEquals("reachai_workflow_execute_approved_publish",
                service.effectiveAuditToolName("reachai_approval", Map.of(
                        "stage", "EXECUTE", "tool", "reachai_workflow_request_publish", "approvalId", "appr-1")));
        var executed = service.callTool(writer, "reachai_approval", Map.of(
                "stage", "EXECUTE",
                "tool", "reachai_workflow_request_publish",
                "approvalId", "appr-1"));
        assertTrue(executed.success());
        assertEquals("reachai_workflow_execute_approved_publish", executed.publishedName());
        verify(workflowReleases).execute(writer, "appr-1");
    }

    private static ConnectionIdentity identity(boolean outdated, String... permissions) {
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(7L);
        user.setUsername("developer");
        List<PlatformPermissionGrant> grants = java.util.Arrays.stream(permissions)
                .map(code -> new PlatformPermissionGrant(code, "GLOBAL", "*"))
                .toList();
        PlatformAuthenticatedSession session = new PlatformAuthenticatedSession(
                PlatformPrincipal.fromUser(user), "pai_19", LocalDateTime.now().plusHours(2),
                List.of("DEVELOPER"), List.of(permissions), grants);
        return new ConnectionIdentity(19L, "OTHER", session, outdated);
    }

    private static McpPlatformProtocolService newService(PlatformAuthAuditService audit,
                                                         McpPlatformWorkflowAuthoringPort authoring,
                                                         McpPlatformWorkflowReleaseService workflowReleases,
                                                         PlatformAiApprovalService approvals,
                                                         McpPlatformIntegrationService integration) {
        return new McpPlatformProtocolService(
                mock(PlatformAiConnectionService.class),
                mock(McpPlatformReadPort.class),
                mock(McpPlatformProjectCatalogPort.class),
                mock(McpPlatformCapabilityReadPort.class),
                mock(McpPlatformCapabilityInvocationPort.class),
                mock(McpPlatformKnowledgePort.class),
                authoring,
                mock(McpPlatformWorkflowTrialPort.class),
                mock(McpPlatformAgentAuthoringPort.class),
                mock(McpPlatformAgentReleaseService.class),
                approvals,
                new ObjectMapper(),
                audit,
                workflowReleases,
                mock(McpPlatformModelCatalogPort.class),
                mock(McpPlatformSkillCatalogPort.class),
                mock(McpPlatformKnowledgeCatalogPort.class),
                mock(McpPlatformKnowledgeSettingsPort.class),
                mock(McpPlatformKnowledgeSettingsApprovalService.class),
                mock(McpPlatformPageAssistantSyncService.class),
                mock(McpPlatformWorkflowRollbackService.class),
                mock(McpPlatformKnowledgeImportService.class),
                mock(McpPlatformSkillGovernanceService.class),
                mock(McpPlatformSkillMarketPort.class),
                mock(McpPlatformBusinessSystemReadPort.class),
                mock(ControlToolAclPlatformOperations.class),
                mock(McpPlatformToolAclService.class),
                mock(McpPlatformBusinessSystemChangeService.class),
                mock(McpPlatformKnowledgeChunkService.class),
                mock(McpPlatformUploadToolsService.class),
                mock(McpPlatformSkillCapturePort.class),
                mock(McpPlatformModelWritePort.class),
                mock(McpPlatformModelChangeService.class),
                mock(McpPlatformModelAccountService.class),
                mock(McpPlatformPublicationPort.class),
                mock(McpPlatformPublicationService.class),
                mock(McpPlatformAutomationPort.class),
                mock(McpPlatformAutomationService.class),
                mock(McpPlatformRunOpsService.class),
                mock(McpPlatformAccountService.class),
                mock(McpPlatformBusinessIndexService.class),
                mock(McpPlatformA2aReadPort.class),
                mock(McpPlatformOpsReadPort.class),
                mock(McpPlatformAgentLifecycleService.class),
                mock(McpPlatformHttpConnectionService.class),
                mock(McpPlatformIdentityMappingService.class),
                mock(McpPlatformKnowledgeBaseService.class),
                mock(McpPlatformCapabilityReviewService.class),
                mock(McpPlatformMemoryPort.class),
                mock(PlatformAiCallRecords.class),
                mock(McpPlatformEmbedService.class),
                mock(McpPlatformApiMarketService.class),
                mock(McpPlatformCatalogResourceService.class),
                mock(McpPlatformProjectPagesService.class),
                mock(McpPlatformWorkflowCredentialService.class),
                mock(McpPlatformDebugSessionService.class),
                mock(McpPlatformHttpApiAcceptService.class),
                mock(McpPlatformSystemStatusService.class),
                mock(McpPlatformAiCodingService.class),
                mock(McpPlatformMemoryErasureService.class),
                mock(McpPlatformAgentWorkflowService.class),
                mock(McpPlatformPageWorkflowDeliveryService.class),
                mock(McpPlatformRunCandidateService.class),
                integration);
    }
}
