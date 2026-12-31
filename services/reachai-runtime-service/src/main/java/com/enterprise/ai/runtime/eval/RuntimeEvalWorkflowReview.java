package com.enterprise.ai.runtime.eval;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowImprovementReview.Check;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowImprovementReview.Evaluation;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowEvalTargetQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Only server-captured draft revisions and scored results can qualify a draft for review. */
@Service
@RequiredArgsConstructor
class RuntimeEvalWorkflowReview implements Evaluation {
    private final RuntimeEvalExperimentMapper experiments;
    private final RuntimeEvalJsonSupport json;
    private final RuntimeWorkflowEvalTargetQuery workflows;
    private final RuntimeEvalExperimentVariantMapper variants;
    private final RuntimeEvalExperimentItemMapper items;

    @Override
    public Check latest(String project, String workflow, String revision, long baseline, String pinnedGraph, boolean rehearsal) {
        // Refuse to infer success from an old snapshot, a partial run or an unrelated experiment.
        var recent = experiments.selectList(Wrappers.<RuntimeEvalExperimentEntity>lambdaQuery()
                .select(RuntimeEvalExperimentEntity::getId, RuntimeEvalExperimentEntity::getStatus,
                        RuntimeEvalExperimentEntity::getGateStatus, RuntimeEvalExperimentEntity::getGateConfigJson,
                        RuntimeEvalExperimentEntity::getTaskCount, RuntimeEvalExperimentEntity::getCompletedTaskCount)
                .eq(RuntimeEvalExperimentEntity::getTenantId, "default")
                .eq(RuntimeEvalExperimentEntity::getProjectCode, project)
                .eq(RuntimeEvalExperimentEntity::getTargetType, "WORKFLOW")
                .eq(RuntimeEvalExperimentEntity::getTargetId, workflow)
                .orderByDesc(RuntimeEvalExperimentEntity::getId).last("LIMIT 100"));
        for (var run : recent) {
            var config = json.readMap(run.getGateConfigJson());
            if (!revision.equals(config.get("workflowDraftRevision"))) continue;
            if (!RuntimeEvalRehearsalPlan.matchesMode(config, rehearsal)) {
                return new Check(run.getId(), "REHEARSAL_REQUIRED", "当前版本需要重新验证审批分支和操作回执。", false);
            }
            if (pinnedGraph != null && !RuntimeEvalRehearsalPlan.digest(json, json.readMap(pinnedGraph),
                    workflows.reviewContracts(pinnedGraph))
                    .equals(config.get("reviewGraphDigest"))) {
                return new Check(run.getId(), "CONTRACT_CHANGED", "能力契约或流程内容与评测快照不同，请重新评测。", false);
            }
            var check = result(run, config, baseline);
            if (check.passed() && rehearsal && pinnedGraph != null && !covered(run, config)) {
                return new Check(run.getId(), "INCOMPLETE", "审批演练证据不完整，请重新演练。", false);
            }
            return check;
        }
        return new Check(null, "NOT_EVALUATED", "当前草稿缺少可核验的业务评测，修改后请重新评测。", false);
    }

    // Re-read only the sanitized scenario evidence on publication. Neither answers nor fixture inputs are needed.
    private boolean covered(RuntimeEvalExperimentEntity run, Map<String,Object> config) {
        var arms = variants.selectList(Wrappers.<RuntimeEvalExperimentVariantEntity>lambdaQuery()
                .select(RuntimeEvalExperimentVariantEntity::getId, RuntimeEvalExperimentVariantEntity::getVariantKey)
                .eq(RuntimeEvalExperimentVariantEntity::getExperimentId, run.getId()));
        var reports = items.selectList(Wrappers.<RuntimeEvalExperimentItemEntity>lambdaQuery()
                .select(RuntimeEvalExperimentItemEntity::getVariantId, RuntimeEvalExperimentItemEntity::getDatasetItemId,
                        RuntimeEvalExperimentItemEntity::getRepeatNo, RuntimeEvalExperimentItemEntity::getStatus,
                        RuntimeEvalExperimentItemEntity::getRuntimeSuccess, RuntimeEvalExperimentItemEntity::getAssertionPassed,
                        RuntimeEvalExperimentItemEntity::getExecutionMetadataJson)
                .eq(RuntimeEvalExperimentItemEntity::getExperimentId, run.getId()));
        return RuntimeEvalRehearsalPlan.covered(json, config, run.getTaskCount(), arms, reports);
    }

    static Check result(RuntimeEvalExperimentEntity run, Map<String,Object> config, long baseline) {
        Long id = run.getId();
        if (!(config.get("reviewBaseline") instanceof Number source) || source.longValue() != baseline) {
            return new Check(id, "BASELINE_CHANGED", "评测基线与建议的来源版本不一致。", false);
        }
        if (!"COMPLETED".equals(run.getStatus()) || run.getTaskCount() == null || run.getTaskCount() < 1
                || !Objects.equals(run.getCompletedTaskCount(), run.getTaskCount())) {
            return new Check(id, run.getStatus(), "最新评测尚未完整结束。", false);
        }
        if (!"PASSED".equals(run.getGateStatus())) {
            return new Check(id, "FAILED", "业务断言或版本对比未通过，请查看失败用例。", false);
        }
        return new Check(id, "PASSED", RuntimeEvalRehearsalPlan.VERSION.equals(config.get("rehearsalVersion"))
                ? "批准、拒绝、操作入参与故障演练通过。没有执行真实操作，上线后仍需核对审批与业务回执。"
                : "当前修订的业务断言全部通过，仍须人工核对发布范围。", true);
    }

    static void requireBusinessAssertions(List<Map<String,Object>> cases, List<Map<String,Object>> evaluators) {
        if (evaluators.stream().noneMatch(item -> Boolean.TRUE.equals(item.get("required"))
                && "DETERMINISTIC_ASSERTIONS".equals(item.get("type")))) {
            throw new IllegalArgumentException("流程改进评测必须使用必选的确定性断言评分器");
        }
        if (!cases.stream().allMatch(RuntimeEvalWorkflowReview::specificOutcome)
                || cases.stream().noneMatch(expected -> !Boolean.FALSE.equals(expected.get("success")))) {
            throw new IllegalArgumentException("至少需要一条成功用例。成功用例须核对准确答复 answerEquals 或 metadataEquals.structuredOutput，失败用例须明确 success=false 和错误码 code");
        }
    }

    static boolean specificOutcome(Map<String,Object> expected) {
        if (expected.containsKey("success") && !(expected.get("success") instanceof Boolean)) return false;
        if (Boolean.FALSE.equals(expected.get("success"))) {
            return expected.get("code") instanceof String code && !code.isBlank();
        }
        if (expected.get("answerEquals") instanceof String answer && !answer.isBlank()) return true;
        // Workflow responses expose business fields under structuredOutput. Other metadata
        // (including interactionPending and nodeId) only describes execution.
        return expected.get("metadataEquals") instanceof Map<?,?> fields
                && concreteOutput(fields.get("structuredOutput"));
    }

    private static boolean concreteOutput(Object value) {
        if (value instanceof Map<?,?> fields) {
            return fields.entrySet().stream().anyMatch(entry -> entry.getKey() instanceof String name
                    && !name.isBlank() && concreteOutput(entry.getValue()));
        }
        if (value instanceof List<?> items) return items.stream().anyMatch(RuntimeEvalWorkflowReview::concreteOutput);
        return value instanceof String text && !text.isBlank() || value instanceof Number || value instanceof Boolean;
    }
}
