package com.enterprise.ai.runtime.execution.http;

import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialRuntime;
import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialService;
import com.enterprise.ai.runtime.credential.WorkflowCredentialTypes;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Outbound HTTP client for Workflow HTTP_REQUEST with egress checks, credential injection,
 * same-origin redirect policy, response size limits and Trace redaction.
 */
@Component
public class WorkflowHttpClient {

    public static final int DEFAULT_TIMEOUT_MS = 30_000;
    public static final int MIN_TIMEOUT_MS = 1_000;
    public static final int MAX_TIMEOUT_MS = 120_000;
    public static final int MAX_RESPONSE_BYTES = 1_048_576;
    public static final int MAX_MULTIPART_BODY_BYTES = 16 * 1024 * 1024;

    private static final Set<Integer> RETRYABLE_STATUS = Set.of(408, 429, 500, 502, 503, 504);
    private static final Set<String> TRANSPORT_FAILURE_CODES = Set.of(
            "RUNTIME_HTTP_TIMEOUT", "RUNTIME_HTTP_CONNECT_FAILED", "RUNTIME_HTTP_TLS_FAILED", "RUNTIME_HTTP_FAILED");
    private static final Set<String> TRANSPORT_EXCEPTION_CLASSES = Set.of(
            "SocketTimeoutException", "ConnectTimeoutException", "ConnectionRequestTimeoutException",
            "ConnectException", "HttpHostConnectException", "SSLHandshakeException",
            "SSLPeerUnverifiedException", "SSLProtocolException", "SSLException", "NoHttpResponseException",
            "ConnectionClosedException", "SocketException", "IOException", "RuntimeException", "Exception");
    private static final Set<String> PROTECTED_HEADERS = Set.of(
            "host",
            "content-length",
            "transfer-encoding",
            "connection",
            "proxy-authorization",
            "keep-alive",
            "upgrade",
            "te",
            "trailer");

    private static final int MAX_PINNED_POOLS = 64;
    private static final long PINNED_POOL_IDLE_MS = 120_000L;

    private final ObjectMapper objectMapper;
    private final WorkflowHttpEgressPolicy egressPolicy;
    private final RuntimeWorkflowCredentialService credentialService;
    private final EmployeeBusinessTokenSource employeeTokens;
    private final Map<String, LoginToken> loginTokens = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<PinnedPoolKey, PooledPinnedClient> pinnedPools = new java.util.concurrent.ConcurrentHashMap<>();
    private final Object[] loginLocks = initStripedLocks(64);

    private static Object[] initStripedLocks(int count) {
        Object[] locks = new Object[count];
        for (int i = 0; i < count; i++) {
            locks[i] = new Object();
        }
        return locks;
    }

