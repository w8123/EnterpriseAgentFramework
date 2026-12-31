package com.enterprise.ai.control.businessresources;

import com.enterprise.ai.control.runtime.BusinessApplicationDirectory;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/registry/projects/{projectCode}/internal-tools")
@RequiredArgsConstructor
public class InternalToolReleaseController {
    private final PlatformRequestAuthorization authorization;
    private final InternalToolReleaseService releases;
    private final BusinessApplicationDirectory applications;

    @GetMapping("/applications")
    public java.util.List<BusinessApplicationDirectory.Choice> applications(@PathVariable String projectCode,
                                                                          HttpServletRequest request) {
        var actor = authorization.requireResourcePermission(request, PlatformPermissions.PLATFORM_WRITE,
                "PROJECT", null, projectCode);
        return applications.choices(actor);
    }

    /** Only show the IDs bound to a candidate that explicitly requested this project's write operation. */
    @GetMapping("/write-preview")
    public ResponseEntity<java.util.List<com.enterprise.ai.control.runtime.BusinessWriteConditions.MarketOption>> marketOptions(
            @PathVariable String projectCode, @RequestParam String agentId, @RequestParam String candidateVersion,
            @RequestParam String sourceKind, @RequestParam String sourceRef, HttpServletRequest request) {
        var actor = authorization.requireResourcePermission(request, PlatformPermissions.PLATFORM_WRITE,
                "PROJECT", null, projectCode);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(releases.marketOptions(
                actor,projectCode,agentId,candidateVersion,sourceKind,sourceRef));
    }

    @PostMapping("/write-preview")
    public InternalToolReleaseService.WriteGrant preview(@PathVariable String projectCode,
            @RequestBody InternalToolReleaseService.WriteSelection selection, HttpServletRequest request) {
        var actor = authorization.requireResourcePermission(request, PlatformPermissions.PLATFORM_WRITE,
                "PROJECT", null, projectCode);
        return releases.preview(actor, projectCode, selection);
    }

    @GetMapping
    public ResponseEntity<InternalToolReleaseService.View> get(@PathVariable String projectCode,
                                                              HttpServletRequest request) {
        authorization.requireResourcePermission(request, PlatformPermissions.PLATFORM_READ, "PROJECT", null, projectCode);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(releases.get(projectCode));
    }

    @PostMapping("/preview")
    public ResponseEntity<InternalToolReleaseService.Review> review(@PathVariable String projectCode,
            @RequestBody InternalToolReleaseService.Change command, HttpServletRequest request) {
        var actor = authorization.requireResourcePermission(request, PlatformPermissions.PLATFORM_WRITE,
                "PROJECT", null, projectCode);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(releases.review(actor, projectCode, command));
    }

    @PutMapping
    public InternalToolReleaseService.View replace(@PathVariable String projectCode,
                                                  @RequestBody InternalToolReleaseService.Change command,
                                                  HttpServletRequest request) {
        var actor = authorization.requireResourcePermission(request, PlatformPermissions.PLATFORM_WRITE,
                "PROJECT", null, projectCode);
        return releases.replace(actor, projectCode, command);
    }

    @ExceptionHandler(InternalToolReleaseService.ReviewBlocked.class)
    public ResponseEntity<Map<String,Object>> reviewBlocked(InternalToolReleaseService.ReviewBlocked blocked) {
        return ResponseEntity.status(blocked.getStatusCode()).contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore()).body(Map.of(
                        "code", "INTERNAL_TOOL_REVIEW_BLOCKED", "message", blocked.getReason(),
                        "selectedCount", blocked.selectedCount, "blockedCount", blocked.issues.size(),
                        "issues", blocked.issues));
    }
}
