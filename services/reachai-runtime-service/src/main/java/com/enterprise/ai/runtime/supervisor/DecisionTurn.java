package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.AgentExecutionPolicies;
import com.enterprise.ai.runtime.agent.RuntimeResolvedWorkflowTarget;
import com.enterprise.ai.runtime.decision.DecisionEngines;
import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.execution.WorkflowSopPolicy;
import com.enterprise.ai.runtime.memory.RuntimeSessionBusyException;
import com.enterprise.ai.runtime.memory.RuntimeSessionOwnershipException;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter.SupervisorRequest;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter.SupervisorResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.enterprise.ai.runtime.supervisor.SupervisorProjectCapabilityToolbox.*;
import static com.enterprise.ai.runtime.supervisor.SupervisorPromptSupport.*;

/** Engine-neutral turn. Tool grants, plan admission, execution, suspension and final receipts stay in Runtime. */
final class DecisionTurn {
    private final SupervisorPlatform host;
    private final SupervisorRequest request;
    private final AgentExecutionPolicies policy;
    private final SupervisorExecutionCallCounts counts;
    private final Map<String,RuntimeResolvedWorkflowTarget> tools = new LinkedHashMap<>();
    private SupervisorRunState state;

    DecisionTurn(SupervisorPlatform host, SupervisorRequest request, AgentExecutionPolicies policy, SupervisorExecutionCallCounts counts) {
        this.host = host;
        this.request = request;
        this.policy = policy;
        this.counts = counts;
    }

    SupervisorResult run() {
        var agent = request.agent();
        var config = request.config();
        var deadline = new SupervisorDeadline(config.getTotalTimeoutMs());
        var identity = resolveTrustedIdentity(request);
        try {
            var option = host.engines.require(policy.engineProfile(), agent.projectCode(), agent.keySlug());
            if (!Objects.equals(option.binding(), policy.binding())) return unavailable();
            var trace = host.traceService.beginOrResume(agent, config, request.workflowTools(), request.input(), identity, option.engine());
            state = new SupervisorRunState(host, request, trace, host.resolveTargetsOnce(request), counts, deadline, option.engine());
            state.turnLeaseOwner = host.sessionMemoryService.acquireTurn(state.memoryKey(), agent, config.getId());
            request.cancellation().throwIfCancelled();
            var mw = host.middlewarePipeline;
            var before = mw.applyBeforeModel(mw.parse(config), host.promptReferences.agent(agent.projectId(),
                            agent.projectCode() == null ? agent.id() : null, config.getSystemPrompt()),
                    state.userMessage(), request.input(), identity, agent.projectCode(), request.evalContext().isEvaluation());
            if (before.blocked()) return fail("SUPERVISOR_GUARDRAIL_BLOCKED", before.blockReason());
            state.allowedTool = before::allowsTool;
            for (var target : state.targets()) {
                String name = target.tool().getToolName();
                if (before.allowsTool(name) && host.policyService.canPlanWorkflow(agent, config, target.tool(), request.input(), identity)
                        && tools.putIfAbsent(name, target) != null) return rejected();
            }
            state.executionPlan.restrictToRegistered(tools.keySet());
            if (state.requiredRoute() && tools.size() != 1) return rejected();
            try (var session = host.engines.open(policy.engineProfile(), agent.projectCode(), agent.keySlug(),
                    config.getModelInstanceId(), trace.traceId())) {
                if (!Objects.equals(session.option().binding(), policy.binding())) return rejected();
                state.decisionSession = session;
                if (SupervisorUiTools.resumed(state)) {
                    var query = request.ui().query();
                    if (request.approvalGrant() != null || !"WORKFLOW".equals(query.target().kind())
                            || !tools.containsKey(query.target().name())) return rejected();
                    WorkflowTurnEvidence.restore(state, Map.of("plannerUsage", request.ui().plannerUsage()));
                    state.workflowCallCount.set(query.calls());
                    boolean read = SupervisorUiTools.dispatch(state, state.allowedTool);
                    if (state.policyTerminal) return WorkflowDelivery.finish(state);
                    if (!read) return fail("AGENT_INPUT_QUERY_FAILED","无法核实原查询的授权和版本，请重新提问。");
                    return WorkflowDelivery.finish(state);
                }
                if (request.approvalGrant() != null) {
                    if (!tools.containsKey(request.approvalGrant().toolName())) return rejected();
                    var result = SupervisorTurnFinalizer.resumeApprovedAction(host, state);
                    if (result != null) return result;
                    if (!state.hasUnfinishedPlannedWorkflows()) return WorkflowDelivery.finish(state);
                }
                if (state.sopPlan != null) return executeSequence();
                return decide(before.enrichedSystemPrompt());
            }
        } catch (RuntimeSessionBusyException | RuntimeSessionOwnershipException busy) {
            if (state == null) return unavailable();
            return SupervisorTurnFinalizer.finishWithoutMemory(host, state, false,
                    busy instanceof RuntimeSessionBusyException ? "RUNTIME_SESSION_BUSY" : "RUNTIME_SESSION_OWNERSHIP_CONFLICT",
                    "当前会话暂不可用。", Map.of());
        } catch (RuntimeException failure) {
            if (state == null) return unavailable();
            if (request.cancellation().isCancelled() || failure instanceof RuntimeAgentExecutionCancellation.CancellationSignal)
                return fail("SUPERVISOR_CANCELLED", "本次运行已取消。");
            if (deadline.expired()) return fail("SUPERVISOR_TOTAL_TIMEOUT", "本轮执行已达到总超时。");
            return fail(failure instanceof DecisionEngines.Failure error ? error.code() : "AGENT_ENGINE_FAILED",
                    "智能体引擎未完成本轮任务，请核对运行记录。");
        } finally {
            if (state != null && state.turnLeaseOwner != null) host.sessionMemoryService.releaseTurn(state.memoryKey(), state.turnLeaseOwner);
        }
    }

