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
import java.util.Objects;

@Component
@RequiredArgsConstructor
public class ProjectWorkflowResourceResolver {
    private final ProjectResourceGrants grants;
    private final GrantedProjectModelCatalog models;
    private final KnowledgeBizIndexGateway knowledge;
    private final ObjectMapper json;

    public SdkResourceBinding modelBinding(VerifiedProject project, String alias) {
        return modelBinding(project, alias, "LLM");
    }

    public SdkResourceBinding modelBinding(VerifiedProject project, String alias, String operation) {
        String instance = grants.requireDefinitionModel(project, alias);
        try {
            String pinned = "LLM".equals(operation) ? models.resolveGrantedProjectModel(project.projectCode(), instance)
                    : models.resolve(project.projectCode(), instance, operation);
            if (!instance.equals(pinned)) throw ProjectResourceGrants.denied();
            return "LLM".equals(operation) ? SdkResourceBinding.model(alias, pinned)
                    : new SdkResourceBinding("MODEL_" + operation, alias, pinned, null);
        } catch (IllegalArgumentException unavailable) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Granted model unavailable");
        }
    }

    public SdkResourceBinding knowledgeBinding(VerifiedProject project, String alias, ProjectKnowledgeBinding resolved) {
        var grant = grants.require(project);
        if (!project.projectCode().equals(resolved.projectCode())
                || !Objects.equals(grant.getWorkspaceId(), resolved.workspaceId())
                || definitionBaseId(grant, alias) != resolved.baseId()) throw ProjectResourceGrants.denied();
        return SdkResourceBinding.knowledge(alias, resolved.baseId(), resolved.workspaceId());
    }

    public ProjectKnowledgeBinding knowledge(VerifiedProject project, String alias) {
        var grant = grants.require(project);
        long configuredId = definitionBaseId(grant, alias);
        var query = new LinkedHashMap<String, Object>();
        query.put("baseId", configuredId);
        query.put("workspaceId", grant.getWorkspaceId());
        try {
            var response = knowledge.resolveProjectKnowledge(project, json.writeValueAsBytes(query));
            if (response.status() != 200) throw ProjectResourceGrants.denied();
            var result = json.readTree(response.body());
            long id = result.path("baseId").asLong(-1);
            String code = result.path("code").asText("");
            if (id != configuredId || code.isBlank()) throw ProjectResourceGrants.denied();
            return new ProjectKnowledgeBinding(id, code, project.projectCode(), grant.getWorkspaceId());
        } catch (java.io.IOException invalid) { throw ProjectResourceGrants.denied(); }
    }

    private static long definitionBaseId(ProjectResourceGrants.Project grant, String alias) {
        Long baseId = grant.definitionKnowledge().get(alias);
        if (baseId == null || baseId <= 0) throw ProjectResourceGrants.denied();
        return baseId;
    }
}
