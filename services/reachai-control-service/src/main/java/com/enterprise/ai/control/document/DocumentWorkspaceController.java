package com.enterprise.ai.control.document;

import com.enterprise.ai.common.document.DocumentWire;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.platform.PlatformEmbedSessionService;
import com.enterprise.ai.control.platform.PlatformEmbedTokenException;
import com.enterprise.ai.control.platform.PlatformEmbedTokenService;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.*;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.Map;

/** Browser credentials terminate at Control. A business reference never grants access to a business record. */
@RestController
public class DocumentWorkspaceController {
    private final DocumentGateway gateway;
    private final PlatformRequestAuthorization authorization;
    private final PlatformEmbedTokenService tokens;
    private final PlatformEmbedSessionService sessions;

    public DocumentWorkspaceController(DocumentGateway gateway, PlatformRequestAuthorization authorization,
                                       PlatformEmbedTokenService tokens, PlatformEmbedSessionService sessions) {
        this.gateway = gateway;
        this.authorization = authorization;
        this.tokens = tokens;
        this.sessions = sessions;
    }

    @GetMapping("/api/me/documents/status")
    public ResponseEntity<?> status(HttpServletRequest request) {
        authorization.requireAuthenticated(request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("enabled", gateway.enabled()));
    }

    @PostMapping(path = "/api/me/documents/commands", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JsonNode> personal(HttpServletRequest request) throws IOException {
        var principal = authorization.requireAuthenticated(request).user();
        if (principal == null || principal.getId() == null) throw forbidden();
        return gateway.execute(DocumentWire.PLATFORM, "default", principal.getId().toString(),
                DocumentWire.PERSONAL, read(request));
    }

    @PostMapping(path = "/api/embed/chat/sessions/{sessionId}/documents/commands", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JsonNode> embedded(HttpServletRequest request, @PathVariable String sessionId,
              @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String bearer) throws IOException {
        if (bearer == null || !bearer.startsWith("Bearer ") || bearer.substring(7).isBlank()) throw forbidden();
        try {
            var session = sessions.requireActiveSession(sessionId, tokens.verify(bearer.substring(7).trim()));
            if (session == null || !StringUtils.hasText(session.getProjectCode())) throw forbidden();
            String user = StringUtils.hasText(session.getExternalUserId())
                    ? session.getExternalUserId() : session.getGlobalUserId();
            if (!StringUtils.hasText(user)) throw forbidden();
            String tenant = StringUtils.hasText(session.getTenantId()) ? session.getTenantId() : "default";
            return gateway.execute(DocumentWire.EMBED, tenant, user, session.getProjectCode(), read(request));
        } catch (PlatformEmbedTokenException ex) {
            throw forbidden();
        }
    }

    private static JsonNode read(HttpServletRequest request) throws IOException {
        return DocumentWire.parse(DocumentWire.bounded(request.getInputStream()));
    }

    private static ResponseStatusException forbidden() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "无有效文档会话");
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<?> rejected(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode()).cacheControl(CacheControl.noStore())
                .body(Map.of("message", ex.getReason() == null ? "文档操作失败" : ex.getReason()));
    }
}