    private SupervisorResult decide(String instructions) {
        var input = new LinkedHashMap<String,Object>();
        input.put("instructions", instructions == null ? "" : instructions);
        input.put("question", state.memoryUserMessage());
        input.put("contract", """
                Prefer applicable PREFER workflows and honor REQUIRED. For action "workflow" return arguments in this shape:
                {"steps":[{"name":"<exact workflows[].name>","values":{}}]}
                Each step selects one whole workflow. Never list its SOP nodes in steps. Runtime will ask about those separately.
                Always include values as an object. Use {} for no inputs. Only supply user parameters from the workflow inputSchema.
                Do not put node adjustments or SOP instructions in values. Leave answer empty for workflow calls.
                Use a single step unless multiple workflows are necessary. STRICT/SUPERVISED must be last.
                When next is present, supply only that one step from the existing plan. Do not repeat completed work.
                For search use {query}. For read use {name,values} with a listed read. For ask use answer to request missing information.
                Use answer only for conversational replies. Never report business data or a successful action yourself.
                """);
        var catalog = catalog();
        input.put("workflows", catalog);
        if (SopPlan.offered(state, tools.values())) input.put("cooperation", SopPlan.CONTRACT);
        return decide(input);
    }

    private List<Map<String,Object>> catalog() {
        var catalog = new ArrayList<Map<String,Object>>();
        boolean cooperation = SopPlan.offered(state, tools.values());
        for (var entry : tools.entrySet()) {
            var target = entry.getValue();
            var item = new LinkedHashMap<String,Object>();
            item.put("name", entry.getKey());
            item.put("description", firstText(target.tool().getDescriptionOverride(), target.workflow().getDescription(), target.workflow().getName()));
            item.put("inputSchema", effectiveInputSchema(host.objectMapper, target.tool(), target));
            var rule = policy.workflows().get(target.tool().getWorkflowId());
            if (rule != null) {
                item.put("mode",rule.mode());
                item.put("routing",rule.routing());
                if (rule.mode() == AgentExecutionPolicies.Mode.SMART) {
                    item.put("sop", WorkflowSopPolicy.describe(target.version().getGraphSpecSnapshotJson()));
                    if (cooperation) {
                        var exports = SopOutputs.catalog(target);
                        if (!exports.isEmpty() && SopOutputs.simpleRead(state, target)) item.put("exports", exports);
                    }
                }
            }
            catalog.add(item);
        }
        return catalog;
    }

