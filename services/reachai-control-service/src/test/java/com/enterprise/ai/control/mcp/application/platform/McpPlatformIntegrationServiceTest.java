package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.mcp.application.port.McpPlatformEmbedPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformModelCatalogPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformProjectPagesPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformOpsReadPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformSystemStatusPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

class McpPlatformIntegrationServiceTest {
    private final McpPlatformProjectPagesPort pages = mock(McpPlatformProjectPagesPort.class);
    private final McpPlatformEmbedPort embed = mock(McpPlatformEmbedPort.class);
    private final McpPlatformModelCatalogPort models = mock(McpPlatformModelCatalogPort.class);
    private final McpPlatformOpsReadPort ops = mock(McpPlatformOpsReadPort.class);
    private final McpPlatformSystemStatusPort status = mock(McpPlatformSystemStatusPort.class);
    private final McpPlatformIntegrationService service =
            new McpPlatformIntegrationService(pages, embed, models, ops, status, new ObjectMapper());
    private final PlatformAuthenticatedSession actor = new PlatformAuthenticatedSession(new PlatformPrincipal(7L, "dev", "Dev"),
            "s", LocalDateTime.now().plusHours(1), List.of(), List.of("platform:read"), List.of());
    private final ConnectionIdentity identity = new ConnectionIdentity(3L, "CODEX", actor);

    @AfterEach void clear() { RequestContextHolder.resetRequestAttributes(); }

