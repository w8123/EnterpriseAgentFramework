package com.enterprise.ai.control.identity.sso;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Short-lived, single-use HttpOnly cookie ticket issued when a user opens ReachAI inside WeCom or Feishu
 * and passes OAuth verification, but their WeCom / Feishu ID has not yet been bound to any ReachAI account.
 *
 * <p>When the user subsequently completes password login or business-system SSO login in the same browser,
 * the verified IM identity is consumed from this server store (never from browser-supplied form fields) and
 * safely bound if both sides are still unoccupied.</p>
 */
@Component
public class PendingImBindTicketStore {

    public static final String COOKIE_NAME = "reachai_im_bind";
    static final Duration TTL = Duration.ofMinutes(10);
    private static final int MAX_TICKETS = 10_000;

    private final Map<String, PendingBind> tickets = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;

    public PendingImBindTicketStore() {
        this(Clock.systemUTC());
    }

    public PendingImBindTicketStore(Clock clock) {
        this.clock = clock;
    }

    public record PendingBind(String provider, String imUserId, String displayName, Instant expiresAt) {
        boolean expired(Instant now) {
            return !expiresAt.isAfter(now);
        }
    }

    public record IssuedCookie(String token, String setCookieHeader) {
    }

    public IssuedCookie issue(String provider, String imUserId, String displayName, boolean secureRequest) {
        String normalizedProvider = ImSsoProvider.normalizeCode(provider);
        if (!StringUtils.hasText(imUserId)) {
            throw new IllegalArgumentException("imUserId is required");
        }
        Instant now = clock.instant();
        if (tickets.size() >= MAX_TICKETS) {
            tickets.values().removeIf(item -> item.expired(now));
            if (tickets.size() >= MAX_TICKETS) {
                throw new IllegalStateException("待绑定会话过多，请稍后再试");
            }
        }
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        tickets.put(token, new PendingBind(
                normalizedProvider,
                imUserId.trim(),
                StringUtils.hasText(displayName) ? displayName.trim() : null,
                now.plus(TTL)));
        return new IssuedCookie(token, buildCookie(token, secureRequest, TTL.toSeconds()));
    }

    /** Non-destructive peek so the login page can show which IM client is pending auto-bind without exposing the ID. */
    public Optional<String> peekProvider(HttpServletRequest request) {
        String token = readCookie(request);
        if (!StringUtils.hasText(token)) return Optional.empty();
        PendingBind pending = tickets.get(token);
        if (pending == null) return Optional.empty();
        if (pending.expired(clock.instant())) {
            tickets.remove(token, pending);
            return Optional.empty();
        }
        return Optional.of(pending.provider());
    }

    /** Single-use consumption upon successful authentication. */
    public Optional<PendingBind> consume(HttpServletRequest request) {
        String token = readCookie(request);
        if (!StringUtils.hasText(token)) return Optional.empty();
        PendingBind pending = tickets.remove(token);
        if (pending == null || pending.expired(clock.instant())) {
            return Optional.empty();
        }
        return Optional.of(pending);
    }

    public boolean hasCookie(HttpServletRequest request) {
        return StringUtils.hasText(readCookie(request));
    }

    public String clearCookie(HttpServletRequest request) {
        boolean secure = request != null && (request.isSecure()
                || "https".equalsIgnoreCase(request.getHeader("X-Forwarded-Proto")));
        return buildCookie("", secure, 0);
    }

    private static String readCookie(HttpServletRequest request) {
        if (request == null || request.getCookies() == null) return null;
        for (Cookie cookie : request.getCookies()) {
            if (COOKIE_NAME.equals(cookie.getName()) && StringUtils.hasText(cookie.getValue())) {
                return cookie.getValue().trim();
            }
        }
        return null;
    }

    private static String buildCookie(String value, boolean secure, long maxAgeSeconds) {
        StringBuilder header = new StringBuilder();
        header.append(COOKIE_NAME).append('=').append(value == null ? "" : value)
                .append("; Path=/; Max-Age=").append(maxAgeSeconds)
                .append("; HttpOnly; SameSite=Lax");
        if (secure) {
            header.append("; Secure");
        }
        return header.toString();
    }
}
