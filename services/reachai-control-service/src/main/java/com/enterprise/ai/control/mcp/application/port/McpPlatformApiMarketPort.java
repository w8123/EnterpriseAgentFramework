package com.enterprise.ai.control.mcp.application.port;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import org.springframework.http.ResponseEntity;

import java.util.Map;

/** API market discovery through the console's API market controller. */
public interface McpPlatformApiMarketPort {
    enum Read { ENTRIES, ENTRY, STATS, CATEGORIES, SOURCES }
    ResponseEntity<?> read(PlatformAuthenticatedSession actor, Read read, String key, Map<String, String> query);
}
