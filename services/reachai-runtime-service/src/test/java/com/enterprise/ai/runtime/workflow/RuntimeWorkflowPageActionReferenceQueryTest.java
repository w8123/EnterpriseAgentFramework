package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.runtime.agent.RuntimeAgentPublishedWorkflowToolQuery;
import com.enterprise.ai.runtime.agent.RuntimeAgentPublishedWorkflowToolQuery.Binding;
import com.enterprise.ai.runtime.internal.RuntimePageWorkbenchPublishedQueryService;
import com.enterprise.ai.runtime.runops.RuntimeWorkflowRunMetricsQuery;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimeWorkflowPageActionReferenceQueryTest {

    @Test
    void findsDraftAndPublishedPageActionNodesAndJoinsPublishedAgentBindings() {
        RuntimeWorkflowDefinitionMapper workflowMapper = mock(RuntimeWorkflowDefinitionMapper.class);
        RuntimeWorkflowVersionMapper versionMapper = mock(RuntimeWorkflowVersionMapper.class);
        RuntimeWorkflowResourceBindingService bindingService = mock(RuntimeWorkflowResourceBindingService.class);
        RuntimeAgentPublishedWorkflowToolQuery agentTools = mock(RuntimeAgentPublishedWorkflowToolQuery.class);

        RuntimeWorkflowDefinitionEntity workflow = new RuntimeWorkflowDefinitionEntity();
        workflow.setId("wf-orders");
        workflow.setKeySlug("orders-flow");
        workflow.setName("订单跟进流程");
        workflow.setProjectCode("shop");
        workflow.setStatus("ACTIVE");
        workflow.setGraphSpecJson("""
                {
                  "nodes": [
                    {
                      "id": "node_draft",
                      "name": "填充筛选条件",
                      "type": "PAGE_ACTION",
                      "config": { "pageKey": "shop.order", "actionKey": "applyFilter" }
                    },
                    {
                      "id": "node_other",
                      "name": "其他动作",
                      "type": "PAGE_ACTION",
                      "config": { "pageKey": "shop.order", "actionKey": "reset" }
                    }
                  ]
                }
                """);

        RuntimeWorkflowVersionEntity published = new RuntimeWorkflowVersionEntity();
        published.setId(42L);
        published.setWorkflowId("wf-orders");
        published.setVersion("v1.2");
        published.setStatus("ACTIVE");
        published.setGraphSpecSnapshotJson("""
                {
                  "nodes": [
                    {
                      "id": "node_pub",
                      "name": "线上填充筛选",
                      "type": "PAGE_ACTION",
                      "config": { "projectCode": "shop", "pageKey": "shop.order", "actionKey": "applyFilter" }
                    }
                  ]
                }
                """);

        when(workflowMapper.selectList(any())).thenReturn(List.of(workflow));
        when(bindingService.find("shop", RuntimeWorkflowResourceBindingService.RESOURCE_PAGE, "shop.order"))
                .thenReturn(List.of());
        when(versionMapper.selectList(any())).thenReturn(List.of(published));
        when(agentTools.findPublishedBinding("wf-orders", 42L)).thenReturn(Optional.of(
                new Binding("agent-1", "shop-assistant", "商城助手", 19L, 3, "m-1", "wf_orders", "READ", null)));

        RuntimeWorkflowPageActionReferenceQuery query = new RuntimeWorkflowPageActionReferenceQuery(
                workflowMapper, versionMapper, bindingService, new ObjectMapper());
        RuntimePageWorkbenchPublishedQueryService service = new RuntimePageWorkbenchPublishedQueryService(
                mock(RuntimePublishedPageWorkflowQuery.class),
                agentTools,
                mock(RuntimeWorkflowRunMetricsQuery.class),
                query);

        var hits = service.listActionReferences("shop", "shop.order", "applyFilter");

        assertEquals(2, hits.size());
        assertEquals("PUBLISHED", hits.get(0).graphSource());
        assertEquals(42L, hits.get(0).workflowVersionId());
        assertEquals("node_pub", hits.get(0).nodeId());
        assertEquals("商城助手", hits.get(0).agentName());

        assertEquals("DRAFT", hits.get(1).graphSource());
        assertNull(hits.get(1).workflowVersionId());
        assertEquals("node_draft", hits.get(1).nodeId());
        assertNull(hits.get(1).agentName());

        published.setSnapshotJson("{\"graphSpec\":{\"nodes\":[]}}");
        published.setGraphSpecSnapshotJson(null);
        assertThrows(IllegalStateException.class, () -> service.listActionReferences("shop", "shop.order", "applyFilter"));
        published.setGraphSpecSnapshotJson("{broken");
        assertThrows(IllegalStateException.class, () -> service.listActionReferences("shop", "shop.order", "applyFilter"));
    }
}
