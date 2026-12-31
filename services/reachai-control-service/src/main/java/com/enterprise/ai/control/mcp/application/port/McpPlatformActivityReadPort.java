package com.enterprise.ai.control.mcp.application.port;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import org.springframework.http.ResponseEntity;

/** Read-only employee business-system activity statistics and active-perception insights via console checks. */
public interface McpPlatformActivityReadPort {
    ResponseEntity<?> report(PlatformAuthenticatedSession actor, Integer days, String projectCode);
    ResponseEntity<?> setting(PlatformAuthenticatedSession actor, String projectCode);
    ResponseEntity<?> insights(PlatformAuthenticatedSession actor, String projectCode);
}
