package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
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
 * Public Control ingress for signed IM approval card callbacks (Feishu / DingTalk / WeCom / Standard):
 * {@code POST /api/v1/webhooks/approvals/{interactionId}}.
 *
 * <p>Signature verification and atomic decision persistence happen inside Runtime using the per-approval
 * encrypted callback secret; Control only validates framing, strips internal headers, and signs the hop.</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/webhooks/approvals")
public class ControlWorkflowApprovalWebhookController {

    private static final String INTERACTION_ID_PATTERN = "[A-Za-z0-9._:-]{4,96}";
    private static final String PRINCIPAL_PREFIX = "wf-approval:";
    private static final int MAX_BODY_BYTES = 65_536;
    private static final int MAX_FORWARDED_HEADERS = 40;
    private static final Set<String> EXPLICIT_FORWARD_HEADERS = Set.of(
            "content-type",
            "x-reachai-timestamp",
            "x-reachai-signature",
            "x-reachai-webhook-timestamp",
            "x-reachai-webhook-signature",
            "x-lark-request-timestamp",
            "x-lark-signature",
            "x-dingtalk-timestamp",
            "x-dingtalk-signature");

    private final InternalServiceAuthSigner signer;
    private final RuntimeProxyClient runtime;
    private final ObjectMapper objectMapper;

    @PostMapping("/{interactionId}")
    public ResponseEntity<Object> receive(HttpServletRequest request,
                                          @PathVariable String interactionId) throws IOException {
        if (!StringUtils.hasText(interactionId) || !interactionId.trim().matches(INTERACTION_ID_PATTERN)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid interactionId");
        }
        String query = request.getQueryString();
        if (StringUtils.hasText(query) && query.toLowerCase(Locale.ROOT).contains("secret=")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Approval webhook secret must never be passed in URL query parameters");
        }
        byte[] bodyBytes = readBoundedBody(request);
        String rawBody = bodyBytes.length == 0 ? "" : new String(bodyBytes, StandardCharsets.UTF_8);
        Map<String, String> headers = collectForwardHeaders(request);

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("rawBody", rawBody);
        envelope.put("headers", headers);

        String id = interactionId.trim();
        byte[] exactBody = objectMapper.writeValueAsBytes(envelope);
        String path = "/internal/runtime/workflow-approvals/" + id + "/webhook-decision";
        Map<String, String> signedHeaders = new LinkedHashMap<>(signer.sign(
                "POST",
                path,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY,
                "__global__",
                PRINCIPAL_PREFIX + id,
                exactBody));
        signedHeaders.put(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);

        try {
            ResponseEntity<Object> upstream = runtime.decideWorkflowApprovalByWebhook(id, signedHeaders, exactBody);
            return ResponseEntity.status(upstream.getStatusCode())
                    .cacheControl(CacheControl.noStore())
                    .body(upstream.getBody());
        } catch (FeignException ex) {
            int status = ex.status() >= 400 && ex.status() < 600 ? ex.status() : 502;
            Object body = parseUpstreamBody(ex);
            return ResponseEntity.status(status)
                    .cacheControl(CacheControl.noStore())
                    .body(body);
        }
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> handleStatus(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode())
                .cacheControl(CacheControl.noStore())
                .body(Map.of("code", "WORKFLOW_APPROVAL_WEBHOOK_INVALID",
                        "message", StringUtils.hasText(ex.getReason()) ? ex.getReason() : "Invalid request"));
    }

    private Object parseUpstreamBody(FeignException ex) {
        String text = ex.contentUTF8();
        if (StringUtils.hasText(text)) {
            try {
                return objectMapper.readValue(text, Map.class);
            } catch (Exception ignored) { }
        }
        return Map.of("code", "WORKFLOW_APPROVAL_WEBHOOK_FAILED", "message", "Approval callback failed");
    }

    private static byte[] readBoundedBody(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > MAX_BODY_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Webhook body exceeds 64 KiB limit");
        }
        byte[] bytes = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (bytes.length > MAX_BODY_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Webhook body exceeds 64 KiB limit");
        }
        return bytes;
    }

    private static Map<String, String> collectForwardHeaders(HttpServletRequest request) {
        Map<String, String> headers = new LinkedHashMap<>();
        Enumeration<String> names = request.getHeaderNames();
        if (names == null) return headers;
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
}
