package com.enterprise.ai.control.identity;

import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.enterprise.ai.control.identity.PlatformPermissions.*;

/** An exact resource grant narrows a management permission. USE is a separate audience decision. */
final class ResourceAccessPolicy {
    static final List<String> MANAGERS = List.of(PLATFORM_ADMIN, AGENT_WRITE, WORKFLOW_WRITE,
            KNOWLEDGE_WRITE, SKILL_IMPORT, MODEL_MANAGE, PLATFORM_WRITE);
    private static final List<String> PROMPT_READ = List.of(PLATFORM_READ, WORKFLOW_READ, AGENT_READ);
    private static final List<String> PROMPT_WRITE = List.of(PLATFORM_WRITE, WORKFLOW_WRITE, AGENT_WRITE);
    private static final Pattern STABLE_ID = Pattern.compile("[a-zA-Z0-9_][a-zA-Z0-9_.:-]{0,127}");

    private static final Map<String, Map<String, List<String>>> PERMISSIONS = Map.of(
            "AGENT", Map.of("READ", List.of(AGENT_READ), "WRITE", List.of(AGENT_WRITE),
                    "DEBUG", List.of(AGENT_DEBUG), "EVALUATE", List.of(AGENT_EVALUATE),
                    "PUBLISH", List.of(AGENT_PUBLISH), "DELETE", List.of(AGENT_DELETE)),
            "WORKFLOW", Map.of("READ", List.of(WORKFLOW_READ), "WRITE", List.of(WORKFLOW_WRITE),
                    "DEBUG", List.of(WORKFLOW_DEBUG), "PUBLISH", List.of(WORKFLOW_PUBLISH),
                    "DELETE", List.of(WORKFLOW_DELETE), "ROLLBACK", List.of(WORKFLOW_ROLLBACK)),
            "KNOWLEDGE", Map.of("READ", List.of(KNOWLEDGE_READ), "WRITE", List.of(KNOWLEDGE_WRITE),
                    "DELETE", List.of(KNOWLEDGE_WRITE), "EXTERNAL_QUERY", List.of(KNOWLEDGE_WRITE)),
            "MODEL", Map.of("READ", List.of(MODEL_READ), "WRITE", List.of(MODEL_MANAGE),
                    "DELETE", List.of(MODEL_MANAGE)),
            "PROMPT", Map.of("READ", PROMPT_READ, "WRITE", PROMPT_WRITE, "PUBLISH", PROMPT_WRITE,
                    "DELETE", PROMPT_WRITE),
            "SKILL", Map.of("READ", List.of(SKILL_READ), "WRITE", List.of(SKILL_IMPORT),
                    "IMPORT", List.of(SKILL_IMPORT), "REVIEW", List.of(SKILL_REVIEW),
                    "PUBLISH", List.of(SKILL_PUBLISH), "DOWNLOAD", List.of(SKILL_READ),
                    "SCRIPT", List.of("skill:script:approve"), "FILE_READ", List.of(SKILL_READ), "DELETE", List.of(SKILL_IMPORT)));

    static final String INDEPENDENT = "INDEPENDENT";

    static boolean independentPermission(String code) {
        if (!StringUtils.hasText(code) || code.startsWith("platform:")) return false;
        if ("skill:bind".equals(code)) return true;
        return PERMISSIONS.values().stream().anyMatch(actions ->
                actions.values().stream().anyMatch(perms -> perms.contains(code)));
    }

    static boolean validKind(String kind) {
        return kind != null && PERMISSIONS.containsKey(kind);
    }

    static boolean validId(String id) {
        return id != null && STABLE_ID.matcher(id).matches();
    }

    static boolean application(String kind) {
        return "AGENT".equals(kind) || "WORKFLOW".equals(kind);
    }

    static boolean validDependency(String appKind, String appId, String kind, String id) {
        return application(appKind) && validId(appId) && validKind(kind) && validId(id)
                && !"AGENT".equals(kind) && !(appKind.equals(kind) && appId.equals(id));
    }

    static boolean interactive(PlatformAuthenticatedSession session) {
        // Platform AI grants are frozen at connection time and do not contain resource ACLs.
        return session != null && session.user() != null && session.user().getId() != null
                && session.user().getId() > 0 && StringUtils.hasText(session.sessionId())
                && !session.sessionId().startsWith("pai_")
                && !session.sessionId().startsWith(PlatformAiReviewSessionService.SESSION_PREFIX)
                && session.expiresAt() != null && session.expiresAt().isAfter(LocalDateTime.now());
    }

    static boolean admin(PlatformAuthenticatedSession session) {
        return interactive(session) && session.hasGlobalPermission(PLATFORM_ADMIN);
    }

    static Set<String> permittedActions(PlatformAuthenticatedSession session, String kind) {
        if (!interactive(session) || !validKind(kind)) return Set.of();
        return roleActions(kind, session.permissionGrants());
    }

    static Set<String> roleActions(String kind, List<PlatformPermissionGrant> grants) {
        Set<String> allowed = new LinkedHashSet<>();
        PERMISSIONS.get(kind).forEach((action, permissions) -> {
            if (grants.stream().anyMatch(g -> usableScope(g)
                    && (ALL.equals(g.permissionCode()) || permissions.contains(g.permissionCode())))) {
                allowed.add(action);
            }
        });
        allowed.add("USE");
        return Set.copyOf(allowed);
    }

    static boolean usableScope(PlatformPermissionGrant grant) {
        if ("GLOBAL".equals(grant.scopeType())) return "*".equals(grant.scopeValue());
        return INDEPENDENT.equals(grant.scopeType()) && "*".equals(grant.scopeValue())
                && independentPermission(grant.permissionCode());
    }

    private ResourceAccessPolicy() {}
}
