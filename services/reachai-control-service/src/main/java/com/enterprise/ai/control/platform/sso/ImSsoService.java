package com.enterprise.ai.control.platform.sso;

import com.enterprise.ai.control.identity.ImIdentityBindingService;
import com.enterprise.ai.control.identity.ImIdentityBindingService.ImLoginResolution;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.sso.BusinessSsoSecretCipher;
import com.enterprise.ai.control.identity.sso.ImSsoProvider;
import com.enterprise.ai.control.identity.sso.ImSsoProviderStore;
import com.enterprise.ai.control.identity.sso.PendingImBindTicketStore;
import com.enterprise.ai.control.mcp.application.employee.AiToolConnectionService.EmployeeOwner;
import com.enterprise.ai.control.platform.EmployeePortalSessionService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Mobile / IM web-app silent OAuth2 sign-in for WeCom (企业微信) and Feishu (飞书).
 *
 * <ul>
 *   <li>Matched platform account -> signs in with console session and redirects to requested mobile route.</li>
 *   <li>Matched business employee -> issues one-time Employee Portal ticket and redirects to {@code /my/ai-tools}.</li>
 *   <li>Unbound IM user -> issues short-lived single-use HttpOnly {@code reachai_im_bind} cookie and falls back
 *       to {@code /login?im_bind=...&im_skip=1}, so first password or business-SSO login auto-binds safely.</li>
 *   <li>OAuth failure -> redirects to {@code /login?sso_error=...&im_skip=1} without redirect loops.</li>
 * </ul>
 */
@Slf4j
@Service
public class ImSsoService {

    public static final String CALLBACK_PATH = "/api/platform/auth/im-sso/callback";
    public static final String SECRET_AAD_PREFIX = "reachai-im-sso-secret:";
    static final String STATE_COOKIE_NAME = "reachai_im_sso_state";
    static final Duration STATE_TTL = Duration.ofMinutes(5);
    private static final int MAX_STATES = 10_000;
    private static final Duration TOKEN_SAFETY_MARGIN = Duration.ofSeconds(120);

    private final ImSsoProviderStore store;
    private final BusinessSsoSecretCipher cipher;
    private final BusinessSsoHttp http;
    private final ImIdentityBindingService bindings;
    private final PendingImBindTicketStore pendingBindTickets;
    private final EmployeePortalSessionService portalSessions;
    private final PlatformAuthAuditService audit;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    private final Map<String, PendingState> states = new ConcurrentHashMap<>();
    private final Map<String, CachedAppToken> appTokens = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public ImSsoService(
            ImSsoProviderStore store,
            BusinessSsoSecretCipher cipher,
            BusinessSsoHttp http,
            ImIdentityBindingService bindings,
            PendingImBindTicketStore pendingBindTickets,
            EmployeePortalSessionService portalSessions,
            PlatformAuthAuditService audit,
            ObjectMapper objectMapper) {
        this(store, cipher, http, bindings, pendingBindTickets, portalSessions, audit, objectMapper, Clock.systemUTC());
    }

