package com.enterprise.ai.capability.internal;

import com.enterprise.ai.common.capability.InputDefaultPolicy;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** Signed Control-only requests, as enforced by CapabilityInternalAuthFilter. */
@RestController
@RequiredArgsConstructor
public class InputDefaultPolicyInternalController {
    private final InputDefaultPolicyService service;

    @PostMapping("/internal/capability/input-default-policies/read")
    public InputDefaultPolicy read(@RequestBody InputDefaultPolicy.Request request) {
        return service.read(request);
    }

    @PostMapping("/internal/capability/input-default-policies/replace")
    public InputDefaultPolicy replace(@RequestBody InputDefaultPolicy.Request request) {
        return service.replace(request);
    }
}
