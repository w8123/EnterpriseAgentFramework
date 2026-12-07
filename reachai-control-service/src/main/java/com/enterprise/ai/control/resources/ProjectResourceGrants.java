package com.enterprise.ai.control.resources;

import com.enterprise.ai.control.knowledge.CapabilityProjectRequestVerificationGateway;
import lombok.Getter;
import lombok.Setter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Administrator-provisioned service-principal grants. Resource IDs survive alias/label changes.
 * Dynamic database grants managed by Control overlay the YAML baseline without requiring a restart.
 */
@Getter
@Component
@ConfigurationProperties("reachai.project-resources")
public class ProjectResourceGrants {

    private final Map<String, Project> projects = new LinkedHashMap<>();
    private volatile ProjectResourceGrantStore dynamicStore;

    @Autowired(required = false)
    public void setDynamicStore(ProjectResourceGrantStore dynamicStore) {
        this.dynamicStore = dynamicStore;
    }

    @Getter
    @Setter
    public static class Project {
        private Long projectId;
        private String workspaceId;
        private Map<String, String> models = new LinkedHashMap<>();
        private Map<String, String> executors = new LinkedHashMap<>();
        private Map<String, Long> knowledge = new LinkedHashMap<>();
    }

    Project require(CapabilityProjectRequestVerificationGateway.VerifiedProject identity) {
        return require(identity.projectId(), identity.projectCode());
    }

    Project require(Long projectId, String projectCode) {
        if (projectId == null || projectId <= 0 || projectCode == null || projectCode.isBlank()) {
            throw denied();
        }
        Project yamlGrant = projects.get(projectCode);
        boolean yamlMatches = yamlGrant != null && projectId.equals(yamlGrant.getProjectId());
        Project dynamicGrant = dynamicStore == null
                ? null
                : dynamicStore.findByProject(projectId, projectCode).orElse(null);
        if (!yamlMatches && dynamicGrant == null) {
            throw denied();
        }
        return merge(yamlMatches ? yamlGrant : null, dynamicGrant);
    }

    public Optional<Project> findEffective(String projectCode) {
        if (projectCode == null || projectCode.isBlank()) {
            return Optional.empty();
        }
        Project yamlGrant = projects.get(projectCode);
        Project dynamicGrant = dynamicStore == null
                ? null
                : dynamicStore.findByProjectCode(projectCode).orElse(null);
        if (yamlGrant == null && dynamicGrant == null) {
            return Optional.empty();
        }
        if (yamlGrant != null && dynamicGrant != null
                && yamlGrant.getProjectId() != null
                && !yamlGrant.getProjectId().equals(dynamicGrant.getProjectId())) {
            return Optional.of(merge(null, dynamicGrant));
        }
        return Optional.of(merge(yamlGrant, dynamicGrant));
    }

    private static Project merge(Project baseline, Project overlay) {
        Project merged = new Project();
        if (baseline != null) {
            merged.setProjectId(baseline.getProjectId());
            merged.setWorkspaceId(baseline.getWorkspaceId());
            if (baseline.getModels() != null) merged.getModels().putAll(baseline.getModels());
            if (baseline.getExecutors() != null) merged.getExecutors().putAll(baseline.getExecutors());
            if (baseline.getKnowledge() != null) merged.getKnowledge().putAll(baseline.getKnowledge());
        }
        if (overlay != null) {
            merged.setProjectId(overlay.getProjectId());
            if (overlay.getWorkspaceId() != null && !overlay.getWorkspaceId().isBlank()) {
                merged.setWorkspaceId(overlay.getWorkspaceId());
            }
            if (overlay.getModels() != null) merged.getModels().putAll(overlay.getModels());
            if (overlay.getExecutors() != null) merged.getExecutors().putAll(overlay.getExecutors());
            if (overlay.getKnowledge() != null) merged.getKnowledge().putAll(overlay.getKnowledge());
        }
        return merged;
    }

    public String requireModel(CapabilityProjectRequestVerificationGateway.VerifiedProject identity, String alias) {
        return requireModel(identity.projectId(), identity.projectCode(), alias);
    }

    public String requireModel(Long projectId, String projectCode, String alias) {
        String instance = require(projectId, projectCode).getModels().get(alias);
        if (instance == null || instance.isBlank()) throw denied();
        return instance;
    }

    public void requireReadOnlyExecutor(CapabilityProjectRequestVerificationGateway.VerifiedProject identity, String alias) {
        if (alias == null || !alias.matches("[a-z0-9][a-z0-9_-]{0,95}")
                || !"ANALYZE_READONLY".equals(require(identity).getExecutors().get(alias))) throw denied();
    }

    static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "project resource is not granted");
    }
}
