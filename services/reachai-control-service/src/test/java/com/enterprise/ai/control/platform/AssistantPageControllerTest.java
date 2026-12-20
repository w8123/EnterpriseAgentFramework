package com.enterprise.ai.control.platform;

import com.enterprise.ai.common.page.AssistantPageContract.*;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.identity.BusinessUserSyncService.BusinessSystemAccount;
import com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier;
import com.enterprise.ai.control.mcp.application.employee.BusinessHybridSearch;
import com.enterprise.ai.control.mcp.application.employee.McpEmployeeProtocolService;
import com.enterprise.ai.control.mcp.application.employee.McpEmployeeProtocolService.*;
import com.enterprise.ai.control.mcp.domain.employee.McpEmployeeAccess;
import com.enterprise.ai.control.pageworkbench.application.*;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AssistantPageControllerTest {
    private final ObjectMapper json = new ObjectMapper();
    private final ControlInternalServiceAuthVerifier auth = mock(ControlInternalServiceAuthVerifier.class);
    private final PlatformEmbedSessionMapper sessions = mock(PlatformEmbedSessionMapper.class);
    private final McpEmployeeProtocolService employees = mock(McpEmployeeProtocolService.class);
    private final ControlToolAclDecisionService acl = mock(ControlToolAclDecisionService.class);
    private final PageCatalogApplicationService catalog = mock(PageCatalogApplicationService.class);
    private final PageActionEffectReviewStore reviews = mock(PageActionEffectReviewStore.class);
    private final PageActionEffectReviewService approvals = mock(PageActionEffectReviewService.class);
    private final PlatformPageBridgeCommandService bridge = mock(PlatformPageBridgeCommandService.class);
    private final BusinessHybridSearch ranking = new BusinessHybridSearch(null, "", "");
    private final AssistantPageController controller = new AssistantPageController(auth, json, sessions, employees,
            acl, catalog, new AssistantPageDirectory(acl, catalog, reviews, json), approvals, ranking, bridge);
    private final Caller caller = new Caller("t", "erp", "user", "bot", "s", List.of("sales"), Map.of());
    private final Search search = new Search(caller, "库存", null, false, 8, true, null, null);
    private final PlatformEmbedSessionEntity session = new PlatformEmbedSessionEntity();

    @BeforeEach void setup() {
        session.setStatus("ACTIVE");
        session.setTenantId("t");
        session.setProjectCode("erp");
        session.setExternalUserId("user");
        session.setAgentId("bot");
        session.setSessionId("s");
        session.setPageKey("home");
        session.setExpiresAt(LocalDateTime.now().plusMinutes(5));
        when(sessions.selectOne(any())).thenReturn(session);
        var access = new McpEmployeeAccess(5L, 2L, 7L, "erp", "ERP", true, true);
        var system = new SystemSession(access, null, null, new BusinessSystemAccount("erp", "user", "U", List.of("staff")));
        when(employees.assistantSession("t", "erp", "user"))
                .thenReturn(Optional.of(new EmployeeSession(null, List.of(system), Map.of())));
        when(acl.decideAll(eq(List.of("staff")), eq(7L), eq("erp"), any())).thenReturn(Map.of("stock.read", "ALLOW"));
        var schema = json.createObjectNode().put("type", "object");
        schema.putObject("properties").putObject("sku").put("type", "string").put("maxLength", 4);
        var action = new ActionView(2L, 1L, 7L, "erp", "stock", "lookup", "查库存", null, "PAGE_ACTION",
                "READ", false, "stock.read", schema, null, null, List.of("bot"), null, "MANUAL", "ACTIVE", null, null);
        var page = new PageView(1L, 7L, "erp", "stock", null, null, "库存", null, "/stock", null, null,
                "MANUAL", "ACTIVE", null, null, List.of(), List.of(action));
        var hash = PageActionContractFingerprint.of(action, page, json);
        var row = PageActionEffectReviewStore.Review.builder().id(99L).actionId(2L).projectId(7L).pageId(1L)
                .projectCode("erp").pageKey("stock").actionKey("lookup").revision(3L).effect("PAGE_READ")
                .decision("APPROVED").targetAlias("库存").catalogHash(hash).build();
        var approved = new PageActionEffectReviewService.ActiveApproval(99L, 3L, "PAGE_READ", hash, "v1", "库存",
                "erp", "stock", "lookup", 1L, 2L, "/stock", "查库存", null, true, schema, Map.of("sku", "货号"));
        when(catalog.listPages("erp", false)).thenReturn(List.of(page));
        when(catalog.findAction("erp", "stock", "lookup")).thenReturn(Optional.of(action));
        when(catalog.findPageForAction(2L)).thenReturn(Optional.of(page));
        when(reviews.discoveryReviews("erp")).thenReturn(Map.of(2L, row));
        when(approvals.resolveApproved("erp", "stock", "lookup")).thenReturn(Optional.of(approved));
    }

    @Test void pageNavigationAndActionHaveIndependentScopeEvenWhenUsingSameReview() {
        var scope = new com.enterprise.ai.common.agent.AgentCapabilityScope("erp", "CUSTOM", "ALL",
                Map.of(), java.util.Set.of("PAGE:stock"), java.util.Set.of());
        var restricted = new Caller("t", "erp", "user", "bot", "s", List.of("sales"), Map.of(), scope);
        var found = controller.search(new Search(restricted, null, null, true, 12, false, null, null, true));
        assertEquals(1, found.size());
        assertTrue(controller.search(new Search(restricted, "库存", null, false, 8, false, null, null)).isEmpty());
        assertFalse(controller.call(new Call(restricted, found.get(0).pin(), false, Map.of(), "t")).success());
        verifyNoInteractions(bridge);
    }

    @AfterEach void close() { ranking.close(); }

    @Test void requiresSignedBodyBeforeDeserialization() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        byte[] body = {1};
        doThrow(new SecurityException()).when(auth).requireRuntime(request, body);
        assertThrows(SecurityException.class, () -> controller.search(request, body));
        assertThrows(SecurityException.class, () -> controller.call(request, body));
        verifyNoInteractions(bridge);
    }

    @Test void revokedApprovalOrSessionMismatchCannotExecute() {
        var pin = controller.search(search).get(0).pin();
        when(approvals.resolveApproved("erp", "stock", "lookup")).thenReturn(Optional.empty());
        assertFalse(controller.call(new Call(caller, pin, false, Map.of(), "t")).success());
        session.setExternalUserId("other");
        assertThrows(ResponseStatusException.class, () -> controller.search(search));
        session.setExternalUserId("user");
        session.setExpiresAt(LocalDateTime.now().minusSeconds(1));
        assertThrows(ResponseStatusException.class, () -> controller.call(new Call(caller, pin, true, Map.of(), "t")));
        verifyNoInteractions(bridge);
    }

    @Test void deniedPermissionsAndSubmitPolicySuppressBothDiscoveryAndExecution() {
        var pin = controller.search(search).get(0).pin();
        when(catalog.findSubmitPoliciesByActionId("erp")).thenReturn(Map.of(2L, "DRAFT_APPROVAL"));
        assertTrue(controller.search(search).isEmpty());
        when(catalog.findSubmitPoliciesByActionId("erp")).thenReturn(Map.of());
        when(acl.decideAll(any(), any(), any(), any())).thenReturn(Map.of("stock.read", "DENY_EXPLICIT"));
        assertTrue(controller.search(search).isEmpty());
        assertFalse(controller.call(new Call(caller, pin, true, Map.of(), "t")).success());
        verifyNoInteractions(bridge);
    }

    @Test void onlyServerRouteAndReviewedScalarFieldsReachBridge() {
        var pin = controller.search(new Search(caller, "库存", null, true, 4, true, null, null)).get(0).pin();
        assertFalse(controller.call(new Call(caller, pin, false, Map.of("route", "/admin"), "t")).success());
        assertFalse(controller.call(new Call(caller, pin, false, Map.of("sku", "12345"), "t")).success());
        when(bridge.execute(any(), eq(true))).thenReturn(new PlatformPageBridgeCommandService.PageBridgeExecutionResponse(
                true, "PAGE_BRIDGE_NAVIGATED", "SUCCESS", Map.of(), List.of()));
        assertTrue(controller.call(new Call(caller, pin, true, Map.of(), "t")).success());
        var request = ArgumentCaptor.forClass(PlatformPageBridgeCommandService.PageBridgeExecutionRequest.class);
        verify(bridge).execute(request.capture(), eq(true));
        assertTrue(request.getValue().confirmRequired());
        assertEquals("/stock", request.getValue().targetRoute());
        assertEquals(99L, request.getValue().effectApprovalId());
        when(bridge.execute(any(), eq(false))).thenReturn(new PlatformPageBridgeCommandService.PageBridgeExecutionResponse(
                true, "PAGE_BRIDGE_BUSINESS_TERMINAL", "CANCELLED", Map.of(), List.of()));
        assertFalse(controller.call(new Call(caller, pin, false, Map.of("sku", "123"), "t")).success());
    }
}
