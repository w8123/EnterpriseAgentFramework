package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.agent.graph.GraphSpecParallelPlan;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.context.WorkflowOutputAliasWriter;
import com.enterprise.ai.runtime.execution.context.WorkflowVariableNamespaces;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import org.springframework.util.StringUtils;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;

/**
 * Executes a PARALLEL fork: every branch runs on its own copy of the variables (concurrently, bounded), then the
 * values each branch produced are merged back in edge order and execution continues at the join node.
 */
final class RuntimeParallelNodeHandler {

    /** Node types that cannot run inside a branch: they pause, answer, need a page, or fork again. */
    static final Set<String> FORBIDDEN_BRANCH_TYPES = Set.of(
            "PARALLEL", "ANSWER", "INTERACTION", "HUMAN_APPROVAL", "PAGE_ACTION", "USER_INPUT");
    /** Positional or per-step variables owned by the main path; branches never overwrite them on merge. */
    static final Set<String> PATH_LOCAL_KEYS = Set.of(
            "lastOutput", "previousOutput", "route", "lastRoute", "input", "userInput", "message");

    private final BranchExecutor branchExecutor;
    private final RuntimeConcurrentNodeRunner runner;
    private final RuntimeNodeValueResolver valueResolver;

    RuntimeParallelNodeHandler(BranchExecutor branchExecutor,
                               RuntimeConcurrentNodeRunner runner,
                               RuntimeNodeValueResolver valueResolver) {
        this.branchExecutor = branchExecutor;
        this.runner = runner;
        this.valueResolver = valueResolver == null ? new RuntimeNodeValueResolver() : valueResolver;
    }

    RuntimeGraphSpecExecutionResult executeParallel(GraphSpec.Node node, RuntimeNodeExecutionContext execution) {
        var effects = new RuntimeNodeEffects();
        return effects.finish(executeBranches(node, execution, effects));
    }