    public WorkflowHttpClient(ObjectMapper objectMapper,
                              WorkflowHttpEgressPolicy egressPolicy,
                              RuntimeWorkflowCredentialService credentialService) {
        this(objectMapper, egressPolicy, credentialService, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public WorkflowHttpClient(ObjectMapper objectMapper,
                              WorkflowHttpEgressPolicy egressPolicy,
                              RuntimeWorkflowCredentialService credentialService,
                              @org.springframework.lang.Nullable EmployeeBusinessTokenSource employeeTokens) {
        this.employeeTokens = employeeTokens;
        this.objectMapper = objectMapper;
        this.egressPolicy = egressPolicy == null ? WorkflowHttpEgressPolicy.productionDefault() : egressPolicy;
        this.credentialService = credentialService;
    }

    /** Validates egress and the current employee token without contacting the business endpoint or signing in. */
    public void preflightEmployeeWrite(HttpExecutionRequest request) {
        if (request == null || !request.employeeTokenRequired() || request.followRedirects()
                || request.identity() == null || !request.identity().canResolveUserAcl()) throw employeeLoginRequired();
        resolveAndValidate(appendQuery(request.url(), request.queryParams()), false, request.identity().projectCode());
        injectCredential(new LinkedHashMap<>(), new LinkedHashMap<>(), request, false, new LoginAttempt());
    }

    private static final class LoginAttempt {
        String employeeToken;
        String sharedKey;
        LoginToken sharedToken;
    }

    public HttpExecutionResult execute(HttpExecutionRequest request) {
        var login = new LoginAttempt();
        HttpExecutionResult result = executeOnce(request, login);
        if (!expireRejectedLogin(request, login, result)) return result;

        if (canRetryAfterLoginExpiry(request, login)) {
            login = new LoginAttempt();
            result = executeOnce(request, login);
            if (!expireRejectedLogin(request, login, result)) return result;
        }
        if (login.employeeToken != null) {
            return new HttpExecutionResult(false, "RUNTIME_HTTP_EMPLOYEE_LOGIN_REQUIRED", 0, Map.of(),
                    "你的业务系统登录已失效，已阻止改用共用凭据重试，请用业务账号重新登录后再试",
                    null, null, result.durationMs(), 0, 0, result.urlSummary(), false);
        }
        if (!result.success()) return result;
        // A 2xx auth failure came from the business endpoint, after dispatch. Do not report a successful write.
        return new HttpExecutionResult(false, "RUNTIME_HTTP_LOGIN_EXPIRED", result.statusCode(), Map.of(),
                "业务系统登录已失效，未取得有效业务结果", null, null, result.durationMs(), result.bodyBytes(),
                result.redirectCount(), result.urlSummary(), false);
    }

    private boolean expireRejectedLogin(HttpExecutionRequest request, LoginAttempt login, HttpExecutionResult result) {
        if ((login.employeeToken == null && login.sharedToken == null) || !loginExpired(result)) return false;
        if (login.employeeToken != null) {
            employeeTokens.expired(request.identity());
        } else {
            // A late 401 must never evict a concurrent refresh, even if the issuer reused the token text.
            loginTokens.computeIfPresent(login.sharedKey, (key, current) -> current == login.sharedToken ? null : current);
        }
        return true;
    }

    private boolean canRetryAfterLoginExpiry(HttpExecutionRequest request, LoginAttempt login) {
        // Single-dispatch calls opt out even on read verbs. Redirect permission alone cannot authorize a write replay.
        if (!request.followRedirects() || request.employeeTokenRequired()) return false;
        return login.employeeToken == null
                ? isIdempotentMethod(request.method())
                : isEmployeeRead(normalizeMethod(request.method()));
    }

    private static boolean isEmployeeRead(String normalizedMethod) {
        return "GET".equals(normalizedMethod) || "HEAD".equals(normalizedMethod);
    }

    /** HTTP 401, or an explicit auth failure inside a 200 envelope with no business payload. */
    static boolean loginExpired(HttpExecutionResult result) {
        if (result == null) return false;
        if (result.statusCode() == 401) return true;
        if (result.statusCode() < 200 || result.statusCode() >= 300 || !(result.parsedBody() instanceof Map<?, ?> body)) {
            return false;
        }
        Object rawCode = body.get("code");
        if (rawCode != null) {
            String codeText = String.valueOf(rawCode).trim();
            if ("0".equals(codeText) || "200".equals(codeText)) {
                return false;
            }
        }
        for (String dataKey : List.of("data", "result", "rows", "list", "records", "items", "content")) {
            if (body.get(dataKey) != null) {
                return false;
            }
        }
        for (String key : List.of("code", "resultCode", "errcode", "errorCode", "errCode", "status")) {
            Object value = body.get(key);
            String text = value == null ? "" : String.valueOf(value).trim();
            if ("401".equals(text) || "419".equals(text)) return true;
        }
        return false;
    }

    private HttpExecutionResult executeOnce(HttpExecutionRequest request, LoginAttempt login) {
        long started = System.currentTimeMillis();
        try {
            String method = normalizeMethod(request.method());
            int timeoutMs = clampTimeout(request.timeoutMs());
            Map<String, String> headers = new LinkedHashMap<>();
            if (request.headers() != null) {
                request.headers().forEach((key, value) -> {
                    if (StringUtils.hasText(key) && value != null) {
                        rejectCrLf(key, "headerName");
                        rejectCrLf(value, "headerValue");
                        rejectProtectedHeader(key);
                        headers.put(key, value);
                    }
                });
            }
            Map<String, String> queryParams = new LinkedHashMap<>();
            if (request.queryParams() != null) {
                request.queryParams().forEach((key, value) -> {
                    if (StringUtils.hasText(key)) {
                        rejectCrLf(key, "queryParam");
                        queryParams.put(key, value == null ? "" : value);
                    }
                });
            }
            // Validate outbound target egress before invoking any external credential login or Control token RPC.
            String callerProjectCode = request.identity() == null ? null : request.identity().projectCode();
            ResolvedTarget initialTarget = resolveAndValidate(appendQuery(request.url(), queryParams), false, callerProjectCode);
            CredentialInjection credential = injectCredential(headers, queryParams, request, isEmployeeRead(method), login);
            String url = appendQuery(request.url(), queryParams);
            ResolvedTarget target = new ResolvedTarget(URI.create(url), initialTarget.address());

            int redirects = 0;
            String currentUrl = url;
            ResolvedTarget currentTarget = target;
            Map<String, String> currentHeaders = new LinkedHashMap<>(headers);
            EncodedBody encodedBody = encodeBody(request.bodyType(), request.body());
            byte[] bodyBytes = encodedBody == null ? null : encodedBody.bytes();
            if (encodedBody != null && StringUtils.hasText(encodedBody.contentType())) {
                applyDefaultContentType(currentHeaders, encodedBody.contentType(), encodedBody.forceContentType());
                applyDefaultContentType(headers, encodedBody.contentType(), encodedBody.forceContentType());
            }
            while (true) {
                PinnedHttpResponse response = executePinnedRequest(
                        currentTarget, method, currentHeaders, bodyBytes, timeoutMs);
                int status = response.status();
                if (request.followRedirects() && isRedirect(status) && redirects < egressPolicy.maxRedirects()) {
                    String location = response.location();
                    if (!StringUtils.hasText(location)) {
                        throw new WorkflowHttpExecutionException(
                                "RUNTIME_HTTP_REDIRECT_INVALID",
                                "HTTP redirect missing Location header");
                    }
                    URI nextUri = URI.create(currentUrl).resolve(location.trim());
                    String nextUrl = nextUri.toString();
                    boolean sameOrigin = sameOrigin(currentTarget.uri(), nextUri);
                    boolean credentialed = credential.credentialed();
                    if (credentialed && !sameOrigin) {
                        throw new WorkflowHttpExecutionException(
                                "RUNTIME_HTTP_REDIRECT_CREDENTIAL_DENIED",
                                "Credentialed HTTP redirect to different origin is denied");
                    }
                    if (isHttpsToHttpDowngrade(currentTarget.uri(), nextUri)) {
                        throw new WorkflowHttpExecutionException(
                                "RUNTIME_HTTP_REDIRECT_DOWNGRADE_DENIED",
                                "HTTPS to HTTP redirect is denied");
                    }
                    ResolvedTarget nextTarget = resolveAndValidate(nextUrl, true, callerProjectCode);
                    currentUrl = nextUrl;
                    currentTarget = nextTarget;
                    if (credentialed) {
                        // same-origin only: keep credentials; still revalidate egress above
                        currentHeaders = new LinkedHashMap<>(headers);
                    } else {
                        currentHeaders = stripCredentialHeaders(headers, credential.sensitiveHeaderNames());
                    }
                    redirects++;
                    continue;
                }
                if (request.followRedirects() && isRedirect(status)) {
                    throw new WorkflowHttpExecutionException(
                            WorkflowHttpEgressPolicy.ERROR_REDIRECT,
                            "HTTP redirect limit exceeded");
                }
                byte[] responseBytes = response.body();
                String contentType = response.contentType();
                boolean binary = responseBytes != null && responseBytes.length > 0 && isBinaryContentType(contentType);
                String bodyText;
                Object parsedBody;
                String base64 = null;
                String dataUri = null;
                if (binary) {
                    String mime = stripContentTypeParams(contentType);
                    base64 = java.util.Base64.getEncoder().encodeToString(responseBytes);
                    dataUri = "data:" + mime + ";base64," + base64;
                    bodyText = "[binary " + mime + ", " + responseBytes.length + " bytes]";
                    parsedBody = null;
                } else {
                    bodyText = responseBytes == null
                            ? ""
                            : new String(responseBytes, StandardCharsets.UTF_8);
                    parsedBody = tryParseJson(contentType, bodyText);
                    if (request.employeeTokenRequired() && login.employeeToken != null
                            && (bodyText.contains(login.employeeToken)
                                || parsedBody != null && parsedBody.toString().contains(login.employeeToken))) {
                        throw new WorkflowHttpExecutionException("RUNTIME_HTTP_EMPLOYEE_TOKEN_EXPOSED",
                                "目标系统的响应包含员工凭据，已阻止传递");
                    }
                }
                Map<String, List<String>> responseHeaders = redactHeaders(
                        response.headers(), credential.sensitiveHeaderNames());
                boolean success = status >= 200 && status < 300;
                String code = success
                        ? "RUNTIME_HTTP_EXECUTED"
                        : ("RUNTIME_HTTP_STATUS_" + status);
                return new HttpExecutionResult(
                        success,
                        code,
                        status,
                        responseHeaders,
                        bodyText,
                        parsedBody,
                        contentType,
                        System.currentTimeMillis() - started,
                        responseBytes == null ? 0 : responseBytes.length,
                        redirects,
                        safeUrlSummary(currentUrl),
                        request.followRedirects() && isRetryableStatus(status),
                        null,
                        binary,
                        base64,
                        dataUri);
            }
        } catch (WorkflowHttpEgressPolicy.WorkflowHttpEgressException ex) {
            return failure(ex.code(), ex.getMessage(), started, request == null ? null : request.url(), false);
        } catch (WorkflowHttpExecutionException ex) {
            boolean retryable = request != null && request.followRedirects() && isRetryableFailureCode(ex.code());
            return failure(ex.code(), ex.getMessage(), started, request == null ? null : request.url(), retryable);
        } catch (java.net.SocketTimeoutException ex) {
            return failure("RUNTIME_HTTP_TIMEOUT", "HTTP request timed out", started,
                    request == null ? null : request.url(), request != null && request.followRedirects(),
                    transportExceptionClass(ex));
        } catch (java.net.ConnectException ex) {
            return failure("RUNTIME_HTTP_CONNECT_FAILED", "HTTP connection failed", started,
                    request == null ? null : request.url(), request != null && request.followRedirects(),
                    transportExceptionClass(ex));
        } catch (javax.net.ssl.SSLException ex) {
            return failure("RUNTIME_HTTP_TLS_FAILED", "HTTP TLS connection failed", started,
                    request == null ? null : request.url(), false, transportExceptionClass(ex));
        } catch (Exception ex) {
            return failure("RUNTIME_HTTP_FAILED", "HTTP request failed",
                    started,
                    request == null ? null : request.url(),
                    false, transportExceptionClass(ex));
        }
    }

    public boolean isIdempotentMethod(String method) {
        try {
            String normalized = normalizeMethod(method);
            return "GET".equals(normalized) || "HEAD".equals(normalized) || "OPTIONS".equals(normalized);
        } catch (WorkflowHttpExecutionException ex) {
            return false;
        }
    }

    public boolean isRetryableStatus(int status) {
        return RETRYABLE_STATUS.contains(status);
    }

    private CredentialInjection injectCredential(Map<String, String> headers,
                                                 Map<String, String> queryParams,
                                                 HttpExecutionRequest request,
                                                 boolean safeRead,
                                                 LoginAttempt attempt) {
        if (!StringUtils.hasText(request.credentialRef())) {
            if (request.employeeTokenRequired()) throw employeeLoginRequired();
            return CredentialInjection.none();
        }
        if (credentialService == null) {
            throw new WorkflowHttpExecutionException(
                    "RUNTIME_HTTP_CREDENTIAL_UNAVAILABLE",
                    "Credential service is unavailable");
        }
        WorkflowExecutionIdentity identity = request.identity() == null
                ? WorkflowExecutionIdentity.untrustedDebug()
                : request.identity();
        Optional<RuntimeWorkflowCredentialRuntime> resolved = credentialService.resolve(
                request.credentialRef(), identity);
        if (resolved.isEmpty()) {
            throw new WorkflowHttpExecutionException(
                    "RUNTIME_HTTP_CREDENTIAL_DENIED",
                    "credentialRef not found, disabled, or out of scope: " + request.credentialRef().trim());
        }
        RuntimeWorkflowCredentialRuntime credential = resolved.get();
        if (StringUtils.hasText(request.expectedCredentialRevision())
                && !request.expectedCredentialRevision().equals(credential.revision())) {
            throw new WorkflowHttpExecutionException("RUNTIME_HTTP_CREDENTIAL_REVISION_CHANGED",
                    "Project credential changed before HTTP dispatch");
        }
        Map<String, Object> secret = credential.secret() == null ? Map.of() : credential.secret();
        String type = WorkflowCredentialTypes.normalizeType(credential.type());
        Set<String> sensitive = WorkflowCredentialTypes.sensitiveHeaderNames(secret, type);
        Map<String, Object> login = WorkflowCredentialTypes.login(secret);
        String ownToken = employeeToken(identity, request.url(), type, safeRead);
        if (request.employeeTokenRequired() && !StringUtils.hasText(ownToken)) throw employeeLoginRequired();
        attempt.employeeToken = ownToken;
        String loginToken = null;
        if (login != null && ownToken == null) {
            // The sign-in settings are part of the key, so a changed password signs in afresh at once.
            String key = credential.credentialRef() + ":" + credential.revision() + ":" + login.hashCode();
            attempt.sharedKey = key;
            attempt.sharedToken = loginToken(key, login, identity);
            loginToken = attempt.sharedToken.token();
        }
        switch (type) {
            case WorkflowCredentialTypes.BEARER -> {
                String token = ownToken != null ? ownToken : loginToken != null ? loginToken : firstText(secret, "token");
                headers.put("Authorization", "Bearer " + token);
            }
            case WorkflowCredentialTypes.API_KEY_HEADER -> {
                String headerName = firstText(secret, "headerName");
                // An own token is sent the way this system's tokens are sent: with the sign-in prefix, if any.
                String prefix = login == null ? "" : String.valueOf(login.getOrDefault("prefix", ""));
                String headerValue = ownToken != null ? prefix + ownToken
                        : loginToken != null ? prefix + loginToken : firstText(secret, "apiKey");
                headers.put(headerName, headerValue);
                sensitive.add(headerName.toLowerCase(Locale.ROOT));
            }
            case WorkflowCredentialTypes.API_KEY_QUERY -> {
                String paramName = firstText(secret, "paramName");
                String apiKey = firstText(secret, "apiKey");
                // Duplicate paramName: credential wins (overwrite).
                queryParams.put(paramName, apiKey);
            }
            case WorkflowCredentialTypes.BASIC -> {
                String username = firstText(secret, "username");
                String password = firstText(secret, "password");
                String encoded = java.util.Base64.getEncoder().encodeToString(
                        (username + ":" + (password == null ? "" : password)).getBytes(StandardCharsets.UTF_8));
                headers.put("Authorization", "Basic " + encoded);
            }
            case WorkflowCredentialTypes.CUSTOM_HEADERS -> {
                Object headersRaw = secret.get("headers");
                if (headersRaw instanceof Map<?, ?> map) {
                    map.forEach((key, value) -> {
                        if (key != null && value != null) {
                            String name = String.valueOf(key);
                            headers.put(name, String.valueOf(value));
                            sensitive.add(name.toLowerCase(Locale.ROOT));
                        }
                    });
                }
            }
            default -> throw new WorkflowHttpExecutionException(
                    "RUNTIME_HTTP_CREDENTIAL_TYPE_UNSUPPORTED",
                    "Unsupported credential type for HTTP_REQUEST: " + type);
        }
        return new CredentialInjection(true, sensitive);
    }

    /**
     * 「用员工自己的令牌调用」: the employee's own business-system token for this call, or null to use the
     * project's shared credential. Only for a verified employee, only for a system whose login entry turned
     * it on, and only towards the addresses that entry itself talks to.
     */
    private String employeeToken(WorkflowExecutionIdentity identity, String url, String type, boolean safeRead) {
        if (employeeTokens == null || identity == null || !identity.userTrusted()
                || !(identity.source() == WorkflowExecutionIdentity.Source.MCP_EMPLOYEE
                || identity.source() == WorkflowExecutionIdentity.Source.AUTOMATION_EMPLOYEE
                || identity.source() == WorkflowExecutionIdentity.Source.EMBED_SESSION)
                || !StringUtils.hasText(identity.projectCode()) || !StringUtils.hasText(identity.userId())) {
            return null;
        }
        EmployeeBusinessTokenSource.Resolution own = employeeTokens.resolve(identity);
        if (own == null || EmployeeBusinessTokenSource.OFF.equals(own.mode())) {
            return null;
        }
        boolean required = EmployeeBusinessTokenSource.REQUIRED.equals(own.mode());
        boolean preferred = EmployeeBusinessTokenSource.PREFERRED.equals(own.mode());
        if (!own.origins().contains(origin(url))) {
            if (required) {
                throw new WorkflowHttpExecutionException("RUNTIME_HTTP_EMPLOYEE_TOKEN_ORIGIN_MISMATCH",
                        "这个系统要求只用员工自己的令牌调用，但目标接口地址与业务认证源不在同一源（scheme://host:port），已拒绝回退项目共用凭据");
            }
            return null;
        }
        if (!WorkflowCredentialTypes.BEARER.equals(type) && !WorkflowCredentialTypes.API_KEY_HEADER.equals(type)) {
            if (required) {
                throw new WorkflowHttpExecutionException("RUNTIME_HTTP_EMPLOYEE_TOKEN_UNSUPPORTED",
                        "这个系统要求用员工自己的令牌调用，但项目凭据不是「Bearer 令牌」或「请求头 API Key」，请管理员调整接口鉴权");
            }
            return null;
        }
        if (own.token() == null && (required || (preferred && !safeRead))) {
            throw new WorkflowHttpExecutionException("RUNTIME_HTTP_EMPLOYEE_LOGIN_REQUIRED",
                    "这个系统要求用你自己的业务账号调用，但你还没登录或登录已过期："
                            + "请打开 ReachAI 登录页，用业务系统账号重新登录一次后再试");
        }
        return own.token();
    }

    private static WorkflowHttpExecutionException employeeLoginRequired() {
        return new WorkflowHttpExecutionException("RUNTIME_HTTP_EMPLOYEE_LOGIN_REQUIRED",
                "独立应用需要目标系统的员工登录凭据，请先确认该系统的员工登录和接口鉴权配置");
    }

    /** {@code scheme://host:port}, the form login entries' addresses are compared in; "" when not a URL. */
    private static String origin(String url) {
        try {
            URI uri = URI.create(url == null ? "" : url.trim());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!StringUtils.hasText(uri.getHost())) return "";
            return scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT) + ":" + effectivePort(uri);
        } catch (IllegalArgumentException invalid) {
            return "";
        }
    }