    private SupervisorResult decide(Map<String,Object> input) {
        boolean forms = SupervisorUiTools.enabled(state, state.allowedTool)
                && state.allowedTool.test(com.enterprise.ai.runtime.interaction.a2ui.AgentSurface.ASK)
                && !host.middlewarePipeline.parse(request.config()).configured();
        if (forms) {
            input.put("formContract", "Use form only for missing scalar fields of one authorized read-only workflow. "
                    + "Arguments: {nextTool, title, fields:[{key,label,type}], arguments:{}}. "
                    + "Never ask for credentials, approvals, confirmations or write parameters.");
            state.uiIntent = InteractiveIntent.from(state.userMessage(), false);
        }
        boolean reads = !state.requiredRoute() && state.capabilities != null && state.allowedTool.test(SEARCH_TOOL)
                && state.allowedTool.test(CALL_TOOL);
        if (reads) state.capabilities.prepare(name -> SEARCH_TOOL.equals(name) || CALL_TOOL.equals(name));
        for (int i = 0; i < request.config().getMaxPlanSteps(); i++) {
            var actions = new ArrayList<String>();
            if (!tools.isEmpty()) actions.add("workflow");
            if (state.hasUnfinishedPlannedWorkflows()) {
                var snapshot = state.executionPlan.snapshot();
                input.put("next", snapshot.plannedToolNames().get(snapshot.cursor()));
            } else {
                actions.add("ask");
                if (forms && !tools.isEmpty()) actions.add("form");
                if (!state.requiredRoute()) actions.add("answer");
                if (reads) {
                    if (!state.capabilities.full() && state.capabilities.searchCount() < 3) actions.add("search");
                    var allowed = state.capabilities.readCatalog().stream().filter(t -> state.allowedTool.test((String)t.get("name"))).toList();
                    input.put("reads", allowed);
                    if (!allowed.isEmpty()) actions.add("read");
                }
            }
            var next = state.decisionSession.decide(input, actions, state.deadline.remaining(), request.cancellation());
            request.cancellation().throwIfCancelled();
            if (!actions.contains(next.action())) return rejected();
            var args = next.arguments();
            switch (next.action()) {
                case "form" -> {
                    if (!(args.get("nextTool") instanceof String name) || !tools.containsKey(name)) return rejected();
                    request.ui().savePlanner(policy.binding(), WorkflowTurnEvidence.usage(state));
                    var result = SupervisorUiTools.invoke(state, true, host.objectMapper.valueToTree(args), tools.keySet());
                    if (!isSuccessfulToolResult(result) || !state.confirmationPending()) return rejected();
                    return fail("AGENT_INPUT_REQUIRED", state.pendingReason);
                }
                case "answer", "ask" -> {
                    if (next.answer().isBlank() || !args.isEmpty()) return rejected();
                    if (state.requiredRoute() && "ask".equals(next.action()))
                        return fail("AGENT_CLARIFICATION", "指定流程还需要补充信息。请提供该流程所需的查询或办理条件。");
                    return WorkflowDelivery.deliver(state, true, "ask".equals(next.action()) ? "AGENT_CLARIFICATION" : "SUPERVISOR_COMPLETED", next.answer());
                }
                case "search" -> {
                    if (!(args.get("query") instanceof String query) || query.isBlank() || query.length() > 200) return rejected();
                    if (!isSuccessfulToolResult(state.capabilities.invoke(SEARCH_TOOL, Map.of("query",query)))) return rejected();
                }
                case "read" -> {
                    if (!(args.get("name") instanceof String name) || !state.allowedTool.test(name) || tools.containsKey(name)
                            || state.capabilities.readCatalog().stream().noneMatch(t -> name.equals(t.get("name")))
                            || !(args.get("values") instanceof Map<?,?>)) return rejected();
                    var reply = state.capabilities.pinnedRead(name, state.capabilities.readRevision(name),
                            sanitizeModelArgs(schemaFromObject(args.get("values"))), false);
                    if (!isSuccessfulToolResult(reply)) return fail("AGENT_READ_FAILED","本次查询没有成功，请核对查询条件。");
                    Object output = parseToolPayload(host.objectMapper, reply).get("output");
                    if (output == null) return fail("AGENT_READ_UNAVAILABLE","没有可交付的查询结果。");
                    return WorkflowDelivery.deliver(state, true, "SUPERVISOR_COMPLETED",
                            output instanceof String text ? text : json(host.objectMapper, output));
                }
                case "workflow" -> {
                    var result = workflows(args);
                    if (result != null) return result;
                }
                default -> { return rejected(); }
            }
        }
        return rejected();
    }

