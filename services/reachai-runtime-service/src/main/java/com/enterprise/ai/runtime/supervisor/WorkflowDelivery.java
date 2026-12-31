package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.AgentExecutionPolicies.Mode;
import com.enterprise.ai.runtime.agent.AgentExecutionPolicies.Policy;
import com.enterprise.ai.runtime.agent.RuntimeResolvedWorkflowTarget;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter.SupervisorResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.runtime.supervisor.SupervisorPromptSupport.*;

/** Public receipt. Never substitute a model's claim of completion for the workflow outcome. */
record WorkflowDelivery(boolean success, String code, String answer, String outcome) {
    private static final Set<String> OUTCOMES = Set.of("REFUSED","PARTIAL","UNCONFIRMED","SUCCESS","FAILED","UNKNOWN");

    static void receive(SupervisorRunState state, RuntimeResolvedWorkflowTarget target,
                        RuntimeGraphSpecExecutionResult result, SopDecisions decisions) {
        Policy policy = state.policies.workflows().get(target.tool().getWorkflowId());
        if (policy == null && !state.externalEngine()) return;
        var issues = new LinkedHashSet<String>();
        var facts = new ArrayList<Map<String,Object>>();
        var meta = result.metadata();
        String outcome = String.valueOf(meta.get("businessOutcome"));
        if (!OUTCOMES.contains(outcome)) outcome = null;
        if (policy != null) {
            var audit = new LinkedHashMap<String,Object>();
            audit.put("mode", policy.mode().name());
            audit.put("routing", policy.routing().name());
            audit.put("workflowId", target.tool().getWorkflowId());
            audit.put("workflowVersionId", target.version().getId());
            audit.put("toolName", target.tool().getToolName());
            var suggestions = new LinkedHashSet<String>();
            if (policy.mode() != Mode.STRICT) {
                if (meta.get("workflowNodeTraces") instanceof List<?> nodes) {
                    for (Object node : nodes) if (node instanceof Map<?,?> row) inspect(row, issues, facts);
                }
                if ("PARTIAL".equals(outcome)) issues.add("工作流报告仅完成部分业务。");
                if (result.success() && issues.stream().anyMatch(item -> item.startsWith("循环中"))) outcome = "PARTIAL";
                if (decisions != null) {
                    decisions.review(result, issues);
                    facts.addAll(decisions.extraDecisions);
                }
                if (meta.get("sopDecisions") instanceof List<?> rows) for (Object item : rows) {
                    if (item instanceof Map<?,?> row) {
                        var fact = new LinkedHashMap<String,Object>();
                        for (String key : List.of("nodeId","targetNodeId","action","reason"))
                            if (row.get(key) instanceof String s && !s.isBlank()) fact.put(key, s);
                        fact.put("accepted", Boolean.TRUE.equals(row.get("accepted")));
                        if (Boolean.TRUE.equals(fact.get("accepted")) && "ADJUST".equals(fact.get("action"))
                                && row.get("listLimit") instanceof Integer limit && limit >= 1 && limit <= 200) {
                            fact.put("listLimit", limit);
                        }
                        facts.add(fact);
                        if (!Boolean.TRUE.equals(fact.get("accepted"))) issues.add("有执行调整未通过流程约束检查，已保留标准路径。");
                    }
                }
            }
            for (var fact : facts) {
                if (!Boolean.TRUE.equals(fact.get("accepted"))) continue;
                String suggestion = com.enterprise.ai.runtime.trace.SopEvidence.suggestion(String.valueOf(fact.get("action")));
                if (suggestion != null) suggestions.add(suggestion);
            }
            audit.put("issues", issues.stream().limit(12).toList());
            audit.put("decisions", facts.stream().limit(48).toList());
            audit.put("suggestions", List.copyOf(suggestions));
            if (decisions != null) decisions.recordExperience(audit);
            audit.put("extraCalls", decisions == null ? 0 : decisions.reads);
            if (decisions != null) audit.put("usage", decisions.usage());
            state.sopRuns.add(audit);
            if (!resolveTrustedIdentity(state.request).isPersonal()) state.adapter.traceService.sop(state, audit);
        }
        if (result.isWaitingUser()) return;
        String answer = result.answer() == null ? "" : result.answer();
        answer = reviewedAnswer(answer, issues);
        state.delivery = new WorkflowDelivery(result.success(), result.code(), answer, outcome);
        state.policyTerminal = !result.success() || !state.hasUnfinishedPlannedWorkflows();
    }

