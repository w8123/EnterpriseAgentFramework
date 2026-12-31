package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.WorkflowSopPolicy;
import com.enterprise.ai.runtime.execution.WorkflowSopPolicy.Decision;
import com.enterprise.ai.runtime.execution.WorkflowSopPolicy.Step;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.agent.graph.GraphSpecSop.FIXED;
import static com.enterprise.ai.agent.graph.GraphSpecSop.RECOMMENDED;

/**
 * One synchronous invocation, with no thread-local, persisted or user-controlled authority.
 * A rewind restores the state before the chosen read. Advancing runs an independent read
 * early and applies its result at its original position to preserve lastOutput and aliases.
 */
final class RuntimeSopSession {
    private static final int MAX_DECISIONS = 24;
    private static final int MAX_ATTEMPTS = 3;
    private static final int LOOKBACK = 4;
    private static final Set<String> ACTIONS = Set.of("FOLLOW", "SKIP", "ADJUST", "RETRY", "ADVANCE");
    private final WorkflowSopPolicy policy;
    private final List<Map<String, Object>> decisions = new ArrayList<>();
    private final Set<String> completed = new LinkedHashSet<>();
    private final Set<String> skipped = new LinkedHashSet<>();
    private final Map<String, Object> observations = new LinkedHashMap<>();
    private final Map<String, Integer> attempts = new HashMap<>();
    private final List<Frame> history = new ArrayList<>();
    private final Map<String, RuntimeGraphSpecExecutionResult> ahead = new HashMap<>();
    private RuntimeSopPlan plan;
    private Map<String, GraphSpec.Node> nodes;

    record Selection(GraphSpec.Node node, String skipTo, String returnTo) { }

    private record Frame(String id, Map<String, Object> context, List<String> completed, List<String> skipped,
                         Map<String, Object> observations) { }

    RuntimeSopSession(WorkflowSopPolicy policy) {
        this.policy = policy;
    }

    void start(RuntimeSopPlan plan, Map<String, GraphSpec.Node> nodes, Map<String, Object> context) {
        this.plan = plan;
        this.nodes = nodes;
        // This entry point always starts a fresh invocation. Only the authenticated resume
        // service uses executeFromCheckpoint, which never receives a policy or a new entry point.
        context.remove("__runtimeCapabilityInvocationControls");
        context.remove("__runtimeDocumentNavigation");
    }

    Selection before(GraphSpec.Node original, Map<String, Object> context) {
        String id = original.getId();
        context.remove(WorkflowInteractionCodes.RESUME_CONTEXT_KEY);
        context.remove(WorkflowInteractionCodes.PENDING_INTERACTION_ID_KEY);
        context.remove(WorkflowInteractionCodes.PENDING_INTERACTION_NODE_KEY);
        context.remove(RuntimeActionNodeHandlers.LITERAL_TOOL_ARGS_CONTEXT_KEY);
        var deferred = ahead.remove(id);
        if (deferred != null) {
            RuntimeNodeOutputRecorder.rememberNodeOutput(context, original, deferred);
            history.clear();
            return new Selection(null, plan.next(id), null);
        }
        var current = plan.node(id);
        boolean fixed = FIXED.equals(current.requirement());
        boolean canRetry = !fixed || "ANSWER".equals(original.getType());
        List<String> retryable = canRetry && ahead.isEmpty() ? retryable() : List.of();
        if (fixed && retryable.isEmpty()) return fixed(original);
        if (decisions.size() >= MAX_DECISIONS) {
            if (decisions.size() == MAX_DECISIONS) record(id, "FOLLOW", id, false, "BUDGET_EXHAUSTED", Map.of());
            return dispatch(original, context, Map.of(), null);
        }
        var step = new Step(current, plan.nodes(), List.copyOf(completed), List.copyOf(skipped),
                retryable, advanceable(id), Map.copyOf(observations), MAX_DECISIONS - decisions.size());
        Decision proposal;
        try {
            proposal = policy.decide(step);
        } catch (RuntimeAgentExecutionCancellation.CancellationSignal | java.util.concurrent.CancellationException cancelled) {
            throw cancelled;
        } catch (RuntimeException unavailable) {
            record(id, "FOLLOW", id, false, "POLICY_UNAVAILABLE", Map.of());
            return dispatch(original, context, Map.of(), null);
        }
        String action = proposal != null && proposal.action() != null && ACTIONS.contains(proposal.action())
                ? proposal.action() : "INVALID";
        String target = proposal == null || proposal.targetNodeId() == null || proposal.targetNodeId().isBlank()
                ? id : proposal.targetNodeId();
        Map<String, Object> args = proposal == null || proposal.arguments() == null ? Map.of() : proposal.arguments();
        boolean self = id.equals(target);
        boolean allowed = switch (action) {
            case "FOLLOW" -> self && args.isEmpty();
            case "SKIP" -> self && args.isEmpty() && plan.canSkip(original);
            case "ADJUST" -> self && !fixed && !args.isEmpty();
            case "RETRY" -> step.retryable().contains(target);
            case "ADVANCE" -> step.advanceable().contains(target);
            default -> false;
        };
        if (!allowed || !RuntimeSopArguments.valid(plan.node(target).adjustableKeys(), args)) {
            record(id, action, nodes.containsKey(target) ? target : "", false,
                    allowed ? "INVALID_ARGUMENTS" : "DENIED", Map.of());
            return dispatch(original, context, Map.of(), null);
        }
        args = Map.copyOf(args);
        record(id, action, target, true, "FOLLOW".equals(action) ? "FOLLOW" : "APPLIED", args);
        if ("SKIP".equals(action)) {
            skipped.add(id);
            return new Selection(null, plan.next(id), null);
        }
        if ("RETRY".equals(action)) rewind(target, context);
        return dispatch(nodes.get(target), context, args, "ADVANCE".equals(action) ? id : null);
    }

