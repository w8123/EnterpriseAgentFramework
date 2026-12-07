package com.enterprise.ai.control.resources;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProjectResourceGrantsDynamicTest {

    @Test
    void dynamicDatabaseOverlayMergesOverYamlBaselineAndEnforcesProjectId() {
        ProjectResourceGrants grants = new ProjectResourceGrants();
        ProjectResourceGrants.Project yaml = new ProjectResourceGrants.Project();
        yaml.setProjectId(101L);
        yaml.setWorkspaceId("ws-yaml");
        yaml.getModels().put("default", "model-yaml-1");
        yaml.getModels().put("fast", "model-yaml-fast");
        grants.getProjects().put("erp", yaml);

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
        assertEquals("model-yaml-fast", grants.requireModel(101L, "erp", "fast"));
        assertEquals("model-db-r1", grants.requireModel(101L, "erp", "reasoning"));
        assertEquals(88L, grants.require(101L, "erp").getKnowledge().get("manual"));
        assertEquals("ws-db", grants.require(101L, "erp").getWorkspaceId());

        // Dynamic-only project (absent from YAML) works without restart.
        assertEquals("model-crm", grants.requireModel(202L, "crm", "chat"));

        // Mismatched projectId fails closed.
        assertThrows(ResponseStatusException.class, () -> grants.requireModel(999L, "erp", "default"));
    }

    @Test
    void storePersistsAndUpdatesEntityViaMapper() {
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
    }

    private static ProjectResourceGrants.Project crmGrant() {
        ProjectResourceGrants.Project p = new ProjectResourceGrants.Project();
        p.setProjectId(202L);
        p.getModels().put("chat", "model-crm");
        return p;
    }
}
