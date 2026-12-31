package com.enterprise.ai.control.identity;

import com.enterprise.ai.control.identity.PlatformAiApprovalService.ReviewedItem;
import com.enterprise.ai.control.identity.PlatformAiManagedCardService.Target;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/** Separate from both /mcp/platform and the browser console. The caller must hold an owner-issued review credential. */
@RestController
@RequestMapping(value = "/api/ai-review", consumes = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
public class PlatformAiReviewController {
    private final PlatformAiReviewSessionService.Availability app;
    private final PlatformAiReviewSessionService sessions;
    private final PlatformAiCardService cards;
    private final PlatformAiManagedCardService managedCards;

    public record Exchange(long connectionId) {}
    public record Preview(long connectionId, List<String> approvalIds) {}
    public record Decision(long connectionId, List<ReviewedItem> selected) {}
    public record ManagedDecision(long connectionId, String taskId, String executionId,
                                  String interactionId, String expectedDigest) {
        Target target() {
            return new Target(connectionId, taskId, executionId, interactionId);
        }
    }

    @PostMapping("/exchange")
    public ResponseEntity<?> exchange(HttpServletRequest request, @RequestBody Exchange command) {
        return noStore(sessions.exchange(credential(request, "Pair"), command.connectionId()));
    }

    @PostMapping("/preview")
    public ResponseEntity<?> preview(HttpServletRequest request, @RequestBody Preview command) {
        return noStore(cards.preview(credential(request, "Review"), command.connectionId(), command.approvalIds()));
    }

    @PostMapping("/approve")
    public ResponseEntity<?> approve(HttpServletRequest request, @RequestBody Decision command) {
        return noStore(cards.decide(credential(request, "Review"), command.connectionId(), command.selected(), true));
    }

    @PostMapping("/reject")
    public ResponseEntity<?> reject(HttpServletRequest request, @RequestBody Decision command) {
        return noStore(cards.decide(credential(request, "Review"), command.connectionId(), command.selected(), false));
    }

    @PostMapping("/managed/preview")
    public ResponseEntity<?> previewManaged(HttpServletRequest request, @RequestBody Target target) {
        return noStore(managedCards.preview(credential(request, "Review"), target));
    }

    @PostMapping("/managed/approve")
    public ResponseEntity<?> approveManaged(HttpServletRequest request, @RequestBody ManagedDecision command) {
        return noStore(managedCards.decide(credential(request, "Review"), command.target(), command.expectedDigest(), true));
    }

    @PostMapping("/managed/reject")
    public ResponseEntity<?> rejectManaged(HttpServletRequest request, @RequestBody ManagedDecision command) {
        return noStore(managedCards.decide(credential(request, "Review"), command.target(), command.expectedDigest(), false));
    }

    private String credential(HttpServletRequest request, String scheme) {
        var origin = request.getHeader(HttpHeaders.ORIGIN);
        if (!app.enabled() || origin == null || !app.allowsOrigin(origin) || request.getHeader(HttpHeaders.COOKIE) != null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        var values = java.util.Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
        String prefix = scheme + " ";
        if (values.size() != 1 || !values.get(0).startsWith(prefix) || values.get(0).length() > 100
                || values.get(0).length() == prefix.length()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return values.get(0).substring(prefix.length());
    }

    private ResponseEntity<?> noStore(Object body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