    @Test
    void everyGuideTopicHasAFileAndGetsTheRealAddressAndProject() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp/platform");
        request.addHeader("X-Forwarded-Proto", "https");
        request.addHeader("X-Forwarded-Host", "reachai.example.com");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        for (String topic : McpPlatformIntegrationService.GUIDE_TOPICS.keySet()) {
            ResponseEntity<?> response = service.guide(topic, "orders");
            String markdown = (String) ((Map<?, ?>) response.getBody()).get("markdown");
            assertFalse(markdown.contains("{{"), topic + " still has a placeholder");
            assertTrue(markdown.contains("验证情况"), topic + " must state how it was verified");
            assertTrue(markdown.contains("`tool`") && markdown.contains("`arguments`"), topic);
            assertFalse(markdown.contains("`action` 参数"), topic);
            assertTrue(markdown.contains("https://reachai.example.com") || !topic.startsWith("embed"), topic);
        }
        assertEquals(400, service.guide("php", "orders").getStatusCode().value());
    }

    @Test
    void discoversOperationAndFrameworkGuidesWithoutReadingBusinessData() {
        Map<?, ?> catalog = (Map<?, ?>) service.guide(null, null).getBody();
        Map<?, ?> topics = (Map<?, ?>) catalog.get("topics");
        assertTrue(topics.containsKey("workflow-draft"));
        assertTrue(topics.containsKey("ai-coding-task"));
        assertTrue(topics.containsKey("sdk-java"));
        assertFalse(catalog.containsKey("markdown"));
        assertEquals(400, service.guide("../../application", "orders").getStatusCode().value());
        verifyNoInteractions(pages, embed, models, ops, status);
    }

    @Test
    void operationGuidesKeepRevisionApprovalAndTaskRecoveryRules() {
        String workflow = (String) ((Map<?, ?>) service.guide("workflow-draft", "orders").getBody()).get("markdown");
        assertTrue(workflow.contains("reachai_workflow_preview_patch"));
        assertTrue(workflow.contains("reachai_workflow_trial_read_only"));
        assertTrue(workflow.contains("我同意后再 reachai_workflow_request_publish"));
        assertTrue(workflow.contains("不要换用 SQL"));
        assertTrue(workflow.contains("entryNodeId") && workflow.contains("exitNodeIds"));
        assertFalse(workflow.contains("`START`") || workflow.contains("`TOOL_CALL`") || workflow.contains("`LLM_CALL`"));
        assertFalse(workflow.contains("aiCodingKey"));
        String task = (String) ((Map<?, ?>) service.guide("ai-coding-task", null).getBody()).get("markdown");
        assertTrue(task.contains("requiredBeforeEditing=true"));
        assertTrue(task.contains("WAITING_USER"));
        assertTrue(task.contains("RESULT_APPLIED"));
        assertTrue(task.contains("不要再次使用已消费的领取码"));
    }

    @Test
    void doctorKeepsGoingWhenOneCheckFailsAndSummarisesProblems() {
        doReturn(ResponseEntity.ok(Map.of("summary", Map.of("discoveredCount", 3, "completedCount", 1, "activeCount", 1),
                "runtimeAvailable", true))).when(pages).read(eq(actor), eq("orders"), eq(McpPlatformProjectPagesPort.Read.ACCESS_CENTER), anyMap());
        doReturn(ResponseEntity.ok(List.of(Map.of("status", "UP"), Map.of("status", "DOWN"))))
                .when(pages).read(eq(actor), eq("orders"), eq(McpPlatformProjectPagesPort.Read.INSTANCES), anyMap());
        when(embed.read(eq(actor), eq(McpPlatformEmbedPort.Read.CREDENTIAL_POLICIES), anyMap()))
                .thenThrow(new ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN));
        doReturn(ResponseEntity.ok(Map.of("records", List.of()))).when(models)
                .list(eq(actor), eq("orders"), eq("LLM"), any(), eq(false), anyInt(), anyInt());
        doReturn(ResponseEntity.ok(Map.of("projectCode", "orders", "found", true, "enabled", true,
                "publicationState", "PUBLISHED", "toolCount", 4, "hiddenToolCount", 0)))
                .when(ops).read(eq(actor), eq(McpPlatformOpsReadPort.Read.EMPLOYEE_ACCESS_BY_PROJECT),
                        eq(null), eq(Map.of("projectCode", "orders")));
        doReturn(ResponseEntity.ok(Map.of("runtime", "UP", "model", "UP"))).when(status).read(eq(actor), any());

        Map<?, ?> body = (Map<?, ?>) service.doctor(identity, "orders").getBody();
        List<?> checks = (List<?>) body.get("checks");
        Map<String, String> byKey = new java.util.HashMap<>();
        for (Object item : checks) byKey.put((String) ((Map<?, ?>) item).get("key"), (String) ((Map<?, ?>) item).get("status"));
        assertEquals("PASS", byKey.get("PROJECT"));
        assertEquals("PASS", byKey.get("SDK_INSTANCES"));
        assertEquals("PASS", byKey.get("PAGES"));
        assertEquals("WARN", byKey.get("EMBED_POLICY"));
        assertEquals("WARN", byKey.get("MODEL"));
        org.mockito.Mockito.verify(models, org.mockito.Mockito.never())
                .list(eq(actor), eq(null), any(), any(), eq(false), anyInt(), anyInt());
        assertEquals("PASS", byKey.get("EMPLOYEE_MCP"));
        assertEquals("PASS", byKey.get("SERVICES"));
        assertEquals("没有阻断问题，2 项需要注意", body.get("summary"));
        assertFalse(((List<?>) body.get("localChecks")).isEmpty());
    }

    @Test
    void doctorDoesNotInferProjectAccessFromUnrelatedOrUnavailablePublications() {
        for (var state : List.of(
                Map.of("projectCode", "other", "found", true, "enabled", true, "publicationState", "PUBLISHED", "toolCount", 2),
                Map.of("projectCode", "orders", "found", false),
                Map.of("projectCode", "orders", "found", true, "enabled", false, "publicationState", "PUBLISHED", "toolCount", 2),
                Map.of("projectCode", "orders", "found", true, "enabled", true, "publicationState", "SUSPENDED", "toolCount", 2),
                Map.of("projectCode", "orders", "found", true, "enabled", true, "publicationState", "PUBLISHED", "toolCount", 2, "hiddenToolCount", 2))) {
            doReturn(ResponseEntity.ok(state)).when(ops).read(eq(actor), any(), any(), anyMap());
            Map<?, ?> body = (Map<?, ?>) service.doctor(identity, "orders").getBody();
            var check = ((List<?>) body.get("checks")).stream().map(item -> (Map<?, ?>) item)
                    .filter(item -> "EMPLOYEE_MCP".equals(item.get("key"))).findFirst().orElseThrow();
            assertEquals("WARN", check.get("status"));
        }
    }

    @Test
    void doctorFallsBackToGlobalModelsWhenProjectHasNoScopedModel() {
        var globalActor = new PlatformAuthenticatedSession(
                new PlatformPrincipal(8L, "admin", "Admin"),
                "s2",
                LocalDateTime.now().plusHours(1),
                List.of("PLATFORM_ADMIN"),
                List.of("platform:read", "model:read"),
                List.of(new com.enterprise.ai.control.identity.PlatformPermissionGrant("model:read", "GLOBAL", "*")));
        var globalIdentity = new ConnectionIdentity(4L, "CODEX", globalActor);

        doReturn(ResponseEntity.ok(Map.of("summary", Map.of("discoveredCount", 1, "completedCount", 0, "activeCount", 0),
                "runtimeAvailable", true))).when(pages).read(eq(globalActor), eq("orders"), eq(McpPlatformProjectPagesPort.Read.ACCESS_CENTER), anyMap());
        doReturn(ResponseEntity.ok(List.of(Map.of("status", "UP")))).when(pages)
                .read(eq(globalActor), eq("orders"), eq(McpPlatformProjectPagesPort.Read.INSTANCES), anyMap());
        doReturn(ResponseEntity.ok(List.of(Map.of("status", "ACTIVE")))).when(embed)
                .read(eq(globalActor), eq(McpPlatformEmbedPort.Read.CREDENTIAL_POLICIES), anyMap());
        doReturn(ResponseEntity.ok(Map.of("items", List.of()))).when(models)
                .list(eq(globalActor), eq("orders"), eq("LLM"), any(), eq(false), anyInt(), anyInt());
        doReturn(ResponseEntity.ok(Map.of("items", List.of(Map.of("id", "m1", "status", "ACTIVE"))))).when(models)
                .list(eq(globalActor), eq(null), eq("LLM"), any(), eq(false), anyInt(), anyInt());
        doReturn(ResponseEntity.ok(List.of())).when(ops).read(eq(globalActor), any(), any(), anyMap());
        doReturn(ResponseEntity.ok(Map.of("runtime", "UP"))).when(status).read(eq(globalActor), any());

        Map<?, ?> body = (Map<?, ?>) service.doctor(globalIdentity, "orders").getBody();
        List<?> checks = (List<?>) body.get("checks");
        Map<String, String> byKey = new java.util.HashMap<>();
        for (Object item : checks) byKey.put((String) ((Map<?, ?>) item).get("key"), (String) ((Map<?, ?>) item).get("status"));
        assertEquals("PASS", byKey.get("MODEL"));
    }
}
