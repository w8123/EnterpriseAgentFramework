package com.enterprise.ai.runtime.identity;

import com.enterprise.ai.common.agent.HostedAgentAccess;

import com.fasterxml.jackson.annotation.JsonIgnore;
import org.springframework.util.StringUtils;

import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Trusted execution identity for Workflow credential scope and Knowledge ACL.
 * Must never be derived from GraphSpec business maps, model tool args, or public request body fields.
 * External JSON cannot set projectTrusted/userTrusted — only controlled factories may create trusted users.
 */
public final class WorkflowExecutionIdentity {

    public enum Source {
        AGENT,
        EMBED_SESSION,
        A2A_REMOTE_AGENT,
        AUTOMATION,
        /** A scheduled Automation acting as the employee who saved it, re-verified by Control per run. */
        AUTOMATION_EMPLOYEE,
        MCP_REMOTE_CLIENT,
        MCP_EMPLOYEE,
        PROJECT_WORKFLOW_API,
        WORKFLOW_EXTERNAL_API,
        STUDIO_PROJECT_TEST,
        DEBUG_UNTRUSTED
    }

    private final String workflowId;
    // Opaque handle to the current worker only. A persisted identity can never recover this grant.
    @JsonIgnore private final transient Object automationHandle;
    @JsonIgnore public Object automationHandle() { return automationHandle; }

    // Only constructed at the verified personal entry. Never restored from context, history or a checkpoint.
    private record Personal(String rootKind, String rootId, Long rootVersion,
                            Long version, String parentId, Long parentVersion, HostedAgentAccess host) {}
    private final Personal personal;

    public static WorkflowExecutionIdentity personalAgent(String user, String agent, Long version) {
        return personalEntry(user, "AGENT", agent, version, null);
    }

    public static WorkflowExecutionIdentity personal(String user, String workflow, Long version) {
        return personalEntry(user, "WORKFLOW", workflow, version, null);
    }

    public static WorkflowExecutionIdentity hostedAgent(String user, String agent, Long version, HostedAgentAccess host) {
        if (host == null || !host.live()) throw new IllegalArgumentException("应用入口授权已过期");
        return personalEntry(user, "AGENT", agent, version, host);
    }

    @JsonIgnore public HostedAgentAccess hostAccess() { return personal == null ? null : personal.host(); }

    private static WorkflowExecutionIdentity personalEntry(String user, String kind, String id, Long version, HostedAgentAccess host) {
        if (user == null || !user.matches("platform-user:[1-9][0-9]{0,18}") || !StringUtils.hasText(id)
                || version == null || version <= 0) throw new IllegalArgumentException("个人应用身份或版本无效");
        return new WorkflowExecutionIdentity(Source.AGENT, "default", null, null, user, false, true,
                List.of(), "WORKFLOW".equals(kind) ? id : null, new Personal(kind, id, version, version, null, null, host));
    }

    @JsonIgnore public boolean isPersonal() { return personal != null; }
    public Long personalVersionId() { return personal == null ? null : personal.version(); }
    public String personalRootKind() { return personal == null ? null : personal.rootKind(); }
    public String personalRootId() { return personal == null ? null : personal.rootId(); }
    public Long personalRootVersionId() { return personal == null ? null : personal.rootVersion(); }
    public Long personalParentVersionId() { return personal == null ? null : personal.parentVersion(); }
    public String personalParentId() { return personal == null ? null : personal.parentId(); }

    public WorkflowExecutionIdentity forWorkflow(String id, Long version) {
        if (personal == null) return forWorkflow(id);
        if (!StringUtils.hasText(id) || version == null || version <= 0 || personal.parentId() != null
                || id.equals(workflowId)) throw new IllegalArgumentException("子流程委托范围无效");
        String parent = "AGENT".equals(personal.rootKind()) ? workflowId : null;
        if (!"AGENT".equals(personal.rootKind()) && !personal.rootId().equals(workflowId)) {
            throw new IllegalArgumentException("个人应用不能多级委托子流程");
        }
        return new WorkflowExecutionIdentity(source, tenantId, null, null, userId, false, true, List.of(), id,
                new Personal(personal.rootKind(), personal.rootId(), personal.rootVersion(), version, parent,
                        parent == null ? null : personal.version(), personal.host()));
    }

