package com.enterprise.ai.runtime.execution;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialCipher;
import com.enterprise.ai.runtime.execution.interaction.WorkflowApprovalAssignment;
import com.enterprise.ai.runtime.execution.interaction.WorkflowWebhookSignatureSupport;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Named-approver side of HUMAN_APPROVAL. Approvers only record a decision here; the Workflow is
 * resumed by the original runner's own client with its freshly authenticated identity, so an
 * approver never lends their authority and no runner authority is restored from stored data.
 */
@Service
public class RuntimeWorkflowApprovalService {

    public static final String PENDING_CODE = "WORKFLOW_APPROVAL_PENDING";
    public static final String APPROVAL_POLICY_KEY = "approvalPolicy";
    public static final String PENDING_NOTIFY_KEY = "_pendingApprovalNotify";
    public static final String APPROVAL_WEBHOOK_KEY = "approvalWebhook";
    public static final String ON_TIMEOUT_KEY = "onTimeout";
    private static final long WEBHOOK_MAX_SKEW_SECONDS = 300L;
    static final int SCAN_LIMIT = 500;
    /** After a decision the runner's client has this long to pick it up and continue. */
    static final long DECIDED_PICKUP_HOURS = 24;
    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private final RuntimeInteractionSessionMapper sessionMapper;
    private final RuntimeWorkflowInteractionSessionService sessionService;
    private volatile RuntimeWorkflowCredentialCipher credentialCipher;
    private volatile WorkflowExternalDecisionResumePort externalDecisionResumePort;
    private volatile ObjectProvider<WorkflowExternalDecisionResumePort> externalDecisionResumePortProvider;

    public RuntimeWorkflowApprovalService(RuntimeInteractionSessionMapper sessionMapper,
                                          RuntimeWorkflowInteractionSessionService sessionService) {
        this.sessionMapper = sessionMapper;
        this.sessionService = sessionService;
    }

    @Autowired(required = false)
    public void setCredentialCipher(RuntimeWorkflowCredentialCipher credentialCipher) {
        this.credentialCipher = credentialCipher;
    }

    @Autowired(required = false)
    public void setExternalDecisionResumePortProvider(
            ObjectProvider<WorkflowExternalDecisionResumePort> externalDecisionResumePortProvider) {
        this.externalDecisionResumePortProvider = externalDecisionResumePortProvider;
    }

    public void setExternalDecisionResumePort(WorkflowExternalDecisionResumePort externalDecisionResumePort) {
        this.externalDecisionResumePort = externalDecisionResumePort;
    }

    private WorkflowExternalDecisionResumePort resolveExternalDecisionResumePort() {
        WorkflowExternalDecisionResumePort direct = this.externalDecisionResumePort;
        if (direct != null) {
            return direct;
        }
        ObjectProvider<WorkflowExternalDecisionResumePort> provider = this.externalDecisionResumePortProvider;
        return provider == null ? null : provider.getIfAvailable();
    }

    /** Platform approver attested by Control's signed internal call. */
    public record Approver(String runtimeUserId, String username, String displayName, List<String> roles,
                           List<String> projectScope, boolean admin) {
        public Approver {
            roles = roles == null ? List.of() : roles.stream().filter(StringUtils::hasText)
                    .map(role -> role.trim().toUpperCase(Locale.ROOT)).toList();
            projectScope = projectScope == null ? List.of() : List.copyOf(projectScope);
        }

        String label() {
            return StringUtils.hasText(displayName) ? displayName : username;
        }

        boolean coversProject(String projectCode) {
            return projectScope.contains("*") || (projectCode != null && projectScope.contains(projectCode));
        }
    }

    public static final class ApprovalException extends RuntimeException {
        private final int status;
        private final String code;

        ApprovalException(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        public int status() { return status; }
        public String code() { return code; }
    }

