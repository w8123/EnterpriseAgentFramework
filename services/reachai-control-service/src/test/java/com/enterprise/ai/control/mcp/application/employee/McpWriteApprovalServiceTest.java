package com.enterprise.ai.control.mcp.application.employee;

import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.identity.BusinessUserSyncService;
import com.enterprise.ai.control.identity.BusinessUserSyncService.BusinessSystemAccount;
import com.enterprise.ai.control.mcp.application.employee.AiToolConnectionService.EmployeeOwner;
import com.enterprise.ai.control.mcp.application.port.McpCallAuditRepository;
import com.enterprise.ai.control.mcp.application.port.McpPublicationRepository;
import com.enterprise.ai.control.mcp.application.port.McpRuntimeExecutionGateway;
import com.enterprise.ai.control.mcp.application.port.McpRuntimeExecutionGateway.EmployeeToolExecutionCommand;
import com.enterprise.ai.control.mcp.application.port.McpWriteApprovalRepository;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.enterprise.ai.control.mcp.domain.employee.AiToolConnection;
import com.enterprise.ai.control.mcp.domain.employee.AiToolConnection.ConnectedSystem;
import com.enterprise.ai.control.mcp.domain.employee.AiToolConnectionStatus;
import com.enterprise.ai.control.mcp.domain.employee.AiToolKind;
import com.enterprise.ai.control.mcp.domain.employee.McpEmployeeAccess;
import com.enterprise.ai.control.mcp.domain.employee.McpWriteApproval;
import com.enterprise.ai.control.mcp.domain.employee.McpWriteApprovalStatus;
import com.enterprise.ai.control.mcp.domain.publication.McpPublication;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationRevision;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationStatus;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class McpWriteApprovalServiceTest {

    private static final String KEY = "rai_" + "b".repeat(64);

    private final AiToolConnectionServiceTest.FakeConnections connections = new AiToolConnectionServiceTest.FakeConnections();
    private final AiToolConnectionServiceTest.FakeAccess access = new AiToolConnectionServiceTest.FakeAccess();
    private final FakeApprovals approvals = new FakeApprovals();
    private final McpPublicationRepository publications = mock(McpPublicationRepository.class);
    private final BusinessUserSyncService sync = mock(BusinessUserSyncService.class);
    private final ControlToolAclDecisionService acl = mock(ControlToolAclDecisionService.class);
    private final McpRuntimeExecutionGateway gateway = mock(McpRuntimeExecutionGateway.class);
    private final McpCallAuditRepository audit = mock(McpCallAuditRepository.class);
    private McpEmployeeProtocolService protocol;
    private McpWriteApprovalService service;
    private AiToolConnection connection;

    @BeforeEach
    void setUp() {
        when(sync.hasActiveOrigin(any(), any(), any(), any())).thenReturn(true);
        var operations = new EmployeeOperationService(connections, access, publications, sync, acl, gateway, audit,
                approvals, new ObjectMapper(), mock(com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.class));
        protocol = new McpEmployeeProtocolService(operations, connections, null);
        service = new McpWriteApprovalService(approvals, operations, new ObjectMapper());
        access.save(new McpEmployeeAccess(null, 11L, 1L, "yudao-erp", "芋道 ERP", true, true));
        when(publications.findById(11L)).thenReturn(Optional.of(new McpPublication(
                11L, "pub11", "", McpPublicationStatus.PUBLISHED, 1100L, null, null)));
        when(publications.findRevision(eq(11L), eq(1100L))).thenReturn(Optional.of(new McpPublicationRevision(
                1100L, 11L, 2, List.of(tool("erpStockPage", "READ"), tool("erpCustomerCreate", "WRITE"),
                tool("erpOrderUpdate", "WRITE")), null, LocalDateTime.now())));
        when(sync.activeAccount(eq("default"), eq(7L), eq("yudao-erp")))
                .thenReturn(Optional.of(new BusinessSystemAccount("yudao-erp", "1", "张三", List.of("erp_user"))));
        when(acl.decideAll(any(), eq(1L), eq("yudao-erp"), any())).thenReturn(Map.of(
                "yudao-erp.erpStockPage", "ALLOW", "yudao-erp.erpCustomerCreate", "ALLOW", "yudao-erp.erpOrderUpdate", "ALLOW"));
        when(acl.decide(any(), eq(1L), eq("yudao-erp"), eq("TOOL"), any()))
                .thenReturn(ControlToolAclDecisionService.DECISION_ALLOW);
        connection = connections.create(new AiToolConnection(null, "default", 7L, "yudao-erp", "1", "张三",
                AiToolKind.CLAUDE_CODE, KEY.substring(0, 12), AiToolConnectionStatus.ACTIVE,
                LocalDateTime.now().plusDays(1), null, LocalDateTime.now(),
                List.of(new ConnectedSystem("yudao-erp", 11L))), AiToolConnectionService.sha256Hex(KEY));
    }

    @Test
    void writeToolsSayTheyNeedApprovalAndTheStatusToolIsListed() {
        var tools = protocol.visibleTools(protocol.authenticate(KEY));

        assertEquals(List.of("erpStockPage", "erpCustomerCreate", "erpOrderUpdate",
                McpEmployeeProtocolService.APPROVAL_STATUS_TOOL), tools.stream().map(t -> t.get("name")).toList());
        @SuppressWarnings("unchecked")
        Map<String, Object> create = (Map<String, Object>) tools.get(1).get("annotations");
        assertEquals(true, create.get("requiresApproval"));
        assertTrue(tools.get(1).get("description").toString().contains(McpEmployeeProtocolService.APPROVAL_STATUS_TOOL));
        assertTrue(protocol.instructions(protocol.authenticate(KEY)).contains("不能当作已执行"));
        assertEquals(false, create.get("readOnlyHint"));
        @SuppressWarnings("unchecked")
        Map<String, Object> createMeta = (Map<String, Object>) tools.get(1).get("_meta");
        assertEquals(true, createMeta.get("reachai/requiresApproval"));
        assertEquals("WRITE", createMeta.get("reachai/riskLevel"));
        @SuppressWarnings("unchecked")
        Map<String, Object> read = (Map<String, Object>) tools.get(0).get("annotations");
        assertFalse(read.containsKey("requiresApproval"));
        assertEquals(true, read.get("readOnlyHint"));
    }

    @Test
    void writeCallIsQueuedNotExecutedAndRepeatsReuseTheSameRequest() {
        var session = protocol.authenticate(KEY);

        var first = protocol.callTool(session, "erpCustomerCreate", Map.of("name", "华东客户", "level", 1));
        var again = protocol.callTool(session, "erpCustomerCreate", Map.of("level", 1, "name", "华东客户"));
        var unknownRisk = protocol.callTool(session, "erpOrderUpdate", Map.of("id", 3));

        verify(gateway, never()).executeAsEmployee(any());
        assertTrue(first.result().success());
        assertEquals("PENDING", first.result().output().get("approvalStatus"));
        assertTrue(first.result().output().get("message").toString().contains(McpEmployeeProtocolService.APPROVAL_STATUS_TOOL));
        assertEquals(first.result().output().get("approvalId"), again.result().output().get("approvalId"));
        assertEquals(2, approvals.rows.size());
        McpWriteApproval stored = approvals.rows.get(0);
        assertEquals("1", stored.externalUserId());
        assertEquals("yudao-erp.erpCustomerCreate", stored.sourceRef());
        assertEquals("{\"level\":1,\"name\":\"华东客户\"}", stored.argumentsJson());
        assertEquals(AiToolConnectionService.sha256Hex(stored.argumentsJson()), stored.argumentsHash());
        assertEquals("PENDING", unknownRisk.result().output().get("approvalStatus"));
    }

    @Test
    void identicalArgumentsDoNotReuseAnotherTenantsRequest() {
        var arguments = Map.<String, Object>of("id", 1);
        long other = submit("erpOrderUpdate", arguments);
        var a = approvals.rows.get(0);
        approvals.replace(stored(a, "other", a.projectId(), a.projectCode(),
                a.argumentsJson(), a.argumentsHash(), a.expiresAt()));
        long current = submit("erpOrderUpdate", arguments);
        assertNotEquals(other, current);
        assertEquals(current, submit("erpOrderUpdate", arguments));
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test
    void typedWriteChecksThePinnedContractBeforeApprovalAndRechecksTheVersionAtExecution() {
        var contract = new McpToolProjection.SdkWorkflowContract(1L, "yudao-erp", "create", "in", "out");
        var binding = new com.enterprise.ai.control.mcp.application.protocol.McpWorkflowBinding(
                "yudao-erp", "create", "in", "out", null);
        var mismatched = new com.enterprise.ai.control.mcp.application.protocol.McpWorkflowBinding(
                "yudao-erp", "create", "in", "different", "createAlias");
        for (long version : List.of(21L, 22L)) {
            var tool = new McpToolProjection("createAlias", "write", "{}", McpPublicationItemKind.WORKFLOW,
                    "wf-created", version, "WRITE", null, "WRITE", 1, contract);
            when(publications.findRevision(11L, 1100L)).thenReturn(Optional.of(new McpPublicationRevision(
                    1100L, 11L, (int) version, List.of(tool), null, LocalDateTime.now())));
            var session = protocol.authenticate(KEY);
            assertEquals("MCP_WORKFLOW_BINDING_NOT_FOUND", assertThrows(McpDomainException.class,
                    () -> protocol.callWorkflow(session, mismatched, Map.of())).code());
            assertEquals((int) version - 21, approvals.rows.size());
            var pending = protocol.callWorkflow(session, binding, Map.of("name", "华东客户"));
            assertEquals("PENDING", pending.result().output().get("approvalStatus"));
            var frozen = approvals.rows.get((int) version - 21);
            assertEquals("{\"name\":\"华东客户\"}", frozen.argumentsJson());
            assertEquals(AiToolConnectionService.sha256Hex(frozen.argumentsJson()), frozen.argumentsHash());
        }
        assertEquals(2, approvals.rows.size());
        assertEquals("MCP_APPROVAL_TOOL_CHANGED", service.approve(approvals.rows.get(0).id(), "manager", null).errorCode());
        verify(gateway, never()).executeAsEmployee(any());
        when(gateway.executeAsEmployee(any())).thenReturn(ok());
        assertEquals("SUCCEEDED", service.approve(approvals.rows.get(1).id(), "manager", null).state());
        var command = ArgumentCaptor.forClass(EmployeeToolExecutionCommand.class);
        verify(gateway).executeAsEmployee(command.capture());
        assertEquals(Map.of("name", "华东客户"), command.getValue().arguments());
    }

    @Test
    void readCallsAndSystemsWithoutApprovalRunDirectly() {
        when(gateway.executeAsEmployee(any())).thenReturn(ok());
        var session = protocol.authenticate(KEY);
        assertTrue(protocol.callTool(session, "erpStockPage", Map.of()).result().success());

        access.save(new McpEmployeeAccess(1L, 11L, 1L, "yudao-erp", "芋道 ERP", true, false));
        access.rows.remove(0);
        var direct = protocol.authenticate(KEY);
        String description = protocol.visibleTools(direct).get(1).get("description").toString();
        assertTrue(description.contains("可直接执行"));
        assertFalse(description.contains("提交审批"));
        assertTrue(protocol.callTool(direct, "erpCustomerCreate", Map.of("name", "x")).result().success());
        assertTrue(approvals.rows.isEmpty());
        assertFalse(protocol.visibleTools(direct).stream()
                .anyMatch(t -> McpEmployeeProtocolService.APPROVAL_STATUS_TOOL.equals(t.get("name"))));
    }

    @Test
    void approvingRunsOnceAsTheEmployeeWithTheFrozenArguments() {
        long id = submit("erpCustomerCreate", Map.of("name", "华东客户"));
        when(gateway.executeAsEmployee(any())).thenReturn(ok());

        var decided = service.approve(id, "manager01", "同意");

        assertEquals("SUCCEEDED", decided.state());
        assertEquals("manager01", decided.decidedBy());
        ArgumentCaptor<EmployeeToolExecutionCommand> command = ArgumentCaptor.forClass(EmployeeToolExecutionCommand.class);
        verify(gateway).executeAsEmployee(command.capture());
        assertEquals("1", command.getValue().externalUserId());
        assertEquals(Map.of("name", "华东客户"), command.getValue().arguments());
        assertEquals(connection.id(), command.getValue().connectionId());
        assertEquals("MCP_APPROVAL_NOT_PENDING", assertThrows(McpDomainException.class,
                () -> service.approve(id, "manager01", null)).code());

        var status = protocol.callTool(protocol.authenticate(KEY), McpEmployeeProtocolService.APPROVAL_STATUS_TOOL,
                Map.of("approvalId", id));
        assertEquals("SUCCEEDED", status.result().output().get("approvalStatus"));
        assertEquals(Map.of("data", Map.of("id", 42)), status.result().output().get("result"));
    }

    @Test
    void anExplicitEmptyObjectIsAValidFrozenRequest() {
        long id = submit("erpOrderUpdate", Map.of());
        when(gateway.executeAsEmployee(any())).thenReturn(ok());
        assertEquals("{}", approvals.rows.get(0).argumentsJson());
        assertEquals(Map.of(), service.get(id, true, List.of()).arguments());
        assertEquals("SUCCEEDED", service.approve(id, "manager", null).state());
        var command = ArgumentCaptor.forClass(EmployeeToolExecutionCommand.class);
        verify(gateway).executeAsEmployee(command.capture());
        assertEquals(Map.of(), command.getValue().arguments());
    }

    @Test
    void theApprovedObjectKeepsItsNestedShapeAndDecimalPrecision() {
        var tool = new McpToolProjection("erpOrderUpdate", "update",
                "{\"type\":\"object\",\"properties\":{\"order\":{\"type\":\"object\"},\"order.amount\":{\"type\":\"number\"}}}",
                McpPublicationItemKind.CAPABILITY, "yudao-erp.erpOrderUpdate", null, "WRITE", "c".repeat(64), "WRITE", 1);
        when(publications.findRevision(11L, 1100L)).thenReturn(Optional.of(new McpPublicationRevision(
                1100L, 11L, 2, List.of(tool), null, LocalDateTime.now())));
        var amount = new BigDecimal("123456789012345678.123456789");
        long id = submit("erpOrderUpdate", Map.of("order.amount", amount));
        var expected = Map.of("order", Map.of("amount", amount));
        assertEquals(expected, service.get(id, true, List.of()).arguments());
        when(gateway.executeAsEmployee(any())).thenReturn(ok());
        assertEquals("SUCCEEDED", service.approve(id, "manager", null).state());
        var command = ArgumentCaptor.forClass(EmployeeToolExecutionCommand.class);
        verify(gateway).executeAsEmployee(command.capture());
        assertEquals(expected, command.getValue().arguments());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", "null", "[]", "[{}]", "true", "42", "\"text\"", "{",
            "{\"id\":1} {}", "{\"id\":1,\"id\":2}", "{\"order\":{\"id\":1,\"id\":2}}"})
    void missingOrMalformedArgumentsCannotRunEvenWithAMatchingDigest(String json) {
        String hash = AiToolConnectionService.sha256Hex(json == null || json.isBlank() ? "{}" : json);
        assertInvalidSnapshot(json, hash);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "invalid"})
    void missingOrMalformedDigestCannotRun(String hash) {
        assertInvalidSnapshot("{}", hash);
    }

    @Test
    void aPaddedDigestIsNotSilentlyRepaired() {
        assertInvalidSnapshot("{}", " " + AiToolConnectionService.sha256Hex("{}"));
    }

    @Test
    void replacingAnObjectWhileKeepingItsOriginalDigestCannotRun() {
        assertInvalidSnapshot("{\"id\":2}", AiToolConnectionService.sha256Hex("{\"id\":1}"));
    }

    @Test
    void approvedArgumentsMustAlreadyHaveTheDeclaredShape() {
        String json = "{\"request.id\":1}";
        assertInvalidSnapshot(json, AiToolConnectionService.sha256Hex(json));
    }

    private void assertInvalidSnapshot(String json, String hash) {
        long id = submit("erpOrderUpdate", Map.of());
        var a = approvals.rows.get(0);
        approvals.replace(stored(a, a.tenantId(), a.projectId(), a.projectCode(), json, hash, a.expiresAt()));
        var decided = service.approve(id, "manager", null);
        verify(gateway, never()).executeAsEmployee(any());
        assertEquals("FAILED", decided.state());
        assertEquals("MCP_APPROVAL_ARGUMENTS_INVALID", decided.errorCode());
        assertNull(decided.arguments());
        assertNull(decided.runId());
        assertEquals("MCP_APPROVAL_NOT_PENDING", assertThrows(McpDomainException.class,
                () -> service.approve(id, "manager", null)).code());
    }

    @Test
    void validArgumentsDoNotOverrideTenantOrProjectOwnership() {
        long tenantMismatch = submit("erpCustomerCreate", Map.of("name", "x"));
        long projectMismatch = submit("erpOrderUpdate", Map.of("id", 1));
        var a = approvals.rows.get(0);
        var b = approvals.rows.get(1);
        approvals.replace(stored(a, "other", a.projectId(), a.projectCode(), a.argumentsJson(), a.argumentsHash(), a.expiresAt()));
        approvals.replace(stored(b, b.tenantId(), 99L, b.projectCode(), b.argumentsJson(), b.argumentsHash(), b.expiresAt()));
        for (long id : List.of(tenantMismatch, projectMismatch)) {
            assertEquals("MCP_APPROVAL_SYSTEM_UNAVAILABLE", service.approve(id, "manager", null).errorCode());
        }
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test
    void rejectedRequestNeverRunsAndCarriesTheComment() {
        long id = submit("erpCustomerCreate", Map.of("name", "x"));

        var decided = service.reject(id, "ops01", "客户名不规范");

        assertEquals("REJECTED", decided.state());
        assertEquals("客户名不规范", decided.decisionComment());
        verify(gateway, never()).executeAsEmployee(any());
        assertEquals("MCP_APPROVAL_NOT_PENDING", assertThrows(McpDomainException.class,
                () -> service.approve(id, "ops01", null)).code());
    }

    @Test
    void approvalAfterTheConnectionWasRevokedFailsWithoutRunning() {
        long id = submit("erpCustomerCreate", Map.of("name", "x"));
        connections.revoke(connection.id(), LocalDateTime.now());

        var decided = service.approve(id, "manager01", null);

        assertEquals("FAILED", decided.state());
        assertEquals("MCP_APPROVAL_CONNECTION_INACTIVE", decided.errorCode());
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test
    void approvalAfterOriginIdentityWasRevokedFailsWithoutRunning() {
        long id = submit("erpCustomerCreate", Map.of("name", "x"));
        when(sync.hasActiveOrigin(eq("default"), eq(7L), eq("yudao-erp"), eq("1"))).thenReturn(false);
        var decided = service.approve(id, "manager01", null);
        assertEquals("FAILED", decided.state());
        assertEquals("MCP_APPROVAL_CONNECTION_INACTIVE", decided.errorCode());
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test
    void approvalWhenTheCallPermissionWasWithdrawnFailsWithoutRunning() {
        long id = submit("erpCustomerCreate", Map.of("name", "x"));
        when(acl.decide(any(), anyLong(), any(), any(), any())).thenReturn("DENY");

        var decided = service.approve(id, "manager01", null);

        assertEquals("FAILED", decided.state());
        assertEquals("MCP_APPROVAL_ACL_DENIED", decided.errorCode());
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test
    void approvalCannotExecuteAgainstAnOldUnverifiedRevision() {
        long id = submit("erpCustomerCreate", Map.of("name", "x"));
        var legacy = new McpToolProjection("erpCustomerCreate", "d", "{}", McpPublicationItemKind.CAPABILITY,
                "yudao-erp.erpCustomerCreate", null, "WRITE", "c".repeat(64), null, null);
        when(publications.findRevision(eq(11L), eq(1100L))).thenReturn(Optional.of(new McpPublicationRevision(
                1100L, 11L, 2, List.of(legacy), null, LocalDateTime.now())));
        var decided = service.approve(id, "manager01", null);
        assertEquals("FAILED", decided.state());
        assertEquals("MCP_APPROVAL_TOOL_CHANGED", decided.errorCode());
        verify(gateway, never()).executeAsEmployee(any());
    }

    @Test
    void expiredRequestCannotBeApproved() {
        long id = submit("erpCustomerCreate", Map.of("name", "x"));
        approvals.rows.replaceAll(a -> stored(a, a.tenantId(), a.projectId(), a.projectCode(),
                a.argumentsJson(), a.argumentsHash(), LocalDateTime.now().minusMinutes(1)));

        assertEquals("MCP_APPROVAL_NOT_PENDING", assertThrows(McpDomainException.class,
                () -> service.approve(id, "manager01", null)).code());
        assertEquals("EXPIRED", service.get(id, true, List.of()).state());
    }

    @Test
    void theSameEmployeeCannotReadOtherConnectionApprovalsWithAPersonalKey() {
        long id = submit("erpCustomerCreate", Map.of("name", "x"));
        String key = "rai_" + "c".repeat(64);
        connections.create(new AiToolConnection(null, "default", 7L, "yudao-erp", "1", "张三",
                AiToolKind.CODEX, "rai_other", AiToolConnectionStatus.ACTIVE, LocalDateTime.now().plusDays(1), null,
                LocalDateTime.now(), List.of(new ConnectedSystem("yudao-erp", 11L))),
                AiToolConnectionService.sha256Hex(key));
        var other = protocol.authenticate(key);
        var status = protocol.callTool(other, McpEmployeeProtocolService.APPROVAL_STATUS_TOOL, Map.of("approvalId", id));
        assertEquals("MCP_APPROVAL_NOT_FOUND", status.result().errorCode());
        var recent = protocol.callTool(other, McpEmployeeProtocolService.APPROVAL_STATUS_TOOL, Map.of());
        assertEquals(List.of(), recent.result().output().get("approvals"));
    }

    @Test
    void employeesOnlySeeTheirOwnRequests() {
        long id = submit("erpCustomerCreate", Map.of("name", "x"));
        AiToolConnection other = connections.create(new AiToolConnection(null, "default", 8L, "yudao-erp", "2", "李四",
                AiToolKind.CODEX, "rai_other", AiToolConnectionStatus.ACTIVE, LocalDateTime.now().plusDays(1), null,
                LocalDateTime.now(), List.of(new ConnectedSystem("yudao-erp", 11L))),
                AiToolConnectionService.sha256Hex("rai_" + "c".repeat(64)));
        when(sync.activeAccount(eq("default"), eq(8L), eq("yudao-erp")))
                .thenReturn(Optional.of(new BusinessSystemAccount("yudao-erp", "2", "李四", List.of("erp_user"))));
        var otherSession = protocol.authenticate("rai_" + "c".repeat(64));

        var status = protocol.callTool(otherSession, McpEmployeeProtocolService.APPROVAL_STATUS_TOOL,
                Map.of("approvalId", id));

        assertFalse(status.result().success());
        assertEquals("MCP_APPROVAL_NOT_FOUND", status.result().errorCode());
        assertEquals(1, service.mine(new EmployeeOwner("default", 7L, "yudao-erp", "yudao-erp", "1", "张三",
                List.of())).size());
        assertTrue(service.mine(new EmployeeOwner("default", other.businessUserId(), "yudao-erp", "yudao-erp", "2",
                "李四", List.of())).isEmpty());
    }

    @Test
    void approversSeeArgumentsOthersDoNot() {
        submit("erpCustomerCreate", Map.of("name", "x"));

        assertEquals(Map.of("name", "x"), service.list(null, "PENDING", null, 20, 0, code -> true, null, List.of()).items().get(0).arguments());
        assertEquals(null, service.list(null, "PENDING", null, 20, 0, code -> false, List.of(), List.of()).items().get(0).arguments());
        assertEquals(1, service.list(null, null, null, 20, 0, code -> true, null, List.of()).pendingCount());
    }

    @Test
    void pendingRequestsRespectTenantAndReviewerProjectScopes() {
        long first = submit("erpCustomerCreate", Map.of("name", "A"));
        submit("erpCustomerCreate", Map.of("name", "B"));
        submit("erpOrderUpdate", Map.of("id", 3));
        var other = approvals.rows.get(2);
        approvals.replace(stored(other, "other", 2L, "stock",
                other.argumentsJson(), other.argumentsHash(), other.expiresAt()));

        var now = LocalDateTime.now();
        assertEquals(2, approvals.countOpenByOwner("default", 7L, now));
        assertEquals(1, approvals.countOpenByOwner("other", 7L, now));
        var projects = List.of("yudao-erp");
        var page = service.list(projects, "PENDING", "Customer", 1, 1, code -> true, projects, List.of());
        assertEquals(2, page.total());
        assertEquals(2, page.pendingCount());
        assertEquals(List.of(first), page.items().stream().map(McpWriteApprovalService.ApprovalView::id).toList());
        assertEquals(0, service.list(projects, null, "Order", 20, 0, code -> true, projects, List.of()).total());
        var none = service.list(List.of(), null, null, 20, 0, code -> true, List.of(), List.of());
        assertEquals(0, none.total());
        assertEquals(0, none.pendingCount());
        assertEquals(0, approvals.countPending(now, projects, List.of(7L)));
    }

    private long submit(String tool, Map<String, Object> arguments) {
        var result = protocol.callTool(protocol.authenticate(KEY), tool, arguments);
        return ((Number) result.result().output().get("approvalId")).longValue();
    }

    private static McpRuntimeExecutionGateway.ExecutionOutcome ok() {
        return new McpRuntimeExecutionGateway.ExecutionOutcome(true, "OK", Map.of("data", Map.of("id", 42)),
                "9", "mcp_t", null);
    }

    private static McpToolProjection tool(String name, String risk) {
        return new McpToolProjection(name, "d", """
                {"type":"object","properties":{"request":{"type":"object","properties":{"id":{"type":"integer"}}}}}
                """, McpPublicationItemKind.CAPABILITY,
                "yudao-erp." + name, null, risk, "c".repeat(64), risk, 1);
    }

    private static McpWriteApproval stored(McpWriteApproval a, String tenantId, Long projectId, String projectCode,
                                           String argumentsJson, String argumentsHash, LocalDateTime expiresAt) {
        return new McpWriteApproval(a.id(), tenantId, a.connectionId(), a.businessUserId(), a.externalUserId(),
                a.userName(), a.toolKind(), projectId, projectCode, a.systemName(), a.publicationId(),
                a.revisionNo(), a.toolName(), a.toolDescription(), a.sourceKind(), a.sourceRef(),
                a.workflowVersionId(), a.capabilityContractHash(), a.riskLevel(), argumentsJson,
                argumentsHash, a.state(), a.decidedBy(), a.decidedAt(), a.decisionComment(), a.executedAt(),
                a.resultJson(), a.errorCode(), a.runId(), a.traceId(), expiresAt, a.createdAt());
    }

    /** In-memory approvals with the same conditional transitions as the MyBatis repository. */
    static final class FakeApprovals implements McpWriteApprovalRepository {
        @Override public java.util.List<WorkRow> workRows(java.util.List<String> projects, String user,
                java.util.List<Long> employees, java.time.LocalDateTime now) {
            throw new UnsupportedOperationException();
        }
        final List<McpWriteApproval> rows = new ArrayList<>();

        @Override
        public McpWriteApproval create(McpWriteApproval a) {
            McpWriteApproval saved = copy(a, (long) rows.size() + 1, a.state(), a.decidedBy(), a.decidedAt(),
                    a.decisionComment(), a.executedAt(), a.resultJson(), a.errorCode(), a.runId(), a.traceId());
            rows.add(saved);
            return saved;
        }

        @Override
        public Optional<McpWriteApproval> findById(long id) {
            return rows.stream().filter(r -> r.id() == id).findFirst();
        }

        @Override
        public Optional<McpWriteApproval> findOpenDuplicate(long connectionId, String toolName, String argumentsHash,
                                                            LocalDateTime now) {
            return rows.stream().filter(r -> r.connectionId() == connectionId && r.toolName().equals(toolName)
                    && argumentsHash.equals(r.argumentsHash()) && r.state() == McpWriteApprovalStatus.PENDING
                    && !r.lapsed(now)).max(Comparator.comparing(McpWriteApproval::id));
        }

        @Override
        public long countOpenByOwner(String tenantId, long businessUserId, LocalDateTime now) {
            return rows.stream().filter(r -> r.tenantId().equals(tenantId) && r.businessUserId() == businessUserId
                    && r.state() == McpWriteApprovalStatus.PENDING && !r.lapsed(now)).count();
        }

        @Override
        public List<McpWriteApproval> findByOwner(String tenantId, long businessUserId, int limit) {
            return rows.stream().filter(r -> r.tenantId().equals(tenantId) && r.businessUserId() == businessUserId)
                    .sorted(Comparator.comparing(McpWriteApproval::id).reversed()).limit(limit).toList();
        }

        @Override
        public boolean decide(long id, McpWriteApprovalStatus next, String decidedBy, String comment,
                              LocalDateTime now) {
            McpWriteApproval row = findById(id).orElseThrow();
            if (row.state() != McpWriteApprovalStatus.PENDING || row.lapsed(now)) {
                return false;
            }
            replace(copy(row, row.id(), next, decidedBy, now, comment, null, null, null, null, null));
            return true;
        }

        @Override
        public void finish(long id, McpWriteApprovalStatus outcome, String resultJson, String errorCode,
                           String runId, String traceId, LocalDateTime now) {
            McpWriteApproval row = findById(id).orElseThrow();
            if (row.state() == McpWriteApprovalStatus.EXECUTING) {
                replace(copy(row, row.id(), outcome, row.decidedBy(), row.decidedAt(), row.decisionComment(), now,
                        resultJson, errorCode, runId, traceId));
            }
        }

        @Override
        public int expireLapsed(LocalDateTime now) {
            int[] count = {0};
            rows.replaceAll(r -> {
                if (!r.lapsed(now)) return r;
                count[0]++;
                return copy(r, r.id(), McpWriteApprovalStatus.EXPIRED, null, null, null, null, null, null, null,
                        null);
            });
            return count[0];
        }

        @Override
        public SearchPage search(SearchQuery query, LocalDateTime now) {
            String keyword = query.keyword() == null ? "" : query.keyword().trim();
            String state = query.state() == null ? "" : query.state().trim().toUpperCase(Locale.ROOT);
            List<McpWriteApproval> items = rows.stream()
                    .filter(r -> query.projects() == null || query.projects().contains(r.projectCode()))
                    .filter(r -> keyword.isEmpty() || r.userName() != null && r.userName().contains(keyword)
                            || r.externalUserId().equals(keyword) || r.toolName().contains(keyword))
                    .filter(r -> state.isEmpty() || r.visibleState(now).name().equals(state))
                    .sorted(Comparator.comparing(McpWriteApproval::id).reversed()).toList();
            return new SearchPage(items.stream().skip(query.offset()).limit(query.limit()).toList(), items.size());
        }

        @Override
        public long countPending(LocalDateTime now, List<String> projects, List<Long> excludedOwners) {
            return rows.stream().filter(r -> projects == null || projects.contains(r.projectCode()))
                    .filter(r -> r.visibleState(now) == McpWriteApprovalStatus.PENDING)
                    .filter(r -> !excludedOwners.contains(r.businessUserId())).count();
        }

        private void replace(McpWriteApproval updated) {
            rows.replaceAll(r -> r.id().equals(updated.id()) ? updated : r);
        }

        private static McpWriteApproval copy(McpWriteApproval a, Long id, McpWriteApprovalStatus state,
                                             String decidedBy, LocalDateTime decidedAt, String comment,
                                             LocalDateTime executedAt, String resultJson, String errorCode,
                                             String runId, String traceId) {
            return new McpWriteApproval(id, a.tenantId(), a.connectionId(), a.businessUserId(), a.externalUserId(),
                    a.userName(), a.toolKind(), a.projectId(), a.projectCode(), a.systemName(), a.publicationId(),
                    a.revisionNo(), a.toolName(), a.toolDescription(), a.sourceKind(), a.sourceRef(),
                    a.workflowVersionId(), a.capabilityContractHash(), a.riskLevel(), a.argumentsJson(),
                    a.argumentsHash(), state, decidedBy, decidedAt, comment, executedAt, resultJson, errorCode,
                    runId, traceId, a.expiresAt(), a.createdAt());
        }
    }
}
