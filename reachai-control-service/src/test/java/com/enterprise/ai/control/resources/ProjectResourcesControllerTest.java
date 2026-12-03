package com.enterprise.ai.control.resources;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.common.internalauth.ProjectRequestAuthHeaders;
import com.enterprise.ai.control.client.model.ControlModelChatClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.knowledge.CapabilityProjectRequestVerificationGateway;
import com.enterprise.ai.control.knowledge.KnowledgeBizIndexGateway;
import com.enterprise.ai.reach.sdk.auth.ReachAiProjectRequestSigner;
import com.enterprise.ai.reach.sdk.auth.ReachAiSigner;
import com.enterprise.ai.reach.sdk.client.ReachAiClientConfig;
import com.enterprise.ai.reach.sdk.client.ReachAiResources;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.net.URI;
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
            return new CapabilityProjectRequestVerificationGateway.VerifiedProject(7L, "orders", 31, "hash");
        });
        when(models.generateForProject(new ControlModelChatClient.ProjectGeneration("orders", "instance-1", "订单", "text")))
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
        var ownerRequest = new ControlModelChatClient.ProjectGeneration("orders", "instance-1", "hello", "json");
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
                        7L, "orders", 31L, "hash")), any()))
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

    private void identity(long id) {
        when(auth.verify(any())).thenReturn(new CapabilityProjectRequestVerificationGateway.VerifiedProject(
                id, "orders", 31, "hash"));
    }

    private void grant(long id) {
        var project = new ProjectResourceGrants.Project();
        project.setProjectId(id);
        project.setKnowledge(Map.of("kb", 42L));
        project.setModels(Map.of("llm", "instance-1"));
        grants.getProjects().put("orders", project);
    }

    private static MockHttpServletRequest signed(String operation, byte[] body) {
        var request = new MockHttpServletRequest("POST", "/api/project-resources/orders/" + operation);
        request.setContent(body);
        request.addHeader(ProjectRequestAuthHeaders.BODY_SHA256, InternalServiceHmac.bodySha256Hex(body));
        return request;
    }

    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
}
