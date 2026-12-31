package com.enterprise.ai.control.platform;

import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.mcp.infrastructure.McpHubProperties;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/me/conversations")
public class PersonalConversationController {
    private static final String CONNECTIONS = "X-ReachAI-Employee-Sessions";
    private final PlatformRequestAuthorization authorization;
    private final PersonalConversationAccess access;
    private final PersonalConversationService conversations;
    private final McpHubProperties hub;

    @GetMapping
    public ResponseEntity<PersonalConversationService.Page> list(HttpServletRequest request,
            @RequestHeader(value=CONNECTIONS, required=false) String connections,
            @RequestParam(required=false) String projectCode, @RequestParam(required=false) String q,
            @RequestParam(required=false) Long before, @RequestParam(defaultValue="30") int limit,
            @RequestParam(required=false) Long updatedFrom, @RequestParam(required=false) Long updatedUntil,
            @RequestParam(defaultValue="false") boolean matchAll, @RequestParam(defaultValue="false") boolean includeTotal) {
        long actor = authorization.requireAuthenticated(request).user().getId();
        var grants = access.grants(actor, connections, projectCode);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(conversations.list(actor, grants, q, before, limit,
                        new PersonalConversationService.Search(updatedFrom, updatedUntil, matchAll, includeTotal)));
    }

    @GetMapping("/{id}")
    public ResponseEntity<PersonalConversationService.Detail> detail(HttpServletRequest request,
            @RequestHeader(value=CONNECTIONS, required=false) String connections,
            @PathVariable String id, @RequestParam(required=false) Long before) {
        long actor = authorization.requireAuthenticated(request).user().getId();
        var grants = access.grants(actor, connections, null);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(conversations.detail(actor, grants, id, before, PlatformPublicOrigin.resolve(hub, request)));
    }

    public record Resume(String revision) {}

    @PostMapping("/{id}/resume")
    public ResponseEntity<Void> resume(HttpServletRequest request,
            @RequestHeader(CONNECTIONS) String connection,
            @RequestHeader("X-ReachAI-Assistant-Token") String token,
            @PathVariable String id, @RequestBody Resume command) {
        long actor = authorization.requireAuthenticated(request).user().getId();
        var grants = access.grants(actor, connection, null);
        conversations.resume(actor, grants, id, command.revision(), PlatformPublicOrigin.resolve(hub, request), token);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
