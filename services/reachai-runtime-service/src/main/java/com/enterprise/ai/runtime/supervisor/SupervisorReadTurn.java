package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.common.analytics.MetricConditions;
import com.enterprise.ai.common.analytics.MetricEvidence;
import com.enterprise.ai.runtime.planner.ReadPlanner;

import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.execution.interaction.ReadArguments;
import com.enterprise.ai.runtime.interaction.a2ui.AgentUiTurn;
import com.enterprise.ai.runtime.interaction.a2ui.AgentSurface;
import com.enterprise.ai.runtime.interaction.a2ui.InteractiveRead;
import com.enterprise.ai.runtime.memory.RuntimeSessionBusyException;
import com.enterprise.ai.runtime.memory.RuntimeSessionOwnershipException;
import com.enterprise.ai.runtime.prompt.RuntimePromptReferences;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter.SupervisorRequest;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter.SupervisorResult;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import static com.enterprise.ai.runtime.supervisor.SupervisorProjectCapabilityToolbox.CALL_TOOL;
import static com.enterprise.ai.runtime.supervisor.SupervisorProjectCapabilityToolbox.SEARCH_TOOL;
import static com.enterprise.ai.runtime.supervisor.SupervisorPromptSupport.*;

/**
 * Per-turn host for external read planners. The host owns authorization, tool execution,
 * trace, session lease and continuations. A decision gets no executor or business records.
 */
final class SupervisorReadTurn {
    interface Host { SupervisorReadTurn readTurn(); }

    private static final String SINGLE_ROW_GUIDANCE =
            "Only one row is available. Prefer present with its exact itemsPath and relative column paths. "
            + "Show any existing aggregate directly without sumPath. A choice requires at least two rows. "
            + "If ask is allowed and a further input is needed, use fields alone without valueKey or paths.";

    // Reuse the same platform collaborators as the built-in supervisor, without starting its model loop.
    private final SupervisorPlatform platform;
    private final RuntimePromptReferences references;
    private final Set<String> visible = new LinkedHashSet<>();
    private SupervisorRunState state;
    private Predicate<String> allowed;
    private boolean capabilitiesEnabled;
    private ReadPlannerRun planner;
    private ReadMetricProjection metrics;
    private AgentUiTurn.Target metricPin;
    private Map<String,Object> metricArguments;
    private Map<String, ReadMetricProjection.Column> metricColumns = Map.of();

    SupervisorReadTurn(SupervisorPlatform platform, RuntimePromptReferences references) {
        this.platform = platform;
        this.references = references;
    }

