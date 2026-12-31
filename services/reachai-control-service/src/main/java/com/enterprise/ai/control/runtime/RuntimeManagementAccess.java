package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import com.enterprise.ai.control.identity.ResourceAccessService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.Map;
import java.util.Objects;

/**
 * Project-scope authorization shared by Agent, Workflow and RunOps console
 * routes. Runtime remains the resource owner; Control resolves the canonical
 * project identity and enforces the platform grant before returning data or
 * forwarding a mutation.
 */
@Component
@RequiredArgsConstructor
final class RuntimeManagementAccess {

    private final PlatformRequestAuthorization requestAuthorization;
    private final CapabilityProjectOnboardingClient capabilityProjectClient;

    private ResourceAccessService resources;

    @org.springframework.beans.factory.annotation.Autowired
    void resourceAccess(ResourceAccessService resources) { this.resources = resources; }

    boolean independent(Object payload) {
        return projectId(payload) == null && projectCode(payload) == null;
    }

    void requireCreate(PlatformAuthenticatedSession session, String permission, Map<String, Object> body) {
        if (!independent(body)) {
            requireBodyProject(session, permission, body);
            return;
        }
        if (resources == null || !resources.canCreate(session, kind(permission))) throw denied();
        if (body == null || body.get("id") != null || body.get("projectId") != null || body.get("projectCode") != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "独立应用由服务生成 ID，请勿传入业务系统或资源 ID");
        }
    }

    private ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "没有此资源的操作权限");
    }

    void checkAssignment(PlatformAuthenticatedSession session, String permission, Object owner, Map<String, Object> body) {
        if (!body.containsKey("projectCode") && !body.containsKey("projectId")) return;
        if (independent(owner) != independent(body)) throw denied();
        if (!independent(owner)) requireBodyProject(session, permission, body);
    }

    private static String kind(String permission) {
        return permission.substring(0, permission.indexOf(':')).toUpperCase(Locale.ROOT);
    }

    private static String action(String permission) {
        return permission.substring(permission.indexOf(':') + 1).toUpperCase(Locale.ROOT);
    }

    void requireAction(PlatformAuthenticatedSession session, String permission, String id, Long project, String code) {
        if (project != null || StringUtils.hasText(code)) {
            requireProject(session, permission, project, code);
        } else if (resources == null || !resources.allows(session, kind(permission), id, action(permission))) {
            throw denied();
        }
    }

    void requireManage(PlatformAuthenticatedSession actor, String kind, String id) {
        if (!resources.allows(actor, kind, id, "MANAGE")) throw denied();
    }

    void registerQuestionFlow(PlatformAuthenticatedSession actor, String agent, String flow, String base, String model) {
        resources.registerDerivedKnowledgeFlow(actor, agent, flow, base, model);
    }

    void requireUse(String kind, String id, String dependencyKind, String dependencyId) {
        if (!resources.allowsUse(kind, id, dependencyKind, dependencyId)) throw denied();
    }

    void retire(String kind, String id, ResponseEntity<?> result) {
        if (resources != null && result != null && result.getStatusCode().is2xxSuccessful()) resources.unregister(kind, id);
    }

    ResponseEntity<Object> decorate(PlatformAuthenticatedSession actor, String kind, ResponseEntity<Object> response, boolean created) {
        if (response == null || !response.getStatusCode().is2xxSuccessful()
                || !(response.getBody() instanceof Map<?,?> source) || !independent(source)) return response;
        String id = text(source.get("id"));
        if (id == null || resources == null) throw denied();
        if (created) resources.register(actor, kind, id);
        return ResponseEntity.status(response.getStatusCode()).body(decorateRow(source, resources.actions(actor, kind, id)));
    }

    ResponseEntity<Object> workingCopy(PlatformAuthenticatedSession actor, String id, Object owner, ResponseEntity<Object> result) {
        if (!independent(owner) || !result.getStatusCode().is2xxSuccessful()) return result;
        if (!(result.getBody() instanceof Map<?, ?> row)) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        return ResponseEntity.status(result.getStatusCode()).body(decorateRow(row, resources.actions(actor, "WORKFLOW", id)));
    }

    private Map<String,Object> decorateRow(Map<?,?> row, Set<String> actions) {
        var copy = new LinkedHashMap<String,Object>();
        row.forEach((k,v) -> copy.put(k.toString(), v));
        copy.put("resourceActions", actions.stream().sorted().toList());
        return copy;
    }

    ResponseEntity<Object> visible(String permission, ResponseEntity<Object> all) {
        var actor = require(permission);
        if (!all.getStatusCode().is2xxSuccessful()) return all;
        if (!(all.getBody() instanceof List<?> list)) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        var granted = resources.actionsById(actor, kind(permission));
        var result = new ArrayList<Object>();
        for (Object value : list) {
            if (!(value instanceof Map<?,?> row) || text(row.get("id")) == null) continue;
            if (independent(row)) {
                var rights = granted.getOrDefault(text(row.get("id")), Set.of());
                if (rights.contains("READ")) result.add(decorateRow(row, rights));
            } else if (allowsProject(actor, permission, projectCode(row))) result.add(row);
        }
        return ResponseEntity.ok(result);
    }

    ResponseEntity<Object> page(ResponseEntity<Object> response, String keyword, Integer current, Integer size) {
        if (!(response.getBody() instanceof List<?> list)) return response;
        int page = current == null ? 1 : Math.max(1, current);
        int count = size == null ? 10 : Math.min(100, Math.max(1,size));
        String term = keyword == null ? "" : keyword.strip().toLowerCase(Locale.ROOT);
        var filtered = list.stream().filter(o -> term.isEmpty() || o instanceof Map<?,?> row
                && List.of("name","description","keySlug","projectCode","workflowKind","creationChannel").stream()
                .anyMatch(key -> row.get(key) != null && row.get(key).toString().toLowerCase(Locale.ROOT).contains(term))).toList();
        int start = (int) Math.min(filtered.size(), (long) (page-1)*count);
        return ResponseEntity.ok(Map.of("records", filtered.subList(start, Math.min(start+count, filtered.size())),
                "total",filtered.size(),"current",page,"size",count));
    }

    PlatformAuthenticatedSession require(String permission) {
        return requestAuthorization.requirePermission(currentRequest(), permission);
    }

    PlatformAuthenticatedSession requireProject(
            String permission,
            Long projectId,
            String projectCode) {
        PlatformAuthenticatedSession session = require(permission);
        requireProject(session, permission, projectId, projectCode);
        return session;
    }

    void requireProject(
            PlatformAuthenticatedSession session,
            String permission,
            Long projectId,
            String projectCode) {
        String canonicalProjectCode = canonicalProjectCode(projectId, projectCode);
        if (session == null || !session.hasResourcePermission(
                permission, "PROJECT", null, canonicalProjectCode)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "platform permission is required for the Runtime project: " + permission);
        }
    }

    /** Non-throwing project check used to filter rows of a mixed-project read model. */
    boolean allowsReference(PlatformAuthenticatedSession actor, String permission, Map<?,?> row, String idKey) {
        if (!independent(row)) return allowsProject(actor, permission, projectCode(row));
        String id = text(row.get(idKey));
        return id != null && resources != null && resources.allows(actor, kind(permission), id, action(permission));
    }

    boolean allowsProject(
            PlatformAuthenticatedSession session,
            String permission,
            String projectCode) {
        return session != null && session.hasResourcePermission(permission, "PROJECT", null, text(projectCode));
    }

    void requireBodyProject(
            PlatformAuthenticatedSession session,
            String permission,
            Map<String, Object> body) {
        requireProject(
                session,
                permission,
                projectId(body),
                projectCode(body));
    }

    void requireResponseProject(
            PlatformAuthenticatedSession session,
            String permission,
            ResponseEntity<?> response) {
        if (response == null || !response.getStatusCode().is2xxSuccessful()) {
            return;
        }
        Object payload = response.getBody();
        if (independent(payload) && (permission.startsWith("agent:") || permission.startsWith("workflow:"))
                && payload instanceof Map<?,?> row && row.get("id") instanceof String id
                && row.containsKey("keySlug")) {
            requireAction(session, permission, id, null, null);
            return;
        }
        requireProject(
                session,
                permission,
                projectId(payload),
                projectCode(payload));
    }

    String projectCode(Object payload) {
        Map<?, ?> source = projectSource(payload);
        return source == null ? null : text(source.get("projectCode"));
    }

    private Long projectId(Object payload) {
        Map<?, ?> source = projectSource(payload);
        return source == null ? null : longValue(source.get("projectId"));
    }

    private Map<?, ?> projectSource(Object payload) {
        if (!(payload instanceof Map<?, ?> root)) return null;
        if (root.containsKey("projectCode") || root.containsKey("projectId")) return root;
        for (String key : new String[]{
                "summary", "agent", "workflow", "dataset", "experiment",
                "workingCopy", "workingCopyDefinition"}) {
            Object candidate = root.get(key);
            if (candidate instanceof Map<?, ?> map
                    && (map.containsKey("projectCode") || map.containsKey("projectId"))) {
                return map;
            }
        }
        return root;
    }

    private String canonicalProjectCode(Long projectId, String projectCode) {
        String requestedCode = text(projectCode);
        if (projectId == null) return requestedCode;

        Map<String, Object> project = capabilityProjectClient.getProjectById(projectId);
        if (project == null || project.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Runtime project scope could not be resolved");
        }
        Long actualId = CapabilityProjectOnboardingClient.summaryProjectId(project);
        String actualCode = text(project.get("projectCode"));
        if (!Objects.equals(actualId, projectId)) {
            throw new IllegalArgumentException("project lookup returned a different projectId");
        }
        if (!StringUtils.hasText(actualCode)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Runtime project lookup returned no projectCode");
        }
        if (StringUtils.hasText(requestedCode) && !requestedCode.equalsIgnoreCase(actualCode)) {
            throw new IllegalArgumentException(
                    "projectId and projectCode do not refer to the same project");
        }
        return actualCode;
    }

    HttpServletRequest currentRequest() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            return attributes.getRequest();
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "platform request is required");
    }

    private String text(Object value) {
        if (value == null) return null;
        String normalized = String.valueOf(value).trim();
        return normalized.isEmpty() ? null : normalized;
    }

    private Long longValue(Object value) {
        if (value instanceof Number number) return number.longValue();
        try {
            String normalized = text(value);
            return normalized == null ? null : Long.parseLong(normalized);
        } catch (NumberFormatException ignored) {
            throw new IllegalArgumentException("projectId must be numeric");
        }
    }
}
