package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.common.agent.HostedAgentAccess;

import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionEventSink;
import com.enterprise.ai.runtime.api.AgentStreamExecutor;
import com.enterprise.ai.runtime.api.AgentStreamResponse;
import com.enterprise.ai.runtime.api.AgentExecutionResponse;
import com.enterprise.ai.runtime.api.SseHeartbeatSupport;
import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.supervisor.RuntimeAgentExecutionService;
import com.enterprise.ai.runtime.agent.RuntimeAgentModels;
import com.enterprise.ai.runtime.execution.TrustedControlTiming;
import com.enterprise.ai.runtime.execution.EmbedPageContext;
import com.enterprise.ai.runtime.execution.TrustedPersonalMemoryContext;
import com.enterprise.ai.runtime.interaction.a2ui.AgentUiTurn;
import com.enterprise.ai.runtime.execution.AgentInputSessionService;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import com.enterprise.ai.runtime.memory.RuntimeSessionRetentionException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import static com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders.IDENTITY_SOURCE_A2A_REMOTE_AGENT;

/**
 * HMAC-authenticated Control→Runtime Agent execute entry (sync + SSE).
 * Trusted identity is taken only from verified internal auth headers, never from public body fields.
 */
@RestController
@Slf4j
public class RuntimeAgentExecutionInternalController {

    private static final long DEFAULT_HEARTBEAT_INTERVAL_MS = 8_000L;

    private final RuntimeAgentExecutionService agentExecutionService;
    private final SseHeartbeatSupport heartbeatSupport;
    private final AgentStreamExecutor streamExecutor;
    private final long agentStreamHeartbeatIntervalMs;

    public RuntimeAgentExecutionInternalController(
            RuntimeAgentExecutionService agentExecutionService,
            SseHeartbeatSupport heartbeatSupport, long agentStreamHeartbeatIntervalMs) {
        this(agentExecutionService, heartbeatSupport, agentStreamHeartbeatIntervalMs, new AgentStreamExecutor(2));
    }

    @Autowired
    public RuntimeAgentExecutionInternalController(
            RuntimeAgentExecutionService agentExecutionService,
            SseHeartbeatSupport heartbeatSupport,
            @Value("${reachai.runtime.agent-stream.heartbeat-interval-ms:8000}")
            long agentStreamHeartbeatIntervalMs, AgentStreamExecutor streamExecutor) {
        this.streamExecutor = streamExecutor;
        this.agentExecutionService = agentExecutionService;
        this.heartbeatSupport = heartbeatSupport == null ? new SseHeartbeatSupport() : heartbeatSupport;
        this.agentStreamHeartbeatIntervalMs = agentStreamHeartbeatIntervalMs > 0
                ? agentStreamHeartbeatIntervalMs
                : DEFAULT_HEARTBEAT_INTERVAL_MS;
    }

    private static boolean a2uiAllowed(TrustedAgentExecuteRequest request, WorkflowExecutionIdentity identity) {
        return request != null && "1.0".equals(request.a2uiVersion()) && identity != null && identity.userTrusted()
                && (identity.source() == WorkflowExecutionIdentity.Source.AGENT
                    || identity.source() == WorkflowExecutionIdentity.Source.EMBED_SESSION);
    }

