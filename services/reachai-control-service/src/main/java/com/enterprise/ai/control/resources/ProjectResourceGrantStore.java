package com.enterprise.ai.control.resources;

import com.enterprise.ai.control.resources.ProjectResourceGrants.KnowledgeGrant;
import com.enterprise.ai.control.resources.ProjectResourceGrants.ModelGrant;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Control-owned persistent overlay for project resource alias grants. */
@Service
@RequiredArgsConstructor
public class ProjectResourceGrantStore {

    private static final TypeReference<Map<String, String>> STRING_MAP_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<Map<String, ModelGrant>> MODEL_MAP_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<Map<String, KnowledgeGrant>> KNOWLEDGE_MAP_TYPE = new TypeReference<>() {
    };

    private final ControlProjectResourceGrantMapper mapper;
    private final ObjectMapper objectMapper;

    Map<String,ProjectResourceGrants.Project> allDynamicGrants() {
        var result = new LinkedHashMap<String,ProjectResourceGrants.Project>();
        for (var item : mapper.selectList(null)) result.put(item.getProjectCode(), toProject(item));
        return result;
    }

    public Optional<ProjectResourceGrants.Project> findByProjectCode(String projectCode) {
        if (projectCode == null || projectCode.isBlank()) {
            return Optional.empty();
        }
        ControlProjectResourceGrantEntity entity = mapper.selectByProjectCode(projectCode.trim());
        return entity == null ? Optional.empty() : Optional.of(toProject(entity));
    }

    public Optional<ProjectResourceGrants.Project> findByProject(Long projectId, String projectCode) {
        if (projectId == null || projectId <= 0 || projectCode == null || projectCode.isBlank()) {
            return Optional.empty();
        }
        ControlProjectResourceGrantEntity entity = mapper.selectById(projectId);
        if (entity == null || !projectCode.equals(entity.getProjectCode())) {
            return Optional.empty();
        }
        return Optional.of(toProject(entity));
    }

    @Transactional
    public ProjectResourceGrants.Project upsert(Long projectId,
                                                String projectCode,
                                                String workspaceId,
                                                Map<String, ModelGrant> models,
                                                Map<String, String> executors,
                                                Map<String, KnowledgeGrant> knowledge,
                                                String updatedBy) {
        if (projectId == null || projectId <= 0) {
            throw new IllegalArgumentException("projectId must be positive");
        }
        if (projectCode == null || !projectCode.matches("[a-z0-9][a-z0-9_-]{0,95}")) {
            throw new IllegalArgumentException("projectCode is invalid");
        }
        ControlProjectResourceGrantEntity existingByCode = mapper.selectByProjectCode(projectCode);
        if (existingByCode != null && !projectId.equals(existingByCode.getProjectId())) {
            throw new IllegalArgumentException("projectCode is already bound to a different projectId");
        }
        ControlProjectResourceGrantEntity existing = mapper.selectById(projectId);
        if (existing != null && !projectCode.equals(existing.getProjectCode())) {
            throw new IllegalArgumentException("projectId is already bound to a different projectCode");
        }
        ControlProjectResourceGrantEntity entity = existing == null ? new ControlProjectResourceGrantEntity() : existing;
        entity.setProjectId(projectId);
        entity.setProjectCode(projectCode);
        entity.setWorkspaceId(workspaceId == null || workspaceId.isBlank() ? null : workspaceId.trim());
        entity.setModelsJson(writeJson(models == null ? Map.of() : models));
        entity.setExecutorsJson(writeJson(executors == null ? Map.of() : executors));
        entity.setKnowledgeJson(writeJson(knowledge == null ? Map.of() : knowledge));
        entity.setUpdatedBy(updatedBy);
        entity.setUpdatedAt(LocalDateTime.now());
        if (existing == null) {
            mapper.insert(entity);
        } else {
            mapper.updateById(entity);
        }
        return toProject(entity);
    }

    @Transactional
    public boolean deleteByProjectCode(String projectCode) {
        ControlProjectResourceGrantEntity existing = mapper.selectByProjectCode(projectCode);
        if (existing == null) {
            return false;
        }
        return mapper.deleteById(existing.getProjectId()) > 0;
    }

    private ProjectResourceGrants.Project toProject(ControlProjectResourceGrantEntity entity) {
        ProjectResourceGrants.Project project = new ProjectResourceGrants.Project();
        project.setProjectId(entity.getProjectId());
        project.setWorkspaceId(entity.getWorkspaceId());
        project.setModels(readMap(entity.getModelsJson(), MODEL_MAP_TYPE));
        project.setExecutors(readMap(entity.getExecutorsJson(), STRING_MAP_TYPE));
        project.setKnowledge(readMap(entity.getKnowledgeJson(), KNOWLEDGE_MAP_TYPE));
        return project;
    }

    private <V> Map<String, V> readMap(String rawJson, TypeReference<Map<String, V>> type) {
        if (rawJson == null || rawJson.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, V> parsed = objectMapper.readValue(rawJson, type);
            return parsed == null ? new LinkedHashMap<>() : new LinkedHashMap<>(parsed);
        } catch (Exception ex) {
            return new LinkedHashMap<>();
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize project resource grants", ex);
        }
    }
}
