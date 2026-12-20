package com.enterprise.ai.runtime.sandbox;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class RuntimeOfficeController {
    private final OfficeWorkspaceStore store;
    private final SkillSandboxExecutor executor;

    public record Operation(String action, String projectCode, String agentId, String sessionId, Long epoch,
                            String fileId, String name, String contentBase64, String recipientId) {}

    @PostMapping("/internal/runtime/office-files")
    public ResponseEntity<?> handle(HttpServletRequest servletRequest,
                                    @RequestBody Operation request) {
        if (!(servletRequest.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR) instanceof VerifiedInternalServiceAuth auth)
                || !InternalServiceAuthHeaders.CALLER_CONTROL.equals(auth.caller())
                || !"EMBED_SESSION".equals(auth.identitySource())) {
            return ResponseEntity.status(403).build();
        }
        if (request.epoch() == null || request.action() == null) return ResponseEntity.badRequest().build();
        try {
            var scope = new OfficeWorkspaceStore.Scope(auth.identityTenantId(), auth.identityUserId(),
                    request.projectCode(), request.agentId(), request.sessionId(), request.epoch());
            var inbox = new OfficeInbox(store);
            var incoming = OfficeInbox.scope(scope.tenantId(), scope.userId(), scope.projectCode(), scope.agentId());
            var reports = OfficeReports.scope(scope.tenantId(), scope.userId(), scope.projectCode());
            return switch (request.action()) {
                case "SHARE" -> {
                    inbox.share(scope, request.fileId(), request.recipientId());
                    yield ResponseEntity.ok(true);
                }
                case "INBOX" -> ResponseEntity.ok(store.list(incoming));
                case "REPORTS" -> ResponseEntity.ok(store.list(reports));
                case "RECEIVE" -> ResponseEntity.ok(inbox.receive(scope, request.fileId()));
                case "RECEIVE_REPORT" -> {
                    var report = store.download(reports, request.fileId());
                    var file = OfficeFiles.upload(report.artifact().name(), report.contentBase64());
                    yield ResponseEntity.ok(store.publish(scope, java.util.List.of(file), "report",
                            report.artifact().runId(), java.util.List.of(report.artifact().id())).get(0));
                }
                case "DISMISS", "DISMISS_REPORT" -> {
                    store.delete("DISMISS".equals(request.action()) ? incoming : reports, request.fileId());
                    yield ResponseEntity.ok(true);
                }
                case "LIST" -> ResponseEntity.ok(store.list(scope));
                case "UPLOAD" -> executor.available() && SkillSandboxExecutor.supportsOfficeWorkspace(executor.backendName())
                        ? ResponseEntity.ok(store.upload(scope, request.name(), request.contentBase64()))
                        : ResponseEntity.status(503).build();
                case "DOWNLOAD" -> ResponseEntity.ok(store.download(scope, request.fileId()));
                case "DELETE" -> {
                    store.delete(scope, request.fileId());
                    yield ResponseEntity.ok(true);
                }
                default -> ResponseEntity.badRequest().build();
            };
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().build();
        } catch (IllegalStateException unavailable) {
            return ResponseEntity.status(503).build();
        }
    }
}
