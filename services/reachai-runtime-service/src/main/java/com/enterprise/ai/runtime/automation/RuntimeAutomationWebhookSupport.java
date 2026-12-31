package com.enterprise.ai.runtime.automation;

import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialCipher;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.util.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Secret lifecycle, Bearer / HMAC-SHA256 anti-replay authentication, and payload mapping
 * for Automation Center inbound Webhook triggers.
 */
final class RuntimeAutomationWebhookSupport {

    static final String SECRET_PREFIX = "whsec_";
    static final String ENDPOINT_PREFIX = "/api/v1/webhooks/automations/";
    static final long MAX_TIMESTAMP_SKEW_SECONDS = 300L;
    private static final int SECRET_RANDOM_BYTES = 32;
    private static final int MAX_MAPPING_ENTRIES = 50;
    private static final int MAX_MAPPED_INPUT_BYTES = 64 * 1024;
    private static final String TARGET_KEY_PATTERN = "[A-Za-z0-9_.-]{1,64}";
    private static final String DELIVERY_ID_PATTERN = "[A-Za-z0-9._:-]{1,96}";
    private static final Set<String> SENSITIVE_HEADERS = Set.of(
            "authorization", "x-webhook-secret", "x-reachai-signature", "cookie", "set-cookie");
    private static final TypeReference<Map<String, String>> STRING_MAP = new TypeReference<>() { };

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private RuntimeAutomationWebhookSupport() {
    }

    static String generateSecret() {
        byte[] bytes = new byte[SECRET_RANDOM_BYTES];
        SECURE_RANDOM.nextBytes(bytes);
        return SECRET_PREFIX + HexFormat.of().formatHex(bytes);
    }

    static String secretHint(String rawSecret) {
        if (!StringUtils.hasText(rawSecret) || rawSecret.length() < 16) {
            return SECRET_PREFIX + "***";
        }
        return rawSecret.substring(0, 12) + "..." + rawSecret.substring(rawSecret.length() - 4);
    }

