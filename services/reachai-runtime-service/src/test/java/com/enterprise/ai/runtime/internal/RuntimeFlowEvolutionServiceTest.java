package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigService;
import com.enterprise.ai.runtime.agent.RuntimeAgentService;
import com.enterprise.ai.runtime.agent.RuntimeAgentService.EvolutionAgentSummary;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigService.WorkflowToolAttachmentState;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.eval.RuntimeProjectEvalSettingLookup;
import com.enterprise.ai.runtime.internal.RuntimeFlowEvolutionService.EvolutionOverview;
import com.enterprise.ai.runtime.internal.RuntimeFlowEvolutionService.HotspotView;
import com.enterprise.ai.runtime.internal.RuntimeFlowEvolutionService.CrystallizeRequest;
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
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeFlowEvolutionServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void multiStepReadOnlyChainPassesReleaseValidationWithDirectAnswer() throws Exception {
        Map<String, Object> def1 = Map.of(
                "name", "searchSku", "title", "检索商品SKU", "projectCode", "yudao-erp",
                "parametersJson", "[{\"name\":\"keyword\",\"type\":\"string\",\"description\":\"商品关键词\"}]");
        Map<String, Object> def2 = Map.of(
                "name", "getStock", "title", "查询库存与在途", "projectCode", "yudao-erp",
                "parametersJson", "[]");
        GraphSpec graph = new LearnedFlowTemplate(objectMapper).build(List.of(
                new CapabilityStep("yudao-erp:searchSku", "检索商品SKU", true, def1),
                new CapabilityStep("yudao-erp:getStock", "查询库存与在途", true, def2)),
                "model-1");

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
                mock(RuntimeControlCatalogClient.class), objectMapper,
                new com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityRegistry(),
                org.mockito.Mockito.mock(com.enterprise.ai.runtime.workflow.RuntimeWorkflowResourceBindingService.class)).validate(entity);
        assertTrue(validation.valid(), () -> String.valueOf(validation.errors()));

        JsonNode tree = objectMapper.readTree(entity.getGraphSpecJson());
        assertEquals(5, tree.path("nodes").size());
        assertTrue(tree.path("nodes").get(4).path("config").path("directAnswer").asBoolean());
    }

    @Test
    void writeContainingChainInsertsHumanApprovalGate() throws Exception {
        RuntimeAgentService agentService = mock(RuntimeAgentService.class);
        RuntimeCapabilityCatalogClient catalog = mock(RuntimeCapabilityCatalogClient.class);
        RuntimeLearnedFlowService service = new RuntimeLearnedFlowService(
                agentService, null, null, catalog, null, null, null, objectMapper, null);

        Map<String, Object> readDef = Map.of(
                "name", "getStock", "title", "查实时库存", "projectCode", "yudao-erp", "sideEffect", "READ_ONLY",
                "parametersJson", "[{\"name\":\"skuId\",\"type\":\"string\"}]");
        Map<String, Object> writeDef = Map.of(
                "name", "createPo", "title", "创建采购申请单", "projectCode", "yudao-erp", "sideEffect", "WRITE",
                "parametersJson", "[]");

        GraphSpec graph = new LearnedFlowTemplate(objectMapper).build(List.of(
                new CapabilityStep("yudao-erp:getStock", "查实时库存", true, readDef),
                new CapabilityStep("yudao-erp:createPo", "创建采购申请单", false, writeDef)),
                "model-1");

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
                mock(RuntimeControlCatalogClient.class), objectMapper,
                new com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityRegistry(),
                org.mockito.Mockito.mock(com.enterprise.ai.runtime.workflow.RuntimeWorkflowResourceBindingService.class)).validate(entity);
        assertTrue(validation.valid(), () -> String.valueOf(validation.errors()));

        JsonNode tree = objectMapper.readTree(entity.getGraphSpecJson());
        boolean hasApproval = false;
        for (JsonNode n : tree.path("nodes")) {
            if ("HUMAN_APPROVAL".equals(n.path("type").asText())) hasApproval = true;
        }
        assertTrue(hasApproval);

        var assessment = service.assessChain(List.of("yudao-erp:getStock", "yudao-erp:createPo"),
                Map.of("yudao-erp:getStock", readDef, "yudao-erp:createPo", writeDef));
        assertTrue(assessment.canDraft());
    }

    @Test
    void overviewUsesOneScopeForRunsAgentsDailyTotalsAndCache() {
        var query = mock(RuntimeFlowEvolutionQuery.class);
        var agents = mock(RuntimeAgentService.class);
        var service = new RuntimeFlowEvolutionService(query, agents, mock(RuntimeAgentConfigService.class),
                mock(RuntimeCapabilityCatalogClient.class), mock(RuntimeLearnedFlowService.class),
                mock(RuntimeProjectEvalSettingLookup.class), objectMapper);
        var scope = List.of("crm", "erp");
        var now = LocalDateTime.now().minusHours(1);
        when(query.findEvolutionEmbedRuns(eq(scope), any(), eq(3001))).thenReturn(List.of(
                runRow("one", "COMPLETED", "crm", "a", "CRM", 20, 0, 1, "", null, null, now),
                runRow("two", "COMPLETED", "erp", "b", "ERP", 40, 0, 0, "", null, null, now)));
        var report = service.overviewForProjects(List.of("erp", "crm", "erp"), 7, false);
        assertEquals(2, report.totalConversations());
        assertEquals(0, report.directRuns());
        assertEquals(1, report.reasoningRuns());
        assertEquals(2, report.dailyTrend().get(0).totalRuns());
        assertEquals(2, report.projects().size());
        org.junit.jupiter.api.Assertions.assertNull(report.estimatedSavedRounds());
        org.junit.jupiter.api.Assertions.assertNull(report.estimatedSavedTokens());
        assertEquals(report, service.overviewForProjects(scope, 7, false));
        verify(query).findEvolutionEmbedRuns(eq(scope), any(), eq(3001));
        verify(agents).listEvolutionAgents(scope);
        assertEquals(0, service.overviewForProjects(null, 7, false).totalConversations());
        assertEquals(0, service.overviewForProjects(java.util.List.of("crm"), 7, false).totalConversations());
        assertThrows(IllegalArgumentException.class, () -> service.overviewForProjects(List.of(), 7, false));
    }

    @Test
    void ordinaryWorkflowsAndMissingReceiptsCannotCreateDirectRunsOrCoolHotspots() {
        var query = mock(RuntimeFlowEvolutionQuery.class);
        var service = new RuntimeFlowEvolutionService(query, mock(RuntimeAgentService.class),
                mock(RuntimeAgentConfigService.class), mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeLearnedFlowService.class), mock(RuntimeProjectEvalSettingLookup.class), objectMapper);
        var now = LocalDateTime.now().minusMinutes(5);
        var runs = List.of(
                runRow("old", "COMPLETED", "crm", "a", "CRM", 20, 5, 1, "", null, null, now),
                runRow("approval", "COMPLETED", "crm", "a", "CRM", 60, 10, 1, "", null, null, now),
                runRow("invalid", "COMPLETED", "crm", "a", "CRM", 40, 8, 1, "", null, null, now),
                runRow("waiting", "WAITING_USER", "crm", "a", "CRM", 50, 2, 1, "", null, null, now),
                runRow("chat", "COMPLETED", "crm", "a", "CRM", 90, 15, 0, "", null, null, now));
        runs.get(1).put("directFlowDelivered", false);
        runs.get(2).put("directFlowDelivered", "true");
        runs.get(3).put("directFlowDelivered", true);
        runs.get(4).put("directFlowDelivered", true);
        when(query.findEvolutionEmbedRuns(eq(List.of("crm")), any(), anyInt())).thenReturn(runs);
        when(query.findEvolutionSpansByTraceIds(anyCollection())).thenReturn(List.of(
                wfRow(1, "old", "a", "CRM", "crm", "wf", "lookup", now),
                wfRow(2, "approval", "a", "CRM", "crm", "wf", "lookup", now),
                wfRow(3, "invalid", "a", "CRM", "crm", "wf", "lookup", now),
                wfRow(4, "waiting", "a", "CRM", "crm", "wf", "lookup", now),
                wfRow(5, "chat", "a", "CRM", "outside", "wf", "lookup", now)));
        var report = service.overviewForProjects(java.util.List.of("crm"), 7, false);
        assertEquals(5, report.totalConversations());
        assertEquals(0, report.directRuns());
        assertEquals(0, report.activeDirectFlowCount());
        assertEquals(0, report.coverageRate());
        assertEquals(3, report.reasoningRuns());
        assertEquals(40, report.reasoningAvgLatencyMs());
        assertEquals(0, report.dailyTrend().get(0).directRuns());
        assertEquals(3, report.dailyTrend().get(0).reasoningRuns());
        org.junit.jupiter.api.Assertions.assertNull(report.estimatedSavedTokens());
        assertTrue(report.hotspots().isEmpty());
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
                new EvolutionAgentSummary("agent-1", 1L, "yudao-erp", "ERP助手", 10L, true)));
        when(configService.listWorkflowToolStatesByConfigVersions(anyCollection())).thenReturn(List.of(
                new WorkflowToolAttachmentState("agent-1", "wf-1", true, 10L, false, 10L)));
        when(learned.findWorkflowSummariesByKeySlugs(anyCollection())).thenReturn(List.of());
        when(learned.findWorkflowSummariesByIds(anyCollection())).thenReturn(List.of(
                new WorkflowSummary("wf-1", 1L, "daily-ship", "今日待发货汇总", "ACTIVE", null, List.of())));
        when(learned.assessChain(any(), any())).thenReturn(new RuntimeLearnedFlowService.ChainAssessment(true, null));
        when(evalLookup.autoDraftProjects()).thenReturn(List.of("yudao-erp"));
        when(evalLookup.updateAutoDraftReadonlyFlows("yudao-erp", false, "admin")).thenReturn(false);

        when(catalog.listProjectTools(1L)).thenReturn(List.of(method("yudao-erp", "searchSku", true),
                method("yudao-erp", "getStock", true)));

        LocalDateTime now = LocalDateTime.now().minusHours(2);
        List<Map<String, Object>> runs = List.of(
                runRow("t-1", "COMPLETED", "yudao-erp", "agent-1", "ERP助手", 7200, 2400, 0, "查A102库存", null, null, now),
                runRow("t-2", "COMPLETED", "yudao-erp", "agent-1", "ERP助手", 7600, 2600, 0, "A102还有多少货", null, null, now),
                runRow("t-3", "COMPLETED", "yudao-erp", "agent-1", "ERP助手", 520, 120, 1, "今日待发货汇总", null, null, now),
                runRow("t-4", "FAILED", "yudao-erp", "agent-1", "ERP助手", 3800, 900, 0, "查19900000001退款", "BAD_PARAM", "订单号格式无效", now)
        );
        List<Map<String, Object>> allSpans = List.of(
                capRow(1L, "t-1", "agent-1", "ERP助手", "yudao-erp", "searchSku", "SUCCESS",
                        "{\"sourceKind\":\"CAPABILITY\",\"approvalPending\":false,\"sourceRef\":\"yudao-erp:searchSku\",\"readOnly\":true}", now),
                capRow(2L, "t-1", "agent-1", "ERP助手", "yudao-erp", "getStock", "SUCCESS",
                        "{\"sourceKind\":\"CAPABILITY\",\"approvalPending\":false,\"sourceRef\":\"yudao-erp:getStock\",\"readOnly\":true}", now),
                capRow(3L, "t-2", "agent-1", "ERP助手", "yudao-erp", "searchSku", "SUCCESS",
                        "{\"sourceKind\":\"CAPABILITY\",\"approvalPending\":false,\"sourceRef\":\"yudao-erp:searchSku\",\"readOnly\":true}", now),
                capRow(4L, "t-2", "agent-1", "ERP助手", "yudao-erp", "getStock", "SUCCESS",
                        "{\"sourceKind\":\"CAPABILITY\",\"approvalPending\":false,\"sourceRef\":\"yudao-erp:getStock\",\"readOnly\":true}", now),
                wfRow(5L, "t-3", "agent-1", "ERP助手", "yudao-erp", "wf-1", "daily_ship_flow", now)
        );

        runs.get(0).put("modelCalls", 5);
        runs.get(1).put("modelCalls", 3);
        runs.get(2).put("modelCalls", 1);
        runs.get(2).put("agentConfigVersionId", 10L);
        runs.get(2).put("directFlowDelivered", true);
        when(query.findEvolutionEmbedRuns(eq(null), any(), anyInt())).thenReturn(runs);
        when(query.findEvolutionSpansByTraceIds(anyCollection())).thenReturn(allSpans);

        RuntimeFlowEvolutionService evolutionService = new RuntimeFlowEvolutionService(
                query, agentService, configService, catalog, learned, evalLookup, objectMapper);
        EvolutionOverview overview = evolutionService.overviewForProjects(null, 30, false);

        assertEquals(4, overview.totalConversations());
        assertEquals(1, overview.directRuns());
        assertEquals(2, overview.reasoningRuns());
        assertEquals(1, overview.failedRuns());
        assertEquals(33, overview.coverageRate());
        // The shipping workflow is unrelated to the inventory query.
        assertNull(overview.estimatedSavedRounds());
        assertNull(overview.estimatedSavedTokens());
        assertNull(overview.speedupFactor());
        assertEquals(3, overview.hotspots().size());
        assertTrue(overview.projects().get(0).autoDraftReadonlyFlows());

        HotspotView chainHot = overview.hotspots().stream()
                .filter(h -> "REASONING_HOT".equals(h.category())).findFirst().orElseThrow();
        assertEquals(List.of("yudao-erp:searchSku", "yudao-erp:getStock"), chainHot.sourceRefs());
        assertEquals(2, chainHot.runCount());
        assertTrue(chainHot.canDraft());

        HotspotView wfHot = overview.hotspots().stream()
                .filter(h -> "DIRECT_COOL".equals(h.category())).findFirst().orElseThrow();
        assertEquals("wf-1", wfHot.workflowId());
        assertEquals("今日待发货汇总", wfHot.title());

        HotspotView errHot = overview.hotspots().stream()
                .filter(h -> "ERROR_HOT".equals(h.category())).findFirst().orElseThrow();
        assertEquals("t-4", errHot.sampleTraceIds().get(0));
        assertFalse(errHot.canDraft());

        // Second call within TTL hits memory cache (still 1 DB call).
        evolutionService.overviewForProjects(null, 30, false);
        verify(query, times(1)).findEvolutionEmbedRuns(eq(null), any(), anyInt());

        // Explicit forceRefresh bypasses cache.
        evolutionService.overviewForProjects(null, 30, true);
        verify(query, times(2)).findEvolutionEmbedRuns(eq(null), any(), anyInt());

        // Mutation invalidates cache.
        evolutionService.updateAutoDraft("yudao-erp", false, "admin");
        evolutionService.overviewForProjects(null, 30, false);
        verify(query, times(3)).findEvolutionEmbedRuns(eq(null), any(), anyInt());
    }

    @Test void sopSuggestionsRequireMatchingAuthorizedRunsAndDeduplicateObservationsByTraceAndVersion() {
        var query = mock(RuntimeFlowEvolutionQuery.class);
        var service = new RuntimeFlowEvolutionService(query, mock(RuntimeAgentService.class),
                mock(RuntimeAgentConfigService.class), mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeLearnedFlowService.class), mock(RuntimeProjectEvalSettingLookup.class), objectMapper);
        var now = LocalDateTime.now();
        when(query.findEvolutionEmbedRuns(eq(List.of("crm")), any(), anyInt())).thenReturn(List.of(
                runRow("latest", "COMPLETED", "crm", "a", "CRM", 20, 0, 1, "private", null, null, now),
                runRow("previous", "FAILED", "crm", "a", "CRM", 50, 0, 1, "private", null, null, now),
                runRow("waiting", "WAITING_USER", "crm", "a", "CRM", 50, 0, 1, "private", null, null, now)));
        String review = """
                {"workflowId":"wf-1","workflowVersionId":7,"toolName":"report","decisions":[
                  {"nodeId":"n3","action":"RETRY","accepted":true},
                  {"nodeId":"n3","action":"RETRY","accepted":true},
                  {"nodeId":"n4","action":"SKIP","accepted":false},
                  {"nodeId":"n5","action":"UNKNOWN","accepted":true}],"suggestions":["private"]}
                """;
        when(query.findEvolutionSpansByTraceIds(anyCollection())).thenReturn(List.of(
                sopRow("previous", "crm", "a", review), sopRow("latest", "crm", "a", review),
                sopRow("previous", "crm", "a", review), sopRow("waiting", "crm", "a", review),
                sopRow("previous", "crm", "a", review.replace("7,", "8,")),
                sopRow("previous", "crm", "a", review + "{}"), sopRow("previous", "crm", "a", "malformed"),
                sopRow("latest", "erp", "a", review), sopRow("latest", "crm", "b", review),
                sopRow("unknown", "crm", "a", review)));
        var results = service.overviewForProjects(java.util.List.of("crm"), 7, false).sopSuggestions();
        assertEquals(2, results.size());
        assertEquals(2, results.get(0).count());
        assertEquals(7L, results.get(0).workflowVersionId());
        assertEquals("RETRY", results.get(0).action());
        assertEquals("n3", results.get(0).nodeId());
        assertEquals("latest", results.get(0).traceId());
        assertEquals(1, results.get(1).count());
        assertEquals(8L, results.get(1).workflowVersionId());
        var json = objectMapper.valueToTree(results.get(0));
        assertTrue(json.path("id").asText().matches("[0-9a-f]{64}"));
        assertEquals(json.path("evidenceId"), json.path("id"));
        assertNotEquals(results.get(0).id(), results.get(1).id());
        assertFalse(results.toString().contains("private"));
        assertTrue(service.overviewForProjects(java.util.List.of("other"), 7, false).sopSuggestions().isEmpty());
        var samples = service.sopSamples("crm", new RuntimeFlowEvolutionService.SopSelection(
                "a", "wf-1", "report", "n3", "RETRY", 7, 8, 7));
        assertEquals(3, samples.size());
        assertTrue(samples.stream().allMatch(RuntimeFlowEvolutionService.SopSample::changed));
        assertFalse(samples.toString().contains("private"));
        assertEquals(2, samples.stream().filter(sample -> sample.workflowVersionId() == 7).count());
        assertTrue(service.sopSamples("crm", new RuntimeFlowEvolutionService.SopSelection(
                "a", "wf-1", "report", "n4", "SKIP", 7, 7, 7)).stream()
                .noneMatch(RuntimeFlowEvolutionService.SopSample::changed));
    }

    private static Map<String,Object> method(String project, String name, boolean readOnly) {
        return Map.of("projectCode", project, "name", name, "title", name, "qualifiedName", project + ":" + name,
                "assetType", "BUSINESS_METHOD", "status", "ACTIVE", "inputSchema", "[]",
                "contractHash", "contract-" + name, "sideEffect", readOnly ? "READ_ONLY" : "WRITE");
    }

    private class Fixture {
        final RuntimeFlowEvolutionQuery query = mock(RuntimeFlowEvolutionQuery.class);
        final RuntimeAgentService agents = mock(RuntimeAgentService.class);
        final RuntimeAgentConfigService configs = mock(RuntimeAgentConfigService.class);
        final RuntimeCapabilityCatalogClient catalog = mock(RuntimeCapabilityCatalogClient.class);
        final RuntimeLearnedFlowService learned = mock(RuntimeLearnedFlowService.class);
        final RuntimeFlowEvolutionService service = new RuntimeFlowEvolutionService(query, agents, configs, catalog,
                learned, mock(RuntimeProjectEvalSettingLookup.class), objectMapper);
        final LocalDateTime now = LocalDateTime.now().minusMinutes(5);
        final List<Map<String,Object>> runs = new ArrayList<>();
        final List<Map<String,Object>> spans = new ArrayList<>();
        final List<Map<String,Object>> methods = new ArrayList<>();

        Fixture() {
            when(query.findEvolutionEmbedRuns(any(), any(), anyInt())).thenReturn(runs);
            when(query.findEvolutionSpansByTraceIds(anyCollection())).thenReturn(spans);
            when(agents.listEvolutionAgents(any())).thenReturn(List.of(new EvolutionAgentSummary("a", 1L, "erp", "助理", 9L, true)));
            when(catalog.listProjectTools(1L)).thenReturn(methods);
            when(learned.assessChain(any(), any())).thenAnswer(call ->
                    new RuntimeLearnedFlowService(null, null, null, null, null, null, null, objectMapper, null)
                            .assessChain(call.getArgument(0), call.getArgument(1)));
        }

        void chain(String trace, String... names) {
            var run = runRow(trace, "COMPLETED", "erp", "a", "助理", 8000, 100, 0, "private", null, null, now);
            run.put("modelCalls", 2);
            runs.add(run);
            for (String name : names) {
                boolean read = !name.startsWith("write");
                methods.add(method("erp", name, read));
                spans.add(capRow(spans.size() + 1, trace, "a", "助理", "erp", name, "SUCCESS",
                        "{\"sourceKind\":\"CAPABILITY\",\"approvalPending\":false,\"sourceRef\":\"erp:" + name + "\",\"readOnly\":" + read + "}", now));
            }
        }

        void bind(boolean enabled, boolean policy, Long version) {
            when(configs.listWorkflowToolStatesByConfigVersions(anyCollection())).thenReturn(
                    List.of(new WorkflowToolAttachmentState("a", "wf", enabled, version, policy, 9L),
                            new WorkflowToolAttachmentState("a", "wf", true, 11L, false, 8L)));
            var summary = new WorkflowSummary("wf", 1L, RuntimeLearnedFlowService.chainKeySlug("erp", List.of("erp:orders")),
                    "已发布订单查询", "ACTIVE", "revision", List.of("erp:orders"));
            when(learned.findWorkflowSummariesByIds(anyCollection())).thenReturn(List.of(summary));
            when(learned.findWorkflowSummariesByKeySlugs(anyCollection())).thenReturn(List.of(summary));
        }

        void direct(String trace, long version, long latency) {
            var run = runRow(trace, "COMPLETED", "erp", "a", "助理", latency, 300, 1, "", null, null, now);
            run.put("directFlowDelivered", true);
            run.put("modelCalls", 3);
            runs.add(run);
            var span = wfRow(spans.size() + 1, trace, "a", "助理", "erp", "wf", "orders", now);
            run.put("agentConfigVersionId", version == 12L ? 9L : 8L);
            spans.add(span);
        }

        EvolutionOverview report() { return service.overviewForProjects(java.util.List.of("erp"), 7, true); }
    }

    private static HotspotView item(EvolutionOverview report, String trace) {
        return report.hotspots().stream().filter(row -> row.sampleTraceIds().contains(trace)).findFirst().orElseThrow();
    }

    @Test void preservesOrderRepeatedCallsAndWriteSuffixWithoutCrowdingOutOtherCategories() {
        var f = new Fixture();
        for (int i = 0; i < 28; i++) f.chain("read-" + i, "lookup" + i);
        f.chain("retry", "inventory", "inventory");
        f.chain("long", "a", "b", "c", "d", "writeOrder");
        f.chain("short", "a", "b", "c", "d");
        f.chain("write", "writeOrder");
        f.runs.add(runRow("failed", "FAILED", "erp", "a", "助理", 22, 10, 0,
                "private", "BAD_PARAM", "private", f.now));
        f.bind(true, false, 12L);
        f.direct("success", 12L, 9000);
        java.util.Collections.reverse(f.spans);
        var report = f.report();
        assertEquals(30, report.readOnlyCount());
        assertEquals(2, report.writeCount());
        assertEquals(1, report.errorHotspotCount());
        assertEquals(1, report.activeDirectFlowCount());
        assertEquals(34, report.hotspots().size());
        assertFalse(report.toString().contains("private"));
        var repeated = item(report, "retry");
        assertEquals(List.of("erp:inventory", "erp:inventory"), repeated.sourceRefs());
        assertFalse(repeated.canDraft());
        var full = item(report, "long");
        assertEquals(List.of("erp:a", "erp:b", "erp:c", "erp:d", "erp:writeOrder"), full.sourceRefs());
        assertEquals(5, full.nodes().size());
        assertEquals("WRITE_CHAIN", full.category());
        assertFalse(full.canDraft());
        assertNotEquals(item(report, "short").id(), full.id());
        assertTrue(item(report, "write").canDraft());
        assertTrue(item(report, "short").canDraft());
        assertEquals(22L, item(report, "failed").avgLatencyMs());
    }

    @Test void actualDeliveryIsPinnedAndSlowerResultsKeepNegativeSavings() {
        var f = new Fixture();
        f.chain("baseline", "orders");
        f.bind(true, false, 12L);
        var first = f.report();
        assertEquals(1, first.boundCount());
        assertEquals(0, first.activeDirectFlowCount());
        var bound = item(first, "baseline");
        assertEquals("BOUND", bound.routeStatus());
        assertEquals(8000L, bound.avgLatencyMs());
        assertNull(bound.directAvgLatencyMs());
        assertNull(bound.latencySavedMs());

        f.direct("old", 11L, 1);
        f.direct("current", 12L, 9000);
        var report = f.report();
        var current = item(report, "baseline");
        assertEquals("DELIVERED", current.routeStatus());
        assertEquals(8000L, current.avgLatencyMs());
        assertEquals(9000L, current.directAvgLatencyMs());
        assertEquals(-1000L, current.latencySavedMs());
        assertEquals(1, current.directRunCount());
        assertEquals(List.of("current"), current.directSampleTraceIds());
        assertEquals(1, report.pairedRuns());
        assertEquals(-200L, report.estimatedSavedTokens());
        assertEquals(-1L, report.estimatedSavedRounds());
        assertTrue(report.speedupFactor() < 1.0);
        assertEquals(2, report.directRuns());
        assertTrue(report.hotspots().stream().anyMatch(item -> "HISTORICAL".equals(item.routeStatus())
                && Long.valueOf(11).equals(item.workflowVersionId()) && item.avgLatencyMs() == null));
        f.bind(true, true, 12L);
        var policy = f.report();
        assertEquals("POLICY", item(policy, "baseline").routeStatus());
        assertNull(policy.estimatedSavedTokens());
        assertEquals(0, policy.activeDirectFlowCount());
        f.bind(false, false, 12L);
        assertEquals("DISABLED", item(f.report(), "baseline").routeStatus());
    }

    @Test void missingRunConfigCannotBeAttributedToCurrentVersion() {
        var f = new Fixture();
        f.bind(true, false, 12L);
        f.chain("original", "orders");
        f.direct("missing-config", 12L, 1);
        f.runs.get(1).remove("agentConfigVersionId");
        var report = f.report();
        assertEquals("BOUND", item(report, "original").routeStatus());
        assertEquals(0, report.pairedRuns());
        assertEquals(0, report.directRuns());
        assertEquals(1, report.hotspots().size());
    }

    @Test void disabledAgentCanShowReceiptsButCannotDraftOrCountAsActive() {
        var f = new Fixture();
        when(f.agents.listEvolutionAgents(any())).thenReturn(List.of(new EvolutionAgentSummary(
                "a", 1L, "erp", "助理", 9L, false)));
        f.chain("candidate", "fresh");
        f.chain("baseline", "orders");
        f.bind(true, false, 12L);
        f.direct("receipt", 12L, 100L);
        var report = f.report();
        assertEquals(1, report.directRuns());
        assertEquals(0, report.activeDirectFlowCount());
        assertEquals(0, report.pairedRuns());
        assertEquals("DISABLED", item(report, "baseline").routeStatus());
        assertFalse(item(report, "candidate").canDraft());
        assertTrue(item(report, "candidate").blockedReason().contains("停用"));
    }

    @Test void unverifiedDeliveryAndIncompleteCapabilityEvidenceCannotCreateHotspots() {
        var f = new Fixture();
        f.chain("incomplete", "orders");
        f.spans.get(0).put("outputSummary", """
                {"sourceKind":"CAPABILITY","sourceRef":"erp:orders","readOnly":true}
                """);
        f.direct("no-span", 12L, 1700);
        f.spans.remove(1);
        var report = f.report();
        assertTrue(report.hotspots().isEmpty());
        assertEquals(0, report.directRuns());
        assertEquals(0, report.readOnlyCount());
    }

    @Test void unavailableDraftPolicyMustNotAppearAsManualMode() {
        var policy = mock(RuntimeProjectEvalSettingLookup.class);
        when(policy.autoDraftProjects()).thenThrow(new IllegalStateException("policy unavailable"));
        var service = new RuntimeFlowEvolutionService(mock(RuntimeFlowEvolutionQuery.class), mock(RuntimeAgentService.class),
                mock(RuntimeAgentConfigService.class), mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeLearnedFlowService.class), policy, objectMapper);
        assertThrows(IllegalStateException.class, () -> service.overviewForProjects(java.util.List.of("erp"), 7, false));
    }

    @Test void noTrafficOrNoMetersCannotProduceFakeValues() {
        var f = new Fixture();
        f.bind(true, false, 12L);
        var empty = f.report();
        assertEquals(1, empty.boundCount());
        assertNull(empty.coverageRate());
        assertNull(empty.directAvgLatencyMs());
        assertNull(empty.reasoningAvgLatencyMs());
        assertNull(empty.estimatedSavedRounds());
        assertNull(empty.hotspots().get(0).avgLatencyMs());
        f.chain("baseline", "orders");
        f.runs.get(0).remove("tokenCost");
        f.direct("current", 12L, 9000);
        var report = f.report();
        assertNull(report.estimatedSavedTokens());
        assertNull(item(report, "baseline").avgTokens());
    }

    @Test void invalidOrMixedEvidenceCannotBeShortenedIntoAnEligibleCandidate() {
        var f = new Fixture();
        f.chain("wrong-project", "a", "b");
        f.spans.get(1).put("projectCode", "other");
        f.chain("wrong-agent", "a", "b");
        f.spans.get(3).put("agentId", "b");
        f.chain("broken", "a", "b", "c");
        f.spans.get(5).put("outputSummary", "{}");
        f.chain("mixed", "a");
        f.runs.get(3).put("workflowCallCount", 1);
        f.chain("unavailable", "unknown");
        f.methods.clear();
        var report = f.report();
        assertEquals(1, report.hotspots().size());
        assertFalse(item(report, "unavailable").canDraft());
    }

    @Test void crystallizationRequiresFreshScopedEvidenceAndRechecksTheReviewedChain() {
        var f = new Fixture();
        f.chain("source", "orders");
        var original = f.service.overviewForProjects(null, 7, false).hotspots().get(0);
        f.chain("another", "orders");
        assertEquals(original.evidenceId(), item(f.report(), "source").evidenceId());
        for (var bad : List.of(
                request(original, "erp", original.sourceRefs(), null),
                request(original, "other", original.sourceRefs(), original.evidenceId()),
                request(original, "erp", List.of("erp:other"), original.evidenceId()))) {
            assertThrows(IllegalArgumentException.class, () -> f.service.crystallize(bad));
        }
        var valid = request(original, "erp", original.sourceRefs(), original.evidenceId());
        var changed = new LinkedHashMap<>(f.methods.get(0));
        changed.put("contractHash", "changed");
        f.methods.add(changed);
        assertThrows(IllegalArgumentException.class, () -> f.service.crystallize(valid));
        verify(f.learned, never()).draftChain(any(), any());
        f.methods.remove(changed);
        var generated = new RuntimeLearnedFlowService.Draft(
                com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionView.builder()
                        .id("wf").name("title").status("DRAFT").updatedAt(f.now).build(), true);
        when(f.learned.draftChain(eq("a"), any())).thenReturn(generated);
        var draft = f.service.crystallize(valid);
        assertEquals(f.now.toString(), draft.revision());
        assertEquals(original.evidenceId(), draft.evidenceId());
        assertEquals(9L, draft.agentConfigVersionId());
        verify(f.learned).draftChain("a", new ChainFlowRequest(List.of("erp:orders"), "orders",
                9L, Map.of("erp:orders", "contract-orders")));
    }

    private static CrystallizeRequest request(HotspotView item, String project, List<String> refs, String evidence) {
        return new CrystallizeRequest(item.agentId(), refs, evidence, 7, project);
    }

    private static Map<String,Object> sopRow(String trace, String project, String agent, String summary) {
        var row = wfRow(1, trace, agent, "agent", project, "wf-1", "report", LocalDateTime.now());
        row.put("spanType", "SOP_REVIEW");
        row.put("outputSummary", summary);
        return row;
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
