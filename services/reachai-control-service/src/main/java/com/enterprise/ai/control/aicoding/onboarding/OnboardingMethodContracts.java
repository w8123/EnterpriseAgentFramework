package com.enterprise.ai.control.aicoding.onboarding;

import com.enterprise.ai.common.capability.InternalToolContracts;
import com.enterprise.ai.control.aicoding.onboarding.OnboardingProjectCatalog.ProjectMeta;
import com.enterprise.ai.control.client.capability.CapabilityProxyClient;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.enterprise.ai.control.mcp.infrastructure.runtime.CapabilityItemContractResolver;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** Read fresh project-scoped definitions for one coverage check. Missing evidence leaves a gap. */
@Component
@RequiredArgsConstructor
@Slf4j
class OnboardingMethodContracts {
    private final CapabilityProxyClient capability;
    private final CapabilityItemContractResolver resolver;

    Map<String, McpToolProjection> read(ProjectMeta project, JsonNode modules, List<Map<String, Object>> states) {
        var mapped = new HashSet<String>();
        for (var module : modules) {
            if (!module.path("selected").asBoolean()) continue;
            for (var operation : module.path("operations")) {
                if (!operation.has("excludeReason") && operation.hasNonNull("capability"))
                    mapped.add(operation.path("capability").asText());
            }
        }
        var refs = states.stream()
                .filter(row -> "ACCEPTED".equals(row.get("state")) && mapped.contains(row.get("name")))
                .map(row -> row.get("qualifiedName")).filter(String.class::isInstance).map(String.class::cast)
                .filter(ref -> !ref.isBlank() && ref.equals(ref.trim()) && ref.length() <= 512)
                .distinct().toList();
        var result = new HashMap<String, McpToolProjection>();
        for (int offset = 0; offset < refs.size(); offset += InternalToolContracts.BATCH_SIZE) {
            var page = refs.subList(offset, Math.min(refs.size(), offset + InternalToolContracts.BATCH_SIZE));
            InternalToolContracts.Result batch;
            try {
                batch = capability.internalToolContracts(new InternalToolContracts.Request(
                        project.projectId(), project.projectCode(), page, List.of(), false));
            } catch (RuntimeException unavailable) {
                log.warn("Onboarding contracts unavailable: projectId={}, cause={}",
                        project.projectId(), unavailable.getClass().getSimpleName());
                break;
            }
            if (batch == null || batch.projectId() != project.projectId()
                    || !project.projectCode().equals(batch.projectCode()) || batch.methods() == null) break;
            for (var ref : page) {
                var definition = batch.methods().get(ref);
                if (definition == null) continue;
                try {
                    result.put(ref, resolver.project(ref, project.projectId(), project.projectCode(), definition));
                } catch (McpDomainException invalid) {
                    // ProjectOperationCoverage reports this operation as unavailable and blocks publication.
                }
            }
        }
        return result;
    }
}
