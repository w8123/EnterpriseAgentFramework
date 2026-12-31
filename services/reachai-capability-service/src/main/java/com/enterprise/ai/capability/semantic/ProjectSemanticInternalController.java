package com.enterprise.ai.capability.semantic;

import com.enterprise.ai.capability.internalauth.CapabilityVerifiedInternalServiceAuth;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/internal/capability/projects/{projectCode}/semantics")
@RequiredArgsConstructor
public class ProjectSemanticInternalController {
    private final ProjectSemanticService semantics;

    @GetMapping
    public ObjectNode get(@PathVariable String projectCode,
                          @RequestParam(required = false) List<String> qualifiedNames,
                          @RequestParam(required = false) String module,
                          @RequestParam(required = false) String keyword,
                          @RequestParam(defaultValue = "1") int page,
                          @RequestParam(required = false) Integer pageSize,
                          @RequestParam(required = false) String projection) {
        if (projection == null) return semantics.get(projectCode, qualifiedNames, module, keyword, page, pageSize);
        SemanticInput.require("directory".equals(projection), "projection");
        return semantics.directory(projectCode, qualifiedNames, module, keyword, page, pageSize == null ? 20 : pageSize);
    }

    @PostMapping("/upsert")
    public ObjectNode upsert(@PathVariable String projectCode, @RequestBody ObjectNode body,
                             HttpServletRequest request) {
        return semantics.upsert(projectCode, body, actor(request));
    }

    @PostMapping("/disputes/{disputeId}/resolve")
    public ObjectNode resolve(@PathVariable String projectCode, @PathVariable String disputeId, @RequestBody ObjectNode body,
                              HttpServletRequest request) {
        return semantics.resolve(projectCode, disputeId, body, actor(request));
    }

    @GetMapping("/runtime-snapshot")
    public ObjectNode snapshot(@PathVariable String projectCode, @RequestParam(required = false) Long knownProjectId,
                               @RequestParam(required = false) Integer knownRevision) {
        return semantics.snapshot(projectCode, knownProjectId, knownRevision);
    }

    private Long actor(HttpServletRequest request) {
        var auth = (CapabilityVerifiedInternalServiceAuth) request.getAttribute(CapabilityVerifiedInternalServiceAuth.REQUEST_ATTR);
        SemanticInput.require(auth != null, "actor");
        return "control-service".equals(auth.identityUserId()) ? null : Long.valueOf(auth.identityUserId());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> invalid(IllegalArgumentException invalid) {
        return Map.of("code", "INVALID_PROJECT_SEMANTICS", "message", invalid.getMessage());
    }
}
