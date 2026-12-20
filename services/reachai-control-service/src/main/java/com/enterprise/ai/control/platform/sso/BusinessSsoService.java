package com.enterprise.ai.control.platform.sso;

import com.enterprise.ai.control.identity.sso.BusinessSsoProvider;
import com.enterprise.ai.control.identity.sso.BusinessSsoProviderStore;
import com.enterprise.ai.control.identity.sso.BusinessSsoSecretCipher;

import com.enterprise.ai.control.identity.BusinessUserSyncService;
import com.enterprise.ai.control.identity.BusinessUserSyncService.AttestedBusinessUser;
import com.enterprise.ai.control.identity.BusinessUserSyncService.BusinessUserDisabledException;
import com.enterprise.ai.control.identity.BusinessUserSyncService.SyncedBusinessUser;
import com.enterprise.ai.control.identity.ImIdentityBindingService;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformExternalLoginService;
import com.enterprise.ai.control.mcp.application.employee.AiToolConnectionService.EmployeeOwner;
import com.enterprise.ai.control.platform.EmployeePortalSessionService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 「用业务系统账号登录」: the OAuth2 authorization code flow against a business system's own login (芋道's
 * OAuth2 server with auto-approve, or any OIDC provider). The employee never sees a consent page.
 *
 * <ul>
 *   <li>An account an administrator bound to a platform user (source provider = this entry's code, external
 *       subject = the business-system user id) gets a console session and lands in the console.</li>
 *   <li>Everyone else is an employee: they appear in the business user directory (roles left as last synced) and
 *       land on the personal page 「我的」 through the same one-time ticket the chat panel uses.</li>
 * </ul>
 * The state lives in memory for five minutes and is single use; a Control restart means clicking the button again.
 */
@Slf4j
@Service
public class BusinessSsoService {

    static final Duration STATE_TTL = Duration.ofMinutes(5);
    static final String CALLBACK_PATH = "/api/platform/auth/sso/callback";
    static final String STATE_COOKIE_NAME = "reachai_sso_state";
    private static final int MAX_STATES = 10_000;
    static final int MAX_PASSWORD_FAILURES = 5;
    static final int MAX_IP_PASSWORD_FAILURES = 20;
    static final Duration PASSWORD_LOCK = Duration.ofMinutes(10);
    private static final java.util.regex.Pattern TEMPLATE_TOKEN =
            java.util.regex.Pattern.compile("\\{\\{(username|password_md5|password)\\}\\}");

    private final BusinessSsoProviderStore store;
    private final BusinessSsoSecretCipher cipher;
    private final BusinessSsoHttp http;
    private final BusinessUserSyncService userSync;
    private final EmployeePortalSessionService portalSessions;
    private final PlatformExternalLoginService consoleLogins;
    private final PlatformAuthAuditService audit;
    private final EmployeeBusinessTokens employeeTokens;
    private final Clock clock;
    private ImIdentityBindingService imIdentityBindings;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setImIdentityBindings(ImIdentityBindingService imIdentityBindings) {
        this.imIdentityBindings = imIdentityBindings;
    }
    private final Map<String, PendingLogin> states = new ConcurrentHashMap<>();
    private final PasswordLoginAttempts passwordAttempts =
            new PasswordLoginAttempts(10_000, MAX_PASSWORD_FAILURES, MAX_IP_PASSWORD_FAILURES, PASSWORD_LOCK);
    private final SecureRandom random = new SecureRandom();

    @org.springframework.beans.factory.annotation.Autowired
    public BusinessSsoService(BusinessSsoProviderStore store, BusinessSsoSecretCipher cipher, BusinessSsoHttp http,
                              BusinessUserSyncService userSync, EmployeePortalSessionService portalSessions,
                              PlatformExternalLoginService consoleLogins, PlatformAuthAuditService audit,
                              EmployeeBusinessTokens employeeTokens) {
        this(store, cipher, http, userSync, portalSessions, consoleLogins, audit, employeeTokens, Clock.systemUTC());
    }

