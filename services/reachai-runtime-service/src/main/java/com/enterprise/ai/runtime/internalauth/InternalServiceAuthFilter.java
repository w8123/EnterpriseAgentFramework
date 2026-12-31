package com.enterprise.ai.runtime.internalauth;

import com.enterprise.ai.common.workflow.TraceWorkflowCandidateDrafts;
import com.enterprise.ai.common.internalauth.InternalHttpPathCanonicalizer;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.workflow.WorkflowDeletionReceipts;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Set;

/**
 * Fail-closed HMAC gate for Control→Runtime Agent execute (sync + SSE).
 * Caches a size-capped body so digest verification and controllers share identical bytes.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class InternalServiceAuthFilter extends OncePerRequestFilter {

    private static final Set<String> PROTECTED_PATHS = Set.of(
            com.enterprise.ai.common.agent.BusinessWriteContract.CHECK,
            com.enterprise.ai.common.agent.BusinessWriteContract.EXECUTE,
            com.enterprise.ai.common.agent.BusinessWriteContract.MARKET_PIN,
            com.enterprise.ai.common.agent.BusinessWriteContract.MARKET_READ,
            WorkflowDeletionReceipts.LIST_PATH,
            WorkflowDeletionReceipts.ACK_PATH,
            TraceWorkflowCandidateDrafts.PATH,
            "/internal/runtime/sandbox/admin",
            "/internal/runtime/office-files",
            "/internal/runtime/capability-references",
            "/internal/runtime/project-module-references",
            "/internal/runtime/project-removal-impact",
            "/internal/runtime/workflows/studio/read-only-trials",
            "/internal/runtime/workflows/personal/run",
            "/internal/runtime/workflows/ai-coding/page-assistant/smoke-test",
            "/internal/runtime/agents/execution-target",
            "/internal/runtime/agents/chat-options",
            "/internal/runtime/agents/execute",
            "/internal/runtime/documents/execute",
            "/internal/runtime/agents/execute/stream");

    private static final java.util.regex.Pattern SDK_DEFINITION_SYNC_PATH =
            java.util.regex.Pattern.compile("^/internal/runtime/registry/projects/([^/]+)/(?:agent-graphs/sync|agents/sync|workflow-run-events)$");

    private final InternalServiceAuthVerifier verifier;
    private final InternalServiceAuthProperties properties;

    public InternalServiceAuthFilter(InternalServiceAuthVerifier verifier,
                                     InternalServiceAuthProperties properties) {
        this.verifier = verifier;
        this.properties = properties;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = normalizePath(request);
        if (InternalHttpPathCanonicalizer.isMalformedPath(path)) {
            return false;
        }
        if ("GET".equalsIgnoreCase(request.getMethod()) && "/internal/runtime/health".equals(path)) {
            return true;
        }
        if (isManagedWorkerPath(path)) {
            return true;
        }
        return !PROTECTED_PATHS.contains(path)
                && !isDebugSessionPath(path)
                && !isWorkflowReleasePath(path)
                && !path.startsWith("/internal/runtime/a2a/")
                && !path.startsWith("/internal/runtime/managed-executions")
                && !path.startsWith("/internal/runtime/automations")
                && !("/internal/runtime/session-retention".equals(path)
                || path.startsWith("/internal/runtime/session-retention/"))
                && !path.startsWith("/internal/runtime/mcp/tool-executions")
                && !path.startsWith("/internal/runtime/usage/")
                && !isConsoleCapabilityInvocationPath(path)
                && !isHttpApiConsolePath(path)
                && !isAgentConfigDraftPath(path)
                && !isProjectAgentDraftPath(path)
                && !isProjectAttachmentPath(path)
                && !isProjectWorkflowExecutionPath(path)
                && !isExternalWorkflowExecutionPath(path)
                && !isRunOpsReplayPath(path)
                && !isWorkflowApprovalPath(path)
                && !isPageAssistantAttachmentPath(path)
                && !isPlatformEgressHostPath(path)
                && !isInternalEgressHostPath(path)
                && !isFlowEvolutionPath(path)
                && !isWorkflowCredentialPath(path)
                && sdkDefinitionSyncProjectCode(path) == null
                && !path.startsWith("/internal/runtime/agents/sessions/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String path = normalizePath(request);
        if (InternalHttpPathCanonicalizer.isMalformedPath(path)) {
            writeUnauthorized(response, path);
            return;
        }
        byte[] bodyBytes;
        try {
            int limit = "/internal/runtime/office-files".equals(path) ? 6 * 1024 * 1024 : properties.maxBodyBytes();
            bodyBytes = CachedBodyHttpServletRequest.readCapped(request, limit);
        } catch (IOException ex) {
            writeUnauthorized(response, path);
            return;
        }
        CachedBodyHttpServletRequest cached = new CachedBodyHttpServletRequest(request, bodyBytes);
        Optional<VerifiedInternalServiceAuth> verified = verifier.verify(
                cached.getMethod(),
                path,
                cached.getHeader(InternalServiceAuthHeaders.CALLER),
                cached.getHeader(InternalServiceAuthHeaders.IDENTITY_SOURCE),
                cached.getHeader(InternalServiceAuthHeaders.IDENTITY_TENANT_ID),
                cached.getHeader(InternalServiceAuthHeaders.IDENTITY_USER_ID),
                cached.getHeader(InternalServiceAuthHeaders.TIMESTAMP),
                cached.getHeader(InternalServiceAuthHeaders.NONCE),
                cached.getHeader(InternalServiceAuthHeaders.BODY_SHA256),
                cached.getHeader(InternalServiceAuthHeaders.SIGNATURE),
                bodyBytes,
                System.currentTimeMillis());
        boolean capabilityCaller = InternalServiceAuthHeaders.CALLER_CAPABILITY.equals(
                verified.map(VerifiedInternalServiceAuth::caller).orElse(null));
        if (verified.isEmpty()
                || (capabilityCaller && !isInternalEgressHostPath(path))
                || (("/internal/runtime/sandbox/admin".equals(path)
                || "/internal/runtime/capability-references".equals(path)
                || "/internal/runtime/project-module-references".equals(path)
                || "/internal/runtime/project-removal-impact".equals(path)
                || "/internal/runtime/workflows/studio/read-only-trials".equals(path)
                || "/internal/runtime/workflows/personal/run".equals(path)
                || isWorkflowReleasePath(path)
                || isDebugSessionPath(path) || isConsoleCapabilityInvocationPath(path)
                || isHttpApiConsolePath(path) || isAgentConfigDraftPath(path) || isRunOpsReplayPath(path)
                || isWorkflowApprovalPath(path) || isPageAssistantAttachmentPath(path)
                || isPlatformEgressHostPath(path) || isFlowEvolutionPath(path)
                || isWorkflowCredentialPath(path))
                && !InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION.equals(verified.get().identitySource()))) {
            writeUnauthorized(response, path);
            return;
        }
        String definitionSyncProject = sdkDefinitionSyncProjectCode(path);
        boolean projectCredential =
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL.equals(verified.get().identitySource());
        boolean projectDraftPath = isProjectAgentDraftPath(path)
                || isProjectAttachmentPath(path)
                || isProjectWorkflowExecutionPath(path);
        // Project draft commands bind the signed tenant to the body in their controller; all other project identities stay rejected.
        if ((definitionSyncProject != null || projectDraftPath || projectCredential)
                && (!projectCredential || !projectDraftPath && definitionSyncProject == null
                || definitionSyncProject != null && !definitionSyncProject.equals(verified.get().identityTenantId()))) {
            writeUnauthorized(response, path);
            return;
        }
        boolean workflowApiKey =
                InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY.equals(verified.get().identitySource());
        boolean externalWorkflowPath = isExternalWorkflowExecutionPath(path)
                || isAutomationWebhookPath(path)
                || isApprovalWebhookPath(path);
        if ((workflowApiKey || externalWorkflowPath) && !(workflowApiKey && externalWorkflowPath)) {
            writeUnauthorized(response, path);
            return;
        }
        cached.setAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR, verified.get());
        filterChain.doFilter(cached, response);
    }

    private static void writeUnauthorized(HttpServletResponse response, String path) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        if ("/internal/runtime/sandbox/admin".equals(path)) {
            response.getWriter().write("{\"message\":\"内部服务签名鉴权失败\"}");
            return;
        }
        response.getWriter().write(
                "{\"success\":false,\"code\":\"RUNTIME_INTERNAL_AUTH_REQUIRED\","
                        + "\"answer\":\"internal service authentication failed\"}");
    }

    /** Approver list and decisions carry the signed platform operator; runner status and IM webhook use their own contracts. */
    private static boolean isWorkflowApprovalPath(String path) {
        return path.startsWith("/internal/runtime/workflow-approvals/")
                && !path.endsWith("/runner-status")
                && !isApprovalWebhookPath(path);
    }

    private static boolean isRunOpsReplayPath(String path) {
        return path.startsWith("/internal/runtime/runops/traces/") && path.endsWith("/replay");
    }

    /** SDK definition sync writes Agent or Workflow drafts; Control forwards it only after verifying the project signature. */
    private static String sdkDefinitionSyncProjectCode(String path) {
        if (path == null) {
            return null;
        }
        java.util.regex.Matcher matcher = SDK_DEFINITION_SYNC_PATH.matcher(path);
        return matcher.matches() ? matcher.group(1) : null;
    }

    private static boolean isWorkflowReleasePath(String path) {
        return path.matches("/api/workflows/[^/]+/versions/(publish|[^/]+/rollback)")
                || path.equals("/internal/runtime/workflow-releases/context") || path.equals("/internal/runtime/workflow-releases/publish");
    }

    private static boolean isDebugSessionPath(String path) {
        return path.equals("/internal/runtime/debug-sessions") || path.startsWith("/internal/runtime/debug-sessions/");
    }

    private static boolean isConsoleCapabilityInvocationPath(String path) {
        return "/internal/runtime/console-capability-invocations".equals(path)
                || (path != null && path.matches("^/internal/runtime/console-capability-invocations/[0-9a-fA-F-]{36}$"));
    }

    private static boolean isHttpApiConsolePath(String path) {
        return "/internal/runtime/api-market/connections/list".equals(path)
                || "/internal/runtime/api-market/connections/save".equals(path)
                || "/internal/runtime/api-market/connections/options".equals(path)
                || "/internal/runtime/http-api-connections".equals(path)
                || "/internal/runtime/http-api-connections/project-default".equals(path)
                || "/internal/runtime/http-api-connections/override-removals".equals(path)
                || "/internal/runtime/http-api-invocations".equals(path)
                || (path != null && path.matches("^/internal/runtime/http-api-invocations/[0-9a-fA-F-]{36}$"));
    }

    private static boolean isAgentConfigDraftPath(String path) {
        return "/internal/runtime/agent-config-drafts/context".equals(path)
                || "/internal/runtime/agent-config-drafts/sdk-dependencies".equals(path)
                || "/internal/runtime/agent-config-drafts/versions".equals(path)
                || "/internal/runtime/agent-config-drafts/save".equals(path)
                || "/internal/runtime/agent-config-drafts/copy".equals(path)
                || "/internal/runtime/agent-config-drafts/publication-context".equals(path)
                || "/internal/runtime/agent-config-drafts/publish-approved".equals(path);
    }

    private static boolean isPageAssistantAttachmentPath(String path) {
        return path.matches("/internal/runtime/workflows/[^/]+/page-assistant/(context|attach)");
    }

    private static boolean isProjectAgentDraftPath(String path) {
        return path.startsWith("/internal/runtime/project-agent-config-drafts/");
    }

    private static boolean isProjectAttachmentPath(String path) {
        return path.matches("/internal/runtime/projects/[0-9]+/agent-supervisor/workflow-tools/attach");
    }

    private static boolean isProjectWorkflowExecutionPath(String path) {
        return path.startsWith("/internal/runtime/project-workflows/");
    }

    private static boolean isExternalWorkflowExecutionPath(String path) {
        return path.startsWith("/internal/runtime/external-workflows/");
    }

    private static boolean isAutomationWebhookPath(String path) {
        return path != null && path.matches("^/internal/runtime/automations/aut_[a-f0-9]{32}:webhook$");
    }

    private static boolean isApprovalWebhookPath(String path) {
        return path != null && path.matches("^/internal/runtime/workflow-approvals/[A-Za-z0-9._:-]{4,96}/webhook-decision$");
    }

    private static boolean isPlatformEgressHostPath(String path) {
        return "/api/platform/http-egress-hosts".equals(path)
                || path.startsWith("/api/platform/http-egress-hosts/");
    }

    private static boolean isInternalEgressHostPath(String path) {
        return "/internal/runtime/http-egress-hosts".equals(path);
    }

    private static boolean isFlowEvolutionPath(String path) {
        return path.startsWith("/api/flow-evolution/");
    }

    private static boolean isWorkflowCredentialPath(String path) {
        return "/api/workflows/credentials".equals(path)
                || path.startsWith("/api/workflows/credentials/")
                || path.startsWith("/internal/runtime/workflows/credentials/");
    }

    private static boolean isManagedWorkerPath(String path) {
        return path.startsWith("/internal/runtime/managed-worker/");
    }

    private static String normalizePath(HttpServletRequest request) {
        return InternalHttpPathCanonicalizer.canonicalize(request);
    }
}
