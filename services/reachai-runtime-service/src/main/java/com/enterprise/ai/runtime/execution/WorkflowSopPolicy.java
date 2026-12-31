package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.runtime.execution.kernel.RuntimeSopPlan;

import java.util.List;
import java.util.Map;

/**
 * An in-process adviser for a single Agent invocation. The engine owns the graph,
 * executable choices, budgets and checkpoints. No model/provider types cross this boundary.
 */
@FunctionalInterface
public interface WorkflowSopPolicy {
    Decision decide(Step step);

    record Node(String id, String type, String name, String requirement,
                List<String> dependencies, List<String> adjustableKeys) { }

    /** Contains only structural facts and output counts, never variables or business data. */
    record Step(Node current, List<Node> plan, List<String> completed, List<String> skipped,
                List<String> retryable, List<String> advanceable,
                Map<String, Object> observations, int remainingDecisions) { }

    /** FOLLOW, SKIP, RETRY, ADVANCE or ADJUST. All fields are untrusted, including reason. */
    record Decision(String action, String targetNodeId, Map<String, Object> arguments, String reason) {
        public static Decision follow() {
            return new Decision("FOLLOW", null, Map.of(), null);
        }
    }

    /** Published structure only. Dispatch rechecks tool pins and read-only status with the owner. */
    static List<Node> describe(String graphSpecJson) {
        return RuntimeSopPlan.describe(graphSpecJson);
    }

    static void validate(String graphSpecJson) {
        describe(graphSpecJson);
    }
}