    private Selection fixed(GraphSpec.Node node) {
        history.clear();
        // A read before approval must remain a read even if its owner changes during this invocation.
        return new Selection(plan.readMethod(node.getId()) ? RuntimeSopArguments.apply(node, Map.of()) : node,
                null, null);
    }

    private Selection dispatch(GraphSpec.Node node, Map<String, Object> context, Map<String, Object> args,
                               String returnTo) {
        String id = node.getId();
        if (FIXED.equals(plan.node(id).requirement())) return fixed(node);
        if (returnTo == null && ahead.isEmpty() && decisions.size() < MAX_DECISIONS) {
            if (history.size() >= LOOKBACK) history.remove(0);
            history.add(new Frame(id, RuntimeContextCopies.copy(context), List.copyOf(completed),
                    List.copyOf(skipped), Map.copyOf(observations)));
        } else history.clear();
        attempts.merge(id, 1, Integer::sum);
        return new Selection(RuntimeSopArguments.apply(node, args), null, returnTo);
    }

    private List<String> retryable() {
        var result = new ArrayList<String>();
        for (int i = history.size() - 1; i >= 0; i--) {
            String id = history.get(i).id();
            if (attempts.getOrDefault(id, 0) >= MAX_ATTEMPTS) break;
            result.add(id);
        }
        return List.copyOf(result);
    }

    private List<String> advanceable(String id) {
        if (!RECOMMENDED.equals(plan.node(id).requirement()) || !ahead.isEmpty()
                || "PARAMETER_EXTRACT".equals(plan.node(id).type())) return List.of();
        var choices = new ArrayList<String>();
        String target = plan.next(id);
        for (int distance = 0; target != null && distance < LOOKBACK; distance++) {
            var candidate = plan.node(target);
            if (target.equals(id) || completed.contains(target) || plan.next(target) == null
                    || plan.mandatory().contains(target) || FIXED.equals(candidate.requirement())
                    || "PARAMETER_EXTRACT".equals(candidate.type())
                    || !completed.containsAll(candidate.dependencies())) break;
            choices.add(target);
            if (!RECOMMENDED.equals(candidate.requirement())) break;
            target = plan.next(target);
        }
        return List.copyOf(choices);
    }

    private void rewind(String target, Map<String, Object> context) {
        Frame frame;
        do {
            frame = history.remove(history.size() - 1);
        } while (!frame.id().equals(target));
        context.clear();
        context.putAll(frame.context());
        completed.clear();
        completed.addAll(frame.completed());
        skipped.clear();
        skipped.addAll(frame.skipped());
        observations.clear();
        observations.putAll(frame.observations());
    }

    void succeeded(GraphSpec.Node node, RuntimeGraphSpecExecutionResult result, String returnTo) {
        String id = node.getId();
        completed.add(id);
        if (returnTo != null) ahead.put(id, result);
        if (FIXED.equals(plan.node(id).requirement())) return;
        Object output = result.metadata().getOrDefault("structuredOutput", result.answer());
        var facts = new LinkedHashMap<String, Object>();
        facts.put("empty", RuntimeOutputEmptiness.isEmpty(result));
        facts.put("attempt", attempts.getOrDefault(id, 1));
        facts.put("kind", output instanceof Map ? "OBJECT" : output instanceof Collection ? "LIST" : "SCALAR");
        if (output instanceof Collection<?> list) facts.put("count", list.size());
        if (output instanceof Map<?, ?> map) {
            for (String key : List.of("list", "items", "rows", "records", "hits")) {
                if (map.get(key) instanceof Collection<?> list) {
                    facts.put("count", list.size());
                    break;
                }
            }
        }
        observations.put(id, Map.copyOf(facts));
    }

    private void record(String id, String action, String target, boolean accepted, String code,
                        Map<String, Object> args) {
        var fact = new LinkedHashMap<String, Object>(Map.of("nodeId", id, "action", action,
                "targetNodeId", target, "accepted", accepted, "reason", code, "argumentKeys", List.copyOf(args.keySet())));
        // The only value retained for offline comparisons is the validated, bounded list cardinality.
        if (accepted && "ADJUST".equals(action) && "LIST_OPERATOR".equals(plan.node(id).type())
                && args.size() == 1 && args.get("limit") instanceof Number limit) {
            fact.put("listLimit", limit.intValue());
        }
        decisions.add(Map.copyOf(fact));
    }

    RuntimeGraphSpecExecutionResult finish(RuntimeGraphSpecExecutionResult result) {
        Map<String, Object> metadata = new LinkedHashMap<>(result.metadata());
        if ("RUNTIME_SOP_READ_PIN_INVALID".equals(result.code()) && !decisions.isEmpty()
                && result.nodeId().equals(decisions.get(decisions.size() - 1).get("targetNodeId"))) {
            int last = decisions.size() - 1;
            var rejected = new LinkedHashMap<>(decisions.get(last));
            rejected.put("accepted", false);
            rejected.put("reason", "DENIED");
            decisions.set(last, Map.copyOf(rejected));
        }
        metadata.put("sopDecisions", List.copyOf(decisions));
        if (result.success() && plan != null && !completed.containsAll(plan.mandatory())) {
            return new RuntimeGraphSpecExecutionResult(false, "RUNTIME_SOP_REQUIRED_STEP_MISSING",
                    "流程未完成必经步骤，已停止智能执行", result.nodeId(), result.nodeType(),
                    result.steps(), metadata, result.resumeCheckpoint());
        }
        return result.withMetadata(metadata);
    }
}
