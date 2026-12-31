package com.enterprise.ai.reach.spring;

import org.junit.jupiter.api.Test;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterprise.ai.reach.sdk.auth.ReachAiProjectRequestSigner;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ReachAiEmbedTokenClientTest {

    @Test
    void distinguishesUpstreamDenialFromServiceFailureWithoutExposingDetails() {
        ReachAiRegistryTransport denied = (method, url, headers, body) -> { throw new ReachAiRegistryHttpException(403); };
        ReachAiRegistryTransport unavailable = (method, url, headers, body) -> { throw new ReachAiRegistryHttpException(503); };
        assertThrows(ReachAiEmbedAccessDeniedException.class,
                () -> new ReachAiEmbedTokenClient(properties(), denied).exchange(request()));
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> new ReachAiEmbedTokenClient(properties(), unavailable).exchange(request()));
        assertEquals("ReachAI Embed Token exchange request failed", failure.getMessage());
    }

    @Test
    void forwardsBusinessSessionResolvedByTheHostInTheSignedBody() {
        String session = "abcdefghijklmnopqrstuvwxyz0123456789ABCDE";
        RecordingTransport transport = new RecordingTransport("{\"code\":200,\"data\":{\"token\":\"t\",\"expiresIn\":60,"
                + "\"businessSessionBound\":true,\"businessSessionExpiryApplied\":true}}");
        ReachAiEmbedPrincipal principal = new ReachAiEmbedPrincipal("user", null, "User",
                Collections.<String>emptyList(), Collections.<String, Object>emptyMap(), session, 2000000000L);
        new ReachAiEmbedTokenClient(properties(), transport).exchange(
                new ReachAiEmbedTokenRequest("agent", "page", "instance", "/", "http://localhost", principal));
        Map<?, ?> identity = (Map<?, ?>) transport.body.get("principal");
        assertEquals(false, identity.containsKey("businessSessionId"));
        assertEquals(false, identity.containsKey("businessSessionExpiresAt"));
        assertEquals(session, transport.body.get("businessSessionId"));
        assertEquals(2000000000, transport.body.get("businessSessionExpiresAt"));
        assertEquals(ReachAiProjectRequestSigner.bodySha256Hex(transport.bodyBytes),
                transport.headers.get("X-ReachAI-Body-SHA256"));
        ReachAiEmbedTokenRequest request = new ReachAiEmbedTokenRequest("agent", "page", "instance", "/", "http://localhost", principal);
        assertThrows(IllegalStateException.class, () -> new ReachAiEmbedTokenClient(properties(),
                new RecordingTransport("{\"code\":200,\"data\":{\"token\":\"t\",\"expiresIn\":60}}"))
                .exchange(request));
        assertThrows(IllegalStateException.class, () -> new ReachAiEmbedTokenClient(properties(),
                new RecordingTransport("{\"code\":200,\"data\":{\"token\":\"t\",\"expiresIn\":60,\"businessSessionBound\":true}}"))
                .exchange(request));
    }

    @Test
    void signsRevocationForTheExactEndpointAndRejectsFailedResponse() {
        String session = "abcdefghijklmnopqrstuvwxyz0123456789ABCDE";
        RecordingTransport transport = new RecordingTransport("{\"code\":200,\"data\":null}");
        new ReachAiEmbedTokenClient(properties(), transport).revokeBusinessSession(session);
        assertEquals("https://reachai.example.com/api/embed/token/business-session/revoke", transport.url);
        assertEquals(session, transport.body.get("businessSessionId"));
        assertEquals(ReachAiProjectRequestSigner.sign("demo-key", "demo-secret", "demo", "POST",
                "/api/embed/token/business-session/revoke", transport.bodyBytes,
                transport.headers.get("X-ReachAI-Timestamp"), transport.headers.get("X-ReachAI-Nonce"))
                .getSignature(), transport.headers.get("X-ReachAI-Body-Signature"));
        assertThrows(IllegalStateException.class, () -> new ReachAiEmbedTokenClient(properties(),
                new RecordingTransport("{\"code\":403}")).revokeBusinessSession(session));
    }

    @Test
    void exchangesAndParsesWrappedPlatformResponse() {
        RecordingTransport transport = new RecordingTransport(
                "{\"code\":200,\"message\":\"success\",\"data\":{"
                        + "\"token\":\"embed-jwt\",\"expiresIn\":600,"
                        + "\"sessionHint\":{\"agentId\":\"demo-page-copilot\","
                        + "\"pageInstanceId\":\"page-001\"}}}");
        ReachAiEmbedTokenClient client =
                new ReachAiEmbedTokenClient(properties(), transport);

        ReachAiEmbedTokenResult result = client.exchange(request());

        assertEquals("embed-jwt", result.getToken());
        assertEquals(600L, result.getExpiresIn());
        assertEquals(
                "page-001",
                result.getSessionHint().get("pageInstanceId"));
        assertEquals(
                "https://reachai.example.com/api/embed/token/exchange",
                transport.url);
        assertEquals("POST", transport.method);
        assertEquals(
                "demo-key",
                transport.headers.get("X-ReachAI-App-Key"));
        assertNotNull(transport.headers.get("X-ReachAI-Timestamp"));
        assertNotNull(transport.headers.get("X-ReachAI-Nonce"));
        assertNotNull(transport.headers.get("X-ReachAI-Signature"));
        assertEquals("demo", transport.body.get("projectCode"));
        assertEquals("page-001", transport.body.get("pageInstanceId"));
        assertEquals("/teams", transport.body.get("route"));
        assertEquals("user-001", ((Map<?, ?>) transport.body.get("principal")).get("externalUserId"));
        assertEquals(ReachAiProjectRequestSigner.bodySha256Hex(transport.bodyBytes),
                transport.headers.get("X-ReachAI-Body-SHA256"));
        assertEquals(ReachAiProjectRequestSigner.sign("demo-key", "demo-secret", "demo", "POST",
                        "/api/embed/token/exchange", transport.bodyBytes,
                        transport.headers.get("X-ReachAI-Timestamp"), transport.headers.get("X-ReachAI-Nonce"))
                        .getSignature(), transport.headers.get("X-ReachAI-Body-Signature"));
    }

    @Test
    void rejectsMissingOrAmbiguousSuccessEnvelope() {
        String payload = "{\"token\":\"secret\",\"expiresIn\":300}";
        for (String invalid : java.util.Arrays.asList(payload, "{\"code\":200,\"token\":\"secret\",\"expiresIn\":300}",
                "{\"code\":\"200\",\"data\":" + payload + "}", "{\"code\":200.5,\"data\":" + payload + "}",
                "{\"code\":4294967496,\"data\":" + payload + "}", "{\"data\":" + payload + "}",
                "{\"code\":200,\"data\":{\"token\":123,\"expiresIn\":300}}",
                "{\"code\":200,\"data\":{\"token\":\"secret\",\"expiresIn\":300.5}}")) {
            ReachAiEmbedTokenClient client = new ReachAiEmbedTokenClient(properties(), new RecordingTransport(invalid));
            IllegalStateException error = assertThrows(IllegalStateException.class, () -> client.exchange(request()));
            assertEquals(false, error.getMessage().contains("secret"));
        }
    }

    @Test
    void rejectsFailedBusinessCodeWithoutEchoingResponse() {
        ReachAiEmbedTokenClient client = new ReachAiEmbedTokenClient(
                properties(),
                new RecordingTransport(
                        "{\"code\":403,\"message\":\"secret diagnostic\"}"));

        IllegalStateException error = assertThrows(
                IllegalStateException.class,
                () -> client.exchange(request()));

        assertEquals(
                "ReachAI Embed Token exchange was rejected",
                error.getMessage());
    }

    @Test
    void requiresSdkOwnedPageIdentityAndBusinessPrincipal() {
        ReachAiEmbedTokenClient client = new ReachAiEmbedTokenClient(
                properties(),
                new RecordingTransport("{}"));
        ReachAiEmbedTokenRequest invalid = new ReachAiEmbedTokenRequest(
                "demo-page-copilot",
                "team.list",
                null,
                "/teams",
                "http://localhost:9200",
                new ReachAiEmbedPrincipal(
                        "user-001",
                        null,
                        "Demo User",
                        Collections.<String>emptyList(),
                        Collections.<String, Object>emptyMap()));

        assertThrows(
                IllegalArgumentException.class,
                () -> client.exchange(invalid));
    }

    @Test
    void embedIdentityAndSessionHintsAreDefensiveImmutableSnapshots() {
        List<String> roles = new ArrayList<String>();
        roles.add("TEAM_ADMIN");
        Map<String, Object> attributes = new LinkedHashMap<String, Object>();
        attributes.put("departmentId", "dept-001");
        ReachAiEmbedPrincipal principal = new ReachAiEmbedPrincipal(
                "user-001",
                "employee-001",
                "Demo User",
                roles,
                attributes);
        Map<String, String> sessionHint = new LinkedHashMap<String, String>();
        sessionHint.put("pageInstanceId", "page-001");
        ReachAiEmbedTokenResult result =
                new ReachAiEmbedTokenResult("embed-jwt", 600L, sessionHint);

        roles.add("UNEXPECTED");
        attributes.put("departmentId", "changed");
        sessionHint.put("pageInstanceId", "changed");

        assertEquals(Collections.singletonList("TEAM_ADMIN"), principal.getRoles());
        assertEquals("dept-001", principal.getAttributes().get("departmentId"));
        assertEquals("page-001", result.getSessionHint().get("pageInstanceId"));
        assertThrows(UnsupportedOperationException.class,
                () -> principal.getRoles().add("UNEXPECTED"));
        assertThrows(UnsupportedOperationException.class,
                () -> principal.getAttributes().put("extra", "value"));
        assertThrows(UnsupportedOperationException.class,
                () -> result.getSessionHint().put("extra", "value"));
    }

    private ReachAiRegistryProperties properties() {
        ReachAiRegistryProperties properties =
                new ReachAiRegistryProperties();
        properties.getRegistry().setUrl("https://reachai.example.com/");
        properties.getRegistry().setAppKey("demo-key");
        properties.getRegistry().setAppSecret("demo-secret");
        properties.getProject().setCode("demo");
        properties.getProject().setName("Demo");
        return properties;
    }

    private ReachAiEmbedTokenRequest request() {
        return new ReachAiEmbedTokenRequest(
                "demo-page-copilot",
                "team.list",
                "page-001",
                "/teams",
                "http://localhost:9200",
                new ReachAiEmbedPrincipal(
                        "user-001",
                        "employee-001",
                        "Demo User",
                        Arrays.asList("TEAM_ADMIN"),
                        Collections.<String, Object>singletonMap(
                                "departmentId",
                                "dept-001")));
    }

    private static final class RecordingTransport
            implements ReachAiRegistryTransport {

        private final String response;
        private String method;
        private String url;
        private Map<String, String> headers;
        private Map<String, Object> body;
        private byte[] bodyBytes;

        private RecordingTransport(String response) {
            this.response = response;
        }

        @SuppressWarnings("unchecked")
        @Override
        public String exchange(
                String method,
                String url,
                Map<String, String> headers,
                Object body) throws IOException {
            this.method = method;
            this.url = url;
            this.headers = headers;
            this.bodyBytes = (byte[]) body;
            this.body = new ObjectMapper().readValue(bodyBytes, Map.class);
            return response;
        }
    }
}
