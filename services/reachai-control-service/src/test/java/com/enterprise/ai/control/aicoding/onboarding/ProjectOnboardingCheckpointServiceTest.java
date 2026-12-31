package com.enterprise.ai.control.aicoding.onboarding;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.enterprise.ai.common.capability.InternalToolContracts;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService.ModuleSelectionCommand;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService.OpenConfirmationCommand;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService.RiskDecisionCommand;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService.WritePolicyChoice;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService.TakeOverCommand;
import com.enterprise.ai.control.aicoding.work.AiWorkAttribution;
import com.enterprise.ai.control.aicoding.work.AiWorkSourceMapper;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.client.capability.CapabilityProxyClient;
import com.enterprise.ai.control.identity.PlatformAiConnectionService;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.PlatformUserEntity;
import com.enterprise.ai.control.pageworkbench.application.PageCatalogApplicationService;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchProjectPort;
import com.enterprise.ai.control.pageworkbench.persistence.PageResourceMapper;
import com.enterprise.ai.control.pageworkbench.persistence.PageActionEntity;
import com.enterprise.ai.control.pageworkbench.persistence.PageActionMapper;
import com.enterprise.ai.control.pageworkbench.persistence.ProjectPageEntity;
import com.enterprise.ai.control.pageworkbench.persistence.ProjectPageMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterprise.ai.control.mcp.infrastructure.runtime.CapabilityItemContractResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ProjectOnboardingCheckpointServiceTest {

    private final AtomicReference<ProjectOnboardingCheckpointEntity> stored = new AtomicReference<>();
    private final List<ProjectPageEntity> pagesStore = new ArrayList<>();
    private final List<PageActionEntity> actionsStore = new ArrayList<>();

    private ProjectOnboardingCheckpointMapper checkpointMapper;
    private CapabilityProjectOnboardingClient capabilityClient;
    private final CapabilityProxyClient contracts = mock(CapabilityProxyClient.class);
    private ProjectPageMapper pageMapper;
    private PageActionMapper actionMapper;
    private ProjectOnboardingCheckpointService service;
    private ProjectOnboardingModulePort modulePort;

    @BeforeEach
    void setUp() {
        stored.set(null);
        pagesStore.clear();
        actionsStore.clear();

        checkpointMapper = mock(ProjectOnboardingCheckpointMapper.class);
        capabilityClient = mock(CapabilityProjectOnboardingClient.class);
        pageMapper = mock(ProjectPageMapper.class);
        actionMapper = mock(PageActionMapper.class);

        when(capabilityClient.getProjectByCode("yudao-erp")).thenReturn(Map.of(
                "projectId", 7L,
                "projectCode", "yudao-erp",
                "name", "芋道 ERP",
                "sdkLanguage", "java",
                "businessPageUrl", "https://erp.example.com"));
        when(capabilityClient.getReadinessFacts(7L)).thenReturn(Map.of(
                "online", false,
                "sdkLanguage", "java"));

        when(checkpointMapper.selectOne(any())).thenAnswer(inv -> stored.get());
        when(checkpointMapper.insert(any(ProjectOnboardingCheckpointEntity.class))).thenAnswer(inv -> {
            ProjectOnboardingCheckpointEntity e = inv.getArgument(0);
            e.setId(1L);
            stored.set(e);
            return 1;
        });
        when(checkpointMapper.update(any(ProjectOnboardingCheckpointEntity.class), any(Wrapper.class))).thenAnswer(inv -> {
            ProjectOnboardingCheckpointEntity e = inv.getArgument(0);
            stored.set(e);
            return 1;
        });

        for (Class<?> type : List.of(ProjectPageEntity.class, PageActionEntity.class, ProjectOnboardingCheckpointEntity.class)) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                    new org.apache.ibatis.builder.MapperBuilderAssistant(
                            new com.baomidou.mybatisplus.core.MybatisConfiguration(), type.getName()), type);
        }
        when(pageMapper.selectOne(any())).thenAnswer(inv -> {
            var query = (com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?>) inv.getArgument(0);
            query.getSqlSegment();
            var values = query.getParamNameValuePairs().values();
            return pagesStore.stream().filter(p -> values.contains(p.getPageKey())
                    && values.contains(p.getProjectCode())).findFirst().orElse(null);
        });
        when(pageMapper.insert(any(ProjectPageEntity.class))).thenAnswer(inv -> {
            ProjectPageEntity p = inv.getArgument(0);
            p.setId((long) (pagesStore.size() + 1));
            pagesStore.add(p);
            return 1;
        });
        when(actionMapper.selectOne(any())).thenAnswer(inv -> {
            var query = (com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?>) inv.getArgument(0);
            query.getSqlSegment();
            var values = query.getParamNameValuePairs().values();
            return actionsStore.stream().filter(a -> values.contains(a.getPageId())
                    && values.contains(a.getActionKey())).findFirst().orElse(null);
        });
        when(actionMapper.insert(any(PageActionEntity.class))).thenAnswer(inv -> {
            PageActionEntity a = inv.getArgument(0);
            a.setId((long) (actionsStore.size() + 1));
            actionsStore.add(a);
            return 1;
        });

        modulePort = mock(ProjectOnboardingModulePort.class);
        when(modulePort.align(eq(7L), eq("yudao-erp"), anyList())).thenAnswer(inv -> {
            List<ProjectOnboardingModulePort.Candidate> candidates = inv.getArgument(2);
            var bindings = new java.util.LinkedHashMap<String, String>();
            for (var c : candidates) bindings.put(c.sourceKey(), "m_" + "%032x".formatted(bindings.size() + 1));
            return new ProjectOnboardingModulePort.Alignment(bindings, () -> {}, () -> {});
        });
        var employee = mock(OnboardingEmployeePublication.class);
        when(employee.prepare(any(), any(), any(), anyList())).thenReturn(Map::of);
        service = new ProjectOnboardingCheckpointService(
                checkpointMapper,
                capabilityClient,
                new PageCatalogApplicationService(pageMapper, mock(PageResourceMapper.class), actionMapper,
                        new ObjectMapper(), mock(PageWorkbenchProjectPort.class)),
                modulePort,
                new ObjectMapper(), org.springframework.transaction.support.TransactionOperations.withoutTransaction(), employee,
                new OnboardingMethodContracts(contracts, new CapabilityItemContractResolver(contracts, new ObjectMapper())));
        service.setConnectionService(mock(PlatformAiConnectionService.class));
        when(capabilityClient.getBusinessMethodStates(eq(7L), anyList())).thenAnswer(inv -> {
            List<String> names = inv.getArgument(1);
            return Map.of("items", names.stream().map(name -> Map.of("name",name,"state","ACCEPTED",
                    "qualifiedName","yudao-erp:" + name, "invocationName",name)).toList());
        });
        when(contracts.internalToolContracts(any())).thenAnswer(inv -> {
            InternalToolContracts.Request request = inv.getArgument(0);
            var definitions = new HashMap<String, Map<String,Object>>();
            for (var ref : request.methods()) definitions.put(ref, definition(ref));
            return new InternalToolContracts.Result(7L, "yudao-erp", definitions, Map.of(), List.of());
        });
    }

    private Map<String, Object> definition(String ref) {
        return Map.of("projectId", 7L, "projectCode", "yudao-erp", "assetType", "BUSINESS_METHOD",
                "qualifiedName", ref, "enabled", true, "sourceAvailability", "READY", "name", "orders",
                "contractHash", "a".repeat(64), "sideEffect", ref.endsWith("purchaseCreate") ? "WRITE" : "READ",
                "parametersJson", "{\"properties\":{\"status\":{}}}");
    }

    @Test
    void missingCheckpointTableCannotMasqueradeAsAnEmptyProject() {
        var session = identity(10L, "alice", 55L, "CODEX").session();
        var failure = new org.springframework.dao.DataAccessResourceFailureException(
                "no such table: control_project_onboarding_checkpoint");
        org.mockito.Mockito.doThrow(failure).when(checkpointMapper).selectOne(any());
        assertThrows(org.springframework.dao.DataAccessResourceFailureException.class,
                () -> service.getForWorkbench(session, "yudao-erp", 1));
    }

    @Test
    void workbenchUsesSavedListAndRevisionWithoutReadingLiveMethodsOrWriting() throws Exception {
        var actor = identity(10L, "alice", 55L, "CODEX");
        var session = actor.session();
        var json = new ObjectMapper();
        var root = json.createObjectNode().put("personalBatchId", "batch").put("personalBatchOwner", 10);
        var card = root.putArray("modules").addObject().put("moduleKey", "orders")
                .put("moduleName", "订单").put("selected", true).put("status", "DONE");
        card.putArray("capabilities").addObject().put("name", "query").put("title", "查询订单").put("sideEffect", "READ");
        card.putArray("pages").addObject().put("pageKey", "list").put("title", "订单列表");
        var operations = card.putArray("operations");
        operations.addObject().put("key","list").put("title","订单").put("source","service").put("capability","query");
        for (int i = 0; i < 1065; i++) operations.addObject().put("key", "excluded" + i)
                .put("title", "排除项").put("source", "service").put("excludeReason", "仅人工操作");
        var excluded = root.putArray("excludedItems");
        excluded.addObject().put("target", "other").put("reason", "已跳过");
        var entity = new ProjectOnboardingCheckpointEntity();
        entity.setProjectId(7L);
        entity.setProjectCode("yudao-erp");
        entity.setRevision(7);
        entity.setStage("READY_TO_OPEN");
        entity.setCheckpointJson(root.toString());
        stored.set(entity);
        var view = json.valueToTree(service.getForWorkbench(session, "yudao-erp", null));
        assertFalse(view.has("coverage"));
        assertTrue(view.path("myBatch").asBoolean());
        assertEquals(1, view.at("/reportSummary/query").asInt());
        assertEquals(1, view.at("/reportSummary/total").asInt());
        assertEquals("查询订单", view.at("/reportSummary/modules/0/summary").asText());
        assertEquals(5, view.at("/reportSummary/modules/0").size());
        assertEquals(1, view.at("/scopeGuidance/totalCapabilities").asInt());
        assertEquals(1, view.at("/scopeGuidance/totalPages").asInt());
        assertEquals(1, view.at("/modules/0/pageCount").asInt());
        assertEquals(1, view.at("/modules/0/capabilityCount").asInt());
        assertTrue(view.at("/modules/0/operations").isMissingNode());
        assertTrue(view.at("/modules/0/capabilities").isMissingNode());
        assertTrue(view.at("/modules/0/pages").isMissingNode());
        assertFalse(view.toString().contains("仅人工操作"));
        assertEquals(0, view.path("excludedItems").size());
        assertEquals(7, service.getForWorkbench(session, "yudao-erp", 6).get("revision"));
        var same = service.getForWorkbench(session, "yudao-erp", 7);
        assertEquals(true, same.get("unchanged"));
        assertFalse(same.containsKey("modules"));
        entity.setStage("OPENED");
        var opened = json.valueToTree(service.getForWorkbench(session, "yudao-erp", null));
        assertEquals(view.path("reportSummary"), opened.path("reportSummary"));
        assertFalse(opened.has("coverage"));
        assertTrue(opened.at("/modules/0/capabilities").isMissingNode());
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> service.getForWorkbench(session, "other", 7)).getStatusCode().value());
        entity.setStage("RETROFITTING");
        entity.setLastHeartbeatAt(LocalDateTime.now().minusMinutes(6));
        assertEquals(true, service.getForWorkbench(session, "yudao-erp", 7).get("disconnected"));
        verifyNoInteractions(contracts);
        verify(capabilityClient, never()).getBusinessMethodStates(anyLong(), anyList());
        assertEquals(root.toString(), entity.getCheckpointJson());

        entity.setStage("READY_TO_OPEN");
        var review = json.valueToTree(service.getForConsole(session, "yudao-erp"));
        assertEquals(view.path("reportSummary"), review.path("moduleReport"));
        assertFalse(review.has("reportSummary"));
        assertTrue(review.has("coverage"));
        assertEquals(1066, review.at("/modules/0/operations").size());
        verify(capabilityClient).getBusinessMethodStates(7L, List.of("query"));
    }

    @Test
    void fullCheckpointReads268DistinctContractsInTwoBatches() {
        var actor = identity(10L, "alice", 55L, "CODEX");
        var names = IntStream.range(0, 268).mapToObj(i -> "orders" + i).toList();
        var operations = new ArrayList<Map<String, Object>>();
        for (var name : names)
            operations.add(Map.of("key", name, "title", name, "source", name, "capability", name));
        operations.add(Map.of("key", "second", "title", "别名", "source", "alias", "capability", names.get(0)));
        operations.add(Map.of("key", "excluded", "title", "移除", "source", "remove", "excludeReason", "仅人工操作"));
        service.reportFromMcp(actor, Map.of("projectCode", "yudao-erp", "modules", List.of(
                Map.of("moduleKey", "orders", "moduleName", "订单", "selected", true, "operations", operations,
                        "capabilities", names.stream().map(name -> Map.of("name", name, "title", name, "sideEffect", "READ")).toList()))));
        clearInvocations(contracts, capabilityClient);

        var view = service.getForConsole(actor.session(), "yudao-erp");
        var coverage = (Map<?, ?>) view.get("coverage");
        assertEquals(true, coverage.get("ready"));
        assertEquals(269L, coverage.get("covered"));
        assertEquals(1L, coverage.get("excluded"));
        var refs = names.stream().map(name -> "yudao-erp:" + name).toList();
        verify(capabilityClient, times(6)).getBusinessMethodStates(eq(7L), anyList());
        verify(contracts).internalToolContracts(new InternalToolContracts.Request(
                7L, "yudao-erp", refs.subList(0, 200), List.of(), false));
        verify(contracts).internalToolContracts(new InternalToolContracts.Request(
                7L, "yudao-erp", refs.subList(200, 268), List.of(), false));
        verifyNoMoreInteractions(contracts);
    }

    @Test
    void failedMissingAndForeignBatchContractsBlockOpeningWithoutIndividualRetries() {
        var actor = identity(10L, "alice", 55L, "CODEX");
        var ready = service.reportFromMcp(actor, Map.of("projectCode", "yudao-erp", "stage", "READY_TO_OPEN",
                "modules", List.of(Map.of("moduleKey", "orders", "moduleName", "订单", "selected", true,
                        "capabilities", List.of(Map.of("name", "query", "title", "查询订单", "sideEffect", "READ")),
                        "operations", List.of(Map.of("key","list","title","订单","source","service","capability","query"))))));
        assertEquals("READY_TO_OPEN", ready.get("stage"));
        clearInvocations(contracts);
        String ref = "yudao-erp:query";
        var foreign = new HashMap<>(definition(ref));
        foreign.put("projectId", 8L);
        doReturn(new InternalToolContracts.Result(8L, "other", Map.of(ref, definition(ref)), Map.of(), List.of()),
                 new InternalToolContracts.Result(7L, "yudao-erp", Map.of(ref, foreign), Map.of(), List.of()),
                 new InternalToolContracts.Result(7L, "yudao-erp", Map.of(), Map.of(), List.of()))
                .doThrow(new IllegalStateException("unavailable")).when(contracts).internalToolContracts(any());
        for (int i = 0; i < 4; i++) {
            assertThrows(IllegalStateException.class, () -> service.confirmAndOpen(actor.session(), "yudao-erp", null));
        }
        verify(contracts, times(4)).internalToolContracts(any());
        verifyNoMoreInteractions(contracts);
        verifyNoInteractions(modulePort);
    }

    private Map<String,Object> operation(String page, String name) {
        return Map.of("key", page, "title", name, "source", "service." + name, "capability", name, "pageKey", page);
    }

    @Test
    void onlyHumanOpeningBindsSelectedResourcesAndAiCannotOverrideTheSavedKey() {
        var actor = identity(10L, "alice", 55L, "CODEX");
        String injected = "m_" + "e".repeat(32), expected = "m_" + "%032x".formatted(1);
        var first = service.reportFromMcp(actor, Map.of("projectCode", "yudao-erp", "stage", "READY_TO_OPEN",
                "modules", List.of(Map.of("moduleKey", "orders", "moduleName", "订单", "selected", true,
                        "formalModuleKey", injected, "pages", List.of(Map.of("pageKey", "orders.list", "title", "订单列表")),
                        "capabilities", List.of(Map.of("name", "orderList", "title", "查询订单", "sideEffect", "READ")),
                        "operations", List.of(operation("orders.list", "orderList"))),
                        Map.of("moduleKey", "hidden", "moduleName", "未选择模块", "selected", false))));
        assertFalse(first.get("modules").toString().contains(injected));
        verifyNoInteractions(modulePort);
        var opened = service.confirmAndOpen(actor.session(), "yudao-erp", null);
        verify(modulePort).align(7L, "yudao-erp", List.of(new ProjectOnboardingModulePort.Candidate(
                "orders", null, "订单", "", List.of("orders.list"), List.of("yudao-erp:orderList"))));
        assertTrue(opened.get("modules").toString().contains(expected));
        var next = service.reportFromMcp(actor, Map.of("projectCode", "yudao-erp",
                "modules", List.of(Map.of("moduleKey", "orders", "moduleName", "新名称", "formalModuleKey", injected))));
        assertFalse(next.get("modules").toString().contains(injected));
        assertTrue(next.get("modules").toString().contains(expected));
        var incremental = service.selectModulesFromMcp(actor, "yudao-erp", List.of("orders", "hidden"), (int) next.get("revision"));
        assertEquals("RETROFITTING", incremental.get("stage"));
        assertEquals("AI_CODING", incremental.get("selectionSource"));
        var guidance = (Map<?,?>) incremental.get("scopeGuidance");
        assertEquals(1, guidance.get("incrementalRound"));
        assertEquals(1, guidance.get("openedModulesCount"));
        assertEquals(2, guidance.get("selectedModulesCount"));
        verifyNoMoreInteractions(modulePort);
    }

    @Test
    void failedAlignmentDoesNotMarkCheckpointOpened() {
        var actor = identity(10L, "alice", 55L, "CODEX");
        service.reportFromMcp(actor, Map.of("projectCode", "yudao-erp", "stage", "READY_TO_OPEN",
                "modules", List.of(Map.of("moduleKey", "orders", "moduleName", "订单", "selected", true,
                        "capabilities", List.of(Map.of("name", "query", "title", "查询订单", "sideEffect", "READ")),
                        "operations", List.of(Map.of("key","list","title","订单","source","service","capability","query"))))));
        doThrow(new IllegalStateException("冲突")).when(modulePort).align(anyLong(), anyString(), anyList());
        assertThrows(IllegalStateException.class, () -> service.confirmAndOpen(actor.session(), "yudao-erp", null));
        assertEquals("READY_TO_OPEN", stored.get().getStage());
        assertFalse(stored.get().getCheckpointJson().contains("formalModuleKey"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void laterScansCannotExpandTheConfirmedScopeOrClearOutstandingReview() {
        var wb = identity(10L,"alice",55L,"CODEX");
        var first = service.reportFromMcp(wb,Map.of("projectCode","yudao-erp","stage","SELECTING_MODULES",
                "modules",List.of(Map.of("moduleKey","a","moduleName","订单"))));
        assertTrue(first.get("startPrompt").toString().contains("modules[].operations"));
        assertTrue(first.get("startPrompt").toString().contains("business-semantics"));
        service.updateModuleSelection(wb.session(),"yudao-erp",new ModuleSelectionCommand(List.of("a"),true,1));
        service.reportFromMcp(wb,Map.of("projectCode","yudao-erp","pendingRiskItems",List.of(
                Map.of("itemKey","close","title","关闭订单","moduleKey","a","reason","高风险"))));
        var next = service.reportFromMcp(wb,Map.of("projectCode","yudao-erp","pendingRiskItems",List.of(),
                "modules",List.of(Map.of("moduleKey","b","moduleName","结算","selected",true))));
        var modules = (List<Map<String,Object>>)next.get("modules");
        assertEquals(2,modules.size());
        assertEquals(false,modules.stream().filter(m -> "b".equals(m.get("moduleKey"))).findFirst().orElseThrow().get("selected"));
        assertTrue(next.get("pendingRiskItems").toString().contains("close"));
    }

    @Test
    void incompleteInventoryAndMissingFiltersBlockOpeningAndSurviveIncrementalReports() {
        var wb = identity(10L, "alice", 55L, "WORKBUDDY");
        var first = service.reportFromMcp(wb, Map.of("projectCode", "yudao-erp", "stage", "READY_TO_OPEN",
                "modules", List.of(Map.of("moduleKey","orders","moduleName","订单",
                "capabilities", List.of(Map.of("name","list","title","查询","sideEffect","READ","status","DONE")),
                "pages",List.of(Map.of("pageKey","orders","title","订单"))))));
        assertEquals("RETROFITTING", first.get("stage"));
        assertNull(((Map<?,?>)first.get("coverage")).get("percent"));
        var op = new java.util.HashMap<>(operation("orders","list"));
        op.put("parameters",List.of("orderStatus"));
        var reported = service.reportFromMcp(wb,Map.of("projectCode","yudao-erp","stage","READY_TO_OPEN",
                "modules",List.of(Map.of("moduleKey","orders","moduleName","订单","operations",List.of(op)))));
        assertTrue(reported.get("coverage").toString().contains("缺少参数 orderStatus"));
        assertThrows(IllegalStateException.class, () -> service.confirmAndOpen(wb.session(),"yudao-erp",null));
        op.put("parameters",List.of("status"));
        var fixed = service.reportFromMcp(wb, Map.of("projectCode","yudao-erp","stage","READY_TO_OPEN",
                "modules",List.of(Map.of("moduleKey","orders","moduleName","订单","operations",List.of(op,
                        Map.of("key","close","title","关闭","source","close","excludeReason","禁止批量关闭"))))));
        var coverage = (Map<?,?>)fixed.get("coverage");
        assertEquals(1L,coverage.get("excluded"));
        assertEquals(1L,coverage.get("covered"));
        assertEquals(0L,coverage.get("published"));
        assertEquals("READY_TO_OPEN", fixed.get("stage"));
        when(capabilityClient.getBusinessMethodStates(eq(7L),anyList())).thenReturn(Map.of("items",List.of()));
        assertThrows(IllegalStateException.class, () -> service.confirmAndOpen(wb.session(),"yudao-erp",null));
    }

    @Test
    void chatSelectionOverridesPilotRecommendationsAndBothSurfacesSeeTheSameRevision() {
        var actor = identity(10, "alice", 55, "CODEX");
        service.setAttribution(new AiWorkAttribution(mock(AiWorkSourceMapper.class)));
        var keys = List.of("one", "two", "three", "four", "five", "six", "seven");
        var modules = keys.stream().map(k -> Map.of("moduleKey", k, "moduleName", k, "selected", true)).toList();
        var initial = service.reportFromMcp(actor, Map.of("projectCode", "yudao-erp", "stage", "SELECTING_MODULES",
                "modules", modules));
        assertEquals(false, initial.get("selectionConfirmed"));
        var decision = (Map<?,?>) initial.get("decision");
        assertEquals("ONBOARDING_MODULES", decision.get("kind"));
        assertEquals(1, decision.get("revision"));
        assertEquals("/registry/projects/yudao-erp/resources/onboarding?workBatch=" + initial.get("batchId"), decision.get("reviewPath"));
        assertEquals(Map.of("executor", "reachai_read", "tool", "reachai_onboarding_await_decision",
                "arguments", Map.of("projectCode", "yudao-erp", "waitSeconds", 15)), decision.get("resume"));
        assertEquals(Map.of("executor", "reachai_write_draft", "tool", "reachai_onboarding_modules_select",
                "arguments", Map.of("projectCode", "yudao-erp", "expectedRevision", 1),
                "requiredInput", List.of("selectedModuleKeys")), decision.get("submit"));
        assertNotEquals(7, ((Map<?,?>) initial.get("scopeGuidance")).get("selectedModulesCount"));
        stored.get().setLastHeartbeatAt(LocalDateTime.now().minusMinutes(6));
        assertEquals(false, service.getForConsole(actor.session(), "yudao-erp").get("disconnected"));
        assertEquals(false, service.awaitDecisionFromMcp(actor, "yudao-erp", 0).get("decisionReady"));
        var adapter = new ProjectOnboardingCheckpointMcpAdapter(service);
        var selected = (Map<?,?>) adapter.selectModules(actor, "yudao-erp", keys, 1).getBody();
        assertEquals(2, selected.get("revision"));
        assertEquals("RETROFITTING", selected.get("stage"));
        assertFalse(selected.containsKey("decision"));
        assertEquals(true, selected.get("selectionConfirmed"));
        assertEquals("AI_CODING", selected.get("selectionSource"));
        assertEquals("CODEX", selected.get("selectionToolKind"));
        assertEquals("alice", selected.get("selectionConfirmedBy"));
        assertEquals(7, ((Map<?,?>) selected.get("scopeGuidance")).get("selectedModulesCount"));
        assertTrue(((Map<?,?>) selected.get("scopeGuidance")).get("summary").toString().contains("选中 7 个模块"));
        assertFalse(selected.containsKey("selectionConnectionId"));
        assertTrue(stored.get().getCheckpointJson().contains("\"selectionConnectionId\":55"));
        var web = service.getForConsole(actor.session(), "yudao-erp");
        assertEquals(selected.get("selectionSource"), web.get("selectionSource"));
        assertEquals(selected.get("modules"), web.get("modules"));
        stored.get().setLastHeartbeatAt(LocalDateTime.now().minusMinutes(6));
        var observer = identity(10, "alice", 60, "CODEX");
        assertEquals(true, service.awaitDecisionFromMcp(observer, "yudao-erp", 0).get("disconnected"));
        assertEquals(55L, stored.get().getConnectionId());
        assertEquals(true, service.awaitDecisionFromMcp(actor, "yudao-erp", 0).get("decisionReady"));
        assertThrows(ResponseStatusException.class, () -> service.updateModuleSelection(actor.session(), "yudao-erp",
                new ModuleSelectionCommand(List.of("one"), true, 1)));
        assertThrows(ResponseStatusException.class, () -> service.selectModulesFromMcp(actor, "yudao-erp", List.of("one"), 2));
        assertThrows(ResponseStatusException.class, () -> service.reportFromMcp(actor, Map.of(
                "projectCode", "yudao-erp", "stage", "SELECTING_MODULES")));
        var next = service.reportFromMcp(actor, Map.of("projectCode", "yudao-erp", "modules", List.of(
                Map.of("moduleKey", "eight", "moduleName", "eight", "selected", true),
                Map.of("moduleKey", "one", "moduleName", "one", "selected", false))));
        assertEquals(7, ((Map<?,?>) next.get("scopeGuidance")).get("selectedModulesCount"));
        verifyNoInteractions(modulePort);
    }

    @Test
    void selectionRequiresValidProjectAndAnExplicitUnchangedCandidateSet() {
        var actor = identity(10, "alice", 55, "CODEX");
        var session = actor.session();
        var other = new ConnectionIdentity(30L, "CODEX", new PlatformAuthenticatedSession(
                session.user(), session.sessionId(), session.expiresAt(), session.roles(), session.permissions(),
                List.of(new PlatformPermissionGrant("platform:write", "PROJECT", "elsewhere"),
                        new PlatformPermissionGrant("platform:read", "PROJECT", "yudao-erp"))));
        service.reportFromMcp(actor, Map.of("projectCode", "yudao-erp", "stage", "SELECTING_MODULES",
                "modules", List.of(Map.of("moduleKey", "order", "moduleName", "订单"))));
        var readOnly = (Map<?,?>) service.readForMcp(other, "yudao-erp").get("decision");
        assertEquals("ONBOARDING_MODULES", readOnly.get("kind"));
        assertFalse(readOnly.containsKey("submit"));
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> service.selectModulesFromMcp(other, "yudao-erp", List.of("order"), 1)).getStatusCode().value());
        assertThrows(ResponseStatusException.class, () -> service.selectModulesFromMcp(actor, "elsewhere", List.of("order"), 1));
        assertThrows(ResponseStatusException.class, () -> service.reportFromMcp(actor,
                Map.of("projectCode", "yudao-erp", "stage", "READY_TO_OPEN")));
        assertThrows(ResponseStatusException.class, () -> service.selectModulesFromMcp(actor, "yudao-erp", List.of("order"), 2));
        for (Object invalid : List.of(1.5, 4_294_967_297L, "1")) {
            assertThrows(IllegalArgumentException.class, () -> service.reportFromMcp(actor, Map.of(
                    "projectCode", "yudao-erp", "expectedRevision", invalid)));
        }
        for (var invalid : List.of(List.<String>of(), List.of("order", " "), List.of("order", "order"),
                List.of("order", "unknown"), List.of("订单"), List.of("*"))) {
            assertThrows(IllegalArgumentException.class,
                    () -> service.selectModulesFromMcp(actor, "yudao-erp", invalid, 1));
        }
        assertEquals(1, stored.get().getRevision());
        verify(checkpointMapper, never()).update(any(ProjectOnboardingCheckpointEntity.class), any(Wrapper.class));
    }

    @Test
    void progressReportsCannotDecideHideOrRepurposeSensitiveQuestions() {
        var actor = identity(10, "alice", 55, "CODEX");
        var risk = Map.of("itemKey", "close", "title", "关单", "moduleKey", "orders", "reason", "跳过审批");
        service.reportFromMcp(actor, Map.of("projectCode", "yudao-erp", "stage", "RETROFITTING",
                "pendingRiskItems", List.of(risk)));
        for (String field : List.of("resolution", "resolvedBy", "resolvedAt")) {
            var spoof = new java.util.LinkedHashMap<>(risk);
            spoof.put(field, "KEEP_WITH_APPROVAL");
            assertThrows(IllegalArgumentException.class, () -> service.reportFromMcp(actor,
                    Map.of("projectCode", "yudao-erp", "pendingRiskItems", List.of(spoof))));
        }
        var pending = service.reportFromMcp(actor,
                Map.of("projectCode", "yudao-erp", "stage", "READY_TO_OPEN", "pendingRiskItems", List.of()));
        assertEquals("AWAITING_RISK_CONFIRM", pending.get("stage"));
        var decision = (Map<?,?>) pending.get("decision");
        assertEquals("ONBOARDING_RISK", decision.get("kind"));
        assertEquals("/registry/projects/yudao-erp/resources/onboarding", decision.get("reviewPath"));
        assertFalse(decision.containsKey("submit"));
        stored.get().setLastHeartbeatAt(LocalDateTime.now().minusMinutes(6));
        assertEquals(false, service.getForConsole(actor.session(), "yudao-erp").get("disconnected"));
        assertEquals(false, service.awaitDecisionFromMcp(actor, "yudao-erp", 0).get("decisionReady"));
        var decided = service.resolveRiskDecision(actor.session(), "yudao-erp", new RiskDecisionCommand("close", "SKIP", 2));
        assertFalse(decided.containsKey("decision"));
        var again = service.reportFromMcp(actor, Map.of("projectCode", "yudao-erp", "pendingRiskItems", List.of(risk)));
        assertEquals(decided.get("pendingRiskItems"), again.get("pendingRiskItems"));
        assertThrows(IllegalArgumentException.class, () -> service.reportFromMcp(actor,
                Map.of("projectCode", "yudao-erp", "pendingRiskItems", List.of(risk, risk))));
        var altered = new java.util.LinkedHashMap<>(risk);
        altered.put("moduleKey", "another");
        assertThrows(ResponseStatusException.class, () -> service.reportFromMcp(actor,
                Map.of("projectCode", "yudao-erp", "pendingRiskItems", List.of(altered))));
        assertEquals(true, service.awaitDecisionFromMcp(actor, "yudao-erp", 0).get("decisionReady"));
    }

    @Test
    void waitsForTheActualOpeningWithoutWritingAHeartbeatOrRegressingTheStage() {
        var actor = identity(10, "alice", 55, "CODEX");
        var empty = service.awaitDecisionFromMcp(actor, "yudao-erp", 0);
        assertEquals(false, empty.get("decisionReady"));
        assertFalse(empty.containsKey("decision"));
        var ready = service.reportFromMcp(actor, Map.of("projectCode", "yudao-erp", "stage", "READY_TO_OPEN",
                "modules", List.of(Map.of("moduleKey", "orders", "moduleName", "订单", "selected", true,
                        "capabilities", List.of(Map.of("name", "query", "title", "查询订单", "sideEffect", "READ")),
                        "operations", List.of(Map.of("key", "list", "title", "订单", "source", "service", "capability", "query"))))));
        var decision = (Map<?,?>) ready.get("decision");
        assertEquals("ONBOARDING_OPEN", decision.get("kind"));
        assertFalse(decision.containsKey("submit"));
        var heartbeat = stored.get().getLastHeartbeatAt();
        var waiting = service.awaitDecisionFromMcp(actor, "yudao-erp", 0);
        assertEquals(false, waiting.get("decisionReady"));
        assertEquals(decision, waiting.get("decision"));
        assertEquals(heartbeat, stored.get().getLastHeartbeatAt());
        for (var stale : List.of("CONNECTING", "SELECTING_MODULES", "RETROFITTING")) {
            assertThrows(ResponseStatusException.class, () -> service.reportFromMcp(actor,
                    Map.of("projectCode", "yudao-erp", "stage", stale)));
        }
        var progress = service.reportFromMcp(actor, Map.of("projectCode", "yudao-erp", "logMessage", "等待确认开放"));
        assertEquals("READY_TO_OPEN", progress.get("stage"));
        assertEquals(2, progress.get("revision"));
        var before = new ProjectOnboardingCheckpointEntity();
        org.springframework.beans.BeanUtils.copyProperties(stored.get(), before);
        var opened = service.confirmAndOpen(actor.session(), "yudao-erp", new OpenConfirmationCommand(List.of(), true, 2));
        assertFalse(opened.containsKey("decision"));
        doReturn(before, stored.get()).when(checkpointMapper).selectOne(any());
        var result = service.awaitDecisionFromMcp(actor, "yudao-erp", 1);
        assertEquals(true, result.get("decisionReady"));
        assertEquals("OPENED", result.get("stage"));
        assertEquals(3, result.get("revision"));
        assertFalse(result.containsKey("decision"));
        verify(checkpointMapper, never()).updateById(any(ProjectOnboardingCheckpointEntity.class));
        verify(checkpointMapper, times(2)).update(any(ProjectOnboardingCheckpointEntity.class), any(Wrapper.class));
    }

    @Test
    void registeredOnlineSdkCannotStartAResourceBatch() {
        when(capabilityClient.getReadinessFacts(7L)).thenReturn(Map.of("online", true, "sdkLanguage", "java"));
        var view = service.getForConsole(identity(10L, "alice", 55L, "WORKBUDDY").session(), "yudao-erp");
        assertEquals("NOT_STARTED", view.get("stage"));
        assertEquals(false, view.get("hasCheckpoint"));
        assertEquals(0, view.get("progressPercent"));
        assertTrue(view.get("startPrompt").toString().contains("business-resources"));
        assertNull(stored.get());
    }

    @Test
    void supportsDualEndModuleSelectionRiskResolutionDisconnectionAndOpen() {
        ConnectionIdentity wb = identity(10L, "alice", 55L, "WORKBUDDY");
        PlatformAuthenticatedSession dev = wb.session();

        // 1. Initial empty state
        Map<String, Object> initial = service.getForConsole(dev, "yudao-erp");
        assertEquals("NOT_STARTED", initial.get("stage"));
        assertEquals(false, initial.get("hasCheckpoint"));
        assertTrue(String.valueOf(initial.get("startPrompt")).contains("yudao-erp"));

        // 2. WorkBuddy reports discovered modules -> SELECTING_MODULES
        Map<String, Object> reported = service.reportFromMcp(wb, Map.of(
                "projectCode", "yudao-erp",
                "clientTool", "WorkBuddy",
                "stage", "SELECTING_MODULES",
                "repoContext", Map.of("techStack", "Spring Boot + Vue 3", "backendDir", "yudao-server"),
                "modules", List.of(
                        Map.of("moduleKey", "product", "moduleName", "商品中心", "selected", true,
                                "pages", List.of(Map.of("pageKey", "mall.product.list", "title", "商品列表", "writeOperation", false)),
                                "capabilities", List.of(Map.of("name", "productSearch", "title", "搜索商品", "sideEffect", "READ"))),
                        Map.of("moduleKey", "purchase", "moduleName", "采购订单", "selected", true,
                                "pages", List.of(Map.of("pageKey", "purchase.order.create", "title", "新建采购单",
                                        "writeOperation", true, "actions", List.of(Map.of("actionKey", "submitForm",
                                                "title", "提交采购单", "riskLevel", "WRITE")))),
                                "capabilities", List.of(Map.of("name", "purchaseCreate", "title", "创建采购单", "sideEffect", "WRITE"))),
                        Map.of("moduleKey", "finance", "moduleName", "财务结算", "selected", false,
                                "pages", List.of(), "capabilities", List.of())
                ),
                "excludedItems", List.of(Map.of("target", "/system/auth/login", "reason", "登录鉴权接口")),
                "clientEventId", "evt-scan-1",
                "logMessage", "识别出 3 个业务模块"));

        assertEquals("SELECTING_MODULES", reported.get("stage"));
        assertEquals("WORKBUDDY", reported.get("toolKind"));
        assertEquals(false, reported.get("disconnected"));

        // 3. Developer confirms module selection directly on ReachAI web page
        Map<String, Object> afterWebSelect = service.updateModuleSelection(
                dev, "yudao-erp", new ModuleSelectionCommand(List.of("product", "purchase"), true, 1));
        assertEquals("RETROFITTING", afterWebSelect.get("stage"));
        assertEquals(true, afterWebSelect.get("selectionConfirmed"));
        assertEquals("WORKBENCH", afterWebSelect.get("selectionSource"));
        assertThrows(ResponseStatusException.class, () -> service.selectModulesFromMcp(wb, "yudao-erp", List.of("finance"), 1));

        // WorkBuddy awaitDecision immediately observes decisionReady=true
        Map<String, Object> awaited = service.awaitDecisionFromMcp(wb, "yudao-erp", 0);
        assertEquals(true, awaited.get("decisionReady"));

        // 4. Simulate > 5 minutes disconnection
        stored.get().setLastHeartbeatAt(LocalDateTime.now().minusMinutes(6));
        Map<String, Object> offlineView = service.getForConsole(dev, "yudao-erp");
        assertEquals(true, offlineView.get("disconnected"));
        String resume = String.valueOf(offlineView.get("resumePrompt"));
        assertTrue(resume.contains("business-resources") && resume.contains("reachai_onboarding_checkpoint")
                && !resume.contains("reachai_ai_coding_task_context") && resume.contains("回读原申请"));
        assertFalse(resume.contains("@ReachCapability"));
        assertTrue(resume.contains("business-semantics") && resume.contains("增量上报业务用法并回读"));

        // 5. WorkBuddy reconnects & asks about 1 sensitive write interface
        service.reportFromMcp(wb, Map.of(
                "projectCode", "yudao-erp",
                "stage", "AWAITING_RISK_CONFIRM",
                "pendingRiskItems", List.of(Map.of(
                        "itemKey", "approveOrderDirectly",
                        "moduleKey", "purchase",
                        "title", "直接终审采购单",
                        "reason", "跳过审批流")),
                "logMessage", "发现敏感接口待确认"));

        // Developer clicks "跳过该接口" directly on ReachAI web page
        Map<String, Object> afterRisk = service.resolveRiskDecision(
                dev, "yudao-erp", new RiskDecisionCommand("approveOrderDirectly", "SKIP", null));
        assertEquals("RETROFITTING", afterRisk.get("stage"));

        // 6. WorkBuddy finishes all modules -> READY_TO_OPEN, then developer clicks "确认并开放使用"
        var purchase = new java.util.LinkedHashMap<>(operation("purchase.order.create", "purchaseCreate"));
        purchase.put("actionKey", "submitForm");
        var ready = service.reportFromMcp(wb, Map.of(
                "projectCode", "yudao-erp",
                "stage", "READY_TO_OPEN",
                "modules", List.of(
                        Map.of("moduleKey","product","moduleName","商品中心","operations",List.of(operation("mall.product.list","productSearch"))),
                        Map.of("moduleKey","purchase","moduleName","采购订单","operations",List.of(purchase))),
                "logMessage", "全部模块已就绪"));
        assertEquals("READY_TO_OPEN", ready.get("stage"), () -> String.valueOf(ready.get("coverage")));

        Map<String, Object> opened = service.confirmAndOpen(dev, "yudao-erp", new OpenConfirmationCommand(
                List.of(new WritePolicyChoice("purchase.order.create#submitForm", "PAGE_ACTION",
                        "purchase.order.create", "submitForm", "AUTO")),
                true,
                null));
        assertEquals("OPENED", opened.get("stage"));
        assertEquals(2, pagesStore.size());
        PageActionEntity submitAction = actionsStore.stream()
                .filter(a -> "submitForm".equals(a.getActionKey()))
                .findFirst()
                .orElseThrow();
        assertEquals("AUTO", submitAction.getSubmitPolicy());
        assertEquals(false, submitAction.getConfirmRequired());
    }

    @Test
    void blocksSecretsAndDirectOpenedStageFromAi() {
        ConnectionIdentity wb = identity(10L, "alice", 55L, "WORKBUDDY");
        assertThrows(IllegalArgumentException.class, () -> service.reportFromMcp(wb, Map.of(
                "projectCode", "yudao-erp",
                "stage", "OPENED")));

        assertThrows(IllegalArgumentException.class, () -> service.reportFromMcp(wb, Map.of(
                "projectCode", "yudao-erp",
                "stage", "CONNECTING",
                "logMessage", "使用了令牌 rpi_0123456789abcdef0123456789abcdef")));
    }

    @Test
    void writeOperationsPreserveExplicitPageActionsAndIrreversibleCapabilities() {
        ConnectionIdentity wb = identity(10L, "alice", 55L, "CODEX");
        Map<String, Object> view = service.reportFromMcp(wb, Map.of(
                "projectCode", "yudao-erp",
                "stage", "SELECTING_MODULES",
                "modules", List.of(Map.of(
                        "moduleKey", "order",
                        "moduleName", "订单管理",
                        "selected", true,
                        "pages", List.of(Map.of(
                                "pageKey", "mall.orderDetail",
                                "title", "订单详情",
                                "writeOperation", true,
                                "actions", List.of(
                                        Map.of("actionKey", "viewOrder", "title", "查看订单", "riskLevel", "READ"),
                                        Map.of("actionKey", "cancelOrder", "title", "取消订单", "riskLevel", "HIGH", "confirmRequired", true)))),
                        "capabilities", List.of(
                                Map.of("name", "order.list", "title", "订单列表", "sideEffect", "READ"),
                                Map.of("name", "order.create", "title", "创建订单", "sideEffect", "WRITE"),
                                Map.of("name", "order.cancel", "title", "取消订单", "sideEffect", "IRREVERSIBLE"))))));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> writeOps = (List<Map<String, Object>>) view.get("writeOperations");
        List<String> keys = writeOps.stream().map(item -> String.valueOf(item.get("targetKey"))).toList();
        assertTrue(keys.contains("mall.orderDetail#cancelOrder"));
        assertFalse(keys.contains("mall.orderDetail#submitForm"));
        assertTrue(keys.contains("cap:order.create"));
        assertTrue(keys.contains("cap:order.cancel"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void sharedWritesKeepFirstSelectedModuleAndSeparatePageConfirmations() {
        var modules = List.of("sales", "support").stream().map(module -> Map.of(
                "moduleKey", module,
                "moduleName", module,
                "selected", true,
                "pages", List.of(Map.of(
                        "pageKey", module + ".orders",
                        "title", "订单",
                        "actions", List.of(Map.of("actionKey", "submitForm", "title", "提交", "riskLevel", "WRITE")))),
                "capabilities", List.of(
                        Map.of("name", "order.create", "title", module + " 创建订单", "sideEffect", "WRITE"),
                        Map.of("name", "order.cancel", "title", "取消订单", "sideEffect", "IRREVERSIBLE")))).toList();
        var view = service.reportFromMcp(identity(10L, "alice", 55L, "CODEX"), Map.of(
                "projectCode", "yudao-erp", "stage", "SELECTING_MODULES", "modules", modules));
        var writes = (List<Map<String, Object>>) view.get("writeOperations");
        assertEquals(List.of("sales.orders#submitForm", "cap:order.create", "cap:order.cancel", "support.orders#submitForm"),
                writes.stream().map(item -> item.get("targetKey")).toList());
        assertEquals("sales", writes.get(1).get("moduleKey"));
        assertEquals("sales 创建订单", writes.get(1).get("title"));
        assertEquals("sales", writes.get(2).get("moduleKey"));
        assertEquals("support", writes.get(3).get("moduleKey"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void autoSelectsPilotSubsetForLargeProjectSyncsUnonboardedPagesAndSupportsIncrementalExpansion() {
        ConnectionIdentity wb = identity(10L, "alice", 55L, "CODEX");
        PlatformAuthenticatedSession dev = wb.session();

        // Build a LARGE project with 8 modules (> 6 threshold), each with 2 pages + 2 capabilities
        List<Map<String, Object>> largeModules = new ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            largeModules.add(Map.of(
                    "moduleKey", "mod-" + i,
                    "moduleName", "业务模块" + i,
                    "operations", List.of(operation("mod" + i + ".list","mod" + i + ".list"),
                            operation("mod" + i + ".detail","mod" + i + ".save")),
                    "selected", true,
                    "pages", List.of(
                            Map.of("pageKey", "mod" + i + ".list", "title", "模块" + i + "列表页", "routePattern", "/mod-" + i + "/list", "writeOperation", false),
                            Map.of("pageKey", "mod" + i + ".detail", "title", "模块" + i + "详情页", "routePattern", "/mod-" + i + "/detail", "writeOperation", i > 4)),
                    "capabilities", List.of(
                            Map.of("name", "mod" + i + ".list", "title", "查询模块" + i, "sideEffect", "READ"),
                            Map.of("name", "mod" + i + ".save", "title", "保存模块" + i, "sideEffect", i > 4 ? "WRITE" : "READ"))));
        }

        Map<String, Object> reported = service.reportFromMcp(wb, Map.of(
                "projectCode", "yudao-erp",
                "stage", "SELECTING_MODULES",
                "modules", largeModules));

        Map<String, Object> guidance = (Map<String, Object>) reported.get("scopeGuidance");
        assertEquals("LARGE", guidance.get("projectScale"));
        assertEquals("PILOT_INCREMENTAL", guidance.get("recommendedMode"));
        assertEquals("ANNOTATION", guidance.get("backendCapabilityMode"));
        assertEquals(8, guidance.get("totalModules"));
        assertEquals(16, guidance.get("totalPages"));
        assertEquals(16, guidance.get("totalCapabilities"));

        List<String> recommendedKeys = (List<String>) guidance.get("recommendedModuleKeys");
        assertTrue(recommendedKeys.size() >= 1 && recommendedKeys.size() <= 3,
                "Large project should recommend 1-3 pilot modules, got: " + recommendedKeys);
        assertEquals(recommendedKeys.size(), guidance.get("selectedModulesCount"));
        assertEquals(8 - recommendedKeys.size(), guidance.get("remainingModulesCount"));

        // All 16 scanned pages are synced as AI_SCAN with 0 actions so Page Workbench shows 「该页面未接入」
        assertEquals(16, pagesStore.size());
        assertTrue(pagesStore.stream().allMatch(p -> "AI_SCAN".equals(p.getSourceType())));
        assertEquals(0, actionsStore.size());

        // Batch 1: confirm pilot modules (mod-1, mod-2) -> retrofit -> OPENED
        service.updateModuleSelection(dev, "yudao-erp", new ModuleSelectionCommand(List.of("mod-1", "mod-2"), true, 1));
        service.reportFromMcp(wb, Map.of("projectCode", "yudao-erp", "stage", "READY_TO_OPEN"));
        Map<String, Object> openedBatch1 = service.confirmAndOpen(dev, "yudao-erp", new OpenConfirmationCommand(List.of(), true, null));
        assertEquals("OPENED", openedBatch1.get("stage"));

        long onboardedPagesAfterBatch1 = pagesStore.stream().filter(p -> "AI_ONBOARDING".equals(p.getSourceType())).count();
        long scannedOnlyPagesAfterBatch1 = pagesStore.stream().filter(p -> "AI_SCAN".equals(p.getSourceType())).count();
        assertEquals(4, onboardedPagesAfterBatch1);
        assertEquals(12, scannedOnlyPagesAfterBatch1);
        assertTrue(actionsStore.isEmpty(), "Opening a page must not invent host actions from writeOperation");
        Map<String, Object> gAfterBatch1 = (Map<String, Object>) openedBatch1.get("scopeGuidance");
        assertEquals(2, gAfterBatch1.get("openedModulesCount"));
        assertEquals(6, gAfterBatch1.get("remainingModulesCount"));
        assertEquals(12, gAfterBatch1.get("remainingPagesCount"));

        // Incremental Batch 2 from OPENED: must reject if no new module selected
        assertThrows(IllegalArgumentException.class, () -> service.updateModuleSelection(
                dev, "yudao-erp", new ModuleSelectionCommand(List.of("mod-1", "mod-2"), true, null)));

        // Pick mod-3 as incremental batch -> transitions to RETROFITTING while keeping mod-1 & mod-2 OPENED
        Map<String, Object> batch2 = service.updateModuleSelection(
                dev, "yudao-erp", new ModuleSelectionCommand(List.of("mod-3"), true, null));
        assertEquals("RETROFITTING", batch2.get("stage"));
        String incPrompt = String.valueOf(batch2.get("resumePrompt"));
        assertTrue(incPrompt.contains("业务模块3"));
        assertTrue(incPrompt.contains("保留既有发布"));
        assertTrue(incPrompt.contains("coverage.items"));

        List<Map<String, Object>> batch2Modules = (List<Map<String, Object>>) batch2.get("modules");
        assertEquals("OPENED", batch2Modules.stream().filter(m -> "mod-1".equals(m.get("moduleKey"))).findFirst().orElseThrow().get("status"));
        assertEquals("OPENED", batch2Modules.stream().filter(m -> "mod-2".equals(m.get("moduleKey"))).findFirst().orElseThrow().get("status"));
        assertEquals("QUEUED", batch2Modules.stream().filter(m -> "mod-3".equals(m.get("moduleKey"))).findFirst().orElseThrow().get("status"));

        // Even if AI reports only mod-3 during batch 2, mod-1 & mod-2 stay OPENED
        service.reportFromMcp(wb, Map.of(
                "projectCode", "yudao-erp",
                "stage", "READY_TO_OPEN",
                "modules", List.of(Map.of(
                        "moduleKey", "mod-3",
                        "moduleName", "业务模块3",
                        "status", "DONE",
                        "pages", List.of(
                                Map.of("pageKey", "mod3.list", "title", "模块3列表页", "routePattern", "/mod-3/list", "writeOperation", false, "status", "DONE"),
                                Map.of("pageKey", "mod3.detail", "title", "模块3详情页", "routePattern", "/mod-3/detail", "writeOperation", false, "status", "DONE")),
                        "capabilities", List.of(
                                Map.of("name", "mod3.list", "title", "查询模块3", "sideEffect", "READ", "status", "DONE"),
                                Map.of("name","mod3.save","title","保存模块3","sideEffect","READ","status","DONE"))))));
        Map<String, Object> openedBatch2 = service.confirmAndOpen(dev, "yudao-erp", new OpenConfirmationCommand(List.of(), true, null));
        assertEquals("OPENED", openedBatch2.get("stage"));
        long onboardedPagesAfterBatch2 = pagesStore.stream().filter(p -> "AI_ONBOARDING".equals(p.getSourceType())).count();
        assertEquals(6, onboardedPagesAfterBatch2);
        Map<String, Object> gAfterBatch2 = (Map<String, Object>) openedBatch2.get("scopeGuidance");
        assertEquals(3, gAfterBatch2.get("openedModulesCount"));
        assertEquals(1, gAfterBatch2.get("incrementalRound"));
    }

    @Test
    void sdkRefreshPreservesBusinessAliasOnlyForTheSamePageAndAction() throws Exception {
        var actor = identity(1L, "alice", 10L, "CODEX");
        service.reportFromMcp(actor, Map.of("projectCode", "yudao-erp", "stage", "SELECTING_MODULES",
                "modules", List.of(Map.of("moduleKey", "orders", "moduleName", "订单管理", "selected", true,
                    "pages", List.of(Map.of("pageKey", "orders.list", "title", "运营订单", "actions", List.of(
                        Map.of("actionKey", "search", "title", "查订单", "targetAlias", "订单"))))))));
        var item = new ProjectOnboardingPageCatalogPort.CatalogPageSyncItem(
                "orders.list", "orders", "订单管理", "运营订单", "/orders", null, List.of(
                        new ProjectOnboardingPageCatalogPort.ActionSyncSpec("view", "读取", "READ", false, null),
                        new ProjectOnboardingPageCatalogPort.ActionSyncSpec("search", "筛选订单", "READ", false, null)));
        service.recordCatalogPageUpsert("yudao-erp", item);
        var saved = stored.get().getCheckpointJson();
        var actions = new ObjectMapper().readTree(saved).at("/modules/0/pages/0/actions");
        assertFalse(actions.get(0).has("targetAlias"));
        assertEquals("订单", actions.get(1).path("targetAlias").asText());
        assertEquals("筛选订单", actions.get(1).path("title").asText());
        service.recordCatalogPageUpsert("yudao-erp", item);
        assertEquals(saved, stored.get().getCheckpointJson());
        assertFalse(service.readProjectSnapshot("yudao-erp").orElseThrow().pagesByKey().get("orders.list").opened());
        var action = new ProjectOnboardingPageCatalogPort.ActionSyncSpec("save", "提交", "WRITE", true, "PAGE_CONFIRM");
        service.recordCatalogPageUpsert("yudao-erp", new ProjectOnboardingPageCatalogPort.CatalogPageSyncItem(
                "inventory.edit", "inventory", "库存", "修改库存", "/stock", null, List.of(action)));
        var candidate = service.readProjectSnapshot("yudao-erp").orElseThrow().pagesByKey().get("inventory.edit");
        assertFalse(candidate.moduleSelected(), "A catalog declaration does not expand the confirmed scope");
        assertFalse(candidate.opened());
        assertEquals("DISCOVERED", candidate.moduleStatus());
        // If a delayed notification arrives after deletion, the current catalog wins over the old declaration.
        service.onCatalogPageChanged(new ProjectOnboardingPageCatalogPort.CatalogPageChanged("yudao-erp", "inventory.edit"));
        assertFalse(service.readProjectSnapshot("yudao-erp").orElseThrow().pagesByKey().containsKey("inventory.edit"));
    }

    @Test
    void readingCheckpointDoesNotRecreateDeletedCatalogPagesAndStillTracksSinglePageChanges() {
        ConnectionIdentity wb = identity(1L, "alice", 10L, "WORKBUDDY");
        PlatformAuthenticatedSession dev = wb.session();

        service.reportFromMcp(wb, Map.of(
                "projectCode", "yudao-erp",
                "stage", "SELECTING_MODULES",
                "modules", List.of(
                        Map.of(
                                "moduleKey", "order",
                                "moduleName", "订单管理",
                                "operations", List.of(operation("order.list","orderList")),
                                "selected", true,
                                "pages", List.of(Map.of("pageKey", "order.list", "title", "订单列表", "routePattern", "/orders", "writeOperation", false)),
                                "capabilities", List.of(Map.of("name", "orderList", "title", "查询订单", "sideEffect", "READ"))),
                        Map.of(
                                "moduleKey", "user-profile",
                                "moduleName", "个人中心",
                                "selected", false,
                                "pages", List.of(
                                        Map.of("pageKey", "user.profile", "title", "个人中心", "routePattern", "/user", "writeOperation", false),
                                        Map.of("pageKey", "user.setting", "title", "账号设置", "routePattern", "/setting", "writeOperation", true)),
                                "capabilities", List.of()))));
        service.updateModuleSelection(dev, "yudao-erp", new ModuleSelectionCommand(List.of("order"), true, 1));
        service.reportFromMcp(wb, Map.of("projectCode", "yudao-erp", "stage", "READY_TO_OPEN"));
        service.confirmAndOpen(dev, "yudao-erp", new OpenConfirmationCommand(List.of(), false, null));

        assertEquals(3, pagesStore.size());
        assertEquals("AI_SCAN", pagesStore.stream().filter(p -> "user.profile".equals(p.getPageKey())).findFirst().orElseThrow().getSourceType());
        assertTrue(actionsStore.isEmpty());
        pagesStore.removeIf(p -> p.getPageKey().startsWith("user."));
        clearInvocations(pageMapper, actionMapper);
        service.getForConsole(dev, "yudao-erp");
        assertEquals(1, pagesStore.size());
        verifyNoInteractions(pageMapper, actionMapper);

        var snap = service.readProjectSnapshot("yudao-erp").orElseThrow();
        assertTrue(snap.pagesByKey().get("order.list").opened());
        assertTrue(snap.pagesByKey().get("user.profile").scannedOnly());

        // Reverse sync: completing both pages of user-profile (which has 0 backend caps) promotes them in checkpoint
        service.recordSinglePageCompleted("yudao-erp", "user.profile");
        var snapMid = service.readProjectSnapshot("yudao-erp").orElseThrow();
        assertTrue(snapMid.pagesByKey().get("user.profile").opened());
        assertTrue(snapMid.pagesByKey().get("user.setting").scannedOnly());

        service.recordSinglePageCompleted("yudao-erp", "user.setting");
        var snapAfter = service.readProjectSnapshot("yudao-erp").orElseThrow();
        assertTrue(snapAfter.pagesByKey().get("user.setting").opened());

        // Reverse sync: adding a manual page and then deleting it stays in sync with checkpoint
        service.recordCatalogPageUpsert("yudao-erp", new ProjectOnboardingPageCatalogPort.CatalogPageSyncItem(
                "extra.help", "help", "帮助中心", "帮助首页", "/help", "src/views/Help.vue", List.of()));
        assertTrue(service.readProjectSnapshot("yudao-erp").orElseThrow().pagesByKey().containsKey("extra.help"));

        service.recordCatalogPageDeleted("yudao-erp", "extra.help");
        assertFalse(service.readProjectSnapshot("yudao-erp").orElseThrow().pagesByKey().containsKey("extra.help"));
    }

    @Test
    void batchOwnerIsNotTheLastReporterAndAdoptionRechecksTheCurrentBatchAndRevision() {
        var mapper = mock(AiWorkSourceMapper.class);
        service.setAttribution(new AiWorkAttribution(mapper));
        var first = identity(4, "alice", 101, "CODEX");
        var second = identity(9, "bob", 202, "CODEX");
        var created = service.reportFromMcp(first, Map.of("projectCode", "yudao-erp", "stage", "CONNECTING",
                "personalBatchOwner", 9, "personalBatchId", "injected"));
        String batch = (String) created.get("batchId");
        assertTrue(batch.startsWith("batch_"));
        assertFalse(created.containsKey("personalBatchOwner"));
        service.reportFromMcp(second, Map.of("projectCode", "yudao-erp", "stage", "CONNECTING"));
        assertEquals(true, service.getForConsole(first.session(), "yudao-erp").get("myBatch"));
        assertEquals(false, service.getForConsole(second.session(), "yudao-erp").get("myBatch"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.takeOver(second.session(), "yudao-erp", new TakeOverCommand(batch, 1)));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.takeOver(second.session(), "yudao-erp", new TakeOverCommand("other", 2)));
        verify(mapper, never()).takeOver(anyString(), anyLong(), anyLong(), any());
        when(mapper.takeOver(eq(batch), eq(7L), eq(9L), any())).thenReturn(1);
        var adopted = service.takeOver(second.session(), "yudao-erp", new TakeOverCommand(batch, 2));
        assertEquals(true, adopted.get("myBatch"));
        assertEquals(batch, adopted.get("batchId"));
        assertEquals(false, service.getForConsole(first.session(), "yudao-erp").get("myBatch"));
    }

    private ConnectionIdentity identity(long userId, String username, long connectionId, String toolKind) {
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(userId);
        user.setUsername(username);
        PlatformPermissionGrant read = new PlatformPermissionGrant("platform:read", "PROJECT", "yudao-erp");
        PlatformPermissionGrant write = new PlatformPermissionGrant("platform:write", "PROJECT", "yudao-erp");
        PlatformAuthenticatedSession session = new PlatformAuthenticatedSession(
                PlatformPrincipal.fromUser(user),
                "sess_" + userId,
                LocalDateTime.now().plusHours(4),
                List.of("DEVELOPER"),
                List.of("platform:read", "platform:write"),
                List.of(read, write));
        return new ConnectionIdentity(connectionId, toolKind, session);
    }
}
