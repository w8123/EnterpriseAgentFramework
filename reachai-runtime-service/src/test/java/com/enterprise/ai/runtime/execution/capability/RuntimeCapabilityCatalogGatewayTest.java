package com.enterprise.ai.runtime.execution.capability;

import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogFeignClient;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityInternalAuthSigner;

import com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory;
import com.enterprise.ai.common.capability.CapabilityInvocationRequest;
import com.enterprise.ai.common.capability.CapabilityInvocationResponse;
import com.enterprise.ai.common.capability.CapabilityInvocationStatus;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

class RuntimeCapabilityCatalogGatewayTest {

    private static final String SECRET = "runtime-capability-contract-secret-32bytes";
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test void missingOwnerAndLookupOutageNeverDispatchAndHaveDistinctOutcomes() {
        var transport = mock(RuntimeCapabilityCatalogFeignClient.class);
        var gateway = new RuntimeCapabilityCatalogGateway(transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);
        var request = feign.Request.create(feign.Request.HttpMethod.GET, "http://capability/internal/capability/tools/orders:missing",
                Map.of(), null, java.nio.charset.StandardCharsets.UTF_8, null);
        when(transport.getToolDefinition("orders:missing")).thenThrow(feign.FeignException.errorStatus("lookup",
                feign.Response.builder().status(404).reason("Not found").headers(Map.of()).request(request).build()));
        var response = gateway.invokeTool("orders:missing", Map.of("invocationId", "missing-owner-1"));
        assertEquals(CapabilityInvocationStatus.REJECTED, response.status());
        assertEquals(CapabilityInvocationFailureCategory.NOT_FOUND, response.failureCategory());
        assertEquals("missing-owner-1", response.invocationId());
        assertFalse(response.retryable());
        var unavailable = feign.FeignException.errorStatus("lookup",
                feign.Response.builder().status(503).reason("Unavailable").headers(Map.of()).request(request).build());
        doThrow(unavailable).when(transport).getToolDefinition("orders:missing");
        assertSame(unavailable, assertThrows(feign.FeignException.class,
                () -> gateway.invokeTool("orders:missing", Map.of())));
        verify(transport, never()).invokeCapability(anyMap(), any(byte[].class));
    }

    private com.enterprise.ai.common.capability.ConsoleCapabilityInvocationContracts.InvocationCommand consoleCommand(boolean confirmed) {
        return new com.enterprise.ai.common.capability.ConsoleCapabilityInvocationContracts.InvocationCommand(1,
                "123e4567-e89b-42d3-a456-426614174000", "42", 41L, "orders", "orders:append",
                "a".repeat(64), "d".repeat(64), Map.of("note", "append-once"), java.util.List.of(), "WRITE", confirmed,
                System.currentTimeMillis() + 30_000);
    }

    private Map<String, Object> consoleRequest() {
        var command = consoleCommand(true);
        return new LinkedHashMap<>(Map.of("invocationId", command.invocationId(), "input", command.input(),
                "context", Map.of("externalUserId", "platform:42", "roles", java.util.List.of("ADMIN")),
                RuntimeCapabilityCatalogClient.TRUSTED_CONSOLE_INVOCATION_ATTRIBUTE, command));
    }

    @Test void attestedConsoleWriteUsesSameSignedTransportWithoutAnyBusinessIdentity() throws Exception {
        var transport = mock(RuntimeCapabilityCatalogFeignClient.class);
        when(transport.invokeCapability(anyMap(), any(byte[].class))).thenAnswer(call -> successResponse(call.getArgument(1)));
        var gateway = new RuntimeCapabilityCatalogGateway(transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);
        gateway.invokeTool("orders:append", consoleRequest());
        var headers = ArgumentCaptor.forClass(Map.class); var body = ArgumentCaptor.forClass(byte[].class);
        verify(transport).invokeCapability(headers.capture(), body.capture());
        var wire = objectMapper.readTree(body.getValue()); var auth = headers.getValue();
        assertEquals("RUNTIME_UNTRUSTED", auth.get(InternalServiceAuthHeaders.IDENTITY_SOURCE));
        assertEquals("", auth.get(InternalServiceAuthHeaders.IDENTITY_USER_ID));
        assertEquals("", auth.get(InternalServiceAuthHeaders.IDENTITY_TENANT_ID));
        assertTrue(wire.path("context").isEmpty());
        assertFalse(wire.has(RuntimeCapabilityCatalogClient.TRUSTED_CONSOLE_INVOCATION_ATTRIBUTE));
        assertFalse(new String(body.getValue(), java.nio.charset.StandardCharsets.UTF_8).contains("platform:42"));
        assertTrue(wire.path("constraints").path("consoleCapabilityInvocation").asBoolean());
        assertEquals("a".repeat(64), wire.path("constraints").path("expectedContractHash").asText());
    }

