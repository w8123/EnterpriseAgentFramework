package com.enterprise.ai.control.platform;

import com.enterprise.ai.control.mcp.application.employee.AiToolConnectionService;
import com.enterprise.ai.control.mcp.application.employee.AiToolConnectionService.EmployeeOwner;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Password-free sign-in for the employee personal page. The chat panel, already
 * holding a verified Embed Token, asks for a short single-use ticket; the page
 * opened in a new browser tab trades it for a session that carries the same
 * synced employee.
 *
 * <p>When {@link EmployeePortalSessionMapper} is available, tickets and live sessions
 * are persisted in {@code control_employee_portal_session} keyed strictly by SHA-256
 * {@code token_digest} (raw tickets and bearer tokens are never stored at rest), enabling
 * seamless multi-instance Control HA and immediate cross-replica logout revocation. If no
 * mapper is wired or the table has not yet been migrated, the service logs a single warning
 * and falls back cleanly to bounded local memory.
 */
@Service
public class EmployeePortalSessionService {

    private static final Logger log = LoggerFactory.getLogger(EmployeePortalSessionService.class);

    static final Duration TICKET_TTL = Duration.ofSeconds(60);
    static final Duration SESSION_TTL = Duration.ofHours(2);
    static final String DIGEST_VALUE_PREFIX = "sha256:";
    private static final String KIND_TICKET = "TICKET";
    private static final String KIND_SESSION = "SESSION";
    private static final int MAX_ENTRIES = 10_000;
    private static final int CLEANUP_BATCH_LIMIT = 128;
    private static final int CLEANUP_EVERY_WRITES = 64;
    private static final long TOUCH_MIN_INTERVAL_SECONDS = 60L;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Map<String, Entry> tickets = new ConcurrentHashMap<>();
    private final Map<String, Entry> sessions = new ConcurrentHashMap<>();
    private final Map<String, String> sessionsByDigest = new ConcurrentHashMap<>();
    private final SecureRandom secureRandom = new SecureRandom();
    private final ReentrantReadWriteLock sessionCommitGate = new ReentrantReadWriteLock();
    private final AtomicBoolean persistenceFallbackWarned = new AtomicBoolean(false);
    private final AtomicInteger persistenceWriteCounter = new AtomicInteger(0);
    private final Clock clock;
    private final PlatformEmbedBusinessSessionRevocation businessSessions;
    private volatile EmployeePortalSessionMapper sessionMapper;

    public EmployeePortalSessionService() {
        this(Clock.systemUTC(), null, null);
    }

    EmployeePortalSessionService(Clock clock) {
        this(clock, null, null);
    }

    @Autowired
    public EmployeePortalSessionService(PlatformEmbedBusinessSessionRevocation businessSessions) {
        this(Clock.systemUTC(), businessSessions, null);
    }

    EmployeePortalSessionService(Clock clock, PlatformEmbedBusinessSessionRevocation businessSessions) {
        this(clock, businessSessions, null);
    }

    EmployeePortalSessionService(Clock clock,
                                 PlatformEmbedBusinessSessionRevocation businessSessions,
                                 EmployeePortalSessionMapper sessionMapper) {
        this.clock = clock;
        this.businessSessions = businessSessions;
        this.sessionMapper = sessionMapper;
    }

    @Autowired(required = false)
    void setSessionMapper(EmployeePortalSessionMapper sessionMapper) {
        this.sessionMapper = sessionMapper;
    }

    public Issued issueTicket(EmployeeOwner owner) {
        return issueTicket(owner, null);
    }

    public Issued issueTicket(EmployeeOwner owner, ChatGrant chat) {
        return put(tickets, owner, chat, TICKET_TTL);
    }

