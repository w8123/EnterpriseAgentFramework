package com.enterprise.ai.runtime.workflow;

import java.util.List;
import java.util.Optional;

/**
 * Non-entity read query service exposing Workflow definitions and versions for Eval datasets and snapshots.
 */
public interface RuntimeWorkflowEvalTargetQuery {

    Optional<RuntimeWorkflowExecutionView> findWorkflow(String workflowId);

    java.util.Map<String,RuntimeWorkflowRehearsal.Contract> reviewContracts(String pinnedGraph);

    String pinDraft(String workflowId, String expectedRevision);

    Optional<RuntimeWorkflowPublishedVersionView> findVersion(Long versionId);

    List<RuntimeWorkflowPublishedVersionView> listActiveVersions(String workflowId);
}
