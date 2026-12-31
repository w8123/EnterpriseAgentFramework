package com.enterprise.ai.control.pageworkbench.application;

import com.enterprise.ai.control.aicoding.application.AiCodingTaskApplicationService;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.ConnectionView;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.TaskTargetView;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.TaskView;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService.OnboardingPageProjection;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService.OnboardingProjectSnapshot;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageAccessCenterOverviewView;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ActionView;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageView;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PublishedWorkflowView;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PageAccessCenterOverviewApplicationServiceTest {

    private final PageCatalogApplicationService pageCatalog =
            mock(PageCatalogApplicationService.class);
    private final PageAnalysisApplicationService pageAnalysis =
            mock(PageAnalysisApplicationService.class);
    private final AiCodingTaskApplicationService taskService =
            mock(AiCodingTaskApplicationService.class);
    private final PageWorkbenchPublishedApplicationService publishedService =
            mock(PageWorkbenchPublishedApplicationService.class);
    private final PageMapSummaryApplicationService pageMapSummaryService =
            mock(PageMapSummaryApplicationService.class);

    private PageAccessCenterOverviewApplicationService service;

    @BeforeEach
    void setUp() {
        service = new PageAccessCenterOverviewApplicationService(
                pageCatalog,
                pageAnalysis,
                taskService,
                publishedService,
                pageMapSummaryService);
        when(pageCatalog.listPages(any(), anyBoolean()))
                .thenReturn(List.of(page()));
        when(pageAnalysis.list(any(), isNull(), isNull()))
                .thenReturn(List.of());
        when(taskService.list(isNull(), any(), isNull(), isNull(), anyInt()))
                .thenReturn(List.of());
        when(publishedService.list(any(), isNull())).thenReturn(List.of());
        when(pageMapSummaryService.summary(any(), any()))
                .thenReturn(new PageWorkbenchContract.PageMapSummaryView(
                        false, null, null, null, null, null));
    }

    @Test
    void onboardingSourceAndTimestampAreNotProofOfOpening() {
        LocalDateTime now = LocalDateTime.now();
        var unverified = new PageView(101L, 20L, "orders", "orders.list", "orders", "订单", "订单", null,
                "/orders", null, null, "AI_ONBOARDING", "ACTIVE", now, now, List.of(), List.of(action()));
        when(pageCatalog.listPages("orders", false)).thenReturn(List.of(unverified));
        assertThat(service.overview("orders").pages().get(0).stage()).isNotEqualTo("COMPLETE");
    }

    @Test
    void startsAtGoalSelectionWithoutInventingProgress() {
        PageAccessCenterOverviewView result = service.overview("orders");

        assertThat(result.schema())
                .isEqualTo(PageAccessCenterOverviewApplicationService.SCHEMA);
        assertThat(result.summary().discoveredCount()).isEqualTo(1);
        assertThat(result.catalogPages()).hasSize(1);
        assertThat(result.findings()).isEmpty();
        assertThat(result.tasks()).isEmpty();
        assertThat(result.pageMap().scanned()).isFalse();
        assertThat(result.pages()).singleElement().satisfies(journey -> {
            assertThat(journey.stage()).isEqualTo("GOAL_SELECTION");
            assertThat(journey.status()).isEqualTo("WAITING");
            assertThat(journey.currentStep()).isEqualTo(1);
            assertThat(journey.completedSteps()).isZero();
            assertThat(journey.nextAction().code()).isEqualTo("SELECT_GOAL");
        });
    }

    @Test
    void exposesWaitingUserAsPageActionRequired() {
        when(taskService.list(isNull(), any(), isNull(), isNull(), anyInt()))
                .thenReturn(List.of(task(
                        "implementation-1",
                        "CODE_IMPLEMENTATION",
                        "WAITING_USER",
                        List.of(pageTarget()))));

        PageAccessCenterOverviewView result = service.overview("orders");

        assertThat(result.pages()).singleElement().satisfies(journey -> {
            assertThat(journey.stage()).isEqualTo("AI_IMPLEMENTATION");
            assertThat(journey.status()).isEqualTo("ACTION_REQUIRED");
            assertThat(journey.currentStep()).isEqualTo(2);
            assertThat(journey.completedSteps()).isEqualTo(1);
            assertThat(journey.activeTaskId()).isEqualTo("implementation-1");
            assertThat(journey.nextAction().code()).isEqualTo("OPEN_TASK");
        });
        assertThat(result.summary().waitingCount()).isEqualTo(1);
        assertThat(result.summary().activeCount()).isZero();
    }

    @Test
    void requiresExplicitPublicationAfterAcceptedWorkflowTask() {
        when(taskService.list(isNull(), any(), isNull(), isNull(), anyInt()))
                .thenReturn(List.of(task(
                        "workflow-1",
                        "WORKFLOW_ENGINEERING",
                        "COMPLETED",
                        List.of(pageTarget()))));

        PageAccessCenterOverviewView result = service.overview("orders");

        assertThat(result.pages()).singleElement().satisfies(journey -> {
            assertThat(journey.stage()).isEqualTo("PUBLISH_CONFIRMATION");
            assertThat(journey.status()).isEqualTo("ACTION_REQUIRED");
            assertThat(journey.nextAction().code()).isEqualTo("PUBLISH_WORKFLOW");
            assertThat(journey.activeTaskId()).isEqualTo("workflow-1");
        });
    }

    @Test
    void completesOnlyForAcceptanceLockedToPublishedWorkflowVersion() {
        PublishedWorkflowView published = published();
        when(publishedService.list(any(), isNull()))
                .thenReturn(List.of(published));
        when(taskService.list(isNull(), any(), isNull(), isNull(), anyInt()))
                .thenReturn(List.of(task(
                        "acceptance-1",
                        "BROWSER_ACCEPTANCE",
                        "COMPLETED",
                        List.of(pageTarget(), workflowTarget(published)))));

        PageAccessCenterOverviewView result = service.overview("orders");

        assertThat(result.pages()).singleElement().satisfies(journey -> {
            assertThat(journey.stage()).isEqualTo("COMPLETE");
            assertThat(journey.status()).isEqualTo("COMPLETE");
            assertThat(journey.completedSteps()).isEqualTo(4);
            assertThat(journey.nextAction().code()).isEqualTo("VIEW_ONLINE");
        });
        assertThat(result.summary().completedCount()).isEqualTo(1);
    }

    @Test
    void newerAcceptedCodeImplementationSupersedesAnOlderPublishedWorkflow() {
        LocalDateTime publishedAt = LocalDateTime.of(2026, 8, 1, 12, 0);
        when(publishedService.list(any(), isNull()))
                .thenReturn(List.of(publishedAt(publishedAt)));
        when(taskService.list(isNull(), any(), isNull(), isNull(), anyInt()))
                .thenReturn(List.of(
                        taskAt(
                                "implementation-2",
                                "CODE_IMPLEMENTATION",
                                "COMPLETED",
                                List.of(pageTarget()),
                                publishedAt.plusHours(1)),
                        taskAt(
                                "workflow-1",
                                "WORKFLOW_ENGINEERING",
                                "COMPLETED",
                                List.of(pageTarget()),
                                publishedAt.minusHours(1))));

        PageAccessCenterOverviewView result = service.overview("orders");

        assertThat(result.pages()).singleElement().satisfies(journey -> {
            assertThat(journey.stage()).isEqualTo("AI_IMPLEMENTATION");
            assertThat(journey.status()).isEqualTo("ACTION_REQUIRED");
            assertThat(journey.nextAction().code()).isEqualTo("START_WORKFLOW_ENGINEERING");
            assertThat(journey.activeTaskId()).isEqualTo("implementation-2");
            assertThat(journey.workflowId()).isNull();
        });
    }

    @Test
    void olderCodeImplementationDoesNotSupersedeANewerPublication() {
        LocalDateTime publishedAt = LocalDateTime.of(2026, 8, 1, 12, 0);
        when(publishedService.list(any(), isNull()))
                .thenReturn(List.of(publishedAt(publishedAt)));
        when(taskService.list(isNull(), any(), isNull(), isNull(), anyInt()))
                .thenReturn(List.of(taskAt(
                        "implementation-1",
                        "CODE_IMPLEMENTATION",
                        "COMPLETED",
                        List.of(pageTarget()),
                        publishedAt.minusMinutes(1))));

        PageAccessCenterOverviewView result = service.overview("orders");

        assertThat(result.pages()).singleElement().satisfies(journey -> {
            assertThat(journey.stage()).isEqualTo("REAL_ACCEPTANCE");
            assertThat(journey.nextAction().code()).isEqualTo("START_ACCEPTANCE");
            assertThat(journey.workflowId()).isEqualTo("workflow-1");
        });
    }

    @Test
    void doesNotTreatRuntimeFailureAsAnUnpublishedPage() {
        when(publishedService.list(any(), isNull()))
                .thenThrow(new IllegalStateException("runtime down"));

        PageAccessCenterOverviewView result = service.overview("orders");

        assertThat(result.runtimeAvailable()).isFalse();
        assertThat(result.pages()).singleElement().satisfies(journey -> {
            assertThat(journey.status()).isEqualTo("UNAVAILABLE");
            assertThat(journey.nextAction().code()).isEqualTo("REFRESH_STATUS");
            assertThat(journey.nextAction().enabled()).isFalse();
        });
        assertThat(result.summary().unavailableCount()).isEqualTo(1);
        assertThat(result.summary().waitingCount()).isZero();
    }

    @Test
    void keepsActiveAcceptanceInOneTopSummaryBucketWhenRuntimeIsUnavailable() {
        PublishedWorkflowView published = published();
        when(publishedService.list(any(), isNull()))
                .thenThrow(new IllegalStateException("runtime down"));
        when(taskService.list(isNull(), any(), isNull(), isNull(), anyInt()))
                .thenReturn(List.of(task(
                        "acceptance-running",
                        "BROWSER_ACCEPTANCE",
                        "RUNNING",
                        List.of(pageTarget(), workflowTarget(published)))));

        PageAccessCenterOverviewView result = service.overview("orders");

        assertThat(result.pages()).singleElement().satisfies(journey -> {
            assertThat(journey.stage()).isEqualTo("REAL_ACCEPTANCE");
            assertThat(journey.status()).isEqualTo("ACTIVE");
            assertThat(journey.currentStep()).isEqualTo(4);
            assertThat(journey.completedSteps()).isEqualTo(3);
        });
        assertThat(result.summary().awaitingAcceptanceCount()).isEqualTo(1);
        assertThat(result.summary().activeCount()).isZero();
        assertThat(result.summary().waitingCount()).isZero();
        assertThat(result.summary().unavailableCount()).isZero();
    }

    @Test
    void unifiesPlanAOnboardingOpenedInProgressReadyAndScannedOnlyPages() {
        ProjectOnboardingCheckpointService checkpointService = mock(ProjectOnboardingCheckpointService.class);
        service.setOnboardingCheckpointService(checkpointService);

        LocalDateTime now = LocalDateTime.of(2026, 12, 11, 10, 0);
        PageView openedPage = new PageView(
                101L, 20L, "mall", "mall.cart", "cart", "购物车管理", "购物车", null,
                "/cart", "http://localhost:8080/cart", "src/views/Cart.vue",
                "AI_ONBOARDING", "ACTIVE", now, now, List.of(), List.of(action()));
        PageView readyPage = new PageView(
                102L, 20L, "mall", "mall.order", "order", "我的订单", "我的订单", null,
                "/order", "http://localhost:8080/order", "src/views/Order.vue",
                "AI_ONBOARDING", "ACTIVE", now, now, List.of(), List.of(action()));
        PageView inProgressPage = new PageView(
                103L, 20L, "mall", "mall.address", "address", "收货地址", "地址列表", null,
                "/address", "http://localhost:8080/address", "src/views/Address.vue",
                "AI_SCAN", "ACTIVE", now, null, List.of(), List.of());
        PageView scannedOnlyPage = new PageView(
                104L, 20L, "mall", "user.profile", "user-profile", "个人中心", "个人中心", null,
                "/user", "http://localhost:8080/user", "src/views/User.vue",
                "AI_SCAN", "ACTIVE", now, null, List.of(), List.of());

        when(pageCatalog.listPages("mall", false))
                .thenReturn(List.of(openedPage, readyPage, inProgressPage, scannedOnlyPage));
        when(checkpointService.readProjectSnapshot("mall")).thenReturn(Optional.of(
                new OnboardingProjectSnapshot(20L, "mall", "RETROFITTING", "admin", now, Map.of(
                        "mall.cart", new OnboardingPageProjection("cart", "购物车管理", "OPENED", true, "mall.cart", "购物车", "/cart", null, "DONE", true, false, false, false),
                        "mall.order", new OnboardingPageProjection("order", "我的订单", "DONE", true, "mall.order", "我的订单", "/order", null, "DONE", false, true, false, false),
                        "mall.address", new OnboardingPageProjection("address", "收货地址", "QUEUED", true, "mall.address", "地址列表", "/address", null, "IDLE", false, false, true, false),
                        "user.profile", new OnboardingPageProjection("user-profile", "个人中心", "SKIPPED", false, "user.profile", "个人中心", "/user", null, "IDLE", false, false, false, true)
                ))));

        PageAccessCenterOverviewView result = service.overview("mall");

        assertThat(result.summary().discoveredCount()).isEqualTo(4);
        assertThat(result.summary().completedCount()).isEqualTo(1);
        assertThat(result.summary().activeCount()).isEqualTo(1);
        assertThat(result.summary().waitingCount()).isEqualTo(2);

        Map<String, PageWorkbenchContract.PageAccessJourneyView> byKey = result.pages().stream()
                .collect(java.util.stream.Collectors.toMap(
                        PageWorkbenchContract.PageAccessJourneyView::pageKey, item -> item));

        assertThat(byKey.get("mall.cart")).satisfies(j -> {
            assertThat(j.stage()).isEqualTo("COMPLETE");
            assertThat(j.status()).isEqualTo("COMPLETE");
            assertThat(j.completedSteps()).isEqualTo(4);
            assertThat(j.statusLabel()).isEqualTo("已接入");
            assertThat(j.nextAction().code()).isEqualTo("VIEW_PAGE_CAPABILITIES");
        });
        assertThat(byKey.get("mall.order")).satisfies(j -> {
            assertThat(j.stage()).isEqualTo("PUBLISH_CONFIRMATION");
            assertThat(j.status()).isEqualTo("ACTION_REQUIRED");
            assertThat(j.statusLabel()).isEqualTo("待确认开放");
            assertThat(j.nextAction().code()).isEqualTo("OPEN_ONBOARDING_WORKBENCH");
        });
        assertThat(byKey.get("mall.address")).satisfies(j -> {
            assertThat(j.stage()).isEqualTo("AI_IMPLEMENTATION");
            assertThat(j.status()).isEqualTo("ACTIVE");
            assertThat(j.statusLabel()).isEqualTo("模块接入中");
            assertThat(j.nextAction().code()).isEqualTo("OPEN_ONBOARDING_WORKBENCH");
        });
        assertThat(byKey.get("user.profile")).satisfies(j -> {
            assertThat(j.stage()).isEqualTo("GOAL_SELECTION");
            assertThat(j.status()).isEqualTo("WAITING");
            assertThat(j.statusLabel()).isEqualTo("该页面未接入");
            assertThat(j.nextAction().code()).isEqualTo("OPEN_ONBOARDING_WORKBENCH");
        });
    }

    @Test
    void marksRunningPageTaskAsDisconnectedWhenConnectionTimedOut() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 11, 10, 0);
        TaskView timedOutTask = new TaskView(
                "impl-disconnected",
                20L,
                "orders",
                "BUSINESS_PAGE_WORKBENCH",
                "CODE_IMPLEMENTATION",
                "v1",
                "CODEX",
                "EXTERNAL_CLIENT", null, null, null, null,
                "接入订单列表",
                "实现筛选动作",
                "READ_WRITE",
                "RUNNING",
                "contract",
                "v1",
                "AI 已暂停当前会话",
                "tester",
                now,
                null,
                null,
                now,
                now,
                new ConnectionView("TIMED_OUT", "LEASE_EXPIRED", "CODEX", "mcp:1",
                        null, now, now, now.minusMinutes(1), now.plusHours(24), null),
                List.of(pageTarget()),
                List.of());
        when(taskService.list(isNull(), any(), isNull(), isNull(), anyInt()))
                .thenReturn(List.of(timedOutTask));

        PageAccessCenterOverviewView result = service.overview("orders");

        assertThat(result.pages()).singleElement().satisfies(journey -> {
            assertThat(journey.stage()).isEqualTo("AI_IMPLEMENTATION");
            assertThat(journey.status()).isEqualTo("ACTION_REQUIRED");
            assertThat(journey.statusLabel()).isEqualTo("已断开");
            assertThat(journey.title()).contains("已断开");
            assertThat(journey.nextAction().code()).isEqualTo("OPEN_TASK");
        });
    }

    private PageView page() {
        LocalDateTime now = LocalDateTime.of(2026, 8, 1, 10, 0);
        return new PageView(
                10L,
                20L,
                "orders",
                "orders.list",
                "orders",
                "订单管理",
                "订单列表",
                "查看并维护订单",
                "/orders",
                "http://localhost:5173/orders",
                "src/pages/orders.vue",
                "SDK",
                "ACTIVE",
                now,
                now,
                List.of(),
                List.of(action()));
    }

    private ActionView action() {
        return new ActionView(
                11L,
                10L,
                20L,
                "orders",
                "orders.list",
                "getPageState",
                "读取页面状态",
                null,
                "QUERY",
                "READ",
                false,
                null,
                null,
                null,
                null,
                List.of(),
                "src/pages/orders.vue",
                "SDK",
                "ACTIVE",
                null,
                null, null);
    }

    private TaskView task(
            String taskId,
            String taskKind,
            String status,
            List<TaskTargetView> targets) {
        LocalDateTime now = LocalDateTime.of(2026, 8, 1, 11, 0);
        return taskAt(taskId, taskKind, status, targets, now);
    }

    private TaskView taskAt(
            String taskId,
            String taskKind,
            String status,
            List<TaskTargetView> targets,
            LocalDateTime now) {
        return new TaskView(
                taskId,
                20L,
                "orders",
                "BUSINESS_PAGE_WORKBENCH",
                taskKind,
                "v1",
                "CODEX",
                "EXTERNAL_CLIENT", null, null, null, null,
                "处理订单列表",
                "完成订单列表页面接入",
                "READ_WRITE",
                status,
                "contract",
                "v1",
                "等待当前活动继续",
                "tester",
                now,
                null,
                "COMPLETED".equals(status) ? now : null,
                now,
                now,
                new ConnectionView(
                        "ACTIVE", null, "CODEX", "session",
                        null, now, now, null, null, null),
                targets,
                List.of());
    }

    private TaskTargetView pageTarget() {
        return new TaskTargetView(
                1L,
                "PAGE",
                "orders.list",
                "PRIMARY",
                "READ_ONLY",
                JsonNodeFactory.instance.objectNode());
    }

    private TaskTargetView workflowTarget(PublishedWorkflowView published) {
        return new TaskTargetView(
                2L,
                "WORKFLOW",
                published.workflowId(),
                "RELATED",
                "READ_ONLY",
                JsonNodeFactory.instance.objectNode()
                        .put("workflowVersionId", published.workflowVersionId())
                        .put("workflowVersion", published.workflowVersion()));
    }

    private PublishedWorkflowView published() {
        return publishedAt(LocalDateTime.of(2026, 8, 1, 12, 0));
    }

    private PublishedWorkflowView publishedAt(LocalDateTime now) {
        return new PublishedWorkflowView(
                "orders.list",
                "workflow-1",
                "orders-page-assistant",
                "订单页面助手",
                "帮助用户查询并维护订单",
                "ACTIVE",
                101L,
                "v1.0.0",
                "tester",
                now,
                "agent-1",
                "orders-agent",
                "订单智能体",
                201L,
                1,
                "model-orders",
                "orders_page_assistant",
                "WRITE",
                "orders:write",
                0,
                null,
                null,
                null,
                null);
    }
}