    private RuntimeGraphSpecExecutionResult executeBranches(GraphSpec.Node node, RuntimeNodeExecutionContext execution,
                                                            RuntimeNodeEffects effects) {
        GraphSpec graph = execution.graph();
        Map<String, GraphSpec.Node> nodesById = new LinkedHashMap<>();
        if (graph != null && graph.getNodes() != null) {
            for (GraphSpec.Node graphNode : graph.getNodes()) {
                if (graphNode != null && StringUtils.hasText(graphNode.getId())) {
                    nodesById.put(graphNode.getId().trim(), graphNode);
                }
            }
        }
        GraphSpecParallelPlan plan = GraphSpecParallelPlan.from(node, nodesById,
                graph == null || graph.getEdges() == null ? List.of() : graph.getEdges());
        if (!plan.valid()) {
            GraphSpecParallelPlan.Problem problem = plan.problems().get(0);
            return failure("RUNTIME_" + problem.code(), problem.message(), node.getId());
        }
        Set<String> exits = graph.getExitNodeIds() == null ? Set.of() : Set.copyOf(graph.getExitNodeIds());
        for (String member : plan.allBranchNodeIds()) {
            GraphSpec.Node branchNode = nodesById.get(member);
            String type = branchNode == null ? "" : AgentGraphNodeType.normalize(branchNode.getType());
            if (FORBIDDEN_BRANCH_TYPES.contains(type) || exits.contains(member)) {
                return failure("RUNTIME_GRAPH_PARALLEL_BRANCH_FORBIDDEN",
                        "PARALLEL branch cannot contain " + (exits.contains(member) ? "an exit node" : type)
                                + ": " + member, node.getId());
            }
        }

        if (plan.dynamicMap()) {
            return executeDynamicMap(node, execution, graph, nodesById, plan, effects);
        }

        Map<String, Object> context = execution.variables();
        Map<String, Object> baseline = RuntimeContextCopies.copy(context);
        boolean failFast = GraphSpecParallelPlan.FAIL_FAST.equals(plan.failureMode());
        RuntimeGraphSpecExecutionCancellation branchCancel = failFast
                ? RuntimeGraphSpecExecutionCancellation.childOf(execution.cancellation())
                : execution.cancellation();
        Object sinkLock = new Object();
        List<Map<String, Object>> branchContexts = new ArrayList<>();
        List<RuntimeConcurrentNodeRunner.GuardedEventSink> sinks = new ArrayList<>();
        List<Callable<RuntimeGraphSpecExecutionResult>> tasks = new ArrayList<>();
        for (int index = 0; index < plan.branchEntries().size(); index++) {
            Map<String, Object> branchContext = RuntimeContextCopies.copy(context);
            branchContext.put(RuntimeInvocationScope.KEY,
                    RuntimeInvocationScope.from(context).child("parallel:" + node.getId() + ":" + index));
            branchContexts.add(branchContext);
            Map<String, Object> marker = new LinkedHashMap<>();
            marker.put("parallelNodeId", node.getId());
            marker.put("branchIndex", index);
            RuntimeConcurrentNodeRunner.GuardedEventSink sink =
                    new RuntimeConcurrentNodeRunner.GuardedEventSink(execution.eventSink(), marker, sinkLock);
            sinks.add(sink);
            String entry = plan.branchEntries().get(index);
            Set<String> members = plan.branchNodeIds().get(index);
            tasks.add(() -> {
                RuntimeGraphSpecExecutionResult res = branchExecutor.execute(graph, nodesById, members, entry,
                        plan.joinNodeId(), branchContext, sink, branchCancel);
                effects.record(res.nodeType(), res);
                boolean waiting = res.isWaitingUser() || WorkflowInteractionCodes.WAITING.equals(res.code());
                if (failFast && (!res.success() || waiting) && !execution.cancellation().isCancelled()) {
                    branchCancel.cancel();
                }
                return res;
            });
        }
        List<RuntimeGraphSpecExecutionResult> results;
        try {
            results = runner.runAll(tasks, plan.maxConcurrency());
        } catch (IllegalStateException ex) {
            if ("RUNTIME_GRAPH_CANCELLED".equals(ex.getMessage()) || execution.cancellation().isCancelled()) {
                return failure("RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled", node.getId());
            }
            throw ex;
        } finally {
            sinks.forEach(RuntimeConcurrentNodeRunner.GuardedEventSink::close);
        }

        List<Map<String, Object>> branchSummaries = new ArrayList<>();
        List<Map<String, Object>> steps = new ArrayList<>();
        steps.add(step(node.getId()));
        List<Object> branchTraces = new ArrayList<>();
        RuntimeGraphSpecExecutionResult firstFailure = null;
        int failureIndex = -1;
        int succeeded = 0;
        for (int index = 0; index < results.size(); index++) {
            RuntimeGraphSpecExecutionResult result = results.get(index);
            if (result.steps() != null) steps.addAll(result.steps());
            if (result.metadata() != null && result.metadata().get("workflowNodeTraces") instanceof List<?> traces) {
                branchTraces.addAll(traces);
            }
            if (execution.cancellation().isCancelled()) {
                return failure("RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled", node.getId());
            }
            if ("RUNTIME_GRAPH_CANCELLED".equals(result.code())) {
                if (!failFast) {
                    return failure("RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled", node.getId());
                }
                Map<String, Object> cancelledSummary = new LinkedHashMap<>();
                cancelledSummary.put("index", index);
                cancelledSummary.put("entryNodeId", plan.branchEntries().get(index));
                cancelledSummary.put("status", "CANCELLED");
                cancelledSummary.put("output", null);
                branchSummaries.add(cancelledSummary);
                continue;
            }
            boolean waiting = result.isWaitingUser() || WorkflowInteractionCodes.WAITING.equals(result.code());
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("index", index);
            summary.put("entryNodeId", plan.branchEntries().get(index));
            if (result.success() && !waiting) {
                succeeded++;
                summary.put("status", "SUCCESS");
                summary.put("output", branchOutput(result, branchContexts.get(index)));
                RuntimeStateReducerSupport.mergeBranch(
                        graph, context, baseline, branchContexts.get(index), PATH_LOCAL_KEYS);
            } else {
                String code = waiting ? "RUNTIME_GRAPH_PARALLEL_BRANCH_WAITING" : result.code();
                summary.put("status", "FAILED");
                summary.put("code", code);
                summary.put("message", RuntimeNodeFailureReasons.safeReason(code, result.answer()));
                summary.put("output", null);
                if (firstFailure == null) {
                    firstFailure = waiting
                            ? failure(code, "PARALLEL branch cannot pause for user input", node.getId())
                            : result;
                    failureIndex = index;
                }
                if (result.metadata() != null && Boolean.TRUE.equals(result.metadata().get("nonRecoverableWrite"))) {
                    Map<String, Object> metadata = new LinkedHashMap<>(result.metadata());
                    metadata.put("failureBranchIndex", index);
                    return new RuntimeGraphSpecExecutionResult(false, result.code(), result.answer(),
                            node.getId(), "PARALLEL", steps, metadata);
                }
            }
            branchSummaries.add(summary);
        }

        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("branches", branchSummaries);
        structured.put("succeeded", succeeded);
        structured.put("failed", results.size() - succeeded);
        Map<String, Object> traceSummary = new LinkedHashMap<>();
        traceSummary.put("branchCount", results.size());
        traceSummary.put("joinNodeId", plan.joinNodeId());
        traceSummary.put("maxConcurrency", plan.maxConcurrency());
        traceSummary.put("failureMode", plan.failureMode());
        traceSummary.put("branches", branchSummaries.stream().map(item -> {
            Map<String, Object> safe = new LinkedHashMap<>(item);
            safe.remove("output");
            return safe;
        }).toList());

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("nodeId", node.getId());
        metadata.put("nodeType", "PARALLEL");
        metadata.put("traceSummary", traceSummary);
        metadata.put("parallelBranchTraces", branchTraces);
        if (firstFailure != null && GraphSpecParallelPlan.FAIL_FAST.equals(plan.failureMode())) {
            metadata.put("failureBranchIndex", failureIndex);
            metadata.put("structuredOutput", structured);
            return new RuntimeGraphSpecExecutionResult(false,
                    firstText(firstFailure.code(), "RUNTIME_GRAPH_PARALLEL_BRANCH_FAILED"),
                    firstText(firstFailure.answer(), "PARALLEL branch " + failureIndex + " failed"),
                    node.getId(), "PARALLEL", steps, metadata);
        }
        metadata.put("structuredOutput", structured);
        metadata.put("forceNextNodeId", plan.joinNodeId());
        return new RuntimeGraphSpecExecutionResult(true, "RUNTIME_GRAPH_EXECUTED",
                succeeded + "/" + results.size(), node.getId(), "PARALLEL", steps, metadata);
    }