    BusinessSsoService(BusinessSsoProviderStore store, BusinessSsoSecretCipher cipher, BusinessSsoHttp http,
                       BusinessUserSyncService userSync, EmployeePortalSessionService portalSessions,
                       PlatformExternalLoginService consoleLogins, PlatformAuthAuditService audit,
                       EmployeeBusinessTokens employeeTokens, Clock clock) {
        this.store = store;
        this.cipher = cipher;
        this.http = http;
        this.userSync = userSync;
        this.portalSessions = portalSessions;
        this.consoleLogins = consoleLogins;
        this.audit = audit;
        this.employeeTokens = employeeTokens;
        this.clock = clock;
    }

    /** Buttons for the login page: active entries that are completely configured. */
    public List<LoginButton> buttons() {
        return store.list().stream().filter(this::usable)
                .map(provider -> new LoginButton(provider.code(), provider.label(), provider.mode()))
                .toList();
    }

    /** The business system's login URL to send the browser to. */
    public String start(String code, String origin) {
        return startInternal(code, origin, false).location();
    }

    /** Starts OAuth2 login and binds {@code state} to an HttpOnly cookie to prevent Login CSRF. */
    public StartOutcome startFlow(String code, String origin) {
        return startInternal(code, origin, true);
    }

    private StartOutcome startInternal(String code, String origin, boolean bindCookie) {
        BusinessSsoProvider provider = store.find(code).filter(this::usable)
                .orElseThrow(() -> new BusinessSsoException("这个登录方式没有启用"));
        if (provider.passwordMode()) throw new BusinessSsoException("这个登录方式需要在登录页输入账号和密码");
        Instant now = clock.instant();
        if (states.size() >= MAX_STATES) {
            states.values().removeIf(pending -> pending.expired(now));
            if (states.size() >= MAX_STATES) throw new BusinessSsoException("登录的人太多了，请稍后再试");
        }
        String state = randomHex();
        String cookieToken = bindCookie ? randomHex() : null;
        String cookieHash = cookieToken == null ? null : sha256Hex(cookieToken);
        String redirectUri = origin + CALLBACK_PATH;
        states.put(state, new PendingLogin(provider.code(), redirectUri, cookieHash, now.plus(STATE_TTL)));
        Map<String, String> query = new LinkedHashMap<>();
        query.put("response_type", "code");
        query.put("client_id", provider.clientId());
        query.put("redirect_uri", redirectUri);
        query.put("state", state);
        if (StringUtils.hasText(provider.scope())) query.put("scope", provider.scope());
        String location = provider.authorizeUrl() + (provider.authorizeUrl().contains("?") ? "&" : "?") + encodeQuery(query);
        List<String> cookies = cookieToken == null ? List.of() : List.of(buildStateCookie(cookieToken, origin, STATE_TTL.toSeconds()));
        return new StartOutcome(location, cookies);
    }

