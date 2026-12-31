package com.enterprise.ai.runtime.internal;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.Map;

/** Commands, including the list scope, are signed by Control for a verified console session. */
@RestController
@RequestMapping("/api/flow-evolution/experience")
@RequiredArgsConstructor
public class RuntimeSopExperienceController {
    private final RuntimeSopExperience service;
    public record Scope(boolean global, List<String> projects) {}

    @PostMapping("/list")
    public Map<String, List<RuntimeSopExperience.Entry>> list(@RequestBody Scope scope) {
        if (scope.global() == (scope.projects() != null)) throw new IllegalArgumentException("项目范围无效");
        return Map.of("items", service.list(scope.projects()));
    }

    @PostMapping("/propose")
    public RuntimeSopExperience.Entry propose(@RequestBody RuntimeSopExperience.Proposal proposal) {
        return service.propose(proposal);
    }

    @PostMapping("/review")
    public RuntimeSopExperience.Entry review(@RequestBody RuntimeSopExperience.Review review) {
        return service.review(review);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<?> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("code", "SOP_EXPERIENCE_INVALID", "message", e.getMessage()));
    }

    @ExceptionHandler(RuntimeSopExperience.Conflict.class)
    ResponseEntity<?> conflict(RuntimeSopExperience.Conflict e) {
        return ResponseEntity.status(409).body(Map.of("code", "SOP_EXPERIENCE_CONFLICT", "message", e.getMessage()));
    }
}
