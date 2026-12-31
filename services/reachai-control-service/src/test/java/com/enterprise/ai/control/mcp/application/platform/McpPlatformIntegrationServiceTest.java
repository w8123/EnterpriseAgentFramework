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
        assertTrue(topics.containsKey("business-semantics"));
        assertTrue(topics.containsKey("business-resources"));
        String resources = (String) ((Map<?, ?>) service.guide("business-resources", "orders").getBody()).get("markdown");
        assertTrue(resources.contains("orders") && resources.contains("reachai_project_business_resources_get")
                && resources.contains("reachai_project_business_module_create") && resources.contains("reachai_project_business_module_update")
                && resources.contains("reachai_project_business_resources_assign") && resources.contains("expectedRevision"));
        assertTrue(resources.contains("所有项目只维护正式业务模块") && resources.contains("project-module:<moduleKey>"));
        assertTrue(resources.contains("~unassigned") && resources.contains("主归属或跨模块引用"));
        String config = (String) ((Map<?, ?>) service.guide("agent-config", "orders").getBody()).get("markdown");
        var checklist = service.taskGuide("agent-config", "orders");
        assertTrue(checklist != null && checklist.contains("reachai_agents_list")
                && checklist.contains("reachai_agent_config_version_get") && checklist.contains("完整指南")
                && checklist.length() <= 900 && config.contains(checklist));
        assertFalse(config.contains("task-guide-end"));
        assertTrue(config.contains("businessDiscovery.scope.modules") && config.contains("project-module:<moduleKey>")
                && config.contains("历史版本") && config.contains("pins"));
        String http = (String) ((Map<?, ?>) service.guide("http-api-import", "orders").getBody()).get("markdown");
        assertTrue(http.contains("businessGroups") && http.contains("business-resources"));
        String registration = (String) ((Map<?, ?>) service.guide("page-workbench", "orders").getBody()).get("markdown");
        assertTrue(registration.contains("reachai_page_workbench_page_create") && registration.contains("expectedPageId")
                && registration.contains("primaryModuleKey") && registration.contains("reachai_write_draft"));
        assertTrue(resources.contains("page-workbench"));
        String guide = (String) ((Map<?, ?>) service.guide("business-semantics", "orders").getBody()).get("markdown");
        assertTrue(guide.contains("orders") && guide.contains("reachai_project_semantics_get")
                && guide.contains("reachai_project_semantics_upsert") && guide.contains("pageLocations"));
        assertTrue(guide.contains("reachai_project_business_resources_get") && guide.contains("pageKeys")
                && guide.contains("cards[].termKeys") && guide.contains("argHints[].termKey") && guide.contains("codeMapping"));
        assertTrue(guide.contains("cards[].usages") && guide.contains("fixedArgs")
                && guide.contains("requiredArgs") && guide.contains("removeUsageKeys") && guide.contains("PRD"));
        for (String field : java.util.List.of("objects", "identifiers", "lookupOnly", "provides", "accepts",
                "whenField", "whenValue", "SCOPED_LINK", "granularity", "qualifiedNames", "measureKind", "changeMode",
                "polarity", "targetTermKey", "objectKeys", "perspectives", "metricKeys", "timeArg", "timePath",
                "timeScope", "timeGrain", "scopePath", "reasonPath", "ioContractHash", "fieldSemantics[].object",
                "metricObjectChecks", "FILLED", "VERIFY_SCOPE", "VERIFY_OBJECT", "全网汇总可以省略"))
            assertTrue(guide.contains(field), field);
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
    void onboardingGuidesSeparateStartingATaskFromReportingItsCheckpoint() {
        for (String topic : List.of("project-onboarding", "project-workbench-onboarding")) {
            String guide = (String) ((Map<?, ?>) service.guide(topic, "orders").getBody()).get("markdown");
            int start = guide.indexOf("reachai_project_onboarding_start");
            int context = guide.indexOf("reachai_ai_coding_task_context", start);
            int ready = guide.indexOf("READY", context);
            int event = guide.indexOf("reachai_ai_coding_task_event", ready);
            int started = guide.indexOf("eventType=\"STARTED\"", event);
            int reread = guide.indexOf("reachai_ai_coding_task_context", started);
            int running = guide.indexOf("RUNNING", reread);
            assertTrue(start >= 0 && start < context && context < ready
                    && ready < event && event < started && started < reread && reread < running
                    && guide.contains("embedChat=true") && guide.contains("RUNTIME_READY"), topic);
            assertTrue(guide.contains("clientEventId") && guide.contains("唯一进度来源")
                    && guide.contains("不重复发送 `STARTED`") && guide.contains("CODE_READY"), topic);
            String body = McpPlatformIntegrationService.topicBody(topic, guide);
            assertFalse(body.contains("reachai_onboarding_checkpoint") || body.contains("SDK_SYNC"), topic);
            assertFalse(body.contains("现阶段统一采用") || body.contains("待办与审核"), topic);
            if ("project-workbench-onboarding".equals(topic)) assertTrue(body.contains("「orders」"));
        }
        String resources = (String) ((Map<?, ?>) service.guide("business-resources", "orders").getBody()).get("markdown");
        for (String term : List.of("reachai_onboarding_modules_select", "selectedModuleKeys", "expectedRevision",
                "selectionConfirmed", "selectionSource", "reachai_onboarding_await_decision",
                "reachai_platform_approval_group", "reachai_tool_acl_explain", "reachai_tool_acl_request_batch_grant",
                "pendingRiskItems", "PRD", "business-semantics", "usages", "reachai_project_semantics_upsert", "fixedArgs")) {
            assertTrue(resources.contains(term), term);
        }
        assertEquals(400, service.guide("shared/onboarding", "orders").getStatusCode().value());
        String page = (String) ((Map<?, ?>) service.guide("page-workbench", "orders").getBody()).get("markdown");
        assertTrue(page.contains("`view=\"PAGE\"` 和 `pageId`"));
        assertTrue(page.contains("`view=\"PAGE_READINESS\"` 和同一个 `pageId`"));
    }

    @Test
    void doctorKeepsGoingWhenOneCheckFailsAndSummarisesProblems() {
        doReturn(ResponseEntity.ok(Map.of("summary", Map.of("discoveredCount", 3, "completedCount", 1, "activeCount", 1),
                "runtimeAvailable", true))).when(pages).read(eq(actor), eq("orders"), eq(McpPlatformProjectPagesPort.Read.ACCESS_CENTER), anyMap());
        doReturn(ResponseEntity.ok(List.of(Map.of("status", "ONLINE"), Map.of("status", "OFFLINE"))))
                .when(pages).read(eq(actor), eq("orders"), eq(McpPlatformProjectPagesPort.Read.INSTANCES), anyMap());
        when(embed.read(eq(actor), eq(McpPlatformEmbedPort.Read.CREDENTIAL_POLICIES), anyMap()))
                .thenThrow(new ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN));
        doReturn(ResponseEntity.ok(Map.of("items", List.of(), "total", 0))).when(models)
                .list(eq(actor), eq("orders"), eq("LLM"), any(), eq(false), anyInt(), anyInt());
        doReturn(ResponseEntity.ok(Map.of("projectCode", "orders", "found", true, "enabled", true,
                "publicationState", "PUBLISHED", "toolCount", 4, "hiddenToolCount", 0)))
                .when(ops).read(eq(actor), eq(McpPlatformOpsReadPort.Read.EMPLOYEE_ACCESS_BY_PROJECT),
                        eq(null), eq(Map.of("projectCode", "orders")));
        doReturn(ResponseEntity.ok(health("UP"))).when(status).read(eq(actor), any());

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
        doReturn(ResponseEntity.ok(List.of(Map.of("status", "ONLINE")))).when(pages)
                .read(eq(globalActor), eq("orders"), eq(McpPlatformProjectPagesPort.Read.INSTANCES), anyMap());
        doReturn(ResponseEntity.ok(List.of(
                Map.of("projectCode", "orders", "status", "ACTIVE", "allowedOriginsJson", "[\"https://orders.example\"]"),
                Map.of("projectCode", "orders", "status", "DISABLED", "allowedOriginsJson", "[\"https://old.example\"]")))).when(embed)
                .read(eq(globalActor), eq(McpPlatformEmbedPort.Read.CREDENTIAL_POLICIES), anyMap());
        doReturn(ResponseEntity.ok(Map.of("items", List.of(), "total", 0))).when(models)
                .list(eq(globalActor), eq("orders"), eq("LLM"), any(), eq(false), anyInt(), anyInt());
        doReturn(ResponseEntity.ok(Map.of("items", List.of(Map.of("id", "m1", "status", "ACTIVE")), "total", 1))).when(models)
                .list(eq(globalActor), eq(null), eq("LLM"), any(), eq(false), anyInt(), anyInt());
        doReturn(ResponseEntity.ok(List.of())).when(ops).read(eq(globalActor), any(), any(), anyMap());
        doReturn(ResponseEntity.ok(health("DOWN"))).when(status).read(eq(globalActor), any());

        Map<?, ?> body = (Map<?, ?>) service.doctor(globalIdentity, "orders").getBody();
        List<?> checks = (List<?>) body.get("checks");
        Map<String, String> byKey = new java.util.HashMap<>();
        for (Object item : checks) byKey.put((String) ((Map<?, ?>) item).get("key"), (String) ((Map<?, ?>) item).get("status"));
        assertEquals("PASS", byKey.get("MODEL"));
        assertEquals("FAIL", byKey.get("SERVICES"));
        var policy = checks.stream().map(row -> (Map<?, ?>) row).filter(row -> "EMBED_POLICY".equals(row.get("key")))
                .findFirst().orElseThrow();
        assertEquals("PASS", policy.get("status"));
        assertEquals(List.of("https://orders.example"), policy.get("allowedOrigins"));
    }

    private static Map<String, Object> health(String runtime) {
        var up = Map.of("status", "UP");
        return Map.of("status", runtime, "services", Map.of("runtime", Map.of("status", runtime),
                "capability", up, "model", up, "knowledge", up));
    }

    @Test
    void doctorNeverInfersHealthyStatusFromUnrecognizedOrMissingFields() {
        doReturn(ResponseEntity.ok(Map.of("runtime", "UP"))).when(status).read(eq(actor), any());
        doReturn(ResponseEntity.ok(List.of(Map.of("healthy", true, "status", "UP")))).when(pages)
                .read(eq(actor), eq("orders"), eq(McpPlatformProjectPagesPort.Read.INSTANCES), anyMap());
        doReturn(ResponseEntity.ok(Map.of("items", List.of(Map.of("id", "m")), "total", 1))).when(models)
                .list(eq(actor), eq("orders"), eq("LLM"), any(), eq(false), anyInt(), anyInt());
        doReturn(ResponseEntity.ok(List.of(Map.of("projectCode", "orders", "status", "ACTIVE", "allowedOriginsJson", "{}"))))
                .when(embed).read(eq(actor), eq(McpPlatformEmbedPort.Read.CREDENTIAL_POLICIES), anyMap());
        var body = (Map<?, ?>) service.doctor(identity, "orders").getBody();
        var byKey = new java.util.HashMap<String, String>();
        for (Object item : (List<?>) body.get("checks")) {
            var row = (Map<?, ?>) item;
            byKey.put((String) row.get("key"), (String) row.get("status"));
        }
        assertEquals("FAIL", byKey.get("SERVICES"));
        assertEquals("WARN", byKey.get("SDK_INSTANCES"));
        assertEquals("WARN", byKey.get("MODEL"));
        assertEquals("FAIL", byKey.get("EMBED_POLICY"));
    }
}