    @Test void aJsonConsoleMarkerOrFlagCannotBypassTheDebugBusinessMethodGuard() {
        for (boolean marker : java.util.List.of(false, true)) {
            var transport = mock(RuntimeCapabilityCatalogFeignClient.class);
            when(transport.getToolDefinition("orders:append")).thenReturn(Map.of("assetType", "BUSINESS_METHOD"));
            var gateway = new RuntimeCapabilityCatalogGateway(transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);
            var request = new LinkedHashMap<String, Object>(); request.put("input", Map.of("note", "forged"));
            request.put("constraints", Map.of("consoleCapabilityInvocation", true, "confirmedSideEffect", true));
            if (marker) request.put(RuntimeCapabilityCatalogClient.TRUSTED_CONSOLE_INVOCATION_ATTRIBUTE,
                    objectMapper.convertValue(consoleCommand(true), Map.class));
            assertThrows(IllegalStateException.class, () -> gateway.invokeTool("orders:append", request));
            org.mockito.Mockito.verify(transport, org.mockito.Mockito.never()).invokeCapability(anyMap(), any(byte[].class));
        }
    }

    @Test void consoleGrantRejectsDifferentTargetIdInputMissingConfirmationAndMixedAuthority() {
        for (String mutation : java.util.List.of("target", "id", "input", "confirmation", "identity", "eval")) {
            var transport = mock(RuntimeCapabilityCatalogFeignClient.class);
            var gateway = new RuntimeCapabilityCatalogGateway(transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);
            var request = consoleRequest();
            if (mutation.equals("id")) request.put("invocationId", "223e4567-e89b-42d3-a456-426614174000");
            if (mutation.equals("input")) request.put("input", Map.of("note", "changed"));
            if (mutation.equals("confirmation")) request.put(RuntimeCapabilityCatalogClient.TRUSTED_CONSOLE_INVOCATION_ATTRIBUTE, consoleCommand(false));
            if (mutation.equals("identity")) request.put(RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE, WorkflowExecutionIdentity.untrustedDebug());
            if (mutation.equals("eval")) request.put(RuntimeCapabilityCatalogClient.TRUSTED_EVAL_CONTEXT_ATTRIBUTE, RuntimeEvalExecutionContext.readOnly("e1", "t1", "fingerprint"));
            assertThrows(IllegalStateException.class, () -> gateway.invokeTool(mutation.equals("target") ? "orders:other" : "orders:append", request));
            org.mockito.Mockito.verifyNoInteractions(transport);
        }
    }

    @Test
    void ordinaryDebugAndMapIdentityCannotDispatchAnOwnerTypedBusinessMethod() {
        for (Object marker : java.util.List.of(WorkflowExecutionIdentity.untrustedDebug(),
                Map.of("source", "STUDIO_PROJECT_TEST", "projectTrusted", true, "projectCode", "orders"))) {
            var transport = mock(RuntimeCapabilityCatalogFeignClient.class);
            when(transport.getToolDefinition("orders:normalize")).thenReturn(Map.of("assetType", "BUSINESS_METHOD"));
            var gateway = new RuntimeCapabilityCatalogGateway(transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);
            assertThrows(IllegalStateException.class, () -> gateway.invokeTool("orders:normalize", Map.of(
                    "input", Map.of("tenantId", "orders"), "context", Map.of("tenantId", "orders"),
                    "constraints", Map.of("studioReadOnlyTrial", true),
                    RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE, marker)));
            org.mockito.Mockito.verify(transport, org.mockito.Mockito.never()).invokeCapability(anyMap(), any(byte[].class));
        }
    }

    @Test
    void studioProjectIdentityWithoutRequestLocalMethodPinMustNeverDispatch() {
        RuntimeCapabilityCatalogFeignClient transport = mock(RuntimeCapabilityCatalogFeignClient.class);
        when(transport.invokeCapability(anyMap(), any(byte[].class)))
                .thenAnswer(invocation -> successResponse(invocation.getArgument(1)));
        RuntimeCapabilityCatalogGateway gateway = new RuntimeCapabilityCatalogGateway(
                transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);
        var failure = assertThrows(IllegalStateException.class, () -> gateway.invokeTool("orders:query", Map.of(
                "input", Map.of("orderNo", "O-321"),
                RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE,
                WorkflowExecutionIdentity.fromAttestedStudioProjectTest(41L, "orders", "42"))));
        assertEquals("BUSINESS_METHOD_TRIAL_SCOPE_REQUIRED", failure.getMessage());
        org.mockito.Mockito.verifyNoInteractions(transport);
    }

