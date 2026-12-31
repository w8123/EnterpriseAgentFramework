package com.enterprise.ai.control.mcp.application.employee;

import com.enterprise.ai.control.client.capability.CapabilitySemanticClient;
import com.enterprise.ai.control.mcp.application.port.PageSemanticDirectory;
import com.enterprise.ai.control.client.capability.CapabilitySemanticClient.Snapshot;
import com.enterprise.ai.control.mcp.application.port.AgentCapabilityModulePort;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.identity.BusinessUserSyncService;
import com.enterprise.ai.control.identity.BusinessUserSyncService.BusinessSystemAccount;
import com.enterprise.ai.control.mcp.application.employee.AssistantCapabilityService.Caller;
import com.enterprise.ai.control.mcp.application.port.McpCallAuditRepository;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Release;
import com.enterprise.ai.control.mcp.application.port.McpPublicationRepository;
import com.enterprise.ai.control.mcp.application.port.McpRuntimeExecutionGateway;
import com.enterprise.ai.control.mcp.domain.employee.AiToolKind;
import com.enterprise.ai.control.mcp.domain.employee.McpEmployeeAccess;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AssistantCapabilityServiceTest {

    private static final Caller EMPLOYEE = new Caller("default", "yudao-erp", "1", false, null, null);

    private final AiToolConnectionServiceTest.FakeConnections connections = new AiToolConnectionServiceTest.FakeConnections();
    private final AiToolConnectionServiceTest.FakeAccess access = new AiToolConnectionServiceTest.FakeAccess();
    private final McpPublicationRepository publications = mock(McpPublicationRepository.class);
    private final BusinessUserSyncService sync = mock(BusinessUserSyncService.class);
    private final ControlToolAclDecisionService acl = mock(ControlToolAclDecisionService.class);
    private final McpRuntimeExecutionGateway gateway = mock(McpRuntimeExecutionGateway.class);
    private final McpCallAuditRepository audit = mock(McpCallAuditRepository.class);
    private final McpWriteApprovalServiceTest.FakeApprovals approvals = new McpWriteApprovalServiceTest.FakeApprovals();
    private AssistantCapabilityService service;
    private final InternalToolDirectory internal = mock(InternalToolDirectory.class);
    private EmployeeOperationService employees;

    private void grant(int revision, List<McpToolProjection> tools) {
        when(internal.active("yudao-erp")).thenReturn(Optional.of(new Release(1L, "yudao-erp", revision, true, tools, Map.of())));
    }

    @BeforeEach
    void setUp() {
        when(internal.activeOperation(isNull(),eq("yudao-erp"),anyString()))
                .thenAnswer(i -> internal.active("yudao-erp"));
        when(sync.hasActiveOrigin(any(), any(), any(), any())).thenReturn(true);
        when(sync.activeBusinessUserId(eq("default"), eq("yudao-erp"), eq("1"))).thenReturn(Optional.of(7L));
        when(sync.activeAccount(eq("default"), eq(7L), eq("yudao-erp")))
                .thenReturn(Optional.of(new BusinessSystemAccount("yudao-erp", "1", "张三", List.of("erp_user"))));
        when(acl.decide(any(), any(), any(), any(), any())).thenReturn(ControlToolAclDecisionService.DECISION_ALLOW);
        when(acl.decideAll(any(), any(), any(), any())).thenReturn(Map.of(
                "yudao-erp.erpStockPage", "ALLOW", "yudao-erp.erpSaleOrderPage", "ALLOW",
                "yudao-erp.erpCustomerCreate", "ALLOW"));
        grant(1100, List.of(
                        tool("erpStockPage", "分页查询产品库存", "READ"),
                        tool("erpSaleOrderPage", "分页查询销售订单", "READ"),
                        tool("erpCustomerCreate", "新建客户", "WRITE"),
                        tool("erpCustomerDelete", "删除客户", "IRREVERSIBLE")));
        employees = new EmployeeOperationService(connections, access, publications,
                sync, acl, gateway, audit, approvals, new ObjectMapper(), internal);
        service = new AssistantCapabilityService(employees, new ObjectMapper(), new BusinessHybridSearch(null, "", ""),
                (id, code, catalog, rules) -> com.enterprise.ai.control.mcp.application.port.AgentCapabilityModulePort.Index.empty(),
                new AssistantSemanticContext(null, null));
    }

    @Test void ownerConditionCannotUseEvenAnExplicitlyPinnedWrite() {
        var project = "yudao-erp";
        var directory = employees.assistantDirectory(project).orElseThrow();
        var account = sync.activeAccount("default",7L,project).orElseThrow();
        var target = new com.enterprise.ai.control.identity.PersonalBusinessIdentity.Target("default",7L,account);
        var context = new AssistantCapabilityService.PersonalContext(new InternalToolDirectory.Application("AGENT","bot"),"7",9,1,target);
        when(gateway.executeAsEmployee(any())).thenReturn(new McpRuntimeExecutionGateway.ExecutionOutcome(
                true,"OK",Map.of("quantity",36),"run","trace",null));
        for (var tool : directory.tools()) {
            String key = tool.sourceKind().name() + ":" + tool.sourceRef();
            var pin = service.version(directory.access(),directory.revisionId(),tool);
            var scope = new com.enterprise.ai.common.agent.AgentCapabilityScope(project,"CUSTOM","READ",
                    Map.of(),Set.of(key),Set.of()).withPins(Map.of(key,List.of(pin))).execution();
            var caller = new Caller("default",project,"1",true,scope,"1100",context);
            assertEquals("READ".equals(tool.riskLevel()),service.callOwnerCondition(caller,tool.name(),Map.of()).success());
        }
        verify(gateway,times(2)).executeAsEmployee(any());
        assertTrue(approvals.rows.isEmpty());
    }

    @Test
    void onlyAnAuthenticatedRuntimeWithAPublishedScopeCanRequestAnInternalWrite() {
        var verifier = mock(com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier.class);
        var endpoint = new com.enterprise.ai.control.mcp.api.internal.AssistantCapabilityInternalController(
                service, verifier, new ObjectMapper());
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        var body = """
                {"tenantId":"default","projectCode":"yudao-erp","externalUserId":"1",
                 "readOnly":false,"toolName":"erpCustomerCreate","arguments":{}}
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var error = org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class, () -> endpoint.call(request, body));
        assertEquals(403, error.getStatusCode().value());
        verify(verifier).requireRuntime(request, body);
        assertTrue(approvals.rows.isEmpty());
        assertTrue(connections.rows.isEmpty());
        org.mockito.Mockito.verifyNoInteractions(gateway, internal);
    }

    @Test
    void employeeMcpCannotSupplyOrRelaxAnInternalGrant() {
        access.save(new McpEmployeeAccess(null, 11L, 1L, "yudao-erp", "芋道 ERP", true, false));
        assertTrue(service.call(EMPLOYEE, "erpCustomerCreate", Map.of()).approvalPending());
        var pending = approvals.rows.get(0);
        when(internal.active("yudao-erp")).thenReturn(Optional.empty());
        assertFalse(service.search(EMPLOYEE, "库存", null, null, null, false).available());
        assertTrue(employees.previewAssistant("yudao-erp", "1").isEmpty());
        assertEquals("MCP_APPROVAL_SYSTEM_UNAVAILABLE", employees.executeApproved(pending).errorCode());
        org.mockito.Mockito.verifyNoInteractions(publications, gateway);
    }

    @Test
    void anotherSystemAccountCannotBeBorrowedForAnAssistant() {
        when(sync.activeAccount("default", 7L, "yudao-erp"))
                .thenReturn(Optional.of(new BusinessSystemAccount("yudao-erp", "2", "other", List.of("erp_user"))));
        assertTrue(employees.previewAssistant("yudao-erp", "1").isEmpty());
        assertFalse(service.call(EMPLOYEE, "erpSaleOrderPage", Map.of()).success());
        assertTrue(connections.rows.isEmpty());
        org.mockito.Mockito.verifyNoInteractions(publications, gateway);
    }

    @Test
    void internalApprovalExecutesWithCurrentEmployeeAndNoMcpPublication() {
        var arguments = new java.util.HashMap<String, Object>();
        arguments.put("name", "华东客户");
        assertTrue(service.call(EMPLOYEE, "erpCustomerCreate", arguments).approvalPending());
        arguments.put("name", "提交后修改");
        var pending = approvals.rows.get(0);
        assertEquals("{\"name\":\"华东客户\"}", pending.argumentsJson());
        assertEquals(AiToolConnectionService.sha256Hex(pending.argumentsJson()), pending.argumentsHash());
        when(gateway.executeAsEmployee(any())).thenReturn(new McpRuntimeExecutionGateway.ExecutionOutcome(
                true, "OK", Map.of("id", 2), "run-1", "trace-1", null));
        assertTrue(employees.executeApproved(pending).success());
        verify(gateway).executeAsEmployee(org.mockito.ArgumentMatchers.argThat(command ->
                "ASSISTANT".equals(command.aiToolKind()) && command.publicationId() == 0
                        && Map.of("name", "华东客户").equals(command.arguments())
                        && "1".equals(command.externalUserId()) && command.revisionNo() == 1100));
        verify(audit, times(2)).append(org.mockito.ArgumentMatchers.argThat(entry -> entry.publicationId() == null));
        org.mockito.Mockito.verifyNoInteractions(publications);
    }

    @Test
    void employeePreviewChecksTheInternalGrantAndAclWithoutCreatingAConnection() {
        var directory = employees.assistantDirectory("yudao-erp").orElseThrow();
        assertEquals(1100L, directory.revisionId());
        assertEquals(3, directory.tools().size());
        when(acl.decideAll(any(), any(), any(), any())).thenReturn(Map.of("yudao-erp.erpSaleOrderPage", "ALLOW"));
        var preview = employees.previewAssistant("yudao-erp", "1").orElseThrow();
        var results = service.previewBytes(preview);
        assertEquals(java.util.Set.of("erpSaleOrderPage"), results.keySet());
        assertTrue(results.get("erpSaleOrderPage") > 0);
        assertTrue(employees.previewAssistant("yudao-erp", "999").isEmpty());
        assertTrue(connections.findByOwner("default", 7L).isEmpty());
        assertTrue(approvals.rows.isEmpty());
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test
    void searchFindsCapabilitiesByChineseBusinessWordsAndNeverListsIrreversibleOnes() {
        var orders = service.search(EMPLOYEE, "销售订单 有几张", null, null, null, false);
        assertTrue(orders.available());
        assertEquals("erpSaleOrderPage", orders.tools().get(0).get("name"));
        assertEquals(false, orders.tools().get(0).get("requiresApproval"));

        var customers = service.search(EMPLOYEE, "客户", null, null, null, false);
        assertEquals(List.of("erpCustomerCreate"), customers.tools().stream().map(tool -> tool.get("name")).toList());
        assertEquals(true, customers.tools().get(0).get("requiresApproval"));
        String description = String.valueOf(customers.tools().get(0).get("description"));
        assertTrue(description.contains("提交审批"));
        assertFalse(description.contains(McpEmployeeProtocolService.APPROVAL_STATUS_TOOL));
    }

    @Test
    void theAssistantsConnectionIsCreatedOnceAndIsNotOneTheEmployeeCanUseAsAKey() {
        service.search(EMPLOYEE, "库存", null, null, null, false);
        service.search(EMPLOYEE, "库存", null, null, null, false);

        assertEquals(1, connections.rows.size());
        var connection = connections.rows.values().iterator().next();
        assertEquals(AiToolKind.ASSISTANT, connection.toolKind());
        assertEquals(null, connection.expiresAt());
    }

    @Test
    void anAccountTheBusinessSystemNeverSyncedGetsNothing() {
        var stranger = new Caller("default", "yudao-erp", "999", false, null, null);

        assertFalse(service.search(stranger, "库存", null, null, null, false).available());
        var refused = service.call(stranger, "erpStockPage", Map.of());
        assertFalse(refused.success());
        assertEquals("ASSISTANT_CAPABILITIES_UNAVAILABLE", refused.errorCode());
        assertTrue(connections.rows.isEmpty());
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test
    void readRunsAsTheEmployeeAndIsAudited() {
        when(gateway.executeAsEmployee(any())).thenReturn(new McpRuntimeExecutionGateway.ExecutionOutcome(
                true, "OK", Map.of("total", 2), "run-1", "trace-1", null));

        var result = service.call(EMPLOYEE, "erpSaleOrderPage", Map.of("pageNo", 1));

        assertTrue(result.success());
        assertFalse(result.approvalPending());
        assertEquals(2, result.output().get("total"));
        assertEquals("run-1", result.runId());
        verify(audit, times(1)).append(any());
    }

    @Test
    void automaticEvaluationSeesAndRunsOnlyReadCapabilities() {
        var evaluation = new Caller("default", "yudao-erp", "1", true, null, null);

        assertEquals(List.of(), service.search(evaluation, "客户", null, null, null, false).tools());
        var catalog = service.readCatalog(evaluation, null);
        assertEquals(List.of("erpStockPage", "erpSaleOrderPage"),
                catalog.tools().stream().map(tool -> tool.get("name")).toList());
        var refused = service.call(evaluation, "erpCustomerCreate", Map.of("name", "评测客户"));

        assertFalse(refused.success());
        assertEquals("CAPABILITY_READ_ONLY", refused.errorCode());
        assertTrue(approvals.rows.isEmpty());
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test
    void writeWaitsForApprovalInsteadOfRunning() {
        var result = service.call(EMPLOYEE, "erpCustomerCreate", Map.of("name", "深圳走查科技有限公司"));

        assertTrue(result.success());
        assertTrue(result.approvalPending());
        assertFalse(result.output().toString().contains(McpEmployeeProtocolService.APPROVAL_STATUS_TOOL));
        assertEquals(1, approvals.rows.size());
        assertEquals("erpCustomerCreate", approvals.rows.get(0).toolName());
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test
    void aCallTheEmployeeHasNoPermissionForIsRefusedAndAudited() {
        when(acl.decide(any(), any(), any(), any(), eq("yudao-erp.erpStockPage"))).thenReturn("DENY");

        var result = service.call(EMPLOYEE, "erpStockPage", Map.of());

        assertFalse(result.success());
        assertEquals("MCP_TOOL_ACL_DENIED", result.errorCode());
        verify(gateway, never()).executeAsEmployee(any());
        verify(audit, times(1)).append(any());
    }

    @Test
    void irreversibleAndUnknownCapabilitiesCannotBeCalled() {
        assertEquals("MCP_TOOL_NOT_VISIBLE", service.call(EMPLOYEE, "erpCustomerDelete", Map.of()).errorCode());
        assertEquals("MCP_TOOL_NOT_VISIBLE", service.call(EMPLOYEE, "nope", Map.of()).errorCode());
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test
    void termsSplitLatinWordsAndChineseRuns() {
        assertEquals(java.util.Set.of("sale", "order", "销售订单", "销售", "售订", "订单"),
                AssistantCapabilityService.terms("sale order 销售订单"));
    }

    @Test
    void discoveryAndEvaluationExcludeDeniedToolsBeforeRanking() {
        when(acl.decideAll(any(), any(), any(), any())).thenReturn(Map.of("yudao-erp.erpStockPage", "DENY_EXPLICIT"));
        assertEquals(0, service.search(EMPLOYEE, "库存", null, 8, null, false).total());
        assertEquals(0, service.readCatalog(EMPLOYEE, 8).total());
        assertEquals("MCP_TOOL_NOT_VISIBLE", service.call(EMPLOYEE, "reachai_page_action_dispatch", Map.of()).errorCode());
    }

    @Test void fixedScopeLimitsCatalogSearchAndExecutionEvenForAuthorizedEmployees() {
        var scope = new com.enterprise.ai.common.agent.AgentCapabilityScope("yudao-erp", "CUSTOM", "ALL",
                Map.of(), java.util.Set.of("CAPABILITY:yudao-erp.erpStockPage"), java.util.Set.of());
        var caller = new Caller("default", "yudao-erp", "1", false, scope, "1100");
        var available = service.search(caller, null, null, 12, null, true);
        assertEquals(1, available.total());
        assertEquals("erpStockPage", available.tools().get(0).get("name"));
        assertEquals(1, service.search(caller, "库存", null, 8, null, false).total());
        assertEquals(1, service.readCatalog(caller, 5).total());
        assertEquals("MCP_TOOL_NOT_VISIBLE", service.call(caller, "erpCustomerCreate", Map.of()).errorCode());
        var stale = new Caller("default", "yudao-erp", "1", false, scope, "999");
        assertEquals("MCP_TOOL_NOT_VISIBLE", service.call(stale, "erpStockPage", Map.of()).errorCode());
        assertEquals(0, approvals.rows.size());
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test void publishedPinsNeverExpandWithDirectoryChangesAndStillRequireCurrentAclRevisionAndRisk() {
        var directory = employees.assistantDirectory("yudao-erp").orElseThrow();
        var stock = directory.tools().get(0);
        String version = service.version(directory.access(), 1100L, stock);
        var scope = new com.enterprise.ai.common.agent.AgentCapabilityScope("yudao-erp", "ALL", "ALL",
                Map.of(), java.util.Set.of(), java.util.Set.of()).withPins(Map.of(
                        "CAPABILITY:yudao-erp.erpStockPage", List.of(version))).execution();
        var caller = new Caller("default", "yudao-erp", "1", false, scope, "1100");
        assertEquals(1, service.search(caller, null, null, 12, null, true).total());
        assertEquals(1, service.readCatalog(caller, 10).total());
        assertEquals("MCP_TOOL_NOT_VISIBLE", service.call(caller, "erpSaleOrderPage", Map.of()).errorCode());
        assertEquals("MCP_TOOL_NOT_VISIBLE", service.call(caller, "erpCustomerCreate", Map.of()).errorCode());
        when(acl.decide(any(), any(), any(), any(), eq(stock.sourceRef()))).thenReturn("DENY");
        assertEquals("MCP_TOOL_ACL_DENIED", service.call(caller, stock.name(), Map.of()).errorCode());
        grant(1100, List.of(tool(stock.name(), stock.description(), "WRITE")));
        assertTrue(service.search(caller, "库存", null, 8, null, false).tools().isEmpty());
        assertEquals("MCP_TOOL_NOT_VISIBLE", service.call(caller, stock.name(), Map.of()).errorCode());
        grant(1101, List.of(stock));
        assertEquals(0, service.search(caller, null, null, 12, null, true).total());
        assertTrue(approvals.rows.isEmpty());
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test void pendingApprovalAndPublishedWriteAreInvalidatedByProviderRevisionChange() {
        var directory = employees.assistantDirectory("yudao-erp").orElseThrow();
        var write = directory.tools().get(2);
        var scope = new com.enterprise.ai.common.agent.AgentCapabilityScope("yudao-erp", "CUSTOM", "ALL",
                Map.of(), java.util.Set.of("CAPABILITY:" + write.sourceRef()), java.util.Set.of()).withPins(Map.of(
                "CAPABILITY:" + write.sourceRef(), List.of(service.version(directory.access(), 1100L, write)))).execution();
        var caller = new Caller("default", "yudao-erp", "1", false, scope, "1100");
        assertTrue(service.call(caller, write.name(), Map.of()).approvalPending());
        var pending = approvals.rows.get(0);
        assertEquals(0, pending.publicationId());
        grant(1101, directory.tools());
        assertEquals("MCP_APPROVAL_TOOL_CHANGED", employees.executeApproved(pending).errorCode());
        assertEquals("MCP_TOOL_NOT_VISIBLE", service.call(caller, write.name(), Map.of()).errorCode());
        assertEquals(1, approvals.rows.size());
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test void countIsCalculatedAfterBothEmployeePermissionsAndScope() {
        var scope = new com.enterprise.ai.common.agent.AgentCapabilityScope("yudao-erp", "ALL", "READ",
                Map.of(), java.util.Set.of(), java.util.Set.of());
        var caller = new Caller("default", "yudao-erp", "1", false, scope, null);
        assertEquals(2, service.search(caller, null, null, 1, null, true).total());
        assertTrue(service.search(caller, null, null, 1, null, true).tools().isEmpty());
        when(acl.decideAll(any(), any(), any(), any())).thenReturn(Map.of(
                "yudao-erp.erpStockPage", "ALLOW", "yudao-erp.erpCustomerCreate", "ALLOW"));
        assertEquals(1, service.search(caller, null, null, 1, null, true).tools().size());
        assertFalse(service.call(caller, "erpCustomerCreate", Map.of()).success());
    }

    private final CapabilitySemanticClient semanticClient = mock(CapabilitySemanticClient.class);
    private final PageSemanticDirectory pageDirectory = mock(PageSemanticDirectory.class);

    @Test void exactDisplayWinsWithinTheLiveGrantAndCannotFollowAReusedPageOrStaleUse() {
        String hash = "c".repeat(64);
        var fields = new java.util.ArrayList<Map<String,Object>>();
        var displays = new java.util.ArrayList<Map<String,Object>>();
        var glossary = new java.util.ArrayList<Map<String,Object>>();
        for (int i=0; i<5; i++) {
            fields.add(Map.of("termKey","m"+i,"path","data.f"+i,"timeGrain","MONTH","timeScope","PERIOD"));
            glossary.add(Map.of("key","m"+i,"term","指标"+i,"aliases",List.of("已核实指标"+i),"category","METRIC","unit","件"));
            displays.add(Map.of("key","tile"+i,"pageKey","live","title","显示项"+i,"termKey","m"+i,
                    "path","data.f"+i,"purpose","VALUE","transform","IDENTITY","contractHash",hash,
                    "evidence","hidden-raw-code"));
        }
        displays.add(Map.of("key","staleUse","termKey","m0","path","data.f0","usageKey","stale",
                "transform","IDENTITY","contractHash",hash));
        displays.add(Map.of("key","removedTile","termKey","m0","path","data.f0","pageKey","deleted",
                "routePath","/reused","transform","IDENTITY","contractHash",hash));
        displays.add(Map.of("key","staleHash","termKey","m0","path","data.f0",
                "transform","IDENTITY","contractHash","a".repeat(64)));
        displays.add(Map.of("key","crossed","termKey","m1","path","data.f0","transform","IDENTITY","contractHash",hash));
        var stock = Map.<String,Object>of("ioContractHash",hash,"fieldSemantics",fields,"displayItems",displays);
        var snapshot = new Snapshot(1,"yudao-erp",13,false,List.of(),glossary,List.of(),List.of(),Map.of(
                "yudao-erp.erpStockPage",stock,
                "yudao-erp.erpCustomerDelete",Map.of("displayItems",List.of(Map.of("key","secretDisplay","pageKey","secret")))));
        when(semanticClient.snapshot(eq("yudao-erp"),any(),any())).thenReturn(snapshot);
        when(pageDirectory.matching(eq(1L),eq("yudao-erp"),eq(Set.of("live","deleted")),eq(Set.of())))
                .thenReturn(List.of(new PageSemanticDirectory.Page("live","当前页面","/reused")));
        service = new AssistantCapabilityService(employees,new ObjectMapper(),new BusinessHybridSearch(null,"",""),
                (id,code,catalog,rules) -> AgentCapabilityModulePort.Index.empty(),
                new AssistantSemanticContext(semanticClient,pageDirectory));
        for (int i=0; i<5; i++) {
            var result = service.search(EMPLOYEE,"显示项"+i, null,1, null, false);
            assertEquals("erpStockPage",result.tools().get(0).get("name"));
            var first = (Map<?,?>)((List<?>)result.discovery().get("candidates")).get(0);
            assertEquals("tile"+i,first.get("displayKey"));
            assertEquals("data.f"+i,first.get("path"));
            assertEquals("DISPLAY_MATCH",first.get("reason"));
            assertEquals(13,result.discovery().get("semanticRevision"));
            assertTrue(result.toString().contains("当前页面"));
            for (String token : List.of("secretDisplay","staleUse","removedTile","staleHash","hidden-raw-code","crossed",hash))
                assertFalse(result.toString().contains(token),token);
        }
        var full = service.search(EMPLOYEE,null, null,8,null,true);
        assertTrue(full.tools().toString().contains("tile4"));
        var mismatched = service.search(EMPLOYEE,"显示项4的趋势", null,8, null, false);
        assertTrue(mismatched.tools().isEmpty());
        assertEquals("SCOPE_MISMATCH",mismatched.discovery().get("outcomeCode"));
        var context = new AssistantSemanticContext(semanticClient,pageDirectory);
        service = new AssistantCapabilityService(employees,new ObjectMapper(),new BusinessHybridSearch(null,"",""),
                (id,code,catalog,rules) -> AgentCapabilityModulePort.Index.empty(),context);
        context.configureSelection(true,"other-project");
        var previous = service.search(EMPLOYEE,null, null,8,null,true).tools().toString();
        assertFalse(previous.contains("tile4"));
        assertTrue(previous.contains("data.f4"));
        context.configureSelection(false,"yudao-erp");
        assertFalse(service.search(EMPLOYEE,null, null,8,null,true).tools().toString().contains("displayItems"));
        context.configureSelection(true,"another-project, yudao-erp");
        assertTrue(service.search(EMPLOYEE,null, null,8,null,true).tools().toString().contains("tile4"));
        when(acl.decideAll(any(),any(),any(),any())).thenReturn(Map.of("yudao-erp.erpSaleOrderPage","ALLOW"));
        var revoked = service.search(EMPLOYEE,"已核实指标4", null,1, null, false);
        assertFalse(revoked.toString().contains("tile4"));
        assertFalse(revoked.toString().contains("erpStockPage"));
    }

    @Test void noKeywordHitDoesNotAssertAnAccessDecision() {
        var result = service.search(EMPLOYEE,"xyzqqxyzqq", null,3, null, false);
        assertTrue(result.tools().isEmpty());
        assertTrue(result.message().contains("暂未找到"));
        assertFalse(result.message().contains("没有开放"));
    }

    private void semanticFixture() {
        var stock = Map.<String, Object>of("domainKey", "store", "domainName", "仓储", "summary", "仓库盘点",
                "coveredMetrics", List.of("库龄", "滞销品"), "argHints", List.of(Map.of("name", "depot",
                        "codeMap", Map.of("S", "南区"))),
                "fieldSemantics", List.of(Map.of("path", "difference", "label", "周转率变化", "unit", "百分点")),
                "caveats", List.of("仅统计结算日"), "pageLocations", List.of(Map.of("breadcrumb", "货品管理", "cardTitle", "积压分析")),
                "evidence", List.of("private/path"));
        var snapshot = new Snapshot(1, "yudao-erp", 7, false,
                List.of(Map.of("key", "store", "status", "CONNECTED"), Map.of("key", "plans", "status", "UNCONNECTED")),
                List.of(Map.of("key", "age", "term", "库龄"), Map.of("key", "price", "term", "零售价")),
                List.of(),
                List.of(Map.of("id", "d", "module", "store", "resolutionNote", "按结算日")),
                Map.of("yudao-erp.erpStockPage", stock, "yudao-erp.erpCustomerDelete", Map.of("summary", "隐藏操作")));
        when(semanticClient.snapshot("yudao-erp", null, null)).thenReturn(snapshot);
        when(semanticClient.snapshot("yudao-erp", 1L, 7)).thenReturn(new Snapshot(1, null, 7, true, null, null, null, null, null));
        service = new AssistantCapabilityService(employees, new ObjectMapper(), new BusinessHybridSearch(null, "", ""),
                (id, code, catalog, rules) -> AgentCapabilityModulePort.Index.empty(), new AssistantSemanticContext(semanticClient, pageDirectory));
    }

    @Test void perspectiveResolvesOnlyCurrentAuthorisedMetricFieldsAndReturnsLiveRulesOnRead() {
        var terms = List.<Map<String,Object>>of(
                Map.of("key","volume","category","METRIC","term","发货量","unit","件","measureKind","FLOW"),
                Map.of("key","returns","category","METRIC","term","退货量","unit","件"),
                Map.of("key","confidential","category","METRIC","term","保密指标"));
        var objects = List.<Map<String,Object>>of(Map.of("key","warehouse","name","仓库","perspectives",
                List.of(Map.of("key","main","name","总览","aliases",List.of("运营概况"),
                        "metricKeys",List.of("volume","returns","confidential")))));
        var cards = new java.util.LinkedHashMap<String,Map<String,Object>>();
        var tools = new java.util.ArrayList<>(List.of(tool("erpStockPage","查询","READ"),
                tool("afterSales","查询","READ"),tool("hidden","查询","READ"),tool("stale","查询","READ")));
        for (String name : List.of("erpStockPage","afterSales","hidden","stale")) {
            String key = name.equals("erpStockPage") ? "volume" : name.equals("afterSales") ? "returns" : "confidential";
            cards.put("yudao-erp."+name, Map.of("ioContractHash",(name.equals("stale")?"b":"c").repeat(64),
                    "fieldSemantics",List.of(Map.of("path","value","object","warehouse","termKey",key))));
        }
        grant(1110, tools);
        when(acl.decideAll(any(),any(),any(),any())).thenReturn(Map.of("yudao-erp.erpStockPage","ALLOW",
                "yudao-erp.afterSales","ALLOW","yudao-erp.hidden","DENY_EXPLICIT","yudao-erp.stale","ALLOW"));
        var snapshot = new Snapshot(1,"yudao-erp",20,false,List.of(),terms,objects,List.of(),cards);
        when(semanticClient.snapshot(eq("yudao-erp"),any(),any())).thenReturn(snapshot);
        service = new AssistantCapabilityService(employees,new ObjectMapper(),new BusinessHybridSearch(null,"",""),
                (id,code,catalog,rules) -> AgentCapabilityModulePort.Index.empty(),
                new AssistantSemanticContext(semanticClient,pageDirectory));
        var result = service.search(EMPLOYEE,"仓库运营概况", null,2, null, false);
        assertEquals(Set.of("erpStockPage","afterSales"),result.tools().stream().map(t -> t.get("name"))
                .collect(java.util.stream.Collectors.toSet()));
        assertEquals(2, result.discovery().get("perspectiveMetrics"));
        assertFalse(result.projectSemantics().toString().contains("confidential"));
        assertTrue(result.projectSemantics().toString().contains("perspectives"));
        assertFalse(AssistantSemanticContext.card(snapshot,"HTTP_API","yudao-erp.stale","c".repeat(64))
                .containsKey("fieldSemantics"));
        var single = service.search(EMPLOYEE,"发货量", null,1, null, false);
        assertEquals("erpStockPage", single.tools().get(0).get("name"));
        assertFalse(single.discovery().containsKey("perspectiveMetrics"));
        when(gateway.executeAsEmployee(any())).thenReturn(new McpRuntimeExecutionGateway.ExecutionOutcome(
                true,"OK",Map.of("value",3),"run","trace",null));
        var call = service.call(EMPLOYEE,"erpStockPage",Map.of());
        assertTrue(call.success());
        assertTrue(call.semanticContext().get("metricTerms").toString().contains("FLOW"));
        assertFalse(call.semanticContext().toString().contains("returns"));
    }

    @Test void inventorySearchAttachesOnlyVisibleTrustedReadsAndDropsStaleIoWithoutHidingTheTool() {
        var hash = "c".repeat(64);
        var product = Map.of("path","data[].id","object","product","identifier","id");
        var warehouse = Map.of("path","items[].id","object","warehouse","identifier","id");
        var stock = Map.<String,Object>of("summary","库存余额","ioContractHash",hash,
                "accepts",List.of(Map.of("parameter","productId","object","product","identifier","id")),
                "usages",List.of(Map.of("key","split","title","分仓统计","contractHash",hash,
                        "accepts",List.of(Map.of("parameter","warehouseId","object","warehouse","identifier","id")))));
        var objects = List.<Map<String,Object>>of(
                Map.of("key","product","name","商品","aliases",List.of("物料"),"identifiers",List.of(Map.of("name","货号"))),
                Map.of("key","warehouse","name","库房"),Map.of("key","vendor","name","供货商"));
        var cards = Map.<String,Map<String,Object>>of(
                "yudao-erp.erpStockPage",stock,
                "yudao-erp.products", Map.of("ioContractHash",hash,"provides",List.of(product)),
                "yudao-erp.depots", Map.of("usages",List.of(Map.of("key","open","title","可用库房",
                        "contractHash",hash,"provides",List.of(warehouse)))),
                "yudao-erp.denied", Map.of("summary","私密内容","ioContractHash",hash,"provides",List.of(product)),
                "yudao-erp.create", Map.of("ioContractHash",hash,"provides",List.of(warehouse)),
                "yudao-erp.stale", Map.of("ioContractHash","b".repeat(64),"provides",List.of(product)));
        var snapshot = new Snapshot(1,"yudao-erp",17,false,List.of(),List.of(),objects,List.of(),cards);
        when(semanticClient.snapshot(eq("yudao-erp"),any(),any())).thenReturn(snapshot);
        when(acl.decideAll(any(),any(),any(),any())).thenReturn(Map.of("yudao-erp.erpStockPage","ALLOW",
                "yudao-erp.products","ALLOW","yudao-erp.depots","ALLOW","yudao-erp.create","ALLOW",
                "yudao-erp.stale","ALLOW","yudao-erp.denied","DENY_EXPLICIT"));
        var tools = new java.util.ArrayList<>(List.of(tool("erpStockPage","库存余额","READ"),
                tool("products","商品查询","READ"),tool("depots","仓库列表","READ"),tool("create","创建","WRITE"),
                tool("denied","隐藏仓库","READ"),tool("stale","旧接口","READ")));
        grant(1100,tools);
        service = new AssistantCapabilityService(employees,new ObjectMapper(),new BusinessHybridSearch(null,"",""),
                (id,code,catalog,rules) -> AgentCapabilityModulePort.Index.empty(),
                new AssistantSemanticContext(semanticClient,pageDirectory));
        var result = service.search(EMPLOYEE,"库存余额", null,1, null, false);
        assertEquals(List.of("erpStockPage","products","depots"), result.tools().stream().map(t -> t.get("name")).toList());
        assertEquals(List.of(Map.of("object","product","identifier","id")),result.tools().get(1).get("prerequisiteFor"));
        assertEquals(List.of(Map.of("object","warehouse","identifier","id")),result.tools().get(2).get("prerequisiteFor"));
        assertEquals(objects.subList(0,2),result.projectSemantics().get("objects"));
        assertFalse(result.toString().contains("私密内容"));
        assertFalse(result.toString().contains("denied"));
        assertTrue(AssistantSemanticContext.indexText(stock,AssistantSemanticContext.termLabels(snapshot)).contains("货号"));
        assertFalse(service.search(EMPLOYEE,null, null,10,null,true).tools().toString().contains("prerequisiteFor"));
        tools.set(0,new McpToolProjection("erpStockPage","库存余额","{\"type\":\"object\"}",
                McpPublicationItemKind.CAPABILITY,"yudao-erp.erpStockPage",null,"READ","d".repeat(64),"READ",1));
        grant(1101,tools);
        var after = service.search(EMPLOYEE,"库存余额", null,1, null, false);
        assertEquals(1,after.tools().size());
        assertEquals(Map.of("summary","库存余额"),after.tools().get(0).get("semanticCard"));
        when(gateway.executeAsEmployee(any())).thenReturn(new McpRuntimeExecutionGateway.ExecutionOutcome(
                true,"OK",Map.of("total",1),"run","trace",null));
        assertTrue(service.call(EMPLOYEE,"erpStockPage",Map.of()).success());
    }

    @Test void prerequisiteRankingUsesTopicsAndCapsEachKeyAndTheWholeSearch() {
        var hash = "c".repeat(64);
        var tools = new java.util.ArrayList<McpToolProjection>();
        var permissions = new java.util.LinkedHashMap<String,String>();
        var cards = new java.util.LinkedHashMap<String,Map<String,Object>>();
        var inputs = new java.util.ArrayList<Map<String,String>>();
        tools.add(tool("balance","库存余额查询","READ"));
        permissions.put("yudao-erp.balance","ALLOW");
        for (var key : List.of("product","warehouse","supplier")) {
            inputs.add(Map.of("parameter",key+"Id","object",key,"identifier","id"));
            for (int n = 0; n < 3; n++) {
                String name = key + n;
                tools.add(tool(name,n == 2 ? "库存范围" : "资料","READ"));
                permissions.put("yudao-erp."+name,"ALLOW");
                cards.put("yudao-erp."+name,Map.of("ioContractHash",hash,"provides",
                        List.of(Map.of("object",key,"identifier","id","path","id"))));
            }
        }
        cards.put("yudao-erp.balance",Map.of("summary","库存余额查询","ioContractHash",hash,"accepts",inputs));
        when(semanticClient.snapshot(eq("yudao-erp"),any(),any())).thenReturn(
                new Snapshot(1,"yudao-erp",9,false,List.of(),List.of(),null,List.of(),cards));
        when(acl.decideAll(any(),any(),any(),any())).thenReturn(permissions);
        grant(1100,tools);
        service = new AssistantCapabilityService(employees,new ObjectMapper(),new BusinessHybridSearch(null,"",""),
                (id,code,catalog,rules) -> AgentCapabilityModulePort.Index.empty(),
                new AssistantSemanticContext(semanticClient,pageDirectory));
        var result = service.search(EMPLOYEE,"库存余额查询", null,1, null, false);
        assertEquals(5,result.tools().size());
        assertEquals(List.of("balance","product2","warehouse2","supplier2"),
                result.tools().stream().limit(4).map(row -> row.get("name")).toList());
        assertEquals(2,result.tools().stream().filter(row -> row.get("name").toString().startsWith("product")).count());
        assertFalse(result.projectSemantics().containsKey("objects"));
    }

    @Test void discoveryUsesOneAuthorisedOperationForSeveralUsesAndSuppressesStaleBindings() {
        var uses = List.of(
                Map.of("key", "short", "title","缺货清单","contractHash","c".repeat(64), "fixedArgs",Map.of("kind",1)),
                Map.of("key", "slow", "title","滞销清单","contractHash","c".repeat(64), "fixedArgs",Map.of("kind",2),
                        "aliases", List.of("积压货品"), "evidence",List.of("private/source")),
                Map.of("key", "expired", "title","旧码查询","contractHash","a".repeat(64)));
        var snapshot = new Snapshot(1, "yudao-erp", 8, false, List.of(), List.of(), List.of(), List.of(), Map.of(
                "yudao-erp.erpStockPage", Map.of("summary","商品库存","usages",uses),
                "yudao-erp.erpCustomerDelete", Map.of("usages",uses)));
        when(semanticClient.snapshot("yudao-erp", null, null)).thenReturn(snapshot);
        when(semanticClient.snapshot("yudao-erp", 1L, 8)).thenReturn(new Snapshot(1,null,8,true,null,null,null,null,null));
        service = new AssistantCapabilityService(employees, new ObjectMapper(), new BusinessHybridSearch(null, "", ""),
                (id, code, catalog, rules) -> new AgentCapabilityModulePort.Index(
                        Map.of("yudao-erp.erpStockPage",Map.of("project-module:slow","周转效率")),Map.of(),true),
                new AssistantSemanticContext(semanticClient, pageDirectory));
        var result = service.search(EMPLOYEE, "积压货品", null, 8, null, false);
        assertEquals(3, result.total());
        assertEquals(2, result.discovery().get("usageCount"));
        assertEquals(1, result.tools().stream().filter(t -> t.get("name").equals("erpStockPage")).count());
        var row = result.tools().get(0);
        var shown = (List<?>) ((Map<?,?>) row.get("semanticCard")).get("usages");
        assertEquals("slow", ((Map<?,?>) shown.get(0)).get("key"));
        assertEquals(Map.of("kind", 2), ((Map<?,?>) shown.get(0)).get("fixedArgs"));
        assertFalse(result.toString().contains("expired"));
        assertFalse(result.toString().contains("private/source"));
        assertFalse(result.toString().contains("contractHash"));
        assertEquals("erpStockPage", service.search(EMPLOYEE, "周转效率", null, 1, null, false).tools().get(0).get("name"));
        var catalog = service.search(EMPLOYEE, null, null, 10, null, true);
        assertTrue(catalog.tools().toString().contains("缺货清单"));
        assertFalse(catalog.tools().toString().contains("旧码查询"));
        assertFalse(catalog.tools().toString().contains("private/source"));
    }

    @Test void parallelTopicsUseCardFieldsAndRetainUnannotatedVisibleTools() {
        semanticFixture();
        var result = service.search(EMPLOYEE, null, List.of("库龄", "销售订单", "库龄"), 12, null, false);
        assertEquals(3, result.total());
        assertEquals(List.of("erpStockPage", "erpSaleOrderPage"),
                result.tools().stream().map(t -> t.get("name")).toList());
        assertTrue(result.tools().get(0).containsKey("semanticCard"));
        assertFalse(result.tools().get(1).containsKey("semanticCard"));
        assertFalse(result.toString().contains("private/path"));
        assertFalse(result.toString().contains("隐藏操作"));
        assertTrue(result.projectSemantics().toString().contains("UNCONNECTED"));
        assertTrue(result.projectSemantics().toString().contains("按结算日"));
        assertEquals(List.of(Map.of("key", "age", "term", "库龄")), result.projectSemantics().get("glossary"));
        for (String q : List.of("南区", "周转率变化", "货品管理", "积压分析", "滞销品", "仓库盘点")) {
            assertEquals("erpStockPage", service.search(EMPLOYEE, q, null, 1, null, false).tools().get(0).get("name"));
        }
        var catalog = service.search(EMPLOYEE, null, null, 10, null, true);
        assertEquals(3, catalog.tools().size());
        assertEquals(1, catalog.tools().stream().filter(t -> t.containsKey("semanticCard")).count());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> service.search(EMPLOYEE, null, List.of("a","b","c","d","e","f"), 5, null, false));
        verify(semanticClient, times(1)).snapshot("yudao-erp", null, null);
    }

    @Test void hiddenPageReferencesAndBreadcrumbsAloneDoNotCausePageQueries() {
        var snapshot = new Snapshot(1, "demo", 2, false, List.of(), List.of(), List.of(), List.of(), Map.of(
                "visible", Map.of("pageLocations", List.of(Map.of("breadcrumb", "库存"))),
                "private", Map.of("pageLocations", List.of(Map.of("pageKey", "sensitive")))));
        var projected = SemanticPageProjection.current(snapshot, pageDirectory, Set.of("visible"), true);
        assertFalse(projected.cards().containsKey("private"));
        assertTrue(projected.cards().toString().contains("库存"));
        org.mockito.Mockito.verifyNoInteractions(pageDirectory);
    }

    @Test void discoveryUsesLinkedAliasesAndResolvesTheCurrentPageEvenWhenSemanticsAreCached() {
        semanticFixture();
        var term = Map.<String, Object>of("key", "age", "term", "库龄", "aliases", List.of("积压周期"));
        var card = Map.<String, Object>of("termKeys", List.of("age"), "pageLocations", List.of(
                Map.of("pageKey", "inventory", "routePath", "/stale", "operationGuide", "点筛选"),
                Map.of("pageKey", "gone", "routePath", "/unrelated"), Map.of("routePath", "/external")));
        var snapshot = new Snapshot(1, "yudao-erp", 7, false,
                List.of(Map.of("pageKeys", List.of("inventory"))), List.of(term), List.of(), List.of(),
                Map.of("yudao-erp.erpStockPage", card));
        when(semanticClient.snapshot("yudao-erp", null, null)).thenReturn(snapshot);
        when(pageDirectory.matching(1, "yudao-erp", Set.of("inventory", "gone"), Set.of("/external")))
                .thenReturn(List.of(new PageSemanticDirectory.Page("inventory", "仓库分布", "/stock")))
                .thenReturn(List.of(new PageSemanticDirectory.Page("inventory", "仓位清单", "/new")));
        var first = service.search(EMPLOYEE, "积压周期", null, 1, null, false);
        assertEquals("erpStockPage", first.tools().get(0).get("name"));
        assertEquals(List.of(term), first.projectSemantics().get("glossary"));
        assertTrue(first.toString().contains("/stock"));
        assertFalse(first.toString().contains("/unrelated"));
        assertFalse(first.toString().contains("/stale"));
        var next = service.search(EMPLOYEE, "仓位清单", null, 1, null, false);
        assertEquals("erpStockPage", next.tools().get(0).get("name"));
        assertTrue(next.tools().toString().contains("/new"));
        assertTrue(next.tools().toString().contains("/external"));
        assertTrue(next.tools().toString().contains("点筛选"));
        assertFalse(next.tools().toString().contains("/stock"));
        assertTrue(card.toString().contains("/stale"));
        verify(semanticClient).snapshot("yudao-erp", 1L, 7);
        verify(pageDirectory, times(2)).matching(1, "yudao-erp", Set.of("inventory", "gone"), Set.of("/external"));
        verify(pageDirectory, never()).active(1, "yudao-erp");
    }

    @Test void oversizedCalendarHintsFallBackToSearchWithoutDiscardingTheParameterContract() {
        semanticFixture();
        var hints = List.of(Map.of("name", "period", "description", "查询年月 yyyy-MM"));
        var oversized = new Snapshot(1, "yudao-erp", 9, false, List.of(), List.of(), List.of(), List.of(),
                Map.of("yudao-erp.erpStockPage", Map.of("coveredMetrics", List.of("库存".repeat(5000)),
                        "argHints", hints)));
        when(semanticClient.snapshot("yudao-erp", null, null)).thenReturn(oversized);
        var catalog = service.search(EMPLOYEE, null, null, 8, null, true);
        assertTrue(catalog.tools().isEmpty());
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test void noSemanticHintsBypassAclAndOversizedCardsDoNotHideCatalogEntries() {
        semanticFixture();
        var oversized = new Snapshot(1, "yudao-erp", 9, false, List.of(), List.of(), List.of(), List.of(),
                Map.of("yudao-erp.erpStockPage", Map.of("coveredMetrics", List.of("库存".repeat(5000)))));
        when(semanticClient.snapshot("yudao-erp", null, null)).thenReturn(oversized);
        var catalog = service.search(EMPLOYEE, null, null, 8, null, true);
        assertEquals(3, catalog.tools().size());
        assertFalse(catalog.tools().get(0).containsKey("semanticCard"));
        when(acl.decideAll(any(), any(), any(), any())).thenReturn(Map.of("yudao-erp.erpSaleOrderPage", "ALLOW"));
        assertEquals(0, service.search(EMPLOYEE, "库存", null, null, null, false).tools().size());
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test void callPreservesNestedBusinessOutputAndKeepsContextSeparateEvenOnMetadataFailure() throws Exception {
        semanticFixture();
        var nested = new java.util.LinkedHashMap<String, Object>();
        nested.put("items", List.of(Map.of("details", "字".repeat(30000))));
        nested.put("empty", null);
        nested.put("_semanticContext", "业务字段");
        nested.put("last", 777);
        when(gateway.executeAsEmployee(any())).thenReturn(new McpRuntimeExecutionGateway.ExecutionOutcome(
                true, "OK", nested, "run", "trace", null));
        var result = service.call(EMPLOYEE, "erpStockPage", Map.of());
        assertEquals(nested, result.output());
        var wire = new ObjectMapper().valueToTree(result);
        assertEquals("业务字段", wire.at("/output/_semanticContext").asText());
        assertEquals("百分点", wire.at("/_semanticContext/fieldSemantics/0/unit").asText());
        assertEquals("积压分析", wire.at("/_semanticContext/pageLocations/0/cardTitle").asText());
        assertEquals("仅统计结算日", wire.at("/_semanticContext/caveats/0").asText());
        when(semanticClient.snapshot("yudao-erp", 1L, 7)).thenThrow(new IllegalStateException("unavailable"));
        var fallback = service.call(EMPLOYEE, "erpStockPage", Map.of());
        assertTrue(fallback.success());
        assertEquals(nested, fallback.output());
        assertTrue(fallback.semanticContext().isEmpty());
        verify(gateway, times(2)).executeAsEmployee(any());
    }

    @Test void httpApiPublishedToolsSupportSemanticCardsModuleScopeAndCallHints() {
        String httpRef = "http-api:yudao-erp:POST:/api/quality/defect/query";
        McpToolProjection httpTool = new McpToolProjection(
                "post_api_quality_defect_query_a1b2c3d4",
                "查询质量缺陷列表",
                "{\"type\":\"object\",\"properties\":{\"orgId\":{\"type\":\"string\"}}}",
                McpPublicationItemKind.HTTP_API,
                httpRef,
                null,
                "READ",
                "d".repeat(64),
                "READ",
                1);
        grant(1100, List.of(httpTool));
        when(acl.decideAll(any(), any(), any(), any())).thenReturn(Map.of(httpRef, "ALLOW"));
        when(acl.decide(any(), any(), any(), eq("TOOL"), eq(httpRef))).thenReturn("ALLOW");

        String moduleId = "m_" + "a".repeat(32);
        String moduleRule = com.enterprise.ai.common.agent.AgentCapabilityScope.PROJECT_MODULE + moduleId;
        var httpCard = Map.<String, Object>of(
                "domainKey", "quality",
                "domainName", "质量管理",
                "summary", "缺陷合格率统计与明细查询",
                "coveredMetrics", List.of("一次交检合格率"),
                "fieldSemantics", List.of(Map.of("path", "passRate", "label", "合格率", "unit", "%")),
                "caveats", List.of("仅统计已审核批次"));
        var snapshot = new Snapshot(1, "yudao-erp", 12, false,
                List.of(Map.of("key", "quality", "status", "CONNECTED")),
                List.of(),
                List.of(),
                List.of(),
                Map.of(httpRef, httpCard));
        when(semanticClient.snapshot("yudao-erp", null, null)).thenReturn(snapshot);
        when(semanticClient.snapshot("yudao-erp", 1L, 12)).thenReturn(new Snapshot(1, null, 12, true, null, null, null, null, null));

        AgentCapabilityModulePort modulePort = (id, code, catalog, rules) -> new AgentCapabilityModulePort.Index(
                Map.of(httpRef, Map.of(moduleRule, "质量管理")),
                Map.of(httpRef, "质量缺陷查询"),
                true,
                Map.of());
        service = new AssistantCapabilityService(employees, new ObjectMapper(), new BusinessHybridSearch(null, "", ""),
                modulePort, new AssistantSemanticContext(semanticClient, pageDirectory));

        String pin = service.version(employees.assistantDirectory("yudao-erp").orElseThrow().access(), 1100L, httpTool);
        var scoped = new com.enterprise.ai.common.agent.AgentCapabilityScope(
                "yudao-erp",
                "CUSTOM",
                "READ",
                Map.of(moduleRule, "READ"),
                Set.of("HTTP_API:" + httpRef),
                Set.of(),
                Map.of(),
                Map.of("HTTP_API:" + httpRef, List.of(pin)));
        var caller = new Caller("default", "yudao-erp", "1", false, scoped, "1100");

        var search = service.search(caller, "一次交检合格率", null, 5, null, false);
        assertTrue(search.available());
        assertEquals(1, search.tools().size());
        assertEquals(httpTool.name(), search.tools().get(0).get("name"));
        assertEquals("HTTP_API", search.tools().get(0).get("sourceKind"));
        assertEquals(httpRef, search.tools().get(0).get("sourceRef"));
        assertTrue(search.tools().get(0).containsKey("semanticCard"));

        when(gateway.executeAsEmployee(any())).thenReturn(new McpRuntimeExecutionGateway.ExecutionOutcome(
                true, "OK", Map.of("data", Map.of("passRate", 99.2)), "run-http", "trace-http", null));
        var called = service.call(caller, httpTool.name(), Map.of("orgId", "01"));
        assertTrue(called.success());
        assertEquals("HTTP_API", called.sourceKind());
        assertEquals(httpRef, called.sourceRef());
        assertEquals(List.of("仅统计已审核批次"), called.semanticContext().get("caveats"));
    }

    private static McpToolProjection tool(String name, String description, String risk) {
        return new McpToolProjection(name, description, "{\"type\":\"object\"}", McpPublicationItemKind.CAPABILITY,
                "yudao-erp." + name, null, risk, "c".repeat(64), risk, 1);
    }
}
