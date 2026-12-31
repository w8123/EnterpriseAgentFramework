package com.enterprise.ai.agent.registry;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class RegistrySecurityService {

    private static final long MAX_CLOCK_SKEW_SECONDS = 300;

    private final RegistryCredentialMapper credentialMapper;
    private final ObjectMapper objectMapper;

    @Transactional
    public RegistryCredentialEntity savePrimaryCredential(Long projectId,
                                                          String projectCode,
                                                          String appKey,
                                                          String appSecret) {
        if (projectId == null || !StringUtils.hasText(projectCode)) {
            throw new IllegalArgumentException("registry project is required");
        }
        if (!StringUtils.hasText(appKey) || !StringUtils.hasText(appSecret)) {
            throw new IllegalArgumentException("registry credential appKey/appSecret is required");
        }
        RegistryCredentialEntity entity = findPrimaryActiveCredential(projectCode).orElse(null);
        LocalDateTime now = LocalDateTime.now();
        if (entity == null) {
            entity = new RegistryCredentialEntity();
            entity.setProjectId(projectId);
            entity.setProjectCode(projectCode.trim());
            entity.setCreatedAt(now);
            entity.setAppKey(appKey.trim());
            entity.setAppSecret(appSecret.trim());
            entity.setStatus("ACTIVE");
            entity.setRevision(1L);
            entity.setUpdatedAt(now);
            credentialMapper.insert(entity);
        } else {
            if (java.util.Objects.equals(entity.getProjectId(), projectId)
                    && java.util.Objects.equals(entity.getProjectCode(), projectCode.trim())
                    && java.util.Objects.equals(entity.getAppKey(), appKey.trim())
                    && java.util.Objects.equals(entity.getAppSecret(), appSecret.trim())) return entity;
            int updated = credentialMapper.update(null, Wrappers.<RegistryCredentialEntity>lambdaUpdate()
                    .eq(RegistryCredentialEntity::getId, entity.getId())
                    .eq(RegistryCredentialEntity::getProjectId, projectId)
                    .eq(RegistryCredentialEntity::getProjectCode, projectCode.trim())
                    .eq(RegistryCredentialEntity::getStatus, "ACTIVE")
                    .eq(RegistryCredentialEntity::getRevision, entity.getRevision())
                    // Compare the exact bytes, including case and trailing spaces, on both engines.
                    .apply("HEX(app_key) = HEX({0})", entity.getAppKey())
                    .apply("HEX(app_secret) = HEX({0})", entity.getAppSecret())
                    .set(RegistryCredentialEntity::getAppKey, appKey.trim())
                    .set(RegistryCredentialEntity::getAppSecret, appSecret.trim())
                    .setSql("revision = revision + 1")
                    .set(RegistryCredentialEntity::getUpdatedAt, now));
            if (updated != 1) {
                throw new IllegalArgumentException("registry credential changed during rotation; reload and retry");
            }
        }
        return requireCredential(entity.getId());
    }

    /**
     * Full administrative policy replacement; credential identity is owned by rotation.
     *
     * <p>The credential revision is part of every published business-method execution binding
     * ({@code BusinessMethodExecutionRevision}). Embed origins, allowed Agents and token TTL do not
     * change how business methods are signed or called, so editing them must not invalidate published
     * Workflows; only a status change bumps the revision.</p>
     */
    @Transactional
    public RegistryCredentialEntity updateAdministrativePolicy(Long credentialId,
                                                               List<String> allowedOrigins,
                                                               List<String> allowedAgentIds,
                                                               int tokenTtlSeconds,
                                                               String status) {
        RegistryCredentialEntity current = requireCredential(credentialId);
        var update = Wrappers.<RegistryCredentialEntity>lambdaUpdate()
                .eq(RegistryCredentialEntity::getId, credentialId)
                .set(RegistryCredentialEntity::getAllowedOriginsJson, writeJson(allowedOrigins))
                .set(RegistryCredentialEntity::getAllowedAgentIdsJson, writeJson(allowedAgentIds))
                .set(RegistryCredentialEntity::getTokenTtlSeconds, tokenTtlSeconds)
                .set(RegistryCredentialEntity::getUpdatedAt, LocalDateTime.now());
        if (StringUtils.hasText(status) && !status.trim().equals(current.getStatus())) {
            update.set(RegistryCredentialEntity::getStatus, status.trim());
            update.setSql("revision = revision + 1");
        }
        if (credentialMapper.update(null, update) != 1) {
            throw new IllegalArgumentException("Credential not found: " + credentialId);
        }
        return requireCredential(credentialId);
    }

    @Transactional
    public RegistryCredentialEntity updateAgentAllowlist(Long id, List<String> agentIds) {
        if (agentIds == null || agentIds.isEmpty()) throw new IllegalArgumentException("Explicit list required");
        if (credentialMapper.update(null, Wrappers.<RegistryCredentialEntity>lambdaUpdate()
                .eq(RegistryCredentialEntity::getId, id)
                .set(RegistryCredentialEntity::getAllowedAgentIdsJson, writeJson(agentIds))
                .set(RegistryCredentialEntity::getUpdatedAt, LocalDateTime.now())) != 1)
            throw new IllegalArgumentException("Credential not found: " + id);
        return requireCredential(id);
    }

    private RegistryCredentialEntity requireCredential(Long credentialId) {
        RegistryCredentialEntity entity = credentialMapper.selectById(credentialId);
        if (entity == null) throw new IllegalArgumentException("Credential not found: " + credentialId);
        return entity;
    }

    public boolean embedPolicyDiffers(String projectCode, String appKey, List<String> origins,
                                      List<String> agents, Integer ttl) {
        if ((origins == null || origins.isEmpty()) && (agents == null || agents.isEmpty())
                && (ttl == null || ttl <= 0)) return false;
        var current = findActiveCredential(projectCode, appKey);
        return current != null && ((origins != null && !origins.isEmpty() && !writeJson(origins).equals(current.getAllowedOriginsJson()))
                || (agents != null && !agents.isEmpty() && !writeJson(agents).equals(current.getAllowedAgentIdsJson()))
                || (ttl != null && ttl > 0 && !ttl.equals(current.getTokenTtlSeconds())));
    }

    public void updateEmbedPolicy(String projectCode,
                                  String appKey,
                                  List<String> allowedOrigins,
                                  List<String> allowedAgentIds,
                                  Integer tokenTtlSeconds) {
        if (!StringUtils.hasText(projectCode) || !StringUtils.hasText(appKey)) {
            return;
        }
        RegistryCredentialEntity current = findActiveCredential(projectCode, appKey);
        if (current == null) return;
        var update = Wrappers.<RegistryCredentialEntity>lambdaUpdate()
                .eq(RegistryCredentialEntity::getProjectCode, projectCode)
                .eq(RegistryCredentialEntity::getAppKey, appKey)
                .eq(RegistryCredentialEntity::getRevision, current.getRevision())
                .eq(RegistryCredentialEntity::getStatus, "ACTIVE");
        boolean changed = false;
        if (allowedOrigins != null && !allowedOrigins.isEmpty()
                && !java.util.Objects.equals(writeJson(allowedOrigins), current.getAllowedOriginsJson())) {
            update.set(RegistryCredentialEntity::getAllowedOriginsJson, writeJson(allowedOrigins));
            changed = true;
        }
        if (allowedAgentIds != null && !allowedAgentIds.isEmpty()
                && !java.util.Objects.equals(writeJson(allowedAgentIds), current.getAllowedAgentIdsJson())) {
            update.set(RegistryCredentialEntity::getAllowedAgentIdsJson, writeJson(allowedAgentIds));
            changed = true;
        }
        if (tokenTtlSeconds != null && tokenTtlSeconds > 0
                && !java.util.Objects.equals(tokenTtlSeconds, current.getTokenTtlSeconds())) {
            update.set(RegistryCredentialEntity::getTokenTtlSeconds, tokenTtlSeconds);
            changed = true;
        }
        if (changed) {
            // Embed-only change: keep the revision so published business-method bindings stay valid.
            update.set(RegistryCredentialEntity::getUpdatedAt, LocalDateTime.now());
            if (credentialMapper.update(null, update) != 1) throw new IllegalArgumentException("registry credential policy changed concurrently");
        }
    }

    public static String extractHttpOrigin(String url) {
        if (!StringUtils.hasText(url)) {
            return null;
        }
        try {
            URI uri = URI.create(url.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null
                    || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                return null;
            }
            return scheme.toLowerCase(Locale.ROOT) + "://" + host.toLowerCase(Locale.ROOT)
                    + (uri.getPort() > 0 ? ":" + uri.getPort() : "");
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * Keeps active project credentials' embed origin allowlist aligned when the project's
     * {@code businessPageUrl} is configured or updated, preserving any additional origins
     * added by administrators without invalidating published business-method revisions.
     */
    @Transactional
    public void syncBusinessPageOrigin(String projectCode, String previousOrigin, String nextOrigin) {
        if (!StringUtils.hasText(projectCode) || (previousOrigin == null && nextOrigin == null)) {
            return;
        }
        List<RegistryCredentialEntity> credentials = credentialMapper.selectList(
                Wrappers.<RegistryCredentialEntity>lambdaQuery()
                        .eq(RegistryCredentialEntity::getProjectCode, projectCode.trim())
                        .eq(RegistryCredentialEntity::getStatus, "ACTIVE"));
        if (credentials == null || credentials.isEmpty()) {
            return;
        }
        for (RegistryCredentialEntity current : credentials) {
            List<String> existing = readOriginsOrNull(current.getAllowedOriginsJson());
            if (existing == null) {
                continue;
            }
            Set<String> merged = new LinkedHashSet<>(existing);
            if (previousOrigin != null && !Objects.equals(previousOrigin, nextOrigin)) {
                merged.remove(previousOrigin);
            }
            if (nextOrigin != null) {
                merged.add(nextOrigin);
            }
            String updatedJson = writeJson(List.copyOf(merged));
            if (!Objects.equals(updatedJson, current.getAllowedOriginsJson())) {
                credentialMapper.update(null, Wrappers.<RegistryCredentialEntity>lambdaUpdate()
                        .eq(RegistryCredentialEntity::getId, current.getId())
                        .eq(RegistryCredentialEntity::getRevision, current.getRevision())
                        .set(RegistryCredentialEntity::getAllowedOriginsJson, updatedJson)
                        .set(RegistryCredentialEntity::getUpdatedAt, LocalDateTime.now()));
            }
        }
    }

    private List<String> readOriginsOrNull(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            var tree = objectMapper.readTree(json);
            if (tree == null || !tree.isArray()) {
                return null;
            }
            var result = new java.util.ArrayList<String>();
            for (var item : tree) {
                if (!item.isTextual() || !StringUtils.hasText(item.textValue())) {
                    return null;
                }
                result.add(item.textValue().trim());
            }
            return result;
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * 管理端展示接入配置用：取该项目下一条 ACTIVE 凭证（多凭证时取最近更新的）。
     */
    public Optional<RegistryCredentialEntity> findPrimaryActiveCredential(String projectCode) {
        if (!StringUtils.hasText(projectCode)) {
            return Optional.empty();
        }
        return Optional.ofNullable(credentialMapper.selectOne(Wrappers.<RegistryCredentialEntity>lambdaQuery()
                .eq(RegistryCredentialEntity::getProjectCode, projectCode.trim())
                .eq(RegistryCredentialEntity::getStatus, "ACTIVE")
                .orderByDesc(RegistryCredentialEntity::getUpdatedAt)
                .orderByDesc(RegistryCredentialEntity::getId)
                .last("LIMIT 1")));
    }

    public RegistryCredentialEntity verifyRequired(String projectCode, RegistrySignatureHeaders headers) {
        RegistryCredentialEntity credential = findActiveCredential(projectCode, headers == null ? null : headers.appKey());
        if (credential == null) {
            throw new IllegalArgumentException("registry project credential is invalid");
        }
        if (headers == null
                || !StringUtils.hasText(headers.timestamp())
                || !StringUtils.hasText(headers.nonce())
                || !StringUtils.hasText(headers.signature())) {
            throw new IllegalArgumentException("registry request signature headers are required");
        }
        if (credential.getExpiresAt() != null && credential.getExpiresAt().isBefore(LocalDateTime.now())) {
            throw new IllegalArgumentException("registry project credential is expired");
        }
        validateTimestamp(headers.timestamp());
        String message = projectCode + "\n" + headers.timestamp() + "\n" + headers.nonce();
        String expected = hmacSha256Hex(credential.getAppSecret(), message);
        if (!expected.equalsIgnoreCase(headers.signature())) {
            throw new IllegalArgumentException("registry request signature is invalid");
        }
        return credential;
    }

    private RegistryCredentialEntity findActiveCredential(String projectCode, String appKey) {
        if (!StringUtils.hasText(projectCode) || !StringUtils.hasText(appKey)) {
            return null;
        }
        return credentialMapper.selectOne(Wrappers.<RegistryCredentialEntity>lambdaQuery()
                .eq(RegistryCredentialEntity::getProjectCode, projectCode)
                .eq(RegistryCredentialEntity::getAppKey, appKey)
                .eq(RegistryCredentialEntity::getStatus, "ACTIVE")
                .last("limit 1"));
    }

    private void validateTimestamp(String raw) {
        try {
            long epochMillis = Long.parseLong(raw);
            long skew = Math.abs(ChronoUnit.SECONDS.between(Instant.ofEpochMilli(epochMillis), Instant.now()));
            if (skew > MAX_CLOCK_SKEW_SECONDS) {
                throw new IllegalArgumentException("注册中心请求时间戳超出允许范围");
            }
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("注册中心请求时间戳无效");
        }
    }

    private String hmacSha256Hex(String secret, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("签名计算失败", ex);
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalArgumentException("embed policy json serialize failed", ex);
        }
    }

    public record RegistrySignatureHeaders(String appKey, String timestamp, String nonce, String signature) {
    }
}
