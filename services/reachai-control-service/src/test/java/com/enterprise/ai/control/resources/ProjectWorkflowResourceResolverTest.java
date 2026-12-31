package com.enterprise.ai.control.resources;

import com.enterprise.ai.common.knowledge.ProjectKnowledgeBinding;
import com.enterprise.ai.control.knowledge.CapabilityProjectRequestVerificationGateway.VerifiedProject;
import com.enterprise.ai.control.knowledge.KnowledgeBizIndexGateway;
import com.enterprise.ai.control.resources.ProjectResourceGrants.KnowledgeGrant;
import com.enterprise.ai.control.resources.ProjectResourceGrants.ModelGrant;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProjectWorkflowResourceResolverTest {
    private final ProjectResourceGrants grants = new ProjectResourceGrants();
    private final ProjectResourceGrants.Project allowed = new ProjectResourceGrants.Project();
    private final VerifiedProject project = new VerifiedProject(7L, "orders", 2L);
    private final GrantedProjectModelCatalog models = mock(GrantedProjectModelCatalog.class);
    private final KnowledgeBizIndexGateway knowledge = mock(KnowledgeBizIndexGateway.class);
    private final ObjectMapper json = new ObjectMapper();
    private final ProjectWorkflowResourceResolver resolver =
            new ProjectWorkflowResourceResolver(grants, models, knowledge, json);
    private final SdkWorkflowResourceBindings binder = new SdkWorkflowResourceBindings(json, resolver);

    @BeforeEach
    void grantDefinitions() {
        allowed.setProjectId(7L);
        allowed.setWorkspaceId("sales");
        allowed.getModels().put("chat", new ModelGrant("model-1", true, false));
        allowed.getKnowledge().put("refund-policy", new KnowledgeGrant(17L, true, false));
        grants.getProjects().put("orders", allowed);
    }

    @Test
    void definitionAliasesResolveToCurrentOwnerTargets() {
        when(models.resolveGrantedProjectModel("orders", "model-1")).thenReturn("model-1");
        var model = resolver.modelBinding(project, "chat");
        assertEquals("chat", model.alias());
        assertEquals("model-1", model.target());
        forbidden(() -> resolver.modelBinding(new VerifiedProject(8L, "orders", 2L), "chat"));

        when(knowledge.resolveProjectKnowledge(eq(project), any())).thenAnswer(call -> {
            var query = json.readTree((byte[]) call.getArgument(1));
            assertEquals(17L, query.path("baseId").longValue());
            assertEquals("sales", query.path("workspaceId").textValue());
            assertFalse(query.has("code"));
            return reply(17);
        }).thenReturn(reply(19));
        var resolved = resolver.knowledge(project, "refund-policy");
        assertEquals(new ProjectKnowledgeBinding(17L, "policy-v1", "orders", "sales"), resolved);
        assertEquals("refund-policy", resolver.knowledgeBinding(project, "refund-policy", resolved).alias());
        forbidden(() -> resolver.knowledge(project, "refund-policy"));
        allowed.getKnowledge().put("other", new KnowledgeGrant(17L, true, false));
        allowed.getKnowledge().put("refund-policy", new KnowledgeGrant(17L, false, true));
        forbidden(() -> resolver.knowledgeBinding(project, "refund-policy", resolved));
    }

    @Test
    void onlyDefinitionAliasesAreAcceptedEvenWhenTheTargetHasAnotherGrant() {
        allowed.getModels().put("direct", new ModelGrant("model-1", false, true));
        allowed.getKnowledge().put("direct", new KnowledgeGrant(17L, false, true));
        forbidden(() -> resolver.modelBinding(project, "direct"));
        forbidden(() -> resolver.modelBinding(project, "direct", "OCR"));
        forbidden(() -> resolver.modelBinding(project, "model-1"));
        forbidden(() -> resolver.knowledge(project, "direct"));
        forbidden(() -> resolver.knowledge(project, "policy-v1"));
        forbidden(() -> resolver.knowledgeBinding(project, "policy-v1",
                new ProjectKnowledgeBinding(17L, "policy-v1", "orders", "sales")));
        verifyNoInteractions(models, knowledge);
    }

    @Test
    void aMediaBindingCannotPopulateTheCacheForAnUnregisteredAlias() {
        allowed.getModels().put("scan", new ModelGrant("media-1", true, false));
        when(models.resolve("orders", "media-1", "OCR")).thenReturn("media-1");
        byte[] batch = """
                {"graphs":[{"graphSpec":{"nodes":[
                  {"type":"LLM","config":{"modelInstanceId":"scan","modelOperation":"OCR"}},
                  {"type":"LLM","config":{"modelInstanceId":"OCR:scan"}}
                ]}}]}
                """.getBytes(StandardCharsets.UTF_8);
        forbidden(() -> binder.resolve(project, batch));
        verify(models).resolve("orders", "media-1", "OCR");
        verifyNoMoreInteractions(models);
    }

    @Test
    void retrievalPinsAnExplicitOrDefaultRewriteModelAlongsideItsKnowledge() throws Exception {
        allowed.getModels().put("rewrite", new ModelGrant("model-2", true, false));
        when(models.resolveGrantedProjectModel("orders", "model-1")).thenReturn("model-1");
        when(models.resolveGrantedProjectModel("orders", "model-2")).thenReturn("model-2");
        when(knowledge.resolveProjectKnowledge(eq(project), any())).thenReturn(reply(17));
        byte[] batch = """
                {"graphs":[{"modelInstanceId":"chat","graphSpec":{"nodes":[
                  {"type":"KNOWLEDGE_RETRIEVAL","config":{"knowledgeBaseCodes":["refund-policy"],
                    "queryRewriteEnabled":true,"queryRewriteModelInstanceId":"rewrite"}},
                  {"type":"KNOWLEDGE_RETRIEVAL","config":{"knowledgeBaseCodes":["refund-policy"],
                    "queryRewriteEnabled":true}},
                  {"type":"KNOWLEDGE_RETRIEVAL","config":{"knowledgeBaseCodes":["refund-policy"]}}
                ]}}]}
                """.getBytes(StandardCharsets.UTF_8);
        var nodes = json.readTree(binder.resolve(project, batch)).at("/graphs/0/graphSpec/nodes");
        var first = nodes.at("/0/config");
        assertEquals("model-2", first.path("queryRewriteModelInstanceId").textValue());
        assertEquals("KNOWLEDGE", first.at("/sdkResourceAccess/bindings/0/kind").textValue());
        assertEquals("refund-policy", first.at("/sdkResourceAccess/bindings/0/alias").textValue());
        assertEquals("MODEL", first.at("/sdkResourceAccess/bindings/1/kind").textValue());
        assertEquals("rewrite", first.at("/sdkResourceAccess/bindings/1/alias").textValue());
        assertEquals("model-2", first.at("/sdkResourceAccess/bindings/1/target").textValue());
        assertEquals("model-1", nodes.at("/1/config/queryRewriteModelInstanceId").textValue());
        assertEquals("chat", nodes.at("/1/config/sdkResourceAccess/bindings/1/alias").textValue());
        assertEquals(1, nodes.at("/2/config/sdkResourceAccess/bindings").size());
        assertTrue(nodes.at("/2/config/queryRewriteModelInstanceId").isMissingNode());
    }

    @Test
    void retrievalCannotUseAnUnpinnedOrDirectOnlyRewriteModel() {
        allowed.getModels().put("private", new ModelGrant("model-1", false, true));
        when(knowledge.resolveProjectKnowledge(eq(project), any())).thenReturn(reply(17));
        String body = """
                {"graphs":[{"graphSpec":{"nodes":[{"type":"KNOWLEDGE_RETRIEVAL","config":{
                  "knowledgeBaseCodes":["refund-policy"],"queryRewriteEnabled":true,
                  "queryRewriteModelInstanceId":%s}}]}}]}
                """;
        forbidden(() -> binder.resolve(project, body.formatted("\"private\"").getBytes(StandardCharsets.UTF_8)));
        forbidden(() -> binder.resolve(project, body.formatted("\"model-1\"").getBytes(StandardCharsets.UTF_8)));
        assertEquals(400, assertThrows(ResponseStatusException.class,
                () -> binder.resolve(project, body.formatted("null").getBytes(StandardCharsets.UTF_8))).getStatusCode().value());
        verifyNoInteractions(models);
    }

    private static void forbidden(Executable action) {
        assertEquals(403, assertThrows(ResponseStatusException.class, action).getStatusCode().value());
    }

    private static KnowledgeBizIndexGateway.GatewayResponse reply(long id) {
        String body = "{\"baseId\":" + id + ",\"code\":\"policy-v1\"}";
        return new KnowledgeBizIndexGateway.GatewayResponse(200, "application/json", body.getBytes(StandardCharsets.UTF_8));
    }
}
