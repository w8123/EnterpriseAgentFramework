package com.enterprise.ai.control.identity;

import org.springframework.util.AntPathMatcher;

import java.util.ArrayList;
import java.util.List;

/**
 * Single source of truth for Control routes that are management-console
 * operations. Protocol routes with their own credentials are deliberately
 * absent: Embed, SDK registry, AI Coding key/task, and public agent gateway.
 */
public final class PlatformConsoleRoutePolicy {

    public enum CredentialDomain {
        PLATFORM_SESSION,
        PUBLIC_LOGIN,
        INDEPENDENT_PROTOCOL,
        UNCLASSIFIED
    }

    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    /** Public compatibility execution optionally accepts a validated platform login. */
    public static final List<String> OPTIONAL_SESSION_PATH_PATTERNS = List.of(
            "/api/runtime/agents/execute/**");

    public static final List<String> PROTECTED_PATH_PATTERNS = List.of(
            "/model/instances",
            "/model/instances/**",
            "/model/templates",
            "/model/templates/**",
            "/model/catalog/**",
            "/model/chat",
            "/model/chat/**",
            "/api/registry/projects/*/instances",
            "/api/registry/projects/*/instances/status",
            "/api/registry/projects/*/instances/purge-offline",
            "/api/platform/**",
            "/api/sandbox/**",
            "/api/knowledge/**",
            "/api/ai-coding-console/**",
            "/api/ai-assist/projects/*/**",
            "/api/registry/projects/*/page-workbench/**",
            "/api/registry/projects/*/host-grants",
            "/api/registry/projects/*/host-grants/*/decision",
            "/api/projects/*/input-default-policy",
            "/api/registry/projects/*/internal-tools",
            "/api/registry/projects/*/internal-tools/applications",
            "/api/registry/projects/*/internal-tools/preview",
            "/api/registry/projects/*/internal-tools/write-preview",
            "/api/registry/projects/*/business-resources",
            "/api/registry/projects/*/business-resources/**",
            "/api/registry/projects/*/semantics",
            "/api/registry/projects/*/semantics/**",
            "/api/registry/projects/*/retrofit-records",
            "/api/registry/projects/*/retrofit-records/**",
            "/api/registry/projects/*/onboarding-checkpoint",
            "/api/registry/projects/*/onboarding-checkpoint/**",
            "/api/internal-services/health",
            "/api/me/**",
            "/api/compliance/**",
            "/api/tool-acl/**",
            "/api/a2a-hub/**",
            "/api/mcp/**",
            "/api/workflows/**",
            "/api/agents/**",
            "/api/prompts",
            "/api/prompts/**",
            "/api/project-stores",
            "/api/project-stores/**",
            "/api/skills/**",
            "/api/skill-market/**",
            "/api/plugins",
            "/api/plugins/**",
            "/api/traces/**",
            "/api/runops/**",
            "/api/automations",
            "/api/automations/**",
            "/api/runtime/evals/**",
            "/api/flow-evolution/**",
            "/api/runtime/agents/sessions/**",
            "/api/runtime/session-retention/**",
            "/api/runtime/agents/route-evaluation",
            "/api/runtime/tools/**",
            "/api/runtime/compositions/**",
            "/api/runtime/interactions/**",
            "/api/runtime/debug-sessions/**",
            "/api/capability-review/**",
            "/api/api-market/entries",
            "/api/api-market/entries/*",
            "/api/api-market/stats",
            "/api/api-market/categories",
            "/api/api-market/sources",
            "/api/api-market/applications",
            "/api/api-market/connections/list",
            "/api/api-market/connections/save",
            "/api/api-market/connections/options",
            "/api/tools/**",
            "/api/business-methods/**",
            "/api/business-capabilities/**",
            "/api/business-method-invocations/**",
            "/api/apis/**",
            "/api/api-invocations/**",
            "/api/scan-projects/**");

    public static final List<String> EXCLUDED_PATH_PATTERNS = List.of(
            "/api/platform/auth/login",
            // 用业务系统账号登录: buttons, redirect out, callback (state-protected, see BusinessSsoService)
            "/api/platform/auth/sso/**",
            // 企微 / 飞书移动端网页免登: providers, redirect out, callback (state-protected, see ImSsoService)
            "/api/platform/auth/im-sso/**");

    /**
     * The subset of independent protocol endpoints that is authenticated by a
     * project-scoped AI Coding key. Keep it separate from Embed/SDK routes so
     * the key interceptor never accidentally becomes a catch-all protocol gate.
     */
    public static final List<String> AI_CODING_KEY_PATH_PATTERNS = List.of(
            "/api/ai-coding/projects/**",
            "/api/workflows/ai-coding/**",
            "/api/workflows/*/ai-coding/**");

