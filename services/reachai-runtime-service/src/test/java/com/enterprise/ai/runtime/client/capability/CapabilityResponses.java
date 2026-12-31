package com.enterprise.ai.runtime.client.capability;

import com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory;
import com.enterprise.ai.common.capability.CapabilityInvocationRequest;
import com.enterprise.ai.common.capability.CapabilityInvocationResponse;
import com.enterprise.ai.common.capability.CapabilityInvocationStatus;
import org.mockito.stubbing.Answer;

import java.util.Map;

/** Test responses always echo the invocation and target received by the mock. */
public final class CapabilityResponses {
    private CapabilityResponses() {}

    public static CapabilityInvocationResponse success(String name, Map<String, Object> request, Object data) {
        var invocation = CapabilityInvocationRequest.fromRuntime(name, request);
        return new CapabilityInvocationResponse(invocation.contractVersion(), invocation.invocationId(),
                invocation.qualifiedName(), null, null, CapabilityInvocationStatus.SUCCEEDED, true, data,
                "OK", null, CapabilityInvocationFailureCategory.NONE, false, 1L, 1, null, Map.of());
    }

    public static Answer<CapabilityInvocationResponse> returning(Object data) {
        return call -> success(call.getArgument(0), call.getArgument(1), data);
    }
}
