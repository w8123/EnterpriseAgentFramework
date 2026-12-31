package com.enterprise.ai.runtime.execution.market;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/internal/runtime/api-market/connections")
@RequiredArgsConstructor
public class RuntimeMarketConnectionController {
    private final RuntimeMarketConnections connections;

    @PostMapping("/list")
    public List<Map<String, Object>> list(HttpServletRequest request) {
        actor(request);
        return connections.list();
    }

    @PostMapping("/options")
    public List<Map<String, Object>> options(HttpServletRequest request,
                                              @RequestBody RuntimeMarketConnections.App target) {
        actor(request);
        return connections.options(target);
    }

    @PostMapping("/save")
    public Map<String, Object> save(HttpServletRequest request,
                                     @RequestBody RuntimeMarketConnections.Save command) {
        return connections.save(command, actor(request));
    }

    private static String actor(HttpServletRequest request) {
        if (!(request.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR) instanceof VerifiedInternalServiceAuth auth)
                || !InternalServiceAuthHeaders.CALLER_CONTROL.equals(auth.caller())
                || !InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION.equals(auth.identitySource())
                || !"default".equals(auth.identityTenantId())
                || auth.identityUserId() == null || !auth.identityUserId().matches("platform-user:[1-9][0-9]*")) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.UNAUTHORIZED);
        }
        return auth.identityUserId();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<?> invalid(IllegalArgumentException e) {
        boolean changed = e instanceof RuntimeMarketConnections.Conflict;
        return ResponseEntity.status(changed ? 409 : 400).body(Map.of("message", e.getMessage()));
    }
}
