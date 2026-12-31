package com.enterprise.ai.runtime.eval;

import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.execution.policy.WorkflowSimulation;
import com.enterprise.ai.runtime.execution.policy.WorkflowSimulation.Outcome;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** A single verified example is replayed with fresh state for each decision and fault. */
record RuntimeEvalRehearsal(RuntimeEvalJsonSupport json, RuntimeGraphSpecExecutor executor) {
    record Result(Map<String,Object> response, List<Map<String,Object>> scenarios) {
        Map<String,Object> report(boolean approvedBusinessChecks) {
            var rows = new ArrayList<>(scenarios);
            if (!approvedBusinessChecks && Boolean.TRUE.equals(rows.get(0).get("passed"))) {
                var failed = new LinkedHashMap<>(rows.get(0));
                failed.put("passed", false);
                failed.put("message", "批准后的业务答复或结果断言不匹配");
                rows.set(0, failed);
            }
            return Map.of("passed", rows.stream().allMatch(row -> Boolean.TRUE.equals(row.get("passed"))),
                    "scenarios", rows);
        }

        RuntimeEvalDeterministicJudge.Judgement qualify(RuntimeEvalDeterministicJudge.Judgement business,
                                                       Map<String,Object> report) {
            boolean passed = Boolean.TRUE.equals(report.get("passed"));
            // The case response and node IDs are sufficient evidence. Do not persist argument/check dumps.
            var scores = new ArrayList<RuntimeEvalDeterministicJudge.ScoreResult>();
            for (var score : business.scores()) {
                scores.add(new RuntimeEvalDeterministicJudge.ScoreResult(score.key(), score.type(), score.score(),
                        score.passed(), score.weight(), score.required(), score.passed() ? "本地断言通过" : "本地断言未通过", Map.of()));
            }
            scores.add(new RuntimeEvalDeterministicJudge.ScoreResult("approval_rehearsal", "APPROVAL_REHEARSAL",
                    passed ? 1.0 : 0.0, passed, 0.0, true,
                    passed ? "所有演练场景均通过" : "审批演练未通过，请核对失败场景", Map.of("scenarioCount", scenarios.size())));
            return new RuntimeEvalDeterministicJudge.Judgement(passed ? business.score() : 0.0, passed, List.copyOf(scores));
        }
    }

    Result execute(RuntimeEvalTargetSnapshotService.CapturedWorkflowTarget target,
                   RuntimeEvalDatasetItemEntity item, Map<String,Object> input,
                   WorkflowExecutionIdentity identity, RuntimeEvalExecutionContext context,
                   Map<String,Object> suite, Map<String,Object> gate,
                   Function<RuntimeGraphSpecExecutionResult,Map<String,Object>> response) {
        RuntimeEvalRehearsalPlan.requireLocalSuite(json, suite);
        var plan = RuntimeEvalRehearsalPlan.fromSnapshot(json, json.readMap(target.snapshot().getSnapshotJson()));
        if (plan == null || !gate.containsKey("workflowDraftRevision")
                || !RuntimeEvalRehearsalPlan.VERSION.equals(gate.get("rehearsalVersion"))) {
            throw new IllegalArgumentException("审批演练缺少已核对的目标快照");
        }
        var example = plan.example(json, item);
        var rows = new ArrayList<Map<String,Object>>();
        Outcome approved = run(plan, target, input, example, identity, context, null, null);
        rows.add(verify("APPROVED", null, approved, approved, plan, example));
        for (String id : plan.graph().approvalIds()) {
            Outcome rejected = run(plan, target, input, example, identity, context, id, null);
            rows.add(verify("REJECTED", id, rejected, approved, plan, example));
        }
        for (var tool : plan.graph().tools()) {
            String id = tool.nodeId();
            Outcome failed = run(plan, target, input, example, identity, context, null, id);
            rows.add(verify("TOOL_FAILURE", id, failed, approved, plan, example));
        }
        return new Result(response.apply(approved.result()), List.copyOf(rows));
    }

