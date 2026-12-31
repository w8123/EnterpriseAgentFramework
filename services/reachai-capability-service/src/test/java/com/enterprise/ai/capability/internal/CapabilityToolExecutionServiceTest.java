package com.enterprise.ai.capability.internal;

import com.enterprise.ai.common.capability.CapabilityInvocationRequest;

import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodCatalogService;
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
        var methods = mock(BusinessMethodCatalogService.class);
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
                methods, invoker, security, mock(CapabilitySourceContractGuard.class));
        var tool = new BusinessMethodExecutionFixtures("orders:queryOrder");
        tool.sideEffect = "READ_ONLY";
        tool.endpointPath = "/reachai/capabilities/queryOrder/invoke";
        when(methods.find(tool.qualifiedName)).thenAnswer(call -> Optional.of(tool.definition()));
        var result = service.execute(CapabilityInvocationRequest.fromRuntime(tool.qualifiedName, Map.of()));
        assertEquals("BUSINESS_FAILED", result.get("status"));
        assertEquals("CAPABILITY_BUSINESS_REFUSED", result.get("code"));
        assertEquals("无法查询这笔订单。", result.get("message"));
        assertNull(result.get("data"));
        tool.sideEffect = "WRITE";
        assertThrows(org.springframework.web.client.HttpClientErrorException.class, () -> service.execute(CapabilityInvocationRequest.fromRuntime(tool.qualifiedName, Map.of())));
        tool.sideEffect = "READ_ONLY";
        body.set("{\"success\":false,\"code\":\"CAPABILITY_BUSINESS_REFUSED\",\"message\":\"private details\"}");
        assertThrows(org.springframework.web.client.HttpClientErrorException.class, () -> service.execute(CapabilityInvocationRequest.fromRuntime(tool.qualifiedName, Map.of())));
    }

    @Test
    void executesEnabledHttpToolThroughInvoker() {
        var methods = mock(BusinessMethodCatalogService.class);
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", Map.of("orderStatus", "PAID")));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(methods, invoker, null, mock(CapabilitySourceContractGuard.class));
        var tool = new BusinessMethodExecutionFixtures("orders:queryOrder");
        when(methods.find(tool.qualifiedName)).thenReturn(Optional.of(tool.definition()));

        Map<String, Object> response = service.execute(CapabilityInvocationRequest.fromRuntime("orders:queryOrder",
                Map.of("input", Map.of("orderNo", "A001"))));

        assertEquals(true, response.get("success"));
        assertEquals("orders:queryOrder", response.get("qualifiedName"));
        assertEquals("查询订单", response.get("toolTitle"));
        assertEquals(Map.of("orderStatus", "PAID"), response.get("data"));
        assertEquals("POST", invoker.invocation.method());
        assertEquals("http://orders/api/orders/query", invoker.invocation.url());
        assertEquals(Map.of("orderNo", "A001"), invoker.invocation.payload());
    }

    @Test
    void forwardsInvocationControlsToTheOutboundTransport() {
        var methods = mock(BusinessMethodCatalogService.class);
        CapturingInvoker invoker = new CapturingInvoker(
                Map.of("statusCode", 200, "body", Map.of("ok", true)));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(methods, invoker, null, mock(CapabilitySourceContractGuard.class));
        var tool = new BusinessMethodExecutionFixtures("orders:queryOrder");
        when(methods.find(tool.qualifiedName)).thenReturn(Optional.of(tool.definition()));
        Map<String, Object> traceContext = Map.of(
                "traceparent", "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01");

        service.execute(CapabilityInvocationRequest.fromRuntime("orders:queryOrder", Map.of(
                "input", Map.of("orderNo", "A001"),
                "invocationId", "inv-7",
                "deadlineEpochMs", 123456789L,
                "idempotencyKey", "wf:inv-7",
                "traceContext", traceContext)));

        assertEquals("inv-7", invoker.invocation.metadata().get("invocationId"));
        assertEquals(123456789L, invoker.invocation.metadata().get("deadlineEpochMs"));
        assertEquals("wf:inv-7", invoker.invocation.metadata().get("idempotencyKey"));
        assertEquals(traceContext, invoker.invocation.metadata().get("traceContext"));
    }

    @Test
    void marksNon200BusinessResponseAsCapabilityFailure() {
        var methods = mock(BusinessMethodCatalogService.class);
        CapturingInvoker invoker = new CapturingInvoker(Map.of(
                "statusCode", 200,
                "body", Map.of("code", "500", "success", false, "message", "无权查看班组")));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(methods, invoker, null, mock(CapabilitySourceContractGuard.class));
        var tool = new BusinessMethodExecutionFixtures("demoqa:team.search");
        when(methods.find(tool.qualifiedName)).thenReturn(Optional.of(tool.definition()));

        Map<String, Object> response = service.execute(CapabilityInvocationRequest.fromRuntime("demoqa:team.search", Map.of("input", Map.of())));

        assertEquals(false, response.get("success"));
        assertEquals("CAPABILITY_BUSINESS_RESPONSE_FAILED", response.get("code"));
        assertEquals("500", response.get("businessCode"));
        assertEquals("查询失败：无权查看班组", response.get("message"));
    }

    @Test
    void treatsYudaoHttp200WithForbiddenBusinessCodeAsFailure() {
        var methods = mock(BusinessMethodCatalogService.class);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", 403);
        body.put("msg", "没有该操作权限");
        body.put("data", null);
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", body));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(
                methods,
                invoker, null, mock(CapabilitySourceContractGuard.class));
        var tool = new BusinessMethodExecutionFixtures("yudao:erpProductPage");
        when(methods.find(tool.qualifiedName)).thenReturn(Optional.of(tool.definition()));

        Map<String, Object> response = service.execute(CapabilityInvocationRequest.fromRuntime("yudao:erpProductPage", Map.of("input", Map.of())));

        assertEquals(false, response.get("success"));
        assertEquals("CAPABILITY_BUSINESS_RESPONSE_FAILED", response.get("code"));
        assertEquals("403", response.get("businessCode"));
        assertTrue(String.valueOf(response.get("message")).contains("没有该操作权限"));
    }

    @Test
    void keepsStringBusinessCode200Successful() {
        var methods = mock(BusinessMethodCatalogService.class);
        Map<String, Object> businessBody = Map.of("code", "200", "success", true, "data", Map.of("total", 0));
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", businessBody));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(methods, invoker, null, mock(CapabilitySourceContractGuard.class));
        var tool = new BusinessMethodExecutionFixtures("demoqa:team.search");
        when(methods.find(tool.qualifiedName)).thenReturn(Optional.of(tool.definition()));

        Map<String, Object> response = service.execute(CapabilityInvocationRequest.fromRuntime("demoqa:team.search", Map.of("input", Map.of())));

        assertEquals(true, response.get("success"));
        assertEquals(businessBody, response.get("data"));
    }

    @Test
    void rejectsDisabledTool() {
        var methods = mock(BusinessMethodCatalogService.class);
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(
                methods,
                invocation -> Map.of(), null, mock(CapabilitySourceContractGuard.class));
        var tool = new BusinessMethodExecutionFixtures("orders:queryOrder");
        tool.enabled = false;
        when(methods.find(tool.qualifiedName)).thenReturn(Optional.of(tool.definition()));

        CapabilityInvocationPolicyException ex = assertThrows(CapabilityInvocationPolicyException.class,
                () -> service.execute(CapabilityInvocationRequest.fromRuntime("orders:queryOrder", Map.of())));

        assertEquals("CAPABILITY_TOOL_DISABLED", ex.code());
    }

    @Test
    void signedEvalPolicyRejectsWriteOrUndeclaredCapabilityBeforeInvocation() {
        var methods = mock(BusinessMethodCatalogService.class);
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", Map.of()));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(methods, invoker, null, mock(CapabilitySourceContractGuard.class));
        var tool = new BusinessMethodExecutionFixtures("orders:updateOrder");
        tool.sideEffect = "WRITE";
        when(methods.find(tool.qualifiedName)).thenAnswer(call -> Optional.of(tool.definition()));

        CapabilityInvocationPolicyException ex = assertThrows(CapabilityInvocationPolicyException.class,
                () -> service.execute(CapabilityInvocationRequest.fromRuntime("orders:updateOrder", Map.of(
                        "input", Map.of("orderNo", "A001"),
                        "evaluationPolicy", Map.of(
                                "mode", "READ_ONLY_EXECUTION",
                                "sideEffectPolicy", "READ_ONLY_ONLY")))));

        assertEquals("CAPABILITY_EVAL_SIDE_EFFECT_BLOCKED", ex.code());
        assertNull(invoker.invocation);
    }

    @Test
    void signedEvalPolicyAllowsExplicitReadOnlyCapability() {
        var methods = mock(BusinessMethodCatalogService.class);
        CapturingInvoker invoker = new CapturingInvoker(
                Map.of("statusCode", 200, "body", Map.of("orderStatus", "PAID")));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(methods, invoker, null, mock(CapabilitySourceContractGuard.class));
        var tool = new BusinessMethodExecutionFixtures("orders:queryOrder");
        tool.sideEffect = "READ_ONLY";
        when(methods.find(tool.qualifiedName)).thenAnswer(call -> Optional.of(tool.definition()));

        Map<String, Object> response = service.execute(CapabilityInvocationRequest.fromRuntime("orders:queryOrder", Map.of(
                "input", Map.of("orderNo", "A001"),
                "evaluationPolicy", Map.of(
                        "mode", "READ_ONLY_EXECUTION",
                        "sideEffectPolicy", "READ_ONLY_ONLY"))));

        assertEquals(true, response.get("success"));
        assertEquals("orders:queryOrder", response.get("qualifiedName"));
        assertEquals("POST", invoker.invocation.method());
    }

    @Test
    void executionPinRequiresCredentialsEvenForReadOnlyMethodsAndCannotMatchANullRevision() {
        var methods = mock(BusinessMethodCatalogService.class);
        var tool = new BusinessMethodExecutionFixtures("orders:queryOrder");
        tool.sideEffect = "READ_ONLY";
        when(methods.find(tool.qualifiedName)).thenAnswer(call -> Optional.of(tool.definition()));
        var invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", Map.of()));
        var guard = mock(CapabilitySourceContractGuard.class);
        var security = mock(RegistrySecurityService.class);
        var incomplete = new RegistryCredentialEntity();
        incomplete.setAppSecret(" ");
        when(security.findPrimaryActiveCredential("orders")).thenReturn(Optional.of(incomplete));
        var pin = new LinkedHashMap<String, Object>();
        pin.put("expectedExecutionRevision", tool.executionRevision());
        for (var service : java.util.List.of(new CapabilityToolExecutionService(methods, invoker, null, guard),
                new CapabilityToolExecutionService(methods, invoker, security, guard))) {
            var rejected = assertThrows(CapabilityInvocationPolicyException.class,
                    () -> service.execute(CapabilityInvocationRequest.fromRuntime("orders:queryOrder", Map.of("constraints", pin))));
            assertEquals("BUSINESS_METHOD_EXECUTION_BINDING_CHANGED", rejected.code());
        }
        pin.put("expectedExecutionRevision", null);
        var service = new CapabilityToolExecutionService(methods, invoker, security, guard);
        assertThrows(CapabilityInvocationPolicyException.class,
                () -> service.execute(CapabilityInvocationRequest.fromRuntime("orders:queryOrder", Map.of("constraints", pin))));
        assertNull(invoker.invocation);
    }

    @Test
    void unpinnedReadCanRemainAnonymousButVersionedCallbackStillRequiresSigning() {
        var methods = mock(BusinessMethodCatalogService.class);
        var tool = new BusinessMethodExecutionFixtures("orders:queryOrder");
        tool.sideEffect = "READ_ONLY";
        when(methods.find(tool.qualifiedName)).thenAnswer(call -> Optional.of(tool.definition()));
        var security = mock(RegistrySecurityService.class);
        when(security.findPrimaryActiveCredential("orders")).thenReturn(Optional.empty());
        var invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", Map.of("ok", true)));
        var service = new CapabilityToolExecutionService(methods,
                invoker, security, mock(CapabilitySourceContractGuard.class));
        var result = service.execute(CapabilityInvocationRequest.fromRuntime("orders:queryOrder", Map.of("constraints", Map.of("expectedProjectCode", "orders"),
                "evaluationPolicy", Map.of("mode", "READ_ONLY_EXECUTION"))));
        assertEquals(true, result.get("success"));
        assertNull(invoker.invocation.metadata().get("headers"));

        invoker.invocation = null;
        tool.metadata = Map.of("implementationRevision", "policy-v2");
        tool.endpointPath = "/reachai/capabilities/queryOrder/revisions/policy-v2/invoke";
        var rejected = assertThrows(CapabilityInvocationPolicyException.class,
                () -> service.execute(CapabilityInvocationRequest.fromRuntime("orders:queryOrder", Map.of())));
        assertEquals("BUSINESS_METHOD_EXECUTION_BINDING_CHANGED", rejected.code());
        assertNull(invoker.invocation);
    }

    @Test
    void rejectsResolverWhenExactToolOrProjectConstraintDoesNotMatch() {
        var methods = mock(BusinessMethodCatalogService.class);
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", Map.of()));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(methods, invoker, null, mock(CapabilitySourceContractGuard.class));
        var tool = new BusinessMethodExecutionFixtures("mall:order.resolve");
        when(methods.find(tool.qualifiedName)).thenAnswer(call -> Optional.of(tool.definition()));

        CapabilityInvocationPolicyException projectMismatch = assertThrows(CapabilityInvocationPolicyException.class,
                () -> service.execute(CapabilityInvocationRequest.fromRuntime("mall:order.resolve", Map.of(
                        "input", Map.of(),
                        "constraints", Map.of(
                                "expectedQualifiedName", "mall:order.resolve",
                                "expectedProjectCode", "crm")))));
        assertEquals("CAPABILITY_POLICY_PROJECT_MISMATCH", projectMismatch.code());
        assertNull(invoker.invocation);

        CapabilityInvocationPolicyException nameMismatch = assertThrows(CapabilityInvocationPolicyException.class,
                () -> service.execute(CapabilityInvocationRequest.fromRuntime("mall:order.resolve", Map.of(
                        "input", Map.of(),
                        "constraints", Map.of(
                                "expectedQualifiedName", "mall:customer.resolve",
                                "expectedProjectCode", "mall")))));
        assertEquals("CAPABILITY_POLICY_QUALIFIED_NAME_MISMATCH", nameMismatch.code());
        assertNull(invoker.invocation);
    }

    @Test
    void rejectsResolverWithoutCurrentUserOrSignedBusinessIdentity() {
        var methods = mock(BusinessMethodCatalogService.class);
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", Map.of()));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(methods, invoker, null, mock(CapabilitySourceContractGuard.class));
        var tool = new BusinessMethodExecutionFixtures("mall:order.resolve");
        when(methods.find(tool.qualifiedName)).thenAnswer(call -> Optional.of(tool.definition()));
        Map<String, Object> constraints = Map.of(
                "expectedQualifiedName", "mall:order.resolve",
                "expectedProjectCode", "mall",
                "requireUserIdentity", true,
                "requireSignedInvocation", true);

        CapabilityInvocationPolicyException missingUser = assertThrows(CapabilityInvocationPolicyException.class,
                () -> service.execute(CapabilityInvocationRequest.fromRuntime("mall:order.resolve", Map.of(
                        "input", Map.of(), "context", Map.of(), "constraints", constraints))));
        assertEquals("CAPABILITY_IDENTITY_REQUIRED", missingUser.code());

        CapabilityInvocationPolicyException unsigned = assertThrows(CapabilityInvocationPolicyException.class,
                () -> service.execute(CapabilityInvocationRequest.fromRuntime("mall:order.resolve", Map.of(
                        "input", Map.of(),
                        "context", Map.of("externalUserId", "user-1"),
                        "constraints", constraints))));
        assertEquals("Tool invocation requires a signed business identity", unsigned.getMessage());
        assertNull(invoker.invocation);
    }

    @Test
    void appendsInputAsQueryStringForGetTool() {
        var methods = mock(BusinessMethodCatalogService.class);
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", Map.of("orderStatus", "PAID")));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(methods, invoker, null, mock(CapabilitySourceContractGuard.class));
        var tool = new BusinessMethodExecutionFixtures("orders:queryOrder");
        tool.httpMethod = "GET";
        when(methods.find(tool.qualifiedName)).thenAnswer(call -> Optional.of(tool.definition()));

        Map<String, Object> input = new LinkedHashMap<>();
        input.put("orderNo", "A001");
        input.put("verbose", true);
        service.execute(CapabilityInvocationRequest.fromRuntime("orders:queryOrder", Map.of("input", input)));

        assertEquals("GET", invoker.invocation.method());
        assertEquals("http://orders/api/orders/query?orderNo=A001&verbose=true", invoker.invocation.url());
        assertEquals(Map.of(), invoker.invocation.payload());
    }





    @Test
    void signsSdkInvocationWithRuntimePrincipal() {
        var methods = mock(BusinessMethodCatalogService.class);
        RegistrySecurityService securityService = mock(RegistrySecurityService.class);
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", Map.of("ok", true)));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(methods, invoker, securityService, mock(CapabilitySourceContractGuard.class));
        var tool = new BusinessMethodExecutionFixtures("demoqa:teamArchivePage");
        tool.metadata = Map.of("businessIdentityRequired", true);
        when(methods.find(tool.qualifiedName)).thenAnswer(call -> Optional.of(tool.definition()));
        RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setProjectCode("demoqa");
        credential.setAppKey("demoqa");
        credential.setAppSecret("secret");
        when(securityService.findPrimaryActiveCredential("demoqa")).thenReturn(Optional.of(credential));

        CapabilityInvocationPolicyException noIdentity = assertThrows(CapabilityInvocationPolicyException.class,
                () -> service.execute(CapabilityInvocationRequest.fromRuntime("demoqa:teamArchivePage", Map.of("input", Map.of()))));
        assertEquals("CAPABILITY_BUSINESS_IDENTITY_REQUIRED", noIdentity.code());
        assertNull(invoker.invocation);

        service.execute(CapabilityInvocationRequest.fromRuntime("demoqa:teamArchivePage", Map.of(
                "input", Map.of("pageIndex", 1),
                "context", Map.of(
                        "externalUserId", "u-1",
                        "userName", "Alice",
                        "deptId", "dept-1",
                        "deptName", "Operations",
                        "roles", java.util.List.of("team-reader"),
                        "attributes", Map.of("region", "east"),
                        "sessionId", "s-1"))));

        Map<?, ?> headers = (Map<?, ?>) invoker.invocation.metadata().get("headers");
        String token = String.valueOf(headers.get(ReachAiInvocationToken.HEADER_NAME));
        ReachAiInvocationClaims claims = ReachAiInvocationToken.verify(
                "secret", token, "demoqa", "teamArchivePage", System.currentTimeMillis());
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
        var methods = mock(BusinessMethodCatalogService.class);
        RegistrySecurityService securityService = mock(RegistrySecurityService.class);
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", Map.of("ok", true)));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(methods, invoker, securityService, mock(CapabilitySourceContractGuard.class));
        var tool = new BusinessMethodExecutionFixtures("bzjs10:demoqa.team.search");
        when(methods.find(tool.qualifiedName)).thenAnswer(call -> Optional.of(tool.definition()));
        RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setProjectCode("bzjs10");
        credential.setAppKey("bzjs10");
        credential.setAppSecret("secret");
        when(securityService.findPrimaryActiveCredential("bzjs10")).thenReturn(Optional.of(credential));

        service.execute(CapabilityInvocationRequest.fromRuntime("bzjs10:demoqa.team.search", Map.of("input", Map.of("managerName", "张三"))));

        Map<?, ?> headers = (Map<?, ?>) invoker.invocation.metadata().get("headers");
        String token = String.valueOf(headers.get(ReachAiInvocationToken.HEADER_NAME));
        ReachAiInvocationClaims claims = ReachAiInvocationToken.verify(
                "secret", token, "bzjs10", "demoqa.team.search", System.currentTimeMillis());
        assertEquals("demoqa.team.search", claims.getCapabilityName());

        tool.metadata = Map.of("implementationRevision", "policy-v2");
        tool.endpointPath = "/reachai/capabilities/demoqa.team.search/revisions/policy-v2/invoke";
        service.execute(CapabilityInvocationRequest.fromRuntime("bzjs10:demoqa.team.search", Map.of("input", Map.of("managerName", "张三"))));
        String pinnedToken = ((Map<?, ?>) invoker.invocation.metadata().get("headers")).get(ReachAiInvocationToken.HEADER_NAME).toString();
        assertEquals("demoqa.team.search/revisions/policy-v2", ReachAiInvocationToken.verify(
                "secret", pinnedToken, "bzjs10", "demoqa.team.search/revisions/policy-v2", System.currentTimeMillis()).getCapabilityName());
        assertThrows(IllegalArgumentException.class, () -> ReachAiInvocationToken.verify(
                "secret", pinnedToken, "bzjs10", "demoqa.team.search", System.currentTimeMillis()));
    }

    @Test
    void routesPinnedImplementationRevisionToMatchingOnlineInstance() {
        var methods = mock(BusinessMethodCatalogService.class);
        RegistrySecurityService securityService = mock(RegistrySecurityService.class);
        com.enterprise.ai.agent.registry.ProjectInstanceMapper instanceMapper =
                mock(com.enterprise.ai.agent.registry.ProjectInstanceMapper.class);
        CapturingInvoker invoker = new CapturingInvoker(Map.of("statusCode", 200, "body", Map.of("ok", true)));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(
                methods,
                invoker, securityService, mock(CapabilitySourceContractGuard.class));
        service.setProjectInstanceMapper(instanceMapper);

        var tool = new BusinessMethodExecutionFixtures("orders:refund.quote");
        tool.baseUrl = "http://legacy-gateway:8080";
        tool.contextPath = "";
        tool.metadata = Map.of("implementationRevision", "policy-v2");
        tool.endpointPath = "/reachai/capabilities/refund.quote/revisions/policy-v2/invoke";
        when(methods.find(tool.qualifiedName)).thenAnswer(call -> Optional.of(tool.definition()));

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

        service.execute(CapabilityInvocationRequest.fromRuntime("orders:refund.quote", Map.of("input", Map.of("orderId", "O-1"))));
        assertEquals("http://pod-v2:8080/reachai/capabilities/refund.quote/revisions/policy-v2/invoke",
                invoker.invocation.url());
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
