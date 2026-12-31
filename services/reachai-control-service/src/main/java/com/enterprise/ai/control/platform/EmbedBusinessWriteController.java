package com.enterprise.ai.control.platform;

import com.enterprise.ai.control.runtime.BusinessApplicationDirectory;
import com.enterprise.ai.control.runtime.BusinessWriteService;
import com.enterprise.ai.control.runtime.BusinessWriteService.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** Only an interactive, verified host login can prepare and continue its own request. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/embed/chat/sessions/{sessionId}/business-writes")
public class EmbedBusinessWriteController {
    private final PlatformEmbedTokenService tokens;
    private final PlatformEmbedSessionService sessions;
    private final HostedAgentEntry hosted;
    private final BusinessApplicationDirectory applications;
    private final BusinessWriteService writes;

    Entry entry(String authorization, String sessionId) {
        if (authorization == null || !authorization.startsWith("Bearer ")) throw unauthorized();
        var bearer = authorization.substring(7).trim();
        try {
            boolean independent = bearer.startsWith("hosted.");
            var claims = independent ? tokens.verifyHosted(bearer) : tokens.verify(bearer);
            sessions.requireActiveSession(sessionId, claims);
            if (claims.getBusinessSessionId() == null || claims.getBusinessSessionId().isBlank()
                    || claims.getAgentId() == null || claims.getAgentId().isBlank()) throw unauthorized();
            if (independent) {
                var grant = hosted.requireClaims(claims);
                if (!"EMBED".equals(grant.channel()) || grant.writeSystems().isEmpty() || claims.getHostUserId() == null)
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN);
                return new Entry(claims.getHostUserId(), grant.agentId(), Long.toString(grant.versionId()),
                        "HOSTED_APP", grant.projectCode(), sessionId);
            }
            return applications.projectEntry(claims.getProjectCode(),claims.getAgentId(),sessionId,claims.getTenantId(),
                    claims.getExternalUserId(),claims.getRoles());
        } catch (PlatformEmbedTokenException expired) { throw unauthorized(); }
    }

    @GetMapping("/options")
    public ResponseEntity<Map<String,Object>> options(@RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
                                                      @PathVariable String sessionId) {
        Entry entry = entry(authorization, sessionId);
        Catalog catalog = writes.catalog(entry);
        return response(Map.of("agentId",entry.agentId(),"version",catalog.version(),"options",catalog.options()));
    }

    @PostMapping
    public ResponseEntity<View> create(@RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
                                       @PathVariable String sessionId, @RequestBody Draft draft) {
        return response(writes.create(entry(authorization,sessionId), draft));
    }

    @GetMapping("/{id}")
    public ResponseEntity<View> detail(@RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
                                       @PathVariable String sessionId, @PathVariable String id) {
        return response(writes.get(entry(authorization,sessionId),id));
    }

    @PostMapping("/{id}/actions")
    public ResponseEntity<View> action(@RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
                                       @PathVariable String sessionId, @PathVariable String id, @RequestBody Action action) {
        return response(writes.action(entry(authorization,sessionId),id,action));
    }

    private static <T> ResponseEntity<T> response(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }

    private static ResponseStatusException unauthorized() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请重新登录业务系统");
    }
}
