package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.AttestedSkillSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentSkillBindingSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentSkillRepositoryFactory;
import com.enterprise.ai.runtime.agent.RuntimeAgentSkillRepositoryFactory.PreparedSkills;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowSkillMaterializerPort;
import io.agentscope.core.skill.AgentSkill;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.List;

/**
 * Bridges {@link RuntimeAgentSkillRepositoryFactory} to {@link RuntimeWorkflowSkillMaterializerPort}
 * so Workflow {@code SKILL} nodes share the exact same content-addressed ZIP verification and cache.
 */
@Component
@RequiredArgsConstructor
public class RuntimeWorkflowSkillMaterializerAdapter implements RuntimeWorkflowSkillMaterializerPort {

    private final RuntimeAgentSkillRepositoryFactory repositoryFactory;

    @Override
    public MaterializedWorkflowSkill prepare(AttestedSkillSnapshot snapshot, String workflowProjectCode) {
        return prepareForWorkflow(snapshot, workflowProjectCode, null);
    }

    @Override
    public MaterializedWorkflowSkill prepareForWorkflow(AttestedSkillSnapshot snapshot, String workflowProjectCode,
                                                        String workflowId) {
        if (snapshot == null) {
            throw new IllegalArgumentException("Skill 节点缺少受控版本绑定快照");
        }
        RuntimeAgentSkillBindingSnapshot binding = RuntimeAgentSkillBindingSnapshot.builder()
                .skillId(snapshot.skillId())
                .skillVersionId(snapshot.skillVersionId())
                .publisher(snapshot.publisher())
                .standardName(snapshot.name())
                .displayName(snapshot.displayName())
                .visibility(snapshot.visibility())
                .projectCode(snapshot.projectCode())
                .version(snapshot.version())
                .sourceSha256(snapshot.sourceSha256())
                .contentTreeSha256(snapshot.contentTreeSha256())
                .sourceRoot(snapshot.sourceRoot())
                .packageManifestJson(snapshot.packageManifestJson())
                .hasScripts(snapshot.hasScripts())
                .activationMode("MODEL_SELECTED")
                .scriptPolicy(snapshot.scriptApproved() ? "SANDBOX_REVIEWED" : "DENY")
                .required(true)
                .enabled(true)
                .priority(0)
                .build();

        PreparedSkills prepared = workflowId == null
                ? repositoryFactory.prepare(List.of(binding), workflowProjectCode)
                : repositoryFactory.prepareForApplication(List.of(binding), workflowProjectCode, "WORKFLOW", workflowId);
        try {
            String identity = snapshot.identity();
            Path skillRoot = prepared.materializedSkillRoots().get(identity);
            if (skillRoot == null || prepared.repositories().isEmpty()) {
                prepared.close();
                throw new IllegalStateException("已固定的 Skill 版本无法在 Runtime 解包校验：" + identity);
            }
            AgentSkill loaded = prepared.repositories().get(0).getSkill(snapshot.name());
            String skillContent = loaded == null || loaded.getSkillContent() == null ? "" : loaded.getSkillContent();
            return new MaterializedWorkflowSkill(snapshot, skillRoot, skillContent, prepared);
        } catch (RuntimeException ex) {
            prepared.close();
            throw ex;
        }
    }
}
