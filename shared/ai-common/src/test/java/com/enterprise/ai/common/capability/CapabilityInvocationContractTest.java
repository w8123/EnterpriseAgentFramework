package com.enterprise.ai.common.capability;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CapabilityInvocationContractTest {

    @Test
    void rejectsTargetMismatchAndClassifiesInvokerFailuresFailClosed() {
        assertThrows(IllegalArgumentException.class, () -> CapabilityInvocationRequest.fromRuntime(
                "orders:query", Map.of("qualifiedName", "orders:update")));

        CapabilityInvocationRequest request = CapabilityInvocationRequest.fromRuntime(
                "orders:query", Map.of("invocationId", "inv-1"));
        CapabilityInvocationResponse business = CapabilityInvocationResponse.fromInvokerResult(request, Map.of(
                "success", false,
                "code", "CAPABILITY_BUSINESS_RESPONSE_FAILED",
                "businessCode", "ORDER_CLOSED",
                "message", "closed"));
        assertEquals(CapabilityInvocationStatus.BUSINESS_FAILED, business.status());
        assertEquals(CapabilityInvocationFailureCategory.BUSINESS_RESPONSE, business.failureCategory());
        assertFalse(business.retryable());

        CapabilityInvocationResponse unknown = CapabilityInvocationResponse.fromInvokerResult(request, Map.of(
                "success", false,
                "code", "UNKNOWN",
                "retryable", true));
        assertEquals(CapabilityInvocationStatus.TECHNICAL_FAILED, unknown.status());
        assertEquals(CapabilityInvocationFailureCategory.INTERNAL, unknown.failureCategory());
        assertFalse(unknown.retryable());
    }

    @Test
    void rejectsUnknownOrContradictoryFailureCategories() {
        var request = CapabilityInvocationRequest.fromRuntime("orders:query", Map.of("invocationId", "inv-1"));
        assertThrows(IllegalArgumentException.class, () -> CapabilityInvocationResponse.fromInvokerResult(
                request, Map.of("success", true, "failureCategory", "TIMEOUT")));
        assertThrows(IllegalArgumentException.class, () -> CapabilityInvocationResponse.fromInvokerResult(
                request, Map.of("success", false, "failureCategory", "NONE")));
        assertThrows(IllegalArgumentException.class, () -> CapabilityInvocationResponse.fromInvokerResult(
                request, Map.of("success", false, "failureCategory", "UNKNOWN")));
    }

    @Test
    void responseMetadataUsesOnlyTheStableAllowlist() {
        CapabilityInvocationResponse response = new CapabilityInvocationResponse(
                1, "inv-1", "orders:query", "query", "Query",
                CapabilityInvocationStatus.SUCCEEDED, true, Map.of("total", 1),
                null, null, CapabilityInvocationFailureCategory.NONE, false,
                4L, 1, null,
                Map.of("statusCode", 200, "Authorization", "must-not-leak", "headers", Map.of()));
        assertEquals(Map.of("statusCode", 200), response.safeMetadata());
    }

    @Test
    void responseMetadataAllowsOnlyBoundedInputDiagnosticPathAndReason() {
        CapabilityInvocationResponse response = new CapabilityInvocationResponse(
                1, "inv-2", "orders:query", "query", "Query",
                CapabilityInvocationStatus.REJECTED, false, null,
                "CAPABILITY_INPUT_INVALID", "safe", CapabilityInvocationFailureCategory.POLICY_REJECTED, false,
                1L, 1, null,
                Map.of("inputDiagnostics", List.of(
                        Map.of("path", "request.phone", "reason", "REQUIRED", "value", "sentinel"),
                        Map.of("path", "request.phone", "reason", "BAD reason with raw sentinel"))));

        assertEquals(List.of(Map.of("path", "request.phone", "reason", "REQUIRED")),
                response.safeMetadata().get("inputDiagnostics"));
        assertFalse(response.safeMetadata().toString().contains("sentinel"));
    }

    @Test
    void wireRoundTripPreservesExecutionControlFields() {
        CapabilityInvocationRequest request = new CapabilityInvocationRequest(
                1,
                "inv-7",
                "orders:query",
                Map.of("orderNo", "A001"),
                Map.of(),
                Map.of(),
                Map.of(),
                123456789L,
                "wf:inv-7",
                Map.of("traceparent", "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01"));

        Map<String, Object> wire = request.toWireMap();
        assertEquals(request, CapabilityInvocationRequest.fromWire(wire));

        assertEquals("inv-7", wire.get("invocationId"));
        assertEquals(123456789L, wire.get("deadlineEpochMs"));
        assertEquals("wf:inv-7", wire.get("idempotencyKey"));
        assertEquals(request.traceContext(), wire.get("traceContext"));
    }

    @Test
    void canonicalWireParserRejectsMissingCorrelationVersionAndMalformedDeadline() {
        assertThrows(IllegalArgumentException.class,
                () -> CapabilityInvocationRequest.fromWire(Map.of(
                        "contractVersion", 2,
                        "invocationId", "inv-1",
                        "qualifiedName", "orders:query")));
        assertThrows(IllegalArgumentException.class,
                () -> CapabilityInvocationRequest.fromWire(Map.of(
                        "contractVersion", 1,
                        "qualifiedName", "orders:query")));
        assertThrows(IllegalArgumentException.class,
                () -> CapabilityInvocationRequest.fromWire(Map.of(
                        "contractVersion", 1,
                        "invocationId", "inv-1",
                        "qualifiedName", "orders:query",
                        "deadlineEpochMs", "tomorrow")));
    }
}
