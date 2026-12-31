package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static com.enterprise.ai.control.runtime.ControlRuntimeGovernanceSupport.normalizedText;
import static com.enterprise.ai.control.runtime.ControlRuntimeGovernanceSupport.requireAgentPayload;
import static com.enterprise.ai.control.runtime.ControlRuntimeGovernanceSupport.requireRuntimePermission;
import static com.enterprise.ai.control.runtime.ControlRuntimeGovernanceSupport.requireRuntimeProject;
import static com.enterprise.ai.control.runtime.ControlRuntimeGovernanceSupport.requireRuntimeResponseProject;

final class ControlRuntimeExecutionAndEvalSupport {

    private ControlRuntimeExecutionAndEvalSupport() {
    }

    static ResponseEntity<Void> clearAgentSession(ControlRuntimePublicController c,
                                                  String authorization,
                                                  String sessionId) {
        Optional<PlatformPrincipal> user = authenticatedAgentUser(c, authorization);
        if (user.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return c.trustedExecutionGateway.clearTrusted(
                sessionId, "AGENT", "default", trustedAgentUserId(c, user.get()));
    }

    static ResponseEntity<Map<String, Object>> runOpsCompare(ControlRuntimePublicController c,
                                                             String traceId,
                                                             String candidateTraceId) {
        PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.RUNOPS_READ);
        requireRuntimeResponseProject(
                c, session, PlatformPermissions.RUNOPS_READ, c.runtimeProxyClient.runOpsDetail(traceId));
        requireRuntimeResponseProject(
                c, session, PlatformPermissions.RUNOPS_READ, c.runtimeProxyClient.runOpsDetail(candidateTraceId));
        return c.runtimeProxyClient.runOpsCompare(traceId, candidateTraceId);
    }

