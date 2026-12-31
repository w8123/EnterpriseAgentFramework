package com.enterprise.ai.control.identity;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** The owner is always the authenticated platform user, never a request parameter. */
@RestController
@RequestMapping("/api/me/ai-connections")
@RequiredArgsConstructor
public class PlatformAiConnectionController {
    private final PlatformAiConnectionService connections;
    private final PlatformRequestAuthorization authorization;
    private final PlatformAiReviewSessionService reviewSessions;

    @PostMapping("/{id}/review-session")
    public ResponseEntity<PlatformAiReviewSessionService.Pairing> issueReviewSession(
            HttpServletRequest request, @PathVariable long id) {
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(reviewSessions.issue(authorization.requireInteractive(request), id));
    }

    @DeleteMapping("/{id}/review-session")
    public ResponseEntity<Void> revokeReviewSession(HttpServletRequest request, @PathVariable long id) {
        reviewSessions.revoke(authorization.requireInteractive(request), id);
        return ResponseEntity.noContent().header("Cache-Control", "no-store").build();
    }

    @GetMapping
    public ResponseEntity<List<PlatformAiConnectionService.ConnectionView>> list(HttpServletRequest request) {
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(connections.list(authorization.requireAuthenticated(request)));
    }

    @PostMapping
    public ResponseEntity<PlatformAiConnectionService.CreatedConnection> create(
            HttpServletRequest request, @RequestBody PlatformAiConnectionService.CreateConnection command) {
        return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store")
                .body(connections.create(authorization.requireAuthenticated(request), command));
    }

    @PostMapping("/{id}/revoke")
    public ResponseEntity<PlatformAiConnectionService.ConnectionView> revoke(
            HttpServletRequest request, @PathVariable long id) {
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(connections.revoke(authorization.requireAuthenticated(request), id));
    }

    @PostMapping("/{id}/enable")
    public ResponseEntity<PlatformAiConnectionService.ConnectionView> enable(
            HttpServletRequest request, @PathVariable long id) {
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(connections.enable(authorization.requireAuthenticated(request), id));
    }

    @PutMapping("/{id}")
    public ResponseEntity<PlatformAiConnectionService.ConnectionView> update(
            HttpServletRequest request,
            @PathVariable long id,
            @RequestBody PlatformAiConnectionService.UpdateConnection command) {
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(connections.update(authorization.requireAuthenticated(request), id, command));
    }

    @PostMapping("/{id}/sync-permissions")
    public ResponseEntity<PlatformAiConnectionService.ConnectionView> syncPermissions(
            HttpServletRequest request, @PathVariable long id) {
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(connections.syncPermissions(authorization.requireAuthenticated(request), id));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(HttpServletRequest request, @PathVariable long id) {
        connections.delete(authorization.requireAuthenticated(request), id);
        return ResponseEntity.noContent().header("Cache-Control", "no-store").build();
    }
}
