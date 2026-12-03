package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.runtime.execution.RuntimeWorkflowResumeValidationPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Workflow-owned validation of SDK resource bindings for resumed interaction snapshots. */
@Component
@RequiredArgsConstructor
public class RuntimeWorkflowResumeValidator implements RuntimeWorkflowResumeValidationPort {

    private final RuntimeWorkflowDefinitionService definitions;

    @Override
    public void requireSdkResourceBindings(String workflowId, String graphSpecJson) {
        var owner = definitions.findById(workflowId).orElse(null);
        RuntimePublishedWorkflowSnapshot.requireSdkResourceBindings(owner, graphSpecJson);
    }
}
