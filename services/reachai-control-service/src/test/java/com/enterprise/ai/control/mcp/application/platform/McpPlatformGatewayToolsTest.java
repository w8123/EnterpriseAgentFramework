package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiApprovalService;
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
    void aclExplainUsesTheVisibleProjectIdForCodeOnlyQueries() {
        var service = newService(mock(PlatformAuthAuditService.class), mock(McpPlatformWorkflowAuthoringPort.class),
                mock(McpPlatformWorkflowReleaseService.class), mock(PlatformAiApprovalService.class),
                new McpPlatformIntegrationService(null, null, null, null, null, new ObjectMapper()));
        var caller = identity(false, "tool_acl:read");
        var targets = List.of(Map.of("kind", "TOOL", "name", "shop:mall.sales"));
        var roles = List.of("MALL_OPERATOR");
        doReturn(java.util.OptionalLong.of(7)).when(service.projects).resolveProjectId(caller.session(), "shop");
        McpPlatformGovernanceHubTools.dispatch(service, caller, "reachai_tool_acl_explain",
                Map.of("roles", roles, "targets", targets, "projectCode", "shop"));
        verify(service.toolAcl).explain(caller.session(), roles, targets, 7L, "shop");
        assertThrows(McpDomainException.class, () -> McpPlatformGovernanceHubTools.dispatch(service, caller,
                "reachai_tool_acl_explain", Map.of("roles", roles, "targets", targets, "projectCode", "hidden")));
        assertThrows(McpDomainException.class, () -> McpPlatformGovernanceHubTools.dispatch(service, caller,
                "reachai_tool_acl_explain", Map.of("roles", roles, "targets", List.of(Map.of("name", "shop:mall.sales")))));
        org.mockito.Mockito.verifyNoMoreInteractions(service.toolAcl);
    }

    @Test
    void employeeAclSchemasPointToResolvedSourceRatherThanPublishedAlias() {
        var mapper = new ObjectMapper();
        var tools = McpPlatformGovernanceHubTools.TOOLS.stream()
                .collect(Collectors.toMap(Tool::name, Tool::properties));
        for (String name : List.of("reachai_tool_acl_explain", "reachai_tool_acl_request_change",
                "reachai_tool_acl_request_batch_grant")) {
            String pointer = name.endsWith("_change") ? "/rule/properties/targetName"
                    : "/targets/items/properties/name";
            String description = mapper.valueToTree(tools.get(name)).at(pointer + "/description").asText();
            assertTrue(description.contains("reachai_mcp_publication_resolve_preview"), name);
            assertTrue(description.contains("tool.sourceRef"), name);
        }
    }

    @Test
    void captureForwardsLongMarkdownVerbatimAndEnforcesItsByteLimit() {
        var service = newService(mock(PlatformAuthAuditService.class), mock(McpPlatformWorkflowAuthoringPort.class),
                mock(McpPlatformWorkflowReleaseService.class), mock(PlatformAiApprovalService.class),
                new McpPlatformIntegrationService(null, null, null, null, null, new ObjectMapper()));
        var caller = identity(false, "skill:import");
        String markdown = "---\nname: shop-summary\ndescription: 商城简报\n---\n" + "核对结果。\n".repeat(120);
        McpPlatformModelSkillTools.dispatch(service, caller, "reachai_skill_capture_create",
                Map.of("projectCode", "shop", "displayName", "简报", "skillMd", markdown));
        verify(service.skillCaptures).create(caller.session(), "shop", "简报", markdown, "PROJECT", null, null);
        for (String invalid : List.of("   ", "蜂".repeat(16385))) {
            assertThrows(com.enterprise.ai.control.mcp.domain.McpDomainException.class, () ->
                    McpPlatformModelSkillTools.dispatch(service, caller, "reachai_skill_capture_create",
                            Map.of("projectCode", "shop", "displayName", "简报", "skillMd", invalid)));
        }
    }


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
    void onlyPublishedGatewaysAcceptCallsAndOperationsAreNeverAliases() {
        var service = newService(mock(PlatformAuthAuditService.class), mock(McpPlatformWorkflowAuthoringPort.class),
                mock(McpPlatformWorkflowReleaseService.class), mock(PlatformAiApprovalService.class), null);
        var actor = identity(false, "*");
        var retired = List.of("reachai_platform_profile", "reachai_integration_guide");
        var names = McpPlatformProtocolService.registeredDomainTools().stream().map(Tool::name).toList();
        assertTrue(java.util.Collections.disjoint(retired, names));
        for (String name : java.util.stream.Stream.concat(names.stream(), retired.stream()).toList()) {
            var direct = assertThrows(McpDomainException.class, () -> service.callTool(actor, name, Map.of()), name);
            assertEquals("MCP_TOOL_NOT_VISIBLE", direct.code(), name);
            assertThrows(McpDomainException.class, () -> service.effectiveAuditToolName(name, Map.of()), name);
        }
        var invalid = new java.util.ArrayList<>(retired);
        service.protocolTools(actor).forEach(tool -> invalid.add((String) tool.get("name")));
        var schema = service.callTool(actor, "reachai_tool_schema", Map.of("names", invalid));
        var tools = (List<?>) schema.output().get("tools");
        assertEquals(invalid.size(), tools.size());
        for (Object entry : tools) assertEquals("NOT_FOUND", ((Map<?, ?>) entry).get("status"));
        for (String mode : List.of("WRITE", "PLATFORM_WRITE", "READ_ONLY_TRIAL")) {
            assertThrows(McpDomainException.class, () -> service.callTool(actor, "reachai_catalog", Map.of("mode", mode)));
        }
        for (String name : invalid) {
            var nested = service.callTool(actor, "reachai_read", Map.of("tool", name, "arguments", Map.of()));
            assertEquals("MCP_GATEWAY_TOOL_UNKNOWN", nested.errorCode(), name);
        }
    }

    @Test
    void approvalAcceptsOnlyExplicitMatchingRequestOrExecutionContracts() {
        var approvals = mock(PlatformAiApprovalService.class);
        var releases = mock(McpPlatformWorkflowReleaseService.class);
        var service = newService(mock(PlatformAuthAuditService.class), mock(McpPlatformWorkflowAuthoringPort.class),
                releases, approvals, null);
        var actor = identity(false, "*");
        var mapper = new ObjectMapper();
        var schema = mapper.valueToTree(service.protocolTools(actor).stream()
                .filter(item -> "reachai_approval".equals(item.get("name"))).findFirst().orElseThrow().get("inputSchema"));
        assertEquals(List.of("REQUEST", "EXECUTE"), mapper.convertValue(schema.at("/properties/stage/enum"), List.class));
        assertFalse(schema.path("properties").has("approvalId"));
        for (String stage : List.of("STATUS", "LIST")) {
            var error = assertThrows(McpDomainException.class, () -> service.callTool(actor, "reachai_approval",
                    Map.of("stage", stage, "tool", "reachai_platform_approvals_list", "arguments", Map.of())));
            assertEquals("MCP_PARAMS_INVALID", error.code());
        }
        var misplacedId = Map.<String, Object>of("stage", "EXECUTE",
                "tool", "reachai_workflow_execute_approved_publish", "approvalId", "appr-1");
        assertEquals("reachai_approval", service.effectiveAuditToolName("reachai_approval", misplacedId));
        assertThrows(McpDomainException.class, () -> service.callTool(actor, "reachai_approval", misplacedId));
        var wrong = Map.<String, Object>of("stage", "EXECUTE", "tool", "reachai_workflow_request_publish",
                "arguments", Map.of("approvalId", "appr-1"));
        assertEquals("reachai_approval", service.effectiveAuditToolName("reachai_approval", wrong));
        var result = service.callTool(actor, "reachai_approval", wrong);
        assertEquals("MCP_GATEWAY_EXECUTOR_MISMATCH", result.errorCode());
        assertEquals("REQUEST", result.output().get("expectedStage"));
        org.mockito.Mockito.verifyNoInteractions(approvals, releases);
    }

    @Test
    void everyRegisteredDomainToolHasValidModulesAndDeterministicExecutorAndApprovalStage() {
        List<Tool> allTools = McpPlatformProtocolService.registeredDomainTools();
        assertTrue(allTools.size() >= 325);
        assertTrue(allTools.stream().map(Tool::name).toList().containsAll(
                List.of("reachai_api_market_entries", "reachai_api_market_entry", "reachai_api_market_overview")));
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
            assertFalse(tool.description().isBlank(), tool.name());
            assertTrue(tool.properties().keySet().containsAll(tool.required()), tool.name() + " missing required schema");
            assertEquals(tool.required().size(), Set.copyOf(tool.required()).size(), tool.name());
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
    void catalogRevisionCoversDescriptionAndNestedSchemasButIgnoresPropertyOrder() {
        Tool a = new Tool("reachai_example", "查询", "platform:read",
                Map.of("value", Map.of("type", "string", "enum", List.of("a"))), List.of("value"));
        String revision = McpPlatformGatewayTools.computeCatalogRevision(List.of(a));
        var fields = new java.util.LinkedHashMap<String, Object>();
        fields.put("type", "string");
        fields.put("enum", List.of("a"));
        Tool b = new Tool(a.name(), a.description(), a.permission(), Map.of("value", fields), a.required());
        assertEquals(revision, McpPlatformGatewayTools.computeCatalogRevision(List.of(b)));
        fields.put("enum", List.of("b"));
        assertFalse(revision.equals(McpPlatformGatewayTools.computeCatalogRevision(List.of(b))));
        Tool renamed = new Tool(a.name(), "更新说明", a.permission(), a.properties(), a.required());
        assertFalse(revision.equals(McpPlatformGatewayTools.computeCatalogRevision(List.of(renamed))));
    }

    @Test
    void capabilityListAndCatalogUseTheSameModesAndDisclosePartialSchemas() {
        var service = newService(mock(PlatformAuthAuditService.class), mock(McpPlatformWorkflowAuthoringPort.class),
                mock(McpPlatformWorkflowReleaseService.class), mock(PlatformAiApprovalService.class), null);
        var admin = identity(false, "*");
        var capabilities = service.capabilities(admin.session()).stream()
                .collect(Collectors.toMap(McpPlatformProtocolService.Capability::name, c -> c));
        for (Tool tool : McpPlatformProtocolService.registeredDomainTools()) {
            var capability = capabilities.get(tool.name());
            assertNotNull(capability, tool.name());
            String expected = switch (McpPlatformGatewayTools.modeOf(tool)) {
                case TRIAL -> "READ_ONLY_TRIAL";
                case READ -> "READ";
                case WRITE_DRAFT -> "PLATFORM_WRITE";
                case APPROVAL -> "APPROVAL";
            };
            assertEquals(expected, capability.executionMode().name(), tool.name());
        }
        assertEquals("READ_ONLY_TRIAL", capabilities.get("reachai_model_test").executionMode().name());
        var page = service.callTool(admin, "reachai_catalog",
                Map.of("module", "all", "limit", 30, "includeSchemas", true)).output();
        assertEquals(30, page.get("nextOffset"));
        assertEquals(true, page.get("schemasTruncated"));
        assertEquals(25, page.get("schemaCount"));
        assertEquals(25, ((List<?>) page.get("items")).stream()
                .filter(item -> ((Map<?, ?>) item).containsKey("inputSchema")).count());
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

        var topics = service.callTool(developer, "reachai_guide", Map.of("goal", "帮我创建一个工作流"));
        assertTrue(((Map<?, ?>) topics.output().get("data")).get("recommendedTopics").toString().contains("workflow-draft"));
        var restricted = service.callTool(developer, "reachai_guide", Map.of("topic", "biz-index-manage"));
        assertEquals(List.of(), ((Map<?, ?>) restricted.output().get("data")).get("recommendedTools"));
        var badInput = service.callTool(developer, "reachai_guide",
                Map.of("topic", "workflow-draft", "projectCode", "orders\n# fake heading"));
        assertFalse(badInput.success());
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
    void taskSearchReturnsCompactAuthorizedSchemasWithoutLosingTheRestOfTheCatalog() {
        var service = newService(mock(PlatformAuthAuditService.class),
                mock(McpPlatformWorkflowAuthoringPort.class), mock(McpPlatformWorkflowReleaseService.class),
                mock(PlatformAiApprovalService.class), new McpPlatformIntegrationService(
                        null, null, null, null, null, new ObjectMapper()));
        var admin = identity(false, "*");
        var tools = McpPlatformProtocolService.registeredDomainTools().stream().map(Tool::name).collect(Collectors.toSet());
        for (var hint : McpPlatformTaskSearch.hints()) {
            assertTrue(McpPlatformIntegrationService.GUIDE_TOPICS.containsKey(hint.topic()), hint.topic());
            assertTrue(tools.containsAll(hint.names()), hint.names().toString());
            assertEquals(hint.names().size(), Set.copyOf(hint.names()).size());
        }
        var goals = Map.ofEntries(
                Map.entry("帮我创建一个分析销售数据的智能体", "reachai_agent_create"),
                Map.entry("在 ReachAI 的 orders 项目里创建一个销售分析智能体。先看看有没有同名智能体。只保存草稿，不发布。告诉我能查到哪些销售数据，还有哪些权限需要补充。", "reachai_agent_create"),
                Map.entry("在 erp_sandbox 新建一个智能体", "reachai_agent_create"),
                Map.entry("新建工作流，先别发布", "reachai_workflow_create_draft"),
                Map.entry("暂停定时任务", "reachai_automation_pause"),
                Map.entry("新建智能体", "reachai_agent_create"),
                Map.entry("修改智能体草稿", "reachai_agent_draft_context"),
                Map.entry("发布智能体", "reachai_agent_request_publish"),
                Map.entry("把员工反复执行的操作固化成工作流", "reachai_workflow_create_draft"),
                Map.entry("帮我建一个工作流", "reachai_workflow_create_draft"),
                Map.entry("核对这个工作流能不能发布", "reachai_workflow_validate_release"),
                Map.entry("排查失败的运行", "reachai_run_diagnostics"),
                Map.entry("把合同导入知识库", "reachai_knowledge_bases_list"),
                Map.entry("每天自动生成经营分析报告", "reachai_automations_list"),
                Map.entry("模型连通性测试", "reachai_model_test"),
                Map.entry("帮我检查一下订单系统接入情况", "reachai_doctor"),
                Map.entry("员工用自己的 Codex 办业务", "reachai_mcp_publications_list"),
                Map.entry("让员工使用自己的 Codex 办理业务", "reachai_mcp_publications_list"),
                Map.entry("让 AI 阅读合同并填写业务表单", "reachai_embed_pages"),
                Map.entry("给一个无法修改源码的老系统接入 AI", "reachai_projects_list"),
                Map.entry("将企业现有知识交给 AI 使用", "reachai_knowledge_bases_list"),
                Map.entry("把员工反复执行的操作固化成流程", "reachai_workflow_create_draft"),
                Map.entry("查询员工写操作审批进度", "reachai_mcp_employee_write_approvals"),
                Map.entry("查询业务模块", "reachai_project_business_resources_get"),
                Map.entry("调整业务能力分类", "reachai_project_business_resources_get"),
                Map.entry("为订单新建业务模块", "reachai_project_business_resources_get"),
                Map.entry("员工使用情况", "reachai_mcp_usage"),
                Map.entry("查看 MCP 用量明细", "reachai_mcp_usage"),
                Map.entry("查询用户操作采集设置", "reachai_mcp_usage_activity_settings"),
                Map.entry("对比项目提示词版本", "reachai_prompts_list"),
                Map.entry("分析模型消耗", "reachai_mcp_usage_cost"),
                Map.entry("工作流列表", "reachai_workflows_search"),
                Map.entry("知识库命中率", "reachai_knowledge_stats"),
                Map.entry("知识库被哪些流程引用", "reachai_knowledge_usage"),
                Map.entry("MCP 发布改名", "reachai_mcp_publications_list"),
                Map.entry("让我的 ERP 支持 AI 对话和操作", "reachai_projects_list"),
                Map.entry("帮我把当前项目接入 ReachAI", "reachai_projects_list"),
                Map.entry("接入当前项目", "reachai_projects_list"),
                Map.entry("帮我扫描项目的候选模块", "reachai_onboarding_checkpoint"),
                Map.entry("查看项目的 AI 改造记录对账状态", "reachai_retrofit_records"),
                Map.entry("查看可见的 Skill 列表", "reachai_skills_list"),
                Map.entry("查看 API 市场里可用的外部接口", "reachai_api_market_entries"),
                Map.entry("查看项目的业务数据索引状态", "reachai_business_indexes_list"),
                Map.entry("继续编程任务", "reachai_ai_coding_task_context"),
                Map.entry("查看 AI Coding 任务进度", "reachai_ai_coding_tasks"),
                Map.entry("回答编程任务的问题", "reachai_ai_coding_task_questions"),
                Map.entry("选择要接入的业务模块", "reachai_onboarding_checkpoint"),
                Map.entry("恢复接入断点", "reachai_onboarding_checkpoint"),
                Map.entry("提取项目业务语义", "reachai_project_semantics_get"),
                Map.entry("核对角色调用权限", "reachai_tool_acl_explain"),
                Map.entry("给 sales 角色批量授权", "reachai_tool_acl_explain"),
                Map.entry("接纳新增业务方法", "reachai_capability_changes"),
                Map.entry("查看页面动作审核记录", "reachai_page_workbench_read"),
                Map.entry("对比智能体历史版本", "reachai_agent_config_versions"),
                Map.entry("检查查询默认值字段", "reachai_project_input_default_policy_get"),
                Map.entry("查看流程执行经验列表", "reachai_flow_evolution_experience_list"),
                Map.entry("预览 SOP 节点改动", "reachai_flow_evolution_sop_preview"),
                Map.entry("对比流程进化建议的版本效果", "reachai_flow_evolution_sop_effects"),
                Map.entry("查询审批进度", "reachai_platform_approval_status"));
        for (var goal : goals.entrySet()) {
            var results = service.callTool(admin, "reachai_catalog", Map.of("query", goal.getKey())).output();
            var items = (List<?>) results.get("items");
            assertFalse(items.isEmpty(), goal.getKey());
            assertEquals(goal.getValue(), ((Map<?, ?>) items.get(0)).get("name"), goal.getKey());
            assertTrue(items.size() <= 5, goal.getKey());
            assertEquals(items.size(), results.get("schemaCount"));
            var guide = service.callTool(admin, "reachai_guide", Map.of("goal", goal.getKey())).output();
            var topics = (List<?>) ((Map<?, ?>) guide.get("data")).get("recommendedTopics");
            assertEquals(results.get("guideTopic"), ((Map<?, ?>) topics.get(0)).get("topic"), goal.getKey());
            var task = (Map<?, ?>) service.callTool(admin, "reachai_context", Map.of("task", goal.getKey())).output().get("task");
            assertEquals(items, task.get("items"), goal.getKey());
            if (goal.getKey().contains("把当前项目接入 ReachAI")) {
                assertEquals("project-onboarding", task.get("guideTopic"));
                assertTrue(String.valueOf(task.get("nextStep")).contains("reachai_guide(topic=\"project-onboarding\")"));
            }
            if (goal.getKey().contains("老系统")) assertEquals("http-api-import", task.get("guideTopic"));
            if (goal.getKey().contains("表单")) {
                assertEquals("document-form", task.get("guideTopic"));
                assertTrue(items.stream().allMatch(row -> "READ".equals(((Map<?, ?>) row).get("executionMode"))));
            }
        }
        var first = service.callTool(admin, "reachai_catalog", Map.of("query", "新建智能体")).output();
        var next = service.callTool(admin, "reachai_catalog", Map.of("query", "新建智能体", "offset", first.get("nextOffset"))).output();
        var full = service.callTool(admin, "reachai_catalog", Map.of("query", "新建智能体", "limit", 100)).output();
        var paged = new java.util.ArrayList<Object>((List<?>) first.get("items"));
        paged.addAll((List<?>) next.get("items"));
        assertEquals(((List<?>) full.get("items")).stream().map(row -> ((Map<?, ?>) row).get("name")).limit(paged.size()).toList(),
                paged.stream().map(row -> ((Map<?, ?>) row).get("name")).toList());

        var reader = identity(false, "agent:read");
        var readonly = service.callTool(reader, "reachai_catalog", Map.of("query", "新建智能体")).output();
        assertFalse(readonly.toString().contains("reachai_agent_create"));
        var filtered = service.callTool(admin, "reachai_catalog",
                Map.of("query", "发布智能体", "mode", "READ", "module", "agent", "includeSchemas", false)).output();
        assertFalse(filtered.toString().contains("reachai_agent_request_publish"));
        assertEquals(0, filtered.get("schemaCount"));
        var unmatched = service.callTool(admin, "reachai_catalog", Map.of("query", "查询销售额")).output();
        assertEquals(0, unmatched.get("total"));
        assertTrue(unmatched.get("nextStep").toString().contains("员工 MCP"));
        assertTrue(McpPlatformTaskSearch.find("给员工发布报表") == null);
        assertTrue(McpPlatformTaskSearch.find("创建工作流并修改智能体") == null);
        var noRelease = service.callTool(admin, "reachai_catalog", Map.of("query", "请不要发布智能体")).output();
        assertTrue(((List<?>) noRelease.get("items")).stream().allMatch(row -> "READ".equals(((Map<?, ?>) row).get("executionMode"))));
        assertTrue(McpPlatformTaskSearch.find("不要创建智能体") == null);
        assertTrue(McpPlatformTaskSearch.find("不要给角色批量授权") == null);
        assertTrue(McpPlatformTaskSearch.find("查询角色权限").names().stream().noneMatch(name -> name.contains("request")));
        assertTrue(McpPlatformTaskSearch.find("给新的项目成员分配角色") == null);
        assertTrue(McpPlatformTaskSearch.find("查看独立提示词版本") == null);
        assertTrue(McpPlatformTaskSearch.find("创建并发布智能体") == null);
        assertTrue(McpPlatformTaskSearch.find("核对这个智能体能否发布") == null);
        assertTrue(McpPlatformTaskSearch.find("reachai_agent_create") == null);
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

        // 5. Approval state machine: request, read status, then execute the approved operation explicitly.
        doReturn(ResponseEntity.ok(approval("WORKFLOW_PUBLISH", "WORKFLOW:wf-1", "PENDING")))
                .when(workflowReleases).request(eq(writer), eq("wf-1"), eq("r1"), eq("v1"), eq(null), any());
        var requested = service.callTool(writer, "reachai_approval", Map.of(
                "stage", "REQUEST",
                "tool", "reachai_workflow_request_publish",
                "arguments", Map.of("workflowId", "wf-1", "baseRevision", "r1", "version", "v1",
                        "invocationId", "00000000-0000-0000-0000-000000000099")));
        assertTrue(requested.success());
        assertEquals("/me/work?tab=todo&reviews=appr-1", ((Map<?,?>)requested.output().get("decision")).get("reviewPath"));
        assertEquals("reachai_workflow_request_publish", requested.publishedName());

        doReturn(ResponseEntity.ok(Map.of("id", "wf-1", "version", "v1")))
                .when(workflowReleases).execute(writer, "appr-1");
        doReturn(approval("WORKFLOW_PUBLISH", "WORKFLOW:wf-1", "APPROVED")).when(approvals).status(writer, "appr-1");
        var status = service.callTool(writer, "reachai_read", Map.of("tool", "reachai_platform_approval_status",
                "arguments", Map.of("approvalId", "appr-1")));
        var approvedTool = (Map<?, ?>) status.output().get("approvedTool");
        assertEquals("reachai_workflow_execute_approved_publish", approvedTool.get("name"));
        var execution = Map.<String, Object>of("stage", "EXECUTE", "tool", approvedTool.get("name"),
                "arguments", Map.of("approvalId", "appr-1"));
        assertEquals(approvedTool.get("name"), service.effectiveAuditToolName("reachai_approval", execution));
        var executed = service.callTool(writer, "reachai_approval", execution);
        assertTrue(executed.success());
        assertEquals("reachai_workflow_execute_approved_publish", executed.publishedName());
        verify(workflowReleases).execute(writer, "appr-1");
    }

    @Test
    void everyObjectInputHasADeclaredShapeOrAnExplicitDynamicContract() {
        var tools = McpPlatformProtocolService.registeredDomainTools();
        for (Tool tool : tools) {
            var schema = McpPlatformGatewayTools.schemaOf(tool);
            for (var field : tool.properties().entrySet()) {
                if (!(field.getValue() instanceof Map<?, ?> shape) || !"object".equals(shape.get("type"))) continue;
                boolean fixed = shape.get("properties") instanceof Map<?, ?> keys && !keys.isEmpty();
                boolean dynamic = shape.containsKey("additionalProperties") && shape.get("description") instanceof String desc && !desc.isBlank();
                assertTrue(fixed || dynamic, tool.name() + "." + field.getKey());
            }
            if (tool.acceptsProjectReference()) {
                assertTrue(((Map<?, ?>) schema.get("properties")).containsKey("projectCode"));
                assertEquals(2, ((List<?>) schema.get("oneOf")).size());
                assertFalse(((List<?>) schema.get("required")).contains("projectId"));
            }
        }
        assertEquals(List.of("traceId"), McpPlatformInputSchemas.evalSource(false).get("required"));
        assertEquals(true, McpPlatformInputSchemas.credential().get("writeOnly"));
        assertEquals(true, McpPlatformInputSchemas.secrets().get("writeOnly"));
    }

    private static PlatformAiApprovalService.ApprovalView approval(String action, String subject, String status) {
        return new PlatformAiApprovalService.ApprovalView("appr-1", 19L, action, subject, null, status,
                "digest", null, null, null, null, null, null);
    }

    @Test
    void approvalGroupsReturnOneLinkAndOnlyOwnedExecutableNextSteps() {
        var approvals = mock(PlatformAiApprovalService.class);
        var service = newService(mock(PlatformAuthAuditService.class), mock(McpPlatformWorkflowAuthoringPort.class),
                mock(McpPlatformWorkflowReleaseService.class), approvals, null);
        var actor = identity(false, "*");
        var ids = List.of(java.util.UUID.randomUUID().toString(), java.util.UUID.randomUUID().toString());
        var pending = java.util.stream.IntStream.range(0, 2).mapToObj(i -> new PlatformAiApprovalService.ApprovalView(
                ids.get(i), 19L, "CAPABILITY_CHANGE_REVIEW", "CAPABILITY_CHANGE:orders:" + (i+1), null,
                "PENDING", "digest", null, null, null, null, null, null)).toList();
        doReturn(pending).when(approvals).statuses(actor, ids);
        var result = service.callTool(actor, "reachai_read", Map.of("tool", "reachai_platform_approval_group",
                "arguments", Map.of("approvalIds", ids)));
        assertTrue(result.success());
        var decision = (Map<?, ?>) result.output().get("decision");
        assertEquals("/me/work?tab=todo&reviews=" + String.join(",", ids), decision.get("reviewPath"));
        assertEquals(2, ((List<?>)result.output().get("items")).size());
        assertFalse(result.output().containsKey("approvedTool"));
        verify(approvals).checkPendingAdditions(actor, pending);
        var approved = new PlatformAiApprovalService.ApprovalView(ids.get(0), 19L, "CAPABILITY_CHANGE_REVIEW",
                pending.get(0).subject(), null, "APPROVED", "digest", null, null, null, null, null, null);
        doReturn(pending, List.of(approved, pending.get(1))).when(approvals).statuses(actor, ids);
        var resumed = service.callTool(actor, "reachai_read", Map.of("tool", "reachai_platform_approval_group",
                "arguments", Map.of("approvalIds", ids, "waitSeconds", 2))).output();
        var items = (List<?>)resumed.get("items");
        assertTrue(((Map<?,?>) items.get(0)).containsKey("approvedTool"));
        assertFalse(((Map<?,?>) items.get(1)).containsKey("approvedTool"));
        assertEquals("/me/work?tab=todo&reviews=" + ids.get(1), ((Map<?,?>)resumed.get("decision")).get("reviewPath"));
        for (var invalid : List.of(-1, 21, 0.5, "20")) {
            assertFalse(service.callTool(actor, "reachai_read", Map.of("tool", "reachai_platform_approval_status",
                    "arguments", Map.of("approvalId", ids.get(0), "waitSeconds", invalid))).success());
        }
        assertFalse(service.callTool(actor, "reachai_read", Map.of("tool", "reachai_platform_approval_group",
                "arguments", Map.of("approvalIds", List.of(ids.get(0), ids.get(0))))).success());
    }

    @Test
    void projectPolicyAndAgentVersionReadsRequireTheirRespectivePermissionsAndExactReference() {
        var service = newService(mock(PlatformAuthAuditService.class), mock(McpPlatformWorkflowAuthoringPort.class),
                mock(McpPlatformWorkflowReleaseService.class), mock(PlatformAiApprovalService.class), null);
        var actor = identity(false, "agent:read", "platform:read");
        doReturn(ResponseEntity.ok("ok")).when(service.reads).getAgentConfigVersion(actor.session(), "bot", 5L);
        doReturn(ResponseEntity.ok("ok")).when(service.capabilities).inputDefaultPolicy(actor.session(), "erp", "CAPABILITY", "orders.get");
        var agent = Map.<String,Object>of("tool", "reachai_agent_config_version_get",
                "arguments", Map.of("agentId", "bot", "configVersionId", 5L));
        var defaults = Map.<String,Object>of("tool", "reachai_project_input_default_policy_get",
                "arguments", Map.of("projectCode", "erp", "sourceKind", "CAPABILITY", "sourceRef", "orders.get"));
        assertTrue(service.callTool(actor, "reachai_read", agent).success());
        assertTrue(service.callTool(actor, "reachai_read", defaults).success());
        assertThrows(McpDomainException.class, () -> service.callTool(identity(false, "agent:read"), "reachai_read", defaults));
        assertThrows(McpDomainException.class, () -> service.callTool(identity(false, "platform:read"), "reachai_read", agent));
    }

    @Test
    void onlyApprovedOwnedAndAuthorizedRequestsDiscloseTheirExactExecutor() {
        var approvals = mock(PlatformAiApprovalService.class);
        var releases = mock(McpPlatformWorkflowReleaseService.class);
        var service = newService(mock(PlatformAuthAuditService.class), mock(McpPlatformWorkflowAuthoringPort.class),
                releases, approvals, null);
        var actor = identity(false, "*");
        var tools = McpPlatformProtocolService.registeredDomainTools().stream()
                .collect(Collectors.toMap(Tool::name, tool -> tool));
        var samples = Map.of("SKILL:[0-9]+:VERSION:[0-9]+", "SKILL:8:VERSION:2",
                "SKILL:AUTHOR:.+:.+", "SKILL:AUTHOR:acme:test", "SKILL:[0-9]+:EDIT:[0-9]+", "SKILL:8:EDIT:2",
                "SKILL:[0-9]+:METADATA", "SKILL:8:METADATA");
        for (var route : McpPlatformApprovalRoutes.ROUTES) {
            String pattern = route.subject() == null ? "RESOURCE:1" : route.subject().pattern();
            var row = approval(route.action(), samples.getOrDefault(pattern, pattern.replace(".+", "1")), "APPROVED");
            assertEquals(tools.get(route.executor()), McpPlatformApprovalRoutes.approvedTool(actor, row, tools), route.executor());
            assertTrue(tools.containsKey(route.executor()));
            assertTrue(tools.keySet().containsAll(route.requests()));
        }
        var args = Map.<String, Object>of("tool", "reachai_platform_approval_status", "arguments", Map.of("approvalId", "appr-1"));
        for (String state : List.of("PENDING", "FAILED", "UNKNOWN", "EXECUTING", "REJECTED", "EXPIRED", "SUCCEEDED")) {
            doReturn(approval("WORKFLOW_PUBLISH", "WORKFLOW:wf", state)).when(approvals).status(actor, "appr-1");
            assertFalse(service.callTool(actor, "reachai_read", args).output().containsKey("approvedTool"));
        }
        var sdk = approval("WORKFLOW_PUBLISH", "WORKFLOW_SDK_PARAM:wf", "APPROVED");
        doReturn(sdk).when(approvals).status(actor, "appr-1");
        var status = service.callTool(actor, "reachai_read", args).output();
        assertEquals("reachai_workflow_sdk_param_execute_approved_update", ((Map<?, ?>) status.get("approvedTool")).get("name"));
        assertEquals(null, McpPlatformApprovalRoutes.approvedTool(identity(false, "agent:read"), sdk, tools));
        assertEquals(null, McpPlatformApprovalRoutes.approvedTool(actor, approval("WORKFLOW_PUBLISH", "OTHER:wf", "APPROVED"), tools));
        var mismatch = assertThrows(McpDomainException.class, () -> service.callTool(actor, "reachai_approval", Map.of(
                "stage", "EXECUTE", "tool", "reachai_workflow_execute_approved_publish",
                "arguments", Map.of("approvalId", "appr-1"))));
        assertEquals("MCP_APPROVAL_NOT_EXECUTABLE", mismatch.code());
        org.mockito.Mockito.verifyNoInteractions(releases);
    }

    @Test
    void taskContextStaysWithinGrantsAndKeepsFullInventoryAvailable() {
        var service = newService(mock(PlatformAuthAuditService.class), mock(McpPlatformWorkflowAuthoringPort.class),
                mock(McpPlatformWorkflowReleaseService.class), mock(PlatformAiApprovalService.class),
                new McpPlatformIntegrationService(null, null, null, null, null, new ObjectMapper()));
        var reader = identity(true, "agent:read");
        var result = service.callTool(reader, "reachai_context", Map.of("task", "新建智能体")).output();
        assertEquals(true, result.get("permissionsOutdated"));
        assertFalse(result.containsKey("permissionGrants"));
        var task = (Map<?, ?>) result.get("task");
        assertEquals(true, task.get("partial"));
        assertFalse(task.get("items").toString().contains("reachai_agent_create"));
        var admin = identity(false, "*");
        var all = service.callTool(admin, "reachai_catalog", Map.of("mode", "APPROVAL", "limit", 100)).output();
        assertEquals(McpPlatformApprovalRoutes.names().size(), all.get("total"));
        var typical = service.callTool(admin, "reachai_catalog", Map.of("module", "agent", "limit", 100)).output();
        assertFalse(typical.toString().contains("approvalStage=EXECUTE"));
        assertFalse(typical.toString().contains("pairedTool="));
        assertEquals("TRIGGER", McpPlatformWriteEffect.of("reachai_automation_run_now").name());
        assertEquals("REVOKE_OR_DELETE", McpPlatformWriteEffect.of("reachai_mcp_employee_connection_revoke").name());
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
        return new McpPlatformProtocolFixture()
                .authoring(authoring)
                .approvals(approvals)
                .objectMapper(new ObjectMapper())
                .audit(audit)
                .workflowReleases(workflowReleases)
                .integration(integration)
                .build();
    }
}