    private SupervisorResult workflows(Map<String,Object> args) {
        if (!(args.get("steps") instanceof List<?> steps) || steps.isEmpty() || steps.size() > request.config().getMaxPlanSteps()) return rejected();
        var names = new ArrayList<String>();
        var inputs = new ArrayList<Map<String,Object>>();
        for (Object raw : steps) {
            if (!(raw instanceof Map<?,?> step) || !(step.get("name") instanceof String name)
                    || !tools.containsKey(name) || !(step.get("values") instanceof Map<?,?>)) return rejected();
            names.add(name);
            inputs.add(sanitizeModelArgs(schemaFromObject(step.get("values"))));
        }
        boolean coordinated = !state.hasUnfinishedPlannedWorkflows() && steps.size() > 1
                && !resolveTrustedIdentity(request).isPersonal()
                && names.stream().allMatch(name -> SopPlan.smart(state, tools.get(name)));
        if (coordinated) {
            if (!isSuccessfulToolResult(state.recordSop(steps, false))) return rejected();
            return executeSequence();
        }
        if (steps.stream().anyMatch(raw -> raw instanceof Map<?,?> step
                && (step.containsKey("bindings") || step.containsKey("reviewAfter")))) return rejected();
        if (state.hasUnfinishedPlannedWorkflows()) {
            var snapshot = state.executionPlan.snapshot();
            if (names.size() != 1 || !names.get(0).equals(snapshot.plannedToolNames().get(snapshot.cursor()))) return rejected();
        } else if (!isSuccessfulToolResult(state.recordPlan(Map.of("summary", "执行已授权流程",
                "steps", names, "workflowToolNames", names)))) return rejected();
        for (int i = 0; i < names.size(); i++) {
            var target = tools.get(names.get(i));
            var result = SupervisorWorkflowToolRunner.dispatch(state, target.tool(), target, inputs.get(i))
                    .block(state.deadline.remaining());
            if (state.confirmationPending()) return fail("SUPERVISOR_CONFIRMATION_REQUIRED", state.pendingReason);
            if (state.policyTerminal) return WorkflowDelivery.finish(state);
            if (result == null || !result.ok()) return rejected();
        }
        return state.hasUnfinishedPlannedWorkflows() ? null : WorkflowDelivery.finish(state);
    }

    private SupervisorResult executeSequence() {
        while (state.hasUnfinishedPlannedWorkflows()) {
            request.cancellation().throwIfCancelled();
            var snapshot = state.executionPlan.snapshot();
            String name = snapshot.plannedToolNames().get(snapshot.cursor());
            var target = tools.get(name);
            if (target == null) return rejected();
            var result = SupervisorWorkflowToolRunner.dispatch(state, target.tool(), target, Map.of())
                    .block(state.deadline.remaining());
            if (state.confirmationPending()) return fail("SUPERVISOR_CONFIRMATION_REQUIRED", state.pendingReason);
            if (state.policyTerminal) return WorkflowDelivery.finish(state);
            if (result == null || !result.ok()) return rejected();
            if (!state.sopPlan.canReview(state)) continue;
            var progress = state.sopPlan.progress(state.executionPlan.snapshot().cursor());
            var context = Map.<String,Object>of("question", state.memoryUserMessage(), "progress", progress,
                    "workflows", catalog(), "contract", SopPlan.CONTRACT + """
                    Use continue with {} to retain the current plan. Use replan with {steps:[...]} to replace
                    only the remaining read-only steps when evidence warrants it. Preserve earlier step numbers.
                    """);
            var next = state.decisionSession.decide(context, List.of("continue", "replan"),
                    state.deadline.remaining(), request.cancellation());
            if ("continue".equals(next.action()) && next.arguments().isEmpty()) continue;
            if (!"replan".equals(next.action()) || !(next.arguments().get("steps") instanceof List<?> remaining)
                    || !isSuccessfulToolResult(state.recordSop(remaining, true))) return rejected();
        }
        return WorkflowDelivery.finish(state);
    }

    private SupervisorResult rejected() {
        return fail("AGENT_DECISION_REJECTED","无法核实执行计划或工具权限，已停止本轮操作。");
    }

    private SupervisorResult fail(String code, String message) {
        return SupervisorTurnFinalizer.finish(host, state, false, code, message, Map.of());
    }

    private SupervisorResult unavailable() {
        return new SupervisorResult(false,"AGENT_ENGINE_UNAVAILABLE","当前引擎授权或配置已变化，请重新核对发布配置。",
                null,List.of(),Map.of(),null);
    }
}