    /** Finishes the sign-in. Never throws: a failure becomes a redirect back to the login page with the reason. */
    public Outcome callback(String code, String state, String error, HttpServletRequest request) {
        PendingLogin pending = state == null ? null : states.remove(state);
        String ip = clientIp(request);
        List<String> clearCookie = pending != null && pending.stateCookieHash() != null
                ? List.of(buildStateCookie("", request != null && request.isSecure() ? "https://" : "http://", 0))
                : List.of();
        if (pending == null || pending.expired(clock.instant())) {
            return withCookies(failed(null, null, null, ip, "登录链接已过期，请回到登录页重新点一次"), clearCookie);
        }
        if (pending.stateCookieHash() != null) {
            String browserToken = readCookie(request, STATE_COOKIE_NAME);
            if (!StringUtils.hasText(browserToken)
                    || !constantTimeEquals(pending.stateCookieHash(), sha256Hex(browserToken.trim()))) {
                return withCookies(failed(pending.providerCode(), null, null, ip,
                        "登录会话校验失败，请回到登录页重新点击登录"), clearCookie);
            }
        }
        BusinessSsoProvider provider = store.find(pending.providerCode()).filter(this::usable).orElse(null);
        if (provider == null) return withCookies(failed(pending.providerCode(), null, null, ip, "这个登录方式已经停用"), clearCookie);
        if (StringUtils.hasText(error)) return withCookies(failed(provider.code(), null, null, ip, "业务系统没有同意这次登录"), clearCookie);
        if (!StringUtils.hasText(code)) return withCookies(failed(provider.code(), null, null, ip, "业务系统没有返回登录凭证"), clearCookie);
        String externalUserId = null;
        String userName = null;
        try {
            String accessToken = accessToken(provider, code, pending.redirectUri());
            Map<String, Object> userInfo = userInfo(provider, accessToken);
            externalUserId = text(path(userInfo, provider.userIdPath()));
            userName = text(path(userInfo, provider.userNamePath()));
            if (externalUserId == null) {
                throw new BusinessSsoException("业务系统的用户信息里没有「" + provider.userIdPath() + "」，请检查认证源配置");
            }
            return withCookies(signedIn(provider, externalUserId, userName, request, ip, accessToken), clearCookie);
        } catch (BusinessSsoException failure) {
            return withCookies(failed(provider.code(), externalUserId, userName, ip, failure.getMessage()), clearCookie);
        } catch (PlatformExternalLoginService.BoundAccountDisabledException disabled) {
            return withCookies(failed(provider.code(), externalUserId, userName, ip, "你的管理端账号已被停用，请联系管理员"), clearCookie);
        } catch (BusinessUserDisabledException disabled) {
            return withCookies(failed(provider.code(), externalUserId, userName, ip, "你的账号在 ReachAI 已被停用，请联系管理员"), clearCookie);
        } catch (RuntimeException unexpected) {
            log.warn("[BusinessSso] {} sign-in failed: {}", provider.code(), unexpected.toString());
            return withCookies(failed(provider.code(), externalUserId, userName, ip, "登录失败，请稍后再试"), clearCookie);
        }
    }

    private Outcome signedIn(BusinessSsoProvider provider, String externalUserId, String userName,
                             HttpServletRequest request, String ip, String businessToken) {
        Optional<PlatformExternalLoginService.ConsoleLogin> console = consoleLogins.signInBoundAccount(
                provider.code(), externalUserId, request,
                details(provider.code(), provider.projectCode(), externalUserId, userName, ip, null));
        if (console.isPresent()) {
            if (employeeTokens != null) {
                employeeTokens.signedIn(provider, "default", externalUserId, businessToken);
            }
            List<String> cookies = new ArrayList<>(console.get().cookies());
            if (imIdentityBindings != null) {
                imIdentityBindings.consumeAndTryBindPlatformUser(request, console.get().userId())
                        .ifPresent(cookies::add);
            }
            return new Outcome("/", List.copyOf(cookies));
        }
        return employeeLogin(provider, externalUserId, userName, request, ip, businessToken);
    }

