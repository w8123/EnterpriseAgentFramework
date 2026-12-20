package com.enterprise.ai.control.resources;

import com.enterprise.ai.control.knowledge.CapabilityProjectRequestVerificationGateway.VerifiedProject;
import com.enterprise.ai.control.knowledge.KnowledgeBizIndexGateway;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProjectWorkflowResourceResolverTest {
    @Test
    void actualIdsAndCodesMustBeGrantedAndOwnedBeforeTheyCanEnterASdkDraft() {
        var grants = new ProjectResourceGrants();
        var allowed = new ProjectResourceGrants.Project();
        allowed.setProjectId(7L); allowed.setWorkspaceId("sales");
        allowed.setModels(Map.of("chat", "model-1")); allowed.setKnowledge(Map.of("refund-policy", 17L));
        grants.getProjects().put("orders", allowed);
        var project = new VerifiedProject(7L, "orders", 2L, "hash");
        var models = mock(GrantedProjectModelCatalog.class);
        var knowledge = mock(KnowledgeBizIndexGateway.class);
        var resolver = new ProjectWorkflowResourceResolver(grants, models, knowledge, new ObjectMapper());
        when(models.resolveGrantedProjectModel("orders", "model-1")).thenReturn("model-1");
        assertEquals("model-1", resolver.model(project, "chat"));
        assertEquals("model-1", resolver.model(project, "model-1"));
        assertEquals("chat", resolver.modelBinding(project, "model-1").alias());
        assertThrows(ResponseStatusException.class, () -> resolver.model(project, "other"));
        when(knowledge.resolveProjectKnowledge(eq(project), any())).thenReturn(reply(17), reply(17), reply(19));
        assertEquals(17L, resolver.knowledge(project, "refund-policy").baseId());
        assertEquals("policy-v1", resolver.knowledge(project, "policy-v1").code());
        assertEquals("refund-policy", resolver.knowledgeBinding(project, "policy-v1",
                new com.enterprise.ai.common.knowledge.ProjectKnowledgeBinding(17L, "policy-v1", "orders", "sales")).alias());
        assertThrows(ResponseStatusException.class, () -> resolver.knowledge(project, "policy-v1"));
        assertThrows(ResponseStatusException.class, () -> resolver.model(new VerifiedProject(8L, "orders", 2L, "hash"), "chat"));
    }

    private static KnowledgeBizIndexGateway.GatewayResponse reply(long id) {
        String body = "{\"baseId\":" + id + ",\"code\":\"policy-v1\"}";
        return new KnowledgeBizIndexGateway.GatewayResponse(200, "application/json", body.getBytes(StandardCharsets.UTF_8));
    }
}
