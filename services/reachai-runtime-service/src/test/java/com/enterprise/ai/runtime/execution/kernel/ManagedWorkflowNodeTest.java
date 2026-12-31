package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.managed.ManagedExecutionService;
import com.enterprise.ai.runtime.managed.ManagedExecutionViews.*;
import com.enterprise.ai.runtime.managed.ManagedWorkflowAnalysisPortAdapter;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ManagedWorkflowNodeTest {
    private final ManagedExecutionService service = mock(ManagedExecutionService.class);
    private final RuntimeComputeNodeHandlers handler = new RuntimeComputeNodeHandlers(
            new ObjectMapper(), mock(RuntimeNodeValueResolver.class), mock(RuntimeDeterministicNodeHandlers.class));

    private final GraphSpec.Node node = GraphSpec.Node.builder().id("inspect").type("CODE")
            .config(Map.of("executionMode", "MANAGED", "executorProvider", "CODEX", "objective", "Inspect changes",
                    "projectCode", "spoof", "sandboxProfile", "WORKSPACE_PATCH")).build();

    @Test void untrustedWorkflowCannotSubmit() {
        handler.setManagedAnalysisPort(new ManagedWorkflowAnalysisPortAdapter(service));
        var result = handler.executeCode(node, new RuntimeNodeExecutionContext(null,
                Map.of("userId", "u1", "projectCode", "A"), null, null, 1));
        assertThat(result.code()).isEqualTo("GRAPH_MANAGED_FORBIDDEN");
        verifyNoInteractions(service);
    }

    @Test void returnsSubmissionOnlyUsingServerIdentityAndReadOnlyProfile() {
        handler.setManagedAnalysisPort(new ManagedWorkflowAnalysisPortAdapter(service));
        var view = mock(ExecutionView.class);
        when(view.executionId()).thenReturn("mex_example");
        when(view.status()).thenReturn("QUEUED");
        when(service.create(eq("tenant"), eq("user"), any())).thenReturn(new CreatedView(view));
        var result = handler.executeCode(node, new RuntimeNodeExecutionContext(null,
                Map.of(RuntimeTrustedExecutionContexts.IDENTITY_CONTEXT_KEY,
                        WorkflowExecutionIdentity.fromAgent("tenant", 2L, "PROJECT", "user")), null, null, 1));
        assertThat(result.success()).isTrue();
        assertThat(result.metadata()).containsEntry("sideEffectCommitted", true)
                .containsEntry("structuredOutput", Map.of("executionId","mex_example","status","QUEUED","executorProvider","CODEX"));
        var request = ArgumentCaptor.forClass(CreateRequest.class);
        verify(service).create(eq("tenant"), eq("user"), request.capture());
        assertThat(request.getValue().projectCode()).isEqualTo("PROJECT");
        assertThat(request.getValue().sandboxProfile()).isEqualTo("ANALYZE_READONLY");
        assertThat(request.getValue().sourceType()).isEqualTo("WORKFLOW_NODE");
    }
}