    static java.util.stream.Stream<WorkflowExecutionIdentity> tenantScopedIdentities() {
        return java.util.stream.Stream.of(
                WorkflowExecutionIdentity.fromMcpRemoteClient("tenant-a", 35L, "bzjs20", "mcp-client-7"),
                WorkflowExecutionIdentity.fromAutomation("tenant-a", 35L, "bzjs20", "automation-7"),
                WorkflowExecutionIdentity.fromA2aRemoteAgent("tenant-a", 35L, "bzjs20", "a2a-client-7"),
                WorkflowExecutionIdentity.fromAgent("tenant-a", 35L, "bzjs20", null));
    }

    private com.enterprise.ai.common.capability.ConsoleCapabilityInvocationContracts.InvocationContext methodOwner() {
        return new com.enterprise.ai.common.capability.ConsoleCapabilityInvocationContracts.InvocationContext(1,
                "orders_normalize", "orders:normalize", "orders:normalize", "BUSINESS_METHOD", 41L, "orders",
                "a".repeat(64), "a".repeat(64), "a".repeat(64), "READY", true, "READ_ONLY", java.util.List.of(),
                null, "String", null, null, "UNKNOWN", true, false, true, null, null, 30_000, "d".repeat(64));
    }
    private Map<String, Object> methodRequest() {
        return new LinkedHashMap<>(Map.of("input", Map.of("orderNo", "A-1024"), "context", Map.of(
                "nodeId", "method", "tenantId", "forged", "externalUserId", "platform:42", "roles", java.util.List.of("ADMIN")),
                RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE,
                WorkflowExecutionIdentity.fromAttestedStudioProjectTest(41L, "orders", "42")));
    }
    private com.enterprise.ai.common.capability.WorkflowReadOnlyTrialPolicy.BusinessMethodTrialScope methodPin() {
        return new com.enterprise.ai.common.capability.WorkflowReadOnlyTrialPolicy.BusinessMethodTrialScope(41L, "orders",
                Map.of("method", methodOwner()), System.currentTimeMillis() + 40_000);
    }
    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void studioScopeSignsExactProjectOnlyContextAndContractForEachPinnedNode() throws Exception {
        var transport = mock(RuntimeCapabilityCatalogFeignClient.class);
        when(transport.businessMethodExecutionContext(anyString(), anyMap(), any(byte[].class))).thenReturn(methodOwner());
        when(transport.invokeCapability(anyMap(), any(byte[].class))).thenAnswer(invocation -> successResponse(invocation.getArgument(1)));
        var gateway = new RuntimeCapabilityCatalogGateway(transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);
        gateway.withBusinessMethodDraftScope(methodPin(), () -> true, () -> {
            var response = gateway.invokeTool("orders:normalize", methodRequest());
            assertEquals(Map.of("ok", true), response.data()); assertFalse(response.retryable());
            return null;
        });
        var headers = ArgumentCaptor.forClass(Map.class); var body = ArgumentCaptor.forClass(byte[].class);
        verify(transport).invokeCapability(headers.capture(), body.capture());
        Map<String, String> auth = headers.getValue(); var wire = objectMapper.readTree(body.getValue());
        assertEquals("RUNTIME_TRUSTED_TENANT", auth.get(InternalServiceAuthHeaders.IDENTITY_SOURCE));
        assertEquals("orders", auth.get(InternalServiceAuthHeaders.IDENTITY_TENANT_ID));
        assertEquals("", auth.get(InternalServiceAuthHeaders.IDENTITY_USER_ID));
        assertEquals(objectMapper.valueToTree(Map.of("tenantId", "orders")), wire.path("context"));
        assertEquals("a".repeat(64), wire.path("constraints").path("expectedContractHash").asText());
        assertTrue(wire.path("constraints").path("studioReadOnlyTrial").asBoolean());
        assertTrue(signatureValid(auth, body.getValue(), "orders:normalize"));
        assertEquals("BUSINESS_METHOD_TRIAL_SCOPE_REQUIRED", assertThrows(IllegalStateException.class,
                () -> gateway.invokeTool("orders:normalize", methodRequest())).getMessage());
    }
    @Test
    void wrongTypedIdentityTargetInputNodeAndDraftAreRejectedBeforeCapabilityDispatch() {
        for (String mutation : java.util.List.of("mapIdentity", "debugIdentity", "project", "target", "input", "node", "revision", "deadline")) {
            var transport = mock(RuntimeCapabilityCatalogFeignClient.class);
            when(transport.businessMethodExecutionContext(anyString(), anyMap(), any(byte[].class))).thenReturn(methodOwner());
            var gateway = new RuntimeCapabilityCatalogGateway(transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);
            Map<String, Object> request = methodRequest();
            switch (mutation) {
                case "mapIdentity" -> request.put(RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE, Map.of("source", "STUDIO_PROJECT_TEST", "projectTrusted", true));
                case "debugIdentity" -> request.put(RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE, WorkflowExecutionIdentity.untrustedDebug());
                case "project" -> request.put(RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE, WorkflowExecutionIdentity.fromAttestedStudioProjectTest(99L, "other", "42"));
                case "input" -> request.put("input", "not-an-object");
                case "node" -> request.put("context", Map.of("nodeId", "other"));
            }
            var scope = "deadline".equals(mutation)
                    ? new com.enterprise.ai.common.capability.WorkflowReadOnlyTrialPolicy.BusinessMethodTrialScope(41L, "orders",
                            Map.of("method", methodOwner()), System.currentTimeMillis() - 1) : methodPin();
            assertThrows(IllegalStateException.class, () -> gateway.withBusinessMethodDraftScope(scope,
                    () -> !"revision".equals(mutation), () -> gateway.invokeTool("target".equals(mutation) ? "orders:other" : "orders:normalize", request)), mutation);
            org.mockito.Mockito.verify(transport, org.mockito.Mockito.never()).invokeCapability(anyMap(), any(byte[].class));
        }
    }
    @Test
    void unconfirmedDispatchHasOneAttemptNoRetryAndScopeIsRemovedEvenOnFailure() {
        var transport = mock(RuntimeCapabilityCatalogFeignClient.class);
        when(transport.businessMethodExecutionContext(anyString(), anyMap(), any(byte[].class))).thenReturn(methodOwner());
        when(transport.invokeCapability(anyMap(), any(byte[].class))).thenThrow(new IllegalStateException("disconnect with upstream-secret"));
        var gateway = new RuntimeCapabilityCatalogGateway(transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);
        var rejected = assertThrows(IllegalStateException.class, () -> gateway.withBusinessMethodDraftScope(methodPin(), () -> true,
                () -> gateway.invokeTool("orders:normalize", methodRequest())));
        assertEquals("BUSINESS_METHOD_TRIAL_RESULT_UNCONFIRMED", rejected.getMessage());
        assertEquals("BUSINESS_METHOD_TRIAL_SCOPE_REQUIRED", assertThrows(IllegalStateException.class,
                () -> gateway.invokeTool("orders:normalize", methodRequest())).getMessage());
        verify(transport).invokeCapability(anyMap(), any(byte[].class));
    }

