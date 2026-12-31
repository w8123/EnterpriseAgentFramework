package com.enterprise.ai.control.platform;

import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AgentDelegationWorkSourceTest {
    @Test void turnRequiresMatchingVersionTraceAndAttestedEmployeeAndIgnoresLateDelivery() throws Exception {
        var json = new ObjectMapper();
        var source = new AgentDelegationWorkSource(null, null, null, null, json);
        var owner = new PersonalConversationIndex.Owner(1, 4, 9, "owner");
        var grant = new EmployeePortalSessionService.ChatGrant("default", "erp", "erp", "agent",
                "employee", "global", "Alice", List.of(), Map.of());
        var turn = new PersonalConversationService.DelegatedTurn("session",
                new PersonalConversationAccess.Grant(owner, grant, 21, "分析师"), "trace");
        var ref = AgentDelegationWorkSource.sourceRef(turn);
        assertTrue(ref.startsWith("acv:21:trace:"));
        assertNull(source.event(turn, "id", "RUNNING", "MANAGED_EXECUTION_STATUS_CHANGED", "{}"));
        var proof = InternalServiceHmac.bodySha256Hex((ref + "\nemployee").getBytes(StandardCharsets.UTF_8));
        var data = json.writeValueAsString(Map.of("changedAt", "2026-12-26T14:00:00", "requesterProof", proof));
        var wrong = new PersonalConversationService.DelegatedTurn("session", turn.grant(), "other");
        assertNull(source.event(wrong, "id", "QUEUED", "MANAGED_EXECUTION_QUEUED", data));
        var current = source.event(turn, "id", "SUCCEEDED", "MANAGED_EXECUTION_SUCCEEDED", data);
        var late = source.event(turn, "id", "RUNNING", "MANAGED_EXECUTION_STATUS_CHANGED", data.replace("14:00", "13:00"));
        var item = AgentDelegationWorkSource.Event.latest(current, late).work();
        assertEquals("done", item.state());
        assertTrue(item.report());
        assertEquals("session", item.sessionId());
        assertFalse(item.description().contains("employee"));
        assertNull(item.delegatedAt());
        var missing = json.writeValueAsString(Map.of("requesterProof", proof));
        assertNull(source.event(turn, "id", "QUEUED", "MANAGED_EXECUTION_QUEUED", missing));
        assertNull(source.event(turn, "id", "QUEUED", "MANAGED_EXECUTION_STATUS_CHANGED", data).work().delegatedAt());
        var queued = source.event(turn, "id", "QUEUED", "MANAGED_EXECUTION_QUEUED", data.replace("12-26", "12-25"));
        var observed = AgentDelegationWorkSource.Event.latest(late, queued);
        var completed = AgentDelegationWorkSource.Event.latest(observed, current).work();
        assertEquals(item.updatedAt(), completed.updatedAt());
        assertEquals("done", completed.state());
        long expected = LocalDateTime.of(2026,12,25,14,0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        assertEquals(expected, completed.delegatedAt());
        assertEquals(expected, completed.withException(true).withProgress(1,2).delegatedAt());
        assertEquals(expected, AgentDelegationWorkSource.Event.latest(queued, late).work().delegatedAt());
    }
}