    /**
     * Turns a waiting HUMAN_APPROVAL with named approvers into an ASSIGNED_APPROVAL wait, and propagates
     * timeout-routing / IM webhook notification policies into continuation metadata.
     */
    public static RuntimeWorkflowInteractionSessionService.CreateRequest assign(
            RuntimeWorkflowInteractionSessionService.CreateRequest base,
            Map<String, Object> resultMetadata,
            Map<String, Object> runner,
            Map<String, Object> labels) {
        if (base == null || resultMetadata == null) return base;
        Map<String, Object> policy = resultMetadata.get(APPROVAL_POLICY_KEY) instanceof Map<?, ?> rawPolicy
                ? copyStringKeyMap(rawPolicy) : Map.of();
        WorkflowApprovalAssignment assignment =
                WorkflowApprovalAssignment.fromMap(resultMetadata.get(WorkflowApprovalAssignment.METADATA_KEY));
        boolean hasPolicy = !policy.isEmpty();
        if ((assignment == null || assignment.isEmpty()) && !hasPolicy) return base;

        Map<String, Object> continuation = base.continuation() == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(base.continuation());
        if (hasPolicy) {
            String onTimeout = firstText(policy.get("onTimeout"));
            if (StringUtils.hasText(onTimeout)) {
                continuation.put(ON_TIMEOUT_KEY, onTimeout);
            }
            String notifyUrl = firstText(policy.get("notifyWebhookUrl"));
            if (StringUtils.hasText(notifyUrl)) {
                Map<String, Object> notify = new LinkedHashMap<>();
                notify.put("url", notifyUrl);
                notify.put("format", firstText(policy.get("notifyWebhookFormat"), "standard"));
                String notifySecret = firstText(policy.get("notifyWebhookSecret"));
                if (StringUtils.hasText(notifySecret)) {
                    notify.put("secret", notifySecret);
                }
                continuation.put(PENDING_NOTIFY_KEY, notify);
            }
        }
        if (labels != null) labels.forEach((key, value) -> { if (value != null) continuation.putIfAbsent(key, value); });

        if (assignment == null || assignment.isEmpty()) {
            return new RuntimeWorkflowInteractionSessionService.CreateRequest(base.interactionId(), base.sourceType(),
                    base.runId(), base.traceId(), base.workflowId(), base.workflowVersionId(), base.graphSpecSnapshotJson(),
                    base.nodeId(), base.interactionType(), base.resumeCheckpoint(),
                    base.uiRequest(), continuation, base.appId(), base.tenantId(),
                    base.sessionId(), base.userId(), base.ttlSeconds());
        }
        continuation.put(WorkflowApprovalAssignment.METADATA_KEY, assignment.toMap());
        continuation.remove(WorkflowApprovalAssignment.DECISION_KEY);
        Map<String, Object> runnerView = new LinkedHashMap<>();
        if (runner != null) runner.forEach((key, value) -> { if (value != null) runnerView.put(key, value); });
        continuation.put(WorkflowApprovalAssignment.RUNNER_KEY, runnerView);
        Integer ttl = base.ttlSeconds() == null || base.ttlSeconds() <= 0
                ? WorkflowApprovalAssignment.DEFAULT_TTL_SECONDS
                : Math.min(base.ttlSeconds(), WorkflowApprovalAssignment.MAX_TTL_SECONDS);
        return new RuntimeWorkflowInteractionSessionService.CreateRequest(base.interactionId(), base.sourceType(),
                base.runId(), base.traceId(), base.workflowId(), base.workflowVersionId(), base.graphSpecSnapshotJson(),
                base.nodeId(), WorkflowApprovalAssignment.INTERACTION_TYPE, base.resumeCheckpoint(),
                pendingUiRequest(base.uiRequest(), assignment, null), continuation, base.appId(), base.tenantId(),
                base.sessionId(), base.userId(), ttl);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> pendingUiRequest(Object raw, WorkflowApprovalAssignment assignment,
                                                Map<String, Object> decision) {
        Map<String, Object> ui = raw instanceof Map<?, ?> map
                ? new LinkedHashMap<>((Map<String, Object>) map) : new LinkedHashMap<>();
        ui.put("component", WorkflowApprovalAssignment.COMPONENT);
        ui.remove("fields");
        ui.put("actions", List.of(Map.of("id", "cancel", "action", "cancel", "label", "撤回", "style", "secondary")));
        Map<String, Object> extension = ui.get("extension") instanceof Map<?, ?> ext
                ? new LinkedHashMap<>((Map<String, Object>) ext) : new LinkedHashMap<>();
        Map<String, Object> approval = new LinkedHashMap<>();
        approval.put("assignees", assignment.assigneeLabel());
        approval.put("status", decision == null ? "PENDING" : decision.get("decision"));
        if (decision != null) {
            approval.put("approverName", decision.get("approverName"));
            if (decision.get("comment") != null) approval.put("comment", decision.get("comment"));
            approval.put("decidedAt", decision.get("decidedAt"));
        }
        extension.put("assignedApproval", approval);
        ui.put("extension", extension);
        return ui;
    }

    /** Pending items this approver may decide, or every pending item for a platform admin asking for all. */
    public List<Map<String, Object>> listPending(Approver approver, boolean all, int limit) {
        List<RuntimeInteractionSessionEntity> rows = sessionMapper.selectList(baseQuery()
                .eq(RuntimeInteractionSessionEntity::getStatus, "WAITING_USER")
                .gt(RuntimeInteractionSessionEntity::getExpiresAt, LocalDateTime.now())
                .orderByDesc(RuntimeInteractionSessionEntity::getCreateTime)
                .last("LIMIT " + SCAN_LIMIT));
        List<Map<String, Object>> views = new ArrayList<>();
        for (RuntimeInteractionSessionEntity row : rows) {
            Map<String, Object> continuation = sessionService.readMap(row.getContinuationJson());
            if (continuation.get(WorkflowApprovalAssignment.DECISION_KEY) instanceof Map<?, ?>) continue;
            boolean mine = canDecide(row, continuation, approver);
            if (!mine && !(all && approver.admin())) continue;
            views.add(view(row, continuation, approver));
            if (views.size() >= clamp(limit)) break;
        }
        return views;
    }

    /** Items this approver already decided, newest first. */
    public List<Map<String, Object>> listDecided(Approver approver, int limit) {
        List<RuntimeInteractionSessionEntity> rows = sessionMapper.selectList(baseQuery()
                .orderByDesc(RuntimeInteractionSessionEntity::getUpdateTime)
                .last("LIMIT " + SCAN_LIMIT));
        List<Map<String, Object>> views = new ArrayList<>();
        for (RuntimeInteractionSessionEntity row : rows) {
            Map<String, Object> continuation = sessionService.readMap(row.getContinuationJson());
            if (!(continuation.get(WorkflowApprovalAssignment.DECISION_KEY) instanceof Map<?, ?> decision)) continue;
            if (approver.username() == null
                    || !approver.username().equalsIgnoreCase(String.valueOf(decision.get("approverUsername")))) continue;
            views.add(view(row, continuation, approver));
            if (views.size() >= clamp(limit)) break;
        }
        return views;
    }

    public long countPending(Approver approver) {
        return listPending(approver, false, SCAN_LIMIT).size();
    }

    @Transactional
    public Map<String, Object> decide(String interactionId, Approver approver, String rawDecision, String comment) {
        String decision = normalizeDecision(rawDecision);
        if (decision == null) throw new ApprovalException(400, "WORKFLOW_APPROVAL_DECISION_INVALID", "请选择批准或拒绝");
        String trimmedComment = comment == null ? null : comment.trim();
        if (trimmedComment != null && trimmedComment.length() > 500) {
            throw new ApprovalException(400, "WORKFLOW_APPROVAL_COMMENT_TOO_LONG", "审批意见最多 500 字");
        }
        if (!StringUtils.hasText(interactionId)) throw notFound();
        RuntimeInteractionSessionEntity row = sessionMapper.selectForUpdate(interactionId.trim());
        if (row == null || !WorkflowApprovalAssignment.INTERACTION_TYPE.equals(row.getInteractionType())
                || !"WORKFLOW".equals(row.getSourceType())) {
            throw notFound();
        }
        Map<String, Object> continuation = sessionService.readMap(row.getContinuationJson());
        boolean mine = canDecide(row, continuation, approver);
        if (!mine && !approver.admin()) {
            throw new ApprovalException(403, "WORKFLOW_APPROVAL_FORBIDDEN", "这条审批没有指派给你");
        }
        if (continuation.get(WorkflowApprovalAssignment.DECISION_KEY) instanceof Map<?, ?> existing) {
            throw new ApprovalException(409, "WORKFLOW_APPROVAL_ALREADY_DECIDED",
                    "已被 " + existing.get("approverName") + " 处理");
        }
        if (!"WAITING_USER".equals(row.getStatus())) {
            throw new ApprovalException(409, "WORKFLOW_APPROVAL_CLOSED", "这次运行已经结束，不能再审批");
        }
        LocalDateTime now = LocalDateTime.now();
        if (row.getExpiresAt() != null && !row.getExpiresAt().isAfter(now)) {
            throw new ApprovalException(409, "WORKFLOW_APPROVAL_EXPIRED", "审批已超时");
        }
        WorkflowApprovalAssignment assignment =
                WorkflowApprovalAssignment.fromMap(continuation.get(WorkflowApprovalAssignment.METADATA_KEY));
        if (assignment != null && !assignment.allowRunner() && isRunner(row, approver)) {
            throw new ApprovalException(403, "WORKFLOW_APPROVAL_SELF_FORBIDDEN", "不能审批自己发起的运行");
        }
        Map<String, Object> decided = new LinkedHashMap<>();
        decided.put("decision", decision);
        decided.put("approverUsername", approver.username());
        decided.put("approverName", approver.label());
        decided.put("approverUserId", approver.runtimeUserId());
        if (StringUtils.hasText(trimmedComment)) decided.put("comment", trimmedComment);
        decided.put("decidedAt", ISO.format(now));
        decided.put("onBehalf", !mine);
        continuation.put(WorkflowApprovalAssignment.DECISION_KEY, decided);
        Map<String, Object> ui = pendingUiRequest(sessionService.readMap(row.getUiRequestJson()),
                assignment == null ? new WorkflowApprovalAssignment(List.of(), List.of(), false) : assignment, decided);
        LocalDateTime pickup = now.plusHours(DECIDED_PICKUP_HOURS);
        LocalDateTime expiresAt = row.getExpiresAt() == null || row.getExpiresAt().isBefore(pickup)
                ? pickup : row.getExpiresAt();
        int revision = row.getRevision() == null ? 0 : row.getRevision();
        int updated = sessionMapper.update(null, new UpdateWrapper<RuntimeInteractionSessionEntity>()
                .eq("id", row.getId())
                .eq("status", "WAITING_USER")
                .eq("revision", revision)
                .set("continuation_json", sessionService.writeJson(continuation))
                .set("ui_request_json", sessionService.writeJson(ui))
                .set("expires_at", expiresAt)
                .set("revision", revision + 1)
                .set("update_time", now));
        if (updated != 1) {
            throw new ApprovalException(409, "WORKFLOW_APPROVAL_CONFLICT", "这条审批刚刚发生了变化，请刷新后再试");
        }
        Map<String, Object> event = new LinkedHashMap<>(decided);
        event.remove("approverUserId");
        sessionService.writeEvent(row.getId(), "APPROVAL_DECIDED", event, approver.runtimeUserId());
        row.setContinuationJson(sessionService.writeJson(continuation));
        row.setUiRequestJson(sessionService.writeJson(ui));
        row.setExpiresAt(expiresAt);
        notifyExternalDecisionAfterCommit(row, "APPROVER_DECIDE");
        return view(row, continuation, approver);
    }

    /**
     * Records an approval decision submitted via signed external IM callback (Feishu / DingTalk / WeCom / Standard).
     * Verifies timestamped HMAC-SHA256 signature against the per-approval encrypted callback secret.
     */
    @Transactional
    public Map<String, Object> decideByWebhook(String interactionId,
                                               Map<String, String> headers,
                                               String rawBody) {
        if (!StringUtils.hasText(interactionId)) throw notFound();
        RuntimeInteractionSessionEntity row = sessionMapper.selectForUpdate(interactionId.trim());
        if (row == null || !"WORKFLOW".equals(row.getSourceType())) {
            throw notFound();
        }
        Map<String, Object> continuation = sessionService.readMap(row.getContinuationJson());
        Map<String, Object> webhookCfg = continuation.get(APPROVAL_WEBHOOK_KEY) instanceof Map<?, ?> rawCfg
                ? copyStringKeyMap(rawCfg) : Map.of();
        if (webhookCfg.isEmpty() || !Boolean.TRUE.equals(webhookCfg.get("enabled"))) {
            throw new ApprovalException(403, "WORKFLOW_APPROVAL_WEBHOOK_DISABLED",
                    "该审批未启用外部 IM 回调");
        }
        String expectedSecret = resolveWebhookSecret(webhookCfg);
        if (!StringUtils.hasText(expectedSecret)) {
            throw new ApprovalException(403, "WORKFLOW_APPROVAL_WEBHOOK_SECRET_MISSING",
                    "该审批未配置回调签名密钥，拒绝未签名外部回调");
        }
        verifyWebhookSignature(expectedSecret, headers, rawBody);

        Map<String, Object> parsedBody = sessionService.readMap(rawBody);
        WebhookDecisionPayload parsed = extractWebhookDecision(parsedBody);
        String decision = normalizeDecision(parsed.decision());
        if (decision == null) {
            throw new ApprovalException(400, "WORKFLOW_APPROVAL_DECISION_INVALID",
                    "回调缺少有效 decision（支持 approve / reject）");
        }
        String comment = parsed.comment() == null ? null : parsed.comment().trim();
        if (comment != null && comment.length() > 500) {
            comment = comment.substring(0, 500);
        }
        if (continuation.get(WorkflowApprovalAssignment.DECISION_KEY) instanceof Map<?, ?> existing) {
            String existingDecision = firstText(existing.get("decision"));
            if (decision.equalsIgnoreCase(existingDecision)) {
                Map<String, Object> replay = new LinkedHashMap<>();
                replay.put("interactionId", row.getId());
                replay.put("status", approvalStatus(row, continuation));
                replay.put("decision", existingDecision);
                replay.put("alreadyDecided", true);
                return replay;
            }
            throw new ApprovalException(409, "WORKFLOW_APPROVAL_ALREADY_DECIDED",
                    "已被 " + existing.get("approverName") + " 处理");
        }
        if (!"WAITING_USER".equals(row.getStatus())) {
            throw new ApprovalException(409, "WORKFLOW_APPROVAL_CLOSED", "这次运行已经结束，不能再审批");
        }
        LocalDateTime now = LocalDateTime.now();
        if (row.getExpiresAt() != null && !row.getExpiresAt().isAfter(now)) {
            throw new ApprovalException(409, "WORKFLOW_APPROVAL_EXPIRED", "审批已超时");
        }
        String approverName = firstText(parsed.approverName(), parsed.approverUsername(), "外部 IM 审批人");
        String approverUsername = firstText(parsed.approverUsername(), "im-webhook");

        Map<String, Object> decided = new LinkedHashMap<>();
        decided.put("decision", decision);
        decided.put("approverUsername", approverUsername);
        decided.put("approverName", approverName);
        decided.put("source", "IM_WEBHOOK");
        if (StringUtils.hasText(comment)) decided.put("comment", comment);
        decided.put("decidedAt", ISO.format(now));
        continuation.put(WorkflowApprovalAssignment.DECISION_KEY, decided);

        WorkflowApprovalAssignment assignment =
                WorkflowApprovalAssignment.fromMap(continuation.get(WorkflowApprovalAssignment.METADATA_KEY));
        Map<String, Object> ui = pendingUiRequest(sessionService.readMap(row.getUiRequestJson()),
                assignment == null ? new WorkflowApprovalAssignment(List.of(), List.of(), false) : assignment, decided);
        LocalDateTime pickup = now.plusHours(DECIDED_PICKUP_HOURS);
        LocalDateTime expiresAt = row.getExpiresAt() == null || row.getExpiresAt().isBefore(pickup)
                ? pickup : row.getExpiresAt();
        int revision = row.getRevision() == null ? 0 : row.getRevision();
        int updated = sessionMapper.update(null, new UpdateWrapper<RuntimeInteractionSessionEntity>()
                .eq("id", row.getId())
                .eq("status", "WAITING_USER")
                .eq("revision", revision)
                .set("continuation_json", sessionService.writeJson(continuation))
                .set("ui_request_json", sessionService.writeJson(ui))
                .set("expires_at", expiresAt)
                .set("revision", revision + 1)
                .set("update_time", now));
        if (updated != 1) {
            throw new ApprovalException(409, "WORKFLOW_APPROVAL_CONFLICT", "这条审批刚刚发生了变化，请稍后重试");
        }
        sessionService.writeEvent(row.getId(), "APPROVAL_DECIDED_BY_WEBHOOK", decided, "im-webhook:" + approverUsername);
        notifyExternalDecisionAfterCommit(row, "IM_WEBHOOK");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("interactionId", row.getId());
        result.put("status", "approved".equals(decision) ? "APPROVED" : "REJECTED");
        result.put("decision", decision);
        result.put("approverName", approverName);
        result.put("decidedAt", decided.get("decidedAt"));
        result.put("source", "IM_WEBHOOK");
        result.put("alreadyDecided", false);
        return result;
    }

    public static boolean isTimeoutRouteEnabled(Map<String, Object> continuation) {
        if (continuation == null) return false;
        String policy = firstText(continuation.get(ON_TIMEOUT_KEY));
        return "route_timeout".equalsIgnoreCase(policy) || "timeout".equalsIgnoreCase(policy);
    }

    public static Map<String, Object> buildTimeoutDecision(LocalDateTime expiredAt) {
        LocalDateTime ts = expiredAt == null ? LocalDateTime.now() : expiredAt;
        Map<String, Object> decided = new LinkedHashMap<>();
        decided.put("decision", "timeout");
        decided.put("timedOut", true);
        decided.put("approverUsername", "system-timeout");
        decided.put("approverName", "系统超时自动路由");
        decided.put("decidedAt", ISO.format(ts));
        decided.put("source", "TIMEOUT_POLICY");
        return decided;
    }

    /**
     * Runner-side status for the waiting card. Only the conversation that started the run may read it;
     * Control has already verified that the caller owns {@code sessionId}.
     */
    public Map<String, Object> runnerStatus(String interactionId, String sessionId, String userId, String appId) {
        if (!StringUtils.hasText(interactionId) || !StringUtils.hasText(sessionId)) throw notFound();
        RuntimeInteractionSessionEntity row = sessionMapper.selectById(interactionId.trim());
        if (row == null || !WorkflowApprovalAssignment.INTERACTION_TYPE.equals(row.getInteractionType())
                || !sessionId.trim().equals(row.getSessionId())
                || (StringUtils.hasText(userId) && !userId.trim().equals(row.getUserId()))
                || (StringUtils.hasText(appId) && StringUtils.hasText(row.getAppId()) && !appId.trim().equals(row.getAppId()))) {
            throw notFound();
        }
        Map<String, Object> continuation = sessionService.readMap(row.getContinuationJson());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("interactionId", row.getId());
        body.put("status", approvalStatus(row, continuation));
        body.put("sessionStatus", row.getStatus());
        if (row.getExpiresAt() != null) body.put("expiresAt", ISO.format(row.getExpiresAt()));
        WorkflowApprovalAssignment assignment =
                WorkflowApprovalAssignment.fromMap(continuation.get(WorkflowApprovalAssignment.METADATA_KEY));
        if (assignment != null) body.put("assignees", assignment.assigneeLabel());
        if (continuation.get(WorkflowApprovalAssignment.DECISION_KEY) instanceof Map<?, ?> decision) {
            body.put("approverName", decision.get("approverName"));
            if (decision.get("comment") != null) body.put("comment", decision.get("comment"));
            body.put("decidedAt", decision.get("decidedAt"));
        }
        return body;
    }

    /**
     * The decision the runner's resume must apply, as {action, values}; null while still pending.
     * The runner's own submitted action is never trusted for an ASSIGNED_APPROVAL session.
     */
    public static Map<String, Object> decisionForResume(Map<String, Object> continuation) {
        if (continuation == null || !(continuation.get(WorkflowApprovalAssignment.DECISION_KEY) instanceof Map<?, ?> decision)) {
            return null;
        }
        String rawDecision = firstText(decision.get("decision"));
        String action = "approved".equals(rawDecision) ? "confirm"
                : ("timeout".equals(rawDecision) ? "timeout" : "reject");
        Map<String, Object> values = new LinkedHashMap<>();
        for (String key : List.of("comment", "approverUsername", "approverName", "decidedAt", "timedOut", "source")) {
            if (decision.get(key) != null) values.put(key, decision.get(key));
        }
        Map<String, Object> resolved = new LinkedHashMap<>();
        resolved.put("action", action);
        resolved.put("values", values);
        return resolved;
    }

    private LambdaQueryWrapper<RuntimeInteractionSessionEntity> baseQuery() {
        return Wrappers.<RuntimeInteractionSessionEntity>lambdaQuery()
                .eq(RuntimeInteractionSessionEntity::getSourceType, "WORKFLOW")
                .eq(RuntimeInteractionSessionEntity::getInteractionType, WorkflowApprovalAssignment.INTERACTION_TYPE);
    }

    private boolean canDecide(RuntimeInteractionSessionEntity row, Map<String, Object> continuation, Approver approver) {
        WorkflowApprovalAssignment assignment =
                WorkflowApprovalAssignment.fromMap(continuation.get(WorkflowApprovalAssignment.METADATA_KEY));
        if (assignment == null) return false;
        if (assignment.assignedTo(approver.username(), List.of())) return true;
        // Role assignments only reach approvers whose role grant covers this project.
        return assignment.assignedTo(null, approver.roles()) && approver.coversProject(row.getAppId());
    }

    private static boolean isRunner(RuntimeInteractionSessionEntity row, Approver approver) {
        return StringUtils.hasText(approver.runtimeUserId()) && approver.runtimeUserId().equals(row.getUserId());
    }

    private Map<String, Object> view(RuntimeInteractionSessionEntity row, Map<String, Object> continuation,
                                     Approver approver) {
        Map<String, Object> ui = sessionService.readMap(row.getUiRequestJson());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("interactionId", row.getId());
        view.put("title", firstText(ui.get("title"), "人工确认"));
        view.put("message", ui.get("message"));
        view.put("workflowId", row.getWorkflowId());
        view.put("workflowName", firstText(continuation.get("workflowName"), continuation.get("toolName"), row.getWorkflowId()));
        view.put("agentName", continuation.get("agentName"));
        view.put("projectCode", row.getAppId());
        view.put("runId", row.getRunId());
        view.put("traceId", row.getTraceId());
        Map<String, Object> runner = continuation.get(WorkflowApprovalAssignment.RUNNER_KEY) instanceof Map<?, ?> raw
                ? sessionService.readMap(sessionService.writeJson(raw)) : Map.of();
        view.put("runnerName", firstText(runner.get("userName"), row.getUserId()));
        view.put("runnerUserId", row.getUserId());
        WorkflowApprovalAssignment assignment =
                WorkflowApprovalAssignment.fromMap(continuation.get(WorkflowApprovalAssignment.METADATA_KEY));
        view.put("assignees", assignment == null ? null : assignment.assigneeLabel());
        view.put("status", approvalStatus(row, continuation));
        view.put("sessionStatus", row.getStatus());
        view.put("createdAt", row.getCreateTime() == null ? null : ISO.format(row.getCreateTime()));
        view.put("expiresAt", row.getExpiresAt() == null ? null : ISO.format(row.getExpiresAt()));
        view.put("assignedToMe", canDecide(row, continuation, approver));
        view.put("selfRun", isRunner(row, approver) && (assignment == null || !assignment.allowRunner()));
        if (continuation.get(WorkflowApprovalAssignment.DECISION_KEY) instanceof Map<?, ?> decision) {
            Map<String, Object> decided = new LinkedHashMap<>();
            for (String key : List.of("decision", "approverName", "comment", "decidedAt", "onBehalf")) {
                if (decision.get(key) != null) decided.put(key, decision.get(key));
            }
            view.put("decision", decided);
        }
        return view;
    }

    /** PENDING / APPROVED / REJECTED (waiting for the runner) / CONTINUED / WITHDRAWN / EXPIRED / FAILED. */
    static String approvalStatus(RuntimeInteractionSessionEntity row, Map<String, Object> continuation) {
        Object decision = continuation.get(WorkflowApprovalAssignment.DECISION_KEY) instanceof Map<?, ?> map
                ? map.get("decision") : null;
        String status = row.getStatus() == null ? "" : row.getStatus();
        switch (status) {
            case "WAITING_USER", "RESUMING" -> {
                if (decision == null) {
                    return row.getExpiresAt() != null && !row.getExpiresAt().isAfter(LocalDateTime.now())
                            ? "EXPIRED" : "PENDING";
                }
                if ("timeout".equals(decision)) return "TIMED_OUT";
                return "approved".equals(decision) ? "APPROVED" : "REJECTED";
            }
            case "COMPLETED" -> {
                if (decision == null) return "COMPLETED";
                if ("timeout".equals(decision)) return "CONTINUED_TIMEOUT";
                return "approved".equals(decision) ? "CONTINUED_APPROVED" : "CONTINUED_REJECTED";
            }
            case "CANCELLED" -> { return "WITHDRAWN"; }
            case "EXPIRED" -> { return "EXPIRED"; }
            default -> { return status.isEmpty() ? "UNKNOWN" : status; }
        }
    }

    private static String normalizeDecision(String raw) {
        if (raw == null) return null;
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (Set.of("approve", "approved", "confirm").contains(value)) return "approved";
        if (Set.of("reject", "rejected", "deny").contains(value)) return "rejected";
        return null;
    }

    private static ApprovalException notFound() {
        return new ApprovalException(404, "WORKFLOW_APPROVAL_NOT_FOUND", "审批不存在");
    }

    private static int clamp(int limit) {
        return Math.max(1, Math.min(limit <= 0 ? 50 : limit, 200));
    }

    private static String firstText(Object... values) {
        for (Object value : values) {
            if (value != null && StringUtils.hasText(String.valueOf(value))) return String.valueOf(value).trim();
        }
        return null;
    }

    static List<String> stringList(Object raw) {
        if (!(raw instanceof Collection<?> values)) return List.of();
        return values.stream().filter(value -> value != null && StringUtils.hasText(String.valueOf(value)))
                .map(value -> String.valueOf(value).trim()).toList();
    }

    private void notifyExternalDecisionAfterCommit(RuntimeInteractionSessionEntity row, String decisionSource) {
        WorkflowExternalDecisionResumePort port = resolveExternalDecisionResumePort();
        if (port == null || row == null || !"WORKFLOW".equals(row.getSourceType())
                || !StringUtils.hasText(row.getAppId()) || !StringUtils.hasText(row.getRunId())) {
            return;
        }
        String projectCode = row.getAppId().trim();
        String runId = row.getRunId().trim();
        String interactionId = row.getId();
        Runnable task = () -> port.onExternalDecisionRecorded(projectCode, runId, interactionId, decisionSource);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    private String resolveWebhookSecret(Map<String, Object> webhookCfg) {
        String cipherText = firstText(webhookCfg.get("secretCipher"));
        if (!StringUtils.hasText(cipherText)
                || credentialCipher == null
                || !cipherText.startsWith("aesgcm:")) {
            return null;
        }
        return credentialCipher.decrypt(cipherText);
    }

    private void verifyWebhookSignature(String secret, Map<String, String> headers, String rawBody) {
        String timestamp = firstHeader(headers, "x-reachai-timestamp", "x-reachai-webhook-timestamp");
        String signature = firstHeader(headers, "x-reachai-signature", "x-reachai-webhook-signature");
        if (!StringUtils.hasText(timestamp) || !StringUtils.hasText(signature)) {
            throw new ApprovalException(401, "WORKFLOW_APPROVAL_WEBHOOK_UNAUTHORIZED",
                    "缺少 X-ReachAI-Timestamp 或 X-ReachAI-Signature 签名头");
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp.trim());
        } catch (NumberFormatException ex) {
            throw new ApprovalException(401, "WORKFLOW_APPROVAL_WEBHOOK_UNAUTHORIZED", "无效的签名时间戳");
        }
        long skew = Math.abs(Instant.now().getEpochSecond() - ts);
        if (skew > WEBHOOK_MAX_SKEW_SECONDS) {
            throw new ApprovalException(401, "WORKFLOW_APPROVAL_WEBHOOK_UNAUTHORIZED", "签名时间戳已过期");
        }
        String expected = "sha256=" + WorkflowWebhookSignatureSupport.signHmacSha256(
                secret, timestamp.trim() + "\n" + (rawBody == null ? "" : rawBody));
        byte[] a = expected.getBytes(StandardCharsets.UTF_8);
        byte[] b = signature.trim().getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(a, b)) {
            throw new ApprovalException(401, "WORKFLOW_APPROVAL_WEBHOOK_UNAUTHORIZED", "外部审批回调签名校验失败");
        }
    }

