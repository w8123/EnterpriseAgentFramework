package com.enterprise.ai.control.resources;

import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProjectResourceGrantsDynamicTest {

    @Test
    void dynamicDatabaseGrantsReplaceYamlBaselineSoRevocationsTakeEffectImmediately() {
        ProjectResourceGrants grants = new ProjectResourceGrants();
        ProjectResourceGrants.Project yaml = new ProjectResourceGrants.Project();
        yaml.setProjectId(101L);
        yaml.setWorkspaceId("ws-yaml");
        yaml.getModels().put("default", "model-yaml-1");
        yaml.getModels().put("fast", "model-yaml-fast");
        grants.getProjects().put("erp", yaml);

        // Before any dynamic save, YAML baseline is active.
        assertEquals("model-yaml-fast", grants.requireModel(101L, "erp", "fast"));

        ProjectResourceGrantStore store = mock(ProjectResourceGrantStore.class);
        ProjectResourceGrants.Project db = new ProjectResourceGrants.Project();
        db.setProjectId(101L);
        db.setWorkspaceId("ws-db");
        db.getModels().put("default", "model-db-override");
        db.getModels().put("reasoning", "model-db-r1");
        db.getKnowledge().put("manual", 88L);
        when(store.findByProject(101L, "erp")).thenReturn(Optional.of(db));
        when(store.findByProject(202L, "crm")).thenReturn(Optional.of(crmGrant()));
        grants.setDynamicStore(store);

        assertEquals("model-db-override", grants.requireModel(101L, "erp", "default"));
        assertEquals("model-db-r1", grants.requireModel(101L, "erp", "reasoning"));
        // Alias omitted from dynamic override is revoked immediately instead of leaking from YAML.
        assertThrows(ResponseStatusException.class, () -> grants.requireModel(101L, "erp", "fast"));
        assertEquals(88L, grants.require(101L, "erp").getKnowledge().get("manual"));
        assertEquals("ws-db", grants.require(101L, "erp").getWorkspaceId());

        // Dynamic-only project (absent from YAML) works without restart.
        assertEquals("model-crm", grants.requireModel(202L, "crm", "chat"));

        // Mismatched projectId fails closed.
        assertThrows(ResponseStatusException.class, () -> grants.requireModel(999L, "erp", "default"));
    }

    @Test
    void storePersistsAndRejectsCrossProjectIdHijack() {
        ControlProjectResourceGrantMapper mapper = mock(ControlProjectResourceGrantMapper.class);
        ProjectResourceGrantStore store = new ProjectResourceGrantStore(mapper, new ObjectMapper());

        ProjectResourceGrants.Project saved = store.upsert(
                50L, "oa", "ws-oa",
                Map.of("chat", "m-1"),
                Map.of("readonly", "ANALYZE_READONLY"),
                Map.of("kb", 7L),
                "admin");

        assertEquals(50L, saved.getProjectId());
        assertEquals("m-1", saved.getModels().get("chat"));
        assertEquals("ANALYZE_READONLY", saved.getExecutors().get("readonly"));
        assertEquals(7L, saved.getKnowledge().get("kb"));

        ControlProjectResourceGrantEntity foreign = new ControlProjectResourceGrantEntity();
        foreign.setProjectId(50L);
        foreign.setProjectCode("oa");
        when(mapper.selectById(50L)).thenReturn(foreign);
        assertThrows(IllegalArgumentException.class, () -> store.upsert(
                50L, "other-project", null, Map.of("chat", "m-2"), Map.of(), Map.of(), "attacker"));
    }

    @Test
    void adminControllerVerifiesCanonicalProjectIdAgainstCapabilityService() {
        PlatformRequestAuthorization auth = mock(PlatformRequestAuthorization.class);
        PlatformAuthenticatedSession session = mock(PlatformAuthenticatedSession.class);
        when(auth.requireResourcePermission(any(HttpServletRequest.class), any(), eq("PROJECT"), any(), eq("erp")))
                .thenReturn(session);
        ProjectResourceGrants grants = new ProjectResourceGrants();
        ProjectResourceGrantStore store = mock(ProjectResourceGrantStore.class);
        PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);
        CapabilityProjectOnboardingClient capability = mock(CapabilityProjectOnboardingClient.class);
        when(capability.getProjectByCode("erp")).thenReturn(Map.of("id", 101L, "projectCode", "erp"));

        ProjectResourceGrantsAdminController controller =
                new ProjectResourceGrantsAdminController(auth, grants, store, audit);
        controller.setCapabilityProjectClient(capability);

        var mismatchedBody = new ProjectResourceGrantsAdminController.UpsertGrantRequest(
                999L, "ws-1", Map.of("chat", "m-1"), Map.of(), Map.of());
        ResponseStatusException rejected = assertThrows(ResponseStatusException.class,
                () -> controller.upsert(new MockHttpServletRequest(), "erp", mismatchedBody));
        assertEquals(400, rejected.getStatusCode().value());
    }

    private static ProjectResourceGrants.Project crmGrant() {
        ProjectResourceGrants.Project p = new ProjectResourceGrants.Project();
        p.setProjectId(202L);
        p.getModels().put("chat", "model-crm");
        return p;
    }
}
