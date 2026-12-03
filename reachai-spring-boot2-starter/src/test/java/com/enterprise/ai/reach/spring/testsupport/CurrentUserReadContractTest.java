package com.enterprise.ai.reach.spring.testsupport;

import com.enterprise.ai.reach.sdk.annotation.ReachCapability;
import com.enterprise.ai.reach.sdk.annotation.ReachParam;
import com.enterprise.ai.reach.sdk.annotation.ReachSideEffectLevel;
import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationClaims;
import com.enterprise.ai.reach.sdk.capability.ReachBusinessRefusal;
import com.enterprise.ai.reach.spring.ReachAiInvocationContextHolder;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.http.ResponseEntity;

import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Minimal executable example. Replace the two fixture records with your service and its test data. */
class CurrentUserReadContractTest {
    static class OrderService {
        int calls;

        @ReachCapability(name = "order.status", sideEffect = ReachSideEffectLevel.READ, businessIdentityRequired = true)
        public String status(@ReachParam(name = "orderNo") String orderNo) {
            calls++;
            String employee = ReachAiInvocationContextHolder.getRequired().getExternalUserId();
            if ("member-a".equals(employee) && "order-a".equals(orderNo)) return "READY";
            throw new ReachBusinessRefusal("无法查询这笔订单");
        }
    }

    @Test void checksOwnershipAndRejectsAProjectOnlyCallBeforeTheBusinessMethod() {
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            OrderService service = new OrderService();
            context.registerBean(OrderService.class, () -> service);
            context.refresh();
            SignedCapabilityFixture callbacks = new SignedCapabilityFixture(context, "orders");
            Map<String, Object> order = Collections.<String, Object>singletonMap("orderNo", "order-a");
            assertEquals("READY", callbacks.invoke("order.status", null, member("member-a"), order));

            ResponseEntity<?> other = (ResponseEntity<?>) callbacks.invoke("order.status", null, member("member-b"), order);
            assertEquals(422, other.getStatusCodeValue());
            assertEquals(ReachBusinessRefusal.CODE, ((Map<?, ?>) other.getBody()).get("code"));
            ResponseEntity<?> application = (ResponseEntity<?>) callbacks.invoke("order.status", null, member(null), order);
            assertEquals(403, application.getStatusCodeValue());
            assertEquals("CAPABILITY_BUSINESS_IDENTITY_REQUIRED", ((Map<?, ?>) application.getBody()).get("code"));
            assertEquals(2, service.calls);
        }
    }

    private ReachAiInvocationClaims.Builder member(String userId) {
        return ReachAiInvocationClaims.builder().externalUserId(userId).roles(Collections.singletonList("customer"));
    }
}
