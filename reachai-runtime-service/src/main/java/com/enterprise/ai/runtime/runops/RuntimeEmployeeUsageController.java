package com.enterprise.ai.runtime.runops;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import com.enterprise.ai.runtime.trace.usage.UsageWindow;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Only verified Control requests can read the grouped employee activity and the matching run metadata. */
@RestController
public class RuntimeEmployeeUsageController {
    private final RuntimeRunMapper runs;

    public RuntimeEmployeeUsageController(RuntimeRunMapper runs) {
        this.runs = runs;
    }

    @GetMapping("/internal/runtime/usage/employee-days")
    public ResponseEntity<List<RuntimeEmbedUserUsageView>> employeeDays(HttpServletRequest request,
            @RequestParam(required = false) String projectCode, @RequestParam int days, @RequestParam long asOf) {
        if (!fromControl(request)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        UsageWindow window = UsageWindow.of(days, asOf);
        return ResponseEntity.ok(runs.selectEmbedGroups(window.since(), window.until(), projectCode, true));
    }

    @GetMapping("/internal/runtime/usage/employee-runs")
    public ResponseEntity<List<RuntimeRunMapper.UsageRun>> employeeRuns(HttpServletRequest request,
            @RequestParam(required = false) String projectCode, @RequestParam int days, @RequestParam long asOf,
            @RequestParam boolean failures, @RequestParam(required = false) String tenantId,
            @RequestParam(required = false) String appId, @RequestParam(required = false) String userId,
            @RequestParam(required = false) String globalId, @RequestParam int limit, @RequestParam int offset) {
        if (!fromControl(request)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        UsageWindow window = UsageWindow.of(days, asOf);
        return ResponseEntity.ok(runs.usageRuns(window.since(), window.until(), projectCode, failures,
                tenantId, appId == null ? "" : appId, userId, globalId == null ? "" : globalId,
                Math.max(1, Math.min(limit, 101)), Math.max(offset, 0)));
    }

    private static boolean fromControl(HttpServletRequest request) {
        Object raw = request.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR);
        return raw instanceof VerifiedInternalServiceAuth auth
                && InternalServiceAuthHeaders.CALLER_CONTROL.equals(auth.caller());
    }
}
