package com.enterprise.ai.control.resources;

import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.knowledge.CapabilityProjectRequestVerificationGateway.VerifiedProject;
import com.enterprise.ai.control.resources.ProjectResourceGrants.KnowledgeGrant;
import com.enterprise.ai.control.resources.ProjectResourceGrants.ModelGrant;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import com.enterprise.ai.control.client.model.ControlModelCatalogClient;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
        yaml.getModels().put("default", new ModelGrant("model-yaml-1", true, false));
        yaml.getModels().put("fast", new ModelGrant("model-yaml-fast", true, false));
        grants.getProjects().put("erp", yaml);

        // Before any dynamic save, YAML baseline is active.
        assertEquals("model-yaml-fast", grants.requireDefinitionModel(101L, "erp", "fast"));

        ProjectResourceGrantStore store = mock(ProjectResourceGrantStore.class);
        ProjectResourceGrants.Project db = new ProjectResourceGrants.Project();
        db.setProjectId(101L);
        db.setWorkspaceId("ws-db");
        db.getModels().put("default", new ModelGrant("model-db-override", true, false));
        db.getModels().put("reasoning", new ModelGrant("model-db-r1", true, false));
        db.getKnowledge().put("manual", new KnowledgeGrant(88L, false, true));
        when(store.findByProject(101L, "erp")).thenReturn(Optional.of(db));
        when(store.findByProject(202L, "crm")).thenReturn(Optional.of(crmGrant()));
        grants.setDynamicStore(store);

        assertEquals("model-db-override", grants.requireDefinitionModel(101L, "erp", "default"));
        assertEquals("model-db-r1", grants.requireDefinitionModel(101L, "erp", "reasoning"));
        // Alias omitted from dynamic override is revoked immediately instead of leaking from YAML.
        assertThrows(ResponseStatusException.class, () -> grants.requireDefinitionModel(101L, "erp", "fast"));
        assertEquals(88L, grants.require(101L, "erp").directKnowledge().get("manual"));
        assertEquals("ws-db", grants.require(101L, "erp").getWorkspaceId());

        // Dynamic-only project (absent from YAML) works without restart.
        assertEquals("model-crm", grants.requireDefinitionModel(202L, "crm", "chat"));

        // Mismatched projectId fails closed.
        assertThrows(ResponseStatusException.class, () -> grants.requireDefinitionModel(999L, "erp", "default"));
    }

    @Test
    void storePersistsAndRejectsCrossProjectIdHijack() {
        ControlProjectResourceGrantMapper mapper = mock(ControlProjectResourceGrantMapper.class);
        ProjectResourceGrantStore store = new ProjectResourceGrantStore(mapper, new ObjectMapper());

        ProjectResourceGrants.Project saved = store.upsert(
                50L, "oa", "ws-oa",
                Map.of("chat", new ModelGrant("m-1", false, true)),
                Map.of("readonly", "ANALYZE_READONLY"),
                Map.of("kb", new KnowledgeGrant(7L, true, false)),
                "admin");

        assertEquals(50L, saved.getProjectId());
        assertEquals("m-1", saved.directModels().get("chat"));
        assertEquals("ANALYZE_READONLY", saved.getExecutors().get("readonly"));
        assertEquals(7L, saved.definitionKnowledge().get("kb"));

        assertTrue(saved.definitionModels().isEmpty());
        assertTrue(saved.directKnowledge().isEmpty());

        ControlProjectResourceGrantEntity foreign = new ControlProjectResourceGrantEntity();
        foreign.setProjectId(50L);
        foreign.setProjectCode("oa");
        when(mapper.selectById(50L)).thenReturn(foreign);
        assertThrows(IllegalArgumentException.class, () -> store.upsert(
                50L, "other-project", null, Map.of("chat", new ModelGrant("m-2", true, false)), Map.of(), Map.of(), "attacker"));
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
        when(capability.getProjectByCode("erp")).thenReturn(Map.of("projectId", 101L, "projectCode", "erp"));

        ProjectResourceGrantsAdminController controller =
                new ProjectResourceGrantsAdminController(auth, grants, store, audit, capability, mock(ControlModelCatalogClient.class));

        var mismatchedBody = new ProjectResourceGrantsAdminController.UpsertGrantRequest(
                999L, "ws-1", Map.of("chat", new ModelGrant("m-1", false, true)), Map.of(), Map.of());
        ResponseStatusException rejected = assertThrows(ResponseStatusException.class,
                () -> controller.upsert(new MockHttpServletRequest(), "erp", mismatchedBody));
        assertEquals(400, rejected.getStatusCode().value());
        when(capability.getProjectByCode("erp")).thenReturn(Map.of("id", 999L, "projectCode", "erp"));
        assertEquals(503, assertThrows(ResponseStatusException.class,
                () -> controller.upsert(new MockHttpServletRequest(), "erp", mismatchedBody)).getStatusCode().value());
    }

    @Test
    void servicePrincipalAndDefinitionUsesAreIndependentInYamlAndDynamicOverrides() {
        var yaml = new MapConfigurationPropertySource(Map.of(
                "reachai.project-resources.projects.erp.project-id", "7",
                "reachai.project-resources.projects.erp.models.chat.instance-id", "model-a",
                "reachai.project-resources.projects.erp.models.chat.definitions", "true",
                "reachai.project-resources.projects.erp.knowledge.faq.base-id", "11",
                "reachai.project-resources.projects.erp.knowledge.faq.direct", "true"));
        var grants = new ProjectResourceGrants();
        new Binder(yaml).bind("reachai.project-resources", Bindable.ofInstance(grants));
        var project = new VerifiedProject(7L, "erp", 2L);
        assertEquals("model-a", grants.requireDefinitionModel(project, "chat"));
        assertThrows(ResponseStatusException.class, () -> grants.requireDirectModel(project, "chat"));
        assertEquals(Map.of("faq", 11L), grants.require(project).directKnowledge());
        assertTrue(grants.require(project).definitionKnowledge().isEmpty());

        var override = new ProjectResourceGrants.Project();
        override.setProjectId(7L);
        override.getModels().put("chat", new ModelGrant("model-a", false, true));
        override.getKnowledge().put("faq", new KnowledgeGrant(11L, true, false));
        var store = mock(ProjectResourceGrantStore.class);
        when(store.findByProject(7L, "erp")).thenReturn(Optional.of(override));
        grants.setDynamicStore(store);
        assertThrows(ResponseStatusException.class, () -> grants.requireDefinitionModel(project, "chat"));
        assertEquals("model-a", grants.requireDirectModel(project, "chat"));
        assertEquals(Map.of("faq", 11L), grants.require(project).definitionKnowledge());
        assertTrue(grants.require(project).directKnowledge().isEmpty());

        override.getModels().put("chat", new ModelGrant("model-a", true, true));
        assertEquals("model-a", grants.requireDirectModel(project, "chat"));
        assertEquals("model-a", grants.requireDefinitionModel(project, "chat"));
    }

    @Test
    void noUseSelectedFailsBeforeSavingAndUnscopedPayloadsAreRejected() {
        var auth = mock(PlatformRequestAuthorization.class);
        var projects = mock(CapabilityProjectOnboardingClient.class);
        when(projects.getProjectByCode("erp")).thenReturn(Map.of("projectId", 1L, "projectCode", "erp"));
        var controller = new ProjectResourceGrantsAdminController(auth, new ProjectResourceGrants(),
                mock(ProjectResourceGrantStore.class), mock(PlatformAuthAuditService.class), projects, mock(ControlModelCatalogClient.class));
        var request = new MockHttpServletRequest();
        var model = new ProjectResourceGrantsAdminController.UpsertGrantRequest(
                1L, null, Map.of("model", new ModelGrant("id", false, false)), Map.of(), Map.of());
        var knowledge = new ProjectResourceGrantsAdminController.UpsertGrantRequest(
                1L, null, Map.of(), Map.of(), Map.of("faq", new KnowledgeGrant(3L, false, false)));
        for (var body : java.util.List.of(model, knowledge)) {
            var failure = assertThrows(ResponseStatusException.class, () -> controller.upsert(request, "erp", body));
            assertEquals(400, failure.getStatusCode().value());
        }
        assertThrows(com.fasterxml.jackson.core.JsonProcessingException.class, () -> new ObjectMapper().readValue(
                """
                {"projectId":1,"models":{"model":"id"},"knowledge":{"faq":3}}
                """, ProjectResourceGrantsAdminController.UpsertGrantRequest.class));
    }

    @Test
    void modelReferencesExposeOnlyActiveUsesOfTheEffectiveAlias() {
        var grants = new ProjectResourceGrants();
        grants.getProjects().put("crm", crmGrant());
        var dynamic = crmGrant();
        dynamic.getModels().put("chat", new ModelGrant("model-crm", false, true));
        var store = mock(ProjectResourceGrantStore.class);
        when(store.allDynamicGrants()).thenReturn(Map.of("crm", dynamic));
        var controller = new ProjectResourceGrantsAdminController(mock(PlatformRequestAuthorization.class),
                grants, store, mock(PlatformAuthAuditService.class), mock(CapabilityProjectOnboardingClient.class), mock(ControlModelCatalogClient.class));
        var response = controller.modelReferences(new MockHttpServletRequest(), "model-crm");
        assertEquals(java.util.List.of(new ProjectResourceGrantsAdminController.ModelGrantReference(
                "crm", "chat", false, true)), response.getBody().getData());
    }

    private static ProjectResourceGrants.Project crmGrant() {
        ProjectResourceGrants.Project p = new ProjectResourceGrants.Project();
        p.setProjectId(202L);
        p.getModels().put("chat", new ModelGrant("model-crm", true, false));
        return p;
    }
}
