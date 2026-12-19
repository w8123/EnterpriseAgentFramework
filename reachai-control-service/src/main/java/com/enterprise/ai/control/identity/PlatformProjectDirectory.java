package com.enterprise.ai.control.identity;

import org.springframework.http.ResponseEntity;

/** Projects visible to the authenticated platform user, filtered by resource grants. */
public interface PlatformProjectDirectory {
    ResponseEntity<?> listProjects(PlatformAuthenticatedSession actor, int offset, int limit);
}