    SupervisorResult run(SupervisorRequest request, String engine, ReadPlannerRun planner) {
        this.planner = planner;
        var agent = request.agent();
        var config = request.config();
        var identity = resolveTrustedIdentity(request);
        var deadline = new SupervisorDeadline(config.getTotalTimeoutMs());
        var trace = platform.traceService.beginOrResume(agent, config, request.workflowTools(), request.input(), identity, engine);
        try {
            state = new SupervisorRunState(platform, request, trace, platform.resolveTargetsOnce(request), null, deadline, engine);
        } catch (RuntimeException unavailable) {
            var metadata = Map.<String, Object>of("runtimeType", engine);
            String reason = "无法加载已授权的只读工具。";
            platform.traceService.finish(trace, false, "INTERACTIVE_READ_UNAVAILABLE", reason, metadata, identity);
            return new SupervisorResult(false, "INTERACTIVE_READ_UNAVAILABLE", reason, trace.traceId(), List.of(), metadata, null);
        }
        try {
            planner.restore(request.ui());
            state.turnLeaseOwner = platform.sessionMemoryService.acquireTurn(state.memoryKey(), agent, config.getId());
            request.cancellation().throwIfCancelled();
            if (request.ui() == null || request.approvalGrant() != null || request.evalContext().isEvaluation()
                    || request.input().containsKey("workspace") || request.input().containsKey("officeFileIds")
                    || state.hasUnexecutedEmbedMutation() || state.hasUnexecutedPageRequest()) return unavailable();
            var middleware = platform.middlewarePipeline;
            var spec = middleware.parse(config);
            // A card must never bypass text interception, blocking or masking.
            if (spec.configured() && (!spec.redactPiiTypes().isEmpty() || !spec.redactRegexes().isEmpty()
                    || !spec.blockedKeywords().isEmpty() || !spec.blockedRegexes().isEmpty()
                    || spec.afterModelCapability() != null && !spec.afterModelCapability().isBlank())) return unavailable();
            var before = middleware.applyBeforeModel(spec, references.agent(agent.projectId(),
                        agent.projectCode() == null ? agent.id() : null, config.getSystemPrompt()),
                    state.userMessage(), request.input(), identity, agent.projectCode(), false);
            if (before.blocked()) return finish(false, "SUPERVISOR_GUARDRAIL_BLOCKED", before.blockReason());
            allowed = before::allowsTool;
            if (!allowed.test(AgentSurface.PRESENT)) return unavailable();
            if (state.capabilities != null && allowed.test(SEARCH_TOOL) && allowed.test(CALL_TOOL)) {
                state.capabilities.prepare(name -> SEARCH_TOOL.equals(name) || CALL_TOOL.equals(name));
                capabilitiesEnabled = true;
                visible.add(CALL_TOOL);
            }
            boolean resumed = SupervisorUiTools.resumed(state);
            planner.begin(new ReadPlanner.Context(trace.traceId(), agent.modelBillingScope(), config.getModelInstanceId()));
            if (!resumed && capabilitiesEnabled && !state.capabilities.full() && catalog().isEmpty()
                    && state.userMessage() != null && !state.userMessage().isBlank() && state.userMessage().length() <= 200) {
                // Discover only. A miss can still be refined by the planner within the normal search quota.
                state.capabilities.invoke(SEARCH_TOOL, Map.of("query", state.userMessage()));
            }
            if (resumed) {
                var target = request.ui().query().target();
                if ("WORKFLOW".equals(target.kind()) && !contains(catalog(), target.name())) return readFailed();
                if ("CAPABILITY".equals(target.kind()) && !capabilitiesEnabled) return readFailed();
                state.workflowCallCount.set(request.ui().query().calls());
                if (!SupervisorUiTools.dispatch(state, allowed)) return readFailed();
            }
            return plan(before.enrichedSystemPrompt(), resumed);
        } catch (ReadPlannerRun.Stopped stop) {
            return finish(false, stop.getMessage(), stop.stop.reason);
        } catch (RuntimeSessionBusyException | RuntimeSessionOwnershipException e) {
            return SupervisorTurnFinalizer.finishWithoutMemory(platform, state, false,
                    e instanceof RuntimeSessionBusyException ? "RUNTIME_SESSION_BUSY" : "RUNTIME_SESSION_OWNERSHIP_CONFLICT",
                    "当前会话暂不可用。", Map.of());
        } catch (RuntimeException failure) {
            if (request.cancellation().isCancelled() || failure instanceof RuntimeAgentExecutionCancellation.CancellationSignal)
                return finish(false, "SUPERVISOR_CANCELLED", "本次运行已取消。");
            if (deadline.expired()) return finish(false, "SUPERVISOR_TOTAL_TIMEOUT", "本轮执行已达到总超时。");
            return finish(false, "INTERACTIVE_PLANNER_FAILED", "只读引擎未能完成本次查询，请稍后重试。");
        } finally {
            platform.sessionMemoryService.releaseTurn(state.memoryKey(), state.turnLeaseOwner);
        }
    }

