package com.enterprise.ai.control.identity;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.managed.ControlManagedExecutionRuntimeClient;
import com.enterprise.ai.control.managed.ControlManagedExecutionRuntimeClient.ApprovalDecisionRequest;
import com.enterprise.ai.control.managed.ControlManagedExecutionRuntimeClient.ApprovalDecisionView;
import com.enterprise.ai.control.managed.ControlManagedExecutionRuntimeClient.ApprovalView;
import com.enterprise.ai.control.managed.ControlManagedExecutionRuntimeClient.ExecutionView;
import com.enterprise.ai.control.managed.ControlManagedExecutionRuntimeClient.GatewayException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** A connection may locate its owner's task. Only the independently paired reviewer may see and decide the command. */
@Service
@RequiredArgsConstructor
public class PlatformAiManagedCardService {
    private static final String TENANT = "default";
    private static final Pattern TASK = Pattern.compile("ait_[0-9a-f]{24}");
    private static final Pattern EXECUTION = Pattern.compile("mex_[0-9a-f]{32}");
    private static final Pattern INTERACTION = Pattern.compile("mei_[0-9a-f]{32}");
    private static final Pattern INCOMPLETE = Pattern.compile("<(?:redacted|unsupported|max-depth)|\\p{Cf}|\\x00|…$");
    // The Windows and Unix launchers may have their host path masked. A masked argument is never reviewable.
    private static final Pattern SHELL_PREFIX = Pattern.compile(
            "^(?:\"<external-path>[^\"\\r\\n]*\\\\(?:pwsh|powershell)\\.exe\" -Command |<external-path> -(?:lc|c|Command) )");

    public record TaskBinding(String projectCode, String executionId) {}
    public interface TaskBindings {
        TaskBinding managedReviewBinding(String taskId);
    }

    public record Status(long connectionId, String taskId, String executionId, String interactionId,
                         String status, String approvalRequestId, String projectCode) {}
    public record Target(long connectionId, String taskId, String executionId, String interactionId) {}
    public record Preview(String username, long connectionId, String taskId, String executionId, String interactionId,
                          String approvalRequestId, String projectCode, String status, LocalDateTime expiresAt,
                          JsonNode uiRequest, String expectedDigest) {}

    private final PlatformAiReviewSessionService sessions;
    private final PlatformAiConnectionService connections;
    private final TaskBindings tasks;
    private final ControlManagedExecutionRuntimeClient runtime;
    private final PlatformAuthAuditService audit;

    public Status status(ConnectionIdentity identity, String taskId) {
        if (identity == null || identity.connectionId() == null || identity.session() == null) throw forbidden();
        return locate(identity.connectionId(), identity.session(), taskId);
    }

    @Transactional
    public Preview preview(String token, Target target) {
        var actor = sessions.authenticate(token, target.connectionId());
        return pending(actor, target);
    }

