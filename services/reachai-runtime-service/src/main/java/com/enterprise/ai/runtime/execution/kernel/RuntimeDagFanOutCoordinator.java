package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import org.springframework.util.StringUtils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;

/**
 * Coordinates implicit DAG fan-out and auto-join when a regular node has multiple unconditional
 * outgoing edges ({@code always}/{@code success}/blank), eliminating the need to wrap every
 * concurrent split in an explicit {@code PARALLEL} container node.
 */
public final class RuntimeDagFanOutCoordinator {

    static final int MAX_FANOUT_BRANCHES = 8;
    private static final int DEFAULT_MAX_CONCURRENCY = 4;

    private final RuntimeSubgraphRunner subgraphRunner;
    private final RuntimeConcurrentNodeRunner concurrentRunner;

    RuntimeDagFanOutCoordinator(RuntimeSubgraphRunner subgraphRunner,
                                RuntimeConcurrentNodeRunner concurrentRunner) {
        this.subgraphRunner = subgraphRunner;
        this.concurrentRunner = concurrentRunner;
    }

    record FanOutOutcome(boolean handled,
                         boolean failed,
                         String nextJoinNodeId,
                         RuntimeGraphSpecExecutionResult result,
                         List<Map<String, Object>> steps,
                         List<Map<String, Object>> nestedTraces) {
        static FanOutOutcome notFanOut() {
            return new FanOutOutcome(false, false, null, null, List.of(), List.of());
        }

        static FanOutOutcome failed(RuntimeGraphSpecExecutionResult result,
                                    List<Map<String, Object>> steps,
                                    List<Map<String, Object>> nestedTraces) {
            return new FanOutOutcome(true, true, null, result, steps, nestedTraces);
        }

        static FanOutOutcome continueAt(String joinNodeId,
                                        RuntimeGraphSpecExecutionResult result,
                                        List<Map<String, Object>> steps,
                                        List<Map<String, Object>> nestedTraces) {
            return new FanOutOutcome(true, false, joinNodeId, result, steps, nestedTraces);
        }

        static FanOutOutcome completed(RuntimeGraphSpecExecutionResult result,
                                       List<Map<String, Object>> steps,
                                       List<Map<String, Object>> nestedTraces) {
            return new FanOutOutcome(true, false, null, result, steps, nestedTraces);
        }
    }

