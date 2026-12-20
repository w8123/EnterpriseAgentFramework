package com.enterprise.ai.runtime.client.control;

import com.enterprise.ai.common.resources.SdkResourceBinding;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RuntimeSdkResourceGuardTest {
    private final List<SdkResourceBinding> bindings = List.of(SdkResourceBinding.model("order-summary", "model-17"));

    @Test
    void rechecksThePinnedProjectAndTargetOnEveryUse() {
        var checks = new AtomicInteger();
        var guard = new RuntimeSdkResourceGuard(request -> {
            assertEquals(new SdkResourceBinding.Check(42L, "order-service", bindings), request);
            return new SdkResourceBinding.Decision(checks.incrementAndGet() == 1);
        });

        guard.require(42L, "order-service", bindings);
        assertThrows(IllegalStateException.class, () -> guard.require(42L, "order-service", bindings));
        assertEquals(2, checks.get());
    }

    @Test
    void missingContextOrUnconfirmedDecisionStopsExecution() {
        var guard = new RuntimeSdkResourceGuard(request -> null);
        assertThrows(IllegalStateException.class, () -> guard.require(null, "order-service", bindings));
        assertThrows(IllegalStateException.class, () -> guard.require(42L, "", bindings));
        assertThrows(IllegalStateException.class, () -> guard.require(42L, "order-service", List.of()));
        assertThrows(IllegalStateException.class, () -> guard.require(42L, "order-service", bindings));

        var unavailable = new RuntimeSdkResourceGuard(request -> { throw new IllegalStateException("control unavailable"); });
        assertThrows(IllegalStateException.class, () -> unavailable.require(42L, "order-service", bindings));
    }
}
