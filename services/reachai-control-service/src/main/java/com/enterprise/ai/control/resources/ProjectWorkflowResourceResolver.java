package com.enterprise.ai.control.resources;

import com.enterprise.ai.common.knowledge.ProjectKnowledgeBinding;
import com.enterprise.ai.common.resources.SdkResourceBinding;
import com.enterprise.ai.control.knowledge.CapabilityProjectRequestVerificationGateway.VerifiedProject;
import com.enterprise.ai.control.knowledge.KnowledgeBizIndexGateway;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

@Component
@RequiredArgsConstructor
public class ProjectWorkflowResourceResolver {
    private final ProjectResourceGrants grants;
    private final GrantedProjectModelCatalog models;
    private final KnowledgeBizIndexGateway knowledge;
    private final ObjectMapper json;

    public String model(VerifiedProject project, String reference) {
        return modelBinding(project, reference).target();
    }

    public SdkResourceBinding modelBinding(VerifiedProject project, String reference) {
        return modelBinding(project,reference,"LLM");
    }
    public SdkResourceBinding modelBinding(VerifiedProject project,String reference,String operation) {
        var allowed = grants.require(project).getModels();
        String instance = allowed.get(reference);
        if (instance == null && allowed.containsValue(reference)) instance = reference;
        if (instance == null || instance.isBlank()) throw ProjectResourceGrants.denied();
        try {
            String pinned = "LLM".equals(operation) ? models.resolveGrantedProjectModel(project.projectCode(), instance) : models.resolve(project.projectCode(),instance,operation);
            String alias = alias(allowed, reference, pinned);
            return "LLM".equals(operation) ? SdkResourceBinding.model(alias,pinned)
                    : new SdkResourceBinding("MODEL_" + operation,alias,pinned,null);
        }
        catch (IllegalArgumentException unavailable) { throw new ResponseStatusException(HttpStatus.CONFLICT, "Granted model unavailable"); }
    }

    public SdkResourceBinding knowledgeBinding(VerifiedProject project, String reference, ProjectKnowledgeBinding resolved) {
        var grant = grants.require(project);
        if (!project.projectCode().equals(resolved.projectCode())
                || !Objects.equals(grant.getWorkspaceId(), resolved.workspaceId())) throw ProjectResourceGrants.denied();
        return SdkResourceBinding.knowledge(alias(grant.getKnowledge(), reference, resolved.baseId()),
                resolved.baseId(), resolved.workspaceId());
    }

    /** Callers using a historical physical ID still pin one concrete grant for subsequent revocation. */
    private static <T> String alias(Map<String, T> allowed, String reference, T target) {
        if (target == null) throw ProjectResourceGrants.denied();
        if (target.equals(allowed.get(reference))) return reference;
        return allowed.entrySet().stream().filter(e -> target.equals(e.getValue())).map(Map.Entry::getKey)
                .min(String::compareTo).orElseThrow(ProjectResourceGrants::denied);
    }

    public ProjectKnowledgeBinding knowledge(VerifiedProject project, String reference) {
        var grant = grants.require(project);
        if (grant.getKnowledge().isEmpty()) throw ProjectResourceGrants.denied();
        Long configuredId = grant.getKnowledge().get(reference);
        var query = new LinkedHashMap<String, Object>();
        if (configuredId == null) query.put("code", reference);
        else query.put("baseId", configuredId);
        query.put("workspaceId", grant.getWorkspaceId());
        try {
            var response = knowledge.resolveProjectKnowledge(project, json.writeValueAsBytes(query));
            if (response.status() != 200) throw ProjectResourceGrants.denied();
            var result = json.readTree(response.body());
            long id = result.path("baseId").asLong(-1);
            String code = result.path("code").asText("");
            if (id <= 0 || code.isBlank() || !grant.getKnowledge().containsValue(id)
                    || (configuredId == null ? !reference.equals(code) : id != configuredId)) throw ProjectResourceGrants.denied();
            return new ProjectKnowledgeBinding(id, code, project.projectCode(), grant.getWorkspaceId());
        } catch (java.io.IOException invalid) { throw ProjectResourceGrants.denied(); }
    }
}