    /** Set from the selected definition, never reconstructed from user input. */
    @JsonIgnore
    public boolean independentWorkflow() {
        return StringUtils.hasText(workflowId) && projectId == null && !StringUtils.hasText(projectCode);
    }

    public String workflowId() { return workflowId; }

    public WorkflowExecutionIdentity forWorkflow(String id) {
        if (personal != null && java.util.Objects.equals(workflowId, id)) return this;
        return new WorkflowExecutionIdentity(source, tenantId, projectId, projectCode,
                userId, projectTrusted, userTrusted, roles, id, null, automationHandle);
    }

    private final Source source;
    private final String tenantId;
    private final Long projectId;
    private final String projectCode;
    private final String userId;
    private final boolean projectTrusted;
    private final boolean userTrusted;
    private final List<String> roles;

    private WorkflowExecutionIdentity(
            Source source,
            String tenantId,
            Long projectId,
            String projectCode,
            String userId,
            boolean projectTrusted,
            boolean userTrusted) {
        this(source, tenantId, projectId, projectCode, userId, projectTrusted, userTrusted, List.of());
    }

    private WorkflowExecutionIdentity(Source source, String tenantId, Long projectId, String projectCode,
                                      String userId, boolean projectTrusted, boolean userTrusted, List<String> roles) {
        this(source, tenantId, projectId, projectCode, userId, projectTrusted, userTrusted, roles, null);
    }

    private WorkflowExecutionIdentity(Source source, String tenantId, Long projectId, String projectCode,
                                      String userId, boolean projectTrusted, boolean userTrusted, List<String> roles,
                                      String workflowId) {
        this(source, tenantId, projectId, projectCode, userId, projectTrusted, userTrusted, roles, workflowId, null);
    }

    private WorkflowExecutionIdentity(Source source, String tenantId, Long projectId, String projectCode,
                                      String userId, boolean projectTrusted, boolean userTrusted, List<String> roles,
                                      String workflowId, Personal personal) {
        this(source, tenantId, projectId, projectCode, userId, projectTrusted, userTrusted, roles, workflowId,
                personal, source == Source.AUTOMATION_EMPLOYEE ? new Object() : null);
    }

    private WorkflowExecutionIdentity(Source source, String tenantId, Long projectId, String projectCode,
                                      String userId, boolean projectTrusted, boolean userTrusted, List<String> roles,
                                      String workflowId, Personal personal, Object automationHandle) {
        this.automationHandle = automationHandle;
        this.personal = personal;
        this.workflowId = workflowId;
        this.source = source == null ? Source.DEBUG_UNTRUSTED : source;
        this.tenantId = StringUtils.hasText(tenantId) ? tenantId.trim() : null;
        this.projectId = projectId;
        this.projectCode = StringUtils.hasText(projectCode) ? projectCode.trim() : null;
        this.userId = StringUtils.hasText(userId) ? userId.trim() : null;
        this.projectTrusted = projectTrusted;
        this.userTrusted = userTrusted;
        this.roles = userTrusted && roles != null ? List.copyOf(roles) : List.of();
    }

    public static WorkflowExecutionIdentity fromAgent(Long projectId, String projectCode) {
        return fromAgent(null, projectId, projectCode, null);
    }

    public static WorkflowExecutionIdentity fromAgent(String tenantId,
                                                      Long projectId,
                                                      String projectCode,
                                                      String trustedUserId) {
        boolean userTrusted = StringUtils.hasText(trustedUserId);
        return new WorkflowExecutionIdentity(
                Source.AGENT, tenantId, projectId, projectCode, trustedUserId, true, userTrusted);
    }