    ImSsoService(
            ImSsoProviderStore store,
            BusinessSsoSecretCipher cipher,
            BusinessSsoHttp http,
            ImIdentityBindingService bindings,
            PendingImBindTicketStore pendingBindTickets,
            EmployeePortalSessionService portalSessions,
            PlatformAuthAuditService audit,
            ObjectMapper objectMapper,
            Clock clock) {
        this.store = store;
        this.cipher = cipher;
        this.http = http;
        this.bindings = bindings;
        this.pendingBindTickets = pendingBindTickets;
        this.portalSessions = portalSessions;
        this.audit = audit;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public record ImLoginButton(String code, String label) {
    }

    public record PublicImLoginStatus(List<ImLoginButton> providers, String pendingBindProvider) {
    }

    public record RedirectOutcome(String location, List<String> cookies) {
    }

    private record PendingState(String providerCode, String redirectUri, String targetPath,
                                String stateCookieHash, Instant expiresAt) {
        boolean expired(Instant now) {
            return !expiresAt.isAfter(now);
        }
    }

    private record CachedAppToken(String token, String fingerprint, Instant expiresAt) {
        boolean valid(String expectedFingerprint, Instant now) {
            return expectedFingerprint.equals(fingerprint) && expiresAt.isAfter(now);
        }
    }

    private record VerifiedImMember(List<String> candidateIds, String primaryId, String displayName) {
    }

    public PublicImLoginStatus publicStatus(HttpServletRequest request) {
        boolean cipherOk = cipher.available();
        List<ImLoginButton> usable = store.listAll().stream()
                .filter(provider -> provider.usable(cipherOk))
                .map(provider -> new ImLoginButton(provider.code(), provider.label()))
                .toList();
        String pendingProvider = pendingBindTickets.peekProvider(request).orElse(null);
        return new PublicImLoginStatus(usable, pendingProvider);
    }

    public RedirectOutcome startFlow(String rawCode, String origin, String rawRedirect) {
        String code;
        try {
            code = ImSsoProvider.normalizeCode(rawCode);
        } catch (IllegalArgumentException invalid) {
            throw new BusinessSsoException(invalid.getMessage());
        }
        ImSsoProvider provider = store.find(code)
                .filter(p -> p.usable(cipher.available()))
                .orElseThrow(() -> new BusinessSsoException("当前未启用" + ImSsoProvider.defaultLabel(code) + "免登"));

        Instant now = clock.instant();
        if (states.size() >= MAX_STATES) {
            states.values().removeIf(item -> item.expired(now));
            if (states.size() >= MAX_STATES) {
                throw new BusinessSsoException("同时发起登录的人数过多，请稍后重试");
            }
        }
        String targetPath = sanitizeLocalRedirect(rawRedirect);
        String state = randomHex();
        String cookieToken = randomHex();
        String cookieHash = sha256Hex(cookieToken);
        String redirectUri = origin + CALLBACK_PATH;
        states.put(state, new PendingState(provider.code(), redirectUri, targetPath, cookieHash, now.plus(STATE_TTL)));

        String location = buildAuthorizeLocation(provider, redirectUri, state);
        boolean secure = origin != null && origin.toLowerCase(java.util.Locale.ROOT).startsWith("https://");
        return new RedirectOutcome(location, List.of(buildStateCookie(cookieToken, secure, STATE_TTL.toSeconds())));
    }

    public RedirectOutcome callback(String code, String state, String error, HttpServletRequest request) {
        PendingState pending = state == null ? null : states.remove(state.trim());
        boolean secure = isSecureRequest(request);
        List<String> clearState = List.of(buildStateCookie("", secure, 0));
        String ip = clientIp(request);

        if (pending == null || pending.expired(clock.instant())) {
            return fallbackToLogin(null, null, null, "/", ip, "免登会话已过期，请使用账号密码登录", clearState);
        }
        String browserState = readCookie(request, STATE_COOKIE_NAME);
        if (!StringUtils.hasText(browserState)
                || !constantTimeEquals(pending.stateCookieHash(), sha256Hex(browserState))) {
            return fallbackToLogin(pending.providerCode(), null, null, pending.targetPath(), ip,
                    "免登状态校验未通过，请使用账号密码登录", clearState);
        }

        ImSsoProvider provider = store.find(pending.providerCode())
                .filter(p -> p.usable(cipher.available()))
                .orElse(null);
        if (provider == null) {
            return fallbackToLogin(pending.providerCode(), null, null, pending.targetPath(), ip,
                    "该移动端免登方式已停用，请使用账号密码登录", clearState);
        }
        if (StringUtils.hasText(error)) {
            return fallbackToLogin(provider.code(), null, null, pending.targetPath(), ip,
                    provider.label() + "未完成授权，请使用账号密码登录", clearState);
        }
        if (!StringUtils.hasText(code)) {
            return fallbackToLogin(provider.code(), null, null, pending.targetPath(), ip,
                    provider.label() + "未返回授权码，请使用账号密码登录", clearState);
        }

        VerifiedImMember verified;
        try {
            verified = provider.isWecom() ? exchangeWecomMember(provider, code.trim())
                    : exchangeFeishuMember(provider, code.trim());
        } catch (BusinessSsoException failure) {
            return fallbackToLogin(provider.code(), null, null, pending.targetPath(), ip,
                    failure.getMessage(), clearState);
        } catch (RuntimeException unexpected) {
            log.warn("[ImSso] {} callback failed: {}", provider.code(), unexpected.getClass().getSimpleName());
            return fallbackToLogin(provider.code(), null, null, pending.targetPath(), ip,
                    provider.label() + "免登暂不可用，请使用账号密码登录", clearState);
        }

        Map<String, Object> auditDetails = new LinkedHashMap<>();
        auditDetails.put("provider", provider.code());
        auditDetails.put("imUserId", verified.primaryId());
        if (StringUtils.hasText(verified.displayName())) auditDetails.put("userName", verified.displayName());
        if (StringUtils.hasText(ip)) auditDetails.put("ip", ip);

        ImLoginResolution resolution = bindings.resolveImLogin(
                provider.code(), verified.candidateIds(), request, auditDetails);
        if (resolution instanceof ImLoginResolution.PlatformSession session) {
            List<String> cookies = new ArrayList<>(clearState);
            cookies.addAll(session.cookies());
            return new RedirectOutcome(pending.targetPath(), List.copyOf(cookies));
        }
        if (resolution instanceof ImLoginResolution.BusinessEmployee employee) {
            EmployeeOwner owner = new EmployeeOwner(
                    employee.tenantId(),
                    employee.businessUserId(),
                    employee.appId(),
                    employee.appId(),
                    employee.externalUserId(),
                    employee.externalUserName(),
                    employee.roles());
            EmployeePortalSessionService.Issued ticket = portalSessions.issueTicket(owner);
            return new RedirectOutcome("/my/ai-tools#ticket=" + ticket.value(), clearState);
        }
        if (resolution instanceof ImLoginResolution.Disabled disabled) {
            return fallbackToLogin(provider.code(), verified.primaryId(), verified.displayName(),
                    pending.targetPath(), ip, disabled.reason(), clearState);
        }

        String unboundReason = resolution instanceof ImLoginResolution.Unbound u ? u.reason() : null;
        List<String> cookies = new ArrayList<>(clearState);
        PendingImBindTicketStore.IssuedCookie bindCookie = pendingBindTickets.issue(
                provider.code(), verified.primaryId(), verified.displayName(), secure);
        cookies.add(bindCookie.setCookieHeader());

        StringBuilder location = new StringBuilder("/login?im_bind=")
                .append(encode(provider.code()))
                .append("&im_skip=1");
        if (!"/".equals(pending.targetPath())) {
            location.append("&redirect=").append(encode(pending.targetPath()));
        }
        if (StringUtils.hasText(unboundReason)) {
            location.append("&sso_error=").append(encode(unboundReason));
        }
        return new RedirectOutcome(location.toString(), List.copyOf(cookies));
    }

    public static String aadFor(String providerCode) {
        return SECRET_AAD_PREFIX + ImSsoProvider.normalizeCode(providerCode);
    }

    public void invalidateCachedToken(String providerCode) {
        if (StringUtils.hasText(providerCode)) {
            appTokens.remove(providerCode.trim().toLowerCase(java.util.Locale.ROOT));
        }
    }

    private VerifiedImMember exchangeWecomMember(ImSsoProvider provider, String code) {
        String accessToken = wecomAccessToken(provider, false);
        Map<String, Object> info = wecomGetUserInfo(provider, accessToken, code);
        long errcode = numericCode(info.get("errcode"));
        if (errcode == 40014L || errcode == 42001L || errcode == 40001L) {
            accessToken = wecomAccessToken(provider, true);
            info = wecomGetUserInfo(provider, accessToken, code);
            errcode = numericCode(info.get("errcode"));
        }
        if (errcode != 0L) {
            throw new BusinessSsoException("企业微信身份核验未通过，请使用账号密码登录");
        }
        String userId = firstText(info.get("userid"), info.get("UserId"));
        if (!StringUtils.hasText(userId)) {
            throw new BusinessSsoException("当前微信身份不是企业成员，请使用账号密码登录");
        }
        return new VerifiedImMember(List.of(userId), userId, null);
    }

    private Map<String, Object> wecomGetUserInfo(ImSsoProvider provider, String accessToken, String code) {
        String url = provider.apiBaseUrl() + "/cgi-bin/auth/getuserinfo?access_token="
                + encode(accessToken) + "&code=" + encode(code);
        return http.getJson(url, Map.of());
    }

    private String wecomAccessToken(ImSsoProvider provider, boolean forceRefresh) {
        String fingerprint = sha256Hex(provider.corpId() + "|" + provider.agentId()
                + "|" + provider.apiBaseUrl() + "|" + provider.secretCipher());
        Instant now = clock.instant();
        if (!forceRefresh) {
            CachedAppToken cached = appTokens.get(ImSsoProvider.WECOM);
            if (cached != null && cached.valid(fingerprint, now)) {
                return cached.token();
            }
        }
        String secret = cipher.decryptWithAad(provider.secretCipher(), aadFor(ImSsoProvider.WECOM));
        String url = provider.apiBaseUrl() + "/cgi-bin/gettoken?corpid="
                + encode(provider.corpId()) + "&corpsecret=" + encode(secret);
        Map<String, Object> resp = http.getJson(url, Map.of());
        if (numericCode(resp.get("errcode")) != 0L) {
            throw new BusinessSsoException("企业微信应用令牌获取失败，请检查认证源配置");
        }
        String token = firstText(resp.get("access_token"));
        if (!StringUtils.hasText(token)) {
            throw new BusinessSsoException("企业微信未返回有效应用令牌");
        }
        long expiresIn = Math.max(300L, positiveLong(resp.get("expires_in"), 7200L));
        appTokens.put(ImSsoProvider.WECOM, new CachedAppToken(
                token, fingerprint, now.plusSeconds(expiresIn).minus(TOKEN_SAFETY_MARGIN)));
        return token;
    }

    @SuppressWarnings("unchecked")
    private VerifiedImMember exchangeFeishuMember(ImSsoProvider provider, String code) {
        String appToken = feishuAppAccessToken(provider, false);
        Map<String, Object> tokenResp = feishuExchangeUserCode(provider, appToken, code);
        long status = numericCode(tokenResp.get("code"));
        if (status == 99991663L || status == 99991664L) {
            appToken = feishuAppAccessToken(provider, true);
            tokenResp = feishuExchangeUserCode(provider, appToken, code);
            status = numericCode(tokenResp.get("code"));
        }
        if (status != 0L) {
            throw new BusinessSsoException("飞书授权码核验未通过，请使用账号密码登录");
        }
        Map<String, Object> tokenData = tokenResp.get("data") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : tokenResp;
        String userAccessToken = firstText(tokenData.get("access_token"));
        String userId = firstText(tokenData.get("user_id"));
        String openId = firstText(tokenData.get("open_id"));
        String name = firstText(tokenData.get("name"));

        if (StringUtils.hasText(userAccessToken) && (!StringUtils.hasText(userId) || !StringUtils.hasText(openId))) {
            Map<String, Object> userResp = http.getJson(
                    provider.apiBaseUrl() + "/open-apis/authen/v1/user_info",
                    Map.of("Authorization", "Bearer " + userAccessToken));
            if (numericCode(userResp.get("code")) == 0L) {
                Map<String, Object> userData = userResp.get("data") instanceof Map<?, ?> m
                        ? (Map<String, Object>) m : userResp;
                if (!StringUtils.hasText(userId)) userId = firstText(userData.get("user_id"));
                if (!StringUtils.hasText(openId)) openId = firstText(userData.get("open_id"));
                if (!StringUtils.hasText(name)) name = firstText(userData.get("name"));
            }
        }

        List<String> candidates = new ArrayList<>();
        if (StringUtils.hasText(userId)) candidates.add(userId);
        if (StringUtils.hasText(openId) && !candidates.contains(openId)) candidates.add(openId);
        if (candidates.isEmpty()) {
            throw new BusinessSsoException("飞书未返回有效的用户身份，请检查应用权限配置");
        }
        return new VerifiedImMember(List.copyOf(candidates), candidates.get(0), name);
    }

    private Map<String, Object> feishuExchangeUserCode(ImSsoProvider provider, String appToken, String code) {
        String body = toJson(Map.of("grant_type", "authorization_code", "code", code));
        return http.postBody(
                provider.apiBaseUrl() + "/open-apis/authen/v1/oidc/access_token",
                "application/json",
                body,
                Map.of("Authorization", "Bearer " + appToken));
    }

    private String feishuAppAccessToken(ImSsoProvider provider, boolean forceRefresh) {
        String fingerprint = sha256Hex(provider.appId() + "|" + provider.apiBaseUrl() + "|" + provider.secretCipher());
        Instant now = clock.instant();
        if (!forceRefresh) {
            CachedAppToken cached = appTokens.get(ImSsoProvider.FEISHU);
            if (cached != null && cached.valid(fingerprint, now)) {
                return cached.token();
            }
        }
        String secret = cipher.decryptWithAad(provider.secretCipher(), aadFor(ImSsoProvider.FEISHU));
        String body = toJson(Map.of("app_id", provider.appId(), "app_secret", secret));
        Map<String, Object> resp = http.postBody(
                provider.apiBaseUrl() + "/open-apis/auth/v3/app_access_token/internal",
                "application/json",
                body,
                Map.of());
        if (numericCode(resp.get("code")) != 0L) {
            throw new BusinessSsoException("飞书应用令牌获取失败，请检查 App ID 与 App Secret");
        }
        String token = firstText(resp.get("app_access_token"));
        if (!StringUtils.hasText(token)) {
            throw new BusinessSsoException("飞书未返回有效应用令牌");
        }
        long expire = Math.max(300L, positiveLong(resp.get("expire"), 7200L));
        appTokens.put(ImSsoProvider.FEISHU, new CachedAppToken(
                token, fingerprint, now.plusSeconds(expire).minus(TOKEN_SAFETY_MARGIN)));
        return token;
    }

    private static String buildAuthorizeLocation(ImSsoProvider provider, String redirectUri, String state) {
        String sep = provider.authorizeUrl().contains("?") ? "&" : "?";
        if (provider.isWecom()) {
            return provider.authorizeUrl() + sep
                    + "appid=" + encode(provider.corpId())
                    + "&redirect_uri=" + encode(redirectUri)
                    + "&response_type=code"
                    + "&scope=snsapi_base"
                    + "&agentid=" + encode(provider.agentId())
                    + "&state=" + encode(state)
                    + "#wechat_redirect";
        }
        return provider.authorizeUrl() + sep
                + "app_id=" + encode(provider.appId())
                + "&redirect_uri=" + encode(redirectUri)
                + "&response_type=code"
                + "&state=" + encode(state);
    }

    private RedirectOutcome fallbackToLogin(
            String providerCode,
            String imUserId,
            String userName,
            String targetPath,
            String ip,
            String reason,
            List<String> cookies) {
        try {
            Map<String, Object> details = new LinkedHashMap<>();
            if (providerCode != null) details.put("provider", providerCode);
            if (imUserId != null) details.put("imUserId", imUserId);
            if (userName != null) details.put("userName", userName);
            if (ip != null) details.put("ip", ip);
            if (reason != null) details.put("reason", reason);
            audit.record(null, "IM_SSO_LOGIN_FAILED", "AUTH_PROVIDER", providerCode, details);
        } catch (RuntimeException auditFailure) {
            log.warn("[ImSso] failed to audit IM sign-in fallback: {}", auditFailure.getClass().getSimpleName());
        }
        StringBuilder location = new StringBuilder("/login?sso_error=")
                .append(encode(reason))
                .append("&im_skip=1");
        if (StringUtils.hasText(targetPath) && !"/".equals(targetPath)) {
            location.append("&redirect=").append(encode(targetPath));
        }
        return new RedirectOutcome(location.toString(), cookies);
    }

    static String sanitizeLocalRedirect(String raw) {
        if (!StringUtils.hasText(raw)) return "/";
        String trimmed = raw.trim();
        if (trimmed.length() > 512 || !trimmed.startsWith("/") || trimmed.startsWith("//")
                || trimmed.contains("\\") || trimmed.startsWith("/login")) {
            return "/";
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (ch < 0x20 || ch == 0x7f) return "/";
        }
        return trimmed;
    }

    private String toJson(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private String randomHex() {
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static String buildStateCookie(String value, boolean secure, long maxAgeSeconds) {
        StringBuilder header = new StringBuilder();
        header.append(STATE_COOKIE_NAME).append('=').append(value == null ? "" : value)
                .append("; Path=/; Max-Age=").append(maxAgeSeconds)
                .append("; HttpOnly; SameSite=Lax");
        if (secure) header.append("; Secure");
        return header.toString();
    }

    private static String readCookie(HttpServletRequest request, String name) {
        if (request == null || request.getCookies() == null) return null;
        for (Cookie cookie : request.getCookies()) {
            if (name.equals(cookie.getName()) && StringUtils.hasText(cookie.getValue())) {
                return cookie.getValue().trim();
            }
        }
        return null;
    }

    private static boolean isSecureRequest(HttpServletRequest request) {
        return request != null && (request.isSecure()
                || "https".equalsIgnoreCase(request.getHeader("X-Forwarded-Proto")));
    }

    private static String clientIp(HttpServletRequest request) {
        return request == null ? null : request.getRemoteAddr();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static String firstText(Object... values) {
        for (Object value : values) {
            if (value != null && StringUtils.hasText(String.valueOf(value))) {
                return String.valueOf(value).trim();
            }
        }
        return null;
    }

    private static long numericCode(Object raw) {
        if (raw == null) return 0L;
        if (raw instanceof Number n) return n.longValue();
        try {
            return Long.parseLong(String.valueOf(raw).trim());
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    private static long positiveLong(Object raw, long fallback) {
        if (raw instanceof Number n && n.longValue() > 0) return n.longValue();
        if (raw != null) {
            try {
                long parsed = Long.parseLong(String.valueOf(raw).trim());
                if (parsed > 0) return parsed;
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }
}
