package com.enterprise.ai.control.model;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient.ModelBinding;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPermissions;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ModelReferenceSummaryTest {
    private final RuntimeProxyClient runtime = mock(RuntimeProxyClient.class);
    private final ModelReferenceSummary service = new ModelReferenceSummary(runtime);
    private final List<?> models = List.of(Map.of("id", "one"), Map.of("id", "two"));

    private PlatformAuthenticatedSession actor(PlatformPermissionGrant... permissions) {
        return new PlatformAuthenticatedSession(null, null, null, null, null, List.of(permissions));
    }

    @Test void scopesAndDeduplicatesByStableIdentityNotNameOrVersion() {
        var actor = actor(new PlatformPermissionGrant(PlatformPermissions.AGENT_READ, "PROJECT", "A"),
                new PlatformPermissionGrant(PlatformPermissions.WORKFLOW_READ, "GLOBAL", "*"));
        var same = new ModelBinding("AGENT", "a1", "同名", "A", List.of("one"), true);
        when(runtime.modelReferences()).thenReturn(ResponseEntity.ok(List.of(same, same,
                new ModelBinding("AGENT", "a2", "同名", "A", List.of("one"), true),
                new ModelBinding("AGENT", "x", "保密", "B", List.of("one"), false),
                new ModelBinding("WORKFLOW", "w", "流程", "B", List.of("one", "two"), true),
                new ModelBinding("WORKFLOW", "w", "流程", "B", List.of("one"), true))));
        var result = service.attach(actor, models);
        var first = (ModelReferenceSummary.Summary) result.get(0).get("references");
        var second = (ModelReferenceSummary.Summary) result.get(1).get("references");
        assertEquals(2, first.agents().size());
        assertEquals(1, first.workflows().size());
        assertEquals(1, second.workflows().size());
        assertTrue(second.agents().isEmpty());
        assertFalse(first.incomplete());
        assertFalse(result.toString().contains("保密"));
        verify(runtime, times(1)).modelReferences();
    }

    @Test void deniedOrFailedLookupNeverReportsAuthoritativeZero() {
        var denied = (ModelReferenceSummary.Summary) service.attach(actor(), models).get(0).get("references");
        assertNull(denied.agents());
        assertNull(denied.workflows());
        verifyNoInteractions(runtime);
        when(runtime.modelReferences()).thenThrow(new IllegalStateException("offline"));
        var actor = actor(new PlatformPermissionGrant(PlatformPermissions.AGENT_READ, "GLOBAL", "*"));
        var row = service.attach(actor, models).get(0);
        assertEquals("one", row.get("id"));
        var summary = (ModelReferenceSummary.Summary) row.get("references");
        assertTrue(summary.incomplete());
        assertNull(summary.workflows());
    }
}