    private Outcome run(RuntimeEvalRehearsalPlan plan, RuntimeEvalTargetSnapshotService.CapturedWorkflowTarget target,
                        Map<String,Object> input, RuntimeEvalRehearsalPlan.Example example, WorkflowExecutionIdentity identity,
                        RuntimeEvalExecutionContext context, String rejected, String broken) {
        var decisions = new LinkedHashMap<String,String>();
        plan.graph().approvalIds().forEach(id -> decisions.put(id, id.equals(rejected) ? "rejected" : "approved"));
        var tools = new LinkedHashMap<String,WorkflowSimulation.Tool>();
        for (var spec : plan.graph().tools()) {
            String id = spec.nodeId();
            tools.put(id, new WorkflowSimulation.Tool(spec.qualifiedName(), plan.effects().get(id),
                    example.outputs().get(id), id.equals(broken) ? WorkflowSimulation.TOOL_FAILURE : null));
        }
        return executor.executeSimulation(target.graphSpecJson(), json.map(input), identity, context,
                new WorkflowSimulation(context.targetFingerprint(), decisions, tools));
    }

    private Map<String,Object> verify(String kind, String focus, Outcome actual, Outcome approved,
                                      RuntimeEvalRehearsalPlan plan, RuntimeEvalRehearsalPlan.Example example) {
        String error = mismatch(kind, focus, actual, approved, plan, example);
        var row = json.ordered("kind", kind, "passed", error == null, "approvals", actual.approvals(),
                "calls", actual.calls().stream().map(WorkflowSimulation.Call::nodeId).toList());
        if (focus != null) row.put("nodeId", focus);
        row.put("message", error != null ? error : switch (kind) {
            case "REJECTED" -> "拒绝回复匹配，拒绝后未再调用工具";
            case "TOOL_FAILURE" -> "故障已停止流程，未报告成功";
            default -> "批准顺序、调用次数和映射参数均匹配";
        });
        return row;
    }

    private String mismatch(String kind, String focus, Outcome out, Outcome approved, RuntimeEvalRehearsalPlan plan,
                            RuntimeEvalRehearsalPlan.Example example) {
        if (out.violation() != null && !out.violation().isBlank()) return out.violation();
        var result = out.result();
        if (result == null || result.isWaitingUser()) return "演练未完成";
        int end = focus == null ? approved.nodes().size() - 1 : approved.nodes().indexOf(focus);
        if (end < 0 || out.nodes().size() <= end
                || !approved.nodes().subList(0, end + 1).equals(out.nodes().subList(0, end + 1))) return "实际分支或执行顺序不符";
        var decisions = new LinkedHashMap<String,String>();
        var calls = new ArrayList<String>();
        for (String node : approved.nodes().subList(0, end + 1)) {
            if (plan.graph().approvalIds().contains(node)) decisions.put(node, node.equals(focus) ? "rejected" : "approved");
            if (plan.effects().containsKey(node)) calls.add(node);
        }
        if (!decisions.equals(out.approvals())) return "审批节点或审批决定不符";
        if (!calls.equals(out.calls().stream().map(WorkflowSimulation.Call::nodeId).toList())) return "调用顺序或次数不符";
        for (var call : out.calls()) {
            if (!json.canonicalJson(example.inputs().get(call.nodeId())).equals(json.canonicalJson(call.input()))) {
                return "节点 " + call.nodeId() + " 实际映射入参与预期不符";
            }
            if (!Objects.equals(call.errorCode(), call.nodeId().equals(focus) ? WorkflowSimulation.TOOL_FAILURE : null)) {
                return "工具故障与演练计划不符";
            }
        }
        if ("TOOL_FAILURE".equals(kind)) {
            return !result.success() && WorkflowSimulation.TOOL_FAILURE.equals(result.code())
                    && focus.equals(result.nodeId()) && out.nodes().size() == end + 1 ? null : "工具故障后未按预期停止";
        }
        if (!result.success() || !"ANSWER".equals(result.nodeType())) return "未到达预期的回复节点";
        if ("REJECTED".equals(kind)) {
            String expected = example.rejections().get(focus).toString().trim();
            return result.answer() != null && expected.equals(result.answer().trim()) ? null : "拒绝分支的答复不匹配";
        }
        return calls.size() == plan.effects().size() && new HashSet<>(calls).equals(plan.effects().keySet())
                && decisions.size() == plan.graph().approvalIds().size() ? null : "未完整覆盖所有审批和操作";
    }
}
