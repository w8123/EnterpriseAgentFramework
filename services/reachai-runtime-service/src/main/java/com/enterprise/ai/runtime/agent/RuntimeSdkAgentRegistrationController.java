package com.enterprise.ai.runtime.agent;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

/** InternalServiceAuthFilter requires a signed Control project identity equal to the path project. */
@RestController
@RequiredArgsConstructor
public class RuntimeSdkAgentRegistrationController {
    private final RuntimeSdkAgentRegistrationService registration;

    @PostMapping("/internal/runtime/registry/projects/{projectCode}/agents/sync")
    public ResponseEntity<?> sync(@PathVariable String projectCode,
                                  @RequestBody RuntimeSdkAgentRegistrationService.Batch batch) {
        try { return ResponseEntity.ok(Map.of("items", registration.sync(projectCode, batch))); }
        catch (RuntimeAgentConfigConflictException conflict) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", conflict.getMessage()));
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(Map.of("message", invalid.getMessage()));
        }
    }
}
