package com.enterprise.ai.control.compat;

import com.enterprise.ai.control.client.capability.CapabilityProxyClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.control.knowledge.CapabilityProjectRequestVerificationGateway;
import com.enterprise.ai.control.resources.SdkWorkflowResourceBindings;
import com.enterprise.ai.control.resources.ProjectWorkflowResourceResolver;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RegistryOperationsCompatibilityControllerTest {
    private SdkWorkflowResourceBindings bindings() {
        return new SdkWorkflowResourceBindings(new ObjectMapper(), mock(ProjectWorkflowResourceResolver.class));
    }

    @Test
    void deniesClientSuppliedKnowledgePinsAndKnowledgeWriteNodes() {
        var project = new CapabilityProjectRequestVerificationGateway.VerifiedProject(7L, "orders", 3L, "hash");
        String forged = "{\"graphs\":[{\"graphSpec\":{\"nodes\":[{\"type\":\"KNOWLEDGE_RETRIEVAL\","
                + "\"config\":{\"knowledgeConfig\":{\"sdkKnowledgeBindings\":[]}}}]}}]}";
        String write = "{\"graphs\":[{\"graphSpec\":{\"nodes\":[{\"type\":\"KNOWLEDGE_WRITE\"}]}}]}";
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> bindings()
                .resolve(project, forged.getBytes(StandardCharsets.UTF_8))).getStatusCode().value());
        assertEquals(403, assertThrows(ResponseStatusException.class, () -> bindings()
                .resolve(project, write.getBytes(StandardCharsets.UTF_8))).getStatusCode().value());
    }

    @Test
    void requiresResourceGrantsForClassifierAndExtractorModelFallbacks() throws Exception {
        var project = new CapabilityProjectRequestVerificationGateway.VerifiedProject(7L, "orders", 3L, "hash");
        var json = new ObjectMapper();
        var resources = mock(ProjectWorkflowResourceResolver.class);
        when(resources.modelBinding(project, "chat")).thenReturn(com.enterprise.ai.common.resources.SdkResourceBinding.model("chat", "llm-1"));
        var binder = new SdkWorkflowResourceBindings(json, resources);
        var body = json.readTree("""
                {"graphs":[{"modelInstanceId":"chat","graphSpec":{"nodes":[
                  {"type":"INTENT_CLASSIFIER","config":{"classifierConfig":{"strategy":"HYBRID"}}},
                  {"type":"PARAMETER_EXTRACT","config":{"parameterConfig":{"mode":"LLM"}}},
                  {"type":"PARAMETER_EXTRACT","config":{"mode":"expression"}}]}}]}
                """);
        var bound = json.readTree(binder.resolve(project, json.writeValueAsBytes(body))).at("/graphs/0/graphSpec/nodes");
        assertEquals("llm-1", bound.at("/0/config/modelInstanceId").asText());
        assertEquals("chat", bound.at("/1/config/sdkResourceAccess/bindings/0/alias").asText());
        assertEquals(true, bound.at("/2/config/sdkResourceAccess").isMissingNode());
        ((com.fasterxml.jackson.databind.node.ObjectNode) body.at("/graphs/0")).remove("modelInstanceId");
        assertThrows(ResponseStatusException.class, () -> binder.resolve(project, json.writeValueAsBytes(body)));
    }

    @Test
    void requiresExactSignedBytesBeforeForwardingHostRunMetadata() {
        var verifier = mock(CapabilityProjectRequestVerificationGateway.class);
        var runtime = mock(RuntimeProxyClient.class);
        var signer = mock(InternalServiceAuthSigner.class);
        var controller = new RegistryOperationsCompatibilityController(mock(CapabilityProxyClient.class), runtime,
                verifier, signer, bindings());
        var request = new MockHttpServletRequest("POST", "/api/registry/projects/orders/workflow-run-events");
        var body = "{\"state\":\"STARTED\"}".getBytes(StandardCharsets.UTF_8);
        assertEquals(401, assertThrows(ResponseStatusException.class, () -> controller
                .recordWorkflowEvent(request, "orders", body)).getStatusCode().value());
        verifyNoInteractions(verifier, runtime, signer);
    }

    @Test
    void keepsSdkRegistryOperationRouteShapeOnControlService() throws Exception {
        RequestMapping controllerMapping =
                RegistryOperationsCompatibilityController.class.getAnnotation(RequestMapping.class);
        Method heartbeat = RegistryOperationsCompatibilityController.class
                .getDeclaredMethod("heartbeat", String.class, String.class, String.class,
                        String.class, String.class, Map.class);
        Method offline = RegistryOperationsCompatibilityController.class
                .getDeclaredMethod("offline", String.class, String.class, String.class,
                        String.class, String.class, Map.class);
        Method syncCapabilities = RegistryOperationsCompatibilityController.class
                .getDeclaredMethod("syncCapabilities", String.class, String.class, String.class,
                        String.class, String.class, Map.class);
        Method syncAgentGraphs = RegistryOperationsCompatibilityController.class
                .getDeclaredMethod("syncAgentGraphs", jakarta.servlet.http.HttpServletRequest.class, String.class,
                        String.class, String.class, String.class, String.class, String.class, byte[].class);

        assertArrayEquals(new String[] {"/api/registry"}, controllerMapping.value());
        assertArrayEquals(new String[] {"/projects/{projectCode}/instances/heartbeat"},
                heartbeat.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/projects/{projectCode}/instances/offline"},
                offline.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/projects/{projectCode}/capabilities/sync"},
                syncCapabilities.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/projects/{projectCode}/agent-graphs/sync"},
                syncAgentGraphs.getAnnotation(PostMapping.class).value());
    }

    @Test
    void delegatesSdkRegistryOperationsToCapabilityService() {
        CapabilityProxyClient capabilityProxyClient = mock(CapabilityProxyClient.class);
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        RegistryOperationsCompatibilityController controller =
                new RegistryOperationsCompatibilityController(capabilityProxyClient, runtimeProxyClient,
                        mock(CapabilityProjectRequestVerificationGateway.class), mock(InternalServiceAuthSigner.class), bindings());
        Map<String, Object> request = Map.of("syncId", "sync-1");
        ResponseEntity<Object> delegated = ResponseEntity.ok(Map.of("syncId", "sync-1"));

        when(capabilityProxyClient.heartbeat(
                "orders", "key", "123", "nonce", "signature", request)).thenReturn(delegated);
        ResponseEntity<Object> noContent = ResponseEntity.noContent().build();
        when(capabilityProxyClient.offline(
                "orders", "key", "123", "nonce", "signature", request)).thenReturn(noContent);
        when(capabilityProxyClient.offline(
                "orders", "key", "123", "nonce", "signature", Map.of())).thenReturn(noContent);
        when(capabilityProxyClient.syncCapabilities(
                "orders", "key", "123", "nonce", "signature", request)).thenReturn(delegated);

        assertEquals(delegated, controller.heartbeat(
                "orders", "key", "123", "nonce", "signature", request));
        assertEquals(noContent, controller.offline(
                "orders", "key", "123", "nonce", "signature", request));
        assertEquals(noContent, controller.offline(
                "orders", "key", "123", "nonce", "signature", null));
        assertEquals(delegated, controller.syncCapabilities(
                "orders", "key", "123", "nonce", "signature", request));

        verify(capabilityProxyClient).heartbeat(
                "orders", "key", "123", "nonce", "signature", request);
        verify(capabilityProxyClient).offline(
                "orders", "key", "123", "nonce", "signature", request);
        verify(capabilityProxyClient).offline(
                "orders", "key", "123", "nonce", "signature", Map.of());
        verify(capabilityProxyClient).syncCapabilities(
                "orders", "key", "123", "nonce", "signature", request);
    }

    @Test
    void forwardsAgentGraphSyncOnlyAfterProjectSignatureVerification() {
        CapabilityProxyClient capabilityProxyClient = mock(CapabilityProxyClient.class);
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        CapabilityProjectRequestVerificationGateway verifier = mock(CapabilityProjectRequestVerificationGateway.class);
        InternalServiceAuthSigner signer = mock(InternalServiceAuthSigner.class);
        RegistryOperationsCompatibilityController controller =
                new RegistryOperationsCompatibilityController(capabilityProxyClient, runtimeProxyClient, verifier, signer, bindings());
        byte[] body = "{\"graphs\":[]}".getBytes(StandardCharsets.UTF_8);
        String digest = InternalServiceHmac.bodySha256Hex(body);
        MockHttpServletRequest servletRequest =
                new MockHttpServletRequest("POST", "/api/registry/projects/orders/agent-graphs/sync");
        ResponseEntity<Object> delegated = ResponseEntity.ok(Map.of("syncId", "sync-1"));
        Map<String, String> internalHeaders = Map.of("X-Internal", "signed");

        when(verifier.verify(any())).thenReturn(
                new CapabilityProjectRequestVerificationGateway.VerifiedProject(7L, "orders", 3L, "hash"));
        when(signer.sign(eq("POST"), eq("/api/registry/projects/orders/agent-graphs/sync"),
                eq(InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL), eq("orders"),
                eq("credential:3"), eq(body))).thenReturn(internalHeaders);
        when(runtimeProxyClient.syncAgentGraphs("orders", internalHeaders, body)).thenReturn(delegated);

        assertEquals(delegated, controller.syncAgentGraphs(servletRequest, "orders",
                "key", "123", "nonce", digest, "signature", body));

        ArgumentCaptor<CapabilityProjectRequestVerificationGateway.ProjectRequest> captor =
                ArgumentCaptor.forClass(CapabilityProjectRequestVerificationGateway.ProjectRequest.class);
        verify(verifier).verify(captor.capture());
        assertEquals("/api/registry/projects/orders/agent-graphs/sync", captor.getValue().path());
        assertEquals(digest, captor.getValue().bodySha256());
    }

    @Test
    void rejectsAgentGraphSyncWhoseBodyDoesNotMatchTheSignedDigest() {
        RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
        CapabilityProjectRequestVerificationGateway verifier = mock(CapabilityProjectRequestVerificationGateway.class);
        RegistryOperationsCompatibilityController controller = new RegistryOperationsCompatibilityController(
                mock(CapabilityProxyClient.class), runtimeProxyClient, verifier, mock(InternalServiceAuthSigner.class), bindings());
        byte[] body = "{\"graphs\":[]}".getBytes(StandardCharsets.UTF_8);

        ResponseStatusException rejected = assertThrows(ResponseStatusException.class, () ->
                controller.syncAgentGraphs(new MockHttpServletRequest("POST", "/api/registry/projects/orders/agent-graphs/sync"),
                        "orders", "key", "123", "nonce", InternalServiceHmac.bodySha256Hex(new byte[0]), "signature", body));

        assertEquals(401, rejected.getStatusCode().value());
        verifyNoInteractions(verifier, runtimeProxyClient);
    }

    @Test
    void sdkGraphResourcesAreResolvedOnlyAfterSignatureVerificationAndBeforeInternalSigning() throws Exception {
        var project = new CapabilityProjectRequestVerificationGateway.VerifiedProject(7L, "orders", 3L, "hash");
        var verifier = mock(CapabilityProjectRequestVerificationGateway.class);
        var resources = mock(ProjectWorkflowResourceResolver.class);
        var runtime = mock(RuntimeProxyClient.class);
        var signer = mock(InternalServiceAuthSigner.class);
        var json = new ObjectMapper();
        var controller = new RegistryOperationsCompatibilityController(mock(CapabilityProxyClient.class), runtime, verifier, signer,
                new SdkWorkflowResourceBindings(json, resources));
        String path = "/api/registry/projects/orders/agent-graphs/sync";
        byte[] source = """
                {"graphs":[{"graphSpec":{"nodes":[{"type":"LLM","config":{"modelInstanceId":"chat"}},
                {"type":"KNOWLEDGE_RETRIEVAL","config":{"knowledgeConfig":{"knowledgeBaseCodes":["policy"]}}}]}}]}
                """.getBytes(StandardCharsets.UTF_8);
        when(verifier.verify(any())).thenReturn(project);
        when(resources.modelBinding(project, "chat")).thenReturn(com.enterprise.ai.common.resources.SdkResourceBinding.model("chat", "llm-1"));
        var policy = new com.enterprise.ai.common.knowledge.ProjectKnowledgeBinding(42, "policy-v2", "orders", null);
        when(resources.knowledge(project, "policy")).thenReturn(policy);
        when(resources.knowledgeBinding(project, "policy", policy)).thenReturn(com.enterprise.ai.common.resources.SdkResourceBinding.knowledge("policy", 42, null));
        controller.syncAgentGraphs(new MockHttpServletRequest("POST", path), "orders", "key", "123", "nonce",
                InternalServiceHmac.bodySha256Hex(source), "signature", source);
        var bytes = ArgumentCaptor.forClass(byte[].class);
        verify(signer).sign(eq("POST"), eq(path), eq(InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL),
                eq("orders"), eq("credential:3"), bytes.capture());
        var graph = json.readTree(bytes.getValue()).at("/graphs/0/graphSpec");
        assertEquals("llm-1", graph.at("/nodes/0/config/modelInstanceId").asText());
        assertEquals("policy-v2", graph.at("/nodes/1/config/knowledgeConfig/knowledgeBaseCodes/0").asText());
        assertEquals(42, graph.at("/nodes/1/config/knowledgeConfig/sdkKnowledgeBindings/0/baseId").asInt());
        assertEquals("chat", graph.at("/nodes/0/config/sdkResourceAccess/bindings/0/alias").asText());
        assertEquals("42", graph.at("/nodes/1/config/sdkResourceAccess/bindings/0/target").asText());
        assertEquals(7L, graph.at("/nodes/1/config/sdkResourceAccess/projectId").asLong());
    }

    @Test
    void explicitNullTopLevelModelDoesNotClobberNestedClassifierModelAlias() throws Exception {
        var project = new CapabilityProjectRequestVerificationGateway.VerifiedProject(7L, "orders", 3L, "hash");
        var resources = mock(ProjectWorkflowResourceResolver.class);
        var json = new ObjectMapper();
        var bindings = new SdkWorkflowResourceBindings(json, resources);
        when(resources.modelBinding(project, "classifier-alias"))
                .thenReturn(com.enterprise.ai.common.resources.SdkResourceBinding.model("classifier-alias", "llm-cls-1"));
        byte[] source = """
                {"graphs":[{"graphSpec":{"nodes":[{"id":"cls","type":"INTENT_CLASSIFIER",
                "config":{"modelInstanceId":null,"strategy":null,"classifierConfig":{"modelInstanceId":"classifier-alias","strategy":"LLM"}}}]}}]}
                """.getBytes(StandardCharsets.UTF_8);
        byte[] resolved = bindings.resolve(project, source);
        var node = json.readTree(resolved).at("/graphs/0/graphSpec/nodes/0/config");
        assertEquals("llm-cls-1", node.path("modelInstanceId").asText());
        assertEquals("classifier-alias", node.at("/sdkResourceAccess/bindings/0/alias").asText());
    }

}