    /**
     * The token a sign-in credential currently holds, signing in when there is none or it is too old.
     * A failed sign-in is remembered for a minute so a wrong password is not retried on every call,
     * which could lock the account in the business system.
     */
    private LoginToken loginToken(String key, Map<String, Object> login, WorkflowExecutionIdentity identity) {
        Object lock = loginLocks[Math.floorMod(key.hashCode(), loginLocks.length)];
        synchronized (lock) {
            long now = System.currentTimeMillis();
            LoginToken cached = loginTokens.get(key);
            if (cached != null && cached.expiresAt() > now) {
                if (cached.token() == null) {
                    throw new WorkflowHttpExecutionException("RUNTIME_HTTP_LOGIN_FAILED", cached.failure());
                }
                return cached;
            }
            if (loginTokens.size() > 2000) loginTokens.clear();
            try {
                String token = signIn(login, identity);
                long ttlMs = ((Number) login.getOrDefault("ttlMinutes", 30)).longValue() * 60_000L;
                LoginToken fresh = new LoginToken(token, null, now + ttlMs);
                loginTokens.put(key, fresh);
                return fresh;
            } catch (WorkflowHttpExecutionException failed) {
                // Never negative-cache egress denials so newly allowlisted hosts work immediately.
                if (failed.code() == null || !failed.code().startsWith("RUNTIME_HTTP_EGRESS_")) {
                    loginTokens.put(key, new LoginToken(null, failed.getMessage(), now + 60_000L));
                }
                throw failed;
            }
        }
    }

