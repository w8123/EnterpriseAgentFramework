package com.enterprise.ai.capability.externalapi;

import com.enterprise.ai.capability.internalauth.CapabilityVerifiedInternalServiceAuth;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequiredArgsConstructor
public class ApiMarketExecutionController {
    private final ExternalApiCatalogService catalog;

    @GetMapping("/internal/capability/api-market/operations/{operationId}/execution-context")
    public ApiMarketHttpApiBindingService.ExecutionContext context(HttpServletRequest request, @PathVariable long operationId) {
        if (!(request.getAttribute(CapabilityVerifiedInternalServiceAuth.REQUEST_ATTR) instanceof CapabilityVerifiedInternalServiceAuth auth)
                || !InternalServiceAuthHeaders.CALLER_RUNTIME.equals(auth.caller())
                || !InternalServiceAuthHeaders.IDENTITY_SOURCE_RUNTIME_UNTRUSTED.equals(auth.identitySource())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return catalog.executionContext(operationId);
    }
}
