package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigService;
import com.enterprise.ai.runtime.agent.RuntimeAgentService;
import com.enterprise.ai.runtime.agent.RuntimeAgentService.EvolutionAgentSummary;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.eval.RuntimeProjectEvalSettingLookup;
import com.enterprise.ai.runtime.internal.RuntimeFlowEvolutionService.EvolutionOverview;
import com.enterprise.ai.runtime.internal.RuntimeFlowEvolutionService.HotspotView;
import com.enterprise.ai.runtime.internal.RuntimeLearnedFlowService.CapabilityStep;
import com.enterprise.ai.runtime.internal.RuntimeLearnedFlowService.ChainFlowRequest;
import com.enterprise.ai.runtime.trace.RuntimeFlowEvolutionQuery;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionService.WorkflowSummary;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowReleaseValidationResult;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowReleaseValidationService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeFlowEvolutionServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void multiStepReadOnlyChainPassesReleaseValidationWithDirectAnswer() throws Exception {
        RuntimeLearnedFlowService service = new RuntimeLearnedFlowService(
                null, null, null, null, null, null, null, objectMapper);
        Map<String, Object> def1 = Map.of(
                "name", "searchSku", "title", "检索商品SKU", "projectCode", "yudao-erp",
                "parametersJson", "[{\"name\":\"keyword\",\"type\":\"string\",\"description\":\"商品关键词\"}]");
        Map<String, Object> def2 = Map.of(
                "name", "getStock", "title", "查询库存与在途", "projectCode", "yudao-erp",
                "parametersJson", "[{\"name\":\"skuId\",\"type\":\"string\",\"description\":\"SKU编码\"}]");
        GraphSpec graph = service.chainGraphSpec(List.of(
                new CapabilityStep("yudao-erp:searchSku", "检索商品SKU", true, def1),
                new CapabilityStep("yudao-erp:getStock", "查询库存与在途", true, def2)),
                "检索商品SKU → 查询库存与在途", "model-1", true);

        RuntimeWorkflowDefinitionEntity entity = new RuntimeWorkflowDefinitionEntity();
        entity.setId("wf-chain-read");
        entity.setProjectCode("yudao-erp");
        entity.setKeySlug(RuntimeLearnedFlowService.chainKeySlug("yudao-erp",
                List.of("yudao-erp:searchSku", "yudao-erp:getStock")));
        entity.setName("直达流程：多步只读");
        entity.setWorkflowKind("GENERAL");
        entity.setExecutionEngine("GRAPH_SPEC");
        entity.setGraphSpecJson(objectMapper.writeValueAsString(graph));

        RuntimeWorkflowReleaseValidationResult validation = new RuntimeWorkflowReleaseValidationService(
                mock(RuntimeControlCatalogClient.class), objectMapper).validate(entity);
        assertTrue(validation.valid(), () -> String.valueOf(validation.errors()));

        JsonNode tree = objectMapper.readTree(entity.getGraphSpecJson());
        assertEquals(5, tree.path("nodes").size());
        assertTrue(tree.path("nodes").get(4).path("config").path("directAnswer").asBoolean());
    }

    @Test
    void writeContainingChainInsertsHumanApprovalGateAndRefusesAutoEnable() throws Exception {
        RuntimeAgentService agentService = mock(RuntimeAgentService.class);
        RuntimeCapabilityCatalogClient catalog = mock(RuntimeCapabilityCatalogClient.class);
        RuntimeLearnedFlowService service = new RuntimeLearnedFlowService(
                agentService, null, null, catalog, null, null, null, objectMapper);

        Map<String, Object> readDef = Map.of(
                "name", "getStock", "title", "查实时库存", "projectCode", "yudao-erp", "sideEffect", "READ_ONLY",
                "parametersJson", "[{\"name\":\"skuId\",\"type\":\"string\"}]");
        Map<String, Object> writeDef = Map.of(
                "name", "createPo", "title", "创建采购申请单", "projectCode", "yudao-erp", "sideEffect", "WRITE",
                "parametersJson", "[{\"name\":\"qty\",\"type\":\"number\"}]");

        GraphSpec graph = service.chainGraphSpec(List.of(
                new CapabilityStep("yudao-erp:getStock", "查实时库存", true, readDef),
                new CapabilityStep("yudao-erp:createPo", "创建采购申请单", false, writeDef)),
                "低库存生成采购单", "model-1", false);

        RuntimeWorkflowDefinitionEntity entity = new RuntimeWorkflowDefinitionEntity();
        entity.setId("wf-chain-write");
        entity.setProjectCode("yudao-erp");
        entity.setKeySlug(RuntimeLearnedFlowService.chainKeySlug("yudao-erp",
                List.of("yudao-erp:getStock", "yudao-erp:createPo")));
        entity.setName("审批流程草稿：低库存生成采购单");
        entity.setWorkflowKind("GENERAL");
        entity.setExecutionEngine("GRAPH_SPEC");
        entity.setGraphSpecJson(objectMapper.writeValueAsString(graph));

        RuntimeWorkflowReleaseValidationResult validation = new RuntimeWorkflowReleaseValidationService(
                mock(RuntimeControlCatalogClient.class), objectMapper).validate(entity);
        assertTrue(validation.valid(), () -> String.valueOf(validation.errors()));

        JsonNode tree = objectMapper.readTree(entity.getGraphSpecJson());
        boolean hasApproval = false;
        for (JsonNode n : tree.path("nodes")) {
            if ("HUMAN_APPROVAL".equals(n.path("type").asText())) hasApproval = true;
        }
        assertTrue(hasApproval);

        RuntimeAgentView agent = mock(RuntimeAgentView.class);
        when(agent.id()).thenReturn("agent-1");
        when(agent.projectId()).thenReturn(1L);
        when(agent.projectCode()).thenReturn("yudao-erp");
        when(agentService.findById("agent-1")).thenReturn(Optional.of(agent));
        when(catalog.getToolDefinition("yudao-erp:getStock")).thenReturn(readDef);
        when(catalog.getToolDefinition("yudao-erp:createPo")).thenReturn(writeDef);

        assertThrows(IllegalArgumentException.class, () -> service.enableChain("agent-1",
                new ChainFlowRequest(List.of("yudao-erp:getStock", "yudao-erp:createPo"), null, null, "admin")));
    }

    @Test
    void overviewClustersBatchedSpansCachesResultAndInvalidatesOnRefreshOrMutation() {
        RuntimeFlowEvolutionQuery query = mock(RuntimeFlowEvolutionQuery.class);
        RuntimeAgentService agentService = mock(RuntimeAgentService.class);
        RuntimeAgentConfigService configService = mock(RuntimeAgentConfigService.class);
        RuntimeCapabilityCatalogClient catalog = mock(RuntimeCapabilityCatalogClient.class);
        RuntimeLearnedFlowService learned = mock(RuntimeLearnedFlowService.class);
        RuntimeProjectEvalSettingLookup evalLookup = mock(RuntimeProjectEvalSettingLookup.class);

        when(agentService.listEvolutionAgents(null)).thenReturn(List.of(
                new EvolutionAgentSummary("agent-1", 1L, "yudao-erp", "ERP助手", 10L)));
        when(configService.listWorkflowToolStatesByConfigVersions(anyCollection())).thenReturn(List.of());
        when(learned.findWorkflowSummariesByKeySlugs(anyCollection())).thenReturn(List.of());
        when(learned.findWorkflowSummariesByIds(anyCollection())).thenReturn(List.of(
                new WorkflowSummary("wf-1", 1L, "daily-ship", "今日待发货汇总", "ACTIVE")));
        when(learned.supportsLosslessMapping(any())).thenReturn(true);
        when(evalLookup.autoEnableProjects()).thenReturn(List.of("yudao-erp"));
        when(evalLookup.updateAutoEnableReadonlyFlows("yudao-erp", false, "admin")).thenReturn(false);

        when(catalog.getToolDefinition("yudao-erp:searchSku")).thenReturn(Map.of("title", "查商品SKU", "name", "searchSku"));
        when(catalog.getToolDefinition("yudao-erp:getStock")).thenReturn(Map.of("title", "查库存余量", "name", "getStock"));

        LocalDateTime now = LocalDateTime.now().minusHours(2);
        List<Map<String, Object>> runs = List.of(
                runRow("t-1", "COMPLETED", "yudao-erp", "agent-1", "ERP助手", 7200, 2400, 0, "查A102库存", null, null, now),
                runRow("t-2", "COMPLETED", "yudao-erp", "agent-1", "ERP助手", 7600, 2600, 0, "A102还有多少货", null, null, now),
                runRow("t-3", "COMPLETED", "yudao-erp", "agent-1", "ERP助手", 520, 120, 1, "今日待发货汇总", null, null, now),
                runRow("t-4", "FAILED", "yudao-erp", "agent-1", "ERP助手", 3800, 900, 0, "查19900000001退款", "BAD_PARAM", "订单号格式无效", now)
        );
        List<Map<String, Object>> allSpans = List.of(
                capRow(1L, "t-1", "agent-1", "ERP助手", "yudao-erp", "searchSku", "SUCCESS",
                        "{\"sourceKind\":\"CAPABILITY\",\"sourceRef\":\"yudao-erp:searchSku\",\"readOnly\":true}", now),
                capRow(2L, "t-1", "agent-1", "ERP助手", "yudao-erp", "getStock", "SUCCESS",
                        "{\"sourceKind\":\"CAPABILITY\",\"sourceRef\":\"yudao-erp:getStock\",\"readOnly\":true}", now),
                capRow(3L, "t-2", "agent-1", "ERP助手", "yudao-erp", "searchSku", "SUCCESS",
                        "{\"sourceKind\":\"CAPABILITY\",\"sourceRef\":\"yudao-erp:searchSku\",\"readOnly\":true}", now),
                capRow(4L, "t-2", "agent-1", "ERP助手", "yudao-erp", "getStock", "SUCCESS",
                        "{\"sourceKind\":\"CAPABILITY\",\"sourceRef\":\"yudao-erp:getStock\",\"readOnly\":true}", now),
                wfRow(5L, "t-3", "agent-1", "ERP助手", "yudao-erp", "wf-1", "daily_ship_flow", now)
        );

        when(query.findEvolutionEmbedRuns(eq(null), any(), anyInt())).thenReturn(runs);
        when(query.findEvolutionSpansByTraceIds(anyCollection())).thenReturn(allSpans);

        RuntimeFlowEvolutionService evolutionService = new RuntimeFlowEvolutionService(
                query, agentService, configService, catalog, learned, evalLookup, objectMapper);
        EvolutionOverview overview = evolutionService.overview(null, 30);

        assertEquals(4, overview.totalConversations());
        assertEquals(1, overview.directRuns());
        assertEquals(2, overview.reasoningRuns());
        assertEquals(1, overview.failedRuns());
        assertEquals(33, overview.coverageRate());
        assertTrue(overview.speedupFactor() > 10.0);
        assertEquals(3, overview.hotspots().size());
        assertTrue(overview.projects().get(0).autoEnableReadonlyFlows());

        HotspotView chainHot = overview.hotspots().stream()
                .filter(h -> "REASONING_HOT".equals(h.category())).findFirst().orElseThrow();
        assertEquals(List.of("yudao-erp:searchSku", "yudao-erp:getStock"), chainHot.sourceRefs());
        assertEquals(2, chainHot.runCount());
        assertTrue(chainHot.canAutoCrystallize());
        assertEquals(12, chainHot.timeBuckets().size());

        HotspotView wfHot = overview.hotspots().stream()
                .filter(h -> "DIRECT_COOL".equals(h.category())).findFirst().orElseThrow();
        assertEquals("wf-1", wfHot.workflowId());
        assertEquals("今日待发货汇总", wfHot.title());

        HotspotView errHot = overview.hotspots().stream()
                .filter(h -> "ERROR_HOT".equals(h.category())).findFirst().orElseThrow();
        assertEquals("t-4", errHot.sampleTraceIds().get(0));
        assertFalse(errHot.canAutoCrystallize());

        // Second call within TTL hits memory cache (still 1 DB call).
        evolutionService.overview(null, 30, false);
        verify(query, times(1)).findEvolutionEmbedRuns(eq(null), any(), anyInt());

        // Explicit forceRefresh bypasses cache.
        evolutionService.overview(null, 30, true);
        verify(query, times(2)).findEvolutionEmbedRuns(eq(null), any(), anyInt());

        // Mutation invalidates cache.
        evolutionService.updateAutoEnable("yudao-erp", false, "admin");
        evolutionService.overview(null, 30, false);
        verify(query, times(3)).findEvolutionEmbedRuns(eq(null), any(), anyInt());
    }

    private static Map<String, Object> runRow(String traceId, String status, String projectCode, String agentId,
                                              String agentName, long latency, long tokens, int wfCalls,
                                              String input, String errCode, String errMsg, LocalDateTime at) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("traceId", traceId);
        m.put("status", status);
        m.put("projectCode", projectCode);
        m.put("agentId", agentId);
        m.put("agentName", agentName);
        m.put("latencyMs", latency);
        m.put("tokenCost", tokens);
        m.put("workflowCallCount", wfCalls);
        m.put("inputSummary", input);
        m.put("errorCode", errCode);
        m.put("errorMessage", errMsg);
        m.put("startedAt", at);
        m.put("actorId", "u1");
        return m;
    }

    private static Map<String, Object> capRow(long rowId, String traceId, String agentId, String agentName,
                                              String projectCode, String toolName, String spanStatus,
                                              String outputSummary, LocalDateTime at) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("spanRowId", rowId);
        m.put("traceId", traceId);
        m.put("spanType", "PROJECT_CAPABILITY");
        m.put("agentId", agentId);
        m.put("agentName", agentName);
        m.put("projectCode", projectCode);
        m.put("toolName", toolName);
        m.put("spanStatus", spanStatus);
        m.put("outputSummary", outputSummary);
        m.put("startedAt", at);
        return m;
    }

    private static Map<String, Object> wfRow(long rowId, String traceId, String agentId, String agentName,
                                             String projectCode, String workflowId, String toolName, LocalDateTime at) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("spanRowId", rowId);
        m.put("traceId", traceId);
        m.put("spanType", "WORKFLOW_TOOL");
        m.put("agentId", agentId);
        m.put("agentName", agentName);
        m.put("projectCode", projectCode);
        m.put("nodeId", workflowId);
        m.put("toolName", toolName);
        m.put("spanStatus", "SUCCESS");
        m.put("spanLatencyMs", 520L);
        m.put("startedAt", at);
        return m;
    }
}
