package com.enterprise.ai.runtime.sandbox;

import org.springframework.util.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Exact-body HMAC-SHA256 request signer for {@code REACHAI_SANDBOX_V1} HTTP calls
 * between {@code reachai-runtime-service} and the isolated {@code reachai-sandbox} sidecar.
 */
public final class SandboxHmacSigner {

    public static final String VERSION = "REACHAI_SANDBOX_V1";
    public static final String HEADER_TIMESTAMP = "X-ReachAI-Sandbox-Timestamp";
    public static final String HEADER_NONCE = "X-ReachAI-Sandbox-Nonce";
    public static final String HEADER_BODY_SHA256 = "X-ReachAI-Sandbox-Body-SHA256";
    public static final String HEADER_SIGNATURE = "X-ReachAI-Sandbox-Signature";

    private SandboxHmacSigner() {
    }

    public static Map<String, String> sign(String secret, String method, String path, byte[] rawBody) {
        return sign(secret, method, path, System.currentTimeMillis(), UUID.randomUUID().toString(), rawBody);
    }

    public static Map<String, String> sign(String secret,
                                           String method,
                                           String path,
                                           long timestampMs,
                                           String nonce,
                                           byte[] rawBody) {
        if (!StringUtils.hasText(secret)) {
            return Map.of();
        }
        byte[] bodyBytes = rawBody == null ? new byte[0] : rawBody;
        String bodySha256 = sha256Hex(bodyBytes);
        String timestampText = Long.toString(timestampMs);
        String safeNonce = StringUtils.hasText(nonce) ? nonce.trim() : UUID.randomUUID().toString();
        String canonical = String.join("\n",
                VERSION,
                (method == null ? "POST" : method.trim().toUpperCase()),
                (path == null ? "/" : path.trim()),
                timestampText,
                safeNonce,
                bodySha256);
        String signature = hmacSha256Hex(secret.trim(), canonical);

        Map<String, String> headers = new LinkedHashMap<>(4);
        headers.put(HEADER_TIMESTAMP, timestampText);
        headers.put(HEADER_NONCE, safeNonce);
        headers.put(HEADER_BODY_SHA256, bodySha256);
        headers.put(HEADER_SIGNATURE, signature);
        return Map.copyOf(headers);
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(data == null ? new byte[0] : data));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    private static String hmacSha256Hex(String secret, String canonical) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] raw = mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(raw);
        } catch (Exception ex) {
            throw new IllegalStateException("HmacSHA256 signing failed", ex);
        }
    }
}
