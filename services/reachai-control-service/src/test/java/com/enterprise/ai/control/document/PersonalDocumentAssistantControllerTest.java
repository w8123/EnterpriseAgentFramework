package com.enterprise.ai.control.document;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver;
import com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import java.util.Map;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PersonalDocumentAssistantControllerTest {
    private final PlatformRequestAuthorization auth = mock(PlatformRequestAuthorization.class);
    private final DocumentGateway documents = mock(DocumentGateway.class);
    private final PersonalMemoryIdentityResolver identities = mock(PersonalMemoryIdentityResolver.class);
    private final RuntimeTrustedAgentExecutionGateway runtime = mock(RuntimeTrustedAgentExecutionGateway.class);
    private final PersonalDocumentAssistantController controller =
            new PersonalDocumentAssistantController(auth, identities, documents, runtime);
    private final ObjectMapper json = new ObjectMapper();

    private MockHttpServletRequest request() throws Exception {
        var req = new MockHttpServletRequest();
        var user = new PlatformPrincipal(91L, "operator", "employee");
        when(auth.requireAuthenticated(req)).thenReturn(new PlatformAuthenticatedSession(user, "session", null, null, null, null));
        when(identities.resolveAttestedPlatformPrincipal(user, null, "default")).thenReturn(
                new PersonalMemoryIdentityResolver.PersonalMemoryPrincipal("default", "verified", 91L, "operator", null));
        req.setContent(json.writeValueAsBytes(Map.of(
                "workspace", Map.of("type", "document", "documentId", "d1", "revision", 3),
                "message", "请润色", "agentId", "other", "modelInstanceId", "unexpected",
                "roles", java.util.List.of("admin"), "userId", "other", "personalMemory", Map.of())));
        return req;
    }

    @Test void checksOwnershipAndForwardsOnlyDocumentFields() throws Exception {
        when(documents.execute(eq("PLATFORM"), eq("default"), eq("91"), eq("_personal"),
                eq(json.readTree("{\"action\":\"GET\",\"id\":\"d1\"}"))))
                .thenReturn(ResponseEntity.ok(json.readTree("{\"id\":\"d1\",\"revision\":3}")));
        when(runtime.executeDocument(anyMap(), eq("verified"))).thenReturn(ResponseEntity.ok(Map.of("success", true)));
        assertEquals(200, controller.execute(request()).getStatusCode().value());
        verify(runtime).executeDocument(argThat(body -> body.keySet().equals(Set.of("message", "workspace"))), eq("verified"));
    }

    @Test void staleOrInaccessibleDocumentNeverReachesTheModel() throws Exception {
        when(documents.execute(anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(ResponseEntity.ok(json.readTree("{\"id\":\"d1\",\"revision\":4}")))
                .thenReturn(ResponseEntity.notFound().build());
        assertEquals(409, controller.execute(request()).getStatusCode().value());
        assertEquals(404, controller.execute(request()).getStatusCode().value());
        verifyNoInteractions(runtime);
    }
}