    FanOutOutcome tryExecuteFanOut(GraphSpec graph,
                                   Map<String, GraphSpec.Node> nodesById,
                                   GraphSpec.Node sourceNode,
                                   Map<String, Object> context,
                                   RuntimeGraphSpecExecutionEventSink eventSink,
                                   RuntimeGraphSpecExecutionCancellation cancellation) {
        if (graph == null || graph.getEdges() == null || sourceNode == null) {
            return FanOutOutcome.notFanOut();
        }
        String sourceType = AgentGraphNodeType.normalize(sourceNode.getType());
        if ("PARALLEL".equals(sourceType)) {
            return FanOutOutcome.notFanOut();
        }
        List<String> targets = unconditionalTargets(graph, sourceNode.getId());
        if (targets.size() < 2) {
            return FanOutOutcome.notFanOut();
        }
        if (targets.size() > MAX_FANOUT_BRANCHES) {
            return FanOutOutcome.failed(failure("RUNTIME_GRAPH_DAG_FANOUT_LIMIT_EXCEEDED",
                    "Implicit DAG fan-out exceeds maximum branches (" + MAX_FANOUT_BRANCHES + "): " + targets.size(),
                    sourceNode.getId(), sourceType), List.of(), List.of());
        }

        Map<String, List<String>> adjacency = buildAdjacency(graph);
        List<Map<String, Integer>> distances = new ArrayList<>();
        for (String target : targets) {
            if (!nodesById.containsKey(target)) {
                return FanOutOutcome.failed(failure("RUNTIME_GRAPH_NEXT_NODE_INVALID",
                        "GraphSpec fan-out target does not exist: " + target,
                        target, null), List.of(), List.of());
            }
            distances.add(bfsDistances(target, adjacency));
        }

        String joinNodeId = findEarliestCommonJoin(distances, targets);
        List<Set<String>> branchMembers = new ArrayList<>();
        Set<String> seenAcrossBranches = new LinkedHashSet<>();
        for (int i = 0; i < targets.size(); i++) {
            String entry = targets.get(i);
            Set<String> members = collectBranchMembers(entry, joinNodeId, adjacency);
            for (String member : members) {
                if (!seenAcrossBranches.add(member)) {
                    return FanOutOutcome.failed(failure("RUNTIME_GRAPH_DAG_FANOUT_FORBIDDEN",
                            "Implicit DAG fan-out branches overlap before join node at: " + member,
                            sourceNode.getId(), sourceType), List.of(), List.of());
                }
                GraphSpec.Node memberNode = nodesById.get(member);
                String memberType = memberNode == null ? "" : AgentGraphNodeType.normalize(memberNode.getType());
                if (RuntimeParallelNodeHandler.FORBIDDEN_BRANCH_TYPES.contains(memberType)
                        && !("ANSWER".equals(memberType) && joinNodeId == null)) {
                    return FanOutOutcome.failed(failure("RUNTIME_GRAPH_DAG_FANOUT_FORBIDDEN",
                            "Implicit DAG fan-out branch cannot contain " + memberType + ": " + member,
                            sourceNode.getId(), sourceType), List.of(), List.of());
                }
            }
            branchMembers.add(members);
        }

        Map<String, Object> baseline = RuntimeContextCopies.copy(context);
        RuntimeGraphSpecExecutionCancellation branchCancel =
                RuntimeGraphSpecExecutionCancellation.childOf(cancellation);
        Object sinkLock = new Object();
        List<Map<String, Object>> branchContexts = new ArrayList<>();
        List<RuntimeConcurrentNodeRunner.GuardedEventSink> sinks = new ArrayList<>();
        List<Callable<RuntimeGraphSpecExecutionResult>> tasks = new ArrayList<>();

        for (int i = 0; i < targets.size(); i++) {
            Map<String, Object> branchContext = RuntimeContextCopies.copy(context);
            branchContext.put(RuntimeInvocationScope.KEY,
                    RuntimeInvocationScope.from(context).child("dag:" + sourceNode.getId() + ":" + i));
            branchContexts.add(branchContext);
            Map<String, Object> marker = new LinkedHashMap<>();
            marker.put("fanOutNodeId", sourceNode.getId());
            marker.put("branchIndex", i);
            RuntimeConcurrentNodeRunner.GuardedEventSink guardedSink =
                    new RuntimeConcurrentNodeRunner.GuardedEventSink(eventSink, marker, sinkLock);
            sinks.add(guardedSink);
            String entry = targets.get(i);
            Set<String> members = branchMembers.get(i);
            tasks.add(() -> {
                RuntimeGraphSpecExecutionResult res = subgraphRunner.executeParallelBranch(
                        graph, nodesById, members, entry, joinNodeId, branchContext, guardedSink, branchCancel);
                boolean waiting = res.isWaitingUser() || WorkflowInteractionCodes.WAITING.equals(res.code());
                if ((!res.success() || waiting) && !cancellation.isCancelled()) {
                    branchCancel.cancel();
                }
                return res;
            });
        }

        List<RuntimeGraphSpecExecutionResult> results;
        try {
            int concurrency = Math.min(targets.size(), DEFAULT_MAX_CONCURRENCY);
            results = concurrentRunner.runAll(tasks, concurrency);
            if (results.stream().anyMatch(result -> RuntimeNodeEffects.hasWrite(result.nodeType(), result))) {
                context.put(RuntimeNodeEffects.CHECKPOINT_KEY, true);
            }
        } catch (IllegalStateException ex) {
            if ("RUNTIME_GRAPH_CANCELLED".equals(ex.getMessage()) || cancellation.isCancelled()) {
                return FanOutOutcome.failed(failure("RUNTIME_GRAPH_CANCELLED",
                        "Workflow execution cancelled", sourceNode.getId(), sourceType), List.of(), List.of());
            }
            throw ex;
        } finally {
            sinks.forEach(RuntimeConcurrentNodeRunner.GuardedEventSink::close);
        }

        List<Map<String, Object>> steps = new ArrayList<>();
        List<Map<String, Object>> nestedTraces = new ArrayList<>();
        List<Map<String, Object>> summaries = new ArrayList<>();
        RuntimeGraphSpecExecutionResult firstFailure = null;
        int succeeded = 0;
        for (int i = 0; i < results.size(); i++) {
            RuntimeGraphSpecExecutionResult res = results.get(i);
            if (res.steps() != null) steps.addAll(res.steps());
            collectBranchTraces(nestedTraces, res);
            if (cancellation.isCancelled()) {
                return FanOutOutcome.failed(failure("RUNTIME_GRAPH_CANCELLED",
                        "Workflow execution cancelled", sourceNode.getId(), sourceType), steps, nestedTraces);
            }
            boolean waiting = res.isWaitingUser() || WorkflowInteractionCodes.WAITING.equals(res.code());
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("index", i);
            summary.put("entryNodeId", targets.get(i));
            if (res.success() && !waiting) {
                succeeded++;
                summary.put("status", "SUCCESS");
                summary.put("output", branchOutput(res, branchContexts.get(i)));
                RuntimeStateReducerSupport.mergeBranch(
                        graph, context, baseline, branchContexts.get(i), RuntimeParallelNodeHandler.PATH_LOCAL_KEYS);
            } else {
                String code = waiting ? "RUNTIME_GRAPH_DAG_FANOUT_WAITING" : res.code();
                summary.put("status", "FAILED");
                summary.put("code", code);
                if (firstFailure == null) {
                    firstFailure = waiting
                            ? failure(code, "DAG fan-out branch cannot pause for user input", sourceNode.getId(), sourceType)
                            : res;
                }
            }
            summaries.add(summary);
        }

        if (firstFailure != null) {
            return FanOutOutcome.failed(firstFailure, steps, nestedTraces);
        }

        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("branches", summaries);
        structured.put("succeeded", succeeded);
        structured.put("joinNodeId", joinNodeId);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("nodeId", sourceNode.getId());
        metadata.put("nodeType", sourceType);
        metadata.put("dagFanOut", true);
        metadata.put("branchCount", targets.size());
        metadata.put("joinNodeId", joinNodeId);
        metadata.put("structuredOutput", structured);
        String answer = summaries.isEmpty() ? "" : String.valueOf(summaries.get(summaries.size() - 1).get("output"));
        RuntimeGraphSpecExecutionResult merged = new RuntimeGraphSpecExecutionResult(
                true, "RUNTIME_GRAPH_EXECUTED", answer, sourceNode.getId(), sourceType, steps, metadata);
        if (StringUtils.hasText(joinNodeId)) {
            return FanOutOutcome.continueAt(joinNodeId, merged, steps, nestedTraces);
        }
        return FanOutOutcome.completed(merged, steps, nestedTraces);
    }

