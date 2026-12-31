package com.enterprise.ai.runtime.automation;

import com.enterprise.ai.runtime.sandbox.OfficeReports;
import com.enterprise.ai.runtime.sandbox.OfficeWorkspaceStore;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.WorkspaceFile;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Employees receive only their own artifacts. Persist the submission boundary separately from the
 * workflow result. A crash between submission and acknowledgement must never make a file replayable.
 */
@Service
@RequiredArgsConstructor
public class RuntimeAutomationReportDelivery {
    private static final String CHANNEL = "EMPLOYEE_REPORT_BOX";
    private static final Set<String> CLOSED = Set.of("REVIEW", "FAILED", "DEAD", "SUCCEEDED");

    private final RuntimeAutomationOccurrenceMapper occurrences;
    private final RuntimeAutomationMapper automations;
    private final RuntimeAutomationVersionMapper versions;
    private final RuntimeAutomationTargetValidator targets;
    private final RuntimeAutomationRunAs runAs;
    private final RuntimeAutomationJsonSupport json;
    private final OfficeWorkspaceStore store;

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public OfficeReports.AutomationPublisher publisher(RuntimeAutomationEntity plan, RuntimeAutomationVersionEntity version,
            RuntimeAutomationOccurrenceEntity occurrence, RuntimeAutomationRunAs.Decision decision) {
        return (recipient, file, skill, runId) -> {
            String key = json.fingerprint(List.of(occurrence.getId(), runId, skill, file.name(), file.sha256()));
            var row = occurrences.selectById(occurrence.getId());
            if (row == null || !"RUNNING".equals(row.getStatus()) || occurrence.getLeaseToken() == null
                    || !occurrence.getLeaseToken().equals(row.getLeaseToken())) throw blocked();
            var receipt = new Receipt(key, CHANNEL, version.getRunAsUserId(), version.getPrincipalId(),
                    roleDigest(decision), skill, runId, file.sha256(), null, null, "GENERATED", 0);
            var previous = receipts(row, json).get(key);
            if (previous != null) {
                if (!"DELIVERED".equals(previous.status())) throw blocked();
                requireRecipient(plan, version, row, previous, recipient);
                return store.download(recipient, previous.artifact()).artifact();
            }
            write(row, receipt);
            return send(plan, version, row, receipt, recipient, file);
        };
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void retry(RuntimeAutomationEntity plan, Long occurrenceId, String deliveryId) {
        var row = occurrences.selectById(occurrenceId);
        if (row == null || !plan.getId().equals(row.getAutomationId()) || !CLOSED.contains(row.getStatus())) throw blocked();
        var receipt = receipts(row, json).get(deliveryId);
        if (receipt == null || !receipt.retryable()) throw blocked();
        var version = versions.selectById(row.getAutomationVersionId());
        var owner = requireRecipient(plan, version, row, receipt, null);
        OfficeWorkspaceStore.Download staged;
        try {
            staged = store.download(pending(owner, row), receipt.staged());
        } catch (RuntimeException missing) {
            throw RuntimeAutomationException.conflict("AUTOMATION_REPORT_EXPIRED", "待交付文件已过期或不可用，请核对原记录");
        }
        if (!receipt.digest().equals(staged.artifact().sha256())) throw blocked();
        var file = new WorkspaceFile(staged.artifact().name(), staged.contentBase64(), receipt.digest());
        try {
            send(plan, version, row, receipt, owner, file);
        } catch (IllegalArgumentException | IllegalStateException failure) {
            throw RuntimeAutomationException.conflict("AUTOMATION_REPORT_UNCONFIRMED", "交付未成功确认，请刷新记录核对状态");
        }
        try {
            store.delete(pending(owner, row), receipt.staged());
        } catch (RuntimeException ignored) {
            // The accepted artifact must never be resent because temporary file cleanup failed.
        }
    }

    private OfficeWorkspaceStore.Artifact send(RuntimeAutomationEntity plan, RuntimeAutomationVersionEntity version,
            RuntimeAutomationOccurrenceEntity row, Receipt receipt, OfficeWorkspaceStore.Scope owner, WorkspaceFile file) {
        requireRecipient(plan, version, row, receipt, owner);
        Receipt submitted = receipt.transition("SUBMITTED", receipt.staged(), null);
        write(row, submitted);
        OfficeWorkspaceStore.Artifact artifact;
        try {
            artifact = store.publish(owner, List.of(file), receipt.skill(), receipt.runId(), List.of()).get(0);
        } catch (OfficeWorkspaceStore.QuotaRejected rejected) {
            // OfficeWorkspaceStore rejects this quota violation before persisting the snapshot.
            String staged = receipt.staged();
            if (staged == null) {
                try {
                    staged = store.upload(pending(owner, row), file.name(), file.contentBase64()).id();
                } catch (RuntimeException unavailable) {
                    write(row, submitted.transition("UNAVAILABLE", null, null));
                    throw rejected;
                }
            }
            write(row, submitted.transition("FAILED", staged, null));
            throw rejected;
        } catch (RuntimeException uncertain) {
            write(row, submitted.transition("UNKNOWN", null, null));
            throw new IllegalStateException("报表提交结果不明，请核实报表箱");
        }
        write(row, submitted.transition("DELIVERED", null, artifact.id()));
        return artifact;
    }

    private OfficeWorkspaceStore.Scope requireRecipient(RuntimeAutomationEntity original,
            RuntimeAutomationVersionEntity version, RuntimeAutomationOccurrenceEntity row,
            Receipt receipt, OfficeWorkspaceStore.Scope expected) {
        var plan = automations.selectById(original.getId());
        if (plan == null || version == null || !plan.getId().equals(row.getAutomationId())
                || !version.getId().equals(row.getAutomationVersionId())
                || !("ACTIVE".equals(plan.getStatus()) || "COMPLETED".equals(plan.getStatus()))
                || !RuntimeAutomationReplayPolicy.sameAuthorization(versions.selectById(plan.getCurrentVersionId()), version)
                || !CHANNEL.equals(receipt.channel()) || !Objects.equals(receipt.recipient(), version.getRunAsUserId())
                || !Objects.equals(receipt.principal(), version.getPrincipalId())) throw blocked();
        var target = targets.validate(new RuntimeAutomationViews.TargetCommand(
                version.getTargetType(), version.getTargetId(), version.getTargetVersionId()),
                plan.getProjectId(), plan.getProjectCode());
        RuntimeAutomationTargetValidator.requireStored(plan, version, target, json);
        var live = runAs.decide(plan, version);
        if (!RuntimeAutomationRunAs.EMPLOYEE.equals(live.mode()) || !receipt.roles().equals(roleDigest(live))) throw blocked();
        var owner = OfficeReports.scope(live.identity());
        if (expected != null && !expected.equals(owner)) throw blocked();
        return owner;
    }

    private String roleDigest(RuntimeAutomationRunAs.Decision decision) {
        return json.fingerprint(decision.identity().roles().stream().sorted().toList());
    }

    private static OfficeWorkspaceStore.Scope pending(OfficeWorkspaceStore.Scope owner, RuntimeAutomationOccurrenceEntity row) {
        return new OfficeWorkspaceStore.Scope(owner.tenantId(), owner.userId(), owner.projectCode(),
                "@automation-pending", "receipt-" + row.getId(), 0);
    }

    private void write(RuntimeAutomationOccurrenceEntity row, Receipt receipt) {
        var values = receipts(row, json);
        values.put(receipt.id(), receipt);
        var snapshot = json.readMap(row.getPrincipalSnapshotJson());
        snapshot.put("deliveries", values);
        String updated = json.write(snapshot);
        if (occurrences.updateReceipt(row, updated) != 1) throw blocked();
        row.setPrincipalSnapshotJson(updated);
    }

    private static RuntimeAutomationException blocked() {
        return RuntimeAutomationException.conflict("AUTOMATION_DELIVERY_BLOCKED",
                "交付状态、执行租约或原收件人授权已变化，不能发送。请重新核对记录。");
    }

    private static Map<String, Receipt> receipts(RuntimeAutomationOccurrenceEntity row, RuntimeAutomationJsonSupport json) {
        var result = new LinkedHashMap<String, Receipt>();
        if (json.readMap(row.getPrincipalSnapshotJson()).get("deliveries") instanceof Map<?, ?> raw) {
            raw.forEach((k, v) -> result.put(k.toString(), json.mapper().convertValue(v, Receipt.class)));
        }
        return result;
    }

    static List<String> personalReceipts(String snapshot, String actor, RuntimeAutomationJsonSupport json) {
        var row = new RuntimeAutomationOccurrenceEntity();
        row.setPrincipalSnapshotJson(snapshot);
        return receipts(row, json).values().stream()
                .filter(receipt -> CHANNEL.equals(receipt.channel()) && actor.equals(receipt.recipient()))
                .map(Receipt::status).sorted().toList();
    }

    static List<RuntimeAutomationViews.ReportDeliveryView> views(RuntimeAutomationEntity plan,
            RuntimeAutomationOccurrenceEntity row, RuntimeAutomationJsonSupport json) {
        var result = new ArrayList<RuntimeAutomationViews.ReportDeliveryView>();
        for (Receipt receipt : receipts(row, json).values()) {
            boolean retry = CLOSED.contains(row.getStatus()) && receipt.retryable()
                    && ("ACTIVE".equals(plan.getStatus()) || "COMPLETED".equals(plan.getStatus()));
            result.add(new RuntimeAutomationViews.ReportDeliveryView(receipt.id(), receipt.status(), receipt.channel(),
                    receipt.recipient(), receipt.attempts(), retry));
        }
        return result;
    }

    private record Receipt(String id, String channel, String recipient, String principal, String roles, String skill,
                           String runId, String digest, String staged, String artifact, String status, int attempts) {
        boolean retryable() {
            return "FAILED".equals(status) && staged != null;
        }

        Receipt transition(String next, String pending, String acknowledged) {
            return new Receipt(id, channel, recipient, principal, roles, skill, runId, digest, pending, acknowledged,
                    next, attempts + ("SUBMITTED".equals(next) ? 1 : 0));
        }
    }
}