    public static WorkflowExecutionIdentity fromEmbedSession(String tenantId,
                                                             Long projectId,
                                                             String projectCode,
                                                             String userId) {
        if (!StringUtils.hasText(userId)) {
            throw new IllegalArgumentException("Embed session identity requires userId");
        }
        return new WorkflowExecutionIdentity(
                Source.EMBED_SESSION, tenantId, projectId, projectCode, userId, true, true);
    }

    /** Roles are accepted only from Control's verified, signed Embed identity envelope. */
    public static WorkflowExecutionIdentity fromEmbedSession(String tenantId, Long projectId,
                                                             String projectCode, String userId,
                                                             List<String> roles) {
        if (!StringUtils.hasText(userId)) throw new IllegalArgumentException("Embed session identity requires userId");
        return new WorkflowExecutionIdentity(Source.EMBED_SESSION, tenantId, projectId, projectCode,
                userId, true, true, roles);
    }

    /**
     * A remote A2A Principal may execute the published Agent/project contract,
     * but it is never promoted to a ReachAI business user for personal-memory
     * or user-ACL resolution.
     */
    public static WorkflowExecutionIdentity fromA2aRemoteAgent(
            String tenantId,
            Long projectId,
            String projectCode,
            String principalKey) {
        if (!StringUtils.hasText(principalKey)) {
            throw new IllegalArgumentException("A2A remote Agent identity requires principalKey");
        }
        return new WorkflowExecutionIdentity(
                Source.A2A_REMOTE_AGENT, tenantId, projectId, projectCode,
                principalKey, true, false);
    }

    /**
     * Runtime-owned non-human identity for a version-pinned Automation.
     * It may resolve project-scoped credentials but is never promoted to a business user.
     */
    public static WorkflowExecutionIdentity fromAutomation(
            String tenantId,
            Long projectId,
            String projectCode,
            String principalId) {
        if (!StringUtils.hasText(principalId)) {
            throw new IllegalArgumentException("Automation identity requires principalId");
        }
        return new WorkflowExecutionIdentity(
                Source.AUTOMATION, tenantId, projectId, projectCode,
                principalId, true, false);
    }

    /**
     * A scheduled Automation acting as the employee who saved its pinned version. Control resolves the
     * employee's business account from an ACTIVE runtime user mapping before each run; the account and
     * roles never come from the Automation definition, its input or model output. Like any Automation it
     * can never wait for a person, so write approvals stop the run instead of executing.
     */
    public static WorkflowExecutionIdentity fromAutomationEmployee(
            String tenantId, Long projectId, String projectCode, String externalUserId, List<String> roles) {
        if (!StringUtils.hasText(externalUserId)) {
            throw new IllegalArgumentException("Automation employee identity requires externalUserId");
        }
        if (projectId == null && !StringUtils.hasText(projectCode)) {
            throw new IllegalArgumentException("Automation employee identity requires its business system");
        }
        return new WorkflowExecutionIdentity(Source.AUTOMATION_EMPLOYEE, tenantId, projectId, projectCode,
                externalUserId, true, true, roles);
    }

    public static WorkflowExecutionIdentity untrustedDebug() {
        return new WorkflowExecutionIdentity(Source.DEBUG_UNTRUSTED, null, null, null, null, false, false);
    }

    /** Internal signed Studio trial only: project credentials, never a business-user identity. */
    public static WorkflowExecutionIdentity fromAttestedStudioProjectTest(
            Long projectId, String projectCode, String platformActorId) {
        if (projectId == null || projectId <= 0 || !StringUtils.hasText(projectCode)
                || !StringUtils.hasText(platformActorId)) {
            throw new IllegalArgumentException("Attested Studio project test identity is incomplete");
        }
        return new WorkflowExecutionIdentity(Source.STUDIO_PROJECT_TEST, null, projectId,
                projectCode, "platform:" + platformActorId.trim(), true, false);
    }

