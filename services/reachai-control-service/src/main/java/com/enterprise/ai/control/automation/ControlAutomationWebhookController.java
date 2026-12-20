package com.enterprise.ai.control.automation;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Public Control ingress for Automation Center inbound Webhook triggers
 * ({@code POST /api/v1/webhooks/automations/{automationKey}}).
 *
 * <p>Authenticates via per-automation Bearer token or HMAC-SHA256 signature inside Runtime,
 * forwarded over Control→Runtime signed internal service auth.</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/webhooks/automations")
public class ControlAutomationWebhookController {

    private static final String AUTOMATION_KEY_PATTERN = "aut_[a-f0-9]{32}";
    private static final int MAX_BODY_BYTES = 262_144;
    private static final int MAX_FORWARDED_HEADERS = 40;
    private static final Set<String> EXPLICIT_FORWARD_HEADERS = Set.of(
            "authorization",
            "content-type",
            "x-webhook-secret",
            "x-reachai-signature",
            "x-reachai-timestamp",
            "x-delivery-id",
            "x-idempotency-key");

    private final RuntimeAutomationGateway gateway;

    @PostMapping("/{automationKey}")
    public ResponseEntity<Object> receive(HttpServletRequest request,
                                          @PathVariable String automationKey) throws IOException {
        if (!StringUtils.hasText(automationKey) || !automationKey.trim().matches(AUTOMATION_KEY_PATTERN)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid automationKey");
        }
        String query = request.getQueryString();
        if (StringUtils.hasText(query) && query.toLowerCase(Locale.ROOT).contains("secret=")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Webhook secret must be passed in HTTP headers, never in URL query parameters");
        }
        byte[] bodyBytes = readBoundedBody(request);
        String rawBody = bodyBytes.length == 0 ? "" : new String(bodyBytes, StandardCharsets.UTF_8);
        Map<String, String> headers = collectForwardHeaders(request);
        String deliveryId = firstText(request.getHeader("X-Delivery-Id"), request.getHeader("X-Idempotency-Key"));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("rawBody", rawBody);
        payload.put("headers", headers);
        if (deliveryId != null) {
            payload.put("deliveryId", deliveryId);
        }

        String key = automationKey.trim();
        ResponseEntity<Object> upstream = gateway.postWebhook(
                "/internal/runtime/automations/" + key + ":webhook",
                payload,
                key);
        Object receipt = upstream.getBody();
        if (upstream.getStatusCode().is2xxSuccessful() && receipt instanceof Map<?, ?> data) {
            // A replayed delivery ID must not disclose an employee's result, trace or review note.
            var safe = new LinkedHashMap<String, Object>();
            for (String field : java.util.List.of("id", "automationKey", "occurrenceKey", "status", "sourceType", "scheduledAt")) {
                if (data.containsKey(field)) safe.put(field, data.get(field));
            }
            receipt = safe;
        }
        return ResponseEntity.status(upstream.getStatusCode())
                .cacheControl(CacheControl.noStore())
                .body(receipt);
    }

    private static byte[] readBoundedBody(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > MAX_BODY_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Webhook body exceeds 256 KiB limit");
        }
        byte[] bytes = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (bytes.length > MAX_BODY_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Webhook body exceeds 256 KiB limit");
        }
        return bytes;
    }

    private static Map<String, String> collectForwardHeaders(HttpServletRequest request) {
        Map<String, String> headers = new LinkedHashMap<>();
        Enumeration<String> names = request.getHeaderNames();
        if (names == null) {
            return headers;
        }
        while (names.hasMoreElements() && headers.size() < MAX_FORWARDED_HEADERS) {
            String name = names.nextElement();
            if (!StringUtils.hasText(name)) continue;
            String lower = name.trim().toLowerCase(Locale.ROOT);
            if (lower.startsWith("x-reachai-internal-") || HttpHeaders.COOKIE.equalsIgnoreCase(lower)) {
                continue;
            }
            if (EXPLICIT_FORWARD_HEADERS.contains(lower) || lower.startsWith("x-")) {
                String value = request.getHeader(name);
                if (value != null && value.length() <= 2048) {
                    headers.put(lower, value);
                }
            }
        }
        return headers;
    }

    private static String firstText(String a, String b) {
        if (StringUtils.hasText(a)) return a.trim();
        if (StringUtils.hasText(b)) return b.trim();
        return null;
    }
}