    private String signIn(Map<String, Object> login, WorkflowExecutionIdentity identity) {
        String method = String.valueOf(login.getOrDefault("method", "POST"));
        String body = String.valueOf(login.getOrDefault("body", ""));
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        boolean sendsBody = "POST".equals(method) && StringUtils.hasText(body);
        if (sendsBody) headers.put("Content-Type", String.valueOf(login.get("contentType")));
        HttpExecutionResult response = executeOnce(new HttpExecutionRequest(method, String.valueOf(login.get("url")),
                null, headers, sendsBody ? "raw" : "none", sendsBody ? body : null, 15_000, null, identity, null,
                false), new LoginAttempt());
        if (response.code() != null && response.code().startsWith("RUNTIME_HTTP_EGRESS_")) {
            throw new WorkflowHttpExecutionException(response.code(), "登录地址被 HTTP 出站策略拒绝");
        }
        if (!response.success()) {
            throw new WorkflowHttpExecutionException("RUNTIME_HTTP_LOGIN_FAILED", "登录业务系统换取令牌失败："
                    + (response.statusCode() > 0 ? "登录接口返回 HTTP " + response.statusCode() : "登录接口连不上"));
        }
        rejectWrappedLoginFailure(response.parsedBody());
        String token = extractLoginToken(response.parsedBody(), String.valueOf(login.getOrDefault("tokenPath", "")));
        if (token == null) {
            String said = loginMessage(response.parsedBody());
            throw new WorkflowHttpExecutionException("RUNTIME_HTTP_LOGIN_FAILED", "登录业务系统换取令牌失败："
                    + (said != null ? "登录接口说「" + said + "」" : "登录接口的返回里没有找到令牌，请核对令牌位置"));
        }
        return token;
    }

    /** Rejects HTTP 200 wrapped business failures before looking for a token in login responses. */
    static void rejectWrappedLoginFailure(Object parsedBody) {
        if (!(parsedBody instanceof Map<?, ?> body)) {
            return;
        }
        if (isExplicitFalse(body.get("success")) || isExplicitFalse(body.get("ok"))) {
            String said = loginMessage(body);
            throw new WorkflowHttpExecutionException("RUNTIME_HTTP_LOGIN_FAILED", "登录业务系统换取令牌失败："
                    + (said != null ? "登录接口说「" + said + "」" : "登录接口返回失败"));
        }
        if (body.containsKey("access_token")) {
            return;
        }
        for (String key : List.of("code", "resultCode", "errcode", "status")) {
            Object raw = body.get(key);
            if (raw == null) {
                continue;
            }
            if (!isSuccessCode(raw)) {
                String said = loginMessage(body);
                throw new WorkflowHttpExecutionException("RUNTIME_HTTP_LOGIN_FAILED", "登录业务系统换取令牌失败："
                        + (said != null ? "登录接口说「" + said + "」" : "登录接口返回错误码 " + raw));
            }
        }
    }

    private static boolean isExplicitFalse(Object value) {
        if (value instanceof Boolean b) {
            return !b;
        }
        return value instanceof String s && "false".equalsIgnoreCase(s.trim());
    }

    private static boolean isSuccessCode(Object raw) {
        if (raw instanceof Number n) {
            int v = n.intValue();
            return n.doubleValue() == v && (v == 0 || v == 200);
        }
        if (raw instanceof String s) {
            String trimmed = s.trim().toLowerCase(Locale.ROOT);
            return trimmed.isEmpty() || "0".equals(trimmed) || "200".equals(trimmed)
                    || "ok".equals(trimmed) || "success".equals(trimmed);
        }
        return true;
    }

    /** The token at the configured dotted path, or at the places login APIs most often put it. */
    static String extractLoginToken(Object parsedBody, String tokenPath) {
        List<String> paths = StringUtils.hasText(tokenPath) ? List.of(tokenPath.trim()) : List.of(
                "data.token", "data.accessToken", "data.access_token", "result.token", "result.accessToken",
                "token", "accessToken", "access_token", "data", "result");
        for (String path : paths) {
            Object current = parsedBody;
            for (String part : path.split("\\.")) {
                current = current instanceof Map<?, ?> map ? map.get(part) : null;
            }
            if (current instanceof String text) {
                String token = text.trim();
                String lower = token.toLowerCase(Locale.ROOT);
                if (!token.isEmpty() && token.length() <= 4096
                        && !token.contains("\r") && !token.contains("\n")
                        && !"null".equals(lower) && !"undefined".equals(lower)
                        && !"true".equals(lower) && !"false".equals(lower)) {
                    return token;
                }
            }
        }
        return null;
    }

    private static String loginMessage(Object parsedBody) {
        if (!(parsedBody instanceof Map<?, ?> body)) return null;
        for (String key : List.of("message", "msg", "resultMsg", "errmsg", "errorMessage", "error")) {
            if (body.get(key) instanceof String text && !text.isBlank()) {
                return text.length() > 100 ? text.substring(0, 100) : text;
            }
        }
        return null;
    }

    private record LoginToken(String token, String failure, long expiresAt) {
    }

    private record PinnedPoolKey(String host, String ipAddress) {
    }

    private record PooledPinnedClient(CloseableHttpClient client,
                                      PoolingHttpClientConnectionManager connectionManager,
                                      java.util.concurrent.atomic.AtomicLong lastUsedMs) {
    }

    @PreDestroy
    public void close() {
        for (Map.Entry<PinnedPoolKey, PooledPinnedClient> entry : pinnedPools.entrySet()) {
            if (pinnedPools.remove(entry.getKey(), entry.getValue())) {
                closeQuietly(entry.getValue());
            }
        }
    }

    int pinnedPoolCount() {
        return pinnedPools.size();
    }

    private PooledPinnedClient pooledPinnedClient(URI uri, InetAddress pinnedAddress) {
        String normalizedHost = uri.getHost().trim().toLowerCase(Locale.ROOT);
        PinnedPoolKey key = new PinnedPoolKey(normalizedHost, pinnedAddress.getHostAddress());
        long now = System.currentTimeMillis();
        PooledPinnedClient existing = pinnedPools.get(key);
        if (existing != null) {
            existing.lastUsedMs().set(now);
            return existing;
        }
        PooledPinnedClient created = pinnedPools.computeIfAbsent(key, ignored -> {
            ConnectionConfig connectionConfig = ConnectionConfig.custom()
                    .setConnectTimeout(Timeout.ofMilliseconds(10_000))
                    .setSocketTimeout(Timeout.ofMilliseconds(DEFAULT_TIMEOUT_MS))
                    .setTimeToLive(TimeValue.ofMinutes(2))
                    .setValidateAfterInactivity(TimeValue.ZERO_MILLISECONDS)
                    .build();
            PoolingHttpClientConnectionManager cm = PoolingHttpClientConnectionManagerBuilder.create()
                    .setDnsResolver(new PinnedDnsResolver(normalizedHost, pinnedAddress))
                    .setMaxConnTotal(16)
                    .setMaxConnPerRoute(8)
                    .setDefaultConnectionConfig(connectionConfig)
                    .build();
            CloseableHttpClient client = HttpClients.custom()
                    .setConnectionManager(cm)
                    .disableAutomaticRetries()
                    .disableContentCompression()
                    .disableCookieManagement()
                    .disableRedirectHandling()
                    .build();
            return new PooledPinnedClient(client, cm, new java.util.concurrent.atomic.AtomicLong(now));
        });
        created.lastUsedMs().set(now);
        evictIdlePinnedPoolsIfNeeded(now, key);
        return created;
    }