    private RuntimeGraphSpecExecutionResult executeDynamicMap(GraphSpec.Node node,
                                                              RuntimeNodeExecutionContext execution,
                                                              GraphSpec graph,
                                                              Map<String, GraphSpec.Node> nodesById,
                                                              GraphSpecParallelPlan plan, RuntimeNodeEffects effects) {
        Map<String, Object> context = execution.variables();
        List<Object> items = resolveDynamicItems(plan.itemsExpression(), context);
        if (items.size() > plan.maxItems()) {
            return failure("RUNTIME_GRAPH_PARALLEL_MAX_ITEMS_EXCEEDED",
                    "DYNAMIC_MAP PARALLEL items size (" + items.size() + ") exceeds maxItems (" + plan.maxItems() + ")",
                    node.getId());
        }
        List<Map<String, Object>> steps = new ArrayList<>();
        steps.add(step(node.getId()));
        if (items.isEmpty()) {
            Map<String, Object> structured = new LinkedHashMap<>();
            structured.put("mode", GraphSpecParallelPlan.MODE_DYNAMIC_MAP);
            structured.put("items", List.of());
            structured.put("branches", List.of());
            structured.put("succeeded", 0);
            structured.put("failed", 0);
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("nodeId", node.getId());
            metadata.put("nodeType", "PARALLEL");
            metadata.put("structuredOutput", structured);
            metadata.put("forceNextNodeId", plan.joinNodeId());
            metadata.put("traceSummary", Map.of(
                    "mode", GraphSpecParallelPlan.MODE_DYNAMIC_MAP,
                    "itemCount", 0,
                    "joinNodeId", plan.joinNodeId()));
            return new RuntimeGraphSpecExecutionResult(
                    true, "RUNTIME_GRAPH_EXECUTED", "0/0", node.getId(), "PARALLEL", steps, metadata);
        }

        String workerEntry = plan.branchEntries().get(0);
        Set<String> workerMembers = plan.branchNodeIds().get(0);
        String itemAlias = plan.itemAlias();
        String indexAlias = plan.indexAlias();
        Map<String, Object> baseline = RuntimeContextCopies.copy(context);
        boolean failFast = GraphSpecParallelPlan.FAIL_FAST.equals(plan.failureMode());
        RuntimeGraphSpecExecutionCancellation branchCancel = failFast
                ? RuntimeGraphSpecExecutionCancellation.childOf(execution.cancellation())
                : execution.cancellation();
        Object sinkLock = new Object();
        List<Map<String, Object>> branchContexts = new ArrayList<>();
        List<RuntimeConcurrentNodeRunner.GuardedEventSink> sinks = new ArrayList<>();
        List<Callable<RuntimeGraphSpecExecutionResult>> tasks = new ArrayList<>();

        for (int index = 0; index < items.size(); index++) {
            Object currentItem = items.get(index);
            int currentIndex = index;
            Map<String, Object> branchContext = RuntimeContextCopies.copy(context);
            branchContext.put(RuntimeInvocationScope.KEY,
                    RuntimeInvocationScope.from(context).child("send:" + node.getId() + ":" + currentIndex));
            branchContext.put(itemAlias, currentItem);
            branchContext.put(indexAlias, currentIndex);
            WorkflowOutputAliasWriter.writeAlias(branchContext, itemAlias, currentItem);
            WorkflowOutputAliasWriter.writeAlias(branchContext, indexAlias, currentIndex);
            branchContexts.add(branchContext);

            Map<String, Object> marker = new LinkedHashMap<>();
            marker.put("parallelNodeId", node.getId());
            marker.put("branchIndex", currentIndex);
            marker.put("dynamicMap", true);
            RuntimeConcurrentNodeRunner.GuardedEventSink sink =
                    new RuntimeConcurrentNodeRunner.GuardedEventSink(execution.eventSink(), marker, sinkLock);
            sinks.add(sink);
            tasks.add(() -> {
                RuntimeGraphSpecExecutionResult res = branchExecutor.execute(graph, nodesById, workerMembers,
                        workerEntry, plan.joinNodeId(), branchContext, sink, branchCancel);
                effects.record(res.nodeType(), res);
                boolean waiting = res.isWaitingUser() || WorkflowInteractionCodes.WAITING.equals(res.code());
                if (failFast && (!res.success() || waiting) && !execution.cancellation().isCancelled()) {
                    branchCancel.cancel();
                }
                return res;
            });
        }

        List<RuntimeGraphSpecExecutionResult> results;
        try {
            results = runner.runAll(tasks, Math.min(items.size(), plan.maxConcurrency()));
        } catch (IllegalStateException ex) {
            if ("RUNTIME_GRAPH_CANCELLED".equals(ex.getMessage()) || execution.cancellation().isCancelled()) {
                return failure("RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled", node.getId());
            }
            throw ex;
        } finally {
            sinks.forEach(RuntimeConcurrentNodeRunner.GuardedEventSink::close);
        }

        Set<String> dynamicLocalKeys = new LinkedHashSet<>(PATH_LOCAL_KEYS);
        dynamicLocalKeys.add(itemAlias);
        dynamicLocalKeys.add(indexAlias);

        List<Object> mappedOutputs = new ArrayList<>();
        List<Map<String, Object>> branchSummaries = new ArrayList<>();
        List<Object> branchTraces = new ArrayList<>();
        RuntimeGraphSpecExecutionResult firstFailure = null;
        int failureIndex = -1;
        int succeeded = 0;
        for (int index = 0; index < results.size(); index++) {
            RuntimeGraphSpecExecutionResult result = results.get(index);
            if (result.steps() != null) steps.addAll(result.steps());
            if (result.metadata() != null && result.metadata().get("workflowNodeTraces") instanceof List<?> traces) {
                branchTraces.addAll(traces);
            }
            if (execution.cancellation().isCancelled()) {
                return failure("RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled", node.getId());
            }
            if ("RUNTIME_GRAPH_CANCELLED".equals(result.code())) {
                if (!failFast) {
                    return failure("RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled", node.getId());
                }
                Map<String, Object> cancelledSummary = new LinkedHashMap<>();
                cancelledSummary.put("index", index);
                cancelledSummary.put("entryNodeId", workerEntry);
                cancelledSummary.put("status", "CANCELLED");
                cancelledSummary.put("output", null);
                branchSummaries.add(cancelledSummary);
                continue;
            }
            boolean waiting = result.isWaitingUser() || WorkflowInteractionCodes.WAITING.equals(result.code());
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("index", index);
            summary.put("entryNodeId", workerEntry);
            if (result.success() && !waiting) {
                succeeded++;
                Object out = branchOutput(result, branchContexts.get(index));
                mappedOutputs.add(out);
                summary.put("status", "SUCCESS");
                summary.put("output", out);
                stripWorkerIterBindings(branchContexts.get(index), baseline, itemAlias, indexAlias);
                RuntimeStateReducerSupport.mergeBranch(
                        graph, context, baseline, branchContexts.get(index), dynamicLocalKeys);
            } else {
                String code = waiting ? "RUNTIME_GRAPH_PARALLEL_BRANCH_WAITING" : result.code();
                summary.put("status", "FAILED");
                summary.put("code", code);
                summary.put("message", RuntimeNodeFailureReasons.safeReason(code, result.answer()));
                summary.put("output", null);
                if (firstFailure == null) {
                    firstFailure = waiting
                            ? failure(code, "PARALLEL branch cannot pause for user input", node.getId())
                            : result;
                    failureIndex = index;
                }
                if (result.metadata() != null && Boolean.TRUE.equals(result.metadata().get("nonRecoverableWrite"))) {
                    Map<String, Object> metadata = new LinkedHashMap<>(result.metadata());
                    metadata.put("failureBranchIndex", index);
                    return new RuntimeGraphSpecExecutionResult(false, result.code(), result.answer(),
                            node.getId(), "PARALLEL", steps, metadata);
                }
            }
            branchSummaries.add(summary);
        }

        if (execution.eventSink() != null) {
            execution.eventSink().onNodeProgress(node.getId(), "PARALLEL", Map.of(
                    "phase", "parallel.map.completed",
                    "total", items.size(),
                    "succeeded", succeeded));
        }

        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("mode", GraphSpecParallelPlan.MODE_DYNAMIC_MAP);
        structured.put("items", mappedOutputs);
        structured.put("branches", branchSummaries);
        structured.put("succeeded", succeeded);
        structured.put("failed", results.size() - succeeded);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("nodeId", node.getId());
        metadata.put("nodeType", "PARALLEL");
        metadata.put("parallelBranchTraces", branchTraces);
        metadata.put("traceSummary", Map.of(
                "mode", GraphSpecParallelPlan.MODE_DYNAMIC_MAP,
                "itemCount", items.size(),
                "succeeded", succeeded,
                "joinNodeId", plan.joinNodeId(),
                "maxConcurrency", plan.maxConcurrency()));
        if (firstFailure != null && failFast) {
            metadata.put("failureBranchIndex", failureIndex);
            metadata.put("structuredOutput", structured);
            return new RuntimeGraphSpecExecutionResult(false,
                    firstText(firstFailure.code(), "RUNTIME_GRAPH_PARALLEL_BRANCH_FAILED"),
                    firstText(firstFailure.answer(), "DYNAMIC_MAP branch " + failureIndex + " failed"),
                    node.getId(), "PARALLEL", steps, metadata);
        }
        metadata.put("structuredOutput", structured);
        metadata.put("forceNextNodeId", plan.joinNodeId());
        return new RuntimeGraphSpecExecutionResult(true, "RUNTIME_GRAPH_EXECUTED",
                succeeded + "/" + results.size(), node.getId(), "PARALLEL", steps, metadata);
    }