    private SupervisorResult plan(String instructions, boolean resumed) {
        state.uiIntent = InteractiveIntent.from(state.userMessage(), resumed);
        boolean read = resumed;
        String previous = resumed ? state.request.ui().query().target().name() : null;
        String feedback = null;
        int limit = Math.min(8, state.request.config().getMaxPlanSteps());
        while (planner.phaseRequests() < limit) {
            state.request.cancellation().throwIfCancelled();
            if (state.confirmationPending()) return finish(false, "AGENT_INPUT_REQUIRED", state.pendingReason);
            if (state.publicReadRefusal != null) return SupervisorTurnFinalizer.finishReadRefusal(platform, state);
            if (state.displayUiRequest != null) return finish(true, "SUPERVISOR_COMPLETED", "已返回查询结果。");
            var catalog = resumed ? List.<Map<String, Object>>of() : catalog();
            var actions = new ArrayList<String>();
            if (!resumed && capabilitiesEnabled && !state.capabilities.full()
                    && state.capabilities.searchCount() < 3) actions.add("search");
            if (!read && !catalog.isEmpty()) actions.add("read");
            if (!resumed && !catalog.isEmpty() && allowed.test(AgentSurface.ASK)
                    && (read || !state.uiIntent.choice() || state.request.ui().typedInput())) actions.add("ask");
            var paths = state.request.ui().projections();
            if (read && !paths.isEmpty() && !state.uiIntent.choice()) actions.add("present");
            if (read && feedback == null && metrics != null && canAnalyze()) actions.add("analyze");
            var pairs = actions.contains("analyze") ? pairs(catalog) : List.<ReadMetricProjection.Pair>of();
            if (!pairs.isEmpty()) actions.add("readBaseline");
            if (read && paths.isEmpty() && !actions.contains("analyze")) return finish(false, "AGENT_INPUT_RESULT_UNAVAILABLE",
                    "本次查询未返回可展示的结构化记录。");
            if (actions.isEmpty()) return unavailable();
            if (!read && (!state.uiIntent.choice() || catalog.isEmpty())) actions.add("answer");
            var input = new LinkedHashMap<String, Object>();
            input.put("agentInstructions", instructions);
            input.put("question", state.userMessage());
            input.put("resumed", resumed);
            if (state.request.ui().typedInput()) input.put("typedInput", true);
            if (state.uiIntent.required()) input.put("requiredUI", state.uiIntent.instructions(state.request.ui().typedInput()));
            input.put("tools", catalog.stream().map(this::toolDescription).toList());
            input.put("lastRead", previous);
            input.put("_uiPaths", paths);
            if (actions.contains("analyze")) input.put("_metricFields", metrics.fields());
            if (!pairs.isEmpty()) input.put("_metricBaselines", pairs);
            // Use verified projection cardinality only. A single row can still lead to a valid
            // fields-only form. Never let this hint replace a requested user selection.
            boolean singleRow = actions.contains("present") && paths.size() == 1 && Integer.valueOf(1).equals(paths.get(0).get("rows"));
            if (singleRow && feedback == null && !actions.contains("analyze")) input.put("rowGuidance", SINGLE_ROW_GUIDANCE);
            if (actions.contains("present") && !state.request.ui().components().isEmpty())
                input.put("componentKeys", state.request.ui().components());
            if (feedback != null) {
                actions.remove("search");
                actions.remove("read");
                input.put("correction", feedback);
            }
            input.put("allowedActions", List.copyOf(actions));
            var decision = planner.next(input, state.deadline, state.request.cancellation(), limit);
            state.request.cancellation().throwIfCancelled();
            state.deadline.remaining();
            if (!actions.contains(decision.action())) {
                if (feedback == null && read && state.uiIntent.choice() && "present".equals(decision.action())
                        && actions.contains("ask")) {
                    planner.correction();
                    feedback = state.uiIntent.instructions(state.request.ui().typedInput());
                    continue;
                }
                return rejected();
            }
            if ("search".equals(decision.action()) || "read".equals(decision.action())) planner.checkRemaining();
            JsonNode args = decision.args();
            switch (decision.action()) {
                case "search" -> {
                    if (!isSuccessfulToolResult(state.capabilities.invoke(SEARCH_TOOL,
                            Map.of("query", args.path("query").asText())))) return readFailed();
                }
                case "read" -> {
                    String name = args.path("name").asText();
                    if (!contains(catalog, name)) return rejected();
                    if (!read(name, args.get("arguments"))) return readFailed();
                    read = true;
                    previous = name;
                }
                case "analyze" -> { return analyze(args, metrics); }
                case "readBaseline" -> { return readBaseline(args, pairs); }
                case "ask", "present" -> {
                    boolean ask = decision.action().equals("ask");
                    if (ask && !contains(catalog, args.path("nextTool").asText())) return rejected();
                    if (ask) planner.checkpoint(state.request.ui());
                    var result = SupervisorUiTools.invoke(state, ask, args, visible);
                    if (!isSuccessfulToolResult(result)) {
                        if (feedback != null) return finish(false, "INTERACTIVE_PRESENTATION_INCOMPLETE",
                                "未能按要求生成可验证的交互内容，请调整查询条件。");
                        planner.correction();
                        feedback = (state.uiDiagnostic == null ? "" : state.uiDiagnostic
                                + (state.uiColumn < 0 ? "" : " at columns[" + state.uiColumn + "]") + ". ")
                                + (singleRow ? SINGLE_ROW_GUIDANCE : "Check paths, inputs and compatible units.")
                                + " Retry the UI action only. "
                                + state.uiIntent.instructions(state.request.ui().typedInput());
                        continue;
                    }
                    if (ask) return finish(false, "AGENT_INPUT_REQUIRED", state.pendingReason);
                    return finish(true, "SUPERVISOR_COMPLETED",
                            AgentSurface.displayText(platform.objectMapper, state.displayUiRequest));
                }
                case "answer" -> { return finish(true, "SUPERVISOR_COMPLETED", decision.answer()); }
                default -> { return rejected(); }
            }
        }
        return finish(false, "SUPERVISOR_PLAN_INCOMPLETE", "已达到本轮查询步骤上限。");
    }