    private void evictIdlePinnedPoolsIfNeeded(long now, PinnedPoolKey keepKey) {
        if (pinnedPools.size() <= MAX_PINNED_POOLS) {
            return;
        }
        for (Map.Entry<PinnedPoolKey, PooledPinnedClient> entry : pinnedPools.entrySet()) {
            if (entry.getKey().equals(keepKey)) {
                continue;
            }
            if (now - entry.getValue().lastUsedMs().get() > PINNED_POOL_IDLE_MS) {
                if (pinnedPools.remove(entry.getKey(), entry.getValue())) {
                    closeQuietly(entry.getValue());
                }
            }
        }
        if (pinnedPools.size() > MAX_PINNED_POOLS) {
            pinnedPools.entrySet().stream()
                    .filter(e -> !e.getKey().equals(keepKey))
                    .sorted(java.util.Comparator.comparingLong(e -> e.getValue().lastUsedMs().get()))
                    .limit(Math.max(1, pinnedPools.size() - MAX_PINNED_POOLS))
                    .toList()
                    .forEach(entry -> {
                        if (pinnedPools.remove(entry.getKey(), entry.getValue())) {
                            closeQuietly(entry.getValue());
                        }
                    });
        }
    }

    private static void closeQuietly(PooledPinnedClient pooled) {
        if (pooled == null) {
            return;
        }
        try {
            pooled.client().close(CloseMode.GRACEFUL);
        } catch (Exception ignored) {
            // graceful shutdown best-effort
        }
    }

    private ResolvedTarget resolveAndValidate(String rawUri, boolean redirect, String projectCode) {
        // Single DNS resolution per hop: egress validation returns the pinned address set.
        WorkflowHttpEgressPolicy.ResolvedHost resolved = redirect
                ? egressPolicy.validateRedirectTarget(rawUri, projectCode)
                : egressPolicy.validateUri(rawUri, projectCode);
        return new ResolvedTarget(resolved.uri(), resolved.primaryAddress());
    }

    private PinnedHttpResponse executePinnedRequest(ResolvedTarget target,
                                                    String method,
                                                    Map<String, String> headers,
                                                    byte[] bodyBytes,
                                                    int timeoutMs) throws Exception {
        URI uri = target.uri();
        Timeout timeout = Timeout.ofMilliseconds(timeoutMs);
        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectionRequestTimeout(timeout)
                .setResponseTimeout(timeout)
                .build();
        PooledPinnedClient pooled = pooledPinnedClient(uri, target.address());
        HttpUriRequestBase outbound = new HttpUriRequestBase(method, uri);
        outbound.setConfig(requestConfig);
        headers.forEach(outbound::setHeader);
        if (bodyBytes != null && bodyBytes.length > 0
                && !"GET".equals(method) && !"HEAD".equals(method)) {
            outbound.setEntity(new ByteArrayEntity(bodyBytes, null));
        }
        return pooled.client().execute(outbound, response -> {
            int status = response.getCode();
            Header locationHeader = response.getFirstHeader("Location");
            String location = locationHeader == null ? null : locationHeader.getValue();
            Map<String, List<String>> responseHeaders = new LinkedHashMap<>();
            for (Header header : response.getHeaders()) {
                responseHeaders.computeIfAbsent(header.getName(), ignored -> new ArrayList<>())
                        .add(header.getValue());
            }
            HttpEntity entity = response.getEntity();
            String contentType = entity == null ? null : entity.getContentType();
            byte[] responseBody = entity == null ? new byte[0] : readBounded(entity.getContent());
            return new PinnedHttpResponse(status, responseHeaders, responseBody, contentType, location);
        });
    }