    /** The approved graph has already run. Only a read of its evidence is permitted on this path. */
    static String reviewAfterWait(SupervisorPlatform host, SupervisorRuntimeAdapter.SupervisorRequest request,
                                  com.enterprise.ai.runtime.agent.AgentExecutionPolicies policies,
                                  Map<String,Object> saved, Map<String,Object> workflow, String question,
                                  boolean success, String answer) {
        var configured = policies.workflows().get(String.valueOf(saved.get("workflowId")));
        if (configured == null || configured.mode() != Mode.SUPERVISED) return answer;
        var runs = new ArrayList<>(WorkflowTurnEvidence.runs(saved));
        var review = runs.isEmpty() ? new LinkedHashMap<String,Object>() : new LinkedHashMap<>(runs.remove(runs.size()-1));
        var issues = new LinkedHashSet<String>();
        var facts = new ArrayList<Map<String,Object>>();
        if (review.get("issues") instanceof List<?> list) list.forEach(issue -> issues.add(String.valueOf(issue)));
        if (review.get("decisions") instanceof List<?> list) list.forEach(fact -> facts.add(schemaFromObject(fact)));
        var meta = schemaFromObject(workflow.get("metadata"));
        if (meta.get("workflowNodeTraces") instanceof List<?> nodes) {
            for (Object node : nodes) if (node instanceof Map<?,?> row) inspect(row, issues, facts);
        }
        if ("PARTIAL".equals(meta.get("businessOutcome"))) issues.add("工作流报告仅完成部分业务。");
        var agent = request.agent();
        String traceId = textObj(saved.get("traceId"));
        var deadline = new SupervisorDeadline(request.config().getTotalTimeoutMs());
        boolean nativeModel = policies.engineProfile() == null;
        try (var session = nativeModel
                ? host.engines.openPlatform(agent.modelBillingScope(), agent.keySlug(), request.config().getModelInstanceId(), traceId)
                : host.engines.open(policies.engineProfile(), agent.projectCode(), agent.keySlug(), request.config().getModelInstanceId(), traceId)) {
            if (!nativeModel && !session.option().binding().equals(policies.binding()))
                throw new IllegalArgumentException("Agent engine binding changed");
            try {
                SopDecisions.review(session, request, deadline, question, success,
                        workflow.get("steps") instanceof List<?> steps ? steps.size() : 0, meta, issues);
            } finally {
                if (nativeModel) review.put("usage",session.usage());
                else saved.put("plannerUsage", WorkflowTurnEvidence.combined(saved.get("plannerUsage"), session));
            }
        } catch (RuntimeException failure) {
            request.cancellation().throwIfCancelled();
            issues.add("智能复核未完成，已保留流程结果和规则检查。");
        }
        review.put("issues", List.copyOf(issues));
        review.put("decisions", facts);
        var sanitized = com.enterprise.ai.runtime.trace.SopEvidence.sanitize(review);
        if (!sanitized.isEmpty() && !resolveTrustedIdentity(request).isPersonal()) {
            runs.add(sanitized);
            saved.put("sopRuns", runs);
            host.traceService.sop(host.traceService.resume(traceId), request, sanitized);
        }
        return reviewedAnswer(answer, issues);
    }

    private static String reviewedAnswer(String answer, Set<String> issues) {
        return issues.isEmpty() ? answer : answer + "\n\n流程复核\n" + String.join("\n", issues.stream().limit(6).toList());
    }

    private static void inspect(Map<?,?> row, Set<String> issues, List<Map<String,Object>> facts) {
        String id = row.get("nodeId") instanceof String s ? s : "workflow";
        if (row.get("traceSummary") instanceof Map<?,?> summary
                && summary.get("failedIndexes") instanceof List<?> failed && !failed.isEmpty()) {
            issues.add("循环中有 " + failed.size() + " 项未完成，汇总可能不完整。");
            fact(facts, id, "PARTIAL");
        }
        if (row.get("attempt") instanceof Number n && n.intValue() > 1) {
            issues.add("有节点经过重试，请留意上游服务的稳定性。");
            fact(facts, id, "RETRY");
        }
        String policy = String.valueOf(row.get("errorPolicy"));
        if ("CONTINUE".equals(policy) || "FALLBACK".equals(policy)) {
            issues.add("FALLBACK".equals(policy) ? "有节点改走备用路径，请核对结果来源。" : "有节点出错后继续执行，请核对数据完整性。");
            fact(facts, id, policy);
        } else if ("FAILED".equals(row.get("status"))) {
            issues.add("存在未成功的步骤，请在运行记录中核对影响。");
            fact(facts, id,"FAILED");
        }
    }

    private static void fact(List<Map<String,Object>> facts, String node, String action) {
        facts.add(Map.of("nodeId",node,"action",action,"reason","OBSERVED","accepted",true));
    }

    static SupervisorResult finish(SupervisorRunState state) {
        var receipt = state.delivery;
        if (receipt == null) return SupervisorTurnFinalizer.finish(state.adapter, state, false,
                "WORKFLOW_RESULT_UNAVAILABLE", "流程未能交付结果，请核对运行记录。", Map.of());
        return deliver(state, receipt.success(), receipt.code(), receipt.answer());
    }

    static SupervisorResult deliver(SupervisorRunState state, boolean ok, String code, String answer) {
        var request = state.request;
        var middleware = state.adapter.middlewarePipeline;
        var after = middleware.applyAfterModel(middleware.parse(request.config()), answer, state.userMessage(),
                resolveTrustedIdentity(request), request.agent().projectCode(), request.evalContext().isEvaluation());
        if (after.blocked()) {
            state.displayUiRequest = null;
            return SupervisorTurnFinalizer.finish(state.adapter, state, false,"SUPERVISOR_GUARDRAIL_BLOCKED",
                    after.blockReason(), Map.of("guardrailPhase","AFTER_MODEL"));
        }
        if (after.piiRedacted()) state.displayUiRequest = null;
        state.answerPhase.markCompleted();
        return SupervisorTurnFinalizer.finish(state.adapter, state, ok, code, after.finalAnswer(),
                Map.of("contentStreamed",false,"piiRedacted",after.piiRedacted()));
    }
}