    /**
     * 「账号密码验证」: the employee typed their business-system account on ReachAI's login page. ReachAI asks the
     * system's own login API whether it is right and never stores or logs the password. Never throws.
     */
    public PasswordOutcome passwordLogin(String code, String username, String password, HttpServletRequest request) {
        String ip = clientIp(request);
        BusinessSsoProvider provider = store.find(code).filter(this::usable)
                .filter(BusinessSsoProvider::passwordMode).orElse(null);
        if (provider == null) return refused(code, null, ip, "这个登录方式没有启用");
        String account = username == null ? "" : username.trim();
        if (account.isEmpty() || account.length() > 128 || password == null || password.isEmpty()
                || password.length() > 256) {
            return refused(provider.code(), null, ip, "请输入账号和密码");
        }
        String accountKey = "account|" + provider.code() + "|" + account.toLowerCase(java.util.Locale.ROOT);
        String ipKey = "ip|" + ip;
        PasswordLoginAttempts.Permit permit;
        try {
            permit = passwordAttempts.acquire(accountKey, ipKey, clock.instant());
        } catch (BusinessSsoException unavailable) {
            return refused(provider.code(), account, ip, unavailable.getMessage());
        }
        boolean passwordFailed = false;
        boolean succeeded = false;
        String externalUserId = null;
        String userName = null;
        try {
            BusinessSsoProvider.PasswordLogin login = provider.passwordLogin();
            boolean form = "FORM".equals(login.contentType());
            Map<String, Object> answer;
            try {
                answer = http.postBody(provider.tokenUrl(),
                        form ? "application/x-www-form-urlencoded" : "application/json",
                        render(login.body(), account, password, form), provider.extraHeaders());
            } catch (BusinessSsoException refusedBySystem) {
                // Most systems answer a wrong password with 400 / 401 / 403.
                if (refusedBySystem.getMessage().matches(".*HTTP 40[013].*")) {
                    throw new BusinessSsoException("账号或密码不对");
                }
                throw refusedBySystem;
            }
            try {
                rejectWrappedFailure(answer);
            } catch (BusinessSsoException wrappedRefusal) {
                throw new BusinessSsoException("账号或密码不对");
            }
            // Only a plausible non-numeric login token proves the password was right; "no error" is not proof.
            String token = extractPasswordToken(path(answer, login.tokenPath()));
            if (token == null) throw new BusinessSsoException("账号或密码不对");
            Map<String, Object> identity = answer;
            if (StringUtils.hasText(provider.userInfoUrl())) {
                String header = StringUtils.hasText(login.tokenHeader()) ? login.tokenHeader().trim() : "Authorization";
                String prefix = login.tokenPrefix() != null ? login.tokenPrefix()
                        : "Authorization".equalsIgnoreCase(header) ? "Bearer " : "";
                Map<String, String> headers = new LinkedHashMap<>(provider.extraHeaders());
                headers.put(header, prefix + token);
                identity = http.getJson(provider.userInfoUrl(), headers);
                rejectWrappedFailure(identity);
            }
            // With no id field configured the login name is the account id: it is what the system checked.
            externalUserId = StringUtils.hasText(provider.userIdPath())
                    ? text(path(identity, provider.userIdPath())) : account;
            if (externalUserId == null) {
                throw new BusinessSsoException("业务系统的返回里没有「" + provider.userIdPath() + "」，请检查认证源配置");
            }
            userName = text(path(identity, provider.userNamePath()));
            if (userName == null) userName = account;
            Outcome outcome = signedIn(provider, externalUserId, userName, request, ip, token);
            succeeded = true;
            return new PasswordOutcome(outcome.location(), outcome.cookies(), null);
        } catch (BusinessSsoException failure) {
            passwordFailed = true;
            return refused(provider.code(), account, ip, failure.getMessage());
        } catch (PlatformExternalLoginService.BoundAccountDisabledException disabled) {
            return refused(provider.code(), account, ip, "你的管理端账号已被停用，请联系管理员");
        } catch (BusinessUserDisabledException disabled) {
            return refused(provider.code(), account, ip, "你的账号在 ReachAI 已被停用，请联系管理员");
        } catch (RuntimeException unexpected) {
            log.warn("[BusinessSso] {} password sign-in failed: {}", provider.code(), unexpected.getClass().getName());
            return refused(provider.code(), account, ip, "登录失败，请稍后再试");
        } finally {
            passwordAttempts.finish(permit, passwordFailed, succeeded, clock.instant());
        }
    }

    private PasswordOutcome refused(String providerCode, String account, String ip, String reason) {
        failed(providerCode, null, account, ip, reason);
        return new PasswordOutcome(null, List.of(), reason);
    }

