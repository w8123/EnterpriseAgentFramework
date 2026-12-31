package com.enterprise.ai.control.mcp.application.employee;

import com.enterprise.ai.control.client.capability.CapabilitySemanticClient;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.identity.BusinessUserSyncService;
import com.enterprise.ai.control.identity.BusinessUserSyncService.BusinessSystemAccount;
import com.enterprise.ai.control.mcp.application.port.McpCallAuditRepository;
import com.enterprise.ai.control.mcp.application.port.McpPublicationRepository;
import com.enterprise.ai.control.mcp.application.port.McpRuntimeExecutionGateway;
import com.enterprise.ai.control.mcp.application.port.McpRuntimeExecutionGateway.EmployeeToolExecutionCommand;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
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
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemoryService;
import com.enterprise.ai.control.memory.PersonalMemorySharedQueryService;
import com.enterprise.ai.control.memory.PersonalMemoryProposalService;
import com.enterprise.ai.control.memory.PersonalMemorySettingsService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class McpEmployeeProtocolServiceTest {

    private static final String KEY = "rai_" + "a".repeat(64);

    private final AiToolConnectionServiceTest.FakeConnections connections = new AiToolConnectionServiceTest.FakeConnections();
    private final AiToolConnectionServiceTest.FakeAccess access = new AiToolConnectionServiceTest.FakeAccess();
    private final McpPublicationRepository publications = mock(McpPublicationRepository.class);
    private final BusinessUserSyncService sync = mock(BusinessUserSyncService.class);
    private final ControlToolAclDecisionService acl = mock(ControlToolAclDecisionService.class);
    private final McpRuntimeExecutionGateway gateway = mock(McpRuntimeExecutionGateway.class);
    private final McpCallAuditRepository audit = mock(McpCallAuditRepository.class);
    private McpEmployeeProtocolService service;

    @BeforeEach
    void setUp() {
        when(sync.hasActiveOrigin(any(), any(), any(), any())).thenReturn(true);
        service = new McpEmployeeProtocolService(new EmployeeOperationService(connections, access, publications, sync, acl, gateway, audit,
                new McpWriteApprovalServiceTest.FakeApprovals(), new ObjectMapper(), mock(com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.class)), connections, null);
        access.save(new McpEmployeeAccess(null, 11L, 1L, "yudao-erp", "芋道 ERP", true, true));
        access.save(new McpEmployeeAccess(null, 12L, 3L, "crm", "客户管理", true, true));
        published(11L, List.of(tool("erpStockPage", "READ", "yudao-erp.erpStockPage"),
                tool("erpCustomerDelete", "IRREVERSIBLE", "yudao-erp.erpCustomerDelete"),
                tool("search", "READ", "yudao-erp.search")));
        published(12L, List.of(tool("search", "READ", "crm.search")));
        when(sync.activeAccount(eq("default"), eq(7L), eq("yudao-erp")))
                .thenReturn(Optional.of(new BusinessSystemAccount("yudao-erp", "1", "张三", List.of("erp_user"))));
        when(sync.activeAccount(eq("default"), eq(7L), eq("crm")))
                .thenReturn(Optional.of(new BusinessSystemAccount("crm", "zs", "张三", List.of("sales"))));
    }

    @Test
    void unknownRevokedOrExpiredKeysAreRejected() {
        assertEquals("MCP_CLIENT_UNAUTHENTICATED",
                assertThrows(McpDomainException.class, () -> service.authenticate("mcp_x")).code());
        assertEquals("MCP_CLIENT_UNAUTHENTICATED",
                assertThrows(McpDomainException.class, () -> service.authenticate(KEY)).code());

        long id = connect(LocalDateTime.now().plusDays(1), "yudao-erp").id();
        connections.revoke(id, LocalDateTime.now());
        assertEquals("MCP_CLIENT_REVOKED",
                assertThrows(McpDomainException.class, () -> service.authenticate(KEY)).code());
    }

    @Test
    void expiredConnectionIsPersistedAsExpired() {
        long id = connect(LocalDateTime.now().minusMinutes(1), "yudao-erp").id();

        assertEquals("MCP_CLIENT_EXPIRED",
                assertThrows(McpDomainException.class, () -> service.authenticate(KEY)).code());
        assertEquals(AiToolConnectionStatus.EXPIRED, connections.rows.get(id).state());
    }

    @Test
    void employeeNoLongerActiveAnywhereCannotUseTheConnection() {
        connect(LocalDateTime.now().plusDays(1), "yudao-erp");
        when(sync.activeAccount(any(), anyLong(), eq("yudao-erp"))).thenReturn(Optional.empty());

        assertEquals("MCP_CLIENT_DISABLED",
                assertThrows(McpDomainException.class, () -> service.authenticate(KEY)).code());
    }

    @Test
    void revokedOriginCannotUseConnectionEvenWhenAnotherSystemRemainsActive() {
        connect(LocalDateTime.now().plusDays(1), "yudao-erp", "crm");
        when(sync.hasActiveOrigin(eq("default"), eq(7L), eq("yudao-erp"), eq("1"))).thenReturn(false);
        assertEquals("MCP_CLIENT_DISABLED", assertThrows(McpDomainException.class,
                () -> service.authenticate(KEY)).code());
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test
    void multiSystemTypedCallRequiresProjectEvenWhenOneAccountIsTemporarilyUnavailable() {
        connect(LocalDateTime.now().plusDays(1), "yudao-erp", "crm");
        when(sync.activeAccount(any(), anyLong(), eq("crm"))).thenReturn(Optional.empty());
        var session = service.authenticate(KEY);
        assertEquals(1, session.systems().size());
        var binding = new com.enterprise.ai.control.mcp.application.protocol.McpWorkflowBinding(
                null, "quote", "input", "output", null);
        assertEquals("MCP_WORKFLOW_BINDING_PROJECT_REQUIRED", assertThrows(McpDomainException.class,
                () -> service.callWorkflow(session, binding, Map.of())).code());
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test
    void toolsHideIrreversibleAndPrefixOnlyCollidingNames() {
        connect(LocalDateTime.now().plusDays(1), "yudao-erp", "crm");

        when(acl.decideAll(eq(List.of("erp_user")), eq(1L), eq("yudao-erp"), any()))
                .thenReturn(Map.of("yudao-erp.erpStockPage", "ALLOW", "yudao-erp.search", "ALLOW"));
        when(acl.decideAll(eq(List.of("sales")), eq(3L), eq("crm"), any()))
                .thenReturn(Map.of("crm.search", "ALLOW"));
        var names = service.visibleTools(service.authenticate(KEY)).stream().map(t -> t.get("name")).toList();

        assertEquals(List.of("erpStockPage", "yudao-erp__search", "crm__search"), names);
    }

    @Test
    void discoveryHidesDeniedSourcesWithoutRenamingTheOtherSystemsTool() {
        connect(LocalDateTime.now().plusDays(1), "yudao-erp", "crm");
        when(acl.decideAll(eq(List.of("erp_user")), eq(1L), eq("yudao-erp"), any()))
                .thenReturn(Map.of("yudao-erp.search", "DENY_EXPLICIT"));
        when(acl.decideAll(eq(List.of("sales")), eq(3L), eq("crm"), any()))
                .thenReturn(Map.of("crm.search", "ALLOW"));
        var tools = service.visibleTools(service.authenticate(KEY));
        assertEquals(List.of("crm__search"), tools.stream().map(t -> t.get("name")).toList());
    }

    @Test
    void legacyRiskLabelsAreNotExposedOrDispatched() {
        var legacy = new McpToolProjection("oldWrite", "d", "{}", McpPublicationItemKind.CAPABILITY,
                "yudao-erp.oldWrite", null, "READ", "c".repeat(64), null, null);
        published(11L, List.of(legacy));
        connect(LocalDateTime.now().plusDays(1), "yudao-erp");
        var session = service.authenticate(KEY);
        assertTrue(service.visibleTools(session).isEmpty());
        assertTrue(service.instructions(session).contains("重新校验并发布"));
        assertEquals("MCP_TOOL_NOT_VISIBLE", assertThrows(McpDomainException.class,
                () -> service.callTool(session, "oldWrite", Map.of())).code());
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test
    void callIsDeniedWithoutTheEmployeesCallPermission() {
        connect(LocalDateTime.now().plusDays(1), "yudao-erp");
        when(acl.decide(eq(List.of("erp_user")), eq(1L), eq("yudao-erp"), eq("TOOL"),
                eq("yudao-erp.erpStockPage"))).thenReturn("DENY");
        var session = service.authenticate(KEY);

        McpDomainException denied = assertThrows(McpDomainException.class,
                () -> service.callTool(session, "erpStockPage", Map.of()));
        assertEquals("MCP_TOOL_ACL_DENIED", denied.code());
        verify(gateway, never()).executeAsEmployee(any());

        assertEquals("MCP_TOOL_NOT_VISIBLE", assertThrows(McpDomainException.class,
                () -> service.callTool(session, "erpCustomerDelete", Map.of())).code());
    }

    @Test
    void allowedCallRunsAsTheEmployeesAccountInThatSystem() {
        AiToolConnection connection = connect(LocalDateTime.now().plusDays(1), "yudao-erp", "crm");
        when(acl.decide(eq(List.of("sales")), eq(3L), eq("crm"), eq("TOOL"), eq("crm.search")))
                .thenReturn(ControlToolAclDecisionService.DECISION_ALLOW);
        when(gateway.executeAsEmployee(any())).thenReturn(new McpRuntimeExecutionGateway.ExecutionOutcome(
                true, "OK", Map.of("data", List.of()), "9", "mcp_t", null));
        var session = service.authenticate(KEY);

        var called = service.callTool(session, "crm__search", Map.of("q", "鼠标"));

        assertTrue(called.result().success());
        ArgumentCaptor<EmployeeToolExecutionCommand> command = ArgumentCaptor.forClass(EmployeeToolExecutionCommand.class);
        verify(gateway).executeAsEmployee(command.capture());
        assertEquals("zs", command.getValue().externalUserId());
        assertEquals(List.of("sales"), command.getValue().employeeRoles());
        assertFalse(command.getValue().personalApplicationRead());
        assertEquals("crm", command.getValue().projectCode());
        assertEquals(3L, command.getValue().projectId());
        assertEquals("crm.search", command.getValue().sourceRef());
        assertEquals("search", command.getValue().toolName());
        assertEquals("default", command.getValue().tenantId());
        assertEquals(connection.id(), command.getValue().connectionId());
        assertEquals("CLAUDE_CODE", command.getValue().aiToolKind());
        assertEquals(12L, command.getValue().publicationId());

        service.audit(new EmployeeOperationService.EmployeeAuditRequest(session, called.system(), "tools/call",
                "crm__search", true, 5L, null, null, null, null, "mcp_t", "9", "127.0.0.1"));
        ArgumentCaptor<McpCallAuditRepository.Entry> entry = ArgumentCaptor.forClass(McpCallAuditRepository.Entry.class);
        verify(audit).append(entry.capture());
        assertEquals(connection.id(), entry.getValue().connectionId());
        assertEquals("zs", entry.getValue().externalUserId());
        assertEquals("CLAUDE_CODE", entry.getValue().toolClientName());
        assertEquals("crm", entry.getValue().projectCode());
        assertEquals(3L, entry.getValue().projectId());
    }

    private final PersonalMemorySharedQueryService shared = mock(PersonalMemorySharedQueryService.class);
    private final PersonalMemoryProposalService proposals = mock(PersonalMemoryProposalService.class);

    private EmployeeMemoryTools tools(PersonalMemoryService memories, PersonalMemorySharedQueryService shared) {
        var settings = mock(PersonalMemorySettingsService.class);
        when(settings.get(any())).thenReturn(PersonalMemorySettingsService.Settings.INHERIT);
        return new EmployeeMemoryTools(memories, shared, proposals, settings);
    }

    @Test
    void memoryToolsWorkOnTheEmployeesOwnMemoriesAndOnlyConnectedProjects() {
        PersonalMemoryService memories = mock(PersonalMemoryService.class);
        McpEmployeeProtocolService withMemory = new McpEmployeeProtocolService(new EmployeeOperationService(connections, access, publications,
                sync, acl, gateway, audit, new McpWriteApprovalServiceTest.FakeApprovals(), new ObjectMapper(), mock(com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.class)), connections,
                tools(memories, shared));
        connect(LocalDateTime.now().plusDays(1), "yudao-erp");
        var session = withMemory.authenticate(KEY);
        PersonalMemoryPrincipal owner = PersonalMemoryPrincipal.business("default", "1", "yudao-erp");
        when(proposals.propose(eq(owner), any(), any(), any(), any())).thenReturn(
                new PersonalMemoryProposalService.Receipt("pending-1", "PENDING"));

        var visible = withMemory.visibleTools(session);
        var names = visible.stream().map(t -> t.get("name")).toList();
        assertTrue(names.containsAll(List.of(EmployeeMemoryTools.SEARCH, EmployeeMemoryTools.SAVE,
                EmployeeMemoryTools.FORGET)));
        for (var item : visible) {
            if (!List.of(EmployeeMemoryTools.SEARCH, EmployeeMemoryTools.SAVE, EmployeeMemoryTools.FORGET)
                    .contains(item.get("name"))) continue;
            @SuppressWarnings("unchecked")
            var hints = (Map<String, Object>) item.get("annotations");
            @SuppressWarnings("unchecked")
            var metadata = (Map<String, Object>) item.get("_meta");
            boolean readOnly = EmployeeMemoryTools.SEARCH.equals(item.get("name"));
            assertEquals(readOnly, hints.get("readOnlyHint"));
            assertEquals(readOnly ? "READ" : "WRITE", metadata.get("reachai/riskLevel"));
            assertEquals(false, metadata.get("reachai/requiresApproval"));
        }

        var saved = withMemory.callTool(session, EmployeeMemoryTools.SAVE,
                Map.of("content", "查库存默认看 1 号仓", "projectCode", "yudao-erp"));
        assertTrue(saved.result().success());
        assertEquals("PENDING",saved.result().output().get("status"));
        assertTrue(saved.result().output().get("message").toString().contains("有效至"));
        var change = ArgumentCaptor.forClass(PersonalMemoryProposalService.Change.class);
        verify(proposals).propose(eq(owner), eq(session.connection().id()), any(), change.capture(),eq(java.util.Set.of("yudao-erp")));
        assertEquals("yudao-erp",change.getValue().project());
        assertEquals("Claude Code",change.getValue().agentId());
        verify(memories, never()).remember(any(),any());
        verify(gateway, never()).executeAsEmployee(any());

        var foreign = withMemory.callTool(session, EmployeeMemoryTools.SAVE,
                Map.of("content", "x", "projectCode", "crm"));
        assertEquals("MCP_MEMORY_PROJECT", foreign.result().errorCode());

        var missing = withMemory.callTool(session, EmployeeMemoryTools.FORGET, Map.of("memoryId", 99));
        assertEquals("MCP_MEMORY_REJECTED", missing.result().errorCode());
        verify(memories, never()).forgetInProjects(any(), any(), any(), any());
    }

    @Test
    void removedSystemIsExcludedFromMemoryOperationsOnNextAuthentication() {
        PersonalMemoryService memories = mock(PersonalMemoryService.class);
        McpEmployeeProtocolService withMemory = new McpEmployeeProtocolService(new EmployeeOperationService(connections, access, publications,
                sync, acl, gateway, audit, new McpWriteApprovalServiceTest.FakeApprovals(), new ObjectMapper(), mock(com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.class)), connections,
                tools(memories, shared));
        connect(LocalDateTime.now().plusDays(1), "yudao-erp", "crm");
        assertEquals(2, withMemory.authenticate(KEY).systems().size());

        when(sync.activeAccount(eq("default"), eq(7L), eq("crm"))).thenReturn(Optional.empty());
        var afterRevocation = withMemory.authenticate(KEY);
        assertEquals(1, afterRevocation.systems().size());
        var rejected = withMemory.callTool(afterRevocation, EmployeeMemoryTools.SEARCH,
                Map.of("projectCode", "crm"));
        assertEquals("MCP_MEMORY_PROJECT", rejected.result().errorCode());
        verify(memories, never()).query(any(), any());
        verify(shared, never()).query(any(), any());
        withMemory.callTool(afterRevocation, EmployeeMemoryTools.FORGET, Map.of("memoryId", 99));
        verify(proposals,never()).propose(any(),any(),any(),any(),any());
    }

    @Test
    void employeeMemoryToolsUseVerifiedSharedQueryAndGuardedDeletion() {
        var memories = mock(PersonalMemoryService.class);
        var peer = PersonalMemoryPrincipal.business("default", "bob", "crm");
        var hit = new PersonalMemoryService.QueryHit(55L, "PREFERENCE", null, "共享偏好", 2, null, null, "rev-55", "internal-key");
        when(shared.query(any(), any())).thenReturn(new PersonalMemorySharedQueryService.SharedResult(
                List.of(new PersonalMemorySharedQueryService.SharedHit(peer, 9L, hit)), 4, false, false));
        var protocol = new McpEmployeeProtocolService(new EmployeeOperationService(connections, access, publications, sync, acl, gateway, audit,
                new McpWriteApprovalServiceTest.FakeApprovals(), new ObjectMapper(), mock(com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.class)), connections,
                tools(memories, shared));
        connect(LocalDateTime.now().plusDays(1), "yudao-erp");
        var session = protocol.authenticate(KEY);
        var found = protocol.callTool(session, EmployeeMemoryTools.SEARCH, Map.of("query", "偏好"));
        assertTrue(found.result().success());
        var rows = (List<?>) found.result().output().get("memories");
        assertEquals("共享个人记忆", ((Map<?, ?>) rows.get(0)).get("where"));
        assertEquals("rev-55", ((Map<?, ?>) rows.get(0)).get("revision"));
        assertFalse(((Map<?, ?>) rows.get(0)).containsKey("semanticKey"));
        assertFalse(protocol.instructions(session).contains("共享偏好"));
        assertFalse(protocol.callTool(session, EmployeeMemoryTools.FORGET, Map.of("memoryId", 55)).result().success());
        verify(proposals,never()).propose(any(),any(),any(),any(),any());
        verify(memories, never()).forgetInProjects(any(), any(), any(), any());
    }

    @Test
    void handshakeContainsUsageGuidanceWithoutReadingAnyPreferences() {
        PersonalMemoryService memories = mock(PersonalMemoryService.class);
        McpEmployeeProtocolService withMemory = new McpEmployeeProtocolService(new EmployeeOperationService(connections, access, publications,
                sync, acl, gateway, audit, new McpWriteApprovalServiceTest.FakeApprovals(), new ObjectMapper(), mock(com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.class)), connections,
                tools(memories, shared));
        connect(LocalDateTime.now().plusDays(1), "yudao-erp");
        String instructions = withMemory.instructions(withMemory.authenticate(KEY));
        assertTrue(instructions.contains(EmployeeMemoryTools.SEARCH));
        assertTrue(instructions.contains("PENDING"));
        verify(memories, never()).query(any(), any());
        verify(shared, never()).query(any(), any());
    }

    private static final String STOCK_KEY = "yudao-erp.erpStockPage";
    private static final String METRIC_PATH = "data.items[].value";
    private static final Map<String, Object> MONTHLY_QUANTITY = Map.of(
            "key", "qty", "term", "月出库量", "category", "METRIC", "unit", "件", "measureKind", "FLOW");

    private void stockMetric(long projectId, Map<String, Object> term, String path) {
        var client = mock(CapabilitySemanticClient.class);
        var field = Map.of("termKey", term.get("key"), "path", path, "timePath", "month",
                "timeGrain", "MONTH", "timeScope", "PERIOD");
        var snapshot = new CapabilitySemanticClient.Snapshot(projectId, "yudao-erp", 1, false,
                List.of(), List.of(term), List.of(), List.of(),
                Map.of(STOCK_KEY, Map.of("ioContractHash", "c".repeat(64), "fieldSemantics", List.of(field))));
        when(client.snapshot(eq("yudao-erp"), any(), any())).thenReturn(snapshot);
        service.setMetricAnalysis(new AssistantSemanticContext(client, null), new ObjectMapper());
        when(acl.decideAll(eq(List.of("erp_user")), eq(1L), eq("yudao-erp"), any()))
                .thenReturn(Map.of(STOCK_KEY, "ALLOW"));
        when(acl.decide(List.of("erp_user"), 1L, "yudao-erp", "TOOL", STOCK_KEY)).thenReturn("ALLOW");
    }

    private EmployeeOperationService.EmployeeSession pagedMetrics() {
        connect(LocalDateTime.now().plusDays(1), "yudao-erp");
        String schema = """
                {"type":"object","properties":{"body":{"type":"object","properties":{
                    "pageNo":{"type":"integer","minimum":1},"pageSize":{"type":"integer"},
                    "region":{"type":"string"}}}}}
                """;
        published(11L,List.of(new McpToolProjection("erpStockPage","d",schema,McpPublicationItemKind.CAPABILITY,
                STOCK_KEY,null,"READ","c".repeat(64),"READ",1)));
        stockMetric(1L, MONTHLY_QUANTITY, METRIC_PATH);
        return service.authenticate(KEY);
    }

    private static Map<String,Object> pageArguments(int page) {
        return Map.of("body",Map.of("region","北区","pageSize",1,"pageNo",page));
    }

    private static Map<String,Object> sumRequest() {
        return Map.of("operation","SUM","current",Map.of("tool","erpStockPage","path",METRIC_PATH,"arguments",pageArguments(1)));
    }

    private static McpRuntimeExecutionGateway.ExecutionOutcome monthPage(int n,int total) {
        return new McpRuntimeExecutionGateway.ExecutionOutcome(true,"OK", Map.of("data",Map.of(
                "pageNo",n,"pageSize",1,"hasNext",n<total,"total",total,"items",
                List.of(Map.of("month","2026-0"+n,"id",31,"value",5,"detail","sensitive-row")))),"page"+n,"t"+n,null);
    }

    @Test
    void missingMetricNameAndMismatchedProjectCannotSupplyAnalysisPaths() {
        connect(LocalDateTime.now().plusDays(1), "yudao-erp");
        var session = service.authenticate(KEY);
        stockMetric(1L, Map.of("key", "qty", "category", "METRIC", "unit", "件", "measureKind", "FLOW"), METRIC_PATH);
        assertMetricUnavailable(session);
        stockMetric(2L, MONTHLY_QUANTITY, METRIC_PATH);
        assertMetricUnavailable(session);
        verify(gateway, never()).executeAsEmployee(any());
    }

    private void assertMetricUnavailable(EmployeeOperationService.EmployeeSession session) {
        var tools = service.visibleTools(session);
        assertTrue(tools.stream().anyMatch(tool -> "erpStockPage".equals(tool.get("name"))));
        assertFalse(tools.stream().anyMatch(tool -> EmployeeMetricAnalysis.NAME.equals(tool.get("name"))));
        assertEquals("MCP_METRIC_SOURCE_UNAVAILABLE", assertThrows(McpDomainException.class,
                () -> service.callTool(session, EmployeeMetricAnalysis.NAME, sumRequest())).code());
    }

    @Test void metricPagesRetainFiltersAndRecheckTheSameEmployeeOnEveryRead() {
        var session = pagedMetrics();
        when(gateway.executeAsEmployee(any())).thenReturn(monthPage(1,3),monthPage(2,3),monthPage(3,3));
        var answer = service.callTool(session,EmployeeMetricAnalysis.NAME,sumRequest()).result();
        assertTrue(answer.success(),answer.toString());
        assertTrue(answer.output().toString().contains("sum=15"));
        assertEquals(BigDecimal.valueOf(15), ((Map<?, ?>) answer.output().get("result")).get("sum"));
        assertFalse(answer.output().toString().contains("sensitive-row"));
        assertEquals(Map.of("metrics-1",List.of("page1","page2","page3")),answer.output().get("sourcePageRuns"));
        var commands = ArgumentCaptor.forClass(EmployeeToolExecutionCommand.class);
        verify(gateway,org.mockito.Mockito.times(3)).executeAsEmployee(commands.capture());
        for (int n=1;n<=3;n++) {
            var command = commands.getAllValues().get(n-1);
            assertEquals(pageArguments(n),command.arguments());
            assertEquals("1",command.externalUserId());
            assertEquals(1L, command.projectId());
            assertEquals("default", command.tenantId());
            assertEquals(STOCK_KEY,command.sourceRef());
            assertEquals("c".repeat(64),command.capabilityContractHash());
        }
        verify(acl,org.mockito.Mockito.times(3)).decide(List.of("erp_user"), 1L, "yudao-erp", "TOOL", STOCK_KEY);
    }

    @Test void metricPagesStopWhenAccessIsRevoked() {
        var session = pagedMetrics();
        when(acl.decide(List.of("erp_user"), 1L, "yudao-erp", "TOOL", STOCK_KEY)).thenReturn("ALLOW","DENY");
        when(gateway.executeAsEmployee(any())).thenReturn(monthPage(1,2));
        assertEquals("MCP_TOOL_ACL_DENIED",assertThrows(McpDomainException.class,
                () -> service.callTool(session,EmployeeMetricAnalysis.NAME,sumRequest())).code());
        verify(gateway).executeAsEmployee(any());
    }

    @Test void metricPagesRejectChangedTotalsReplaysAndOverBudgetSeries() {
        var session = pagedMetrics();
        when(gateway.executeAsEmployee(any())).thenReturn(monthPage(1,2),monthPage(2,3),
                monthPage(1,2),monthPage(1,2),monthPage(1,9));
        for (int attempt=0;attempt<3;attempt++) {
            var result = service.callTool(session,EmployeeMetricAnalysis.NAME,sumRequest()).result();
            assertFalse(result.success());
            assertEquals("METRIC_INCOMPLETE_READ",result.errorCode());
            assertFalse(result.output().toString().contains("sensitive-row"));
        }
        verify(gateway,org.mockito.Mockito.times(5)).executeAsEmployee(any());
    }

    @Test void metricToolReadsAsTheEmployeeAndCannotReplayOrSubstituteAField() {
        connect(LocalDateTime.now().plusDays(1), "yudao-erp");
        stockMetric(1L, Map.of("key", "quantity", "term", "月出库量", "category", "METRIC",
                "unit", "件", "measureKind", "FLOW", "changeMode", "ABSOLUTE"), "items[].value");
        when(gateway.executeAsEmployee(any())).thenReturn(new McpRuntimeExecutionGateway.ExecutionOutcome(
                true,"OK",Map.of("total",2,"items",List.of(Map.of("month","2026-01","value",4),
                        Map.of("month","2026-02","value",7))),"r","t",null));
        var session = service.authenticate(KEY);
        String name = EmployeeMetricAnalysis.NAME;
        var tools = service.visibleTools(session);
        assertTrue(tools.stream().anyMatch(t -> name.equals(t.get("name"))));
        assertTrue(tools.stream().anyMatch(t -> "erpStockPage".equals(t.get("name"))
                && t.get("description").toString().contains("items[].value (quantity)")));
        var args = Map.<String,Object>of("operation","SUM","current",
                Map.of("tool","erpStockPage","arguments",Map.of(),"path","items[].value"));
        var answer = service.callTool(session,name,args);
        assertTrue(answer.result().success(),answer.result().toString());
        assertTrue(answer.result().output().toString().contains("sum=11"));
        assertEquals(BigDecimal.valueOf(11), ((Map<?, ?>) answer.result().output().get("result")).get("sum"));
        assertEquals(Map.of("metrics-1", "r"), answer.result().output().get("sourceRuns"));
        assertFalse(answer.result().output().containsKey("items"));
        assertEquals("yudao-erp",answer.system().access().projectCode());
        for (Object forbidden : List.of(999,Map.of("resultRef","metrics-1","path","items[].value"),
                Map.of("tool","erpStockPage","arguments",Map.of(),"path","items[].secret"),
                Map.of("tool","erpCustomerDelete","arguments",Map.of(),"path","items[].value")))
            assertThrows(McpDomainException.class,() -> service.callTool(session,name,Map.of("operation","SUM","current",forbidden)));
        when(acl.decide(List.of("erp_user"), 1L, "yudao-erp", "TOOL", STOCK_KEY)).thenReturn("DENY");
        assertEquals("MCP_TOOL_ACL_DENIED",assertThrows(McpDomainException.class,
                () -> service.callTool(session,name,args)).code());
        verify(gateway).executeAsEmployee(any());
    }

    private AiToolConnection connect(LocalDateTime expiresAt, String... projectCodes) {
        List<ConnectedSystem> systems = java.util.Arrays.stream(projectCodes)
                .map(code -> new ConnectedSystem(code, "crm".equals(code) ? 12L : 11L)).toList();
        return connections.create(new AiToolConnection(null, "default", 7L, "yudao-erp", "1", "张三",
                AiToolKind.CLAUDE_CODE, KEY.substring(0, 12), AiToolConnectionStatus.ACTIVE, expiresAt, null,
                LocalDateTime.now(), systems), AiToolConnectionService.sha256Hex(KEY));
    }

    private void published(long publicationId, List<McpToolProjection> tools) {
        when(publications.findById(publicationId)).thenReturn(Optional.of(new McpPublication(
                publicationId, "pub" + publicationId, "", McpPublicationStatus.PUBLISHED,
                publicationId * 100, null, null)));
        when(publications.findRevision(eq(publicationId), eq(publicationId * 100))).thenReturn(Optional.of(
                new McpPublicationRevision(publicationId * 100, publicationId, 1, tools, null, LocalDateTime.now())));
    }

    private static McpToolProjection tool(String name, String risk, String sourceRef) {
        return new McpToolProjection(name, "d", "{\"type\":\"object\"}", McpPublicationItemKind.CAPABILITY,
                sourceRef, null, risk, "c".repeat(64), risk, 1);
    }
}
