package com.enterprise.ai.runtime.agent;

/**
 * Agent identity and entry-surface contract.
 * Supervisor runtime configuration is edited separately with revision-checked draft commands.
 */
public record RuntimeAgentIdentityRequest(
        String id,
        Long projectId,
        String projectCode,
        String keySlug,
        String name,
        String description,
        String visibility,
        String allowedRolesJson,
        Boolean enabled) {
    boolean changesOnlyEnabled() {
        return enabled != null && id == null && projectId == null && projectCode == null && keySlug == null
                && name == null && description == null && visibility == null && allowedRolesJson == null;
    }
}
