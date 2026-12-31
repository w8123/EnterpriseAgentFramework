package com.enterprise.ai.agent.registry;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.reach.sdk.auth.ReachAiProjectRequestSigner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.Locale;

/** Verifies body-bound public project requests without exposing the credential secret to Control. */
@Service
public class RegistryProjectRequestVerificationService {

    private static final String INGRESS_PREFIX = "/api/knowledge-ingress/projects/";
    private static final String PROJECT_RESOURCES_PREFIX = "/api/project-resources/";
    private static final String PROJECT_WORKFLOWS_PREFIX = "/api/project-workflows/";
    private static final java.util.Set<String> PROJECT_RESOURCE_POST_SUBPATHS = java.util.Set.of(
            "/model/capabilities",
            "/model/files",
            "/model/media",
            "/model/generate",
            "/model/chat",
            "/model/chat/stream",
            "/model/embed",
            "/model/rerank",
            "/knowledge/search",
            "/prompts/get",
            "/prompts/render",
            "/store/put",
            "/store/get",
            "/store/delete",
            "/store/search",
            "/store/namespaces");
    private static final java.util.regex.Pattern PROJECT_WORKFLOW_POST_EXEC_SUBPATH =
            java.util.regex.Pattern.compile("^/executions/[A-Za-z0-9_-]{4,96}/(?:signal|cancel|state|recover|feedback|spans)$");
    private static final java.util.regex.Pattern PROJECT_WORKFLOW_GET_EXEC_SUBPATH =
            java.util.regex.Pattern.compile("^/executions/[A-Za-z0-9_-]{4,96}(?:/trace|/checkpoints(?:/[A-Za-z0-9_-]{4,96})?|/feedback)?$");

    private final RegistryCredentialMapper credentialMapper;
    private final RegistryProjectRequestNonceStore nonceStore;
    private final long skewMillis;
    private final long nonceTtlSeconds;
    private final int nonceMaxEntries;

    public RegistryProjectRequestVerificationService(
            RegistryCredentialMapper credentialMapper,
            RegistryProjectRequestNonceStore nonceStore,
            @Value("${reachai.registry.project-request.skew-seconds:300}") long skewSeconds,
            @Value("${reachai.registry.project-request.nonce-ttl-seconds:600}") long nonceTtlSeconds,
            @Value("${reachai.registry.project-request.nonce-max-entries:1000000}") int nonceMaxEntries) {
        this.credentialMapper = credentialMapper;
        this.nonceStore = nonceStore;
        this.skewMillis = Math.max(1, skewSeconds) * 1000L;
        this.nonceTtlSeconds = Math.max(2 * Math.max(1, skewSeconds), nonceTtlSeconds);
        this.nonceMaxEntries = Math.max(1, nonceMaxEntries);
    }

    public VerifiedProjectRequest verify(ProjectRequest request) {
        validateShape(request);
        RegistryCredentialEntity credential = credentialMapper.selectOne(
                Wrappers.<RegistryCredentialEntity>lambdaQuery()
                        .eq(RegistryCredentialEntity::getProjectCode, request.projectCode().trim())
                        .eq(RegistryCredentialEntity::getAppKey, request.appKey().trim())
                        .eq(RegistryCredentialEntity::getStatus, "ACTIVE")
                        .last("LIMIT 1"));
        if (credential == null || !StringUtils.hasText(credential.getAppSecret())
                || (credential.getExpiresAt() != null
                && !credential.getExpiresAt().isAfter(LocalDateTime.now()))) {
            throw invalid();
        }
        long requestMillis;
        try {
            requestMillis = Long.parseLong(request.timestamp().trim());
        } catch (NumberFormatException malformed) {
            throw invalid();
        }
        long now = System.currentTimeMillis();
        if (Math.abs(now - requestMillis) > skewMillis) {
            throw invalid();
        }
        String canonical = ReachAiProjectRequestSigner.canonical(
                request.method(),
                request.path(),
                request.projectCode(),
                request.appKey(),
                request.timestamp(),
                request.nonce(),
                request.bodySha256());
        String expected = com.enterprise.ai.reach.sdk.auth.ReachAiSigner.sign(
                credential.getAppSecret(), canonical);
        if (!constantTimeEquals(expected, request.signature())
                || !nonceStore.tryConsume(
                request.projectCode(), request.appKey(), request.nonce(), now,
                nonceTtlSeconds, nonceMaxEntries)) {
            throw invalid();
        }
        return new VerifiedProjectRequest(
                credential.getProjectId(),
                credential.getProjectCode(),
                credential.getId(),
                sha256(credential.getAppKey()));
    }