    static ResponseEntity<Map<String, Object>> runOpsReplay(ControlRuntimePublicController c,
                                                            String traceId,
                                                            Map<String, Object> body) {
        PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.RUNOPS_OPERATE);
        requireRuntimeResponseProject(
                c, session, PlatformPermissions.RUNOPS_OPERATE, c.runtimeProxyClient.runOpsDetail(traceId));
        Map<String, Object> command = new LinkedHashMap<>();
        for (String field : List.of("messageOverride", "sessionId")) {
            if (body != null && body.containsKey(field)) command.put(field, body.get(field));
        }
        command.put("roles", session.roles());
        return c.runOpsReplayGateway.replay(traceId, command, trustedAgentUserId(c, session.user()));
    }

    static ResponseEntity<Object> gatewayAgentChat(ControlRuntimePublicController c,
                                                   String key,
                                                   Map<String, Object> body) {
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        if (body != null) {
            runtimeBody.putAll(body);
        }
        Map<?,?> row = executionTarget(c,key);
        if (c.runtimeManagementAccess.independent(row)) throw privateApp();
        key = row.get("id").toString();
        runtimeBody.put("agentId", key);
        runtimeBody.putIfAbsent("intentHint", "AGENT_GATEWAY_CHAT");
        runtimeBody.putIfAbsent("entryType", "GATEWAY");
        ResponseEntity<Map<String, Object>> response = c.runtimeProxyClient.executeAgent(runtimeBody);
        return ResponseEntity.status(response.getStatusCode())
                .headers(response.getHeaders())
                .body(response.getBody());
    }

    static ResponseEntity<Object> gatewayCatalog(ControlRuntimePublicController c, Long projectId) {
        ResponseEntity<Object> response = c.runtimeProxyClient.listAgents(projectId, null);
        if (!response.getStatusCode().is2xxSuccessful()) {
            return response;
        }
        Map<String, Object> catalog = new LinkedHashMap<>();
        catalog.put("agents", toGatewayAgentItems(c, response.getBody()));
        catalog.put("capabilities", List.of());
        return ResponseEntity.status(response.getStatusCode())
                .headers(response.getHeaders())
                .body(catalog);
    }

    private record EvalTarget(String id, String type, String projectCode) {}

    private static EvalTarget requireEvalTargetLookup(ControlRuntimePublicController c,
                                                       PlatformAuthenticatedSession session,
                                                       String targetId, String type) {
        boolean workflow = "WORKFLOW".equals(type);
        ResponseEntity<?> response = workflow ? c.runtimeProxyClient.getWorkflow(targetId)
                : c.trustedExecutionGateway.executionTarget(targetId);
        // A failed owner lookup must not fall through to a mutation or an unscoped list.
        if (response == null || !response.getStatusCode().is2xxSuccessful()
                || !(response.getBody() instanceof Map<?, ?> row) || !(row.get("id") instanceof String id)
                || id.isBlank() || (workflow && !targetId.equals(id))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无法核实评测目标及所属项目");
        }
        if (!workflow && c.runtimeManagementAccess.independent(row)) {
            c.runtimeManagementAccess.requireAction(session, PlatformPermissions.AGENT_EVALUATE, id, null, null);
        } else {
            requireRuntimeResponseProject(c, session, PlatformPermissions.AGENT_EVALUATE, response);
        }
        if (workflow) requireRuntimeResponseProject(c, session, PlatformPermissions.WORKFLOW_READ, response);
        return new EvalTarget(id, type, normalizedText(row.get("projectCode")));
    }

    static Map<String, Object> requireEvalTargetPayload(ControlRuntimePublicController c,
                                                         PlatformAuthenticatedSession session,
                                                         Map<String, Object> body) {
        if (body == null) throw invalidEvalTarget();
        String type = evalTargetType(body.get("targetType"));
        boolean workflow = "WORKFLOW".equals(type);
        if (!workflow && body.containsKey("workflowDraftRevision")) throw invalidEvalTarget();
        if (body.containsKey("agentId") || body.containsKey("workflowId")
                || !(body.get("targetId") instanceof String rawId) || !StringUtils.hasText(rawId)) {
            throw invalidEvalTarget();
        }
        String targetId = rawId.trim();
        EvalTarget target = requireEvalTargetLookup(c, session, targetId, type);
        String project = normalizedText(body.get("projectCode"));
        if (project != null && !project.equals(target.projectCode())) {
            throw invalidEvalTarget();
        }
        var command = new LinkedHashMap<>(body);
        command.put("targetType", type);
        command.put("targetId", target.id());
        if (project != null) command.put("projectCode", project);
        return command;
    }

    private static ResponseStatusException invalidEvalTarget() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "请提供唯一且与项目一致的评测目标");
    }

    private static String evalTargetType(Object value) {
        String type = normalizedText(value);
        if (type == null) throw invalidEvalTarget();
        type = type.toUpperCase(Locale.ROOT);
        if (!"AGENT".equals(type) && !"WORKFLOW".equals(type)) throw invalidEvalTarget();
        return type;
    }

    private static EvalTarget evalListTarget(ControlRuntimePublicController c, String targetId, String targetType) {
        String id = normalizedText(targetId);
        if (id == null) {
            requireRuntimeProject(c, PlatformPermissions.AGENT_EVALUATE, null, null);
            return new EvalTarget(null, targetType == null ? null : evalTargetType(targetType), null);
        }
        String type = evalTargetType(targetType);
        var session = requireRuntimePermission(c, PlatformPermissions.AGENT_EVALUATE);
        return requireEvalTargetLookup(c, session, id, type);
    }

    static ResponseEntity<Object> listEvalOpsDatasets(ControlRuntimePublicController c,
                                                      String targetId,
                                                      String targetType) {
        EvalTarget target = evalListTarget(c, targetId, targetType);
        return c.runtimeProxyClient.listEvalOpsDatasets("default", target.id(), target.type());
    }

    static ResponseEntity<Object> listEvalOpsExperiments(ControlRuntimePublicController c,
                                                         String targetId,
                                                         String targetType) {
        EvalTarget target = evalListTarget(c, targetId, targetType);
        return c.runtimeProxyClient.listEvalOpsExperiments("default", target.id(), target.type());
    }

    static String consoleActor(HttpServletRequest request) {
        Object candidate = request == null ? null
                : request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        if (!(candidate instanceof PlatformAuthenticatedSession session) || session.user() == null) {
            return "platform:unknown";
        }
        PlatformPrincipal user = session.user();
        return "platform:" + user.getId() + ":" + (StringUtils.hasText(user.getUsername())
                ? user.getUsername().trim() : "unknown");
    }

    static Map<String, Object> attestedEvalBody(HttpServletRequest request, Map<String, Object> body) {
        Object candidate = request == null ? null
                : request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        if (!(candidate instanceof PlatformAuthenticatedSession session) || session.user() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Platform session is required for EvalOps");
        }
        Map<String, Object> safe = body == null ? new LinkedHashMap<>() : new LinkedHashMap<>(body);
        for (String field : List.of(
                "tenantId", "createdBy", "targetSnapshotId", "targetFingerprint",
                "evaluationPolicy", "evalContext", "__runtimeEvalExecutionContext")) {
            safe.remove(field);
        }
        Object variants = safe.get("variants");
        if (variants instanceof Collection<?> values) {
            List<Map<String, Object>> sanitized = new ArrayList<>();
            for (Object value : values) {
                if (!(value instanceof Map<?, ?> raw) || raw.containsKey("variantKey")
                        || !(raw.get("key") instanceof String key) || !StringUtils.hasText(key)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "评测变体必须使用 key，不能传入 variantKey");
                }
                Map<String, Object> variant = new LinkedHashMap<>();
                for (String field : List.of("key", "displayName", "role", "configVersionId", "workflowVersionId")) {
                    if (raw.containsKey(field)) variant.put(field, raw.get(field));
                }
                sanitized.add(variant);
            }
            safe.put("variants", sanitized);
        }
        safe.put("tenantId", "default");
        PlatformPrincipal user = session.user();
        String username = StringUtils.hasText(user.getUsername()) ? user.getUsername().trim() : "unknown";
        safe.put("createdBy", "platform:" + user.getId() + ":" + username);
        return safe;
    }

    static ResponseEntity<Map<String, Object>> executeAgentWithServerIdentity(
            ControlRuntimePublicController c,
            String authorization,
            Map<String, Object> body,
            boolean detailed) {
        Map<String, Object> safeBody = body == null ? new LinkedHashMap<>() : new LinkedHashMap<>(body);
        safeBody.remove("__workflowExecutionIdentity");
        safeBody.remove("trustedIdentity");
        safeBody.remove("_trustedUserId");
        Object a2ui = safeBody.remove(A2uiNegotiation.KEY);
        Object catalogs = safeBody.remove(A2uiNegotiation.CAPABILITIES);

        Optional<PlatformPrincipal> user = authenticatedAgentUser(c, authorization);
        attestDebugTarget(c, safeBody, user, detailed);
        if (user.isPresent()) {
            String trustedUserId = trustedAgentUserId(c, user.get());
            attestPlatformAgentContext(safeBody, trustedUserId);
            A2uiNegotiation.declare(safeBody, a2ui, catalogs);
            return c.trustedExecutionGateway.executeTrusted(safeBody, "AGENT", trustedUserId);
        }
        if (detailed) {
            return c.runtimeProxyClient.executeAgentDetailed(safeBody);
        }
        return c.runtimeProxyClient.executeAgent(safeBody);
    }

    static ResponseEntity<StreamingResponseBody> executeAgentStreamWithServerIdentity(
            ControlRuntimePublicController c,
            String authorization,
            Map<String, Object> body) {
        Map<String, Object> safeBody = body == null ? new LinkedHashMap<>() : new LinkedHashMap<>(body);
        safeBody.remove("__workflowExecutionIdentity");
        safeBody.remove("trustedIdentity");
        safeBody.remove("_trustedUserId");
        Object a2ui = safeBody.remove(A2uiNegotiation.KEY);
        Object catalogs = safeBody.remove(A2uiNegotiation.CAPABILITIES);
        Optional<PlatformPrincipal> user = authenticatedAgentUser(c, authorization);
        attestDebugTarget(c, safeBody, user, false);
        StreamingResponseBody stream;
        if (user.isPresent()) {
            String trustedUserId = trustedAgentUserId(c, user.get());
            attestPlatformAgentContext(safeBody, trustedUserId);
            A2uiNegotiation.declare(safeBody, a2ui, catalogs);
            stream = outputStream -> c.trustedExecutionGateway.streamTrusted(
                    safeBody, "AGENT", trustedUserId, outputStream, SseStreamRelay.passthrough());
        } else {
            stream = outputStream -> c.runtimeAgentStreamProxy.stream(safeBody, outputStream);
        }
        return streamResponse(stream);
    }

    private static Map<?,?> executionTarget(ControlRuntimePublicController c, String lookup) {
        if (!StringUtils.hasText(lookup) || !lookup.matches("[A-Za-z0-9_.:-]{1,128}")
                || lookup.equals(".") || lookup.equals("..")) throw privateApp();
        ResponseEntity<?> response = c.trustedExecutionGateway.executionTarget(lookup);
        if (response == null || !response.getStatusCode().is2xxSuccessful()
                || !(response.getBody() instanceof Map<?,?> row) || !(row.get("id") instanceof String id)
                || !StringUtils.hasText(id)) throw privateApp();
        return row;
    }

    private static ResponseStatusException privateApp() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "请从获授权的应用入口访问");
    }

    private static void attestDebugTarget(ControlRuntimePublicController c,
                                          Map<String, Object> safeBody,
                                          Optional<PlatformPrincipal> user,
                                          boolean detailed) {
        safeBody.remove(ControlRuntimePublicController.DEBUG_CONFIG_VERSION_KEY);
        Long version = positiveLong(safeBody.remove("debugConfigVersionId"));
        boolean debug = version != null || "DEBUG".equalsIgnoreCase(normalizedText(safeBody.get("entryType")));
        if (debug && user.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Debugging requires a console login");
        }
        String lookup = normalizedText(safeBody.get("agentId"));
        if (!StringUtils.hasText(lookup)) lookup = normalizedText(safeBody.get("keySlug"));
        Map<?,?> target = executionTarget(c,lookup);
        String id = (String)target.get("id");
        safeBody.remove("keySlug");
        safeBody.remove("targetId");
        safeBody.put("agentId",id);
        if (c.runtimeManagementAccess.independent(target)) {
            if (user.isEmpty()
                    || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)
                    || !(attrs.getRequest().getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE)
                         instanceof PlatformAuthenticatedSession actor)) throw privateApp();
            if (debug) {
                c.runtimeManagementAccess.requireAction(actor,PlatformPermissions.AGENT_DEBUG,id,null,null);
            } else {
                if (detailed || !PersonalApplicationController.published("AGENT",target)) throw privateApp();
                c.runtimeManagementAccess.requireAction(actor,"agent:use",id,null,null);
            }
        } else if (debug) {
            var actor = requireRuntimePermission(c, PlatformPermissions.AGENT_DEBUG);
            requireAgentPayload(c, actor, PlatformPermissions.AGENT_DEBUG, safeBody);
        }
        if (version != null) safeBody.put(ControlRuntimePublicController.DEBUG_CONFIG_VERSION_KEY,version);
    }

    private static Long positiveLong(Object raw) {
        if (raw == null) return null;
        try {
            long value = raw instanceof Number number ? number.longValue() : Long.parseLong(String.valueOf(raw).trim());
            return value > 0 ? value : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    static Optional<PlatformPrincipal> authenticatedAgentUser(ControlRuntimePublicController c, String authorization) {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            Object candidate = attributes.getRequest()
                    .getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
            return candidate instanceof PlatformAuthenticatedSession session
                    ? Optional.ofNullable(session.user()) : Optional.empty();
        }
        return c.bearerAuthService.resolveBearerPrincipal(authorization);
    }

    private static void attestPlatformAgentContext(Map<String, Object> body, String trustedUserId) {
        List<String> roles = List.of();
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                && attributes.getRequest().getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE)
                instanceof PlatformAuthenticatedSession session) {
            roles = session.roles();
        }
        Map<String, Object> attested = Map.of("tenantId", "default", "roles", roles, "userId", trustedUserId);
        body.putAll(attested);
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (body.get("metadata") instanceof Map<?, ?> supplied) {
            supplied.forEach((key, value) -> metadata.put(String.valueOf(key), value));
        }
        metadata.remove(A2uiNegotiation.KEY);
        metadata.remove(A2uiNegotiation.CAPABILITIES);
        metadata.putAll(attested);
        body.put("metadata", metadata);
    }

    static String trustedAgentUserId(ControlRuntimePublicController c, PlatformPrincipal user) {
        return c.personalMemoryIdentityResolver
                .resolveAttestedPlatformPrincipal(user, null, "default")
                .runtimeUserId();
    }

    private static ResponseEntity<StreamingResponseBody> streamResponse(StreamingResponseBody stream) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache().noTransform())
                .header("X-Accel-Buffering", "no")
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(stream);
    }

    private static List<Map<String, Object>> toGatewayAgentItems(ControlRuntimePublicController c, Object runtimeBody) {
        List<Map<String, Object>> agents = new ArrayList<>();
        if (!(runtimeBody instanceof Collection<?> items)) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Runtime Agent list is unavailable");
        }
        for (Object value : items) {
            if (!(value instanceof Map<?, ?> source)) {
                continue;
            }
            if (c.runtimeManagementAccess.independent(source)) continue;
            if (!isGatewayAgentEnabled(source) || !isCatalogVisible(source.get("visibility"))) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", source.get("id"));
            item.put("keySlug", source.get("keySlug"));
            item.put("name", source.get("name"));
            item.put("projectCode", source.get("projectCode"));
            item.put("visibility", source.get("visibility"));
            agents.add(item);
        }
        return agents;
    }

    private static boolean isGatewayAgentEnabled(Map<?, ?> agent) {
        Object enabled = agent.get("enabled");
        return enabled == null || Boolean.TRUE.equals(enabled)
                || "true".equalsIgnoreCase(String.valueOf(enabled));
    }

    private static boolean isCatalogVisible(Object visibility) {
        if (visibility == null || String.valueOf(visibility).isBlank()) {
            return true;
        }
        return !"PRIVATE".equalsIgnoreCase(String.valueOf(visibility).trim());
    }
}