    private Map<String, Object> toolDescription(Map<String, Object> tool) {
        return Map.of("name", tool.get("name"), "description", tool.get("description"),
                "inputSchema", schema(platform.objectMapper.valueToTree(tool.get("inputSchema")), 0));
    }

    // Keep shape and field semantics. Sample records, defaults, source bindings and vendor extensions stay local.
    private Map<String, Object> schema(JsonNode node, int depth) {
        if (depth > 8 || !node.isObject()) return Map.of();
        var result = new LinkedHashMap<String, Object>();
        for (String field : List.of("type", "description", "title", "format"))
            if (node.path(field).isTextual()) result.put(field, node.get(field).textValue());
        if (node.path("required").isArray()) {
            var required = new ArrayList<String>();
            for (var key : node.path("required")) if (key.isTextual()) required.add(key.textValue());
            result.put("required", required);
        }
        if (node.path("properties").isObject()) {
            var props = new LinkedHashMap<String, Object>();
            node.path("properties").fields().forEachRemaining(e -> props.put(e.getKey(), schema(e.getValue(), depth + 1)));
            result.put("properties", props);
        }
        if (node.path("items").isObject()) result.put("items", schema(node.get("items"), depth + 1));
        return result;
    }

    private static boolean contains(List<Map<String, Object>> tools, String name) {
        return tools.stream().filter(t -> name.equals(t.get("name"))).count() == 1;
    }

