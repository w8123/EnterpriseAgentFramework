package com.enterprise.ai.control.agentskill;

import com.enterprise.ai.control.agentskill.AgentSkillContracts.BindingDescriptor;
import com.enterprise.ai.control.agentskill.AgentSkillContracts.DownloadLinkView;
import com.enterprise.ai.control.agentskill.AgentSkillContracts.SkillSummary;
import com.enterprise.ai.control.agentskill.AgentSkillContracts.VersionView;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Issues and verifies short-lived HMAC-signed download links for published Skill packages so users
 * can hand a temporary direct URL to external AI tools without exposing private/project Skills publicly.
 */
@Service
public class AgentSkillDownloadLinkService {

    public static final long MIN_TTL_SECONDS = 300L;
    public static final long DEFAULT_TTL_SECONDS = 86_400L;
    public static final long MAX_TTL_SECONDS = 604_800L;
    private static final String ISSUER = "reachai-skill-dl";
    private static final String KEY_DERIVATION_CONTEXT = "reachai-agent-skill-download-link-v1";

    private final AgentSkillCatalogService catalogService;
    private final ObjectMapper objectMapper;
    private final byte[] signingKey;
    private final Clock clock;

    @Autowired
    public AgentSkillDownloadLinkService(
            AgentSkillCatalogService catalogService,
            ObjectMapper objectMapper,
            @Autowired(required = false) Environment environment,
            @Value("${reachai.skill.download-link-secret:}") String configuredSecret) {
        this(catalogService, objectMapper, resolveSigningKey(configuredSecret, environment), Clock.systemUTC());
    }

    AgentSkillDownloadLinkService(
            AgentSkillCatalogService catalogService,
            ObjectMapper objectMapper,
            byte[] signingKey,
            Clock clock) {
        this.catalogService = catalogService;
        this.objectMapper = objectMapper;
        this.signingKey = signingKey.clone();
        this.clock = clock;
    }

    public DownloadLinkView issue(SkillSummary skill,
                                  VersionView version,
                                  Long requestedTtlSeconds,
                                  String baseUrl) {
        if (skill == null || version == null
                || !"ACTIVE".equalsIgnoreCase(skill.status())
                || !AgentSkillCatalogService.STATUS_PUBLISHED.equals(version.status())) {
            throw AgentSkillException.invalidState("仅已发布版本支持生成下载链接");
        }
        long ttlSeconds = requestedTtlSeconds == null ? DEFAULT_TTL_SECONDS : requestedTtlSeconds;
        if (ttlSeconds < MIN_TTL_SECONDS || ttlSeconds > MAX_TTL_SECONDS) {
            throw new AgentSkillException("SKILL_REQUEST_INVALID", HttpStatus.BAD_REQUEST,
                    "下载链接有效期需在 5 分钟至 7 天之间");
        }
        Instant expiresAt = clock.instant().plusSeconds(ttlSeconds);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("iss", ISSUER);
        payload.put("sid", skill.id());
        payload.put("vid", version.id());
        payload.put("sha", version.sourceSha256());
        payload.put("exp", expiresAt.getEpochSecond());

        String payloadEncoded = encodeJson(payload);
        String signature = sign(payloadEncoded);
        String token = payloadEncoded + "." + signature;
        String filename = zipFilename(skill.name(), version.version());
        String prefix = trimTrailingSlash(baseUrl);
        String url = prefix + "/api/skills/downloads/" + token + "/" + filename;
        return new DownloadLinkView(
                url,
                version.version(),
                false,
                LocalDateTime.ofInstant(expiresAt, ZoneId.systemDefault()),
                ttlSeconds);
    }

    public ResolvedDownload resolveAndLoad(String token) {
        if (!StringUtils.hasText(token)) {
            throw AgentSkillException.notFound("下载链接无效");
        }
        String trimmed = token.trim();
        String[] parts = trimmed.split("\\.", -1);
        if (parts.length != 2 || !StringUtils.hasText(parts[0]) || !StringUtils.hasText(parts[1])) {
            throw AgentSkillException.notFound("下载链接无效");
        }
        String expectedSignature = sign(parts[0]);
        if (!MessageDigest.isEqual(
                expectedSignature.getBytes(StandardCharsets.UTF_8),
                parts[1].getBytes(StandardCharsets.UTF_8))) {
            throw AgentSkillException.notFound("下载链接无效");
        }
        JsonNode payload = decodeJson(parts[0]);
        if (!ISSUER.equals(payload.path("iss").asText(""))) {
            throw AgentSkillException.notFound("下载链接无效");
        }
        long exp = payload.path("exp").asLong(0L);
        if (exp <= 0L || !clock.instant().isBefore(Instant.ofEpochSecond(exp))) {
            throw new AgentSkillException("SKILL_DOWNLOAD_LINK_EXPIRED", HttpStatus.GONE,
                    "下载链接已过期，请在 Skill 管理页重新生成");
        }
        long skillId = payload.path("sid").asLong(0L);
        long versionId = payload.path("vid").asLong(0L);
        String expectedSha = payload.path("sha").asText("");
        if (skillId <= 0L || versionId <= 0L || !StringUtils.hasText(expectedSha)) {
            throw AgentSkillException.notFound("下载链接无效");
        }
        BindingDescriptor descriptor = catalogService.publishedVersionPackage(skillId, versionId);
        if (!expectedSha.equalsIgnoreCase(descriptor.version().sourceSha256())) {
            throw AgentSkillException.notFound("下载链接已失效");
        }
        byte[] bytes = catalogService.packageBytes(skillId, versionId);
        return new ResolvedDownload(
                zipFilename(descriptor.skill().name(), descriptor.version().version()),
                descriptor.version().sourceSha256(),
                bytes);
    }