    private static List<String> unconditionalTargets(GraphSpec graph, String sourceNodeId) {
        List<GraphSpec.Edge> matching = new ArrayList<>();
        for (GraphSpec.Edge edge : graph.getEdges()) {
            if (edge == null || Boolean.TRUE.equals(edge.getAllowLoop())
                    || !sourceNodeId.equals(text(edge.getFrom())) || !StringUtils.hasText(edge.getTo())) {
                continue;
            }
            String condition = text(edge.getCondition());
            boolean unconditional = !StringUtils.hasText(condition)
                    || "always".equalsIgnoreCase(condition)
                    || "success".equalsIgnoreCase(condition);
            if (unconditional) {
                matching.add(edge);
            }
        }
        matching.sort(Comparator.comparingInt(e -> e.getPriority() == null ? Integer.MAX_VALUE : e.getPriority()));
        LinkedHashSet<String> targets = new LinkedHashSet<>();
        for (GraphSpec.Edge edge : matching) {
            targets.add(edge.getTo().trim());
        }
        return new ArrayList<>(targets);
    }

    private static Map<String, List<String>> buildAdjacency(GraphSpec graph) {
        Map<String, List<String>> adj = new LinkedHashMap<>();
        for (GraphSpec.Edge edge : graph.getEdges()) {
            if (edge == null || Boolean.TRUE.equals(edge.getAllowLoop())
                    || !StringUtils.hasText(edge.getFrom()) || !StringUtils.hasText(edge.getTo())) continue;
            adj.computeIfAbsent(edge.getFrom().trim(), k -> new ArrayList<>()).add(edge.getTo().trim());
        }
        return adj;
    }

