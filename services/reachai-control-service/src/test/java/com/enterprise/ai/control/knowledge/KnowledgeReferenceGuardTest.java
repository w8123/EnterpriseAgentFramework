package com.enterprise.ai.control.knowledge;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KnowledgeReferenceGuardTest {
    private final RuntimeProxyClient runtime = mock(RuntimeProxyClient.class);
    private final ObjectMapper json = new ObjectMapper();
    private final KnowledgeReferenceGuard guard = new KnowledgeReferenceGuard(runtime, json);

    @Test
    void publishedReferencePreventsDeletionOrIncompatibleMoveEvenIfHidden() {
        when(runtime.listKnowledgeUsage(List.of("kb"))).thenReturn(ResponseEntity.ok(List.of(
                Map.of("knowledgeBaseCode", "kb", "workflows", List.of(
                        Map.of("projectCode", "orders", "publishedReference", true, "publishedWriteReference", true))))));
        var target = json.createObjectNode().put("workspaceId", "default").put("scope", "WORKSPACE");
        assertEquals(409, assertThrows(ResponseStatusException.class, () -> guard.beforeMove("kb", target)).getStatusCode().value());
        target.put("scope", "PROJECT").put("projectCode", "hr");
        assertThrows(ResponseStatusException.class, () -> guard.beforeMove("kb", target));
        target.put("projectCode", "orders");
        assertDoesNotThrow(() -> guard.beforeMove("kb", target));
        assertThrows(ResponseStatusException.class, () -> guard.beforeDelete("kb"));
    }

    @Test
    void rejectsUnknownUsageAndAcceptsVerifiedEmptyProjection() {
        assertEquals(503, assertThrows(ResponseStatusException.class, () -> guard.beforeDelete("kb")).getStatusCode().value());
        when(runtime.listKnowledgeUsage(List.of("kb"))).thenReturn(ResponseEntity.ok(List.of(
                Map.of("knowledgeBaseCode", "kb", "workflows", List.of()))));
        assertDoesNotThrow(() -> guard.beforeDelete("kb"));
    }
}
