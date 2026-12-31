package com.enterprise.ai.reach.spring;

import com.enterprise.ai.reach.sdk.annotation.ReachCapability;
import com.enterprise.ai.reach.sdk.annotation.ReachParam;
import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationClaims;
import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationToken;
import com.enterprise.ai.reach.sdk.auth.ReachAiSignatureHeaders;
import com.enterprise.ai.reach.sdk.auth.ReachAiSigner;
import com.enterprise.ai.reach.sdk.client.ReachAiClientConfig;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ReachCapabilityEndpointTest {

    @Test
    void returnsOpaqueForbiddenForSpringSecurityDenialsOnly() throws Exception {
        class PolicyDenied extends AccessDeniedException {
            PolicyDenied() { super("private rule"); }
        }
        class Orders {
            @ReachCapability(name = "readOrder", sideEffect = com.enterprise.ai.reach.sdk.annotation.ReachSideEffectLevel.READ)
            public void readOrder() { throw new AccessDeniedException("private order"); }
            @ReachCapability(name = "createOrder")
            public void createOrder() { throw new PolicyDenied(); }
            @ReachCapability(name = "otherFailure")
            public void otherFailure() { throw new IllegalStateException("AccessDeniedException", new PolicyDenied()); }
        }
        var endpoint = new ReachCapabilityEndpoint(new ReachCapabilityInvoker(new Object[]{new Orders()}),
                new ReachCapabilityInvocationVerifier(invocationProperties()), Collections.emptyList());
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(endpoint)
                .setControllerAdvice(new HostExceptionAdvice()).build();
        for (String name : new String[]{"readOrder", "createOrder", "otherFailure"}) {
            String token = ReachAiInvocationToken.sign("secret", ReachAiInvocationClaims.builder()
                    .projectCode("bzsdk").appKey("demo-key").capabilityName(name).build(), System.currentTimeMillis(), 120);
            var result = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .post("/reachai/capabilities/{name}/invoke", name)
                    .header(ReachAiInvocationToken.HEADER_NAME, token)
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{}")).andReturn();
            boolean denied = !"otherFailure".equals(name);
            assertEquals(denied ? 403 : 500, result.getResponse().getStatus());
            var response = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readValue(result.getResponse().getContentAsByteArray(), Map.class);
            assertEquals(denied
                    ? Map.of("success", false, "code", "CAPABILITY_ACCESS_DENIED", "message", "当前员工无权执行此业务操作")
                    : Map.of("success", false, "code", "CAPABILITY_EXECUTION_FAILED", "message", "业务方法执行失败"),
                    response);
        }
    }

    @Test
    void exposesOnlyExplicitRefusalsFromSignedReadOnlyCallbacks() {
        final class Orders {
            @ReachCapability(name = "lookup", sideEffect = com.enterprise.ai.reach.sdk.annotation.ReachSideEffectLevel.READ)
            public String lookup() { throw new com.enterprise.ai.reach.sdk.capability.ReachBusinessRefusal("无法查询这笔订单。"); }
            @ReachCapability(name = "cancel")
            public String cancel() { return lookup(); }
        }
        Orders orders = new Orders();
        ReachCapabilityInvoker invoker = new ReachCapabilityInvoker(new Object[]{orders});
        ReachCapabilityEndpoint endpoint = new ReachCapabilityEndpoint(invoker,
                new ReachCapabilityInvocationVerifier(invocationProperties()), Collections.<ReachAiSecurityContextBridge>emptyList());
        java.util.function.Function<String, String> token = subject -> ReachAiInvocationToken.sign("secret",
                ReachAiInvocationClaims.builder().projectCode("bzsdk").appKey("demo-key").capabilityName(subject).build(),
                System.currentTimeMillis(), 120);
        org.springframework.http.ResponseEntity<?> refused = (org.springframework.http.ResponseEntity<?>)
                endpoint.invoke("lookup", token.apply("lookup"), Collections.emptyMap());
        assertEquals(422, refused.getStatusCodeValue());
        assertEquals("无法查询这笔订单。", ((Map<?, ?>) refused.getBody()).get("publicMessage"));
        org.springframework.http.ResponseEntity<?> opaque = (org.springframework.http.ResponseEntity<?>)
                endpoint.invoke("cancel", token.apply("cancel"), Collections.emptyMap());
        assertEquals(500, opaque.getStatusCodeValue());
        assertEquals(false, ((Map<?, ?>) opaque.getBody()).containsKey("publicMessage"));
        assertThrows(ReachAiInvocationUnauthorizedException.class, () -> endpoint.invoke("lookup", null, Collections.emptyMap()));
        assertThrows(IllegalArgumentException.class, () -> new com.enterprise.ai.reach.sdk.capability.ReachBusinessRefusal("<script>"));
    }

    @Test
    void capabilityExceptionCannotBeTurnedIntoHttpSuccessByHostAdvice() throws Exception {
        ReachCapabilityEndpoint endpoint = new ReachCapabilityEndpoint(
                new ReachCapabilityInvoker(new Object[]{new FailingCapability()}),
                new ReachCapabilityInvocationVerifier(invocationProperties()), Collections.emptyList());
        org.springframework.test.web.servlet.MockMvc mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders
                .standaloneSetup(endpoint).setControllerAdvice(new HostExceptionAdvice()).build();
        org.springframework.test.web.servlet.MvcResult result = mvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/reachai/capabilities/fail/invoke")
                        .header(ReachAiInvocationToken.HEADER_NAME, signedToken("fail"))
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().is5xxServerError())
                .andReturn();
        com.fasterxml.jackson.databind.JsonNode body = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(result.getResponse().getContentAsByteArray());
        assertEquals(false, body.path("success").asBoolean(true));
        org.junit.jupiter.api.Assertions.assertFalse(body.toString().contains("sensitive detail"));
    }

    @Test
    void verifiesRuleRevisionAgainstTheSignedRouteAndTheLocalBeanBeforeExecution() {
        final class Refunds {
            int calls;
            @ReachCapability(name = "refund.quote", implementationRevision = "v2")
            public int quote() { calls++; return 42; }
        }
        Refunds refunds = new Refunds();
        ReachCapabilityEndpoint endpoint = new ReachCapabilityEndpoint(new ReachCapabilityInvoker(new Object[]{refunds}),
                new ReachCapabilityInvocationVerifier(invocationProperties()), Collections.<ReachAiSecurityContextBridge>emptyList());
        java.util.function.Function<String, String> token = subject -> ReachAiInvocationToken.sign("secret",
                ReachAiInvocationClaims.builder().projectCode("bzsdk").appKey("demo-key").capabilityName(subject).build(),
                System.currentTimeMillis(), 120);
        Map<String, Object> input = Collections.emptyMap();
        String old = token.apply("refund.quote/revisions/v1");
        String current = token.apply("refund.quote/revisions/v2");
        assertEquals(409, ((org.springframework.http.ResponseEntity<?>) endpoint.invokeRevision("refund.quote", "v1", old, input)).getStatusCodeValue());
        assertEquals(409, ((org.springframework.http.ResponseEntity<?>) endpoint.invoke("refund.quote", token.apply("refund.quote"), input)).getStatusCodeValue());
        assertThrows(ReachAiInvocationUnauthorizedException.class, () -> endpoint.invokeRevision("refund.quote", "v2", old, input));
        assertThrows(ReachAiInvocationUnauthorizedException.class, () -> endpoint.invoke("refund.quote", current, input));
        assertEquals(0, refunds.calls);
        assertEquals(42, endpoint.invokeRevision("refund.quote", "v2", current, input));
        assertEquals(1, refunds.calls);
        ReachAiRegistryClient registry = new ReachAiRegistryClient(invocationProperties(),
                null, new ReachAiRegistryClientTest.RecordingTransport());
        Map<String, Object> declaration = registry.capabilityRegistrations(
                com.enterprise.ai.reach.sdk.capability.ReachCapabilityScanner.scanClasses(Refunds.class)).get(0);
        assertEquals("/reachai/capabilities/refund.quote/revisions/v2/invoke", declaration.get("endpointPath"));
        assertEquals("v2", ((Map<?, ?>) declaration.get("metadata")).get("implementationRevision"));
    }

    @Test
    void delegatesInvokeRequestToCapabilityInvoker() {
        ReachCapabilityEndpoint endpoint = new ReachCapabilityEndpoint(
                new ReachCapabilityInvoker(new Object[]{new ContractCapability()}),
                new ReachCapabilityInvocationVerifier(invocationProperties()), Collections.emptyList());
        Map<String, Object> arguments = new LinkedHashMap<String, Object>();
        arguments.put("contractNo", "HT-002");

        Object result = endpoint.invoke("contract.query", signedToken("contract.query"), arguments);

        assertEquals("contract:HT-002", result);
    }

    @Test
    void rejectsInvocationWithoutReachAiInvocationToken() {
        ReachAiRegistryProperties properties = invocationProperties();
        ReachCapabilityEndpoint endpoint = new ReachCapabilityEndpoint(
                new ReachCapabilityInvoker(new Object[]{new ContractCapability()}),
                new ReachCapabilityInvocationVerifier(properties),
                Collections.<ReachAiSecurityContextBridge>emptyList());

        Map<String, Object> arguments = new LinkedHashMap<String, Object>();
        arguments.put("contractNo", "HT-002");

        assertThrows(ReachAiInvocationUnauthorizedException.class, () -> endpoint.invoke(
                "contract.query", null, arguments));
    }

    @Test
    void verifiesInvocationTokenAndExposesDelegatedUserContext() {
        ReachAiRegistryProperties properties = invocationProperties();
        AtomicReference<ReachAiInvocationContext> bridged = new AtomicReference<ReachAiInvocationContext>();
        ReachCapabilityEndpoint endpoint = new ReachCapabilityEndpoint(
                new ReachCapabilityInvoker(new Object[]{new ContextAwareCapability()}),
                new ReachCapabilityInvocationVerifier(properties),
                Collections.<ReachAiSecurityContextBridge>singletonList(new ReachAiSecurityContextBridge() {
                    @Override
                    public Object runWith(ReachAiInvocationContext context, Invocation invocation) throws Exception {
                        bridged.set(context);
                        return invocation.proceed();
                    }
                }));
        String token = ReachAiInvocationToken.sign("secret", ReachAiInvocationClaims.builder()
                .projectCode("bzsdk")
                .appKey("demo-key")
                .capabilityName("contract.context")
                .externalUserId("ADMIN001")
                .globalUserId("emp-0001")
                .agentId("team-agent")
                .sessionId("session-1")
                .traceId("trace-1")
                .roles(Collections.singletonList("admin"))
                .build(), System.currentTimeMillis(), 120);

        Object result = endpoint.invoke("contract.context", token, Collections.<String, Object>emptyMap());

        assertEquals("ADMIN001|team-agent", result);
        assertEquals("ADMIN001", bridged.get().getExternalUserId());
        assertEquals("team-agent", bridged.get().getAgentId());
    }

    @Test
    void syncEndpointVerifiesPlatformSignatureBeforeScanning() {
        ReachAiRegistryProperties properties = registryProperties();
        RecordingRegistryClient registryClient = new RecordingRegistryClient(properties);
        ReachCapabilitySyncEndpoint endpoint = new ReachCapabilitySyncEndpoint(
                registryClient,
                new ReachAiRegistryRequestVerifier(properties));
        ReachAiSignatureHeaders headers = ReachAiSigner.sign(registryClientConfig(properties),
                String.valueOf(System.currentTimeMillis()), "nonce-1");

        ReachAiRegistryClient.ManualCapabilitySyncResponse response = endpoint.sync(
                headers.getAppKey(),
                headers.getTimestamp(),
                headers.getNonce(),
                headers.getSignature());

        assertEquals(1, registryClient.scanCalls);
        assertEquals(2, response.getCapabilityCount());
        assertEquals(ReachAiRegistryClient.CALLBACK_SYNC_SOURCE, registryClient.lastSyncSource);
    }

    @Test
    void syncEndpointRejectsInvalidPlatformSignature() {
        ReachAiRegistryProperties properties = registryProperties();
        RecordingRegistryClient registryClient = new RecordingRegistryClient(properties);
        ReachCapabilitySyncEndpoint endpoint = new ReachCapabilitySyncEndpoint(
                registryClient,
                new ReachAiRegistryRequestVerifier(properties));

        assertThrows(ReachAiInvocationUnauthorizedException.class, () -> endpoint.sync(
                "bad-key",
                String.valueOf(System.currentTimeMillis()),
                "nonce-1",
                "bad-signature"));
        assertEquals(0, registryClient.scanCalls);
    }

    @Test
    void syncEndpointRejectsReplayOfAnAcceptedSignedRequest() {
        ReachAiRegistryProperties properties = registryProperties();
        RecordingRegistryClient registryClient = new RecordingRegistryClient(properties);
        ReachAiRegistryRequestVerifier verifier = new ReachAiRegistryRequestVerifier(properties);
        ReachCapabilitySyncEndpoint endpoint = new ReachCapabilitySyncEndpoint(
                registryClient,
                verifier);
        ReachAiSignatureHeaders headers = ReachAiSigner.sign(registryClientConfig(properties),
                String.valueOf(System.currentTimeMillis()), "nonce-replay");

        endpoint.sync(
                headers.getAppKey(),
                headers.getTimestamp(),
                headers.getNonce(),
                headers.getSignature());

        assertThrows(ReachAiInvocationUnauthorizedException.class, () -> endpoint.sync(
                headers.getAppKey(),
                headers.getTimestamp(),
                headers.getNonce(),
                headers.getSignature()));
        assertEquals(1, registryClient.scanCalls);
    }

    static String signedToken(String name) {
        return ReachAiInvocationToken.sign("secret", ReachAiInvocationClaims.builder()
                .projectCode("bzsdk").appKey("demo-key").capabilityName(name).build(), System.currentTimeMillis(), 120);
    }

    static ReachAiRegistryProperties invocationProperties() {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getProject().setCode("bzsdk");
        properties.getRegistry().setAppKey("demo-key");
        properties.getRegistry().setAppSecret("secret");
        return properties;
    }

    private ReachAiRegistryProperties registryProperties() {
        ReachAiRegistryProperties properties = new ReachAiRegistryProperties();
        properties.getProject().setCode("bzsdk");
        properties.getRegistry().setUrl("https://reachai.example.com");
        properties.getRegistry().setAppKey("demo-key");
        properties.getRegistry().setAppSecret("secret");
        return properties;
    }

    private ReachAiClientConfig registryClientConfig(ReachAiRegistryProperties properties) {
        return ReachAiClientConfig.builder()
                .endpoint(properties.getRegistry().getUrl())
                .projectCode(properties.getProject().getCode())
                .appKey(properties.getRegistry().getAppKey())
                .appSecret(properties.getRegistry().getAppSecret())
                .build();
    }

    @org.springframework.web.bind.annotation.RestControllerAdvice
    static class HostExceptionAdvice {
        @org.springframework.web.bind.annotation.ExceptionHandler(Exception.class)
        public Map<String, Object> handle(Exception ex) {
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("resultCode", 500);
            result.put("message", "host error");
            return result;
        }
    }

    static class FailingCapability {
        @ReachCapability(name = "fail")
        public String fail() { throw new IllegalArgumentException("sensitive detail"); }
    }

    static class ContractCapability {
        @ReachCapability(name = "contract.query")
        public String query(@ReachParam(name = "contractNo", required = true) String contractNo) {
            return "contract:" + contractNo;
        }
    }

    static class ContextAwareCapability {
        @ReachCapability(name = "contract.context")
        public String query() {
            ReachAiInvocationContext context = ReachAiInvocationContextHolder.getRequired();
            return context.getExternalUserId() + "|" + context.getAgentId();
        }
    }

    static class RecordingRegistryClient extends ReachAiRegistryClient {
        private int scanCalls;
        private String lastSyncSource;

        RecordingRegistryClient(ReachAiRegistryProperties properties) {
            super(properties, new ReachCapabilityBeanScanner(new Object[0]), new ReachAiRegistryClientTest.RecordingTransport());
        }

        @Override
        public ManualCapabilitySyncResponse scanAndSyncCapabilities() {
            scanCalls++;
            return new ManualCapabilitySyncResponse("instance-1", 2, 0, "{}");
        }

        @Override
        ManualCapabilitySyncResponse scanAndSyncCapabilitiesFromPlatformCallback() {
            scanCalls++;
            lastSyncSource = ReachAiRegistryClient.CALLBACK_SYNC_SOURCE;
            return new ManualCapabilitySyncResponse("instance-1", 2, 0, "{}");
        }
    }
}