    /**
     * Public and non-console endpoints authenticate through their own protocol.
     * Keep this list explicit so a newly mapped controller endpoint cannot be
     * mistaken for either an anonymous console API or a platform-session API.
     */
    public static final List<String> INDEPENDENT_PROTOCOL_PATH_PATTERNS = independentProtocolPatterns();

    private static List<String> independentProtocolPatterns() {
        List<String> patterns = new ArrayList<>(List.of(
                "/api/registry/projects/register",
                "/api/registry/projects/*/instances/heartbeat",
                "/api/registry/projects/*/instances/offline",
                "/api/registry/projects/*/capabilities/sync",
                "/api/registry/projects/*/agent-graphs/sync",
                "/api/registry/projects/*/workflow-run-events",
                "/api/registry/projects/*/agents/sync",
            "/api/ai-review/exchange",
            "/api/ai-review/preview",
            "/api/ai-review/approve",
            "/api/ai-review/reject",
            "/api/ai-review/managed/preview",
            "/api/ai-review/managed/approve",
            "/api/ai-review/managed/reject",
            "/api/iam/personnel/preview",
            "/api/iam/personnel/confirm",
            "/api/embed/**",
            "/api/employee-portal/**",
            "/embed/**",
            "/api/v1/agents/**",
            "/api/v1/workflows/**",
            "/api/v1/webhooks/automations/**",
            "/api/v1/webhooks/approvals/**",
            "/api/ai-assist/skills/**",
            "/api/ai-assist/artifacts/**",
            "/api/knowledge-ingress/**",
            "/api/activity-ingress/**",
            "/api/project-resources/*/model/media",
            "/api/project-resources/*/model/files",
            "/api/project-resources/*/model/capabilities",
            "/api/project-resources/*/model/generate",
            "/api/project-resources/*/model/chat",
            "/api/project-resources/*/model/chat/stream",
            "/api/project-resources/*/model/embed",
            "/api/project-resources/*/model/rerank",
            "/api/project-resources/*/knowledge/search",
            "/api/project-resources/*/prompts/get",
            "/api/project-resources/*/prompts/render",
            "/api/project-resources/*/store/put",
            "/api/project-resources/*/store/get",
            "/api/project-resources/*/store/delete",
            "/api/project-resources/*/store/search",
            "/api/project-resources/*/store/namespaces",
            "/api/project-workflows/*/run",
            "/api/project-workflows/*/stream",
            "/api/project-workflows/*/start",
            "/api/project-workflows/*/executions/*",
            "/api/project-workflows/*/executions/*/trace",
            "/api/project-workflows/*/executions/*/checkpoints",
            "/api/project-workflows/*/executions/*/checkpoints/*",
            "/api/project-workflows/*/executions/*/state",
            "/api/project-workflows/*/executions/*/recover",
            "/api/project-workflows/*/executions/*/feedback",
            "/api/project-workflows/*/executions/*/spans",
            "/api/project-workflows/*/executions/*/signal",
            "/api/project-workflows/*/executions/*/cancel",
            "/.well-known/agent-card.json",
            "/WW_verify_*.txt",
            "/mcp/**",
            "/a2a/**",
            "/gateway/**",
            "/internal/**"));
        patterns.addAll(OPTIONAL_SESSION_PATH_PATTERNS);
        patterns.addAll(AI_CODING_KEY_PATH_PATTERNS);
        return List.copyOf(patterns);
    }

    public static CredentialDomain credentialDomainFor(String path) {
        if (matches(EXCLUDED_PATH_PATTERNS, path)) {
            return CredentialDomain.PUBLIC_LOGIN;
        }
        // Workflow AI Coding lives below the broader /api/workflows/** console
        // namespace, but it has its own project-key protocol. Check this
        // narrower independent contract before the broad console mapping.
        if (matches(INDEPENDENT_PROTOCOL_PATH_PATTERNS, path)) {
            return CredentialDomain.INDEPENDENT_PROTOCOL;
        }
        if (matches(PROTECTED_PATH_PATTERNS, path)) {
            return CredentialDomain.PLATFORM_SESSION;
        }
        return CredentialDomain.UNCLASSIFIED;
    }

    private static boolean matches(List<String> patterns, String path) {
        return patterns.stream().anyMatch(pattern -> PATH_MATCHER.match(pattern, path));
    }

    private PlatformConsoleRoutePolicy() {
    }
}