    private static Map<String, Integer> bfsDistances(String start, Map<String, List<String>> adjacency) {
        Map<String, Integer> dist = new LinkedHashMap<>();
        Deque<String> queue = new ArrayDeque<>();
        dist.put(start, 0);
        queue.add(start);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            int nextDist = dist.get(cur) + 1;
            for (String neighbor : adjacency.getOrDefault(cur, List.of())) {
                if (!dist.containsKey(neighbor)) {
                    dist.put(neighbor, nextDist);
                    queue.add(neighbor);
                }
            }
        }
        return dist;
    }

    public static String findEarliestCommonJoin(List<Map<String, Integer>> distances, List<String> entries) {
        if (distances == null || distances.isEmpty()) return null;
        Set<String> entrySet = entries == null ? Set.of() : Set.copyOf(entries);
        Set<String> common = new LinkedHashSet<>(distances.get(0).keySet());
        for (int i = 1; i < distances.size(); i++) {
            common.retainAll(distances.get(i).keySet());
        }
        common.removeAll(entrySet);
        if (common.isEmpty()) return null;
        String best = null;
        int bestMax = Integer.MAX_VALUE;
        int bestSum = Integer.MAX_VALUE;
        for (String candidate : common) {
            int max = 0;
            int sum = 0;
            for (Map<String, Integer> d : distances) {
                int v = d.getOrDefault(candidate, Integer.MAX_VALUE);
                if (v > max) max = v;
                sum += v;
            }
            if (max < bestMax || (max == bestMax && sum < bestSum)) {
                bestMax = max;
                bestSum = sum;
                best = candidate;
            }
        }
        return best;
    }

    private static Set<String> collectBranchMembers(String entry, String joinNodeId, Map<String, List<String>> adjacency) {
        Set<String> members = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        if (!entry.equals(joinNodeId)) {
            members.add(entry);
            queue.add(entry);
        }
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            for (String neighbor : adjacency.getOrDefault(cur, List.of())) {
                if (neighbor.equals(joinNodeId)) continue;
                if (members.add(neighbor)) {
                    queue.add(neighbor);
                }
            }
        }
        return members;
    }

    @SuppressWarnings("unchecked")
    private static void collectBranchTraces(List<Map<String, Object>> out, RuntimeGraphSpecExecutionResult result) {
        if (result == null || result.metadata() == null) return;
        Object raw = result.metadata().get("workflowNodeTraces");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    out.add((Map<String, Object>) map);
                }
            }
        }
    }

    private static Object branchOutput(RuntimeGraphSpecExecutionResult result, Map<String, Object> branchContext) {
        if (result.metadata() != null && result.metadata().containsKey("structuredOutput")) {
            return result.metadata().get("structuredOutput");
        }
        Object last = branchContext.get("lastOutput");
        return last != null ? last : result.answer();
    }

    private static RuntimeGraphSpecExecutionResult failure(String code, String answer, String nodeId, String nodeType) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (nodeId != null) metadata.put("nodeId", nodeId);
        if (nodeType != null) metadata.put("nodeType", nodeType);
        return new RuntimeGraphSpecExecutionResult(false, code, answer, nodeId, nodeType, List.of(), metadata);
    }

    private static String text(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