    private record WebhookDecisionPayload(String decision, String approverName, String approverUsername, String comment) { }

    private static WebhookDecisionPayload extractWebhookDecision(Map<String, Object> body) {
        if (body == null || body.isEmpty()) {
            return new WebhookDecisionPayload(null, null, null, null);
        }
        // Standard / DingTalk / WeCom flat payload
        String decision = firstText(body.get("decision"), body.get("action"));
        String approverName = firstText(body.get("approverName"), body.get("operatorName"), body.get("userName"));
        String approverUsername = firstText(body.get("approverUsername"), body.get("operatorId"), body.get("userId"));
        String comment = firstText(body.get("comment"), body.get("reason"));

        // Feishu interactive card callback: { action: { value: { decision, comment } }, operator: { open_id, name } }
        if (body.get("action") instanceof Map<?, ?> actionMap) {
            Map<String, Object> action = copyStringKeyMap(actionMap);
            if (action.get("value") instanceof Map<?, ?> valMap) {
                Map<String, Object> val = copyStringKeyMap(valMap);
                decision = firstText(val.get("decision"), val.get("action"), decision);
                comment = firstText(val.get("comment"), comment);
            }
        }
        if (body.get("operator") instanceof Map<?, ?> opMap) {
            Map<String, Object> op = copyStringKeyMap(opMap);
            approverName = firstText(op.get("name"), op.get("user_name"), approverName);
            approverUsername = firstText(op.get("open_id"), op.get("user_id"), approverUsername);
        }
        return new WebhookDecisionPayload(decision, approverName, approverUsername, comment);
    }

    private static String firstHeader(Map<String, String> headers, String... names) {
        if (headers == null || headers.isEmpty()) return null;
        for (String name : names) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)
                        && StringUtils.hasText(entry.getValue())) {
                    return entry.getValue().trim();
                }
            }
        }
        return null;
    }

    private static Map<String, Object> copyStringKeyMap(Map<?, ?> raw) {
        Map<String, Object> copy = new LinkedHashMap<>();
        raw.forEach((k, v) -> { if (k != null) copy.put(String.valueOf(k), v); });
        return copy;
    }
}
