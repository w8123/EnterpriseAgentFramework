package com.enterprise.ai.control.aicoding.onboarding;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService.ModuleSelectionCommand;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService.OpenConfirmationCommand;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService.RiskDecisionCommand;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService.WritePolicyChoice;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.PlatformAiConnectionService;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.PlatformUserEntity;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchOnboardingCatalogAdapter;
import com.enterprise.ai.control.pageworkbench.persistence.PageActionEntity;
import com.enterprise.ai.control.pageworkbench.persistence.PageActionMapper;
import com.enterprise.ai.control.pageworkbench.persistence.ProjectPageEntity;
import com.enterprise.ai.control.pageworkbench.persistence.ProjectPageMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterprise.ai.control.mcp.application.CompositeMcpItemContractResolver;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ProjectOnboardingCheckpointServiceTest {

    private final AtomicReference<ProjectOnboardingCheckpointEntity> stored = new AtomicReference<>();
    private final List<ProjectPageEntity> pagesStore = new ArrayList<>();
    private final List<PageActionEntity> actionsStore = new ArrayList<>();

    private ProjectOnboardingCheckpointMapper checkpointMapper;
    private CapabilityProjectOnboardingClient capabilityClient;
    private ProjectPageMapper pageMapper;
    private PageActionMapper actionMapper;
    private ProjectOnboardingCheckpointService service;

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
                "id", 7L,
                "projectCode", "yudao-erp",
                "name", "芋道 ERP",
                "sourceType", "SDK",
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
        when(checkpointMapper.updateById(any(ProjectOnboardingCheckpointEntity.class))).thenAnswer(inv -> {
            ProjectOnboardingCheckpointEntity e = inv.getArgument(0);
            stored.set(e);
            return 1;
        });

        when(pageMapper.selectList(any(Wrapper.class))).thenAnswer(inv -> new ArrayList<>(pagesStore));
        when(pageMapper.insert(any(ProjectPageEntity.class))).thenAnswer(inv -> {
            ProjectPageEntity p = inv.getArgument(0);
            p.setId((long) (pagesStore.size() + 1));
            pagesStore.add(p);
            return 1;
        });
        when(actionMapper.selectList(any(Wrapper.class))).thenAnswer(inv -> new ArrayList<>(actionsStore));
        when(actionMapper.insert(any(PageActionEntity.class))).thenAnswer(inv -> {
            PageActionEntity a = inv.getArgument(0);
            a.setId((long) (actionsStore.size() + 1));
            actionsStore.add(a);
            return 1;
        });

        service = new ProjectOnboardingCheckpointService(
                checkpointMapper,
                capabilityClient,
                new PageWorkbenchOnboardingCatalogAdapter(pageMapper, actionMapper),
                new ObjectMapper());
        service.setConnectionService(mock(PlatformAiConnectionService.class));
        var resolver = mock(CompositeMcpItemContractResolver.class);
        when(capabilityClient.getBusinessMethodStates(eq(7L), anyList())).thenAnswer(inv -> {
            List<String> names = inv.getArgument(1);
            return Map.of("items", names.stream().map(name -> Map.of("name",name,"state","ACCEPTED",
                    "qualifiedName","yudao-erp:" + name, "invocationName",name)).toList());
        });
        when(resolver.resolve(eq(McpPublicationItemKind.CAPABILITY), anyString())).thenAnswer(inv -> {
            String ref = inv.getArgument(1);
            String risk = ref.endsWith("purchaseCreate") ? "WRITE" : "READ";
            return new McpToolProjection("orders", "查询", "{\"properties\":{\"status\":{}}}",
                    McpPublicationItemKind.CAPABILITY, ref, null, risk, "a".repeat(64), risk, 1);
        });
        service.setContractResolver(resolver);
    }

    private Map<String,Object> operation(String page, String name) {
        return Map.of("key", page, "title", name, "source", "service." + name, "capability", name, "pageKey", page);
    }

    @Test
    @SuppressWarnings("unchecked")
    void laterScansCannotExpandTheConfirmedScopeOrClearOutstandingReview() {
        var wb = identity(10L,"alice",55L,"CODEX");
        var first = service.reportFromMcp(wb,Map.of("projectCode","yudao-erp","stage","SELECTING_MODULES",
                "modules",List.of(Map.of("moduleKey","a","moduleName","订单"))));
        assertTrue(first.get("startPrompt").toString().contains("modules[].operations"));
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
                "capabilities", List.of(Map.of("name","list","title","查询","status","DONE")),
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
                                "pages", List.of(Map.of("pageKey", "purchase.order.create", "title", "新建采购单", "writeOperation", true)),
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

        // WorkBuddy awaitDecision immediately observes decisionReady=true
        Map<String, Object> awaited = service.awaitDecisionFromMcp(wb, "yudao-erp", 0);
        assertEquals(true, awaited.get("decisionReady"));

        // 4. Simulate > 5 minutes disconnection
        stored.get().setLastHeartbeatAt(LocalDateTime.now().minusMinutes(6));
        Map<String, Object> offlineView = service.getForConsole(dev, "yudao-erp");
        assertEquals(true, offlineView.get("disconnected"));
        assertTrue(String.valueOf(offlineView.get("resumePrompt")).contains("reachai_onboarding_checkpoint"));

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
        service.reportFromMcp(wb, Map.of(
                "projectCode", "yudao-erp",
                "stage", "READY_TO_OPEN",
                "modules", List.of(
                        Map.of("moduleKey","product","moduleName","商品中心","operations",List.of(operation("mall.product.list","productSearch"))),
                        Map.of("moduleKey","purchase","moduleName","采购订单","operations",List.of(operation("purchase.order.create","purchaseCreate")))),
                "logMessage", "全部模块已就绪"));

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
        var item = new ProjectOnboardingCheckpointService.CatalogPageSyncItem(
                "orders.list", "orders", "订单管理", "运营订单", "/orders", null, true, List.of(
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
    }

    @Test
    void ensureCatalogSyncedBackfillsMissingUnonboardedPagesAndReverseSyncsSinglePageChanges() {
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

        // Simulate legacy project where unselected module pages were never written to control_project_page
        pagesStore.removeIf(p -> p.getPageKey().startsWith("user."));
        assertEquals(1, pagesStore.size());

        service.ensureCatalogSynced("yudao-erp");
        assertEquals(3, pagesStore.size());
        assertEquals("AI_SCAN", pagesStore.stream().filter(p -> "user.profile".equals(p.getPageKey())).findFirst().orElseThrow().getSourceType());
        assertEquals("AI_SCAN", pagesStore.stream().filter(p -> "user.setting".equals(p.getPageKey())).findFirst().orElseThrow().getSourceType());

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
        service.recordCatalogPageUpsert("yudao-erp", new ProjectOnboardingCheckpointService.CatalogPageSyncItem(
                "extra.help", "help", "帮助中心", "帮助首页", "/help", "src/views/Help.vue", false, List.of()));
        assertTrue(service.readProjectSnapshot("yudao-erp").orElseThrow().pagesByKey().containsKey("extra.help"));

        service.recordCatalogPageDeleted("yudao-erp", "extra.help");
        assertFalse(service.readProjectSnapshot("yudao-erp").orElseThrow().pagesByKey().containsKey("extra.help"));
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
