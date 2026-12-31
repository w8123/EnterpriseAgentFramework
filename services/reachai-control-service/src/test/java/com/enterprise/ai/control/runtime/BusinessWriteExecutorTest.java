package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.agent.BusinessWriteContract.Reply;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.identity.BusinessUserSyncService.BusinessSystemAccount;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity.Resolution;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity.Target;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Application;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Write;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.WritePolicy;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.enterprise.ai.control.runtime.BusinessWriteExecutor.Step;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BusinessWriteExecutorTest {
    private final BusinessApplicationDirectory apps = mock(BusinessApplicationDirectory.class);
    private final PersonalBusinessIdentity accounts = mock(PersonalBusinessIdentity.class);
    private final InternalToolDirectory grants = mock(InternalToolDirectory.class);
    private final ControlToolAclDecisionService acl = mock(ControlToolAclDecisionService.class);
    private final BusinessWriteGateway runtime = mock(BusinessWriteGateway.class);
    private final BusinessWriteExecutor executor = new BusinessWriteExecutor(apps, accounts, grants, acl, runtime, new ObjectMapper());
    private final Target employee = new Target("east", 45L,
            new BusinessSystemAccount("erp", "alice", "员工甲", List.of("buyer")));
    private final String revision = "e".repeat(64);
    private Step order;

    @BeforeEach void prepare() {
        var tool = new McpToolProjection("save", "提交订单", """
                {"type":"object","properties":{"quantity":{"type":"integer","minimum":1}},"required":["quantity"]}
                """, McpPublicationItemKind.CAPABILITY, "erp:order", null, "WRITE", "c".repeat(64), "WRITE", 1);
        var write = new Write(15L, "erp", 8, "a".repeat(64), tool, revision,
                WritePolicy.CONFIRM_APPROVAL_RESUME, java.util.Set.of("PERSONAL"), null);
        when(grants.writes("bot", "55", null)).thenReturn(List.of(write));
        when(grants.selectedWrite("bot", "55", "erp", "CAPABILITY", "erp:order"))
                .thenReturn(java.util.Optional.of(write));
        when(accounts.resolve(9L, "erp")).thenReturn(new Resolution(employee, null));
        when(acl.decide(List.of("buyer"), 15L, "erp", "TOOL", "erp:order")).thenReturn("ALLOW");
        when(runtime.preflight(any(), any())).thenReturn(new Reply("READY", "OK", revision, null, null));
        var op = executor.options(9L, "bot", "55").get(0);
        order = new Step(op.projectId(), op.projectCode(), op.sourceKind(), op.sourceRef(), op.version(), Map.of("quantity", 2));
    }

    @Test void noDispatchDuringPreflightAndOnlyTheApprovedEmployeeVersionAndArgumentsAreSent() {
        var fingerprint = executor.preflight(9L, "bot", "55", order);
        assertEquals(64, fingerprint.length());
        verify(runtime, never()).execute(any(), any());
        when(runtime.execute(eq(employee), any())).thenReturn(new Reply("SUCCEEDED", "OK", null, "42",
                com.enterprise.ai.common.agent.BusinessWriteContract.traceId("exec-1")));
        var result = executor.execute(9L, "bot", "55", order, fingerprint, "exec-1", () -> true);
        assertEquals("SUCCEEDED", result.status());
        verify(runtime).execute(eq(employee), argThat(command -> command.arguments().equals(order.arguments())
                && command.contractHash().equals("c".repeat(64)) && command.roles().equals(List.of("buyer"))
                && "exec-1".equals(command.executionId()) && revision.equals(command.runtimeVersion())));
        verify(apps, times(4)).requireExecution(9L, new Application("AGENT", "bot"), "55", null, null, null, null);
    }

    @Test void operationalPauseBlocksEveryPolicyBeforeDispatch() {
        var original = grants.writes("bot","55",null).get(0);
        var candidate = new Write(15L,"erp",9,original.version(),original.tool(),revision,WritePolicy.DIRECT,
                java.util.Set.of("PERSONAL"),null);
        when(grants.writes("bot","55",null)).thenReturn(List.of(candidate));
        when(grants.selectedWrite("bot","55","erp","CAPABILITY","erp:order")).thenReturn(java.util.Optional.of(candidate));
        var option = executor.options(9L,"bot","55").get(0);
        var step = new Step(15L,"erp","CAPABILITY","erp:order",option.version(),order.arguments());
        var fingerprint = executor.preflight(9L,"bot","55",step);
        org.springframework.test.util.ReflectionTestUtils.setField(executor,"pauseWrites",true);
        assertTrue(executor.options(9L,"bot","55").isEmpty());
        assertEquals("FAILED",executor.execute(9L,"bot","55",step,fingerprint,"exec-1",() -> true).status());
        verify(runtime,never()).execute(any(),any());
        when(grants.writes("bot","55",null)).thenReturn(List.of(original));
        assertTrue(executor.options(9L,"bot","55").isEmpty());
    }

    @Test void lastPreflightChecksFreshReadEvidenceBeforeDispatchEvenWhenTheDifferenceStillMatches() {
        var conditions = mock(BusinessWriteConditions.class);
        executor.setConditions(conditions);
        var original = grants.writes("bot","55",null).get(0);
        var read = new InternalToolDirectory.ConditionRead("wms","CAPABILITY","stock",Map.of(),
                "gap",List.of("revision"),revision);
        var condition = new InternalToolDirectory.WriteCondition("quantity",read,null);
        var grant = new Write(15L,"erp",9,original.version(),original.tool(),revision,WritePolicy.DIRECT,
                java.util.Set.of("PERSONAL"),condition);
        when(grants.writes("bot","55",null)).thenReturn(List.of(grant));
        when(grants.selectedWrite("bot","55","erp","CAPABILITY","erp:order")).thenReturn(java.util.Optional.of(grant));
        var option = executor.options(9L,"bot","55").get(0);
        var step = new Step(15L,"erp","CAPABILITY","erp:order",option.version(),order.arguments());
        assertEquals(condition.description(),option.condition());
        when(conditions.verify(9L,"bot","55",null,condition,step.arguments())).thenReturn("stock-v1","stock-v2");
        var proof = executor.preflight(9L,"bot","55",step);
        assertEquals("NOT_DISPATCHED",executor.execute(9L,"bot","55",step,proof,"exec-1",()->true).code());
        verify(runtime,never()).execute(any(),any());
    }

    @Test void lossOfApprovalInLastPreflightStopsBeforeDispatch() {
        var proof = executor.preflight(9L, "bot", "55", order);
        var receipt = executor.execute(9L, "bot", "55", order, proof, "exec-1", () -> false);
        assertEquals("NOT_DISPATCHED",receipt.code());
        verify(runtime, never()).execute(any(), any());
    }

    @Test void revocationWhileRemotePreflightIsInFlightPreventsDispatch() {
        var proof = executor.preflight(9L,"bot","55",order);
        when(runtime.preflight(any(),any())).thenAnswer(invocation -> {
            when(grants.selectedWrite("bot","55","erp","CAPABILITY","erp:order")).thenReturn(java.util.Optional.empty());
            return new Reply("READY","OK",revision,null,null);
        });
        var receipt = executor.execute(9L,"bot","55",order,proof,"exec-1",()->true);
        assertEquals("NOT_DISPATCHED",receipt.code());
        verify(runtime, never()).execute(any(),any());
    }

    @Test void publishedHostWriteIsNeverPersonalAndRevokingTheSessionStopsDispatch() {
        var entry = new BusinessWriteService.Entry(9L, "bot", "55", "PROJECT_EMBED","warehouse","session");
        assertTrue(executor.options(9L,"bot","55",entry).isEmpty());
        var write = grants.writes("bot","55",null).get(0);
        var grant = new Write(15L,"erp",9,write.version(),write.tool(),"e".repeat(64),
                WritePolicy.CONFIRM,java.util.Set.of("PROJECT_EMBED"), null);
        when(grants.writes("bot","55",null)).thenReturn(List.of(grant));
        when(grants.selectedWrite("bot","55","erp","CAPABILITY","erp:order")).thenReturn(java.util.Optional.of(grant));
        assertTrue(executor.options(9L,"bot","55").isEmpty());
        var option = executor.options(9L,"bot","55",entry).get(0);
        var step = new Step(15L,"erp","CAPABILITY","erp:order",option.version(),order.arguments());
        assertThrows(ResponseStatusException.class, () -> executor.preflight(9L,"bot","55",step));
        String proof = executor.preflight(9L,"bot","55",step,entry);
        doThrow(BusinessWriteStore.denied()).when(apps).requireWriteEntry(entry,"erp");
        assertEquals("NOT_DISPATCHED",executor.execute(9L,"bot","55",step,proof,"exec-2",()->true,entry).code());
        verify(runtime,never()).execute(any(),any());
    }

    @Test void changedIdentityPermissionParametersVersionAndConnectionAllStopBeforeDispatch() {
        var fingerprint = executor.preflight(9L, "bot", "55", order);
        assertEquals("FAILED", executor.execute(9L, "bot", "56", order, fingerprint, "exec-1", () -> true).status());
        for (Map<String,Object> args : List.<Map<String,Object>>of(Map.of(), Map.of("quantity", 5),
                Map.of("quantity", 0), Map.of("quantity", 2, "roles", List.of("admin")))) {
            var changed = new Step(15L, "erp", "CAPABILITY", "erp:order", order.version(), args);
            assertEquals("FAILED", executor.execute(9L, "bot", "55", changed, fingerprint, "exec-1", () -> true).status());
        }
        when(runtime.preflight(any(), any())).thenReturn(new Reply("READY", "OK", "d".repeat(64), null, null));
        assertEquals("FAILED", executor.execute(9L, "bot", "55", order, fingerprint, "exec-1", () -> true).status());
        when(runtime.preflight(any(), any())).thenReturn(new Reply("READY", "OK", revision, null, null));
        when(accounts.resolve(9L, "erp")).thenReturn(new Resolution(new Target("north", 45L, employee.account()), null));
        assertEquals("FAILED", executor.execute(9L, "bot", "55", order, fingerprint, "exec-1", () -> true).status());
        when(accounts.resolve(9L, "erp")).thenReturn(new Resolution(employee, null));
        when(acl.decide(List.of("buyer"), 15L, "erp", "TOOL","erp:order")).thenReturn("DENY");
        assertTrue(executor.options(9L, "bot", "55").isEmpty());
        assertThrows(ResponseStatusException.class, () -> executor.preflight(9L, "bot", "55", order));
        assertEquals("FAILED", executor.execute(9L, "bot", "55", order, fingerprint, "exec-1", () -> true).status());
        verify(runtime, never()).execute(any(), any());
    }

    @Test void unrelatedReceiptIsNeverAcceptedOrExposed() {
        var fingerprint = executor.preflight(9L, "bot", "55", order);
        when(runtime.execute(eq(employee), any())).thenReturn(new Reply("SUCCEEDED", "OK", null, "55", "unrelated"));
        var receipt = executor.execute(9L, "bot", "55", order, fingerprint, "exec-2", () -> true);
        assertEquals("UNKNOWN", receipt.status());
        assertNull(receipt.runId());
        assertEquals(com.enterprise.ai.common.agent.BusinessWriteContract.traceId("exec-2"), receipt.traceId());
    }

    @Test void lostReceiptIsUnknownAndNeverRetried() {
        var fingerprint = executor.preflight(9L, "bot", "55", order);
        when(runtime.execute(any(), any())).thenThrow(new IllegalStateException("provider details"));
        var result = executor.execute(9L, "bot", "55", order, fingerprint, "exec-1", () -> true);
        assertEquals("UNKNOWN", result.status());
        assertFalse(result.toString().contains("provider"));
        verify(runtime).execute(any(), any());
    }
}
