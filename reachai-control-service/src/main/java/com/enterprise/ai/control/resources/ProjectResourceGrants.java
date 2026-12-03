package com.enterprise.ai.control.resources;

import com.enterprise.ai.control.knowledge.CapabilityProjectRequestVerificationGateway;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;

/** Administrator-provisioned service-principal grants. Resource IDs survive alias/label changes. */
@Getter
@Component
@ConfigurationProperties("reachai.project-resources")
public class ProjectResourceGrants {

    private final Map<String, Project> projects = new LinkedHashMap<>();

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
        Project grant = projects.get(projectCode);
        if (grant == null || projectId == null || projectId <= 0 || !projectId.equals(grant.getProjectId())) throw denied();
        return grant;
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
