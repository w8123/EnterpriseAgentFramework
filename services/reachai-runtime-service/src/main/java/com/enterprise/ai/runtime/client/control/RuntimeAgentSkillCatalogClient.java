package com.enterprise.ai.runtime.client.control;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;

@FeignClient(
        name = "reachai-control-agent-skill",
        url = "${services.control-service.url:http://localhost:18603}",
        configuration = RuntimeAgentSkillInternalAuthFeignConfig.class)
public interface RuntimeAgentSkillCatalogClient {

    @GetMapping("/internal/control/agent-skills/{skillId}/versions/{versionId}")
    CatalogBindingDescriptor getDescriptor(@PathVariable("skillId") Long skillId,
                                           @PathVariable("versionId") Long versionId);

    @GetMapping("/internal/control/agent-skills/{skillId}/versions/{versionId}/package")
    ResponseEntity<byte[]> getPackage(@PathVariable("skillId") Long skillId,
                                      @PathVariable("versionId") Long versionId);

    @PostMapping("/internal/control/agent-skills/resolve-execution")
    List<ExecutionResolution> resolveExecution(@RequestBody List<ExecutionReference> references);

    record CatalogBindingDescriptor(CatalogSkillSummary skill, CatalogVersionView version) {
    }

    record CatalogSkillSummary(
            Long id,
            String publisher,
            String name,
            String displayName,
            String visibility,
            String projectCode,
            String status) {
    }

    record CatalogVersionView(
            Long id,
            Long skillId,
            String version,
            String status,
            String sourceSha256,
            String contentTreeSha256,
            boolean hasScripts,
            com.fasterxml.jackson.databind.JsonNode packageManifest,
            com.fasterxml.jackson.databind.JsonNode riskReport) {
    }

    record ExecutionReference(Long skillId, Long skillVersionId, String sourceSha256, boolean independent) {
    }

    record ExecutionResolution(Long skillId,
                               Long skillVersionId,
                               String status,
                               String sourceSha256,
                               boolean executable,
                               String reason) {
    }
}
