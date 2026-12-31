package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.client.ResourceUseClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.execution.market.MarketBinding;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketConnections.App;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketExecution;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowReleaseValidationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class RuntimeMarketWorkflowTest {
    private final ObjectMapper json = new ObjectMapper();
    private final RuntimeMarketExecution market = mock(RuntimeMarketExecution.class);
    private final WorkflowHttpClient raw = mock(WorkflowHttpClient.class);
    private final MarketBinding pin = new MarketBinding(4, 3, 8, "e".repeat(64));
    private final GraphSpec.Node node = GraphSpec.Node.builder().id("map").type("HTTP_REQUEST")
            .config(Map.of("httpConfig", Map.of("marketBinding", pin,
                    "pathParams", Map.of("city", "{{input.city}}"), "queryParams", Map.of()))).build();

    @Test void releaseUsesWorkflowIdAndBlocksRevokedOrProjectMarketNodes() {
        var validation = new RuntimeWorkflowReleaseValidationService(mock(RuntimeControlCatalogClient.class), json,
                new com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityRegistry(),
                org.mockito.Mockito.mock(com.enterprise.ai.runtime.workflow.RuntimeWorkflowResourceBindingService.class));
        ReflectionTestUtils.setField(validation, "market", market);
        ReflectionTestUtils.setField(validation, "resourceUse", mock(ResourceUseClient.class));
        var workflow = new RuntimeWorkflowDefinitionEntity();
        workflow.setId("wf-map");
        workflow.setExecutionEngine("GRAPH_SPEC");
        workflow.setWorkflowKind("GENERAL");
        var graph = GraphSpec.builder().node(node).entryNodeId("map").exitNodeIds(List.of("map")).build();
        var checked = validation.validateProposed(workflow, graph);
        assertTrue(checked.valid(), checked.errors().toString());
        verify(market).requireWorkflow("wf-map", node.getConfig());
        doThrow(new IllegalArgumentException("revoked")).when(market).requireWorkflow("wf-map", node.getConfig());
        assertTrue(validation.validateProposed(workflow, graph).errors().stream()
                .anyMatch(e -> "WORKFLOW_MARKET_OPERATION_DENIED".equals(e.code())));
        workflow.setProjectCode("demo");
        assertTrue(validation.validateProposed(workflow, graph).errors().stream()
                .anyMatch(e -> "WORKFLOW_MARKET_OPERATION_DENIED".equals(e.code())));
        workflow.setProjectCode(null);
        node.setConfig(Map.of("url", "https://map.example"));
        assertTrue(validation.validateProposed(workflow, graph).errors().stream()
                .anyMatch(e -> "WORKFLOW_RESOURCE_DENIED".equals(e.code())));
    }

    @Test void nodeUsesOnlyServerBoundApplicationAndNeverFallsBackToRawHttp() {
        var handler = new RuntimeIoNodeHandlers(json, null, raw, new RuntimeNodeValueResolver());
        handler.market = market;
        var app = new App("WORKFLOW", "wf-map");
        var ctx = new RuntimeNodeExecutionContext(null, Map.of("input", Map.of("city", "Paris"),
                "workflowId", "overridden", RuntimeTrustedExecutionContexts.IDENTITY_CONTEXT_KEY,
                WorkflowExecutionIdentity.fromAgent(null, null).forWorkflow("wf-map")), null, null, 1);
        when(market.invoke(eq(app), eq(pin), eq(Map.of("pathParams", Map.of("city", "Paris"),
                "queryParams", Map.of())), any())).thenReturn(new RuntimeMarketExecution.Receipt(200,
                Map.of("count", 2), 42, 8, 4)).thenThrow(new IllegalArgumentException("revoked"));
        var result = handler.executeHttpRequest(node, ctx);
        assertTrue(result.success(), result.answer());
        assertEquals(Map.of("statusCode", 200, "body", Map.of("count", 2)), result.metadata().get("structuredOutput"));
        assertFalse(handler.allowsAutomaticHttpRetry(node));
        assertFalse(handler.executeHttpRequest(node, ctx).success());
        assertFalse(handler.executeHttpRequest(node, new RuntimeNodeExecutionContext(null,
                Map.of("workflowId", "wf-map"), null, null, 1)).success());
        assertFalse(handler.executeHttpRequest(node, new RuntimeNodeExecutionContext(null,
                Map.of(RuntimeTrustedExecutionContexts.IDENTITY_CONTEXT_KEY,
                        WorkflowExecutionIdentity.fromAgent(8L, "demo").forWorkflow("wf-map")), null, null, 1)).success());
        verify(market, times(2)).invoke(eq(app), eq(pin), any(), any());
        verifyNoInteractions(raw);
    }
}
