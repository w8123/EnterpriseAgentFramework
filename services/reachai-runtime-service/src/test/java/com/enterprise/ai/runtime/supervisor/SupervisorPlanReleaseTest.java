package com.enterprise.ai.runtime.supervisor;

import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SupervisorPlanReleaseTest {
    @Test void nextPlanCanStartInsideTheResultCallback() {
        var releases = new AtomicInteger();
        int observed = SupervisorWorkflowExecutionScope.releaseBeforeResult(Mono.just("denied"), releases::incrementAndGet)
                .map(result -> releases.get()).block();
        assertEquals(1, observed);
        assertEquals(1, releases.get());
    }

    @Test void errorsAndCancellationReleaseOnlyTheirOwnReservation() {
        var releases = new AtomicInteger();
        int observed = SupervisorWorkflowExecutionScope.releaseBeforeResult(
                        Mono.<Integer>error(new IllegalStateException()), releases::incrementAndGet)
                .onErrorResume(error -> Mono.just(releases.get())).block();
        assertEquals(1, observed);
        var subscription = SupervisorWorkflowExecutionScope.releaseBeforeResult(Mono.never(), releases::incrementAndGet)
                .subscribe();
        subscription.dispose();
        subscription.dispose();
        assertEquals(2, releases.get());
    }
}
