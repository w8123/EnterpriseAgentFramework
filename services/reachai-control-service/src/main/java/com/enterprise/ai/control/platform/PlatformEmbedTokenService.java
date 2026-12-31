package com.enterprise.ai.control.platform;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class PlatformEmbedTokenService {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;
    private final PlatformEmbedTokenProperties properties;
    private final Clock clock;
    private final PlatformEmbedBusinessSessionRevocation businessSessions;

    @Autowired
    public PlatformEmbedTokenService(ObjectMapper objectMapper, PlatformEmbedTokenProperties properties,
                                     PlatformEmbedBusinessSessionRevocation businessSessions) {
        this(objectMapper, properties, Clock.systemUTC(), businessSessions);
    }

    public PlatformEmbedTokenService(ObjectMapper objectMapper, PlatformEmbedTokenProperties properties) {
        this(objectMapper, properties, Clock.systemUTC(), null);
    }

    PlatformEmbedTokenService(ObjectMapper objectMapper,
                              PlatformEmbedTokenProperties properties,
                              Clock clock) {
        this(objectMapper, properties, clock, null);
    }

    PlatformEmbedTokenService(ObjectMapper objectMapper, PlatformEmbedTokenProperties properties,
                              Clock clock, PlatformEmbedBusinessSessionRevocation businessSessions) {
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.clock = clock;
        this.businessSessions = businessSessions;
        requireSigningKey(properties);
    }

    public PlatformEmbedTokenIssueResult issue(PlatformEmbedTokenIssueCommand command) {
        return issue(command, false);
    }

    // The SDK may supply the same route name. Only the employee portal issuer can attest this entry.
    PlatformEmbedTokenIssueResult issueEmployeeAssistant(PlatformEmbedTokenIssueCommand command) {
        return issue(command, true);
    }

    private PlatformEmbedTokenIssueResult issue(PlatformEmbedTokenIssueCommand command, boolean employeePortal) {
        if (command == null) {
            throw new PlatformEmbedTokenException("embed token command is required");
        }
        requireText(command.getProjectCode(), "projectCode");
        requireText(command.getAgentId(), "agentId");
        requireText(command.getPageInstanceId(), "pageInstanceId");
        requireText(command.getOrigin(), "origin");
        PlatformEmbedTokenIssueCommand.BusinessPrincipal principal = command.getPrincipal();
        if (principal == null || !StringUtils.hasText(principal.externalUserId())) {
            throw new PlatformEmbedTokenException("principal.externalUserId is required");
        }
        if (command.getBusinessSessionId() != null) {
            requireActiveBusinessSession(command.getProjectCode(), command.getBusinessSessionId());
        }

        long ttl = command.getTtlSeconds() == null || command.getTtlSeconds() <= 0
                ? properties.getDefaultTokenTtlSeconds()
                : command.getTtlSeconds();
        Instant now = clock.instant();
        if (command.getBusinessSessionExpiresAt() != null) {
            long expiresAt = command.getBusinessSessionExpiresAt();
            if (expiresAt <= 0) {
                throw new PlatformEmbedTokenException("embed business session expiry is invalid");
            }
            long remaining;
            try {
                remaining = Duration.between(now, Instant.ofEpochSecond(expiresAt)).getSeconds();
            } catch (DateTimeException | ArithmeticException invalid) {
                throw new PlatformEmbedTokenException("embed business session expiry is invalid", invalid);
            }
            if (remaining < 1) {
                throw new PlatformEmbedTokenException("embed business session is expired");
            }
            ttl = Math.min(ttl, remaining);
        }
        Instant expiresAt = now.plusSeconds(ttl);
        String keyId = activeKeyId();
        Map<String, Object> header = Map.of("alg", "HS256", "typ", "JWT", "kid", keyId);
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", properties.getIssuer());
        boolean hosted = command.getHostUserId() != null;
        if (employeePortal && !hosted) claims.put("employeePortal", true);
        if (hosted) {
            if (command.getHostUserId() < 1 || command.getBusinessSessionId() == null
                    || command.getBusinessSessionExpiresAt() == null || command.getAppId() == null
                    || !command.getAppId().matches("hosted:[a-f0-9]{32}")
                    || !("PORTAL".equals(command.getHostChannel()) || "EMBED".equals(command.getHostChannel()))) {
                throw new PlatformEmbedTokenException("missing verified application entry");
            }
            claims.put("hostUserId", command.getHostUserId());
            claims.put("hostChannel", command.getHostChannel());
        }
        claims.put("aud", properties.getAudience() + (hosted ? ".hosted" : ""));
        claims.put("tenantId", firstNonBlank(command.getTenantId(), "default"));
        claims.put("appId", firstNonBlank(command.getAppId(), command.getProjectCode()));
        claims.put("projectCode", command.getProjectCode());
        if (!hosted && command.getSdkInstanceBinding() != null) {
            claims.put("sdkInstanceBinding", command.getSdkInstanceBinding());
        }
        claims.put("agentId", command.getAgentId());
        claims.put("externalUserId", principal.externalUserId());
        claims.put("globalUserId", firstNonBlank(principal.globalUserId(), principal.externalUserId()));
        claims.put("userName", principal.userName());
        claims.put("pageKey", command.getPageKey());
        claims.put("pageInstanceId", command.getPageInstanceId());
        claims.put("route", command.getRoute());
        claims.put("origin", command.getOrigin());
        if (command.getBusinessSessionId() != null) {
            claims.put("businessSessionId", command.getBusinessSessionId());
        }
        claims.put("roles", principal.roles() == null ? List.of() : principal.roles());
        claims.put("attributes", principal.attributes() == null ? Map.of() : principal.attributes());
        claims.put("iat", now.getEpochSecond());
        claims.put("exp", expiresAt.getEpochSecond());
        claims.put("jti", "embed-token-" + UUID.randomUUID());

        String signingInput = base64UrlJson(header) + "." + base64UrlJson(claims);
        String token = signingInput + "." + sign(signingInput, signingSecret(keyId));
        return new PlatformEmbedTokenIssueResult(hosted ? "hosted." + token : token, ttl, expiresAt);
    }

    public PlatformEmbedTokenClaims verify(String token) {
        return verify(token, false);
    }

    public PlatformEmbedTokenClaims verifyHosted(String token) {
        if (token == null || !token.startsWith("hosted.")) throw new PlatformEmbedTokenException("invalid application token");
        return verify(token.substring("hosted.".length()), true);
    }

    private PlatformEmbedTokenClaims verify(String token, boolean hosted) {
        if (!StringUtils.hasText(token)) {
            throw new PlatformEmbedTokenException("embed token is required");
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            throw new PlatformEmbedTokenException("embed token format is invalid");
        }
        String signingInput = parts[0] + "." + parts[1];
        Map<String, Object> header = readPart(parts[0], "header");
        String expectedSignature = sign(signingInput, signingSecret(asString(header.get("kid"))));
        if (!MessageDigest.isEqual(
                expectedSignature.getBytes(StandardCharsets.UTF_8),
                parts[2].getBytes(StandardCharsets.UTF_8))) {
            throw new PlatformEmbedTokenException("embed token signature is invalid");
        }
        Map<String, Object> claims = readPart(parts[1], "payload");
        if (!properties.getIssuer().equals(asString(claims.get("iss")))) {
            throw new PlatformEmbedTokenException("embed token issuer is invalid");
        }
        if (!(properties.getAudience() + (hosted ? ".hosted" : "")).equals(asString(claims.get("aud")))) {
            throw new PlatformEmbedTokenException("embed token audience is invalid");
        }
        long exp = asLong(claims.get("exp"));
        if (exp <= 0 || !clock.instant().isBefore(Instant.ofEpochSecond(exp))) {
            throw new PlatformEmbedTokenException("embed token is expired");
        }
        String businessSessionId = asString(claims.get("businessSessionId"));
        if (businessSessionId != null) {
            requireActiveBusinessSession(asString(claims.get("projectCode")), businessSessionId);
        }
        PlatformEmbedTokenClaims result = new PlatformEmbedTokenClaims();
        result.setEmployeePortal(!hosted && Boolean.TRUE.equals(claims.get("employeePortal")));
        if (hosted) {
            result.setHostUserId(asLong(claims.get("hostUserId")));
            result.setHostChannel(asString(claims.get("hostChannel")));
        }
        result.setIssuer(asString(claims.get("iss")));
        result.setAudience(asString(claims.get("aud")));
        result.setTenantId(asString(claims.get("tenantId")));
        result.setAppId(asString(claims.get("appId")));
        result.setProjectCode(asString(claims.get("projectCode")));
        if (!hosted) result.setSdkInstanceBinding(asString(claims.get("sdkInstanceBinding")));
        result.setAgentId(asString(claims.get("agentId")));
        result.setExternalUserId(asString(claims.get("externalUserId")));
        result.setGlobalUserId(asString(claims.get("globalUserId")));
        result.setUserName(asString(claims.get("userName")));
        result.setPageKey(asString(claims.get("pageKey")));
        result.setPageInstanceId(asString(claims.get("pageInstanceId")));
        result.setRoute(asString(claims.get("route")));
        result.setOrigin(asString(claims.get("origin")));
        result.setBusinessSessionId(businessSessionId);
        result.setJti(asString(claims.get("jti")));
        result.setIssuedAt(asLong(claims.get("iat")));
        result.setExpiresAt(exp);
        result.setRoles(asStringList(claims.get("roles")));
        result.setAttributes(asMap(claims.get("attributes")));
        return result;
    }

    private void requireActiveBusinessSession(String projectCode, String sessionId) {
        if (businessSessions == null) {
            throw new PlatformEmbedTokenException("embed business session verification is unavailable");
        }
        businessSessions.requireActive(projectCode, sessionId);
    }

    private Map<String, Object> readPart(String value, String label) {
        try {
            return objectMapper.readValue(Base64.getUrlDecoder().decode(value), MAP_TYPE);
        } catch (Exception ex) {
            throw new PlatformEmbedTokenException("embed token " + label + " is invalid", ex);
        }
    }

    private String base64UrlJson(Object value) {
        try {
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(objectMapper.writeValueAsBytes(value));
        } catch (Exception ex) {
            throw new PlatformEmbedTokenException("embed token json serialization failed", ex);
        }
    }

    private String activeKeyId() {
        return StringUtils.hasText(properties.getActiveKeyId()) ? properties.getActiveKeyId() : "default";
    }

    private static void requireSigningKey(PlatformEmbedTokenProperties properties) {
        String activeKeyId = StringUtils.hasText(properties.getActiveKeyId())
                ? properties.getActiveKeyId()
                : "default";
        String mapped = properties.getSecrets() == null ? null : properties.getSecrets().get(activeKeyId);
        if (!StringUtils.hasText(mapped) && !StringUtils.hasText(properties.getSecret())) {
            throw new IllegalStateException("EAF_EMBED_TOKEN_SECRET or the active EAF_EMBED_TOKEN_SECRETS entry must be configured");
        }
    }

    private String signingSecret(String keyId) {
        String normalizedKeyId = StringUtils.hasText(keyId) ? keyId : activeKeyId();
        String mapped = properties.getSecrets() == null ? null : properties.getSecrets().get(normalizedKeyId);
        if (StringUtils.hasText(mapped)) {
            return mapped;
        }
        if ("default".equals(normalizedKeyId) || normalizedKeyId.equals(activeKeyId())) {
            return properties.getSecret();
        }
        throw new PlatformEmbedTokenException("embed token signing key is not configured: " + normalizedKeyId);
    }

    private String sign(String signingInput, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new PlatformEmbedTokenException("embed token signature failed", ex);
        }
    }

    private void requireText(String value, String name) {
        if (!StringUtils.hasText(value)) {
            throw new PlatformEmbedTokenException(name + " is required");
        }
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return null;
    }

    private String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private long asLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value != null) {
            try {
                return Long.parseLong(String.valueOf(value));
            } catch (NumberFormatException ignored) {
                return 0L;
            }
        }
        return 0L;
    }

    private List<String> asStringList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        return list.stream()
                .map(String::valueOf)
                .filter(StringUtils::hasText)
                .toList();
    }

    private Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, val) -> result.put(String.valueOf(key), val));
            return result;
        }
        return Map.of();
    }
}