    @Test
    void wholeDraftScopeDispatchesModelProducedInputForEachPinnedNodeWithinBounds() throws Exception {
        var transport = mock(RuntimeCapabilityCatalogFeignClient.class);
        var other = new com.enterprise.ai.common.capability.ConsoleCapabilityInvocationContracts.InvocationContext(1,
                "orders_stock", "orders:stock", "orders:stock", "BUSINESS_METHOD", 41L, "orders",
                "e".repeat(64), "e".repeat(64), "e".repeat(64), "READY", true, "READ_ONLY", java.util.List.of(),
                null, "String", null, null, "UNKNOWN", true, false, true, null, null, 30_000, "f".repeat(64));
        when(transport.businessMethodExecutionContext(org.mockito.ArgumentMatchers.eq("orders:normalize"), anyMap(), any(byte[].class))).thenReturn(methodOwner());
        when(transport.businessMethodExecutionContext(org.mockito.ArgumentMatchers.eq("orders:stock"), anyMap(), any(byte[].class))).thenReturn(other);
        when(transport.invokeCapability(anyMap(), any(byte[].class))).thenAnswer(invocation -> successResponse(invocation.getArgument(1)));
        var gateway = new RuntimeCapabilityCatalogGateway(transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);
        var scope = new com.enterprise.ai.common.capability.WorkflowReadOnlyTrialPolicy.BusinessMethodTrialScope(41L, "orders",
                Map.of("method", methodOwner(), "stock", other), System.currentTimeMillis() + 40_000);
        gateway.withBusinessMethodDraftScope(scope, () -> true, () -> {
            // Downstream input comes from an LLM / PARAMETER_EXTRACT node; it is not pinned up front.
            gateway.invokeTool("orders:normalize", methodRequest());
            var downstream = methodRequest();
            downstream.put("input", Map.of("productId", 42));
            downstream.put("context", Map.of("nodeId", "stock"));
            gateway.invokeTool("orders:stock", downstream);
            // A pinned node can never address another pinned node's method.
            var crossed = methodRequest(); crossed.put("context", Map.of("nodeId", "stock"));
            assertEquals("BUSINESS_METHOD_TRIAL_TARGET_CHANGED", assertThrows(IllegalStateException.class,
                    () -> gateway.invokeTool("orders:normalize", crossed)).getMessage());
            for (int i = 1; i < com.enterprise.ai.common.capability.WorkflowReadOnlyTrialPolicy.MAX_DISPATCHES_PER_NODE; i++) {
                gateway.invokeTool("orders:normalize", methodRequest());
            }
            assertEquals("BUSINESS_METHOD_TRIAL_DISPATCH_LIMIT_EXCEEDED", assertThrows(IllegalStateException.class,
                    () -> gateway.invokeTool("orders:normalize", methodRequest())).getMessage());
            return null;
        });
        verify(transport, org.mockito.Mockito.times(
                com.enterprise.ai.common.capability.WorkflowReadOnlyTrialPolicy.MAX_DISPATCHES_PER_NODE + 1))
                .invokeCapability(anyMap(), any(byte[].class));
    }