    /** Fills the login template in a single pass; prevents second-order placeholder expansion. */
    static String render(String template, String username, String password, boolean form) {
        String md5;
        try {
            md5 = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("MD5")
                    .digest(password.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        String escapedUser = escape(username, form);
        String escapedPass = escape(password, form);
        java.util.regex.Matcher matcher = TEMPLATE_TOKEN.matcher(template);
        StringBuilder out = new StringBuilder(template.length() + 64);
        while (matcher.find()) {
            String replacement = switch (matcher.group(1)) {
                case "username" -> escapedUser;
                case "password_md5" -> md5;
                case "password" -> escapedPass;
                default -> matcher.group(0);
            };
            matcher.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String escape(String value, boolean form) {
        if (form) return URLEncoder.encode(value, StandardCharsets.UTF_8);
        StringBuilder out = new StringBuilder();
        for (char ch : value.toCharArray()) {
            switch (ch) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                default -> {
                    if (ch < 0x20) out.append(String.format("\\u%04x", (int) ch));
                    else out.append(ch);
                }
            }
        }
        return out.toString();
    }

    private String accessToken(BusinessSsoProvider provider, String code, String redirectUri) {
        Map<String, String> headers = new LinkedHashMap<>(provider.extraHeaders());
        String secret = cipher.decrypt(provider.clientSecretCipher());
        headers.put("Authorization", "Basic " + Base64.getEncoder().encodeToString(
                (provider.clientId() + ":" + secret).getBytes(StandardCharsets.UTF_8)));
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        form.put("redirect_uri", redirectUri);
        Map<String, Object> response = http.postForm(provider.tokenUrl(), form, headers);
        rejectWrappedFailure(response);
        String token = text(path(response, "access_token"));
        if (token == null) token = text(path(response, "data.access_token"));
        if (token == null) {
            String reason = text(firstNonNull(path(response, "error_description"), path(response, "error")));
            throw new BusinessSsoException("业务系统没有发放登录令牌" + (reason == null ? "" : "：" + reason));
        }
        return token;
    }

    private Map<String, Object> userInfo(BusinessSsoProvider provider, String accessToken) {
        Map<String, String> headers = new LinkedHashMap<>(provider.extraHeaders());
        headers.put("Authorization", "Bearer " + accessToken);
        Map<String, Object> response = http.getJson(provider.userInfoUrl(), headers);
        rejectWrappedFailure(response);
        return response;
    }

    /** Rejects wrapped HTTP 200 failures (success=false, ok=false, non-success code/resultCode/errcode/status). */
    private static void rejectWrappedFailure(Map<String, Object> response) {
        if (response == null) {
            return;
        }
        if (isExplicitFalse(response.get("success")) || isExplicitFalse(response.get("ok"))) {
            String message = failureMessage(response);
            throw new BusinessSsoException("业务系统拒绝登录" + (message == null ? "" : "：" + message));
        }
        if (response.containsKey("access_token")) {
            return;
        }
        for (String key : List.of("code", "resultCode", "errcode", "errorCode", "errCode", "status")) {
            Object raw = response.get(key);
            if (raw == null) continue;
            Long numeric = parseNumericCode(raw);
            if (numeric != null && numeric != 0L && numeric != 200L && numeric != 201L && numeric != 204L) {
                String message = failureMessage(response);
                throw new BusinessSsoException("业务系统拒绝登录" + (message == null ? "" : "：" + message));
            }
            if (raw instanceof String s) {
                String lower = s.trim().toLowerCase(java.util.Locale.ROOT);
                if ("fail".equals(lower) || "failed".equals(lower) || "error".equals(lower)) {
                    String message = failureMessage(response);
                    throw new BusinessSsoException("业务系统拒绝登录" + (message == null ? "" : "：" + message));
                }
            }
        }
    }

    static String extractPasswordToken(Object rawToken) {
        if (!(rawToken instanceof String raw)) {
            return null;
        }
        String token = raw.trim();
        if (token.length() < 4 || token.length() > 4096) {
            return null;
        }
        if (token.matches("^\\d+$")) {
            return null;
        }
        for (int i = 0; i < token.length(); i++) {
            char ch = token.charAt(i);
            // Tokens must be printable ASCII without whitespace; never accept Chinese/prose error messages.
            if (ch <= 0x20 || ch >= 0x7f) {
                return null;
            }
        }
        return token;
    }

    private static boolean isExplicitFalse(Object value) {
        return Boolean.FALSE.equals(value)
                || (value instanceof String s && "false".equalsIgnoreCase(s.trim()));
    }

    private static Long parseNumericCode(Object raw) {
        if (raw instanceof Number number) {
            return number.longValue();
        }
        if (raw instanceof String s) {
            String trimmed = s.trim();
            if (trimmed.matches("^-?\\d{1,12}$")) {
                try {
                    return Long.parseLong(trimmed);
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static String failureMessage(Map<String, Object> response) {
        for (String key : List.of("msg", "message", "resultMsg", "errmsg", "errorMessage", "error_description", "error")) {
            String msg = text(response.get(key));
            if (msg != null) return msg;
        }
        return null;
    }

    private Outcome employeeLogin(BusinessSsoProvider provider, String externalUserId, String userName,
                                  HttpServletRequest request, String ip, String businessToken) {
        String system = provider.projectCode();
        SyncedBusinessUser synced = userSync.syncKeepingRoles(new AttestedBusinessUser(
                null, system, externalUserId, null, userName, List.of()));
        if (synced.newlyCreated() && synced.roles().isEmpty() && StringUtils.hasText(provider.defaultRole())) {
            // Only seed the default role on first account creation; never undo an admin's role removal.
            synced = userSync.sync(new AttestedBusinessUser(
                    null, system, externalUserId, null, userName, List.of(provider.defaultRole())));
        }
        EmployeeOwner owner = new EmployeeOwner(synced.tenantId(), synced.businessUserId(), system, system,
                synced.externalUserId(), synced.externalUserName(), synced.roles());
        EmployeePortalSessionService.Issued ticket = portalSessions.issueTicket(owner);
        // Kept in memory only, and only when this entry is set to call the system as the employee.
        if (employeeTokens != null) {
            employeeTokens.signedIn(provider, synced.tenantId(), synced.externalUserId(), businessToken);
        }
        List<String> cookies = new ArrayList<>();
        if (imIdentityBindings != null) {
            imIdentityBindings.consumeAndTryBindBusinessUser(request, synced.businessUserId())
                    .ifPresent(cookies::add);
        }
        audit.record(null, "EMPLOYEE_SSO_LOGIN_SUCCEEDED", "BUSINESS_USER", String.valueOf(synced.businessUserId()),
                details(provider.code(), system, externalUserId, synced.externalUserName(), ip, null));
        return new Outcome("/my/ai-tools#ticket=" + ticket.value(), List.copyOf(cookies));
    }

    private Outcome failed(String providerCode, String externalUserId, String userName, String ip, String reason) {
        try {
            audit.record(null, "BUSINESS_SSO_LOGIN_FAILED", "AUTH_PROVIDER", providerCode,
                    details(providerCode, null, externalUserId, userName, ip, reason));
        } catch (RuntimeException auditFailure) {
            log.warn("[BusinessSso] failed to audit a failed sign-in: {}", auditFailure.toString());
        }
        return new Outcome("/login?sso_error=" + URLEncoder.encode(reason, StandardCharsets.UTF_8), List.of());
    }

    private static Map<String, Object> details(String provider, String projectCode, String externalUserId,
                                               String userName, String ip, String reason) {
        Map<String, Object> details = new LinkedHashMap<>();
        if (provider != null) details.put("provider", provider);
        if (projectCode != null) details.put("projectCode", projectCode);
        if (externalUserId != null) details.put("externalUserId", externalUserId);
        if (userName != null) details.put("userName", userName);
        if (ip != null) details.put("ip", ip);
        if (reason != null) details.put("reason", reason);
        return details;
    }

    boolean usable(BusinessSsoProvider provider) {
        if (provider.passwordMode()) {
            String body = provider.passwordLogin().body();
            return provider.active() && StringUtils.hasText(provider.projectCode())
                    && StringUtils.hasText(provider.tokenUrl()) && StringUtils.hasText(body)
                    && body.contains("{{username}}") && body.contains("{{password")
                    && StringUtils.hasText(provider.passwordLogin().tokenPath());
        }
        return provider.active() && provider.clientSecretPresent() && cipher.available()
                && StringUtils.hasText(provider.projectCode()) && StringUtils.hasText(provider.clientId())
                && StringUtils.hasText(provider.authorizeUrl()) && StringUtils.hasText(provider.tokenUrl())
                && StringUtils.hasText(provider.userInfoUrl()) && StringUtils.hasText(provider.userIdPath());
    }

    static Object path(Map<String, Object> root, String dotted) {
        if (root == null || !StringUtils.hasText(dotted)) return null;
        Object current = root;
        for (String part : dotted.trim().split("\\.")) {
            if (!(current instanceof Map<?, ?> map)) return null;
            current = map.get(part);
        }
        return current;
    }

    private static Object firstNonNull(Object first, Object second) {
        return first != null ? first : second;
    }

    private static String text(Object value) {
        if (value == null) return null;
        String text = value instanceof Number number && number.doubleValue() == Math.rint(number.doubleValue())
                ? String.valueOf(number.longValue()) : String.valueOf(value);
        return text.isBlank() ? null : text.trim();
    }

    private static String clientIp(HttpServletRequest request) {
        // Only the container may resolve forwarding headers after checking its trusted proxy boundary.
        return request == null ? null : request.getRemoteAddr();
    }

    private static String encodeQuery(Map<String, String> query) {
        List<String> parts = new ArrayList<>();
        query.forEach((key, value) -> parts.add(URLEncoder.encode(key, StandardCharsets.UTF_8) + "="
                + URLEncoder.encode(value, StandardCharsets.UTF_8)));
        return String.join("&", parts);
    }

    private String randomHex() {
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static String buildStateCookie(String value, String origin, long maxAgeSeconds) {
        StringBuilder cookie = new StringBuilder();
        cookie.append(STATE_COOKIE_NAME).append('=').append(value)
                .append("; Path=").append(CALLBACK_PATH)
                .append("; Max-Age=").append(Math.max(0L, maxAgeSeconds))
                .append("; HttpOnly; SameSite=Lax");
        if (origin != null && origin.toLowerCase(java.util.Locale.ROOT).startsWith("https://")) {
            cookie.append("; Secure");
        }
        return cookie.toString();
    }

    private static String readCookie(HttpServletRequest request, String name) {
        if (request == null || request.getCookies() == null) return null;
        for (jakarta.servlet.http.Cookie cookie : request.getCookies()) {
            if (name.equals(cookie.getName())) return cookie.getValue();
        }
        return null;
    }

    private static Outcome withCookies(Outcome outcome, List<String> extraCookies) {
        if (extraCookies == null || extraCookies.isEmpty()) return outcome;
        List<String> merged = new ArrayList<>(outcome.cookies());
        merged.addAll(extraCookies);
        return new Outcome(outcome.location(), List.copyOf(merged));
    }

    private static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        return java.security.MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private record PendingLogin(String providerCode, String redirectUri, String stateCookieHash, Instant expiresAt) {
        boolean expired(Instant now) {
            return !now.isBefore(expiresAt);
        }
    }

    public record StartOutcome(String location, List<String> cookies) {
    }

    public record LoginButton(String code, String label, String mode) {
    }

    /** Where to go after a password sign-in, or why it was refused. */
    public record PasswordOutcome(String location, List<String> cookies, String error) {
    }

    /** Where to send the browser, and the console session cookies to set (empty for employees and failures). */
    public record Outcome(String location, List<String> cookies) {
    }
}