    /**
     * A remote MCP Client may execute published platform contracts, but it is
     * never promoted to a ReachAI business user for personal-memory or
     * user-ACL resolution.
     */
    public static WorkflowExecutionIdentity fromMcpRemoteClient(
            String tenantId,
            Long projectId,
            String projectCode,
            String principalKey) {
        if (!StringUtils.hasText(principalKey)) {
            throw new IllegalArgumentException("MCP remote client identity requires principalKey");
        }
        return new WorkflowExecutionIdentity(
                Source.MCP_REMOTE_CLIENT, tenantId, projectId, projectCode,
                principalKey, true, false);
    }

    /**
     * An employee calling from their own AI tool through a personal connection Control
     * verified against the synced business-user directory. Unlike a remote MCP Client,
     * the employee is a trusted business user, so the business system sees the person.
     */
    public static WorkflowExecutionIdentity fromMcpEmployee(
            String tenantId,
            Long projectId,
            String projectCode,
            String externalUserId) {
        if (!StringUtils.hasText(externalUserId)) {
            throw new IllegalArgumentException("MCP employee identity requires externalUserId");
        }
        return new WorkflowExecutionIdentity(
                Source.MCP_EMPLOYEE, tenantId, projectId, projectCode,
                externalUserId, true, true);
    }

    /** Roles must come from the employee account in Control's verified, signed request. */
    public static WorkflowExecutionIdentity fromMcpEmployee(
            String tenantId, Long projectId, String projectCode, String externalUserId, List<String> roles) {
        if (!StringUtils.hasText(externalUserId)) {
            throw new IllegalArgumentException("MCP employee identity requires externalUserId");
        }
        return new WorkflowExecutionIdentity(Source.MCP_EMPLOYEE, tenantId, projectId, projectCode,
                externalUserId, true, true, roles);
    }

    /**
     * A project-signed business system calling its own published Workflows via Control.
     * Grants project-scoped credentials without ever promoting the caller to a business user.
     */
    public static WorkflowExecutionIdentity fromProjectWorkflowApi(
            String tenantId,
            Long projectId,
            String projectCode,
            String principalKey) {
        if (!StringUtils.hasText(projectCode) || !StringUtils.hasText(principalKey)) {
            throw new IllegalArgumentException("Project workflow API identity requires projectCode and principalKey");
        }
        return new WorkflowExecutionIdentity(
                Source.PROJECT_WORKFLOW_API, tenantId, projectId, projectCode,
                principalKey, true, false);
    }

    /**
     * An external HTTP caller authenticated by a Control-verified per-workflow API secret.
     * Grants project-scoped credentials only when the target workflow belongs to a project,
     * and is never promoted to a business user.
     */
    public static WorkflowExecutionIdentity fromWorkflowExternalApi(
            String tenantId,
            Long projectId,
            String projectCode,
            String principalKey) {
        if (!StringUtils.hasText(principalKey)) {
            throw new IllegalArgumentException("Workflow external API identity requires principalKey");
        }
        boolean hasProject = projectId != null || StringUtils.hasText(projectCode);
        return new WorkflowExecutionIdentity(
                Source.WORKFLOW_EXTERNAL_API, tenantId, projectId, projectCode,
                principalKey, hasProject, false);
    }

