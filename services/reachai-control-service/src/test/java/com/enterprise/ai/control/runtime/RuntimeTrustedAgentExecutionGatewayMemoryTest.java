package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;

class RuntimeTrustedAgentExecutionGatewayMemoryTest {

    @Test
    void embedEnvelopeSignsTheVerifiedSessionRolesBesideTheBusinessBody() throws Exception {
        var mapper = new ObjectMapper();
        var gateway = new RuntimeTrustedAgentExecutionGateway(mock(InternalServiceAuthSigner.class), mapper,
                mock(RuntimeAgentStreamProxy.class), "http://localhost:18604");
        var owner = PersonalMemoryPrincipal.business("tenant-a", "42", "erp-a");
        var body = Map.<String, Object>of("roles", List.of("Customer"), "message", "hello");
        var envelope = mapper.readTree(gateway.serializeEnvelope(body, "EMBED_SESSION", "tenant-a", "42", owner));
        assertEquals("Customer", envelope.path("identity").path("roles").get(0).asText());
        var platform = mapper.readTree(gateway.serializeEnvelope(body, "AGENT", "tenant-a", "42", null));
        assertFalse(platform.path("identity").has("roles"));
    }

    @Test
    void scopedClearSignsExactlyTheJsonBytesSentOverHttp() throws Exception {
        var received = new java.util.concurrent.atomic.AtomicReference<byte[]>();
        var signed = new java.util.concurrent.atomic.AtomicReference<byte[]>();
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/runtime/agents/sessions/session-1", exchange -> {
            received.set(exchange.getRequestBody().readAllBytes());
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        try {
            var signer = mock(InternalServiceAuthSigner.class);
            when(signer.sign(eq("DELETE"), eq("/internal/runtime/agents/sessions/session-1"),
                    eq("EMBED_SESSION"), eq("tenant-a"), eq("42"), any(byte[].class)))
                    .thenAnswer(invocation -> {
                        signed.set(invocation.getArgument(5));
                        return Map.of();
                    });
            var mapper = new ObjectMapper();
            var gateway = new RuntimeTrustedAgentExecutionGateway(signer, mapper, mock(RuntimeAgentStreamProxy.class),
                    "http://127.0.0.1:" + server.getAddress().getPort());
            var owner = PersonalMemoryPrincipal.business("tenant-a", "42", "erp-a");
            assertEquals(204, gateway.clearTrusted("session-1", "EMBED_SESSION", "tenant-a", "42", owner)
                    .getStatusCode().value());
            org.junit.jupiter.api.Assertions.assertArrayEquals(signed.get(), received.get());
            assertEquals("erp-a", mapper.readTree(received.get()).get("projectCode").asText());
            assertThrows(IllegalArgumentException.class,
                    () -> gateway.clearTrusted("session-1", "EMBED_SESSION", "tenant-a", "other", owner));
        } finally {
            server.stop(0);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void defersRecallUntilRuntimeResolvesTheActualAgentAndRevision() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuntimeTrustedAgentExecutionGateway gateway = new RuntimeTrustedAgentExecutionGateway(
                mock(InternalServiceAuthSigner.class), mapper, mock(RuntimeAgentStreamProxy.class),
                "http://localhost:18604");
        Map<String, Object> publicBody = Map.of("agentId", "a1", "message", "我住哪里");

        Map<String, Object> envelope = mapper.readValue(
                gateway.serializeEnvelope(publicBody, "AGENT", "default", "42", null), Map.class);

        assertEquals(publicBody, envelope.get("body"));
        assertFalse(envelope.containsKey("personalMemory"));
        assertFalse(((Map<String, Object>) envelope.get("body")).containsKey("personalMemory"));
        assertEquals("42", ((Map<String, Object>) envelope.get("identity")).get("userId"));
    }

    @Test
    void embedRecallRequiresAnAttestedScopedOwnerMatchingTheSignedUser() throws Exception {
        var mapper = new ObjectMapper();
        var gateway = new RuntimeTrustedAgentExecutionGateway(mock(InternalServiceAuthSigner.class), mapper,
                mock(RuntimeAgentStreamProxy.class), "http://localhost:18604");
        var owner = PersonalMemoryPrincipal.business("tenant-a", "42", "erp-a");
        var body = Map.<String, Object>of("message", "hello", "projectCode", "attacker-controlled-value");
        var envelope = mapper.readValue(gateway.serializeEnvelope(body, "EMBED_SESSION", "tenant-a", "42", owner), Map.class);
        assertFalse(envelope.containsKey("personalMemory"));
        assertEquals("erp-a", ((Map<?, ?>) envelope.get("identity")).get("projectCode"));
        assertThrows(IllegalArgumentException.class, () -> gateway.serializeEnvelope(body, "EMBED_SESSION", "tenant-a", "other", owner));
        assertThrows(IllegalArgumentException.class, () -> gateway.serializeEnvelope(body, "EMBED_SESSION", "tenant-b", "42", owner));
        assertThrows(IllegalArgumentException.class,
                () -> gateway.serializeEnvelope(body, "EMBED_SESSION", "tenant-a", "42", null));
        assertThrows(IllegalArgumentException.class,
                () -> gateway.executeTrusted(Map.of("tenantId", "forged"), "EMBED_SESSION", "42"));
        assertThrows(IllegalArgumentException.class,
                () -> gateway.streamTrusted(Map.of("tenantId", "forged"), "EMBED_SESSION", "42",
                        java.io.OutputStream.nullOutputStream(), SseStreamRelay.passthrough()));
    }

    @Test
    void browserCannotSupplyAContextOrParameterEvidence() throws Exception {
        var mapper = new ObjectMapper();
        var gateway = new RuntimeTrustedAgentExecutionGateway(mock(InternalServiceAuthSigner.class), mapper,
                mock(RuntimeAgentStreamProxy.class), "http://localhost:18604");
        var envelope = mapper.readTree(gateway.serializeEnvelope(Map.of("message","hello",
                "personalMemory", Map.of("fake",true), "inputDefaults",Map.of("memoryRead",true)), "AGENT","default","42", null));
        assertFalse(envelope.has("personalMemory"));
        assertFalse(envelope.path("body").has("personalMemory"));
        assertFalse(envelope.path("body").has("inputDefaults"));
    }
}
