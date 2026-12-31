package com.enterprise.ai.control.platform.sso;

import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.enterprise.ai.control.identity.BusinessUserEntity;
import com.enterprise.ai.control.identity.BusinessUserMapper;
import com.enterprise.ai.control.identity.ExternalUserBindingEntity;
import com.enterprise.ai.control.identity.ExternalUserBindingMapper;
import com.enterprise.ai.control.identity.ExternalUserRoleBindingEntity;
import com.enterprise.ai.control.identity.ExternalUserRoleBindingMapper;
import com.enterprise.ai.control.identity.ImIdentityBindingService;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthProperties;
import com.enterprise.ai.control.identity.PlatformAuthorizationService;
import com.enterprise.ai.control.identity.PlatformLoginSessionEntity;
import com.enterprise.ai.control.identity.PlatformLoginSessionMapper;
import com.enterprise.ai.control.identity.PlatformSessionCookieService;
import com.enterprise.ai.control.identity.PlatformSessionTokenCodec;
import com.enterprise.ai.control.identity.PlatformUserEntity;
import com.enterprise.ai.control.identity.PlatformUserMapper;
import com.enterprise.ai.control.identity.sso.BusinessSsoSecretCipher;
import com.enterprise.ai.control.identity.sso.ImSsoProvider;
import com.enterprise.ai.control.identity.sso.ImSsoProviderStore;
import com.enterprise.ai.control.identity.sso.PendingImBindTicketStore;
import com.enterprise.ai.control.platform.EmployeePortalSessionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ImSsoServiceTest {

    @BeforeAll
    static void initMyBatisTableInfo() {
        Configuration cfg = new Configuration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, "im-plat-user"), PlatformUserEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, "im-biz-user"), BusinessUserEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, "im-ext-bind"), ExternalUserBindingEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, "im-ext-role"), ExternalUserRoleBindingEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, "im-plat-session"), PlatformLoginSessionEntity.class);
    }

    private final ImSsoProviderStore store = mock(ImSsoProviderStore.class);
    private final BusinessSsoSecretCipher cipher = new BusinessSsoSecretCipher("", "test-internal-secret");
    private final BusinessSsoHttp http = mock(BusinessSsoHttp.class);
    private final PlatformUserMapper platformUserMapper = mock(PlatformUserMapper.class);
    private final PlatformLoginSessionMapper sessionMapper = mock(PlatformLoginSessionMapper.class);
    private final PlatformSessionTokenCodec tokenCodec = new PlatformSessionTokenCodec();
    private final PlatformAuthProperties authProperties = new PlatformAuthProperties();
    private final PlatformSessionCookieService cookieService = new PlatformSessionCookieService(authProperties);
    private final PlatformAuthorizationService authorizationService = mock(PlatformAuthorizationService.class);
    private final BusinessUserMapper businessUserMapper = mock(BusinessUserMapper.class);
    private final ExternalUserBindingMapper externalBindingMapper = mock(ExternalUserBindingMapper.class);
    private final ExternalUserRoleBindingMapper externalRoleMapper = mock(ExternalUserRoleBindingMapper.class);
    private final PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);
    private final PendingImBindTicketStore pendingTickets = new PendingImBindTicketStore();
    private final EmployeePortalSessionService portalSessions = new EmployeePortalSessionService();

    private ImIdentityBindingService bindingService;
    private ImSsoService service;

    @BeforeEach
    void setUp() {
        authProperties.setSessionTtl(Duration.ofHours(8));
        bindingService = new ImIdentityBindingService(
                platformUserMapper, sessionMapper, tokenCodec, cookieService, authorizationService,
                authProperties, businessUserMapper, externalBindingMapper, externalRoleMapper,
                audit, pendingTickets);
        service = new ImSsoService(
                store, cipher, http, bindingService, pendingTickets, portalSessions, audit, new ObjectMapper());

        ImSsoProvider wecom = new ImSsoProvider(
                "wecom", "企业微信", true, "ww123456", "1000002", null,
                cipher.encryptWithAad("wecom-secret", ImSsoService.aadFor("wecom")),
                null, null, "WW_verify_test1234.txt", "verify-token-body");
        ImSsoProvider feishu = new ImSsoProvider(
                "feishu", "飞书", true, null, null, "cli_987654",
                cipher.encryptWithAad("feishu-secret", ImSsoService.aadFor("feishu")),
                null, null, null, null);
        when(store.find("wecom")).thenReturn(Optional.of(wecom));
        when(store.find("feishu")).thenReturn(Optional.of(feishu));
        when(store.listAll()).thenReturn(List.of(wecom, feishu));
    }

    @Test
    void wecomBoundPlatformManagerSignsInDirectlyToDeepLink() {
        ImSsoService.RedirectOutcome start = service.startFlow(
                "wecom", "https://reachai.example.com", "/me/work?tab=todo&reviews=00000000-0000-0000-0000-000000000001");
        assertThat(start.location()).contains("appid=ww123456").contains("agentid=1000002").endsWith("#wechat_redirect");
        String state = queryParam(start.location(), "state");
        Cookie stateCookie = parseCookie(start.cookies().get(0));

        when(http.getJson(contains("/cgi-bin/gettoken"), anyMap()))
                .thenReturn(Map.of("errcode", 0, "access_token", "wc-token-1", "expires_in", 7200));
        when(http.getJson(contains("/cgi-bin/auth/getuserinfo"), anyMap()))
                .thenReturn(Map.of("errcode", 0, "userid", "mgr.zhang"));

        PlatformUserEntity manager = new PlatformUserEntity();
        manager.setId(42L);
        manager.setUsername("zhang.mgr");
        manager.setDisplayName("张经理");
        manager.setStatus("ACTIVE");
        manager.setWecomUserId("mgr.zhang");
        when(platformUserMapper.selectOne(any())).thenReturn(manager);

        MockHttpServletRequest callbackReq = new MockHttpServletRequest();
        callbackReq.setCookies(stateCookie);
        ImSsoService.RedirectOutcome finish = service.callback("code-abc", state, null, callbackReq);

        assertThat(finish.location()).isEqualTo("/me/work?tab=todo&reviews=00000000-0000-0000-0000-000000000001");
        assertThat(finish.cookies()).anyMatch(c -> c.contains("Max-Age=0"))
                .anyMatch(c -> c.contains("HttpOnly"));
        verify(sessionMapper).insert(any());
    }

    @Test
    void feishuBoundBusinessEmployeeGetsPortalTicket() {
        ImSsoService.RedirectOutcome start = service.startFlow("feishu", "https://reachai.example.com", "/");
        String state = queryParam(start.location(), "state");
        Cookie stateCookie = parseCookie(start.cookies().get(0));

        when(http.postBody(contains("/open-apis/auth/v3/app_access_token/internal"), any(), any(), anyMap()))
                .thenReturn(Map.of("code", 0, "app_access_token", "fs-app-tok", "expire", 7200));
        when(http.postBody(contains("/open-apis/authen/v1/oidc/access_token"), any(), any(), anyMap()))
                .thenReturn(Map.of("code", 0, "data", Map.of("access_token", "fs-user-tok")));
        when(http.getJson(contains("/open-apis/authen/v1/user_info"), anyMap()))
                .thenReturn(Map.of("code", 0, "data", Map.of("open_id", "ou_emp001", "name", "李员工")));

        when(platformUserMapper.selectOne(any())).thenReturn(null);
        BusinessUserEntity bizUser = new BusinessUserEntity();
        bizUser.setId(88L);
        bizUser.setTenantId("default");
        bizUser.setGlobalUserId("yudao:101");
        bizUser.setDisplayName("李员工");
        bizUser.setStatus("ACTIVE");
        bizUser.setFeishuUserId("ou_emp001");
        when(businessUserMapper.selectOne(any())).thenReturn(bizUser);

        ExternalUserBindingEntity ext = new ExternalUserBindingEntity();
        ext.setId(501L);
        ext.setTenantId("default");
        ext.setBusinessUserId(88L);
        ext.setAppId("yudao-erp");
        ext.setExternalUserId("101");
        ext.setExternalUserName("李员工");
        ext.setStatus("ACTIVE");
        when(externalBindingMapper.selectList(any())).thenReturn(List.of(ext));
        when(externalRoleMapper.selectList(any())).thenReturn(List.of());

        MockHttpServletRequest callbackReq = new MockHttpServletRequest();
        callbackReq.setCookies(stateCookie);
        ImSsoService.RedirectOutcome finish = service.callback("fs-code-1", state, null, callbackReq);

        assertThat(finish.location()).startsWith("/my/ai-tools#ticket=");
        String ticket = finish.location().substring("/my/ai-tools#ticket=".length());
        assertThat(portalSessions.redeem(ticket)).isPresent();
    }

    @Test
    void rejectsBusinessBindingsWithoutMatchingTenant() {
        BusinessUserEntity employee = new BusinessUserEntity();
        employee.setId(88L);
        employee.setStatus("ACTIVE");
        employee.setTenantId("tenant-a");
        when(businessUserMapper.selectOne(any())).thenReturn(employee);
        ExternalUserBindingEntity binding = new ExternalUserBindingEntity();
        binding.setBusinessUserId(88L);
        binding.setStatus("ACTIVE");
        binding.setAppId("erp");
        binding.setExternalUserId("101");
        when(externalBindingMapper.selectList(any())).thenReturn(List.of(binding));
        for (String tenant : new String[]{null, "", "tenant-b"}) {
            binding.setTenantId(tenant);
            assertThat(bindingService.resolveImLogin("FEISHU", List.of("emp"), new MockHttpServletRequest(), Map.of()))
                    .isInstanceOf(ImIdentityBindingService.ImLoginResolution.Unbound.class);
        }
        org.mockito.Mockito.verifyNoInteractions(externalRoleMapper);
    }

    @Test
    void unboundWecomMemberFallsBackToPasswordAndAutoBindsOnce() {
        ImSsoService.RedirectOutcome start = service.startFlow("wecom", "https://reachai.example.com", "/me");
        String state = queryParam(start.location(), "state");
        Cookie stateCookie = parseCookie(start.cookies().get(0));

        when(http.getJson(contains("/cgi-bin/gettoken"), anyMap()))
                .thenReturn(Map.of("errcode", 0, "access_token", "wc-token-2", "expires_in", 7200));
        when(http.getJson(contains("/cgi-bin/auth/getuserinfo"), anyMap()))
                .thenReturn(Map.of("errcode", 0, "userid", "new.staff"));
        when(platformUserMapper.selectOne(any())).thenReturn(null);
        when(businessUserMapper.selectOne(any())).thenReturn(null);

        MockHttpServletRequest callbackReq = new MockHttpServletRequest();
        callbackReq.setCookies(stateCookie);
        ImSsoService.RedirectOutcome fallback = service.callback("code-unbound", state, null, callbackReq);

        assertThat(fallback.location()).contains("/login?im_bind=wecom").contains("im_skip=1");
        Cookie bindCookie = fallback.cookies().stream()
                .filter(c -> c.startsWith(PendingImBindTicketStore.COOKIE_NAME + "="))
                .map(ImSsoServiceTest::parseCookie)
                .findFirst()
                .orElseThrow();

        MockHttpServletRequest statusReq = new MockHttpServletRequest();
        statusReq.setCookies(bindCookie);
        assertThat(service.publicStatus(statusReq).pendingBindProvider()).isEqualTo("wecom");

        PlatformUserEntity target = new PlatformUserEntity();
        target.setId(99L);
        target.setUsername("new.staff");
        target.setStatus("ACTIVE");
        when(platformUserMapper.selectById(99L)).thenReturn(target);
        when(platformUserMapper.update(eq(null), any())).thenReturn(1);

        MockHttpServletRequest loginReq = new MockHttpServletRequest();
        loginReq.setCookies(bindCookie);
        Optional<String> clearCookie = bindingService.consumeAndTryBindPlatformUser(loginReq, 99L);
        assertThat(clearCookie).isPresent();
        assertThat(clearCookie.get()).contains("Max-Age=0");
        verify(platformUserMapper).update(eq(null), any());

        // Single-use: replaying the same cookie will not bind a second account.
        PlatformUserEntity other = new PlatformUserEntity();
        other.setId(100L);
        other.setStatus("ACTIVE");
        when(platformUserMapper.selectById(100L)).thenReturn(other);
        bindingService.consumeAndTryBindPlatformUser(loginReq, 100L);
        verify(platformUserMapper, never()).selectById(100L);
    }

    @Test
    void rejectsMissingStateCookieWithoutThrowing() {
        ImSsoService.RedirectOutcome start = service.startFlow("wecom", "https://reachai.example.com", "/");
        String state = queryParam(start.location(), "state");

        ImSsoService.RedirectOutcome rejected = service.callback("code-x", state, null, new MockHttpServletRequest());
        assertThat(rejected.location()).startsWith("/login?sso_error=").contains("im_skip=1");
        verify(http, never()).getJson(any(), anyMap());
    }

    private static String queryParam(String url, String key) {
        String withoutFragment = url.split("#", 2)[0];
        String query = URI.create(withoutFragment).getRawQuery();
        for (String pair : query.split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2 && key.equals(kv[0])) return kv[1];
        }
        throw new AssertionError("missing query param " + key + " in " + url);
    }

    private static Cookie parseCookie(String setCookie) {
        String first = setCookie.split(";", 2)[0];
        String[] kv = first.split("=", 2);
        return new Cookie(kv[0], kv.length > 1 ? kv[1] : "");
    }
}
