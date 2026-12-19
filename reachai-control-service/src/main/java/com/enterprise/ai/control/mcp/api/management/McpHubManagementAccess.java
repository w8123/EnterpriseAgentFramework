package com.enterprise.ai.control.mcp.api.management;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Component
public class McpHubManagementAccess {

    public static final String READ = "mcp-hub:read";
    public static final String MANAGE_PUBLICATIONS = "mcp-hub:publication:manage";
    public static final String MANAGE_IRREVERSIBLE = "mcp-hub:publication:irreversible";
    public static final String MANAGE_CREDENTIALS = "mcp-hub:credential:manage";
    public static final String MANAGE_CREDENTIAL_ROLES = "mcp-hub:credential-role:manage";
    public static final String READ_PAYLOAD = "mcp-hub:payload:read";
    public static final String MANAGE_EMPLOYEE_CONNECTIONS = "mcp-hub:employee-connection:manage";
    public static final String MANAGE_WRITE_APPROVALS = "mcp-hub:write-approval:manage";

    public PlatformAuthenticatedSession require(HttpServletRequest request, String permission) {
        return requireAny(request, permission);
    }

    /** Admits a caller holding at least one of {@code permissions}. */
    public PlatformAuthenticatedSession requireAny(HttpServletRequest request, String... permissions) {
        PlatformAuthenticatedSession session = requireAuthenticatedSession(request);
        boolean granted = session.permissions() != null
                && (session.permissions().contains("*")
                || java.util.Arrays.stream(permissions).anyMatch(session.permissions()::contains));
        if (!granted) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "platform permission is required: " + String.join(" or ", permissions));
        }
        return session;
    }

    /**
     * Admits a caller holding {@code permission} at global scope (when {@code projectCode} is blank)
     * or at {@code PROJECT} scope for the specified {@code projectCode}.
     */
    public PlatformAuthenticatedSession requireScoped(HttpServletRequest request, String permission, String projectCode) {
        return requireAnyScoped(request, projectCode, permission);
    }

    /**
     * Enforces project-scoped authorization: global holders may inspect any or all projects,
     * while project-scoped holders must specify a project they are explicitly granted.
     */
    public PlatformAuthenticatedSession requireAnyScoped(HttpServletRequest request, String projectCode,
                                                         String... permissions) {
        PlatformAuthenticatedSession session = requireAny(request, permissions);
        if (session.hasGlobalPermission("*")) {
            return session;
        }
        boolean hasGlobal = java.util.Arrays.stream(permissions).anyMatch(session::hasGlobalPermission);
        if (hasGlobal) {
            return session;
        }
        if (!StringUtils.hasText(projectCode)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "platform-wide permission is required or specify an authorized projectCode");
        }
        String normalizedProject = projectCode.trim();
        boolean hasProject = java.util.Arrays.stream(permissions)
                .anyMatch(perm -> session.hasResourcePermission(perm, "PROJECT", null, normalizedProject));
        if (!hasProject) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "project permission is required for " + normalizedProject + ": " + String.join(" or ", permissions));
        }
        return session;
    }

    private static PlatformAuthenticatedSession requireAuthenticatedSession(HttpServletRequest request) {
        Object candidate = request == null ? null
                : request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        if (!(candidate instanceof PlatformAuthenticatedSession session)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "live ReachAI platform login is required");
        }
        return session;
    }

    public String actor(PlatformAuthenticatedSession session) {
        if (session == null || session.user() == null
                || !StringUtils.hasText(session.user().getUsername())) {
            return "SYSTEM";
        }
        return session.user().getUsername().trim();
    }

    /** null means unrestricted. A project-only grant never produces an empty IN clause. */
    static java.util.List<String> readableProjects(PlatformAuthenticatedSession session, String requested) {
        if (StringUtils.hasText(requested)) {
            checkProject(session, READ, requested.trim());
            return java.util.List.of(requested.trim());
        }
        if (session.hasGlobalPermission(READ)) return null;
        var projects = session.permissionGrants().stream()
                .filter(grant -> "PROJECT".equalsIgnoreCase(grant.scopeType()))
                .map(com.enterprise.ai.control.identity.PlatformPermissionGrant::scopeValue)
                .filter(StringUtils::hasText).map(String::trim)
                .filter(code -> session.hasResourcePermission(READ, "PROJECT", null, code))
                .distinct().toList();
        if (projects.isEmpty()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "缺少项目读取权限");
        return projects;
    }

    static void checkProject(PlatformAuthenticatedSession session, String permission, String code) {
        if (!session.hasResourcePermission(permission, "PROJECT", null, code)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "没有该项目的操作权限");
        }
    }

}
