package com.enterprise.ai.capability.internal;

import com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory;
import com.enterprise.ai.common.capability.CapabilityInvocationRequest;
import com.enterprise.ai.common.capability.CapabilityInvocationResponse;
import com.enterprise.ai.common.capability.CapabilityInvocationStatus;
import org.junit.jupiter.api.Test;

import java.net.ConnectException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CapabilityInvocationApplicationServiceTest {

    @Test
    void returnsCorrelatedSafeSuccessThroughExactlyOneInvoker() {
        CapabilityInvocationAssetResolver resolver = mock(CapabilityInvocationAssetResolver.class);
        CapabilityInvocationAsset asset = asset("CATALOG_HTTP", true);
        when(resolver.require("orders:queryOrder")).thenReturn(asset);
        CapabilityInvoker invoker = mock(CapabilityInvoker.class);
        when(invoker.supports(asset)).thenReturn(true);
        when(invoker.invoke(any(), any())).thenReturn(Map.of(
                "success", true,
                "data", Map.of("orderStatus", "PAID"),
                "metadata", Map.of("statusCode", 200, "Authorization", "must-not-leak")));
        CapabilityInvocationApplicationService service = service(resolver, invoker);

        CapabilityInvocationResponse response = service.invoke(request(
                "inv-1", System.currentTimeMillis() + 30_000));

        assertEquals("inv-1", response.invocationId());
        assertEquals(CapabilityInvocationStatus.SUCCEEDED, response.status());
        assertEquals(CapabilityInvocationFailureCategory.NONE, response.failureCategory());
        assertEquals(Map.of("orderStatus", "PAID"), response.data());
        assertEquals(Map.of("statusCode", 200), response.safeMetadata());
    }

    @Test
    void absentOrConflictingInvokerStatusCannotProduceAReceipt() {
        var resolver = mock(CapabilityInvocationAssetResolver.class);
        var asset = asset("CATALOG_HTTP", true);
        when(resolver.require("orders:queryOrder")).thenReturn(asset);
        var invoker = mock(CapabilityInvoker.class);
        when(invoker.supports(asset)).thenReturn(true);
        when(invoker.invoke(any(), any())).thenReturn(null)
                .thenReturn(Map.of("data", "no confirmation"))
                .thenReturn(Map.of("success", false, "status", "SUCCEEDED"))
                .thenReturn(Map.of("success", true, "result", "not business data"));
        var service = service(resolver, invoker);
        for (int i = 0; i < 3; i++) {
            var response = service.invoke(request("missing-" + i, null));
            assertEquals(CapabilityInvocationFailureCategory.RESPONSE_INVALID, response.failureCategory());
            assertEquals(false, response.retryable());
            assertEquals(false, response.success());
        }
        var empty = service.invoke(request("empty", null));
        assertEquals(true, empty.success());
        org.junit.jupiter.api.Assertions.assertNull(empty.data());
    }

    @Test
    void classifiesBusinessFailureAndExpiredDeadlineWithoutInvokingTransport() {
        CapabilityInvocationAssetResolver resolver = mock(CapabilityInvocationAssetResolver.class);
        CapabilityInvocationAsset asset = asset("CATALOG_HTTP", true);
        when(resolver.require("orders:queryOrder")).thenReturn(asset);
        CapabilityInvoker invoker = mock(CapabilityInvoker.class);
        when(invoker.supports(asset)).thenReturn(true);
        when(invoker.invoke(any(), any())).thenReturn(Map.of(
                "success", false,
                "code", "CAPABILITY_BUSINESS_RESPONSE_FAILED",
                "message", "order rejected",
                "businessCode", "ORDER_REJECTED"));
        CapabilityInvocationApplicationService service = service(resolver, invoker);

        CapabilityInvocationResponse business = service.invoke(request("inv-business", null));
        assertEquals(CapabilityInvocationStatus.BUSINESS_FAILED, business.status());
        assertEquals(CapabilityInvocationFailureCategory.BUSINESS_RESPONSE, business.failureCategory());

        CapabilityInvocationResponse expired = service.invoke(
                request("inv-expired", System.currentTimeMillis() - 1));
        assertEquals(CapabilityInvocationStatus.TECHNICAL_FAILED, expired.status());
        assertEquals(CapabilityInvocationFailureCategory.TIMEOUT, expired.failureCategory());
        assertEquals(false, expired.retryable());
        verify(invoker, org.mockito.Mockito.times(1)).invoke(any(), any());
    }

    @Test
    void exposesRetryableConnectivityButFailsClosedForUnknownInvoker() {
        CapabilityInvocationAssetResolver resolver = mock(CapabilityInvocationAssetResolver.class);
        CapabilityInvocationAsset asset = asset("CATALOG_HTTP", true);
        when(resolver.require("orders:queryOrder")).thenReturn(asset);
        CapabilityInvoker failing = mock(CapabilityInvoker.class);
        when(failing.supports(asset)).thenReturn(true);
        when(failing.invoke(any(), any())).thenThrow(new RuntimeException(new ConnectException("refused")));
        CapabilityInvocationResponse connectivity = service(resolver, failing)
                .invoke(request("inv-connect", null));
        assertEquals(CapabilityInvocationStatus.TECHNICAL_FAILED, connectivity.status());
        assertEquals(CapabilityInvocationFailureCategory.CONNECTIVITY, connectivity.failureCategory());
        assertEquals(true, connectivity.retryable());

        CapabilityInvocationResponse unsupported = new CapabilityInvocationApplicationService(
                resolver, new CapabilityInvocationPolicyChain(), new CapabilityInvokerRegistry(List.of()))
                .invoke(request("inv-unsupported", null));
        assertEquals(CapabilityInvocationStatus.REJECTED, unsupported.status());
        assertEquals(CapabilityInvocationFailureCategory.CONFIGURATION_INVALID,
                unsupported.failureCategory());
        assertNull(unsupported.data());
    }

    @Test
    void retiredIndependentAssetCannotDispatchAnInvocation() {
        CapabilityInvocationAssetResolver resolver = mock(CapabilityInvocationAssetResolver.class);
        when(resolver.require("orders:queryOrder")).thenThrow(new CapabilityInvocationPolicyException(
                "CAPABILITY_TOOL_NOT_FOUND", CapabilityInvocationFailureCategory.NOT_FOUND, "Business method not found"));
        CapabilityInvocationApplicationService service = service(resolver);

        CapabilityInvocationResponse response = service.invoke(request("inv-echo", null));

        assertEquals(CapabilityInvocationStatus.REJECTED, response.status());
        assertEquals(CapabilityInvocationFailureCategory.NOT_FOUND, response.failureCategory());
        assertNull(response.data());
    }

    @Test
    void classifiesDeadlineExpiryBetweenPolicyAndNetworkAsNonRetryableTimeout() {
        CapabilityInvocationAssetResolver resolver = mock(CapabilityInvocationAssetResolver.class);
        CapabilityInvocationAsset asset = asset("CATALOG_HTTP", true);
        when(resolver.require("orders:queryOrder")).thenReturn(asset);
        CapabilityInvoker invoker = mock(CapabilityInvoker.class);
        when(invoker.supports(asset)).thenReturn(true);
        when(invoker.invoke(any(), any()))
                .thenThrow(new CapabilityInvocationPolicyException("CAPABILITY_DEADLINE_EXCEEDED",
                        CapabilityInvocationFailureCategory.TIMEOUT, "请求已超时"));

        CapabilityInvocationResponse response = service(resolver, invoker)
                .invoke(request("inv-deadline-race", System.currentTimeMillis() + 30_000));

        assertEquals(CapabilityInvocationStatus.TECHNICAL_FAILED, response.status());
        assertEquals(CapabilityInvocationFailureCategory.TIMEOUT, response.failureCategory());
        assertEquals(false, response.retryable());
        assertEquals("CAPABILITY_DEADLINE_EXCEEDED", response.code());
    }

    @Test
    void onlyTypedCausesCanTriggerTransportRetryAndRawErrorsArePrivate() {
        var resolver = mock(CapabilityInvocationAssetResolver.class);
        var asset = asset("CATALOG_HTTP", true);
        when(resolver.require(asset.qualifiedName())).thenReturn(asset);
        var invoker = mock(CapabilityInvoker.class);
        when(invoker.supports(asset)).thenReturn(true);
        String raw = "deadline timeout connect identity password=internal-value";
        when(invoker.invoke(any(), any())).thenThrow(new RuntimeException(raw),
                new IllegalStateException(raw), new RuntimeException(new java.net.SocketTimeoutException(raw)));
        var service = service(resolver, invoker);
        var unknown = service.invoke(request("inv-untyped", null));
        assertEquals(CapabilityInvocationFailureCategory.INTERNAL, unknown.failureCategory());
        assertEquals(false, unknown.retryable());
        var state = service.invoke(request("inv-state", null));
        assertEquals(CapabilityInvocationFailureCategory.CONFIGURATION_INVALID, state.failureCategory());
        assertEquals(false, state.retryable());
        var timedOut = service.invoke(request("inv-network", null));
        assertEquals(CapabilityInvocationFailureCategory.TIMEOUT, timedOut.failureCategory());
        assertEquals(true, timedOut.retryable());
        for (var result : List.of(unknown, state, timedOut)) {
            assertEquals(false, result.message().contains("internal-value"));
        }
    }

    private CapabilityInvocationApplicationService service(CapabilityInvocationAssetResolver resolver,
                                                           CapabilityInvoker... invokers) {
        return new CapabilityInvocationApplicationService(
                resolver,
                new CapabilityInvocationPolicyChain(),
                new CapabilityInvokerRegistry(List.of(invokers)));
    }

    private CapabilityInvocationAsset asset(String executorType, boolean enabled) {
        return new CapabilityInvocationAsset(
                CapabilityInvocationAsset.Source.BUSINESS_METHOD,
                "orders:queryOrder", "queryOrder", "Query order", "orders",
                executorType, "READ_ONLY", enabled);
    }

    private CapabilityInvocationRequest request(String invocationId, Long deadline) {
        return new CapabilityInvocationRequest(
                1, invocationId, "orders:queryOrder", Map.of("orderNo", "A001"),
                Map.of(), Map.of(), Map.of(), deadline, "idem-1", Map.of("traceId", "trace-1"));
    }
}
