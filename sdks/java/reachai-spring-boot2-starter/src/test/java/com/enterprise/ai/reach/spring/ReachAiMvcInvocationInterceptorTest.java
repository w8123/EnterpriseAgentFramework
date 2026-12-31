package com.enterprise.ai.reach.spring;

import com.enterprise.ai.reach.sdk.annotation.ReachCapability;
import com.enterprise.ai.reach.sdk.annotation.ReachHttpOperation;
import com.enterprise.ai.reach.sdk.annotation.ReachParam;
import com.enterprise.ai.reach.sdk.annotation.ReachSideEffectLevel;
import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationClaims;
import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationToken;
import com.enterprise.ai.reach.sdk.capability.ReachHttpApiDescriptor;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.handler.WebRequestHandlerInterceptorAdapter;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ReachAiMvcInvocationInterceptorTest {

    private static final ThreadLocal<String> HOST_SECURITY_USER = new ThreadLocal<>();

    @Test
    void verifiesSignedHttpApiTokenBridgesSecurityContextAndRejectsRouteReplay() throws Exception {
        ReachAiRegistryProperties props = new ReachAiRegistryProperties();
        props.getProject().setCode("erp-core");
        props.getRegistry().setAppKey("ak_erp");
        props.getRegistry().setAppSecret("sec_erp_1234567890");

        ReachCapabilityInvocationVerifier verifier = new ReachCapabilityInvocationVerifier(props);
        ReachAiScopedSecurityContextBridge bridge = ctx -> {
            HOST_SECURITY_USER.set(ctx.getExternalUserId() + "@" + ctx.getTenantId());
            return HOST_SECURITY_USER::remove;
        };
        ReachAiMvcInvocationInterceptor interceptor = new ReachAiMvcInvocationInterceptor(
                verifier, Collections.singletonList(bridge));

        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new SampleMvcController())
                .setControllerAdvice(new ReachAiInvocationExceptionHandler())
                .addInterceptors(new WebRequestHandlerInterceptorAdapter(interceptor))
                .build();

        String qualifiedName = "http-api:erp-core:default:" + "a".repeat(64);
        String validToken = ReachAiInvocationToken.sign(
                "sec_erp_1234567890",
                ReachAiInvocationClaims.builder()
                        .projectCode("erp-core")
                        .appKey("ak_erp")
                        .capabilityName(qualifiedName)
                        .tenantId("default")
                        .externalUserId("emp_1001")
                        .userName("张工")
                        .roles(List.of("QUALITY_AUDITOR"))
                        .route("GET /api/quality/issues/42")
                        .build(),
                System.currentTimeMillis(),
                60);

        mockMvc.perform(get("/api/quality/issues/42")
                        .header(ReachAiInvocationToken.HEADER_NAME, validToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("42"))
                .andExpect(jsonPath("$.reachUser").value("emp_1001"))
                .andExpect(jsonPath("$.hostUser").value("emp_1001@default"));

        assertNull(ReachAiInvocationContextHolder.get());
        assertNull(HOST_SECURITY_USER.get());

        // Replaying the exact same valid token against a different route must fail closed with 401
        mockMvc.perform(get("/api/quality/issues/99")
                        .header(ReachAiInvocationToken.HEADER_NAME, validToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("401"));

        // Normal browser/API request without X-ReachAI-Invocation-Token passes untouched
        mockMvc.perform(get("/api/quality/issues/42"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reachUser").value("anonymous"))
                .andExpect(jsonPath("$.hostUser").value("none"));
    }

    @Test
    void classifiesReadOnlyPostPatternsWhilePreservingFailClosedDefaultAndExplicitAnnotations() {
        List<ReachHttpApiDescriptor> defaultScan = ReachSpringMvcEndpointScanner.scanClass(SampleMvcController.class);
        Map<String, String> defaultEffects = new LinkedHashMap<>();
        for (ReachHttpApiDescriptor item : defaultScan) {
            defaultEffects.put(item.getHttpMethod() + " " + item.getEndpointPath(), item.getSideEffect());
        }
        assertEquals("READ_ONLY", defaultEffects.get("GET /api/quality/issues/{id}"));
        assertEquals("WRITE", defaultEffects.get("POST /api/quality/issues/queryPage"));
        assertEquals("WRITE", defaultEffects.get("POST /api/quality/issues/save"));
        assertEquals("IRREVERSIBLE", defaultEffects.get("POST /api/quality/issues/purgeQuery"));

        List<ReachHttpApiDescriptor> configuredScan = ReachSpringMvcEndpointScanner.scanClass(
                SampleMvcController.class,
                Collections.emptyList(),
                null,
                Arrays.asList("/**/query*", "/**/list"));
        Map<String, String> configuredEffects = new LinkedHashMap<>();
        for (ReachHttpApiDescriptor item : configuredScan) {
            configuredEffects.put(item.getHttpMethod() + " " + item.getEndpointPath(), item.getSideEffect());
        }
        assertEquals("READ_ONLY", configuredEffects.get("POST /api/quality/issues/queryPage"));
        assertEquals("WRITE", configuredEffects.get("POST /api/quality/issues/save"));
        // Explicit @ReachHttpOperation always overrides path patterns
        assertEquals("IRREVERSIBLE", configuredEffects.get("POST /api/quality/issues/purgeQuery"));
    }

    @Test
    void capabilityInvokerCoercesSingleValueIntoListDtoProperty() {
        ReachCapabilityInvoker invoker = new ReachCapabilityInvoker(new Object[]{new SampleCapabilityBean()});
        Object result = invoker.invoke("filterByStatuses", Collections.singletonMap("statuses", "OPEN"));
        assertEquals(List.of("OPEN"), result);
    }

    @RestController
    @RequestMapping("/api/quality/issues")
    static class SampleMvcController {

        @GetMapping("/{id}")
        public Map<String, Object> detail(@PathVariable("id") String id) {
            ReachAiInvocationContext ctx = ReachAiInvocationContextHolder.get();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", id);
            out.put("reachUser", ctx == null ? "anonymous" : ctx.getExternalUserId());
            out.put("hostUser", HOST_SECURITY_USER.get() == null ? "none" : HOST_SECURITY_USER.get());
            return out;
        }

        @PostMapping("/queryPage")
        public Map<String, Object> queryPage() {
            return Collections.singletonMap("rows", Collections.emptyList());
        }

        @PostMapping("/save")
        public Map<String, Object> save() {
            return Collections.singletonMap("saved", Boolean.TRUE);
        }

        @PostMapping("/purgeQuery")
        @ReachHttpOperation(sideEffect = ReachSideEffectLevel.IRREVERSIBLE)
        public Map<String, Object> purgeQuery() {
            return Collections.singletonMap("purged", Boolean.TRUE);
        }
    }

    public static class StatusQuery {
        @ReachParam(description = "状态列表")
        private List<String> statuses;

        public List<String> getStatuses() {
            return statuses;
        }

        public void setStatuses(List<String> statuses) {
            this.statuses = statuses;
        }
    }

    static class SampleCapabilityBean {
        @ReachCapability(name = "filterByStatuses", sideEffect = ReachSideEffectLevel.READ)
        public List<String> filter(StatusQuery query) {
            return query.getStatuses();
        }
    }
}
