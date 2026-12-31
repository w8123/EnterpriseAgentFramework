package com.enterprise.ai.capability.internal;

import com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory;
import com.enterprise.ai.common.capability.CapabilityInvocationRequest;
import com.enterprise.ai.common.capability.CapabilityInvocationResponse;
import com.enterprise.ai.common.capability.CapabilityInvocationStatus;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;

import java.lang.reflect.Method;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;

class CapabilityToolInternalControllerTest {

    @Test
    void exposesCanonicalInvocationRoute() throws Exception {
        Method invoke = CapabilityToolInternalController.class.getMethod("invoke", Map.class);
        PostMapping mapping = invoke.getAnnotation(PostMapping.class);
        assertArrayEquals(new String[] {"/internal/capability/invocations"}, mapping.value());
    }

    @Test
    void canonicalInvocationUsesStrictWireContract() {
        CapabilityInvocationApplicationService invocationService =
                mock(CapabilityInvocationApplicationService.class);
        CapabilityToolInternalController controller = new CapabilityToolInternalController(
                mock(CapabilityToolLookupService.class),
                invocationService);
        CapabilityInvocationResponse typed = new CapabilityInvocationResponse(
                1, "inv-2", "orders:queryOrder", "orders_queryOrder", "查询订单",
                CapabilityInvocationStatus.SUCCEEDED, true, Map.of("value", "ok"),
                null, null, CapabilityInvocationFailureCategory.NONE, false,
                1L, 1, null, Map.of("statusCode", 200));
        when(invocationService.invoke(any(CapabilityInvocationRequest.class))).thenReturn(typed);

        ResponseEntity<?> accepted = controller.invoke(Map.of(
                "contractVersion", 1,
                "invocationId", "inv-2",
                "qualifiedName", "orders:queryOrder",
                "input", Map.of("value", "ok"),
                "context", Map.of()));
        ResponseEntity<?> rejected = controller.invoke(Map.of(
                "contractVersion", 2,
                "invocationId", "inv-2",
                "qualifiedName", "orders:queryOrder"));

        assertEquals(HttpStatus.OK, accepted.getStatusCode());
        assertEquals(typed, accepted.getBody());
        assertEquals(HttpStatus.BAD_REQUEST, rejected.getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, controller.invoke(Map.of("input", Map.of())).getStatusCode());
        verify(invocationService).invoke(any(CapabilityInvocationRequest.class));
    }
}
