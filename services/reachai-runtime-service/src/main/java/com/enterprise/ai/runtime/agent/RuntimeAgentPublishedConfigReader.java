package com.enterprise.ai.runtime.agent;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Component
@RequiredArgsConstructor
public class RuntimeAgentPublishedConfigReader implements RuntimeAgentPublishedConfigQuery {

    private final RuntimeAgentMapper agents;
    private final RuntimeAgentConfigVersionMapper versions;

    private final RuntimeAgentWorkflowToolMapper tools;
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    @Override
    @Transactional(readOnly = true)
    public Target resolve(String agentId, Long versionId) {
        RuntimeAgentEntity agent = StringUtils.hasText(agentId) ? agents.selectById(agentId.trim()) : null;
        if (agent == null || !Boolean.TRUE.equals(agent.getEnabled())) {
            throw new LookupFailure(Reason.AGENT_UNAVAILABLE, "Published Agent is unavailable: " + agentId);
        }
        RuntimeAgentConfigVersionEntity version = versionId == null || versionId <= 0
                ? null : versions.selectById(versionId);
        if (version == null || !agent.getId().equals(version.getAgentId())
                || !RuntimeAgentConfigStatus.isPublished(version.getStatus())) {
            throw new LookupFailure(Reason.VERSION_INVALID,
                    "Agent has no exact published configuration: " + agent.getId() + "#" + versionId);
        }
        var config = version.getConfigJson();
        boolean delegated = "PROJECT_CAPABILITIES".equals(version.getToolCatalogMode());
        boolean interactive = false;
        if (StringUtils.hasText(config)) {
            try {
                var discovery = JSON.readTree(config).path("businessDiscovery");
                interactive = discovery.path("systems").size() > 0 || discovery.path("writeRequests").size() > 0 || (delegated &&
                        (discovery.path("pages").asBoolean() || discovery.path("actions").asBoolean()));
            } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
                throw new LookupFailure(Reason.VERSION_INVALID, "Invalid published configuration");
            }
        }
        var references = tools.selectList(
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<RuntimeAgentWorkflowToolEntity>lambdaQuery()
                        .eq(RuntimeAgentWorkflowToolEntity::getAgentId, agentId)
                        .eq(RuntimeAgentWorkflowToolEntity::getAgentConfigVersionId, versionId)
                        .eq(RuntimeAgentWorkflowToolEntity::getEnabled, true)
                        .orderByAsc(RuntimeAgentWorkflowToolEntity::getId)).stream()
                .map(tool -> new Workflow(tool.getWorkflowId(), tool.getWorkflowVersionId())).toList();
        String digest;
        try {
            digest = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(JSON.writeValueAsBytes(java.util.Arrays.asList(version.getConfigJson(), version.getSystemPrompt(),
                            version.getModelInstanceId(), version.getToolCatalogMode(), version.getPolicyProfile(),
                            version.getMaxPlanSteps(), version.getMaxWorkflowCalls(), version.getMaxReplans(),
                            version.getParallelReadOnly(), version.getPersonalMemoryRead(), version.getPersonalMemoryWrite()))));
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new LookupFailure(Reason.VERSION_INVALID, "Invalid published configuration");
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        return new Target(agent.getId(), agent.getProjectId(), agent.getProjectCode(), agent.getKeySlug(),
                agent.getName(), version.getId(), version.getVersionNo(), "AGENTSCOPE", version.getPublishedAt(),
                delegated, interactive, digest, references);
    }
}
