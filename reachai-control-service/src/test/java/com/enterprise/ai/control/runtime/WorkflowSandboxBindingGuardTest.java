package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.agentskill.AgentSkillBindingSnapshotAssembler;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformAuthorizationService;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkflowSandboxBindingGuardTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AgentSkillBindingSnapshotAssembler catalog = mock(AgentSkillBindingSnapshotAssembler.class);
    private final PlatformAuthorizationService auth = mock(PlatformAuthorizationService.class);
    private final WorkflowSandboxBindingGuard guard = new WorkflowSandboxBindingGuard(catalog, auth, mapper);

    @Test
    void browserSnapshotIsDiscardedAndReplacedByCatalogVersion() throws Exception {
        var request = new MockHttpServletRequest();
        var session = mock(PlatformAuthenticatedSession.class);
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session);
        var catalogRow = Map.of("skillId", 3L, "skillVersionId", 4L,
                "publisher", "team", "name", "report", "version", "1.0", "visibility", "PROJECT",
                "sourceSha256", "a".repeat(64), "contentTreeSha256", "b".repeat(64),
                "packageManifestJson", "{}", "hasScripts", true);
        when(catalog.assemble(eq(request), anyMap(), eq("sales"))).thenReturn(Map.of("skills", List.of(catalogRow)));
        String graph = """
                {"nodes":[{"type":"SKILL","config":{"skillConfig":{"skillId":3,"skillVersionId":4,
                   "mode":"SCRIPT","skillSnapshot":{"publisher":"forged"}},"scriptApproved":true}}]}
                """;
        var saved = guard.guardConsoleWorkflowPayload(request, Map.of("graphSpecJson",graph,"projectCode","other"), "sales");
        var config = mapper.readTree(saved.get("graphSpecJson").toString()).at("/nodes/0/config");
        assertFalse(config.path("skillConfig").has("skillSnapshot"));
        assertEquals("team", config.at("/skillSnapshot/publisher").asText());
        assertTrue(config.at("/skillSnapshot/scriptApproved").asBoolean());
        verify(auth).requireGlobalPermission(session, "skill:script:approve");
        guard.revalidate(request, saved, "sales");
        verify(auth, times(2)).requireGlobalPermission(session, "skill:script:approve");
    }

    @Test
    void aiCodingCannotChooseWorkerOrExecuteDynamicCode() {
        for (var node : List.of(Map.of("type","CODE","config",Map.of("codeConfig",Map.of("executionMode","SANDBOX"))),
                Map.of("type","SKILL","config",Map.of("environmentId","finance")))) {
            var ex = assertThrows(ResponseStatusException.class,
                    () -> guard.guardAiCodingWorkflowPayload(Map.of("node", node), "sales"));
            assertEquals(403, ex.getStatusCode().value());
        }
        verifyNoInteractions(catalog);
    }

    @Test
    void legacyGraphIsUnchanged() {
        var graph = Map.<String,Object>of("graphSpecJson", "{ \"nodes\": [{\"type\": \"CODE\"}] }");
        assertEquals(graph, guard.guardAiCodingWorkflowPayload(graph, "sales"));
    }
}
