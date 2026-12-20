package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeAgentExecutionInternalClient;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.control.memory.PersonalMemoryRecallService;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemoryConversationService;
import com.enterprise.ai.control.memory.PersonalMemoryConversationService.ObservationCommand;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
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

import static com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders.IDENTITY_SOURCE_A2A_REMOTE_AGENT;

/**
 * Serializes the trusted execute envelope once, signs those exact bytes, and transmits them.
 * Avoids Feign re-serialization digest drift between Control and Runtime.
 */
@Service
public class RuntimeTrustedAgentExecutionGateway {

    private static final int MAX_TRUSTED_RESPONSE_BYTES = 8 * 1024 * 1024;

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };
    private static final String WRITE_EXPLICIT = "EXPLICIT";
    /** Older Agent versions; there are no candidates any more, so it behaves like EXPLICIT. */
    private static final long READ_POLICY_TTL_MS = 5 * 60 * 1000L;

    private final InternalServiceAuthSigner signer;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String runtimeServiceUrl;
    private final RuntimeAgentStreamProxy streamProxy;
    private final PersonalMemoryRecallService personalMemoryRecallService;
    private final PersonalMemoryConversationService personalMemoryConversationService;
    /**
     * Last memory read flag each Agent's Runtime response reported. Only used to skip a recall the
     * Runtime would discard; Runtime enforces the executed configuration either way.
     */
    private final Map<String, ReadPolicy> agentReadPolicies = new java.util.concurrent.ConcurrentHashMap<>();

    public RuntimeTrustedAgentExecutionGateway(
            InternalServiceAuthSigner signer,
            ObjectMapper objectMapper,
            RuntimeAgentStreamProxy streamProxy,
            @Value("${services.runtime-service.url:http://localhost:18604}") String runtimeServiceUrl) {
        this(signer, objectMapper, streamProxy, runtimeServiceUrl, null, null);
    }

    public RuntimeTrustedAgentExecutionGateway(
            InternalServiceAuthSigner signer,
            ObjectMapper objectMapper,
            RuntimeAgentStreamProxy streamProxy,
            @Value("${services.runtime-service.url:http://localhost:18604}") String runtimeServiceUrl,
            PersonalMemoryRecallService personalMemoryRecallService) {
        this(signer, objectMapper, streamProxy, runtimeServiceUrl, personalMemoryRecallService, null);
    }

    @Autowired
    public RuntimeTrustedAgentExecutionGateway(
            InternalServiceAuthSigner signer,
            ObjectMapper objectMapper,
            RuntimeAgentStreamProxy streamProxy,
            @Value("${services.runtime-service.url:http://localhost:18604}") String runtimeServiceUrl,
            PersonalMemoryRecallService personalMemoryRecallService,
            PersonalMemoryConversationService personalMemoryConversationService) {
        this.signer = signer;
        this.objectMapper = objectMapper;
        this.streamProxy = streamProxy;
        this.personalMemoryRecallService = personalMemoryRecallService;
        this.personalMemoryConversationService = personalMemoryConversationService;
        this.runtimeServiceUrl = normalizeBaseUrl(runtimeServiceUrl);
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    }

    public ResponseEntity<Map<String, Object>> executeTrusted(Map<String, Object> body,
                                                              String identitySource,
                                                              String identityUserId) {
        return executeTrusted(body, identitySource, trustedTenant(identitySource, body), identityUserId);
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

    /** A separate signed route, without Agent lookup or personal memory recall/observation. */
    public ResponseEntity<Map<String, Object>> executeDocument(Map<String, Object> body, String userId) {
        return postTrusted(RuntimeAgentExecutionInternalClient.DOCUMENT_PATH, body,
                "AGENT", "default", userId, null);
    }

    private ResponseEntity<Map<String, Object>> postTrusted(String path, Map<String, Object> body,
            String identitySource, String identityTenantId, String identityUserId,
            PersonalMemoryPrincipal memoryOwner) {
        try {
            boolean document = RuntimeAgentExecutionInternalClient.DOCUMENT_PATH.equals(path);
            byte[] payload = document
                    ? objectMapper.writeValueAsBytes(Map.of("body", body, "identity", Map.of(
                            "source", identitySource, "tenantId", identityTenantId, "userId", identityUserId)))
                    : serializeEnvelope(body, identitySource, identityTenantId, identityUserId, memoryOwner);
            Map<String, String> headers = signer.sign(
                    "POST",
                    path,
                    identitySource,
                    identityTenantId,
                    identityUserId,
                    payload);
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(runtimeServiceUrl + path))
                    .timeout(Duration.ofMinutes(document ? 4 : 3))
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
            if (!document && response.statusCode() >= 200 && response.statusCode() < 300) {
                observeCompletedTurn(body, responseBody, identitySource, identityTenantId, identityUserId, memoryOwner);
            }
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
        streamTrusted(body, identitySource, trustedTenant(identitySource, body), identityUserId, outputStream, handler);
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
        java.util.concurrent.atomic.AtomicBoolean observed = new java.util.concurrent.atomic.AtomicBoolean();
        SseStreamRelay.FrameHandler observingHandler = (eventName, data, downstream) -> {
            // Observe before forwarding completion. An explicit "remember" failure therefore
            // terminates the stream instead of sending a false successful completion event.
            if ("execution.completed".equals(eventName) && observed.compareAndSet(false, true)) {
                Map<String, Object> responseBody = parseMapQuietly(data);
                observeCompletedTurn(body, responseBody, identitySource, identityTenantId, identityUserId, memoryOwner);
            }
            handler.handle(eventName, data, downstream);
        };
        streamProxy.streamTrustedAgentExecute(payload, headers, outputStream, observingHandler);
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
                             String identityUserId) throws IOException {
        return serializeEnvelope(body, identitySource, identityTenantId, identityUserId, null);
    }

    byte[] serializeEnvelope(Map<String, Object> body,
                             String identitySource,
                             String identityTenantId,
                             String identityUserId,
                             PersonalMemoryPrincipal memoryOwner) throws IOException {
        Map<String, Object> envelope = new LinkedHashMap<>();
        // Signed separately from the execution input. Never offer page data to memory recall or workflows.
        if (body != null && body.containsKey(EmbedPageObservation.KEY)) {
            body = new LinkedHashMap<>(body);
            Object raw = body.remove(EmbedPageObservation.KEY);
            if ("EMBED_SESSION".equalsIgnoreCase(identitySource) && raw instanceof EmbedPageObservation page) {
                var facts = page.snapshot();
                if (!facts.isEmpty()) envelope.put("embedPage", facts);
            }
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
        if (personalMemoryRecallService != null
                && !IDENTITY_SOURCE_A2A_REMOTE_AGENT.equalsIgnoreCase(identitySource)
                && !knownNotToReadPersonalMemory(body)) {
            Map<String, Object> personalMemory = "EMBED_SESSION".equalsIgnoreCase(identitySource)
                    ? personalMemoryRecallService.recall(validEmbedOwner(memoryOwner, identityTenantId, identityUserId), body)
                    : personalMemoryRecallService.recall(identitySource, identityTenantId, identityUserId, body);
            if (personalMemory != null && !personalMemory.isEmpty()) {
                envelope.put("personalMemory", personalMemory);
            }
        }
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

    private Map<String, Object> parseMapQuietly(String value) {
        if (!StringUtils.hasText(value)) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(value, MAP_TYPE);
            return parsed == null ? Map.of() : parsed;
        } catch (Exception ignored) {
            return Map.of();
        }
    }

    private void observeCompletedTurn(Map<String, Object> body,
                                      Map<String, Object> responseBody,
                                      String identitySource,
                                      String identityTenantId,
                                      String identityUserId) {
        observeCompletedTurn(body, responseBody, identitySource, identityTenantId, identityUserId, null);
    }

    private void observeCompletedTurn(Map<String, Object> body,
                                      Map<String, Object> responseBody,
                                      String identitySource,
                                      String identityTenantId,
                                      String identityUserId,
                                      PersonalMemoryPrincipal memoryOwner) {
        Map<String, Object> memoryPolicy = mapValue(
                mapValue(responseBody == null ? null : responseBody.get("metadata")).get("memoryPolicy"));
        rememberReadPolicy(body, responseBody, memoryPolicy);
        // The executed Agent configuration decides; a response without a policy writes nothing.
        String writeMode = stringValue(memoryPolicy, "personalMemoryWrite");
        if (!WRITE_EXPLICIT.equals(writeMode)) {
            return;
        }
        if (IDENTITY_SOURCE_A2A_REMOTE_AGENT.equalsIgnoreCase(identitySource)
                || personalMemoryConversationService == null || body == null
                || !Boolean.TRUE.equals(booleanValue(responseBody == null ? null : responseBody.get("success")))) {
            return;
        }
        String userMessage = firstText(body, "message", "userInput", "input");
        if (!StringUtils.hasText(userMessage)) {
            return;
        }
        Map<String, Object> metadata = mapValue(responseBody == null ? null : responseBody.get("metadata"));
        ObservationCommand observation = new ObservationCommand(
                        userMessage,
                        stringValue(responseBody, "answer"),
                        firstText(body, "sessionId", "conversationId"),
                        firstText(responseBody, "traceId", stringValue(metadata, "traceId"),
                                stringValue(body, "traceId")),
                        stringValue(body, "agentId"));
        if ("EMBED_SESSION".equalsIgnoreCase(identitySource) && memoryOwner != null) {
            personalMemoryConversationService.rememberExplicitIfPresent(
                    validEmbedOwner(memoryOwner, identityTenantId, identityUserId), observation);
        } else {
            personalMemoryConversationService.rememberExplicitIfPresent(
                    identitySource, identityTenantId, identityUserId, observation);
        }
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

    private boolean knownNotToReadPersonalMemory(Map<String, Object> body) {
        String agent = firstText(body, "agentId", "keySlug");
        if (!StringUtils.hasText(agent)) {
            return false;
        }
        ReadPolicy policy = agentReadPolicies.get(agent);
        if (policy == null || System.currentTimeMillis() - policy.observedAtMs() > READ_POLICY_TTL_MS) {
            return false;
        }
        return !policy.read();
    }

    private void rememberReadPolicy(Map<String, Object> body,
                                    Map<String, Object> responseBody,
                                    Map<String, Object> memoryPolicy) {
        Boolean read = booleanValue(memoryPolicy.get("personalMemoryRead"));
        if (read == null) {
            return;
        }
        Map<String, Object> metadata = mapValue(responseBody == null ? null : responseBody.get("metadata"));
        ReadPolicy policy = new ReadPolicy(read, System.currentTimeMillis());
        for (String key : new String[] {
                stringValue(metadata, "agentId"), stringValue(metadata, "agentKey"),
                stringValue(body, "agentId"), stringValue(body, "keySlug")}) {
            if (StringUtils.hasText(key) && agentReadPolicies.size() < 10_000) {
                agentReadPolicies.put(key, policy);
            }
        }
    }

    private record ReadPolicy(boolean read, long observedAtMs) {
    }

    private static Map<String, Object> mapValue(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, item) -> result.put(String.valueOf(key), item));
        return result;
    }

    private static String firstText(Map<String, Object> body, String... keys) {
        for (String key : keys) {
            String value = stringValue(body, key);
            if (StringUtils.hasText(value)) return value;
        }
        return null;
    }

    private static String firstText(Map<String, Object> primary, String primaryKey,
                                    String fallback, String finalFallback) {
        String value = stringValue(primary, primaryKey);
        if (StringUtils.hasText(value)) return value;
        if (StringUtils.hasText(fallback)) return fallback;
        return finalFallback;
    }

    private static String stringValue(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        return value instanceof String text && StringUtils.hasText(text) ? text.trim() : null;
    }

    private static Boolean booleanValue(Object value) {
        if (value == null) return null;
        if (value instanceof Boolean bool) return bool;
        if ("true".equalsIgnoreCase(String.valueOf(value))) return true;
        if ("false".equalsIgnoreCase(String.valueOf(value))) return false;
        return null;
    }

    private static String normalizeBaseUrl(String value) {
        String normalized = value == null ? "" : value.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private static String trustedTenant(String identitySource, Map<String, Object> body) {
        if (!"EMBED_SESSION".equalsIgnoreCase(identitySource) || body == null) {
            return "default";
        }
        Object value = body.get("tenantId");
        String tenantId = value == null ? "" : String.valueOf(value).trim();
        return tenantId.isEmpty() ? "default" : tenantId;
    }
}