    private List<Object> resolveDynamicItems(String expression, Map<String, Object> context) {
        if (!StringUtils.hasText(expression)) {
            return List.of();
        }
        Object raw = valueResolver.resolveContextValue(expression, context);
        if (raw == null) {
            raw = valueResolver.renderInputValue(expression, context);
        }
        if (raw == null || (raw instanceof String s && s.equals(expression.trim()))) {
            return List.of();
        }
        if (raw instanceof Collection<?> col) {
            return new ArrayList<>(col);
        }
        if (raw.getClass().isArray()) {
            int len = Array.getLength(raw);
            List<Object> list = new ArrayList<>(len);
            for (int i = 0; i < len; i++) {
                list.add(Array.get(raw, i));
            }
            return list;
        }
        return List.of(raw);
    }

    @SuppressWarnings("unchecked")
    private static void stripWorkerIterBindings(Map<String, Object> branchContext,
                                                Map<String, Object> baseline,
                                                String itemAlias,
                                                String indexAlias) {
        if (!(branchContext.get(WorkflowVariableNamespaces.VAR_ROOT) instanceof Map<?, ?> branchVarRaw)) {
            return;
        }
        Map<String, Object> branchVar = new LinkedHashMap<>((Map<String, Object>) branchVarRaw);
        Map<?, ?> baseVar = baseline.get(WorkflowVariableNamespaces.VAR_ROOT) instanceof Map<?, ?> m ? m : Map.of();
        for (String alias : List.of(itemAlias, indexAlias)) {
            if (!baseVar.containsKey(alias)) {
                branchVar.remove(alias);
                branchContext.remove(WorkflowVariableNamespaces.VAR_ROOT + "." + alias);
            } else {
                branchVar.put(alias, baseVar.get(alias));
                branchContext.put(WorkflowVariableNamespaces.VAR_ROOT + "." + alias, baseVar.get(alias));
            }
        }
        branchContext.put(WorkflowVariableNamespaces.VAR_ROOT, branchVar);
    }

