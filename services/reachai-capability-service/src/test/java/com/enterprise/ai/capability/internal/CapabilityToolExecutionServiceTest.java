package com.enterprise.ai.capability.internal;

import com.enterprise.ai.agent.capability.catalog.tool.definition.ToolDefinitionEntity;
import com.enterprise.ai.agent.capability.catalog.tool.definition.ToolDefinitionMapper;
import com.enterprise.ai.agent.registry.RegistryCredentialEntity;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationClaims;
import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationToken;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CapabilityToolExecutionServiceTest {

    @Test
    void acceptsPublicRefusalOnlyFromTheSignedReadCallbackWithTheExactEnvelope() {
        ToolDefinitionMapper mapper = mock(ToolDefinitionMapper.class);
        RegistrySecurityService security = mock(RegistrySecurityService.class);
        RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setAppKey("orders"); credential.setAppSecret("secret");
        when(security.findPrimaryActiveCredential("orders")).thenReturn(Optional.of(credential));
        var body = new java.util.concurrent.atomic.AtomicReference<>(
                "{\"success\":false,\"code\":\"CAPABILITY_BUSINESS_REFUSED\",\"publicMessage\":\"无法查询这笔订单。\"}");
        CapabilityHttpToolInvoker invoker = invocation -> {
            throw new org.springframework.web.client.HttpClientErrorException(
                    org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, "Unprocessable", body.get().getBytes(java.nio.charset.StandardCharsets.UTF_8), java.nio.charset.StandardCharsets.UTF_8);
        };
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(
                BusinessMethodExecutionFixtures.catalog(mapper), invoker, security, mock(CapabilitySourceContractGuard.class));
        ToolDefinitionEntity tool = tool("orders:queryOrder", true);
        tool.setProjectCode("orders"); tool.setSideEffect("READ_ONLY");
        tool.setEndpointPath("/reachai/capabilities/queryOrder/invoke");
        when(mapper.selectOne(any())).thenReturn(tool);
        var result = service.execute(tool.getQualifiedName(), Map.of());
        assertEquals("BUSINESS_FAILED", result.get("status"));
        assertEquals("CAPABILITY_BUSINESS_REFUSED", result.get("code"));
        assertEquals("无法查询这笔订单。", result.get("message"));
        assertNull(result.get("data"));
        tool.setSideEffect("WRITE");
        assertThrows(org.springframework.web.client.HttpClientErrorException.class, () -> service.execute(tool.getQualifiedName(), Map.of()));
        tool.setSideEffect("READ_ONLY");
        body.set("{\"success\":false,\"code\":\"CAPABILITY_BUSINESS_REFUSED\",\"message\":\"private details\"}");
        assertThrows(org.springframework.web.client.HttpClientErrorException.class, () -> service.execute(tool.getQualifiedName(), Map.of()));
    }

    @Test
    void executesEnabledHttpToolThroughInvoker() {
        ToolDefinitionMapper mapper = mock(ToolDefinitionMapper.class);
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", Map.of("orderStatus", "PAID")));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(com.enterprise.ai.capability.internal.BusinessMethodExecutionFixtures.catalog(mapper), invoker, null, mock(CapabilitySourceContractGuard.class));
        when(mapper.selectOne(any())).thenReturn(tool("orders:queryOrder", true));

        Map<String, Object> response = service.execute("orders:queryOrder",
                Map.of("input", Map.of("orderNo", "A001")));

        assertEquals(true, response.get("success"));
        assertEquals("orders:queryOrder", response.get("qualifiedName"));
        assertEquals("查询订单", response.get("toolTitle"));
        assertEquals(Map.of("orderStatus", "PAID"), response.get("data"));
        assertEquals("POST", invoker.invocation.method());
        assertEquals("http://orders/api/orders/query", invoker.invocation.url());
        assertEquals(Map.of("orderNo", "A001"), invoker.invocation.body());
    }

    @Test
    void forwardsInvocationControlsToTheOutboundTransport() {
        ToolDefinitionMapper mapper = mock(ToolDefinitionMapper.class);
        CapturingInvoker invoker = new CapturingInvoker(
                Map.of("statusCode", 200, "body", Map.of("ok", true)));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(com.enterprise.ai.capability.internal.BusinessMethodExecutionFixtures.catalog(mapper), invoker, null, mock(CapabilitySourceContractGuard.class));
        when(mapper.selectOne(any())).thenReturn(tool("orders:queryOrder", true));
        Map<String, Object> traceContext = Map.of(
                "traceparent", "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01");

        service.execute("orders:queryOrder", Map.of(
                "input", Map.of("orderNo", "A001"),
                "invocationId", "inv-7",
                "deadlineEpochMs", 123456789L,
                "idempotencyKey", "wf:inv-7",
                "traceContext", traceContext));

        assertEquals("inv-7", invoker.invocation.metadata().get("invocationId"));
        assertEquals(123456789L, invoker.invocation.metadata().get("deadlineEpochMs"));
        assertEquals("wf:inv-7", invoker.invocation.metadata().get("idempotencyKey"));
        assertEquals(traceContext, invoker.invocation.metadata().get("traceContext"));
    }

    @Test
    void marksNon200BusinessResponseAsCapabilityFailure() {
        ToolDefinitionMapper mapper = mock(ToolDefinitionMapper.class);
        CapturingInvoker invoker = new CapturingInvoker(Map.of(
                "statusCode", 200,
                "body", Map.of("code", "500", "success", false, "message", "无权查看班组")));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(com.enterprise.ai.capability.internal.BusinessMethodExecutionFixtures.catalog(mapper), invoker, null, mock(CapabilitySourceContractGuard.class));
        when(mapper.selectOne(any())).thenReturn(tool("qmssmp:team.search", true));

        Map<String, Object> response = service.execute("qmssmp:team.search", Map.of("input", Map.of()));

        assertEquals(false, response.get("success"));
        assertEquals("CAPABILITY_BUSINESS_RESPONSE_FAILED", response.get("code"));
        assertEquals("500", response.get("businessCode"));
        assertEquals("查询失败：无权查看班组", response.get("message"));
    }

    @Test
    void treatsYudaoHttp200WithForbiddenBusinessCodeAsFailure() {
        ToolDefinitionMapper mapper = mock(ToolDefinitionMapper.class);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", 403);
        body.put("msg", "没有该操作权限");
        body.put("data", null);
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", body));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(
                com.enterprise.ai.capability.internal.BusinessMethodExecutionFixtures.catalog(mapper),
                invoker, null, mock(CapabilitySourceContractGuard.class));
        when(mapper.selectOne(any())).thenReturn(tool("yudao:erpProductPage", true));

        Map<String, Object> response = service.execute("yudao:erpProductPage", Map.of("input", Map.of()));

        assertEquals(false, response.get("success"));
        assertEquals("CAPABILITY_BUSINESS_RESPONSE_FAILED", response.get("code"));
        assertEquals("403", response.get("businessCode"));
        assertTrue(String.valueOf(response.get("message")).contains("没有该操作权限"));
    }

    @Test
    void keepsStringBusinessCode200Successful() {
        ToolDefinitionMapper mapper = mock(ToolDefinitionMapper.class);
        Map<String, Object> businessBody = Map.of("code", "200", "success", true, "data", Map.of("total", 0));
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", businessBody));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(com.enterprise.ai.capability.internal.BusinessMethodExecutionFixtures.catalog(mapper), invoker, null, mock(CapabilitySourceContractGuard.class));
        when(mapper.selectOne(any())).thenReturn(tool("qmssmp:team.search", true));

        Map<String, Object> response = service.execute("qmssmp:team.search", Map.of("input", Map.of()));

        assertEquals(true, response.get("success"));
        assertEquals(businessBody, response.get("data"));
    }

    @Test
    void rejectsDisabledTool() {
        ToolDefinitionMapper mapper = mock(ToolDefinitionMapper.class);
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(
                com.enterprise.ai.capability.internal.BusinessMethodExecutionFixtures.catalog(mapper),
                invocation -> Map.of(), null, mock(CapabilitySourceContractGuard.class));
        when(mapper.selectOne(any())).thenReturn(tool("orders:queryOrder", false));

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.execute("orders:queryOrder", Map.of()));

        assertEquals("Tool definition is disabled: orders:queryOrder", ex.getMessage());
    }

    @Test
    void signedEvalPolicyRejectsWriteOrUndeclaredCapabilityBeforeInvocation() {
        ToolDefinitionMapper mapper = mock(ToolDefinitionMapper.class);
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", Map.of()));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(com.enterprise.ai.capability.internal.BusinessMethodExecutionFixtures.catalog(mapper), invoker, null, mock(CapabilitySourceContractGuard.class));
        ToolDefinitionEntity tool = tool("orders:updateOrder", true);
        tool.setSideEffect("WRITE");
        when(mapper.selectOne(any())).thenReturn(tool);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> service.execute("orders:updateOrder", Map.of(
                        "input", Map.of("orderNo", "A001"),
                        "evaluationPolicy", Map.of(
                                "mode", "READ_ONLY_EXECUTION",
                                "sideEffectPolicy", "READ_ONLY_ONLY"))));

        assertTrue(ex.getMessage().startsWith("EVAL_SIDE_EFFECT_BLOCKED"));
        assertNull(invoker.invocation);
    }

    @Test
    void signedEvalPolicyAllowsExplicitReadOnlyCapability() {
        ToolDefinitionMapper mapper = mock(ToolDefinitionMapper.class);
        CapturingInvoker invoker = new CapturingInvoker(
                Map.of("statusCode", 200, "body", Map.of("orderStatus", "PAID")));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(com.enterprise.ai.capability.internal.BusinessMethodExecutionFixtures.catalog(mapper), invoker, null, mock(CapabilitySourceContractGuard.class));
        ToolDefinitionEntity tool = tool("orders:queryOrder", true);
        tool.setSideEffect("READ_ONLY");
        when(mapper.selectOne(any())).thenReturn(tool);

        Map<String, Object> response = service.execute("orders:queryOrder", Map.of(
                "input", Map.of("orderNo", "A001"),
                "evaluationPolicy", Map.of(
                        "mode", "READ_ONLY_EXECUTION",
                        "sideEffectPolicy", "READ_ONLY_ONLY")));

        assertEquals(true, response.get("success"));
        assertEquals("orders:queryOrder", response.get("qualifiedName"));
        assertEquals("POST", invoker.invocation.method());
    }

    @Test
    void rejectsResolverWhenExactToolOrProjectConstraintDoesNotMatch() {
        ToolDefinitionMapper mapper = mock(ToolDefinitionMapper.class);
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", Map.of()));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(com.enterprise.ai.capability.internal.BusinessMethodExecutionFixtures.catalog(mapper), invoker, null, mock(CapabilitySourceContractGuard.class));
        ToolDefinitionEntity tool = tool("mall:order.resolve", true);
        tool.setProjectCode("mall");
        when(mapper.selectOne(any())).thenReturn(tool);

        IllegalStateException projectMismatch = assertThrows(IllegalStateException.class,
                () -> service.execute("mall:order.resolve", Map.of(
                        "input", Map.of(),
                        "constraints", Map.of(
                                "expectedQualifiedName", "mall:order.resolve",
                                "expectedProjectCode", "crm"))));
        assertEquals("Tool does not belong to the required project", projectMismatch.getMessage());
        assertNull(invoker.invocation);

        IllegalStateException nameMismatch = assertThrows(IllegalStateException.class,
                () -> service.execute("mall:order.resolve", Map.of(
                        "input", Map.of(),
                        "constraints", Map.of(
                                "expectedQualifiedName", "mall:customer.resolve",
                                "expectedProjectCode", "mall"))));
        assertEquals("Tool does not match the required qualified name", nameMismatch.getMessage());
        assertNull(invoker.invocation);
    }

    @Test
    void rejectsResolverWithoutCurrentUserOrSignedBusinessIdentity() {
        ToolDefinitionMapper mapper = mock(ToolDefinitionMapper.class);
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", Map.of()));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(com.enterprise.ai.capability.internal.BusinessMethodExecutionFixtures.catalog(mapper), invoker, null, mock(CapabilitySourceContractGuard.class));
        ToolDefinitionEntity tool = tool("mall:order.resolve", true);
        tool.setProjectCode("mall");
        when(mapper.selectOne(any())).thenReturn(tool);
        Map<String, Object> constraints = Map.of(
                "expectedQualifiedName", "mall:order.resolve",
                "expectedProjectCode", "mall",
                "requireUserIdentity", true,
                "requireSignedInvocation", true);

        IllegalStateException missingUser = assertThrows(IllegalStateException.class,
                () -> service.execute("mall:order.resolve", Map.of(
                        "input", Map.of(), "context", Map.of(), "constraints", constraints)));
        assertEquals("Tool invocation requires a current user identity", missingUser.getMessage());

        IllegalStateException unsigned = assertThrows(IllegalStateException.class,
                () -> service.execute("mall:order.resolve", Map.of(
                        "input", Map.of(),
                        "context", Map.of("externalUserId", "user-1"),
                        "constraints", constraints)));
        assertEquals("Tool invocation requires a signed business identity", unsigned.getMessage());
        assertNull(invoker.invocation);
    }

    @Test
    void appendsInputAsQueryStringForGetTool() {
        ToolDefinitionMapper mapper = mock(ToolDefinitionMapper.class);
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", Map.of("orderStatus", "PAID")));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(com.enterprise.ai.capability.internal.BusinessMethodExecutionFixtures.catalog(mapper), invoker, null, mock(CapabilitySourceContractGuard.class));
        ToolDefinitionEntity tool = tool("orders:queryOrder", true);
        tool.setHttpMethod("GET");
        when(mapper.selectOne(any())).thenReturn(tool);

        Map<String, Object> input = new LinkedHashMap<>();
        input.put("orderNo", "A001");
        input.put("verbose", true);
        service.execute("orders:queryOrder", Map.of("input", input));

        assertEquals("GET", invoker.invocation.method());
        assertEquals("http://orders/api/orders/query?orderNo=A001&verbose=true", invoker.invocation.url());
        assertEquals(Map.of(), invoker.invocation.body());
    }





    @Test
    void signsSdkInvocationWithRuntimePrincipal() {
        ToolDefinitionMapper mapper = mock(ToolDefinitionMapper.class);
        RegistrySecurityService securityService = mock(RegistrySecurityService.class);
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", Map.of("ok", true)));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(com.enterprise.ai.capability.internal.BusinessMethodExecutionFixtures.catalog(mapper), invoker, securityService, mock(CapabilitySourceContractGuard.class));
        ToolDefinitionEntity tool = tool("qmssmp:teamArchivePage", true);
        tool.setProjectCode("qmssmp");
        tool.setCapabilityMetadataJson("{\"businessIdentityRequired\":true}");
        when(mapper.selectOne(any())).thenReturn(tool);
        RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setProjectCode("qmssmp");
        credential.setAppKey("qmssmp");
        credential.setAppSecret("secret");
        when(securityService.findPrimaryActiveCredential("qmssmp")).thenReturn(Optional.of(credential));

        CapabilityInvocationPolicyException noIdentity = assertThrows(CapabilityInvocationPolicyException.class,
                () -> service.execute("qmssmp:teamArchivePage", Map.of("input", Map.of())));
        assertEquals("CAPABILITY_BUSINESS_IDENTITY_REQUIRED", noIdentity.code());
        assertNull(invoker.invocation);

        service.execute("qmssmp:teamArchivePage", Map.of(
                "input", Map.of("pageIndex", 1),
                "context", Map.of(
                        "externalUserId", "u-1",
                        "userName", "Alice",
                        "deptId", "dept-1",
                        "deptName", "Operations",
                        "roles", java.util.List.of("team-reader"),
                        "attributes", Map.of("region", "east"),
                        "sessionId", "s-1")));

        Map<?, ?> headers = (Map<?, ?>) invoker.invocation.metadata().get("headers");
        String token = String.valueOf(headers.get(ReachAiInvocationToken.HEADER_NAME));
        ReachAiInvocationClaims claims = ReachAiInvocationToken.verify(
                "secret", token, "qmssmp", "queryOrder", System.currentTimeMillis());
        assertEquals("u-1", claims.getExternalUserId());
        assertEquals("Alice", claims.getUserName());
        assertEquals("dept-1", claims.getDeptId());
        assertEquals("Operations", claims.getDeptName());
        assertEquals(java.util.List.of("team-reader"), claims.getRoles());
        assertEquals(Map.of("region", "east"), claims.getAttributes());
        assertEquals("s-1", claims.getSessionId());
    }

    @Test
    void signsSdkInvocationWithDeclaredCapabilityNameInsteadOfStorageName() {
        ToolDefinitionMapper mapper = mock(ToolDefinitionMapper.class);
        RegistrySecurityService securityService = mock(RegistrySecurityService.class);
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", Map.of("ok", true)));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(com.enterprise.ai.capability.internal.BusinessMethodExecutionFixtures.catalog(mapper), invoker, securityService, mock(CapabilitySourceContractGuard.class));
        ToolDefinitionEntity tool = tool("bzjs10:qmssmp.team.search", true);
        tool.setName("bzjs10_qmssmp_team_search");
        tool.setProjectCode("bzjs10");
        tool.setSourceLocation("sdk:bzjs10:qmssmp.team.search");
        when(mapper.selectOne(any())).thenReturn(tool);
        RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setProjectCode("bzjs10");
        credential.setAppKey("bzjs10");
        credential.setAppSecret("secret");
        when(securityService.findPrimaryActiveCredential("bzjs10")).thenReturn(Optional.of(credential));

        service.execute("bzjs10:qmssmp.team.search", Map.of("input", Map.of("managerName", "张三")));

        Map<?, ?> headers = (Map<?, ?>) invoker.invocation.metadata().get("headers");
        String token = String.valueOf(headers.get(ReachAiInvocationToken.HEADER_NAME));
        ReachAiInvocationClaims claims = ReachAiInvocationToken.verify(
                "secret", token, "bzjs10", "qmssmp.team.search", System.currentTimeMillis());
        assertEquals("qmssmp.team.search", claims.getCapabilityName());

        tool.setCapabilityMetadataJson("{\"implementationRevision\":\"policy-v2\"}");
        tool.setEndpointPath("/reachai/capabilities/qmssmp.team.search/revisions/policy-v2/invoke");
        service.execute("bzjs10:qmssmp.team.search", Map.of("input", Map.of("managerName", "张三")));
        String pinnedToken = ((Map<?, ?>) invoker.invocation.metadata().get("headers")).get(ReachAiInvocationToken.HEADER_NAME).toString();
        assertEquals("qmssmp.team.search/revisions/policy-v2", ReachAiInvocationToken.verify(
                "secret", pinnedToken, "bzjs10", "qmssmp.team.search/revisions/policy-v2", System.currentTimeMillis()).getCapabilityName());
        assertThrows(IllegalArgumentException.class, () -> ReachAiInvocationToken.verify(
                "secret", pinnedToken, "bzjs10", "qmssmp.team.search", System.currentTimeMillis()));
    }

    @Test
    void routesPinnedImplementationRevisionToMatchingOnlineInstance() {
        ToolDefinitionMapper mapper = mock(ToolDefinitionMapper.class);
        RegistrySecurityService securityService = mock(RegistrySecurityService.class);
        com.enterprise.ai.agent.registry.ProjectInstanceMapper instanceMapper =
                mock(com.enterprise.ai.agent.registry.ProjectInstanceMapper.class);
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", Map.of("ok", true)));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(
                com.enterprise.ai.capability.internal.BusinessMethodExecutionFixtures.catalog(mapper),
                invoker, securityService, mock(CapabilitySourceContractGuard.class));
        service.setProjectInstanceMapper(instanceMapper);

        ToolDefinitionEntity tool = tool("orders:refund.quote", true);
        tool.setProjectId(7L);
        tool.setProjectCode("orders");
        tool.setBaseUrl("http://legacy-gateway:8080");
        tool.setContextPath("");
        tool.setSourceLocation("sdk:orders:refund.quote");
        tool.setCapabilityMetadataJson("{\"implementationRevision\":\"policy-v2\"}");
        tool.setEndpointPath("/reachai/capabilities/refund.quote/revisions/policy-v2/invoke");
        when(mapper.selectOne(any())).thenReturn(tool);

        RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setProjectCode("orders");
        credential.setAppKey("orders-key");
        credential.setAppSecret("secret");
        when(securityService.findPrimaryActiveCredential("orders")).thenReturn(Optional.of(credential));

        com.enterprise.ai.agent.registry.ProjectInstanceEntity oldPod = new com.enterprise.ai.agent.registry.ProjectInstanceEntity();
        oldPod.setProjectId(7L);
        oldPod.setProjectCode("orders");
        oldPod.setBaseUrl("http://pod-v1:8080");
        oldPod.setStatus("ONLINE");
        oldPod.setLastHeartbeatAt(java.time.LocalDateTime.now());
        oldPod.setMetadataJson("{\"methodRevisions\":{\"refund.quote\":\"policy-v1\"}}");

        com.enterprise.ai.agent.registry.ProjectInstanceEntity newPod = new com.enterprise.ai.agent.registry.ProjectInstanceEntity();
        newPod.setProjectId(7L);
        newPod.setProjectCode("orders");
        newPod.setBaseUrl("http://pod-v2:8080");
        newPod.setStatus("ONLINE");
        newPod.setLastHeartbeatAt(java.time.LocalDateTime.now());
        newPod.setMetadataJson("{\"methodRevisions\":{\"refund.quote\":\"policy-v2\"}}");

        when(instanceMapper.selectList(any())).thenReturn(java.util.List.of(oldPod, newPod));

        service.execute("orders:refund.quote", Map.of("input", Map.of("orderId", "O-1")));
        assertEquals("http://pod-v2:8080/reachai/capabilities/refund.quote/revisions/policy-v2/invoke",
                invoker.invocation.url());
    }

    private ToolDefinitionEntity tool(String qualifiedName, boolean enabled) {
        ToolDefinitionEntity entity = new ToolDefinitionEntity();
        entity.setId(9L);
        entity.setName("queryOrder");
        entity.setTitle("查询订单");
        entity.setQualifiedName(qualifiedName);
        entity.setEnabled(enabled);
        entity.setHttpMethod("POST");
        entity.setBaseUrl("http://orders");
        entity.setContextPath("/api");
        entity.setEndpointPath("/orders/query");
        entity.setRequestBodyType("json");
        entity.setResponseType("json");
        return entity;
    }


    private static final class CapturingInvoker implements CapabilityHttpToolInvoker {
        private final Map<String, Object> response;
        private CapabilityHttpToolInvocation invocation;

        private CapturingInvoker(Map<String, Object> response) {
            this.response = response;
        }

        @Override
        public Map<String, Object> invoke(CapabilityHttpToolInvocation invocation) {
            this.invocation = invocation;
            return response;
        }
    }
}
