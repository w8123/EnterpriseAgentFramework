package com.enterprise.ai.control.platform.sso;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.control.identity.BusinessUserSyncService;
import com.enterprise.ai.control.identity.BusinessUserSyncService.SyncedBusinessUser;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformExternalLoginService;
import com.enterprise.ai.control.identity.sso.BusinessSsoProvider;
import com.enterprise.ai.control.identity.sso.BusinessSsoProviderStore;
import com.enterprise.ai.control.identity.sso.BusinessSsoSecretCipher;
import com.enterprise.ai.control.internalauth.ControlInternalAuthNonceStore;
import com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier;
import com.enterprise.ai.control.platform.EmployeePortalSessionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Security boundary regression suite for employee own business tokens
 * ({@code control_employee_business_token}, {@link EmployeeBusinessTokens},
 * {@link InternalEmployeeBusinessTokenController}, and Runtime-to-Control dispatch contract):
 * <ul>
 *   <li>Immediate cross-replica token revocation upon downstream HTTP 401 under PREFERRED / REQUIRED modes;</li>
 *   <li>Fail-closed write protection (never downgrading writes to shared project credentials when missing, expired,
 *       tampered, or revoked by 401);</li>
 *   <li>Strict same-origin {@code scheme://host:port} &amp; {@code BEARER}/{@code API_KEY_HEADER}-only enforcement
 *       preventing token exfiltration to third-party hosts, non-origin ports/schemes, or URL query parameters.</li>
 * </ul>
 */
class EmployeeBusinessTokenSecurityRegressionTest {

    private static final String INTERNAL_SECRET = "0123456789abcdef0123456789abcdef";
    private static final String SHARED_PROJECT_TOKEN = "shared-project-credential-secret";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient outboundHttp = HttpClient.newHttpClient();
    private final BusinessSsoSecretCipher cipher = new BusinessSsoSecretCipher("", INTERNAL_SECRET);
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-13T03:00:00Z"));
    private final AtomicInteger nonceSeq = new AtomicInteger(0);

    private SqlSession sqlSession;
    private JdbcTemplate jdbc;
    private EmployeeBusinessTokenMapper tokenMapper;
    private BusinessSsoProviderStore providerStore;
    private InMemoryReplayNonceStore sharedNonceStore;
    private EmployeeBusinessTokens replicaA;
    private EmployeeBusinessTokens replicaB;
    private InternalEmployeeBusinessTokenController controllerA;
    private InternalEmployeeBusinessTokenController controllerB;
    private BusinessSsoHttp ssoHttp;
    private BusinessUserSyncService userSync;
    private BusinessSsoService ssoServiceA;

    private HttpServer businessServer;
    private HttpServer thirdPartyServer;

    @BeforeEach
    void setUp() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:emp_biz_token_sec_" + UUID.randomUUID()
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
                CREATE TABLE control_employee_business_token (
                    token_key        VARCHAR(64)  NOT NULL PRIMARY KEY,
                    tenant_id        VARCHAR(96)  NOT NULL DEFAULT 'default',
                    project_code     VARCHAR(64)  NOT NULL,
                    external_user_id VARCHAR(128) NOT NULL,
                    provider_code    VARCHAR(64)  NOT NULL,
                    token_ciphertext TEXT         NOT NULL,
                    expires_at       TIMESTAMP    NOT NULL,
                    updated_at       TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
                )
                """);

        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(EmployeeBusinessTokenMapper.class);
        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setConfiguration(configuration);
        sqlSession = factoryBean.getObject().openSession(true);
        tokenMapper = sqlSession.getMapper(EmployeeBusinessTokenMapper.class);

        providerStore = mock(BusinessSsoProviderStore.class);
        sharedNonceStore = new InMemoryReplayNonceStore();

        replicaA = new EmployeeBusinessTokens(providerStore, clock, tokenMapper, cipher);
        replicaA.setJdbcTemplate(jdbc);
        replicaB = new EmployeeBusinessTokens(providerStore, clock, tokenMapper, cipher);
        replicaB.setJdbcTemplate(jdbc);

        controllerA = new InternalEmployeeBusinessTokenController(
                replicaA, newVerifier(sharedNonceStore), objectMapper);
        controllerB = new InternalEmployeeBusinessTokenController(
                replicaB, newVerifier(sharedNonceStore), objectMapper);

        ssoHttp = mock(BusinessSsoHttp.class);
        userSync = mock(BusinessUserSyncService.class);
        PlatformExternalLoginService consoleLogins = mock(PlatformExternalLoginService.class);
        when(consoleLogins.signInBoundAccount(anyString(), anyString(), any(), anyMap())).thenReturn(Optional.empty());
        ssoServiceA = new BusinessSsoService(
                providerStore,
                cipher,
                ssoHttp,
                userSync,
                new EmployeePortalSessionService(),
                consoleLogins,
                mock(PlatformAuthAuditService.class),
                replicaA,
                clock);
    }

    @AfterEach
    void tearDown() {
        if (businessServer != null) {
            businessServer.stop(0);
        }
        if (thirdPartyServer != null) {
            thirdPartyServer.stop(0);
        }
        if (sqlSession != null) {
            sqlSession.close();
        }
    }

    @Test
    void downstreamHttp401ImmediatelyRevokesStoredEmployeeTokenAcrossReplicasInPreferredAndRequiredModes() throws Exception {
        List<CapturedRequest> downstreamCalls = new CopyOnWriteArrayList<>();
        Set<String> rejectedTokens = ConcurrentHashMap.newKeySet();
        rejectedTokens.add("emp-token-preferred-stale");
        rejectedTokens.add("emp-token-required-stale");

        businessServer = startServer("/api/orders", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            downstreamCalls.add(new CapturedRequest(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().toString(),
                    auth,
                    exchange.getRequestHeaders().getFirst("X-Api-Key")));
            String bearer = auth != null && auth.startsWith("Bearer ") ? auth.substring("Bearer ".length()) : "";
            if (rejectedTokens.contains(bearer)) {
                writeJson(exchange, 401, "{\"code\":401,\"msg\":\"token expired\"}");
            } else {
                writeJson(exchange, 200, "{\"code\":0,\"data\":[\"order-1\"]}");
            }
        });
        String businessLoginUrl = serverUrl(businessServer, "/sso/login");
        String businessApiUrl = serverUrl(businessServer, "/api/orders");

        for (String mode : List.of(
                BusinessSsoProvider.EMPLOYEE_TOKEN_PREFERRED,
                BusinessSsoProvider.EMPLOYEE_TOKEN_REQUIRED)) {
            downstreamCalls.clear();
            String staleToken = BusinessSsoProvider.EMPLOYEE_TOKEN_REQUIRED.equals(mode)
                    ? "emp-token-required-stale"
                    : "emp-token-preferred-stale";
            BusinessSsoProvider erpProvider = passwordProvider("erp-sso", "yudao-erp", businessLoginUrl, null, mode);
            configureProviders(erpProvider);

            signInEmployeeViaPassword("erp-sso", "yudao-erp", "emp-101", staleToken);

            assertThat(countPersistedTokens()).isEqualTo(1);
            String storedCiphertext = jdbc.queryForObject(
                    "SELECT token_ciphertext FROM control_employee_business_token", String.class);
            assertThat(storedCiphertext)
                    .startsWith(BusinessSsoSecretCipher.PREFIX)
                    .doesNotContain(staleToken);

            // Replica B resolves decrypted token via HMAC-authenticated internal endpoint with Cache-Control: no-store
            ResponseEntity<EmployeeBusinessTokens.Resolution> pre401Response = invokeResolve(
                    controllerB, "tenant-alpha", "yudao-erp", "emp-101");
            assertThat(pre401Response.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(pre401Response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).contains("no-store");
            EmployeeBusinessTokens.Resolution pre401 = pre401Response.getBody();
            assertThat(pre401).isNotNull();
            assertThat(pre401.mode()).isEqualTo(mode);
            assertThat(pre401.token()).isEqualTo(staleToken);
            assertThat(pre401.toString()).doesNotContain(staleToken);
            assertThat(pre401.origins()).containsExactly(serverOrigin(businessServer));

            // Dispatch GET against downstream business system -> receives HTTP 401 -> immediately calls Control /expired
            DispatchOutcome outcome = executeProtocolAccurateCall(
                    controllerA, "GET", businessApiUrl, "BEARER", "tenant-alpha", "yudao-erp", "emp-101");

            // Token row must be immediately purged from H2 and invisible on BOTH Control replicas
            assertThat(countPersistedTokens()).isZero();
            EmployeeBusinessTokens.Resolution afterOnA = invokeResolve(
                    controllerA, "tenant-alpha", "yudao-erp", "emp-101").getBody();
            EmployeeBusinessTokens.Resolution afterOnB = invokeResolve(
                    controllerB, "tenant-alpha", "yudao-erp", "emp-101").getBody();
            assertThat(afterOnA).isNotNull();
            assertThat(afterOnB).isNotNull();
            assertThat(afterOnA.mode()).isEqualTo(mode);
            assertThat(afterOnA.token()).isNull();
            assertThat(afterOnB.mode()).isEqualTo(mode);
            assertThat(afterOnB.token()).isNull();

            if (BusinessSsoProvider.EMPLOYEE_TOKEN_PREFERRED.equals(mode)) {
                // Safe read (GET) under PREFERRED revokes on 401 first, then falls back once to shared credential
                assertThat(outcome.success()).isTrue();
                assertThat(downstreamCalls).extracting(CapturedRequest::authorization)
                        .containsExactly("Bearer " + staleToken, "Bearer " + SHARED_PROJECT_TOKEN);
            } else {
                // REQUIRED never falls back even on GET after 401 revocation
                assertThat(outcome.success()).isFalse();
                assertThat(outcome.code()).isEqualTo("RUNTIME_HTTP_EMPLOYEE_LOGIN_REQUIRED");
                assertThat(downstreamCalls).extracting(CapturedRequest::authorization)
                        .containsExactly("Bearer " + staleToken);
            }
        }

        // Unauthenticated or replayed internal revocation/resolution requests must be rejected with 401
        byte[] payload = objectMapper.writeValueAsBytes(
                new InternalEmployeeBusinessTokenController.Subject("tenant-alpha", "yudao-erp", "emp-101"));
        MockHttpServletRequest unsignedReq = new MockHttpServletRequest("POST",
                InternalEmployeeBusinessTokenController.RESOLVE_PATH);
        assertThatThrownBy(() -> controllerA.resolve(unsignedReq, payload))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        HttpServletRequest validSigned = signedRuntimeRequest(
                InternalEmployeeBusinessTokenController.EXPIRED_PATH, payload, "fixed-replay-nonce");
        assertThat(controllerA.expired(validSigned, payload)).containsEntry("forgotten", true);
        assertThatThrownBy(() -> controllerB.expired(validSigned, payload))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void writeOperationsFailClosedAndNeverDowngradeToSharedCredentialWhenMissingExpiredTamperedOrRevokedBy401() throws Exception {
        List<CapturedRequest> writeAttempts = new CopyOnWriteArrayList<>();
        Set<String> revokedOnServer = ConcurrentHashMap.newKeySet();
        revokedOnServer.add("emp-write-401-preferred");
        revokedOnServer.add("emp-write-401-required");

        businessServer = startServer("/api/orders/approve", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            writeAttempts.add(new CapturedRequest(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().toString(),
                    auth,
                    exchange.getRequestHeaders().getFirst("X-Api-Key")));
            String bearer = auth != null && auth.startsWith("Bearer ") ? auth.substring("Bearer ".length()) : "";
            if (revokedOnServer.contains(bearer)) {
                writeJson(exchange, 401, "{\"code\":401,\"msg\":\"session invalidated\"}");
            } else {
                writeJson(exchange, 200, "{\"code\":0,\"data\":{\"approved\":true}}");
            }
        });
        String loginUrl = serverUrl(businessServer, "/sso/login");
        String writeUrl = serverUrl(businessServer, "/api/orders/approve");

        // 1. Missing employee token under REQUIRED (including multi-provider escalation PREFERRED + REQUIRED -> REQUIRED)
        BusinessSsoProvider preferredEntry = passwordProvider(
                "erp-pref", "yudao-erp", loginUrl, null, BusinessSsoProvider.EMPLOYEE_TOKEN_PREFERRED);
        BusinessSsoProvider requiredEntry = passwordProvider(
                "erp-req", "yudao-erp", loginUrl, null, BusinessSsoProvider.EMPLOYEE_TOKEN_REQUIRED);
        configureProviders(preferredEntry, requiredEntry);

        EmployeeBusinessTokens.Resolution missingResolution = invokeResolve(
                controllerA, "default", "yudao-erp", "emp-no-token").getBody();
        assertThat(missingResolution).isNotNull();
        assertThat(missingResolution.mode()).isEqualTo(BusinessSsoProvider.EMPLOYEE_TOKEN_REQUIRED);
        assertThat(missingResolution.token()).isNull();

        DispatchOutcome missingWrite = executeProtocolAccurateCall(
                controllerA, "POST", writeUrl, "BEARER", "default", "yudao-erp", "emp-no-token");
        assertThat(missingWrite.success()).isFalse();
        assertThat(missingWrite.code()).isEqualTo("RUNTIME_HTTP_EMPLOYEE_LOGIN_REQUIRED");
        assertThat(writeAttempts).isEmpty();

        // 2. Expired employee token at exact 7-day MAX_HOLD boundary -> deleted on resolve, write fails closed
        configureProviders(requiredEntry);
        signInEmployeeViaPassword("erp-req", "yudao-erp", "emp-expiring", "emp-valid-7d-token");
        assertThat(countPersistedTokens()).isEqualTo(1);

        clock.advance(EmployeeBusinessTokens.MAX_HOLD); // exact boundary: !expiresAt.isAfter(now)
        EmployeeBusinessTokens.Resolution expiredResolution = invokeResolve(
                controllerB, "default", "yudao-erp", "emp-expiring").getBody();
        assertThat(expiredResolution).isNotNull();
        assertThat(expiredResolution.mode()).isEqualTo(BusinessSsoProvider.EMPLOYEE_TOKEN_REQUIRED);
        assertThat(expiredResolution.token()).isNull();
        assertThat(countPersistedTokens()).isZero();

        DispatchOutcome expiredWrite = executeProtocolAccurateCall(
                controllerB, "PUT", writeUrl, "BEARER", "default", "yudao-erp", "emp-expiring");
        assertThat(expiredWrite.success()).isFalse();
        assertThat(expiredWrite.code()).isEqualTo("RUNTIME_HTTP_EMPLOYEE_LOGIN_REQUIRED");
        assertThat(writeAttempts).isEmpty();

        // 3. AAD-tampered / corrupted token row -> auto-purged on resolve, write fails closed
        signInEmployeeViaPassword("erp-req", "yudao-erp", "emp-tampered", "emp-untampered-token");
        jdbc.update("UPDATE control_employee_business_token SET provider_code = 'forged-provider'");
        EmployeeBusinessTokens.Resolution tamperedResolution = invokeResolve(
                controllerA, "default", "yudao-erp", "emp-tampered").getBody();
        assertThat(tamperedResolution).isNotNull();
        assertThat(tamperedResolution.token()).isNull();
        assertThat(countPersistedTokens()).isZero();

        DispatchOutcome tamperedWrite = executeProtocolAccurateCall(
                controllerA, "DELETE", writeUrl, "BEARER", "default", "yudao-erp", "emp-tampered");
        assertThat(tamperedWrite.success()).isFalse();
        assertThat(tamperedWrite.code()).isEqualTo("RUNTIME_HTTP_EMPLOYEE_LOGIN_REQUIRED");
        assertThat(writeAttempts).isEmpty();

        // 4. Write operation hits HTTP 401 mid-flight under PREFERRED:
        //    MUST immediately revoke token in Control AND MUST NOT replay write with shared project credential!
        configureProviders(preferredEntry);
        signInEmployeeViaPassword("erp-pref", "yudao-erp", "emp-writer-pref", "emp-write-401-preferred");
        assertThat(countPersistedTokens()).isEqualTo(1);

        DispatchOutcome preferredWrite401 = executeProtocolAccurateCall(
                controllerA, "POST", writeUrl, "BEARER", "default", "yudao-erp", "emp-writer-pref");
        assertThat(preferredWrite401.success()).isFalse();
        assertThat(preferredWrite401.code()).isEqualTo("RUNTIME_HTTP_EMPLOYEE_LOGIN_REQUIRED");
        assertThat(countPersistedTokens()).isZero();
        assertThat(invokeResolve(controllerB, "default", "yudao-erp", "emp-writer-pref").getBody().token()).isNull();
        assertThat(writeAttempts).extracting(CapturedRequest::authorization)
                .containsExactly("Bearer emp-write-401-preferred")
                .doesNotContain("Bearer " + SHARED_PROJECT_TOKEN);

        // 5. Write operation hits HTTP 401 mid-flight under REQUIRED, followed by another POST retry:
        //    both the 401 write and the post-revocation write fail closed without ever sending shared credential!
        writeAttempts.clear();
        configureProviders(requiredEntry);
        signInEmployeeViaPassword("erp-req", "yudao-erp", "emp-writer-req", "emp-write-401-required");

        DispatchOutcome requiredWrite401 = executeProtocolAccurateCall(
                controllerA, "POST", writeUrl, "BEARER", "default", "yudao-erp", "emp-writer-req");
        assertThat(requiredWrite401.success()).isFalse();
        assertThat(requiredWrite401.code()).isEqualTo("RUNTIME_HTTP_EMPLOYEE_LOGIN_REQUIRED");
        assertThat(countPersistedTokens()).isZero();

        DispatchOutcome postRevocationWrite = executeProtocolAccurateCall(
                controllerB, "POST", writeUrl, "BEARER", "default", "yudao-erp", "emp-writer-req");
        assertThat(postRevocationWrite.success()).isFalse();
        assertThat(postRevocationWrite.code()).isEqualTo("RUNTIME_HTTP_EMPLOYEE_LOGIN_REQUIRED");
        assertThat(writeAttempts).extracting(CapturedRequest::authorization)
                .containsExactly("Bearer emp-write-401-required")
                .doesNotContain("Bearer " + SHARED_PROJECT_TOKEN);
        // 6. PREFERRED mode same-origin write when employee has never signed in or after token revocation
        //    MUST fail closed with RUNTIME_HTTP_EMPLOYEE_LOGIN_REQUIRED (never downgrade writes to shared credential!)
        writeAttempts.clear();
        configureProviders(preferredEntry);
        DispatchOutcome preferredMissingTokenWrite = executeProtocolAccurateCall(
                controllerA, "POST", writeUrl, "BEARER", "default", "yudao-erp", "emp-never-signed-in");
        assertThat(preferredMissingTokenWrite.success()).isFalse();
        assertThat(preferredMissingTokenWrite.code()).isEqualTo("RUNTIME_HTTP_EMPLOYEE_LOGIN_REQUIRED");
        assertThat(writeAttempts).isEmpty();
    }

    @Test
    void databasePersistenceFailuresPropagateInsteadOfFallingBackToLocalMemoryTokens() {
        BusinessSsoProvider erpProvider = passwordProvider(
                "erp-db-fail", "yudao-erp", "https://erp.example.com/sso/login", null,
                BusinessSsoProvider.EMPLOYEE_TOKEN_PREFERRED);
        configureProviders(erpProvider);

        EmployeeBusinessTokenMapper failingMapper = mock(EmployeeBusinessTokenMapper.class);
        when(failingMapper.selectById(anyString()))
                .thenThrow(new DataAccessResourceFailureException("MySQL connection pool exhausted"));
        doThrow(new DataAccessResourceFailureException("MySQL delete failed"))
                .when(failingMapper).deleteById(anyString());
        doThrow(new DataAccessResourceFailureException("MySQL revoke failed"))
                .when(failingMapper).deleteByTenantAndUser(anyString(), anyString());

        EmployeeBusinessTokens dbBacked = new EmployeeBusinessTokens(providerStore, clock, failingMapper, cipher);

        assertThatThrownBy(() -> dbBacked.resolve("default", "yudao-erp", "emp-db-1"))
                .isInstanceOf(DataAccessResourceFailureException.class);
        assertThatThrownBy(() -> dbBacked.expired("default", "yudao-erp", "emp-db-1"))
                .isInstanceOf(DataAccessResourceFailureException.class);
        assertThatThrownBy(() -> dbBacked.revokeUser("default", "emp-db-1"))
                .isInstanceOf(DataAccessResourceFailureException.class);
    }

    @Test
    void nonSameOriginTargetsAndNonBearerOrHeaderApiKeyCredentialsNeverLeakEmployeeTokenToThirdParties() throws Exception {
        List<CapturedRequest> businessReceived = new CopyOnWriteArrayList<>();
        List<CapturedRequest> thirdPartyReceived = new CopyOnWriteArrayList<>();

        businessServer = startServer("/api/resource", exchange -> {
            businessReceived.add(new CapturedRequest(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().toString(),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    exchange.getRequestHeaders().getFirst("X-Api-Key")));
            writeJson(exchange, 200, "{\"code\":0,\"data\":\"ok-biz\"}");
        });
        thirdPartyServer = startServer("/webhook/notify", exchange -> {
            thirdPartyReceived.add(new CapturedRequest(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().toString(),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    exchange.getRequestHeaders().getFirst("X-Api-Key")));
            writeJson(exchange, 200, "{\"code\":0,\"data\":\"ok-third-party\"}");
        });

        // 1. Control-side origin derivation: authorizeUrl on external IdP MUST NEVER be added to Resolution.origins;
        //    scheme, host, and port are strictly canonicalized.
        BusinessSsoProvider oauthWithExternalAuthorize = new BusinessSsoProvider(
                "erp-oauth",
                "ERP OAuth",
                "erp-core",
                "https://external-idp-login.thirdparty.example.com/oauth2/authorize",
                "https://ERP.EXAMPLE.COM/oauth2/token",
                "https://erp.example.com:8443/oauth2/userinfo",
                "client-id",
                cipher.encrypt("client-secret"),
                "openid",
                "data.id",
                "data.name",
                Map.of(),
                true,
                BusinessSsoProvider.MODE_OAUTH,
                null,
                null,
                BusinessSsoProvider.EMPLOYEE_TOKEN_REQUIRED);
        configureProviders(oauthWithExternalAuthorize);
        replicaA.signedIn(oauthWithExternalAuthorize, "default", "emp-oauth-1", "emp-top-secret-jwt");

        EmployeeBusinessTokens.Resolution oauthRes = invokeResolve(
                controllerB, "default", "erp-core", "emp-oauth-1").getBody();
        assertThat(oauthRes).isNotNull();
        assertThat(oauthRes.token()).isEqualTo("emp-top-secret-jwt");
        assertThat(oauthRes.origins())
                .containsExactly("https://erp.example.com:443", "https://erp.example.com:8443")
                .doesNotContain("https://external-idp-login.thirdparty.example.com:443");

        // Verify scheme mismatch, subdomain/suffix mismatch, and port mismatch are ALL rejected against allowed origins
        assertThat(isSameOriginAllowed(oauthRes.origins(), "https://erp.example.com/api/v1/orders")).isTrue();
        assertThat(isSameOriginAllowed(oauthRes.origins(), "https://erp.example.com:8443/api/v1/orders")).isTrue();
        assertThat(isSameOriginAllowed(oauthRes.origins(), "http://erp.example.com/api/v1/orders")).isFalse();
        assertThat(isSameOriginAllowed(oauthRes.origins(), "https://erp.example.com:9443/api/v1/orders")).isFalse();
        assertThat(isSameOriginAllowed(oauthRes.origins(), "https://api.erp.example.com/api/v1/orders")).isFalse();
        assertThat(isSameOriginAllowed(oauthRes.origins(), "https://erp.example.com.evil.org/api/v1/orders")).isFalse();

        // 2. Multi-provider issuer pinning within same project: token from provider A must never list provider B's origin
        BusinessSsoProvider partnerProvider = passwordProvider(
                "erp-partner", "erp-core", "https://partner.example.org/login", null,
                BusinessSsoProvider.EMPLOYEE_TOKEN_PREFERRED);
        configureProviders(oauthWithExternalAuthorize, partnerProvider);
        EmployeeBusinessTokens.Resolution pinnedRes = invokeResolve(
                controllerA, "default", "erp-core", "emp-oauth-1").getBody();
        assertThat(pinnedRes).isNotNull();
        assertThat(pinnedRes.origins())
                .containsExactly("https://erp.example.com:443", "https://erp.example.com:8443")
                .doesNotContain("https://partner.example.org:443");

        // Deactivating the issuing provider immediately purges its held token rather than leaking it to partnerProvider
        configureProviders(partnerProvider);
        EmployeeBusinessTokens.Resolution afterIssuerDisabled = invokeResolve(
                controllerA, "default", "erp-core", "emp-oauth-1").getBody();
        assertThat(afterIssuerDisabled).isNotNull();
        assertThat(afterIssuerDisabled.token()).isNull();
        assertThat(countPersistedTokens()).isZero();

        // Malformed / non-HTTP(S) provider URLs yield no valid origin -> purges token and fails closed to OFF
        BusinessSsoProvider nonHttpProvider = passwordProvider(
                "bad-scheme", "erp-bad", "ftp://files.example.com/login", "javascript:alert(1)",
                BusinessSsoProvider.EMPLOYEE_TOKEN_REQUIRED);
        configureProviders(nonHttpProvider);
        replicaA.signedIn(nonHttpProvider, "default", "emp-bad-1", "token-must-not-stick");
        EmployeeBusinessTokens.Resolution badOriginRes = replicaA.resolve("default", "erp-bad", "emp-bad-1");
        assertThat(badOriginRes.mode()).isEqualTo(BusinessSsoProvider.EMPLOYEE_TOKEN_OFF);
        assertThat(badOriginRes.origins()).isEmpty();
        assertThat(badOriginRes.token()).isNull();
        assertThat(countPersistedTokens()).isZero();

        // 3. Wire-level exfiltration checks against live local businessServer vs thirdPartyServer (different port/origin)
        String sensitiveEmployeeToken = "emp-never-leak-token-777";
        BusinessSsoProvider liveBizRequired = passwordProvider(
                "live-biz", "mall-prod", serverUrl(businessServer, "/sso/login"), null,
                BusinessSsoProvider.EMPLOYEE_TOKEN_REQUIRED);
        configureProviders(liveBizRequired);
        signInEmployeeViaPassword("live-biz", "mall-prod", "emp-sec-7", sensitiveEmployeeToken);

        // 3a. Cross-origin call to thirdPartyServer (different port):
        //     - under REQUIRED -> fails closed with RUNTIME_HTTP_EMPLOYEE_TOKEN_ORIGIN_MISMATCH (0 packets sent);
        //     - under PREFERRED -> uses shared project credential and NEVER leaks employee token!
        DispatchOutcome thirdPartyRequiredCall = executeProtocolAccurateCall(
                controllerA, "POST", serverUrl(thirdPartyServer, "/webhook/notify"), "BEARER",
                "default", "mall-prod", "emp-sec-7");
        assertThat(thirdPartyRequiredCall.success()).isFalse();
        assertThat(thirdPartyRequiredCall.code()).isEqualTo("RUNTIME_HTTP_EMPLOYEE_TOKEN_ORIGIN_MISMATCH");
        assertThat(thirdPartyReceived).isEmpty();

        BusinessSsoProvider liveBizPreferredCrossOrigin = passwordProvider(
                "live-biz", "mall-prod", serverUrl(businessServer, "/sso/login"), null,
                BusinessSsoProvider.EMPLOYEE_TOKEN_PREFERRED);
        configureProviders(liveBizPreferredCrossOrigin);
        DispatchOutcome thirdPartyCall = executeProtocolAccurateCall(
                controllerA, "POST", serverUrl(thirdPartyServer, "/webhook/notify"), "BEARER",
                "default", "mall-prod", "emp-sec-7");
        assertThat(thirdPartyCall.success()).isTrue();
        assertThat(thirdPartyReceived).hasSize(1);
        assertThat(thirdPartyReceived.get(0).authorization())
                .isEqualTo("Bearer " + SHARED_PROJECT_TOKEN)
                .doesNotContain(sensitiveEmployeeToken);
        assertThat(thirdPartyReceived.get(0).rawUri()).doesNotContain(sensitiveEmployeeToken);
        configureProviders(liveBizRequired);

        // 3b. Same-origin call with non-BEARER / non-API_KEY_HEADER credential types (API_KEY_QUERY, BASIC, CUSTOM_HEADERS):
        //     under REQUIRED -> rejected with RUNTIME_HTTP_EMPLOYEE_TOKEN_UNSUPPORTED (0 packets sent);
        //     under PREFERRED -> employee token is never placed in URL query string, Basic auth, or custom headers!
        for (String unsupportedType : List.of("API_KEY_QUERY", "BASIC", "CUSTOM_HEADERS")) {
            DispatchOutcome requiredUnsupported = executeProtocolAccurateCall(
                    controllerA, "GET", serverUrl(businessServer, "/api/resource"), unsupportedType,
                    "default", "mall-prod", "emp-sec-7");
            assertThat(requiredUnsupported.success()).isFalse();
            assertThat(requiredUnsupported.code()).isEqualTo("RUNTIME_HTTP_EMPLOYEE_TOKEN_UNSUPPORTED");
        }
        assertThat(businessReceived).isEmpty();

        BusinessSsoProvider liveBizPreferred = passwordProvider(
                "live-biz", "mall-prod", serverUrl(businessServer, "/sso/login"), null,
                BusinessSsoProvider.EMPLOYEE_TOKEN_PREFERRED);
        configureProviders(liveBizPreferred);
        for (String nonTokenHeaderType : List.of("API_KEY_QUERY", "BASIC", "CUSTOM_HEADERS")) {
            DispatchOutcome preferredNonBearer = executeProtocolAccurateCall(
                    controllerA, "GET", serverUrl(businessServer, "/api/resource"), nonTokenHeaderType,
                    "default", "mall-prod", "emp-sec-7");
            assertThat(preferredNonBearer.success()).isTrue();
        }
        assertThat(businessReceived).hasSize(3);
        for (CapturedRequest captured : businessReceived) {
            assertThat(captured.rawUri()).doesNotContain(sensitiveEmployeeToken);
            assertThat(String.valueOf(captured.authorization())).doesNotContain(sensitiveEmployeeToken);
            assertThat(String.valueOf(captured.apiKeyHeader())).doesNotContain(sensitiveEmployeeToken);
        }

        // Same-origin API_KEY_HEADER and BEARER DO legitimately deliver the employee token to businessServer
        businessReceived.clear();
        assertThat(executeProtocolAccurateCall(
                controllerA, "GET", serverUrl(businessServer, "/api/resource"), "API_KEY_HEADER",
                "default", "mall-prod", "emp-sec-7").success()).isTrue();
        assertThat(businessReceived).singleElement()
                .extracting(CapturedRequest::apiKeyHeader)
                .isEqualTo(sensitiveEmployeeToken);
    }

    private void configureProviders(BusinessSsoProvider... providers) {
        List<BusinessSsoProvider> list = List.of(providers);
        when(providerStore.list()).thenReturn(list);
        for (BusinessSsoProvider provider : list) {
            when(providerStore.find(provider.code())).thenReturn(Optional.of(provider));
        }
    }

    private static BusinessSsoProvider passwordProvider(String code,
                                                        String projectCode,
                                                        String tokenUrl,
                                                        String userInfoUrl,
                                                        String employeeTokenMode) {
        return new BusinessSsoProvider(
                code,
                "Business SSO " + code,
                projectCode,
                null,
                tokenUrl,
                userInfoUrl,
                null,
                null,
                null,
                null,
                "data.nickName",
                Map.of(),
                true,
                BusinessSsoProvider.MODE_PASSWORD,
                new BusinessSsoProvider.PasswordLogin(
                        "JSON",
                        "{\"username\":\"{{username}}\",\"password\":\"{{password}}\"}",
                        "data.token",
                        "Authorization",
                        "Bearer "),
                "employee",
                employeeTokenMode);
    }

    private void signInEmployeeViaPassword(String providerCode,
                                           String projectCode,
                                           String externalUserId,
                                           String issuedBusinessToken) {
        when(ssoHttp.postBody(anyString(), anyString(), anyString(), anyMap()))
                .thenReturn(Map.of("code", 0, "data", Map.of("token", issuedBusinessToken, "nickName", externalUserId)));
        String tenant = "erp-sso".equals(providerCode) ? "tenant-alpha" : "default";
        when(userSync.syncKeepingRoles(any())).thenReturn(new SyncedBusinessUser(
                99L, tenant, "biz:" + externalUserId, externalUserId,
                projectCode, externalUserId, externalUserId, List.of("employee"), false));
        BusinessSsoService.PasswordOutcome loginOutcome = ssoServiceA.passwordLogin(
                providerCode, externalUserId, "ValidPass#123", new MockHttpServletRequest());
        assertThat(loginOutcome.error()).isNull();
    }

    private ResponseEntity<EmployeeBusinessTokens.Resolution> invokeResolve(
            InternalEmployeeBusinessTokenController controller,
            String tenantId,
            String projectCode,
            String externalUserId) throws Exception {
        byte[] body = objectMapper.writeValueAsBytes(
                new InternalEmployeeBusinessTokenController.Subject(tenantId, projectCode, externalUserId));
        HttpServletRequest req = signedRuntimeRequest(
                InternalEmployeeBusinessTokenController.RESOLVE_PATH,
                body,
                "nonce-resolve-" + nonceSeq.incrementAndGet());
        return controller.resolve(req, body);
    }

    private void invokeExpired(InternalEmployeeBusinessTokenController controller,
                               String tenantId,
                               String projectCode,
                               String externalUserId) throws Exception {
        byte[] body = objectMapper.writeValueAsBytes(
                new InternalEmployeeBusinessTokenController.Subject(tenantId, projectCode, externalUserId));
        HttpServletRequest req = signedRuntimeRequest(
                InternalEmployeeBusinessTokenController.EXPIRED_PATH,
                body,
                "nonce-expired-" + nonceSeq.incrementAndGet());
        Map<String, Object> ack = controller.expired(req, body);
        assertThat(ack).containsEntry("forgotten", true);
    }

    /**
     * Exercises the exact Runtime-to-Control employee business token protocol against real
     * {@link InternalEmployeeBusinessTokenController} endpoints and a live HTTP server.
     */
    private DispatchOutcome executeProtocolAccurateCall(InternalEmployeeBusinessTokenController controlEndpoint,
                                                        String method,
                                                        String targetUrl,
                                                        String credentialType,
                                                        String tenantId,
                                                        String projectCode,
                                                        String externalUserId) throws Exception {
        String[] sentOwnMarker = new String[1];
        DispatchOutcome first = dispatchSingleHop(
                controlEndpoint, method, targetUrl, credentialType, tenantId, projectCode, externalUserId, sentOwnMarker);
        if (sentOwnMarker[0] != null && isAuthRejected(first)) {
            invokeExpired(controlEndpoint, tenantId, projectCode, externalUserId);
            String upperMethod = method.toUpperCase(Locale.ROOT);
            boolean safeRead = "GET".equals(upperMethod) || "HEAD".equals(upperMethod);
            if (!safeRead) {
                return new DispatchOutcome(false, "RUNTIME_HTTP_EMPLOYEE_LOGIN_REQUIRED", 0, first.body());
            }
            return dispatchSingleHop(
                    controlEndpoint, method, targetUrl, credentialType, tenantId, projectCode, externalUserId, new String[1]);
        }
        return first;
    }

    private DispatchOutcome dispatchSingleHop(InternalEmployeeBusinessTokenController controlEndpoint,
                                              String method,
                                              String targetUrl,
                                              String credentialType,
                                              String tenantId,
                                              String projectCode,
                                              String externalUserId,
                                              String[] sentOwnMarker) throws Exception {
        EmployeeBusinessTokens.Resolution own = invokeResolve(
                controlEndpoint, tenantId, projectCode, externalUserId).getBody();
        String upper = method.toUpperCase(Locale.ROOT);
        boolean safeRead = "GET".equals(upper) || "HEAD".equals(upper);
        String ownToken = null;
        if (own != null && !BusinessSsoProvider.EMPLOYEE_TOKEN_OFF.equals(own.mode())) {
            boolean required = BusinessSsoProvider.EMPLOYEE_TOKEN_REQUIRED.equals(own.mode());
            boolean preferred = BusinessSsoProvider.EMPLOYEE_TOKEN_PREFERRED.equals(own.mode());
            if (!isSameOriginAllowed(own.origins(), targetUrl)) {
                if (required) {
                    return new DispatchOutcome(false, "RUNTIME_HTTP_EMPLOYEE_TOKEN_ORIGIN_MISMATCH", 0, "");
                }
            } else if (!"BEARER".equals(credentialType) && !"API_KEY_HEADER".equals(credentialType)) {
                if (required) {
                    return new DispatchOutcome(false, "RUNTIME_HTTP_EMPLOYEE_TOKEN_UNSUPPORTED", 0, "");
                }
            } else if (own.token() == null && (required || (preferred && !safeRead))) {
                return new DispatchOutcome(false, "RUNTIME_HTTP_EMPLOYEE_LOGIN_REQUIRED", 0, "");
            } else {
                ownToken = own.token();
            }
        }
        if (ownToken != null) {
            sentOwnMarker[0] = "own";
        }

        String finalUrl = targetUrl;
        HttpRequest.Builder builder = HttpRequest.newBuilder().timeout(Duration.ofSeconds(5));
        switch (credentialType) {
            case "BEARER" -> builder.header("Authorization",
                    "Bearer " + (ownToken != null ? ownToken : SHARED_PROJECT_TOKEN));
            case "API_KEY_HEADER" -> builder.header("X-Api-Key",
                    ownToken != null ? ownToken : SHARED_PROJECT_TOKEN);
            case "API_KEY_QUERY" -> finalUrl = targetUrl + (targetUrl.contains("?") ? "&" : "?")
                    + "api_key=" + SHARED_PROJECT_TOKEN;
            case "BASIC" -> builder.header("Authorization", "Basic "
                    + Base64.getEncoder().encodeToString(("svc:" + SHARED_PROJECT_TOKEN).getBytes(StandardCharsets.UTF_8)));
            case "CUSTOM_HEADERS" -> builder.header("X-Custom-Project-Auth", SHARED_PROJECT_TOKEN);
            default -> throw new IllegalArgumentException("Unsupported credentialType: " + credentialType);
        }

        HttpRequest.BodyPublisher bodyPublisher = safeRead
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString("{\"action\":\"mutate\"}", StandardCharsets.UTF_8);
        HttpRequest httpRequest = builder.uri(URI.create(finalUrl)).method(upper, bodyPublisher).build();
        HttpResponse<String> response = outboundHttp
                .send(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        boolean ok = response.statusCode() >= 200 && response.statusCode() < 300;
        return new DispatchOutcome(ok, ok ? "RUNTIME_HTTP_EXECUTED" : "RUNTIME_HTTP_STATUS_" + response.statusCode(),
                response.statusCode(), response.body());
    }

    private boolean isAuthRejected(DispatchOutcome outcome) {
        if (outcome.statusCode() == 401) {
            return true;
        }
        if (outcome.statusCode() >= 200 && outcome.statusCode() < 300
                && outcome.body() != null && outcome.body().startsWith("{")) {
            try {
                Map<?, ?> json = objectMapper.readValue(outcome.body(), Map.class);
                if (json.get("data") == null && "401".equals(String.valueOf(json.get("code")))) {
                    return true;
                }
            } catch (Exception ignored) {
                return false;
            }
        }
        return false;
    }

    private static boolean isSameOriginAllowed(List<String> allowedOrigins, String rawTargetUrl) {
        if (allowedOrigins == null || allowedOrigins.isEmpty() || rawTargetUrl == null) {
            return false;
        }
        URI uri = URI.create(rawTargetUrl.trim());
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            return false;
        }
        int port = uri.getPort() >= 0 ? uri.getPort() : ("https".equals(scheme) ? 443 : "http".equals(scheme) ? 80 : -1);
        String candidateOrigin = scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT) + ":" + port;
        return allowedOrigins.contains(candidateOrigin);
    }

    private int countPersistedTokens() {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM control_employee_business_token", Integer.class);
        return count == null ? 0 : count;
    }

    private static ControlInternalServiceAuthVerifier newVerifier(ControlInternalAuthNonceStore nonceStore) {
        return new ControlInternalServiceAuthVerifier(
                nonceStore, INTERNAL_SECRET, "", 300, 600, 10_000, 1024 * 1024);
    }

    private static HttpServletRequest signedRuntimeRequest(String path, byte[] body, String nonce) {
        String timestamp = String.valueOf(System.currentTimeMillis());
        String digest = InternalServiceHmac.bodySha256Hex(body);
        String source = InternalServiceAuthHeaders.IDENTITY_SOURCE_RUNTIME_UNTRUSTED;
        String canonical = InternalServiceHmac.canonical(
                "POST", path, InternalServiceAuthHeaders.CALLER_RUNTIME,
                source, "default", "", timestamp, nonce, digest);
        String signature = InternalServiceHmac.sign(INTERNAL_SECRET, canonical);

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(InternalServiceAuthHeaders.CALLER, InternalServiceAuthHeaders.CALLER_RUNTIME);
        headers.put(InternalServiceAuthHeaders.TIMESTAMP, timestamp);
        headers.put(InternalServiceAuthHeaders.NONCE, nonce);
        headers.put(InternalServiceAuthHeaders.IDENTITY_SOURCE, source);
        headers.put(InternalServiceAuthHeaders.IDENTITY_TENANT_ID, "default");
        headers.put(InternalServiceAuthHeaders.IDENTITY_USER_ID, "");
        headers.put(InternalServiceAuthHeaders.BODY_SHA256, digest);
        headers.put(InternalServiceAuthHeaders.SIGNATURE, signature);

        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        headers.forEach(request::addHeader);
        return request;
    }

    private static HttpServer startServer(String contextPath, HttpHandlerWithIo handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(contextPath, exchange -> {
            try {
                handler.handle(exchange);
            } finally {
                exchange.close();
            }
        });
        server.start();
        return server;
    }

    private static String serverOrigin(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static String serverUrl(HttpServer server, String path) {
        return serverOrigin(server) + path;
    }

    private static void writeJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @FunctionalInterface
    private interface HttpHandlerWithIo {
        void handle(HttpExchange exchange) throws IOException;
    }

    private record CapturedRequest(String method, String rawUri, String authorization, String apiKeyHeader) {
    }

    private record DispatchOutcome(boolean success, String code, int statusCode, String body) {
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        void advance(Duration delta) {
            current.updateAndGet(now -> now.plus(delta));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }

    private static final class InMemoryReplayNonceStore implements ControlInternalAuthNonceStore {
        private final ConcurrentHashMap<String, Long> nonces = new ConcurrentHashMap<>();

        @Override
        public boolean tryConsume(String caller, String nonce, long nowMillis, long ttlSeconds, int maxEntries) {
            nonces.entrySet().removeIf(e -> e.getValue() <= nowMillis);
            if (nonces.size() >= maxEntries) {
                return false;
            }
            return nonces.putIfAbsent(caller + ":" + nonce, nowMillis + ttlSeconds * 1000L) == null;
        }
    }
}