    @Transactional
    public ApprovalDecisionView decide(String token, Target target, String expectedDigest, boolean approve) {
        var actor = sessions.authenticate(token, target.connectionId());
        var current = pending(actor, target);
        if (!current.expectedDigest().equals(expectedDigest)) throw changed();
        if (!actor.expiresAt().isAfter(LocalDateTime.now())) throw forbidden();
        String action = approve ? "APPROVE" : "REJECT";
        var request = new ApprovalDecisionRequest(action, "review:" + action + ":" + expectedDigest);
        var receipt = call(() -> runtime.resolveApproval(current.executionId(), current.interactionId(),
                request, TENANT, actor.user().getId().toString()));
        if (receipt == null || !current.executionId().equals(receipt.executionId())
                || !current.interactionId().equals(receipt.interactionId())
                || !current.approvalRequestId().equals(receipt.approvalRequestId())
                || receipt.commandSequence() < 1
                || !(approve && !receipt.expired() ? "accept" : "decline").equals(receipt.decision())) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "审批回执不一致，请回读原任务");
        }
        audit.record(actor, "PLATFORM_AI_MANAGED_REVIEW_DECIDED", "MANAGED_EXECUTION", current.executionId(),
                Map.of("connectionId", current.connectionId(), "taskId", current.taskId(),
                        "interactionId", current.interactionId(), "expectedDigest", expectedDigest,
                        "decision", receipt.decision(), "expired", receipt.expired(),
                        "commandSequence", receipt.commandSequence()));
        return receipt;
    }

    private Status locate(long connectionId, PlatformAuthenticatedSession actor, String taskId) {
        if (actor.user() == null || actor.user().getId() == null || actor.expiresAt() == null
                || !actor.expiresAt().isAfter(LocalDateTime.now())
                || taskId == null || !TASK.matcher(taskId).matches()) throw forbidden();
        var binding = tasks.managedReviewBinding(taskId);
        var owner = actor.user().getId();
        if (binding == null || binding.executionId() == null || !EXECUTION.matcher(binding.executionId()).matches()
                || !connections.permitsManagedReview(connectionId, owner, binding.projectCode())) throw forbidden();
        // Runtime GET is tenant-scoped. Verify ownership and the original task before reading any approval payload.
        ExecutionView row = call(() -> runtime.get(binding.executionId(), TENANT, owner.toString()));
        if (row == null || !binding.executionId().equals(row.executionId()) || !TENANT.equals(row.tenantId())
                || !owner.toString().equals(row.requestedByUserId()) || !"AI_CODING_TASK".equals(row.sourceType())
                || !taskId.equals(row.sourceRef()) || !binding.projectCode().equalsIgnoreCase(row.projectCode())
                || !"CODEX".equals(row.executorProvider())) throw forbidden();
        boolean waiting = "WAITING_APPROVAL".equals(row.status()) && !row.cancelRequested();
        if (waiting && (row.pendingInteractionId() == null || !INTERACTION.matcher(row.pendingInteractionId()).matches()
                || row.pendingApprovalRequestId() == null || row.pendingApprovalRequestId().isBlank())) throw changed();
        return new Status(connectionId, taskId, row.executionId(), waiting ? row.pendingInteractionId() : null,
                row.status(), waiting ? row.pendingApprovalRequestId() : null, binding.projectCode());
    }

    private Preview pending(PlatformAuthenticatedSession actor, Target target) {
        var state = locate(target.connectionId(), actor, target.taskId());
        if (!state.executionId().equals(target.executionId()) || state.interactionId() == null
                || !state.interactionId().equals(target.interactionId())) throw changed();
        ApprovalView item = call(() -> runtime.approval(state.executionId(), TENANT, actor.user().getId().toString()));
        if (item == null || !"WAITING_USER".equals(item.status()) || item.expiresAt() == null
                || !item.expiresAt().isAfter(LocalDateTime.now())
                || !state.executionId().equals(item.executionId()) || !state.interactionId().equals(item.interactionId())
                || !state.approvalRequestId().equals(item.approvalRequestId())) throw changed();
        checkCommand(item);
        return new Preview(actor.user().getUsername(), target.connectionId(), state.taskId(), state.executionId(),
                state.interactionId(), state.approvalRequestId(), state.projectCode(), item.status(),
                item.expiresAt(), item.uiRequest(), digest(actor, state, item));
    }

    private void checkCommand(ApprovalView item) {
        JsonNode ui = item.uiRequest();
        if (!"reachai.managed-executor.approval.v1".equals(item.schema()) || ui == null
                || !"reachai.managed-executor.approval-ui.v1".equals(ui.path("schema").textValue())
                || !item.executionId().equals(ui.path("executionId").textValue())
                || !item.interactionId().equals(ui.path("interactionId").textValue())
                || !item.approvalRequestId().equals(ui.path("approvalRequestId").textValue())
                || !"COMMAND".equals(ui.path("approvalKind").textValue())) throw unsupported();
        var command = ui.path("command");
        // Both sanitizers cap an argv at 50. At the boundary the card cannot prove it was not clipped.
        if (!command.isArray() || command.isEmpty() || command.size() >= 50) throw unsupported();
        for (int index = 0; index < command.size(); index++) {
            String part = command.get(index).textValue();
            if (part == null || part.isBlank() || INCOMPLETE.matcher(part).find()
                    || part.codePointCount(0, part.length()) > (command.size() > 1 ? 1_000 : 2_000)
                    || (index == 0 ? SHELL_PREFIX.matcher(part).replaceFirst("") : part).contains("<external-path>")) {
                throw unsupported();
            }
        }
    }

    private String digest(PlatformAuthenticatedSession actor, Status state, ApprovalView item) {
        var data = JsonNodeFactory.instance.arrayNode().add("reachai.managed-review.v1")
                .add(actor.user().getId()).add(actor.user().getUsername()).add(state.connectionId())
                .add(state.taskId()).add(state.projectCode()).add(state.executionId()).add(state.interactionId())
                .add(state.approvalRequestId()).add(item.status()).add(item.expiresAt().toString()).add(item.uiRequest());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(data.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private <T> T call(Supplier<T> request) {
        try {
            return request.get();
        } catch (GatewayException failure) {
            if (failure.status() == 403 || failure.status() == 404) throw forbidden();
            if (failure.status() == 409) throw changed();
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "无法确认执行器状态，请回读原任务");
        }
    }

    private ResponseStatusException forbidden() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "无法访问该托管任务");
    }

    private ResponseStatusException changed() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "本次审批已变化或结束，请回读原任务");
    }

    private ResponseStatusException unsupported() {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "无法完整展示本次操作，请回工作台核对");
    }
}
