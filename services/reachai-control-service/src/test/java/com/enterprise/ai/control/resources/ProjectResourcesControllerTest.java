package com.enterprise.ai.control.resources;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.common.internalauth.ProjectRequestAuthHeaders;
import com.enterprise.ai.control.client.model.ControlModelChatClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.knowledge.CapabilityProjectRequestVerificationGateway;
import com.enterprise.ai.control.knowledge.KnowledgeBizIndexGateway;
import com.enterprise.ai.control.resources.ProjectResourceGrants.KnowledgeGrant;
import com.enterprise.ai.control.resources.ProjectResourceGrants.ModelGrant;
import com.enterprise.ai.control.store.ControlProjectStoreService;
import com.enterprise.ai.reach.sdk.auth.ReachAiProjectRequestSigner;
import com.enterprise.ai.reach.sdk.auth.ReachAiSigner;
import com.enterprise.ai.reach.sdk.client.ReachAiClientConfig;
import com.enterprise.ai.reach.sdk.client.ReachAiResources;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class ProjectResourcesControllerTest {
    private final CapabilityProjectRequestVerificationGateway auth = mock(CapabilityProjectRequestVerificationGateway.class);
    private final ControlModelChatClient models = mock(ControlModelChatClient.class);
    private final KnowledgeBizIndexGateway knowledge = mock(KnowledgeBizIndexGateway.class);
    private final ProjectResourceGrants grants = new ProjectResourceGrants();
    private final ObjectMapper json = new ObjectMapper();
    private final ProjectResourcesController controller = new ProjectResourcesController(auth, grants, models, knowledge,
            mock(PlatformAuthAuditService.class), json);

    @Test
    void javaClientReachesThePublicMvcRouteUsingItsRealSignedRequest() {
        grant(7);
        when(auth.verify(any())).thenAnswer(invocation -> {
            CapabilityProjectRequestVerificationGateway.ProjectRequest r = invocation.getArgument(0);
            assertEquals("key", r.appKey());
            String canonical = ReachAiProjectRequestSigner.canonical(r.method(), r.path(), r.projectCode(),
                    r.appKey(), r.timestamp(), r.nonce(), r.bodySha256());
            assertEquals(ReachAiSigner.sign("secret", canonical), r.signature());
            return new CapabilityProjectRequestVerificationGateway.VerifiedProject(7L, "orders", 31);
        });
        when(models.generateForProject(new ControlModelChatClient.ProjectGeneration("orders", "instance-1", "订单", "text", "llm")))
                .thenReturn(ApiResult.ok(new ControlModelChatClient.ChatResponse("完成", "model", "provider")));
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        var config = ReachAiClientConfig.builder().endpoint("http://control.invalid").projectCode("orders")
                .appKey("key").appSecret("secret").build();
        var client = new ReachAiResources(() -> config, (url, headers, body) -> {
            var req = post(URI.create(url).getPath()).contentType("application/json").content(body);
            headers.forEach(req::header);
            try {
                var response = mvc.perform(req).andReturn().getResponse();
                assertEquals(200, response.getStatus());
                return response.getContentAsString(StandardCharsets.UTF_8);
            } catch (Exception failed) {
                throw new IOException(failed);
            }
        });
        assertEquals("完成", client.generate("llm", "订单"));
    }

    @Test
    void projectMediaFilesRequireTheSameLiveGrantAndCapabilitiesExcludeOtherProjects(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        grant(7);
        identity(7);
        var catalog = mock(com.enterprise.ai.control.client.model.ControlModelCatalogClient.class);
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "catalog", catalog);
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "mediaFiles", new ProjectMediaFiles(root.toString()));
        var project = grants.getProjects().get("orders");
        project.setModels(Map.of("scan", direct("m1"), "other", direct("m2"),
                "private", new ModelGrant("m1", true, false)));
        when(catalog.list(null,null,null)).thenReturn(org.springframework.http.ResponseEntity.ok(Map.of(
                "code",200,"data",java.util.List.of(
                        Map.of("id","m1","projectCode","orders","modelType","OCR","status","ACTIVE","apiKey","secret",
                                "capabilities",java.util.List.of("ocr"),"capabilitySources",Map.of("ocr","MANUAL"),
                                "capabilityTests",Map.of("ocr","OK"),"capabilityTestTimes",Map.of("ocr",12345L)),
                        Map.of("id","m2","projectCode","other","modelType","OCR","status","ACTIVE")))));
        var caps = controller.capabilities(signed("model/capabilities",bytes("{}")),"orders").getBody().getData();
        assertEquals(1,caps.size());
        assertEquals("scan",caps.get(0).path("alias").asText());
        assertFalse(caps.toString().contains("secret"));
        assertEquals("ocr",caps.get(0).path("capabilities").get(0).asText());
        assertEquals("MANUAL",caps.get(0).path("capabilitySources").path("ocr").asText());
        assertEquals(12345L,caps.get(0).path("capabilityTestTimes").path("ocr").asLong());
        byte[] upload = bytes("{\"alias\":\"scan\",\"data\":\"AQIDBA==\",\"mimeType\":\"image/png\"}");
        var ref = controller.uploadMedia(signed("model/files",upload),"orders").getBody().getData().get("fileRef").textValue();
        byte[] body = json.writeValueAsBytes(Map.of("alias","scan","operation","OCR","fileRef",ref));
        when(models.mediaForProject(anyMap())).thenAnswer(call -> {
            Map<String,Object> payload = call.getArgument(0);
            assertEquals("orders",payload.get("projectCode"));
            assertEquals("m1",payload.get("modelInstanceId"));
            assertEquals("AQIDBA==",json.valueToTree(payload.get("input")).path("data").asText());
            return ApiResult.ok(json.createObjectNode().put("text","ok"));
        });
        assertEquals("ok",controller.media(signed("model/media",body),"orders").getBody().getData().get("text").asText());
        project.setModels(Map.of("scan", new ModelGrant("m1", true, false)));
        forbidden(() -> controller.media(signed("model/media", body), "orders"));
        project.setModels(Map.of("scan", direct("m3")));
        assertEquals(403,assertThrows(ResponseStatusException.class,
                () -> controller.media(signed("model/media",body),"orders")).getStatusCode().value());
        project.setModels(Map.of());
        assertEquals(403,assertThrows(ResponseStatusException.class,
                () -> controller.media(signed("model/media",body),"orders")).getStatusCode().value());
        verify(models,times(1)).mediaForProject(anyMap());
    }

    @Test
    void definitionsAloneDoNotExposeAliasesOrPermitAnyDirectOperation() throws Exception {
        grant(7);
        identity(7);
        var project = grants.getProjects().get("orders");
        project.setModels(Map.of("llm", new ModelGrant("instance-1", true, false)));
        project.setKnowledge(Map.of("kb", new KnowledgeGrant(42L, true, false)));
        assertTrue(controller.capabilities(signed("model/capabilities", bytes("{}")), "orders")
                .getBody().getData().isEmpty());
        forbidden(() -> controller.capabilities(signed("model/capabilities", bytes("{\"alias\":\"llm\"}")), "orders"));
        forbidden(() -> controller.uploadMedia(signed("model/files",
                bytes("{\"alias\":\"llm\",\"mimeType\":\"image/png\",\"data\":\"AQIDBA==\"}")), "orders"));
        forbidden(() -> controller.media(signed("model/media",
                bytes("{\"alias\":\"llm\",\"operation\":\"TTS\",\"text\":\"speak\"}")), "orders"));
        forbidden(() -> controller.generate(signed("model/generate",
                bytes("{\"alias\":\"llm\",\"format\":\"text\",\"prompt\":\"test\"}")), "orders"));
        byte[] chat = bytes("{\"alias\":\"llm\",\"prompt\":\"test\"}");
        forbidden(() -> controller.chat(signed("model/chat", chat), "orders"));
        forbidden(() -> controller.chatStream(signed("model/chat/stream", chat), "orders"));
        forbidden(() -> controller.embed(signed("model/embed",
                bytes("{\"alias\":\"llm\",\"texts\":[\"test\"]}")), "orders"));
        forbidden(() -> controller.rerank(signed("model/rerank",
                bytes("{\"alias\":\"llm\",\"query\":\"x\",\"documents\":[\"test\"]}")), "orders"));
        forbidden(() -> controller.search(signed("knowledge/search",
                bytes("{\"alias\":\"kb\",\"query\":\"x\",\"topK\":1}")), "orders"));
        verifyNoInteractions(knowledge, models);
    }

    @Test
    void storeReadsAndDeletesRequireTheVerifiedNumericProjectAndMatchingCode() throws Exception {
        var store = mock(ControlProjectStoreService.class);
        controller.setProjectStore(store);
        var item = bytes("{\"namespace\":[\"orders\"],\"key\":\"k\"}");
        for (var project : List.of(
                new CapabilityProjectRequestVerificationGateway.VerifiedProject(null, "orders", 31),
                new CapabilityProjectRequestVerificationGateway.VerifiedProject(0L, "orders", 31),
                new CapabilityProjectRequestVerificationGateway.VerifiedProject(7L, "other", 31))) {
            when(auth.verify(any())).thenReturn(project);
            forbidden(() -> controller.storeGet(signed("store/get", item), "orders"));
            forbidden(() -> controller.storeDelete(signed("store/delete", item), "orders"));
            forbidden(() -> controller.storeSearch(signed("store/search", bytes("{}")), "orders"));
            forbidden(() -> controller.storeNamespaces(signed("store/namespaces", bytes("{}")), "orders"));
            forbidden(() -> controller.storePut(signed("store/put", item), "orders"));
        }
        verifyNoInteractions(store);
        identity(7);
        controller.storeGet(signed("store/get", item), "orders");
        controller.storeDelete(signed("store/delete", item), "orders");
        controller.storeNamespaces(signed("store/namespaces", bytes("{}")), "orders");
        verify(store).getItem(7L, "orders", List.of("orders"), "k");
        verify(store).deleteItem(7L, "orders", List.of("orders"), "k");
        verify(store).listNamespaces(7L, "orders", null, null, null);
    }

    @Test
    void fallbackAndStoreEmbeddingRequireDirectPermissionOnEachAlias() throws Exception {
        grant(7);
        identity(7);
        var project = grants.getProjects().get("orders");
        project.setModels(Map.of("llm", direct("instance-1"), "private", new ModelGrant("instance-1", true, false)));
        var store = mock(ControlProjectStoreService.class);
        controller.setProjectStore(store);
        byte[] chat = bytes("{\"alias\":\"llm\",\"prompt\":\"test\",\"fallbackAliases\":[\"private\"]}");
        forbidden(() -> controller.chat(signed("model/chat", chat), "orders"));
        forbidden(() -> controller.chatStream(signed("model/chat/stream", chat), "orders"));
        forbidden(() -> controller.media(signed("model/media", bytes("""
                {"alias":"llm","operation":"TTS","text":"test","fallbackAliases":["private"]}
                """)), "orders"));
        byte[] put = bytes("""
                {"namespace":["orders"],"key":"key","value":{},"indexText":"order","embeddingAlias":"private"}
                """);
        byte[] search = bytes("{\"query\":\"order\",\"embeddingAlias\":\"private\"}");
        forbidden(() -> controller.storePut(signed("store/put", put), "orders"));
        forbidden(() -> controller.storeSearch(signed("store/search", search), "orders"));
        verifyNoInteractions(models, store);

        project.setModels(Map.of("private", new ModelGrant("instance-1", true, true)));
        var request = new ControlModelChatClient.ProjectEmbeddingRequest("orders", "instance-1", List.of("order"), null, "private", null);
        var vector = List.of(0.25f, 0.75f);
        when(models.embedForProject(request)).thenReturn(ApiResult.ok(
                new ControlModelChatClient.ProjectEmbeddingResponse("model", "local", 2, List.of(vector))));
        controller.storePut(signed("store/put", put), "orders");
        controller.storeSearch(signed("store/search", search), "orders");
        verify(models, times(2)).embedForProject(request);
        verify(store).putItem(argThat(command -> command.projectId() == 7L && "orders".equals(command.projectCode())
                && vector.equals(command.embedding())), eq("project:orders"));
        verify(store).searchItems(argThat(command -> command.projectId() == 7L && "orders".equals(command.projectCode())
                && vector.equals(command.queryEmbedding())));
    }

    @Test
    void unauthorizedRequestsAndProjectsCannotReachResourceOwners() {
        byte[] body = bytes("{\"alias\":\"llm\",\"prompt\":\"test\",\"format\":\"text\"}");
        var request = signed("model/generate", body);
        request.setContent(bytes("{}"));
        assertEquals(401, assertThrows(ResponseStatusException.class,
                () -> controller.generate(request, "orders")).getStatusCode().value());
        verifyNoInteractions(auth);
        identity(8);
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> controller.generate(signed("model/generate", body), "orders")).getStatusCode().value());
        grant(7);
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> controller.generate(signed("model/generate", body), "orders")).getStatusCode().value());
        identity(7);
        byte[] spoof = bytes("{\"alias\":\"kb\",\"topK\":1,\"query\":\"x\",\"userId\":\"admin\"}");
        assertEquals(400, assertThrows(ResponseStatusException.class,
                () -> controller.search(signed("knowledge/search", spoof), "orders")).getStatusCode().value());
        verifyNoInteractions(knowledge, models);
    }

    @Test
    void modelAliasResolvesToApprovedIdAndOnlyAnEntireJsonObjectSucceeds() throws Exception {
        identity(7);
        grant(7);
        byte[] body = bytes("{\"alias\":\"llm\",\"prompt\":\"hello\",\"format\":\"json\"}");
        var request = signed("model/generate", body);
        var ownerRequest = new ControlModelChatClient.ProjectGeneration("orders", "instance-1", "hello", "json", "llm");
        when(models.generateForProject(ownerRequest))
                .thenReturn(ApiResult.ok(new ControlModelChatClient.ChatResponse("{\"x\":1}", "model", "provider")))
                .thenReturn(ApiResult.ok(new ControlModelChatClient.ChatResponse("{\"x\":1} {}", "model", "provider")));
        assertEquals(1, controller.generate(request, "orders").getBody().getData().get("x").asInt());
        assertEquals(502, assertThrows(ResponseStatusException.class,
                () -> controller.generate(signed("model/generate", body), "orders")).getStatusCode().value());
    }

    @Test
    void knowledgeOwnerReceivesPinnedBaseAndVerifiedProject() throws Exception {
        grant(7);
        identity(7);
        byte[] body = bytes("{\"alias\":\"kb\",\"query\":\"question\",\"topK\":2}");
        when(knowledge.searchProjectEvidence(eq(new CapabilityProjectRequestVerificationGateway.VerifiedProject(
                        7L, "orders", 31L)), any()))
                .thenAnswer(invocation -> {
                    var internal = json.readTree((byte[]) invocation.getArgument(1));
                    assertEquals(42, internal.path("baseId").intValue());
                    assertEquals("question", internal.path("query").textValue());
                    assertEquals(3, internal.size());
                    return new KnowledgeBizIndexGateway.GatewayResponse(200, "application/json", bytes("[]"));
                });
        var result = controller.search(signed("knowledge/search", body), "orders");
        assertTrue(result.getBody().getData().isArray());
        assertEquals("no-store", result.getHeaders().getCacheControl());
    }

    @Test
    void chatRejectsJsonShorthand() throws Exception {
        grant(7);
        identity(7);
        byte[] payload = bytes("""
                {"alias":"llm","responseFormat":"json","messages":[{"role":"user","content":"hello"}]}
                """);
        assertEquals(400, assertThrows(ResponseStatusException.class,
                () -> controller.chat(signed("model/chat", payload), "orders")).getStatusCode().value());
    }

    @Test
    void chatSupportsJsonSchemaValidationAndAutomaticSelfRepairRetry() throws Exception {
        grant(7);
        identity(7);
        String payload = """
                {
                  "alias": "llm",
                  "messages": [{"role": "user", "content": "抽取退款摘要"}],
                  "temperature": 0.1,
                  "jsonSchema": {
                    "type": "object",
                    "properties": {
                      "orderId": {"type": "string"},
                      "amount": {"type": "number"}
                    },
                    "required": ["orderId", "amount"]
                  },
                  "schemaRepairRetries": 1
                }
                """;
        when(models.chatForProject(any()))
                .thenReturn(ApiResult.ok(new ControlModelChatClient.ProjectChatResponse(
                        "{\"orderId\":\"ORD-1\"}", "gpt-4o", "openai",
                        new ControlModelChatClient.Usage(20, 10, 30, null), null, null, "stop")))
                .thenReturn(ApiResult.ok(new ControlModelChatClient.ProjectChatResponse(
                        "```json\n{\"orderId\":\"ORD-1\",\"amount\":88.5}\n```", "gpt-4o", "openai",
                        new ControlModelChatClient.Usage(35, 15, 50, null), null, null, "stop")));

        var resp = controller.chat(signed("model/chat", bytes(payload)), "orders");
        var data = resp.getBody().getData();
        assertEquals(1, data.path("schemaRepairAttempts").asInt());
        assertEquals("ORD-1", data.path("structuredOutput").path("orderId").asText());
        assertEquals(88.5, data.path("structuredOutput").path("amount").asDouble(), 0.001);
        assertEquals(80, data.path("usage").path("totalTokens").asInt());
        verify(models, times(2)).chatForProject(any());
    }

    @Test
    void embedRerankAndStreamEnforceGrantsAndForwardCleanPayloads() throws Exception {
        var project = new ProjectResourceGrants.Project();
        project.setProjectId(7L);
        project.setModels(Map.of("llm", direct("instance-1"), "emb", direct("emb-1"),
                "rerank", direct("rerank-1"), "backup", direct("emb-2")));
        grants.getProjects().put("orders", project);
        identity(7);

        when(models.embedForProject(new ControlModelChatClient.ProjectEmbeddingRequest(
                "orders", "emb-1", List.of("退货政策"), List.of("emb-2"), "emb", null)))
                .thenReturn(ApiResult.ok(new ControlModelChatClient.ProjectEmbeddingResponse(
                        "bge-m3", "local", 2, java.util.List.of(java.util.List.of(0.25f, 0.75f)))));
        var embData = controller.embed(
                signed("model/embed", bytes("{\"alias\":\"emb\",\"texts\":[\"退货政策\"],\"fallbackAliases\":[\"backup\"]}")), "orders")
                .getBody().getData();
        assertEquals(2, embData.path("dimension").asInt());
        assertEquals(0.25, embData.path("embeddings").get(0).get(0).asDouble(), 0.001);

        when(models.rerankForProject(new ControlModelChatClient.ProjectRerankRequest(
                "orders", "rerank-1", "退款", java.util.List.of("文档A", "文档B"), 1,null,"rerank",null)))
                .thenReturn(ApiResult.ok(new ControlModelChatClient.ProjectRerankResponse(
                        "bge-reranker", "local",
                        java.util.List.of(new ControlModelChatClient.RerankItem(1, 0.92f, "文档B")))));
        var rrData = controller.rerank(
                signed("model/rerank", bytes("{\"alias\":\"rerank\",\"query\":\"退款\",\"documents\":[\"文档A\",\"文档B\"],\"topN\":1}")),
                "orders").getBody().getData();
        assertEquals("文档B", rrData.path("results").get(0).path("document").asText());

        ControlProjectModelStreamProxy streamProxy = mock(ControlProjectModelStreamProxy.class);
        doAnswer(inv -> {
            java.io.OutputStream out = inv.getArgument(1);
            ControlProjectModelStreamProxy.writeSseEvent(out, "content.delta", "{\"type\":\"content.delta\",\"text\":\"你好\"}");
            ControlProjectModelStreamProxy.writeSseEvent(out, "completed", "{\"type\":\"completed\",\"finishReason\":\"stop\"}");
            return null;
        }).when(streamProxy).streamProjectChat(any(), any());
        controller.setModelStreamProxy(streamProxy);

        var streamResp = controller.chatStream(
                signed("model/chat/stream", bytes("{\"alias\":\"llm\",\"prompt\":\"你好\"}")), "orders");
        var buffer = new java.io.ByteArrayOutputStream();
        streamResp.getBody().writeTo(buffer);
        String sse = buffer.toString(StandardCharsets.UTF_8);
        assertTrue(sse.contains("event: content.delta"));
        assertTrue(sse.contains("\"text\":\"你好\""));
    }

    private void identity(long id) {
        when(auth.verify(any())).thenReturn(new CapabilityProjectRequestVerificationGateway.VerifiedProject(
                id, "orders", 31));
    }

    private void grant(long id) {
        var project = new ProjectResourceGrants.Project();
        project.setProjectId(id);
        project.setKnowledge(Map.of("kb", new KnowledgeGrant(42L, false, true)));
        project.setModels(Map.of("llm", direct("instance-1")));
        grants.getProjects().put("orders", project);
    }

    private static ModelGrant direct(String id) {
        return new ModelGrant(id, false, true);
    }

    private static void forbidden(Executable action) {
        assertEquals(403, assertThrows(ResponseStatusException.class, action).getStatusCode().value());
    }

    private static MockHttpServletRequest signed(String operation, byte[] body) {
        var request = new MockHttpServletRequest("POST", "/api/project-resources/orders/" + operation);
        request.setContent(body);
        request.addHeader(ProjectRequestAuthHeaders.BODY_SHA256, InternalServiceHmac.bodySha256Hex(body));
        return request;
    }

    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
}
