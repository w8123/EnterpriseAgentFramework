package com.enterprise.ai.control.knowledge;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Set;

/** Shared browser editing protocol; settings are saved atomically against the loaded owner revision. */
@RestController
@RequestMapping("/api/knowledge")
@RequiredArgsConstructor
public class KnowledgeSettingsController {
    private final KnowledgeSettingsGateway settings;
    private final PlatformRequestAuthorization authorization;

    @GetMapping("/bases/{kbCode}/settings-context")
    public ResponseEntity<?> context(HttpServletRequest request, @PathVariable String kbCode) {
        return respond(settings.context(authorization.requireAuthenticated(request), kbCode));
    }

    @PostMapping("/bases/{kbCode}/settings-preview")
    public ResponseEntity<?> preview(HttpServletRequest request,
                                     @PathVariable String kbCode,
                                     @RequestBody Map<String, Object> body) {
        validate(body);
        return respond(settings.preview(authorization.requireAuthenticated(request),
                kbCode, (String) body.get("baseRevision"), changes(body)));
    }

    @PutMapping("/bases/{kbCode}/settings-if-unchanged")
    public ResponseEntity<?> save(HttpServletRequest request,
                                  @PathVariable String kbCode,
                                  @RequestBody Map<String, Object> body) {
        validate(body);
        return respond(settings.save(authorization.requireAuthenticated(request),
                kbCode, (String) body.get("baseRevision"), changes(body)));
    }

    private void validate(Map<String, Object> body) {
        if (body == null || !Set.of("baseRevision", "changes").equals(body.keySet())
                || !(body.get("baseRevision") instanceof String)
                || !(body.get("changes") instanceof Map<?, ?>)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid settings command");
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> changes(Map<String, Object> body) {
        return (Map<String, Object>) body.get("changes");
    }

    private ResponseEntity<?> respond(ResponseEntity<?> response) {
        if (response == null) return ResponseEntity.status(502).build();
        if (!response.getStatusCode().is2xxSuccessful()) return ResponseEntity.status(response.getStatusCode()).build();
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .contentType(MediaType.APPLICATION_JSON).body(ApiResult.ok(response.getBody()));
    }
}
