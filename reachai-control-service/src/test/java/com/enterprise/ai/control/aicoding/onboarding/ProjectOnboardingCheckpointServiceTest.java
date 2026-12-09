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