    private void validateShape(ProjectRequest request) {
        if (request == null || blank(request.projectCode()) || blank(request.appKey())
                || blank(request.method()) || blank(request.path()) || blank(request.timestamp())
                || blank(request.nonce()) || blank(request.bodySha256()) || blank(request.signature())) {
            throw invalid();
        }
        String project = request.projectCode().trim();
        String method = request.method().trim().toUpperCase(Locale.ROOT);
        String path = request.path().trim();
        if (!project.matches("[a-z0-9][a-z0-9_-]{0,95}")
                || !isAllowedProjectEndpoint(method, project, path)
                || path.contains("?") || path.contains("#") || path.contains("..")
                || request.appKey().length() > 128 || request.nonce().length() > 128
                || request.timestamp().length() > 20
                || !request.bodySha256().matches("(?i)[0-9a-f]{64}")
                || !request.signature().matches("(?i)[0-9a-f]{64}")) {
            throw invalid();
        }
    }

    private static boolean isAllowedProjectEndpoint(String method, String project, String path) {
        String indexBase = INGRESS_PREFIX + project + "/biz-index/";
        if (path.startsWith(indexBase)) {
            return "POST".equals(method) && path.substring(indexBase.length())
                    .matches("[A-Za-z][A-Za-z0-9_]{1,62}/(declare|upsert|batch|delete|status|search)");
        }
        String workflowBase = PROJECT_WORKFLOWS_PREFIX + project;
        if (path.startsWith(workflowBase + "/")) {
            String sub = path.substring(workflowBase.length());
            if ("POST".equals(method)) {
                return "/run".equals(sub)
                        || "/stream".equals(sub)
                        || "/start".equals(sub)
                        || "/executions/query".equals(sub)
                        || PROJECT_WORKFLOW_POST_EXEC_SUBPATH.matcher(sub).matches();
            }
            if ("GET".equals(method)) {
                return PROJECT_WORKFLOW_GET_EXEC_SUBPATH.matcher(sub).matches();
            }
            return false;
        }
        String resourceBase = PROJECT_RESOURCES_PREFIX + project;
        if (path.startsWith(resourceBase + "/")) {
            return "POST".equals(method)
                    && PROJECT_RESOURCE_POST_SUBPATHS.contains(path.substring(resourceBase.length()));
        }
        return "POST".equals(method) && ("/api/embed/token/exchange".equals(path)
                || ("/api/registry/projects/" + project + "/agents/sync").equals(path)
                || ("/api/registry/projects/" + project + "/agent-graphs/sync").equals(path)
                || ("/api/registry/projects/" + project + "/workflow-run-events").equals(path)
                || ("/api/activity-ingress/projects/" + project + "/events").equals(path)
                || "/api/embed/token/business-session/revoke".equals(path));
    }

    private static boolean constantTimeEquals(String expected, String supplied) {
        return expected != null && supplied != null && MessageDigest.isEqual(
                expected.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8),
                supplied.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(String value) {
        return ReachAiProjectRequestSigner.bodySha256Hex(
                String.valueOf(value).getBytes(StandardCharsets.UTF_8));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("project request credential is invalid");
    }

    public record ProjectRequest(
            String projectCode,
            String appKey,
            String method,
            String path,
            String timestamp,
            String nonce,
            String bodySha256,
            String signature
    ) {
    }

    public record VerifiedProjectRequest(
            Long projectId,
            String projectCode,
            Long credentialId,
            String appKeyHash
    ) {
    }
}