    private List<Map<String, Object>> catalog() {
        var tools = new ArrayList<Map<String, Object>>();
        // Workflow names take precedence during dispatch. A hidden or conflicting binding must
        // never become callable through a same-named capability or reserved toolbox operation.
        Set<String> reserved = Set.of(CALL_TOOL, SEARCH_TOOL, MetricEvidence.TOOL, AgentSurface.PRESENT, AgentSurface.ASK);
        var workflows = new LinkedHashSet<String>();
        for (var target : state.targets()) {
            var tool = target.tool();
            String name = tool.getToolName();
            if (name == null || reserved.contains(name)) continue;
            if (!workflows.add(name)) throw new IllegalArgumentException("Duplicate Workflow binding");
            if (!platform.policyService.canDiscoverWorkflow(state.request.agent(), state.request.config(), tool,
                    state.request.input(), resolveTrustedIdentity(state.request))
                    || InteractiveRead.pin(SupervisorUiTools.candidate(state, name, allowed, null)) == null) continue;
            visible.add(name);
            tools.add(Map.of("name", name, "description", firstText(tool.getDescriptionOverride(),
                            target.workflow().getDescription(), name),
                    "inputSchema", effectiveInputSchema(platform.objectMapper, tool, target)));
        }
        if (capabilitiesEnabled) {
            for (var capability : state.capabilities.readCatalog()) {
                if (!workflows.contains(capability.get("name")) && !reserved.contains(capability.get("name"))) {
                    tools.add(capability);
                }
            }
        }
        return tools;
    }

    private boolean read(String name, JsonNode args) {
        var target = InteractiveRead.pin(SupervisorUiTools.candidate(state, name, allowed, null));
        if (target == null) return false;
        Map<String, Object> params = platform.objectMapper.convertValue(args, new TypeReference<>() {});
        var result = SupervisorUiTools.executeRead(state, target, params, false);
        if (!isSuccessfulToolResult(result)) return false;
        if ("CAPABILITY".equals(target.kind()) && canAnalyze()) {
            var payload = parseToolPayload(platform.objectMapper, result);
            metrics = ReadMetricProjection.from(payload);
            if (metrics != null) {
                metricPin = target;
                metricArguments = params;
                metricColumns = ReadMetricProjection.columns(payload.get("_semanticContext"));
            }
        }
        return true;
    }

    private boolean canAnalyze() {
        return capabilitiesEnabled && allowed.test(MetricEvidence.TOOL) && !state.requiredRoute()
                && !SupervisorUiTools.resumed(state) && !state.confirmationPending() && state.publicReadRefusal == null
                && !state.uiIntent.extraInput() && !state.uiIntent.requiresCard(state.userMessage(), false);
    }

    private List<ReadMetricProjection.Pair> pairs(List<Map<String,Object>> catalog) {
        if (metricPin == null || !allowed.test(metricPin.name()) || state.capabilities.callCount() != 1
                || !metricPin.revision().equals(state.capabilities.readRevision(metricPin.name()))) return List.of();
        var pairs = new ArrayList<ReadMetricProjection.Pair>();
        for (String op : ReadMetricProjection.comparisons(state.userMessage())) {
            boolean goal = "PROGRESS".equals(op) || "PROJECT".equals(op);
            for (var field : metrics.fields()) {
                if (!metricColumns.containsKey(field)) continue;
                String term = state.capabilities.counterpartTerm(metrics.reference(),field,goal);
                if (term == null) continue;
                for (var row : catalog) {
                    String name = (String) row.get("name");
                    if (!allowed.test(name)) continue;
                    for (var entry : state.capabilities.metricFields(name).entrySet()) {
                        var column = entry.getValue();
                        if (!term.equals(column.term())) continue;
                        if (metricPin.name().equals(name) && field.equals(entry.getKey()) && column.timeArg() == null) continue;
                        pairs.add(new ReadMetricProjection.Pair(op,field,name,entry.getKey()));
                        if (pairs.size() >= 128) return List.copyOf(pairs);
                    }
                }
            }
        }
        return List.copyOf(pairs);
    }

