package com.enterprise.ai.common.resources;

import java.util.List;

/** Runtime's code-definition facts for the project console. The model target is internal. */
public record SdkAgentDependencies(String agentId, Long projectId, String projectCode, long sourceRevision,
        String configStatus, boolean enabled, String modelAlias, String modelTarget, List<Workflow> workflows) {
    public record Workflow(String code, String id, String name, Long revision, String status,
            String activeVersion, boolean pinnedByActiveAgent, List<String> pinnedVersions, List<Method> methods) { }
    public record Method(String nodeId, String reference, String status, String implementationRevision) { }
}