    private static Object branchOutput(RuntimeGraphSpecExecutionResult result, Map<String, Object> branchContext) {
        if (result.metadata() != null && result.metadata().containsKey("structuredOutput")) {
            return result.metadata().get("structuredOutput");
        }
        Object last = branchContext.get("lastOutput");
        return last != null ? last : result.answer();
    }

    /** Copies values the branch created or changed back into the main variables. */
    @SuppressWarnings("unchecked")
    static void merge(Map<String, Object> target, Map<String, Object> branch) {
        merge(target, RuntimeContextCopies.copy(target), branch);
    }

    @SuppressWarnings("unchecked")
    static void merge(Map<String, Object> target, Map<String, Object> original, Map<String, Object> branch) {
        RuntimeStateReducerSupport.mergeBranch(null, target, original, branch, PATH_LOCAL_KEYS);
    }

    private RuntimeGraphSpecExecutionResult failure(String code, String answer, String nodeId) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("nodeId", nodeId);
        metadata.put("nodeType", "PARALLEL");
        return new RuntimeGraphSpecExecutionResult(false, code, answer, nodeId, "PARALLEL", List.of(), metadata);
    }

    private static Map<String, Object> step(String nodeId) {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("name", "execute-node");
        step.put("detail", nodeId);
        return step;
    }

    private static String firstText(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) return value.trim();
        }
        return null;
    }

    @FunctionalInterface
    interface BranchExecutor {
        RuntimeGraphSpecExecutionResult execute(GraphSpec graph,
                                                Map<String, GraphSpec.Node> nodesById,
                                                Set<String> branchNodeIds,
                                                String branchEntry,
                                                String joinNodeId,
                                                Map<String, Object> context,
                                                RuntimeGraphSpecExecutionEventSink eventSink,
                                                RuntimeGraphSpecExecutionCancellation cancellation);
    }
}
