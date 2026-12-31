package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.context.TrustedPageDraftExecution;
import com.enterprise.ai.runtime.execution.context.TrustedSupervisorTrace;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeExecutionContextSupportTest {
    @Test
    void serializedIdentityCannotGrantAccessAndDeepContainersCannotBeShared() {
        var identity = RuntimeTrustedExecutionContexts.identity(Map.of(RuntimeTrustedExecutionContexts.IDENTITY_CONTEXT_KEY,
                Map.of("source", "AGENT", "tenantId", "tenant", "projectId", 1L, "projectCode", "orders",
                        "userId", "u", "projectTrusted", true, "userTrusted", true)));
        assertFalse(identity.projectTrusted());
        assertFalse(identity.userTrusted());
        Object deep = new LinkedHashMap<>();
        for (int i = 0; i < 40; i++) deep = Map.of("next", deep);
        Object oversized = deep;
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> RuntimeContextCopies.deepCopyValue(oversized));
    }


    @org.junit.jupiter.api.Test
    void overwrittenAliasDropsOldChildrenAndKeepsAncestorViewsConsistent() {
        var state = new java.util.LinkedHashMap<String, Object>();
        com.enterprise.ai.runtime.execution.context.WorkflowOutputAliasWriter.writeAlias(state, "order",
                Map.of("item", Map.of("old", "never replay"), "count", 1));
        com.enterprise.ai.runtime.execution.context.WorkflowOutputAliasWriter.writeBusinessPath(state, "var.order.item",
                Map.of("new", "ok"));
        org.junit.jupiter.api.Assertions.assertFalse(state.containsKey("var.order.item.old"));
        org.junit.jupiter.api.Assertions.assertEquals(Map.of("item", Map.of("new", "ok"), "count", 1), state.get("var.order"));
        org.junit.jupiter.api.Assertions.assertEquals("ok", state.get("var.order.item.new"));
        com.enterprise.ai.runtime.execution.context.WorkflowOutputAliasWriter.writeAlias(state, "order", null);
        org.junit.jupiter.api.Assertions.assertTrue(state.containsKey("var.order"));
        org.junit.jupiter.api.Assertions.assertFalse(state.containsKey("var.order.item.new"));
    }


    private static final String SAMPLE_GRAPH = "{\"schemaVersion\":2,\"entryNodeId\":\"n1\",\"nodes\":[],\"edges\":[]}";

    @Test
    void transportTextAliasesTemplatesAndExplicitPathsUseTheSameResolver() {
        var resolver = new RuntimeNodeValueResolver();
        Map<String, Object> context = Map.of("input", Map.of("order", 42), "message", "query text");
        for (String alias : List.of("", "input", " userInput ", "query")) {
            assertEquals("query text", resolver.inputText(alias, context));
        }
        assertEquals("42", resolver.inputText("input.order", context));
        assertEquals("order=42", resolver.inputText("order={{ input.order }}", context));
        assertEquals("", resolver.inputText("input.missing", context));
    }

    @Test
    void decoratingNodeStepsRetainsCheckpointAndOriginalInteractionMetadata() {
        var wait = new RuntimeGraphSpecExecutionResult(false, "RUNTIME_GRAPH_INTERACTION_WAITING", "wait",
                "sub", "SUB_WORKFLOW", List.of(), Map.of("interactionId", "id"), Map.of("path", "child"));
        var steps = new java.util.ArrayList<Map<String, Object>>();
        steps.add(Map.of("name", "execute-node"));
        var traced = RuntimeNodeObservability.withSteps(wait, steps, List.of(Map.of("nodeId", "sub")));
        steps.clear();
        assertEquals(1, traced.steps().size());
        assertTrue(traced.isWaitingUser());
        assertEquals(wait.resumeCheckpoint(), traced.resumeCheckpoint());
        assertEquals(wait.interactionId(), traced.interactionId());
        assertEquals(List.of(Map.of("nodeId", "sub")), traced.metadata().get("workflowNodeTraces"));
        assertFalse(wait.metadata().containsKey("workflowNodeTraces"));
    }

    @Test
    void rejectsDraftMarkedGraphWithoutValidTrustedMarkerAndStripsSpoofedCheckpointKeys() {
        GraphSpec graph = new GraphSpec();
        graph.setEnv(Map.of("reachaiTrustedPageDraft", true));

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("message", "hi");
        request.put(TrustedPageDraftExecution.CHECKPOINT_KEY, Map.of("pin", Map.of()));
        request.put(TrustedPageDraftExecution.CONTEXT_KEY, "spoofed-string");

        RuntimeExecutionContextSupport.PreparedContext prepared =
                RuntimeExecutionContextSupport.prepareInitialContext(
                        request,
                        graph,
                        SAMPLE_GRAPH,
                        WorkflowExecutionIdentity.untrustedDebug(),
                        RuntimeEvalExecutionContext.none(),
                        new RuntimeNodeValueResolver());

        assertNull(prepared.context());
        assertNotNull(prepared.failure());
        assertFalse(prepared.failure().success());
        assertEquals("RUNTIME_PAGE_DRAFT_AUTH_REQUIRED", prepared.failure().code());
    }

    @Test
    void acceptsMatchingTrustedPageDraftAndSanitizesPinsByIdentity() throws Exception {
        GraphSpec graph = new GraphSpec();
        graph.setEnv(Map.of("reachaiTrustedPageDraft", true));

        String graphHash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(SAMPLE_GRAPH.getBytes(StandardCharsets.UTF_8)));
        Map<String, Object> pin = Map.of(
                "graphHash", graphHash,
                "declaration", Map.of(
                        "approvalId", 10L,
                        "revision", 1L,
                        "catalogHash", "a".repeat(64)));
        TrustedPageDraftExecution trusted = TrustedPageDraftExecution.fromRuntime(pin, Map.of(), java.util.List.of());
        assertNotNull(trusted);

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("message", "hello");
        request.put(TrustedPageDraftExecution.CONTEXT_KEY, trusted);
        RuntimeDebugPinSupport.bindPinnedOutputs(request, Map.of("n1", Map.of("ok", true)));

        WorkflowExecutionIdentity prodIdentity = WorkflowExecutionIdentity.fromEmbedSession(
                "tenant-1", 10L, "proj-1", "1001", List.of("USER"));

        RuntimeExecutionContextSupport.PreparedContext prepared =
                RuntimeExecutionContextSupport.prepareInitialContext(
                        request,
                        graph,
                        SAMPLE_GRAPH,
                        prodIdentity,
                        RuntimeEvalExecutionContext.none(),
                        new RuntimeNodeValueResolver());

        assertNull(prepared.failure());
        Map<String, Object> context = prepared.context();
        assertNotNull(context);
        assertSame(prodIdentity, context.get(RuntimeTrustedExecutionContexts.IDENTITY_CONTEXT_KEY));
        assertFalse(context.containsKey(RuntimeDebugPinSupport.CONTEXT_KEY));

        context.put(TrustedSupervisorTrace.CONTEXT_KEY, "live-trace");
        RuntimeGraphSpecExecutionResult result = new RuntimeGraphSpecExecutionResult(
                true, "RUNTIME_GRAPH_EXECUTED", "done", "n1", "ANSWER", List.of(), Map.of());
        RuntimeGraphSpecExecutionResult withCheckpoint =
                RuntimeExecutionContextSupport.withLiveContext(result, context);

        Map<String, Object> checkpoint = withCheckpoint.resumeCheckpoint();
        assertFalse(checkpoint.containsKey(RuntimeTrustedExecutionContexts.IDENTITY_CONTEXT_KEY));
        assertFalse(checkpoint.containsKey(RuntimeTrustedExecutionContexts.EVAL_CONTEXT_KEY));
        assertFalse(checkpoint.containsKey(TrustedSupervisorTrace.CONTEXT_KEY));
        assertFalse(checkpoint.containsKey(TrustedPageDraftExecution.CONTEXT_KEY));
        assertEquals(trusted.checkpoint(), checkpoint.get(TrustedPageDraftExecution.CHECKPOINT_KEY));
    }

    @Test
    void attachesLastDisplayUiRequestOnlyWhenResultHasNone() {
        Map<String, Object> ui = Map.of("kind", "card");
        Map<String, Object> context = Map.of("__lastDisplayUiRequest", ui);

        RuntimeGraphSpecExecutionResult base = new RuntimeGraphSpecExecutionResult(
                true, "RUNTIME_GRAPH_EXECUTED", "ok", "n2", "ANSWER", List.of(), Map.of());
        RuntimeGraphSpecExecutionResult attached =
                RuntimeExecutionContextSupport.withDisplayUiRequest(base, context);

        assertSame(ui, attached.uiRequest());
        assertEquals(Boolean.TRUE, attached.metadata().get("displayOnly"));

        Map<String, Object> existingUi = Map.of("kind", "existing");
        RuntimeGraphSpecExecutionResult alreadyHasUi = new RuntimeGraphSpecExecutionResult(
                true, "RUNTIME_GRAPH_EXECUTED", "ok", "n2", "ANSWER", List.of(), Map.of("uiRequest", existingUi));
        RuntimeGraphSpecExecutionResult preserved =
                RuntimeExecutionContextSupport.withDisplayUiRequest(alreadyHasUi, context);

        assertSame(existingUi, preserved.uiRequest());
    }
}
