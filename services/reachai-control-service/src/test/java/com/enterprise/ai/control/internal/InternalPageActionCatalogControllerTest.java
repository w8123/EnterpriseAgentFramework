package com.enterprise.ai.control.internal;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.control.internalauth.ControlInternalAuthNonceStore;
import com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier;
import com.enterprise.ai.control.pageworkbench.application.PageCatalogApplicationService;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ActionView;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class InternalPageActionCatalogControllerTest {

    private static final String SECRET = "control-page-action-internal-secret-32bytes";

    @Test
    void returnsPageActionCatalogEntryForSignedRuntimeValidation() {
        PageCatalogApplicationService pageCatalog = mock(PageCatalogApplicationService.class);
        ActionView row = mock(ActionView.class);
        when(row.projectCode()).thenReturn("demo");
        when(row.pageKey()).thenReturn("orders");
        when(row.actionKey()).thenReturn("open");
        when(row.status()).thenReturn("ACTIVE");
        when(pageCatalog.findAction("demo", "orders", "open"))
                .thenReturn(Optional.of(row));

        InternalPageActionCatalogController controller =
                new InternalPageActionCatalogController(newVerifier(), pageCatalog);

        MockHttpServletRequest request = signedRuntimeGet(
                "/internal/control/page-actions/demo/orders/open");
        ResponseEntity<InternalPageActionCatalogController.PageActionCatalogEntry> response =
                controller.getPageAction(request, "demo", "orders", "open");

        assertEquals(HttpStatus.OK, response.getStatusCode());
        InternalPageActionCatalogController.PageActionCatalogEntry body = response.getBody();
        assertNotNull(body);
        assertEquals("demo", body.projectCode());
        assertEquals("orders", body.pageKey());
        assertEquals("open", body.actionKey());
        assertEquals("ACTIVE", body.status());
    }

    @Test
    void returnsNotFoundWhenCatalogEntryDoesNotExistForSignedLookup() {
        PageCatalogApplicationService pageCatalog = mock(PageCatalogApplicationService.class);
        when(pageCatalog.findAction("demo", "orders", "missing"))
                .thenReturn(Optional.empty());

        InternalPageActionCatalogController controller =
                new InternalPageActionCatalogController(newVerifier(), pageCatalog);

        MockHttpServletRequest request = signedRuntimeGet("/internal/control/page-actions/lookup");
        ResponseEntity<InternalPageActionCatalogController.PageActionCatalogEntry> response =
                controller.lookup(request, "demo", "orders", "missing");

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
    }

    @Test
    void listsBoundPageActionsForSignedRuntimeAiCodingCatalog() {
        PageCatalogApplicationService pageCatalog = mock(PageCatalogApplicationService.class);
        ActionView row = mock(ActionView.class);
        when(row.projectCode()).thenReturn("orders");
        when(row.pageKey()).thenReturn("orders.list");
        when(row.actionKey()).thenReturn("search");
        when(row.status()).thenReturn("ACTIVE");
        when(pageCatalog.listActions("orders", "orders.list", "ACTIVE", 100))
                .thenReturn(List.of(row));
        InternalPageActionCatalogController controller =
                new InternalPageActionCatalogController(newVerifier(), pageCatalog);

        MockHttpServletRequest request = signedRuntimeGet("/internal/control/page-actions");
        ResponseEntity<List<InternalPageActionCatalogController.PageActionCatalogEntry>> response =
                controller.list(request, "orders", "orders.list", "ACTIVE", 100);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals(1, response.getBody().size());
        assertEquals("search", response.getBody().get(0).actionKey());
        verify(pageCatalog).listActions("orders", "orders.list", "ACTIVE", 100);
    }

    @Test
    void rejectsUnsignedAndReplayedRequestsAcrossAllPageActionEndpointsWith401() {
        PageCatalogApplicationService pageCatalog = mock(PageCatalogApplicationService.class);
        InternalPageActionCatalogController controller =
                new InternalPageActionCatalogController(newVerifier(), pageCatalog);

        ResponseStatusException getEx = assertThrows(ResponseStatusException.class, () ->
                controller.getPageAction(
                        new MockHttpServletRequest("GET", "/internal/control/page-actions/demo/orders/open"),
                        "demo", "orders", "open"));
        assertEquals(HttpStatus.UNAUTHORIZED, getEx.getStatusCode());

        ResponseStatusException lookupEx = assertThrows(ResponseStatusException.class, () ->
                controller.lookup(
                        new MockHttpServletRequest("GET", "/internal/control/page-actions/lookup"),
                        "demo", "orders", "open"));
        assertEquals(HttpStatus.UNAUTHORIZED, lookupEx.getStatusCode());

        ResponseStatusException listEx = assertThrows(ResponseStatusException.class, () ->
                controller.list(
                        new MockHttpServletRequest("GET", "/internal/control/page-actions"),
                        "demo", "orders", "ACTIVE", 50));
        assertEquals(HttpStatus.UNAUTHORIZED, listEx.getStatusCode());
        verifyNoInteractions(pageCatalog);

        when(pageCatalog.findAction("demo", "orders", "open")).thenReturn(Optional.empty());
        MockHttpServletRequest signedOnce = signedRuntimeGet("/internal/control/page-actions/lookup");
        assertEquals(HttpStatus.NOT_FOUND, controller.lookup(signedOnce, "demo", "orders", "open").getStatusCode());
        ResponseStatusException replayEx = assertThrows(ResponseStatusException.class, () ->
                controller.lookup(signedOnce, "demo", "orders", "open"));
        assertEquals(HttpStatus.UNAUTHORIZED, replayEx.getStatusCode());
    }

    private static ControlInternalServiceAuthVerifier newVerifier() {
        Set<String> consumed = ConcurrentHashMap.newKeySet();
        ControlInternalAuthNonceStore nonceStore = (caller, nonce, nowMillis, ttlSeconds, maxEntries) ->
                consumed.add(caller + ":" + nonce);
        return new ControlInternalServiceAuthVerifier(
                nonceStore, SECRET, "", 300, 600, 10_000, 1_048_576);
    }

    private static MockHttpServletRequest signedRuntimeGet(String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        String timestamp = String.valueOf(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString();
        String bodySha = InternalServiceHmac.bodySha256Hex(new byte[0]);
        String canonical = InternalServiceHmac.canonical(
                "GET", path, InternalServiceAuthHeaders.CALLER_RUNTIME,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_RUNTIME_UNTRUSTED,
                "default", "", timestamp, nonce, bodySha);
        request.addHeader(InternalServiceAuthHeaders.CALLER, InternalServiceAuthHeaders.CALLER_RUNTIME);
        request.addHeader(InternalServiceAuthHeaders.IDENTITY_SOURCE,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_RUNTIME_UNTRUSTED);
        request.addHeader(InternalServiceAuthHeaders.IDENTITY_TENANT_ID, "default");
        request.addHeader(InternalServiceAuthHeaders.IDENTITY_USER_ID, "");
        request.addHeader(InternalServiceAuthHeaders.TIMESTAMP, timestamp);
        request.addHeader(InternalServiceAuthHeaders.NONCE, nonce);
        request.addHeader(InternalServiceAuthHeaders.BODY_SHA256, bodySha);
        request.addHeader(InternalServiceAuthHeaders.SIGNATURE, InternalServiceHmac.sign(SECRET, canonical));
        return request;
    }
}
