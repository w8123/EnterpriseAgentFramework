package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.Objects;

/** The source receipt belongs to the draft transaction. Editable graph/extra fields cannot remove the gate. */
@Service
@RequiredArgsConstructor
public class RuntimeWorkflowImprovementReview {
    public static final String NEW_FLOW = "FLOW_NEW";
    public static final String SOP = "FLOW_SOP";
    private final RuntimeWorkflowDraftSubmissionMapper drafts;
    private final RuntimeWorkflowReleaseEventMapper events;
    private final Evaluation evaluation;

    public interface Evaluation {
        Check latest(String project, String workflow, String revision, long baseline, String pinnedGraph, boolean rehearsal);
    }
    public record Check(Long experimentId, String state, String message, boolean passed) {}
    public record Review(String kind, String sourceRevision, String revision, Long baselineVersionId,
                         String evidenceId, boolean edited, Check evaluation, RuntimeWorkflowRehearsal rehearsal) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordNew(RuntimeWorkflowDefinitionView workflow, String agentId) {
        record(workflow.getId(), workflow.getProjectId(), workflow.getProjectCode(), workflow.getUpdatedAt(),
                NEW_FLOW, digest(workflow.getId(), agentId, workflow.getGraphSpecJson()), agentId, 0);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordSop(RuntimeWorkflowStudioService.WorkflowWorkingCopyState state,
                          String evidence, String agentId, long baseline) {
        if (state.activeVersion() == null || baseline <= 0 || !Objects.equals(state.activeVersion().id(), baseline)
                || !state.hasUnpublishedChanges()) {
            throw new IllegalArgumentException("来源版本已变化，请重新核对流程改进建议");
        }
        record(state.workflowId(), state.projectId(), state.projectCode(), state.updatedAt(),
                SOP, evidence, agentId, baseline);
    }

    private void record(String workflow, Long projectId, String project, LocalDateTime revision,
                        String kind, String evidence, String agentId, long baseline) {
        if (revision == null || evidence == null || !evidence.matches("[0-9a-f]{64}")
                || agentId == null || agentId.isBlank() || agentId.length() > 128) {
            throw new IllegalArgumentException("改进建议缺少草稿修订或证据");
        }
        var receipt = new RuntimeWorkflowDraftSubmissionEntity();
        receipt.setSourceType(kind);
        receipt.setWorkflowId(workflow);
        receipt.setProjectId(projectId);
        receipt.setProjectCode(project);
        receipt.setTaskId(evidence);
        receipt.setTargetKey(baseline + "/" + agentId);
        receipt.setWorkflowRevision(revision);
        receipt.setCreatedAt(LocalDateTime.now());
        receipt.setRequestHash(digest(kind, workflow, project, agentId, evidence, revision.toString()));
        if (drafts.insert(receipt) != 1) throw new IllegalStateException("流程改进凭据保存失败");
    }

    public Review pending(RuntimeWorkflowDefinitionView workflow) {
        return pending(workflow, null);
    }

    private Review pending(RuntimeWorkflowDefinitionView workflow, String pinnedGraph) {
        var source = drafts.selectOne(Wrappers.<RuntimeWorkflowDraftSubmissionEntity>lambdaQuery()
                .eq(RuntimeWorkflowDraftSubmissionEntity::getWorkflowId, workflow.getId())
                .in(RuntimeWorkflowDraftSubmissionEntity::getSourceType, NEW_FLOW, SOP)
                .orderByDesc(RuntimeWorkflowDraftSubmissionEntity::getWorkflowRevision)
                .orderByDesc(RuntimeWorkflowDraftSubmissionEntity::getId).last("LIMIT 1"));
        if (source == null) return null;
        if (!Objects.equals(source.getProjectId(), workflow.getProjectId())
                || !Objects.equals(source.getProjectCode(), workflow.getProjectCode())) {
            throw new IllegalStateException("改进记录与当前项目不匹配");
        }
        var last = events.selectOne(Wrappers.<RuntimeWorkflowReleaseEventEntity>lambdaQuery()
                .eq(RuntimeWorkflowReleaseEventEntity::getWorkflowId, workflow.getId())
                .eq(RuntimeWorkflowReleaseEventEntity::getAction, "PUBLISH")
                .orderByDesc(RuntimeWorkflowReleaseEventEntity::getId).last("LIMIT 1"));
        if (last != null && consumed(source.getWorkflowRevision(), last.getBaseRevision())) return null;
        long baseline = Long.parseLong(source.getTargetKey().split("/", 2)[0]);
        String revision = workflow.getUpdatedAt().toString();
        var rehearsal = RuntimeWorkflowRehearsal.describe(workflow.getGraphSpecJson());
        var result = evaluation.latest(workflow.getProjectCode(), workflow.getId(), revision, baseline, pinnedGraph, rehearsal != null);
        return new Review(source.getSourceType(), source.getWorkflowRevision().toString(), revision,
                baseline > 0 ? baseline : null, source.getTaskId(), !source.getWorkflowRevision().equals(workflow.getUpdatedAt()), result,
                rehearsal);
    }

    public void requireEvaluated(RuntimeWorkflowDefinitionEntity workflow, String pinnedGraph,
                                 java.util.function.Supplier<RuntimeWorkflowVersionEntity> resolveActive) {
        var review = pending(RuntimeWorkflowDefinitionView.fromEntity(workflow), pinnedGraph);
        if (review == null) return;
        var active = resolveActive.get();
        if (!Objects.equals(review.baselineVersionId(), active == null ? null : active.getId())) {
            throw new IllegalArgumentException("在用版本与改进基线不一致，请重新核对版本");
        }
        if (pinnedGraph == null || !review.evaluation().passed()) {
            throw new IllegalArgumentException("请先完成当前修订的流程改进评测。" + review.evaluation().message());
        }
    }

    static boolean consumed(LocalDateTime source, String releasedRevision) {
        if (source == null || releasedRevision == null) return false;
        try {
            return !LocalDateTime.parse(releasedRevision).isBefore(source);
        } catch (DateTimeParseException invalid) {
            return false;
        }
    }

    private static String digest(String... parts) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            for (String field : parts) {
                hash.update(field.getBytes(StandardCharsets.UTF_8));
                hash.update((byte) 0);
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
