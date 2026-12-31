package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeAgentSandboxGuardTest {
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    @Test
    void nestedPermissionsCannotBypassApprovalWithNullProjection() {
        var body = new LinkedHashMap<String,Object>();
        body.put("sandbox", null);
        assertSame(body, RuntimeAgentBindingGuard.attestSandbox(request, body));
        body.put("configJson", "{\"sandbox\":{\"enabled\":true,\"python\":true}}");
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> RuntimeAgentBindingGuard.attestSandbox(request, body)).getStatusCode().value());
        assertEquals(403, assertThrows(ResponseStatusException.class, () -> RuntimeAgentBindingGuard.attestSandbox(
                request, Map.of("sandbox", Map.of("environmentId", "office")))).getStatusCode().value());
    }

    @Test
    void adminMayAuthorizeAndPreserveOtherConfig() throws Exception {
        var session = mock(PlatformAuthenticatedSession.class);
        when(session.hasGlobalPermission(PlatformPermissions.PLATFORM_ADMIN)).thenReturn(true);
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session);
        var body = RuntimeAgentBindingGuard.attestSandbox(request, Map.of("configJson", "{\"keep\":7}",
                "sandbox", Map.of("enabled", true, "javascript", true, "environmentId", "office")));
        assertFalse(body.containsKey("sandbox"));
        var config = new ObjectMapper().readTree(body.get("configJson").toString());
        assertEquals(7, config.path("keep").intValue());
        assertTrue(config.path("sandbox").path("javascript").booleanValue());
    }

    @Test
    void sandboxAttestationPreservesOnlyUnambiguousPlannerSelections() throws Exception {
        var result = RuntimeAgentBindingGuard.attestSandbox(request, Map.of("sandbox", Map.of("enabled", false),
                "configJson", "{\"interactivePlanner\":\"approved\"}"));
        assertEquals("approved", new ObjectMapper().readTree((String) result.get("configJson"))
                .path("interactivePlanner").textValue());
        assertThrows(ResponseStatusException.class, () -> RuntimeAgentBindingGuard.attestSandbox(request,
                Map.of("sandbox", Map.of("enabled", false),
                        "configJson", "{\"interactivePlanner\":\"first\",\"interactivePlanner\":\"last\"}")));
    }

    @Test
    void acceptsFullFrontendEditorSandboxPayloadIncludingVisionEnabled() throws Exception {
        Map<String, Object> editorSandbox = new LinkedHashMap<>();
        editorSandbox.put("enabled", true);
        editorSandbox.put("environmentId", "");
        editorSandbox.put("python", false);
        editorSandbox.put("javascript", false);
        editorSandbox.put("visionEnabled", true);
        editorSandbox.put("readFiles", true);
        editorSandbox.put("writeFiles", true);
        editorSandbox.put("reuseFiles", false);

        var result = RuntimeAgentBindingGuard.attestSandbox(request, Map.of("sandbox", editorSandbox));
        var config = new ObjectMapper().readTree(result.get("configJson").toString());
        assertTrue(config.path("sandbox").path("enabled").booleanValue());
        assertTrue(config.path("sandbox").path("visionEnabled").booleanValue());
        assertTrue(config.path("sandbox").path("readFiles").booleanValue());
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> RuntimeAgentBindingGuard.attestSandbox(
                request, Map.of("sandbox", Map.of("enabled", true, "visionEnabled", "yes")))).getStatusCode().value());
    }

    @Test
    void invalidFlagsAndClientWorkerSelectionAreRejected() {
        for (var value : new Object[] {Map.of("enabled", "true"), Map.of("worker", "any")}) {
            assertEquals(400, assertThrows(ResponseStatusException.class, () -> RuntimeAgentBindingGuard.attestSandbox(
                    request, Map.of("sandbox", value))).getStatusCode().value());
        }
    }
}
