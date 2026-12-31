package com.enterprise.ai.control.capability;

import com.enterprise.ai.common.capability.InputDefaultPolicy;
import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/projects/{projectCode}/input-default-policy")
@RequiredArgsConstructor
public class InputDefaultPolicyController {
    private final PlatformRequestAuthorization authorization;
    private final PlatformAuthAuditService audit;
    private final InputDefaultCatalog catalog;

    @GetMapping
    public ApiResult<InputDefaultPolicy> get(HttpServletRequest request, @PathVariable String projectCode,
                                              @RequestParam String sourceKind, @RequestParam String sourceRef) {
        authorization.requireResourcePermission(request, PlatformPermissions.PLATFORM_READ, "PROJECT", null, projectCode);
        return ApiResult.ok(catalog.fetch(projectCode, sourceKind, sourceRef, null));
    }

    @PutMapping
    public ApiResult<InputDefaultPolicy> put(HttpServletRequest request, @PathVariable String projectCode,
                                              @RequestParam String sourceKind, @RequestParam String sourceRef,
                                              @RequestBody InputDefaultPolicy.Change change) {
        var actor = authorization.requireResourcePermission(request, PlatformPermissions.PLATFORM_WRITE,
                "PROJECT", null, projectCode);
        var result = catalog.fetch(projectCode, sourceKind, sourceRef, change);
        audit.record(actor, "INPUT_DEFAULT_POLICY", "PROJECT", projectCode, Map.of(
                "sourceKind",sourceKind,"sourceRef",sourceRef,"revision",result.revision()));
        return ApiResult.ok(result);
    }
}
