package com.enterprise.ai.capability.internal;

import com.enterprise.ai.common.capability.CapabilityInvocationRequest;

import com.enterprise.ai.agent.registry.RegistryCredentialEntity;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import com.enterprise.ai.capability.registry.CapabilityChangeLifecycle;
import com.enterprise.ai.capability.registry.CapabilityChangePolicy;
import com.enterprise.ai.capability.registry.CapabilitySourceStateEntity;
import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationClaims;
import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Local HTTP evidence for the real outbound path; no development project endpoint is touched. */
class ConsoleCapabilityLocalHttpInvocationTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    @Test
    void sendsProjectCredentialButNoPlatformOrBusinessIdentityToTheSdkEndpoint() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/orders/lookup", exchange -> {
            requests.incrementAndGet();
            authorization.set(exchange.getRequestHeaders().getFirst(ReachAiInvocationToken.HEADER_NAME));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = "{\"success\":true,\"data\":{\"orderNo\":\"O-42\"}}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();

        RegistrySecurityService credentials = mock(RegistrySecurityService.class);
        var tool = method();
        tool.parametersJson = "[{\"name\":\"orderNo\",\"type\":\"string\",\"required\":true}]";
        RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setId(1L); credential.setRevision(1L); credential.setProjectId(7L); credential.setProjectCode("orders"); credential.setStatus("ACTIVE");
        credential.setProjectCode("orders");
        credential.setAppKey("orders-app");
        credential.setAppSecret("local-test-secret");
        when(credentials.findPrimaryActiveCredential("orders")).thenReturn(Optional.of(credential));
        CapabilityOutboundTransportPolicy transport = mock(CapabilityOutboundTransportPolicy.class);
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(tool.catalog(),
                new DefaultCapabilityHttpToolInvoker(new RestTemplateBuilder(), transport, new ObjectMapper()),
                credentials, acceptedGuard(tool));

        Map<String, Object> response = service.execute(CapabilityInvocationRequest.fromRuntime("orders:lookup", Map.of(
                "invocationId", "b5da114f-c4bf-4c56-a624-9263d7efbe7b",
                "input", Map.of("orderNo", "O-42"),
                "context", Map.of(),
                "deadlineEpochMs", System.currentTimeMillis() + 10_000L,
                "idempotencyKey", "b5da114f-c4bf-4c56-a624-9263d7efbe7b",
                "constraints", Map.of(
                        "consoleCapabilityInvocation", true,
                        "expectedQualifiedName", "orders:lookup",
                        "expectedProjectCode", "orders",
                        "expectedProjectId", 7L,
                        "expectedContractHash", tool.invocationHash(), "expectedExecutionRevision", tool.executionRevision(),
                        "requireSignedInvocation", true))));

        assertEquals(1, requests.get());
        assertTrueJson(body.get(), "orderNo", "O-42");
        ReachAiInvocationClaims claims = ReachAiInvocationToken.verify("local-test-secret", authorization.get(),
                "orders", "lookup", System.currentTimeMillis());
        assertEquals("orders", claims.getProjectCode());
        assertEquals("orders-app", claims.getAppKey());
        assertNull(claims.getTenantId());
        assertNull(claims.getExternalUserId());
        assertNull(claims.getGlobalUserId());
        assertNull(claims.getUserName());
        assertTrueJson(new ObjectMapper().writeValueAsString(claims.getRoles()), "", null);
        assertEquals(true, response.get("success"));
    }

    @Test
    void requiredBusinessRolesFailBeforeAnyHttpRequest() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/orders/lookup", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        RegistrySecurityService credentials = mock(RegistrySecurityService.class);
        var tool = method();
        tool.metadata = Map.of("requiredRoles", java.util.List.of("order-reader"));
        RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setId(1L); credential.setRevision(1L); credential.setProjectId(7L); credential.setProjectCode("orders"); credential.setStatus("ACTIVE");
        credential.setAppKey("orders-app"); credential.setAppSecret("local-test-secret");
        when(credentials.findPrimaryActiveCredential("orders")).thenReturn(Optional.of(credential));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(tool.catalog(),
                new DefaultCapabilityHttpToolInvoker(new RestTemplateBuilder(),
                        mock(CapabilityOutboundTransportPolicy.class), new ObjectMapper()),
                credentials, acceptedGuard(tool));

        CapabilityInvocationPolicyException rejected = assertThrows(CapabilityInvocationPolicyException.class,
                () -> service.execute(CapabilityInvocationRequest.fromRuntime("orders:lookup", Map.of("input", Map.of("orderNo", "O-43"), "context", Map.of(),
                        "constraints", Map.of("consoleCapabilityInvocation", true,
                                "expectedQualifiedName", "orders:lookup", "expectedProjectCode", "orders",
                                "expectedProjectId", 7L, "expectedContractHash", tool.invocationHash(), "expectedExecutionRevision", tool.executionRevision(),
                                "requireSignedInvocation", true)))));
        assertEquals("CAPABILITY_BUSINESS_IDENTITY_REQUIRED", rejected.code());
        tool.metadata = Map.of("requiredRoles", java.util.List.of(), "businessIdentityRequired", true);
        CapabilityInvocationPolicyException explicit = assertThrows(CapabilityInvocationPolicyException.class,
                () -> service.execute(CapabilityInvocationRequest.fromRuntime("orders:lookup", Map.of("input", Map.of("orderNo", "O-43"), "context", Map.of(),
                        "constraints", Map.of("consoleCapabilityInvocation", true,
                                "expectedQualifiedName", "orders:lookup", "expectedProjectCode", "orders",
                                "expectedProjectId", 7L, "expectedContractHash", tool.invocationHash(),
                                "expectedExecutionRevision", tool.executionRevision(),
                                "requireSignedInvocation", true)))));
        assertEquals("CAPABILITY_BUSINESS_IDENTITY_REQUIRED", explicit.code());
        assertEquals(0, requests.get());
    }

    @Test
    void missingRequiredDeclaredInputFailsBeforeAnyHttpRequest() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/orders/lookup", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        RegistrySecurityService credentials = mock(RegistrySecurityService.class);
        var tool = method();
        tool.parametersJson = "[{\"name\":\"orderNo\",\"type\":\"string\",\"required\":true}]";
        RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setId(1L); credential.setRevision(1L); credential.setProjectId(7L); credential.setProjectCode("orders"); credential.setStatus("ACTIVE");
        credential.setAppKey("orders-app"); credential.setAppSecret("local-test-secret");
        when(credentials.findPrimaryActiveCredential("orders")).thenReturn(Optional.of(credential));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(tool.catalog(),
                new DefaultCapabilityHttpToolInvoker(new RestTemplateBuilder(),
                        mock(CapabilityOutboundTransportPolicy.class), new ObjectMapper()),
                credentials, acceptedGuard(tool));

        CapabilityInvocationPolicyException rejected = assertThrows(CapabilityInvocationPolicyException.class,
                () -> service.execute(CapabilityInvocationRequest.fromRuntime("orders:lookup", Map.of("input", Map.of(), "context", Map.of(),
                        "constraints", Map.of("consoleCapabilityInvocation", true,
                                "expectedQualifiedName", "orders:lookup", "expectedProjectCode", "orders",
                                "expectedProjectId", 7L, "expectedContractHash", tool.invocationHash(), "expectedExecutionRevision", tool.executionRevision(),
                                "requireSignedInvocation", true)))));

        assertEquals("CAPABILITY_INPUT_INVALID", rejected.code());
        assertEquals(0, requests.get());
    }

    @Test
    void acceptedScalarDtoAndArrayDeclarationsReachTheLocalSdkHandler() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<String> body = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/orders/lookup", exchange -> {
            requests.incrementAndGet();
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = "{\"success\":true,\"data\":{\"ok\":true}}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        RegistrySecurityService credentials = mock(RegistrySecurityService.class);
        var tool = method();
        tool.parametersJson = "["
                + "{\"name\":\"orderNo\",\"type\":\"string\",\"required\":true,\"metadata\":{\"enum\":[\"O-1\"]}},"
                + "{\"name\":\"request\",\"type\":\"object\",\"required\":true,\"children\":[{\"name\":\"quantity\",\"type\":\"integer\",\"required\":true,\"metadata\":{\"minimum\":1}}]},"
                + "{\"name\":\"items\",\"type\":\"array\",\"required\":true,\"children\":[{\"name\":\"sku\",\"type\":\"string\",\"required\":true}]}] ";
        RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setId(1L); credential.setRevision(1L); credential.setProjectId(7L); credential.setProjectCode("orders"); credential.setStatus("ACTIVE");
        credential.setAppKey("orders-app"); credential.setAppSecret("local-test-secret");
        when(credentials.findPrimaryActiveCredential("orders")).thenReturn(Optional.of(credential));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(tool.catalog(),
                new DefaultCapabilityHttpToolInvoker(new RestTemplateBuilder(),
                        mock(CapabilityOutboundTransportPolicy.class), new ObjectMapper()),
                credentials, acceptedGuard(tool));

        service.execute(CapabilityInvocationRequest.fromRuntime("orders:lookup", consoleRequest(tool, Map.of("orderNo", "O-1",
                "request", Map.of("quantity", 2), "items", java.util.List.of(Map.of("sku", "SKU-1"))))));

        assertEquals(1, requests.get());
        assertTrueJson(body.get(), "orderNo", "O-1");
    }

    @Test
    void declaredTypeEnumAndBoundaryErrorsReachNoHttpHandler() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/orders/lookup", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        RegistrySecurityService credentials = mock(RegistrySecurityService.class);
        var tool = method();
        tool.parametersJson = "[{\"name\":\"quantity\",\"type\":\"integer\",\"required\":true,"
                + "\"metadata\":{\"enum\":[2,3],\"minimum\":2,\"maximum\":3}}]";
        RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setId(1L); credential.setRevision(1L); credential.setProjectId(7L); credential.setProjectCode("orders"); credential.setStatus("ACTIVE");
        credential.setAppKey("orders-app"); credential.setAppSecret("local-test-secret");
        when(credentials.findPrimaryActiveCredential("orders")).thenReturn(Optional.of(credential));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(tool.catalog(),
                new DefaultCapabilityHttpToolInvoker(new RestTemplateBuilder(),
                        mock(CapabilityOutboundTransportPolicy.class), new ObjectMapper()),
                credentials, acceptedGuard(tool));

        for (Object invalid : java.util.List.of("two", 1, 4)) {
            CapabilityInvocationPolicyException rejected = assertThrows(CapabilityInvocationPolicyException.class,
                    () -> service.execute(CapabilityInvocationRequest.fromRuntime("orders:lookup", consoleRequest(tool, Map.of("quantity", invalid)))));
            assertEquals("CAPABILITY_INPUT_INVALID", rejected.code());
        }
        assertEquals(0, requests.get());
    }

    @Test
    void localSdkBusinessFailureIsReturnedWithoutASecondOutboundAttempt() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/orders/lookup", exchange -> {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            byte[] response = "{\"success\":false,\"code\":\"ORDER_CLOSED\",\"message\":\"business rejected\"}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();

        RegistrySecurityService credentials = mock(RegistrySecurityService.class);
        var tool = method();
        tool.parametersJson = "[{\"name\":\"orderNo\",\"type\":\"string\",\"required\":true}]";
        RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setId(1L); credential.setRevision(1L); credential.setProjectId(7L); credential.setProjectCode("orders"); credential.setStatus("ACTIVE");
        credential.setAppKey("orders-app"); credential.setAppSecret("local-test-secret");
        when(credentials.findPrimaryActiveCredential("orders")).thenReturn(Optional.of(credential));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(tool.catalog(),
                new DefaultCapabilityHttpToolInvoker(new RestTemplateBuilder(),
                        mock(CapabilityOutboundTransportPolicy.class), new ObjectMapper()),
                credentials, acceptedGuard(tool));

        Map<String, Object> result = service.execute(CapabilityInvocationRequest.fromRuntime("orders:lookup", consoleRequest(tool, Map.of("orderNo", "O-closed"))));

        assertEquals(1, requests.get());
        assertEquals(false, result.get("success"));
        assertEquals("CAPABILITY_BUSINESS_RESPONSE_FAILED", result.get("code"));
        assertEquals("ORDER_CLOSED", result.get("businessCode"));
    }

    @Test
    void localSdkDeadlineTimeoutHasOneOutboundAttempt() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/orders/lookup", exchange -> {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            try {
                Thread.sleep(1_200L);
                byte[] response = "{\"success\":true}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();

        RegistrySecurityService credentials = mock(RegistrySecurityService.class);
        var tool = method();
        tool.parametersJson = "[{\"name\":\"orderNo\",\"type\":\"string\",\"required\":true}]";
        RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setId(1L); credential.setRevision(1L); credential.setProjectId(7L); credential.setProjectCode("orders"); credential.setStatus("ACTIVE");
        credential.setAppKey("orders-app"); credential.setAppSecret("local-test-secret");
        when(credentials.findPrimaryActiveCredential("orders")).thenReturn(Optional.of(credential));
        CapabilityToolExecutionService service = new CapabilityToolExecutionService(tool.catalog(),
                new DefaultCapabilityHttpToolInvoker(new RestTemplateBuilder(),
                        mock(CapabilityOutboundTransportPolicy.class), new ObjectMapper()),
                credentials, acceptedGuard(tool));
        Map<String, Object> request = new LinkedHashMap<>(consoleRequest(tool, Map.of("orderNo", "O-timeout")));
        request.put("deadlineEpochMs", System.currentTimeMillis() + 350L);

        assertThrows(org.springframework.web.client.ResourceAccessException.class,
                () -> service.execute(CapabilityInvocationRequest.fromRuntime("orders:lookup", request)));
        assertEquals(1, requests.get());
    }

    @Test
    void studioProjectMethodRechecksIdentitySourceReadonlyCredentialAndInputBeforeAnyHttpRequest() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/orders/lookup", exchange -> { requests.incrementAndGet(); exchange.sendResponseHeaders(200, -1); exchange.close(); });
        server.start();
        for (String mutation : java.util.List.of("project", "user", "credential", "roles", "write", "unknown", "missing", "hash")) {
            RegistrySecurityService credentials = mock(RegistrySecurityService.class);
            var tool = method();
            tool.parametersJson = "[{\"name\":\"orderNo\",\"type\":\"string\",\"required\":true}]";
            RegistryCredentialEntity credential = new RegistryCredentialEntity();
        credential.setId(1L); credential.setRevision(1L); credential.setProjectId(7L); credential.setProjectCode("orders"); credential.setStatus("ACTIVE");
            credential.setProjectCode("orders"); credential.setAppKey("orders-app"); credential.setAppSecret("local-test-secret");
            when(credentials.findPrimaryActiveCredential("orders")).thenReturn(
                    "credential".equals(mutation) ? Optional.empty() : Optional.of(credential));
            if ("roles".equals(mutation)) tool.metadata = Map.of("requiredRoles", java.util.List.of("reader"));
            if ("write".equals(mutation)) tool.sideEffect = "WRITE";
            if ("unknown".equals(mutation)) tool.sideEffect = "UNKNOWN";
            Map<String, Object> context = new LinkedHashMap<>(Map.of("tenantId", "project".equals(mutation) ? "other" : "orders"));
            if ("user".equals(mutation)) context.put("externalUserId", "platform:42");
            Map<String, Object> constraints = new LinkedHashMap<>(Map.of("studioReadOnlyTrial", true,
                    "expectedQualifiedName", "orders:lookup", "expectedProjectCode", "orders", "expectedProjectId", 7L,
                    "expectedContractHash", "hash".equals(mutation) ? "b".repeat(64) : tool.invocationHash(), "expectedExecutionRevision", tool.executionRevision(), "requireSignedInvocation", true));
            var service = new CapabilityToolExecutionService(tool.catalog(), new DefaultCapabilityHttpToolInvoker(new RestTemplateBuilder(),
                    mock(CapabilityOutboundTransportPolicy.class), new ObjectMapper()), credentials, acceptedGuard(tool));
            assertThrows(RuntimeException.class, () -> service.execute(CapabilityInvocationRequest.fromRuntime("orders:lookup", Map.of("input",
                    "missing".equals(mutation) ? Map.of() : Map.of("orderNo", "O-42"), "context", context, "constraints", constraints))), mutation);
            assertEquals(0, requests.get(), mutation + " must reject before HTTP dispatch");
        }
    }

    private BusinessMethodExecutionFixtures method() {
        var method = new BusinessMethodExecutionFixtures("orders:lookup");
        method.assetId = 1L;
        method.title = "Lookup";
        method.baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        method.endpointPath = "/orders/lookup";
        method.metadata = Map.of("requiredRoles", java.util.List.of());
        return method;
    }

    private Map<String, Object> consoleRequest(BusinessMethodExecutionFixtures tool, Map<String, Object> input) {
        return Map.of("input", input, "context", Map.of(), "constraints", Map.of(
                "consoleCapabilityInvocation", true, "expectedQualifiedName", "orders:lookup",
                "expectedProjectCode", "orders", "expectedProjectId", 7L,
                "expectedContractHash", tool.invocationHash(), "expectedExecutionRevision", tool.executionRevision(), "requireSignedInvocation", true));
    }

    private CapabilitySourceContractGuard acceptedGuard(BusinessMethodExecutionFixtures method) {
        var lifecycle = mock(CapabilityChangeLifecycle.class);
        when(lifecycle.sourceState(method.qualifiedName)).thenAnswer(call -> {
            var state = new CapabilitySourceStateEntity();
            String hash = method.invocationHash();
            state.setSourceContractHash(hash);
            state.setAcceptedContractHash(hash);
            state.setAvailability("READY");
            return state;
        });
        return new CapabilitySourceContractGuard(lifecycle, new CapabilityChangePolicy(new ObjectMapper()));
    }

    private void assertTrueJson(String json, String field, Object value) throws Exception {
        if (field.isEmpty()) {
            assertEquals(java.util.List.of(), new ObjectMapper().readValue(json, java.util.List.class));
        } else {
            assertEquals(value, new ObjectMapper().readTree(json).path(field).asText());
        }
    }
}