    public static String zipFilename(String skillName, String version) {
        String safeName = sanitizeFilenameSegment(skillName, "skill");
        String safeVersion = sanitizeFilenameSegment(version, "latest");
        return safeName + "-" + safeVersion + ".zip";
    }

    public static String requestBaseUrl(HttpServletRequest request) {
        if (request == null) {
            return "";
        }
        String scheme = headerOrDefault(request, "X-Forwarded-Proto", request.getScheme());
        String forwardedHost = headerOrDefault(request, "X-Forwarded-Host", "");
        String hostHeader = headerOrDefault(request, "Host", "");
        String host = !forwardedHost.isEmpty()
                ? forwardedHost
                : (!hostHeader.isEmpty() ? hostHeader : request.getServerName());
        boolean forwarded = StringUtils.hasText(request.getHeader("X-Forwarded-Proto"))
                || !forwardedHost.isEmpty();
        String forwardedPort = headerOrDefault(request, "X-Forwarded-Port", "");
        int portNumber;
        if (hostHasPort(host)) {
            portNumber = -1;
        } else if (forwarded) {
            portNumber = parsePort(forwardedPort);
        } else if (!hostHeader.isEmpty()) {
            portNumber = -1;
        } else {
            portNumber = request.getServerPort();
        }
        String port = portNumber <= 0 || portNumber > 65535 ? "" : ":" + portNumber;
        if (("http".equalsIgnoreCase(scheme) && portNumber == 80)
                || ("https".equalsIgnoreCase(scheme) && portNumber == 443)) {
            port = "";
        }
        String contextPath = request.getContextPath() == null ? "" : request.getContextPath();
        return scheme + "://" + host + port + contextPath;
    }

    private static boolean hostHasPort(String host) {
        if (!StringUtils.hasText(host)) {
            return false;
        }
        if (host.startsWith("[")) {
            int closing = host.indexOf(']');
            return closing >= 0 && closing + 1 < host.length() && host.charAt(closing + 1) == ':';
        }
        return host.indexOf(':') > 0;
    }

    private static int parsePort(String value) {
        if (!StringUtils.hasText(value)) {
            return -1;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException invalid) {
            return -1;
        }
    }

    private String encodeJson(Map<String, Object> value) {
        try {
            byte[] json = objectMapper.writeValueAsBytes(value);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(json);
        } catch (Exception ex) {
            throw new AgentSkillException("SKILL_DOWNLOAD_LINK_FAILED", HttpStatus.INTERNAL_SERVER_ERROR,
                    "生成下载链接失败", ex);
        }
    }

    private JsonNode decodeJson(String encoded) {
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(encoded);
            return objectMapper.readTree(decoded);
        } catch (Exception ex) {
            throw AgentSkillException.notFound("下载链接无效");
        }
    }

    private String sign(String payloadEncoded) {
        byte[] digest = hmacSha256(signingKey, payloadEncoded.getBytes(StandardCharsets.UTF_8));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    }

    private static byte[] resolveSigningKey(String configuredSecret,
                                            Environment environment) {
        if (StringUtils.hasText(configuredSecret)) {
            return hmacSha256(
                    configuredSecret.trim().getBytes(StandardCharsets.UTF_8),
                    KEY_DERIVATION_CONTEXT.getBytes(StandardCharsets.UTF_8));
        }
        String embedSecret = activeEmbedSecret(environment);
        if (StringUtils.hasText(embedSecret)) {
            return hmacSha256(
                    embedSecret.trim().getBytes(StandardCharsets.UTF_8),
                    KEY_DERIVATION_CONTEXT.getBytes(StandardCharsets.UTF_8));
        }
        byte[] ephemeral = new byte[32];
        new SecureRandom().nextBytes(ephemeral);
        return ephemeral;
    }

    private static String activeEmbedSecret(Environment environment) {
        if (environment == null) {
            return null;
        }
        Binder binder = Binder.get(environment);
        String activeKeyId = binder.bind("eaf.embed-token.active-key-id", String.class).orElse("default");
        if (!StringUtils.hasText(activeKeyId)) {
            activeKeyId = "default";
        }
        Map<String, String> secrets = binder
                .bind("eaf.embed-token.secrets", Bindable.mapOf(String.class, String.class))
                .orElse(Map.of());
        String mapped = secrets.get(activeKeyId);
        if (StringUtils.hasText(mapped)) {
            return mapped;
        }
        return binder.bind("eaf.embed-token.secret", String.class).orElse(null);
    }

    private static byte[] hmacSha256(byte[] key, byte[] input) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(input);
        } catch (Exception ex) {
            throw new IllegalStateException("HmacSHA256 unavailable", ex);
        }
    }

    private static String headerOrDefault(HttpServletRequest request, String name, String fallback) {
        String value = request.getHeader(name);
        return StringUtils.hasText(value) ? value.split(",")[0].trim() : fallback;
    }

    private static String trimTrailingSlash(String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        String trimmed = value.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String sanitizeFilenameSegment(String value, String fallback) {
        if (!StringUtils.hasText(value)) {
            return fallback;
        }
        String cleaned = value.trim().replaceAll("[^A-Za-z0-9._+-]", "-");
        return cleaned.isEmpty() ? fallback : cleaned;
    }

    public record ResolvedDownload(String filename, String sha256, byte[] body) {
    }
}