    /**
     * Bind an already attested caller to the server-resolved Agent target project.
     * This does not authorize access to that Agent. No business-input map is accepted here.
     * Caller source, tenant and principal retain the canonical factory semantics, including
     * non-human principals and untrusted modes; an absent caller keeps project-only Agent behavior.
     */
    public static WorkflowExecutionIdentity forAgentExecution(
            Long projectId, String projectCode, WorkflowExecutionIdentity caller) {
        if (caller == null) return fromAgent(projectId, projectCode);
        if (caller.isPersonal()) {
            if (projectId != null || StringUtils.hasText(projectCode) || !"AGENT".equals(caller.personalRootKind())
                    || caller.workflowId != null) throw new IllegalArgumentException("个人入口不能借用业务系统身份");
            return caller;
        }
        // Do not silently replace an attested business-system scope with the target Agent's
        // project: identical external user IDs need not denote the same person across systems.
        // The current Embed gateway attests the target separately and sends no project here;
        // an explicitly scoped Embed identity must nevertheless agree with the target.
        boolean businessCaller = caller.source == Source.EMBED_SESSION || caller.source == Source.MCP_EMPLOYEE
                || caller.source == Source.AUTOMATION_EMPLOYEE;
        boolean hasCallerProject = caller.projectId != null || StringUtils.hasText(caller.projectCode);
        boolean projectRequired = caller.source == Source.MCP_EMPLOYEE || caller.source == Source.AUTOMATION_EMPLOYEE;
        if (businessCaller && ((projectRequired && !hasCallerProject)
                || (hasCallerProject && !caller.authorizeProjectCredential(projectId, projectCode)))) {
            throw new IllegalArgumentException("business identity does not match the Agent project");
        }
        if (caller.source == Source.AUTOMATION_EMPLOYEE) {
            return new WorkflowExecutionIdentity(Source.AUTOMATION_EMPLOYEE, caller.tenantId, projectId,
                    projectCode, caller.userId, true, true, caller.roles, null, null, caller.automationHandle);
        }
        WorkflowExecutionIdentity resolved = restoreFromTrustedSnapshot(caller.source, caller.tenantId, projectId, projectCode, caller.userId);
        return new WorkflowExecutionIdentity(resolved.source, resolved.tenantId, resolved.projectId, resolved.projectCode,
                resolved.userId, resolved.projectTrusted, resolved.userTrusted, caller.roles);
    }

    /**
     * Rebuild identity for Runtime-owned session snapshots. Trust flags are derived only from
     * {@link Source}, never from client-supplied boolean fields.
     */
    public static WorkflowExecutionIdentity restoreFromTrustedSnapshot(
            Source source,
            String tenantId,
            Long projectId,
            String projectCode,
            String userId) {
        Source resolved = source == null ? Source.DEBUG_UNTRUSTED : source;
        return switch (resolved) {
            case EMBED_SESSION -> StringUtils.hasText(userId)
                    ? fromEmbedSession(tenantId, projectId, projectCode, userId)
                    : untrustedDebug();
            case AGENT -> StringUtils.hasText(userId)
                    ? fromAgent(tenantId, projectId, projectCode, userId)
                    : fromAgent(tenantId, projectId, projectCode, null);
            case A2A_REMOTE_AGENT -> StringUtils.hasText(userId)
                    ? fromA2aRemoteAgent(tenantId, projectId, projectCode, userId)
                    : untrustedDebug();
            case AUTOMATION -> StringUtils.hasText(userId)
                    ? fromAutomation(tenantId, projectId, projectCode, userId)
                    : untrustedDebug();
            // Never recreated from a snapshot: only a fresh per-run Control resolution may grant it.
            case AUTOMATION_EMPLOYEE -> StringUtils.hasText(userId)
                    ? fromAutomation(tenantId, projectId, projectCode, userId)
                    : untrustedDebug();
            case MCP_REMOTE_CLIENT -> StringUtils.hasText(userId)
                    ? fromMcpRemoteClient(tenantId, projectId, projectCode, userId)
                    : untrustedDebug();
            case MCP_EMPLOYEE -> StringUtils.hasText(userId)
                    ? fromMcpEmployee(tenantId, projectId, projectCode, userId)
                    : untrustedDebug();
            case PROJECT_WORKFLOW_API -> StringUtils.hasText(projectCode) && StringUtils.hasText(userId)
                    ? fromProjectWorkflowApi(tenantId, projectId, projectCode, userId)
                    : untrustedDebug();
            case WORKFLOW_EXTERNAL_API -> StringUtils.hasText(userId)
                    ? fromWorkflowExternalApi(tenantId, projectId, projectCode, userId)
                    : untrustedDebug();
            // A request-scoped Studio trust grant must never survive a generic context snapshot.
            case STUDIO_PROJECT_TEST -> untrustedDebug();
            case DEBUG_UNTRUSTED -> untrustedDebug();
        };
    }

