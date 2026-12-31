package com.enterprise.ai.control.compliance;

import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.identity.PlatformPermissions;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Least-privilege administration API for durable cross-domain memory erasure. */
@RestController
@RequestMapping("/api/compliance/erasure-requests")
public class MemoryErasureController {

    private final MemoryErasureOrchestrationService service;
    private final PlatformRequestAuthorization authorizationService;
    private final PlatformAuthAuditService auditService;

    public MemoryErasureController(MemoryErasureOrchestrationService service,
                                   PlatformRequestAuthorization authorizationService,
                                   PlatformAuthAuditService auditService) {
        this.service = service;
        this.authorizationService = authorizationService;
        this.auditService = auditService;
    }

    @PostMapping
    public ResponseEntity<MemoryErasureOrchestrationService.RequestView> create(
            HttpServletRequest request,
            @RequestBody MemoryErasureOrchestrationService.CreateCommand command) {
        PlatformAuthenticatedSession actor = requireAdministrator(request);
        var result = service.create(command, actorId(actor));
        auditService.record(actor,
                result.created()
                        ? "MEMORY_ERASURE_REQUEST_CREATED"
                        : "MEMORY_ERASURE_REQUEST_REPLAYED",
                "MEMORY_ERASURE_REQUEST",
                result.requestId(),
                Map.of(
                        "tenantId", result.tenantId(),
                        "runtimeUserHash", result.runtimeUserHash(),
                        "reasonCode", result.reasonCode(),
                        "referenceId", result.referenceId()));
        return ResponseEntity.status(result.created() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(result);
    }

    @GetMapping
    public ResponseEntity<List<MemoryErasureOrchestrationService.RequestView>> list(
            HttpServletRequest request,
            @RequestParam(defaultValue = "20") int limit) {
        PlatformAuthenticatedSession actor = requireAdministrator(request);
        List<MemoryErasureOrchestrationService.RequestView> results = service.listRecent(limit);
        auditService.record(actor, "MEMORY_ERASURE_REQUESTS_LISTED",
                "MEMORY_ERASURE_REQUEST", "RECENT",
                Map.of("count", results.size()));
        return ResponseEntity.ok(results);
    }

    @GetMapping("/{requestId}")
    public ResponseEntity<MemoryErasureOrchestrationService.RequestView> get(
            HttpServletRequest request,
            @PathVariable String requestId) {
        PlatformAuthenticatedSession actor = requireAdministrator(request);
        var result = service.get(requestId);
        auditService.record(actor, "MEMORY_ERASURE_REQUEST_READ",
                "MEMORY_ERASURE_REQUEST", result.requestId(),
                Map.of("tenantId", result.tenantId(), "status", result.status()));
        return ResponseEntity.ok(result);
    }

    @PostMapping("/{requestId}/retry")
    public ResponseEntity<MemoryErasureOrchestrationService.RequestView> retry(
            HttpServletRequest request,
            @PathVariable String requestId) {
        PlatformAuthenticatedSession actor = requireAdministrator(request);
        var result = service.retry(requestId);
        auditService.record(actor, "MEMORY_ERASURE_RETRY_REQUESTED",
                "MEMORY_ERASURE_REQUEST", result.requestId(),
                Map.of("tenantId", result.tenantId()));
        return ResponseEntity.accepted().body(result);
    }

    @PostMapping("/{requestId}/domains/{domainCode}/evidence")
    public ResponseEntity<MemoryErasureOrchestrationService.RequestView> attest(
            HttpServletRequest request,
            @PathVariable String requestId,
            @PathVariable String domainCode,
            @RequestBody MemoryErasureOrchestrationService.EvidenceCommand command) {
        PlatformAuthenticatedSession actor = requireAdministrator(request);
        var result = service.attest(requestId, domainCode, command);
        var domain = result.domains().stream()
                .filter(value -> value.domainCode().equalsIgnoreCase(domainCode))
                .findFirst()
                .orElseThrow();
        LinkedHashMap<String, Object> details = new LinkedHashMap<>();
        details.put("domainCode", domain.domainCode());
        details.put("resultCode", domain.resultCode());
        details.put("evidenceReference", domain.evidenceReference());
        auditService.record(actor, "MEMORY_ERASURE_EVIDENCE_SUBMITTED",
                "MEMORY_ERASURE_REQUEST", result.requestId(), details);
        return ResponseEntity.ok(result);
    }

    private PlatformAuthenticatedSession requireAdministrator(HttpServletRequest request) {
        return authorizationService.requireGlobalPermission(request, PlatformPermissions.MEMORY_ERASURE_MANAGE);
    }

    private static String actorId(PlatformAuthenticatedSession actor) {
        return String.valueOf(actor.user().getId());
    }
}
