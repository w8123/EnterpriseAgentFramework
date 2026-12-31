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
import java.util.function.Function;
import java.util.function.Predicate;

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

    public record ModelGrant(String instanceId, boolean definitions, boolean direct) {}

    public record KnowledgeGrant(Long baseId, boolean definitions, boolean direct) {}

    @Getter
    @Setter
    public static class Project {
        private Long projectId;
        private String workspaceId;
        private Map<String, ModelGrant> models = new LinkedHashMap<>();
        private Map<String, String> executors = new LinkedHashMap<>();
        private Map<String, KnowledgeGrant> knowledge = new LinkedHashMap<>();

        public Map<String, String> directModels() {
            return targets(models, ModelGrant::direct, ModelGrant::instanceId);
        }

        public Map<String, String> definitionModels() {
            return targets(models, ModelGrant::definitions, ModelGrant::instanceId);
        }

        public Map<String, Long> directKnowledge() {
            return targets(knowledge, KnowledgeGrant::direct, KnowledgeGrant::baseId);
        }

        public Map<String, Long> definitionKnowledge() {
            return targets(knowledge, KnowledgeGrant::definitions, KnowledgeGrant::baseId);
        }

        private static <G, T> Map<String, T> targets(Map<String, G> grants,
                                                      Predicate<G> allowed, Function<G, T> target) {
            var result = new LinkedHashMap<String, T>();
            grants.forEach((alias, grant) -> {
                if (grant != null && allowed.test(grant) && target.apply(grant) != null) {
                    result.put(alias, target.apply(grant));
                }
            });
            return result;
        }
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
        // Once an administrator persists a dynamic grant record for a project, it is authoritative
        // so that removing a YAML baseline alias in the console immediately revokes access.
        return dynamicGrant != null ? copyOf(dynamicGrant) : copyOf(yamlGrant);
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
        return Optional.of(dynamicGrant != null ? copyOf(dynamicGrant) : copyOf(yamlGrant));
    }

    private static Project copyOf(Project source) {
        Project copy = new Project();
        if (source != null) {
            copy.setProjectId(source.getProjectId());
            copy.setWorkspaceId(source.getWorkspaceId());
            if (source.getModels() != null) copy.getModels().putAll(source.getModels());
            if (source.getExecutors() != null) copy.getExecutors().putAll(source.getExecutors());
            if (source.getKnowledge() != null) copy.getKnowledge().putAll(source.getKnowledge());
        }
        return copy;
    }

    public String requireDirectModel(CapabilityProjectRequestVerificationGateway.VerifiedProject identity, String alias) {
        ModelGrant grant = require(identity).getModels().get(alias);
        if (grant == null || !grant.direct()) throw denied();
        return instanceId(grant);
    }

    public String requireDefinitionModel(CapabilityProjectRequestVerificationGateway.VerifiedProject identity, String alias) {
        return requireDefinitionModel(identity.projectId(), identity.projectCode(), alias);
    }

    public String requireDefinitionModel(Long projectId, String projectCode, String alias) {
        ModelGrant grant = require(projectId, projectCode).getModels().get(alias);
        if (grant == null || !grant.definitions()) throw denied();
        return instanceId(grant);
    }

    private static String instanceId(ModelGrant grant) {
        if (grant.instanceId() == null || grant.instanceId().isBlank()) throw denied();
        return grant.instanceId();
    }

    public void requireReadOnlyExecutor(CapabilityProjectRequestVerificationGateway.VerifiedProject identity, String alias) {
        if (alias == null || !alias.matches("[a-z0-9][a-z0-9_-]{0,95}")
                || !"ANALYZE_READONLY".equals(require(identity).getExecutors().get(alias))) throw denied();
    }

    static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "project resource is not granted");
    }
}
