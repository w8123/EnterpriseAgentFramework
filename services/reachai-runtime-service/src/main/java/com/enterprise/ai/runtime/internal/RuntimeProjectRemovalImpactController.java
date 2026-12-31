package com.enterprise.ai.runtime.internal;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** The caller may manage the source project without having access to its consumers. */
@RestController
@RequiredArgsConstructor
public class RuntimeProjectRemovalImpactController {
    private final RuntimeProjectRemovalImpact impact;

    @PostMapping("/internal/runtime/project-removal-impact")
    public RuntimeProjectRemovalImpact.Evidence inspect(@RequestBody RuntimeProjectRemovalImpact.Query query) {
        return impact.inspect(query);
    }
}
