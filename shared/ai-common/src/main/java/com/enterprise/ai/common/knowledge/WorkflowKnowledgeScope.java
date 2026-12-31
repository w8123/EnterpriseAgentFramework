package com.enterprise.ai.common.knowledge;

/**
 * Ordinary workflow retrieval runs in the signed Runtime default workspace.
 * SDK workflows use their separate, server-issued project grant and exact row binding.
 */
public record WorkflowKnowledgeScope(String projectCode, Long expectedBaseId, boolean resourceAuthorized, boolean externalQuery) {
    public WorkflowKnowledgeScope(String projectCode, Long expectedBaseId, boolean resourceAuthorized) {
        this(projectCode, expectedBaseId, resourceAuthorized, false);
    }

    public WorkflowKnowledgeScope(String projectCode, Long expectedBaseId) {
        this(projectCode, expectedBaseId, false);
    }

    public boolean allows(Long id, String scope, String workspace, String ownerProject) {
        if (id == null || id <= 0 || (expectedBaseId != null && !expectedBaseId.equals(id))) return false;
        return inScope(scope, workspace, ownerProject);
    }

    public boolean inScope(String scope, String workspace, String ownerProject) {
        if (resourceAuthorized) return "RESOURCE".equals(scope) && expectedBaseId != null && expectedBaseId > 0
                && projectCode == null && "default".equals(workspace) && (ownerProject == null || ownerProject.isBlank());
        if ("SHARED".equals(scope)) return true;
        if (projectCode == null || projectCode.isBlank() || !"default".equals(workspace)) return false;
        return ("WORKSPACE".equals(scope) && (ownerProject == null || ownerProject.isBlank()))
                || ("PROJECT".equals(scope) && projectCode.equals(ownerProject));
    }
}
