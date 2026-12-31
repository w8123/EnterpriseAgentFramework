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
    void transportTemplateTokensKeepTheSameMeaningInToolAndHttpInputs() {
        var resolver = new RuntimeNodeValueResolver();
        var tools = new RuntimeActionNodeHandlers(null, null, resolver, null);
        var node = new GraphSpec.Node();
        node.setType("TOOL");
        node.setConfig(Map.of("inputMapping", Map.of(
                "inputValue", "{{input}}", "q", "{{query}}", "user", "{{userInput}}",
                "combined", "search {{query}}", "previous", "{{previousOutput}}")));
        for (var context : List.of(Map.<String, Object>of("message", "hello", "input", Map.of()),
                Map.<String, Object>of("message", "hello"))) {
            var expected = Map.of("inputValue", "hello", "q", "hello", "user", "hello",
                    "combined", "search hello", "previous", "hello");
            assertEquals(expected, tools.buildToolInput(node, context));
            assertEquals(expected, RuntimeHttpApiInputBindings.resolve(node, context));
        }
        var order = Map.of("orderNo", "42");
        var structured = Map.<String, Object>of("message", "hello", "input", order, "lastOutput", "other");
        assertEquals(order, tools.buildToolInput(node, structured).get("inputValue"));
        assertEquals("hello", RuntimeHttpApiInputBindings.resolve(node, structured).get("q"));
    }

    @Test
    void missingToolAndHttpBindingsNeverBecomeInputPathLiterals() {
        var resolver = new RuntimeNodeValueResolver();
        var messageOnly = Map.<String, Object>of("message", "hello", "input", "hello");
        for (String path : List.of("input.orderNo", "$.input.orderNo", "{{input.orderNo}}", "{{$.input.orderNo}}")) {
            org.junit.jupiter.api.Assertions.assertNull(resolver.renderInputValue(path, messageOnly));
            assertFalse(resolver.renderPresentInputValue(path, messageOnly).present());
            var node = new GraphSpec.Node();
            node.setType("TOOL");
            node.setConfig(Map.of("inputMapping", Map.of("order", path)));
            var tools = new RuntimeActionNodeHandlers(null, null, resolver, null);
            var explicitNull = Map.<String, Object>of("input", java.util.Collections.singletonMap("orderNo", null));
            assertFalse(tools.buildToolInput(node, messageOnly).containsKey("order"));
            assertFalse(RuntimeHttpApiInputBindings.resolve(node, messageOnly).containsKey("order"));
            for (var bound : List.of(tools.buildToolInput(node, explicitNull),
                    RuntimeHttpApiInputBindings.resolve(node, explicitNull))) {
                assertTrue(bound.containsKey("order"));
                org.junit.jupiter.api.Assertions.assertNull(bound.get("order"));
            }
            assertEquals("42", resolver.renderInputValue(path, Map.of("input", Map.of("orderNo", "42"))));
        }
        assertEquals("input file", resolver.renderInputValue("input file", messageOnly));
    }


    @Test
    void managedSubmissionWithUnknownOutcomeCannotRetryOrContinue() {
        var calls = new AtomicInteger();
        var compute = new RuntimeComputeNodeHandlers(new ObjectMapper(), new RuntimeNodeValueResolver(), null);
        compute.setManagedAnalysisPort((tenant, user, project, source, provider, objective) -> {
            calls.incrementAndGet();
            throw new IllegalStateException("lost acknowledgement");
        });
        var executor = new RuntimeNodePolicyExecutor(new ObjectMapper(), new RuntimeNodeRetryPolicy(null),
                new RuntimeConcurrentNodeRunner(List.of()), compute::executeCode);
        var retry = new GraphSpec.RetryPolicy();
        retry.setEnabled(true);
        retry.setMaxAttempts(3);
        var errorPolicy = new GraphSpec.ErrorPolicy();
        errorPolicy.setStrategy("CONTINUE");
        var node = new GraphSpec.Node();
        node.setId("job");
        node.setType("CODE");
        node.setRetry(retry);
        node.setErrorPolicy(errorPolicy);
        node.setConfig(Map.of("executionMode", "MANAGED", "executorProvider", "CODEX", "objective", "review"));
        var graph = new GraphSpec();
        graph.setNodes(List.of(node));
        var context = new LinkedHashMap<String, Object>();
        context.put(RuntimeTrustedExecutionContexts.IDENTITY_CONTEXT_KEY,
                com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity.fromAgent("tenant", 1L, "project", "u"));
        var result = executor.executeNodeWithPolicies(node, context, graph, RuntimeGraphSpecExecutionEventSink.NOOP,
                RuntimeGraphSpecExecutionCancellation.none(), Map.of("job", node));
        assertEquals(1, calls.get());
        assertFalse(result.success());
        assertEquals("TERMINATE_WRITE", result.metadata().get("errorPolicyDecision"));
    }

    @Test
    void invalidCodeLanguageAndOldDocumentSourceAreRejected() {
        var compute = new RuntimeComputeNodeHandlers(new ObjectMapper(), new RuntimeNodeValueResolver(), null);
        var context = new RuntimeNodeExecutionContext(new GraphSpec(), new LinkedHashMap<>(),
                RuntimeGraphSpecExecutionEventSink.NOOP, RuntimeGraphSpecExecutionCancellation.none(), 1);
        var node = new GraphSpec.Node();
        node.setId("code");
        node.setType("CODE");
        for (var legacy : List.of("js", "py", "python3")) {
            node.setConfig(Map.of("language", legacy));
            assertEquals("RUNTIME_GRAPH_CODE_LANGUAGE_INVALID", compute.executeCode(node, context).code());
        }
        node.setType("DOCUMENT_EXTRACT");
        node.setConfig(Map.of("source", "lastOutput"));
        assertEquals("GRAPH_DOCUMENT_SOURCE_REQUIRED", compute.executeDocumentExtract(node, context).code());
    }


    @Test
    void retriesTransientFailuresAndStopsAtMaxAttempts() {
        AtomicInteger attempts = new AtomicInteger();
        RuntimeIoNodeHandlers ioHandlers = new RuntimeIoNodeHandlers(
                new ObjectMapper(), null, null, new RuntimeNodeValueResolver());
        RuntimeNodePolicyExecutor executor = new RuntimeNodePolicyExecutor(
                new ObjectMapper(),
                new RuntimeNodeRetryPolicy(ioHandlers),
                new RuntimeConcurrentNodeRunner(List.of()),
                (node, execution) -> {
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
                (node, execution) -> new RuntimeGraphSpecExecutionResult(
                        false, "RUNTIME_HTTP_STATUS_500", "raw internal stack",
                        node.getId(), node.getType(), List.of(), Map.of("sideEffect", "READ_ONLY")));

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
                (node, execution) -> new RuntimeGraphSpecExecutionResult(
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

    @Test
    void writeProtectionOverridesRetryableFlagsButDoesNotChangeNativeTransportPolicy() {
        var policy = new RuntimeNodeRetryPolicy(new RuntimeIoNodeHandlers(
                new ObjectMapper(), null, null, new RuntimeNodeValueResolver()));
        for (var meta : List.<Map<String, Object>>of(
                Map.of("sideEffect", "WRITE", "retryableFailure", true),
                Map.of("sideEffect", "READ_ONLY", "nonRecoverableWrite", true, "retryableFailure", true),
                Map.of("retryableFailure", true))) {
            var failure = new RuntimeGraphSpecExecutionResult(false, "RUNTIME_TOOL_TIMEOUT", "timeout",
                    "tool", "TOOL", List.of(), meta);
            assertFalse(policy.isRetryableFailure("TOOL", failure));
            assertTrue(RuntimeNodeRetryPolicy.blocksRecovery("TOOL", failure));
        }
        for (var type : List.of("HTTP_REQUEST", "MCP_CALL")) {
            var denied = new RuntimeGraphSpecExecutionResult(false, "RUNTIME_HTTP_STATUS_503", "busy",
                    "transport", type, List.of(), Map.of("retryableFailure", false));
            assertFalse(policy.isRetryableFailure(type, denied));
            assertTrue(policy.isRetryableFailure(type, denied.withMetadata(Map.of("retryableFailure", true))));
        }
        var code = new GraphSpec.Node();
        code.setType("CODE");
        code.setConfig(Map.of("executionMode", "MANAGED"));
        assertTrue(RuntimeNodeTimeoutSafety.containerMayWrite(code, null));
        code.setId("submit");
        var loop = new GraphSpec.Node();
        loop.setId("loop");
        loop.setType("LOOP");
        loop.setConfig(Map.of("bodyNodeIds", List.of("submit")));
        var graph = new GraphSpec();
        graph.setNodes(List.of(loop, code));
        assertTrue(RuntimeNodeTimeoutSafety.containerMayWrite(loop, graph));
        code.setConfig(Map.of("executionMode", "LIGHT"));
        assertFalse(RuntimeNodeTimeoutSafety.containerMayWrite(code, null));
        assertFalse(RuntimeNodeTimeoutSafety.containerMayWrite(loop, graph));
    }
}
