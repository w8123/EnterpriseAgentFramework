package com.enterprise.ai.control.aicoding.retrofit;

import com.enterprise.ai.control.aicoding.retrofit.ProjectRetrofitRecordService.GovernancePatchCommand;
import com.enterprise.ai.control.aicoding.retrofit.ProjectRetrofitRecordService.ListQuery;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/**
 * Console endpoints for viewing project AI transformation records, annotating review notes,
 * archiving obsolete entries, and triggering signed SDK sync reconciliation.
 */
@RestController
@RequestMapping("/api/registry/projects/{projectCode}/retrofit-records")
@RequiredArgsConstructor
public class ProjectRetrofitRecordController {

    private final ProjectRetrofitRecordService recordService;

    @GetMapping
    public ResponseEntity<Map<String, Object>> list(
            @PathVariable String projectCode,
            @RequestParam(defaultValue = "false") boolean includeArchived,
            @RequestParam(required = false) String stage,
            @RequestParam(required = false) String deliveryStatus,
            @RequestParam(required = false) String toolKind,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "100") int limit,
            HttpServletRequest request) {
        Map<String, Object> body = recordService.listForConsole(
                requireSession(request),
                projectCode,
                new ListQuery(includeArchived, stage, deliveryStatus, toolKind, keyword, limit));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @GetMapping("/{recordCode}")
    public ResponseEntity<Map<String, Object>> detail(
            @PathVariable String projectCode,
            @PathVariable String recordCode,
            HttpServletRequest request) {
        Map<String, Object> body = recordService.detailForConsole(requireSession(request), projectCode, recordCode);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @PatchMapping("/{recordCode}")
    public ResponseEntity<Map<String, Object>> updateGovernance(
            @PathVariable String projectCode,
            @PathVariable String recordCode,
            @RequestBody GovernancePatchCommand patch,
            HttpServletRequest request) {
        Map<String, Object> body = recordService.updateGovernance(
                requireSession(request), projectCode, recordCode, patch);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @PostMapping("/sdk-sync")
    public ResponseEntity<Map<String, Object>> triggerSdkSync(
            @PathVariable String projectCode,
            @RequestBody(required = false) SdkSyncRequest body,
            HttpServletRequest request) {
        Map<String, Object> result = recordService.triggerProjectSdkSync(
                requireSession(request),
                projectCode,
                body == null ? null : body.recordCode());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    public record SdkSyncRequest(String recordCode) {
    }

    private static PlatformAuthenticatedSession requireSession(HttpServletRequest request) {
        Object candidate = request == null ? null
                : request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        if (!(candidate instanceof PlatformAuthenticatedSession session)
                || session.user() == null
                || session.user().getId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "platform session is required");
        }
        return session;
    }
}
