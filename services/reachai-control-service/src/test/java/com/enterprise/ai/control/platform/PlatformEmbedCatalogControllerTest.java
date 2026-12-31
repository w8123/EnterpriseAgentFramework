package com.enterprise.ai.control.platform;

import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.mcp.application.port.McpPlatformEmbedPort;
import com.enterprise.ai.control.pageworkbench.application.PageCatalogApplicationService;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ActionView;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageReport;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageView;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;

import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PlatformEmbedCatalogControllerTest {

    private static final PlatformEmbedTokenService TOKEN_SERVICE = tokenService();

    private static PlatformEmbedTokenService tokenService() {
        PlatformEmbedTokenProperties properties = new PlatformEmbedTokenProperties();
        properties.setSecret("test-embed-token-secret");
        return new PlatformEmbedTokenService(new ObjectMapper(), properties);
    }

    @Test
    void exposesPublicPageCatalogReadRoutesFromControl() throws Exception {
        Method method = PlatformEmbedCatalogController.class.getDeclaredMethod(
                "listPages", String.class, int.class, String.class);
        GetMapping mapping = method.getAnnotation(GetMapping.class);

        assertArrayEquals(
                new String[]{"/api/platform/embed/pages"},
                mapping.value());
    }

    @Test
    void matchesOneHostReportByProjectAndPageBeforeApplyingTheListLimit() {
        Fixture f = fixture();
        when(f.pageCatalog.findPageByKey("bzjs12", "contract-list")).thenReturn(Optional.of(page()));
        var pages = f.controller.listPages("bzjs12", 1, "contract-list");
        assertEquals("contract-list", pages.getBody().get(0).pageKey());
        verify(f.pageCatalog, never()).listPages("bzjs12", false);
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> f.controller.listPages(null, 1, "contract-list"));
    }

    @Test
    void mcpPassesOptionalPageKeyToCatalog() {
        var catalog = mock(PlatformEmbedCatalogController.class);
        var adapter = new PlatformEmbedMcpAdapter(catalog, mock(PlatformEmbedCredentialPolicyController.class),
                new PlatformDelegatedRequestScope());
        var actor = new PlatformAuthenticatedSession(new PlatformPrincipal(7L, "reader", "Reader"),
                "session", LocalDateTime.now().plusHours(1), List.of(), List.of(PlatformPermissions.EMBED_READ),
                List.of(new PlatformPermissionGrant(PlatformPermissions.EMBED_READ, "GLOBAL", "*")));
        var previous = RequestContextHolder.getRequestAttributes();
        try {
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
            adapter.read(actor, McpPlatformEmbedPort.Read.PAGES, Map.of("projectCode", "mall"));
            adapter.read(actor, McpPlatformEmbedPort.Read.PAGES,
                    Map.of("projectCode", "mall", "limit", 1, "pageKey", "orders"));
            verify(catalog).listPages("mall", 100, null);
            verify(catalog).listPages("mall", 1, "orders");
        } finally {
            RequestContextHolder.setRequestAttributes(previous);
        }
    }

    @Test
    void listsCanonicalPagesAndActions() {
        Fixture fixture = fixture();
        PageView page = page();
        when(fixture.pageCatalog.listPages("bzjs12", false)).thenReturn(List.of(page));
        when(fixture.pageCatalog.listActions("bzjs12", null, null, 500))
                .thenReturn(page.actions());
        var session = new PlatformEmbedSessionEntity();
        session.setPageInstanceId("verified-instance");
        session.setOrigin("https://verified.example.com");
        when(fixture.sessionMapper.selectOne(any())).thenReturn(session);

        var pages = fixture.controller.listPages("bzjs12", 200, null);
        var actions = fixture.controller.listPageActions("bzjs12", null, null, 500);

        assertEquals("contract-list", pages.getBody().get(0).pageKey());
        assertEquals("search", actions.getBody().get(0).actionKey());
        assertEquals("verified-instance", pages.getBody().get(0).currentPageInstanceId());
        assertEquals("https://verified.example.com", pages.getBody().get(0).origin());
        var json = new ObjectMapper();
        assertEquals(false, json.valueToTree(pages.getBody().get(0)).has("appId"));
        assertEquals(false, json.valueToTree(actions.getBody().get(0)).has("appId"));
        verify(fixture.pageCatalog).listPages("bzjs12", false);
        verify(fixture.pageCatalog).listActions("bzjs12", null, null, 500);
    }

    @Test
    void deletesCanonicalPageWhilePreservingHistoricalEmbedSessionsAndAuditEvents() {
        Fixture fixture = fixture();
        when(fixture.pageCatalog.findPage(11L)).thenReturn(Optional.of(page()));
        when(fixture.pageCatalog.deletePage(11L)).thenReturn(true);

        var response = fixture.controller.deletePageRegistry(11L);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(1, response.getBody().deletedPages());
        assertEquals(1, response.getBody().deletedActions());
        verify(fixture.pageCatalog).deletePage(11L);
        verifyNoInteractions(fixture.sessionMapper, fixture.eventMapper);
    }

    @Test
    void listsEmbedOperationalData() {
        Fixture fixture = fixture();
        PlatformEmbedSessionEntity session = new PlatformEmbedSessionEntity();
        session.setSessionId("sess-1");
        session.setStatus("ACTIVE");
        when(fixture.sessionMapper.selectList(any())).thenReturn(List.of(session));
        PlatformPageActionEventEntity event = new PlatformPageActionEventEntity();
        event.setRequestId("req-1");
        event.setStatus("REQUESTED");
        when(fixture.eventMapper.selectList(any())).thenReturn(List.of(event));

        assertEquals(
                "sess-1",
                fixture.controller.listSessions("bzjs12", null, null, null, 100)
                        .getBody().get(0).sessionId());
        assertEquals(
                "req-1",
                fixture.controller.listPageActionEvents("sess-1", null, null, null, 100)
                        .getBody().get(0).requestId());
    }

    @Test
    void sdkRegistrationDelegatesToSingleCanonicalCatalog() {
        Fixture fixture = fixture();
        when(fixture.capabilityClient.getProjectByCode("bzjs12")).thenReturn(Map.of("projectId", 7L));
        when(fixture.pageCatalog.upsertPageCatalog(
                eq(7L), eq("bzjs12"), any(PageReport.class), any(), eq(true)))
                .thenReturn(page());
        when(fixture.sessionMapper.selectOne(any())).thenReturn(null);

        var sdk = fixture.controller.registerPageCatalog(
                bearer("bzjs12", "contract-list", "http://localhost:5173"),
                new PlatformEmbedCatalogController.PageCatalogRegisterPayload(
                        "contract-list",
                        "Contract List",
                        "/contracts",
                        true,
                        List.of(),
                        Map.of()));

        assertEquals("SDK", sdk.getBody().source());
        verify(fixture.pageCatalog, times(1)).upsertPageCatalog(
                eq(7L), eq("bzjs12"), any(PageReport.class), any(), any(Boolean.class));
    }

    @Test
    void sdkRegistrationAcceptsCanonicalCapabilityProjectIdField() {
        Fixture fixture = fixture();
        when(fixture.capabilityClient.getProjectByCode("mall")).thenReturn(Map.of("projectId", 33L));
        when(fixture.pageCatalog.upsertPageCatalog(
                eq(33L), eq("mall"), any(PageReport.class), any(), eq(true)))
                .thenReturn(page());
        when(fixture.sessionMapper.selectOne(any())).thenReturn(null);

        fixture.controller.registerPageCatalog(
                bearer("mall", "mall.oms.order", "http://localhost:5174"),
                new PlatformEmbedCatalogController.PageCatalogRegisterPayload(
                        "mall.oms.order", "订单列表", "/oms/order", true, List.of(), Map.of()));

        ArgumentCaptor<PageReport> reportCaptor = ArgumentCaptor.forClass(PageReport.class);
        verify(fixture.pageCatalog).upsertPageCatalog(
                eq(33L), eq("mall"), reportCaptor.capture(), any(), eq(true));
        assertEquals(
                "http://localhost:5174/oms/order",
                reportCaptor.getValue().businessPageUrl());
    }

    @Test
    void sdkRegistrationRejectsLegacyOrNonPositiveProjectId() {
        Fixture fixture = fixture();
        when(fixture.capabilityClient.getProjectByCode("mall")).thenReturn(Map.of("id", 7L), Map.of("projectId", 0L));
        var payload = new PlatformEmbedCatalogController.PageCatalogRegisterPayload(
                "mall.orders", "订单", "/orders", true, List.of(), Map.of());
        for (int i = 0; i < 2; i++) {
            var denied = assertThrows(ResponseStatusException.class, () -> fixture.controller.registerPageCatalog(
                    bearer("mall", "mall.orders", "http://localhost:5174"), payload));
            assertEquals(502, denied.getStatusCode().value());
        }
        verifyNoInteractions(fixture.pageCatalog);
    }

    @Test
    void sdkRegistrationRejectsMissingTokenAndForeignPage() {
        Fixture fixture = fixture();
        var payload = new PlatformEmbedCatalogController.PageCatalogRegisterPayload(
                "mall.oms.order", "订单列表", "/oms/order", true, List.of(), Map.of());

        ResponseStatusException anonymous = assertThrows(ResponseStatusException.class,
                () -> fixture.controller.registerPageCatalog(null, payload));
        ResponseStatusException forged = assertThrows(ResponseStatusException.class,
                () -> fixture.controller.registerPageCatalog("Bearer not-a-token", payload));
        ResponseStatusException otherPage = assertThrows(ResponseStatusException.class,
                () -> fixture.controller.registerPageCatalog(
                        bearer("mall", "mall.oms.refund", "http://localhost:5174"), payload));

        assertEquals(401, anonymous.getStatusCode().value());
        assertEquals(401, forged.getStatusCode().value());
        assertEquals(403, otherPage.getStatusCode().value());
        verifyNoInteractions(fixture.pageCatalog);
    }

    private static String bearer(String projectCode, String pageKey, String origin) {
        return "Bearer " + TOKEN_SERVICE.issue(PlatformEmbedTokenIssueCommand.builder()
                .tenantId("default")
                .appId(projectCode)
                .projectCode(projectCode)
                .agentId("agent-1")
                .pageKey(pageKey)
                .pageInstanceId("page-1")
                .route("/")
                .origin(origin)
                .principal(new PlatformEmbedTokenIssueCommand.BusinessPrincipal(
                        "u-1", "u-1", "User", List.of(), Map.of()))
                .build()).token();
    }

    @Test
    void debugPageActionPersistsReadinessRoutingMetadata() {
        Fixture fixture = fixture();
        PageView page = page();
        when(fixture.pageCatalog.findAction(21L))
                .thenReturn(Optional.of(page.actions().get(0)));
        when(fixture.pageCatalog.findPageForAction(21L))
                .thenReturn(Optional.of(page));
        PlatformEmbedSessionEntity session = new PlatformEmbedSessionEntity();
        session.setSessionId("sess-debug");
        session.setTenantId("tenant-1");
        session.setAppId("bzjs12");
        session.setProjectCode("bzjs12");
        session.setPageKey("contract-list");
        session.setAgentId("agent-1");
        session.setPageInstanceId("page-instance-1");
        session.setStatus("ACTIVE");
        when(fixture.sessionMapper.selectOne(any())).thenReturn(session);

        var response = fixture.controller.debugPageActionCatalog(
                21L,
                new PlatformEmbedCatalogController.PageActionDebugRequest(
                        null,
                        Map.of("keyword", "contract")));

        assertEquals("REQUESTED", response.getBody().status());
        ArgumentCaptor<PlatformPageActionEventEntity> eventCaptor =
                ArgumentCaptor.forClass(PlatformPageActionEventEntity.class);
        verify(fixture.eventMapper).insert(eventCaptor.capture());
        PlatformPageActionEventEntity event = eventCaptor.getValue();
        assertEquals("PAGE_ACTION", event.getCommandType());
        assertEquals("contract-list", event.getTargetPageKey());
        assertEquals("/contracts", event.getTargetRoute());
        assertEquals("search", event.getActionKey());
        assertEquals(true, event.getConfirmRequired());
    }

    @Test
    void debugPageActionPreservesRequiredConfirmation() {
        Fixture fixture = fixture();
        PageView page = page(true);
        when(fixture.pageCatalog.findAction(21L)).thenReturn(Optional.of(page.actions().get(0)));
        when(fixture.pageCatalog.findPageForAction(21L)).thenReturn(Optional.of(page));
        PlatformEmbedSessionEntity session = new PlatformEmbedSessionEntity();
        session.setSessionId("sess-debug");
        session.setTenantId("tenant-1");
        session.setAppId("bzjs12");
        session.setProjectCode("bzjs12");
        session.setPageKey("contract-list");
        session.setAgentId("agent-1");
        session.setPageInstanceId("page-instance-1");
        session.setStatus("ACTIVE");
        when(fixture.sessionMapper.selectOne(any())).thenReturn(session);

        fixture.controller.debugPageActionCatalog(21L,
                new PlatformEmbedCatalogController.PageActionDebugRequest(null, Map.of()));

        ArgumentCaptor<PlatformPageActionEventEntity> event = ArgumentCaptor.forClass(PlatformPageActionEventEntity.class);
        verify(fixture.eventMapper).insert(event.capture());
        assertEquals(true, event.getValue().getConfirmRequired());
    }

    @Test
    void debugWriteRiskCannotDisableConfirmationAndUnknownRiskFailsClosed() {
        Fixture fixture = fixture();
        PageView page = page();
        ActionView action = mock(ActionView.class);
        when(action.id()).thenReturn(21L); when(action.pageId()).thenReturn(11L);
        when(action.actionKey()).thenReturn("search"); when(action.status()).thenReturn("ACTIVE");
        when(action.riskLevel()).thenReturn("WRITE");
        when(fixture.pageCatalog.findAction(21L)).thenReturn(Optional.of(action));
        when(fixture.pageCatalog.findPageForAction(21L)).thenReturn(Optional.of(page));
        PlatformEmbedSessionEntity session = new PlatformEmbedSessionEntity();
        session.setSessionId("embed-1"); session.setProjectCode("bzjs12"); session.setPageKey("contract-list");
        session.setAgentId("agent-1"); session.setPageInstanceId("page-1"); session.setStatus("ACTIVE");
        when(fixture.sessionMapper.selectOne(any())).thenReturn(session);
        fixture.controller.debugPageActionCatalog(21L, null);
        ArgumentCaptor<PlatformPageActionEventEntity> event = ArgumentCaptor.forClass(PlatformPageActionEventEntity.class);
        verify(fixture.eventMapper).insert(event.capture());
        assertEquals(true, event.getValue().getConfirmRequired());
        assertNotNull(event.getValue().getActionContractHash());
        when(action.riskLevel()).thenReturn("CUSTOM");
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> fixture.controller.debugPageActionCatalog(21L, null)).getStatusCode().value());
    }

    @Test
    void debugPageActionRejectsExplicitForeignSessionWithoutFallback() {
        Fixture fixture = fixture();
        PageView page = page();
        when(fixture.pageCatalog.findAction(21L)).thenReturn(Optional.of(page.actions().get(0)));
        when(fixture.pageCatalog.findPageForAction(21L)).thenReturn(Optional.of(page));
        PlatformEmbedSessionEntity foreign = new PlatformEmbedSessionEntity();
        foreign.setSessionId("foreign-session");
        foreign.setProjectCode("other-project");
        foreign.setPageKey("contract-list");
        foreign.setStatus("ACTIVE");
        when(fixture.sessionMapper.selectOne(any())).thenReturn(foreign);

        var response = fixture.controller.debugPageActionCatalog(21L,
                new PlatformEmbedCatalogController.PageActionDebugRequest("foreign-session", Map.of()));

        assertEquals("NO_ACTIVE_SESSION", response.getBody().status());
        verify(fixture.sessionMapper).selectOne(any());
        verify(fixture.eventMapper, never()).insert(any(PlatformPageActionEventEntity.class));
    }

    @Test
    void debugPageActionRejectsAgentOutsideActionAllowList() {
        Fixture fixture = fixture();
        PageView page = page(false, List.of("other-agent"));
        when(fixture.pageCatalog.findAction(21L)).thenReturn(Optional.of(page.actions().get(0)));
        when(fixture.pageCatalog.findPageForAction(21L)).thenReturn(Optional.of(page));
        PlatformEmbedSessionEntity session = new PlatformEmbedSessionEntity();
        session.setProjectCode("bzjs12");
        session.setPageKey("contract-list");
        session.setAgentId("agent-1");
        session.setStatus("ACTIVE");
        when(fixture.sessionMapper.selectOne(any())).thenReturn(session);

        var response = fixture.controller.debugPageActionCatalog(21L, null);

        assertEquals("NO_ACTIVE_SESSION", response.getBody().status());
        verify(fixture.eventMapper, never()).insert(any(PlatformPageActionEventEntity.class));
    }

    @Test
    void debugPageActionRejectsDisabledAction() {
        Fixture fixture = fixture();
        PageView page = page(false, List.of(), "DISABLED");
        when(fixture.pageCatalog.findAction(21L)).thenReturn(Optional.of(page.actions().get(0)));
        when(fixture.pageCatalog.findPageForAction(21L)).thenReturn(Optional.of(page));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> fixture.controller.debugPageActionCatalog(21L, null));

        assertEquals(409, error.getStatusCode().value());
        verifyNoInteractions(fixture.sessionMapper, fixture.eventMapper);
    }

    private Fixture fixture() {
        PageCatalogApplicationService pageCatalog = mock(PageCatalogApplicationService.class);
        CapabilityProjectOnboardingClient capabilityClient =
                mock(CapabilityProjectOnboardingClient.class);
        PlatformEmbedSessionMapper sessionMapper = mock(PlatformEmbedSessionMapper.class);
        PlatformPageActionEventMapper eventMapper = mock(PlatformPageActionEventMapper.class);
        PlatformEmbedCatalogController controller = new PlatformEmbedCatalogController(
                pageCatalog,
                capabilityClient,
                sessionMapper,
                eventMapper,
                new ObjectMapper(),
                TOKEN_SERVICE);
        return new Fixture(
                controller,
                pageCatalog,
                capabilityClient,
                sessionMapper,
                eventMapper);
    }

    private PageView page() {
        return page(false);
    }

    private PageView page(boolean confirmRequired) {
        return page(confirmRequired, List.of());
    }

    private PageView page(boolean confirmRequired, List<String> allowedAgentIds) {
        return page(confirmRequired, allowedAgentIds, "ACTIVE");
    }

    private PageView page(boolean confirmRequired, List<String> allowedAgentIds, String actionStatus) {
        ActionView action = new ActionView(
                21L,
                11L,
                7L,
                "bzjs12",
                "contract-list",
                "search",
                "Search",
                "Search contracts",
                "PAGE_ACTION",
                "READ",
                confirmRequired,
                null,
                JsonNodeFactory.instance.objectNode(),
                JsonNodeFactory.instance.objectNode(),
                JsonNodeFactory.instance.objectNode(),
                allowedAgentIds,
                null,
                "SDK",
                actionStatus,
                JsonNodeFactory.instance.objectNode(),
                LocalDateTime.of(2026, 7, 1, 9, 0), null);
        return new PageView(
                11L,
                7L,
                "bzjs12",
                "contract-list",
                "contract",
                "Contract",
                "Contract List",
                null,
                "/contracts",
                "http://localhost:5173/contracts",
                "src/views/ContractList.vue",
                "SDK",
                "ACTIVE",
                LocalDateTime.of(2026, 7, 1, 9, 0),
                null,
                List.of(),
                List.of(action));
    }

    private record Fixture(
            PlatformEmbedCatalogController controller,
            PageCatalogApplicationService pageCatalog,
            CapabilityProjectOnboardingClient capabilityClient,
            PlatformEmbedSessionMapper sessionMapper,
            PlatformPageActionEventMapper eventMapper) {
    }
}
