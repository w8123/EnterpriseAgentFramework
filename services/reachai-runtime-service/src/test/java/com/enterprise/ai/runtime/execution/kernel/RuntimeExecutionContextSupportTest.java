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

    private static final String SAMPLE_GRAPH = "{\"schemaVersion\":2,\"entryNodeId\":\"n1\",\"nodes\":[],\"edges\":[]}";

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
        TrustedPageDraftExecution trusted = TrustedPageDraftExecution.fromRuntime(pin, Map.of());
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
        assertTrue(checkpoint.containsKey(TrustedPageDraftExecution.CHECKPOINT_KEY));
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
