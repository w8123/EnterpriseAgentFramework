package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeNodePolicyExecutorTest {

    @Test
    void retriesTransientFailuresAndStopsAtMaxAttempts() {
        AtomicInteger attempts = new AtomicInteger();
        RuntimeIoNodeHandlers ioHandlers = new RuntimeIoNodeHandlers(
                new ObjectMapper(), null, null, new RuntimeNodeValueResolver());
        RuntimeNodePolicyExecutor executor = new RuntimeNodePolicyExecutor(
                new ObjectMapper(),
                new RuntimeNodeRetryPolicy(ioHandlers),
                new RuntimeConcurrentNodeRunner(List.of()),
                null,
                (node, ctx, graph, sink, cancel) -> {
                    int current = attempts.incrementAndGet();
                    if (current < 2) {
                        return new RuntimeGraphSpecExecutionResult(
                                false, "RUNTIME_HTTP_TIMEOUT", "timeout",
                                node.getId(), node.getType(), List.of(), Map.of("retryableFailure", true));
                    }
                    return new RuntimeGraphSpecExecutionResult(
                            true, "RUNTIME_GRAPH_EXECUTED", "ok",
                            node.getId(), node.getType(), List.of(), Map.of());
                });

        GraphSpec.RetryPolicy retry = new GraphSpec.RetryPolicy();
        retry.setEnabled(true);
        retry.setMaxAttempts(3);
        retry.setBackoffMs(0L);
        GraphSpec.Node node = new GraphSpec.Node();
        node.setId("http1");
        node.setType("HTTP_REQUEST");
        node.setRetry(retry);

        GraphSpec graph = new GraphSpec();
        graph.setNodes(List.of(node));

        RuntimeGraphSpecExecutionResult result = executor.executeNodeWithPolicies(
                node,
                new LinkedHashMap<>(),
                graph,
                RuntimeGraphSpecExecutionEventSink.NOOP,
                RuntimeGraphSpecExecutionCancellation.none(),
                Map.of("http1", node));

        assertTrue(result.success());
        assertEquals(2, attempts.get());
        assertEquals(2, result.metadata().get("attempt"));
        assertEquals("retry", result.metadata().get("attemptReason"));
    }

    @Test
    void routesFailureAlongErrorEdgeAndRecordsSafeLastError() {
        RuntimeIoNodeHandlers ioHandlers = new RuntimeIoNodeHandlers(
                new ObjectMapper(), null, null, new RuntimeNodeValueResolver());
        RuntimeNodePolicyExecutor executor = new RuntimeNodePolicyExecutor(
                new ObjectMapper(),
                new RuntimeNodeRetryPolicy(ioHandlers),
                new RuntimeConcurrentNodeRunner(List.of()),
                null,
                (node, ctx, graph, sink, cancel) -> new RuntimeGraphSpecExecutionResult(
                        false, "RUNTIME_HTTP_STATUS_500", "raw internal stack",
                        node.getId(), node.getType(), List.of(), Map.of()));

        GraphSpec.Node node = new GraphSpec.Node();
        node.setId("tool1");
        node.setType("TOOL");
        node.setName("Lookup");

        GraphSpec.Node recovery = new GraphSpec.Node();
        recovery.setId("ans1");
        recovery.setType("ANSWER");

        GraphSpec.Edge errEdge = new GraphSpec.Edge();
        errEdge.setFrom("tool1");
        errEdge.setTo("ans1");
        errEdge.setCondition("error");

        GraphSpec graph = new GraphSpec();
        graph.setNodes(List.of(node, recovery));
        graph.setEdges(List.of(errEdge));

        Map<String, Object> context = new LinkedHashMap<>();
        RuntimeGraphSpecExecutionResult result = executor.executeNodeWithPolicies(
                node,
                context,
                graph,
                RuntimeGraphSpecExecutionEventSink.NOOP,
                RuntimeGraphSpecExecutionCancellation.none(),
                Map.of("tool1", node, "ans1", recovery));

        assertTrue(result.success());
        assertEquals("RUNTIME_GRAPH_ERROR_ROUTED", result.code());
        assertEquals("ans1", result.metadata().get("forceNextNodeId"));
        assertEquals("ERROR_EDGE", result.metadata().get("errorPolicyDecision"));
        assertTrue(context.get("lastError") instanceof Map);
    }

    @Test
    void terminatesImmediatelyWhenNonRecoverableWriteTimesOut() {
        RuntimeIoNodeHandlers ioHandlers = new RuntimeIoNodeHandlers(
                new ObjectMapper(), null, null, new RuntimeNodeValueResolver());
        RuntimeNodePolicyExecutor executor = new RuntimeNodePolicyExecutor(
                new ObjectMapper(),
                new RuntimeNodeRetryPolicy(ioHandlers),
                new RuntimeConcurrentNodeRunner(List.of()),
                null,
                (node, ctx, graph, sink, cancel) -> new RuntimeGraphSpecExecutionResult(
                        false, "RUNTIME_GRAPH_NODE_TIMEOUT", "timed out",
                        node.getId(), node.getType(), List.of(), Map.of("nonRecoverableWrite", true)));

        GraphSpec.ErrorPolicy continuePolicy = new GraphSpec.ErrorPolicy();
        continuePolicy.setStrategy("CONTINUE");
        continuePolicy.setDefaultOutput(Map.of("ignored", true));

        GraphSpec.Node node = new GraphSpec.Node();
        node.setId("toolWrite");
        node.setType("TOOL");
        node.setErrorPolicy(continuePolicy);

        GraphSpec graph = new GraphSpec();
        graph.setNodes(List.of(node));

        RuntimeGraphSpecExecutionResult result = executor.executeNodeWithPolicies(
                node,
                new LinkedHashMap<>(),
                graph,
                RuntimeGraphSpecExecutionEventSink.NOOP,
                RuntimeGraphSpecExecutionCancellation.none(),
                Map.of("toolWrite", node));

        assertFalse(result.success());
        assertEquals("TERMINATE_WRITE", result.metadata().get("errorPolicyDecision"));
    }
}