    static String sha256Hex(String raw) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest((raw == null ? "" : raw).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    static String hmacSha256Hex(String secret, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] bytes = mac.doFinal((message == null ? "" : message).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (Exception ex) {
            throw new IllegalStateException("HmacSHA256 unavailable", ex);
        }
    }

    static String storedAuthMode(RuntimeAutomationVersionEntity version) {
        String mode = version.getWebhookAuthMode();
        if (mode == null || !RuntimeAutomationTypes.WEBHOOK_AUTH_MODES.contains(mode)) {
            throw unauthorized("Invalid webhook auth mode");
        }
        return mode;
    }

    static String normalizeAuthMode(String raw) {
        String mode = StringUtils.hasText(raw) ? raw.trim().toUpperCase(Locale.ROOT) : "BEARER";
        if (!RuntimeAutomationTypes.WEBHOOK_AUTH_MODES.contains(mode)) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_WEBHOOK_AUTH_INVALID",
                    "webhook.authMode must be BEARER or HMAC_SHA256");
        }
        return mode;
    }

    static Map<String, String> normalizePayloadMapping(Map<String, String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        if (raw.size() > MAX_MAPPING_ENTRIES) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_WEBHOOK_MAPPING_TOO_LARGE",
                    "webhook.payloadMapping cannot exceed " + MAX_MAPPING_ENTRIES + " entries");
        }
        Map<String, String> clean = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            String key = entry.getKey() == null ? "" : entry.getKey().trim();
            String path = entry.getValue() == null ? "" : entry.getValue().trim();
            if (!key.matches(TARGET_KEY_PATTERN)) {
                throw RuntimeAutomationException.badRequest(
                        "AUTOMATION_WEBHOOK_MAPPING_INVALID",
                        "Invalid webhook payloadMapping target key: " + key);
            }
            if (!StringUtils.hasText(path) || path.length() > 128
                    || (!"body".equals(path) && !path.startsWith("body.") && !path.startsWith("headers."))) {
                throw RuntimeAutomationException.badRequest(
                        "AUTOMATION_WEBHOOK_MAPPING_INVALID",
                        "webhook payloadMapping source must be 'body', 'body.<path>', or 'headers.<name>': " + path);
            }
            clean.put(key, path);
        }
        return Map.copyOf(clean);
    }

    static Map<String, String> readPayloadMapping(String json, ObjectMapper mapper) {
        if (!StringUtils.hasText(json)) {
            return Map.of();
        }
        try {
            Map<String, String> parsed = mapper.readValue(json, STRING_MAP);
            if (parsed == null) throw new IllegalArgumentException("Expected webhook payload mapping object");
            return normalizePayloadMapping(parsed);
        } catch (com.fasterxml.jackson.core.JsonProcessingException | IllegalArgumentException ex) {
            throw new IllegalStateException("Invalid stored webhook payload mapping", ex);
        }
    }

    static String normalizeDeliveryId(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String trimmed = raw.trim();
        if (!trimmed.matches(DELIVERY_ID_PATTERN)) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_WEBHOOK_DELIVERY_ID_INVALID",
                    "X-Delivery-Id / X-Idempotency-Key contains invalid characters");
        }
        return trimmed;
    }

    static void verifyAuthentication(RuntimeAutomationVersionEntity version,
                                     String rawBody, String deliveryId,
                                     Map<String, String> rawHeaders,
                                     RuntimeWorkflowCredentialCipher cipher,
                                     Clock clock) {
        Map<String, String> headers = lowercaseHeaders(rawHeaders);
        String authMode = storedAuthMode(version);

        if ("HMAC_SHA256".equals(authMode)) {
            verifyHmac(version, rawBody, deliveryId, headers, cipher, clock == null ? Clock.systemUTC() : clock);
            return;
        }
        verifyBearer(version, headers);
    }

    private static void verifyBearer(RuntimeAutomationVersionEntity version, Map<String, String> headers) {
        String expectedHash = version.getWebhookSecretHash();
        if (!StringUtils.hasText(expectedHash) || expectedHash.length() != 64) {
            throw unauthorized("Webhook secret is not configured");
        }
        String provided = extractBearerOrHeaderSecret(headers);
        if (!StringUtils.hasText(provided)) {
            throw unauthorized("Missing Authorization: Bearer or X-Webhook-Secret header");
        }
        String actualHash = sha256Hex(provided.trim());
        if (!MessageDigest.isEqual(
                actualHash.getBytes(StandardCharsets.UTF_8),
                expectedHash.getBytes(StandardCharsets.UTF_8))) {
            throw unauthorized("Invalid webhook secret");
        }
    }

    private static void verifyHmac(RuntimeAutomationVersionEntity version,
                                   String rawBody, String deliveryId,
                                   Map<String, String> headers,
                                   RuntimeWorkflowCredentialCipher cipher,
                                   Clock clock) {
        String sigHeader = headers.get("x-reachai-signature");
        String tsHeader = headers.get("x-reachai-timestamp");
        if (!StringUtils.hasText(sigHeader) || !StringUtils.hasText(tsHeader)) {
            throw unauthorized("HMAC-SHA256 webhook requires X-ReachAI-Signature and X-ReachAI-Timestamp headers");
        }
        long timestamp;
        try {
            timestamp = Long.parseLong(tsHeader.trim());
        } catch (NumberFormatException ex) {
            throw unauthorized("Invalid X-ReachAI-Timestamp header");
        }
        long nowSeconds = clock.instant().getEpochSecond();
        if (timestamp < nowSeconds - MAX_TIMESTAMP_SKEW_SECONDS || timestamp > nowSeconds + MAX_TIMESTAMP_SKEW_SECONDS) {
            throw new RuntimeAutomationException(
                    HttpStatus.UNAUTHORIZED,
                    "AUTOMATION_WEBHOOK_TIMESTAMP_EXPIRED",
                    "Webhook timestamp is outside the allowed ±300s replay window");
        }
        String normalizedSig = sigHeader.trim();
        if (normalizedSig.toLowerCase(Locale.ROOT).startsWith("sha256=")) {
            normalizedSig = normalizedSig.substring(7).trim();
        }
        normalizedSig = normalizedSig.toLowerCase(Locale.ROOT);
        if (normalizedSig.length() != 64) {
            throw unauthorized("Invalid X-ReachAI-Signature format");
        }
        String ciphertext = version.getWebhookSecretCiphertext();
        if (!StringUtils.hasText(ciphertext) || cipher == null) {
            throw new RuntimeAutomationException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AUTOMATION_WEBHOOK_HMAC_UNAVAILABLE",
                    "Webhook HMAC verification cipher is not configured");
        }
        String secret = cipher.decrypt(ciphertext);
        if (!StringUtils.hasText(secret)) {
            throw unauthorized("Webhook secret is unavailable");
        }
        if (!StringUtils.hasText(deliveryId)) throw unauthorized("X-Delivery-Id is required");
        String signingInput = tsHeader.trim() + "." + deliveryId.trim() + "." + (rawBody == null ? "" : rawBody);
        String expected = hmacSha256Hex(secret, signingInput);
        if (!MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                normalizedSig.getBytes(StandardCharsets.UTF_8))) {
            throw unauthorized("Invalid HMAC-SHA256 webhook signature");
        }
    }

    static Map<String, Object> buildMappedInput(Map<String, Object> baseInput,
                                                String rawBody,
                                                Map<String, String> rawHeaders,
                                                Map<String, String> payloadMapping,
                                                String deliveryId,
                                                Instant receivedAt,
                                                ObjectMapper mapper) {
        Map<String, String> headers = lowercaseHeaders(rawHeaders);
        Object bodyObj = parseBodyJson(rawBody, mapper);

        Map<String, Object> merged = new LinkedHashMap<>();
        if (baseInput != null) {
            merged.putAll(baseInput);
        }
        if (payloadMapping != null && !payloadMapping.isEmpty()) {
            for (Map.Entry<String, String> entry : payloadMapping.entrySet()) {
                Object resolved = resolveExpression(entry.getValue(), bodyObj, headers);
                if (resolved != null) {
                    merged.put(entry.getKey(), resolved);
                }
            }
        }
        Map<String, Object> webhookMeta = new LinkedHashMap<>();
        webhookMeta.put("bodyDigest", sha256Hex(rawBody));
        webhookMeta.put("receivedAt", receivedAt.toString());
        if (deliveryId != null) {
            webhookMeta.put("deliveryId", deliveryId);
        }
        if (bodyObj != null) {
            webhookMeta.put("payload", bodyObj);
        }
        Map<String, String> safeHeaders = new LinkedHashMap<>();
        headers.forEach((k, v) -> {
            if (!SENSITIVE_HEADERS.contains(k)) {
                safeHeaders.put(k, v);
            }
        });
        if (!safeHeaders.isEmpty()) {
            webhookMeta.put("headers", safeHeaders);
        }
        merged.put("_webhook", webhookMeta);

        try {
            byte[] encoded = mapper.writeValueAsBytes(merged);
            if (encoded.length > MAX_MAPPED_INPUT_BYTES) {
                throw RuntimeAutomationException.badRequest(
                        "AUTOMATION_WEBHOOK_PAYLOAD_TOO_LARGE",
                        "Mapped webhook input exceeds 64 KiB limit");
            }
        } catch (RuntimeAutomationException ex) {
            throw ex;
        } catch (Exception ex) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_WEBHOOK_BODY_INVALID",
                    "Failed to serialize mapped webhook input");
        }
        return merged;
    }

    private static Object parseBodyJson(String rawBody, ObjectMapper mapper) {
        if (!StringUtils.hasText(rawBody)) {
            return Map.of();
        }
        try {
            return mapper.readValue(rawBody, Object.class);
        } catch (Exception ex) {
            throw RuntimeAutomationException.badRequest(
                    "AUTOMATION_WEBHOOK_BODY_INVALID",
                    "Webhook request body must be valid JSON");
        }
    }

    private static Object resolveExpression(String expr, Object bodyObj, Map<String, String> headers) {
        if (!StringUtils.hasText(expr)) {
            return null;
        }
        if ("body".equals(expr)) {
            return bodyObj;
        }
        if (expr.startsWith("headers.")) {
            String headerName = expr.substring("headers.".length()).trim().toLowerCase(Locale.ROOT);
            if (SENSITIVE_HEADERS.contains(headerName)) {
                return null;
            }
            return headers.get(headerName);
        }
        if (expr.startsWith("body.")) {
            String[] segments = expr.substring("body.".length()).split("\\.");
            Object cursor = bodyObj;
            for (String segment : segments) {
                if (cursor == null) {
                    return null;
                }
                if (cursor instanceof Map<?, ?> map) {
                    cursor = map.get(segment);
                } else if (cursor instanceof List<?> list) {
                    try {
                        int idx = Integer.parseInt(segment);
                        cursor = (idx >= 0 && idx < list.size()) ? list.get(idx) : null;
                    } catch (NumberFormatException ex) {
                        return null;
                    }
                } else {
                    return null;
                }
            }
            return cursor;
        }
        return null;
    }

    private static String extractBearerOrHeaderSecret(Map<String, String> headers) {
        String auth = headers.get("authorization");
        String custom = headers.get("x-webhook-secret");
        String bearer = null;
        if (StringUtils.hasText(auth)) {
            String trimmed = auth.trim();
            if (trimmed.length() >= 7 && trimmed.substring(0, 7).equalsIgnoreCase("bearer ")) {
                bearer = trimmed.substring(7).trim();
            } else {
                return null;
            }
        }
        String customTrimmed = StringUtils.hasText(custom) ? custom.trim() : null;
        if (bearer != null && customTrimmed != null) {
            return MessageDigest.isEqual(
                    bearer.getBytes(StandardCharsets.UTF_8),
                    customTrimmed.getBytes(StandardCharsets.UTF_8)) ? bearer : null;
        }
        return bearer != null ? bearer : customTrimmed;
    }

    private static Map<String, String> lowercaseHeaders(Map<String, String> rawHeaders) {
        Map<String, String> lower = new LinkedHashMap<>();
        if (rawHeaders != null) {
            rawHeaders.forEach((k, v) -> {
                if (StringUtils.hasText(k) && v != null) {
                    lower.put(k.trim().toLowerCase(Locale.ROOT), v);
                }
            });
        }
        return lower;
    }

    private static RuntimeAutomationException unauthorized(String message) {
        return new RuntimeAutomationException(HttpStatus.UNAUTHORIZED, "AUTOMATION_WEBHOOK_UNAUTHORIZED", message);
    }
}
