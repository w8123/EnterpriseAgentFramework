package com.enterprise.ai.capability.catalog.scan;

import com.enterprise.ai.capability.internalauth.CapabilityVerifiedInternalServiceAuth;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Recheck the owning service under the project lock after Control verifies cross-service references. */
@RestController
@RequiredArgsConstructor
public class ProjectRemovalController {
    private final CapabilityScanProjectCatalogService catalog;

    public record Removal(Long projectId, String projectCode) {}

    @PostMapping("/internal/capability/project-removal")
    public ResponseEntity<?> remove(HttpServletRequest request, @RequestBody Removal target) {
        Object verified = request.getAttribute(CapabilityVerifiedInternalServiceAuth.REQUEST_ATTR);
        if (!(verified instanceof CapabilityVerifiedInternalServiceAuth actor)
                || !InternalServiceAuthHeaders.CALLER_CONTROL.equals(actor.caller())
                || !InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION.equals(actor.identitySource())
                || actor.identityUserId() == null || !actor.identityUserId().matches("[1-9][0-9]{0,18}"))
            return ResponseEntity.status(403).build();
        if (target.projectId() == null || target.projectId() <= 0 || target.projectCode() == null
                || target.projectCode().isBlank()) return ResponseEntity.badRequest().build();
        try {
            catalog.delete(target.projectId(), target.projectCode(), Long.valueOf(actor.identityUserId()));
            return ResponseEntity.noContent().build();
        } catch (CapabilityScanProjectCatalogService.ScanProjectBlockedException ex) {
            return ResponseEntity.status(409).body(ex.blockers());
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(503).build();
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.notFound().build();
        }
    }
}