    @PostMapping("/internal/runtime/agents/chat-options")
    public ResponseEntity<RuntimeAgentModels.ChatOptions> chatOptions(HttpServletRequest httpRequest,
                                                                     @RequestBody TrustedAgentExecuteRequest request) {
        if (!(httpRequest.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR) instanceof VerifiedInternalServiceAuth auth)
                || !com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders.CALLER_CONTROL.equals(auth.caller())
                || request == null || request.body() == null) return ResponseEntity.status(403).build();
        var body = request.body();
        if (!(body.get("agentId") instanceof String id) || id.isBlank()) return ResponseEntity.badRequest().build();
        WorkflowExecutionIdentity identity;
        if ("HOSTED_APP".equals(auth.identitySource())) {
            // Pre-session lookup. No host credentials or business capability is issued by this endpoint.
            if (!"HOSTED_APP".equals(body.get("entryType")) || body.containsKey("hostAccess")
                    || body.containsKey("userId") && !auth.identityUserId().equals(body.get("userId"))
                    || !(body.get("agentConfigVersionId") instanceof Number version)) return ResponseEntity.status(403).build();
            try {
                identity = WorkflowExecutionIdentity.personalAgent(auth.identityUserId(), id, Long.valueOf(version.toString()));
            } catch (IllegalArgumentException invalid) {
                return ResponseEntity.status(403).build();
            }
        } else {
            identity = requireVerifiedIdentity(httpRequest, request);
            if (identity == null || identity.source() != WorkflowExecutionIdentity.Source.EMBED_SESSION
                    || !identity.userTrusted() || !identity.projectCode().equals(body.get("projectCode")))
                return ResponseEntity.status(403).build();
        }
        var options = agentExecutionService.chatOptions(id, identity);
        return options == null ? ResponseEntity.notFound().build()
                : ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(options);
    }

    @PostMapping("/internal/runtime/agents/active-input")
    public ResponseEntity<Map<String, Object>> activeInput(HttpServletRequest httpRequest,
                                                           @RequestBody TrustedAgentExecuteRequest request) {
        WorkflowExecutionIdentity identity = requireVerifiedIdentity(httpRequest, request);
        if (!a2uiAllowed(request, identity) || identity.source() != WorkflowExecutionIdentity.Source.EMBED_SESSION
                || request.body() == null) return ResponseEntity.status(403).build();
        try {
            var ui = agentExecutionService.activeInput(request.body(), identity);
            return ui.isEmpty() ? ResponseEntity.notFound().build() : ResponseEntity.ok(Map.of(request.body().containsKey("uiSubmit") ? "receipt" : "uiRequest", ui));
        } catch (AgentInputSessionService.InputException ex) {
            if ("AGENT_INPUT_EXPIRED".equals(ex.code())) return ResponseEntity.status(410).body(Map.of("code", ex.code()));
            return ResponseEntity.notFound().build();
        }
    }

    @PostMapping("/internal/runtime/agents/execute")
    public ResponseEntity<Map<String, Object>> execute(HttpServletRequest httpRequest,
                                                       @RequestBody TrustedAgentExecuteRequest request) {
        WorkflowExecutionIdentity identity = requireVerifiedIdentity(httpRequest, request);
        if (identity == null) {
            return ResponseEntity.status(401).body(Map.of(
                    "success", false,
                    "code", "RUNTIME_INTERNAL_AUTH_REQUIRED",
                    "answer", "internal service authentication failed"));
        }
        if (request == null || request.body() == null) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "answer", "body is required",
                    "metadata", Map.of("code", "RUNTIME_AGENT_BODY_REQUIRED")));
        }
        Map<String, Object> rawBody = new LinkedHashMap<>(request.body());
        if (identity.isPersonal()) {
            // No console debugging, UI continuation, memory, session or caller-supplied role in the personal channel.
            var personal = new LinkedHashMap<String, Object>(Map.of("agentId", identity.personalRootId(), "message", rawBody.get("message"),
                            "entryType", identity.hostAccess() == null ? "PERSONAL_APP" : "HOSTED_APP",
                            "userId", identity.userId(), "tenantId", "default",
                            "roles", java.util.List.of()));
            if (identity.hostAccess() != null && rawBody.containsKey("modelInstanceId"))
                personal.put("modelInstanceId", rawBody.get("modelInstanceId"));
            return AgentExecutionResponse.responseForAgentResult(agentExecutionService.execute(
                    personal, false, RuntimeAgentExecutionEventSink.NOOP,
                    RuntimeAgentExecutionCancellation.NOOP, identity));
        }
        // Extract only after HMAC/nonce/identity verification above succeeded.
        TrustedControlTiming controlTiming = TrustedControlTiming.extractAndRemoveFromBody(rawBody);
        Long debugConfigVersionId = extractDebugConfigVersionId(rawBody, identity);
        Map<String, Object> body = sanitizePublicBody(rawBody);
        if (a2uiAllowed(request, identity)) {
            body.put(AgentUiTurn.KEY, AgentUiTurn.Capability.BASIC_V1);
            if (request.resultComponents() != null) body.put(AgentUiTurn.CATALOG_KEY, request.resultComponents());
            if (request.typedInput()) body.put(AgentUiTurn.TYPED_KEY, AgentUiTurn.Capability.BASIC_V1);
        }
        EmbedPageContext.attach(body, identity, request == null ? null : request.embedPage());
        Map<String, Object> result = agentExecutionService.execute(
                body,
                false,
                RuntimeAgentExecutionEventSink.NOOP,
                RuntimeAgentExecutionCancellation.NOOP,
                identity,
                controlTiming,
                debugConfigVersionId);
        return AgentExecutionResponse.responseForAgentResult(result);
    }

    @PostMapping("/internal/runtime/documents/execute")
    public ResponseEntity<Map<String, Object>> executeDocument(HttpServletRequest httpRequest,
                                                               @RequestBody TrustedAgentExecuteRequest request) {
        WorkflowExecutionIdentity identity = requireVerifiedIdentity(httpRequest, request);
        if (identity == null || identity.source() != WorkflowExecutionIdentity.Source.AGENT
                || !StringUtils.hasText(identity.userId())) {
            return ResponseEntity.status(401).body(Map.of("success", false, "answer", "文档会话无效"));
        }
        return AgentExecutionResponse.responseForAgentResult(agentExecutionService.executeDocument(request.body(), identity));
    }

    @DeleteMapping("/internal/runtime/agents/sessions/{sessionId}")
    public ResponseEntity<Void> clearSession(HttpServletRequest httpRequest,
                                             @PathVariable String sessionId,
                                             @RequestBody(required = false) ScopedClearIdentity scope) {
        WorkflowExecutionIdentity identity = requireVerifiedIdentity(httpRequest, null);
        if (identity == null) {
            return ResponseEntity.status(401).build();
        }
        if (identity.source() == WorkflowExecutionIdentity.Source.EMBED_SESSION) {
            if (scope == null || !StringUtils.hasText(scope.projectCode())
                    || !scope.projectCode().trim().matches("(?i)[a-z0-9._:-]{1,96}")) {
                return ResponseEntity.status(401).build();
            }
            identity = WorkflowExecutionIdentity.fromEmbedSession(
                    identity.tenantId(), null, scope.projectCode(), identity.userId());
        }
        try {
            agentExecutionService.clearSession(sessionId, identity);
            return ResponseEntity.noContent().build();
        } catch (RuntimeSessionRetentionException lifecycle) {
            return ResponseEntity.status(lifecycle.status()).build();
        }
    }

    public record ScopedClearIdentity(String projectCode) { }

    @PostMapping(value = "/internal/runtime/agents/execute/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> executeStream(HttpServletRequest httpRequest,
                                                    @RequestBody TrustedAgentExecuteRequest request) {
        WorkflowExecutionIdentity identity = requireVerifiedIdentity(httpRequest, request);
        if (identity == null) {
            SseEmitter rejected = new SseEmitter(0L);
            try {
                rejected.send(SseEmitter.event()
                        .name("execution.error")
                        .data(Map.of(
                                "success", false,
                                "code", "RUNTIME_INTERNAL_AUTH_REQUIRED",
                                "message", "internal service authentication failed")));
                rejected.complete();
            } catch (IOException ignored) {
                rejected.completeWithError(ignored);
            }
            return ResponseEntity.status(401)
                    .contentType(MediaType.TEXT_EVENT_STREAM)
                    .body(rejected);
        }
        Map<String, Object> rawBody = new LinkedHashMap<>(request == null || request.body() == null
                ? Map.of()
                : request.body());
        // Extract only after HMAC/nonce/identity verification above succeeded.
        TrustedControlTiming controlTiming = TrustedControlTiming.extractAndRemoveFromBody(rawBody);
        Long debugConfigVersionId = extractDebugConfigVersionId(rawBody, identity);
        Map<String, Object> body = sanitizePublicBody(rawBody);
        if (a2uiAllowed(request, identity)) {
            body.put(AgentUiTurn.KEY, AgentUiTurn.Capability.BASIC_V1);
            if (request.resultComponents() != null) body.put(AgentUiTurn.CATALOG_KEY, request.resultComponents());
            if (request.typedInput()) body.put(AgentUiTurn.TYPED_KEY, AgentUiTurn.Capability.BASIC_V1);
        }
        EmbedPageContext.attach(body, identity, request == null ? null : request.embedPage());
        WorkflowExecutionIdentity trustedIdentity = identity;
        TrustedControlTiming trustedTiming = controlTiming;
        return AgentStreamResponse.start(streamExecutor, heartbeatSupport, agentStreamHeartbeatIntervalMs,
                "InternalAgentStream", (emitter, cancellation) -> streamAgentExecution(
                        emitter, body, cancellation, trustedIdentity, trustedTiming, debugConfigVersionId));
    }

    private void streamAgentExecution(SseEmitter emitter,
                                      Map<String, Object> request,
                                      RuntimeAgentExecutionCancellation cancellation,
                                      WorkflowExecutionIdentity identity,
                                      TrustedControlTiming controlTiming,
                                      Long debugConfigVersionId) {
        try {
            Map<String, Object> started = new LinkedHashMap<>();
            putIfPresent(started, "agentId", request.get("agentId"));
            putIfPresent(started, "sessionId", request.get("sessionId"));
            sendEvent(emitter, "execution.started", started, cancellation);
            if (cancellation.isCancelled()) {
                return;
            }
            Map<String, Object> result = agentExecutionService.execute(
                    request,
                    true,
                    (event, data) -> sendEvent(emitter, event, data, cancellation),
                    cancellation,
                    identity,
                    controlTiming,
                    debugConfigVersionId);
            if (cancellation.isCancelled()) {
                return;
            }
            AgentExecutionResponse.emitTerminal(result, request, false,
                    (event, data) -> sendEvent(emitter, event, data, cancellation));
            if (!cancellation.isCancelled()) emitter.complete();
        } catch (Exception ex) {
            if (cancellation.isCancelled()) {
                return;
            }
            log.warn("[InternalAgentStream] execution failed", ex);
            try {
                sendEvent(emitter, "execution.error", Map.of(
                        "code", "AGENT_STREAM_FAILED",
                        "message", ex.getMessage() == null ? "stream failed" : ex.getMessage()), cancellation);
                if (!cancellation.isCancelled()) {
                    emitter.complete();
                }
            } catch (Exception sendError) {
                cancellation.cancel();
                emitter.completeWithError(ex);
            }
        }
    }

    /**
     * Identity is constructed only from cryptographically verified auth attributes.
     * Body identity payload must match signed headers when present; otherwise rejected.
     */
    private static WorkflowExecutionIdentity requireVerifiedIdentity(HttpServletRequest httpRequest,
                                                                    TrustedAgentExecuteRequest request) {
        Object attr = httpRequest == null ? null : httpRequest.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR);
        if (!(attr instanceof VerifiedInternalServiceAuth verified)) {
            return null;
        }
        if (request != null && request.identity() != null) {
            TrustedIdentityPayload payload = request.identity();
            String bodySource = payload.source() == null ? "" : payload.source().trim().toUpperCase(Locale.ROOT);
            String bodyTenantId = payload.tenantId() == null ? "" : payload.tenantId().trim();
            String bodyUserId = payload.userId() == null ? "" : payload.userId().trim();
            String authTenantId = verified.identityTenantId() == null ? "" : verified.identityTenantId();
            String authUserId = verified.identityUserId() == null ? "" : verified.identityUserId();
            if (StringUtils.hasText(bodySource) && !bodySource.equals(verified.identitySource())) {
                return null;
            }
            if (StringUtils.hasText(bodyUserId) && !bodyUserId.equals(authUserId)) {
                return null;
            }
            if (StringUtils.hasText(bodyTenantId) && !bodyTenantId.equals(authTenantId)) {
                return null;
            }
        }
        boolean hosted = "HOSTED_APP".equals(verified.identitySource());
        if (hosted || "PERSONAL_APP".equals(verified.identitySource())) {
            var body = request == null ? null : request.body();
            if (body == null || !verified.identitySource().equals(body.get("entryType"))
                    || !verified.identityUserId().equals(body.get("userId"))
                    || !(body.get("agentId") instanceof String id)
                    || !(body.get("agentConfigVersionId") instanceof Number version)
                    || !(body.get("message") instanceof String message) || message.isBlank()) return null;
            try {
                if (hosted) return WorkflowExecutionIdentity.hostedAgent(verified.identityUserId(), id,
                        Long.valueOf(version.toString()), new com.fasterxml.jackson.databind.ObjectMapper()
                                .convertValue(body.get("hostAccess"), HostedAgentAccess.class));
                if (body.containsKey("hostAccess")) return null;
                return WorkflowExecutionIdentity.personalAgent(verified.identityUserId(), id, Long.valueOf(version.toString()));
            } catch (IllegalArgumentException malformed) { return null; }
        }
        String businessProject = request != null && request.identity() != null
                && "EMBED_SESSION".equals(verified.identitySource())
                ? request.identity().projectCode() : null;
        if (request != null && "EMBED_SESSION".equals(verified.identitySource())
                && (!StringUtils.hasText(businessProject)
                    || !businessProject.trim().matches("(?i)[a-z0-9._:-]{1,96}"))) {
            return null;
        }
        java.util.List<String> roles = java.util.List.of();
        if (request != null && request.identity() != null && "EMBED_SESSION".equals(verified.identitySource())) {
            roles = trustedRoles(request.identity().roles());
            if (roles == null) return null;
        }
        return resolveIdentity(
                verified.identitySource(), verified.identityTenantId(), verified.identityUserId(), businessProject, roles);
    }

    private static WorkflowExecutionIdentity resolveIdentity(String source, String tenantId, String userId,
                                                              String businessProject, java.util.List<String> roles) {
        if (!StringUtils.hasText(source)) {
            return null;
        }
        String normalized = source.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "EMBED_SESSION" -> StringUtils.hasText(userId)
                    ? WorkflowExecutionIdentity.fromEmbedSession(tenantId, null, businessProject, userId, roles)
                    : null;
            case "AGENT" -> StringUtils.hasText(userId)
                    ? WorkflowExecutionIdentity.fromAgent(tenantId, null, null, userId)
                    : WorkflowExecutionIdentity.fromAgent(tenantId, null, null, null);
            case IDENTITY_SOURCE_A2A_REMOTE_AGENT -> StringUtils.hasText(userId)
                    ? WorkflowExecutionIdentity.fromA2aRemoteAgent(tenantId, null, null, userId)
                    : null;
            default -> null;
        };
    }

    private static java.util.List<String> trustedRoles(java.util.List<String> roles) {
        if (roles == null) return java.util.List.of();
        if (roles.size() > 100) return null;
        for (String role : roles) {
            if (!StringUtils.hasText(role) || role.length() > 128) return null;
        }
        return roles.stream().map(String::trim).toList();
    }

    /**
     * Control sets the debug target only for a console user it checked for {@code agent:debug};
     * the key is honoured only on the platform-console (AGENT) identity and removed otherwise.
     */
    private static Long extractDebugConfigVersionId(Map<String, Object> body,
                                                    WorkflowExecutionIdentity identity) {
        Object raw = body.remove(RuntimeAgentExecutionService.DEBUG_CONFIG_VERSION_KEY);
        if (raw == null || identity == null || identity.source() != WorkflowExecutionIdentity.Source.AGENT) {
            return null;
        }
        if (raw instanceof Number number) {
            return number.longValue() > 0 ? number.longValue() : null;
        }
        try {
            long parsed = Long.parseLong(String.valueOf(raw).trim());
            return parsed > 0 ? parsed : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static Map<String, Object> sanitizePublicBody(Map<String, Object> body) {
        Map<String, Object> safe = new LinkedHashMap<>(body);
        safe.remove("__workflowExecutionIdentity");
        safe.remove("trustedIdentity");
        safe.remove("a2uiVersion");
        safe.remove(AgentUiTurn.KEY);
        safe.remove(AgentUiTurn.CATALOG_KEY);
        safe.remove(AgentUiTurn.TYPED_KEY);
        safe.remove("typedInput");
        safe.remove("a2uiCapabilities");
        safe.remove("_trustedUserId");
        safe.remove("__memoryTurnId");
        safe.remove("__memoryUserMessage");
        safe.remove("personalMemory");
        safe.remove("personalMemoryContext");
        safe.remove("__personalMemory");
        // Timing is extracted separately after auth; never leave forgeable keys on the body.
        safe.remove("controlTiming");
        safe.remove("workspaceResult");
        safe.keySet().removeIf(key -> key != null && key.startsWith("control."));
        if (safe.get("metadata") instanceof Map<?, ?> rawMeta) {
            Map<String, Object> metadata = new LinkedHashMap<>();
            rawMeta.forEach((k, v) -> {
                String key = k == null ? null : String.valueOf(k);
                if (key != null && !key.startsWith("control.") && !"controlTiming".equals(key)
                        && !"a2uiVersion".equals(key) && !AgentUiTurn.KEY.equals(key) && !AgentUiTurn.CATALOG_KEY.equals(key)
                        && !AgentUiTurn.TYPED_KEY.equals(key) && !"typedInput".equals(key)
                        && !"a2uiCapabilities".equals(key) && !"workspaceResult".equals(key)) {
                    metadata.put(key, v);
                }
            });
            if (metadata.isEmpty()) {
                safe.remove("metadata");
            } else {
                safe.put("metadata", metadata);
            }
        }
        return safe;
    }

    private void sendEvent(SseEmitter emitter,
                           String event,
                           Object data,
                           RuntimeAgentExecutionCancellation cancellation) {
        if (cancellation != null && cancellation.isCancelled()) {
            return;
        }
        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event().name(event).data(data));
            }
        } catch (IOException ex) {
            if (cancellation != null) {
                cancellation.cancel();
            }
        }
    }

    private static void putIfPresent(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    public record TrustedAgentExecuteRequest(
            Map<String, Object> body,
            TrustedIdentityPayload identity,
            TrustedPersonalMemoryContext personalMemory,
            Map<String, Object> embedPage,
            String a2uiVersion,
            java.util.List<String> resultComponents,
            boolean typedInput
    ) {
        public TrustedAgentExecuteRequest {
            personalMemory = personalMemory == null ? TrustedPersonalMemoryContext.empty() : personalMemory;
        }
    }

    /**
     * Identity envelope echoed by Control for cross-check against signed headers.
     * Trust flags are never accepted from JSON.
     */
    public record TrustedIdentityPayload(
            String source,
            String tenantId,
            String userId,
            String projectCode,
            java.util.List<String> roles
    ) {
    }
}
