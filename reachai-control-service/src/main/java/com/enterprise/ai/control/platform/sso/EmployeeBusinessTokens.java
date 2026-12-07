package com.enterprise.ai.control.platform.sso;

import com.enterprise.ai.common.lock.MySqlAdvisoryLock;
import com.enterprise.ai.control.identity.sso.BusinessSsoProvider;
import com.enterprise.ai.control.identity.sso.BusinessSsoProviderStore;
import com.enterprise.ai.control.identity.sso.BusinessSsoSecretCipher;
import com.enterprise.ai.control.mcp.application.employee.McpEmployeeProtocolService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 「用员工自己的令牌调用」: the token a business system gave an employee when they signed in to ReachAI with
 * their business account. Runtime asks for it when it calls that system for that employee, so the system
 * applies the employee's own permissions and records the employee, not a shared account.
 *
 * <p>When database storage and {@link BusinessSsoSecretCipher} are wired (normal production deployments),
 * tokens are encrypted at rest with AES-GCM (AAD bound to tenant, project, user and provider) in
 * {@code control_employee_business_token} so multi-replica Control clusters share sign-in, expiration,
 * and logout immediately and survive restarts. Plaintext tokens are never persisted, logged, or audited.
 * Pure unit tests without persistence fall back seamlessly to a bounded in-memory map.</p>
 */
@Slf4j
@Component
public class EmployeeBusinessTokens {

    /** Nobody keeps a token longer than this, even when the business system never says it expired. */
    static final Duration MAX_HOLD = Duration.ofDays(7);
    private static final int MAX_TOKENS = 20_000;
    private static final String AAD_PREFIX = "reachai-employee-business-token:";

    private final BusinessSsoProviderStore store;
    private final Clock clock;
    private final Map<String, Held> memoryTokens = new ConcurrentHashMap<>();
    private final AtomicBoolean dbUnavailableLogged = new AtomicBoolean(false);
    private EmployeeBusinessTokenMapper mapper;
    private BusinessSsoSecretCipher cipher;
    private JdbcTemplate jdbcTemplate;

    @Autowired
    public EmployeeBusinessTokens(BusinessSsoProviderStore store) {
        this(store, Clock.systemUTC(), null, null);
    }

    EmployeeBusinessTokens(BusinessSsoProviderStore store, Clock clock) {
        this(store, clock, null, null);
    }

    EmployeeBusinessTokens(BusinessSsoProviderStore store,
                           Clock clock,
                           EmployeeBusinessTokenMapper mapper,
                           BusinessSsoSecretCipher cipher) {
        this.store = store;
        this.clock = clock;
        this.mapper = mapper;
        this.cipher = cipher;
    }

    @Autowired(required = false)
    void setPersistence(EmployeeBusinessTokenMapper mapper, BusinessSsoSecretCipher cipher) {
        this.mapper = mapper;
        this.cipher = cipher;
    }

