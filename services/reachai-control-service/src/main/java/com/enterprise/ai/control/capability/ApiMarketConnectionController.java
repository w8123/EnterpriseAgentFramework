package com.enterprise.ai.control.capability;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformProjectDirectory;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** Control attests the manager and recipient. Runtime owns connections and grants. */
@RestController
@RequestMapping("/api/api-market")
@RequiredArgsConstructor
public class ApiMarketConnectionController {
    private static final String PREFIX = "/internal/runtime/api-market/connections/";
    private static final Set<String> FIELDS = Set.of("id", "expectedRevision", "name", "environment", "purpose",
            "cost", "operationId", "enabled", "grants", "fixedAgentParams");
    private final PlatformRequestAuthorization auth;
    private final ResourceAccessService resources;
    private final RuntimeProxyClient runtime;
    private final InternalServiceAuthSigner signer;
    private final PlatformAuthAuditService audit;
    private final ObjectMapper json;
    @Autowired private PlatformProjectDirectory projects;

    public record Application(String appKind, String appId, String name) {}

    @GetMapping("/applications")
    public List<Application> applications(HttpServletRequest request) {
        var actor = manager(request);
        var result = new ArrayList<Application>();
        result.add(new Application("ALL_AGENTS", "enterprise", "企业共享 · 所有 Agent"));
        result.addAll(projectScopes(actor).values());
        for (String kind : List.of("AGENT", "WORKFLOW")) {
            var ids = resources.registeredApplications(kind);
            if (ids.isEmpty() && !"AGENT".equals(kind)) continue;
            var reply = "AGENT".equals(kind) ? runtime.listAgents(null, null)
                    : runtime.listWorkflows(null, null, null, null, null);
            if (!reply.getStatusCode().is2xxSuccessful() || !(reply.getBody() instanceof List<?> rows)) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "无法读取应用目录");
            }
            for (Object value : rows) {
                if (value instanceof Map<?,?> row && row.get("id") instanceof String id && !id.startsWith("@")
                        && (independent(row) && ids.contains(id) || "AGENT".equals(kind) && projectAgent(row))) {
                    var label = row.get("name") instanceof String name ? name : id;
                    if (projectAgent(row)) label += " · " + row.get("projectCode")
                            + ("SDK".equals(row.get("definitionAuthority")) ? " · SDK" : "");
                    result.add(new Application(kind, id, label));
                }
            }
        }
        return result;
    }

    private Map<String,Application> projectScopes(PlatformAuthenticatedSession actor) {
        Map<String,Application> result = new LinkedHashMap<>();
        for (int offset = 0; ; offset += 100) {
            var page = projects.listProjects(actor, offset, 100);
            if (!page.getStatusCode().is2xxSuccessful() || !(page.getBody() instanceof Map<?,?> body)
                    || !(body.get("projects") instanceof List<?> rows)) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "无法核对可共享项目范围");
            }
            for (Object item : rows) {
                if (item instanceof Map<?,?> row && positiveInteger(row.get("id"))
                        && row.get("projectCode") instanceof String code && !code.isBlank()) {
                    String id = row.get("id").toString();
                    result.put(id, new Application("PROJECT", id,
                            "项目共享 · " + Objects.toString(row.get("name"), code) + " · " + code));
                }
            }
            if (!Boolean.TRUE.equals(body.get("hasMore")) || rows.isEmpty()) return result;
        }
    }

    @PostMapping("/connections/list")
    public ResponseEntity<Object> list(HttpServletRequest request, @RequestBody Map<String,Object> body) {
        var actor = manager(request);
        if (!body.isEmpty()) throw invalid();
        return send(actor, "list", body);
    }

    @PostMapping("/connections/save")
    public ResponseEntity<Object> save(HttpServletRequest request, @RequestBody Map<String,Object> body) {
        var actor = manager(request);
        if (!FIELDS.containsAll(body.keySet()) || !(body.get("grants") instanceof List<?> grants)
                || grants.size() > 256 || !(body.get("enabled") instanceof Boolean)
                || !positiveInteger(body.get("operationId"))
                || (body.get("id") != null || body.get("expectedRevision") != null)
                && !(positiveInteger(body.get("id")) && positiveInteger(body.get("expectedRevision")))) throw invalid();
        Set<Map<?,?>> recipients = new HashSet<>();
        Map<String,Application> scopes = null;
        for (Object value : grants) {
            if (!(value instanceof Map<?,?> row) || !recipients.add(row)
                    || !row.keySet().equals(Set.of("appKind","appId"))) throw invalid();
            if ("PROJECT".equals(row.get("appKind"))) {
                if (scopes == null) scopes = projectScopes(actor);
                if (!scopes.containsKey(row.get("appId"))) throw denied();
                continue;
            }
            if ("ALL_AGENTS".equals(row.get("appKind")) && "enterprise".equals(row.get("appId"))) continue;
            requireApp(actor, row, false);
        }
        audit.record(actor, "MARKET_CONNECTION_CHANGE_REQUESTED", "API_MARKET_OPERATION",
                body.get("operationId").toString(), Map.of("enabled",body.get("enabled"),"grants",grants,
                        "expectedRevision",Objects.toString(body.get("expectedRevision"), "new")));
        return send(actor, "save", body);
    }

    @PostMapping("/connections/options")
    public ResponseEntity<Object> options(HttpServletRequest request, @RequestBody Map<String,Object> body) {
        var actor = auth.requireAuthenticated(request);
        requireApp(actor, body, true);
        return send(actor, "options", body);
    }

    private PlatformAuthenticatedSession manager(HttpServletRequest request) {
        var actor = auth.requireGlobalPermission(request, PlatformPermissions.PLATFORM_WRITE);
        if (actor.sessionId() == null || actor.sessionId().isBlank() || actor.sessionId().startsWith("pai_")) throw denied();
        return actor;
    }

    private void requireApp(PlatformAuthenticatedSession actor, Map<?,?> input, boolean edit) {
        if (!input.keySet().equals(Set.of("appKind","appId")) || !(input.get("appKind") instanceof String kind)
                || !Set.of("AGENT","WORKFLOW").contains(kind) || !(input.get("appId") instanceof String id)) throw invalid();
        if (id.isBlank() || id.startsWith("@") || "*".equals(id)) throw invalid();
        boolean independent = resources.isRegistered(kind, id);
        if (independent && edit && !resources.allows(actor, kind, id, "WRITE")) throw denied();
        if (!independent && (!"AGENT".equals(kind) || !(edit ? mayEditProjects(actor)
                : actor.hasGlobalPermission(PlatformPermissions.PLATFORM_WRITE)))) throw denied();
        var owner = "AGENT".equals(kind) ? runtime.getAgent(id) : runtime.getWorkflow(id);
        if (!owner.getStatusCode().is2xxSuccessful() || !(owner.getBody() instanceof Map<?,?> row)
                || !id.equals(row.get("id"))) throw denied();
        if (independent) {
            if (!independent(row)) throw denied();
        } else if (!projectAgent(row) || edit && !actor.hasResourcePermission(PlatformPermissions.AGENT_WRITE,
                "PROJECT", null, (String) row.get("projectCode"))) throw denied();
    }

    private static boolean mayEditProjects(PlatformAuthenticatedSession actor) {
        return actor.permissionGrants().stream().anyMatch(grant -> grant.grantsResource(
                PlatformPermissions.AGENT_WRITE, "PROJECT", null, grant.scopeValue()));
    }

    private static boolean projectAgent(Map<?,?> row) {
        return positiveInteger(row.get("projectId")) && row.get("projectCode") instanceof String code
                && !code.isBlank() && code.equals(code.trim());
    }

    private static boolean independent(Map<?,?> row) {
        return row.get("projectId") == null && row.get("projectCode") == null;
    }

    private ResponseEntity<Object> send(PlatformAuthenticatedSession actor, String operation, Map<String,Object> body) {
        try {
            byte[] exact = json.writeValueAsBytes(body);
            var headers = signer.sign("POST", PREFIX + operation, InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                    "default", "platform-user:" + actor.user().getId(), exact);
            return switch (operation) {
                case "list" -> runtime.marketConnectionsList(headers, exact);
                case "save" -> runtime.marketConnectionsSave(headers, exact);
                case "options" -> runtime.marketConnectionsOptions(headers, exact);
                default -> throw invalid();
            };
        } catch (JsonProcessingException e) {
            throw invalid();
        }
    }

    private static boolean positiveInteger(Object value) {
        return (value instanceof Long || value instanceof Integer) && ((Number)value).longValue() > 0;
    }
    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "请核对市场操作、连接修订及应用授权范围");
    }
    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "无权使用该应用或管理市场连接");
    }
}