    /** Redeems a ticket exactly once; an unknown, used or expired ticket yields empty. */
    public Optional<Issued> redeem(String ticket) {
        if (ticket == null || ticket.isBlank()) {
            return Optional.empty();
        }
        String trimmed = ticket.trim();
        Entry local = tickets.remove(trimmed);
        Instant now = nowMicros();
        EmployeePortalSessionMapper mapper = this.sessionMapper;
        if (mapper != null) {
            String digest = AiToolConnectionService.sha256Hex(trimmed);
            try {
                int consumed = mapper.consumeActiveTicket(digest, toUtc(now));
                if (consumed != 1) {
                    return Optional.empty();
                }
                Entry source = local;
                if (source == null) {
                    EmployeePortalSessionEntity row = mapper.findByDigestAndKind(digest, KIND_TICKET);
                    source = toEntry(row, digest);
                }
                if (source == null || source.expired(now) || !active(source.chat())) {
                    return Optional.empty();
                }
                return Optional.of(put(sessions, source.owner(), source.chat(), SESSION_TTL));
            } catch (PlatformEmbedTokenException expiredDuringRedeem) {
                return Optional.empty();
            } catch (DataAccessException ex) {
                warnPersistenceFallbackOnce(ex);
            }
        }
        if (local == null || local.expired(now) || !active(local.chat())) {
            return Optional.empty();
        }
        try {
            return Optional.of(put(sessions, local.owner(), local.chat(), SESSION_TTL));
        } catch (PlatformEmbedTokenException expiredDuringRedeem) {
            return Optional.empty();
        }
    }

    public Optional<EmployeeOwner> resolve(String token) {
        return session(token).map(Issued::owner);
    }

    /** Used only for pending confirmations: never persist a live portal bearer token. */
    public Optional<Issued> sessionByDigest(String digest) {
        if (digest == null || !digest.matches("[0-9a-f]{64}")) {
            return Optional.empty();
        }
        String localToken = sessionsByDigest.get(digest);
        if (localToken != null) {
            Optional<Issued> resolved = session(localToken);
            if (resolved.isEmpty() || !MessageDigest.isEqual(
                    AiToolConnectionService.sha256Hex(resolved.get().value()).getBytes(StandardCharsets.US_ASCII),
                    digest.getBytes(StandardCharsets.US_ASCII))) {
                sessionsByDigest.remove(digest, localToken);
                return Optional.empty();
            }
            return resolved;
        }
        EmployeePortalSessionMapper mapper = this.sessionMapper;
        if (mapper != null) {
            Instant now = nowMicros();
            try {
                EmployeePortalSessionEntity row = mapper.findByDigestAndKind(digest, KIND_SESSION);
                if (row == null || row.getRevokedAt() != null) {
                    return Optional.empty();
                }
                Entry entry = toEntry(row, digest);
                if (entry == null || entry.expired(now) || !active(entry.chat())) {
                    mapper.revokeSession(digest, toUtc(now));
                    return Optional.empty();
                }
                return Optional.of(new Issued(DIGEST_VALUE_PREFIX + digest, entry.expiresAt(), entry.owner(), entry.chat()));
            } catch (DataAccessException ex) {
                warnPersistenceFallbackOnce(ex);
            }
        }
        return Optional.empty();
    }

    /** The live session behind a portal token, with its chat grant and expiry. */
    public Optional<Issued> session(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String trimmed = token.trim();
        Instant now = nowMicros();
        EmployeePortalSessionMapper mapper = this.sessionMapper;
        if (mapper != null) {
            String digest = AiToolConnectionService.sha256Hex(trimmed);
            try {
                EmployeePortalSessionEntity row = mapper.findByDigestAndKind(digest, KIND_SESSION);
                Entry cached = sessions.get(trimmed);
                if (row == null || row.getRevokedAt() != null) {
                    if (cached != null) {
                        removeSessionEntry(trimmed, cached);
                    }
                    return Optional.empty();
                }
                Entry entry = cached != null && digest.equals(cached.tokenDigest())
                        ? new Entry(cached.owner(), cached.chat(), fromUtc(row.getExpiresAt()), digest)
                        : toEntry(row, digest);
                if (entry == null || entry.expired(now) || !active(entry.chat())) {
                    if (cached != null) {
                        removeSessionEntry(trimmed, cached);
                    }
                    mapper.revokeSession(digest, toUtc(now));
                    return Optional.empty();
                }
                if (shouldTouch(row.getLastAccessedAt(), now)) {
                    mapper.touchSession(digest, toUtc(now));
                }
                cacheLocalSession(trimmed, entry, now);
                return Optional.of(new Issued(trimmed, entry.expiresAt(), entry.owner(), entry.chat()));
            } catch (DataAccessException ex) {
                warnPersistenceFallbackOnce(ex);
            }
        }
        Entry entry = sessions.get(trimmed);
        if (entry == null) {
            return Optional.empty();
        }
        if (entry.expired(now) || !active(entry.chat())) {
            removeSessionEntry(trimmed, entry);
            return Optional.empty();
        }
        return Optional.of(new Issued(trimmed, entry.expiresAt(), entry.owner(), entry.chat()));
    }

