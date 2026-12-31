package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.AttestedSkillSnapshot;

import java.nio.file.Path;

/**
 * Execution-module port for materializing and verifying pinned Control-published Skill packages
 * without coupling {@code execution} directly to the {@code agent} persistence/catalog module.
 */
public interface RuntimeWorkflowSkillMaterializerPort {

    /**
     * Verifies project scope, Control execution status, package SHA-256 and file-tree SHA-256,
     * and returns the read-only materialized directory and {@code SKILL.md} instruction content.
     */
    MaterializedWorkflowSkill prepare(AttestedSkillSnapshot snapshot, String workflowProjectCode);

    default MaterializedWorkflowSkill prepareForWorkflow(AttestedSkillSnapshot snapshot, String projectCode,
                                                         String workflowId) {
        if ("INDEPENDENT".equalsIgnoreCase(snapshot.visibility())) {
            throw new IllegalStateException("Independent Skill authorization unavailable");
        }
        return prepare(snapshot, projectCode);
    }

    record MaterializedWorkflowSkill(
            AttestedSkillSnapshot snapshot,
            Path skillRoot,
            String skillContent,
            AutoCloseable handle) implements AutoCloseable {

        @Override
        public void close() {
            if (handle != null) {
                try {
                    handle.close();
                } catch (Exception ignored) {
                    // Best-effort repository close; content-addressed cache remains immutable.
                }
            }
        }
    }
}
