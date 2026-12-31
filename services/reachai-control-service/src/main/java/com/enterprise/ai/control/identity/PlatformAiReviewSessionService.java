package com.enterprise.ai.control.identity;

import com.enterprise.ai.common.agent.HumanInteractionDefaults;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** One interactive login pairs a single review UI with one owned connection. No platform or MCP grants. */
@Service
@RequiredArgsConstructor
public class PlatformAiReviewSessionService {
    private static final Duration PAIRING_TTL = HumanInteractionDefaults.RESPONSE_WINDOW;
    private static final Duration ACCESS_TTL = Duration.ofMinutes(30);

    @FunctionalInterface
    public interface Availability {
        boolean enabled();
        default boolean allowsOrigin(String candidate) { return false; }
    }

    public record Pairing(String code, LocalDateTime expiresAt) {
        @JsonProperty public long ttlSeconds() { return secondsLeft(expiresAt, PAIRING_TTL); }
        @Override public String toString() { return "Pairing[expiresAt=" + expiresAt + "]"; }
    }

    public record Access(String token, long connectionId, LocalDateTime expiresAt) {
        @JsonProperty public long ttlSeconds() { return secondsLeft(expiresAt, ACCESS_TTL); }
        @Override public String toString() { return "Access[connectionId=" + connectionId + ", expiresAt=" + expiresAt + "]"; }
    }

    static final String SESSION_PREFIX = "review_";
    private static final Pattern PAIRING = Pattern.compile("rpc_[a-zA-Z0-9_-]{32}");
    private static final Pattern ACCESS = Pattern.compile("rpr_[a-zA-Z0-9_-]{43}");
    private final SecureRandom random = new SecureRandom();
    private final JdbcTemplate db;
    private final PlatformSessionTokenCodec codec;
    private final PlatformAuthAuditService audit;
    private final Availability availability;