    @Autowired(required = false)
    void setJdbcTemplate(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** Called right after a successful employee sign-in through {@code provider}. */
    public void signedIn(BusinessSsoProvider provider, String tenantId, String externalUserId, String token) {
        if (provider == null || !provider.usesEmployeeToken() || !StringUtils.hasText(token)
                || token.length() > 4096 || token.chars().anyMatch(ch -> ch < 0x20 || ch == 0x7f)) {
            return;
        }
        String normalizedTenant = normalizeTenant(tenantId);
        String projectCode = provider.projectCode() == null ? "" : provider.projectCode().trim();
        String user = externalUserId == null ? "" : externalUserId.trim();
        String memKey = key(normalizedTenant, projectCode, user);
        if (memKey == null) return;
        Instant now = clock.instant();
        Instant expiresAt = now.plus(MAX_HOLD);
        if (dbEnabled()) {
            try {
                persistEncrypted(tokenKeyHash(memKey), normalizedTenant, projectCode, user,
                        provider.code(), token.trim(), expiresAt, now);
                memoryTokens.remove(memKey);
                return;
            } catch (DataAccessException unavailable) {
                logDbFallbackOnce("write", unavailable);
            }
        }
        putInMemory(memKey, new Held(provider.code(), token.trim(), expiresAt), now);
    }

    /** What Runtime should do for this employee in this system right now. */
    public Resolution resolve(String tenantId, String projectCode, String externalUserId) {
        String normalizedTenant = normalizeTenant(tenantId);
        String memKey = key(normalizedTenant, projectCode, externalUserId);
        // The platform's own evaluation account has no business login; it only ever reads.
        if (memKey == null || McpEmployeeProtocolService.PLATFORM_EVAL_USER.equals(externalUserId.trim())) {
            return Resolution.OFF;
        }
        String mode = BusinessSsoProvider.EMPLOYEE_TOKEN_OFF;
        Map<String, Set<String>> originsByProvider = new java.util.LinkedHashMap<>();
        Set<String> allOrigins = new LinkedHashSet<>();
        for (BusinessSsoProvider provider : store.list()) {
            if (!provider.active() || !provider.usesEmployeeToken()
                    || !projectCode.trim().equals(provider.projectCode())) {
                continue;
            }
            if (!BusinessSsoProvider.EMPLOYEE_TOKEN_REQUIRED.equals(mode)) mode = provider.employeeToken();
            Set<String> providerOrigins = new LinkedHashSet<>();
            addOrigin(providerOrigins, provider.tokenUrl());
            addOrigin(providerOrigins, provider.userInfoUrl());
            if (!providerOrigins.isEmpty()) {
                originsByProvider.put(provider.code(), providerOrigins);
                allOrigins.addAll(providerOrigins);
            }
        }
        if (BusinessSsoProvider.EMPLOYEE_TOKEN_OFF.equals(mode) || allOrigins.isEmpty()) {
            deleteToken(memKey);
            return Resolution.OFF;
        }
        Held held = loadHeld(memKey);
        if (held != null && !held.expiresAt().isAfter(clock.instant())) {
            deleteToken(memKey);
            held = null;
        }
        // Only send a held token to origins of the exact provider that issued it.
        if (held != null) {
            Set<String> issuerOrigins = originsByProvider.get(held.providerCode());
            if (issuerOrigins == null || issuerOrigins.isEmpty()) {
                deleteToken(memKey);
                return new Resolution(mode, List.copyOf(allOrigins), null);
            }
            return new Resolution(mode, List.copyOf(issuerOrigins), held.token());
        }
        return new Resolution(mode, List.copyOf(allOrigins), null);
    }

    /** The business system refused the token: forget it across all replicas so the employee signs in again. */
    public void expired(String tenantId, String projectCode, String externalUserId) {
        String memKey = key(normalizeTenant(tenantId), projectCode, externalUserId);
        if (memKey != null) deleteToken(memKey);
    }

    /** Revokes all held business tokens for a user across all projects (on logout or account disable). */
    public void revokeUser(String tenantId, String externalUserId) {
        if (!StringUtils.hasText(externalUserId)) return;
        String normalizedTenant = normalizeTenant(tenantId);
        String trimmedUser = externalUserId.trim();
        String prefix = normalizedTenant + "\n";
        String suffix = "\n" + trimmedUser;
        memoryTokens.keySet().removeIf(k -> k.startsWith(prefix) && k.endsWith(suffix));
        if (dbEnabled()) {
            try {
                mapper.deleteByTenantAndUser(normalizedTenant, trimmedUser);
            } catch (DataAccessException unavailable) {
                logDbFallbackOnce("revoke", unavailable);
            }
        }
    }

    @Scheduled(cron = "${reachai.employee-token.purge-cron:0 17 * * * *}")
    public void purgeExpired() {
        Instant now = clock.instant();
        memoryTokens.values().removeIf(held -> !held.expiresAt().isAfter(now));
        if (!dbEnabled()) return;
        MySqlAdvisoryLock.runIfAcquired(
                jdbcTemplate == null ? null : jdbcTemplate.getDataSource(),
                "reachai_employee_biz_token_purge",
                () -> {
                    LocalDateTime cutoff = toUtcDateTime(now);
                    long deadline = System.currentTimeMillis() + 15_000L;
                    try {
                        while (System.currentTimeMillis() < deadline
                                && mapper.deleteExpiredBefore(cutoff, 5000) > 0) {
                            // chunked cleanup within time budget
                        }
                    } catch (DataAccessException unavailable) {
                        logDbFallbackOnce("purge", unavailable);
                    }
                });
    }

    private boolean dbEnabled() {
        return mapper != null && cipher != null && cipher.available();
    }

    private void persistEncrypted(String tokenKey, String tenantId, String projectCode, String externalUserId,
                                  String providerCode, String plaintextToken, Instant expiresAt, Instant now) {
        String encrypted = cipher.encryptWithAad(plaintextToken, aad(tokenKey, providerCode));
        EmployeeBusinessTokenEntity row = new EmployeeBusinessTokenEntity();
        row.setTokenKey(tokenKey);
        row.setTenantId(tenantId);
        row.setProjectCode(projectCode);
        row.setExternalUserId(externalUserId);
        row.setProviderCode(providerCode);
        row.setTokenCiphertext(encrypted);
        row.setExpiresAt(toUtcDateTime(expiresAt));
        row.setUpdatedAt(toUtcDateTime(now));
        if (mapper.selectById(tokenKey) != null) {
            mapper.updateById(row);
        } else {
            try {
                mapper.insert(row);
            } catch (DuplicateKeyException race) {
                mapper.updateById(row);
            }
        }
    }

    private Held loadHeld(String memKey) {
        if (dbEnabled()) {
            String hash = tokenKeyHash(memKey);
            try {
                EmployeeBusinessTokenEntity row = mapper.selectById(hash);
                if (row != null) {
                    try {
                        String plaintext = cipher.decryptWithAad(row.getTokenCiphertext(),
                                aad(hash, row.getProviderCode()));
                        Instant expires = row.getExpiresAt() == null
                                ? Instant.EPOCH : row.getExpiresAt().toInstant(ZoneOffset.UTC);
                        return new Held(row.getProviderCode(), plaintext, expires);
                    } catch (IllegalStateException tamperedOrRotated) {
                        log.warn("[EmployeeToken] discarding unreadable token key={}", hash.substring(0, 8));
                        mapper.deleteById(hash);
                        return null;
                    }
                }
            } catch (DataAccessException unavailable) {
                logDbFallbackOnce("read", unavailable);
            }
        }
        return memoryTokens.get(memKey);
    }

    private void deleteToken(String memKey) {
        memoryTokens.remove(memKey);
        if (dbEnabled()) {
            try {
                mapper.deleteById(tokenKeyHash(memKey));
            } catch (DataAccessException unavailable) {
                logDbFallbackOnce("delete", unavailable);
            }
        }
    }

    private void putInMemory(String memKey, Held held, Instant now) {
        if (memoryTokens.size() >= MAX_TOKENS) {
            memoryTokens.values().removeIf(item -> !item.expiresAt().isAfter(now));
            if (memoryTokens.size() >= MAX_TOKENS) {
                int evictTarget = Math.max(1, MAX_TOKENS / 10);
                memoryTokens.entrySet().stream()
                        .sorted(java.util.Comparator.comparing(e -> e.getValue().expiresAt()))
                        .limit(evictTarget)
                        .map(Map.Entry::getKey)
                        .toList()
                        .forEach(memoryTokens::remove);
            }
        }
        memoryTokens.put(memKey, held);
    }

    private void logDbFallbackOnce(String op, DataAccessException unavailable) {
        if (dbUnavailableLogged.compareAndSet(false, true)) {
            log.warn("[EmployeeToken] DB persistence unavailable during {}, falling back to local memory: {}",
                    op, unavailable.getMostSpecificCause().getMessage());
        }
    }

    private static String normalizeTenant(String tenantId) {
        return StringUtils.hasText(tenantId) ? tenantId.trim().toLowerCase(Locale.ROOT) : "default";
    }

    private static String key(String normalizedTenant, String projectCode, String externalUserId) {
        if (!StringUtils.hasText(projectCode) || !StringUtils.hasText(externalUserId)) return null;
        return normalizedTenant + "\n" + projectCode.trim() + "\n" + externalUserId.trim();
    }

    static String tokenKeyHash(String canonicalKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonicalKey.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static String aad(String tokenKey, String providerCode) {
        return AAD_PREFIX + tokenKey + ":" + (providerCode == null ? "" : providerCode);
    }

    private static LocalDateTime toUtcDateTime(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC).withNano(0);
    }

    private static void addOrigin(Set<String> origins, String url) {
        if (!StringUtils.hasText(url)) return;
        try {
            URI uri = URI.create(url.trim());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!StringUtils.hasText(uri.getHost()) || !(scheme.equals("http") || scheme.equals("https"))) return;
            int port = uri.getPort() >= 0 ? uri.getPort() : scheme.equals("https") ? 443 : 80;
            origins.add(scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT) + ":" + port);
        } catch (IllegalArgumentException ignored) {
            // an address that cannot be parsed is never a place to send a token
        }
    }

    private record Held(String providerCode, String token, Instant expiresAt) {
    }

    /**
     * @param mode    OFF, PREFERRED or REQUIRED
     * @param origins {@code scheme://host:port} the token may be sent to
     * @param token   the employee's token, or null when there is none to use
     */
    public record Resolution(String mode, List<String> origins, String token) {
        static final Resolution OFF = new Resolution(BusinessSsoProvider.EMPLOYEE_TOKEN_OFF, List.of(), null);

        @Override
        public String toString() {
            return "Resolution[mode=" + mode + ", origins=" + origins + ", token=" + (token == null ? "none" : "***") + "]";
        }
    }
}
