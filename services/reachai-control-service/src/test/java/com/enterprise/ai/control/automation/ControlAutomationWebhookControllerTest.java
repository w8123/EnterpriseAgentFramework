package com.enterprise.ai.control.automation;

import com.enterprise.ai.control.identity.PlatformConsoleRoutePolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ControlAutomationWebhookControllerTest {

    private static final String VALID_KEY = "aut_0123456789abcdef0123456789abcdef";

    private RuntimeAutomationGateway gateway;
    private ControlAutomationWebhookController controller;

    @BeforeEach
    void setUp() {
        gateway = mock(RuntimeAutomationGateway.class);
        controller = new ControlAutomationWebhookController(gateway);
    }

    @Test
    void classifiesWebhookIngressAsIndependentProtocolAndForwardsPayloadAndHeaders() throws Exception {
        assertEquals(
                PlatformConsoleRoutePolicy.CredentialDomain.INDEPENDENT_PROTOCOL,
                PlatformConsoleRoutePolicy.credentialDomainFor("/api/v1/webhooks/automations/" + VALID_KEY));

        when(gateway.postWebhook(
                eq("/internal/runtime/automations/" + VALID_KEY + ":webhook"),
                any(),
                eq(VALID_KEY)))
                .thenReturn(ResponseEntity.accepted().body(Map.of("id", 42L, "sourceType", "WEBHOOK",
                        "status", "REVIEWED", "reviewNote", "private note", "traceId", "internal", "attempts", java.util.List.of())));

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/webhooks/automations/" + VALID_KEY);
        req.addHeader(HttpHeaders.AUTHORIZATION, "Bearer whsec_demo");
        req.addHeader("X-Delivery-Id", "deliv-001");
        req.addHeader("X-Event-Source", "github");
        req.addHeader("X-Api-Key", "do-not-store");
        req.addHeader("X-ReachAI-Internal-Signature", "should-be-stripped");
        req.setContent("{\"order\":{\"id\":\"ORD-9\"}}".getBytes(StandardCharsets.UTF_8));

        ResponseEntity<Object> res = controller.receive(req, VALID_KEY);
        assertEquals(HttpStatus.ACCEPTED, res.getStatusCode());
        assertEquals(Map.of("id", 42L, "sourceType", "WEBHOOK", "status", "REVIEWED"), res.getBody());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        verify(gateway).postWebhook(
                eq("/internal/runtime/automations/" + VALID_KEY + ":webhook"),
                payloadCaptor.capture(),
                eq(VALID_KEY));
        Map<String, Object> forwarded = payloadCaptor.getValue();
        assertEquals("{\"order\":{\"id\":\"ORD-9\"}}", forwarded.get("rawBody"));
        assertEquals("deliv-001", forwarded.get("deliveryId"));
        @SuppressWarnings("unchecked")
        Map<String, String> headers = (Map<String, String>) forwarded.get("headers");
        assertEquals("Bearer whsec_demo", headers.get("authorization"));
        assertEquals("github", headers.get("x-event-source"));
        assertFalse(headers.containsKey("x-reachai-internal-signature"));
        assertFalse(headers.containsKey("x-api-key"));
    }

    @Test
    void rejectsMissingConflictingOrDuplicateDeliveryIdsBeforeForwarding() {
        var request = new MockHttpServletRequest("POST", "/api/v1/webhooks/automations/" + VALID_KEY);
        assertThrows(ResponseStatusException.class, () -> controller.receive(request, VALID_KEY));
        request.addHeader("X-Delivery-Id", "first");
        request.addHeader("X-Idempotency-Key", "second");
        assertThrows(ResponseStatusException.class, () -> controller.receive(request, VALID_KEY));
        request.removeHeader("X-Idempotency-Key");
        request.addHeader("X-Delivery-Id", "another");
        assertThrows(ResponseStatusException.class, () -> controller.receive(request, VALID_KEY));
        org.mockito.Mockito.verifyNoInteractions(gateway);
    }

    @Test
    void rejectsInvalidKeyQuerySecretAndOversizedBody() {
        MockHttpServletRequest badKeyReq = new MockHttpServletRequest("POST", "/api/v1/webhooks/automations/bad");
        assertEquals(HttpStatus.BAD_REQUEST,
                assertThrows(ResponseStatusException.class, () -> controller.receive(badKeyReq, "bad")).getStatusCode());

        MockHttpServletRequest querySecretReq = new MockHttpServletRequest("POST", "/api/v1/webhooks/automations/" + VALID_KEY);
        querySecretReq.setQueryString("secret=whsec_leak");
        assertEquals(HttpStatus.BAD_REQUEST,
                assertThrows(ResponseStatusException.class, () -> controller.receive(querySecretReq, VALID_KEY)).getStatusCode());

        MockHttpServletRequest hugeReq = new MockHttpServletRequest("POST", "/api/v1/webhooks/automations/" + VALID_KEY);
        hugeReq.setContent(new byte[270_000]);
        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE,
                assertThrows(ResponseStatusException.class, () -> controller.receive(hugeReq, VALID_KEY)).getStatusCode());
    }
}
