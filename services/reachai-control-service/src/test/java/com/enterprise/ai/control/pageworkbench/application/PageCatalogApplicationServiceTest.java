package com.enterprise.ai.control.pageworkbench.application;

import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingPageCatalogPort.ActionSyncSpec;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingPageCatalogPort.PageSyncSpec;
import com.enterprise.ai.control.pageworkbench.domain.PageWorkbenchValues.PageSource;
import com.enterprise.ai.control.pageworkbench.persistence.PageActionEffectGenerationMapper;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ActionInput;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ManualPageCommand;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageReport;
import com.enterprise.ai.control.pageworkbench.persistence.PageActionEntity;
import com.enterprise.ai.control.pageworkbench.persistence.PageActionMapper;
import com.enterprise.ai.control.pageworkbench.persistence.PageResourceMapper;
import com.enterprise.ai.control.pageworkbench.persistence.ProjectPageEntity;
import com.enterprise.ai.control.pageworkbench.persistence.ProjectPageMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PageCatalogApplicationServiceTest {

    private static final class Fixture {
        final ProjectPageMapper pages = mock(ProjectPageMapper.class);
        final PageActionMapper actions = mock(PageActionMapper.class);
        final PageResourceMapper resources = mock(PageResourceMapper.class);
        final PageActionEffectGenerationMapper generations = mock(PageActionEffectGenerationMapper.class);
        final InitialPageModulePort modules = mock(InitialPageModulePort.class);
        final ProjectPageEntity page = new ProjectPageEntity();
        final PageActionEntity action = new PageActionEntity();
        final PageCatalogApplicationService service;

        Fixture(String source) {
            var client = mock(PageWorkbenchProjectPort.class);
            when(client.getProjectById(7L)).thenReturn(Map.of("projectCode", "mall"));
            service = new PageCatalogApplicationService(pages, resources, actions, new ObjectMapper(), client);
            service.setEffectGenerations(generations);
            service.setInitialPageModules(modules);
            service.setTransactions(org.springframework.transaction.support.TransactionOperations.withoutTransaction());
            page.setId(1L); page.setProjectId(7L); page.setProjectCode("mall"); page.setPageKey("order");
            page.setName("订单"); page.setRoutePattern("/order"); page.setSourceType(source);
            page.setLifecycleStatus("ACTIVE");
            action.setId(2L); action.setPageId(1L); action.setProjectId(7L); action.setProjectCode("mall");
            action.setPageKey("order"); action.setActionKey("submit"); action.setTitle("提交订单");
            action.setActionType("PAGE_ACTION"); action.setStatus("ACTIVE"); action.setSourceType(source);
            action.setRiskLevel("WRITE"); action.setConfirmRequired(true); action.setSubmitPolicy("PAGE_CONFIRM");
            action.setInputSchemaJson("{\"required\":[\"orderId\"]}"); action.setPermissionKey("mall:order:submit");
            action.setAllowedAgentIdsJson("[\"orders\"]");
            when(pages.selectOne(any())).thenReturn(page);
            when(actions.selectOne(any())).thenReturn(action);
            when(actions.selectList(any())).thenReturn(List.of(action));
        }

        ManualPageCommand manual(Long id, List<ActionInput> inputs, String module) {
            return new ManualPageCommand(7L, "order", "other", "其他", "人工页面", null, "/manually-changed",
                    null, null, List.of(), inputs, id, module, false);
        }

        void report(String title, String route, String policy, boolean confirmed) {
            var seed = new ActionSyncSpec("submit", title, "READ", false, policy, confirmed);
            var spec = new PageSyncSpec("order", "订单履约", "order", "订单", route, null, List.of(seed), true);
            service.syncSelectedModulePages(7L, "mall", null, List.of(spec), LocalDateTime.now());
        }
    }

    private static ActionInput actionInput(String key) {
        return new ActionInput(key, key, null, "PAGE_ACTION", "READ", false, null,
                null, null, null, null, null, null);
    }

    @Test
    void manualCreateBindsTheFormalModuleButCannotSilentlyReplaceAnExistingPage() {
        var f = new Fixture("MANUAL");
        var create = f.manual(null, List.of(), "module-a");
        var lock = mock(Runnable.class);
        var assign = mock(java.util.function.LongConsumer.class);
        when(f.modules.prepare(7L,"mall","module-a")).thenReturn(new InitialPageModulePort.Prepared(lock,assign));
        assertThrows(IllegalArgumentException.class, () -> f.service.createManualPage("mall", create));
        assertThrows(IllegalArgumentException.class, () -> f.service.createManualPage("mall", f.manual(99L, List.of(), null)));
        assertThrows(IllegalArgumentException.class, () -> f.service.createManualPage("mall", f.manual(1L, List.of(), "other")));
        verifyNoInteractions(f.actions, f.resources, assign);
        when(f.pages.selectOne(any())).thenReturn(null, f.page);
        when(f.pages.insert(any(ProjectPageEntity.class))).thenAnswer(inv -> {
            ((ProjectPageEntity) inv.getArgument(0)).setId(1L);
            return 1;
        });
        f.service.createManualPage("mall", create);
        var order = org.mockito.Mockito.inOrder(lock, f.pages, assign);
        order.verify(lock, org.mockito.Mockito.times(2)).run();
        order.verify(f.pages).insert(any(ProjectPageEntity.class));
        order.verify(assign).accept(1L);
        f.service.createManualPage("mall", f.manual(1L, null, null));
        assertEquals("人工页面", f.page.getName());
        verify(f.generations).invalidatePage(1L);
    }

    @Test
    void supplementingAnExternalPageOnlyWritesManualActionsAndRejectsReservedKeys() {
        for (String source : List.of("SDK", "AI_ONBOARDING", "AI_SCAN")) {
            var f = new Fixture(source);
            var conflicting = f.manual(1L, List.of(actionInput("submit")), null);
            assertThrows(IllegalArgumentException.class, () -> f.service.createManualPage("mall", conflicting));
            var missingEditIdentity = new PageReport("order", null, null, "旧入口", null, "/legacy", null, null, null,
                    List.of(actionInput("submit")));
            assertThrows(IllegalArgumentException.class,
                    () -> f.service.upsertPageCatalog(7L, "mall", missingEditIdentity, PageSource.MANUAL, false));
            when(f.actions.selectOne(any())).thenReturn(null);
            f.service.createManualPage("mall", f.manual(1L, List.of(actionInput("download")), null));
            assertEquals(source, f.page.getSourceType());
            assertEquals("/order", f.page.getRoutePattern());
            assertEquals("订单", f.page.getName());
            assertEquals(source, f.action.getSourceType());
            assertEquals("[\"orders\"]", f.action.getAllowedAgentIdsJson());
            verify(f.pages, never()).updateById(any(ProjectPageEntity.class));
            verify(f.actions, never()).deleteById(2L);
            verify(f.resources, never()).delete(any());
            verifyNoInteractions(f.generations);
            var captured = ArgumentCaptor.forClass(PageActionEntity.class);
            verify(f.actions).insert(captured.capture());
            assertEquals("MANUAL", captured.getValue().getSourceType());
            assertEquals("download", captured.getValue().getActionKey());
        }
    }

    @Test
    void registrationCanAppendWithoutRemovingOtherManualActions() {
        var f = new Fixture("MANUAL");
        when(f.actions.selectOne(any())).thenReturn(null);
        f.service.createManualPage("mall", new ManualPageCommand(7L, "order", null, null, "订单", null,
                null, null, null, null, List.of(actionInput("extra")), 1L, null, true));
        verify(f.actions, never()).deleteById(2L);
        verify(f.actions).insert(any(PageActionEntity.class));
        verifyNoInteractions(f.generations);
    }

    @Test
    void checkpointCannotRestoreAnArchivedPageAndProjectionOnlyUsesActiveDeclarations() {
        var f = new Fixture("AI_SCAN");
        f.page.setLifecycleStatus("ARCHIVED");
        var scan = new PageSyncSpec("order", "订单", "order", "订单", "/old", null, List.of(), false);
        f.service.syncSelectedModulePages(7L, "mall", null, List.of(scan), LocalDateTime.now());
        f.report("新增动作", "/old", "PAGE_CONFIRM", true);
        verify(f.pages, never()).updateById(any(ProjectPageEntity.class));
        verifyNoInteractions(f.actions);
        assertEquals(true, f.service.currentCatalogPage("mall", "order").isEmpty());
        f.page.setLifecycleStatus("ACTIVE");
        var projected = f.service.currentCatalogPage("mall", "order").orElseThrow();
        assertEquals("PAGE_CONFIRM", projected.actions().get(0).submitPolicy());
        f.action.setStatus("INACTIVE");
        assertEquals(List.of(), f.service.currentCatalogPage("mall", "order").orElseThrow().actions());
    }

    @Test
    void onboardingCannotRewriteSdkOrManualDeclarationsAndPolicyChangesInvalidateOnlyTheAction() {
        for (String source : List.of("SDK", "MANUAL")) {
            var f = new Fixture(source);
            f.report("替换标题", "/other", "AUTO", false);
            assertEquals("/order", f.page.getRoutePattern());
            assertEquals("提交订单", f.action.getTitle());
            assertEquals("PAGE_CONFIRM", f.action.getSubmitPolicy());
            verifyNoInteractions(f.generations);
            assertThrows(IllegalArgumentException.class, () -> f.report("提交", "/other", "AUTO", true));
            f.report("提交", "/other", "DRAFT_APPROVAL", true);
            f.report("提交", "/other", "DRAFT_APPROVAL", true);
            assertEquals(source, f.action.getSourceType());
            assertEquals("WRITE", f.action.getRiskLevel());
            assertEquals("DRAFT_APPROVAL", f.action.getSubmitPolicy());
            assertEquals(true, f.action.getConfirmRequired());
            verify(f.generations).invalidateAction(2L);
            verify(f.generations, never()).invalidatePage(1L);
        }
    }

    @Test
    void onboardingChangesInvalidateReviewsWithoutLosingSchemaPolicyOrInactiveStatus() {
        var f = new Fixture("AI_ONBOARDING");
        f.action.setStatus("INACTIVE");
        f.action.setSubmitPolicy("DRAFT_APPROVAL");
        f.report("送审订单", "/change", "AUTO", false);
        f.report("送审订单", "/change", "AUTO", false);
        assertEquals("INACTIVE", f.action.getStatus());
        assertEquals("WRITE", f.action.getRiskLevel());
        assertEquals("DRAFT_APPROVAL", f.action.getSubmitPolicy());
        assertEquals(true, f.action.getConfirmRequired());
        assertEquals("mall:order:submit", f.action.getPermissionKey());
        assertEquals("{\"required\":[\"orderId\"]}", f.action.getInputSchemaJson());
        assertEquals("[\"orders\"]", f.action.getAllowedAgentIdsJson());
        verify(f.generations).invalidatePage(1L);
        verify(f.generations).invalidateAction(2L);
    }

    @Test
    void reviewedGenerationChangesForRouteAbaButNotIdenticalSdkReports() {
        var pages = mock(ProjectPageMapper.class);
        var actions = mock(PageActionMapper.class);
        var resources = mock(PageResourceMapper.class);
        var generations = mock(com.enterprise.ai.control.pageworkbench.persistence.PageActionEffectGenerationMapper.class);
        var service = new PageCatalogApplicationService(pages, resources, actions, new ObjectMapper(), mock(PageWorkbenchProjectPort.class));
        service.setEffectGenerations(generations);
        var page = new ProjectPageEntity();
        page.setId(1L); page.setProjectId(7L); page.setProjectCode("mall"); page.setPageKey("profile");
        page.setName("Profile"); page.setRoutePattern("/a"); page.setSourceType("SDK"); page.setLifecycleStatus("ACTIVE");
        var action = new PageActionEntity();
        action.setId(2L); action.setPageId(1L); action.setProjectId(7L); action.setProjectCode("mall"); action.setPageKey("profile");
        action.setActionKey("fill"); action.setTitle("Fill"); action.setActionType("PAGE_ACTION"); action.setRiskLevel("READ");
        action.setConfirmRequired(false); action.setSourceType("SDK"); action.setStatus("ACTIVE");
        action.setInputSchemaJson("{}"); action.setOutputSchemaJson("{}"); action.setSampleArgsJson("{}"); action.setAllowedAgentIdsJson("[]");
        when(pages.selectOne(any())).thenReturn(page);
        when(actions.selectOne(any())).thenReturn(action);
        when(actions.selectList(any())).thenReturn(List.of(action));
        when(resources.selectList(any())).thenReturn(List.of());
        var input = new ActionInput("fill", "Fill", null, "PAGE_ACTION", "READ", false,
                null, null, null, null, List.of(), null, null);
        for (String route : List.of("/a", "/b", "/a")) {
            service.upsertPageCatalog(7L, "mall", new PageReport("profile", null, null, "Profile", null,
                    route, null, null, null, List.of(input)), com.enterprise.ai.control.pageworkbench.domain.PageWorkbenchValues.PageSource.SDK, false);
        }
        verify(generations, org.mockito.Mockito.times(2)).invalidatePage(1L);
        verify(generations, never()).invalidateAction(2L);
    }

    @Test
    void actionLookupRejectsCaseFoldedOrInconsistentDatabaseRows() {
        var pages = mock(ProjectPageMapper.class);
        var actions = mock(PageActionMapper.class);
        var service = new PageCatalogApplicationService(pages, mock(PageResourceMapper.class), actions,
                new ObjectMapper(), mock(PageWorkbenchProjectPort.class));
        var page = new ProjectPageEntity();
        page.setId(1L); page.setProjectCode("mall"); page.setPageKey("profile"); page.setLifecycleStatus("ACTIVE");
        var action = new PageActionEntity();
        action.setPageId(1L); action.setProjectCode("mall"); action.setPageKey("profile");
        action.setActionKey("profile.fill"); action.setStatus("ACTIVE");
        when(pages.selectOne(any())).thenReturn(page);
        when(pages.selectById(1L)).thenReturn(page);
        when(actions.selectOne(any())).thenReturn(action);
        assertEquals(true, service.findAction(" mall ", " profile ", " profile.fill ").isPresent());
        assertEquals(true, service.findActiveActionAndPageForUpdate(" mall ", " profile ", " profile.fill ").isPresent());
        for (List<String> mismatched : List.of(
                List.of("MALL", "profile", "profile.fill"),
                List.of("mall", "PROFILE", "profile.fill"),
                List.of("mall", "profile", "PROFILE.FILL"),
                List.of("other-project", "profile", "profile.fill"))) {
            assertEquals(true, service.findAction(mismatched.get(0), mismatched.get(1), mismatched.get(2)).isEmpty());
            assertEquals(true, service.findActiveActionAndPageForUpdate(mismatched.get(0), mismatched.get(1), mismatched.get(2)).isEmpty());
        }
        action.setProjectCode("MALL");
        assertEquals(true, service.findActiveActionAndPageForUpdate("mall", "profile", "profile.fill").isEmpty());
        action.setProjectCode("mall"); action.setPageKey("PROFILE");
        assertEquals(true, service.findActiveActionAndPageForUpdate("mall", "profile", "profile.fill").isEmpty());
        action.setPageKey("profile"); action.setPageId(2L);
        assertEquals(true, service.findAction("mall", "profile", "profile.fill").isEmpty());
        assertEquals(true, service.findActiveActionAndPageForUpdate("mall", "profile", "profile.fill").isEmpty());
        action.setPageId(1L); page.setProjectCode("MALL");
        assertEquals(true, service.findAction("mall", "profile", "profile.fill").isEmpty());
        page.setProjectCode("mall"); page.setPageKey("PROFILE");
        assertEquals(true, service.findAction("mall", "profile", "profile.fill").isEmpty());
    }

    @Test
    void sdkReportsCannotClearOrEraseAnExistingConfirmationFloor() {
        var pageMapper = mock(ProjectPageMapper.class);
        var resources = mock(PageResourceMapper.class);
        var actions = mock(PageActionMapper.class);
        var service = new PageCatalogApplicationService(pageMapper, resources, actions, new ObjectMapper(),
                mock(PageWorkbenchProjectPort.class));
        var page = new ProjectPageEntity();
        page.setId(41L); page.setProjectId(7L); page.setProjectCode("orders"); page.setPageKey("orders.list");
        page.setSourceType("SDK"); page.setLifecycleStatus("ACTIVE");
        var action = new PageActionEntity();
        action.setId(91L); action.setPageId(41L); action.setProjectId(7L); action.setProjectCode("orders");
        action.setPageKey("orders.list"); action.setActionKey("change"); action.setSourceType("SDK");
        action.setStatus("ACTIVE"); action.setConfirmRequired(true); action.setRiskLevel("WRITE");
        action.setAllowedAgentIdsJson("[\"trusted-agent\"]");
        when(pageMapper.selectOne(any())).thenReturn(page);
        when(pageMapper.selectById(41L)).thenReturn(page);
        when(actions.selectOne(any())).thenReturn(action);
        when(actions.selectList(any())).thenReturn(List.of(action));
        when(resources.selectList(any())).thenReturn(List.of());
        var noConfirmation = new ActionInput("change", "Change", null, "PAGE_ACTION", "READ", false,
                null, null, null, null, List.of(), null, null);
        service.upsertPageCatalog(7L, "orders", new PageReport("orders.list", null, null, "Orders", null,
                "/orders", null, null, null, List.of(noConfirmation)), com.enterprise.ai.control.pageworkbench.domain.PageWorkbenchValues.PageSource.SDK, false);
        assertEquals(Boolean.TRUE, action.getConfirmRequired());
        assertEquals("WRITE", action.getRiskLevel());
        assertEquals("[\"trusted-agent\"]", action.getAllowedAgentIdsJson());
        service.upsertPageCatalog(7L, "orders", new PageReport("orders.list", null, null, "Orders", null,
                "/orders", null, null, null, List.of()), com.enterprise.ai.control.pageworkbench.domain.PageWorkbenchValues.PageSource.SDK, true);
        assertEquals("INACTIVE", action.getStatus());
        verify(actions, never()).deleteById(91L);
        service.upsertPageCatalog(7L, "orders", new PageReport("orders.list", null, null, "Orders", null,
                "/orders", null, null, null, List.of(noConfirmation)), com.enterprise.ai.control.pageworkbench.domain.PageWorkbenchValues.PageSource.SDK, false);
        assertEquals("INACTIVE", action.getStatus());
        assertEquals(Boolean.TRUE, action.getConfirmRequired());
        assertEquals("[\"trusted-agent\"]", action.getAllowedAgentIdsJson());
    }

    @Test
    void rejectsNonHttpBusinessPageUrl() {
        ProjectPageMapper pageMapper = mock(ProjectPageMapper.class);
        PageResourceMapper resourceMapper = mock(PageResourceMapper.class);
        PageActionMapper actionMapper = mock(PageActionMapper.class);
        PageWorkbenchProjectPort capabilityClient =
                mock(PageWorkbenchProjectPort.class);
        when(capabilityClient.getProjectById(7L))
                .thenReturn(Map.of("projectId", 7L, "projectCode", "orders"));
        PageCatalogApplicationService service = new PageCatalogApplicationService(
                pageMapper,
                resourceMapper,
                actionMapper,
                new ObjectMapper(),
                capabilityClient);
        service.setTransactions(org.springframework.transaction.support.TransactionOperations.withoutTransaction());

        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> service.createManualPage(
                        "orders",
                        new ManualPageCommand(
                                7L,
                                "orders.list",
                                "orders",
                                "订单",
                                "订单列表",
                                null,
                                "/orders",
                                "javascript:alert(1)",
                                "src/views/orders/List.vue",
                                List.of(),
                                List.of(), null, null, false)));

        assertEquals(
                "businessPageUrl must be an absolute HTTP(S) business page URL",
                error.getMessage());
        verify(pageMapper, never()).insert(any());
    }

    @Test
    void rejectsAProjectIdThatDoesNotMatchTheRouteProjectCode() {
        ProjectPageMapper pageMapper = mock(ProjectPageMapper.class);
        PageResourceMapper resourceMapper = mock(PageResourceMapper.class);
        PageActionMapper actionMapper = mock(PageActionMapper.class);
        PageWorkbenchProjectPort capabilityClient =
                mock(PageWorkbenchProjectPort.class);
        when(capabilityClient.getProjectById(7L))
                .thenReturn(Map.of("projectId", 7L, "projectCode", "inventory"));
        PageCatalogApplicationService service = new PageCatalogApplicationService(
                pageMapper,
                resourceMapper,
                actionMapper,
                new ObjectMapper(),
                capabilityClient);

        assertThrows(IllegalArgumentException.class, () -> service.createManualPage(
                "orders",
                new ManualPageCommand(
                        7L,
                        "orders.list",
                        "orders",
                        "订单",
                        "订单列表",
                        null,
                        "/orders",
                        null,
                        "src/views/orders/List.vue",
                        List.of(),
                        List.of(), null, null, false)));

        verifyNoInteractions(pageMapper, resourceMapper, actionMapper);
    }

    @Test
    void scanCannotOverwriteManualPageOrActionContracts() {
        ProjectPageMapper pageMapper = mock(ProjectPageMapper.class);
        PageResourceMapper resourceMapper = mock(PageResourceMapper.class);
        PageActionMapper actionMapper = mock(PageActionMapper.class);
        PageWorkbenchProjectPort capabilityClient =
                mock(PageWorkbenchProjectPort.class);
        PageCatalogApplicationService service = new PageCatalogApplicationService(
                pageMapper,
                resourceMapper,
                actionMapper,
                new ObjectMapper(),
                capabilityClient);
        ProjectPageEntity page = new ProjectPageEntity();
        page.setId(41L);
        page.setProjectId(7L);
        page.setProjectCode("orders");
        page.setPageKey("orders.list");
        page.setName("人工确认的订单页");
        page.setSourceType("MANUAL");
        page.setLifecycleStatus("ACTIVE");
        when(pageMapper.selectOne(any())).thenReturn(page);
        PageActionEntity manualAction = new PageActionEntity();
        manualAction.setId(91L);
        manualAction.setPageId(41L);
        manualAction.setActionKey("search");
        manualAction.setSourceType("MANUAL");
        when(actionMapper.selectList(any())).thenReturn(List.of(manualAction));
        when(actionMapper.selectOne(any())).thenReturn(manualAction);

        service.applyPageMap(
                7L,
                "orders",
                "INCREMENTAL",
                LocalDateTime.of(2026, 7, 25, 10, 0),
                List.of(new PageReport(
                        "orders.list",
                        "orders",
                        "订单",
                        "扫描名称",
                        null,
                        "/orders",
                        null,
                        "src/views/orders/List.vue",
                        List.of(),
                        List.of(new ActionInput(
                                "search",
                                "扫描动作",
                                null,
                                "PAGE_ACTION",
                                "READ",
                                false,
                                null,
                                null,
                                null,
                                null,
                                List.of(),
                                null,
                                null)))));

        ArgumentCaptor<ProjectPageEntity> pageCaptor =
                ArgumentCaptor.forClass(ProjectPageEntity.class);
        verify(pageMapper).updateById(pageCaptor.capture());
        assertEquals("人工确认的订单页", pageCaptor.getValue().getName());
        assertEquals("MANUAL", pageCaptor.getValue().getSourceType());
        assertEquals(LocalDateTime.of(2026, 7, 25, 10, 0),
                pageCaptor.getValue().getLastDiscoveredAt());
        verify(actionMapper, never()).deleteById(91L);
        verify(actionMapper, never()).updateById(manualAction);
    }
}
