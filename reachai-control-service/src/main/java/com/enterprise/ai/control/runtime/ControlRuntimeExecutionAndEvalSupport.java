package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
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
import java.util.Map;
import java.util.Optional;

import static com.enterprise.ai.control.runtime.ControlRuntimeGovernanceSupport.normalizedText;
import static com.enterprise.ai.control.runtime.ControlRuntimeGovernanceSupport.requireAgentPayload;
import static com.enterprise.ai.control.runtime.ControlRuntimeGovernanceSupport.requireRuntimeBodyProject;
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
        if (c.trustedExecutionGateway == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        return c.trustedExecutionGateway.clearTrusted(
                sessionId, "AGENT", "default", trustedAgentUserId(c, user.get()));
    }

    static ResponseEntity<Object> listGuardDecisions(ControlRuntimePublicController c,
                                                     String traceId,
                                                     String decisionType,
                                                     String targetKind,
                                                     String targetName,
                                                     String decision,
                                                     String from,
                                                     String to,
                                                     int limit) {
        if (c.runtimeManagementAccess != null && StringUtils.hasText(traceId)) {
            PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.RUNOPS_READ);
            requireRuntimeResponseProject(
                    c, session, PlatformPermissions.RUNOPS_READ, c.runtimeProxyClient.runOpsDetail(traceId));
        } else {
            requireRuntimeProject(c, PlatformPermissions.RUNOPS_READ, null, null);
        }
        return c.runtimeProxyClient.listGuardDecisions(
                traceId, decisionType, targetKind, targetName, decision, from, to, limit);
    }

    static ResponseEntity<Map<String, Object>> runOpsCompare(ControlRuntimePublicController c,
                                                             String traceId,
                                                             String candidateTraceId) {
        if (c.runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.RUNOPS_READ);
            requireRuntimeResponseProject(
                    c, session, PlatformPermissions.RUNOPS_READ, c.runtimeProxyClient.runOpsDetail(traceId));
            requireRuntimeResponseProject(
                    c, session, PlatformPermissions.RUNOPS_READ, c.runtimeProxyClient.runOpsDetail(candidateTraceId));
        }
        return c.runtimeProxyClient.runOpsCompare(traceId, candidateTraceId);
    }

    static ResponseEntity<Map<String, Object>> runOpsReplay(ControlRuntimePublicController c,
                                                            String traceId,
                                                            Map<String, Object> body) {
        if (c.runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.RUNOPS_OPERATE);
            requireRuntimeResponseProject(
                    c, session, PlatformPermissions.RUNOPS_OPERATE, c.runtimeProxyClient.runOpsDetail(traceId));
            if (c.runOpsReplayGateway == null) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Trusted replay gateway is unavailable");
            }
            Map<String, Object> command = new LinkedHashMap<>();
            for (String field : List.of("messageOverride", "sessionId")) {
                if (body != null && body.containsKey(field)) command.put(field, body.get(field));
            }
            command.put("roles", session.roles());
            return c.runOpsReplayGateway.replay(traceId, command, trustedAgentUserId(c, session.user()));
        }
        return c.runtimeProxyClient.runOpsReplay(traceId, body);
    }

    static ResponseEntity<Object> gatewayAgentChat(ControlRuntimePublicController c,
                                                   String key,
                                                   Map<String, Object> body) {
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        if (body != null) {
            runtimeBody.putAll(body);
        }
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
        catalog.put("agents", toGatewayAgentItems(response.getBody()));
        catalog.put("capabilities", List.of());
        return ResponseEntity.status(response.getStatusCode())
                .headers(response.getHeaders())
                .body(catalog);
    }

    static void requireEvalTargetLookup(ControlRuntimePublicController c,
                                        PlatformAuthenticatedSession session,
                                        String permission,
                                        String targetId,
                                        String targetType) {
        if (c.runtimeManagementAccess == null) return;
        boolean workflowTarget = "WORKFLOW".equalsIgnoreCase(normalizedText(targetType))
                || (!StringUtils.hasText(targetType) && StringUtils.hasText(targetId) && targetId.startsWith("wf_"));
        ResponseEntity<Object> response = workflowTarget
                ? c.runtimeProxyClient.getWorkflow(targetId)
                : c.runtimeProxyClient.getAgent(targetId);
        requireRuntimeResponseProject(c, session, permission, response);
    }

    static void requireEvalTargetPayload(ControlRuntimePublicController c,
                                         PlatformAuthenticatedSession session,
                                         String permission,
                                         Map<String, Object> body) {
        if (c.runtimeManagementAccess == null) return;
        String targetType = normalizedText(body == null ? null : body.get("targetType"));
        String targetId = normalizedText(body == null ? null : body.get("targetId"));
        if (!StringUtils.hasText(targetId)) {
            targetId = normalizedText(body == null ? null
                    : ("WORKFLOW".equalsIgnoreCase(targetType) ? body.get("workflowId") : body.get("agentId")));
        }
        if (StringUtils.hasText(targetId)) {
            requireEvalTargetLookup(c, session, permission, targetId, targetType);
            return;
        }
        requireRuntimeBodyProject(c, session, permission, body);
    }

    static ResponseEntity<Object> listEvalOpsDatasets(ControlRuntimePublicController c,
                                                      String targetId,
                                                      String targetType) {
        if (StringUtils.hasText(targetId) && c.runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.AGENT_EVALUATE);
            requireEvalTargetLookup(c, session, PlatformPermissions.AGENT_EVALUATE, targetId, targetType);
        } else {
            requireRuntimeProject(c, PlatformPermissions.AGENT_EVALUATE, null, null);
        }
        return c.runtimeProxyClient.listEvalOpsDatasets("default", targetId);
    }

    static ResponseEntity<Object> listEvalOpsExperiments(ControlRuntimePublicController c,
                                                         String targetId,
                                                         String targetType) {
        if (StringUtils.hasText(targetId) && c.runtimeManagementAccess != null) {
            PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.AGENT_EVALUATE);
            requireEvalTargetLookup(c, session, PlatformPermissions.AGENT_EVALUATE, targetId, targetType);
        } else {
            requireRuntimeProject(c, PlatformPermissions.AGENT_EVALUATE, null, null);
        }
        return c.runtimeProxyClient.listEvalOpsExperiments("default", targetId);
    }

    static ResponseEntity<Map<String, Object>> projectEvalSummary(ControlRuntimePublicController c,
                                                                  String projectCode) {
        String code = normalizedText(projectCode);
        PlatformAuthenticatedSession session = code == null
                ? requireRuntimePermission(c, PlatformPermissions.AGENT_EVALUATE)
                : requireRuntimeProject(c, PlatformPermissions.AGENT_EVALUATE, null, code);
        ResponseEntity<Map<String, Object>> response = c.runtimeProxyClient.projectEvalSummary(code);
        if (c.runtimeManagementAccess == null || response == null || response.getBody() == null
                || !(response.getBody().get("projects") instanceof Collection<?> rows)) {
            return response;
        }
        List<Object> visible = new ArrayList<>();
        for (Object row : rows) {
            Object setting = row instanceof Map<?, ?> map ? map.get("setting") : null;
            String rowProject = setting instanceof Map<?, ?> values ? normalizedText(values.get("projectCode")) : null;
            if (c.runtimeManagementAccess.allowsProject(session, PlatformPermissions.AGENT_EVALUATE, rowProject)) {
                visible.add(row);
            }
        }
        Map<String, Object> body = new LinkedHashMap<>(response.getBody());
        body.put("projects", visible);
        return ResponseEntity.status(response.getStatusCode()).body(body);
    }

    static ResponseEntity<Object> saveProjectEvalSetting(ControlRuntimePublicController c,
                                                         HttpServletRequest request,
                                                         String projectCode,
                                                         Map<String, Object> body) {
        requireRuntimeProject(c, PlatformPermissions.AGENT_EVALUATE, null, projectCode);
        requireRuntimeProject(c, PlatformPermissions.AGENT_WRITE, null, projectCode);
        Map<String, Object> safe = new LinkedHashMap<>();
        Map<String, Object> source = body == null ? Map.of() : body;
        if (Boolean.TRUE.equals(source.get("autoEnableReadonlyFlows"))) {
            requireRuntimeProject(c, PlatformPermissions.AGENT_PUBLISH, null, projectCode);
            requireRuntimeProject(c, PlatformPermissions.WORKFLOW_PUBLISH, null, projectCode);
        }
        for (String field : List.of("agentId", "evalUserId", "tenantId", "enabled", "runHour", "questionCount",
                "autoEnableReadonlyFlows")) {
            if (source.containsKey(field)) safe.put(field, source.get(field));
        }
        safe.put("updatedBy", consoleActor(request));
        return c.runtimeProxyClient.saveProjectEvalSetting(projectCode, safe);
    }

    static ResponseEntity<Object> createProjectEvalPlatformAccount(ControlRuntimePublicController c,
                                                                   HttpServletRequest request,
                                                                   String projectCode) {
        requireRuntimeProject(c, PlatformPermissions.AGENT_EVALUATE, null, projectCode);
        requireRuntimeProject(c, PlatformPermissions.AGENT_WRITE, null, projectCode);
        if (c.employeeProtocol == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "员工能力服务不可用");
        }
        String account;
        try {
            account = c.employeeProtocol.ensurePlatformEvalAccount("default", projectCode);
        } catch (McpDomainException refused) {
            return ResponseEntity.badRequest().body(Map.of("code", refused.code(), "message", refused.getMessage()));
        }
        Map<String, Object> safe = new LinkedHashMap<>();
        safe.put("evalUserId", account);
        safe.put("tenantId", "");
        safe.put("updatedBy", consoleActor(request));
        return c.runtimeProxyClient.saveProjectEvalSetting(projectCode, safe);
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
                if (!(value instanceof Map<?, ?> raw)) continue;
                Map<String, Object> variant = new LinkedHashMap<>();
                for (String field : List.of("key", "variantKey", "displayName", "role", "configVersionId", "workflowVersionId")) {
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

        Optional<PlatformPrincipal> user = authenticatedAgentUser(c, authorization);
        attestDebugTarget(c, safeBody, user);
        if (user.isPresent() && c.trustedExecutionGateway != null) {
            String trustedUserId = trustedAgentUserId(c, user.get());
            attestPlatformAgentContext(safeBody, trustedUserId);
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
        if (c.runtimeAgentStreamProxy == null) {
            throw new IllegalStateException("Runtime stream proxy is not configured");
        }
        Map<String, Object> safeBody = body == null ? new LinkedHashMap<>() : new LinkedHashMap<>(body);
        safeBody.remove("__workflowExecutionIdentity");
        safeBody.remove("trustedIdentity");
        safeBody.remove("_trustedUserId");
        Optional<PlatformPrincipal> user = authenticatedAgentUser(c, authorization);
        attestDebugTarget(c, safeBody, user);
        StreamingResponseBody stream;
        if (user.isPresent() && c.trustedExecutionGateway != null) {
            String trustedUserId = trustedAgentUserId(c, user.get());
            attestPlatformAgentContext(safeBody, trustedUserId);
            stream = outputStream -> c.trustedExecutionGateway.streamTrusted(
                    safeBody, "AGENT", trustedUserId, outputStream, SseStreamRelay.passthrough());
        } else {
            stream = outputStream -> c.runtimeAgentStreamProxy.stream(safeBody, outputStream);
        }
        return streamResponse(stream);
    }

    private static void attestDebugTarget(ControlRuntimePublicController c,
                                          Map<String, Object> safeBody,
                                          Optional<PlatformPrincipal> user) {
        safeBody.remove(ControlRuntimePublicController.DEBUG_CONFIG_VERSION_KEY);
        Object requested = safeBody.remove("debugConfigVersionId");
        Long configVersionId = positiveLong(requested);
        if (configVersionId == null) {
            return;
        }
        if (user.isEmpty() || c.trustedExecutionGateway == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Debugging a draft requires a console login");
        }
        PlatformAuthenticatedSession session = requireRuntimePermission(c, PlatformPermissions.AGENT_DEBUG);
        String agentId = normalizedText(safeBody.get("agentId"));
        if (!StringUtils.hasText(agentId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "agentId is required to debug a configuration");
        }
        requireAgentPayload(c, session, PlatformPermissions.AGENT_DEBUG, safeBody);
        safeBody.put(ControlRuntimePublicController.DEBUG_CONFIG_VERSION_KEY, configVersionId);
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
        return c.bearerAuthService == null ? Optional.empty()
                : c.bearerAuthService.resolveBearerPrincipal(authorization);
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
        metadata.putAll(attested);
        body.put("metadata", metadata);
    }

    static String trustedAgentUserId(ControlRuntimePublicController c, PlatformPrincipal user) {
        if (c.personalMemoryIdentityResolver == null) {
            return String.valueOf(user.getId());
        }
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

    private static List<Map<String, Object>> toGatewayAgentItems(Object runtimeBody) {
        List<Map<String, Object>> agents = new ArrayList<>();
        for (Object value : extractItems(runtimeBody)) {
            if (!(value instanceof Map<?, ?> source)) {
                continue;
            }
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

    private static Collection<?> extractItems(Object body) {
        if (body instanceof Collection<?> items) {
            return items;
        }
        if (body instanceof Map<?, ?> map) {
            for (String key : List.of("data", "records", "items", "agents")) {
                Object value = map.get(key);
                if (value instanceof Collection<?> items) {
                    return items;
                }
            }
        }
        return List.of();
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
