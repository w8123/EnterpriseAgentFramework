package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.runtime.BusinessWriteService.*;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.List;

/** Personal applications only. Scope and employee identity never come from the command body. */
@RestController
@RequestMapping("/api/me/business-writes")
@RequiredArgsConstructor
public class BusinessWriteController {
    private final PlatformRequestAuthorization auth;
    private final BusinessWriteService service;

    @GetMapping("/options")
    public ResponseEntity<Catalog> options(HttpServletRequest request, @RequestParam String agentId) {
        return secure(service.catalog(auth.requireInteractive(request).user().getId(), agentId));
    }

    @PostMapping
    public ResponseEntity<View> create(HttpServletRequest request, @RequestBody Draft command) {
        return secure(service.create(auth.requireInteractive(request).user().getId(), command));
    }

    @GetMapping
    public ResponseEntity<List<View>> list(HttpServletRequest request, @RequestParam(required = false) String projectCode,
                                            @RequestParam(defaultValue = "0") int offset) {
        return secure(service.list(auth.requireInteractive(request), projectCode, offset));
    }

    @GetMapping("/{id}")
    public ResponseEntity<View> get(HttpServletRequest request, @PathVariable String id,
                                    @RequestParam(required = false) String projectCode) {
        return secure(service.get(auth.requireInteractive(request), id, projectCode));
    }

    @PostMapping("/{id}/actions")
    public ResponseEntity<View> act(HttpServletRequest request, @PathVariable String id, @RequestBody Action command) {
        return secure(service.action(auth.requireInteractive(request), id, command));
    }

    private static <T> ResponseEntity<T> secure(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}
