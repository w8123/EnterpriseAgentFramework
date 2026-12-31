package com.enterprise.ai.runtime.runops;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import java.util.Map;

@RestController
@RequiredArgsConstructor
public class RuntimeHostWorkflowEventController {
    private final RuntimeHostWorkflowEventService events;

    @PostMapping("/internal/runtime/registry/projects/{projectCode}/workflow-run-events")
    public ResponseEntity<?> record(@PathVariable String projectCode, @RequestBody JsonNode body) {
        try { return ResponseEntity.ok(events.record(projectCode, body)); }
        catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(Map.of("message", "Invalid JVM Workflow event or source revision"));
        }
    }
}