    private String appendQuery(String url, Map<String, String> queryParams) {
        if (!StringUtils.hasText(url)) {
            throw new WorkflowHttpExecutionException("RUNTIME_HTTP_URL_REQUIRED", "HTTP URL is required");
        }
        if (queryParams == null || queryParams.isEmpty()) {
            return url.trim();
        }
        try {
            URI uri = URI.create(url.trim());
            Map<String, String> merged = new LinkedHashMap<>();
            if (StringUtils.hasText(uri.getRawQuery())) {
                for (String pair : uri.getRawQuery().split("&")) {
                    if (!StringUtils.hasText(pair)) {
                        continue;
                    }
                    int idx = pair.indexOf('=');
                    String key = idx >= 0 ? pair.substring(0, idx) : pair;
                    String value = idx >= 0 ? pair.substring(idx + 1) : "";
                    merged.put(decode(key), decode(value));
                }
            }
            // Explicit / credential params overwrite duplicates deterministically.
            merged.putAll(queryParams);
            StringBuilder query = new StringBuilder();
            for (Map.Entry<String, String> entry : merged.entrySet()) {
                if (!StringUtils.hasText(entry.getKey())) {
                    continue;
                }
                if (!query.isEmpty()) {
                    query.append('&');
                }
                query.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8));
                query.append('=');
                query.append(URLEncoder.encode(entry.getValue() == null ? "" : entry.getValue(), StandardCharsets.UTF_8));
            }
            String path = uri.getRawPath() == null ? "" : uri.getRawPath();
            // The query is already percent-encoded; the multi-argument URI constructor would encode '%' again.
            String fragment = uri.getRawFragment() == null ? "" : "#" + uri.getRawFragment();
            return URI.create(uri.getScheme() + "://" + uri.getRawAuthority() + path + "?" + query + fragment).toString();
        } catch (WorkflowHttpExecutionException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new WorkflowHttpExecutionException("RUNTIME_HTTP_URL_INVALID", "HTTP URL is invalid");
        }
    }

    private record EncodedBody(byte[] bytes, String contentType, boolean forceContentType) {
    }

    private EncodedBody encodeBody(String bodyType, String body) {
        String type = bodyType == null ? "none" : bodyType.trim().toLowerCase(Locale.ROOT);
        if ("none".equals(type) || body == null) {
            return null;
        }
        return switch (type) {
            case "json" -> new EncodedBody(body.getBytes(StandardCharsets.UTF_8), "application/json; charset=UTF-8", false);
            case "text" -> new EncodedBody(body.getBytes(StandardCharsets.UTF_8), "text/plain; charset=UTF-8", false);
            case "form-urlencoded", "x-www-form-urlencoded" -> encodeUrlEncodedBody(body);
            case "form-data", "multipart", "multipart/form-data" -> encodeMultipartBody(body);
            default -> new EncodedBody(body.getBytes(StandardCharsets.UTF_8), null, false);
        };
    }

    private EncodedBody encodeUrlEncodedBody(String body) {
        String trimmed = body.trim();
        if (trimmed.isEmpty()) {
            return new EncodedBody(new byte[0], "application/x-www-form-urlencoded; charset=UTF-8", false);
        }
        Map<String, Object> fields = parseFormFields(trimmed);
        if (fields == null) {
            // Treat as pre-encoded query string, e.g. a=1&b=2
            return new EncodedBody(trimmed.getBytes(StandardCharsets.UTF_8),
                    "application/x-www-form-urlencoded; charset=UTF-8", false);
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Object> entry : fields.entrySet()) {
            if (!StringUtils.hasText(entry.getKey())) continue;
            if (!sb.isEmpty()) sb.append('&');
            sb.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8));
            sb.append('=');
            String val = entry.getValue() == null ? "" : String.valueOf(entry.getValue());
            sb.append(URLEncoder.encode(val, StandardCharsets.UTF_8));
        }
        return new EncodedBody(sb.toString().getBytes(StandardCharsets.UTF_8),
                "application/x-www-form-urlencoded; charset=UTF-8", false);
    }

    private EncodedBody encodeMultipartBody(String body) {
        Map<String, Object> fields = parseFormFields(body == null ? "" : body.trim());
        if (fields == null) {
            throw new WorkflowHttpExecutionException(
                    "RUNTIME_HTTP_MULTIPART_INVALID",
                    "form-data body must be a JSON object or key=value lines");
        }
        String boundary = "----ReachAiFormBoundary" + java.util.UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            for (Map.Entry<String, Object> entry : fields.entrySet()) {
                String name = sanitizeMultipartToken(entry.getKey());
                if (!StringUtils.hasText(name)) continue;
                Object val = entry.getValue();
                MultipartFilePart filePart = tryExtractFilePart(val);
                writeBoundedMultipart(out, ("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
                if (filePart != null) {
                    String safeFile = sanitizeMultipartToken(filePart.fileName());
                    String rawMime = filePart.contentType();
                    if (rawMime != null && (rawMime.contains("\r") || rawMime.contains("\n"))) {
                        throw new WorkflowHttpExecutionException(
                                "RUNTIME_HTTP_MULTIPART_INVALID",
                                "Multipart part Content-Type must not contain CRLF");
                    }
                    String mime = StringUtils.hasText(rawMime)
                            ? sanitizeMultipartToken(rawMime) : "application/octet-stream";
                    writeBoundedMultipart(out,
                            ("Content-Disposition: form-data; name=\"" + name + "\"; filename=\"" + safeFile + "\"\r\n")
                                    .getBytes(StandardCharsets.UTF_8));
                    writeBoundedMultipart(out, ("Content-Type: " + mime + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                    writeBoundedMultipart(out, filePart.bytes());
                    writeBoundedMultipart(out, "\r\n".getBytes(StandardCharsets.UTF_8));
                } else {
                    String textVal = val == null ? ""
                            : (val instanceof String s ? s : objectMapper.writeValueAsString(val));
                    writeBoundedMultipart(out, ("Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n")
                            .getBytes(StandardCharsets.UTF_8));
                    writeBoundedMultipart(out, textVal.getBytes(StandardCharsets.UTF_8));
                    writeBoundedMultipart(out, "\r\n".getBytes(StandardCharsets.UTF_8));
                }
            }
            writeBoundedMultipart(out, ("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        } catch (WorkflowHttpExecutionException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new WorkflowHttpExecutionException("RUNTIME_HTTP_MULTIPART_FAILED", "Failed to build multipart body");
        }
        return new EncodedBody(out.toByteArray(), "multipart/form-data; boundary=" + boundary, true);
    }

    private static void writeBoundedMultipart(ByteArrayOutputStream out, byte[] chunk) throws IOException {
        if (chunk == null || chunk.length == 0) {
            return;
        }
        if ((long) out.size() + chunk.length > MAX_MULTIPART_BODY_BYTES) {
            throw new WorkflowHttpExecutionException(
                    "RUNTIME_HTTP_MULTIPART_TOO_LARGE",
                    "Multipart request body exceeds " + MAX_MULTIPART_BODY_BYTES + " bytes limit");
        }
        out.write(chunk);
    }

    private record MultipartFilePart(String fileName, String contentType, byte[] bytes) {
    }

    private MultipartFilePart tryExtractFilePart(Object raw) {
        if (raw instanceof String s) {
            return parseDataUriFilePart(s.trim(), "upload.bin");
        }
        if (raw instanceof Map<?, ?> map) {
            Object dataUriVal = map.get("dataUri");
            if (dataUriVal instanceof String s && s.trim().toLowerCase(Locale.ROOT).startsWith("data:")) {
                String name = firstTextFromRaw(map, "fileName", "filename", "name");
                String overrideMime = firstTextFromRaw(map, "contentType", "mimeType", "mime_type");
                MultipartFilePart parsed = parseDataUriFilePart(s.trim(), name == null ? "upload.bin" : name);
                if (parsed != null) {
                    return overrideMime != null
                            ? new MultipartFilePart(parsed.fileName(), overrideMime, parsed.bytes())
                            : parsed;
                }
            }
            Object base64Val = map.get("base64") != null ? map.get("base64") : map.get("data");
            if (base64Val instanceof String b64 && StringUtils.hasText(b64)) {
                String trimmed = b64.trim();
                String name = firstTextFromRaw(map, "fileName", "filename", "name");
                MultipartFilePart uriPart = parseDataUriFilePart(trimmed, name == null ? "upload.bin" : name);
                if (uriPart != null) return uriPart;
                String mime = firstTextFromRaw(map, "contentType", "mimeType", "mime_type");
                String compact = trimmed.replaceAll("\\s+", "");
                long maxBase64 = ((long) MAX_MULTIPART_BODY_BYTES / 3L + 2L) * 4L;
                if (compact.length() > maxBase64) {
                    throw new WorkflowHttpExecutionException(
                            "RUNTIME_HTTP_MULTIPART_TOO_LARGE",
                            "Multipart request body exceeds " + MAX_MULTIPART_BODY_BYTES + " bytes limit");
                }
                try {
                    byte[] decoded = java.util.Base64.getDecoder().decode(compact);
                    if (decoded.length > MAX_MULTIPART_BODY_BYTES) {
                        throw new WorkflowHttpExecutionException(
                                "RUNTIME_HTTP_MULTIPART_TOO_LARGE",
                                "Multipart request body exceeds " + MAX_MULTIPART_BODY_BYTES + " bytes limit");
                    }
                    return new MultipartFilePart(name == null ? "upload.bin" : name,
                            mime == null ? "application/octet-stream" : mime, decoded);
                } catch (IllegalArgumentException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static MultipartFilePart parseDataUriFilePart(String raw, String defaultFileName) {
        if (raw == null || !raw.regionMatches(true, 0, "data:", 0, 5)) {
            return null;
        }
        int comma = raw.indexOf(',');
        if (comma < 0) return null;
        String meta = raw.substring(5, comma);
        if (!meta.toLowerCase(Locale.ROOT).contains(";base64")) return null;
        String mime = meta.split(";")[0].trim();
        if (!StringUtils.hasText(mime)) mime = "application/octet-stream";
        String payload = raw.substring(comma + 1).replaceAll("\\s+", "");
        long maxBase64 = ((long) MAX_MULTIPART_BODY_BYTES / 3L + 2L) * 4L;
        if (payload.length() > maxBase64) {
            throw new WorkflowHttpExecutionException(
                    "RUNTIME_HTTP_MULTIPART_TOO_LARGE",
                    "Multipart request body exceeds " + MAX_MULTIPART_BODY_BYTES + " bytes limit");
        }
        try {
            byte[] decoded = java.util.Base64.getDecoder().decode(payload);
            if (decoded.length > MAX_MULTIPART_BODY_BYTES) {
                throw new WorkflowHttpExecutionException(
                        "RUNTIME_HTTP_MULTIPART_TOO_LARGE",
                        "Multipart request body exceeds " + MAX_MULTIPART_BODY_BYTES + " bytes limit");
            }
            return new MultipartFilePart(defaultFileName, mime, decoded);
        } catch (IllegalArgumentException ex) {
            throw new WorkflowHttpExecutionException("RUNTIME_HTTP_MULTIPART_INVALID", "Invalid base64 data URI in form-data");
        }
    }

    private Map<String, Object> parseFormFields(String trimmed) {
        if (!StringUtils.hasText(trimmed)) {
            return new LinkedHashMap<>();
        }
        if (trimmed.startsWith("{")) {
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> parsed = objectMapper.readValue(trimmed, LinkedHashMap.class);
                return parsed;
            } catch (Exception ignored) {
                return null;
            }
        }
        if (!trimmed.contains("\n") && trimmed.contains("&") && trimmed.contains("=")) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        for (String line : trimmed.split("\\r?\\n")) {
            String row = line.trim();
            if (row.isEmpty()) continue;
            int idx = row.indexOf('=');
            if (idx <= 0) return null;
            String k = row.substring(0, idx).trim();
            String v = row.substring(idx + 1).trim();
            if (StringUtils.hasText(k)) map.put(k, v);
        }
        return map;
    }

    private static void applyDefaultContentType(Map<String, String> headers, String contentType, boolean force) {
        String existingKey = null;
        for (String key : headers.keySet()) {
            if ("content-type".equalsIgnoreCase(key)) {
                existingKey = key;
                break;
            }
        }
        if (existingKey == null) {
            headers.put("Content-Type", contentType);
        } else if (force) {
            headers.remove(existingKey);
            headers.put("Content-Type", contentType);
        }
    }

    private static String sanitizeMultipartToken(String raw) {
        if (raw == null) return "";
        return raw.replace("\r", "").replace("\n", "").replace("\"", "_").trim();
    }

    private static String firstTextFromRaw(Map<?, ?> map, String... keys) {
        for (String key : keys) {
            Object value = map.get(key);
            if (value != null && StringUtils.hasText(String.valueOf(value))) {
                return String.valueOf(value).trim();
            }
        }
        return null;
    }

    static boolean isBinaryContentType(String contentType) {
        if (!StringUtils.hasText(contentType)) return false;
        String mime = stripContentTypeParams(contentType).toLowerCase(Locale.ROOT);
        if (mime.startsWith("image/") || mime.startsWith("audio/") || mime.startsWith("video/") || mime.startsWith("font/")) {
            return true;
        }
        return mime.equals("application/pdf")
                || mime.equals("application/octet-stream")
                || mime.equals("application/zip")
                || mime.equals("application/gzip")
                || mime.equals("application/msword")
                || mime.startsWith("application/vnd.");
    }

    private static String stripContentTypeParams(String contentType) {
        if (!StringUtils.hasText(contentType)) return "application/octet-stream";
        int semi = contentType.indexOf(';');
        String mime = (semi >= 0 ? contentType.substring(0, semi) : contentType).trim();
        return StringUtils.hasText(mime) ? mime : "application/octet-stream";
    }

    private byte[] readBounded(InputStream inputStream) throws IOException {
        if (inputStream == null) {
            return new byte[0];
        }
        try (InputStream in = inputStream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = in.read(buffer)) >= 0) {
                total += read;
                if (total > MAX_RESPONSE_BYTES) {
                    throw new WorkflowHttpExecutionException(
                            "RUNTIME_HTTP_RESPONSE_TOO_LARGE",
                            "HTTP response exceeded max size of " + MAX_RESPONSE_BYTES + " bytes");
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private Object tryParseJson(String contentType, String body) {
        if (!StringUtils.hasText(body)) {
            return null;
        }
        String type = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        boolean looksJson = type.contains("json") || body.trim().startsWith("{") || body.trim().startsWith("[");
        if (!looksJson) {
            return null;
        }
        try {
            return objectMapper.readValue(body, Object.class);
        } catch (Exception ex) {
            return null;
        }
    }

    private Map<String, List<String>> redactHeaders(Map<String, List<String>> headers, Set<String> sensitive) {
        Map<String, List<String>> redacted = new LinkedHashMap<>();
        if (headers == null) {
            return redacted;
        }
        headers.forEach((key, values) -> {
            if (key == null) {
                return;
            }
            String lower = key.toLowerCase(Locale.ROOT);
            if (sensitive.contains(lower)) {
                redacted.put(key, List.of("***"));
            } else {
                redacted.put(key, values == null ? List.of() : new ArrayList<>(values));
            }
        });
        return redacted;
    }

    private Map<String, String> stripCredentialHeaders(Map<String, String> headers, Set<String> sensitive) {
        Map<String, String> out = new LinkedHashMap<>();
        headers.forEach((key, value) -> {
            if (key != null && !sensitive.contains(key.toLowerCase(Locale.ROOT))) {
                out.put(key, value);
            }
        });
        return out;
    }

    private HttpExecutionResult failure(String code, String message, long started, String url, boolean retryable) {
        return failure(code, message, started, url, retryable, null);
    }

    private HttpExecutionResult failure(String code, String message, long started, String url,
                                        boolean retryable, String exceptionClass) {
        return new HttpExecutionResult(
                false,
                code,
                0,
                Map.of(),
                message,
                null,
                null,
                System.currentTimeMillis() - started,
                0,
                0,
                safeUrlSummary(url),
                retryable,
                exceptionClass);
    }

    /** Only fixed transport facts may cross into Console RunOps; never copy exception text or URL. */
    public static String safeTransportFailureSummary(HttpExecutionResult response) {
        if (response == null || response.statusCode() != 0
                || response.code() == null || response.transportExceptionClass() == null
                || !TRANSPORT_FAILURE_CODES.contains(response.code())
                || !TRANSPORT_EXCEPTION_CLASSES.contains(response.transportExceptionClass())) {
            return null;
        }
        return "[transport:code=" + response.code() + ";exceptionClass=" + response.transportExceptionClass()
                + ";elapsedMs=" + Math.min(Integer.MAX_VALUE, Math.max(0, response.durationMs())) + "]";
    }

    private static String transportExceptionClass(Exception exception) {
        String name = exception.getClass().getSimpleName();
        if (TRANSPORT_EXCEPTION_CLASSES.contains(name)) return name;
        if (exception instanceof javax.net.ssl.SSLException) return "SSLException";
        if (exception instanceof java.net.SocketTimeoutException) return "SocketTimeoutException";
        if (exception instanceof java.net.ConnectException) return "ConnectException";
        if (exception instanceof IOException) return "IOException";
        if (exception instanceof RuntimeException) return "RuntimeException";
        return "Exception";
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static boolean sameOrigin(URI left, URI right) {
        if (left == null || right == null) {
            return false;
        }
        String leftScheme = left.getScheme() == null ? "" : left.getScheme().toLowerCase(Locale.ROOT);
        String rightScheme = right.getScheme() == null ? "" : right.getScheme().toLowerCase(Locale.ROOT);
        String leftHost = left.getHost() == null ? "" : left.getHost().toLowerCase(Locale.ROOT);
        String rightHost = right.getHost() == null ? "" : right.getHost().toLowerCase(Locale.ROOT);
        return leftScheme.equals(rightScheme)
                && leftHost.equals(rightHost)
                && effectivePort(left) == effectivePort(right);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() > 0) {
            return uri.getPort();
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        return "https".equals(scheme) ? 443 : 80;
    }

    static boolean isHttpsToHttpDowngrade(URI from, URI to) {
        String fromScheme = from.getScheme() == null ? "" : from.getScheme().toLowerCase(Locale.ROOT);
        String toScheme = to.getScheme() == null ? "" : to.getScheme().toLowerCase(Locale.ROOT);
        return "https".equals(fromScheme) && "http".equals(toScheme);
    }

    private static boolean isRetryableFailureCode(String code) {
        if (!StringUtils.hasText(code)) {
            return false;
        }
        return "RUNTIME_HTTP_TIMEOUT".equals(code)
                || "RUNTIME_HTTP_CONNECT_FAILED".equals(code)
                || code.startsWith("RUNTIME_HTTP_STATUS_5")
                || "RUNTIME_HTTP_STATUS_408".equals(code)
                || "RUNTIME_HTTP_STATUS_429".equals(code);
    }

    private static int clampTimeout(Integer timeoutMs) {
        int value = timeoutMs == null ? DEFAULT_TIMEOUT_MS : timeoutMs;
        return Math.max(MIN_TIMEOUT_MS, Math.min(MAX_TIMEOUT_MS, value));
    }

    private static String normalizeMethod(String method) {
        String value = StringUtils.hasText(method) ? method.trim().toUpperCase(Locale.ROOT) : "GET";
        return switch (value) {
            case "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS" -> value;
            default -> throw new WorkflowHttpExecutionException(
                    "RUNTIME_HTTP_METHOD_UNSUPPORTED",
                    "Unsupported HTTP method: " + value);
        };
    }

    private static String firstText(Map<String, Object> secret, String... keys) {
        for (String key : keys) {
            Object value = secret.get(key);
            if (value != null && StringUtils.hasText(String.valueOf(value))) {
                return String.valueOf(value).trim();
            }
        }
        return null;
    }

    private static void rejectCrLf(String value, String field) {
        if (value != null && (value.contains("\r") || value.contains("\n"))) {
            throw new WorkflowHttpExecutionException(
                    "RUNTIME_HTTP_HEADER_INVALID",
                    "HTTP " + field + " must not contain CRLF");
        }
    }

    private static void rejectProtectedHeader(String name) {
        if (name != null && PROTECTED_HEADERS.contains(name.trim().toLowerCase(Locale.ROOT))) {
            throw new WorkflowHttpExecutionException(
                    "RUNTIME_HTTP_HEADER_PROTECTED",
                    "HTTP header is protected and cannot be set by node config: " + name.trim());
        }
    }

    private static String decode(String value) {
        try {
            return java.net.URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            return value;
        }
    }

    private static String safeUrlSummary(String url) {
        if (!StringUtils.hasText(url)) {
            return "";
        }
        try {
            URI uri = URI.create(url);
            String path = uri.getPath() == null ? "" : uri.getPath();
            return uri.getScheme() + "://" + uri.getHost()
                    + (uri.getPort() > 0 ? ":" + uri.getPort() : "")
                    + path;
        } catch (Exception ex) {
            return "[redacted-url]";
        }
    }

    public record HttpExecutionRequest(
            String method,
            String url,
            Map<String, String> queryParams,
            Map<String, String> headers,
            String bodyType,
            String body,
            Integer timeoutMs,
            String credentialRef,
            WorkflowExecutionIdentity identity,
            String expectedCredentialRevision,
            boolean followRedirects,
            boolean employeeTokenRequired
    ) {
        public HttpExecutionRequest(String method, String url, Map<String, String> queryParams,
                                    Map<String, String> headers, String bodyType, String body,
                                    Integer timeoutMs, String credentialRef, WorkflowExecutionIdentity identity,
                                    String expectedCredentialRevision, boolean followRedirects) {
            this(method, url, queryParams, headers, bodyType, body, timeoutMs, credentialRef, identity,
                    expectedCredentialRevision, followRedirects, false);
        }

        public HttpExecutionRequest(String method, String url, Map<String, String> queryParams,
                                    Map<String, String> headers, String bodyType, String body,
                                    Integer timeoutMs, String credentialRef, WorkflowExecutionIdentity identity,
                                    String expectedCredentialRevision) {
            this(method, url, queryParams, headers, bodyType, body, timeoutMs, credentialRef, identity,
                    expectedCredentialRevision, true);
        }
        public HttpExecutionRequest(String method, String url, Map<String, String> queryParams,
                                    Map<String, String> headers, String bodyType, String body,
                                    Integer timeoutMs, String credentialRef, WorkflowExecutionIdentity identity) {
            this(method, url, queryParams, headers, bodyType, body, timeoutMs, credentialRef, identity, null);
        }
    }

    public record HttpExecutionResult(
            boolean success,
            String code,
            int statusCode,
            Map<String, List<String>> headers,
            String body,
            Object parsedBody,
            String contentType,
            long durationMs,
            int bodyBytes,
            int redirectCount,
            String urlSummary,
            boolean retryableFailure,
            String transportExceptionClass,
            boolean binary,
            String base64,
            String dataUri
    ) {
        public HttpExecutionResult(boolean success, String code, int statusCode,
                                   Map<String, List<String>> headers, String body, Object parsedBody,
                                   String contentType, long durationMs, int bodyBytes, int redirectCount,
                                   String urlSummary, boolean retryableFailure, String transportExceptionClass) {
            this(success, code, statusCode, headers, body, parsedBody, contentType, durationMs,
                    bodyBytes, redirectCount, urlSummary, retryableFailure, transportExceptionClass,
                    false, null, null);
        }

        public HttpExecutionResult(boolean success, String code, int statusCode,
                                   Map<String, List<String>> headers, String body, Object parsedBody,
                                   String contentType, long durationMs, int bodyBytes, int redirectCount,
                                   String urlSummary, boolean retryableFailure) {
            this(success, code, statusCode, headers, body, parsedBody, contentType, durationMs,
                    bodyBytes, redirectCount, urlSummary, retryableFailure, null, false, null, null);
        }

        public HttpExecutionResult(boolean success,
                                   String code,
                                   int statusCode,
                                   Map<String, List<String>> headers,
                                   String body,
                                   Object parsedBody,
                                   String contentType,
                                   long durationMs,
                                   int bodyBytes,
                                   int redirectCount,
                                   String urlSummary) {
            this(success, code, statusCode, headers, body, parsedBody, contentType,
                    durationMs, bodyBytes, redirectCount, urlSummary, false, null, false, null, null);
        }

        public Map<String, Object> structuredOutput() {
            Map<String, Object> output = new LinkedHashMap<>();
            output.put("statusCode", statusCode);
            output.put("headers", headers);
            output.put("body", body);
            if (parsedBody != null) {
                output.put("parsedBody", parsedBody);
            }
            if (binary) {
                output.put("isBinary", true);
                output.put("mimeType", stripContentTypeParams(contentType));
                if (base64 != null) output.put("base64", base64);
                if (dataUri != null) output.put("dataUri", dataUri);
            }
            output.put("contentType", contentType);
            output.put("durationMs", durationMs);
            output.put("bodyBytes", bodyBytes);
            output.put("redirectCount", redirectCount);
            output.put("url", urlSummary);
            return output;
        }

        public Map<String, Object> traceSummary() {
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("statusCode", statusCode);
            summary.put("durationMs", durationMs);
            summary.put("bodyBytes", bodyBytes);
            summary.put("redirectCount", redirectCount);
            summary.put("url", urlSummary);
            summary.put("contentType", contentType);
            // Never persist response body into Trace summary.
            return summary;
        }
    }

    public static class WorkflowHttpExecutionException extends RuntimeException {
        private final String code;

        public WorkflowHttpExecutionException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    private record CredentialInjection(boolean credentialed, Set<String> sensitiveHeaderNames) {
        static CredentialInjection none() {
            return new CredentialInjection(false, new LinkedHashSet<>(Set.of(
                    "authorization", "proxy-authorization", "cookie", "set-cookie", "x-api-key", "api-key")));
        }
    }

    private record ResolvedTarget(URI uri, InetAddress address) {
    }

    private record PinnedHttpResponse(int status,
                                      Map<String, List<String>> headers,
                                      byte[] body,
                                      String contentType,
                                      String location) {
    }

    /** Resolves the request host only to the address already approved by the egress policy. */
    static final class PinnedDnsResolver implements DnsResolver {
        private final String hostname;
        private final InetAddress address;

        PinnedDnsResolver(String hostname, InetAddress address) {
            this.hostname = hostname;
            this.address = address;
        }

        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            if (!StringUtils.hasText(host) || !hostname.equalsIgnoreCase(host.trim())) {
                throw new UnknownHostException("Host is outside the policy-approved DNS pin");
            }
            return new InetAddress[]{address};
        }

        @Override
        public String resolveCanonicalHostname(String host) throws UnknownHostException {
            resolve(host);
            return hostname;
        }
    }
}