    // The additional pin exists only inside a terminal analysis. There is no general "read again"
    // action, no presentation of its rows and no model turn after this call, including on failure.
    private SupervisorResult readBaseline(JsonNode args, List<ReadMetricProjection.Pair> pairs) {
        if (!canAnalyze() || metrics == null || state.capabilities.callCount() != 1) return rejected();
        var selected = pairs.stream().filter(p -> p.matches(args)).findFirst().orElse(null);
        if (selected == null || !allowed.test(selected.name())) return rejected();
        var target = InteractiveRead.pin(SupervisorUiTools.candidate(state, selected.name(), allowed, null));
        if (target == null || !"CAPABILITY".equals(target.kind())) return rejected();
        Map<String,Object> params;
        try {
            params = ReadArguments.checked(platform.objectMapper.convertValue(args.at("/baseline/arguments"),
                    new TypeReference<Map<String,Object>>() {}), state.capabilities.inputContract(target.name()));
            if (args.has("options") && !MetricConditions.matchesQuestion(platform.objectMapper.convertValue(
                    args.get("options"), new TypeReference<Map<String,Object>>() {}), state.userMessage())) return rejected();
        } catch (IllegalArgumentException invalid) {
            return rejected();
        }
        if (!ReadMetricProjection.sameScope(metricArguments,metricColumns.get(selected.currentPath()),params,
                state.capabilities.metricFields(target.name()).get(selected.path()))) return rejected();
        if (target.equals(metricPin) && params.equals(metricArguments)) {
            if (selected.path().equals(selected.currentPath())) return rejected();
            return analyze(args,metrics);
        }
        state.request.cancellation().throwIfCancelled();
        state.deadline.remaining();
        var result = SupervisorUiTools.executeRead(state,target,params,false);
        if (!isSuccessfulToolResult(result)) return finish(false,"METRIC_ANALYSIS_UNAVAILABLE",
                "基期或目标查询未完成，请核对其授权、版本及所需条件。");
        var baseline = ReadMetricProjection.from(parseToolPayload(platform.objectMapper,result));
        if (baseline == null || metrics.reference().equals(baseline.reference()))
            return finish(false,"METRIC_ANALYSIS_UNAVAILABLE","无法核实基期或目标的完整数据和来源，请核对查询条件。");
        return analyze(args,baseline);
    }

    private SupervisorResult analyze(JsonNode args, ReadMetricProjection baseline) {
        if (!canAnalyze() || metrics == null) return rejected();
        var call = metrics.bind(platform.objectMapper, args, state.userMessage(), baseline);
        if (call == null) return rejected();
        // Terminal step. Neither observations, tool errors nor the computed answer go back to the planner.
        var result = state.capabilities.invoke(MetricEvidence.TOOL, call);
        if (!isSuccessfulToolResult(result)) {
            var error = parseToolPayload(platform.objectMapper, result);
            String guidance = "请核对指标口径、时间范围和所需的基期或目标，补齐数据后重试。";
            if (error.get("code") instanceof String code && code.matches("METRIC_[A-Z_]+")
                    && error.get("message") instanceof String msg && msg.startsWith(code + " "))
                guidance = msg.substring(code.length() + 1);
            return finish(false, "METRIC_ANALYSIS_UNAVAILABLE", guidance);
        }
        String answer = ReadMetricProjection.answer(platform.objectMapper, toolOutputText(result), args.path("operation").textValue());
        if (answer == null) return rejected();
        return finish(true, "SUPERVISOR_COMPLETED", answer);
    }

    private SupervisorResult unavailable() {
        return finish(false, "INTERACTIVE_READ_UNAVAILABLE", "当前只读引擎无法处理这类请求。");
    }
    private SupervisorResult readFailed() {
        if (state.capabilities != null && state.capabilities.requiresExplicitInput()) {
            // This turn delivered a clarification. A failed turn is mapped to a generic transport error by Embed.
            return finish(true, "INPUT_DEFAULT_RECONFIRM", "尚未查询，请明确本次查询范围或重新设置个人默认值。");
        }
        return finish(false, "AGENT_INPUT_QUERY_FAILED", "无法继续该查询，请核对输入、权限和当前版本后重新提问。");
    }
    private SupervisorResult rejected() {
        return finish(false, "INTERACTIVE_DECISION_REJECTED", "无法核实本次查询步骤，请重新提问。");
    }
    private SupervisorResult finish(boolean success, String code, String answer) {
        return SupervisorTurnFinalizer.finish(platform, state, success, code, answer,
                planner.metadata(planner.phaseRequests(), state.runtimeType));
    }
}