    @Test
    void declaredInputDiagnosticFromCapabilityReachesTheAuthorButOtherErrorsStayGeneric() {
        for (var item : Map.of("CAPABILITY_INPUT_INVALID", "输入字段无效: productId (REQUIRED)",
                "UPSTREAM_SECRET", "connect to http://internal:8080 with token=abc").entrySet()) {
            var transport = mock(RuntimeCapabilityCatalogFeignClient.class);
            when(transport.businessMethodExecutionContext(anyString(), anyMap(), any(byte[].class))).thenReturn(methodOwner());
            when(transport.invokeCapability(anyMap(), any(byte[].class))).thenAnswer(invocation -> {
                var request = objectMapper.readValue((byte[]) invocation.getArgument(1),
                        com.enterprise.ai.common.capability.CapabilityInvocationRequest.class);
                return new CapabilityInvocationResponse(1, request.invocationId(), request.qualifiedName(), "n", "t",
                        com.enterprise.ai.common.capability.CapabilityInvocationStatus.REJECTED, false, null,
                        item.getKey(), item.getValue(), com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory.POLICY_REJECTED,
                        false, 1L, 1, null, Map.of());
            });
            var gateway = new RuntimeCapabilityCatalogGateway(transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);
            var response = gateway.withBusinessMethodDraftScope(methodPin(), () -> true,
                    () -> gateway.invokeTool("orders:normalize", methodRequest()));
            assertEquals("CAPABILITY_INPUT_INVALID".equals(item.getKey()) ? item.getValue() : "业务方法试运行未确认，请查看 Run/Trace",
                    response.message());
        }
    }

