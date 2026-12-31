package com.enterprise.ai.runtime.execution.policy;

import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One server-selected scenario for a verified Workflow evaluation snapshot. Never part of graph variables. */
public record WorkflowSimulation(String targetFingerprint, Map<String, String> approvals, Map<String, Tool> tools) {
    public static final String TOOL_FAILURE = "SIMULATED_TOOL_FAILURE";
    public static final String BLOCKED = "WORKFLOW_SIMULATION_BLOCKED";

    public WorkflowSimulation {
        approvals = approvals == null ? Map.of() : Map.copyOf(approvals);
        tools = tools == null ? Map.of() : Map.copyOf(tools);
    }

    /** Name and effect come from the server's verified tool contract. Output is synthetic test data. */
    public record Tool(String qualifiedName, String sideEffect, Object output, String errorCode) { }

    /** Inputs only live through the worker's exact comparison. Do not serialize or log argument values. */
    public record Call(String nodeId, String qualifiedName, String sideEffect,
                       @JsonIgnore Map<String, Object> input, String errorCode) {
        public Call {
            input = Collections.unmodifiableMap(new LinkedHashMap<>(input));
        }

        @Override public String toString() {
            return "Call[nodeId=" + nodeId + ", sideEffect=" + sideEffect + ", errorCode=" + errorCode + "]";
        }
    }

    public record Outcome(RuntimeGraphSpecExecutionResult result, List<String> nodes, Map<String, String> approvals,
                          List<Call> calls, String violation) {
        public Outcome {
            nodes = List.copyOf(nodes);
            approvals = Collections.unmodifiableMap(new LinkedHashMap<>(approvals));
            calls = List.copyOf(calls);
        }
    }
}