    public void end(String token) {
        if (token != null && !token.isBlank()) {
            String trimmed = token.trim();
            var lock = sessionCommitGate.writeLock();
            lock.lock();
            try {
                Entry removed = sessions.remove(trimmed);
                String digest = removed != null && removed.tokenDigest() != null
                        ? removed.tokenDigest()
                        : AiToolConnectionService.sha256Hex(trimmed);
                sessionsByDigest.remove(digest, trimmed);
                EmployeePortalSessionMapper mapper = this.sessionMapper;
                if (mapper != null) {
                    try {
                        mapper.revokeSession(digest, toUtc(nowMicros()));
                    } catch (DataAccessException ex) {
                        warnPersistenceFallbackOnce(ex);
                    }
                }
            } finally {
                lock.unlock();
            }
        }
    }

    /** Recheck live sessions at commit; a completed local logout cannot race past that check. */
    public void verifyAtCommit(Runnable verify) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("session confirmation requires an active transaction");
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            private boolean locked;
            @Override public void beforeCommit(boolean readOnly) {
                sessionCommitGate.readLock().lock();
                locked = true;
                try { verify.run(); }
                catch (RuntimeException | Error failure) {
                    locked = false;
                    sessionCommitGate.readLock().unlock();
                    throw failure;
                }
            }
            @Override public void afterCompletion(int status) {
                if (locked) {
                    locked = false;
                    sessionCommitGate.readLock().unlock();
                }
            }
        });
    }

    int sessionDigestIndexSize() {
        return sessionsByDigest.size();
    }

    int sessionCount() {
        return sessions.size();
    }

    boolean isPersistenceFallbackWarned() {
        return persistenceFallbackWarned.get();
    }

    private Issued put(Map<String, Entry> store, EmployeeOwner owner, ChatGrant chat, Duration ttl) {
        Instant now = nowMicros();
        ensureLocalCapacity(store, now, sessionMapper == null);
        String value = randomToken();
        Instant expiresAt = now.plus(ttl).truncatedTo(ChronoUnit.MICROS);
        if (chat != null && chat.sourceExpiresAt() != null) {
            Instant sourceExpires = chat.sourceExpiresAt().truncatedTo(ChronoUnit.MICROS);
            if (sourceExpires.isBefore(expiresAt)) {
                expiresAt = sourceExpires;
            }
        }
        if (!now.isBefore(expiresAt)) {
            throw new PlatformEmbedTokenException("embed token is expired");
        }
        String digest = AiToolConnectionService.sha256Hex(value);
        persistEntryIfConfigured(digest, store == sessions ? KIND_SESSION : KIND_TICKET, owner, chat, now, expiresAt);
        if (store == sessions) {
            Entry entry = new Entry(owner, chat, expiresAt, digest);
            sessions.put(value, entry);
            sessionsByDigest.put(digest, value);
        } else {
            store.put(value, new Entry(owner, chat, expiresAt, null));
        }
        return new Issued(value, expiresAt, owner, chat);
    }

    private void cacheLocalSession(String token, Entry entry, Instant now) {
        if (sessions.containsKey(token)) {
            sessions.put(token, entry);
            sessionsByDigest.put(entry.tokenDigest(), token);
            return;
        }
        ensureLocalCapacity(sessions, now, false);
        sessions.put(token, entry);
        sessionsByDigest.put(entry.tokenDigest(), token);
    }

    private void ensureLocalCapacity(Map<String, Entry> store, Instant now, boolean strictCap) {
        if (store.size() < MAX_ENTRIES) {
            return;
        }
        if (store == sessions) {
            for (Map.Entry<String, Entry> item : sessions.entrySet()) {
                if (item.getValue().expired(now)) {
                    removeSessionEntry(item.getKey(), item.getValue());
                }
            }
        } else {
            store.values().removeIf(entry -> entry.expired(now));
        }
        if (store.size() >= MAX_ENTRIES) {
            if (strictCap) {
                throw new IllegalStateException("too many open employee portal sessions");
            }
            if (store == sessions) {
                var iterator = sessions.entrySet().iterator();
                if (iterator.hasNext()) {
                    var victim = iterator.next();
                    removeSessionEntry(victim.getKey(), victim.getValue());
                }
            } else {
                var iterator = store.keySet().iterator();
                if (iterator.hasNext()) {
                    store.remove(iterator.next());
                }
            }
        }
    }

    private void persistEntryIfConfigured(String digest,
                                          String entryKind,
                                          EmployeeOwner owner,
                                          ChatGrant chat,
                                          Instant now,
                                          Instant expiresAt) {
        EmployeePortalSessionMapper mapper = this.sessionMapper;
        if (mapper == null) {
            return;
        }
        EmployeePortalSessionEntity entity = new EmployeePortalSessionEntity();
        entity.setTokenDigest(digest);
        entity.setEntryKind(entryKind);
        if (owner != null) {
            entity.setTenantId(owner.tenantId());
            entity.setProjectCode(owner.projectCode());
            entity.setExternalUserId(owner.externalUserId());
            entity.setBusinessUserId(owner.businessUserId());
        }
        entity.setSessionJson(serializePayload(owner, chat));
        LocalDateTime nowUtc = toUtc(now);
        entity.setCreatedAt(nowUtc);
        entity.setLastAccessedAt(nowUtc);
        entity.setExpiresAt(toUtc(expiresAt));
        try {
            mapper.insert(entity);
            if ((persistenceWriteCounter.incrementAndGet() & (CLEANUP_EVERY_WRITES - 1)) == 0) {
                mapper.deleteExpiredOrOldRevoked(nowUtc, nowUtc.minusHours(1), CLEANUP_BATCH_LIMIT);
            }
        } catch (DataAccessException ex) {
            warnPersistenceFallbackOnce(ex);
        }
    }

    private void warnPersistenceFallbackOnce(DataAccessException ex) {
        if (persistenceFallbackWarned.compareAndSet(false, true)) {
            log.warn("control_employee_portal_session persistence unavailable; falling back to single-node memory ({})",
                    ex.getClass().getSimpleName());
        }
    }

    private static String serializePayload(EmployeeOwner owner, ChatGrant chat) {
        try {
            return JSON.writeValueAsString(new PersistedSessionPayload(owner, PersistedChatGrant.from(chat)));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize employee portal session payload", ex);
        }
    }

    private static Entry toEntry(EmployeePortalSessionEntity row, String digest) {
        if (row == null || row.getSessionJson() == null || row.getExpiresAt() == null) {
            return null;
        }
        try {
            PersistedSessionPayload payload = JSON.readValue(row.getSessionJson(), PersistedSessionPayload.class);
            ChatGrant chat = payload.chat() == null ? null : payload.chat().toChatGrant();
            return new Entry(payload.owner(), chat, fromUtc(row.getExpiresAt()), digest);
        } catch (JsonProcessingException ex) {
            log.warn("Invalid control_employee_portal_session JSON for digest prefix {}",
                    digest != null && digest.length() >= 8 ? digest.substring(0, 8) : "unknown");
            return null;
        }
    }

    private static boolean shouldTouch(LocalDateTime lastAccessedAt, Instant now) {
        if (lastAccessedAt == null) {
            return true;
        }
        Instant last = fromUtc(lastAccessedAt);
        return !now.isBefore(last.plusSeconds(TOUCH_MIN_INTERVAL_SECONDS));
    }

    private Instant nowMicros() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static LocalDateTime toUtc(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    private static Instant fromUtc(LocalDateTime dateTime) {
        return dateTime.toInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }

    private void removeSessionEntry(String token, Entry entry) {
        if (sessions.remove(token, entry) && entry.tokenDigest() != null) {
            sessionsByDigest.remove(entry.tokenDigest(), token);
        }
    }

    private boolean active(ChatGrant chat) {
        if (chat == null || chat.businessSessionId() == null) return true;
        if (businessSessions == null) return false;
        try {
            businessSessions.requireActive(chat.projectCode(), chat.businessSessionId());
            return true;
        } catch (PlatformEmbedTokenException revoked) {
            return false;
        }
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private record Entry(EmployeeOwner owner, ChatGrant chat, Instant expiresAt, String tokenDigest) {
        boolean expired(Instant now) {
            return !now.isBefore(expiresAt);
        }
    }

    private record PersistedSessionPayload(EmployeeOwner owner, PersistedChatGrant chat) {
    }

    private record PersistedChatGrant(String tenantId,
                                      String appId,
                                      String projectCode,
                                      String agentId,
                                      String externalUserId,
                                      String globalUserId,
                                      String userName,
                                      List<String> roles,
                                      Map<String, Object> attributes,
                                      String businessSessionId,
                                      String sourceExpiresAtIso) {
        static PersistedChatGrant from(ChatGrant chat) {
            if (chat == null) {
                return null;
            }
            return new PersistedChatGrant(
                    chat.tenantId(),
                    chat.appId(),
                    chat.projectCode(),
                    chat.agentId(),
                    chat.externalUserId(),
                    chat.globalUserId(),
                    chat.userName(),
                    chat.roles(),
                    chat.attributes(),
                    chat.businessSessionId(),
                    chat.sourceExpiresAt() == null ? null : chat.sourceExpiresAt().toString());
        }

        ChatGrant toChatGrant() {
            return new ChatGrant(
                    tenantId,
                    appId,
                    projectCode,
                    agentId,
                    externalUserId,
                    globalUserId,
                    userName,
                    roles,
                    attributes,
                    businessSessionId,
                    sourceExpiresAtIso == null ? null : Instant.parse(sourceExpiresAtIso));
        }
    }

    public record Issued(String value, Instant expiresAt, EmployeeOwner owner, ChatGrant chat) {
    }

    /**
     * What the chat panel's verified Embed Token said: the Agent and the business user
     * exactly as the business system attested them. Null when the ticket did not come
     * from a chat panel.
     */
    public record ChatGrant(String tenantId,
                            String appId,
                            String projectCode,
                            String agentId,
                            String externalUserId,
                            String globalUserId,
                            String userName,
                            List<String> roles,
                            Map<String, Object> attributes,
                            String businessSessionId,
                            Instant sourceExpiresAt) {

        public ChatGrant(String tenantId, String appId, String projectCode, String agentId,
                         String externalUserId, String globalUserId, String userName,
                         List<String> roles, Map<String, Object> attributes) {
            this(tenantId, appId, projectCode, agentId, externalUserId, globalUserId, userName,
                    roles, attributes, null, null);
        }

        public ChatGrant {
            // Attested values may hold nulls, which List.copyOf / Map.copyOf reject.
            roles = roles == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(roles));
            attributes = attributes == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
        }

        static ChatGrant of(PlatformEmbedTokenClaims claims) {
            return new ChatGrant(claims.getTenantId(), claims.getAppId(), claims.getProjectCode(),
                    claims.getAgentId(), claims.getExternalUserId(), claims.getGlobalUserId(),
                    claims.getUserName(), claims.getRoles(), claims.getAttributes(), claims.getBusinessSessionId(),
                    Instant.ofEpochSecond(claims.getExpiresAt()));
        }
    }
}
