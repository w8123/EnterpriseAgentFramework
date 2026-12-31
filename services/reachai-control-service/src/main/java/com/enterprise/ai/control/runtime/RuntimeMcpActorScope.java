package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/** Runtime controllers read the attested delegate from the current request. */
@Component
@lombok.RequiredArgsConstructor
final class RuntimeMcpActorScope {
    private final PlatformDelegatedRequestScope delegate;

    ResponseEntity<?> run(PlatformAuthenticatedSession actor, Supplier<ResponseEntity<?>> action) {
        return delegate.run(actor, request -> action.get());
    }

    ResponseEntity<?> run(PlatformAuthenticatedSession actor,
                          java.util.function.Function<jakarta.servlet.http.HttpServletRequest, ResponseEntity<?>> action) {
        return delegate.run(actor, action);
    }
}
