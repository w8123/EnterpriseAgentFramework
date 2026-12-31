package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.control.client.runtime.RuntimeAgentExecutionInternalClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformBearerAuthService;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class A2uiNegotiationTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void acceptsOnlyTheControlMarkerForSupportedVerifiedChannelsAndCanBeDisabled() throws Exception {
        var gateway = new RuntimeTrustedAgentExecutionGateway(mock(InternalServiceAuthSigner.class), json,
                mock(RuntimeAgentStreamProxy.class), "http://localhost:18604");
        var body = new LinkedHashMap<String, Object>();
        body.put("a2uiVersion", "1.0");
        assertFalse(json.readTree(gateway.serializeEnvelope(body, "AGENT", "default", "42", null)).has("a2uiVersion"));
        for (Object value : List.of("1", "1.1", " 1.0", 1.0, true, List.of("1.0"))) {
            A2uiNegotiation.declare(body, value);
            assertTrue(body.isEmpty());
        }
        A2uiNegotiation.declare(body, "1.0");
        var signed = json.readTree(gateway.serializeEnvelope(body, "AGENT", "default", "42", null));
        assertEquals("1.0", signed.path("a2uiVersion").textValue());
        assertFalse(signed.path("body").has("a2uiVersion"));
        assertFalse(json.readTree(gateway.serializeEnvelope(body, "A2A_REMOTE_AGENT", "default", "42", null)).has("a2uiVersion"));
        ReflectionTestUtils.setField(gateway, "a2uiEnabled", false);
        assertFalse(json.readTree(gateway.serializeEnvelope(body, "AGENT", "default", "42", null)).has("a2uiVersion"));
    }

    @Test
    void disablingNewCardsKeepsOnlyVersionedSubmissionsOnTheOriginalSignedIdentity() throws Exception {
        var gateway = new RuntimeTrustedAgentExecutionGateway(mock(InternalServiceAuthSigner.class), json,
                mock(RuntimeAgentStreamProxy.class), "http://localhost:18604");
        ReflectionTestUtils.setField(gateway, "a2uiEnabled", false);
        var owner = PersonalMemoryPrincipal.business("tenant", "42", "erp");
        var body = new LinkedHashMap<String, Object>();
        body.put("projectCode", "some-other-project");
        A2uiNegotiation.declare(body, "1.0");
        assertFalse(json.readTree(gateway.serializeEnvelope(body, "EMBED_SESSION", "tenant", "42", owner))
                .has("a2uiVersion"));
        body.put("interactionId", "aui_" + "a".repeat(32));
        assertFalse(json.readTree(gateway.serializeEnvelope(body, "AGENT", "tenant", "42", null)).has("a2uiVersion"));
        body.put("uiSubmit", Map.of("action", "confirm"));
        assertFalse(json.readTree(gateway.serializeEnvelope(body, "AGENT", "tenant", "42", null)).has("a2uiVersion"));
        for (String action : List.of("submit", "cancel")) {
            body.put("uiSubmit", Map.of("action", action));
            var envelope = json.readTree(gateway.serializeEnvelope(body, "EMBED_SESSION", "tenant", "42", owner));
            assertEquals("1.0", envelope.path("a2uiVersion").textValue());
            assertEquals("erp", envelope.at("/identity/projectCode").textValue());
            assertEquals("1.0", json.readTree(gateway.serializeEnvelope(body, "AGENT", "tenant", "42", null))
                    .path("a2uiVersion").textValue());
            assertFalse(json.readTree(gateway.serializeEnvelope(body, "A2A_REMOTE_AGENT", "tenant", "42", null))
                    .has("a2uiVersion"));
        }
        assertThrows(IllegalArgumentException.class,
                () -> gateway.serializeEnvelope(body, "EMBED_SESSION", "tenant", "other", owner));
        body.put("interactionId", "aui_invalid");
        assertFalse(json.readTree(gateway.serializeEnvelope(body, "AGENT", "tenant", "42", null)).has("a2uiVersion"));
        body.put("interactionId", "aui_" + "a".repeat(32));
        body.put("a2uiVersion", "1.0");
        assertFalse(json.readTree(gateway.serializeEnvelope(body, "AGENT", "tenant", "42", null)).has("a2uiVersion"));
    }

    @Test
    void negotiatesBothConsoleTransportsWithoutTrustingMetadataOrUnsignedRequests() throws Exception {
        var auth = mock(PlatformBearerAuthService.class);
        when(auth.resolveBearerPrincipal("test")).thenReturn(Optional.of(new PlatformPrincipal(42L, "u", "User")));
        var gateway = mock(RuntimeTrustedAgentExecutionGateway.class);
        when(gateway.executionTarget("a")).thenReturn(org.springframework.http.ResponseEntity.ok(Map.of("id", "a", "projectCode", "orders")));
        var proxy = mock(RuntimeProxyClient.class);
        var controller = new RuntimeControllerFixture(proxy).stream(mock(RuntimeAgentStreamProxy.class)).execution(gateway).auth(auth).build();
        Map<String, Object> body = Map.of("agentId", "a", "a2uiVersion", "1.0",
                "metadata", Map.of("a2uiVersion", "1.0", "userId", "untrusted"));
        controller.executeAgent("test", body);
        verify(gateway).executeTrusted(argThat(b -> A2uiNegotiation.V1.equals(b.get("a2uiVersion"))
                && b.get("metadata") instanceof Map<?, ?> meta && !meta.containsKey("a2uiVersion")
                && "mapped-42".equals(meta.get("userId"))), eq("AGENT"), eq("mapped-42"));
        controller.executeAgentStream("test", body).getBody().writeTo(new ByteArrayOutputStream());
        verify(gateway).streamTrusted(argThat(b -> A2uiNegotiation.V1.equals(b.get("a2uiVersion"))),
                eq("AGENT"), eq("mapped-42"), any(), any());
        controller.executeAgent("anonymous", body);
        verify(proxy).executeAgent(argThat(b -> !b.containsKey("a2uiVersion")));
    }

    @Test
    void signsTheExactActiveInputLookupWithoutRecallingOrObservingMemory() throws Exception {
        var received = new AtomicReference<byte[]>();
        var receivedDigest = new AtomicReference<String>();
        var status = new java.util.concurrent.atomic.AtomicInteger(200);
        var errorCode = new AtomicReference<>("AGENT_INPUT_EXPIRED");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String path = RuntimeAgentExecutionInternalClient.ACTIVE_INPUT_PATH;
        server.createContext(path, exchange -> {
            received.set(exchange.getRequestBody().readAllBytes());
            receivedDigest.set(exchange.getRequestHeaders().getFirst(InternalServiceAuthHeaders.BODY_SHA256));
            byte[] response = json.writeValueAsBytes(status.get() == 200
                    ? Map.of("uiRequest", Map.of("component", "a2ui")) : Map.of("code", errorCode.get()));
            exchange.sendResponseHeaders(status.get(), response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            var signer = spy(new InternalServiceAuthSigner("a2ui-loopback-test-only"));
            var gateway = new RuntimeTrustedAgentExecutionGateway(signer, json, mock(RuntimeAgentStreamProxy.class),
                    "http://127.0.0.1:" + server.getAddress().getPort());
            var owner = PersonalMemoryPrincipal.business("tenant", "42", "erp");
            var body = new LinkedHashMap<String, Object>();
            body.put("roles", List.of("employee"));
            body.put("sessionId", "embed");
            body.put("interactionId", "aui_" + "a".repeat(32));
            assertEquals(RuntimeTrustedAgentExecutionGateway.ActiveInput.UNAVAILABLE,
                    gateway.activeEmbedInput(body, "tenant", "42", owner));
            assertNull(received.get());
            A2uiNegotiation.declare(body, "1.0");
            ReflectionTestUtils.setField(gateway, "a2uiEnabled", false);
            body.put("interactionId", "aui_invalid");
            assertEquals(RuntimeTrustedAgentExecutionGateway.ActiveInput.UNAVAILABLE,
                    gateway.activeEmbedInput(body, "tenant", "42", owner));
            assertNull(received.get());
            body.put("interactionId", "aui_" + "a".repeat(32));
            assertTrue(gateway.activeEmbedInput(body, "tenant", "42", owner).payload().containsKey("uiRequest"));
            var signed = ArgumentCaptor.forClass(byte[].class);
            verify(signer).sign(eq("POST"), eq(path), eq("EMBED_SESSION"), eq("tenant"), eq("42"), signed.capture());
            assertArrayEquals(signed.getValue(), received.get());
            assertEquals(InternalServiceHmac.bodySha256Hex(received.get()), receivedDigest.get());
            var envelope = json.readTree(received.get());
            assertEquals("1.0", envelope.path("a2uiVersion").textValue());
            assertEquals("EMBED_SESSION", envelope.at("/identity/source").textValue());
            assertEquals("tenant", envelope.at("/identity/tenantId").textValue());
            assertEquals("42", envelope.at("/identity/userId").textValue());
            assertEquals("erp", envelope.at("/identity/projectCode").textValue());
            assertFalse(envelope.has("personalMemory"));
            assertFalse(envelope.path("body").has("personalMemory"));
            assertEquals("employee", envelope.at("/identity/roles/0").textValue());
            assertFalse(envelope.path("body").has("a2uiVersion"));
            status.set(404);
            assertFalse(gateway.activeEmbedInput(body, "tenant", "42", owner).expired());
            status.set(410);
            assertTrue(gateway.activeEmbedInput(body, "tenant", "42", owner).expired());
            errorCode.set("AGENT_INPUT_RESUME_TIMEOUT");
            assertFalse(gateway.activeEmbedInput(body, "tenant", "42", owner).expired());
            assertFalse(body.containsKey("personalMemory"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void unknownCatalogFallsBackAndOnlyNamedLocalComponentsAreAdvertised() {
        var body = new LinkedHashMap<String,Object>();
        A2uiNegotiation.declare(body,"1.0",Map.of("catalogs",List.of("foreign")));
        assertTrue(body.isEmpty());
        A2uiNegotiation.declare(body,"1.0",Map.of("catalogs",List.of(A2uiNegotiation.BASIC,A2uiNegotiation.RESULTS),
                "components",List.of("team.hours","team.hours","https://foreign.invalid","name")));
        assertSame(A2uiNegotiation.V1,body.get(A2uiNegotiation.KEY));
        assertEquals(new A2uiNegotiation.PresentationOnly(List.of("team.hours"),false),body.get(A2uiNegotiation.CAPABILITIES));
        A2uiNegotiation.declare(body,"0.9",Map.of("catalogs",List.of(A2uiNegotiation.BASIC)));
        assertTrue(body.isEmpty());
    }

    @Test
    void typedInputsRequireBasicAndSignedChannelAndCanCoexistWithResultViews() throws Exception {
        var gateway = new RuntimeTrustedAgentExecutionGateway(mock(InternalServiceAuthSigner.class), json,
                mock(RuntimeAgentStreamProxy.class), "http://localhost:18604");
        var body = new LinkedHashMap<String,Object>();
        var input = A2uiNegotiation.TYPED_INPUT;
        body.put("typedInput", true);
        body.put("a2uiCapabilities", Map.of("catalogs", List.of(input)));
        assertFalse(json.readTree(gateway.serializeEnvelope(body,"AGENT","default","42", null)).has("typedInput"));
        for (var catalogs : List.of(List.of(input), List.of(A2uiNegotiation.BASIC),
                List.of(A2uiNegotiation.BASIC, input), List.of(A2uiNegotiation.BASIC,input,A2uiNegotiation.RESULTS))) {
            A2uiNegotiation.declare(body,"1.0",Map.of("catalogs", catalogs, "components",List.of("team.summary")));
            var envelope = json.readTree(gateway.serializeEnvelope(body,"AGENT","default","42", null));
            assertEquals(catalogs.contains(A2uiNegotiation.BASIC) && catalogs.contains(input),
                    envelope.path("typedInput").asBoolean());
            assertEquals(catalogs.contains(A2uiNegotiation.RESULTS),envelope.has("resultComponents"));
            assertFalse(json.readTree(gateway.serializeEnvelope(body,"A2A_REMOTE_AGENT","default","42", null)).has("typedInput"));
        }
    }

}