    /**
     * Best-effort restore from Runtime-owned context snapshots. Ignores any projectTrusted/userTrusted
     * fields present in the map — trust is recomputed from source only.
     */
    public static WorkflowExecutionIdentity restoreFromContextMap(Map<?, ?> raw) {
        if (raw == null || raw.isEmpty()) {
            return untrustedDebug();
        }
        Source source = parseSource(raw.get("source"));
        String tenantId = text(raw.get("tenantId"));
        Long projectId = asLong(raw.get("projectId"));
        String projectCode = text(raw.get("projectCode"));
        String userId = text(raw.get("userId"));
        return restoreFromTrustedSnapshot(source, tenantId, projectId, projectCode, userId);
    }

    public Source getSource() {
        return source;
    }

    public String getTenantId() {
        return tenantId;
    }

    public Long getProjectId() {
        return projectId;
    }

    public String getProjectCode() {
        return projectCode;
    }

    public String getUserId() {
        return userId;
    }

    public boolean isProjectTrusted() {
        return projectTrusted;
    }

    public boolean isUserTrusted() {
        return userTrusted;
    }

    public Source source() {
        return source;
    }

    public String tenantId() {
        return tenantId;
    }

    public Long projectId() {
        return projectId;
    }

    public String projectCode() {
        return projectCode;
    }

    public String userId() {
        return userId;
    }

    public List<String> roles() {
        return roles;
    }

    public boolean projectTrusted() {
        return projectTrusted;
    }

    public boolean userTrusted() {
        return userTrusted;
    }

    @JsonIgnore
    public boolean canResolveProjectCredential() {
        return projectTrusted && (projectId != null || StringUtils.hasText(projectCode));
    }

    @JsonIgnore
    public boolean canResolveUserAcl() {
        return userTrusted && StringUtils.hasText(userId);
    }

    /**
     * Authorize a PROJECT-scoped credential against this identity.
     * When both id and code are present on credential and caller, both must match.
     * Conflicting id/code pairs are rejected (no OR short-circuit).
     */
    public boolean authorizeProjectCredential(Long credentialProjectId, String credentialProjectCode) {
        if (!canResolveProjectCredential()) {
            return false;
        }
        boolean credHasId = credentialProjectId != null;
        boolean credHasCode = StringUtils.hasText(credentialProjectCode);
        if (!credHasId && !credHasCode) {
            return false;
        }
        boolean idCompared = false;
        boolean idOk = true;
        if (projectId != null && credHasId) {
            idCompared = true;
            idOk = Objects.equals(projectId, credentialProjectId);
        }
        boolean codeCompared = false;
        boolean codeOk = true;
        if (StringUtils.hasText(projectCode) && credHasCode) {
            codeCompared = true;
            codeOk = projectCode.equalsIgnoreCase(credentialProjectCode.trim());
        }
        if (!idCompared && !codeCompared) {
            return false;
        }
        return idOk && codeOk;
    }

    private static Source parseSource(Object raw) {
        if (raw instanceof Source source) {
            return source;
        }
        if (raw == null) {
            return Source.DEBUG_UNTRUSTED;
        }
        try {
            return Source.valueOf(String.valueOf(raw).trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return Source.DEBUG_UNTRUSTED;
        }
    }

    private static Long asLong(Object raw) {
        if (raw instanceof Number number) {
            return number.longValue();
        }
        if (raw == null) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(raw).trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String text(Object raw) {
        if (raw == null) {
            return null;
        }
        String text = String.valueOf(raw).trim();
        return StringUtils.hasText(text) ? text : null;
    }
}
