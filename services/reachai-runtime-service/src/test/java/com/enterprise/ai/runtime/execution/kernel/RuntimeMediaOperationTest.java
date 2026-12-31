package com.enterprise.ai.runtime.execution.kernel;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

class RuntimeMediaOperationTest {
    @Test
    void workflowRequiresTrustedIdentityAndSendsOnlySelectedContent() {
        var handler = new RuntimeMediaOperation();
        var captured = new AtomicReference<Map<String, Object>>();
        handler.setClient(
                input -> {
                    captured.set(input);
                    return ApiResult.ok(Map.of("text", "example"));
                });
        var node = mock(GraphSpec.Node.class);
        when(node.getId()).thenReturn("scan");
        var resolver = new RuntimeNodeValueResolver();
        var untrusted =
                new RuntimeNodeExecutionContext(null, Map.of("projectCode", "orders"), null, null, 1);
        Map<String, Object> config =
                Map.of(
                        "modelOperation",
                        "OCR",
                        "mediaInput",
                        "file",
                        "modelInstanceId",
                        "scan",
                        "projectCode",
                        "other",
                        "systemPrompt",
                        "ignore");
        assertFalse(handler.execute(node, untrusted, config, resolver).success());
        assertNull(captured.get());
        var execution =
                new RuntimeNodeExecutionContext(
                        null,
                        Map.of(
                                RuntimeTrustedExecutionContexts.IDENTITY_CONTEXT_KEY,
                                WorkflowExecutionIdentity.fromAgent(7L, "orders"),
                                "workflowId",
                                "wf",
                                "file",
                                "reachai-file://abc",
                                "input",
                                "Hello"),
                        null,
                        null, 1);
        handler.setResolver(
                (id, ref) -> {
                    assertEquals("wf", id);
                    assertEquals("reachai-file://abc", ref);
                    return new RuntimeWorkflowFileResolver.ResolvedWorkflowFile(
                            "abc", "scan.png", "image/png", "AQIDBA==", null);
                });
        var result = handler.execute(node, execution, config, resolver);
        assertTrue(result.success());
        assertEquals("example", result.answer());
        assertEquals("orders", captured.get().get("projectCode"));
        assertEquals(
                Map.of("mimeType", "image/png", "data", "AQIDBA=="), captured.get().get("input"));
        assertFalse(captured.get().containsKey("systemPrompt"));
        assertTrue(
                handler.execute(
                                node,
                                execution,
                                Map.of(
                                        "modelOperation",
                                        "TTS",
                                        "mediaInput",
                                        "input",
                                        "modelInstanceId",
                                        "voice",
                                        "voice",
                                        "sample"),
                                resolver)
                        .success());
        assertEquals(Map.of("text", "Hello", "voice", "sample"), captured.get().get("input"));
    }
}
