package com.enterprise.ai.control.mcp.application.port;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformProjectDirectory;

import java.util.OptionalLong;

/** Project picker filtered by the verified platform delegate's resource grants. */
public interface McpPlatformProjectCatalogPort extends PlatformProjectDirectory {

    /** Return a single exact match from the caller's authorized catalog, never a guessed project. */
    OptionalLong resolveProjectId(PlatformAuthenticatedSession actor, String projectCode);
}