    @ParameterizedTest
    @MethodSource("tenantScopedIdentities")
    @SuppressWarnings({"rawtypes", "unchecked"})
    void tenantScopeSurvivesWithoutPromotingMachinePrincipalsToBusinessUsers(WorkflowExecutionIdentity identity) throws Exception {
        RuntimeCapabilityCatalogFeignClient transport = mock(RuntimeCapabilityCatalogFeignClient.class);
        when(transport.invokeCapability(anyMap(), any(byte[].class)))
                .thenAnswer(invocation -> successResponse(invocation.getArgument(1)));
        RuntimeCapabilityCatalogGateway gateway = new RuntimeCapabilityCatalogGateway(
                transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("input", Map.of("sku", "SKU-001"));
        request.put("context", Map.of("tenantId", "forged-tenant", "externalUserId", "forged-user",
                "globalUserId", "forged-global", "roles", java.util.List.of("ADMIN"),
                "attributes", Map.of("administrator", true), "sessionId", "session-1"));
        request.put(RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE, identity);

        gateway.invokeTool("bzjs20:audit.inventory.lookup", request);

        ArgumentCaptor<Map> headerCaptor = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<byte[]> bodyCaptor = ArgumentCaptor.forClass(byte[].class);
        verify(transport).invokeCapability(headerCaptor.capture(), bodyCaptor.capture());
        Map<String, String> headers = headerCaptor.getValue();
        Map<String, Object> wire = objectMapper.readValue(bodyCaptor.getValue(), new TypeReference<>() { });
        assertEquals(Map.of("tenantId", "tenant-a", "sessionId", "session-1"), wire.get("context"));
        assertEquals("RUNTIME_TRUSTED_TENANT", headers.get(InternalServiceAuthHeaders.IDENTITY_SOURCE));
        assertEquals("tenant-a", headers.get(InternalServiceAuthHeaders.IDENTITY_TENANT_ID));
        assertEquals("", headers.get(InternalServiceAuthHeaders.IDENTITY_USER_ID));
        assertFalse(wire.containsKey(RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE));
        assertTrue(signatureValid(headers, bodyCaptor.getValue(), "bzjs20:audit.inventory.lookup"));
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void machinePrincipalWithoutResolvedProjectCannotAttestATenant() throws Exception {
        RuntimeCapabilityCatalogFeignClient transport = mock(RuntimeCapabilityCatalogFeignClient.class);
        when(transport.invokeCapability(anyMap(), any(byte[].class)))
                .thenAnswer(invocation -> successResponse(invocation.getArgument(1)));
        RuntimeCapabilityCatalogGateway gateway = new RuntimeCapabilityCatalogGateway(
                transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);
        gateway.invokeTool("bzjs20:audit.inventory.lookup", Map.of(
                "context", Map.of("tenantId", "forged-tenant"),
                RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE,
                WorkflowExecutionIdentity.fromMcpRemoteClient("tenant-a", null, null, "mcp-client-7")));
        ArgumentCaptor<Map> headerCaptor = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<byte[]> bodyCaptor = ArgumentCaptor.forClass(byte[].class);
        verify(transport).invokeCapability(headerCaptor.capture(), bodyCaptor.capture());
        assertEquals(InternalServiceAuthHeaders.IDENTITY_SOURCE_RUNTIME_UNTRUSTED,
                headerCaptor.getValue().get(InternalServiceAuthHeaders.IDENTITY_SOURCE));
        Map<String, Object> wire = objectMapper.readValue(bodyCaptor.getValue(), new TypeReference<>() { });
        assertEquals(Map.of(), wire.get("context"));
    }

    @Test
    void tenantSignerRequiresTenantAndRejectsAnyBusinessUserHeader() {
        RuntimeCapabilityInternalAuthSigner signer = new RuntimeCapabilityInternalAuthSigner(SECRET);
        assertThrows(IllegalArgumentException.class, () -> signer.signInvocation(
                "RUNTIME_TRUSTED_TENANT", "", "", new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> signer.signInvocation(
                "RUNTIME_TRUSTED_TENANT", "tenant-a", "mcp-client-7", new byte[0]));
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void graphToolSignsTheVerifiedEmployeeAndRolesWhenBusinessInputContainsIdentityLikeFields() throws Exception {
        var transport = mock(RuntimeCapabilityCatalogFeignClient.class);
        when(transport.invokeCapability(anyMap(), any(byte[].class))).thenAnswer(call -> successResponse(call.getArgument(1)));
        var gateway = new RuntimeCapabilityCatalogGateway(transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);
        var executor = new com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor(objectMapper,
                mock(com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.class), gateway,
                mock(com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient.class));
        String graph = """
                {"entryNodeId":"quote","exitNodeIds":["quote"],"nodes":[{"id":"quote","type":"TOOL",
                "ref":{"kind":"TOOL","qualifiedName":"orders:quote"}}],"edges":[]}
                """;
        var employee = WorkflowExecutionIdentity.fromEmbedSession("tenant-1", 7L, "orders", "verified", java.util.List.of("employee"));
        var input = Map.<String,Object>of("userId", "untrusted", "externalUserId", "untrusted", "sessionId", "session-1",
                "metadata", Map.of("roles", java.util.List.of("admin"), "tenantId", "other", "attributes", Map.of("admin", true)));
        assertTrue(executor.execute(graph, input, employee).success());
        ArgumentCaptor<Map<String, String>> headers = ArgumentCaptor.forClass(Map.class);
        var body = ArgumentCaptor.forClass(byte[].class);
        verify(transport).invokeCapability(headers.capture(), body.capture());
        var context = objectMapper.readTree(body.getValue()).path("context");
        assertEquals("verified", context.path("externalUserId").asText());
        assertEquals("tenant-1", context.path("tenantId").asText());
        assertEquals("employee", context.at("/roles/0").asText());
        assertEquals(1, context.path("roles").size());
        assertFalse(context.has("attributes"));
        assertEquals("session-1", context.path("sessionId").asText());
        assertTrue(signatureValid(headers.getValue(), body.getValue(), "orders:quote"));
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void employeeRolesComeFromTrustedIdentityNotTheToolContext() throws Exception {
        var transport = mock(RuntimeCapabilityCatalogFeignClient.class);
        when(transport.invokeCapability(anyMap(), any(byte[].class)))
                .thenAnswer(invocation -> successResponse(invocation.getArgument(1)));
        var gateway = new RuntimeCapabilityCatalogGateway(transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);
        var identity = WorkflowExecutionIdentity.fromMcpEmployee("tenant-a", 35L, "bzjs20", "user-7", java.util.List.of("sales"));
        gateway.executeTool("bzjs20:team.memory.resolve", Map.of("input", Map.of("roles", java.util.List.of("ADMIN")),
                "context", Map.of("roles", java.util.List.of("ADMIN")),
                RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE, identity));
        var headers = ArgumentCaptor.forClass(Map.class);
        var body = ArgumentCaptor.forClass(byte[].class);
        verify(transport).invokeCapability(headers.capture(), body.capture());
        var wire = objectMapper.readTree(body.getValue());
        assertEquals("sales", wire.path("context").path("roles").get(0).asText());
        assertEquals(1, wire.path("context").path("roles").size());
        assertTrue(signatureValid(headers.getValue(), body.getValue(), "bzjs20:team.memory.resolve"));
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void trustedMarkerOverwritesCallerIdentityAndSignsExactSerializedBytes() throws Exception {
        RuntimeCapabilityCatalogFeignClient transport = mock(RuntimeCapabilityCatalogFeignClient.class);
        when(transport.invokeCapability(anyMap(), any(byte[].class)))
                .thenAnswer(invocation -> successResponse(invocation.getArgument(1)));
        RuntimeCapabilityCatalogGateway gateway = new RuntimeCapabilityCatalogGateway(
                transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);

        Map<String, Object> context = new LinkedHashMap<>();
        context.put("tenantId", "forged-tenant");
        context.put("externalUserId", "forged-user");
        context.put("globalUserId", "forged-global");
        context.put("roles", java.util.List.of("ADMIN"));
        context.put("sessionId", "session-1");
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("input", Map.of("teamId", "7"));
        request.put("context", context);
        request.put(RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE,
                WorkflowExecutionIdentity.fromAgent("tenant-a", 35L, "bzjs20", "user-7"));

        gateway.executeTool("bzjs20:team.memory.resolve", request);

        ArgumentCaptor<Map> headerCaptor = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<byte[]> bodyCaptor = ArgumentCaptor.forClass(byte[].class);
        verify(transport).invokeCapability(headerCaptor.capture(), bodyCaptor.capture());

        Map<String, String> headers = (Map<String, String>) headerCaptor.getValue();
        byte[] body = bodyCaptor.getValue();
        Map<String, Object> outbound = objectMapper.readValue(
                body, new TypeReference<Map<String, Object>>() { });
        Map<String, Object> outboundContext = (Map<String, Object>) outbound.get("context");

        assertFalse(outbound.containsKey(RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE));
        assertEquals("tenant-a", outboundContext.get("tenantId"));
        assertEquals("user-7", outboundContext.get("externalUserId"));
        assertEquals("session-1", outboundContext.get("sessionId"));
        assertFalse(outboundContext.containsKey("globalUserId"));
        assertFalse(outboundContext.containsKey("roles"));
        assertEquals(InternalServiceAuthHeaders.IDENTITY_SOURCE_RUNTIME_TRUSTED,
                headers.get(InternalServiceAuthHeaders.IDENTITY_SOURCE));
        assertEquals("tenant-a", headers.get(InternalServiceAuthHeaders.IDENTITY_TENANT_ID));
        assertEquals("user-7", headers.get(InternalServiceAuthHeaders.IDENTITY_USER_ID));
        assertTrue(signatureValid(headers, body, "bzjs20:team.memory.resolve"));
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void publicMapMarkerCannotCreateTrustAndAllIdentityFieldsAreScrubbed() throws Exception {
        RuntimeCapabilityCatalogFeignClient transport = mock(RuntimeCapabilityCatalogFeignClient.class);
        when(transport.invokeCapability(anyMap(), any(byte[].class)))
                .thenAnswer(invocation -> successResponse(invocation.getArgument(1)));
        RuntimeCapabilityCatalogGateway gateway = new RuntimeCapabilityCatalogGateway(
                transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("context", new LinkedHashMap<>(Map.of(
                "tenantId", "forged-tenant",
                "externalUserId", "forged-user",
                "sessionId", "public-session")));
        request.put(RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE, Map.of(
                "source", "AGENT", "userId", "forged-user", "userTrusted", true));
        request.put(RuntimeCapabilityCatalogClient.TRUSTED_EVAL_CONTEXT_ATTRIBUTE,
                Map.of("mode", "READ_ONLY_EXECUTION"));
        request.put(RuntimeCapabilityCatalogGateway.SIGNED_EVAL_POLICY_FIELD,
                Map.of("mode", "READ_ONLY_EXECUTION"));

        var rejected = gateway.invokeTool("bzjs20:team.memory.resolve", request);
        assertEquals("CAPABILITY_TOOL_NOT_FOUND", rejected.code());
        assertFalse(rejected.success());
        verify(transport, never()).invokeCapability(anyMap(), any(byte[].class));
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void trustedEvalMarkerReplacesForgedPolicyAndIsCoveredByTheExactBodySignature() throws Exception {
        RuntimeCapabilityCatalogFeignClient transport = mock(RuntimeCapabilityCatalogFeignClient.class);
        when(transport.invokeCapability(anyMap(), any(byte[].class)))
                .thenAnswer(invocation -> successResponse(invocation.getArgument(1)));
        RuntimeCapabilityCatalogGateway gateway = new RuntimeCapabilityCatalogGateway(
                transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put(RuntimeCapabilityCatalogGateway.SIGNED_EVAL_POLICY_FIELD,
                Map.of("mode", "NONE", "sideEffectPolicy", "ALLOW_ALL"));
        request.put(RuntimeCapabilityCatalogClient.TRUSTED_EVAL_CONTEXT_ATTRIBUTE,
                RuntimeEvalExecutionContext.readOnly("exp-1", "item-7", "sha256:abc"));
        request.put(RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE,
                WorkflowExecutionIdentity.fromAgent("orders", 41L, "orders", "user-7"));

        gateway.executeTool("orders:query", request);

        ArgumentCaptor<Map> headerCaptor = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<byte[]> bodyCaptor = ArgumentCaptor.forClass(byte[].class);
        verify(transport).invokeCapability(headerCaptor.capture(), bodyCaptor.capture());
        Map<String, Object> outbound = objectMapper.readValue(
                bodyCaptor.getValue(), new TypeReference<Map<String, Object>>() { });
        Map<String, Object> policy = (Map<String, Object>) outbound.get(
                RuntimeCapabilityCatalogGateway.SIGNED_EVAL_POLICY_FIELD);
        assertFalse(outbound.containsKey(RuntimeCapabilityCatalogClient.TRUSTED_EVAL_CONTEXT_ATTRIBUTE));
        assertEquals("READ_ONLY_EXECUTION", policy.get("mode"));
        assertEquals("READ_ONLY_ONLY", policy.get("sideEffectPolicy"));
        assertEquals("exp-1", policy.get("experimentId"));
        assertEquals("item-7", policy.get("itemId"));
        assertTrue(signatureValid((Map<String, String>) headerCaptor.getValue(),
                bodyCaptor.getValue(), "orders:query"));
    }

    @Test
    void downstreamTransportFailureIsNotMisclassifiedAsSerializationFailure() {
        RuntimeCapabilityCatalogFeignClient transport = mock(RuntimeCapabilityCatalogFeignClient.class);
        RuntimeException downstream = new RuntimeException("downstream 404");
        when(transport.invokeCapability(anyMap(), any(byte[].class))).thenThrow(downstream);
        RuntimeCapabilityCatalogGateway gateway = new RuntimeCapabilityCatalogGateway(
                transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> gateway.executeTool("bzjs20:missing", Map.of(RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE,
                        WorkflowExecutionIdentity.fromAgent("tenant-a", 35L, "bzjs20", "user-7"))));

        assertSame(downstream, thrown);
    }

    @Test
    void rejectsMismatchedInvocationResponse() {
        RuntimeCapabilityCatalogFeignClient transport = mock(RuntimeCapabilityCatalogFeignClient.class);
        when(transport.invokeCapability(anyMap(), any(byte[].class)))
                .thenReturn(new CapabilityInvocationResponse(
                        CapabilityInvocationRequest.CONTRACT_VERSION,
                        "different-invocation",
                        "orders:query",
                        "query",
                        "Query",
                        CapabilityInvocationStatus.SUCCEEDED,
                        true,
                        Map.of(),
                        null,
                        null,
                        CapabilityInvocationFailureCategory.NONE,
                        false,
                        1L,
                        1,
                        null,
                        Map.of()));
        RuntimeCapabilityCatalogGateway gateway = new RuntimeCapabilityCatalogGateway(
                transport, new RuntimeCapabilityInternalAuthSigner(SECRET), objectMapper);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> gateway.executeTool("orders:query", Map.of(RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE,
                        WorkflowExecutionIdentity.fromAgent("orders", 41L, "orders", "user-7"))));

        assertEquals("Capability Tool response correlation is invalid", thrown.getMessage());
    }

    private boolean signatureValid(Map<String, String> headers, byte[] body, String qualifiedName) {
        String digest = InternalServiceHmac.bodySha256Hex(body);
        String canonical = InternalServiceHmac.canonical(
                "POST",
                RuntimeCapabilityInternalAuthSigner.CAPABILITY_INVOCATION_PATH,
                headers.get(InternalServiceAuthHeaders.CALLER),
                headers.get(InternalServiceAuthHeaders.IDENTITY_SOURCE),
                headers.get(InternalServiceAuthHeaders.IDENTITY_TENANT_ID),
                headers.get(InternalServiceAuthHeaders.IDENTITY_USER_ID),
                headers.get(InternalServiceAuthHeaders.TIMESTAMP),
                headers.get(InternalServiceAuthHeaders.NONCE),
                digest);
        return digest.equals(headers.get(InternalServiceAuthHeaders.BODY_SHA256))
                && InternalServiceHmac.verifyConstantTime(
                SECRET, canonical, headers.get(InternalServiceAuthHeaders.SIGNATURE));
    }

    private CapabilityInvocationResponse successResponse(byte[] requestBody) throws Exception {
        Map<String, Object> request = objectMapper.readValue(
                requestBody, new TypeReference<Map<String, Object>>() { });
        return new CapabilityInvocationResponse(
                CapabilityInvocationRequest.CONTRACT_VERSION,
                String.valueOf(request.get("invocationId")),
                String.valueOf(request.get("qualifiedName")),
                "capability",
                "Capability",
                CapabilityInvocationStatus.SUCCEEDED,
                true,
                Map.of("ok", true),
                null,
                null,
                CapabilityInvocationFailureCategory.NONE,
                false,
                1L,
                1,
                null,
                Map.of("statusCode", 200));
    }
}
