package com.enterprise.ai.runtime.agent;

import java.time.LocalDateTime;

/**
 * Lightweight Agent identity for execution and asset references. Does not carry admin display fields
 * and must never trigger resolveDisplayConfig / listTools.
 */
public record RuntimeAgentExecutionView(
        String id,
        Long projectId,
        String projectCode,
        String keySlug,
        String name,
        String description,
        String visibility,
        String allowedRolesJson,
        Boolean enabled,
        Long activeConfigVersionId,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        String definitionAuthority) {

    public RuntimeAgentExecutionView(String id, Long projectId, String projectCode, String keySlug, String name,
            String description, String visibility, String allowedRolesJson, Boolean enabled,
            Long activeConfigVersionId, LocalDateTime createdAt, LocalDateTime updatedAt) {
        this(id, projectId, projectCode, keySlug, name, description, visibility, allowedRolesJson, enabled,
                activeConfigVersionId, createdAt, updatedAt, "STUDIO");
    }

    public static RuntimeAgentExecutionView fromEntity(RuntimeAgentEntity entity) {
        if (entity == null) {
            return null;
        }
        return new RuntimeAgentExecutionView(
                entity.getId(),
                entity.getProjectId(),
                entity.getProjectCode(),
                entity.getKeySlug(),
                entity.getName(),
                entity.getDescription(),
                entity.getVisibility(),
                entity.getAllowedRolesJson(),
                entity.getEnabled(),
                entity.getActiveConfigVersionId(),
                entity.getCreatedAt(),
                entity.getUpdatedAt(),
                entity.getDefinitionAuthority());
    }

    /** Supervisor request view; RunOps receives only the selected lifecycle target facts. */
    public RuntimeAgentView toRuntimeAgentView(int workflowToolCount, String runtimeType) {
        return new RuntimeAgentView(
                id,
                projectId,
                projectCode,
                keySlug,
                name,
                description,
                visibility,
                allowedRolesJson,
                enabled,
                activeConfigVersionId,
                activeConfigVersionId,
                null,
                "ACTIVE",
                runtimeType,
                workflowToolCount,
                createdAt,
                updatedAt,
                null, definitionAuthority, null, null, null);
    }
}
