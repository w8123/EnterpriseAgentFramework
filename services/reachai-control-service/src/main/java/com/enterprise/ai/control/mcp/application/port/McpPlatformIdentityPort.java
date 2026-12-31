package com.enterprise.ai.control.mcp.application.port;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import org.springframework.http.ResponseEntity;

import java.util.Map;

/** Business user identities read and maintained through the audited console directory. */
public interface McpPlatformIdentityPort {
    enum Operation { BUSINESS_USERS, BUSINESS_USER_IDENTITIES, BUSINESS_IDENTITY_SAVE }
    ResponseEntity<?> call(PlatformAuthenticatedSession actor, Operation operation, Long id, Map<String, Object> query, Map<String, Object> body);
}
