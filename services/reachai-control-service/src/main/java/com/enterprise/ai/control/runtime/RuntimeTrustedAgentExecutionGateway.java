package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeAgentExecutionInternalClient;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;


/**
 * Serializes the trusted execute envelope once, signs those exact bytes, and transmits them.
 * Avoids Feign re-serialization digest drift between Control and Runtime.
 */
@Service
public class RuntimeTrustedAgentExecutionGateway {

    private static final int MAX_TRUSTED_RESPONSE_BYTES = 8 * 1024 * 1024;

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };
    private final InternalServiceAuthSigner signer;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String runtimeServiceUrl;
    private final RuntimeAgentStreamProxy streamProxy;
    @Value("${eaf.a2ui.enabled:true}")
    private boolean a2uiEnabled = true;
    public RuntimeTrustedAgentExecutionGateway(
            InternalServiceAuthSigner signer,
            ObjectMapper objectMapper,
            RuntimeAgentStreamProxy streamProxy,
            @Value("${services.runtime-service.url:http://localhost:18604}") String runtimeServiceUrl) {
        this.signer = signer;
        this.objectMapper = objectMapper;
        this.streamProxy = streamProxy;
        this.runtimeServiceUrl = normalizeBaseUrl(runtimeServiceUrl);
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    }

    public ResponseEntity<Map<String, Object>> executeTrusted(Map<String, Object> body,
                                                              String identitySource,
                                                              String identityUserId) {
        return executeTrusted(body, identitySource, defaultTenant(identitySource), identityUserId);
    }

    public ResponseEntity<Map<String, Object>> executeTrusted(Map<String, Object> body,
                                                              String identitySource,
                                                              String identityTenantId,
                                                              String identityUserId) {
        return executeTrusted(body, identitySource, identityTenantId, identityUserId, null);
    }

    public ResponseEntity<Map<String, Object>> executeTrusted(Map<String, Object> body,
                                                              String identitySource,
                                                              String identityTenantId,
                                                              String identityUserId,
                                                              PersonalMemoryPrincipal memoryOwner) {
        return postTrusted(RuntimeAgentExecutionInternalClient.EXECUTE_PATH, body,
                identitySource, identityTenantId, identityUserId, memoryOwner);
    }

    private static final String TARGET_PATH = "/internal/runtime/agents/execution-target";

    public ResponseEntity<Map<String,Object>> chatOptions(Map<String,Object> body, String source,
            String tenantId, String userId, PersonalMemoryPrincipal owner) {
        return postTrusted(RuntimeAgentExecutionInternalClient.CHAT_OPTIONS_PATH, body, source, tenantId, userId, owner);
    }

    ResponseEntity<Map<String,Object>> executionTarget(String lookup) {
        return postTrusted(TARGET_PATH, Map.of("lookup",lookup), "AGENT", "default", "", null);
    }

    /** A separate signed route, without Agent lookup or personal memory recall/observation. */
    public ResponseEntity<Map<String, Object>> executeDocument(Map<String, Object> body, String userId) {
        return postTrusted(RuntimeAgentExecutionInternalClient.DOCUMENT_PATH, body,
                "AGENT", "default", userId, null);
    }

    /** A read-only lookup. Never read a past assistant payload or observe it as a new turn. */
    public record ActiveInput(boolean expired, Map<String, Object> payload) {
        public static final ActiveInput UNAVAILABLE = new ActiveInput(false, Map.of());
    }

    public ActiveInput activeEmbedInput(Map<String, Object> body, String tenantId,
                                        String userId, PersonalMemoryPrincipal owner) {
        if (body == null || body.get(A2uiNegotiation.KEY) != A2uiNegotiation.V1
                || !A2uiNegotiation.isInputId(body.get("interactionId"))) return ActiveInput.UNAVAILABLE;
        var response = postTrusted(RuntimeAgentExecutionInternalClient.ACTIVE_INPUT_PATH, body,
                "EMBED_SESSION", tenantId, userId, owner);
        if (response.getBody() == null) return ActiveInput.UNAVAILABLE;
        if (response.getStatusCode().value() == 410 && "AGENT_INPUT_EXPIRED".equals(response.getBody().get("code"))) {
            return new ActiveInput(true, Map.of());
        }
        return response.getStatusCode().is2xxSuccessful()
                ? new ActiveInput(false, response.getBody()) : ActiveInput.UNAVAILABLE;
    }

    private ResponseEntity<Map<String, Object>> postTrusted(String path, Map<String, Object> body,
            String identitySource, String identityTenantId, String identityUserId,
            PersonalMemoryPrincipal memoryOwner) {
        try {
            boolean document = RuntimeAgentExecutionInternalClient.DOCUMENT_PATH.equals(path);
            boolean target = TARGET_PATH.equals(path);
            boolean lookup = target || RuntimeAgentExecutionInternalClient.ACTIVE_INPUT_PATH.equals(path)
                    || RuntimeAgentExecutionInternalClient.CHAT_OPTIONS_PATH.equals(path);
            byte[] payload = target ? objectMapper.writeValueAsBytes(body) : document
                    ? objectMapper.writeValueAsBytes(Map.of("body", body, "identity", Map.of(
                            "source", identitySource, "tenantId", identityTenantId, "userId", identityUserId)))
                    : serializeEnvelope(body, identitySource, identityTenantId, identityUserId, memoryOwner, lookup);
            Map<String, String> headers = signer.sign(
                    "POST",
                    path,
                    identitySource,
                    identityTenantId,
                    identityUserId,
                    payload);
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(runtimeServiceUrl + path))
                    .timeout(lookup ? Duration.ofSeconds(5) : Duration.ofMinutes(document ? 4 : 3))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json");
            headers.forEach(builder::header);
            HttpRequest request = builder.POST(HttpRequest.BodyPublishers.ofByteArray(payload)).build();
            HttpResponse<java.io.InputStream> response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofInputStream());
            byte[] responseBytes;
            try (java.io.InputStream responseStream = response.body()) {
                responseBytes = readBounded(responseStream);
            }
            Map<String, Object> responseBody = parseMap(responseBytes);
            return ResponseEntity.status(response.statusCode()).body(responseBody);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("trusted execute interrupted", ex);
        } catch (IOException ex) {
            throw new IllegalStateException("trusted execute failed", ex);
        }
    }

    /**
     * Signs the final stream envelope bytes and relays Runtime SSE.
     * Callers must not invent trust without this method.
     */
    public void streamTrusted(Map<String, Object> body,
                              String identitySource,
                              String identityUserId,
                              OutputStream outputStream,
                              SseStreamRelay.FrameHandler handler) throws IOException {
        streamTrusted(body, identitySource, defaultTenant(identitySource), identityUserId, outputStream, handler);
    }

    public void streamTrusted(Map<String, Object> body,
                              String identitySource,
                              String identityTenantId,
                              String identityUserId,
                              OutputStream outputStream,
                              SseStreamRelay.FrameHandler handler) throws IOException {
        streamTrusted(body, identitySource, identityTenantId, identityUserId, null, outputStream, handler);
    }

    public void streamTrusted(Map<String, Object> body,
                              String identitySource,
                              String identityTenantId,
                              String identityUserId,
                              PersonalMemoryPrincipal memoryOwner,
                              OutputStream outputStream,
                              SseStreamRelay.FrameHandler handler) throws IOException {
        byte[] payload = serializeEnvelope(body, identitySource, identityTenantId, identityUserId, memoryOwner);
        Map<String, String> headers = signer.sign(
                "POST",
                RuntimeAgentExecutionInternalClient.EXECUTE_STREAM_PATH,
                identitySource,
                identityTenantId,
                identityUserId,
                payload);
        streamProxy.streamTrustedAgentExecute(payload, headers, outputStream, handler);
    }

    /**
     * Clears only the authenticated caller's session through the Runtime-owned
     * internal boundary. The empty DELETE body and encoded path are signed exactly
     * as transmitted so a session id cannot be swapped in transit.
     */
    public ResponseEntity<Void> clearTrusted(String sessionId,
                                             String identitySource,
                                             String identityTenantId,
                                             String identityUserId) {
        return clearTrusted(sessionId, identitySource, identityTenantId, identityUserId, null);
    }

    public ResponseEntity<Void> clearTrusted(String sessionId,
                                             String identitySource,
                                             String identityTenantId,
                                             String identityUserId,
                                             PersonalMemoryPrincipal memoryOwner) {
        if (!StringUtils.hasText(sessionId) || sessionId.trim().length() > 128) {
            throw new IllegalArgumentException("sessionId is required and must be at most 128 characters");
        }
        String path = RuntimeAgentExecutionInternalClient.SESSION_PATH_PREFIX
                + UriUtils.encodePathSegment(sessionId.trim(), StandardCharsets.UTF_8);
        byte[] payload;
        try {
            if ("EMBED_SESSION".equalsIgnoreCase(identitySource)) {
                PersonalMemoryPrincipal owner = validEmbedOwner(memoryOwner, identityTenantId, identityUserId);
                if (owner == null) throw new IllegalArgumentException("embed business identity is required");
                payload = objectMapper.writeValueAsBytes(Map.of(
                        "projectCode", owner.ownerDomain().substring("BUSINESS:".length())));
            } else {
                payload = new byte[0];
            }
        } catch (IOException ex) {
            throw new IllegalStateException("trusted session clear could not be serialized", ex);
        }
        Map<String, String> headers = signer.sign(
                "DELETE", path, identitySource, identityTenantId, identityUserId, payload);
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(runtimeServiceUrl + path))
                    .timeout(Duration.ofSeconds(30))
                    .header("Accept", "application/json");
            headers.forEach(builder::header);
            if (payload.length > 0) builder.header("Content-Type", "application/json");
            HttpResponse<Void> response = httpClient.send(
                    builder.method("DELETE", HttpRequest.BodyPublishers.ofByteArray(payload)).build(),
                    HttpResponse.BodyHandlers.discarding());
            return ResponseEntity.status(response.statusCode()).build();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("trusted session clear interrupted", ex);
        } catch (IOException ex) {
            throw new IllegalStateException("trusted session clear failed", ex);
        }
    }

    byte[] serializeEnvelope(Map<String, Object> body,
                             String identitySource,
                             String identityTenantId,
                             String identityUserId,
                             PersonalMemoryPrincipal memoryOwner) throws IOException {
        return serializeEnvelope(body, identitySource, identityTenantId, identityUserId, memoryOwner, false);
    }

    private byte[] serializeEnvelope(Map<String, Object> body, String identitySource, String identityTenantId,
                                     String identityUserId, PersonalMemoryPrincipal memoryOwner,
                                     boolean activeInputLookup) throws IOException {
        Map<String, Object> envelope = new LinkedHashMap<>();
        if (body != null && (body.containsKey(A2uiNegotiation.KEY) || body.containsKey(A2uiNegotiation.CAPABILITIES))) {
            body = new LinkedHashMap<>(body);
            Object catalogs = body.remove(A2uiNegotiation.CAPABILITIES);
            if (body.remove(A2uiNegotiation.KEY) == A2uiNegotiation.V1
                    && ("AGENT".equals(identitySource) || "EMBED_SESSION".equals(identitySource))
                    && (a2uiEnabled || A2uiNegotiation.continuesInput(body, activeInputLookup))) {
                envelope.put(A2uiNegotiation.KEY, A2uiNegotiation.VERSION);
                if (catalogs instanceof A2uiNegotiation.PresentationOnly safe) {
                    if (!safe.components().isEmpty()) envelope.put("resultComponents", safe.components());
                    if (safe.typedInput()) envelope.put("typedInput", true);
                }
            }
        }
        // Signed separately from the execution input. Never offer page data to memory recall or workflows.
        if (body != null && body.containsKey(EmbedPageObservation.KEY)) {
            body = new LinkedHashMap<>(body);
            Object raw = body.remove(EmbedPageObservation.KEY);
            if ("EMBED_SESSION".equalsIgnoreCase(identitySource) && raw instanceof EmbedPageObservation page) {
                var facts = page.snapshot();
                if (!facts.isEmpty()) envelope.put("embedPage", facts);
            }
        }
        // Long-term context is fetched after Runtime has resolved the actual execution target.
        if (body != null && (body.containsKey("personalMemory") || body.containsKey("inputDefaults"))) {
            body = new LinkedHashMap<>(body);
            body.remove("personalMemory");
            body.remove("inputDefaults");
        }
        envelope.put("body", body == null ? Map.of() : body);
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("source", identitySource == null ? "" : identitySource);
        identity.put("tenantId", identityTenantId == null ? "default" : identityTenantId);
        identity.put("userId", identityUserId == null ? "" : identityUserId);
        if ("EMBED_SESSION".equalsIgnoreCase(identitySource)) {
            PersonalMemoryPrincipal owner = validEmbedOwner(memoryOwner, identityTenantId, identityUserId);
            if (owner == null) throw new IllegalArgumentException("embed business identity is required");
            identity.put("projectCode", owner.ownerDomain().substring("BUSINESS:".length()));
            // Embed's runtime body is constructed server-side from verified token/session claims.
            // Promote only those roles into the separately signed identity envelope.
            Object roles = body == null ? null : body.get("roles");
            if (roles instanceof java.util.List<?> list) identity.put("roles", list);
        }
        envelope.put("identity", identity);
        return objectMapper.writeValueAsBytes(envelope);
    }

    private Map<String, Object> parseMap(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0) {
            return Map.of();
        }
        Map<String, Object> parsed = objectMapper.readValue(bytes, MAP_TYPE);
        return parsed == null ? Map.of() : parsed;
    }

    private static byte[] readBounded(java.io.InputStream input) throws IOException {
        if (input == null) {
            return new byte[0];
        }
        byte[] bytes = input.readNBytes(MAX_TRUSTED_RESPONSE_BYTES + 1);
        if (bytes.length > MAX_TRUSTED_RESPONSE_BYTES) {
            throw new IOException("trusted execute response exceeded the configured safety limit");
        }
        return bytes;
    }

    private static PersonalMemoryPrincipal validEmbedOwner(PersonalMemoryPrincipal owner, String tenantId, String userId) {
        if (owner == null) return null;
        String tenant = StringUtils.hasText(tenantId) ? tenantId.trim().toLowerCase(java.util.Locale.ROOT) : "default";
        if (!owner.ownerDomain().startsWith("BUSINESS:") || !tenant.equals(owner.tenantId())
                || !StringUtils.hasText(userId) || !userId.trim().equals(owner.runtimeUserId())) {
            throw new IllegalArgumentException("embed memory owner does not match attested identity");
        }
        return owner;
    }

    private static String normalizeBaseUrl(String value) {
        String normalized = value == null ? "" : value.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private static String defaultTenant(String identitySource) {
        if ("EMBED_SESSION".equalsIgnoreCase(identitySource)) {
            throw new IllegalArgumentException("embed business identity is required");
        }
        return "default";
    }
}
