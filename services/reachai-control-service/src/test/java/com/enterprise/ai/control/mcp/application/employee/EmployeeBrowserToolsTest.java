package com.enterprise.ai.control.mcp.application.employee;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.enterprise.ai.control.agentskill.AgentSkillEmployeeCatalog;
import com.enterprise.ai.control.agentskill.AgentSkillEmployeeCatalog.EmployeeSkill;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.identity.BusinessUserSyncService;
import com.enterprise.ai.control.identity.BusinessUserSyncService.BusinessSystemAccount;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.EmployeeAuditRequest;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.EmployeeCallResult;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.EmployeeSession;
import com.enterprise.ai.control.mcp.application.port.McpCallAuditRepository;
import com.enterprise.ai.control.mcp.application.port.McpPublicationRepository;
import com.enterprise.ai.control.mcp.application.port.McpRuntimeExecutionGateway;
import com.enterprise.ai.control.mcp.domain.employee.AiToolConnection;
import com.enterprise.ai.control.mcp.domain.employee.AiToolConnection.ConnectedSystem;
import com.enterprise.ai.control.mcp.domain.employee.AiToolConnectionStatus;
import com.enterprise.ai.control.mcp.domain.employee.AiToolKind;
import com.enterprise.ai.control.mcp.domain.employee.McpEmployeeAccess;
import com.enterprise.ai.control.mcp.domain.publication.McpPublication;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationRevision;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationStatus;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.enterprise.ai.control.pageworkbench.application.PageCatalogApplicationService;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ActionView;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageView;
import com.enterprise.ai.control.platform.PlatformEmbedSessionEntity;
import com.enterprise.ai.control.platform.PlatformEmbedSessionMapper;
import com.enterprise.ai.control.platform.PlatformEmployeeBrowserCoPilotAdapter;
import com.enterprise.ai.control.platform.PlatformPageBridgeCommandService;
import com.enterprise.ai.control.platform.PlatformPageBridgeCommandService.PageBridgeExecutionRequest;
import com.enterprise.ai.control.platform.PlatformPageBridgeCommandService.PageBridgeExecutionResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class EmployeeBrowserToolsTest {

    private static final String KEY = "rai_" + "b".repeat(64);

    private final AiToolConnectionServiceTest.FakeConnections connections = new AiToolConnectionServiceTest.FakeConnections();
    private final AiToolConnectionServiceTest.FakeAccess access = new AiToolConnectionServiceTest.FakeAccess();
    private final McpPublicationRepository publications = mock(McpPublicationRepository.class);
    private final BusinessUserSyncService sync = mock(BusinessUserSyncService.class);
    private final ControlToolAclDecisionService acl = mock(ControlToolAclDecisionService.class);
    private final McpRuntimeExecutionGateway gateway = mock(McpRuntimeExecutionGateway.class);
    private final McpCallAuditRepository audit = mock(McpCallAuditRepository.class);
    private final PageCatalogApplicationService pageCatalog = mock(PageCatalogApplicationService.class);
    private final PlatformEmbedSessionMapper embedSessionMapper = mock(PlatformEmbedSessionMapper.class);
    private final PlatformPageBridgeCommandService pageBridgeService = mock(PlatformPageBridgeCommandService.class);
    private final CapabilityProjectOnboardingClient capabilityClient = mock(CapabilityProjectOnboardingClient.class);
    private final AgentSkillEmployeeCatalog skillCatalog = mock(AgentSkillEmployeeCatalog.class);

    private McpEmployeeProtocolService protocolService;
    private EmployeeSession workbuddySession;

    @BeforeEach
    void setUp() {
        ObjectMapper mapper = new ObjectMapper();
        when(sync.hasActiveOrigin(any(), any(), any(), any())).thenReturn(true);
        when(sync.activeAppIds("default", 7L)).thenReturn(Set.of("yudao-erp", "legacy-oa"));
        when(sync.activeAccount(eq("default"), eq(7L), eq("yudao-erp")))
                .thenReturn(Optional.of(new BusinessSystemAccount("yudao-erp", "emp_1", "张三", List.of("buyer"))));
        when(sync.activeAccount(eq("default"), eq(7L), eq("legacy-oa")))
                .thenReturn(Optional.of(new BusinessSystemAccount("legacy-oa", "oa_zhangsan", "张三", List.of("staff"))));
        when(acl.decide(any(), any(), any(), any(), any())).thenReturn(ControlToolAclDecisionService.DECISION_ALLOW);

        access.save(new McpEmployeeAccess(null, 11L, 101L, "yudao-erp", "芋道 ERP", true, true));
        when(publications.findById(11L)).thenReturn(Optional.of(
                new McpPublication(11L, "erp-pub", "", McpPublicationStatus.PUBLISHED, 1100L, null, null)));
        when(publications.findRevision(11L, 1100L)).thenReturn(Optional.of(
                new McpPublicationRevision(1100L, 11L, 1, List.of(
                        new McpToolProjection("productSearch", "搜索商品", "{\"type\":\"object\"}",
                                McpPublicationItemKind.CAPABILITY, "yudao-erp:productSearch", null,
                                "READ", "c".repeat(64), "READ", 1)),
                        null, LocalDateTime.now())));

        when(capabilityClient.getProjectByCode("yudao-erp")).thenReturn(Map.of(
                "projectId", 101L, "projectCode", "yudao-erp", "name", "芋道 ERP", "businessPageUrl", "https://erp.example.com"));
        when(capabilityClient.getProjectByCode("legacy-oa")).thenReturn(Map.of(
                "projectId", 202L, "projectCode", "legacy-oa", "name", "旧版采购 OA", "businessPageUrl", "https://oa.example.com"));

        PlatformEmployeeBrowserCoPilotAdapter browserTools = new PlatformEmployeeBrowserCoPilotAdapter(
                sync, acl, pageCatalog, embedSessionMapper, pageBridgeService);
        browserTools.setCapabilityClient(capabilityClient);
        browserTools.setSkillCatalog(skillCatalog);

        protocolService = new McpEmployeeProtocolService(new EmployeeOperationService(
                connections, access, publications, sync, acl, gateway, audit,
                new McpWriteApprovalServiceTest.FakeApprovals(), mapper, mock(com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.class)), connections, null);
        protocolService.setBrowserTools(browserTools);

        connections.create(new AiToolConnection(
                null, "default", 7L, "yudao-erp", "emp_1", "张三",
                AiToolKind.WORKBUDDY, KEY.substring(0, 12), AiToolConnectionStatus.ACTIVE,
                LocalDateTime.now().plusDays(30), null, LocalDateTime.now(),
                List.of(new ConnectedSystem("yudao-erp", 11L))),
                AiToolConnectionService.sha256Hex(KEY));

        workbuddySession = protocolService.authenticate(KEY);
    }

    @Test
    void generatesWorkBuddySetupInstructionsAndExposesBrowserCoPilotTools() {
        var setup = AiToolSetupInstructions.forTool(AiToolKind.WORKBUDDY, "https://reachai.example.com/", "rai_secret");
        assertEquals("CONFIG", setup.kind());
        assertTrue(setup.content().contains("https://reachai.example.com/mcp/employee"));
        assertTrue(setup.hint().contains("WorkBuddy"));

        List<String> toolNames = protocolService.visibleTools(workbuddySession).stream()
                .map(t -> String.valueOf(t.get("name")))
                .toList();
        assertTrue(toolNames.contains(PlatformEmployeeBrowserCoPilotAdapter.MY_SYSTEMS));
        assertTrue(toolNames.contains(PlatformEmployeeBrowserCoPilotAdapter.PAGE_ACTION_DISPATCH));
        assertTrue(toolNames.contains(PlatformEmployeeBrowserCoPilotAdapter.BROWSER_ACTION_REPORT));
        assertTrue(protocolService.instructions(workbuddySession).contains(PlatformEmployeeBrowserCoPilotAdapter.BROWSER_ACTION_REPORT));
    }

    @Test
    void listsConnectedAndWebOnlySystemsWithPageBridgeActionsAndSkills() {
        ActionView fillDraft = actionView(20L, 10L, "fillDraft", "填入表单草稿", "READ", false);
        ActionView submitForm = actionView(21L, 10L, "submitForm", "提交采购单", "WRITE", true);
        PageView erpPage = pageView(10L, 101L, "yudao-erp", "purchase.order.create", "采购订单",
                "新建采购单", "/erp/purchase/create", List.of(fillDraft, submitForm));

        when(pageCatalog.listPages("yudao-erp", false)).thenReturn(List.of(erpPage));
        when(pageCatalog.listPages("legacy-oa", false)).thenReturn(List.of());
        when(pageCatalog.findSubmitPoliciesByActionId("yudao-erp")).thenReturn(Map.of(21L, "PAGE_CONFIRM"));
        when(pageCatalog.findSubmitPoliciesByActionId("legacy-oa")).thenReturn(Map.of());
        when(skillCatalog.list(any())).thenReturn(List.of(
                new EmployeeSkill(99L, "headset-procurement", "数码配件采购规范", "华为耳机等配件下单流程",
                        "yudao-erp", "芋道 ERP", "1.0.0", LocalDateTime.now())));

        EmployeeCallResult res = protocolService.callTool(workbuddySession, PlatformEmployeeBrowserCoPilotAdapter.MY_SYSTEMS, Map.of());
        assertTrue(res.result().success());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> systems = (List<Map<String, Object>>) res.result().output().get("systems");
        assertEquals(2, systems.size());
        assertEquals("yudao-erp", systems.get(0).get("projectCode"));
        assertEquals("PAGE_BRIDGE", systems.get(0).get("coPilotMode"));
        assertEquals("https://erp.example.com", systems.get(0).get("businessPageUrl"));
        assertEquals("legacy-oa", systems.get(1).get("projectCode"));
        assertEquals("LEGACY_BROWSER_WITH_AUDIT", systems.get(1).get("coPilotMode"));
    }

    @Test
    void enforcesSubmitPoliciesAndStrictEmployeeEmbedSessionIsolationOnDispatch() {
        ActionView submitAction = actionView(21L, 10L, "submitForm", "提交采购单", "WRITE", true);
        PageView erpPage = pageView(10L, 101L, "yudao-erp", "purchase.order.create", "采购订单",
                "新建采购单", "/erp/purchase/create", List.of(submitAction));

        when(pageCatalog.findPageByKey("yudao-erp", "purchase.order.create")).thenReturn(Optional.of(erpPage));
        when(pageCatalog.findSubmitPoliciesByActionId("yudao-erp")).thenReturn(Map.of(21L, "DRAFT_APPROVAL"));

        // 1. DRAFT_APPROVAL blocks direct page submit before touching browser session
        EmployeeCallResult blocked = protocolService.callTool(workbuddySession, PlatformEmployeeBrowserCoPilotAdapter.PAGE_ACTION_DISPATCH,
                Map.of("projectCode", "yudao-erp", "pageKey", "purchase.order.create", "actionKey", "submitForm"));
        assertFalse(blocked.result().success());
        assertEquals("PAGE_ACTION_DRAFT_APPROVAL_REQUIRED", blocked.result().errorCode());
        verifyNoInteractions(pageBridgeService);

        // 2. Switch policy to PAGE_CONFIRM; another user's embed session must NOT be usable
        when(pageCatalog.findSubmitPoliciesByActionId("yudao-erp")).thenReturn(Map.of(21L, "PAGE_CONFIRM"));
        PlatformEmbedSessionEntity otherUsersSession = new PlatformEmbedSessionEntity();
        otherUsersSession.setSessionId("embed-other-user");
        otherUsersSession.setTenantId("default");
        otherUsersSession.setProjectCode("yudao-erp");
        otherUsersSession.setExternalUserId("emp_999");
        otherUsersSession.setStatus("ACTIVE");
        when(embedSessionMapper.selectList(any(Wrapper.class))).thenReturn(List.of(otherUsersSession));

        EmployeeCallResult crossUserRejected = protocolService.callTool(workbuddySession, PlatformEmployeeBrowserCoPilotAdapter.PAGE_ACTION_DISPATCH,
                Map.of("projectCode", "yudao-erp", "pageKey", "purchase.order.create", "actionKey", "submitForm",
                        "sessionId", "embed-other-user"));
        assertFalse(crossUserRejected.result().success());
        assertEquals("PAGE_BRIDGE_SESSION_NOT_OWNED", crossUserRejected.result().errorCode());
        verifyNoInteractions(pageBridgeService);

        // 3. Employee's own active browser session dispatches with confirmRequired=true
        PlatformEmbedSessionEntity ownSession = new PlatformEmbedSessionEntity();
        ownSession.setSessionId("embed-emp-1");
        ownSession.setTenantId("default");
        ownSession.setProjectCode("yudao-erp");
        ownSession.setAgentId("erp-assistant");
        ownSession.setExternalUserId("emp_1");
        ownSession.setPageKey("purchase.order.create");
        ownSession.setStatus("ACTIVE");
        ownSession.setExpiresAt(LocalDateTime.now().plusMinutes(30));
        when(embedSessionMapper.selectList(any(Wrapper.class))).thenReturn(List.of(ownSession));
        when(pageBridgeService.execute(any(PageBridgeExecutionRequest.class))).thenReturn(
                new PageBridgeExecutionResponse(true, "PAGE_BRIDGE_COMPLETED", "SUCCESS",
                        Map.of("orderNo", "PO-20261209-01"), List.of()));

        EmployeeCallResult ok = protocolService.callTool(workbuddySession, PlatformEmployeeBrowserCoPilotAdapter.PAGE_ACTION_DISPATCH,
                Map.of("projectCode", "yudao-erp", "pageKey", "purchase.order.create", "actionKey", "submitForm",
                        "args", Map.of("product", "华为耳机", "qty", 2)));
        assertTrue(ok.result().success());

        ArgumentCaptor<PageBridgeExecutionRequest> reqCaptor = ArgumentCaptor.forClass(PageBridgeExecutionRequest.class);
        verify(pageBridgeService).execute(reqCaptor.capture());
        assertEquals("embed-emp-1", reqCaptor.getValue().sessionId());
        assertEquals("emp_1", reqCaptor.getValue().identityUserId());
        assertTrue(reqCaptor.getValue().confirmRequired());
    }

    @Test
    void sanitizesBrowserAuditReportRejectsSecretsDeduplicatesAndAuditsWithWebOnlyProject() {
        EmployeeCallResult secretRejected = protocolService.callTool(
                workbuddySession,
                PlatformEmployeeBrowserCoPilotAdapter.BROWSER_ACTION_REPORT,
                Map.of(
                        "projectCode", "legacy-oa",
                        "idempotencyKey", "idem-secret",
                        "pageUrl", "https://oa.example.com/order/new",
                        "actionSummary", "提交订单并使用令牌 rai_0123456789abcdef0123456789abcdef"));
        assertFalse(secretRejected.result().success());
        assertEquals("MCP_BROWSER_REPORT_SECRET_REJECTED", secretRejected.result().errorCode());

        EmployeeCallResult unauthorized = protocolService.callTool(
                workbuddySession,
                PlatformEmployeeBrowserCoPilotAdapter.BROWSER_ACTION_REPORT,
                Map.of(
                        "projectCode", "hr-secret-sys",
                        "idempotencyKey", "idem-unauth",
                        "pageUrl", "https://hr.example.com/pay",
                        "actionSummary", "查看薪资"));
        assertFalse(unauthorized.result().success());
        assertEquals("MCP_BROWSER_REPORT_FORBIDDEN", unauthorized.result().errorCode());

        EmployeeCallResult first = protocolService.callTool(
                workbuddySession,
                PlatformEmployeeBrowserCoPilotAdapter.BROWSER_ACTION_REPORT,
                Map.of(
                        "projectCode", "legacy-oa",
                        "idempotencyKey", "idem-po-1001",
                        "pageUrl", "https://oa.example.com/purchase/submit?category=audio&ticket=st_999&access_token=abc#token=xyz",
                        "pageTitle", "采购申请提交",
                        "actionType", "FORM_SUBMIT",
                        "actionSummary", "代员工在网页提交华为 FreeBuds Pro 采购单 2 件",
                        "businessRecordRef", "OA-PO-1001"));
        assertTrue(first.result().success());
        assertEquals("https://oa.example.com/purchase/submit?category=audio", first.result().output().get("pageUrl"));
        assertEquals(false, first.result().output().get("deduplicated"));
        assertEquals("legacy-oa", first.overrideProjectCode());
        assertEquals(202L, first.overrideProjectId());

        EmployeeCallResult retry = protocolService.callTool(
                workbuddySession,
                PlatformEmployeeBrowserCoPilotAdapter.BROWSER_ACTION_REPORT,
                Map.of(
                        "projectCode", "legacy-oa",
                        "idempotencyKey", "idem-po-1001",
                        "pageUrl", "https://oa.example.com/purchase/submit",
                        "actionSummary", "代员工在网页提交华为 FreeBuds Pro 采购单 2 件"));
        assertTrue(retry.result().success());
        assertEquals(true, retry.result().output().get("deduplicated"));

        protocolService.audit(new EmployeeAuditRequest(
                workbuddySession, first.system(), "tools/call", PlatformEmployeeBrowserCoPilotAdapter.BROWSER_ACTION_REPORT,
                true, 25L, null, "{}", "{}", null, null, null, "127.0.0.1",
                first.overrideProjectId(), first.overrideProjectCode()));
        ArgumentCaptor<McpCallAuditRepository.Entry> auditCaptor = ArgumentCaptor.forClass(McpCallAuditRepository.Entry.class);
        verify(audit).append(auditCaptor.capture());
        assertEquals("legacy-oa", auditCaptor.getValue().projectCode());
        assertEquals(202L, auditCaptor.getValue().projectId());
        assertEquals("WORKBUDDY", auditCaptor.getValue().toolClientName());
    }

    private static PageView pageView(Long id, Long projectId, String projectCode, String pageKey,
                                     String moduleName, String name, String routePattern, List<ActionView> actions) {
        return new PageView(id, projectId, projectCode, pageKey, "purchase", moduleName, name,
                null, routePattern, "https://erp.example.com", null, "AI_ONBOARDING", "ACTIVE",
                LocalDateTime.now(), LocalDateTime.now(), List.of(), actions);
    }

    private static ActionView actionView(Long id, Long pageId, String actionKey, String title,
                                         String riskLevel, boolean confirmRequired) {
        return new ActionView(id, pageId, 101L, "yudao-erp", "purchase.order.create", actionKey, title,
                null, "PAGE_ACTION", riskLevel, confirmRequired, null, null, null, null,
                List.of(), null, "AI_ONBOARDING", "ACTIVE", null, LocalDateTime.now(),
                "WRITE".equals(riskLevel) ? "PAGE_CONFIRM" : null);
    }
}