    @Transactional
    public Pairing issue(PlatformAuthenticatedSession actor, long connectionId) {
        long owner = interactiveOwner(actor);
        if (!availability.enabled()) throw new ResponseStatusException(HttpStatus.CONFLICT, "对话审批尚未启用");
        var connection = lockConnection(connectionId, owner);
        var login = db.query("""
                SELECT s.id, s.session_id, s.expires_at
                FROM control_platform_login_session s JOIN control_platform_user u ON u.id = s.user_id
                WHERE s.session_id = ? AND s.user_id = ? AND s.revoked_at IS NULL AND u.status = 'ACTIVE'
                FOR UPDATE
                """, (rs, n) -> new Login(rs.getLong(1), rs.getString(2), rs.getTimestamp(3).toLocalDateTime()),
                actor.sessionId(), owner);
        if (login.size() != 1 || !actor.sessionId().equals(login.get(0).sessionId())) throw unauthorized();
        var now = LocalDateTime.now();
        var expires = earliest(now.plus(PAIRING_TTL), connection.expiresAt(), login.get(0).expiresAt());
        if (!connection.active() || !expires.isAfter(now)) throw unauthorized();
        String code = secret("rpc_", 24);
        remove(owner, connectionId);
        db.update("""
                INSERT INTO control_platform_ai_review_session
                  (connection_id, owner_user_id, login_session_id, credential_hash, expires_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, connectionId, owner, login.get(0).id(), codec.digest(code), expires, now);
        audit.record(actor, "PLATFORM_AI_REVIEW_PAIRING_ISSUED", "PLATFORM_AI_CONNECTION",
                String.valueOf(connectionId), Map.of("expiresAt", expires.toString()));
        return new Pairing(code, expires);
    }

    @Transactional
    public Access exchange(String code, long connectionId) {
        if (!availability.enabled() || code == null || !PAIRING.matcher(code).matches()) throw unauthorized();
        String digest = codec.digest(code);
        var binding = binding(connectionId, digest, true);
        var now = LocalDateTime.now();
        var expires = earliest(now.plus(ACCESS_TTL), binding.loginExpiry(), binding.connectionExpiry());
        if (!expires.isAfter(now)) throw unauthorized();
        String token = secret("rpr_", 32);
        // Even concurrent exchanges on different Control instances have exactly one winner.
        int changed = db.update("""
                UPDATE control_platform_ai_review_session SET credential_hash = ?, exchanged_at = ?, expires_at = ?
                WHERE connection_id = ? AND owner_user_id = ? AND credential_hash = ?
                  AND exchanged_at IS NULL AND expires_at > ?
                """, codec.digest(token), now, expires, connectionId, binding.user().getId(), digest, now);
        if (changed != 1) throw unauthorized();
        audit.record(reviewer(binding.user(), connectionId, expires), "PLATFORM_AI_REVIEW_PAIRED",
                "PLATFORM_AI_CONNECTION", String.valueOf(connectionId), Map.of("expiresAt", expires.toString()));
        return new Access(token, connectionId, expires);
    }

    /** Called inside the same transaction as the approval decision so revocation serializes with it. */
    @Transactional
    public PlatformAuthenticatedSession authenticate(String token, long connectionId) {
        if (!availability.enabled() || token == null || !ACCESS.matcher(token).matches()) throw unauthorized();
        var binding = binding(connectionId, codec.digest(token), false);
        return reviewer(binding.user(), connectionId,
                earliest(binding.credentialExpiry(), binding.loginExpiry(), binding.connectionExpiry()));
    }

    @Transactional
    public void revoke(PlatformAuthenticatedSession actor, long connectionId) {
        long owner = interactiveOwner(actor);
        lockConnection(connectionId, owner);
        if (remove(owner, connectionId) > 0) {
            audit.record(actor, "PLATFORM_AI_REVIEW_REVOKED", "PLATFORM_AI_CONNECTION",
                    String.valueOf(connectionId), Map.of());
        }
    }

    private int remove(long owner, long connectionId) {
        return db.update("DELETE FROM control_platform_ai_review_session WHERE connection_id = ? AND owner_user_id = ?",
                connectionId, owner);
    }

    private record Login(long id, String sessionId, LocalDateTime expiresAt) {}
    private record Connection(long owner, boolean active, LocalDateTime expiresAt) {}
    private record Binding(PlatformPrincipal user, LocalDateTime loginExpiry, LocalDateTime connectionExpiry,
                           LocalDateTime credentialExpiry, boolean paired) {}

    // Always lock the connection first, including during the very first pairing when there is no review row.
    private Connection lockConnection(long id, Long owner) {
        var records = db.query("""
                SELECT user_id, status, revoked_at, expires_at FROM control_platform_ai_connection
                WHERE id = ? FOR UPDATE
                """, (rs, n) -> new Connection(rs.getLong(1), "ACTIVE".equals(rs.getString(2)) && rs.getTimestamp(3) == null,
                rs.getTimestamp(4).toLocalDateTime()), id);
        if (records.isEmpty() || owner != null && records.get(0).owner() != owner) {
            if (owner == null) throw unauthorized();
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "AI connection not found");
        }
        return records.get(0);
    }

    private Binding binding(long id, String digest, boolean pairing) {
        var connection = lockConnection(id, null);
        if (!connection.active()) throw unauthorized();
        var records = db.query("""
                SELECT u.id, u.username, u.display_name, s.expires_at, r.expires_at, r.exchanged_at
                FROM control_platform_ai_review_session r
                  JOIN control_platform_login_session s ON s.id = r.login_session_id AND s.user_id = r.owner_user_id
                  JOIN control_platform_user u ON u.id = r.owner_user_id
                WHERE r.connection_id = ? AND r.owner_user_id = ? AND r.credential_hash = ?
                  AND s.revoked_at IS NULL AND u.status = 'ACTIVE'
                FOR UPDATE
                """, (rs, n) -> new Binding(new PlatformPrincipal(rs.getLong(1), rs.getString(2), rs.getString(3)),
                rs.getTimestamp(4).toLocalDateTime(), connection.expiresAt(),
                rs.getTimestamp(5).toLocalDateTime(), rs.getTimestamp(6) != null), id, connection.owner(), digest);
        if (records.size() != 1) throw unauthorized();
        var row = records.get(0);
        if (row.paired() == pairing || !earliest(row.loginExpiry(), row.connectionExpiry(), row.credentialExpiry())
                .isAfter(LocalDateTime.now())) throw unauthorized();
        return row;
    }

    private static PlatformAuthenticatedSession reviewer(PlatformPrincipal user, long id, LocalDateTime expires) {
        return new PlatformAuthenticatedSession(user, SESSION_PREFIX + id, expires, List.of(), List.of(), List.of());
    }

    private static long interactiveOwner(PlatformAuthenticatedSession actor) {
        if (!ResourceAccessPolicy.interactive(actor)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return actor.user().getId();
    }

    private String secret(String prefix, int size) {
        byte[] bytes = new byte[size];
        random.nextBytes(bytes);
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static LocalDateTime earliest(LocalDateTime limit, LocalDateTime login, LocalDateTime connection) {
        var end = login.isBefore(connection) ? login : connection;
        return (limit.isBefore(end) ? limit : end).withNano(0);
    }

    private static long secondsLeft(LocalDateTime end, Duration maximum) {
        return Math.max(0, Math.min(maximum.toSeconds(), Duration.between(LocalDateTime.now(), end).toSeconds()));
    }

    private static ResponseStatusException unauthorized() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "对话审批凭据无效或已过期");
    }
}
